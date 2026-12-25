package cl.faro.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.MonitorService
import cl.faro.obd.SimulatedTransport
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.Surface2
import cl.faro.ui.theme.TextMuted
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull

internal fun requiredPermissions(): Array<String> {
    val list = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        list += Manifest.permission.BLUETOOTH_CONNECT
        list += Manifest.permission.BLUETOOTH_SCAN
    } else {
        list += Manifest.permission.ACCESS_FINE_LOCATION
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) list += Manifest.permission.POST_NOTIFICATIONS
    return list.toTypedArray()
}

private fun hasBtPermissions(context: Context): Boolean {
    val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    return needed.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
}

@SuppressLint("MissingPermission")
private fun bondedDevices(adapter: BluetoothAdapter?): List<BluetoothDevice> =
    runCatching { adapter?.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
        .sortedByDescending { looksLikeObd(it) }

@SuppressLint("MissingPermission")
private fun deviceName(d: BluetoothDevice): String = runCatching { d.name }.getOrNull() ?: "Sin nombre"

private fun looksLikeObd(d: BluetoothDevice): Boolean {
    val n = deviceName(d).uppercase()
    return listOf("OBD", "ELM", "KONNWEI", "KW9", "V-LINK", "VLINK", "SCAN", "VEEPEAK", "VGATE", "ICAR", "CARISTA", "BAFX", "FIXD", "THINKCAR", "LELINK", "ANCEL", "AUTEL", "TOPDON", "LAUNCH").any { n.contains(it) }
}

@SuppressLint("MissingPermission")
private fun isLeOnly(d: BluetoothDevice): Boolean =
    runCatching { d.type == BluetoothDevice.DEVICE_TYPE_LE }.getOrDefault(false)

@SuppressLint("MissingPermission")
private fun bleScan(adapter: BluetoothAdapter): Flow<BluetoothDevice> = callbackFlow {
    val scanner = adapter.bluetoothLeScanner
    if (scanner == null) {
        close()
        return@callbackFlow
    }
    val cb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            trySend(result.device)
        }
    }
    scanner.startScan(cb)
    awaitClose { runCatching { scanner.stopScan(cb) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val adapter = remember { context.getSystemService(BluetoothManager::class.java)?.adapter }
    var hasPerms by remember { mutableStateOf(hasBtPermissions(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerms = hasBtPermissions(context)
    }
    val bonded = remember(hasPerms) { if (hasPerms) bondedDevices(adapter) else emptyList() }
    val found = remember { mutableStateMapOf<String, BluetoothDevice>() }
    var scanning by remember { mutableStateOf(false) }

    LaunchedEffect(scanning) {
        if (scanning && adapter != null) {
            withTimeoutOrNull(10_000) {
                bleScan(adapter).collect { d -> if (deviceName(d) != "Sin nombre") found[d.address] = d }
            }
            scanning = false
        }
    }

    fun connect(d: BluetoothDevice, ble: Boolean) {
        MonitorService.startDevice(context, d.address, ble)
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Surface1) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 40.dp)) {
            item {
                Column {
                    Text("Conectar escáner", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Enchufa tu escáner OBD2 bajo el volante, pon el contacto en ON y elígelo de la lista. " +
                            "Si no aparece, vincúlalo primero en el Bluetooth del teléfono (en un OBDLink, presiona su botón \"Connect\").",
                        style = MaterialTheme.typography.bodyMedium, color = TextMuted,
                    )
                    Spacer(Modifier.height(20.dp))
                    SectionLabel("Escáner Bluetooth")
                }
            }
            when {
                adapter == null -> item { Hint("Este teléfono no tiene Bluetooth. Puedes usar el modo demo.") }
                !hasPerms -> item {
                    Column {
                        Hint("La app necesita permiso de Bluetooth para hablar con el escáner.")
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { launcher.launch(requiredPermissions()) }) { Text("Permitir Bluetooth") }
                    }
                }
                !adapter.isEnabled -> item { Hint("Activa el Bluetooth del teléfono y vuelve a abrir esta ventana.") }
                else -> {
                    if (bonded.isEmpty()) item {
                        Hint("No hay dispositivos emparejados. Empareja el escáner en Ajustes › Bluetooth (PIN 1234 o 0000) o búscalo por BLE abajo.")
                    }
                    items(bonded, key = { it.address }) { d ->
                        DeviceRow(
                            icon = Icons.Rounded.Bluetooth,
                            tint = if (looksLikeObd(d)) Accent else TextMuted,
                            title = deviceName(d),
                            subtitle = d.address + if (looksLikeObd(d)) " · probable escáner OBD2" else "",
                        ) { connect(d, ble = isLeOnly(d)) }
                    }
                    item {
                        Column {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { found.clear(); scanning = true },
                            enabled = !scanning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.BluetoothSearching, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(if (scanning) "Buscando adaptadores BLE…" else "Buscar adaptadores BLE")
                        }
                        Spacer(Modifier.height(8.dp))
                        }
                    }
                    items(found.values.toList(), key = { "ble_" + it.address }) { d ->
                        DeviceRow(Icons.Rounded.Bluetooth, Accent2, deviceName(d), d.address + " · BLE") { connect(d, ble = true) }
                    }
                }
            }
            item {
                Column {
                    Spacer(Modifier.height(20.dp))
                    SectionLabel("Modo demo (sin auto)")
                    Hint("Simula un Hyundai Accent 2014 con distintas fallas para probar la app.")
                    Spacer(Modifier.height(8.dp))
                }
            }
            items(SimulatedTransport.Scenario.entries) { sc ->
                DeviceRow(Icons.Rounded.Science, Accent, sc.label, sc.description) {
                    MonitorManager.start(SimulatedTransport(sc))
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = TextMuted)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = TextMuted)
}

@Composable
private fun DeviceRow(icon: ImageVector, tint: Color, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Surface2)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = tint) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

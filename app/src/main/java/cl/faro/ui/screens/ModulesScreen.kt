package cl.faro.ui.screens

import cl.faro.ui.components.rememberTabListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.obd.EcuModule
import cl.faro.obd.ModuleDtc
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn

private fun dtcColor(d: ModuleDtc) = when {
    d.failingNow -> Crit
    d.intermittent || d.confirmed || d.pending -> Warn
    else -> InfoColor
}

/** Pestaña "Módulos": todas las computadoras del auto (no solo el motor) y sus códigos de falla. */
@Composable
fun ModulesPanel(state: UiState) {
    val connected = state.phase == Phase.MONITORING
    var confirmClear by remember { mutableStateOf<EcuModule?>(null) }
    var confirmEngine by remember { mutableStateOf(false) }
    val modules = state.modules
    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SectionCard(title = "Escanear todos los módulos") {
                Text(
                    "Busca las computadoras del auto (motor, transmisión, ABS, airbag, carrocería, tablero…) y lee sus códigos de falla, " +
                        "incluidos los de carrocería (B), chasis (C) y red (U) que el check engine no muestra. Solo lee: no cambia nada en el auto.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
                Text(
                    "Mejor con el motor apagado y el contacto en ON. Tarda alrededor de 1 minuto.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { MonitorManager.scanModules() }, enabled = connected && !state.moduleScanning) {
                    Text(if (modules == null) "Escanear módulos" else "Escanear de nuevo")
                }
                if (state.moduleScanning && state.moduleScanTotal > 0) {
                    LinearProgressIndicator(
                        progress = { state.moduleScanDone.toFloat() / state.moduleScanTotal },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = Accent,
                    )
                    Text(
                        "Buscando… ${state.moduleScanDone} de ${state.moduleScanTotal} direcciones · ${modules?.size ?: 0} módulos",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
                if (state.modulesMessage.isNotBlank()) {
                    Text(state.modulesMessage, style = MaterialTheme.typography.bodySmall, color = Warn, modifier = Modifier.padding(top = 6.dp))
                }
                if (!state.canScanModules && connected) {
                    Text(
                        "Tu auto usa un protocolo sin CAN de 11 bits: el escaneo de módulos no está disponible.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        if (modules != null) {
            val total = modules.sumOf { it.activeDtcs.size }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${modules.size} módulos encontrados", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    val unreadable = modules.isNotEmpty() && modules.all { it.dtcs == null }
                    when {
                        unreadable -> Pill("Códigos no legibles", TextMuted)
                        total == 0 -> Pill("Sin fallas activas", Ok)
                        else -> Pill("$total código(s)", Warn)
                    }
                }
            }
            state.gateway?.let { g ->
                item {
                    SectionCard(title = "Lista del gateway") {
                        Text(
                            g.summary(), style = MaterialTheme.typography.bodyMedium,
                            color = if (g.missing.isNotEmpty()) Crit else if (g.faults.isNotEmpty()) Warn else Ok,
                        )
                        if (g.missing.isNotEmpty()) Text(
                            "Un módulo que el gateway espera y no responde suele ser un fusible, un conector, un módulo desconectado o dañado.",
                            style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            val vc = cl.faro.obd.Uds.vinCheck(modules, state.vin ?: state.profile.vin)
            if (vc.checked > 0 || vc.blank.isNotEmpty()) item {
                SectionCard(title = "Identidad de los módulos") {
                    Text(vc.summary(), style = MaterialTheme.typography.bodyMedium, color = if (vc.hasIssue) Crit else Ok)
                    if (vc.blank.isNotEmpty()) Text(
                        "Sin VIN grabado: " + vc.blank.joinToString { it.displayName } + ". Es normal en algunos módulos; en otros puede indicar un repuesto sin programar.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            items(modules.sortedByDescending { it.activeDtcs.size }, key = { it.requestId }) { m ->
                ModuleCard(m, enabled = connected && !state.moduleScanning) { confirmClear = m }
            }
        }
        item {
            SectionCard(title = "Check engine") {
                Text(
                    "Borrar los códigos del motor apaga la luz, pero también reinicia los autodiagnósticos: hazlo solo después de reparar.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
                TextButton(onClick = { confirmEngine = true }, enabled = connected) { Text("Borrar códigos del motor", color = Crit) }
            }
        }
    }

    confirmClear?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmClear = null },
            title = { Text("¿Borrar códigos de ${m.displayName}?") },
            text = {
                Text(
                    "Hazlo solo si la falla ya se reparó. Borrar no arregla nada: si el problema sigue, el código vuelve y el taller pierde " +
                        "información útil. Algunos testigos (como el de airbag) pueden quedar encendidos hasta reparar.",
                )
            },
            confirmButton = { TextButton(onClick = { MonitorManager.clearModuleCodes(m); confirmClear = null }) { Text("Borrar", color = Crit) } },
            dismissButton = { TextButton(onClick = { confirmClear = null }) { Text("Cancelar") } },
        )
    }
    if (confirmEngine) {
        AlertDialog(
            onDismissRequest = { confirmEngine = false },
            title = { Text("¿Borrar el check engine?") },
            text = { Text("Se borran los códigos del motor y los autodiagnósticos vuelven a cero (tardan 1–2 días de manejo en completarse). Hazlo solo después de reparar.") },
            confirmButton = { TextButton(onClick = { MonitorManager.clearEngineCodes(); confirmEngine = false }) { Text("Borrar", color = Crit) } },
            dismissButton = { TextButton(onClick = { confirmEngine = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun ModuleCard(m: EcuModule, enabled: Boolean, onClear: () -> Unit) {
    SectionCard(title = m.displayName) {
        Text(
            listOfNotNull(
                "Dirección ${m.address}", m.protocol, m.supplier, m.partNumber?.let { "N° $it" },
                m.software?.let { "Software $it" }, m.serial?.let { "Serie $it" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        m.vin?.takeIf { it.isNotEmpty() }?.let { v ->
            Text("VIN grabado: $v", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        val dtcs = m.dtcs
        when {
            dtcs == null -> Text(m.note.ifBlank { "No se pudieron leer sus códigos." }, style = MaterialTheme.typography.bodySmall, color = TextMuted,
                modifier = Modifier.padding(top = 6.dp))
            dtcs.isEmpty() -> Text("Sin códigos de falla", style = MaterialTheme.typography.bodyMedium, color = Ok, modifier = Modifier.padding(top = 6.dp))
            else -> {
                dtcs.forEach { d ->
                    Column(Modifier.padding(top = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d.full, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(8.dp))
                            Pill(d.statusLabel, dtcColor(d))
                        }
                        Text(d.description, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        (d.statusLines + d.history?.lines().orEmpty()).forEach {
                            Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    OutlinedButton(onClick = onClear, enabled = enabled) { Text("Borrar códigos", color = Crit) }
                }
            }
        }
    }
}

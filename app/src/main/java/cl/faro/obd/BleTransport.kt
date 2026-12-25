package cl.faro.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Bluetooth Low Energy. Muchos ELM327 "Bluetooth 5.0" (como el KW905) exponen un servicio serie
 * BLE (típicamente FFF0/FFF1/FFF2 o FFE0/FFE1). Se detecta automáticamente.
 */
@SuppressLint("MissingPermission")
class BleTransport(private val context: Context, private val device: BluetoothDevice) : ObdTransport {

    override val description: String = "Bluetooth LE · ${runCatching { device.name }.getOrNull() ?: device.address}"

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val mutex = Mutex()

    @Volatile private var connectDeferred: CompletableDeferred<Unit>? = null
    @Volatile private var descriptorDeferred: CompletableDeferred<Unit>? = null
    @Volatile private var writeDeferred: CompletableDeferred<Unit>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectDeferred?.completeExceptionally(ObdException("El adaptador BLE se desconectó (código $status)"))
                incoming.close()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) connectDeferred?.complete(Unit)
            else connectDeferred?.completeExceptionally(ObdException("No se pudieron descubrir los servicios BLE"))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            descriptorDeferred?.complete(Unit)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDeferred?.complete(Unit)
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { incoming.trySend(it.copyOf()) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(value.copyOf())
        }
    }

    @Suppress("DEPRECATION")
    override suspend fun connect() {
        val ready = CompletableDeferred<Unit>()
        connectDeferred = ready
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw ObdException("No se pudo iniciar la conexión BLE")
        gatt = g
        try {
            withTimeoutOrNull(15_000) { ready.await() }
                ?: throw ObdException("Tiempo de espera agotado al conectar por BLE")
            val (notifyC, writeC) = findSerialCharacteristics(g)
                ?: throw ObdException("El adaptador no expone un servicio serie BLE compatible. Prueba la conexión clásica.")
            writeChar = writeC
            g.setCharacteristicNotification(notifyC, true)
            val cccd = notifyC.getDescriptor(CCCD_UUID)
            if (cccd != null) {
                val done = CompletableDeferred<Unit>()
                descriptorDeferred = done
                val value = if ((notifyC.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, value)
                } else {
                    cccd.value = value
                    g.writeDescriptor(cccd)
                }
                withTimeoutOrNull(3_000) { done.await() }
            }
        } catch (e: Exception) {
            close()
            throw if (e is ObdException || e is kotlinx.coroutines.CancellationException) e
            else ObdException("Error al conectar por BLE", e)
        }
    }

    private fun findSerialCharacteristics(g: BluetoothGatt): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        val standard = setOf(0x1800, 0x1801, 0x180A, 0x180F)
        val preferred = listOf(0xFFF0, 0xFFE0, 0x18F0)
        val services = g.services
            .filter { shortUuid(it.uuid) !in standard }
            .sortedBy { s -> preferred.indexOf(shortUuid(s.uuid)).let { if (it < 0) 99 else it } }
        for (s in services) {
            val n = s.characteristics.firstOrNull {
                (it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0
            }
            val w = s.characteristics.firstOrNull {
                (it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
            }
            if (n != null && w != null) return n to w
        }
        return null
    }

    private fun shortUuid(uuid: UUID): Int = ((uuid.mostSignificantBits ushr 32) and 0xFFFFFFFFL).toInt()

    @Suppress("DEPRECATION")
    override suspend fun send(command: String, timeoutMs: Long): String = mutex.withLock {
        val g = gatt ?: throw ObdException("Sin conexión con el adaptador")
        val c = writeChar ?: throw ObdException("Sin conexión con el adaptador")
        while (incoming.tryReceive().isSuccess) { /* descartar basura previa */ }

        val bytes = (command + "\r").toByteArray(Charsets.US_ASCII)
        val noResponse = (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val written = CompletableDeferred<Unit>()
        writeDeferred = written
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, bytes, type)
        } else {
            c.writeType = type
            c.value = bytes
            g.writeCharacteristic(c)
        }
        if (!noResponse) withTimeoutOrNull(2_000) { written.await() }

        val sb = StringBuilder()
        val text = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val chunk = incoming.receiveCatching().getOrNull()
                    ?: throw ObdException("Se perdió la conexión BLE")
                val s = String(chunk, Charsets.US_ASCII)
                val p = s.indexOf('>')
                if (p >= 0) {
                    sb.append(s, 0, p)
                    break
                }
                sb.append(s)
            }
            sb.toString()
        }
        if (text == null) {
            // interrumpe al ELM y espera su '>' para no desfasar las respuestas siguientes
            runCatching {
                val cr = "\r".toByteArray(Charsets.US_ASCII)
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, cr, type) else { c.writeType = type; c.value = cr; g.writeCharacteristic(c) }
                withTimeoutOrNull(1_500) {
                    while (true) { val ch = incoming.receiveCatching().getOrNull() ?: break; if (String(ch, Charsets.US_ASCII).contains('>')) break }
                }
            }
            throw ObdTimeoutException(command)
        }
        text
    }

    override fun close() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        writeChar = null
    }

    companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

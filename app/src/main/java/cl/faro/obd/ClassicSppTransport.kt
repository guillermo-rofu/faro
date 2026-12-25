package cl.faro.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Bluetooth clásico (perfil serie SPP). Requiere emparejar el adaptador en Ajustes de Android (PIN típico 1234 o 0000). */
@SuppressLint("MissingPermission")
class ClassicSppTransport(private val device: BluetoothDevice) : ObdTransport {

    override val description: String = "Bluetooth · ${runCatching { device.name }.getOrNull() ?: device.address}"

    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val mutex = Mutex()

    override suspend fun connect() {
        withContext(Dispatchers.IO) {
            val s = openSocket(secure = true) ?: openSocket(secure = false)
                ?: throw ObdException("No se pudo abrir la conexión Bluetooth. ¿El adaptador está enchufado y emparejado?")
            socket = s
            input = s.inputStream
            output = s.outputStream
        }
    }

    private fun openSocket(secure: Boolean): BluetoothSocket? {
        val s = try {
            if (secure) device.createRfcommSocketToServiceRecord(SPP_UUID)
            else device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
        } catch (e: IOException) {
            return null
        }
        return try {
            s.connect()
            s
        } catch (e: IOException) {
            runCatching { s.close() }
            null
        }
    }

    override suspend fun send(command: String, timeoutMs: Long): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val out = output ?: throw ObdException("Sin conexión con el adaptador")
            val inp = input ?: throw ObdException("Sin conexión con el adaptador")
            try {
                while (inp.available() > 0) inp.read()
                out.write((command + "\r").toByteArray(Charsets.US_ASCII))
                out.flush()
                val sb = StringBuilder()
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    if (inp.available() > 0) {
                        val c = inp.read()
                        if (c < 0) throw ObdException("El adaptador cerró la conexión")
                        if (c == '>'.code) return@withContext sb.toString()
                        sb.append(c.toChar())
                    } else {
                        delay(5)
                    }
                }
                // El ELM sigue ocupado: cualquier carácter lo interrumpe ("STOPPED") y devuelve '>'.
                // Esperamos ese '>' para que la respuesta atrasada no se mezcle con el próximo comando.
                runCatching {
                    out.write("\r".toByteArray(Charsets.US_ASCII)); out.flush()
                    val until = System.currentTimeMillis() + 1_500
                    while (System.currentTimeMillis() < until) {
                        if (inp.available() > 0) { if (inp.read() == '>'.code) break } else delay(5)
                    }
                }
                throw ObdTimeoutException(command)
            } catch (e: IOException) {
                throw ObdException("Se perdió la conexión Bluetooth", e)
            }
        }
    }

    override fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        socket = null; input = null; output = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

package cl.faro.obd

/**
 * Canal de comunicación con un adaptador ELM327 (KW905 u otro).
 * Implementaciones: Bluetooth clásico (SPP), Bluetooth LE y simulador.
 */
interface ObdTransport {
    val description: String
    val isSimulated: Boolean get() = false

    suspend fun connect()

    /** Envía un comando (sin '\r') y devuelve el texto recibido hasta el prompt '>'. */
    suspend fun send(command: String, timeoutMs: Long = 2_000): String

    fun close()
}

open class ObdException(message: String, cause: Throwable? = null) : Exception(message, cause)

class ObdTimeoutException(command: String) :
    ObdException("El adaptador no respondió al comando $command")

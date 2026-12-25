package cl.faro.obd

/**
 * Registro técnico de la conversación con el escáner (los últimos comandos y respuestas).
 * Sirve para entender fallas en autos reales: el usuario lo comparte desde la app con un toque.
 * No guarda nada fuera de la memoria y el VIN se oculta.
 */
object TechLog {
    private const val MAX = 400
    private val lines = ArrayDeque<String>()
    private var start = 0L

    @Synchronized fun reset(header: String) {
        lines.clear(); start = System.currentTimeMillis()
        lines.addLast(header)
    }

    @Synchronized fun add(line: String) {
        if (start == 0L) start = System.currentTimeMillis()
        lines.addLast("+%6.1fs %s".format(java.util.Locale.US, (System.currentTimeMillis() - start) / 1000.0, line))
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized fun text(): String = lines.joinToString("\n")

    @Synchronized fun isEmpty() = lines.isEmpty()

    /** Respuesta en una línea, corta, y sin el VIN (17 caracteres seguidos que lo parezcan). */
    fun clean(s: String): String = s.replace('\r', ' ').replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        .replace(Regex("\\b[A-HJ-NPR-Z0-9]{17}\\b"), "[VIN]").take(140)
}

/** Envuelve un transporte y anota cada comando, su respuesta y cuánto tardó. */
class LoggingTransport(private val inner: ObdTransport) : ObdTransport {
    override val description: String get() = inner.description
    override val isSimulated: Boolean get() = inner.isSimulated

    override suspend fun connect() {
        TechLog.add("conectar ${inner.description}")
        try { inner.connect(); TechLog.add("conectado") } catch (e: Exception) { TechLog.add("ERROR al conectar: ${e.message}"); throw e }
    }

    override suspend fun send(command: String, timeoutMs: Long): String {
        val t0 = System.currentTimeMillis()
        return try {
            val r = inner.send(command, timeoutMs)
            TechLog.add("> $command  [${System.currentTimeMillis() - t0} ms]  ${TechLog.clean(r)}")
            r
        } catch (e: ObdTimeoutException) {
            TechLog.add("> $command  [${System.currentTimeMillis() - t0} ms]  SIN RESPUESTA (límite $timeoutMs ms)")
            throw e
        } catch (e: Exception) {
            TechLog.add("> $command  ERROR ${e.message}")
            throw e
        }
    }

    override fun close() { TechLog.add("cerrar"); inner.close() }
}

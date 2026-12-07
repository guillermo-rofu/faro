package cl.faro.obd

/**
 * Protocolo ELM327 sobre cualquier [ObdTransport].
 * Funciona con el KONNWEI KW905 (ELM327 v1.5) y adaptadores compatibles.
 */
class Elm327(private val transport: ObdTransport) {

    var adapterVersion: String = ""
        private set
    var protocolDescription: String = ""
        private set
    var isCan: Boolean = true
        private set

    suspend fun initialize() {
        val reset = transport.send("ATZ", 4_000)
        adapterVersion = ElmParser.cleanLines(reset).firstOrNull { it.contains("ELM") } ?: "ELM327"
        // Eco off, sin saltos de línea, espacios on, sin headers, timing adaptativo, protocolo automático
        for (cmd in listOf("ATE0", "ATL0", "ATS1", "ATH0", "ATAT1", "ATSP0")) {
            runCatching { transport.send(cmd, 1_500) }
        }
        // El primer 0100 dispara la búsqueda de protocolo: puede tardar varios segundos
        val probe = transport.send("0100", 15_000).uppercase()
        if (probe.contains("UNABLE TO CONNECT") || probe.contains("CAN ERROR") ||
            probe.contains("BUS INIT") && probe.contains("ERROR")
        ) {
            throw ObdException("El adaptador no logra comunicarse con el auto. Verifica que el contacto esté en ON o el motor encendido.")
        }
        protocolDescription = ElmParser.cleanLines(transport.send("ATDP", 1_500)).firstOrNull() ?: ""
        val dpn = ElmParser.cleanLines(transport.send("ATDPN", 1_500)).firstOrNull()?.removePrefix("A") ?: ""
        isCan = dpn.firstOrNull()?.let { it in '6'..'9' || it in 'A'..'C' } ?: true
    }

    /** PIDs del modo 01 que la ECU declara soportar. */
    suspend fun supportedPids(): Set<Int> {
        val result = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xC0) {
            val raw = transport.send("01%02X".format(base), 3_000)
            val data = ElmParser.parseMode01(raw, base, 4) ?: break
            result += ElmParser.decodeSupportMask(base, data)
            if ((base + 0x20) !in result) break
            base += 0x20
        }
        return result
    }

    suspend fun readSensor(sensor: Sensor): Double? {
        if (sensor == Sensor.BATTERY_VOLTAGE) return readAdapterVoltage()
        val raw = transport.send("01%02X".format(sensor.pid), 1_500)
        val data = ElmParser.parseMode01(raw, sensor.pid, sensor.bytes) ?: return null
        return sensor.decode(data)
    }

    suspend fun readAdapterVoltage(): Double? = ElmParser.parseVoltage(transport.send("ATRV", 1_500))

    suspend fun readVin(): String? = ElmParser.parseVin(transport.send("0902", 4_000))

    suspend fun readStoredDtcs(): List<String> = ElmParser.parseDtcs(transport.send("03", 4_000), 3, isCan)

    suspend fun readPendingDtcs(): List<String> = ElmParser.parseDtcs(transport.send("07", 4_000), 7, isCan)

    /** Modo 0A: códigos permanentes (CAN, 2010+ aprox.). Vacío si el auto no lo soporta. */
    suspend fun readPermanentDtcs(): List<String> =
        if (isCan) ElmParser.parseDtcs(transport.send("0A", 4_000), 0x0A, isCan) else emptyList()

    /** Modo 09: software de la ECU (CALID), su huella (CVN) y el nombre del módulo. */
    suspend fun readEcuInfo(): EcuInfo? {
        if (!isCan) return null
        val cal = runCatching { Mode09.parseAscii(transport.send("0904", 4_000), 0x04, 16) }.getOrDefault(emptyList())
        val cvn = runCatching { Mode09.parseCvn(transport.send("0906", 4_000)) }.getOrDefault(emptyList())
        val name = runCatching { Mode09.parseAscii(transport.send("090A", 4_000), 0x0A, 20) }.getOrDefault(emptyList())
        return if (cal.isEmpty() && cvn.isEmpty() && name.isEmpty()) null else EcuInfo(cal, cvn, name)
    }

    /** Modo 06: resultados de los autodiagnósticos del auto. Solo CAN. */
    suspend fun readTestResults(): List<TestResult>? {
        if (!isCan) return null
        val mids = mutableSetOf<Int>()
        var base = 0x00
        while (base <= 0xE0) {
            val support = Mode06.parseSupport(transport.send("06%02X".format(base), 3_000), base) ?: break
            mids += support
            if ((base + 0x20) !in support) break
            base += 0x20
        }
        if (mids.isEmpty()) return null
        return mids.filter { it % 0x20 != 0 }.sorted().flatMap { mid ->
            runCatching { Mode06.parse(transport.send("06%02X".format(mid), 3_000)) }.getOrDefault(emptyList())
        }
    }

    suspend fun readMonitorStatus(): MonitorStatus? =
        ElmParser.parseMode01(transport.send("0101", 1_500), 0x01, 4)?.let { ElmParser.decodeMonitorStatus(it) }
}

/** Funciones puras de parseo (testeables sin hardware). */
object ElmParser {

    private val framePrefix = Regex("^[0-9A-F]{1,2}:\\s*")

    fun cleanLines(raw: String): List<String> =
        raw.split('\r', '\n')
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() && it != ">" && !it.startsWith("SEARCHING") && !it.startsWith("BUS INIT") }

    /** Convierte una línea de respuesta en bytes; null si no es una línea de datos. */
    fun lineToBytes(line: String): IntArray? {
        val hex = line.trim().uppercase().replace(framePrefix, "").replace(" ", "")
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        if (!hex.all { it in '0'..'9' || it in 'A'..'F' }) return null
        return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    fun parseMode01(raw: String, pid: Int, nBytes: Int): IntArray? {
        for (line in cleanLines(raw)) {
            val b = lineToBytes(line) ?: continue
            for (i in 0 until b.size - 1) {
                if (b[i] == 0x41 && b[i + 1] == pid && i + 2 + nBytes <= b.size) {
                    return b.copyOfRange(i + 2, i + 2 + nBytes)
                }
            }
        }
        return null
    }

    fun decodeSupportMask(base: Int, data: IntArray): Set<Int> {
        val out = mutableSetOf<Int>()
        for (byteIdx in 0 until 4) for (bit in 0 until 8) {
            if ((data[byteIdx] shr (7 - bit)) and 1 == 1) out += base + byteIdx * 8 + bit + 1
        }
        return out
    }

    fun parseVoltage(raw: String): Double? =
        Regex("(\\d{1,2}\\.\\d)").find(raw)?.groupValues?.get(1)?.toDoubleOrNull()

    fun parseVin(raw: String): String? {
        val lines = cleanLines(raw).mapNotNull { lineToBytes(it) }
        if (lines.isEmpty()) return null
        val bytes = mutableListOf<Int>()
        val perLineHeader = lines.size > 1 && lines.all { it.size >= 3 && it[0] == 0x49 && it[1] == 0x02 }
        if (perLineHeader) {
            lines.forEach { bytes.addAll(it.drop(3)) }        // protocolos no-CAN
        } else {
            val all = lines.flatMap { it.toList() }           // CAN multi-frame
            val idx = (0 until all.size - 1).firstOrNull { all[it] == 0x49 && all[it + 1] == 0x02 } ?: return null
            bytes.addAll(all.drop(idx + 3))
        }
        val vin = bytes.filter { it in 0x30..0x5A }.map { it.toChar() }.filter { it.isLetterOrDigit() }.joinToString("")
        return if (vin.length >= 17) vin.takeLast(17) else null
    }

    fun parseDtcs(raw: String, mode: Int, isCan: Boolean): List<String> {
        val header = 0x40 + mode
        val lines = cleanLines(raw).mapNotNull { lineToBytes(it) }
        val codes = mutableListOf<String>()
        if (isCan) {
            val all = lines.flatMap { it.toList() }
            var i = 0
            while (i < all.size) {
                if (all[i] == header && i + 1 < all.size) {
                    val count = all[i + 1]
                    var j = i + 2
                    repeat(count) {
                        if (j + 1 < all.size) decodeDtc(all[j], all[j + 1])?.let(codes::add)
                        j += 2
                    }
                    i = j
                } else i++
            }
        } else {
            for (b in lines) {
                if (b.isEmpty() || b[0] != header) continue
                var j = 1
                while (j + 1 < b.size) {
                    decodeDtc(b[j], b[j + 1])?.let(codes::add)
                    j += 2
                }
            }
        }
        return codes.distinct()
    }

    fun decodeDtc(a: Int, b: Int): String? {
        if (a == 0 && b == 0) return null
        val letter = "PCBU"[(a shr 6) and 3]
        return "%c%d%X%02X".format(letter, (a shr 4) and 3, a and 0xF, b)
    }

    fun decodeMonitorStatus(b: IntArray): MonitorStatus {
        var available = 0
        var incomplete = 0
        for (k in 0..2) if ((b[1] and (1 shl k)) != 0) {
            available++
            if ((b[1] and (1 shl (k + 4))) != 0) incomplete++
        }
        for (k in 0..7) if ((b[2] and (1 shl k)) != 0) {
            available++
            if ((b[3] and (1 shl k)) != 0) incomplete++
        }
        return MonitorStatus(
            milOn = (b[0] and 0x80) != 0,
            dtcCount = b[0] and 0x7F,
            monitorsAvailable = available,
            monitorsIncomplete = incomplete,
            compressionIgnition = (b[1] and 0x08) != 0,
        )
    }
}

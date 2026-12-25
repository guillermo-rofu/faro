package cl.faro.obd

import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Simula un ELM327 conectado a un auto (Hyundai Accent 1.6, 2014) para probar la app sin hardware.
 * El tiempo corre [timeScale] veces más rápido para ver el calentamiento y un ciclo de manejo en pocos minutos.
 */
class SimulatedTransport(
    val scenario: Scenario,
    private val timeScale: Double = 6.0,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val latencyMs: Long = 15,
    seed: Int = 7,
    /** true = se comporta como un OBDLink MX+ (chip STN); false = como un clon ELM327 (KW905). */
    private val stn: Boolean = true,
) : ObdTransport {

    enum class Scenario(val label: String, val description: String) {
        HEALTHY("Auto sano", "Todos los parámetros dentro de rango."),
        VACUUM_LEAK("Toma de aire", "Mezcla pobre en ralentí que mejora con carga. Código P0171."),
        THERMOSTAT_OPEN("Termostato pegado abierto", "El motor nunca llega a temperatura. Código pendiente P0128."),
        WEAK_ALTERNATOR("Alternador débil", "Voltaje de carga bajo, sin check engine."),
        CATALYST("Catalizador agotado", "Sonda trasera copia a la delantera. Código P0420."),
        MISFIRE("Falla de encendido", "Ralentí inestable en el cilindro 2. Código P0302."),
    }

    override val description = "Simulador · ${scenario.label}"
    override val isSimulated = true

    private val rnd = Random(seed)
    private var startMs = 0L
    private val supported = setOf(
        0x01, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11,
        0x14, 0x15, 0x1F, 0x21, 0x2F, 0x31, 0x33, 0x42, 0x46,
        0x03, 0x30, 0x49, 0x4A, 0x4E,
    )
    private val vin = "KMHCT41BAEU123456"
    private val displacement = 1.6
    private val ambient = 18.0

    override suspend fun connect() {
        startMs = clock()
        delay(latencyMs * 10)
    }

    override fun close() {}

    // ---------- Módulos simulados (para probar el escaneo de módulos) ----------
    private class SimEcu(val name: String?, val kwp: Boolean, val dtcs: MutableList<IntArray>)
    private val ecus: Map<Int, SimEcu> by lazy {
        mapOf(
            0x7E0 to SimEcu("ENGINE CONTROL", false, if (scenario == Scenario.MISFIRE) mutableListOf(intArrayOf(0x03, 0x02, 0x00, 0x09)) else mutableListOf()),
            0x7E1 to SimEcu(null, true, mutableListOf(intArrayOf(0x07, 0x30, 0xE0))),                     // P0730 (KWP)
            0x760 to SimEcu("ABS/ESP", false, mutableListOf(intArrayOf(0x40, 0x35, 0x1C, 0x09))),         // C0035-1C activo
            0x770 to SimEcu("SRS AIRBAG", false, mutableListOf(intArrayOf(0xC1, 0x55, 0x87, 0x08))),       // U0155-87 confirmado
            0x740 to SimEcu(null, false, mutableListOf(intArrayOf(0x9A, 0x2F, 0x13, 0x04))),              // B1A2F-13 pendiente
        )
    }
    private var header = 0x7DF

    private fun physical(cmd: String): String {
        val ecu = ecus[header] ?: return "NO DATA\r\r"
        return when {
            cmd == "3E00" -> "7E 00\r\r"
            cmd.startsWith("22F1") -> {
                val did = cmd.substring(2).toInt(16)
                val txt = when (did) { 0xF197 -> ecu.name; 0xF187 -> "SIM-%03X-001".format(header); 0xF190 -> vin.takeIf { header == 0x7E0 || header == 0x760 }; else -> null }
                if (txt == null) "7F 22 31\r\r" else "62 %02X %02X %s\r\r".format(did shr 8, did and 0xFF, hex(*txt.map { it.code }.toIntArray()))
            }
            cmd == "22F4A6" && header == 0x7E0 -> "62 F4 A6 00 1B D2 AD\r\r"   // 182.340,5 km
            cmd == "1902FF" -> if (ecu.kwp) "7F 19 11\r\r" else "59 02 FF " + ecu.dtcs.joinToString(" ") { hex(*it) } + "\r\r"
            cmd == "1802FF00" -> if (!ecu.kwp) "7F 18 11\r\r" else "58 %02X ".format(ecu.dtcs.size) + ecu.dtcs.joinToString(" ") { hex(*it) } + "\r\r"
            cmd == "14FFFFFF" || cmd == "14FF00" -> { ecu.dtcs.clear(); "54\r\r" }
            cmd == "03" && header == 0x7E0 -> dtcResponse(0x43, storedDtcs())
            cmd == "07" && header == 0x7E0 -> dtcResponse(0x47, pendingDtcs())
            else -> "7F %s 11\r\r".format(cmd.take(2))
        }
    }

    /** Varios PIDs en un pedido (como un OBDLink): "010C0D05" → "41 0C .. 0D .. 05 .." */
    private fun multiPid(cmd: String): String {
        val pids = cmd.drop(2).chunked(2).map { it.toInt(16) }
        val parts = pids.mapNotNull { pid ->
            val r = mode01(pid)
            val b = ElmParser.allBytes(r)
            if (b.size >= 2 && b[0] == 0x41 && b[1] == pid) hex(*b.copyOfRange(1, b.size)) else null
        }
        return if (parts.isEmpty()) "NO DATA\r\r" else "41 " + parts.joinToString(" ") + "\r\r"
    }

    override suspend fun send(command: String, timeoutMs: Long): String {
        if (latencyMs > 0) delay(latencyMs)
        val cmd = command.trim().uppercase().replace(" ", "")
        if (cmd.startsWith("ATSH")) { header = cmd.drop(4).toIntOrNull(16) ?: 0x7DF; return "OK\r\r" }
        if (header != 0x7DF && !cmd.startsWith("AT") && !cmd.startsWith("ST")) return physical(cmd)
        return when {
            cmd == "ATZ" -> "ELM327 v1.5\r\r"
            cmd == "STI" -> if (stn) "STN2255 v5.10.3\r\r" else "?\r\r"
            cmd == "STDI" -> if (stn) "OBDLink MX+ r1.2\r\r" else "?\r\r"
            cmd == "0800" -> "48 00 80 00 00 00\r\r"
            cmd == "0801" -> "48 01\r\r"
            cmd == "04" -> { ecus[0x7E0]?.dtcs?.clear(); "44\r\r" }
            cmd.length > 4 && cmd.length % 2 == 0 && cmd.startsWith("01") -> multiPid(cmd)
            cmd == "ATDP" -> "ISO 15765-4 (CAN 11/500)\r\r"
            cmd == "ATDPN" -> "A6\r\r"
            cmd == "ATRV" -> "%.1fV\r\r".format(java.util.Locale.US, state().voltage)
            cmd.startsWith("AT") -> "OK\r\r"
            cmd == "0902" -> vinResponse()
            cmd == "03" -> dtcResponse(0x43, storedDtcs())
            cmd == "07" -> dtcResponse(0x47, pendingDtcs())
            cmd == "0A" -> dtcResponse(0x4A, storedDtcs())
            cmd == "0904" -> asciiInfo(0x04, "SIMCAL-HY-14A001", 16)
            cmd == "0906" -> "49 06 01 1A 2B 3C 4D\r\r"
            cmd == "090A" -> asciiInfo(0x0A, "ECM-EngineControl", 20)
            cmd.length == 4 && cmd.startsWith("06") -> mode06(cmd.substring(2).toInt(16))
            cmd.length == 4 && cmd.startsWith("01") -> mode01(cmd.substring(2).toInt(16))
            else -> "?\r\r"
        }
    }

    // ---------- Modelo físico simplificado ----------

    private data class EngineState(
        val simT: Double, val rpm: Double, val speed: Double, val load: Double, val throttle: Double,
        val coolant: Double, val map: Double, val maf: Double, val stft: Double, val ltft: Double,
        val timing: Double, val iat: Double, val voltage: Double, val o2up: Double, val o2down: Double,
    )

    private fun noise(amp: Double) = (rnd.nextDouble() * 2 - 1) * amp

    private fun state(): EngineState {
        val simT = (clock() - startMs) / 1000.0 * timeScale
        // Ciclo: 120 s de ralentí en frío y luego bucles de 240 s (ralentí, aceleración, crucero, frenado, ralentí)
        val phaseT = if (simT < 120) -1.0 else (simT - 120) % 240
        val speed: Double
        val throttle: Double
        when {
            phaseT < 0 || phaseT < 60 -> { speed = 0.0; throttle = 0.0 }
            phaseT < 90 -> { speed = (phaseT - 60) / 30 * 80; throttle = 45.0 }
            phaseT < 180 -> { speed = 80 + noise(4.0); throttle = 18 + noise(3.0) }
            phaseT < 210 -> { speed = 80 - (phaseT - 180) / 30 * 80; throttle = 0.0 }
            else -> { speed = 0.0; throttle = 0.0 }
        }
        val idle = speed < 2
        val accel = phaseT in 60.0..90.0

        val thermostatTarget = if (scenario == Scenario.THERMOSTAT_OPEN) 66.0 - speed * 0.06 else 89.0
        val coolant = thermostatTarget - (thermostatTarget - ambient) * exp(-simT / 260) + noise(0.4)
        val warm = coolant > 60

        val idleRpm = when (scenario) {
            Scenario.VACUUM_LEAK -> 880.0
            else -> if (coolant < 50) 1050.0 else 760.0
        }
        var rpm = if (idle) idleRpm + noise(15.0) else 900 + speed * 26 + (if (accel) 600 else 0) + noise(30.0)
        if (scenario == Scenario.MISFIRE && idle) rpm += noise(70.0) - if (rnd.nextDouble() < 0.25) 90 else 0
        val load = when {
            idle -> 22 + noise(2.0)
            accel -> 78 + noise(5.0)
            else -> 42 + noise(4.0)
        }
        val map = when {
            idle -> (if (scenario == Scenario.VACUUM_LEAK) 39.0 else 31.0) + noise(1.5)
            accel -> 88 + noise(3.0)
            else -> 52 + noise(3.0)
        }
        val maf = max(0.8, displacement * (rpm / 120.0) * 1.18 * (load / 100.0) * 0.95 + noise(0.15))

        var stft = noise(3.0)
        var ltft = 2.0 + noise(0.5)
        if (scenario == Scenario.VACUUM_LEAK && warm) {
            if (idle) { stft = 6 + noise(3.0); ltft = 13 + noise(0.6) } else { stft = 1 + noise(3.0); ltft = 4 + noise(0.6) }
        }
        if (!warm) stft = 0.0

        val timing = if (idle) 10 + noise(2.0) else 26 - (load - 40) * 0.2 + noise(2.0)
        val iat = ambient + (if (idle) 12.0 else 5.0) + noise(0.8)

        val voltage = when (scenario) {
            Scenario.WEAK_ALTERNATOR -> 12.75 - min(simT, 900.0) / 900 * 0.35 + noise(0.05)
            else -> 14.15 + noise(0.05)
        }

        // Sonda delantera: oscila rica/pobre en lazo cerrado
        // oscila rica/pobre ~1,5 veces por segundo real (depende del tiempo, no de cuántas veces se consulte)
        val o2up = if (!warm) 0.45 + noise(0.05) else {
            val realS = (clock() - startMs) / 1000.0
            if ((realS * 3).toInt() % 2 == 0) 0.12 + rnd.nextDouble() * 0.15 else 0.68 + rnd.nextDouble() * 0.17
        }
        val o2down = if (scenario == Scenario.CATALYST && warm) 0.45 + (o2up - 0.45) * 0.85 + noise(0.03)
        else 0.66 + noise(0.02)

        return EngineState(simT, rpm, speed, load, throttle, coolant, map, maf, stft, ltft, timing, iat, voltage, o2up, o2down)
    }

    private fun storedDtcs(): List<String> = when (scenario) {
        Scenario.VACUUM_LEAK -> listOf("P0171")
        Scenario.CATALYST -> listOf("P0420")
        Scenario.MISFIRE -> listOf("P0302")
        else -> emptyList()
    }

    private fun pendingDtcs(): List<String> = when (scenario) {
        Scenario.THERMOSTAT_OPEN -> listOf("P0128")
        Scenario.MISFIRE -> listOf("P0300")
        else -> emptyList()
    }

    // ---------- Codificación de respuestas ----------

    private fun hex(vararg bytes: Int) = bytes.joinToString(" ") { "%02X".format(it and 0xFF) }

    private fun clamp8(v: Double) = v.roundToInt().coerceIn(0, 255)

    private fun mode01(pid: Int): String {
        if (pid % 0x20 == 0) return supportMask(pid)
        if (pid !in supported) return "NO DATA\r\r"
        val s = state()
        val data: IntArray = when (pid) {
            0x01 -> {
                val mil = storedDtcs().isNotEmpty()
                intArrayOf((if (mil) 0x80 else 0) or storedDtcs().size, 0x07, 0xE5, 0x00)
            }
            0x04 -> intArrayOf(clamp8(s.load * 255 / 100))
            0x05 -> intArrayOf(clamp8(s.coolant + 40))
            0x06 -> intArrayOf(clamp8(s.stft * 128 / 100 + 128))
            0x07 -> intArrayOf(clamp8(s.ltft * 128 / 100 + 128))
            0x0B -> intArrayOf(clamp8(s.map))
            0x0C -> { val v = (s.rpm * 4).roundToInt().coerceIn(0, 65535); intArrayOf(v shr 8, v and 0xFF) }
            0x0D -> intArrayOf(clamp8(s.speed))
            0x0E -> intArrayOf(clamp8((s.timing + 64) * 2))
            0x0F -> intArrayOf(clamp8(s.iat + 40))
            0x10 -> { val v = (s.maf * 100).roundToInt().coerceIn(0, 65535); intArrayOf(v shr 8, v and 0xFF) }
            0x11 -> intArrayOf(clamp8(s.throttle * 255 / 100))
            0x14 -> intArrayOf(clamp8(s.o2up * 200), 0x80)
            0x15 -> intArrayOf(clamp8(s.o2down * 200), 0xFF)
            0x1F -> { val v = s.simT.roundToInt().coerceIn(0, 65535); intArrayOf(v shr 8, v and 0xFF) }
            0x21 -> { val v = if (storedDtcs().isNotEmpty()) 120 else 0; intArrayOf(v shr 8, v and 0xFF) }
            0x2F -> intArrayOf(clamp8((62 - s.simT / 600) * 255 / 100))
            0x31 -> intArrayOf(3400 shr 8, 3400 and 0xFF)
            0x33 -> intArrayOf(95)
            0x42 -> { val v = (s.voltage * 1000).roundToInt(); intArrayOf(v shr 8, v and 0xFF) }
            0x46 -> intArrayOf(clamp8(ambient + 40))
            0x03 -> intArrayOf(if (s.coolant < 60) 1 else if (s.throttle < 1 && s.speed > 5) 4 else 2, 0)
            0x30 -> intArrayOf(40)
            0x49 -> intArrayOf(clamp8((15 + s.throttle * 0.7) * 255 / 100))
            0x4A -> intArrayOf(clamp8((7 + s.throttle * 0.35) * 255 / 100))
            0x4E -> intArrayOf(2400 shr 8, 2400 and 0xFF)
            else -> return "NO DATA\r\r"
        }
        return "41 %02X %s\r\r".format(pid, hex(*data))
    }

    private fun supportMask(base: Int): String {
        val bytes = IntArray(4)
        for (p in supported) {
            val idx = p - base - 1
            if (idx in 0..31) bytes[idx / 8] = bytes[idx / 8] or (1 shl (7 - idx % 8))
        }
        if (supported.any { it > base + 0x20 }) bytes[3] = bytes[3] or 0x01
        if (bytes.all { it == 0 }) return "NO DATA\r\r"
        return "41 %02X %s\r\r".format(base, hex(*bytes))
    }

    private fun asciiInfo(type: Int, text: String, len: Int): String {
        val payload = listOf(0x49, type, 0x01) + text.padEnd(len, '\u0000').map { it.code }
        return payload.chunked(7).mapIndexed { i, c -> "$i: ${hex(*c.toIntArray())}" }.joinToString("\r", prefix = "%03X\r".format(payload.size)) + "\r\r"
    }

    /** Modo 06: catalizador, sonda O2 y fallas de encendido por cilindro (con un resultado malo según el escenario). */
    private fun mode06(mid: Int): String {
        val records = mapOf(
            0x01 to listOf(intArrayOf(0x01, 0x01, 0x0B, 0x01, 0xC2, 0x00, 0x00, 0x02, 0x58)),   // umbral 450 mV
            0x21 to listOf(intArrayOf(0x21, 0x80, 0x01, 0x00, if (scenario == Scenario.CATALYST) 0xD0 else 0x40, 0x00, 0x00, 0x00, 0x99)),
            0xA2 to listOf(intArrayOf(0xA2, 0x0B, 0x24, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1E)),
            0xA3 to listOf(intArrayOf(0xA3, 0x0B, 0x24, 0x00, if (scenario == Scenario.MISFIRE) 0x42 else 0x01, 0x00, 0x00, 0x00, 0x1E)),
            0xA4 to listOf(intArrayOf(0xA4, 0x0B, 0x24, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1E)),
            0xA5 to listOf(intArrayOf(0xA5, 0x0B, 0x24, 0x00, 0x02, 0x00, 0x00, 0x00, 0x1E)),
        )
        if (mid % 0x20 == 0) {
            val bytes = IntArray(4)
            for (m in records.keys) {
                val idx = m - mid - 1
                if (idx in 0..31) bytes[idx / 8] = bytes[idx / 8] or (1 shl (7 - idx % 8))
            }
            if (records.keys.any { it > mid + 0x20 }) bytes[3] = bytes[3] or 0x01
            if (bytes.all { it == 0 }) return "NO DATA\r\r"
            return "46 %02X %s\r\r".format(mid, hex(*bytes))
        }
        val recs = records[mid] ?: return "NO DATA\r\r"
        return "46 " + recs.joinToString(" ") { hex(*it) } + "\r\r"
    }

    private fun vinResponse(): String {
        val payload = listOf(0x49, 0x02, 0x01) + vin.map { it.code }
        val f0 = payload.take(6)
        val f1 = payload.drop(6).take(7)
        val f2 = payload.drop(13).take(7)
        return "014\r0: ${hex(*f0.toIntArray())}\r1: ${hex(*f1.toIntArray())}\r2: ${hex(*f2.toIntArray())}\r\r"
    }

    private fun dtcResponse(header: Int, codes: List<String>): String {
        val bytes = mutableListOf(header, codes.size)
        for (c in codes) {
            val type = "PCBU".indexOf(c[0])
            val a = (type shl 6) or (c[1].digitToInt() shl 4) or c[2].digitToInt(16)
            bytes += a
            bytes += c.substring(3, 5).toInt(16)
        }
        return hex(*bytes.toIntArray()) + "\r\r"
    }
}

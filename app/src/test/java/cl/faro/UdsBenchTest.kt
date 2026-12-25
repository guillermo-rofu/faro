package cl.faro

import cl.faro.obd.EcuModule
import cl.faro.obd.Elm327
import cl.faro.obd.ElmParser
import cl.faro.obd.ModuleDtc
import cl.faro.obd.ObdTransport
import cl.faro.obd.Uds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Banco de pruebas UDS: un "auto virtual" que se comporta como un adaptador ELM327 conectado a varios
 * computadores que hablan ISO 14229 (el mismo protocolo que implementa python-udsoncan).
 * Reproduce lo que pasa en un auto real: respuestas largas en varias tramas con bytes de relleno,
 * módulos que piden "espere" (7F xx 78), módulos antiguos KWP2000, VIN distintos y datos de historia.
 * Corre en cada compilación de GitHub, así que un cambio que rompa la lectura se detecta antes de llegar al auto.
 */
class VirtualCar : ObdTransport {
    override val description = "Banco UDS"

    class Ecu(
        val dids: Map<Int, IntArray> = emptyMap(),
        val dtcs: List<IntArray> = emptyList(),       // 4 bytes: código×3 + estado
        val mask: Int = 0xFF,
        val kwp: Boolean = false,
        val extended: Map<Pair<String, Int>, IntArray> = emptyMap(),   // (código hex, registro) → datos
        val snapshots: Map<String, IntArray> = emptyMap(),             // código hex → registro completo
        val slow: Boolean = false,                                      // contesta "espere" antes de los códigos
        val local: Map<String, IntArray> = emptyMap(),                  // servicio 21 (datos de fábrica): PID → datos
    )

    val ecus = mutableMapOf<Int, Ecu>()
    val sent = mutableListOf<String>()
    private var header = 0x7DF
    private var queued: String? = null

    override suspend fun connect() {}
    override fun close() {}

    override suspend fun send(command: String, timeoutMs: Long): String {
        val cmd = command.trim().uppercase().replace(" ", "")
        sent += cmd
        if (cmd.isEmpty()) return queued?.also { queued = null } ?: "NO DATA\r\r"
        if (cmd.startsWith("ATSH")) { header = cmd.drop(4).toInt(16); return "OK\r\r" }
        if (cmd.startsWith("AT") || cmd.startsWith("ST")) return "OK\r\r"
        val ecu = ecus[header] ?: return "NO DATA\r\r"
        val req = IntArray(cmd.length / 2) { cmd.substring(it * 2, it * 2 + 2).toInt(16) }
        val reply = answer(ecu, req, cmd) ?: return "NO DATA\r\r"
        if (ecu.slow && req[0] == 0x19 && req.getOrNull(1) == 0x02) {
            queued = frame(reply)
            return frame(intArrayOf(0x7F, 0x19, 0x78))
        }
        return frame(reply)
    }

    private fun answer(e: Ecu, r: IntArray, cmd: String): IntArray? = when {
        r[0] == 0x3E -> intArrayOf(0x7E, 0x00)
        r[0] == 0x21 -> e.local["%02X".format(r[1])]?.let { intArrayOf(0x61, r[1]) + it } ?: intArrayOf(0x7F, 0x21, 0x12)
        r[0] == 0x22 -> {
            val did = (r[1] shl 8) or r[2]
            e.dids[did]?.let { intArrayOf(0x62, r[1], r[2]) + it } ?: intArrayOf(0x7F, 0x22, 0x31)
        }
        r[0] == 0x19 && e.kwp -> intArrayOf(0x7F, 0x19, 0x11)
        r[0] == 0x19 && r[1] == 0x02 -> intArrayOf(0x59, 0x02, e.mask) + e.dtcs.flatMap { it.toList() }
        r[0] == 0x19 && r[1] == 0x06 -> {
            val code = cmd.substring(4, 10)
            val d = e.dtcs.firstOrNull { "%02X%02X%02X".format(it[0], it[1], it[2]) == code }
            val data = e.extended[code to r[5]]
            if (d == null || data == null) intArrayOf(0x7F, 0x19, 0x31) else intArrayOf(0x59, 0x06) + d + intArrayOf(r[5]) + data
        }
        r[0] == 0x19 && r[1] == 0x04 -> {
            val code = cmd.substring(4, 10)
            val d = e.dtcs.firstOrNull { "%02X%02X%02X".format(it[0], it[1], it[2]) == code }
            val snap = e.snapshots[code]
            if (d == null || snap == null) intArrayOf(0x7F, 0x19, 0x31) else intArrayOf(0x59, 0x04) + d + snap
        }
        r[0] == 0x18 && e.kwp -> intArrayOf(0x58, e.dtcs.size) + e.dtcs.flatMap { listOf(it[0], it[1], it[2]) }
        r[0] == 0x18 -> intArrayOf(0x7F, 0x18, 0x11)
        else -> intArrayOf(0x7F, r[0], 0x11)
    }

    /** Como lo imprime un ELM327 con encabezados apagados: una línea, o largo + tramas numeradas con relleno AA. */
    private fun frame(p: IntArray): String {
        fun hex(b: List<Int>) = b.joinToString(" ") { "%02X".format(it) }
        if (p.size <= 7) return hex(p.toList()) + "\r\r"
        val sb = StringBuilder("%03X\r".format(p.size))
        sb.append("0: ").append(hex(p.take(6).toList())).append("\r")
        var rest = p.drop(6)
        var n = 1
        while (rest.isNotEmpty()) {
            val chunk = rest.take(7)
            sb.append("%X: ".format(n and 0xF)).append(hex(chunk + List(7 - chunk.size) { 0xAA })).append("\r")
            rest = rest.drop(7); n++
        }
        return sb.append("\r").toString()
    }

    companion object {
        const val CAR_VIN = "MMBGUKS10FH001234"
        const val OTHER_VIN = "MMBGUKS10DH009876"
        fun ascii(s: String) = s.map { it.code }.toIntArray()

        /** Un auto con motor, ABS, tablero (con VIN de otro auto), airbag sin VIN y una caja KWP2000. */
        fun typical() = VirtualCar().apply {
            ecus[0x7E0] = Ecu(
                dids = mapOf(0xF190 to ascii(CAR_VIN), 0xF187 to ascii("1860B123"), 0xF18A to ascii("DENSO")),
                dtcs = listOf(intArrayOf(0x03, 0x02, 0x00, 0x0B)),            // P0302: activo, falló hoy, confirmado
                slow = true,
                extended = mapOf(("030200" to 1) to intArrayOf(5), ("030200" to 2) to intArrayOf(0)),
                snapshots = mapOf(
                    "030200" to intArrayOf(
                        0x01, 0x04,
                        0xF4, 0x0C, 0x0D, 0x48,        // 850 rpm
                        0xF4, 0x05, 0x84,              // 92 °C
                        0xF4, 0x0D, 0x00,              // 0 km/h
                        0x12, 0x34, 0x01, 0x02,        // dato propio de la marca: aquí se detiene
                    ),
                ),
            )
            ecus[0x760] = Ecu(
                dids = mapOf(0xF190 to ascii(CAR_VIN), 0xF197 to ascii("ABS ESP")),
                dtcs = listOf(
                    intArrayOf(0x40, 0x35, 0x1C, 0x2A),     // C0035-1C intermitente
                    intArrayOf(0x40, 0x40, 0x00, 0x28),     // C0040 guardado
                    intArrayOf(0x40, 0x45, 0x00, 0x28),     // C0045 guardado → 15 bytes = 3 tramas con 5 de relleno
                ),
            )
            ecus[0x720] = Ecu(dids = mapOf(0xF190 to ascii(OTHER_VIN), 0xF197 to ascii("COMBINATION METER")))
            ecus[0x770] = Ecu(
                dids = mapOf(0xF190 to IntArray(17)),
                dtcs = listOf(intArrayOf(0x9A, 0x2F, 0x13, 0x04)),   // B1A2F-13 en observación
                mask = 0x0D,                                          // no informa el bit "falló en este encendido"
            )
            ecus[0x7E1] = Ecu(kwp = true, dtcs = listOf(intArrayOf(0x07, 0x30, 0xE0)))
        }
    }
}

class UdsBenchTest {
    private val car = VirtualCar.typical()
    private val modules: List<EcuModule> by lazy { runBlocking { Elm327(car).scanModules() } }
    private fun m(id: Int) = modules.first { it.requestId == id }

    @Test fun encuentraTodosLosModulos() = assertEquals(setOf(0x7E0, 0x7E1, 0x760, 0x720, 0x770), modules.map { it.requestId }.toSet())

    @Test fun recortaElRellenoDeLasRespuestasLargas() {
        assertEquals(listOf("C0035-1C", "C0040", "C0045"), m(0x760).dtcs!!.map { it.full })
        val raw = "00F\r0: 59 02 FF 40 35 1C\r1: 2A 40 40 00 28 40 45\r2: 00 28 AA AA AA AA AA\r\r"
        assertEquals(15, ElmParser.allBytes(raw).size)
    }

    @Test fun esperaAlModuloQuePideTiempo() = assertEquals(listOf("P0302"), m(0x7E0).dtcs!!.map { it.full })

    @Test fun leeModulosKwp2000() {
        assertEquals("KWP2000", m(0x7E1).protocol)
        assertEquals(listOf("P0730"), m(0x7E1).dtcs!!.map { it.code })
    }

    @Test fun historiaDelCodigo() {
        val h = m(0x7E0).dtcs!!.first().history
        assertNotNull(h)
        assertEquals(5, h!!.occurrences)
        assertEquals(listOf("revoluciones" to "850 rpm", "temperatura del motor" to "92 °C", "velocidad" to "0 km/h"), h.snapshot)
        assertTrue(h.lines().first().contains("5 veces"))
    }

    @Test fun estadoDetallado() {
        val engine = m(0x7E0).dtcs!!.first()
        assertEquals("Activo ahora", engine.statusLabel)
        val abs = m(0x760).dtcs!!
        assertEquals("Intermitente", abs[0].statusLabel)
        assertTrue(abs[0].statusLines.first().contains("va y viene"))
        assertEquals("Guardado", abs[1].statusLabel)
        val srs = m(0x770).dtcs!!.first()
        assertEquals("En observación", srs.statusLabel)
        assertFalse(srs.failedThisCycle)                // el módulo no informa ese bit: no se inventa
    }

    @Test fun identidadDeModulosYVinDistinto() {
        assertEquals(VirtualCar.CAR_VIN, m(0x7E0).vin)
        assertEquals("DENSO", m(0x7E0).supplier)
        assertEquals("", m(0x770).vin)                 // responde, pero lo tiene vacío
        val check = Uds.vinCheck(modules, VirtualCar.CAR_VIN)
        assertEquals(listOf(0x720), check.mismatched.map { it.requestId })
        assertEquals(listOf(0x770), check.blank.map { it.requestId })
        assertTrue(check.summary().contains("otro VIN"))
        // sin VIN del auto, usa el del motor como referencia
        assertEquals(VirtualCar.CAR_VIN, Uds.vinCheck(modules, null).reference)
    }

    @Test fun soloLee() {
        modules.size
        val writes = car.sent.filter { !it.startsWith("AT") && it.isNotEmpty() }.map { it.take(2) }.toSet() -
            setOf("3E", "22", "19", "18", "03", "07")
        assertTrue("Faro envió servicios que no son de lectura: $writes", writes.isEmpty())
    }

    @Test fun bytesDelCodigo() {
        fun b(code: String, ftb: Int) = Uds.dtcBytes(ModuleDtc(code, ftb, 0x08))!!.toList()
        assertEquals(listOf(0x03, 0x02, 0x00), b("P0302", 0))
        assertEquals(listOf(0x40, 0x35, 0x1C), b("C0035", 0x1C))
        assertEquals(listOf(0xC1, 0x55, 0x87), b("U0155", 0x87))
        assertEquals(listOf(0x9A, 0x2F, 0x13), b("B1A2F", 0x13))
    }

    @Test fun sinVinEnNingunModulo() {
        val check = Uds.vinCheck(listOf(EcuModule(0x7E0, 0x7E8, null, null, null, "UDS", emptyList())), null)
        assertNull(check.reference)
        assertTrue(check.summary().startsWith("Ningún"))
    }
}

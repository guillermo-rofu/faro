package cl.faro

import cl.faro.obd.Elm327
import cl.faro.obd.Uds
import cl.faro.obd.Vag
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grupo VW: direcciones de respuesta (+0x6A) y lista de instalación del gateway. */
class VagTest {
    private fun bitmap(nodes: Set<Int>) = IntArray(32).also { b -> nodes.forEach { n -> b[n / 8] = b[n / 8] or (1 shl (n % 8)) } }

    private fun golf(withGateway: Boolean = true) = VirtualCar().apply {
        if (withGateway) ecus[0x710] = VirtualCar.Ecu(
            dids = mapOf(
                Vag.DID_PRESENT to bitmap(setOf(0x10, 0x13, 0x15, 0x76)),
                Vag.DID_CODED to bitmap(setOf(0x10, 0x13, 0x14, 0x15, 0x76)),   // espera el tablero (0x14) y no responde
                Vag.DID_FAULTS to bitmap(setOf(0x13)),
                0xF197 to VirtualCar.ascii("GATEWAY"),
            ),
        )
        ecus[0x713] = VirtualCar.Ecu(dids = mapOf(0xF197 to VirtualCar.ascii("BRAKES")), dtcs = listOf(intArrayOf(0x40, 0x35, 0x1C, 0x09)))
        ecus[0x715] = VirtualCar.Ecu(dids = mapOf(0xF197 to VirtualCar.ascii("AIRBAG")))
        ecus[0x7E0] = VirtualCar.Ecu(dids = mapOf(0xF197 to VirtualCar.ascii("ENGINE")))
    }

    @Test fun conGateway() {
        val car = golf()
        val elm = Elm327(car)
        val modules = runBlocking { elm.scanModules(vag = true) }
        assertEquals(setOf(0x710, 0x713, 0x715, 0x7E0), modules.map { it.requestId }.toSet())
        assertEquals(0x77D, modules.first { it.requestId == 0x713 }.responseId)        // 0x713 + 0x6A
        assertTrue("ATCRA77D" in car.sent)
        val g = elm.lastGateway!!
        assertEquals(setOf(0x14), g.missing)
        assertEquals(setOf(0x13), g.faults)
        assertTrue(g.summary().contains("No responden: 714"))
        // preguntó solo a los módulos que el gateway conoce, no a las ~150 direcciones
        assertTrue(car.sent.count { it == "3E00" } <= 8)
    }

    @Test fun sinGatewayRecorreTodoConLaReglaVag() {
        val car = golf(withGateway = false)
        val elm = Elm327(car)
        val modules = runBlocking { elm.scanModules(vag = true) }
        assertNull(elm.lastGateway)
        assertEquals(setOf(0x713, 0x715, 0x7E0), modules.map { it.requestId }.toSet())
    }

    @Test fun reglas() {
        assertEquals(0x77A, Vag.responseFor(0x710))
        assertEquals(0x7E8, Vag.responseFor(0x7E0))
        assertEquals(0x7E0, Vag.requestFor(0x76))
        assertEquals(0x713, Vag.requestFor(0x13))
        assertNull(Vag.requestFor(0x05))           // solo existe en 29 bits
        assertNull(Vag.requestFor(0xA0))           // su respuesta no cabe en 11 bits
        assertTrue(Vag.isVag("VOLKSWAGEN", null))
        assertTrue(Vag.isVag("", "WAUZZZ8V0FA000001"))
        assertFalse(Vag.isVag("MITSUBISHI", "MMBGUKS10FH001234"))
        val t256 = intArrayOf(0x62, 0x2A, 0x26) + IntArray(256).also { it[0x13] = 1; it[0x76] = 2 }
        assertEquals(setOf(0x13, 0x76), Vag.parseNodeTable(t256, Vag.DID_PRESENT))
        assertNull(Vag.parseNodeTable(intArrayOf(0x62, 0x2A, 0x26, 1, 2, 3), Vag.DID_PRESENT))
        assertNull(Vag.parseNodeTable(intArrayOf(0x7F, 0x22, 0x31), Vag.DID_PRESENT))
        Uds.code(0x40, 0x35)   // sin efectos: asegura que Uds sigue cargando
    }
}

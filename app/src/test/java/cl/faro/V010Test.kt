package cl.faro

import cl.faro.obd.Elm327
import cl.faro.obd.ElmParser
import cl.faro.obd.Sensor
import cl.faro.obd.SimulatedTransport
import cl.faro.obd.Uds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdLinkTest {

    @Test fun variosPidsEnUnPedido() {
        val raw = "00C\r0: 41 0C 1A F8 0D 32\r1: 05 7B 0B 21 00 00 00\r\r"
        val m = ElmParser.parseMultiPid(raw, mapOf(0x0C to 2, 0x0D to 1, 0x05 to 1, 0x0B to 1))
        assertEquals(4, m.size)
        assertEquals(listOf(0x1A, 0xF8), m[0x0C]!!.toList())
        assertEquals(0x7B, m[0x05]!![0])
        // PID desconocido en medio: se detiene sin desalinearse
        val partial = ElmParser.parseMultiPid("41 0C 1A F8 99 01 0D 32", mapOf(0x0C to 2, 0x0D to 1))
        assertEquals(setOf(0x0C), partial.keys)
    }

    @Test fun detectaOBDLinkYLeeMasRapido(): Unit = runBlocking {
        val mx = Elm327(SimulatedTransport(SimulatedTransport.Scenario.HEALTHY, latencyMs = 0)).also { it.initialize() }
        assertTrue(mx.isStn)
        assertEquals("OBDLink MX+", mx.adapterName)
        assertTrue(mx.canBatch)
        val sensors = listOf(Sensor.RPM, Sensor.SPEED, Sensor.COOLANT_TEMP, Sensor.MAP, Sensor.ENGINE_LOAD, Sensor.THROTTLE, Sensor.INTAKE_TEMP, Sensor.BATTERY_VOLTAGE)
        val got = mx.readMany(sensors)
        assertEquals(sensors.toSet(), got.keys)

        val clone = Elm327(SimulatedTransport(SimulatedTransport.Scenario.HEALTHY, latencyMs = 0, stn = false)).also { it.initialize() }
        assertFalse(clone.isStn)
        assertFalse(clone.canBatch)
        assertEquals("el clon lee uno por uno y llega a lo mismo", sensors.toSet(), clone.readMany(sensors).keys)
    }

    @Test fun codigosUdsYKwp() {
        val uds = ElmParser.allBytes("59 02 FF 40 35 1C 09 C1 55 87 08 9A 2F 13 04")
        val d = Uds.parseUdsDtcs(uds)
        assertEquals(listOf("C0035-1C", "U0155-87", "B1A2F-13"), d.map { it.full })
        assertEquals("Activo ahora", d[0].statusLabel)
        assertEquals("Guardado", d[1].statusLabel)
        assertEquals("En observación", d[2].statusLabel)
        assertTrue(d[1].description.contains("tablero"))
        assertTrue(d[0].description.contains("Voltaje fuera de rango"))
        assertTrue(d[2].description.contains("fabricante") && d[2].description.contains("Circuito abierto"))
        val kwp = Uds.parseKwpDtcs(ElmParser.allBytes("58 01 07 30 E0"))
        assertEquals("P0730", kwp.single().code)
        assertTrue(Uds.positive(ElmParser.allBytes("7F 19 78 59 02 FF"), 0x19))
        assertFalse("NRC 7E no es respuesta positiva de 3E", Uds.positive(ElmParser.allBytes("7F 3E 7E"), 0x3E))
        assertEquals(0x11, Uds.negative(ElmParser.allBytes("7F 19 11"), 0x19))
        assertEquals("ABS/ESP", Uds.parseDidAscii(ElmParser.allBytes("62 F1 97 41 42 53 2F 45 53 50"), 0xF197))
    }

    @Test fun escaneaTodosLosModulosYBorraUno(): Unit = runBlocking {
        val elm = Elm327(SimulatedTransport(SimulatedTransport.Scenario.MISFIRE, latencyMs = 0)).also { it.initialize() }
        assertTrue(elm.canScanModules)
        var last = 0
        val mods = elm.scanModules { done, _ -> last = done }
        assertEquals(Elm327.DEFAULT_SCAN_IDS.size, last)
        assertEquals(setOf("740", "760", "770", "7E0", "7E1"), mods.map { it.address }.toSet())
        val abs = mods.first { it.address == "760" }
        assertEquals("ABS/ESP", abs.displayName)
        assertEquals("C0035-1C", abs.dtcs!!.single().full)
        val tcm = mods.first { it.address == "7E1" }
        assertEquals("KWP2000", tcm.protocol)
        assertEquals("Transmisión (TCM)", tcm.displayName)
        assertEquals("Módulo de carrocería (740)", mods.first { it.address == "740" }.displayName)
        assertEquals("P0302", mods.first { it.address == "7E0" }.dtcs!!.single().code)
        // después del escaneo el adaptador vuelve al modo OBD normal
        assertTrue(elm.readSensor(Sensor.RPM) != null)

        assertTrue(elm.clearModuleCodes(abs))
        assertTrue(elm.rereadModule(abs).dtcs!!.isEmpty())
        assertTrue(elm.evapTestSupported())
        assertTrue(elm.runEvapTest())
    }

    @Test fun nombreDeModuloDesconocido() {
        assertEquals("Módulo 7A0", Uds.guessName(0x7A0, emptyList()))
        assertNull(Uds.parseDidAscii(ElmParser.allBytes("7F 22 31"), 0xF197))
    }
}

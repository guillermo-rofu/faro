package cl.faro

import cl.faro.brand.BrandCatalog
import cl.faro.brand.BrandLevel
import cl.faro.brand.BrandRules
import cl.faro.brand.BrandSignal
import cl.faro.obd.Elm327
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Datos de fábrica de Mitsubishi (OBDb): catálogo, decodificación, lectura con el auto virtual y reglas. */
class BrandTest {
    private val mitsu = BrandCatalog.mitsubishi
    private fun sig(id: String) = mitsu.signal(id)!!

    /** Un Montero virtual: motor y caja con servicio 21, tablero (responde en 514), ABS; sin control de tracción ni TPMS. */
    private fun montero() = VirtualCar().apply {
        ecus[0x7E0] = VirtualCar.Ecu(local = mapOf("02" to intArrayOf(65, 130, 100)))                   // 25 °C, 90 °C, turbo
        ecus[0x7E1] = VirtualCar.Ecu(local = mapOf("02" to intArrayOf(0, 0x0D, 0xAC, 0x0B, 0xB8, 158, 0, 0, 51)))  // 118 °C
        ecus[0x6A0] = VirtualCar.Ecu(local = mapOf("AD" to intArrayOf(0x44, 0xC8, 0x02)))               // 182.340 km
        ecus[0x784] = VirtualCar.Ecu(local = mapOf(
            "54" to intArrayOf(0, 0, 0, 0x12, 0x50),                                                     // ≈120.013 km
            "01" to intArrayOf(0x17, 0x70, 0x17, 0x70, 0x17, 0x70, 0x18, 0x6A),                          // 60, 60, 60, 62,5 km/h
        ))
    }

    @Test fun catalogoCargado() {
        val cmds = mitsu.commands
        assertTrue(cmds.size >= 20)
        assertTrue(cmds.any { it.key == "7E1:2102" })
        assertTrue(cmds.all { it.service == 0x21 || it.service == 0x22 })   // solo servicios de lectura
        assertEquals("Temperatura del aceite de la caja", sig("MITSUBISHI_ATF_T").name)
    }

    @Test fun decodifica() {
        assertEquals(182_340.0, sig("MITSUBISHI_ODO").decode(intArrayOf(0x44, 0xC8, 0x02))!!, 0.1)       // bytes al revés (blsb)
        assertEquals(118.0, sig("MITSUBISHI_ATF_T").decode(intArrayOf(0, 0, 0, 0, 0, 158))!!, 0.01)
        assertEquals(1.33, sig("MITSUBISHI_BP").decode(intArrayOf(0, 0, 100))!!, 0.01)                   // psi → bar
        assertNull(sig("MITSUBISHI_ATF_T").decode(intArrayOf(0, 0)))                                     // respuesta corta
        val signed = BrandSignal("x", "x", "g", null, "", null, 0, 8, 1.0, 1.0, 0.0, -128.0, 127.0, true, false, null)
        assertEquals(-2.0, signed.decode(intArrayOf(0xFE))!!, 0.0)
    }

    @Test fun leeConElAutoVirtual() {
        val car = montero()
        val got = runBlocking { Elm327(car).readBrand(mitsu.commands, probe = true) }
        val values = got.values.fold(emptyMap<String, Double>()) { a, m -> a + m }
        assertEquals(118.0, values["MITSUBISHI_ATF_T"]!!, 0.01)
        assertEquals(90.0, values["MITSUBISHI_MPI_ECT"]!!, 0.01)
        assertEquals(182_340.0, values["MITSUBISHI_ODO"]!!, 0.1)
        assertEquals(62.5, values["MITSUBISHI_ABS_RR_VSS"]!!, 0.01)
        assertTrue(got.keys.none { it.header == 0x7B6 || it.header == 0x773 })
        // a los computadores que no existen se les pregunta una sola vez
        val sentTo7B6 = car.sent.zipWithNext().count { (a, b) -> a == "ATSH7B6" && b.startsWith("21") }
        assertTrue(sentTo7B6 <= 1)
        // solo lectura: ningún servicio distinto de 21/22 (más los comandos del adaptador)
        assertTrue(car.sent.filter { it.isNotEmpty() && !it.startsWith("AT") }.all { it.startsWith("21") || it.startsWith("22") })
    }

    @Test fun reglas() {
        val v = mapOf("MITSUBISHI_ATF_T" to 118.0, "MITSUBISHI_ODO" to 182_340.0, "MITSUBISHI_ODO_784" to 120_012.8)
        val f = BrandRules.evaluate(v, mitsu.signals)
        assertEquals(BrandLevel.WARN, f.first { it.id == "atf_hot" }.level)
        val odo = f.first { it.id == "odo_mismatch" }
        assertEquals(BrandLevel.CRIT, odo.level)
        assertTrue(odo.detail.contains("182.340 km"))
        // kilometrajes que coinciden y caja a temperatura normal: sin alertas
        assertTrue(BrandRules.evaluate(mapOf("MITSUBISHI_ATF_T" to 85.0, "MITSUBISHI_ODO" to 182_340.0, "MITSUBISHI_ODO_784" to 182_310.4), mitsu.signals).isEmpty())
    }

    @Test fun ruedaQueGiraDistinto() {
        val bad = List(8) { listOf(60.0, 60.2, 59.9, 62.4) }
        val dev = BrandRules.wheelDeviation(bad)
        assertNotNull(dev)
        assertEquals(3, dev!!.first)
        assertNull(BrandRules.wheelDeviation(List(8) { listOf(60.0, 60.2, 59.9, 60.1) }))
        assertNull(BrandRules.wheelDeviation(List(3) { listOf(60.0, 60.2, 59.9, 62.4) }))     // pocas lecturas
        assertNull(BrandRules.wheelDeviation(List(8) { listOf(20.0, 20.0, 20.0, 21.0) }))     // muy lento
    }

    @Test fun reconoceMitsubishi() {
        assertEquals("Mitsubishi", BrandCatalog.forVehicle("MITSUBISHI", null)?.name)
        assertEquals("Mitsubishi", BrandCatalog.forVehicle("", "MMBGUKS10FH001234")?.name)
        assertEquals("Suzuki", BrandCatalog.forVehicle("SUZUKI", null)?.name)
        assertEquals("Suzuki", BrandCatalog.forVehicle("", "JS2YB413500100000")?.name)
        assertEquals("Toyota", BrandCatalog.forVehicle("TOYOTA", "JTDBR32E720123456")?.name)
        assertNull(BrandCatalog.forVehicle("TESLA", null))
    }
}

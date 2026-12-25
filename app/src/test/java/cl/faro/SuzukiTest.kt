package cl.faro

import cl.faro.brand.BrandCatalog
import cl.faro.brand.BrandLevel
import cl.faro.brand.BrandRules
import cl.faro.brand.BrandState
import cl.faro.obd.Elm327
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Datos de fábrica de Suzuki (OBDb) con un Vitara virtual. */
class SuzukiTest {
    private val suzuki = BrandCatalog.suzuki

    private fun vitara() = VirtualCar().apply {
        ecus[0x720] = VirtualCar.Ecu(dids = mapOf(0xDD01 to intArrayOf(0x01, 0x73, 0x18)))           // tablero: 95.000 km
        ecus[0x760] = VirtualCar.Ecu(dids = mapOf(
            0xDD01 to intArrayOf(0x01, 0x73, 0x22),                                                   // estabilidad: 95.010 km
            0x2B06 to intArrayOf(60), 0x2B07 to intArrayOf(60), 0x2B08 to intArrayOf(60), 0x2B09 to intArrayOf(60),
        ))
        ecus[0x7E0] = VirtualCar.Ecu(dids = mapOf(0xF431 to intArrayOf(0x00, 0x23)))                  // códigos borrados hace 35 km
        ecus[0x700] = VirtualCar.Ecu(dids = mapOf(0x106C to intArrayOf(0x00, 0x0C)))                  // batería desconectada hace 12 km
        ecus[0x750] = VirtualCar.Ecu(local = mapOf("30" to intArrayOf(157, 157, 157, 125, 157)))     // 32, 32, 32, 24 psi + repuesto
    }

    @Test fun catalogo() {
        assertTrue(suzuki.commands.size >= 25)
        assertTrue(suzuki.commands.all { it.service == 0x21 || it.service == 0x22 })
        assertTrue(suzuki.odometerCommands().size >= 3)
        assertEquals("tire", suzuki.signal("SUZUKI_TP_FL")!!.role)
    }

    @Test fun leeYConcluye() {
        val car = vitara()
        val got = runBlocking { Elm327(car).readBrand(suzuki.commands, probe = true) }
        val values = got.values.fold(emptyMap<String, Double>()) { a, m -> a + m }
        assertEquals(95_000.0, values["SUZUKI_IA_ODO_720"]!!, 0.1)
        assertEquals(35.0, values["SUZUKI_IA_DIST_DTC_CLR"]!!, 0.1)
        assertEquals(32.0, values["SUZUKI_TP_FL"]!!, 0.5)                    // bar → psi
        assertEquals(24.0, values["SUZUKI_TP_RR"]!!, 0.5)
        assertEquals(listOf(60.0, 60.0, 60.0, 60.0), BrandRules.wheels(values, suzuki.signals))
        val f = BrandRules.evaluate(values, suzuki.signals).associateBy { it.id }
        assertTrue("dtc_cleared" in f)
        assertTrue("bat_disconnected" in f)
        assertEquals(BrandLevel.WARN, f.getValue("tire_pressure").level)
        assertTrue("odo_mismatch" !in f)                                       // 95.000 vs 95.010: coinciden
        // solo lectura
        assertTrue(car.sent.filter { it.isNotEmpty() && !it.startsWith("AT") }.all { it.startsWith("21") || it.startsWith("22") })
        // la vista agrupa sin repetir el mismo dato leído de dos formas
        val groups = BrandState("Suzuki", got.keys.toList(), values).grouped().toMap()
        assertEquals(1, groups.getValue("Kilometraje").count { it.first.name == "Kilometraje del tablero" })
    }

    @Test fun tableroAdulterado() {
        val v = mapOf("SUZUKI_IA_ODO_720" to 62_000.0, "SUZUKI_IA_ODO_BCM" to 148_500.0)
        val f = BrandRules.evaluate(v, suzuki.signals).first { it.id == "odo_mismatch" }
        assertEquals(BrandLevel.CRIT, f.level)
        assertTrue(f.detail.contains("el control de estabilidad"))
    }

    @Test fun cilindroConFallas() {
        val v = mapOf("SUZUKI_MISFIRE_CYL1" to 2.0, "SUZUKI_MISFIRE_CYL2" to 45.0, "SUZUKI_MISFIRE_CYL3" to 1.0, "SUZUKI_MISFIRE_CYL4" to 0.0)
        assertEquals("El cilindro 2 tiene fallas de encendido", BrandRules.evaluate(v, suzuki.signals).first { it.id == "misfire_cyl" }.title)
        val pareja = mapOf("SUZUKI_MISFIRE_CYL1" to 10.0, "SUZUKI_MISFIRE_CYL2" to 12.0, "SUZUKI_MISFIRE_CYL3" to 9.0, "SUZUKI_MISFIRE_CYL4" to 11.0)
        assertTrue(BrandRules.evaluate(pareja, suzuki.signals).none { it.id == "misfire_cyl" })
    }

    @Test fun cajaConLecturasQueNoConcuerdan() {
        // si dos lecturas de temperatura de caja no concuerdan, alguna no aplica a este modelo: no se alarma
        val v = mapOf("SUZUKI_ATF_TEMP_700" to 85.0, "SUZUKI_ATF_T_V_14_7E1" to 160.0)
        assertTrue(BrandRules.evaluate(v, suzuki.signals).none { it.id == "atf_hot" })
    }
}

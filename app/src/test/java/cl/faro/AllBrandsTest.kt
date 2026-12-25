package cl.faro

import cl.faro.brand.BrandCatalog
import cl.faro.brand.BrandRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Todas las marcas de OBDb que trae Faro: carga, reconocimiento del auto, robustez y reglas comunes. */
class AllBrandsTest {
    @Test fun todasCarganYSoloLeen() {
        val all = BrandCatalog.all
        assertTrue("se esperaban al menos 15 familias, hay ${all.size}", all.size >= 15)
        for (b in all) {
            assertTrue("${b.name} sin comandos", b.commands.isNotEmpty())
            assertTrue("${b.name} usa servicios que no son de lectura", b.commands.all { it.service == 0x21 || it.service == 0x22 })
            assertTrue("${b.name} tiene direcciones raras", b.commands.all { it.header in 0x200..0x7FF && it.header != 0x7DF })
            assertTrue("${b.name} tiene datos sin rol", b.commands.flatMap { it.signals }.all { b.name in setOf("Mitsubishi", "Suzuki") || it.role != null })
        }
        // en el grupo VW las respuestas llegan en pedido + 0x6A: el generador las completa
        val vag = all.first { it.name == "Grupo Volkswagen" }
        assertTrue(vag.commands.all { it.responseId != null })
    }

    @Test fun reconoceElAuto() {
        fun brand(make: String?, vin: String?) = BrandCatalog.forVehicle(make, vin)?.name
        assertEquals("Toyota", brand("", "JTDBR32E720123456"))
        assertEquals("Toyota", brand("", "8AJHA8CD0K1234567"))           // Hilux argentina
        assertEquals("Toyota", brand("LEXUS", null))
        assertEquals("Hyundai / Kia", brand("", "KMHCT41BAEU123456"))
        assertEquals("Hyundai / Kia", brand("KIA", null))
        assertEquals("Chevrolet", brand("", "9BGKS48U0EB123456"))
        assertEquals("Nissan", brand("", "3N6CD33B4ZK123456"))           // NP300 mexicana
        assertEquals("Grupo Volkswagen", brand("", "WVWZZZAUZFW123456"))
        assertEquals("Grupo Volkswagen", brand("AUDI", null))
        assertEquals("Stellantis", brand("", "VF3LCYHZPHS123456"))
        assertEquals("Stellantis", brand("RAM 1500", null))
        assertEquals("Haval / Great Wall", brand("GREAT WALL", null))
        assertEquals("Mitsubishi", brand("", "MMBGUKS10FH001234"))
        assertEquals("Suzuki", brand("", "MA3EWDE1S00123456"))           // Maruti
        assertNull(brand("PRAMA", null))                                   // "RAM" dentro de otra palabra no cuenta
        assertNull(brand("TESLA", "5YJ3E1EA7KF123456"))
    }

    @Test fun ningunDatoRompeConBytesAlAzar() {
        val rnd = Random(7)
        for (b in BrandCatalog.all) for (c in b.commands) repeat(20) {
            val bytes = intArrayOf(c.service + 0x40) + IntArray(c.pid.length / 2) { c.pid.substring(it * 2, it * 2 + 2).toInt(16) } +
                IntArray(rnd.nextInt(0, 40)) { rnd.nextInt(256) }
            for ((id, v) in c.decode(bytes)) {
                val sg = b.signal(id)!!
                assertTrue("${b.name} $id fuera de rango: $v", !v.isNaN() && !v.isInfinite())
                if (sg.conv == null) assertTrue("${b.name} $id: $v", v >= sg.min - 1e-6 && v <= sg.max + 1e-6)
            }
        }
    }

    @Test fun kilometrajeSoloAlertaSiNadaCalza() {
        // el computador A da dos lecturas: una calza con B → no hay alerta
        assertNull(BrandRules.odoMismatch(listOf("A" to listOf(62_000, 148_500), "B" to listOf(148_510))))
        // nada calza → alerta con la pareja más cercana
        val m = BrandRules.odoMismatch(listOf("el tablero" to listOf(62_000), "el ABS" to listOf(148_500, 149_100)))
        assertNotNull(m)
        assertEquals(148_500, m!!.second.second)
    }

    @Test fun reglasNuevas() {
        val toyota = BrandCatalog.all.first { it.name == "Toyota" }
        val oil = toyota.commands.flatMap { it.signals }.first { it.role == "oil_temp" }
        assertTrue(BrandRules.evaluate(mapOf(oil.id to 140.0), toyota.signals).any { it.id == "oil_hot" })
        assertTrue(BrandRules.evaluate(mapOf(oil.id to 100.0), toyota.signals).none { it.id == "oil_hot" })
        val hv = BrandCatalog.all.flatMap { b -> b.commands.flatMap { it.signals }.map { b to it } }.firstOrNull { it.second.role == "soh" && "alto voltaje" in it.second.name }
        if (hv != null) assertTrue(BrandRules.evaluate(mapOf(hv.second.id to 60.0), hv.first.signals).any { it.id == "hv_soh" })
    }
}

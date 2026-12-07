package cl.faro

import cl.faro.cloud.CloudClient
import cl.faro.vehicle.BodyStyle
import cl.faro.vehicle.CarGeometry
import cl.faro.vehicle.CatalogCandidate
import cl.faro.vehicle.FamilyCatalog
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.OcrLine
import cl.faro.vehicle.PadronParser
import cl.faro.vehicle.VehicleProfile
import cl.faro.vehicle.VinCheck
import cl.faro.vehicle.VinDecoder
import cl.faro.vehicle.BrandFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PadronTest {

    @Test fun padronEnFilasConEtiquetas() {
        val text = """
            CERTIFICADO DE INSCRIPCION
            INSCRIPCION : HKLM.45-2
            TIPO VEHICULO : STATION WAGON     AÑO : 2015
            MARCA : MITSUBISHI
            MODELO : MONTERO 3.2 DID 4X4
            NRO. MOTOR : 4M41UAH1234
            NRO. CHASIS : JMBMYV88WFJ400265
            NRO. VIN : JMBMYV88WFJ400265
            COLOR : GRIS PLATA
        """.trimIndent()
        val p = PadronParser.parseText(text, 2026)
        assertEquals("JMBMYV88WFJ400265", p.vin)
        assertEquals("MITSUBISHI", p.make)
        assertEquals("MONTERO 3.2 DID 4X4", p.model)
        assertEquals(2015, p.year)
        assertEquals("STATION WAGON", p.vehicleType)
        assertFalse(p.vinCorrected)
    }

    @Test fun ocrDesordenadoSeReconstruyePorFilasYCorrigeElVin() {
        // ML Kit suele entregar primero la columna de etiquetas y después la de valores
        val lines = listOf(
            OcrLine("MARCA", 20, 100, 120, 120), OcrLine("MODELO", 20, 130, 130, 150), OcrLine("AÑO", 20, 160, 80, 180),
            OcrLine("NRO. VIN", 20, 190, 140, 210),
            OcrLine(": TOYOTA", 200, 101, 320, 121), OcrLine(": HILUX 2.4 4X4", 200, 131, 400, 151), OcrLine(": 2019", 200, 161, 280, 181),
            OcrLine(": MROFR22G7K0123456", 200, 189, 520, 211),
        )
        val p = PadronParser.parse(lines, 2026)
        assertEquals("TOYOTA", p.make)
        assertEquals("HILUX 2.4 4X4", p.model)
        assertEquals(2019, p.year)
        assertEquals("MR0FR22G7K0123456", p.vin)   // la O leída por el OCR se corrige a 0
        assertTrue(p.vinCorrected)
    }

    @Test fun valorEnLaLineaSiguienteYPalabraAnoDentroDeOtra() {
        val p = PadronParser.parseText("MARCA\nHYUNDAI\nMODELO\nACCENT 1.4 GL\nAÑO\n2014\nMANO DE OBRA 1999", 2026)
        assertEquals("HYUNDAI", p.make)
        assertEquals("ACCENT 1.4 GL", p.model)
        assertEquals(2014, p.year)
    }

    @Test fun comparaVinPadronVsScanner() {
        val v = "JMBMYV88WFJ400265"
        assertEquals(VinCheck.MATCH, PadronParser.compareVin(v, v))
        assertEquals(VinCheck.OCR_TYPO, PadronParser.compareVin("JMBMYV88WFJ400266", v))
        assertEquals(VinCheck.MISMATCH, PadronParser.compareVin("KMHCT41BAEU123456", v))
        assertEquals(VinCheck.ONLY_PADRON, PadronParser.compareVin(v, null))
        assertEquals(VinCheck.ONLY_SCANNER, PadronParser.compareVin(null, v))
    }
}

class CatalogAppTest {
    private val catalog = FamilyCatalog.parse(
        """[{"marca":"Mitsubishi","familia":"Montero","carroceria":"4x4","desde":2000,"hasta":2021},
            {"marca":"Mitsubishi","familia":"Montero Sport","carroceria":"SUV","desde":2009,"hasta":2026},
            {"marca":"Mitsubishi","familia":"L200","carroceria":"Pickup","desde":2005,"hasta":2026},
            {"marca":"Mercedes-Benz","familia":"Sprinter","carroceria":"Furgon","desde":2007,"hasta":2026}]"""
    )

    @Test fun catalogoLocalCorrigeMarcaYDaCarroceria() {
        assertEquals("Mitsubishi", catalog.matchMake("MITSUBISHI"))
        assertEquals("Mercedes-Benz", catalog.matchMake("M. BENZ"))
        assertEquals(BodyStyle.OFFROAD, catalog.bodyStyleFor("MITSUBISHI", "MONTERO 3.2 DID 4X4", 2015))
        assertEquals(BodyStyle.SUV, catalog.bodyStyleFor("MITSUBISHI", "MONTERO SPORT 2.4", 2018))
        assertEquals(BodyStyle.VAN, catalog.bodyStyleFor("MERCEDES BENZ", "SPRINTER 315 CDI", 2015))
        assertNull(catalog.bodyStyleFor("MITSUBISHI", "OUTLANDER"))
        assertEquals(listOf("Montero", "Montero Sport"), catalog.suggest("Mitsubishi", "mon"))
    }

    @Test fun candidatosDelServidorYAplicacionAlPerfil() {
        val res = Json.parseToJsonElement(
            """{"candidates":[{"catalogoId":9912,"make":"Mitsubishi","model":"Montero","version":"Montero 3,2 DID 4x4","bodyStyle":"4x4",
               "fuel":"DIESEL","displacementL":3.2,"transmission":"Automática","drive":"4x4","homologationYear":2015,"score":0.71},
               {"catalogoId":9913,"make":"Mitsubishi","model":"Montero","version":"Montero 3,8 V6","bodyStyle":"4x4","fuel":"GASOLINE",
               "displacementL":3.8,"homologationYear":2012,"score":0.52}, {"catalogoId":0,"model":"x"}]}"""
        ) as JsonObject
        val list = CloudClient.parseCandidates(res)
        assertEquals(2, list.size)
        assertEquals("3.2 L · Diésel · Automática · 4x4", list[0].subtitle)
        assertEquals(9912, CatalogCandidate.clearWinner(list)?.catalogoId)
        assertNull(CatalogCandidate.clearWinner(list.map { it.copy(score = 0.5) }))

        val p = list[0].applyTo(VehicleProfile(vin = "", make = "Mazda"), 2015, "JMBMYV88WFJ400265")
        assertEquals("Mitsubishi", p.make)
        assertEquals("Montero", p.model)
        assertEquals(2015, p.year)
        assertEquals(BrandFamily.MITSUBISHI, p.family)
        assertEquals(FuelType.DIESEL, p.fuel)
        assertEquals(3.2, p.displacementL, 0.001)
        assertEquals("4x4", p.bodyStyle)
        assertEquals("padron", p.identifiedBy)
        assertTrue(p.userConfirmed)
    }

    @Test fun fichaVinDesdeCatalogoAprendido() {
        val res = Json.parseToJsonElement(
            """{"make":"Mitsubishi","model":"Montero","trim":"Montero 3,2 DID 4x4","year":2015,"fuel":"DIESEL","displacementL":3.2,
               "bodyStyle":"4x4","catalogoId":9912,"timingDrive":"chain","fieldSources":{"make":"catalogo","model":"catalogo"},"aiStatus":"ok"}"""
        ) as JsonObject
        val info = CloudClient.parseVehicleInfo(res)!!
        assertTrue(info.fromCatalog)
        val p = info.applyTo(VehicleProfile(vin = "JMBMYV88WFJ400265", make = "Mitsubishi", year = 2015))
        assertEquals("Montero", p.model)
        assertEquals("4x4", p.bodyStyle)
        assertEquals(9912, p.catalogoId)
        assertEquals("catalogo", p.identifiedBy)
    }

    @Test fun familiaDesdeMarcaYGeometrias() {
        assertEquals(BrandFamily.MITSUBISHI, VinDecoder.familyForMake("MITSUBISHI"))
        assertEquals(BrandFamily.HYUNDAI_KIA, VinDecoder.familyForMake("Hyundai"))
        assertNotNull(VinDecoder.familyForMake("Toyota"))
        for (b in BodyStyle.entries) assertTrue(CarGeometry.of(b).body.startsWith("M"))
        assertTrue(CarGeometry.of(BodyStyle.OFFROAD).spare)
        assertEquals(BodyStyle.PICKUP, BodyStyle.fromCode("pickup"))
    }

    @Test fun fichaVinNoPisaLaVersionDelPadron() {
        val padron = VehicleProfile(vin = "JMBMYV88WFJ400265", make = "Mitsubishi", model = "Montero", year = 2015,
            trim = "Montero 3,2 DID 4x4 T/A", transmission = "Automática", identifiedBy = "padron", userConfirmed = true, bodyStyle = "4x4")
        val res = Json.parseToJsonElement("""{"make":"MITSUBISHI","model":"Pajero","trim":"GLS","transmission":"Manual","timingDrive":"chain","bodyStyle":"SUV"}""") as JsonObject
        val p = CloudClient.parseVehicleInfo(res)!!.applyTo(padron)
        assertEquals("Montero", p.model)
        assertEquals("Montero 3,2 DID 4x4 T/A", p.trim)
        assertEquals("Automática", p.transmission)
        assertEquals("4x4", p.bodyStyle)
        assertEquals("chain", p.timingDrive)   // lo que el padrón no trae, sí se completa
    }

    @Test fun votanteAnonimoEstable() {
        val a = CloudClient.voterHash("123e4567-e89b-12d3-a456-426614174000")
        assertEquals(64, a.length)
        assertEquals(a, CloudClient.voterHash("123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(a == CloudClient.voterHash("otro"))
        assertTrue(a.matches(Regex("^[0-9a-f]+$")))
    }
}

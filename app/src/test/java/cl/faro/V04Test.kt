package cl.faro

import cl.faro.cloud.CloudClient
import cl.faro.purchase.ForecastEngine
import cl.faro.purchase.ForecastInput
import cl.faro.vehicle.Aspiration
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.VinDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V04Test {
    private val reply = """{"make":"HYUNDAI","model":"Accent","trim":null,"year":2014,"bodyType":"Sedan","engine":"Gamma G4FC",
        "displacementL":1.4,"cylinders":4,"fuel":"GASOLINE","turbo":false,"transmission":null,"drive":null,"timingDrive":"chain",
        "plantCountry":"KOREA","fieldSources":{"make":"nhtsa","year":"nhtsa","model":"ai","displacementL":"ai"},"aiConfidence":"media",
        "sources":["https://vpic.nhtsa.dot.gov"],"cached":false}"""

    private fun lookup() = CloudClient.parseVehicleInfo(Json.parseToJsonElement(reply) as JsonObject)!!

    @Test fun parsesVehicleInfo() {
        val l = lookup()
        assertEquals("Accent", l.model)
        assertEquals(1.4, l.displacementL!!, 0.001)
        assertEquals("ai", l.sourceOf("model"))
        assertNull(l.trim)
        assertNull(CloudClient.parseVehicleInfo(Json.parseToJsonElement("{}") as JsonObject))
    }

    @Test fun fillsProfileButRespectsUserCorrections() {
        val base = VinDecoder.toProfile(VinDecoder.decode("KMHCT41BAEU123456", 2026), null)
        val filled = lookup().applyTo(base)
        assertEquals("Hyundai", filled.make)          // se mantiene el nombre local (más legible)
        assertEquals("Accent", filled.model)
        assertEquals(1.4, filled.displacementL, 0.001)
        assertEquals(Aspiration.NATURAL, filled.aspiration)
        assertEquals("chain", filled.timingDrive)

        val corrected = base.copy(displacementL = 1.6, fuel = FuelType.GASOLINE, userConfirmed = true)
        assertEquals(1.6, lookup().applyTo(corrected).displacementL, 0.001)  // no pisa al usuario
    }

    @Test fun unknownMakeGetsPrettified() {
        val p = VinDecoder.toProfile(VinDecoder.decode("ZZZCT41BAEU123456", 2026), null)
        val l = lookup().copy(make = "LAND ROVER")
        assertEquals("Land Rover", l.applyTo(p).make)
        assertEquals("BMW", cl.faro.vehicle.VinLookup.prettify("bmw"))
    }

    @Test fun chainFromVinRemovesTimingBeltOffline() {
        val p = lookup().applyTo(VinDecoder.toProfile(VinDecoder.decode("KMHCT41BAEU123456", 2026), null))
        val f = ForecastEngine.forecast(ForecastInput(p, 118_000, 7_500, false, null, null, emptyMap(), 2026))
        assertTrue(f.lines.none { it.key == "timing_belt_kit" })
        assertNotNull(f.notes.firstOrNull { it.contains("cadena") })
    }
}

class V041Test {
    @Test fun keepsLocalYearForKoreanVin() {
        val base = VinDecoder.toProfile(VinDecoder.decode("KNAC481CPR5173236", 2026), null)
        assertEquals(2024, base.year)
        val wrongYear = CloudClient.parseVehicleInfo(
            Json.parseToJsonElement("""{"make":"KIA","year":1994,"plantCountry":"SOUTH KOREA","fieldSources":{"make":"nhtsa"},"aiStatus":"falta GEMINI_API_KEY en los secretos de Supabase"}""") as JsonObject,
        )!!
        assertEquals(2024, wrongYear.applyTo(base).year)
        assertEquals("falta GEMINI_API_KEY en los secretos de Supabase", wrongYear.aiProblem)
        assertEquals("South Korea", cl.faro.vehicle.VinLookup.display("SOUTH KOREA"))
        assertEquals("KIA", cl.faro.vehicle.VinLookup.display("KIA"))
        assertEquals("Honda", cl.faro.vehicle.VinLookup.display("HONDA"))
    }
}

class PartsOffersTest {
    @Test fun parsesOffersAndAttachesThemToCauses() {
        val json = """{"prices":[{"key":"alternator","minClp":180000,"maxClp":390000,"laborHours":1.5,"source":"ai","confidence":"media",
            "notes":"","sources":[],"cached":false,"parts":[
            {"name":"Alternador 90A","brand":"Bosch","partNumber":"37300-2B100","priceClp":189990,"store":"Mercado Libre","url":"https://articulo.mercadolibre.cl/MLC-1","verified":true},
            {"name":"Alternador reman","brand":"","partNumber":"","priceClp":149990,"store":"Tienda X","url":"http://no-https.cl","verified":false}]}]}"""
        val prices = CloudClient.parsePrices(Json.parseToJsonElement(json) as JsonObject)
        val m = prices.getValue("alternator")
        assertEquals(2, m.parts.size)
        assertEquals("", m.parts[1].url)   // solo https
        assertEquals(1.5, m.laborHours!!, 0.01)

        val profile = VinDecoder.toProfile(VinDecoder.decode("KMHCT41BAEU123456", 2026), null)
        val finding = cl.faro.diagnosis.Finding("charging_low", "Alternador", cl.faro.diagnosis.VehicleSystem.ELECTRICAL,
            cl.faro.diagnosis.Severity.WARNING, 0.7, emptyList(), listOf(cl.faro.diagnosis.Cause("alternator", 1.0)), "")
        val pf = cl.faro.diagnosis.CostEstimator.priceFinding(finding, profile, 2026, prices)
        assertEquals("37300-2B100", pf.causes.first().offers.first().partNumber)
        assertTrue(pf.causes.first().offers.first().verified)
    }
}

class WmiTest {
    @Test fun mitsubishiIsNotMazda() {
        val i = VinDecoder.decode("JMBMYV88WFJ400265", 2026)
        assertEquals("Mitsubishi", i.make)
        assertEquals(2015, i.year)
        assertEquals("Mazda", VinDecoder.decode("JM1BL1V72C1234567", 2026).make)
    }
}

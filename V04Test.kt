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

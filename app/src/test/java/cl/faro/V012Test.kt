package cl.faro

import cl.faro.cloud.MasterClient
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterTest {

    @Test fun leeLaListaDeAutosDelRegistro() {
        val json = Json.parseToJsonElement("""{"total":2,"autos":[
            {"id":"a1","marca":"mitsubishi","modelo":"montero","anio":2015,"combustible":"DIESEL","chequeos":7,"ultimo":"2026-12-20T10:00:00+00:00","puntaje":82,"km":154320,"codigos":["P0302"]},
            {"id":"a2","marca":"mg","modelo":"zs","anio":null,"chequeos":1,"ultimo":null,"puntaje":null,"km":null,"codigos":[]}]}""")
        val (total, cars) = MasterClient.parseCars(json)
        assertEquals(2, total)
        assertEquals("Mitsubishi Montero", cars[0].title)
        assertEquals(82, cars[0].score)
        assertEquals(listOf("P0302"), cars[0].codes)
        assertEquals("MG ZS", cars[1].title)
        assertNull(cars[1].year)
        assertNull(cars[1].lastCheck)
    }

    @Test fun leeElDetalleConSusChequeos() {
        val json = Json.parseToJsonElement("""{"auto":{"id":"a1","make":"toyota","model":"hilux","year":2019,"fuel":"DIESEL"},
            "chequeos":[{"fecha":"2026-12-20T10:00:00+00:00","km":98000,"fuente_km":"ecu","puntaje":84,"codigos":[],"pendientes":["P2463"],"hallazgos":[{"id":"dpf_loaded"}],"muestras":600,"version":"0.11.0"},
                        {"fecha":"2026-12-10T10:00:00+00:00","km":97500,"puntaje":88,"codigos":[],"pendientes":[],"hallazgos":[]}],
            "reparaciones":[],"cotizaciones":[{}]}""")
        val d = MasterClient.parseDetail(json)!!
        assertEquals("Toyota Hilux", d.car.title)
        assertEquals(2, d.checks.size)
        assertEquals(84, d.car.score)
        assertEquals(98000, d.car.km)
        assertEquals(listOf("dpf_loaded"), d.checks[0].findings)
        assertEquals(1, d.quotes)
        assertNull(MasterClient.parseDetail(Json.parseToJsonElement("null")))
    }

    @Test fun mensajesDeErrorClaros() {
        assertEquals("Correo o contraseña incorrectos.", MasterClient.authError("""{"error":"invalid_grant","error_description":"Invalid login credentials"}"""))
        assertTrue(MasterClient.rpcError("""{"message":"Solo administradores de Faro"}""").contains("usuario maestro"))
    }
}

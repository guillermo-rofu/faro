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

class RobustReadTest {
    /** Escáner STN en un auto que no contesta pedidos de varios sensores (se quedan sin respuesta). */
    private class NoBatchCar(val inner: cl.faro.obd.ObdTransport) : cl.faro.obd.ObdTransport by inner {
        var silent = false
        override suspend fun send(command: String, timeoutMs: Long): String {
            if (silent && !command.startsWith("AT")) throw cl.faro.obd.ObdTimeoutException(command)
            if (command.startsWith("01") && command.length > 4) throw cl.faro.obd.ObdTimeoutException(command)
            return inner.send(command, timeoutMs)
        }
    }

    @Test fun siElAutoNoAceptaVariosSensoresSigueLeyendoDeAUno(): Unit = kotlinx.coroutines.runBlocking {
        val t = NoBatchCar(cl.faro.obd.SimulatedTransport(cl.faro.obd.SimulatedTransport.Scenario.HEALTHY, latencyMs = 0))
        val elm = cl.faro.obd.Elm327(t).also { it.initialize() }
        val sensors = elm.supportedPids().let { p -> cl.faro.obd.Sensor.entries.filter { it.pid > 0 && it.pid in p }.take(8) }
        val first = elm.readMany(sensors)
        assertTrue("lee igual, de a uno", first.size >= 6)
        assertTrue("deja de pedir de a varios", !elm.canBatch)
        assertTrue(elm.readMany(sensors).size >= 6)
        // si el auto se calla del todo, recién ahí es una falla de comunicación
        t.silent = true
        val r = runCatching { elm.readMany(sensors) }
        assertTrue(r.exceptionOrNull() is cl.faro.obd.ObdTimeoutException)
        assertTrue("el escáner sigue vivo", elm.adapterAlive())
    }
}

class MitsubishiLikeTest {
    /** Motor que contesta "servicio no soportado" a UDS y KWP, como el Montero, pero sí al OBD2 estándar. */
    private class NoUdsEngine(val inner: cl.faro.obd.ObdTransport) : cl.faro.obd.ObdTransport by inner {
        var header = 0x7DF
        override suspend fun send(command: String, timeoutMs: Long): String {
            if (command.startsWith("ATSH")) header = command.removePrefix("ATSH").trim().toInt(16)
            if (header == 0x7E0 && (command.startsWith("19") || command.startsWith("18"))) return "7F ${command.take(2)} 11\r\r"
            return inner.send(command, timeoutMs)
        }
    }

    @Test fun leeLosCodigosDelMotorPorObd2SiNoHablaUds(): Unit = kotlinx.coroutines.runBlocking {
        val t = NoUdsEngine(cl.faro.obd.SimulatedTransport(cl.faro.obd.SimulatedTransport.Scenario.MISFIRE, latencyMs = 0))
        val elm = cl.faro.obd.Elm327(t).also { it.initialize() }
        val ecm = elm.scanModules(listOf(0x7E0)) { _, _ -> }.first { it.requestId == 0x7E0 }
        assertEquals("OBD2", ecm.protocol)
        assertTrue(ecm.dtcs!!.any { it.code == "P0302" })
    }
}

class P0427Test {
    @Test fun p0427SeExplicaComoSensorDeTemperaturaYNoComoEscanerDeMarca() {
        val info = cl.faro.diagnosis.DtcLibrary.lookup("P0427")
        assertTrue(info.description.contains("temperatura del catalizador"))
        assertEquals("exhaust_temp_sensor", info.causes.first().repairKey)
        val f = cl.faro.diagnosis.Finding("dtc_P0427", info.description, cl.faro.diagnosis.VehicleSystem.EMISSIONS, cl.faro.diagnosis.Severity.WATCH, 0.9,
            listOf("Código guardado"), info.causes, "Revisar", dtc = "P0427", kind = cl.faro.diagnosis.FindingKind.CODE)
        val pc = info.causes.map { cl.faro.diagnosis.PricedCause(cl.faro.diagnosis.RepairCatalog[it.repairKey], it.probability, cl.faro.diagnosis.CostRange(40_000, 150_000, 80_000)) }
        val pf = cl.faro.diagnosis.PricedFinding(f, pc, pc.first().cost)
        val a = cl.faro.diagnosis.AnalysisResult(0, listOf(pf), cl.faro.diagnosis.HealthReport(88, "", emptyMap(), cl.faro.diagnosis.DataConfidence.HIGH), pf, null, 100)
        val s = cl.faro.diagnosis.StoryTeller.tell(a, "Mitsubishi Montero")
        assertTrue(s.noticed, s.noticed.contains("temperatura del escape"))
        assertTrue(s.meaning, s.meaning.contains("de cada 10 casos") && !s.meaning.contains("escáner de marca"))
        assertTrue(s.zones.contains(cl.faro.diagnosis.CarZone.EXHAUST))
    }
}

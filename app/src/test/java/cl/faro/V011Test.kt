package cl.faro

import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CarZone
import cl.faro.diagnosis.Cause
import cl.faro.diagnosis.CostRange
import cl.faro.diagnosis.DataConfidence
import cl.faro.diagnosis.ExpertStory
import cl.faro.diagnosis.Finding
import cl.faro.diagnosis.FindingKind
import cl.faro.diagnosis.HealthReport
import cl.faro.diagnosis.HistoryEntry
import cl.faro.diagnosis.Light
import cl.faro.diagnosis.PricedCause
import cl.faro.diagnosis.PricedFinding
import cl.faro.diagnosis.RepairCatalog
import cl.faro.diagnosis.SessionMetrics
import cl.faro.diagnosis.Severity
import cl.faro.diagnosis.StorySource
import cl.faro.diagnosis.StoryTeller
import cl.faro.diagnosis.VehicleSystem
import cl.faro.obd.EcuModule
import cl.faro.obd.Elm327
import cl.faro.obd.ElmParser
import cl.faro.obd.ModuleDtc
import cl.faro.obd.SimulatedTransport
import cl.faro.obd.Uds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryTest {

    private fun result(vararg f: PricedFinding, score: Int = 80, drive: Boolean = false) = AnalysisResult(
        timestamp = 0, findings = f.toList(),
        health = HealthReport(score, "", emptyMap(), DataConfidence.HIGH, driveWarning = drive),
        nextRepair = f.firstOrNull(), totalExpected = null, sampleCount = 300,
    )

    private fun finding(id: String, sev: Severity, system: VehicleSystem, repair: String? = null, kind: FindingKind = FindingKind.RULE, dtc: String? = null): PricedFinding {
        val f = Finding(id, "Título técnico $id", system, sev, 0.8, listOf("dato"), repair?.let { listOf(Cause(it, 0.6)) } ?: emptyList(), "Revisar", dtc = dtc, kind = kind)
        val causes = repair?.let { listOf(PricedCause(RepairCatalog.items.getValue(it), 0.6, CostRange(25_000, 45_000, 35_000))) } ?: emptyList()
        return PricedFinding(f, causes, causes.firstOrNull()?.cost)
    }

    @Test fun autoSanoEsVerdeYSinAlarmas() {
        val s = StoryTeller.tell(result(score = 96), "Mitsubishi Montero")
        assertEquals(Light.GREEN, s.light)
        assertTrue(s.headline.startsWith("Tu Mitsubishi Montero está sano"))
        assertTrue(s.zones.isEmpty())
        assertTrue(s.risk.isBlank())
    }

    @Test fun rielDieselSeCuentaConComparacionCausaYCosto() {
        val s = StoryTeller.tell(result(finding("rail_no_build", Severity.WARNING, VehicleSystem.DIESEL_TURBO, "fuel_filter")), "Mitsubishi Montero")
        assertEquals(Light.YELLOW, s.light)
        assertTrue(s.noticed.contains("presión del petróleo"))
        assertTrue("comparación cotidiana", s.meaning.contains("bombilla"))
        assertTrue("probabilidad en simple", s.meaning.contains("6 de cada 10 casos"))
        assertTrue(s.advice.contains("2 o 3 semanas") && s.advice.contains("$"))
        assertTrue(CarZone.FUEL in s.zones)
        // sin siglas en lo que lee el dueño
        listOf("MPa", "DTC", "ECU", "LTFT").forEach { assertFalse(it, (s.noticed + s.meaning + s.risk + s.advice).contains(it)) }
    }

    @Test fun fallaCriticaEsRoja() {
        val s = StoryTeller.tell(result(finding("overheat", Severity.CRITICAL, VehicleSystem.COOLING, "thermostat"), score = 40, drive = true), "auto")
        assertEquals(Light.RED, s.light)
        assertTrue(s.advice.contains("hoy"))
        assertTrue(CarZone.COOLING in s.zones)
    }

    @Test fun motorSanoPeroAbsConAvisoEsAmarilloYMarcaLosFrenos() {
        val abs = EcuModule(0x760, 0x768, "ABS/ESP", null, null, "UDS", listOf(ModuleDtc("C0035", 0x1C, 0x09)))
        val s = StoryTeller.tell(result(score = 95), "auto", listOf(abs))
        assertEquals(Light.YELLOW, s.light)
        assertTrue(s.headline.contains("frenos"))
        assertTrue(s.meaning.contains("ruedas se bloqueen"))
        assertEquals(setOf(CarZone.BRAKES), s.zones)
    }

    @Test fun laIaNoPuedeBajarElSemaforo() {
        val local = StoryTeller.tell(result(finding("overheat", Severity.CRITICAL, VehicleSystem.COOLING, "thermostat"), score = 40, drive = true), "auto")
        val ai = ExpertStory("Tu auto está bien.", "Notamos…", "Significa…", "Si no…", "Nada que hacer.", "verde")
        val s = StoryTeller.withExpert(local, ai)
        assertEquals(StorySource.AI, s.source)
        assertEquals(Light.RED, s.light)
        assertEquals("Tu auto está bien.", s.headline)
        assertEquals("sin relato de IA queda el local", local, StoryTeller.withExpert(local, null))
    }

    @Test fun historiaContada() {
        val day = 86_400_000L
        val recs = listOf(
            HistoryEntry(0, 90, listOf("P0302"), mapOf(SessionMetrics.RESTING_V to 12.6)),
            HistoryEntry(20 * day, 86, emptyList(), mapOf(SessionMetrics.RESTING_V to 12.45)),
            HistoryEntry(40 * day, 82, listOf("P0302"), mapOf(SessionMetrics.RESTING_V to 12.3)),
        )
        val lines = StoryTeller.history(recs, 50 * day)
        assertTrue(lines[0].contains("3 chequeos") && lines[0].contains("de 90 a 82"))
        assertTrue(lines.any { it.contains("batería") && it.contains("envejeciendo") })
        assertTrue(lines.any { it.contains("P0302") && it.contains("2 de los últimos 3") })
        assertTrue(lines.any { it.contains("hace 10 días") })
        assertTrue(StoryTeller.history(emptyList(), 0)[0].contains("Todavía no"))
    }
}

class OdometerTest {

    @Test fun decodificaOdometroUds() {
        assertEquals(182_340, Uds.parseOdometer(ElmParser.allBytes("62 F4 A6 00 1B D2 AD"), 0xF4A6))
        assertEquals(98_765, Uds.parseOdometer(ElmParser.allBytes("62 DD 01 01 81 CD"), 0xDD01))
        assertNull("respuesta negativa", Uds.parseOdometer(ElmParser.allBytes("7F 22 31"), 0xF4A6))
        assertNull("valor imposible", Uds.parseOdometer(ElmParser.allBytes("62 F4 A6 FF FF FF FF"), 0xF4A6))
    }

    @Test fun elMxBuscaElKilometrajePorUds(): Unit = runBlocking {
        val elm = Elm327(SimulatedTransport(SimulatedTransport.Scenario.HEALTHY, latencyMs = 0)).also { it.initialize() }
        val odo = elm.readOdometer(elm.supportedPids(), "Mitsubishi")
        assertEquals(182_340, odo?.km)
        assertTrue(odo!!.source.contains("UDS"))
        // después vuelve al modo OBD normal y sigue leyendo sensores
        assertTrue(elm.readSensor(cl.faro.obd.Sensor.RPM) != null)
    }
}

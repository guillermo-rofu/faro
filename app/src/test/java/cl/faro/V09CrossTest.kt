package cl.faro

import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.Cause
import cl.faro.diagnosis.DiagnosisEngine
import cl.faro.diagnosis.ExpertSummary
import cl.faro.diagnosis.Finding
import cl.faro.diagnosis.FindingKind
import cl.faro.diagnosis.HealthScorer
import cl.faro.diagnosis.Sample
import cl.faro.diagnosis.SelfTestRules
import cl.faro.diagnosis.SessionMetrics
import cl.faro.diagnosis.Severity
import cl.faro.diagnosis.TrendPoint
import cl.faro.diagnosis.VehicleSystem
import cl.faro.obd.MonitorStatus
import cl.faro.obd.Sensor
import cl.faro.obd.TestResult
import cl.faro.vehicle.Aspiration
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VehicleProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sesiones simuladas para el diagnóstico cruzado y el puntaje integral (v0.9).
 * Cada sesión dura ~20 min a 1 lectura por segundo: motor apagado, calentamiento, ralentí caliente y crucero.
 */
private object Sessions {
    const val T0 = 1_800_000_000_000L          // fecha fija para que las pruebas no dependan del reloj
    val gasoline = VehicleProfile(displacementL = 1.6)
    val diesel = VehicleProfile(fuel = FuelType.DIESEL, displacementL = 3.2, aspiration = Aspiration.TURBO, make = "Mitsubishi", model = "Montero", year = 2015)

    enum class Phase { OFF, WARMUP, IDLE, CRUISE, LOAD }

    fun phase(i: Int) = when {
        i < 10 -> Phase.OFF
        i < 410 -> Phase.WARMUP
        i < 710 -> Phase.IDLE
        i < 1010 -> Phase.CRUISE
        else -> Phase.LOAD
    }

    /** Bencinero sano. [tweak] cambia lecturas para simular una falla. */
    fun gas(p: VehicleProfile = gasoline, n: Int = 1010, tweak: (Int, Phase, MutableMap<Sensor, Double>) -> Unit = { _, _, _ -> }): List<Sample> {
        val r = RangeProfileFactory.build(p)
        val idleRpm = (r.idleRpm.start + r.idleRpm.endInclusive) / 2
        val mafIdle = (r.mafIdle.start + r.mafIdle.endInclusive) / 2
        return (0 until n).map { i ->
            val ph = phase(i)
            val m = mutableMapOf<Sensor, Double>()
            m[Sensor.AMBIENT_TEMP] = 20.0
            if (ph == Phase.OFF) {
                m[Sensor.RPM] = 0.0; m[Sensor.BATTERY_VOLTAGE] = 12.6; m[Sensor.COOLANT_TEMP] = 20.0; m[Sensor.INTAKE_TEMP] = 20.0
            } else {
                val osc = if (i % 2 == 0) 1.0 else -1.0
                m[Sensor.BATTERY_VOLTAGE] = 14.1 + 0.05 * osc
                m[Sensor.INTAKE_TEMP] = 30.0
                m[Sensor.COOLANT_TEMP] = if (ph == Phase.WARMUP) 20.0 + (i - 10) * 70.0 / 400 else 90.0
                m[Sensor.FUEL_SYSTEM] = if (ph == Phase.WARMUP && i < 200) 1.0 else 2.0
                m[Sensor.STFT_B1] = 2.0 * osc; m[Sensor.LTFT_B1] = 1.0
                m[Sensor.O2_B1S1] = if (osc > 0) 0.2 else 0.75
                m[Sensor.O2_B1S2] = 0.65 + 0.01 * osc
                when (ph) {
                    Phase.CRUISE, Phase.LOAD -> {
                        m[Sensor.RPM] = 2200.0 + 10 * osc; m[Sensor.SPEED] = 80.0; m[Sensor.ENGINE_LOAD] = 40.0; m[Sensor.THROTTLE] = 20.0
                        m[Sensor.TIMING_ADVANCE] = 25.0; m[Sensor.MAF] = 15.0; m[Sensor.MAP] = 60.0
                    }
                    else -> {
                        m[Sensor.RPM] = idleRpm + 10 * osc; m[Sensor.SPEED] = 0.0; m[Sensor.ENGINE_LOAD] = 22.0; m[Sensor.THROTTLE] = 5.0
                        m[Sensor.TIMING_ADVANCE] = 12.0; m[Sensor.MAF] = mafIdle; m[Sensor.MAP] = r.mapIdleWarn - 5
                    }
                }
            }
            tweak(i, ph, m)
            Sample(T0 + i * 1000L, m)
        }
    }

    /** Diésel turbo sano (tipo Montero 3.2 DID). */
    fun dsl(n: Int = 1110, tweak: (Int, Phase, MutableMap<Sensor, Double>) -> Unit = { _, _, _ -> }): List<Sample> =
        (0 until n).map { i ->
            val ph = phase(i)
            val m = mutableMapOf<Sensor, Double>()
            m[Sensor.AMBIENT_TEMP] = 20.0; m[Sensor.BARO] = 100.0
            if (ph == Phase.OFF) {
                m[Sensor.RPM] = 0.0; m[Sensor.BATTERY_VOLTAGE] = 12.6; m[Sensor.COOLANT_TEMP] = 20.0; m[Sensor.INTAKE_TEMP] = 20.0
            } else {
                val osc = if (i % 2 == 0) 1.0 else -1.0
                m[Sensor.BATTERY_VOLTAGE] = 14.0 + 0.05 * osc
                m[Sensor.COOLANT_TEMP] = if (ph == Phase.WARMUP) 20.0 + (i - 10) * 65.0 / 400 else 85.0
                m[Sensor.INTAKE_TEMP] = 32.0
                m[Sensor.EGR_CMD] = 20.0; m[Sensor.EGR_ERROR] = 2.0 * osc
                m[Sensor.DPF_DELTA_P] = 1.5
                when (ph) {
                    Phase.LOAD -> {
                        m[Sensor.RPM] = 2400.0; m[Sensor.SPEED] = 90.0; m[Sensor.ENGINE_LOAD] = 70.0; m[Sensor.THROTTLE] = 60.0
                        m[Sensor.FUEL_RAIL] = 110.0; m[Sensor.MAF] = 60.0; m[Sensor.BOOST_CMD] = 200.0; m[Sensor.BOOST_ACTUAL] = 198.0
                        m[Sensor.MAP] = 198.0; m[Sensor.INTAKE_TEMP] = 40.0
                    }
                    Phase.CRUISE -> {
                        m[Sensor.RPM] = 1900.0; m[Sensor.SPEED] = 80.0; m[Sensor.ENGINE_LOAD] = 40.0; m[Sensor.THROTTLE] = 25.0
                        m[Sensor.FUEL_RAIL] = 70.0; m[Sensor.MAF] = 35.0; m[Sensor.BOOST_CMD] = 150.0; m[Sensor.BOOST_ACTUAL] = 149.0; m[Sensor.MAP] = 149.0
                    }
                    else -> {
                        m[Sensor.RPM] = 760.0 + 8 * osc; m[Sensor.SPEED] = 0.0; m[Sensor.ENGINE_LOAD] = 20.0; m[Sensor.THROTTLE] = 0.0
                        m[Sensor.FUEL_RAIL] = 30.0; m[Sensor.MAF] = 12.0; m[Sensor.BOOST_CMD] = 102.0; m[Sensor.BOOST_ACTUAL] = 102.0; m[Sensor.MAP] = 102.0
                    }
                }
            }
            tweak(i, ph, m)
            Sample(T0 + i * 1000L, m)
        }

    fun analyze(
        p: VehicleProfile, samples: List<Sample>, selfTests: List<TestResult> = emptyList(), history: List<TrendPoint> = emptyList(),
        stored: List<String> = emptyList(), pending: List<String> = emptyList(),
        monitor: MonitorStatus? = MonitorStatus(false, 0, 6, 0, p.fuel == FuelType.DIESEL),
    ): AnalysisResult = DiagnosisEngine.analyze(
        AnalysisInput(samples, stored, pending, monitor, p, RangeProfileFactory.build(p), emptyList(), selfTests, history),
        now = samples.last().t, currentYear = 2026,
    )

    fun ids(r: AnalysisResult) = r.findings.map { it.finding.id }.toSet()
}

class HealthyCarsTest {
    @Test fun bencineroSanoSinFalsasAlarmas() {
        val r = Sessions.analyze(Sessions.gasoline, Sessions.gas())
        val relevant = r.findings.filter { it.finding.severity >= Severity.WATCH }.map { it.finding.id }
        assertTrue("no debería haber hallazgos: $relevant", relevant.isEmpty())
        assertTrue("nota ${r.health.score}", r.health.score >= 90)
        assertFalse(r.health.driveWarning)
        // bencinero sin turbo: no existe el sistema Diésel y turbo
        assertTrue(r.health.systems.none { it.system == VehicleSystem.DIESEL_TURBO })
        assertEquals("Todos los sistemas revisados están en buen estado.", r.health.explanation)
    }

    @Test fun dieselSanoSinFalsasAlarmas() {
        val r = Sessions.analyze(Sessions.diesel, Sessions.dsl())
        val relevant = r.findings.filter { it.finding.severity >= Severity.WATCH }.map { it.finding.id }
        assertTrue("no debería haber hallazgos: $relevant", relevant.isEmpty())
        assertTrue("nota ${r.health.score}", r.health.score >= 90)
        assertEquals(5, r.health.systems.size)
        assertEquals(100, r.health.systems.first { it.system == VehicleSystem.DIESEL_TURBO }.score)
    }
}

class CrossPatternsTest {
    private val g = Sessions.gasoline

    @Test fun motorFrioConMezclaRicaAbsorbeAlTermostato() {
        // el refrigerante nunca pasa de 62 °C, la sonda marca rica y la ECU sigue en lazo abierto
        val s = Sessions.gas(g) { _, ph, m ->
            if (ph != Sessions.Phase.OFF) { m[Sensor.COOLANT_TEMP] = minOf(m[Sensor.COOLANT_TEMP]!!, 62.0); m[Sensor.O2_B1S1] = 0.78; m[Sensor.FUEL_SYSTEM] = 1.0 }
        }
        val r = Sessions.analyze(g, s)
        val f = r.findings.single { it.finding.id == "cold_rich" }.finding
        assertEquals(FindingKind.PATTERN, f.kind)
        assertEquals("thermostat", f.causes.first().repairKey)
        assertFalse("el termostato queda dentro del patrón", "thermostat_open" in Sessions.ids(r))
        assertTrue(f.evidence.any { it.contains("lazo abierto") })
    }

    @Test fun aceiteCalienteDelataAlSensorDeTemperatura() {
        val s = Sessions.gas(g) { _, ph, m ->
            if (ph != Sessions.Phase.OFF) { m[Sensor.COOLANT_TEMP] = 55.0; m[Sensor.O2_B1S1] = 0.78; m[Sensor.OIL_TEMP] = 95.0 }
        }
        val f = Sessions.analyze(g, s).findings.single { it.finding.id == "cold_rich" }.finding
        assertEquals("ect_sensor", f.causes.first().repairKey)
        assertTrue(f.title.contains("Sensor de temperatura"))
    }

    @Test fun sensoresDeTemperaturaNoCoincidenTrasLaNoche() {
        val s = Sessions.gas(g) { i, _, m -> if (i < 10) m[Sensor.COOLANT_TEMP] = 45.0 }
        val history = listOf(TrendPoint(Sessions.T0 - 10 * 3_600_000L, mapOf(SessionMetrics.RESTING_V to 12.6)))
        val f = Sessions.analyze(g, s, history = history).findings.single { it.finding.id == "temp_sensor_mismatch" }.finding
        assertTrue(f.evidence.any { it.contains("El que no calza es el de refrigerante") })
        // sin saber cuánto estuvo detenido, no se evalúa
        assertFalse("temp_sensor_mismatch" in Sessions.ids(Sessions.analyze(g, s)))
    }

    @Test fun aceiteMuchoMasCalienteQueElRefrigerante() {
        val s = Sessions.gas(g) { _, ph, m -> if (ph == Sessions.Phase.CRUISE) m[Sensor.OIL_TEMP] = 118.0 }
        assertTrue("oil_coolant_gap" in Sessions.ids(Sessions.analyze(g, s)))
    }

    @Test fun malaMasaCuandoVariosSensoresSaltanJuntos() {
        val s = Sessions.gas(g) { i, ph, m ->
            if (ph == Sessions.Phase.IDLE || ph == Sessions.Phase.CRUISE) {
                if (i % 30 == 0) { m[Sensor.COOLANT_TEMP] = m[Sensor.COOLANT_TEMP]!! + 20; m[Sensor.INTAKE_TEMP] = 60.0 }
                m[Sensor.BATTERY_VOLTAGE] = if (i % 2 == 0) 13.2 else 14.4
            }
        }
        val f = Sessions.analyze(g, s).findings.single { it.finding.id == "ground_fault" }.finding
        assertEquals(VehicleSystem.ELECTRICAL, f.system)
        assertEquals("wiring_repair", f.causes.first().repairKey)
    }

    @Test fun sondaO2MuertaConMotorCalienteEnLazoAbierto() {
        val s = Sessions.gas(g) { _, ph, m -> if (ph == Sessions.Phase.IDLE || ph == Sessions.Phase.CRUISE) { m[Sensor.FUEL_SYSTEM] = 1.0; m[Sensor.O2_B1S1] = 0.45 } }
        val ids = Sessions.ids(Sessions.analyze(g, s))
        assertTrue("o2_dead" in ids)
        assertFalse("cold_rich" in ids)
        assertFalse("o2_upstream" in ids)
    }

    @Test fun rielDieselQueNoSubeConCarga() {
        val s = Sessions.dsl { _, ph, m -> if (ph == Sessions.Phase.LOAD) m[Sensor.FUEL_RAIL] = 35.0 }
        val f = Sessions.analyze(Sessions.diesel, s).findings.single { it.finding.id == "rail_no_build" }.finding
        assertEquals(VehicleSystem.DIESEL_TURBO, f.system)
        // sin lecturas con carga, el patrón no es evaluable y no resta
        val noLoad = Sessions.dsl(n = 1010)
        assertFalse("rail_no_build" in Sessions.ids(Sessions.analyze(Sessions.diesel, noLoad)))
    }

    @Test fun intercoolerQueNoEnfria() {
        val s = Sessions.dsl { _, ph, m -> if (ph == Sessions.Phase.LOAD) m[Sensor.INTAKE_TEMP] = 70.0 }
        assertTrue("intercooler_hot" in Sessions.ids(Sessions.analyze(Sessions.diesel, s)))
    }

    @Test fun hollinEnEgrYTurboSeJuntanEnUnSoloHallazgo() {
        val s = Sessions.dsl { _, ph, m ->
            if (ph != Sessions.Phase.OFF) m[Sensor.EGR_ERROR] = 25.0
            if (ph == Sessions.Phase.LOAD) m[Sensor.BOOST_ACTUAL] = 160.0
            if (ph == Sessions.Phase.CRUISE) m[Sensor.BOOST_ACTUAL] = 125.0
        }
        val ids = Sessions.ids(Sessions.analyze(Sessions.diesel, s))
        assertTrue("ids: $ids", "egr_soot_turbo" in ids)
        assertFalse("egr_error" in ids || "boost_under" in ids)
    }

    @Test fun fallaDeEncendidoEnUnCilindroConfirmadaPorElRalenti() {
        val s = Sessions.gas(g) { i, ph, m -> if (ph == Sessions.Phase.IDLE) m[Sensor.RPM] = m[Sensor.RPM]!! + if (i % 2 == 0) 60.0 else -60.0 }
        val tests = listOf(
            TestResult(0xA2, 0x0B, 0x24, 0, 0, 65535), TestResult(0xA3, 0x0B, 0x24, 40, 0, 65535),
            TestResult(0xA4, 0x0B, 0x24, 1, 0, 65535), TestResult(0xA5, 0x0B, 0x24, 0, 0, 65535),
        )
        val r = Sessions.analyze(g, s, selfTests = tests)
        val f = r.findings.single { it.finding.id == "misfire_cyl" }.finding
        assertEquals("Falla de encendido en el cilindro 2", f.title)
        assertEquals(Severity.WARNING, f.severity)
        assertFalse("rough_idle" in Sessions.ids(r))
    }

    @Test fun catalizadorConfirmadoPorElModo06() {
        val s = Sessions.gas(g) { i, ph, m -> if (ph == Sessions.Phase.IDLE || ph == Sessions.Phase.CRUISE) m[Sensor.O2_B1S2] = if (i % 2 == 0) 0.25 else 0.7 }
        val r = Sessions.analyze(g, s, selfTests = listOf(TestResult(0x21, 0x80, 0x24, 95, 0, 100)))
        val ids = Sessions.ids(r)
        assertTrue("catalyst_confirmed" in ids)
        assertFalse("catalyst" in ids || "selftest_near_21" in ids)
    }
}

class SelfTestsAndTrendsTest {
    @Test fun pruebaReprobadaYFallaAnticipada() {
        val tests = listOf(
            TestResult(0x31, 0x01, 0x24, 50, 0, 30),          // EGR fuera de límite
            TestResult(0x41, 0x01, 0x24, 980, 100, 1000),     // calefactor O2 a 2 % del límite
            TestResult(0x02, 0x07, 0x0A, 300, 100, 65535),    // sin límite superior real: lejos del inferior
        )
        val out = SelfTestRules.evaluate(tests, diesel = false)
        assertEquals(setOf("selftest_fail_31", "selftest_near_41"), out.map { it.id }.toSet())
        assertEquals(Severity.WARNING, out.first { it.id == "selftest_fail_31" }.severity)
        assertTrue(SelfTestRules.nearLimit(TestResult(0x21, 0x80, 0x24, 95, 0, 100)))
        assertFalse(SelfTestRules.nearLimit(TestResult(0xA2, 0x0B, 0x24, 0, 0, 65535)))
    }

    @Test fun bateriaQueSeDebilitaSesionASesion() {
        val day = 86_400_000L
        val history = listOf(
            TrendPoint(Sessions.T0 - 40 * day, mapOf(SessionMetrics.RESTING_V to 12.65)),
            TrendPoint(Sessions.T0 - 25 * day, mapOf(SessionMetrics.RESTING_V to 12.5)),
            TrendPoint(Sessions.T0 - 10 * day, mapOf(SessionMetrics.RESTING_V to 12.38)),
        )
        val s = Sessions.gas { i, _, m -> if (i < 10) m[Sensor.BATTERY_VOLTAGE] = 12.25 }
        val r = Sessions.analyze(Sessions.gasoline, s, history = history)
        val f = r.findings.single { it.finding.id == "trend_battery" }.finding
        assertEquals(FindingKind.TREND, f.kind)
        assertEquals(Severity.INFO, f.severity)
        assertTrue(f.evidence.single().contains("12.65") && f.evidence.single().contains("12.25"))
        assertTrue(r.health.explanation.contains("avisos a futuro"))
        // con una sola sesión anterior no hay tendencia
        assertFalse("trend_battery" in Sessions.ids(Sessions.analyze(Sessions.gasoline, s, history = history.takeLast(1))))
    }

    @Test fun codigoPendienteQueSeRepite() {
        val before = listOf(TrendPoint(Sessions.T0 - 3 * 86_400_000L, emptyMap(), listOf("P0442")))
        val r = Sessions.analyze(Sessions.gasoline, Sessions.gas(), history = before, pending = listOf("P0442"))
        val f = r.findings.single { it.finding.dtc == "P0442" }.finding
        assertEquals(FindingKind.CODE, f.kind)
        assertTrue(f.evidence.any { it.contains("lectura anterior") })
    }

    @Test fun metricasDeSesionParaElHistorial() {
        val m = SessionMetrics.compute(AnalysisInput(Sessions.gas(), emptyList(), emptyList(), null, Sessions.gasoline, RangeProfileFactory.build(Sessions.gasoline)))
        assertEquals(12.6, m[SessionMetrics.RESTING_V]!!, 0.01)
        assertEquals(90.0, m[SessionMetrics.MAX_COOLANT]!!, 0.01)
        assertNotNull(m[SessionMetrics.WARMUP_MIN])
    }
}

class IntegralScoreTest {
    private val g = Sessions.gasoline
    private val input = AnalysisInput(Sessions.gas(), emptyList(), emptyList(), MonitorStatus(false, 0, 6, 0, false), g, RangeProfileFactory.build(g))

    private fun f(id: String, sys: VehicleSystem, sev: Severity, conf: Double = 0.8, kind: FindingKind = FindingKind.PATTERN) =
        Finding(id, id, sys, sev, conf, listOf("x"), listOf(Cause("general_diag", 1.0)), "r", kind = kind)

    @Test fun fallaCriticaTopaLaNotaEn40() {
        val h = HealthScorer.score(listOf(f("overheat", VehicleSystem.COOLING, Severity.CRITICAL)), input)
        assertTrue(h.score <= 40)
        assertTrue(h.driveWarning)
        assertTrue(h.explanation.contains("No se recomienda manejar"))
    }

    @Test fun elPeorSistemaMandaYLaConfianzaMediaDescuentaLaMitad() {
        val list = listOf(
            f("a", VehicleSystem.ELECTRICAL, Severity.WARNING), f("b", VehicleSystem.ELECTRICAL, Severity.WARNING),
            f("c", VehicleSystem.ELECTRICAL, Severity.WARNING),
        )
        val h = HealthScorer.score(list, input)
        assertEquals(25, h.systems.first { it.system == VehicleSystem.ELECTRICAL }.score)
        assertTrue("la nota ${h.score} no puede pasar de 25 + 20", h.score <= 45)
        val half = HealthScorer.score(listOf(f("a", VehicleSystem.ELECTRICAL, Severity.WARNING, conf = 0.5)), input)
        assertEquals(88, half.systems.first { it.system == VehicleSystem.ELECTRICAL }.score)   // 25 × 0,5 = 12,5
    }

    @Test fun sistemaSinDatosNoInventaNotaYSuPesoSeReparte() {
        val noO2 = input.copy(samples = input.samples.map { s -> Sample(s.t, s.v - Sensor.O2_B1S1 - Sensor.O2_B1S2) }, monitor = null)
        val h = HealthScorer.score(emptyList(), noO2)
        val em = h.systems.first { it.system == VehicleSystem.EMISSIONS }
        assertNull(em.score)
        assertTrue(em.reason.startsWith("Sin datos suficientes"))
        assertFalse(VehicleSystem.EMISSIONS in h.bySystem)
        assertEquals(100, h.score)
    }

    @Test fun enBencineroSinTurboLoDelRielCuentaEnCombustion() {
        val h = HealthScorer.score(listOf(f("rail_low", VehicleSystem.DIESEL_TURBO, Severity.WARNING)), input)
        assertEquals(75, h.systems.first { it.system == VehicleSystem.ENGINE }.score)
    }

    @Test fun autodiagnosticoYCodigosDescuentanSegunElDiseno() {
        val st = f("selftest_fail_31", VehicleSystem.EMISSIONS, Severity.WARNING, kind = FindingKind.SELF_TEST)
        val near = f("selftest_near_41", VehicleSystem.EMISSIONS, Severity.INFO, conf = 0.6, kind = FindingKind.SELF_TEST)
        assertEquals(15.0, HealthScorer.penalty(st, input), 0.01)
        assertEquals(2.0, HealthScorer.penalty(near, input), 0.01)   // 4 × 0,5 (confianza 0,6)
        val pending = f("dtc_P0442", VehicleSystem.EMISSIONS, Severity.WATCH, kind = FindingKind.CODE).copy(dtc = "P0442")
        assertEquals(6.0, HealthScorer.penalty(pending, input), 0.01)
        val stored = pending.copy(severity = Severity.WATCH)
        assertEquals(15.0, HealthScorer.penalty(stored, input.copy(storedDtcs = listOf("P0442"))), 0.01)
    }

    @Test fun laCoberturaSeInforma() {
        val h = HealthScorer.score(emptyList(), input.copy(selfTests = listOf(TestResult(0x21, 0x80, 0x24, 50, 0, 100), TestResult(0x31, 1, 0x24, 0, 0, 0))))
        val c = h.coverage!!
        assertEquals(Sensor.entries.size, c.sensorsTotal)
        assertEquals(1, c.testsRun)
        assertTrue(c.text().contains("1 de 2 pruebas internas"))
    }
}

class ExpertV09Test {
    @Test fun elResumenParaLaIaLlevaPatronesYPuntaje() {
        val g = Sessions.gasoline
        val s = Sessions.gas(g) { _, ph, m -> if (ph != Sessions.Phase.OFF) { m[Sensor.COOLANT_TEMP] = minOf(m[Sensor.COOLANT_TEMP]!!, 62.0); m[Sensor.O2_B1S1] = 0.78 } }
        val input = AnalysisInput(s, emptyList(), emptyList(), null, g, RangeProfileFactory.build(g))
        val result = DiagnosisEngine.analyze(input, s.last().t, 2026)
        val json = ExpertSummary.build(input, result, null, emptyMap(), "CAN").toString()
        assertTrue(json.contains("\"id\":\"cold_rich\"") && json.contains("\"kind\":\"PATTERN\""))
        assertTrue(json.contains("\"health\"") && json.contains("Combustión y mezcla"))

        val res = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"summary":"El patrón se sostiene.","overall":"regular","confidence":"media","model":"gemini","hypotheses":[],
               "patternReview":[{"id":"cold_rich","verdict":"confirma","reason":"62 °C tras 15 min."},{"id":"x","verdict":"tal vez","reason":""}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val o = cl.faro.cloud.CloudClient.parseExpert(res, 1L)!!
        assertEquals(listOf("cold_rich"), o.patternReview.map { it.id })
        assertEquals("confirma", o.patternReview.single().verdict)
    }
}

class PlainLanguageTest {
    private val allIds = listOf(
        "lean", "rich", "bank_imbalance", "rough_idle", "high_idle", "low_idle", "maf_low", "maf_high", "map_idle_high", "timing_retard",
        "overheat", "thermostat_open", "oil_hot", "charging_low", "charging_high", "battery_weak", "o2_upstream", "catalyst", "cat_hot",
        "egr_error", "dpf_loaded", "codes_cleared", "permanent_dtc", "underboost", "boost_under", "boost_over", "rail_low",
        "cold_rich", "temp_sensor_mismatch", "oil_coolant_gap", "ground_fault", "o2_dead", "rail_no_build", "intercooler_hot",
        "egr_soot_turbo", "misfire_cyl", "catalyst_confirmed",
        "trend_battery", "trend_fuel_trim", "trend_throttle", "trend_coolant", "trend_warmup", "trend_air_filter", "trend_rail",
    )
    private fun pf(f: Finding) = cl.faro.diagnosis.PricedFinding(f, emptyList(), null)
    private fun finding(id: String, title: String = "Técnico $id", sev: Severity = Severity.WATCH, kind: FindingKind = FindingKind.RULE, dtc: String? = null) =
        Finding(id, title, VehicleSystem.ENGINE, sev, 0.8, listOf("x"), emptyList(), "Revisar ECU y MAF", dtc = dtc, kind = kind)

    @Test fun cadaHallazgoConocidoTieneSuFraseSimple() {
        for (id in allIds) {
            val item = cl.faro.diagnosis.PlainLanguage.translate(pf(finding(id)))
            assertFalse("$id no tiene frase propia", item.title.startsWith("Técnico"))
            assertTrue(item.why.isNotBlank())
        }
    }

    @Test fun codigosYAutodiagnosticosSinJerga() {
        val code = cl.faro.diagnosis.PlainLanguage.translate(pf(finding("dtc_P0101", "P0101 · Sensor MAF: rango / rendimiento", kind = FindingKind.CODE, dtc = "P0101")))
        assertTrue(code.title.startsWith("El computador del auto guardó un aviso"))
        assertFalse(code.title.contains("MAF"))
        val st = cl.faro.diagnosis.PlainLanguage.translate(pf(finding("selftest_fail_21", "Prueba interna reprobada: Catalizador banco 1", Severity.WARNING, FindingKind.SELF_TEST)))
        assertTrue(st.title.contains("filtro del escape", ignoreCase = true))
        assertEquals(cl.faro.diagnosis.PlainLanguage.Urgency.SOON, st.urgency)
        val other = cl.faro.diagnosis.PlainLanguage.translate(pf(finding("nuevo", "Sonda O2 lenta", Severity.CRITICAL)))
        assertEquals("Sensor de gases del escape lenta", other.title)
        assertEquals("Revisar computador del auto y sensor de aire", other.why)
        assertEquals(cl.faro.diagnosis.PlainLanguage.Urgency.STOP, other.urgency)
    }

    @Test fun resumenSimpleDeUnaSesionReal() {
        val g = Sessions.gasoline
        val sano = cl.faro.diagnosis.PlainLanguage.report(Sessions.analyze(g, Sessions.gas()))
        assertTrue(sano.headline.startsWith("Tu auto está en muy buen estado"))
        assertTrue(sano.items.isEmpty())
        val frio = Sessions.gas(g) { _, ph, m -> if (ph != Sessions.Phase.OFF) { m[Sensor.COOLANT_TEMP] = minOf(m[Sensor.COOLANT_TEMP]!!, 62.0); m[Sensor.O2_B1S1] = 0.78 } }
        val r = Sessions.analyze(g, frio)
        val plain = cl.faro.diagnosis.PlainLanguage.report(r)
        assertEquals("El motor no llega a su temperatura y por eso gasta combustible de más", plain.items.first().title)
        assertEquals(cl.faro.diagnosis.PlainLanguage.Urgency.SOON, plain.items.first().urgency)
        val share = cl.faro.diagnosis.ShareReport.build("Auto", null, r, emptyList(), emptyList())
        assertTrue(share.contains("En palabras simples:") && share.contains("Detalle técnico para el taller:"))
    }
}

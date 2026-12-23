package cl.faro

import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.RuleEngine
import cl.faro.diagnosis.Sample
import cl.faro.diagnosis.TestLevel
import cl.faro.obd.Coverage
import cl.faro.obd.Elm327
import cl.faro.obd.ElmParser
import cl.faro.obd.Mode06
import cl.faro.obd.Mode09
import cl.faro.obd.MonitorStatus
import cl.faro.obd.Sensor
import cl.faro.obd.SimulatedTransport
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VehicleProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorsV07Test {

    @Test fun nuevosPidsDecodificanBien() {
        assertEquals("Lazo cerrado", Sensor.FUEL_SYSTEM.format(Sensor.FUEL_SYSTEM.decode(intArrayOf(2, 0))))
        assertEquals("Lazo abierto (frío)", Sensor.FUEL_SYSTEM.format(1.0))
        // riel diésel: 0x0B B8 = 3000 × 10 kPa = 30 MPa
        assertEquals(30.0, Sensor.FUEL_RAIL.decode(intArrayOf(0x0B, 0xB8)), 0.001)
        // turbo 0x70: sensor A real = 0x0FA0 × 0.03125 = 125 kPa
        assertEquals(125.0, Sensor.BOOST_ACTUAL.decode(intArrayOf(0x03, 0x10, 0x00, 0x0F, 0xA0, 0, 0, 0, 0, 0)), 0.001)
        // presión EVAP con signo: 0xFF38 = −200 / 4 = −50 Pa
        assertEquals(-50.0, Sensor.EVAP_PRESSURE.decode(intArrayOf(0xFF, 0x38)), 0.001)
        assertEquals("Diésel", Sensor.FUEL_TYPE.format(4.0))
        assertTrue(Sensor.BOOST_ACTUAL.sharedPid)
        assertFalse(Sensor.RPM.sharedPid)
        // todos los PIDs con datos distintos de 0: sin choques de nombre/unidad
        assertEquals(Sensor.entries.size, Sensor.entries.map { it.name }.toSet().size)
    }

    @Test fun coberturaSeparaLoInterpretadoDeLoPendiente() {
        val c = Coverage.of(setOf(0x00, 0x01, 0x04, 0x05, 0x0C, 0x20, 0x23, 0x9D, 0xA4))
        assertEquals(listOf(Sensor.ENGINE_LOAD, Sensor.COOLANT_TEMP, Sensor.RPM, Sensor.FUEL_RAIL), c.decoded)
        assertEquals(listOf(0x01), c.info)
        assertEquals(listOf(0x9D to "Tasa de inyección", 0xA4 to "Marcha de la transmisión"), c.pending)
        assertEquals(7, c.totalSupported)
        assertEquals(5, c.totalRead)
    }

    @Test fun modo06ParseaYDaVeredicto() {
        // catalizador reprobado (0x00D0 > máx 0x0099) y cilindro 2 con 66 fallas (> 30)
        val raw = "46 21 80 01 00 D0 00 00 00 99\r\r"
        val cat = Mode06.parse(raw).single()
        assertEquals("Catalizador banco 1", cat.component)
        assertFalse(cat.passed)
        val mis = Mode06.parse("00F\r0: 46 A3 0B 24 00 42\r1: 00 00 00 1E A3 0C 24 00\r2: 05 00 00 00 1E\r\r")
        assertEquals(2, mis.size)
        assertEquals("Fallas de encendido cilindro 2", mis[0].component)
        assertEquals("Promedio últimos 10 ciclos", mis[0].testName)
        assertFalse(mis[0].passed)
        assertTrue(mis[1].passed)
        val o2 = Mode06.parse("46 01 01 0B 01 C2 00 00 02 58").single()
        assertEquals(0.45, o2.value, 0.001)
        assertEquals("V", o2.unit)
        assertEquals(setOf(0x01, 0x20), Mode06.parseSupport("46 00 80 00 00 01", 0x00))
    }

    @Test fun modo09LeeSoftwareDeLaEcu() {
        val cal = "013\r0: 49 04 01 53 49 4D 43\r1: 41 4C 2D 48 59 2D 31\r2: 34 41 30 30 31 00 00\r\r"
        assertEquals(listOf("SIMCAL-HY-14A001"), Mode09.parseAscii(cal, 0x04, 16))
        assertEquals(listOf("1A2B3C4D"), Mode09.parseCvn("49 06 01 1A 2B 3C 4D"))
    }

    @Test fun simuladorEntregaTodoLoNuevo() = runBlocking {
        val sim = SimulatedTransport(SimulatedTransport.Scenario.MISFIRE, latencyMs = 0)
        sim.connect()
        val elm = Elm327(sim)
        elm.initialize()
        val pids = elm.supportedPids()
        assertTrue(0x03 in pids && 0x4E in pids)
        val tests = elm.readTestResults()!!
        assertTrue(tests.any { it.component == "Fallas de encendido cilindro 2" && !it.passed })
        assertTrue(tests.any { it.component == "Catalizador banco 1" && it.passed })
        assertEquals(listOf("P0302"), elm.readPermanentDtcs())
        assertEquals("SIMCAL-HY-14A001", elm.readEcuInfo()!!.calibrationIds.single())
    }
}

class GuidedTestsTest {
    private fun samples(n: Int, stepMs: Long = 200, f: (Int, Long) -> Map<Sensor, Double>) =
        (0 until n).map { i -> Sample(i * stepMs, f(i, i * stepMs)) }

    @Test fun bateria() {
        val ok = samples(20) { _, _ -> mapOf(Sensor.BATTERY_VOLTAGE to 12.5, Sensor.RPM to 0.0) }
        assertEquals(TestLevel.OK, GuidedTests.battery(ok).level)
        val low = samples(20) { _, _ -> mapOf(Sensor.BATTERY_VOLTAGE to 11.8, Sensor.RPM to 0.0) }
        assertEquals(TestLevel.FAIL, GuidedTests.battery(low).level)
        val running = samples(20) { _, _ -> mapOf(Sensor.BATTERY_VOLTAGE to 14.0, Sensor.RPM to 800.0) }
        assertEquals(TestLevel.INCONCLUSIVE, GuidedTests.battery(running).level)
    }

    @Test fun arranque() {
        fun crank(minV: Double) = samples(100) { i, _ ->
            when {
                i < 20 -> mapOf(Sensor.BATTERY_VOLTAGE to 12.5, Sensor.RPM to 0.0)
                i < 30 -> mapOf(Sensor.BATTERY_VOLTAGE to minV, Sensor.RPM to 200.0)
                else -> mapOf(Sensor.BATTERY_VOLTAGE to 14.1, Sensor.RPM to 800.0)
            }
        }
        assertEquals(TestLevel.OK, GuidedTests.cranking(crank(10.4)).level)
        assertEquals(TestLevel.WARN, GuidedTests.cranking(crank(9.8)).level)
        assertEquals(TestLevel.FAIL, GuidedTests.cranking(crank(8.9)).level)
        val noCrank = samples(100) { _, _ -> mapOf(Sensor.BATTERY_VOLTAGE to 12.5, Sensor.RPM to 0.0) }
        assertEquals(TestLevel.INCONCLUSIVE, GuidedTests.cranking(noCrank).level)
    }

    @Test fun alternador() {
        fun run(noLoad: Double, load: Double) = samples(300) { _, t ->
            mapOf(Sensor.BATTERY_VOLTAGE to if (t < 25_000) noLoad else load, Sensor.RPM to 780.0)
        }
        assertEquals(TestLevel.OK, GuidedTests.charging(run(14.2, 13.8), GuidedTests.CHARGING).level)
        assertEquals(TestLevel.WARN, GuidedTests.charging(run(13.6, 12.5), GuidedTests.CHARGING).level)
        assertEquals(TestLevel.FAIL, GuidedTests.charging(run(12.4, 12.1), GuidedTests.CHARGING).level)
        assertEquals(TestLevel.FAIL, GuidedTests.charging(run(15.6, 15.4), GuidedTests.CHARGING).level)
    }

    @Test fun pedal() {
        fun sweep(spikeAt: Int? = null, eStuck: Boolean = false) = samples(100) { i, _ ->
            val tri = if (i % 50 < 25) (i % 50) * 4.0 else (50 - i % 50) * 4.0
            val d = if (i == spikeAt) 0.0 else 12 + tri * 0.8
            mapOf(Sensor.PEDAL_D to d, Sensor.PEDAL_E to if (eStuck) 6.0 else 6 + tri * 0.4, Sensor.RPM to 0.0)
        }
        assertEquals(TestLevel.OK, GuidedTests.pedal(sweep()).level)
        assertEquals(TestLevel.WARN, GuidedTests.pedal(sweep(spikeAt = 20)).level)
        assertEquals(TestLevel.FAIL, GuidedTests.pedal(sweep(eStuck = true)).level)
    }

    @Test fun sondaO2() {
        fun run(period: Int) = samples(150, stepMs = 200) { i, _ ->
            mapOf(Sensor.O2_B1S1 to if ((i / period) % 2 == 0) 0.15 else 0.78, Sensor.RPM to 2500.0, Sensor.COOLANT_TEMP to 88.0, Sensor.FUEL_SYSTEM to 2.0)
        }
        assertEquals(TestLevel.OK, GuidedTests.o2(run(2)).level)        // ~2,5 Hz
        assertEquals(TestLevel.FAIL, GuidedTests.o2(run(40)).level)     // muy lenta
    }

    @Test fun fugaDeVacio() {
        fun run(idle: Double, high: Double) = samples(300) { _, t ->
            val hi = t >= 30_000
            mapOf(Sensor.STFT_B1 to 0.0, Sensor.LTFT_B1 to if (hi) high else idle, Sensor.RPM to if (hi) 2500.0 else 760.0,
                Sensor.COOLANT_TEMP to 88.0, Sensor.FUEL_SYSTEM to 2.0)
        }
        assertEquals(TestLevel.WARN, GuidedTests.vacuum(run(15.0, 3.0), GuidedTests.VACUUM).also { assertTrue(it.headline.contains("vacío")) }.level)
        assertEquals(TestLevel.OK, GuidedTests.vacuum(run(2.0, 1.0), GuidedTests.VACUUM).level)
        assertTrue(GuidedTests.vacuum(run(14.0, 13.0), GuidedTests.VACUUM).headline.contains("pobre"))
    }

    @Test fun rielDiesel() {
        fun run(idle: Double, peak: Double) = samples(150) { _, t ->
            mapOf(Sensor.FUEL_RAIL to if (t < 15_000) idle else peak, Sensor.RPM to if (t < 15_000) 750.0 else 3000.0)
        }
        assertEquals(TestLevel.OK, GuidedTests.rail(run(30.0, 90.0), GuidedTests.RAIL).level)
        assertEquals(TestLevel.FAIL, GuidedTests.rail(run(10.0, 40.0), GuidedTests.RAIL).level)
        assertEquals(TestLevel.WARN, GuidedTests.rail(run(30.0, 35.0), GuidedTests.RAIL).level)
    }

    @Test fun pruebasSegunElAuto() {
        val diesel = VehicleProfile(fuel = FuelType.DIESEL)
        val ids = GuidedTests.available(diesel, listOf(Sensor.RPM, Sensor.FUEL_RAIL, Sensor.PEDAL_D)).map { it.id }
        assertTrue("rail" in ids && "o2" !in ids && "vacuum" !in ids)
        val gas = GuidedTests.available(VehicleProfile(), listOf(Sensor.RPM, Sensor.O2_B1S1, Sensor.STFT_B1)).map { it.id }
        assertTrue("o2" in gas && "vacuum" in gas && "rail" !in gas && "pedal" !in gas)
    }
}

class RulesV07Test {
    @Test fun codigosPermanentesSinGuardadosLevantanAlerta() {
        val p = VehicleProfile()
        val samples = (0 until 40).map { Sample(it * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.COOLANT_TEMP to 88.0)) }
        val input = AnalysisInput(samples, emptyList(), emptyList(), null, p, RangeProfileFactory.build(p), listOf("P0420"))
        val f = RuleEngine.evaluate(input).firstOrNull { it.id == "permanent_dtc" }
        assertNotNull(f)
        val withStored = input.copy(storedDtcs = listOf("P0420"))
        assertNull(RuleEngine.evaluate(withStored).firstOrNull { it.id == "permanent_dtc" })
    }

    @Test fun lazoAbiertoNoCuentaComoMezclaMala() {
        val p = VehicleProfile()
        // correcciones altísimas pero en lazo abierto (4): no debe diagnosticar mezcla pobre
        val samples = (0 until 120).map {
            Sample(it * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.COOLANT_TEMP to 88.0, Sensor.SPEED to 0.0, Sensor.THROTTLE to 0.0,
                Sensor.STFT_B1 to 10.0, Sensor.LTFT_B1 to 15.0, Sensor.FUEL_SYSTEM to 4.0))
        }
        val input = AnalysisInput(samples, emptyList(), emptyList(), MonitorStatus(false, 0, 5, 0, false), p, RangeProfileFactory.build(p))
        assertTrue(RuleEngine.evaluate(input).none { it.id == "lean" || it.id == "rich" })
    }

    @Test fun borradoRecienteDetectadoPorTiempo() {
        val p = VehicleProfile()
        val samples = (0 until 40).map { Sample(it * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.TIME_SINCE_CLEAR to 30.0, Sensor.DIST_SINCE_CLEAR to 3400.0)) }
        val input = AnalysisInput(samples, emptyList(), emptyList(), MonitorStatus(false, 0, 6, 4, false), p, RangeProfileFactory.build(p))
        assertTrue(RuleEngine.evaluate(input).any { it.id == "codes_cleared" })
    }
}

class RulesV08Test {
    private val diesel = cl.faro.vehicle.VehicleProfile(fuel = FuelType.DIESEL, displacementL = 3.2, aspiration = cl.faro.vehicle.Aspiration.TURBO)
    private fun run(p: cl.faro.vehicle.VehicleProfile, extra: (Int) -> Map<Sensor, Double>) =
        RuleEngine.evaluate(AnalysisInput(
            (0 until 120).map { i ->
                Sample(i * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.COOLANT_TEMP to 88.0, Sensor.SPEED to 0.0, Sensor.THROTTLE to 0.0, Sensor.BARO to 100.0) + extra(i))
            }, emptyList(), emptyList(), null, p, RangeProfileFactory.build(p),
        )).map { it.id }

    @Test fun turboQueNoLlega() {
        val ids = run(diesel) { mapOf(Sensor.BOOST_CMD to 200.0, Sensor.BOOST_ACTUAL to 160.0) }
        assertTrue("boost_under" in ids)
        assertTrue("boost_under" !in run(diesel) { mapOf(Sensor.BOOST_CMD to 200.0, Sensor.BOOST_ACTUAL to 195.0) })
        assertTrue("boost_over" in run(diesel) { mapOf(Sensor.BOOST_CMD to 160.0, Sensor.BOOST_ACTUAL to 210.0) })
    }

    @Test fun rielYFiltroDeParticulas() {
        assertTrue("rail_low" in run(diesel) { mapOf(Sensor.FUEL_RAIL to 12.0) })
        assertTrue("rail_low" !in run(diesel) { mapOf(Sensor.FUEL_RAIL to 30.0) })
        assertTrue("dpf_loaded" in run(diesel) { mapOf(Sensor.DPF_DELTA_P to 6.5) })
        assertTrue("dpf_loaded" !in run(diesel) { mapOf(Sensor.DPF_DELTA_P to 1.2) })
    }

    @Test fun egrYCatalizador() {
        assertTrue("egr_error" in run(diesel) { mapOf(Sensor.EGR_CMD to 30.0, Sensor.EGR_ERROR to -40.0) })
        assertTrue("egr_error" !in run(diesel) { mapOf(Sensor.EGR_CMD to 30.0, Sensor.EGR_ERROR to 3.0) })
        val gas = cl.faro.vehicle.VehicleProfile()
        assertTrue("cat_hot" in run(gas) { mapOf(Sensor.CAT_TEMP_B1S1 to if (it > 100) 950.0 else 700.0) })
        assertTrue("cat_hot" !in run(gas) { mapOf(Sensor.CAT_TEMP_B1S1 to 700.0) })
    }
}

class ExpertTest {
    @Test fun resumenPorCondicionYRespuestaDelExperto() {
        val p = VehicleProfile()
        val samples = (0 until 100).map { i ->
            Sample(i * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.COOLANT_TEMP to 88.0, Sensor.SPEED to 0.0, Sensor.THROTTLE to 0.0,
                Sensor.LTFT_B1 to 12.0, Sensor.FUEL_SYSTEM to 2.0, Sensor.DIST_SINCE_CLEAR to 3400.0))
        }
        val input = AnalysisInput(samples, emptyList(), emptyList(), null, p, RangeProfileFactory.build(p))
        val json = cl.faro.diagnosis.ExpertSummary.build(input, null, null, emptyMap(), "CAN").toString()
        assertTrue(json.contains("\"ralenti_caliente\"") && json.contains("Corrección largo plazo B1"))
        assertTrue(json.contains("\"datos_generales\"") && json.contains("Km desde borrado"))
        assertTrue(json.contains("Lazo cerrado (% del tiempo)"))
        assertFalse(json.contains("KMHCT") )

        val res = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"summary":"Mezcla pobre en ralentí sin códigos.","overall":"regular","confidence":"media","model":"gemini-3.5-flash",
               "hypotheses":[{"title":"Fuga de vacío","system":"FUEL_AIR","probability":0.6,"severity":"WARNING","urgency":"pronto",
               "evidence":["LTFT +12 % en ralentí"],"against":[],"confirm":["Prueba de humo"],"repairKeys":["vacuum_leak","no_existe"]}],
               "normalForModel":[],"checks":["Revisar manguera PCV"],"suggestedTests":["vacuum"],"dataGaps":[]}"""
        ) as kotlinx.serialization.json.JsonObject
        val o = cl.faro.cloud.CloudClient.parseExpert(res, 1L)!!
        assertEquals("Fuga de vacío", o.hypotheses.single().title)
        assertEquals(cl.faro.diagnosis.Severity.WARNING, o.hypotheses.single().severity)
        assertEquals(listOf("vacuum_leak"), o.hypotheses.single().repairKeys)
        assertEquals(listOf("vacuum"), o.suggestedTests)
    }
}

class QuotesTest {
    @Test fun payloadParaElTallerYOfertas() {
        val p = VehicleProfile()
        val samples = (0 until 120).map { Sample(it * 1000L, mapOf(Sensor.RPM to 760.0, Sensor.COOLANT_TEMP to 88.0, Sensor.SPEED to 0.0,
            Sensor.THROTTLE to 0.0, Sensor.LTFT_B1 to 15.0, Sensor.STFT_B1 to 4.0, Sensor.FUEL_SYSTEM to 2.0)) }
        val input = AnalysisInput(samples, listOf("P0171"), emptyList(), MonitorStatus(true, 1, 5, 0, false), p, RangeProfileFactory.build(p))
        val r = cl.faro.diagnosis.DiagnosisEngine.analyze(input, 120_000, 2026)
        val json = cl.faro.diagnosis.QuotePayload.build(r, listOf("P0171"), emptyList(), listOf("P0420"), null).toString()
        assertTrue(json.contains("\"code\":\"P0171\"") && json.contains("\"kind\":\"permanent\""))
        assertTrue(json.contains("\"findings\"") && json.contains("\"causes\"") && json.contains("\"health\""))
        assertFalse(json.contains("vin", ignoreCase = true))

        val res = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"aaaaaaaa-0000-0000-0000-000000000001","estado":"abierta","expira":"2026-12-10T12:00:00Z","ofertas":[
               {"id":"c2","taller":"Taller B","distancia_km":5.2,"total_clp":180000,"items":[{"nombre":"Inyector","repuestos_clp":150000,"mano_obra_clp":30000}],"plazo_dias":3,"retiro":false,"mensaje":"","estado":"enviada","contacto":null},
               {"id":"c1","taller":"Taller A","distancia_km":2.8,"total_clp":100000,"items":[],"plazo_dias":1,"retiro":true,"mensaje":"Incluye diagnóstico","estado":"enviada","contacto":null}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val st = cl.faro.diagnosis.QuotePayload.parseStatus(res)!!
        assertTrue(st.open)
        assertEquals(listOf("Taller A", "Taller B"), st.offers.map { it.workshop })   // ordenadas por precio
        assertEquals(150000L, st.offers[1].items.single().partsClp)
        assertNull(st.accepted)
    }
}

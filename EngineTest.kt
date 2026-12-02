package cl.faro

import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.DiagnosisEngine
import cl.faro.diagnosis.Sample
import cl.faro.obd.Elm327
import cl.faro.obd.ElmParser
import cl.faro.obd.Sensor
import cl.faro.obd.SimulatedTransport
import cl.faro.obd.SimulatedTransport.Scenario
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VinDecoder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElmParserTest {
    @Test fun vinCan() = assertEquals(
        "KMHCT41BAEU123456",
        ElmParser.parseVin("014\r0: 49 02 01 4B 4D 48\r1: 43 54 34 31 42 41 45\r2: 55 31 32 33 34 35 36\r\r"),
    )

    @Test fun vinNonCan() = assertEquals(
        "1G1JC5444R7252367",
        ElmParser.parseVin("49 02 01 00 00 00 31\r49 02 02 47 31 4A 43\r49 02 03 35 34 34 34\r49 02 04 52 37 32 35\r49 02 05 32 33 36 37\r"),
    )

    @Test fun dtcs() {
        assertEquals(listOf("P0171", "P0300"), ElmParser.parseDtcs("43 02 01 71 03 00\r", 3, true))
        assertEquals(listOf("P0133"), ElmParser.parseDtcs("43 01 33 00 00 00 00\r", 3, false))
        assertTrue(ElmParser.parseDtcs("43 00\r", 3, true).isEmpty())
        assertEquals("U0100", ElmParser.decodeDtc(0xC1, 0x00))
    }

    @Test fun rpm() {
        val data = ElmParser.parseMode01("SEARCHING...\r41 0C 1A F8\r", 0x0C, 2)
        assertEquals(1726.0, Sensor.RPM.decode(data!!), 0.01)
    }
}

class VinDecoderTest {
    @Test fun hyundai() {
        val i = VinDecoder.decode("KMHCT41BAEU123456", 2026)
        assertEquals("Hyundai", i.make)
        assertEquals(2014, i.year)
    }

    @Test fun northAmericaCheckDigit() {
        val i = VinDecoder.decode("1G1JC5444R7252367", 2026)
        assertEquals(true, i.checkDigitOk)
        assertEquals(1994, i.year)
    }

    @Test fun invalid() = assertTrue(VinDecoder.decode("ABC", 2026).problems.isNotEmpty())
}

/** Corre cada escenario del simulador ~10 minutos (tiempo virtual) y verifica el diagnóstico. */
class DiagnosisScenariosTest {

    private fun run(sc: Scenario): AnalysisResult = runBlocking {
        var now = 1_000_000L
        val t = SimulatedTransport(sc, timeScale = 6.0, clock = { now }, latencyMs = 0)
        t.connect()
        val elm = Elm327(t)
        elm.initialize()
        val pids = elm.supportedPids()
        val sensors = Sensor.entries.filter { it.pid > 0 && it.pid in pids }
        val profile = VinDecoder.toProfile(VinDecoder.decode(elm.readVin()!!, 2026), null)
        val ranges = RangeProfileFactory.build(profile)
        val stored = elm.readStoredDtcs()
        val pending = elm.readPendingDtcs()
        val monitor = elm.readMonitorStatus()
        val latest = mutableMapOf<Sensor, Double>()
        val samples = mutableListOf<Sample>()
        repeat(600) { cycle ->
            val list = if (cycle % 8 == 0) sensors + Sensor.BATTERY_VOLTAGE else sensors.filter { it.fast }
            for (s in list) { elm.readSensor(s)?.let { latest[s] = it }; now += 60 }
            samples += Sample(now, latest.toMap())
        }
        DiagnosisEngine.analyze(AnalysisInput(samples, stored, pending, monitor, profile, ranges), now, 2026)
    }

    private fun topCause(r: AnalysisResult) = r.nextRepair?.causes?.first()?.repair?.key

    @Test fun healthy() {
        val r = run(Scenario.HEALTHY)
        assertTrue(r.findings.isEmpty())
        assertEquals(100, r.health.score)
    }

    @Test fun vacuumLeak() = assertEquals("vacuum_leak", topCause(run(Scenario.VACUUM_LEAK)))

    @Test fun thermostat() = assertEquals("thermostat", topCause(run(Scenario.THERMOSTAT_OPEN)))

    @Test fun alternatorWithoutCheckEngine() {
        val r = run(Scenario.WEAK_ALTERNATOR)
        assertEquals("alternator", topCause(r))
        assertTrue(r.findings.none { it.finding.dtc != null })
    }

    @Test fun catalyst() = assertEquals("catalytic_converter", topCause(run(Scenario.CATALYST)))

    @Test fun misfire() {
        val r = run(Scenario.MISFIRE)
        assertNotNull(r.findings.firstOrNull { it.finding.id == "rough_idle" })
        assertTrue(r.health.score < 80)
    }
}

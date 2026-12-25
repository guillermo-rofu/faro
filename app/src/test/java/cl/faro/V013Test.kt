package cl.faro

import cl.faro.diagnosis.CheckStatus
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.Sample
import cl.faro.diagnosis.Symptoms
import cl.faro.diagnosis.TestLevel
import cl.faro.diagnosis.TestVerdict
import cl.faro.obd.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GearboxTest {
    // relaciones típicas (rpm por km/h) de una caja de 5 marchas
    private val ratios = listOf(130.0, 75.0, 50.0, 37.0, 29.0)

    private fun drive(slipAt: Set<Int> = emptySet()): List<Sample> {
        val out = mutableListOf<Sample>()
        var t = 0L; var kmh = 10.0; var gear = 0
        for (i in 0 until 140) {
            if (kmh > listOf(20.0, 35.0, 50.0, 65.0, 999.0)[gear] && gear < 4) gear++
            kmh = if (i < 100) kmh + 0.6 else kmh   // acelera y luego crucero
            var rpm = kmh * ratios[gear]
            if (i in slipAt) rpm += 600            // revoluciones que se disparan sin acelerar
            out += Sample(t, mapOf(Sensor.RPM to rpm, Sensor.SPEED to kmh, Sensor.THROTTLE to 40.0))
            t += 700
        }
        return out
    }

    @Test fun cajaSanaDaRelacionesFirmes() {
        val v = GuidedTests.gearbox(drive())
        assertEquals(v.details.toString(), TestLevel.OK, v.level)
        assertTrue(v.details.first().contains("Marchas reconocidas: 5") || v.details.first().contains("Marchas reconocidas: 4"))
    }

    @Test fun cajaQuePatinaSeDetecta() {
        val v = GuidedTests.gearbox(drive(slipAt = setOf(40, 70, 110)))
        assertEquals(v.details.toString(), TestLevel.FAIL, v.level)
        assertTrue("transmission_service" in v.repairKeys)
    }

    @Test fun sinManejarEsInconclusa() {
        val idle = (0 until 50).map { Sample(it * 700L, mapOf(Sensor.RPM to 800.0, Sensor.SPEED to 0.0)) }
        assertEquals(TestLevel.INCONCLUSIVE, GuidedTests.gearbox(idle).level)
    }
}

class SteeringTest {
    private fun run(dipRpm: Double, dropV: Double) = (0 until 43).map { i ->
        val s = i * 0.7
        val turning = s in 11.0..26.0
        Sample((s * 1000).toLong(), mapOf(Sensor.RPM to if (turning) 780.0 - dipRpm else 780.0, Sensor.BATTERY_VOLTAGE to if (turning) 14.1 - dropV else 14.1))
    }

    @Test fun correaQuePatinaAlGirar() {
        val v = GuidedTests.steering(run(220.0, 0.8))
        assertEquals(TestLevel.WARN, v.level)
        assertTrue("drive_belt" in v.repairKeys)
    }

    @Test fun correaSana() = assertEquals(TestLevel.OK, GuidedTests.steering(run(40.0, 0.1)).level)
}

class SymptomsTest {
    @Test fun chillidoAlDoblarRecomiendaLaPruebaYLaConfirma() {
        val avail = GuidedTests.all
        assertEquals("steering", Symptoms.recommendedTests(setOf("squeal_turn"), avail).first().id)
        assertTrue(Sensor.BATTERY_VOLTAGE in Symptoms.focusSensors(setOf("squeal_turn")))
        val pending = Symptoms.check(setOf("squeal_turn"), null, emptyMap(), avail).single()
        assertEquals(CheckStatus.PENDING, pending.status)
        assertTrue(pending.lines.any { it.contains("Correa y dirección") })
        val confirmed = Symptoms.check(setOf("squeal_turn"), null, mapOf("steering" to TestVerdict(TestLevel.WARN, "La correa o la dirección se esfuerzan de más", emptyList())), avail).single()
        assertEquals(CheckStatus.CONFIRMED, confirmed.status)
        val cleared = Symptoms.check(setOf("squeal_turn"), null, mapOf("steering" to TestVerdict(TestLevel.OK, "La correa no mostró patinaje al girar", emptyList())), avail).single()
        assertEquals(CheckStatus.NOT_SEEN, cleared.status)
        assertTrue(cleared.lines.last().contains("4HLc"))
    }

    @Test fun ruidosQueElEscanerNoVeLoDicen() {
        val c = Symptoms.check(setOf("click_turn"), null, emptyMap(), GuidedTests.all).single()
        assertTrue(c.lines.any { it.contains("homocinética") })
    }
}

class SymptomTextTest {
    @Test fun entiendeElChillidoSinInternet() {
        val t = Symptoms.match("cuando acelero y doblo suena un chillido muy feo")
        assertEquals(listOf("squeal_turn"), t.ids)
        assertTrue(t.summary.contains("chillido"))
    }

    @Test fun variasCosasALaVez() {
        val t = Symptoms.match("le cuesta partir en las mañanas y sale humo negro")
        assertTrue("hard_start" in t.ids && "smoke" in t.ids)
    }

    @Test fun nadaReconocible() = assertTrue(Symptoms.match("hola").ids.isEmpty())
}

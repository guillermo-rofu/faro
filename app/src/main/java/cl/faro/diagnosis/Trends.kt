package cl.faro.diagnosis

import cl.faro.obd.Sensor
import java.util.Locale

/**
 * Números clave de una sesión que se guardan en el historial del auto para comparar sesión a sesión.
 * Solo números técnicos: sin VIN ni ubicación.
 */
object SessionMetrics {
    const val RESTING_V = "resting_v"
    const val CHARGING_V = "charging_v"
    const val LTFT_B1 = "ltft_b1"
    const val MAX_COOLANT = "max_coolant"
    const val IDLE_THROTTLE = "idle_throttle"
    const val IDLE_MAF = "idle_maf"
    const val WARMUP_MIN = "warmup_min"
    const val IDLE_RAIL = "idle_rail"

    fun compute(input: AnalysisInput): Map<String, Double> {
        val v = RuleEngine.View(input)
        val out = linkedMapOf<String, Double>()
        v.stats(v.engineOff, Sensor.BATTERY_VOLTAGE, 5)?.let { out[RESTING_V] = it.mean }
        (v.stats(v.running, Sensor.BATTERY_VOLTAGE, 8) ?: v.stats(v.running, Sensor.MODULE_VOLTAGE, 8))?.let { out[CHARGING_V] = it.mean }
        v.statsOf(v.warm) { s -> if (s[Sensor.FUEL_SYSTEM]?.toInt()?.let { it == 2 || it == 16 } != false) s[Sensor.LTFT_B1] else null }
            ?.let { out[LTFT_B1] = it.mean }
        v.stats(v.running, Sensor.COOLANT_TEMP, 5)?.let { out[MAX_COOLANT] = it.max }
        v.stats(v.warmIdle, Sensor.THROTTLE)?.let { out[IDLE_THROTTLE] = it.mean }
        v.stats(v.warmIdle, Sensor.MAF)?.let { out[IDLE_MAF] = it.mean }
        v.statsOf(v.warmIdle, 8) { it[Sensor.FUEL_RAIL] ?: it[Sensor.FUEL_RAIL_ABS] }?.let { out[IDLE_RAIL] = it.mean }
        // minutos hasta llegar a temperatura de trabajo, solo si la sesión partió con el motor frío
        val run = v.running.sortedBy { it.t }
        val startTemp = run.firstOrNull { it[Sensor.COOLANT_TEMP] != null }?.get(Sensor.COOLANT_TEMP)
        if (startTemp != null && startTemp < 40) {
            run.firstOrNull { (it[Sensor.COOLANT_TEMP] ?: 0.0) >= input.ranges.thermostatMin }?.let { hot ->
                out[WARMUP_MIN] = (hot.t - run.first().t) / 60_000.0
            }
        }
        return out
    }
}

/**
 * Tendencias: comparan la sesión de hoy con las anteriores del mismo auto para avisar ANTES de que algo falle.
 * Necesitan al menos 3 días distintos con datos y 14 días de historia. Siempre son avisos (no fallas).
 */
object Trends {

    private const val DAY = 86_400_000L

    private data class Point(val day: Double, val value: Double)

    /** Pendiente por 30 días (mínimos cuadrados), con el primer y último valor para explicarla. */
    private data class Slope(val perMonth: Double, val first: Double, val last: Double, val days: Int)

    private fun slope(points: List<Point>): Slope? {
        if (points.size < 3) return null
        val span = points.last().day - points.first().day
        if (span < 14) return null
        val mx = points.map { it.day }.average()
        val my = points.map { it.value }.average()
        val den = points.sumOf { (it.day - mx) * (it.day - mx) }
        if (den == 0.0) return null
        val b = points.sumOf { (it.day - mx) * (it.value - my) } / den
        return Slope(b * 30, points.first().value, points.last().value, span.toInt())
    }

    fun evaluate(input: AnalysisInput, current: Map<String, Double>, now: Long): List<Finding> {
        if (input.history.isEmpty()) return emptyList()
        // un punto por día (el último), más la sesión actual
        val all = input.history.map { it.timestamp to it.metrics } + (now to current)
        val daily = all.groupBy { it.first / DAY }.toSortedMap().map { (_, l) -> l.maxBy { it.first } }

        fun series(key: String) = daily.mapNotNull { (t, m) -> m[key]?.let { Point(t / DAY.toDouble(), it) } }
        val out = mutableListOf<Finding>()
        fun trend(id: String, title: String, system: VehicleSystem, ev: String, causes: List<Cause>, rec: String) {
            out += Finding(
                id = "trend_$id", title = title, system = system, severity = Severity.INFO, confidence = 0.6,
                evidence = listOf(ev), causes = causes, recommendation = rec, kind = FindingKind.TREND,
            )
        }

        slope(series(SessionMetrics.RESTING_V))?.let { s ->
            if (s.perMonth <= -0.1 && s.last < 12.5) trend(
                "battery", "Tu batería se está debilitando", VehicleSystem.ELECTRICAL,
                "El voltaje en reposo bajó de ${f2(s.first)} a ${f2(s.last)} V en ${s.days} días.",
                listOf(Cause("battery", 0.8), Cause("electrical_diag", 0.2)),
                "Haz la prueba guiada de batería. Conviene revisarla antes del invierno: el frío es cuando falla.",
            )
        }
        slope(series(SessionMetrics.LTFT_B1))?.let { s ->
            if (s.perMonth >= 3) trend(
                "fuel_trim", "La mezcla se está empobreciendo de a poco", VehicleSystem.ENGINE,
                "La corrección de combustible de largo plazo pasó de ${pct(s.first)} a ${pct(s.last)} en ${s.days} días.",
                listOf(Cause("maf_clean", 0.35), Cause("vacuum_leak", 0.3), Cause("injector_cleaning", 0.2), Cause("o2_upstream", 0.15)),
                "Todavía no es una falla. Una limpieza del sensor MAF en la próxima mantención suele frenarlo.",
            )
        }
        slope(series(SessionMetrics.IDLE_THROTTLE))?.let { s ->
            if (s.perMonth >= 1) trend(
                "throttle", "El cuerpo de aceleración se está ensuciando", VehicleSystem.ENGINE,
                "En ralentí la mariposa abre cada vez más: de ${s.first.toInt()} % a ${s.last.toInt()} % en ${s.days} días.",
                listOf(Cause("throttle_body_clean", 0.8), Cause("vacuum_leak", 0.2)),
                "Pide limpieza del cuerpo de aceleración en la próxima mantención (es económica).",
            )
        }
        slope(series(SessionMetrics.MAX_COOLANT))?.let { s ->
            if (s.perMonth >= 2 && s.last >= input.ranges.coolantWarn - 10) trend(
                "coolant", "El motor trabaja cada vez más caliente", VehicleSystem.COOLING,
                "La temperatura máxima subió de ${s.first.toInt()} a ${s.last.toInt()} °C en ${s.days} días.",
                listOf(Cause("radiator", 0.4), Cause("coolant_flush", 0.35), Cause("radiator_fan", 0.25)),
                "Revisa el nivel de refrigerante y pide limpiar el radiador antes del verano.",
            )
        }
        slope(series(SessionMetrics.WARMUP_MIN))?.let { s ->
            if (s.perMonth >= 2) trend(
                "warmup", "El motor demora cada vez más en calentar", VehicleSystem.COOLING,
                "Pasó de ${s.first.toInt()} a ${s.last.toInt()} minutos para llegar a temperatura en ${s.days} días.",
                listOf(Cause("thermostat", 0.8), Cause("ect_sensor", 0.2)),
                "Suele ser el termostato que empieza a quedarse abierto. Reparación económica.",
            )
        }
        slope(series(SessionMetrics.IDLE_MAF))?.let { s ->
            if (s.first > 0 && s.perMonth / s.first <= -0.08) trend(
                "air_filter", "Entra cada vez menos aire al motor", VehicleSystem.ENGINE,
                "El flujo de aire en ralentí bajó de ${f2(s.first)} a ${f2(s.last)} g/s en ${s.days} días.",
                listOf(Cause("air_filter", 0.6), Cause("maf_clean", 0.4)),
                "Revisa el filtro de aire; si está limpio, el sensor MAF puede estar sucio.",
            )
        }
        slope(series(SessionMetrics.IDLE_RAIL))?.let { s ->
            if (input.ranges.isDiesel && s.first > 0 && s.perMonth / s.first <= -0.08) trend(
                "rail", "La presión del riel diésel va bajando", VehicleSystem.DIESEL_TURBO,
                "En ralentí bajó de ${s.first.toInt()} a ${s.last.toInt()} MPa en ${s.days} días.",
                listOf(Cause("fuel_filter", 0.5), Cause("fuel_pump", 0.25), Cause("injector_replace", 0.25)),
                "Cambia el filtro de petróleo en la próxima mantención y vuelve a medir.",
            )
        }
        return out
    }

    private fun f2(x: Double) = "%.2f".format(Locale.US, x)
    private fun pct(x: Double) = (if (x >= 0) "+" else "") + "%.1f".format(Locale.US, x) + " %"
}

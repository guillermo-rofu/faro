package cl.faro.vehicle

import cl.faro.obd.Sensor

enum class RangeStatus { OK, WARN, CRIT, UNKNOWN }

/** Condición de manejo en la que aplica un rango. */
enum class Condition(val label: String) {
    RUNNING("Motor en marcha"),
    WARM("Motor en temperatura"),
    WARM_IDLE("Ralentí con motor caliente"),
    ENGINE_OFF("Contacto ON, motor apagado"),
}

data class Band(
    val critLow: Double? = null,
    val warnLow: Double? = null,
    val warnHigh: Double? = null,
    val critHigh: Double? = null,
) {
    fun status(v: Double): RangeStatus = when {
        critLow != null && v < critLow -> RangeStatus.CRIT
        critHigh != null && v > critHigh -> RangeStatus.CRIT
        warnLow != null && v < warnLow -> RangeStatus.WARN
        warnHigh != null && v > warnHigh -> RangeStatus.WARN
        else -> RangeStatus.OK
    }

    fun describe(unit: String): String {
        val lo = warnLow?.let { fmt(it) }
        val hi = warnHigh?.let { fmt(it) }
        return when {
            lo != null && hi != null -> "$lo a $hi $unit"
            lo != null -> "mayor a $lo $unit"
            hi != null -> "menor a $hi $unit"
            else -> "—"
        }
    }

    private fun fmt(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(java.util.Locale.US, v)
}

data class SensorRange(val sensor: Sensor, val condition: Condition, val band: Band, val note: String = "")

/** Estado instantáneo del motor, usado para elegir qué rango aplicar a cada lectura en vivo. */
data class LiveContext(val running: Boolean, val warm: Boolean, val idle: Boolean) {
    fun matches(c: Condition) = when (c) {
        Condition.RUNNING -> running
        Condition.WARM -> running && warm
        Condition.WARM_IDLE -> running && warm && idle
        Condition.ENGINE_OFF -> !running
    }

    companion object {
        fun from(values: Map<Sensor, Double>, profile: RangeProfile): LiveContext {
            val rpm = values[Sensor.RPM] ?: 0.0
            val speed = values[Sensor.SPEED] ?: 0.0
            val coolant = values[Sensor.COOLANT_TEMP] ?: 0.0
            val throttle = values[Sensor.THROTTLE] ?: 0.0
            val running = rpm > 400
            return LiveContext(
                running = running,
                warm = coolant >= profile.warmThreshold,
                idle = running && speed < 3 && throttle < 20,
            )
        }
    }
}

/**
 * Rangos de funcionamiento ajustados al vehículo (marca, año, combustible, cilindrada, turbo).
 * Son rangos de referencia de ingeniería, no la ficha exacta de fábrica de cada motor.
 */
data class RangeProfile(
    val ranges: List<SensorRange>,
    val idleRpm: ClosedFloatingPointRange<Double>,
    val warmThreshold: Double,
    val thermostatMin: Double,
    val coolantWarn: Double,
    val coolantCrit: Double,
    val trimWarn: Double,
    val trimCrit: Double,
    val mafIdle: ClosedFloatingPointRange<Double>,
    val mapIdleWarn: Double,
    val chargingLowWarn: Double,
    val chargingLowCrit: Double,
    val chargingHigh: Double,
    val restingLowWarn: Double,
    val restingLowCrit: Double,
    val smartCharging: Boolean,
    val usesFuelTrims: Boolean,
    val isDiesel: Boolean,
    val isTurbo: Boolean,
    val isHybrid: Boolean,
    val notes: List<String>,
) {
    fun status(sensor: Sensor, value: Double, ctx: LiveContext): RangeStatus {
        val applicable = ranges.filter { it.sensor == sensor && ctx.matches(it.condition) }
        if (applicable.isEmpty()) return RangeStatus.UNKNOWN
        return applicable.map { it.band.status(value) }.maxByOrNull { it.ordinal } ?: RangeStatus.UNKNOWN
    }
}

object RangeProfileFactory {

    private val mapControlledThermostat = setOf(BrandFamily.VAG, BrandFamily.BMW_MINI, BrandFamily.MERCEDES, BrandFamily.PORSCHE)
    private val smartChargingBrands = setOf(
        BrandFamily.VAG, BrandFamily.BMW_MINI, BrandFamily.MERCEDES, BrandFamily.FORD, BrandFamily.MAZDA,
        BrandFamily.HYUNDAI_KIA, BrandFamily.VOLVO, BrandFamily.JLR, BrandFamily.STELLANTIS, BrandFamily.RENAULT,
        BrandFamily.PORSCHE,
    )

    fun build(p: VehicleProfile): RangeProfile {
        val notes = mutableListOf<String>()
        val diesel = p.fuel == FuelType.DIESEL
        val hybrid = p.fuel == FuelType.HYBRID
        val turbo = p.aspiration == Aspiration.TURBO
        val old = p.year in 1..2004

        // Ralentí
        var idleLo = 600.0
        var idleHi = 950.0
        if (p.displacementL <= 1.3) { idleLo = 650.0; idleHi = 1000.0; notes += "Motor pequeño (≤1.3 L): ralentí normal algo más alto." }
        if (p.cylinders >= 6) { idleLo = 550.0; idleHi = 850.0 }
        if (diesel) { idleLo = 650.0; idleHi = 950.0 }
        if (old) { idleHi += 50; notes += "Año ${p.year}: se amplía la tolerancia de ralentí y correcciones de mezcla." }

        // Refrigeración
        var thermostatMin = 78.0
        var coolantWarn = 108.0
        var coolantCrit = 115.0
        if (p.family in mapControlledThermostat) {
            coolantWarn = 115.0; coolantCrit = 120.0
            notes += "${p.make}: termostato controlado electrónicamente, puede operar normalmente hasta ~112 °C."
        }
        if (p.family == BrandFamily.TOYOTA || p.family == BrandFamily.HONDA) {
            coolantWarn = 106.0
        }
        if (diesel) thermostatMin = 72.0
        if (hybrid) { thermostatMin = 65.0; notes += "Híbrido: el motor se apaga seguido, se relajan los criterios de temperatura y ralentí." }

        // Mezcla
        val trimWarn = if (old) 12.0 else 10.0
        val trimCrit = if (old) 22.0 else 20.0
        val usesTrims = !diesel
        if (diesel) notes += "Diésel: no se evalúan correcciones de mezcla ni sondas O2 de banda estrecha."

        // Aire
        val mafIdle = (p.displacementL * 0.65)..(p.displacementL * 2.2)
        val mapIdleWarn = if (diesel) 200.0 else 50.0

        // Carga eléctrica
        val smart = p.year >= 2014 && p.family in smartChargingBrands
        val chargingLowWarn = if (smart) 12.4 else 13.1
        val chargingLowCrit = if (smart) 12.0 else 12.5
        if (smart) notes += "${p.make} ${p.year}: carga inteligente de batería; voltajes de 12,5–13 V en marcha pueden ser normales."

        if (turbo) notes += "Turbo: se evalúa presión de sobrealimentación a alta carga."
        notes += "Cilindrada ${"%.1f".format(java.util.Locale.US, p.displacementL)} L: flujo de aire esperado en ralentí ${"%.1f".format(java.util.Locale.US, mafIdle.start)}–${"%.1f".format(java.util.Locale.US, mafIdle.endInclusive)} g/s."

        val r = mutableListOf<SensorRange>()
        r += SensorRange(Sensor.COOLANT_TEMP, Condition.WARM, Band(warnLow = thermostatMin - 8, warnHigh = coolantWarn, critHigh = coolantCrit))
        if (!hybrid) r += SensorRange(Sensor.RPM, Condition.WARM_IDLE, Band(critLow = idleLo - 150, warnLow = idleLo, warnHigh = idleHi, critHigh = idleHi + 400))
        if (usesTrims) {
            for (s in listOf(Sensor.LTFT_B1, Sensor.LTFT_B2)) {
                r += SensorRange(s, Condition.WARM, Band(-trimCrit, -trimWarn, trimWarn, trimCrit))
            }
            for (s in listOf(Sensor.STFT_B1, Sensor.STFT_B2)) {
                r += SensorRange(s, Condition.WARM, Band(-25.0, -15.0, 15.0, 25.0), "Oscila normalmente; importa la tendencia")
            }
            r += SensorRange(Sensor.MAF, Condition.WARM_IDLE, Band(warnLow = mafIdle.start, warnHigh = mafIdle.endInclusive))
            r += SensorRange(Sensor.MAP, Condition.WARM_IDLE, Band(warnLow = 18.0, warnHigh = mapIdleWarn, critHigh = mapIdleWarn + 15))
            r += SensorRange(Sensor.TIMING_ADVANCE, Condition.WARM_IDLE, Band(warnLow = -5.0, warnHigh = 25.0))
            r += SensorRange(Sensor.O2_B1S2, Condition.WARM, Band(warnLow = 0.1, warnHigh = 0.95), "Debe ser estable")
            r += SensorRange(Sensor.LAMBDA_B1S1, Condition.WARM, Band(0.85, 0.93, 1.07, 1.15))
        }
        r += SensorRange(Sensor.BATTERY_VOLTAGE, Condition.RUNNING, Band(chargingLowCrit, chargingLowWarn, 14.9, 15.5))
        r += SensorRange(Sensor.MODULE_VOLTAGE, Condition.RUNNING, Band(chargingLowCrit, chargingLowWarn, 14.9, 15.5))
        r += SensorRange(Sensor.BATTERY_VOLTAGE, Condition.ENGINE_OFF, Band(critLow = 12.0, warnLow = 12.35, warnHigh = 13.2))
        r += SensorRange(Sensor.INTAKE_TEMP, Condition.RUNNING, Band(warnLow = -30.0, warnHigh = 65.0, critHigh = 80.0))
        r += SensorRange(Sensor.OIL_TEMP, Condition.WARM, Band(warnLow = 60.0, warnHigh = 125.0, critHigh = 135.0))
        r += SensorRange(Sensor.ENGINE_LOAD, Condition.WARM_IDLE, Band(warnLow = 10.0, warnHigh = 40.0))
        r += SensorRange(Sensor.DIST_MIL, Condition.RUNNING, Band(warnHigh = 0.5, critHigh = 500.0))

        return RangeProfile(
            ranges = r,
            idleRpm = idleLo..idleHi,
            warmThreshold = if (hybrid) 60.0 else 70.0,
            thermostatMin = thermostatMin,
            coolantWarn = coolantWarn,
            coolantCrit = coolantCrit,
            trimWarn = trimWarn,
            trimCrit = trimCrit,
            mafIdle = mafIdle,
            mapIdleWarn = mapIdleWarn,
            chargingLowWarn = chargingLowWarn,
            chargingLowCrit = chargingLowCrit,
            chargingHigh = 15.0,
            restingLowWarn = 12.35,
            restingLowCrit = 12.0,
            smartCharging = smart,
            usesFuelTrims = usesTrims,
            isDiesel = diesel,
            isTurbo = turbo,
            isHybrid = hybrid,
            notes = notes,
        )
    }
}

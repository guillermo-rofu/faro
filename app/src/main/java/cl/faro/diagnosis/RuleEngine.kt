package cl.faro.diagnosis

import cl.faro.obd.Sensor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Motor de reglas multisensor. Detecta patrones fuera de rango aunque no haya check engine.
 * Corre 100% en el teléfono: sin internet, sin IA en la nube, costo cero por diagnóstico.
 *
 * Cada regla compara el comportamiento del motor en distintas condiciones (ralentí en caliente, crucero,
 * alta carga, motor apagado) contra los rangos del vehículo ([cl.faro.vehicle.RangeProfile]).
 */
object RuleEngine {

    private const val MIN_N = 15

    class Stats(values: List<Double>) {
        val n = values.size
        val mean = values.average()
        val std = sqrt(values.sumOf { (it - mean) * (it - mean) } / max(1, n - 1))
        val min = values.min()
        val max = values.max()
    }

    /** Subconjuntos de lecturas según condición de manejo. */
    class View(val input: AnalysisInput) {
        val r = input.ranges
        val samples = input.samples
        val running = samples.filter { (it[Sensor.RPM] ?: 0.0) > 400 }
        val warm = running.filter { (it[Sensor.COOLANT_TEMP] ?: 0.0) >= r.warmThreshold }
        val warmIdle = warm.filter { (it[Sensor.SPEED] ?: 0.0) < 3 && (it[Sensor.THROTTLE] ?: 0.0) < 20 }
        val cruise = warm.filter {
            val speed = it[Sensor.SPEED] ?: 0.0
            val rpm = it[Sensor.RPM] ?: 0.0
            val load = it[Sensor.ENGINE_LOAD] ?: 40.0
            speed in 35.0..120.0 && rpm in 1300.0..3800.0 && load in 15.0..80.0
        }
        val highLoad = warm.filter { (it[Sensor.ENGINE_LOAD] ?: 0.0) >= 75 && (it[Sensor.RPM] ?: 0.0) >= 2500 }
        val engineOff = samples.filter { it.v.containsKey(Sensor.RPM) && (it[Sensor.RPM] ?: 0.0) < 100 }

        val runningMinutes: Double = run {
            val real = if (running.size >= 2) (running.last().t - running.first().t) / 60_000.0 else 0.0
            val ecu = (samples.lastOrNull()?.get(Sensor.RUN_TIME) ?: 0.0) / 60.0
            max(real, ecu)
        }

        fun stats(list: List<Sample>, s: Sensor, minN: Int = MIN_N): Stats? =
            list.mapNotNull { it[s] }.takeIf { it.size >= minN }?.let { Stats(it) }

        fun statsOf(list: List<Sample>, minN: Int = MIN_N, f: (Sample) -> Double?): Stats? =
            list.mapNotNull(f).takeIf { it.size >= minN }?.let { Stats(it) }

        fun totalTrim(s: Sample, bank: Int): Double? {
            // En lazo abierto (motor frío, plena carga, freno motor) las correcciones no significan nada
            s[Sensor.FUEL_SYSTEM]?.let { if (it.toInt() != 2 && it.toInt() != 16) return null }
            val st = if (bank == 1) s[Sensor.STFT_B1] else s[Sensor.STFT_B2]
            val lt = if (bank == 1) s[Sensor.LTFT_B1] else s[Sensor.LTFT_B2]
            if (st == null && lt == null) return null
            return (st ?: 0.0) + (lt ?: 0.0)
        }

        fun latest(s: Sensor): Double? = samples.lastOrNull { it.v.containsKey(s) }?.get(s)
    }

    fun evaluate(input: AnalysisInput): List<Finding> {
        val v = View(input)
        val out = mutableListOf<Finding>()
        if (v.r.usesFuelTrims) {
            fuelTrims(v)?.let(out::add)
            bankImbalance(v)?.let(out::add)
            mafPlausibility(v)?.let(out::add)
            mapAtIdle(v)?.let(out::add)
            upstreamO2(v)?.let(out::add)
            catalyst(v)?.let(out::add)
            timing(v)?.let(out::add)
        }
        out += idle(v)
        overheating(v)?.let(out::add)
        thermostatOpen(v)?.let(out::add)
        out += charging(v)
        boost(v)?.let(out::add)
        oilTemp(v)?.let(out::add)
        codesCleared(v)?.let(out::add)
        permanentCodes(v)?.let(out::add)
        boostTracking(v)?.let(out::add)
        railPressure(v)?.let(out::add)
        egrError(v)?.let(out::add)
        dpfLoad(v)?.let(out::add)
        catalystTemp(v)?.let(out::add)
        return out
    }

    // ---------------- Reglas ----------------

    private fun fuelTrims(v: View): Finding? {
        val idle = v.statsOf(v.warmIdle) { v.totalTrim(it, 1) }
        val cruise = v.statsOf(v.cruise) { v.totalTrim(it, 1) }
        if (idle == null && cruise == null) return null
        val warn = v.r.trimWarn
        val crit = v.r.trimCrit
        val idleM = idle?.mean
        val cruiseM = cruise?.mean
        val worstLean = listOfNotNull(idleM, cruiseM).max()
        val worstRich = listOfNotNull(idleM, cruiseM).min()
        val evidence = mutableListOf<String>()
        idleM?.let { evidence += "Corrección total de mezcla en ralentí: ${pct(it)} (normal ±${warn.toInt()}%)." }
        cruiseM?.let { evidence += "Corrección total en crucero: ${pct(it)}." }

        if (worstLean > warn) {
            val mafLow = v.stats(v.warmIdle, Sensor.MAF)?.let { it.mean < v.r.mafIdle.start } == true
            val causes: List<Cause>
            if (idleM != null && cruiseM != null && idleM - cruiseM > 6) {
                evidence += "La mezcla mejora al subir la carga: patrón típico de entrada de aire falso (vacío)."
                causes = listOf(Cause("vacuum_leak", 0.55), Cause("pcv_valve", 0.2), Cause("intake_gasket", 0.15), Cause("maf_clean", 0.1))
            } else if (mafLow) {
                evidence += "El flujo de aire medido en ralentí es menor al esperado para este motor."
                causes = listOf(Cause("maf_clean", 0.4), Cause("vacuum_leak", 0.2), Cause("maf_replace", 0.15), Cause("fuel_filter", 0.15), Cause("fuel_pump", 0.1))
            } else if (idleM != null && cruiseM != null && cruiseM >= idleM) {
                evidence += "La mezcla empeora con carga: apunta al suministro de combustible."
                causes = listOf(Cause("fuel_filter", 0.3), Cause("fuel_pump", 0.3), Cause("injector_cleaning", 0.25), Cause("fuel_pressure_regulator", 0.15))
            } else {
                causes = listOf(Cause("vacuum_leak", 0.35), Cause("maf_clean", 0.2), Cause("fuel_filter", 0.15), Cause("injector_cleaning", 0.15), Cause("fuel_pump", 0.15))
            }
            val conf = min(0.9, 0.5 + (if (idle != null && cruise != null) 0.15 else 0.0) + (if (worstLean > crit) 0.15 else 0.0))
            return Finding(
                id = "lean", title = "Mezcla pobre (falta combustible o sobra aire)", system = VehicleSystem.ENGINE,
                severity = if (worstLean > crit) Severity.WARNING else Severity.WATCH, confidence = conf,
                evidence = evidence, causes = causes,
                recommendation = "Pide una prueba de humo para descartar tomas de aire antes de cambiar piezas caras.",
                relatedDtcs = setOf("P0171", "P0174", "P2187"),
            )
        }
        if (worstRich < -warn) {
            val coolantLow = v.stats(v.warm, Sensor.COOLANT_TEMP)?.let { it.mean < v.r.thermostatMin } == true
            val causes = if (coolantLow)
                listOf(Cause("ect_sensor", 0.35), Cause("thermostat", 0.25), Cause("injector_replace", 0.2), Cause("o2_upstream", 0.2))
            else
                listOf(Cause("injector_replace", 0.3), Cause("fuel_pressure_regulator", 0.25), Cause("o2_upstream", 0.2), Cause("maf_replace", 0.15), Cause("evap_purge_valve", 0.1))
            return Finding(
                id = "rich", title = "Mezcla rica (exceso de combustible)", system = VehicleSystem.ENGINE,
                severity = if (worstRich < -crit) Severity.WARNING else Severity.WATCH,
                confidence = if (worstRich < -crit) 0.75 else 0.55,
                evidence = evidence + "Un motor rico consume más y daña el catalizador con el tiempo.",
                causes = causes,
                recommendation = "Revisar presión de combustible e inyectores; evita postergarlo para proteger el catalizador.",
                relatedDtcs = setOf("P0172", "P0175", "P2188"),
            )
        }
        return null
    }

    private fun bankImbalance(v: View): Finding? {
        val b1 = v.statsOf(v.warm) { v.totalTrim(it, 1) } ?: return null
        val b2 = v.statsOf(v.warm) { s -> if (s.v.containsKey(Sensor.LTFT_B2) || s.v.containsKey(Sensor.STFT_B2)) v.totalTrim(s, 2) else null } ?: return null
        val diff = b1.mean - b2.mean
        if (abs(diff) <= 10) return null
        val bank = if (diff > 0) 1 else 2
        return Finding(
            id = "bank_imbalance", title = "Diferencia de mezcla entre bancos del motor", system = VehicleSystem.ENGINE,
            severity = Severity.WATCH, confidence = 0.6,
            evidence = listOf("Banco 1: ${pct(b1.mean)} · Banco 2: ${pct(b2.mean)}.", "El problema está en un solo lado del motor (banco $bank más pobre)."),
            causes = listOf(Cause("intake_gasket", 0.35), Cause("vacuum_leak", 0.25), Cause("injector_replace", 0.25), Cause("o2_upstream", 0.15)),
            recommendation = "Revisar empaquetadura de admisión e inyectores del banco $bank.",
        )
    }

    private fun idle(v: View): List<Finding> {
        if (v.r.isHybrid) return emptyList()
        val rpm = v.stats(v.warmIdle, Sensor.RPM) ?: return emptyList()
        val out = mutableListOf<Finding>()
        val cv = rpm.std / rpm.mean
        if (cv > 0.035) {
            out += Finding(
                id = "rough_idle", title = "Ralentí inestable (posible falla de encendido)", system = VehicleSystem.ENGINE,
                severity = if (cv > 0.06) Severity.WARNING else Severity.WATCH,
                confidence = if (cv > 0.06) 0.75 else 0.55,
                evidence = listOf(
                    "Las RPM en ralentí varían ±${rpm.std.toInt()} rpm (${"%.1f".format(Locale.US, cv * 100)}%); lo normal es menos de 3,5%.",
                    "Rango observado: ${rpm.min.toInt()}–${rpm.max.toInt()} rpm.",
                ),
                causes = listOf(Cause("spark_plugs", 0.35), Cause("ignition_coil", 0.3), Cause("injector_cleaning", 0.15), Cause("vacuum_leak", 0.1), Cause("low_compression", 0.1)),
                recommendation = "Una falla de encendido sostenida puede dañar el catalizador. Revisa bujías y bobinas pronto.",
                relatedDtcs = (0..12).map { "P03%02d".format(it) }.toSet(),
            )
        }
        val hi = v.r.idleRpm.endInclusive
        val lo = v.r.idleRpm.start
        if (rpm.mean > hi + 50) {
            out += Finding(
                id = "high_idle", title = "Ralentí más alto de lo normal", system = VehicleSystem.ENGINE,
                severity = if (rpm.mean > hi + 300) Severity.WARNING else Severity.WATCH, confidence = 0.6,
                evidence = listOf("Ralentí en caliente: ${rpm.mean.toInt()} rpm (esperado ${lo.toInt()}–${hi.toInt()} rpm para este motor)."),
                causes = listOf(Cause("vacuum_leak", 0.45), Cause("throttle_body_clean", 0.35), Cause("iac_valve", 0.2)),
                recommendation = "Limpieza de cuerpo de aceleración y revisión de tomas de aire.",
                relatedDtcs = setOf("P0507"),
            )
        } else if (rpm.mean < lo - 50) {
            out += Finding(
                id = "low_idle", title = "Ralentí más bajo de lo normal", system = VehicleSystem.ENGINE,
                severity = Severity.WATCH, confidence = 0.55,
                evidence = listOf("Ralentí en caliente: ${rpm.mean.toInt()} rpm (esperado ${lo.toInt()}–${hi.toInt()} rpm)."),
                causes = listOf(Cause("throttle_body_clean", 0.6), Cause("iac_valve", 0.4)),
                recommendation = "Suele resolverse con limpieza del cuerpo de aceleración.",
                relatedDtcs = setOf("P0506"),
            )
        }
        return out
    }

    private fun mafPlausibility(v: View): Finding? {
        val maf = v.stats(v.warmIdle, Sensor.MAF) ?: return null
        val range = v.r.mafIdle
        if (maf.mean < range.start) {
            return Finding(
                id = "maf_low", title = "Sensor de flujo de aire (MAF) lee bajo", system = VehicleSystem.ENGINE,
                severity = Severity.WATCH, confidence = 0.55,
                evidence = listOf("MAF en ralentí: ${"%.2f".format(Locale.US, maf.mean)} g/s; esperado ${"%.1f".format(Locale.US, range.start)}–${"%.1f".format(Locale.US, range.endInclusive)} g/s para ${input(v)}."),
                causes = listOf(Cause("maf_clean", 0.55), Cause("vacuum_leak", 0.25), Cause("maf_replace", 0.2)),
                recommendation = "Una limpieza del MAF es barata y suele corregirlo.",
                relatedDtcs = setOf("P0101", "P0102"),
            )
        }
        if (maf.mean > range.endInclusive) {
            return Finding(
                id = "maf_high", title = "Flujo de aire alto en ralentí", system = VehicleSystem.ENGINE,
                severity = Severity.WATCH, confidence = 0.35,
                evidence = listOf("MAF en ralentí: ${"%.2f".format(Locale.US, maf.mean)} g/s (esperado hasta ${"%.1f".format(Locale.US, range.endInclusive)} g/s).", "Puede ser normal con aire acondicionado encendido."),
                causes = listOf(Cause("maf_replace", 0.4), Cause("general_diag", 0.6)),
                recommendation = "Repite la medición con el aire acondicionado apagado.",
                relatedDtcs = setOf("P0103"),
            )
        }
        return null
    }

    private fun input(v: View) = "un motor de ${"%.1f".format(Locale.US, v.input.profile.displacementL)} L"

    private fun mapAtIdle(v: View): Finding? {
        if (v.r.isDiesel) return null
        val map = v.stats(v.warmIdle, Sensor.MAP) ?: return null
        if (map.mean <= v.r.mapIdleWarn) return null
        return Finding(
            id = "map_idle_high", title = "Vacío del motor bajo en ralentí", system = VehicleSystem.ENGINE,
            severity = Severity.WATCH, confidence = 0.5,
            evidence = listOf("Presión de colector en ralentí: ${map.mean.toInt()} kPa (normal bajo ${v.r.mapIdleWarn.toInt()} kPa)."),
            causes = listOf(Cause("vacuum_leak", 0.35), Cause("low_compression", 0.25), Cause("timing_chain", 0.2), Cause("map_sensor", 0.2)),
            recommendation = "Pide una prueba de vacío y compresión.",
            relatedDtcs = setOf("P0106"),
        )
    }

    private fun crossings(values: List<Double>, threshold: Double): Int =
        values.zipWithNext().count { (a, b) -> (a - threshold) * (b - threshold) < 0 }

    private fun upstreamO2(v: View): Finding? {
        val values = v.warm.mapNotNull { it[Sensor.O2_B1S1] }
        if (values.size < 30) return null
        val s = Stats(values)
        val rate = crossings(values, 0.45).toDouble() / values.size
        val trimsOk = v.statsOf(v.warm) { v.totalTrim(it, 1) }?.let { abs(it.mean) < v.r.trimWarn } ?: true
        return when {
            s.max < 0.45 && trimsOk -> o2Finding("Sonda O2 delantera marca pobre todo el tiempo", "Voltaje máx. ${"%.2f".format(Locale.US, s.max)} V sin cruzar 0,45 V, aunque la mezcla está corregida.", setOf("P0131"))
            s.min > 0.45 && trimsOk -> o2Finding("Sonda O2 delantera marca rica todo el tiempo", "Voltaje mín. ${"%.2f".format(Locale.US, s.min)} V sin cruzar 0,45 V.", setOf("P0132"))
            rate < 0.08 -> o2Finding("Sonda O2 delantera lenta", "Solo ${"%.0f".format(Locale.US, rate * 100)}% de las lecturas cruzan 0,45 V; una sonda sana oscila constantemente.", setOf("P0133", "P0134"))
            else -> null
        }
    }

    private fun o2Finding(title: String, ev: String, dtcs: Set<String>) = Finding(
        id = "o2_upstream", title = title, system = VehicleSystem.EMISSIONS, severity = Severity.WATCH, confidence = 0.55,
        evidence = listOf(ev), causes = listOf(Cause("o2_upstream", 0.7), Cause("exhaust_leak", 0.15), Cause("wiring_repair", 0.15)),
        recommendation = "Una sonda lenta aumenta el consumo; conviene reemplazarla en la próxima mantención.",
        relatedDtcs = dtcs,
    )

    private fun catalyst(v: View): Finding? {
        val pairs = v.warm.filter { it[Sensor.O2_B1S2] != null }
        val down = v.stats(pairs, Sensor.O2_B1S2, 30) ?: return null
        val up = v.stats(pairs, Sensor.O2_B1S1, 30)
        val (ratio, evidence) = if (up != null) {
            if (up.std < 0.12) return null // la delantera no está oscilando: no se puede evaluar
            val r = down.std / up.std
            r to "La sonda trasera oscila al ${"%.0f".format(Locale.US, r * 100)}% de la delantera; con un catalizador sano debería ser casi plana (<30%)."
        } else {
            val r = down.std / 0.3
            r to "La sonda trasera oscila ±${"%.2f".format(Locale.US, down.std)} V; con un catalizador sano debería ser casi plana."
        }
        if (ratio < 0.4) return null
        val strong = ratio >= 0.6
        return Finding(
            id = "catalyst", title = if (strong) "Catalizador con baja eficiencia" else "Catalizador perdiendo eficiencia",
            system = VehicleSystem.EMISSIONS, severity = if (strong) Severity.WARNING else Severity.WATCH,
            confidence = if (strong) 0.7 else 0.45,
            evidence = listOf(evidence),
            causes = listOf(Cause("catalytic_converter", 0.6), Cause("exhaust_leak", 0.25), Cause("o2_downstream", 0.15)),
            recommendation = "Antes de cambiar el catalizador (caro), descarta fugas de escape y una sonda trasera defectuosa. Puede impedir aprobar la revisión técnica.",
            relatedDtcs = setOf("P0420", "P0430"),
        )
    }

    private fun timing(v: View): Finding? {
        val t = v.stats(v.cruise.filter { (it[Sensor.ENGINE_LOAD] ?: 40.0) < 60 }, Sensor.TIMING_ADVANCE) ?: return null
        if (t.mean >= 8) return null
        return Finding(
            id = "timing_retard", title = "Avance de encendido reducido (posible detonación)", system = VehicleSystem.ENGINE,
            severity = Severity.WATCH, confidence = 0.4,
            evidence = listOf("Avance promedio en crucero: ${"%.1f".format(Locale.US, t.mean)}°; lo típico es sobre 15°."),
            causes = listOf(Cause("carbon_cleaning", 0.35), Cause("knock_sensor", 0.25), Cause("spark_plugs", 0.2), Cause("general_diag", 0.2)),
            recommendation = "Prueba con bencina del octanaje recomendado; si persiste, revisar carbonilla y sensor de detonación.",
            relatedDtcs = setOf("P0325"),
        )
    }

    private fun overheating(v: View): Finding? {
        val cool = v.stats(v.running, Sensor.COOLANT_TEMP, 5) ?: return null
        if (cool.max <= v.r.coolantWarn) return null
        val idleT = v.stats(v.warmIdle, Sensor.COOLANT_TEMP, 5)?.mean
        val cruiseT = v.stats(v.cruise, Sensor.COOLANT_TEMP, 5)?.mean
        val fanPattern = idleT != null && cruiseT != null && idleT - cruiseT > 4
        val critical = cool.max > v.r.coolantCrit
        val evidence = mutableListOf("Temperatura máxima registrada: ${cool.max.toInt()} °C (límite ${v.r.coolantWarn.toInt()} °C para este vehículo).")
        if (fanPattern) evidence += "Se calienta detenido y se enfría en movimiento: típico de electroventilador."
        return Finding(
            id = "overheat", title = "Temperatura del motor elevada", system = VehicleSystem.COOLING,
            severity = if (critical) Severity.CRITICAL else Severity.WARNING, confidence = if (critical) 0.85 else 0.65,
            evidence = evidence,
            causes = if (fanPattern)
                listOf(Cause("radiator_fan", 0.5), Cause("coolant_leak", 0.25), Cause("radiator", 0.15), Cause("thermostat", 0.1))
            else
                listOf(Cause("coolant_leak", 0.3), Cause("thermostat", 0.25), Cause("water_pump", 0.2), Cause("radiator", 0.15), Cause("head_gasket", 0.1)),
            recommendation = if (critical) "Detén el motor apenas sea seguro. Seguir manejando puede dañar la culata (reparación muy cara)."
            else "Revisa el nivel de refrigerante con el motor frío y agenda revisión pronto.",
            relatedDtcs = setOf("P0217"),
        )
    }

    private fun thermostatOpen(v: View): Finding? {
        if (v.runningMinutes < 12) return null
        val recent = v.running.takeLast(40)
        val cool = v.stats(recent, Sensor.COOLANT_TEMP, 10) ?: return null
        val limit = v.r.thermostatMin - 3
        if (cool.max >= limit) return null
        return Finding(
            id = "thermostat_open", title = "El motor no alcanza su temperatura de trabajo", system = VehicleSystem.COOLING,
            severity = if (cool.max < limit - 6) Severity.WARNING else Severity.WATCH, confidence = 0.7,
            evidence = listOf(
                "Tras ${v.runningMinutes.toInt()} min en marcha, el refrigerante no supera ${cool.max.toInt()} °C (debería pasar de ${v.r.thermostatMin.toInt()} °C).",
                "Un motor frío consume más combustible y se desgasta antes.",
            ),
            causes = listOf(Cause("thermostat", 0.75), Cause("ect_sensor", 0.25)),
            recommendation = "Reemplazo de termostato: reparación económica que devuelve el consumo normal.",
            relatedDtcs = setOf("P0125", "P0128"),
        )
    }

    private fun charging(v: View): List<Finding> {
        val out = mutableListOf<Finding>()
        val run = v.stats(v.running, Sensor.BATTERY_VOLTAGE, 8) ?: v.stats(v.running, Sensor.MODULE_VOLTAGE, 8)
        if (run != null) {
            // Con carga inteligente el voltaje baja a ~12,5 V en crucero, pero el alternador igual sube a 14+ V
            // en desaceleración o tras el arranque. Si en varios minutos nunca supera 13,3 V, no está cargando.
            val smartNeverCharges = v.r.smartCharging && run.n >= 30 && v.runningMinutes >= 5 && run.max < 13.3
            if (run.mean < v.r.chargingLowWarn || smartNeverCharges) {
                val critical = run.mean < v.r.chargingLowCrit
                val ev = mutableListOf("Voltaje con motor en marcha: promedio ${"%.2f".format(Locale.US, run.mean)} V, máximo ${"%.2f".format(Locale.US, run.max)} V.")
                if (v.r.smartCharging) ev += "Este vehículo tiene carga inteligente, pero el alternador nunca llegó a voltaje de carga (13,8–14,8 V)."
                else ev += "Lo normal con motor en marcha es ${"%.1f".format(Locale.US, v.r.chargingLowWarn)}–14,8 V."
                ev += "No hay código de falla: la computadora del auto todavía no lo considera un error."
                out += Finding(
                    id = "charging_low", title = "El alternador no está cargando lo suficiente", system = VehicleSystem.ELECTRICAL,
                    severity = if (critical) Severity.CRITICAL else Severity.WARNING, confidence = if (critical) 0.8 else 0.65,
                    evidence = ev,
                    causes = listOf(Cause("alternator", 0.55), Cause("drive_belt", 0.15), Cause("wiring_repair", 0.2), Cause("battery", 0.1)),
                    recommendation = "Si no se corrige, la batería se descargará y el auto puede detenerse. Pide una prueba de carga.",
                    relatedDtcs = setOf("P0562"),
                )
            } else if (run.mean > v.r.chargingHigh) {
                out += Finding(
                    id = "charging_high", title = "Sobrecarga del sistema eléctrico", system = VehicleSystem.ELECTRICAL,
                    severity = Severity.WARNING, confidence = 0.7,
                    evidence = listOf("Voltaje en marcha: ${"%.2f".format(Locale.US, run.mean)} V (máximo normal 14,8 V)."),
                    causes = listOf(Cause("voltage_regulator", 0.7), Cause("alternator", 0.3)),
                    recommendation = "El exceso de voltaje daña la batería y componentes electrónicos.",
                    relatedDtcs = setOf("P0563"),
                )
            }
        }
        val off = v.stats(v.engineOff, Sensor.BATTERY_VOLTAGE, 5)
        if (off != null && off.mean < v.r.restingLowWarn) {
            val critical = off.mean < v.r.restingLowCrit
            out += Finding(
                id = "battery_weak", title = "Batería con carga baja", system = VehicleSystem.ELECTRICAL,
                severity = if (critical) Severity.WARNING else Severity.WATCH, confidence = 0.6,
                evidence = listOf("Voltaje con motor apagado: ${"%.2f".format(Locale.US, off.mean)} V (una batería cargada marca 12,4–12,8 V)."),
                causes = listOf(Cause("battery", 0.65), Cause("electrical_diag", 0.2), Cause("alternator", 0.15)),
                recommendation = "Pide una prueba de batería; si es nueva, revisar consumo parásito.",
            )
        }
        return out
    }

    private fun boost(v: View): Finding? {
        if (!v.r.isTurbo && !v.r.isDiesel) return null
        // el PID 0x87 mide sobre 255 kPa; el 0x0B se satura con turbos de alta presión
        val map = v.statsOf(v.highLoad, 8) { it[Sensor.MAP_HI] ?: it[Sensor.MAP] } ?: return null
        val baro = v.latest(Sensor.BARO) ?: 100.0
        val boost = map.mean - baro
        if (boost >= 25) return null
        return Finding(
            id = "underboost", title = "Presión de turbo baja a plena carga", system = VehicleSystem.DIESEL_TURBO,
            severity = Severity.WARNING, confidence = 0.55,
            evidence = listOf("Sobrepresión promedio a alta carga: ${boost.toInt()} kPa (se espera más de 25 kPa)."),
            causes = listOf(Cause("boost_leak", 0.45), Cause("turbo_actuator", 0.3), Cause("turbo_replace", 0.15), Cause("map_sensor", 0.1)),
            recommendation = "Revisar mangueras e intercooler antes de sospechar del turbo.",
            relatedDtcs = setOf("P0299"),
        )
    }

    private fun oilTemp(v: View): Finding? {
        val oil = v.stats(v.warm, Sensor.OIL_TEMP, 5) ?: return null
        if (oil.max <= 130) return null
        return Finding(
            id = "oil_hot", title = "Temperatura de aceite muy alta", system = VehicleSystem.ENGINE,
            severity = Severity.WARNING, confidence = 0.6,
            evidence = listOf("Máximo registrado: ${oil.max.toInt()} °C (sobre 130 °C el aceite se degrada rápido)."),
            causes = listOf(Cause("oil_change", 0.4), Cause("radiator", 0.3), Cause("general_diag", 0.3)),
            recommendation = "Verifica nivel y estado del aceite.",
        )
    }

    private fun codesCleared(v: View): Finding? {
        val m = v.input.monitor ?: return null
        val km = v.latest(Sensor.DIST_SINCE_CLEAR)
        val warmups = v.latest(Sensor.WARMUPS_SINCE_CLEAR)
        val minutes = v.latest(Sensor.TIME_SINCE_CLEAR)
        val recent = (km != null && km < 100) || (warmups != null && warmups < 5) || (minutes != null && minutes < 120)
        if (!recent || m.monitorsIncomplete < 2) return null
        val ago = when {
            km != null -> "${km.toInt()} km"
            minutes != null -> "${minutes.toInt()} minutos de motor"
            else -> "${warmups!!.toInt()} calentamientos del motor"
        }
        return Finding(
            id = "codes_cleared", title = "Códigos de falla borrados recientemente", system = VehicleSystem.EMISSIONS,
            severity = Severity.WATCH, confidence = 0.8,
            evidence = listOf(
                "Los códigos se borraron hace $ago.",
                "${m.monitorsIncomplete} de ${m.monitorsAvailable} autodiagnósticos del auto aún no terminan.",
            ),
            causes = emptyList(),
            recommendation = "Si estás comprando este auto, pregunta por qué se borraron. Vuelve a escanear después de 100–200 km de uso mixto.",
        )
    }

    // ---------------- Reglas con sensores que no necesitan código de falla (v0.8) ----------------

    /** Turbo: presión real vs la que pide la ECU (PID 0x70). Detecta fugas y actuador VGT trabado antes del check engine. */
    private fun boostTracking(v: View): Finding? {
        val pairs = v.warm.mapNotNull { s ->
            val cmd = s[Sensor.BOOST_CMD] ?: return@mapNotNull null
            val act = s[Sensor.BOOST_ACTUAL] ?: return@mapNotNull null
            val baro = s[Sensor.BARO] ?: 100.0
            if (cmd < baro + 20) null else cmd to act          // solo cuando la ECU pide sobrepresión
        }
        if (pairs.size < 8) return null
        val gap = pairs.map { it.first - it.second }.average()
        return when {
            gap > 20 -> Finding(
                id = "boost_under", title = "El turbo no alcanza la presión que pide el motor", system = VehicleSystem.DIESEL_TURBO,
                severity = Severity.WARNING, confidence = 0.65,
                evidence = listOf("Con el turbo exigido, la presión real queda en promedio ${gap.toInt()} kPa bajo la comandada (${pairs.size} lecturas)."),
                causes = listOf(Cause("boost_leak", 0.45), Cause("turbo_actuator", 0.35), Cause("turbo_replace", 0.2)),
                recommendation = "Revisar mangueras e intercooler con el motor caliente; luego el actuador del turbo (VGT o wastegate).",
                relatedDtcs = setOf("P0299", "P2263"),
            )
            gap < -25 -> Finding(
                id = "boost_over", title = "El turbo entrega más presión de la pedida", system = VehicleSystem.DIESEL_TURBO,
                severity = Severity.WARNING, confidence = 0.6,
                evidence = listOf("La presión real supera a la comandada en ${(-gap).toInt()} kPa en promedio."),
                causes = listOf(Cause("turbo_actuator", 0.65), Cause("map_sensor", 0.2), Cause("turbo_replace", 0.15)),
                recommendation = "Típico de geometría variable trabada por hollín o actuador defectuoso. Evitar exigir el motor hasta revisarlo.",
                relatedDtcs = setOf("P0234"),
            )
            else -> null
        }
    }

    /** Diésel: presión del riel en ralentí caliente. Baja = bomba, filtro o inyectores con retorno excesivo. */
    private fun railPressure(v: View): Finding? {
        if (!v.r.isDiesel) return null
        val rail = v.statsOf(v.warmIdle, 10) { it[Sensor.FUEL_RAIL] ?: it[Sensor.FUEL_RAIL_ABS] } ?: return null
        if (rail.mean >= 18) return null
        return Finding(
            id = "rail_low", title = "Presión del riel de combustible baja en ralentí", system = VehicleSystem.DIESEL_TURBO,
            severity = Severity.WARNING, confidence = 0.55,
            evidence = listOf("Promedio en ralentí: ${"%.0f".format(Locale.US, rail.mean)} MPa (en riel común suele estar sobre 20 MPa)."),
            causes = listOf(Cause("fuel_filter", 0.35), Cause("injector_replace", 0.35), Cause("fuel_pressure_regulator", 0.3)),
            recommendation = "Cambiar el filtro de combustible es lo primero y lo más barato. Si sigue, pedir prueba de retorno de inyectores.",
            relatedDtcs = setOf("P0087", "P0093"),
        )
    }

    /** EGR que no sigue lo comandado (PID 0x2D): suele ser hollín, sobre todo en diésel. */
    private fun egrError(v: View): Finding? {
        val err = v.statsOf(v.warm) { s -> if ((s[Sensor.EGR_CMD] ?: 0.0) > 5) s[Sensor.EGR_ERROR] else null } ?: return null
        if (abs(err.mean) < 15) return null
        return Finding(
            id = "egr_error", title = "La válvula EGR no sigue lo que pide el motor", system = VehicleSystem.EMISSIONS,
            severity = Severity.WATCH, confidence = 0.6,
            evidence = listOf("Error promedio de la EGR: ${pct(err.mean)} mientras estaba comandada."),
            causes = listOf(Cause("egr_valve", 0.7), Cause("carbon_cleaning", 0.2), Cause("wiring_repair", 0.1)),
            recommendation = "Limpiar la válvula EGR suele resolverlo; si está agarrotada, cambiarla.",
            relatedDtcs = setOf("P0400", "P0401", "P0403", "P0404"),
        )
    }

    /** Filtro de partículas (diésel): presión diferencial alta en ralentí = filtro saturado de hollín. */
    private fun dpfLoad(v: View): Finding? {
        if (!v.r.isDiesel) return null
        val dp = v.stats(v.warmIdle, Sensor.DPF_DELTA_P, 10) ?: return null
        if (dp.mean <= 4.0) return null
        return Finding(
            id = "dpf_loaded", title = "Filtro de partículas cargado de hollín", system = VehicleSystem.EMISSIONS,
            severity = if (dp.mean > 8) Severity.WARNING else Severity.WATCH, confidence = 0.6,
            evidence = listOf("Presión diferencial en ralentí: ${"%.1f".format(Locale.US, dp.mean)} kPa (limpio: bajo 2 kPa)."),
            causes = listOf(Cause("dpf_service", 0.7), Cause("egr_valve", 0.15), Cause("injector_replace", 0.15)),
            recommendation = "Un trayecto de 20 minutos en carretera a velocidad constante ayuda a que se regenere solo. Si no baja, regeneración forzada en taller.",
            relatedDtcs = setOf("P2002", "P2463", "P244A"),
        )
    }

    /** Catalizador sobre 900 °C: combustible sin quemar llegando al escape (fallas de encendido o mezcla rica). */
    private fun catalystTemp(v: View): Finding? {
        if (v.r.isDiesel) return null
        val t = v.stats(v.warm, Sensor.CAT_TEMP_B1S1, 8) ?: return null
        if (t.max <= 900) return null
        return Finding(
            id = "cat_hot", title = "Catalizador sobrecalentado", system = VehicleSystem.EMISSIONS,
            severity = Severity.WARNING, confidence = 0.6,
            evidence = listOf("Temperatura máxima del catalizador: ${t.max.toInt()} °C (sobre 900 °C se daña en poco tiempo)."),
            causes = listOf(Cause("ignition_coil", 0.35), Cause("spark_plugs", 0.3), Cause("injector_cleaning", 0.2), Cause("catalytic_converter", 0.15)),
            recommendation = "No exigir el motor. Revisar bujías y bobinas: una falla de encendido manda combustible crudo al catalizador.",
        )
    }

    /** Códigos permanentes sin códigos guardados: alguien borró las fallas pero el auto aún no confirma la reparación. */
    private fun permanentCodes(v: View): Finding? {
        val perm = v.input.permanentDtcs.filter { it !in v.input.storedDtcs }
        if (perm.isEmpty()) return null
        return Finding(
            id = "permanent_dtc", title = "Fallas borradas que el auto aún recuerda", system = VehicleSystem.EMISSIONS,
            severity = Severity.WARNING, confidence = 0.85,
            evidence = listOf(
                "Códigos permanentes: ${perm.joinToString(", ")}.",
                "Un scanner no puede borrar estos códigos: desaparecen solo cuando el auto comprueba que la falla se reparó.",
            ),
            causes = emptyList(),
            recommendation = "Si estás comprando este auto, exige la boleta de la reparación de ${perm.first()}. Si no la hay, la falla probablemente sigue ahí.",
            relatedDtcs = perm.toSet(),
        )
    }

    private fun pct(v: Double) = (if (v >= 0) "+" else "") + "%.1f".format(Locale.US, v) + "%"
}

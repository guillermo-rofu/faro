package cl.faro.diagnosis

import cl.faro.obd.Sensor
import cl.faro.obd.TestResult
import java.util.Locale
import kotlin.math.abs

/**
 * Patrones cruzados: combinan dos o más fuentes de datos (sensores entre sí, autodiagnósticos del modo 06,
 * hallazgos de [RuleEngine]) para nombrar una falla concreta en vez de varios síntomas sueltos.
 *
 * Cuando un patrón explica mejor lo que ya vio una regla, la "absorbe": la regla se retira y su evidencia
 * pasa al patrón, así la nota no castiga dos veces el mismo problema.
 * Todo corre en el teléfono, sin internet y sin costo.
 */
object CrossPatterns {

    data class Result(
        val added: List<Finding>,
        /** Ids de hallazgos de [RuleEngine] que un patrón reemplaza. */
        val superseded: Set<String>,
        /** MID del modo 06 que ya usó un patrón (no se repiten como autodiagnóstico suelto). */
        val consumedMids: Set<Int>,
    )

    fun evaluate(input: AnalysisInput, rules: List<Finding>): Result {
        val v = RuleEngine.View(input)
        val byId = rules.associateBy { it.id }
        val added = mutableListOf<Finding>()
        val superseded = mutableSetOf<String>()
        val mids = mutableSetOf<Int>()

        fun add(f: Finding?, absorbs: List<String> = emptyList()) {
            if (f == null) return
            val absorbed = absorbs.mapNotNull { byId[it] }
            superseded += absorbed.map { it.id }
            added += if (absorbed.isEmpty()) f else f.copy(
                evidence = (f.evidence + absorbed.flatMap { it.evidence }).distinct(),
                relatedDtcs = f.relatedDtcs + absorbed.flatMap { it.relatedDtcs },
                severity = maxOf(f.severity, absorbed.maxOf { it.severity }),
            )
        }

        coldEngineRich(v)?.let { add(it, listOf("thermostat_open", "rich")) }
        temperatureSensorsDisagree(v)?.let { add(it) }
        oilCoolantGap(v)?.let { add(it) }
        groundFault(v)?.let { add(it) }
        o2DeadOpenLoop(v)?.let { add(it, listOf("o2_upstream")) }
        railDoesNotBuild(v, byId["rail_low"] != null)?.let { add(it, listOf("rail_low")) }
        intercooler(v)?.let { add(it) }
        if (input.ranges.isDiesel && "egr_error" in byId && ("boost_under" in byId || "underboost" in byId)) {
            add(egrSootTurbo(), listOf("egr_error", "boost_under", "underboost"))
        }
        misfireCylinder(input.selfTests, "rough_idle" in byId)?.let { (f, mid) ->
            add(f, listOf("rough_idle")); mids += mid
        }
        if ("catalyst" in byId) {
            catalystConfirmed(input.selfTests)?.let { add(it, listOf("catalyst")); mids += 0x21 }
        }
        return Result(added, superseded, mids)
    }

    // ---------------- Patrones ----------------

    /**
     * C5 · Motor que no se calienta + mezcla rica: la ECU cree que el motor está frío y enriquece.
     * El aceite caliente con refrigerante "frío" delata al sensor; si ambos están fríos, es el termostato.
     */
    private fun coldEngineRich(v: RuleEngine.View): Finding? {
        if (!v.r.usesFuelTrims || v.runningMinutes < 10) return null
        val recent = v.running.takeLast(60)
        val cool = v.stats(recent, Sensor.COOLANT_TEMP, 10) ?: return null
        if (cool.max >= v.r.thermostatMin - 3) return null
        val signals = mutableListOf<String>()
        v.stats(recent, Sensor.O2_B1S1, 15)?.let { if (it.mean > 0.6) signals += "La sonda O2 marca mezcla rica casi todo el tiempo (promedio ${f2(it.mean)} V)." }
        val fs = recent.mapNotNull { it[Sensor.FUEL_SYSTEM]?.toInt() }
        if (fs.size >= 10 && fs.count { it == 1 } > fs.size / 2) signals += "La ECU sigue en «lazo abierto por motor frío» ${pct0(fs.count { it == 1 } * 100.0 / fs.size)} del tiempo."
        v.statsOf(recent) { s -> listOfNotNull(s[Sensor.STFT_B1], s[Sensor.LTFT_B1]).takeIf { it.isNotEmpty() }?.sum() }
            ?.let { if (it.mean < -8) signals += "La corrección de combustible quita ${pct0(-it.mean)} de combustible." }
        if (signals.isEmpty()) return null
        val oil = v.stats(recent, Sensor.OIL_TEMP, 5)
        val sensorSuspect = oil != null && oil.mean >= cool.mean + 15
        val evidence = mutableListOf("Tras ${v.runningMinutes.toInt()} min en marcha el refrigerante no pasa de ${cool.max.toInt()} °C.")
        evidence += signals
        if (sensorSuspect) evidence += "El aceite ya está a ${oil!!.mean.toInt()} °C: el motor sí está caliente y el sensor de temperatura miente."
        return Finding(
            id = "cold_rich", title = if (sensorSuspect) "Sensor de temperatura engaña a la ECU y enriquece la mezcla"
            else "Motor frío por termostato abierto: la ECU enriquece la mezcla",
            system = VehicleSystem.ENGINE, severity = Severity.WARNING, confidence = if (signals.size >= 2) 0.8 else 0.7,
            evidence = evidence,
            causes = if (sensorSuspect) listOf(Cause("ect_sensor", 0.65), Cause("thermostat", 0.25), Cause("wiring_repair", 0.1))
            else listOf(Cause("thermostat", 0.6), Cause("ect_sensor", 0.35), Cause("wiring_repair", 0.05)),
            recommendation = "Gasta más combustible y daña el catalizador con el tiempo. Es una reparación económica: conviene hacerla pronto.",
            relatedDtcs = setOf("P0125", "P0128", "P0117", "P0118", "P0172"),
            kind = FindingKind.PATTERN,
        )
    }

    /** E4 · Auto que pasó la noche detenido: refrigerante, admisión y ambiente deberían marcar casi lo mismo. */
    private fun temperatureSensorsDisagree(v: RuleEngine.View): Finding? {
        val first = v.samples.minByOrNull { it.t } ?: return null
        val lastSession = v.input.history.filter { it.timestamp < first.t }.maxOfOrNull { it.timestamp } ?: return null
        if (first.t - lastSession < 6 * 3_600_000L) return null
        val justStarted = (first[Sensor.RPM] ?: 0.0) < 100 || (first[Sensor.RUN_TIME] ?: 9e9) < 120
        if (!justStarted) return null
        val start = v.samples.sortedBy { it.t }.take(5)
        fun avg(s: Sensor) = start.mapNotNull { it[s] }.takeIf { it.isNotEmpty() }?.average()
        val temps = listOfNotNull(
            avg(Sensor.COOLANT_TEMP)?.let { "refrigerante" to it },
            avg(Sensor.INTAKE_TEMP)?.let { "aire de admisión" to it },
            avg(Sensor.AMBIENT_TEMP)?.let { "ambiente" to it },
            avg(Sensor.OIL_TEMP)?.let { "aceite" to it },
        )
        if (temps.size < 2 || temps.none { it.first == "refrigerante" }) return null
        val spread = temps.maxOf { it.second } - temps.minOf { it.second }
        if (spread <= 8) return null
        val median = temps.map { it.second }.sorted().let { it[it.size / 2] }
        val odd = if (temps.size >= 3) temps.maxByOrNull { abs(it.second - median) } else null
        val list = temps.joinToString(" · ") { "${it.first} ${it.second.toInt()} °C" }
        return Finding(
            id = "temp_sensor_mismatch", title = "Sensores de temperatura no coinciden con el motor frío",
            system = VehicleSystem.COOLING, severity = Severity.WATCH, confidence = if (odd != null) 0.6 else 0.5,
            evidence = listOfNotNull(
                "Con el auto detenido varias horas, todos deberían marcar casi lo mismo: $list.",
                odd?.let { "El que no calza es el de ${it.first}." },
            ),
            causes = when (odd?.first) {
                "aire de admisión" -> listOf(Cause("iat_sensor", 0.7), Cause("wiring_repair", 0.3))
                "refrigerante" -> listOf(Cause("ect_sensor", 0.7), Cause("wiring_repair", 0.3))
                else -> listOf(Cause("ect_sensor", 0.45), Cause("iat_sensor", 0.35), Cause("wiring_repair", 0.2))
            },
            recommendation = "Un sensor descalibrado hace que la ECU calcule mal la mezcla y el arranque en frío. Compáralo con un termómetro externo.",
            kind = FindingKind.PATTERN,
        )
    }

    /** E5 · Aceite mucho más caliente que el refrigerante en crucero. */
    private fun oilCoolantGap(v: RuleEngine.View): Finding? {
        val gaps = v.cruise.mapNotNull { s -> val o = s[Sensor.OIL_TEMP]; val c = s[Sensor.COOLANT_TEMP]; if (o != null && c != null) o - c else null }
        if (gaps.size < 10) return null
        val gap = gaps.average()
        if (gap <= 20) return null
        return Finding(
            id = "oil_coolant_gap", title = "El aceite trabaja mucho más caliente que el refrigerante",
            system = VehicleSystem.COOLING, severity = Severity.WATCH, confidence = 0.55,
            evidence = listOf("En crucero el aceite va ${gap.toInt()} °C sobre el refrigerante (lo normal es menos de 15 °C)."),
            causes = listOf(Cause("oil_change", 0.5), Cause("radiator", 0.3), Cause("general_diag", 0.2)),
            recommendation = "Revisa nivel y estado del aceite. Si está bien, pide revisar el enfriador de aceite.",
            kind = FindingKind.PATTERN,
        )
    }

    /** L5 · Varios sensores sin relación saltan a la vez y el voltaje oscila: mala masa o conector, no sensores. */
    private fun groundFault(v: RuleEngine.View): Finding? {
        val run = v.running.sortedBy { it.t }
        if (run.size < 30) return null
        val jumpy = mutableSetOf<String>()
        var events = 0
        for ((a, b) in run.zipWithNext()) {
            if (b.t - a.t > 5_000) continue
            var hit = false
            fun jump(s: Sensor, limit: Double, name: String) {
                val x = a[s]; val y = b[s]
                if (x != null && y != null && abs(y - x) > limit) { jumpy += name; hit = true }
            }
            jump(Sensor.COOLANT_TEMP, 8.0, "temperatura del refrigerante")
            jump(Sensor.INTAKE_TEMP, 10.0, "temperatura de admisión")
            if ((b[Sensor.MAF] ?: 1.0) < 0.05 && (b[Sensor.RPM] ?: 0.0) > 600) { jumpy += "flujo de aire"; hit = true }
            if (hit) events++
        }
        if (jumpy.size < 2 || events < 3) return null
        val volts = v.stats(v.running, Sensor.BATTERY_VOLTAGE, 8) ?: v.stats(v.running, Sensor.MODULE_VOLTAGE, 8) ?: return null
        if (volts.std <= 0.3 && volts.min >= 11.5) return null
        return Finding(
            id = "ground_fault", title = "Posible mala masa o conector suelto",
            system = VehicleSystem.ELECTRICAL, severity = Severity.WATCH, confidence = 0.55,
            evidence = listOf(
                "Saltos bruscos al mismo tiempo en: ${jumpy.joinToString(", ")} ($events veces).",
                "El voltaje oscila (variación ±${f2(volts.std)} V, mínimo ${f2(volts.min)} V).",
                "Cuando varios sensores sin relación fallan juntos, el problema suele ser la conexión y no los sensores.",
            ),
            causes = listOf(Cause("wiring_repair", 0.6), Cause("electrical_diag", 0.4)),
            recommendation = "Antes de cambiar sensores, pide revisar las masas del motor, la batería y los conectores.",
            kind = FindingKind.PATTERN,
        )
    }

    /** M2 · Motor caliente que no entra en lazo cerrado + sonda O2 plana: sonda o su calefactor muertos. */
    private fun o2DeadOpenLoop(v: RuleEngine.View): Finding? {
        if (!v.r.usesFuelTrims) return null
        val list = v.warm.filter { (it[Sensor.ENGINE_LOAD] ?: 0.0) < 70 }
        val fs = list.mapNotNull { it[Sensor.FUEL_SYSTEM]?.toInt() }
        if (fs.size < 20) return null
        val open = fs.count { it == 1 || it == 8 } * 100.0 / fs.size
        if (open < 60) return null
        // la sonda se juzga mientras la ECU está en lazo abierto (cuando debería estar usándola)
        val openList = list.filter { it[Sensor.FUEL_SYSTEM]?.toInt().let { c -> c == 1 || c == 8 } }
        val o2 = v.stats(openList, Sensor.O2_B1S1, 20) ?: return null
        if (o2.std >= 0.05) return null
        return Finding(
            id = "o2_dead", title = "Sonda O2 sin señal: el motor no puede ajustar la mezcla",
            system = VehicleSystem.EMISSIONS, severity = Severity.WARNING, confidence = 0.7,
            evidence = listOf(
                "Con el motor caliente, la ECU sigue en lazo abierto ${pct0(open)} del tiempo.",
                "La sonda O2 delantera está plana en ${f2(o2.mean)} V (una sana oscila entre 0,1 y 0,9 V).",
            ),
            causes = listOf(Cause("o2_upstream", 0.7), Cause("wiring_repair", 0.3)),
            recommendation = "Sin la sonda, el motor gasta más y contamina. Haz la prueba guiada de sonda O2 para confirmar.",
            relatedDtcs = setOf("P0130", "P0134", "P0135", "P0031", "P0032"),
            kind = FindingKind.PATTERN,
        )
    }

    /** D1 · Diésel: la presión del riel no sube al pedir potencia (debería multiplicarse varias veces). */
    private fun railDoesNotBuild(v: RuleEngine.View, idleLow: Boolean): Finding? {
        if (!v.r.isDiesel) return null
        fun rail(s: Sample) = s[Sensor.FUEL_RAIL] ?: s[Sensor.FUEL_RAIL_ABS]
        val idle = v.statsOf(v.warmIdle, 8) { rail(it) } ?: return null
        val load = v.statsOf(v.warm.filter { (it[Sensor.ENGINE_LOAD] ?: 0.0) >= 60 && (it[Sensor.RPM] ?: 0.0) >= 1800 }, 5) { rail(it) } ?: return null
        if (load.mean >= idle.mean * 1.6) return null
        return Finding(
            id = "rail_no_build", title = "La presión del riel no sube al acelerar",
            system = VehicleSystem.DIESEL_TURBO, severity = Severity.WARNING, confidence = if (idleLow) 0.75 else 0.55,
            evidence = listOf(
                "Riel en ralentí: ${idle.mean.toInt()} MPa · con carga: ${load.mean.toInt()} MPa.",
                "En un riel común sano la presión con carga es varias veces la de ralentí.",
            ),
            causes = listOf(Cause("fuel_filter", 0.4), Cause("fuel_pump", 0.3), Cause("fuel_pressure_regulator", 0.3)),
            recommendation = "Cambiar el filtro de petróleo es lo primero y lo más barato. Si sigue, haz la prueba guiada del riel diésel.",
            relatedDtcs = setOf("P0087", "P0093"),
            kind = FindingKind.PATTERN,
        )
    }

    /** D5 · Aire después del intercooler mucho más caliente que el ambiente cuando el turbo trabaja. */
    private fun intercooler(v: RuleEngine.View): Finding? {
        if (!v.r.isDiesel && !v.r.isTurbo) return null
        val gaps = v.warm.filter { (it[Sensor.ENGINE_LOAD] ?: 0.0) >= 60 && (it[Sensor.SPEED] ?: 0.0) > 30 }
            .mapNotNull { s -> val i = s[Sensor.INTAKE_TEMP]; val a = s[Sensor.AMBIENT_TEMP]; if (i != null && a != null) i - a else null }
        if (gaps.size < 5) return null
        val gap = gaps.average()
        if (gap <= 30) return null
        return Finding(
            id = "intercooler_hot", title = "El intercooler no enfría bien el aire del turbo",
            system = VehicleSystem.DIESEL_TURBO, severity = Severity.WATCH, confidence = 0.5,
            evidence = listOf("Con el turbo trabajando, el aire entra ${gap.toInt()} °C sobre la temperatura ambiente (lo normal es menos de 25 °C)."),
            causes = listOf(Cause("general_diag", 0.5), Cause("boost_leak", 0.5)),
            recommendation = "Pide limpiar el intercooler por fuera (barro, hojas) y revisar que no esté tapado por dentro con aceite.",
            kind = FindingKind.PATTERN,
        )
    }

    /** EGR que no obedece + turbo que no llega a presión, en diésel: hollín en toda la admisión. */
    private fun egrSootTurbo() = Finding(
        id = "egr_soot_turbo", title = "Hollín en la admisión: EGR y turbo afectados",
        system = VehicleSystem.DIESEL_TURBO, severity = Severity.WARNING, confidence = 0.7,
        evidence = listOf("La EGR no sigue lo que pide el motor y, al mismo tiempo, el turbo no alcanza su presión: típico de hollín acumulado."),
        causes = listOf(Cause("egr_valve", 0.4), Cause("carbon_cleaning", 0.35), Cause("turbo_actuator", 0.25)),
        recommendation = "Limpieza de EGR y admisión antes de pensar en cambiar el turbo. Manejar seguido en carretera ayuda a prevenirlo.",
        kind = FindingKind.PATTERN,
    )

    /** C7 · Modo 06: un cilindro concentra las fallas de encendido. Si además el ralentí tiembla, se confirma. */
    private fun misfireCylinder(tests: List<TestResult>, roughIdle: Boolean): Pair<Finding, Int>? {
        val perCyl = tests.filter { it.mid in 0xA2..0xAD && (it.tid == 0x0B || it.tid == 0x0C) && !it.notRun }
            .groupBy { it.mid }.mapValues { (_, l) -> l.maxOf { it.rawValue } }
        if (perCyl.size < 2) return null
        val (mid, worst) = perCyl.maxByOrNull { it.value } ?: return null
        val others = perCyl.filterKeys { it != mid }.values.sorted()
        val median = others[others.size / 2]
        if (worst < 5 || worst <= 3 * (median + 1)) return null
        val cyl = mid - 0xA1
        val evidence = mutableListOf("La ECU contó $worst fallas de encendido en el cilindro $cyl; los demás cilindros, $median o menos.")
        if (roughIdle) evidence += "El ralentí inestable coincide con esa falla."
        return Finding(
            id = "misfire_cyl", title = "Falla de encendido en el cilindro $cyl",
            system = VehicleSystem.ENGINE, severity = if (roughIdle) Severity.WARNING else Severity.WATCH,
            confidence = if (roughIdle) 0.85 else 0.65,
            evidence = evidence,
            causes = listOf(Cause("ignition_coil", 0.4), Cause("spark_plugs", 0.35), Cause("injector_replace", 0.25)),
            recommendation = "Pide intercambiar la bobina del cilindro $cyl con la de otro: si la falla se mueve, es la bobina. Si no, bujía o inyector.",
            relatedDtcs = setOf("P0300", "P030$cyl"),
            kind = FindingKind.PATTERN,
        ) to mid
    }

    /** M1 · Sonda trasera que copia a la delantera + prueba del catalizador de la ECU reprobada o al límite. */
    private fun catalystConfirmed(tests: List<TestResult>): Finding? {
        val cat = tests.filter { it.mid == 0x21 && !it.notRun }
        val bad = cat.firstOrNull { !it.passed } ?: cat.firstOrNull { SelfTestRules.nearLimit(it) } ?: return null
        val failed = !bad.passed
        return Finding(
            id = "catalyst_confirmed", title = if (failed) "Catalizador agotado (confirmado por la ECU)" else "Catalizador al límite (confirmado por la ECU)",
            system = VehicleSystem.EMISSIONS, severity = Severity.WARNING, confidence = 0.85,
            evidence = listOf(
                "La prueba interna del catalizador marca ${bad.formatted(bad.value)} ${bad.unit} (límites ${bad.formatted(bad.min)}–${bad.formatted(bad.max)})" +
                    if (failed) ": reprobada." else ": aprobada, pero muy cerca del límite.",
                if (failed) "El código P0420 aparecerá pronto si no está ya." else "Lo más probable es que el código P0420 aparezca en los próximos meses.",
            ),
            causes = listOf(Cause("catalytic_converter", 0.6), Cause("exhaust_leak", 0.2), Cause("o2_downstream", 0.2)),
            recommendation = "Descarta fugas de escape y la sonda trasera antes de cambiar el catalizador (caro). Puede impedir aprobar la revisión técnica.",
            relatedDtcs = setOf("P0420"),
            kind = FindingKind.PATTERN,
        )
    }

    private fun f2(x: Double) = "%.2f".format(Locale.US, x)
    private fun pct0(x: Double) = "%.0f".format(Locale.US, x) + "%"
}

/** Resultados del modo 06: pruebas reprobadas y "fallas anticipadas" (aprobadas pero a menos de 10 % del límite). */
object SelfTestRules {

    /** Aprobada pero a menos del 10 % del rango de algún límite real (los extremos del formato no cuentan como límite). */
    fun nearLimit(t: TestResult, margin: Double = 0.10): Boolean {
        if (t.notRun || !t.passed) return false
        val span = (t.rawMax - t.rawMin).toDouble()
        if (span <= 0) return false
        val floor = if (t.signed) Short.MIN_VALUE.toInt() else 0
        val ceil = if (t.signed) Short.MAX_VALUE.toInt() else 0xFFFF
        val lower = t.rawMin > floor
        val upper = t.rawMax < ceil
        return when {
            // dos límites reales: distancia al más cercano, medida contra el ancho del rango
            lower && upper -> minOf(t.rawValue - t.rawMin, t.rawMax - t.rawValue) / span < margin
            // un solo límite: distancia medida contra el propio límite
            lower -> (t.rawValue - t.rawMin) / maxOf(abs(t.rawMin.toDouble()), 1.0) < margin
            upper -> (t.rawMax - t.rawValue) / maxOf(abs(t.rawMax.toDouble()), 1.0) < margin
            else -> false
        }
    }

    fun systemOf(mid: Int, diesel: Boolean): VehicleSystem = when (mid) {
        in 0x33..0x36, in 0xA1..0xAD, 0x81, 0x82 -> VehicleSystem.ENGINE
        0x84 -> if (diesel) VehicleSystem.DIESEL_TURBO else VehicleSystem.ENGINE
        0x85, 0x86 -> VehicleSystem.DIESEL_TURBO
        else -> VehicleSystem.EMISSIONS
    }

    private fun causesOf(mid: Int): List<Cause> = when (mid) {
        0x01, 0x05, in 0x41..0x50 -> listOf(Cause("o2_upstream", 0.7), Cause("wiring_repair", 0.3))
        in 0x01..0x10 -> listOf(Cause("o2_downstream", 0.7), Cause("wiring_repair", 0.3))
        0x21, 0x22 -> listOf(Cause("catalytic_converter", 0.6), Cause("exhaust_leak", 0.2), Cause("o2_downstream", 0.2))
        0x31, 0x32 -> listOf(Cause("egr_valve", 0.7), Cause("carbon_cleaning", 0.3))
        in 0x33..0x36 -> listOf(Cause("vvt_solenoid", 0.5), Cause("oil_change", 0.3), Cause("timing_chain", 0.2))
        in 0x39..0x3D -> listOf(Cause("gas_cap", 0.35), Cause("evap_leak", 0.35), Cause("evap_purge_valve", 0.3))
        0x81, 0x82 -> listOf(Cause("vacuum_leak", 0.35), Cause("injector_cleaning", 0.35), Cause("fuel_filter", 0.3))
        0x84 -> listOf(Cause("fuel_filter", 0.4), Cause("fuel_pump", 0.3), Cause("fuel_pressure_regulator", 0.3))
        0x85, 0x86 -> listOf(Cause("boost_leak", 0.5), Cause("turbo_actuator", 0.5))
        in 0xA1..0xAD -> listOf(Cause("ignition_coil", 0.4), Cause("spark_plugs", 0.35), Cause("injector_replace", 0.25))
        0xB0, 0xB1 -> listOf(Cause("dpf_service", 0.8), Cause("egr_valve", 0.2))
        else -> listOf(Cause("general_diag", 1.0))
    }

    private fun dtcsOf(mid: Int): Set<String> = when (mid) {
        0x01 -> setOf("P0130", "P0131", "P0132", "P0133", "P0134")
        0x02 -> setOf("P0136", "P0137", "P0138", "P0139", "P0140")
        0x21 -> setOf("P0420"); 0x22 -> setOf("P0430")
        0x31, 0x32 -> setOf("P0400", "P0401", "P0402")
        in 0x39..0x3D -> setOf("P0440", "P0441", "P0442", "P0455", "P0456")
        0x41 -> setOf("P0135"); 0x42 -> setOf("P0141")
        0x85, 0x86 -> setOf("P0234", "P0299")
        0xB0 -> setOf("P2002")
        else -> emptySet()
    }

    fun evaluate(tests: List<TestResult>, diesel: Boolean, skipMids: Set<Int> = emptySet()): List<Finding> {
        val out = mutableListOf<Finding>()
        // los contadores de fallas por cilindro no tienen límite útil: los interpreta CrossPatterns
        val byMid = tests.filter { !it.notRun && it.mid !in skipMids && it.mid !in 0xA1..0xAD }.groupBy { it.mid }
        for ((mid, list) in byMid) {
            val failed = list.filter { !it.passed }
            val near = list.filter { nearLimit(it) }
            val component = list.first().component
            fun line(t: TestResult) = "${t.testName}: ${t.formatted(t.value)} ${t.unit} (límites ${t.formatted(t.min)}–${t.formatted(t.max)})".replace("  ", " ")
            if (failed.isNotEmpty()) {
                out += Finding(
                    id = "selftest_fail_%02x".format(mid), title = "Prueba interna reprobada: $component",
                    system = systemOf(mid, diesel), severity = Severity.WARNING, confidence = 0.8,
                    evidence = listOf("La ECU probó este componente y quedó fuera de sus límites.") + failed.take(3).map(::line),
                    causes = causesOf(mid),
                    recommendation = "Si aún no hay código de falla, está por aparecer. Conviene revisarlo antes de que encienda el check engine.",
                    relatedDtcs = dtcsOf(mid), kind = FindingKind.SELF_TEST,
                )
            } else if (near.isNotEmpty()) {
                out += Finding(
                    id = "selftest_near_%02x".format(mid), title = "Falla anticipada: $component",
                    system = systemOf(mid, diesel), severity = Severity.INFO, confidence = 0.6,
                    evidence = listOf("La prueba interna aprobó, pero quedó a menos del 10 % de su límite.") + near.take(3).map(::line),
                    causes = causesOf(mid),
                    recommendation = "No requiere acción ahora. Vuelve a escanear en unas semanas para ver si empeora.",
                    relatedDtcs = dtcsOf(mid), kind = FindingKind.SELF_TEST,
                )
            }
        }
        return out
    }
}

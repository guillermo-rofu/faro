package cl.faro.diagnosis

import cl.faro.obd.Sensor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

object HealthScorer {

    fun confidence(input: AnalysisInput): DataConfidence {
        val v = RuleEngine.View(input)
        return when {
            v.warmIdle.size >= 30 && v.cruise.size >= 30 -> DataConfidence.HIGH
            v.warmIdle.size >= 30 || v.cruise.size >= 30 || v.runningMinutes >= 10 -> DataConfidence.MEDIUM
            else -> DataConfidence.LOW
        }
    }

    /** Diésel o turbo: el sistema "Diésel y turbo" existe y pesa en la nota. */
    fun dieselOrTurbo(input: AnalysisInput) = input.ranges.isDiesel || input.ranges.isTurbo

    /** Sistemas que aplican a este auto. */
    fun systemsFor(input: AnalysisInput): List<VehicleSystem> =
        VehicleSystem.entries.filter { it != VehicleSystem.DIESEL_TURBO || dieselOrTurbo(input) }

    /** En un bencinero sin turbo, lo de "Diésel y turbo" (p. ej. presión de riel de inyección directa) cuenta en combustión. */
    fun effectiveSystem(f: Finding, input: AnalysisInput): VehicleSystem =
        if (f.system == VehicleSystem.DIESEL_TURBO && !dieselOrTurbo(input)) VehicleSystem.ENGINE else f.system

    /**
     * Puntos que descuenta un hallazgo de su sistema.
     * Patrones, reglas y tendencias: crítico 40 · atención 25 · vigilar 12 · aviso 5 (las reglas informativas no restan).
     * Autodiagnóstico del modo 06: reprobado 15 · cerca del límite 4.
     * Código suelto (sin un patrón que lo explique): guardado según su gravedad, mínimo 15 · pendiente 6.
     * Con confianza media (bajo 0,65) se descuenta la mitad.
     */
    fun penalty(f: Finding, input: AnalysisInput): Double {
        val base = when (f.kind) {
            FindingKind.SELF_TEST -> if (f.severity >= Severity.WARNING) 15.0 else 4.0
            FindingKind.CODE -> if (f.dtc != null && f.dtc in input.storedDtcs) maxOf(15.0, severityPoints(f.severity)) else 6.0
            FindingKind.RULE -> if (f.severity == Severity.INFO) 0.0 else severityPoints(f.severity)
            FindingKind.PATTERN, FindingKind.TREND -> severityPoints(f.severity)
        }
        return base * if (f.confidence >= 0.65) 1.0 else 0.5
    }

    private fun severityPoints(s: Severity) = when (s) {
        Severity.CRITICAL -> 40.0
        Severity.WARNING -> 25.0
        Severity.WATCH -> 12.0
        Severity.INFO -> 5.0
    }

    /** Grupos de datos clave por sistema: cada grupo cuenta si el auto entrega al menos uno de sus sensores. */
    private fun keyGroups(sys: VehicleSystem, input: AnalysisInput): List<Set<Sensor>> {
        val diesel = input.ranges.isDiesel
        return when (sys) {
            VehicleSystem.ENGINE -> listOfNotNull(
                setOf(Sensor.RPM), setOf(Sensor.ENGINE_LOAD, Sensor.ABS_LOAD), setOf(Sensor.MAF, Sensor.MAP, Sensor.MAP_HI),
                if (input.ranges.usesFuelTrims) setOf(Sensor.STFT_B1, Sensor.LTFT_B1) else null,
                if (diesel) setOf(Sensor.FUEL_RATE, Sensor.INJECTION_TIMING, Sensor.TORQUE_ACTUAL) else setOf(Sensor.TIMING_ADVANCE),
            )
            VehicleSystem.COOLING -> listOf(setOf(Sensor.COOLANT_TEMP), setOf(Sensor.INTAKE_TEMP, Sensor.AMBIENT_TEMP, Sensor.OIL_TEMP))
            VehicleSystem.ELECTRICAL -> listOf(setOf(Sensor.BATTERY_VOLTAGE, Sensor.MODULE_VOLTAGE))
            VehicleSystem.EMISSIONS -> if (diesel) listOf(
                setOf(Sensor.EGR_CMD, Sensor.EGR_ERROR), setOf(Sensor.DPF_DELTA_P, Sensor.DPF_TEMP_IN, Sensor.EGT_B1S1),
            ) else listOf(
                setOf(Sensor.O2_B1S1, Sensor.LAMBDA_B1S1, Sensor.LAMBDA_V_B1S1), setOf(Sensor.O2_B1S2),
            )
            VehicleSystem.DIESEL_TURBO -> listOfNotNull(
                if (diesel) setOf(Sensor.FUEL_RAIL, Sensor.FUEL_RAIL_ABS, Sensor.FUEL_RAIL_REL) else null,
                setOf(Sensor.BOOST_ACTUAL, Sensor.MAP, Sensor.MAP_HI), setOf(Sensor.BOOST_CMD),
            )
        }
    }

    fun coverageOf(sys: VehicleSystem, input: AnalysisInput, seen: Set<Sensor>): Double {
        val groups = keyGroups(sys, input)
        var hits = groups.count { g -> g.any { it in seen } }
        var total = groups.size
        // en emisiones también cuentan los monitores de preparación y el modo 06
        if (sys == VehicleSystem.EMISSIONS) {
            total++
            if (input.monitor != null || input.selfTests.any { !it.notRun }) hits++
        }
        return if (total == 0) 1.0 else hits.toDouble() / total
    }

    fun score(findings: List<Finding>, input: AnalysisInput): HealthReport {
        val applicable = systemsFor(input)
        val seen = input.samples.flatMap { it.v.keys }.toSet()
        val bySys = findings.groupBy { effectiveSystem(it, input) }
        val systems = applicable.map { sys ->
            val list = bySys[sys].orEmpty()
            val coverage = coverageOf(sys, input, seen)
            val penalty = list.sumOf { penalty(it, input) }
            val score = if (coverage < 0.5 && list.isEmpty()) null else (100.0 - penalty).coerceIn(0.0, 100.0).roundToInt()
            val top = list.maxByOrNull { penalty(it, input) }?.takeIf { penalty(it, input) > 0 }
            val reason = when {
                score == null -> "Sin datos suficientes: el auto no entrega los sensores clave de este sistema."
                top != null -> top.title
                else -> "Sin problemas detectados."
            }
            SystemHealth(sys, score, coverage, reason)
        }
        val scored = systems.filter { it.score != null }.ifEmpty { systems.map { it.copy(score = 100) } }
        val dt = dieselOrTurbo(input)
        val weightSum = scored.sumOf { it.system.weight(dt) }.takeIf { it > 0 } ?: 1.0
        val weighted = scored.sumOf { it.score!! * it.system.weight(dt) } / weightSum
        val worst = scored.minBy { it.score!! }
        var overall = weighted
        // Freno 1: la nota final nunca queda más de 20 puntos sobre el peor sistema.
        overall = min(overall, worst.score!! + 20.0)
        // Topes heredados: un problema importante nunca debe mostrarse como "Excelente".
        val serious = findings.filter { it.kind != FindingKind.TREND && it.kind != FindingKind.SELF_TEST || it.severity >= Severity.WARNING }
        if (serious.any { it.severity == Severity.WATCH }) overall = min(overall, 92.0)
        if (serious.any { it.severity == Severity.WARNING }) overall = min(overall, 82.0)
        if (input.monitor?.milOn == true || input.storedDtcs.isNotEmpty()) overall = min(overall, 79.0)
        // Freno 2: con una falla crítica la nota queda en 40 como máximo.
        val critical = findings.firstOrNull { it.severity == Severity.CRITICAL }
        if (critical != null) overall = min(overall, 40.0)
        val score = overall.roundToInt().coerceIn(0, 100)
        val explanation = when {
            critical != null -> "Falla crítica en ${effectiveSystem(critical, input).label.lowercase()}: ${critical.title.lowercase()}. No se recomienda manejar hasta revisar."
            worst.score!! < 80 -> "${worst.system.label} baja la nota: ${worst.reason.replaceFirstChar { it.lowercase() }}"
            findings.any { it.kind == FindingKind.TREND || it.id.startsWith("selftest_near") } -> "Todo en buen estado hoy, con avisos a futuro que conviene seguir."
            else -> "Todos los sistemas revisados están en buen estado."
        }
        val tests = input.selfTests
        return HealthReport(
            score = score,
            label = label(score),
            bySystem = scored.filter { s -> systems.any { it.system == s.system && it.score != null } }.associate { it.system to it.score!! },
            confidence = confidence(input),
            systems = systems,
            explanation = explanation,
            coverage = CoverageSummary(
                sensorsRead = seen.size, sensorsTotal = Sensor.entries.size,
                testsRun = tests.count { !it.notRun }, testsTotal = tests.size,
            ),
            driveWarning = critical != null,
        )
    }

    fun label(score: Int) = when {
        score >= 90 -> "Excelente"
        score >= 75 -> "Bueno"
        score >= 55 -> "Requiere atención"
        else -> "Crítico"
    }
}

object DiagnosisEngine {

    fun analyze(
        input: AnalysisInput,
        now: Long,
        currentYear: Int,
        market: Map<String, MarketPrice> = emptyMap(),
    ): AnalysisResult {
        // 1) reglas por condición de manejo · 2) patrones cruzados que las combinan · 3) modo 06 · 4) tendencias
        val rules = RuleEngine.evaluate(input)
        val cross = CrossPatterns.evaluate(input, rules)
        val sensorFindings = (rules.filter { it.id !in cross.superseded } + cross.added +
            SelfTestRules.evaluate(input.selfTests, input.ranges.isDiesel, cross.consumedMids) +
            Trends.evaluate(input, SessionMetrics.compute(input), now)).toMutableList()
        val dtcFindings = mutableListOf<Finding>()
        // códigos pendientes que ya aparecieron en lecturas anteriores: la falla se está formando
        val sessionStart = input.samples.minOfOrNull { it.t } ?: now
        val pendingBefore = input.history.filter { it.timestamp < sessionStart }.flatMap { it.pending }.toSet()

        val allCodes = input.storedDtcs.map { it to true } + input.pendingDtcs.filter { it !in input.storedDtcs }.map { it to false }
        val distMil = input.samples.lastOrNull { it.v.containsKey(Sensor.DIST_MIL) }?.get(Sensor.DIST_MIL) ?: 0.0
        for ((code, stored) in allCodes) {
            val info = DtcLibrary.lookup(code)
            val severity = if (stored) info.severity else lower(info.severity)
            val related = sensorFindings.indexOfFirst { code in it.relatedDtcs }
            if (related >= 0) {
                // Fusionar: el análisis de sensores explica mejor la causa; el código lo confirma.
                val f = sensorFindings[related]
                val repeat = !stored && code in pendingBefore
                sensorFindings[related] = f.copy(
                    severity = maxOf(f.severity, severity),
                    confidence = min(0.95, f.confidence + if (stored) 0.2 else if (repeat) 0.15 else 0.1),
                    evidence = f.evidence + "Confirmado por el código $code (${info.description})${if (stored) "" else ", pendiente"}." +
                        if (repeat) " Ya había aparecido en una lectura anterior." else "",
                    dtc = f.dtc ?: code,
                )
                continue
            }
            val repeat = !stored && code in pendingBefore
            val ev = mutableListOf(
                if (stored) "Código almacenado en el computador del auto." else "Código pendiente: el auto lo detectó, pero aún no enciende el check engine.",
            )
            if (repeat) ev += "Apareció también en una lectura anterior: la falla se está formando y pronto encenderá el check engine."
            if (stored && distMil > 0) ev += "El auto ha recorrido ${distMil.toInt()} km con el check engine encendido."
            if (!info.known) ev += "Para mayor precisión se recomienda un escáner de la marca."
            dtcFindings += Finding(
                id = "dtc_$code", title = "$code · ${info.description}", system = info.system,
                severity = severity, confidence = if (stored) 0.85 else if (repeat) 0.7 else 0.6,
                evidence = ev, causes = info.causes,
                recommendation = if (info.known) "Pide cotización indicando el código $code." else "Requiere diagnóstico presencial.",
                dtc = code, kind = FindingKind.CODE,
            )
        }

        val findings = (sensorFindings + dtcFindings)
            .sortedWith(compareByDescending<Finding> { it.severity.ordinal }.thenByDescending { it.confidence })
        val priced = findings.map { CostEstimator.priceFinding(it, input.profile, currentYear, market) }
        val health = HealthScorer.score(findings, input)

        val actionable = priced.filter { it.finding.severity >= Severity.WATCH && it.cost != null }
        val next = actionable.maxByOrNull { it.finding.severity.ordinal * 10 + it.finding.confidence }
        val important = actionable.filter { it.finding.severity >= Severity.WARNING }
        val total = if (important.isEmpty()) null else CostRange(
            min = important.sumOf { it.cost!!.min },
            max = important.sumOf { it.cost!!.max },
            expected = important.sumOf { it.cost!!.expected },
        )
        return AnalysisResult(now, priced, health, next, total, input.samples.size)
    }

    private fun lower(s: Severity) = when (s) {
        Severity.CRITICAL -> Severity.WARNING
        Severity.WARNING -> Severity.WATCH
        else -> s
    }
}

/** Texto para compartir el diagnóstico (WhatsApp, correo) o enviarlo a talleres para cotizar. */
object ShareReport {
    fun build(
        vehicle: String, vin: String?, result: AnalysisResult?,
        stored: List<String>, pending: List<String>,
    ): String = buildString {
        val df = SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.forLanguageTag("es-CL"))
        appendLine("🔧 Prediagnóstico Faro")
        appendLine("Vehículo: $vehicle")
        if (!vin.isNullOrBlank()) appendLine("VIN: $vin")
        if (result == null) {
            appendLine("Sin análisis disponible todavía.")
            return@buildString
        }
        appendLine("Fecha: ${df.format(Date(result.timestamp))}")
        appendLine()
        append(PlainLanguage.text(result))
        appendLine()
        appendLine("Detalle técnico para el taller:")
        appendLine("Salud del vehículo: ${result.health.score}/100 (${result.health.label}) · confianza ${result.health.confidence.label.lowercase()}")
        if (stored.isNotEmpty()) appendLine("Códigos almacenados: ${stored.joinToString()}")
        if (pending.isNotEmpty()) appendLine("Códigos pendientes: ${pending.joinToString()}")
        appendLine()
        val relevant = result.findings.filter { it.finding.severity >= Severity.WATCH }
        if (relevant.isEmpty()) appendLine("No se detectaron anomalías.")
        relevant.forEachIndexed { i, pf ->
            val f = pf.finding
            appendLine("${i + 1}. ${f.title} [${f.severity.label}]")
            f.evidence.forEach { appendLine("   • $it") }
            pf.causes.take(3).forEach { c ->
                appendLine("   → ${c.repair.name}: ${(c.probability * 100).roundToInt()}% prob. · ${CostEstimator.formatRange(c.cost)} (${c.source.label})")
                c.offers.firstOrNull()?.let { o ->
                    appendLine("     Repuesto: ${o.name}${if (o.partNumber.isNotBlank()) " (N° ${o.partNumber})" else ""} · ${CostEstimator.formatClp(o.priceClp)} en ${o.store}")
                }
            }
            appendLine()
        }
        result.totalExpected?.let { appendLine("Costo referencial total (hallazgos importantes): ${CostEstimator.formatRange(it)}") }
        appendLine("Estimación basada en sensores OBD-II; requiere confirmación presencial del taller.")
    }
}

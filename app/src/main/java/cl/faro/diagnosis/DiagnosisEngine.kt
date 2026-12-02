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

    fun score(findings: List<Finding>, input: AnalysisInput): HealthReport {
        val bySystem = VehicleSystem.entries.associateWith { sys ->
            val penalty = findings.filter { it.system == sys }.sumOf { it.severity.penalty * (0.5 + 0.5 * it.confidence) }
            (100.0 - penalty).coerceIn(0.0, 100.0)
        }
        val weighted = bySystem.entries.sumOf { it.value * it.key.weight } / VehicleSystem.entries.sumOf { it.weight }
        val minSub = bySystem.values.minOrNull() ?: 100.0
        var overall = 0.65 * weighted + 0.35 * minSub
        // Topes: un problema importante nunca debe mostrarse como "Excelente".
        if (findings.any { it.severity == Severity.WATCH }) overall = min(overall, 92.0)
        if (findings.any { it.severity == Severity.WARNING }) overall = min(overall, 82.0)
        if (input.monitor?.milOn == true || input.storedDtcs.isNotEmpty()) overall = min(overall, 79.0)
        if (findings.any { it.severity == Severity.CRITICAL }) overall = min(overall, 49.0)
        val score = overall.roundToInt().coerceIn(0, 100)
        return HealthReport(
            score = score,
            label = label(score),
            bySystem = bySystem.mapValues { it.value.roundToInt() },
            confidence = confidence(input),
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
        val sensorFindings = RuleEngine.evaluate(input).toMutableList()
        val dtcFindings = mutableListOf<Finding>()

        val allCodes = input.storedDtcs.map { it to true } + input.pendingDtcs.filter { it !in input.storedDtcs }.map { it to false }
        val distMil = input.samples.lastOrNull { it.v.containsKey(Sensor.DIST_MIL) }?.get(Sensor.DIST_MIL) ?: 0.0
        for ((code, stored) in allCodes) {
            val info = DtcLibrary.lookup(code)
            val severity = if (stored) info.severity else lower(info.severity)
            val related = sensorFindings.indexOfFirst { code in it.relatedDtcs }
            if (related >= 0) {
                // Fusionar: el análisis de sensores explica mejor la causa; el código lo confirma.
                val f = sensorFindings[related]
                sensorFindings[related] = f.copy(
                    severity = maxOf(f.severity, severity),
                    confidence = min(0.95, f.confidence + if (stored) 0.2 else 0.1),
                    evidence = f.evidence + "Confirmado por el código $code (${info.description})${if (stored) "" else ", pendiente"}.",
                    dtc = f.dtc ?: code,
                )
                continue
            }
            val ev = mutableListOf(
                if (stored) "Código almacenado en el computador del auto." else "Código pendiente: el auto lo detectó, pero aún no enciende el check engine.",
            )
            if (stored && distMil > 0) ev += "El auto ha recorrido ${distMil.toInt()} km con el check engine encendido."
            if (!info.known) ev += "Para mayor precisión se recomienda un escáner de la marca."
            dtcFindings += Finding(
                id = "dtc_$code", title = "$code · ${info.description}", system = info.system,
                severity = severity, confidence = if (stored) 0.85 else 0.6,
                evidence = ev, causes = info.causes,
                recommendation = if (info.known) "Pide cotización indicando el código $code." else "Requiere diagnóstico presencial.",
                dtc = code,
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

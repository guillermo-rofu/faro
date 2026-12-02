package cl.faro.purchase

import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.MarketPrice
import cl.faro.diagnosis.PriceSource
import cl.faro.diagnosis.RepairCatalog
import cl.faro.diagnosis.Severity
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.VehicleProfile
import kotlin.math.roundToLong

enum class ForecastCategory(val label: String) {
    DETECTED("Fallas detectadas hoy por el escáner"),
    MAINTENANCE("Mantenciones que vencen"),
    KNOWN_ISSUE("Fallas típicas de este modelo"),
}

data class ForecastLine(
    val key: String,
    val category: ForecastCategory,
    val name: String,
    val probability: Double,
    val minClp: Long,
    val maxClp: Long,
    val reason: String,
    val source: PriceSource,
) {
    val expectedClp: Long get() = ((minClp * 0.55 + maxClp * 0.45) * probability / 1000).roundToLong() * 1000
}

/** Lo que devuelve el backend (Gemini + caché) para un modelo y kilometraje. */
data class CloudForecastItem(val key: String, val name: String, val probability: Double, val minClp: Long, val maxClp: Long, val reason: String)

data class CloudForecast(
    val maintenance: List<CloudForecastItem>,
    val knownIssues: List<CloudForecastItem>,
    val timingDrive: String,      // chain | belt | unknown
    val notes: String,
    val sources: List<String>,
)

data class ForecastInput(
    val profile: VehicleProfile,
    val odometerKm: Int,
    val kmNext6m: Int,
    val hasServiceHistory: Boolean,
    val analysis: AnalysisResult?,
    val cloud: CloudForecast?,
    val market: Map<String, MarketPrice>,
    val currentYear: Int,
)

data class ForecastResult(
    val lines: List<ForecastLine>,
    val expectedClp: Long,
    val likelyClp: Long,     // solo lo de alta probabilidad (≥70%): "inversión casi segura"
    val minClp: Long,
    val maxClp: Long,
    val notes: List<String>,
    val usedCloud: Boolean,
)

/**
 * Proyección de gastos a 6 meses = fallas detectadas hoy + mantenciones que vencen + fallas típicas del modelo.
 * Funciona sin conexión con la pauta genérica; con el backend usa la pauta del fabricante y fallas conocidas (Gemini).
 */
object ForecastEngine {

    private data class Rule(
        val key: String,
        val intervalKm: Int?,
        val intervalMonths: Int?,
        val weight: Double = 0.9,       // probabilidad de que efectivamente haya que hacerlo al vencer
        val applies: (VehicleProfile) -> Boolean = { true },
    )

    private val rules = listOf(
        Rule("oil_change", 10_000, 12, 0.95),
        Rule("air_filter", 20_000, 24, 0.9),
        Rule("cabin_filter", 15_000, 12, 0.7),
        Rule("spark_plugs", 60_000, null, 0.9) { it.fuel != FuelType.DIESEL },
        Rule("glow_plugs", 100_000, null, 0.4) { it.fuel == FuelType.DIESEL },
        Rule("fuel_filter", 40_000, null, 0.6),
        Rule("brake_pads", 40_000, null, 0.75),
        Rule("brake_discs", 80_000, null, 0.5),
        Rule("brake_fluid", null, 24, 0.8),
        Rule("coolant_flush", 60_000, 48, 0.7),
        Rule("transmission_service", 60_000, null, 0.5),
        Rule("timing_belt_kit", 90_000, 60, 0.9),
        Rule("drive_belt", 90_000, null, 0.6),
        Rule("tires", 50_000, null, 0.6),
        Rule("suspension", 100_000, null, 0.4),
    )

    fun forecast(input: ForecastInput): ForecastResult {
        val p = input.profile
        val km = input.odometerKm
        val window = input.kmNext6m
        val age = if (p.year > 0) (input.currentYear - p.year).coerceAtLeast(0) else 8
        val lines = mutableListOf<ForecastLine>()
        val notes = mutableListOf<String>()

        // 1) Fallas detectadas por el escáner
        input.analysis?.findings
            ?.filter { it.finding.severity >= Severity.WATCH && it.cost != null }
            ?.forEach { pf ->
                val prob = when (pf.finding.severity) {
                    Severity.CRITICAL -> 1.0
                    Severity.WARNING -> 0.85
                    else -> 0.45
                }
                val cost = pf.cost!!
                lines += ForecastLine(
                    key = pf.causes.firstOrNull()?.repair?.key ?: pf.finding.id,
                    category = ForecastCategory.DETECTED,
                    name = pf.finding.title,
                    probability = prob,
                    minClp = cost.min, maxClp = cost.max,
                    reason = pf.causes.firstOrNull()?.let { "Causa más probable: ${it.repair.name}" } ?: pf.finding.recommendation,
                    source = pf.causes.firstOrNull()?.source ?: PriceSource.LOCAL,
                )
            }
        if (input.analysis == null) notes += "Escanea el auto con el KW905 para sumar las fallas que tenga hoy."

        // Distribución: la proyección del backend manda; si no, la ficha del VIN
        val timingDrive = input.cloud?.timingDrive?.takeIf { it != "unknown" } ?: p.timingDrive

        // 2) Mantenciones según pauta genérica
        val local = mutableListOf<ForecastLine>()
        for (r in rules) {
            if (!r.applies(p)) continue
            var prob = 0.0
            var reason = ""
            if (r.intervalKm != null) {
                val next = (km / r.intervalKm + 1) * r.intervalKm
                val last = (km / r.intervalKm) * r.intervalKm
                if (next - km <= window) {
                    prob = r.weight
                    reason = "Pauta: vence a los ${MileageCheck.fmt(next)} km"
                }
                if (!input.hasServiceHistory && last > 0 && prob < 0.6) {
                    prob = 0.6 * r.weight / 0.9
                    reason = "Sin historial: no hay evidencia de que se hiciera a los ${MileageCheck.fmt(last)} km"
                }
            }
            if (r.intervalMonths != null && !input.hasServiceHistory && age * 12 >= r.intervalMonths && prob < 0.6) {
                prob = 0.6
                reason = "Sin historial: se recomienda cada ${r.intervalMonths / 12} años"
            }
            if (r.key == "timing_belt_kit" && prob > 0) {
                when (timingDrive) {
                    "chain" -> continue                     // motor con cadena: no aplica
                    "belt" -> Unit
                    else -> { prob *= 0.5; reason += " (si el motor usa correa)" }
                }
            }
            if (prob <= 0) continue
            val (cost, src) = CostEstimator.priceFor(r.key, p, input.currentYear, input.market)
            local += ForecastLine(r.key, ForecastCategory.MAINTENANCE, RepairCatalog[r.key].name, round2(prob), cost.min, cost.max, reason, src)
        }
        // Batería por antigüedad
        if (age >= 4) {
            val (cost, src) = CostEstimator.priceFor("battery", p, input.currentYear, input.market)
            local += ForecastLine("battery", ForecastCategory.MAINTENANCE, RepairCatalog["battery"].name,
                round2(minOf(0.6, 0.15 + 0.1 * (age - 3))), cost.min, cost.max, "Las baterías duran 3–5 años", src)
        }

        // 3) Datos del modelo (Gemini): pauta del fabricante + fallas conocidas
        val cloud = input.cloud
        if (cloud != null && cloud.maintenance.isNotEmpty()) {
            val cloudKeys = cloud.maintenance.map { it.key }.toSet()
            cloud.maintenance.forEach { c ->
                lines += ForecastLine(c.key, ForecastCategory.MAINTENANCE, c.name, round2(c.probability), c.minClp, c.maxClp, c.reason, PriceSource.AI)
            }
            // La pauta genérica solo agrega lo claramente vencido que la IA no mencionó
            lines += local.filter { it.key !in cloudKeys && it.probability >= 0.85 && !(it.key == "timing_belt_kit" && timingDrive == "chain") }
        } else {
            lines += local
            notes += if (cloud == null) "Pauta genérica: conéctate para usar la pauta del fabricante y fallas típicas del modelo." else "No se encontró pauta específica; se usa la pauta genérica."
        }
        when (timingDrive) {
            "chain" -> notes += "Este motor usa cadena de distribución (no requiere cambio periódico de correa)."
            "belt" -> notes += "Este motor usa correa de distribución: su cambio es crítico; si se corta puede dañar el motor."
        }
        cloud?.knownIssues?.forEach { c ->
            lines += ForecastLine(c.key, ForecastCategory.KNOWN_ISSUE, c.name, round2(c.probability), c.minClp, c.maxClp, c.reason, PriceSource.AI)
        }
        cloud?.notes?.takeIf { it.isNotBlank() }?.let { notes += it }

        // Evitar doble conteo: si el escáner ya detectó una falla con la misma reparación, no se suma la mantención
        val detectedKeys = lines.filter { it.category == ForecastCategory.DETECTED }.map { it.key }.toSet()
        val finalLines = lines
            .filterNot { it.category == ForecastCategory.MAINTENANCE && it.key in detectedKeys }
            .sortedWith(compareBy<ForecastLine> { it.category.ordinal }.thenByDescending { it.probability })

        return ForecastResult(
            lines = finalLines,
            expectedClp = finalLines.sumOf { it.expectedClp },
            likelyClp = finalLines.filter { it.probability >= 0.7 }.sumOf { (it.minClp * 0.55 + it.maxClp * 0.45).roundToLong() / 1000 * 1000 },
            minClp = finalLines.filter { it.probability >= 0.7 }.sumOf { it.minClp },
            maxClp = finalLines.filter { it.probability >= 0.3 }.sumOf { it.maxClp },
            notes = notes,
            usedCloud = cloud != null,
        )
    }

    private fun round2(v: Double) = (v * 100).toInt() / 100.0
}

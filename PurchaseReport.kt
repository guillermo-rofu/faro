package cl.faro.purchase

import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CostEstimator
import kotlin.math.roundToInt

/** Informe de compra para compartir o usar al negociar el precio con el vendedor. */
object PurchaseReport {
    fun build(vehicle: String, mileage: MileageReport, forecast: ForecastResult, analysis: AnalysisResult?): String = buildString {
        appendLine("🚗 Informe de compra Faro")
        appendLine("Vehículo: $vehicle")
        mileage.bestKm?.let { appendLine("Kilometraje: ${MileageCheck.fmt(it)} km (${mileage.source})") }
        mileage.flags.forEach { appendLine("• ${it.title}: ${it.detail}") }
        analysis?.let { appendLine("Salud según escáner: ${it.health.score}/100 (${it.health.label})") }
        appendLine()
        appendLine("Inversión estimada próximos 6 meses: ${CostEstimator.formatClp(forecast.expectedClp)}")
        appendLine("Casi segura (probabilidad ≥70%): ${CostEstimator.formatClp(forecast.likelyClp)}")
        appendLine("Rango: ${CostEstimator.formatClp(forecast.minClp)} – ${CostEstimator.formatClp(forecast.maxClp)}")
        ForecastCategory.entries.forEach { cat ->
            val lines = forecast.lines.filter { it.category == cat }
            if (lines.isEmpty()) return@forEach
            appendLine()
            appendLine(cat.label + ":")
            lines.forEach { l ->
                appendLine("• ${l.name} — ${(l.probability * 100).roundToInt()}% · ${CostEstimator.formatClp(l.minClp)}–${CostEstimator.formatClp(l.maxClp)}")
                if (l.reason.isNotBlank()) appendLine("   ${l.reason}")
            }
        }
        if (forecast.notes.isNotEmpty()) {
            appendLine()
            forecast.notes.forEach { appendLine("Nota: $it") }
        }
        appendLine()
        appendLine("Estimación referencial basada en sensores OBD-II, pauta de mantención y precios de mercado; confirmar con un taller.")
    }
}

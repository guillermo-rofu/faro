package cl.faro.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.ExpertHypothesis
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.RepairCatalog
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.ui.components.Pill
import cl.faro.ui.components.ProgressBar
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.SeverityPill
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.severityColor
import java.util.Calendar

/**
 * "Mecánico experto": la IA mira TODO lo leído (sensores por condición, códigos, autodiagnósticos, pruebas guiadas)
 * como un maestro mecánico, y propone fallas probables aunque el auto no tenga códigos.
 */
@Composable
fun ExpertCard(state: UiState) {
    val o = state.expert
    SectionCard(title = "Mecánico experto (IA)") {
        Text(
            "Interpreta en conjunto todo lo que leyó el scanner, como un maestro mecánico con experiencia en todas las marcas. " +
                "Encuentra fallas aunque no haya códigos de error. Mientras más manejes conectado, mejor el análisis.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        Spacer(Modifier.height(8.dp))
        if (o == null) {
            Button(onClick = { MonitorManager.askExpert() }, enabled = !state.expertLoading) { Text("Pedir opinión experta") }
        } else {
            OutlinedButton(onClick = { MonitorManager.askExpert() }, enabled = !state.expertLoading) { Text("Actualizar con los datos nuevos") }
        }
        if (state.expertLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Accent)
            Text("Analizando… puede tardar hasta un minuto.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        if (state.expertMessage.isNotBlank()) {
            Text(state.expertMessage, style = MaterialTheme.typography.bodySmall, color = Warn, modifier = Modifier.padding(top = 6.dp))
        }
        if (o == null) return@SectionCard

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (label, color) = when (o.overall) {
                "bueno" -> "Estado bueno" to Ok
                "malo" -> "Estado malo" to Crit
                else -> "Estado regular" to Warn
            }
            Pill(label, color)
            Spacer(Modifier.width(8.dp))
            Text("Confianza ${o.confidence}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        Spacer(Modifier.height(6.dp))
        Text(o.summary, style = MaterialTheme.typography.bodyMedium)

        val year = remember { Calendar.getInstance().get(Calendar.YEAR) }
        if (o.hypotheses.isEmpty()) {
            Text("No ve fallas probables con estos datos.", style = MaterialTheme.typography.bodySmall, color = Ok, modifier = Modifier.padding(top = 6.dp))
        }
        o.hypotheses.forEach { h -> HypothesisBlock(h, state, year) }

        if (o.patternReview.isNotEmpty()) {
            val titles = state.analysis?.findings.orEmpty().associate { it.finding.id to it.finding.title }
            Section(
                "Qué opina de los patrones que encontró el teléfono",
                o.patternReview.map { r ->
                    val verdict = when (r.verdict) { "confirma" -> "Lo confirma"; "descarta" -> "Lo descarta"; else -> "Tiene dudas" }
                    "${titles[r.id] ?: r.id}: $verdict. ${r.reason}".trim()
                },
            )
        }
        Section("Normal para este modelo", o.normalForModel)
        Section("Revisiones recomendadas", o.checks)
        if (o.suggestedTests.isNotEmpty()) {
            Section("Pruebas guiadas que ayudarían (Técnico → Pruebas)", o.suggestedTests.mapNotNull { GuidedTests.byId(it)?.title })
        }
        Section("Datos que faltaron", o.dataGaps)
        Spacer(Modifier.height(8.dp))
        Text(
            "Opinión orientativa generada por IA a partir de los sensores; no reemplaza la revisión de un taller.",
            style = MaterialTheme.typography.labelSmall, color = TextMuted,
        )
    }
}

@Composable
private fun HypothesisBlock(h: ExpertHypothesis, state: UiState, year: Int) {
    Column(Modifier.padding(top = 12.dp)) {
        HorizontalDivider()
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(h.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            SeverityPill(h.severity)
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            ProgressBar(h.probability.toFloat(), severityColor(h.severity), Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text("${(h.probability * 100).toInt()} % · ${urgencyLabel(h.urgency)}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        h.evidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        h.against.forEach { Text("– $it", style = MaterialTheme.typography.bodySmall, color = TextMuted) }
        if (h.confirm.isNotEmpty()) {
            Text("Para confirmar:", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
            h.confirm.forEach { Text("→ $it", style = MaterialTheme.typography.bodySmall) }
        }
        h.repairKeys.forEach { key ->
            val item = RepairCatalog.items[key] ?: return@forEach
            val (cost, _) = CostEstimator.priceFor(key, state.profile, year, state.prices)
            Text("${item.name}: ${CostEstimator.formatRange(cost)}", style = MaterialTheme.typography.bodySmall, color = Accent)
        }
    }
}

private fun urgencyLabel(u: String) = when (u) {
    "ahora" -> "atender ya"
    "pronto" -> "en las próximas semanas"
    "programar" -> "en la próxima mantención"
    else -> "vigilar"
}

@Composable
private fun Section(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
    lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextMuted) }
}

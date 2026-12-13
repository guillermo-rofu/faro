package cl.faro.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.PlainLanguage
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn

/** "Traductor a palabras sencillas": el diagnóstico explicado para quien no sabe de mecánica. */
@Composable
fun PlainCard(a: AnalysisResult, maxItems: Int = 3) {
    val r = PlainLanguage.report(a)
    SectionCard(title = "En palabras simples") {
        Text(r.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(r.detail, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
        r.items.take(maxItems).forEachIndexed { i, it ->
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                if (i > 0) { HorizontalDivider(); Spacer(Modifier.height(10.dp)) }
                Text("${i + 1}. ${it.title}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(it.why, style = MaterialTheme.typography.bodyMedium)
                Text(
                    it.urgency.label, style = MaterialTheme.typography.labelLarge,
                    color = when (it.urgency) {
                        PlainLanguage.Urgency.STOP -> Crit
                        PlainLanguage.Urgency.SOON -> Warn
                        PlainLanguage.Urgency.NEXT_SERVICE -> Accent
                        PlainLanguage.Urgency.WATCH -> Ok
                    },
                )
                it.cost?.let { c -> Text("Costo aproximado: $c", style = MaterialTheme.typography.bodySmall, color = TextMuted) }
            }
        }
        if (r.items.size > maxItems) {
            Text("Y ${r.items.size - maxItems} más en la pestaña Diagnóstico.", style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 8.dp))
        }
        r.future.take(2).forEach {
            Text("A futuro: ${it.title}.", style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

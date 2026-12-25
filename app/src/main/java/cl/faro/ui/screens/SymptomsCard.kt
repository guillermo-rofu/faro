package cl.faro.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CheckStatus
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.Symptoms
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn

/**
 * "¿Qué le notas al auto?": el dueño marca síntomas; Faro vigila más seguido los sensores relacionados,
 * recomienda las pruebas que los confirman o descartan, y cruza cada síntoma con lo que vio.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SymptomsCard(state: UiState) {
    val available = remember(state.profile, state.supported) { GuidedTests.available(state.profile, state.supported) }
    val checks = remember(state.symptoms, state.analysis, state.guidedResults, available) {
        Symptoms.check(state.symptoms, state.analysis, state.guidedResults, available)
    }
    SectionCard(title = "¿Qué le notas al auto?") {
        Text(
            "Marca lo que sientes o escuchas. Faro vigila más de cerca esos sistemas y te dice si los datos lo confirman o lo descartan.",
            style = MaterialTheme.typography.bodyMedium, color = TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Symptoms.all.forEach { s ->
                val on = s.id in state.symptoms
                FilterChip(
                    selected = on, onClick = { MonitorManager.toggleSymptom(s.id) },
                    label = { Text(s.label) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Accent.copy(alpha = 0.18f), selectedLabelColor = Accent),
                )
            }
        }
        checks.forEach { c ->
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (c.status) {
                    CheckStatus.CONFIRMED -> Pill("Los datos lo explican", Warn)
                    CheckStatus.NOT_SEEN -> Pill("No se ve en los datos", Ok)
                    CheckStatus.PENDING -> Pill("Falta confirmar", InfoColor)
                }
                Spacer(Modifier.width(8.dp))
                Text(c.symptom.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            Column(Modifier.padding(top = 4.dp)) {
                c.lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
            }
        }
        if (state.symptoms.isNotEmpty() && state.analysis == null) {
            Spacer(Modifier.height(8.dp))
            Text("Conecta el escáner y maneja unos minutos para cruzar tus síntomas con los datos.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

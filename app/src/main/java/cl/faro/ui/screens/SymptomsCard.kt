package cl.faro.ui.screens

import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.foundation.clickable
import cl.faro.ui.components.keepVisible
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import cl.faro.ui.theme.Crit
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
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SymptomsCard(state: UiState) {
    val available = remember(state.profile, state.supported) { GuidedTests.available(state.profile, state.supported) }
    val checks = remember(state.symptoms, state.analysis, state.guidedResults, available) {
        Symptoms.check(state.symptoms, state.analysis, state.guidedResults, available)
    }
    var text by remember(state.symptomsText) { mutableStateOf(state.symptomsText) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // una vibración corta cuando Faro termina de entender lo que escribiste
    androidx.compose.runtime.LaunchedEffect(state.triage) {
        if (state.triage != null) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    }
    val analyze = {
        if (!state.triageLoading && text.trim().length >= 3) {
            keyboard?.hide(); focus.clearFocus()
            MonitorManager.analyzeSymptoms(text)
        }
    }
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // plegada hasta que el dueño la necesite: una línea en vez de un formulario
    if (!open && state.triage == null && state.symptomsText.isBlank() && !state.triageLoading) {
        SectionCard {
            Row(
                Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("¿Notas algo raro?", style = MaterialTheme.typography.titleMedium)
                    Text("Cuéntanos con tus palabras y Faro lo vigilará de cerca.", style = MaterialTheme.typography.bodyMedium, color = TextMuted)
                }
                Icon(Icons.Rounded.ChevronRight, contentDescription = "Abrir", tint = TextMuted)
            }
        }
        return
    }
    androidx.compose.runtime.LaunchedEffect(open) { if (open && text.isBlank()) runCatching { fieldFocus.requestFocus() } }
    SectionCard(title = "¿Qué le notas al auto?") {
        Text(
            "Cuéntalo como se lo dirías a un mecánico. Faro vigilará esos sistemas y te dirá si los datos lo confirman.",
            style = MaterialTheme.typography.bodyMedium, color = TextMuted,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = text, onValueChange = { text = it.take(600) },
            placeholder = { Text("Ej.: cuando acelero y doblo suena un chillido muy feo") },
            minLines = 2, maxLines = 5,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { analyze() }),
            modifier = Modifier.keepVisible().focusRequester(fieldFocus).fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { analyze() },
                enabled = !state.triageLoading && text.trim().length >= 3,
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
            ) {
                if (state.triageLoading) {
                    androidx.compose.material3.CircularProgressIndicator(
                        strokeWidth = 2.dp, color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.triageLoading) "Entendiendo…" else if (state.triage == null) "Analizar" else "Analizar de nuevo")
            }
            if (state.triage != null) TextButton(onClick = { text = ""; MonitorManager.clearSymptoms() }) { Text("Borrar") }
        }
        if (state.triageLoading) {
            Spacer(Modifier.height(14.dp))
            cl.faro.ui.components.SkeletonText(3)
        }
        state.triage?.takeIf { !state.triageLoading }?.let { tr ->
            Spacer(Modifier.height(12.dp))
            if (tr.urgent) {
                Text("Lo que describes puede ser peligroso: evita manejar y llévalo a un taller cuanto antes.", color = Crit, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
            }
            if (tr.summary.isNotBlank()) Text(tr.summary, style = MaterialTheme.typography.bodyLarge)
            if (state.symptoms.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Faro pondrá énfasis en:", style = MaterialTheme.typography.labelLarge, color = TextMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.symptoms.mapNotNull { Symptoms.byId(it) }.forEach { s ->
                        InputChip(
                            selected = true, onClick = { MonitorManager.toggleSymptom(s.id) },
                            label = { Text(s.label) },
                            trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = "Quitar", modifier = Modifier.size(16.dp)) },
                        )
                    }
                }
            }
            tr.questions.takeIf { it.isNotEmpty() }?.let { qs ->
                Spacer(Modifier.height(8.dp))
                Text("Para afinar, fíjate en esto y agrégalo arriba:", style = MaterialTheme.typography.labelLarge, color = TextMuted)
                qs.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            }
            if (tr.outside.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(tr.outside, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            }
            if (!tr.fromAi && state.symptoms.isNotEmpty()) Text("Entendido sin internet, por palabras clave.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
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

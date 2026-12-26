package cl.faro.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.ui.components.SegmentedTabs
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted

/**
 * "Técnico": todo lo especializado en un solo lugar (códigos, sensores, pruebas, módulos, datos de fábrica).
 * Así "Hoy" queda en palabras simples y quien quiere el detalle lo encuentra completo aquí.
 */
@Composable
fun TechScreen(state: UiState, onConnect: () -> Unit) {
    val sections = listOf("Diagnóstico", "Sensores", "Pruebas", "Módulos") +
        listOfNotNull(state.brand?.brand?.ifBlank { "Marca" }) + "Cobertura"
    var section by rememberSaveable { mutableIntStateOf(0) }
    if (section >= sections.size) section = 0
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
            Text("Técnico", style = MaterialTheme.typography.headlineLarge)
            val line = listOfNotNull(
                state.protocol.takeIf { it.isNotBlank() },
                state.adapterName.takeIf { it.isNotBlank() },
                if (state.adapterFast) "lectura rápida" else null,
                state.readsPerSecond.takeIf { it > 0 }?.let { "$it lecturas/s" },
            ).joinToString(" · ")
            Text(
                line.ifBlank { "Para mecánicos y curiosos: lo que el auto entrega, tal cual." },
                style = MaterialTheme.typography.bodySmall, color = if (state.adapterFast) Ok else TextMuted,
            )
        }
        Spacer(Modifier.height(12.dp))
        SegmentedTabs(sections, section, { section = it })
        Spacer(Modifier.height(4.dp))
        val label = sections[section]
        Box(Modifier.weight(1f)) {
            AnimatedContent(label, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(80)) }, label = "tech") { l ->
                val needsLive = l in setOf("Sensores", "Pruebas", "Módulos", "Cobertura")
                when {
                    l == "Diagnóstico" -> DiagnosisScreen(state)
                    needsLive && state.phase != Phase.MONITORING && state.live.isEmpty() -> NotConnected(state, onConnect)
                    l == "Sensores" -> SensorsGrid(state)
                    l == "Pruebas" -> TestsPanel(state)
                    l == "Módulos" -> ModulesPanel(state)
                    l == "Cobertura" -> CoveragePanel(state)
                    else -> BrandPanel(state)
                }
            }
        }
    }
}

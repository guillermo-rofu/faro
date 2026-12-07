package cl.faro.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.DataConfidence
import cl.faro.diagnosis.Severity
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.ui.components.CarIllustration
import cl.faro.ui.components.FaroMark
import cl.faro.ui.components.HealthGauge
import cl.faro.ui.components.Pill
import cl.faro.ui.components.ProgressBar
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.SeverityPill
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.scoreColor
import kotlin.math.roundToInt

@Composable
fun HomeScreen(state: UiState, onConnect: () -> Unit, onStop: () -> Unit, onOpenDiagnosis: () -> Unit) {
    val a = state.analysis
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Header(state, onConnect, onStop) }
        if (state.askWhichCar) item { WhichCarBanner(state) }
        item {
            CarIllustration(
                cl.faro.vehicle.BodyStyle.fromCode(state.profile.bodyStyle),
                Modifier.fillMaxWidth().height(110.dp),
                alert = a?.findings?.any { it.finding.severity >= Severity.WATCH } == true,
            )
        }
        item { GaugeCard(state) }
        item { NextRepairCard(a) }
        if (a != null) {
            item { SystemsCard(a) }
            val relevant = a.findings.filter { it.finding.severity >= Severity.WATCH }.take(3)
            if (relevant.isNotEmpty()) item {
                SectionCard(title = "Hallazgos principales") {
                    relevant.forEach { pf ->
                        Row(
                            Modifier.fillMaxWidth().clickable(onClick = onOpenDiagnosis).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SeverityPill(pf.finding.severity)
                            Spacer(Modifier.width(10.dp))
                            Text(pf.finding.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = TextMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(state: UiState, onConnect: () -> Unit, onStop: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FaroMark(Modifier.width(46.dp).height(28.dp))
            Spacer(Modifier.width(10.dp))
            Text("faro", style = MaterialTheme.typography.headlineMedium, letterSpacing = (-1).sp)
        }
        Text(
            if (state.profile.vin.isNotBlank() || state.profile.userConfirmed) state.profile.displayName else "Configura tu vehículo en la pestaña Vehículo",
            style = MaterialTheme.typography.bodyMedium, color = TextMuted,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (text, color) = when (state.phase) {
                Phase.IDLE -> "Desconectado" to InfoColor
                Phase.CONNECTING -> "Conectando" to Accent2
                Phase.MONITORING -> (if (state.simulated) "Demo en vivo" else "En vivo") to Ok
                Phase.ERROR -> "Error" to Crit
            }
            Pill(text, color)
            Spacer(Modifier.weight(1f))
            if (state.phase == Phase.MONITORING || state.phase == Phase.CONNECTING) {
                OutlinedButton(onClick = onStop) { Text("Detener") }
            } else {
                Button(onClick = onConnect, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("Conectar") }
            }
        }
        if (state.phase == Phase.CONNECTING || state.phase == Phase.ERROR) {
            Spacer(Modifier.height(6.dp))
            Text(state.message, style = MaterialTheme.typography.bodySmall, color = if (state.phase == Phase.ERROR) Crit else TextMuted)
        }
    }
}

@Composable
private fun GaugeCard(state: UiState) {
    val a = state.analysis
    SectionCard {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            HealthGauge(
                score = a?.health?.score,
                label = a?.health?.label ?: if (state.phase == Phase.MONITORING) "Analizando…" else "Sin datos",
                caption = a?.let { "${it.sampleCount} lecturas" } ?: "Conecta el escáner o prueba el demo",
            )
        }
        if (a != null) {
            Spacer(Modifier.height(4.dp))
            val conf = a.health.confidence
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Confianza del análisis: ", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Text(
                    conf.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
                    color = when (conf) { DataConfidence.HIGH -> Ok; DataConfidence.MEDIUM -> Warn; DataConfidence.LOW -> Crit },
                )
            }
            if (conf != DataConfidence.HIGH) {
                Text(conf.hint, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
    }
}

@Composable
private fun NextRepairCard(a: AnalysisResult?) {
    SectionCard(title = "Próxima reparación probable") {
        when {
            a == null -> Text("Aparecerá aquí cuando haya suficientes lecturas.", color = TextMuted)
            a.nextRepair == null -> {
                Text("Sin reparaciones previstas", style = MaterialTheme.typography.titleMedium, color = Ok)
                Text("Todos los sistemas están dentro de rango para tu vehículo.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            else -> {
                val next = a.nextRepair
                val top = next.causes.firstOrNull()
                Text(next.finding.title, style = MaterialTheme.typography.titleMedium)
                if (top != null) {
                    Text(
                        "Más probable: ${top.repair.name} (${(top.probability * 100).roundToInt()}%)",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
                Spacer(Modifier.height(10.dp))
                next.cost?.let { cost ->
                    Text(CostEstimator.formatRange(cost), style = MaterialTheme.typography.headlineSmall, color = Accent, fontWeight = FontWeight.Bold)
                    Text(
                        "Costo esperado ≈ ${CostEstimator.formatClp(cost.expected)} · ${top?.source?.label?.lowercase() ?: "referencial"}",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
                a.totalExpected?.let { total ->
                    if (a.findings.count { it.finding.severity >= Severity.WARNING } > 1) {
                        Spacer(Modifier.height(8.dp))
                        Text("Todos los hallazgos importantes: ${CostEstimator.formatRange(total)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemsCard(a: AnalysisResult) {
    SectionCard(title = "Salud por sistema") {
        a.health.bySystem.forEach { (sys, score) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(sys.label, Modifier.width(140.dp), style = MaterialTheme.typography.bodyMedium)
                ProgressBar(score / 100f, scoreColor(score), Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                Text("$score", style = MaterialTheme.typography.labelLarge, color = scoreColor(score))
            }
        }
    }
}

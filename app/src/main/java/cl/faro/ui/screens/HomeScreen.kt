package cl.faro.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.AnalysisResult
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.DataConfidence
import cl.faro.diagnosis.FindingKind
import cl.faro.diagnosis.PricedFinding
import cl.faro.diagnosis.SystemHealth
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
    val story = rememberStory(state)
    var showTech by rememberSaveable { mutableStateOf(false) }
    val scanning = state.phase == Phase.CONNECTING || (state.phase == Phase.MONITORING && a == null)
    LazyColumn(
        state = cl.faro.ui.components.rememberTabListState(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // un solo botón Conectar a la vista: si está la tarjeta de bienvenida, el encabezado no repite el suyo
        item { Header(state, onConnect, onStop, showConnect = story != null || scanning || state.phase == Phase.ERROR) }
        if (state.askWhichCar) item { WhichCarBanner(state) }
        if (state.phase == Phase.ERROR) item { ConnectionErrorCard(state, onRetry = onConnect) }
        if (scanning && state.scanSteps.isNotEmpty()) item { ScanCompanionCard(state) }
        // mientras lee, se anticipa la forma del resultado en vez de dejar un hueco
        if (scanning && story == null) item { cl.faro.ui.components.SkeletonResultCard() }
        if (story == null && !scanning) item { WelcomeCard(state, onConnect) }
        if (story != null) {
            item { TrafficLightCard(state, story) }
            item { StoryCard(state, story, onQuote = onOpenDiagnosis) }
        }
        item { SymptomsCard(state) }
        if (state.history.isNotEmpty()) item { HistoryStoryCard(state) }
        if (a != null) {
            item { TechnicalToggle(showTech) { showTech = !showTech } }
            item {
                AnimatedSection(showTech) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        GaugeCard(state)
                        PlainCard(a)
                        NextRepairCard(a)
                        SystemsCard(a)
                        val future = a.findings.filter { it.finding.kind == FindingKind.TREND || it.finding.id.startsWith("selftest_near") }
                        if (future.isNotEmpty()) FutureCard(future)
                        val relevant = a.findings.filter { it.finding.severity >= Severity.WATCH }.take(3)
                        if (relevant.isNotEmpty()) {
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
                        OutlinedButton(onClick = onOpenDiagnosis, modifier = Modifier.fillMaxWidth()) { Text("Ir al diagnóstico completo") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(state: UiState, onConnect: () -> Unit, onStop: () -> Unit, showConnect: Boolean) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FaroMark(Modifier.width(40.dp).height(25.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (state.profile.vin.isNotBlank() || state.profile.userConfirmed) state.profile.displayName else "faro",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val (text, color) = when (state.phase) {
                    Phase.IDLE -> "Desconectado" to TextMuted
                    Phase.CONNECTING -> "Conectando…" to Accent2
                    Phase.MONITORING -> (if (state.simulated) "Demo en vivo" else "En vivo") to Ok
                    Phase.ERROR -> "Sin conexión" to Crit
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
                    Spacer(Modifier.width(6.dp))
                    Text(text, style = MaterialTheme.typography.labelMedium, color = color)
                }
            }
            when {
                state.phase == Phase.MONITORING || state.phase == Phase.CONNECTING -> TextButton(onClick = onStop) { Text("Detener") }
                showConnect -> Button(onClick = onConnect, colors = ButtonDefaults.buttonColors(containerColor = Accent)) { Text("Conectar") }
            }
        }
        if (state.phase == Phase.CONNECTING && state.message.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(state.message, style = MaterialTheme.typography.bodySmall, color = TextMuted)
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
            if (a.health.explanation.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    a.health.explanation, style = MaterialTheme.typography.bodyMedium,
                    color = if (a.health.driveWarning) Crit else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (a.health.driveWarning) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            a.health.coverage?.let {
                Text("Se revisaron ${it.text()}.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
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
        val systems = a.health.systems.ifEmpty {
            a.health.bySystem.map { (sys, score) -> SystemHealth(sys, score, 1.0, "") }
        }
        systems.forEach { sh ->
            val score = sh.score
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(sh.system.label, Modifier.width(150.dp), style = MaterialTheme.typography.bodyMedium)
                    if (score != null) {
                        ProgressBar(score / 100f, scoreColor(score), Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        Text("$score", style = MaterialTheme.typography.labelLarge, color = scoreColor(score))
                    } else {
                        Text("Sin datos", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = TextMuted)
                    }
                }
                if (sh.reason.isNotBlank()) {
                    Text(sh.reason, style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Tendencias entre sesiones y pruebas internas al límite: lo que conviene revisar antes de que falle. */
@Composable
private fun FutureCard(items: List<PricedFinding>) {
    SectionCard(title = "Avisos a futuro") {
        items.forEach { pf ->
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(pf.finding.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                pf.finding.evidence.take(2).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = TextMuted) }
                Text(pf.finding.recommendation, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

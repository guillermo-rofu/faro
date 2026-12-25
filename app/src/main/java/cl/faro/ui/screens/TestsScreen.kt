package cl.faro.ui.screens

import cl.faro.ui.components.rememberTabListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.GuidedTests
import cl.faro.diagnosis.RepairCatalog
import cl.faro.diagnosis.TestLevel
import cl.faro.monitor.GuidedRun
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.obd.TestResult
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import java.util.Calendar

private fun levelColor(l: TestLevel) = when (l) {
    TestLevel.OK -> Ok
    TestLevel.WARN -> Warn
    TestLevel.FAIL -> Crit
    TestLevel.INCONCLUSIVE -> InfoColor
}

private fun levelLabel(l: TestLevel) = when (l) {
    TestLevel.OK -> "Bien"
    TestLevel.WARN -> "Revisar"
    TestLevel.FAIL -> "Falla"
    TestLevel.INCONCLUSIVE -> "Repetir"
}

/** Pestaña "Pruebas": autodiagnóstico del auto (modo 06) y pruebas guiadas. */
@Composable
fun TestsPanel(state: UiState) {
    val connected = state.phase == Phase.MONITORING
    val available = remember(state.profile, state.supported) { GuidedTests.available(state.profile, state.supported) }
    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        state.guided?.let { run -> item { GuidedCard(run, state) } }
        item { SymptomsCard(state) }

        item { SelfTestsCard(state, connected) }

        item {
            Text("Pruebas guiadas", style = MaterialTheme.typography.titleMedium)
            Text(
                "Tú haces una acción simple y Faro mide cómo responde el auto. Solo leen sensores: no le dan órdenes al auto.",
                style = MaterialTheme.typography.bodySmall, color = TextMuted,
            )
        }
        val recommended = cl.faro.diagnosis.Symptoms.recommendedTests(state.symptoms, available).map { it.id }
        val ordered = available.sortedBy { t -> recommended.indexOf(t.id).let { if (it < 0) Int.MAX_VALUE else it } }
        items(ordered, key = { it.id }) { t ->
            SectionCard(title = t.title) {
                if (t.id in recommended) Pill("Recomendada por tus síntomas", Accent)
                state.guidedResults[t.id]?.let { v -> Text("Último resultado: ${v.headline}", style = MaterialTheme.typography.bodySmall, color = levelColor(v.level)) }
                Text(t.summary, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(
                        when (t.engine) {
                            cl.faro.diagnosis.EngineNeed.OFF -> "Motor apagado"
                            cl.faro.diagnosis.EngineNeed.RUNNING -> "Motor encendido"
                            cl.faro.diagnosis.EngineNeed.START_DURING -> "Arrancar durante la prueba"
                        },
                        InfoColor,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("${t.durationS} s", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { MonitorManager.startGuided(t) },
                        enabled = connected && state.guided?.running != true,
                    ) { Text("Iniciar") }
                }
            }
        }
        item { EvapCard(state, connected) }
        item {
            SectionCard(title = "¿Y las demás pruebas de actuadores?") {
                Text(
                    "La prueba EVAP es la única prueba de actuador estandarizada en OBD2. Activar otras piezas desde el teléfono " +
                        "(ventilador, inyectores, bomba de ABS, válvula EGR, regeneración del filtro de partículas) usa comandos propios de cada marca, " +
                        "casi siempre protegidos con clave del fabricante, y un error puede dañar piezas. Faro no las activa; " +
                        "para eso están el equipo de marca del taller o la app oficial de tu scanner con los add-ons del fabricante.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
    }
}

@Composable
private fun EvapCard(state: UiState, connected: Boolean) {
    SectionCard(title = "Prueba de fugas EVAP (actuador)") {
        Text(
            "Le pide al computador del motor que cierre el sistema de vapores de combustible y busque fugas (tapa del estanque, mangueras, " +
                "válvula de purga). Es la única prueba de actuador del estándar OBD2 y pocos autos la permiten.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        Spacer(Modifier.height(8.dp))
        when (state.evapSupported) {
            null -> OutlinedButton(onClick = { MonitorManager.checkEvap() }, enabled = connected) { Text("Ver si mi auto la permite") }
            true -> Button(onClick = { MonitorManager.runEvap() }, enabled = connected) { Text("Iniciar prueba EVAP") }
            false -> {}
        }
        if (state.evapMessage.isNotBlank()) {
            Text(state.evapMessage, style = MaterialTheme.typography.bodySmall, color = if (state.evapSupported == true) Ok else TextMuted,
                modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun GuidedCard(run: GuidedRun, state: UiState) {
    val t = run.test
    SectionCard(title = t.title) {
        val v = run.verdict
        if (v == null) {
            Text(t.stepAt(run.elapsedS), style = MaterialTheme.typography.titleMedium, color = Accent)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { (run.elapsedS.toFloat() / t.durationS).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), color = Accent,
            )
            Text("${(t.durationS - run.elapsedS).coerceAtLeast(0)} s restantes", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            TextButton(onClick = { MonitorManager.cancelGuided() }) { Text("Cancelar") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(levelLabel(v.level), levelColor(v.level))
                Spacer(Modifier.width(8.dp))
                Text(v.headline, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            v.details.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextMuted) }
            if (v.repairKeys.isNotEmpty()) {
                val year = remember { Calendar.getInstance().get(Calendar.YEAR) }
                Spacer(Modifier.height(8.dp))
                Text("Si se confirma, la reparación probable:", style = MaterialTheme.typography.labelLarge)
                v.repairKeys.forEach { key ->
                    val item = RepairCatalog.items[key] ?: return@forEach
                    val (cost, _) = CostEstimator.priceFor(key, state.profile, year, state.prices)
                    Text("${item.name}: ${CostEstimator.formatRange(cost)}", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row {
                TextButton(onClick = { MonitorManager.startGuided(t) }, enabled = state.phase == Phase.MONITORING) { Text("Repetir") }
                TextButton(onClick = { MonitorManager.cancelGuided() }) { Text("Cerrar") }
            }
        }
    }
}

@Composable
private fun SelfTestsCard(state: UiState, connected: Boolean) {
    SectionCard(title = "Autodiagnóstico del auto") {
        Text(
            "Resultados de las pruebas que el computador del motor se hace solo mientras manejas: catalizador, sondas O2, EGR, " +
                "fugas de combustible y fallas de encendido por cilindro, con los límites del fabricante.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        Spacer(Modifier.height(8.dp))
        Button(onClick = { MonitorManager.runSelfTests() }, enabled = connected && !state.selfTestsLoading && state.guided?.running != true) {
            Text(if (state.selfTests == null) "Leer resultados" else "Leer de nuevo")
        }
        if (state.selfTestsLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Accent)
        if (state.selfTestsMessage.isNotBlank()) {
            Text(state.selfTestsMessage, style = MaterialTheme.typography.bodySmall, color = Warn, modifier = Modifier.padding(top = 6.dp))
        }
        val results = state.selfTests.orEmpty().filter { !it.notRun }
        if (results.isNotEmpty()) {
            val failed = results.filter { !it.passed }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(if (failed.isEmpty()) "Todo aprobado" else "${failed.size} reprobada(s)", if (failed.isEmpty()) Ok else Crit)
                Spacer(Modifier.width(8.dp))
                Text("${results.size} pruebas", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            // primero lo reprobado; luego por componente
            results.sortedWith(compareBy<TestResult> { it.passed }.thenBy { it.mid }.thenBy { it.tid })
                .groupBy { it.component }
                .forEach { (component, list) -> ComponentRow(component, list) }
        }
    }
}

@Composable
private fun ComponentRow(component: String, list: List<TestResult>) {
    val ok = list.all { it.passed }
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(component, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Pill(if (ok) "Aprobada" else "Reprobada", if (ok) Ok else Crit)
        }
        list.forEach { r ->
            Text(
                "${r.testName}: ${r.formatted(r.value)} ${r.unit} (límites ${r.formatted(r.min)}–${r.formatted(r.max)})".replace("  ", " "),
                style = MaterialTheme.typography.bodySmall, color = if (r.passed) TextMuted else Crit,
            )
        }
    }
}

/** Pestaña "Cobertura": qué entrega el auto, qué interpreta Faro y el software del motor. */
@Composable
fun CoveragePanel(state: UiState) {
    val c = state.coverage
    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SectionCard(title = "Lo que tu auto entrega") {
                if (state.supportedPids.isEmpty()) {
                    Text("Conecta el auto para ver qué datos entrega.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                } else {
                    Text("Faro lee ${c.totalRead} de ${c.totalSupported} datos estándar que declara tu auto.", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Además lee códigos guardados, pendientes y permanentes, el VIN, el estado de los autodiagnósticos y el voltaje de la batería.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
            }
        }
        if (c.pending.isNotEmpty()) item {
            SectionCard(title = "Datos que Faro aún no interpreta (${c.pending.size})") {
                Text(
                    "Tu auto los entrega, pero Faro todavía no los usa en el diagnóstico. Con estos datos decidimos qué agregar.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
                c.pending.forEach { (pid, name) -> Text("• $name (01 %02X)".format(pid), style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (c.decoded.isNotEmpty()) item {
            SectionCard(title = "Sensores que Faro lee (${c.decoded.size})") {
                Text(c.decoded.joinToString(" · ") { it.label }, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
        state.ecuInfo?.let { ecu ->
            item {
                SectionCard(title = "Software del motor") {
                    ecu.ecuNames.firstOrNull()?.let { Text("Módulo: $it", style = MaterialTheme.typography.bodySmall) }
                    if (ecu.calibrationIds.isNotEmpty()) Text("Calibración: ${ecu.calibrationIds.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                    if (ecu.cvns.isNotEmpty()) Text("Huella (CVN): ${ecu.cvns.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Sirve para saber si el motor fue reprogramado (\"chipeado\"): cuando juntemos datos de varios autos iguales, " +
                            "Faro podrá avisar si este software no calza con el de fábrica.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
            }
        }
        if (state.permanentDtcs.isNotEmpty()) item {
            SectionCard(title = "Códigos permanentes") {
                Text(state.permanentDtcs.joinToString(", "), fontWeight = FontWeight.SemiBold, color = Warn)
                Text(
                    "El auto los guarda hasta comprobar que la falla se reparó; un scanner no los puede borrar.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
    }
}

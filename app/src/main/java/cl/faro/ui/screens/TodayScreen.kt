package cl.faro.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cl.faro.brand.BrandLevel
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.Light
import cl.faro.diagnosis.PlainLanguage
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.ui.components.FaroButton
import cl.faro.ui.components.FaroButtonStyle
import cl.faro.ui.components.Figure
import cl.faro.ui.components.Hairline
import cl.faro.ui.components.IconBadge
import cl.faro.ui.components.LighthouseDial
import cl.faro.ui.components.ListRow
import cl.faro.ui.components.SectionHeader
import cl.faro.ui.components.Sparkline
import cl.faro.ui.components.rememberEntrance
import cl.faro.ui.components.rememberTabListState
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.scoreColor
import java.text.SimpleDateFormat
import java.util.Locale

/** Quita los códigos técnicos (P0427, "(C0035)"…) de un texto pensado para el dueño. */
private val CODE = Regex("""\s*\(?\b[PCBU][0-9A-F]{4}(-[0-9A-F]{2})?\b\)?""")
internal fun plain(text: String): String = CODE.replace(text, "").replace("  ", " ").trim()

private fun urgencyColor(u: PlainLanguage.Urgency): Color = when (u) {
    PlainLanguage.Urgency.STOP -> Crit
    PlainLanguage.Urgency.SOON -> Warn
    PlainLanguage.Urgency.NEXT_SERVICE -> Accent
    PlainLanguage.Urgency.WATCH -> InfoColor
}

/**
 * "Hoy": cómo está el auto, qué hacer y qué viene, en palabras simples. Aquí no aparece ningún código:
 * todo lo técnico vive en la pestaña Técnico.
 */
@Composable
fun TodayScreen(
    state: UiState,
    onConnect: () -> Unit,
    onStop: () -> Unit,
    onOpenTech: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val story = rememberStory(state)
    val a = state.analysis
    val report = remember(a) { a?.let { PlainLanguage.report(it) } }
    val last = state.history.lastOrNull()
    val scanning = state.phase == Phase.CONNECTING || (state.phase == Phase.MONITORING && a == null)
    val live = state.phase == Phase.MONITORING

    // lo que muestra el dial: la lectura en curso, o la última guardada si no hay conexión
    val score = a?.health?.score ?: if (!live && !scanning) last?.score else null
    val dialColor = story?.let { lightColor(it.light) } ?: scoreColor(score)
    val caption = when {
        state.phase == Phase.CONNECTING -> "Conectando"
        scanning -> "Leyendo tu auto"
        story != null -> story.light.label
        last != null -> "Tu última nota"
        else -> "Sin revisar"
    }

    LazyColumn(
        state = rememberTabListState(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        if (state.askWhichCar) item { WhichCarBanner(state); Spacer(Modifier.height(16.dp)) }

        // -------- el dial y la frase principal
        item {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                LighthouseDial(score = score, color = dialColor, scanning = scanning, caption = caption)
                Spacer(Modifier.height(14.dp))
                Text(
                    text = when {
                        story != null -> story.headline
                        scanning -> "Estamos revisando tu auto"
                        last != null -> last.topIssue?.let { "Lo último: ${plain(it).replaceFirstChar { c -> c.lowercase() }}" }
                            ?: last.label.ifBlank { "Sin novedades en la última revisión" }
                        else -> "¿Cómo está tu auto?"
                    },
                    style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                    modifier = Modifier.animateContentSize(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        story != null -> report?.detail ?: ""
                        scanning -> "Deja el contacto en ON. En un par de minutos te contamos qué encontramos."
                        last != null -> "Revisado ${ago(last.timestamp)}. Conecta el escáner para una revisión de hoy."
                        else -> "Enchufa el escáner bajo el volante, pon el contacto en ON y toca Revisar."
                    },
                    style = MaterialTheme.typography.bodyLarge, color = TextMuted, textAlign = TextAlign.Center,
                )
            }
        }

        // -------- acción principal
        item {
            Spacer(Modifier.height(20.dp))
            when (state.phase) {
                Phase.IDLE -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FaroButton("Revisar mi auto", onConnect, Modifier.fillMaxWidth(), icon = Icons.Rounded.Bluetooth)
                    if (last == null) FaroButton("Ver una demostración", onConnect, Modifier.fillMaxWidth(), style = FaroButtonStyle.QUIET)
                }
                Phase.ERROR -> ConnectionErrorCard(state, onRetry = onConnect)
                Phase.CONNECTING -> ScanCompanionCard(state)
                Phase.MONITORING -> Column {
                    if (a == null && state.scanSteps.isNotEmpty()) { ScanCompanionCard(state); Spacer(Modifier.height(12.dp)) }
                    LiveStrip(state, onStop)
                }
            }
        }

        // -------- qué hacer ahora
        if (story != null && story.light != Light.GREEN && story.advice.isNotBlank()) item {
            Spacer(Modifier.height(28.dp))
            val cost = a?.nextRepair?.cost?.let { CostEstimator.formatRange(it) }
            // si el costo va destacado abajo, se quita la frase del consejo que lo repite
            val advice = plain(story.advice).let { t -> if (cost == null) t else t.split(Regex("(?<=\\.)\\s+")).filterNot { "$" in it }.joinToString(" ").ifBlank { t } }
            AdviceBlock(advice, lightColor(story.light), cost)
        }

        // -------- lo que viene
        val items = report?.let { (it.items + it.future).distinctBy { i -> i.title } }.orEmpty()
        val brandItems = state.brand?.findings.orEmpty().filter { it.level != BrandLevel.INFO || items.isEmpty() }
        if (items.isNotEmpty() || brandItems.isNotEmpty()) {
            item {
                Spacer(Modifier.height(28.dp))
                SectionHeader(
                    "Lo que encontramos",
                    subtitle = if (items.size + brandItems.size == 1) "Una cosa, explicada en simple" else "${items.size + brandItems.size} cosas, de la más urgente a la menos",
                )
            }
            items.forEachIndexed { i, it ->
                item(key = "f-${it.id}") {
                    if (i > 0) Hairline()
                    FindingRow(plain(it.title), it.urgency.label, plain(it.why), it.cost, urgencyColor(it.urgency), i)
                }
            }
            brandItems.forEachIndexed { i, f ->
                item(key = "b-${f.id}") {
                    if (i > 0 || items.isNotEmpty()) Hairline()
                    FindingRow(
                        f.title, if (f.level == BrandLevel.CRIT) "Importante" else if (f.level == BrandLevel.WARN) "Revísalo pronto" else "Para saber",
                        f.detail, null, when (f.level) { BrandLevel.CRIT -> Crit; BrandLevel.WARN -> Warn; BrandLevel.INFO -> InfoColor }, items.size + i,
                    )
                }
            }
        } else if (story != null && story.light == Light.GREEN) item {
            Spacer(Modifier.height(24.dp))
            Text(
                "No encontramos nada que reparar. Sigue con tus mantenciones normales; te avisaremos si algo empieza a cambiar.",
                style = MaterialTheme.typography.bodyLarge, color = Ok,
            )
        }

        // -------- cotizar
        if (a != null && a.findings.isNotEmpty()) item {
            Spacer(Modifier.height(28.dp))
            QuotesCard(state)
        }

        // -------- síntomas
        item {
            Spacer(Modifier.height(28.dp))
            SymptomsCard(state)
        }

        // -------- historial en miniatura
        if (state.history.size >= 2) item {
            Spacer(Modifier.height(28.dp))
            HistoryTeaser(state, onOpenHistory)
        }

        // -------- puerta a lo técnico
        item {
            Spacer(Modifier.height(20.dp))
            ListRow(
                "Ver el detalle técnico",
                subtitle = "Códigos, sensores en vivo, módulos y datos de fábrica",
                leading = { IconBadge(Icons.Rounded.Insights, Accent) },
                onClick = onOpenTech,
            )
        }
    }
}

/** Mientras está conectado: una franja discreta con lo que está pasando y cómo detener. */
@Composable
private fun LiveStrip(state: UiState, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Surface1).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Ok))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(if (state.simulated) "Demostración en vivo" else "Conectado en vivo", style = MaterialTheme.typography.titleSmall)
            Text(
                listOfNotNull(
                    "${state.supported.size} datos",
                    state.readsPerSecond.takeIf { it > 0 }?.let { "$it lecturas/s" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = TextMuted,
            )
        }
        FaroButton("Detener", onStop, style = FaroButtonStyle.QUIET, icon = Icons.Rounded.StopCircle)
    }
}

/** Lo que hay que hacer ahora, destacado con el color del estado y el costo estimado. */
@Composable
private fun AdviceBlock(advice: String, color: Color, cost: String?) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Surface1)
            .border(1.dp, Outline.copy(alpha = 0.6f), RoundedCornerShape(22.dp))
            .drawBehind { drawRect(color, size = androidx.compose.ui.geometry.Size(6.dp.toPx(), size.height)) },
    ) {
        Column(Modifier.weight(1f).padding(start = 24.dp, end = 20.dp, top = 20.dp, bottom = 20.dp)) {
            Text("Qué hacer ahora", style = MaterialTheme.typography.labelLarge, color = color)
            Spacer(Modifier.height(6.dp))
            Text(advice, style = MaterialTheme.typography.titleLarge)
            if (cost != null) {
                Spacer(Modifier.height(14.dp))
                Figure(cost, "costo estimado en Chile, repuesto y mano de obra")
            }
        }
    }
}

/** Un hallazgo en palabras simples; al tocarlo se despliega el porqué. */
@Composable
private fun FindingRow(title: String, urgency: String, why: String, cost: String?, color: Color, index: Int) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    val enter = rememberEntrance(title)
    Column(Modifier.graphicsLayer { alpha = enter; translationY = (1f - enter) * 24f * (1 + index.coerceAtMost(4)) }) {
        ListRow(
            title = title,
            subtitle = urgency,
            leading = { Box(Modifier.size(12.dp).clip(CircleShape).background(color)) },
            trailing = { if (cost != null) Text(cost, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End, modifier = Modifier.width(112.dp)) },
            onClick = { open = !open },
            chevron = false,
        )
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Text(why, style = MaterialTheme.typography.bodyMedium, color = TextMuted, modifier = Modifier.padding(start = 30.dp, end = 8.dp, bottom = 12.dp))
        }
    }
}

/** Las últimas notas del auto y un acceso al historial completo. */
@Composable
private fun HistoryTeaser(state: UiState, onOpen: () -> Unit) {
    val recent = state.history.takeLast(12)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Surface1).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Cómo ha ido", style = MaterialTheme.typography.titleMedium)
                Text("${state.history.size} revisiones guardadas", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            FaroButton("Historial", onOpen, style = FaroButtonStyle.QUIET, icon = Icons.Rounded.History)
        }
        Spacer(Modifier.height(10.dp))
        Sparkline(recent.map { it.score.toDouble() }, scoreColor(recent.last().score), Modifier.fillMaxWidth().height(56.dp), strokeWidth = 3.dp)
    }
}

internal fun ago(ts: Long): String {
    val d = (System.currentTimeMillis() - ts) / 60_000
    return when {
        d < 2 -> "recién"
        d < 60 -> "hace $d min"
        d < 60 * 24 -> "hace ${d / 60} h"
        d < 60 * 24 * 2 -> "ayer"
        d < 60 * 24 * 30 -> "hace ${d / (60 * 24)} días"
        else -> SimpleDateFormat("d MMM yyyy", Locale("es", "CL")).format(java.util.Date(ts))
    }
}

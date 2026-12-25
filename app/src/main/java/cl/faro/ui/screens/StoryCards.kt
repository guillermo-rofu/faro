package cl.faro.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.PaddingValues
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.Light
import cl.faro.diagnosis.Story
import cl.faro.diagnosis.StorySource
import cl.faro.diagnosis.StoryTeller
import cl.faro.monitor.Phase
import cl.faro.monitor.StepStatus
import cl.faro.monitor.UiState
import cl.faro.obd.Sensor
import cl.faro.ui.components.CarIllustration
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import kotlinx.coroutines.delay

fun lightColor(l: Light): Color = when (l) { Light.GREEN -> Ok; Light.YELLOW -> Warn; Light.RED -> Crit }

/** Nombre corto del auto para el relato ("Mitsubishi Montero"). */
fun shortCarName(state: UiState): String {
    val p = state.profile
    val make = p.make.takeIf { it.isNotBlank() && it != "Vehículo" } ?: return "auto"
    return listOf(make, p.model).filter { it.isNotBlank() }.joinToString(" ")
}

/** El relato del diagnóstico: el de la IA si ya respondió, si no el que arma el teléfono. */
@Composable
fun rememberStory(state: UiState): Story? {
    val a = state.analysis ?: return null
    val car = shortCarName(state)
    return remember(a, state.modules, state.expert, car, state.brand?.findings) {
        StoryTeller.withExpert(
            StoryTeller.tell(a, car, state.modules, carVin = state.vin ?: state.profile.vin, brandFindings = state.brand?.findings.orEmpty()),
            state.expert?.story,
        )
    }
}

/** Semáforo + dibujo del auto con las partes afectadas iluminadas. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrafficLightCard(state: UiState, story: Story) {
    val color by animateColorAsState(lightColor(story.light), tween(600), label = "semaforo")
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // semáforo de tres luces: solo la que corresponde va encendida
            Column(
                Modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(Light.RED, Light.YELLOW, Light.GREEN).forEach { l ->
                    val on = l == story.light
                    Box(
                        Modifier.size(if (on) 30.dp else 22.dp).clip(CircleShape)
                            .background(if (on) lightColor(l) else lightColor(l).copy(alpha = 0.18f)),
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(story.light.label, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = color, lineHeight = 32.sp)
                Spacer(Modifier.height(4.dp))
                Text(story.light.advice, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Spacer(Modifier.height(12.dp))
        CarIllustration(
            cl.faro.vehicle.BodyStyle.fromCode(state.profile.bodyStyle),
            Modifier.fillMaxWidth().height(120.dp),
            zones = story.zones, zoneColor = color,
        )
        if (story.zones.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                story.zones.forEach { z ->
                    Text(
                        z.label, style = MaterialTheme.typography.labelLarge, color = color,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/** El diagnóstico contado como lo haría un mecánico de confianza. */
@Composable
fun StoryCard(state: UiState, story: Story, onQuote: () -> Unit) {
    val context = LocalContext.current
    SectionCard(
        modifier = Modifier.animateContentSize(),
        title = if (story.source == StorySource.AI) "Lo que te diría tu mecánico (IA)" else "Lo que te diría tu mecánico",
    ) {
        var why by androidx.compose.runtime.saveable.rememberSaveable(story.headline) { mutableStateOf(false) }
        Text(story.headline, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        // primero la recomendación: es lo que el dueño necesita saber; el porqué queda a un toque
        if (story.advice.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(lightColor(story.light).copy(alpha = 0.10f)).padding(14.dp),
            ) {
                Text("Qué hacer", style = MaterialTheme.typography.labelLarge, color = lightColor(story.light))
                Spacer(Modifier.height(4.dp))
                Text(story.advice, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, lineHeight = 24.sp)
            }
        }
        val hasWhy = listOf(story.noticed, story.meaning, story.risk).any { it.isNotBlank() } || story.others.isNotEmpty()
        if (hasWhy) {
            TextButton(onClick = { why = !why }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(if (why) "Ocultar explicación" else "Ver por qué")
                Icon(
                    if (why) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null, modifier = Modifier.size(20.dp),
                )
            }
        }
        AnimatedSection(why) {
            Column {
                StoryPart("Qué notamos", story.noticed)
                StoryPart("Qué significa", story.meaning)
                StoryPart("Si no haces nada", story.risk)
                if (story.others.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("También vimos", style = MaterialTheme.typography.labelLarge, color = TextMuted)
                    story.others.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (story.light != Light.GREEN) {
                Button(onClick = onQuote, colors = ButtonDefaults.buttonColors(containerColor = Accent), modifier = Modifier.weight(1f)) {
                    Text("Pedir cotización a talleres")
                }
            }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico de mi ${shortCarName(state)}")
                    putExtra(Intent.EXTRA_TEXT, "Diagnóstico de mi ${shortCarName(state)} (Faro)\n\n" + story.text())
                }
                context.startActivity(Intent.createChooser(send, "Compartir diagnóstico"))
            }) {
                Icon(Icons.Rounded.Share, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Compartir")
            }
        }
        if (story.source == StorySource.LOCAL && state.cloudEnabled) {
            Spacer(Modifier.height(6.dp))
            Text(
                "¿Quieres una segunda opinión más detallada? En Diagnóstico toca \"Pedir opinión experta\".",
                style = MaterialTheme.typography.bodySmall, color = TextMuted,
            )
        }
    }
}

@Composable
private fun StoryPart(label: String, text: String) {
    if (text.isBlank()) return
    Spacer(Modifier.height(12.dp))
    Text(label, style = MaterialTheme.typography.labelLarge, color = TextMuted)
    Spacer(Modifier.height(2.dp))
    Text(text, style = MaterialTheme.typography.bodyLarge, lineHeight = 24.sp)
}

/** Mientras Faro revisa el auto: los pasos en simple y lo que está mirando en este momento. */
@Composable
fun ScanCompanionCard(state: UiState) {
    SectionCard(modifier = Modifier.animateContentSize(), title = "Revisando tu auto") {
        state.scanSteps.forEach { s ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when (s.status) {
                        StepStatus.DONE -> Icon(Icons.Rounded.CheckCircle, contentDescription = "Listo", tint = Ok)
                        StepStatus.ACTIVE -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.5.dp, color = Accent)
                        StepStatus.SKIPPED -> Icon(Icons.Rounded.RemoveCircleOutline, contentDescription = "Sin dato", tint = TextMuted)
                        StepStatus.PENDING -> Icon(Icons.Rounded.RadioButtonUnchecked, contentDescription = null, tint = Outline)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        s.label + if (s.status == StepStatus.ACTIVE) "…" else "",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (s.status == StepStatus.ACTIVE) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (s.status == StepStatus.PENDING) TextMuted else MaterialTheme.colorScheme.onSurface,
                    )
                    if (s.detail.isNotBlank()) Text(s.detail, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            }
        }
        if (state.phase == Phase.MONITORING && state.analysis == null) {
            Spacer(Modifier.height(8.dp))
            Text(liveHint(state), style = MaterialTheme.typography.bodyMedium, color = Accent)
        }
        if (state.phase == Phase.CONNECTING) {
            Spacer(Modifier.height(8.dp))
            Text("Deja el contacto en ON. Tarda menos de un minuto.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

/** Frases que van rotando según lo que el auto está entregando. */
@Composable
private fun liveHint(state: UiState): String {
    val hints = remember(state.supported) {
        buildList {
            add("Escuchando el motor…")
            if (Sensor.BATTERY_VOLTAGE in state.supported) add("Midiendo la batería…")
            if (Sensor.COOLANT_TEMP in state.supported) add("Mirando la temperatura del motor…")
            if (Sensor.STFT_B1 in state.supported || Sensor.LTFT_B1 in state.supported) add("Revisando cómo se mezcla el aire con el combustible…")
            if (Sensor.O2_B1S1 in state.supported) add("Revisando los gases del escape…")
            if (Sensor.FUEL_RAIL in state.supported || Sensor.FUEL_RAIL_ABS in state.supported) add("Midiendo la presión del petróleo…")
            add("Comparando con lo normal para tu modelo…")
        }
    }
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(hints) { while (true) { delay(2200); i = (i + 1) % hints.size } }
    return hints[i % hints.size]
}

/** El historial del auto contado en simple. */
@Composable
fun HistoryStoryCard(state: UiState) {
    val lines = remember(state.history) {
        StoryTeller.history(
            state.history.map { cl.faro.diagnosis.HistoryEntry(it.timestamp, it.score, (it.dtcs + it.pending).distinct(), it.metrics) },
            System.currentTimeMillis(),
        )
    }
    SectionCard(title = "La historia de tu auto") {
        lines.forEachIndexed { i, l ->
            if (i > 0) Spacer(Modifier.height(8.dp))
            Text(l, style = if (i == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium, lineHeight = if (i == 0) 24.sp else 20.sp)
        }
    }
}

/** Sección plegable "Ver detalle técnico": guarda lo que asusta a quien no sabe de autos. */
@Composable
fun TechnicalToggle(open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, Outline, RoundedCornerShape(16.dp))
            .background(Surface1).clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (open) "Ocultar detalle técnico" else "Ver detalle técnico", style = MaterialTheme.typography.titleMedium)
            Text("Puntaje, sistemas, costos y hallazgos para quien quiera más.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = TextMuted)
    }
}

/** Bienvenida cuando todavía no hay datos. */
@Composable
fun WelcomeCard(state: UiState, onConnect: () -> Unit) {
    SectionCard {
        CarIllustration(cl.faro.vehicle.BodyStyle.fromCode(state.profile.bodyStyle), Modifier.fillMaxWidth().height(120.dp))
        Spacer(Modifier.height(10.dp))
        Text("¿Cómo está tu auto?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Enchufa el escáner, pon el contacto en ON y toca Conectar. En dos minutos lo sabrás.",
            style = MaterialTheme.typography.bodyLarge, color = TextMuted,
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = onConnect, colors = ButtonDefaults.buttonColors(containerColor = Accent),
            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().height(54.dp),
        ) { Text("Conectar", style = MaterialTheme.typography.titleMedium) }
        TextButton(onClick = onConnect, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("¿Sin escáner? Prueba el modo demo") }
    }
}

@Composable
fun AnimatedSection(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) { content() }
}

/** Comparte el registro técnico (comandos y respuestas del escáner) por WhatsApp, correo, etc. */
fun shareTechLog(context: android.content.Context) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Faro: registro técnico del escáner")
        putExtra(Intent.EXTRA_TEXT, cl.faro.obd.TechLog.text().ifBlank { "Sin registro todavía: conecta el escáner primero." })
    }
    context.startActivity(Intent.createChooser(send, "Compartir registro técnico"))
}

/** Cuando se corta la conexión: qué pasó, cómo reintentar y cómo mandar el registro para revisarlo. */
@Composable
fun ConnectionErrorCard(state: UiState, onRetry: () -> Unit) {
    val context = LocalContext.current
    SectionCard(title = "Se cortó la lectura") {
        Text(state.message, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            "Revisa que el auto siga en ON y el escáner enchufado, y reintenta. Si se repite, comparte el registro para que lo revisemos.",
            style = MaterialTheme.typography.bodyMedium, color = TextMuted,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRetry, colors = ButtonDefaults.buttonColors(containerColor = Accent), modifier = Modifier.weight(1f)) { Text("Reintentar") }
            OutlinedButton(onClick = { shareTechLog(context) }, modifier = Modifier.weight(1f)) { Text("Compartir registro") }
        }
    }
}

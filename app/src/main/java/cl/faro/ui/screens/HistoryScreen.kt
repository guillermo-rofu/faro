package cl.faro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cl.faro.data.CarRecord
import cl.faro.data.HealthRecord
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.ui.components.Hairline
import cl.faro.ui.components.SectionHeader
import cl.faro.ui.components.Sparkline
import cl.faro.ui.components.rememberTabListState
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.AccentSoft
import cl.faro.ui.theme.FaroType
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.scoreColor
import java.text.SimpleDateFormat
import java.util.Locale

/** "Historial": tus autos y cada revisión guardada, con dónde quedó guardada. */
@Composable
fun HistoryScreen(state: UiState) {
    val car = state.activeCar
    val sessions = state.history.asReversed()
    LazyColumn(
        state = rememberTabListState(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
    ) {
        item {
            Text("Historial", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                "Cada vez que conectas el escáner, Faro guarda la revisión de ese auto.",
                style = MaterialTheme.typography.bodyMedium, color = TextMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
        }

        // -------- garaje
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(state.cars.sortedByDescending { it.lastSeen }, key = { it.id }) { c ->
                    CarChip(c, active = c.id == state.activeCarId) { if (c.id != state.activeCarId) MonitorManager.switchCar(c.id) }
                }
                item {
                    Column(
                        Modifier.width(132.dp).height(112.dp).clip(RoundedCornerShape(20.dp))
                            .border(1.dp, Outline, RoundedCornerShape(20.dp)).clickable { MonitorManager.addCar() }.padding(14.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = Accent)
                        Spacer(Modifier.height(6.dp))
                        Text("Agregar auto", style = MaterialTheme.typography.labelLarge, color = Accent)
                    }
                }
            }
        }

        // -------- revisiones del auto activo
        item {
            Spacer(Modifier.height(24.dp))
            SectionHeader(
                car?.title() ?: "Este auto",
                Modifier.padding(horizontal = 20.dp),
                subtitle = if (sessions.isEmpty()) "Todavía sin revisiones" else "${sessions.size} ${if (sessions.size == 1) "revisión" else "revisiones"}",
            )
        }
        if (sessions.size >= 2) item {
            Sparkline(
                state.history.takeLast(20).map { it.score.toDouble() }, scoreColor(state.history.last().score),
                Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(64.dp), strokeWidth = 3.dp,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (sessions.isEmpty()) item {
            Text(
                "Conecta el escáner a este auto y la revisión aparecerá aquí, aunque dure poco.",
                style = MaterialTheme.typography.bodyLarge, color = TextMuted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        sessions.forEachIndexed { i, r ->
            item(key = "s-${r.timestamp}") {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    if (i > 0) Hairline()
                    SessionRow(r)
                }
            }
        }

        item {
            Spacer(Modifier.height(20.dp))
            Text(
                if (state.settings.shareData) "Las revisiones quedan en este teléfono y, si el auto entregó su VIN, también en el registro de Faro (sin datos personales)."
                else "Las revisiones quedan guardadas en este teléfono. Para enviarlas al registro de Faro, activa \"Compartir datos\" en Mi auto.",
                style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun CarChip(c: CarRecord, active: Boolean, onClick: () -> Unit) {
    val last = c.history.lastOrNull()
    Column(
        Modifier.width(168.dp).height(112.dp).clip(RoundedCornerShape(20.dp))
            .background(if (active) AccentSoft else Surface1)
            .border(1.dp, if (active) Accent.copy(alpha = 0.5f) else Outline, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.DirectionsCar, contentDescription = null, tint = if (active) Accent else TextMuted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.weight(1f))
            if (last != null) Text("${last.score}", style = FaroType.dataSmall, color = scoreColor(last.score))
        }
        Spacer(Modifier.weight(1f))
        Text(c.title(), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            if (last != null) ago(last.timestamp) else "Sin revisiones",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
    }
}

@Composable
private fun SessionRow(r: HealthRecord) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(scoreColor(r.score).copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) { Text("${r.score}", style = FaroType.data, color = scoreColor(r.score)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(date(r.timestamp), style = MaterialTheme.typography.titleMedium)
            Text(
                r.topIssue?.let { plain(it) } ?: r.label.ifBlank { "Sin novedades" },
                style = MaterialTheme.typography.bodyMedium, color = TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val facts = listOfNotNull(
                    r.km?.let { "%,d km".format(it).replace(',', '.') },
                    (r.dtcs.size).takeIf { it > 0 }?.let { if (it == 1) "1 aviso" else "$it avisos" },
                )
                if (facts.isNotEmpty()) Text(facts.joinToString("  ·  "), style = FaroType.dataSmall, color = TextMuted)
                Spacer(Modifier.weight(1f))
                UploadBadge(r.upload)
            }
        }
    }
}

/** Dónde quedó guardada la revisión. */
@Composable
private fun UploadBadge(status: String) {
    val (icon, text, color) = when (status) {
        "ok" -> Triple(Icons.Rounded.CloudDone, "En el registro", Ok)
        "fail" -> Triple(Icons.Rounded.CloudOff, "No se pudo subir", Warn)
        "novin" -> Triple(Icons.Rounded.PhoneAndroid, "Sin VIN · en el teléfono", TextMuted)
        "short" -> Triple(Icons.Rounded.PhoneAndroid, "Corta · en el teléfono", TextMuted)
        else -> Triple(Icons.Rounded.PhoneAndroid, "En el teléfono", TextMuted)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

private fun date(ts: Long): String {
    val now = java.util.Calendar.getInstance()
    val c = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val hm = SimpleDateFormat("HH:mm", Locale("es", "CL")).format(java.util.Date(ts))
    return when {
        now.get(java.util.Calendar.YEAR) == c.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == c.get(java.util.Calendar.DAY_OF_YEAR) -> "Hoy, $hm"
        now.get(java.util.Calendar.YEAR) == c.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) - c.get(java.util.Calendar.DAY_OF_YEAR) == 1 -> "Ayer, $hm"
        else -> SimpleDateFormat("EEEE d 'de' MMMM, HH:mm", Locale("es", "CL")).format(java.util.Date(ts)).replaceFirstChar { it.uppercase() }
    }
}

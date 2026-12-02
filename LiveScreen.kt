package cl.faro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cl.faro.monitor.Phase
import cl.faro.monitor.UiState
import cl.faro.obd.Sensor
import cl.faro.ui.components.EmptyState
import cl.faro.ui.components.Pill
import cl.faro.ui.components.Sparkline
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.statusColor
import cl.faro.vehicle.LiveContext
import cl.faro.vehicle.RangeStatus

private val priority = listOf(
    Sensor.RPM, Sensor.SPEED, Sensor.COOLANT_TEMP, Sensor.BATTERY_VOLTAGE, Sensor.ENGINE_LOAD,
    Sensor.STFT_B1, Sensor.LTFT_B1, Sensor.STFT_B2, Sensor.LTFT_B2, Sensor.MAF, Sensor.MAP,
    Sensor.THROTTLE, Sensor.TIMING_ADVANCE, Sensor.O2_B1S1, Sensor.O2_B1S2, Sensor.LAMBDA_B1S1,
    Sensor.INTAKE_TEMP, Sensor.OIL_TEMP, Sensor.MODULE_VOLTAGE, Sensor.FUEL_LEVEL,
)

@Composable
fun LiveScreen(state: UiState, onConnect: () -> Unit) {
    if (state.live.isEmpty()) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            EmptyState(
                title = if (state.phase == Phase.CONNECTING) "Conectando…" else "Sin datos en vivo",
                body = if (state.phase == Phase.CONNECTING) state.message else "Conecta el escáner KW905 o inicia el modo demo para ver los sensores en tiempo real.",
            )
            if (state.phase != Phase.CONNECTING) Button(onClick = onConnect) { Text("Conectar") }
        }
        return
    }
    val ctx = LiveContext.from(state.live, state.ranges)
    val sensors = state.live.keys.sortedBy { s -> priority.indexOf(s).let { if (it < 0) 99 else it } }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("En vivo", style = MaterialTheme.typography.headlineMedium)
                Text(state.source, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(if (ctx.running) "Motor en marcha" else "Motor apagado", if (ctx.running) Ok else InfoColor)
                    Pill(if (ctx.warm) "En temperatura" else "Calentando", if (ctx.warm) Ok else Warn)
                    if (ctx.idle) Pill("Ralentí", Accent2)
                }
            }
        }
        items(sensors, key = { it.name }) { s ->
            val value = state.live[s] ?: return@items
            SensorTile(s, value, state.trends[s].orEmpty(), state.ranges.status(s, value, ctx))
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                "Colores según los rangos de tu vehículo: verde normal, amarillo vigilar, rojo fuera de rango. Gris = sin rango para esta condición.",
                style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun SensorTile(sensor: Sensor, value: Double, trend: List<Double>, status: RangeStatus) {
    val color = statusColor(status)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Surface1)
            .border(1.dp, if (status == RangeStatus.WARN || status == RangeStatus.CRIT) color.copy(alpha = 0.6f) else Outline, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(sensor.label, style = MaterialTheme.typography.labelMedium, color = TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(sensor.format(value), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.width(4.dp))
            Text(sensor.unit, style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(bottom = 3.dp))
        }
        Spacer(Modifier.height(6.dp))
        Sparkline(trend, if (status == RangeStatus.UNKNOWN || status == RangeStatus.OK) Accent else color, Modifier.fillMaxWidth().height(28.dp))
    }
}

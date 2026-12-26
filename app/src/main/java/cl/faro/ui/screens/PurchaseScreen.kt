package cl.faro.ui.screens

import cl.faro.ui.components.rememberTabListState
import cl.faro.ui.components.keepVisible
import android.content.Intent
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.Severity
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.obd.Sensor
import cl.faro.purchase.ForecastCategory
import cl.faro.purchase.ForecastLine
import cl.faro.purchase.MileageCheck
import cl.faro.purchase.MileageReport
import cl.faro.purchase.PurchaseReport
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.severityColor
import java.util.Calendar
import kotlin.math.roundToInt

@Composable
fun PurchaseScreen(state: UiState, onConnect: () -> Unit) {
    val context = LocalContext.current
    val year = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val ecuKm = state.live[Sensor.ODOMETER]
    var km by rememberSaveable(state.activeCarId) { mutableStateOf(state.settings.dashboardKm?.toString() ?: "") }
    var kmNext by rememberSaveable { mutableStateOf(state.settings.kmNext6m.toString()) }
    var history by rememberSaveable { mutableStateOf(state.settings.hasServiceHistory) }
    val mileage = MileageCheck.evaluate(ecuKm, km.toIntOrNull(), state.profile.year, year)
    val f = state.forecast

    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column {
                Text("Comprar usado", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Cuánto tendrás que invertir en los próximos 6 meses en ${state.profile.displayName.ifBlank { "este auto" }}, según su estado real, su pauta de mantención y las fallas típicas del modelo.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
        item {
            SectionCard(title = "Datos del auto") {
                if (ecuKm != null) {
                    Text("Odómetro leído del computador: ${MileageCheck.fmt(ecuKm.toInt())} km", color = Ok, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                }
                OutlinedTextField(
                    value = km, onValueChange = { km = it.filter(Char::isDigit).take(7) },
                    label = { Text("Kilometraje que marca el tablero") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = androidx.compose.ui.text.input.ImeAction.Next), modifier = Modifier.keepVisible().fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = kmNext, onValueChange = { kmNext = it.filter(Char::isDigit).take(6) },
                    label = { Text("Km que recorrerás en 6 meses") }, singleLine = true,
                    supportingText = { Text("Promedio en Chile ≈ 7.500 km por semestre (supuesto)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.keepVisible().fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Tiene historial de mantenciones", style = MaterialTheme.typography.bodyMedium)
                        Text("Facturas o libro de servicio comprobables", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    }
                    Switch(checked = history, onCheckedChange = { history = it })
                }
                if (state.analysis == null) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Escanea el auto para incluir las fallas que tiene hoy.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Warn)
                        TextButton(onClick = onConnect) { Text("Conectar") }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { MonitorManager.runForecast(km.toIntOrNull(), kmNext.toIntOrNull() ?: 7_500, history) },
                    enabled = !state.forecastLoading,
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (state.forecastLoading) "Calculando…" else "Calcular inversión de 6 meses") }
                if (state.forecastLoading) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
                    Text(
                        if (state.cloudEnabled) "Consultando pauta del fabricante, fallas conocidas y precios de mercado…" else "Calculando con la pauta genérica…",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
            }
        }
        if (state.padron.vinCheck == cl.faro.vehicle.VinCheck.MISMATCH) item {
            SectionCard(title = "Alerta: VIN distinto") {
                Text(
                    "El VIN del padrón no coincide con el del computador del auto. Revisa el VIN del chasis y del parabrisas antes de comprar: puede ser un error de papeles o un auto adulterado.",
                    style = MaterialTheme.typography.bodySmall, color = Crit,
                )
            }
        }
        // kilometrajes de distintos computadores que no coinciden (datos de fábrica Mitsubishi)
        // y señales de que se borraron fallas o se desconectó la batería justo antes de vender
        state.brand?.findings?.filter { it.id in setOf("odo_mismatch", "dtc_cleared", "bat_disconnected") }?.forEach { f ->
            item {
                SectionCard(title = if (f.id == "odo_mismatch") "Alerta: kilometraje" else "Ojo antes de comprar") {
                    Text(f.title, style = MaterialTheme.typography.titleMedium, color = if (f.id == "odo_mismatch") Crit else Warn)
                    Text(f.detail, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        // piezas con el VIN de otro auto (requiere el escaneo de módulos en Técnico → Módulos)
        state.modules?.let { cl.faro.obd.Uds.vinCheck(it, state.vin ?: state.profile.vin) }?.let { vc ->
            if (vc.hasIssue) item {
                SectionCard(title = "Alerta: módulos con otro VIN") {
                    Text(vc.summary(), style = MaterialTheme.typography.bodyMedium, color = Crit)
                    Text(
                        "Pregunta al vendedor si esas piezas se cambiaron y pide la factura. Un tablero cambiado puede esconder kilometraje adulterado.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else if (vc.checked > 0) item {
                SectionCard(title = "Identidad de los módulos") {
                    Text(vc.summary(), style = MaterialTheme.typography.bodyMedium, color = Ok)
                }
            }
        } ?: item {
            SectionCard(title = "Identidad de los módulos") {
                Text(
                    "Escanea los módulos (Técnico → Módulos) para revisar que las piezas electrónicas no vengan de otro auto.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
                if (mileage.flags.isNotEmpty() && (km.isNotBlank() || ecuKm != null)) item { MileageCard(mileage) }
        if (f != null) {
            item {
                SectionCard(title = "Inversión estimada · próximos 6 meses") {
                    Text(CostEstimator.formatClp(f.expectedClp), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Accent)
                    Text("Costo esperado ponderado por probabilidad", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    Spacer(Modifier.height(10.dp))
                    Row {
                        Column(Modifier.weight(1f)) {
                            Text("Casi seguro (≥70%)", style = MaterialTheme.typography.labelMedium, color = TextMuted)
                            Text(CostEstimator.formatClp(f.likelyClp), style = MaterialTheme.typography.titleMedium)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Rango", style = MaterialTheme.typography.labelMedium, color = TextMuted)
                            Text("${CostEstimator.formatClp(f.minClp)} – ${CostEstimator.formatClp(f.maxClp)}", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Pill(if (f.usedCloud) "Pauta del fabricante + IA con búsqueda web" else "Pauta genérica (sin conexión)", if (f.usedCloud) Ok else Accent2)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Úsalo para negociar: lo \"casi seguro\" es un gasto que el precio de venta debería reconocer.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
            }
            ForecastCategory.entries.forEach { cat ->
                val lines = f.lines.filter { it.category == cat }
                if (lines.isNotEmpty()) item(key = cat.name) {
                    SectionCard(title = cat.label) { lines.forEach { LineRow(it) } }
                }
            }
            if (f.notes.isNotEmpty()) item {
                SectionCard(title = "Notas") {
                    f.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 4.dp)) }
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        val text = PurchaseReport.build(state.profile.displayName, mileage, f, state.analysis)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Informe de compra ${state.profile.displayName}")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Compartir informe de compra"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Compartir informe de compra")
                }
            }
        }
    }
}

@Composable
fun MileageCard(m: MileageReport) {
    SectionCard(title = "Verificación de kilometraje") {
        m.flags.forEach { flag ->
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
                Pill(flag.severity.label, if (flag.severity == Severity.INFO) Ok else severityColor(flag.severity))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(flag.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        color = if (flag.severity == Severity.CRITICAL) Crit else MaterialTheme.colorScheme.onSurface)
                    Text(flag.detail, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            }
        }
    }
}

@Composable
private fun LineRow(l: ForecastLine) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            val pct = (l.probability * 100).roundToInt()
            Pill("$pct%", when {
                l.probability >= 0.7 -> Warn
                l.probability >= 0.4 -> Accent2
                else -> TextMuted
            })
        }
        Text(
            "${CostEstimator.formatClp(l.minClp)} – ${CostEstimator.formatClp(l.maxClp)} · esperado ${CostEstimator.formatClp(l.expectedClp)}",
            style = MaterialTheme.typography.bodySmall, color = Accent,
        )
        if (l.reason.isNotBlank()) Text(l.reason, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Text("Precio: ${l.source.label}", style = MaterialTheme.typography.labelSmall, color = TextMuted)
    }
}

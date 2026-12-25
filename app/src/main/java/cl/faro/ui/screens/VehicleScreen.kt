@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package cl.faro.ui.screens

import cl.faro.ui.components.rememberTabListState
import cl.faro.ui.components.keepVisible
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.obd.Sensor
import cl.faro.purchase.MileageCheck
import cl.faro.ui.components.CarIllustration
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.Sparkline
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.ThemeMode
import cl.faro.ui.theme.ThemeState
import cl.faro.ui.theme.scoreColor
import cl.faro.vehicle.Aspiration
import cl.faro.vehicle.BodyStyle
import cl.faro.vehicle.FuelType
import cl.faro.vehicle.VinDecoder
import cl.faro.vehicle.VinLookup
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val keyRangeSensors = setOf(
    Sensor.COOLANT_TEMP, Sensor.RPM, Sensor.LTFT_B1, Sensor.MAF, Sensor.MAP, Sensor.BATTERY_VOLTAGE, Sensor.OIL_TEMP,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VehicleScreen(state: UiState) {
    val p = state.profile
    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    var vin by rememberSaveable(p.vin) { mutableStateOf(p.vin) }
    var make by rememberSaveable(p.make) { mutableStateOf(p.make) }
    var model by rememberSaveable(p.model) { mutableStateOf(p.model) }
    var year by rememberSaveable(p.year) { mutableStateOf(if (p.year > 0) p.year.toString() else "") }
    var disp by rememberSaveable(p.displacementL) { mutableStateOf(p.displacementL.toString()) }
    var cyl by rememberSaveable(p.cylinders) { mutableStateOf(p.cylinders.toString()) }
    var fuel by rememberSaveable(p.fuel) { mutableStateOf(p.fuel) }
    var asp by rememberSaveable(p.aspiration) { mutableStateOf(p.aspiration) }
    var saved by remember { mutableStateOf(false) }
    val info = remember(vin) { if (vin.length == 17) VinDecoder.decode(vin, currentYear) else null }

    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column {
                Text("Vehículo", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "El VIN define marca y año; con la cilindrada y el combustible la app ajusta los rangos normales de cada sensor.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
        item { WhichCarBanner(state) }
        item { GarageCard(state) }
        item { Column {
            CarIllustration(
                BodyStyle.fromCode(p.bodyStyle),
                Modifier.fillMaxWidth().height(120.dp),
            )
            if (p.bodyStyle.isNotBlank() || p.identifiedBy == "padron" || p.identifiedBy == "catalogo") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    BodyStyle.fromCode(p.bodyStyle)?.let { Pill(it.label, Accent) }
                    when (p.identifiedBy) {
                        "padron" -> Pill("Confirmado con padrón", Ok)
                        "catalogo" -> Pill("Catálogo oficial", Ok)
                        else -> {}
                    }
                }
            }
        } }
        item { PadronCard(state.padron) }
        item {
            SectionCard(title = "Identificación") {
                OutlinedTextField(
                    value = vin,
                    onValueChange = { vin = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(17); saved = false },
                    label = { Text("VIN (17 caracteres)") },
                    supportingText = { Text(if (state.vin != null) "Leído automáticamente desde el auto" else "Se lee solo al conectar; si tu auto no lo entrega, escríbelo") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.keepVisible().fillMaxWidth(),
                )
                info?.let { i ->
                    Spacer(Modifier.height(6.dp))
                    if (!i.valid) {
                        i.problems.forEach { Text(it, color = Crit, style = MaterialTheme.typography.bodySmall) }
                    } else {
                        Text(
                            "${i.make} · ${i.year ?: "año ?"} · fabricado en ${i.region}" +
                                if (i.checkDigitOk == false && i.region == "Norteamérica") " · dígito verificador no coincide" else "",
                            style = MaterialTheme.typography.bodySmall, color = Ok,
                        )
                        TextButton(onClick = {
                            make = i.make
                            i.year?.let { year = it.toString() }
                        }) { Text("Usar marca y año del VIN") }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(make, { make = it; saved = false }, label = { Text("Marca") }, singleLine = true, modifier = Modifier.keepVisible().weight(1f))
                    OutlinedTextField(model, { model = it; saved = false }, label = { Text("Modelo") }, singleLine = true, modifier = Modifier.keepVisible().weight(1f))
                }
            }
        }
        item {
            SectionCard(title = "Ficha desde el VIN") {
                if (!state.cloudEnabled) {
                    Text("Activa el backend para completar la ficha automáticamente desde el VIN.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                } else {
                    Text(
                        "Registro oficial NHTSA y, para lo que falte, IA con búsqueda web. Solo se envía el patrón del VIN, nunca su número de serie.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { MonitorManager.searchVin(vin) },
                        enabled = info?.valid == true && !state.vinLookupLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (state.vinLookupLoading) "Buscando ficha…" else "Completar datos con el VIN") }
                    if (state.vinLookupLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Accent)
                    if (state.vinLookupMessage.isNotBlank()) {
                        Text(state.vinLookupMessage, style = MaterialTheme.typography.bodySmall, color = Crit, modifier = Modifier.padding(top = 6.dp))
                    }
                    state.vinLookup?.let { VinLookupRows(it) }
                }
            }
        }
        item {
            SectionCard(title = "Motor") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        year, { year = it.filter(Char::isDigit).take(4); saved = false }, label = { Text("Año") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.keepVisible().weight(1f),
                    )
                    OutlinedTextField(
                        disp, { disp = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' }.take(4); saved = false },
                        label = { Text("Cilindrada (L)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.keepVisible().weight(1f),
                    )
                    OutlinedTextField(
                        cyl, { cyl = it.filter(Char::isDigit).take(2); saved = false }, label = { Text("Cil.") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.keepVisible().weight(0.7f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("Combustible", style = MaterialTheme.typography.labelMedium, color = TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FuelType.entries.forEach { f ->
                        FilterChip(selected = fuel == f, onClick = { fuel = f; saved = false }, label = { Text(f.label) })
                    }
                }
                Text("Aspiración", style = MaterialTheme.typography.labelMedium, color = TextMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Aspiration.entries.forEach { a ->
                        FilterChip(selected = asp == a, onClick = { asp = a; saved = false }, label = { Text(a.label) })
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val base = if (info?.valid == true) VinDecoder.toProfile(info, p) else p
                        MonitorManager.updateProfile(
                            base.copy(
                                vin = if (info?.valid == true) info.vin else p.vin,
                                make = make.ifBlank { base.make },
                                model = model.trim(),
                                year = year.toIntOrNull() ?: base.year,
                                displacementL = disp.toDoubleOrNull()?.coerceIn(0.6, 8.0) ?: base.displacementL,
                                cylinders = cyl.toIntOrNull()?.coerceIn(2, 12) ?: base.cylinders,
                                fuel = fuel,
                                aspiration = asp,
                            ),
                        )
                        saved = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (saved) "Guardado ✓" else "Guardar y recalcular rangos") }
            }
        }
        item {
            val odo = state.odometer ?: state.live[Sensor.ODOMETER]?.let { cl.faro.obd.OdometerReading(it.toInt(), "Computador del motor (OBD estándar)") }
            var dash by rememberSaveable(state.settings.dashboardKm) { mutableStateOf(state.settings.dashboardKm?.toString() ?: "") }
            SectionCard(title = "Kilometraje") {
                if (odo != null) {
                    Text("${MileageCheck.fmt(odo.km)} km", color = Ok, style = MaterialTheme.typography.titleMedium)
                    Text("Leído de: ${odo.source}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                } else {
                    Text(
                        if (state.live.isEmpty()) "Al conectar, Faro busca el kilometraje en el computador del auto."
                        else "Tu auto no entregó el kilometraje por diagnóstico; ingresa el del tablero para verificarlo.",
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        dash, { dash = it.filter(Char::isDigit).take(7) }, label = { Text("Km del tablero") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.keepVisible().weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { MonitorManager.updateSettings { it.copy(dashboardKm = dash.toIntOrNull()) } }) { Text("Guardar") }
                }
            }
        }
        val mileage = state.mileage(currentYear)
        if (mileage.bestKm != null && mileage.flags.isNotEmpty()) item { MileageCard(mileage) }
        item {
            SectionCard(title = "Apariencia") {
                Text(
                    "Sol es el más legible a pleno día dentro del auto. Oscuro descansa la vista de noche. Automático sigue al teléfono.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { m ->
                        FilterChip(
                            selected = ThemeState.mode == m,
                            onClick = {
                                ThemeState.mode = m
                                MonitorManager.updateSettings { it.copy(theme = m.code) }
                            },
                            label = { Text(m.label) },
                        )
                    }
                }
            }
        }
        item {
            SectionCard(title = "Créditos") {
                Text(
                    "Datos de fábrica de " + cl.faro.brand.BrandCatalog.all.joinToString(", ") { it.name } +
                        ": OBDb (github.com/OBDb), licencia CC BY-SA 4.0. Gracias a su comunidad por documentarlos.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
        item {
            SectionCard(title = "Datos y privacidad") {
                Text(
                    if (state.cloudEnabled) "Conectado a Faro Cloud: precios de mercado y proyecciones con IA."
                    else "Modo local: configura supabase.url y supabase.anonKey en local.properties para activar precios de mercado.",
                    style = MaterialTheme.typography.bodySmall, color = if (state.cloudEnabled) Ok else TextMuted,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Compartir diagnósticos anónimos", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Resumen de sensores y fallas, sin VIN real ni ubicación. Mejora los precios y el modelo. Puedes desactivarlo cuando quieras.",
                            style = MaterialTheme.typography.bodySmall, color = TextMuted,
                        )
                    }
                    Switch(
                        checked = state.settings.shareData,
                        onCheckedChange = { v -> MonitorManager.updateSettings { it.copy(shareData = v) } },
                        enabled = state.cloudEnabled,
                    )
                }
            }
        }
        item {
            SectionCard(title = "Rangos aplicados a tu vehículo") {
                state.ranges.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 4.dp)) }
                Spacer(Modifier.height(8.dp))
                state.ranges.ranges.filter { it.sensor in keyRangeSensors }.distinctBy { it.sensor to it.condition }.forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(r.sensor.label, style = MaterialTheme.typography.bodyMedium)
                            Text(r.condition.label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                        Text(r.band.describe(r.sensor.unit), style = MaterialTheme.typography.bodyMedium, color = Accent)
                    }
                }
            }
        }
        item {
            SectionCard(
                title = "Historial de salud",
                trailing = { if (state.history.isNotEmpty()) TextButton(onClick = { MonitorManager.clearHistory() }) { Text("Borrar") } },
            ) {
                if (state.history.isEmpty()) {
                    Text("Se guarda un registro cada minuto mientras monitoreas.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                } else {
                    val last = state.history.last()
                    Sparkline(state.history.takeLast(60).map { it.score.toDouble() }, scoreColor(last.score), Modifier.fillMaxWidth().height(70.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(10.dp))
                    val df = SimpleDateFormat("dd MMM HH:mm", Locale.forLanguageTag("es-CL"))
                    state.history.takeLast(6).reversed().forEach { h ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(df.format(Date(h.timestamp)), style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.width(96.dp))
                            Text("${h.score}", style = MaterialTheme.typography.labelLarge, color = scoreColor(h.score), modifier = Modifier.width(36.dp))
                            Text(h.topIssue ?: "Sin hallazgos", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            TextButton(onClick = { cl.faro.ui.screens.shareTechLog(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Compartir registro técnico del escáner") }
        }
        item {
            // Siete toques seguidos en la versión abren el modo maestro (solo sirve con la cuenta del dueño).
            Text(
                "Faro ${cl.faro.BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall, color = TextMuted,
                modifier = Modifier.fillMaxWidth().clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
                ) { cl.faro.ui.screens.MasterSession.tap() }.padding(vertical = 12.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun VinLookupRows(l: VinLookup) {
    val fuelLabel = when (l.fuel) {
        "GASOLINE" -> "Bencina"; "DIESEL" -> "Diésel"; "HYBRID" -> "Híbrido"; "ELECTRIC" -> "Eléctrico"; else -> null
    }
    val rows = listOf(
        Triple("Marca", VinLookup.display(l.make), "make"),
        Triple("Modelo", l.model, "model"),
        Triple("Versión", l.trim, "trim"),
        Triple("Año modelo", l.year?.toString(), "year"),
        Triple("Motor", l.engine, "engine"),
        Triple("Cilindrada", l.displacementL?.let { "%.1f L".format(Locale.US, it) }, "displacementL"),
        Triple("Cilindros", l.cylinders?.toString(), "cylinders"),
        Triple("Combustible", fuelLabel, "fuel"),
        Triple("Turbo", l.turbo?.let { if (it) "Sí" else "No" }, "turbo"),
        Triple("Transmisión", l.transmission, "transmission"),
        Triple("Tracción", l.drive, "drive"),
        Triple("Carrocería", l.bodyType, "bodyType"),
        Triple("Fabricado en", VinLookup.display(l.plantCountry), "plantCountry"),
    ).filter { it.second != null }
    Spacer(Modifier.height(10.dp))
    rows.forEach { (label, value, field) ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.width(110.dp))
            Text(value!!, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            when (l.sourceOf(field)) {
                "nhtsa" -> Pill("Oficial", Ok)
                "ai" -> Pill("IA", Accent2)
            }
        }
    }
    val dist = when (l.timingDrive) { "chain" -> "Cadena"; "belt" -> "Correa"; else -> null }
    if (dist != null) {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Distribución", style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.width(110.dp))
            Text(dist, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Pill("IA", Accent2)
        }
    }
    if (l.fieldSources.values.any { it == "ai" }) {
        Text(
            "Los datos marcados IA (confianza ${l.aiConfidence ?: "baja"}) son una sugerencia: revísalos y corrige abajo si algo no calza.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

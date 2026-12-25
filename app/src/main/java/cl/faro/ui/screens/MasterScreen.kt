package cl.faro.ui.screens

import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import cl.faro.ui.components.keepVisible
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cl.faro.BuildConfig
import cl.faro.cloud.MasterCar
import cl.faro.cloud.MasterCarDetail
import cl.faro.cloud.MasterClient
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.Sparkline
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Bg
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.scoreColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Estado del modo maestro: visible solo cuando el dueño lo abre (7 toques en la versión). */
object MasterSession {
    val client = MasterClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
    var open by mutableStateOf(false)
    var taps = 0
    var lastTap = 0L

    /** Toque en la versión de la app: el séptimo seguido abre el modo maestro. */
    fun tap(): Int {
        val now = System.currentTimeMillis()
        taps = if (now - lastTap < 1500) taps + 1 else 1
        lastTap = now
        if (taps >= 7) { taps = 0; open = true }
        return taps
    }
}

private val HALLAZGOS = mapOf(
    "lean" to "Mezcla pobre", "rich" to "Mezcla rica", "rough_idle" to "Ralentí inestable", "misfire_cyl" to "Falla de encendido",
    "overheat" to "Sobrecalentamiento", "thermostat_open" to "Termostato abierto", "charging_low" to "Carga baja",
    "battery_weak" to "Batería débil", "catalyst" to "Catalizador", "o2_upstream" to "Sonda lambda lenta",
    "dpf_loaded" to "Filtro de partículas", "egr_error" to "Válvula EGR", "rail_low" to "Presión de riel baja",
    "rail_no_build" to "Riel no sube", "underboost" to "Turbo bajo presión", "maf_low" to "Caudalímetro bajo",
    "trend_battery" to "Batería envejeciendo", "trend_fuel_trim" to "Mezcla derivando", "trend_rail" to "Riel bajando",
)

private fun shortDate(iso: String?): String {
    if (iso.isNullOrBlank()) return "–"
    return runCatching {
        val d = java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault())
        d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.forLanguageTag("es-CL")))
    }.getOrDefault(iso.take(10))
}

private fun km(n: Int?) = n?.let { "%,d km".format(java.util.Locale.forLanguageTag("es-CL"), it).replace(',', '.') } ?: "–"

/** Registro de todos los autos escaneados, solo para el usuario maestro. */
@Composable
fun MasterScreen() {
    val c = MasterSession.client
    var signedIn by remember { mutableStateOf(c.signedIn) }
    var selected by remember { mutableStateOf<String?>(null) }
    BackHandler { if (selected != null) selected = null else MasterSession.open = false }
    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (selected != null) selected = null else MasterSession.open = false }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver")
            }
            Column(Modifier.weight(1f)) {
                Text("Registro de autos", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (signedIn) "Usuario maestro: ${c.email}" else "Solo para el dueño de Faro", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            if (signedIn) TextButton(onClick = { c.signOut(); signedIn = false; selected = null }) { Text("Salir") }
        }
        when {
            !signedIn -> MasterLogin(onDone = { signedIn = true })
            selected != null -> MasterDetail(selected!!)
            else -> MasterList(onOpen = { selected = it })
        }
    }
}

@Composable
private fun MasterLogin(onDone: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LazyColumn(contentPadding = PaddingValues(16.dp)) {
        item {
            SectionCard(title = "Ingresar como usuario maestro") {
                Text(
                    "Usa la misma cuenta del centro de control. La base de datos revisa en cada consulta que la cuenta sea administradora; nadie más puede ver este registro.",
                    style = MaterialTheme.typography.bodyMedium, color = TextMuted,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(email, { email = it }, label = { Text("Correo") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = androidx.compose.ui.text.input.ImeAction.Next), modifier = Modifier.keepVisible().fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(pass, { pass = it }, label = { Text("Contraseña") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.keepVisible().fillMaxWidth())
                if (error.isNotBlank()) Text(error, color = Crit, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        busy = true; error = ""
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { MasterSession.client.signIn(email, pass) } }
                            busy = false
                            r.onSuccess { pass = ""; onDone() }.onFailure { error = it.message ?: "No se pudo ingresar." }
                        }
                    },
                    enabled = !busy && email.isNotBlank() && pass.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent), modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "Verificando…" else "Ingresar") }
                Text("La sesión no se guarda en el teléfono: al cerrar la app hay que volver a ingresar.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun MasterList(onOpen: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var vin by remember { mutableStateOf("") }
    var total by remember { mutableStateOf(0) }
    var cars by remember { mutableStateOf<List<MasterCar>?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LaunchedEffect(query) {
        kotlinx.coroutines.delay(300)
        val r = withContext(Dispatchers.IO) { runCatching { MasterSession.client.cars(query) } }
        r.onSuccess { total = it.first; cars = it.second; error = "" }.onFailure { error = it.message ?: "Error" }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SectionCard(title = "Buscar") {
                OutlinedTextField(query, { query = it }, label = { Text("Marca, modelo o año") }, singleLine = true, modifier = Modifier.keepVisible().fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(vin, { vin = it.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(17) }, label = { Text("VIN exacto") },
                        singleLine = true, modifier = Modifier.keepVisible().weight(1f))
                    Spacer(Modifier.width(8.dp))
                    TextButton(enabled = vin.length == 17, onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { MasterSession.client.findVin(vin) } }
                            r.onSuccess { id -> if (id != null) onOpen(id) else error = "No hay chequeos compartidos de ese VIN." }
                                .onFailure { error = it.message ?: "Error" }
                        }
                    }) { Text("Buscar") }
                }
                Text("El VIN no se guarda: se compara su huella cifrada.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
        if (error.isNotBlank()) item { Text(error, color = Crit) }
        val list = cars
        if (list == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        else {
            item { Text("$total ${if (total == 1) "auto" else "autos"} en el registro", style = MaterialTheme.typography.bodySmall, color = TextMuted) }
            if (list.isEmpty()) item {
                Text("Aún no hay autos. Aparecen cuando un conductor activa \"Compartir diagnósticos anónimos\".", color = TextMuted)
            }
            items(list, key = { it.id }) { car ->
                SectionCard(modifier = Modifier.clickable { onOpen(car.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(CircleShape).background(scoreColor(car.score).copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                            Text(car.score?.toString() ?: "–", color = scoreColor(car.score), fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${car.title} ${car.year ?: ""}", style = MaterialTheme.typography.titleMedium)
                            Text("${car.checks} ${if (car.checks == 1) "chequeo" else "chequeos"}, ${km(car.km)}, último ${shortDate(car.lastCheck)}",
                                style = MaterialTheme.typography.bodySmall, color = TextMuted)
                            if (car.codes.isNotEmpty()) Text(car.codes.take(3).joinToString("  "), style = MaterialTheme.typography.bodySmall, color = Accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterDetail(id: String) {
    var detail by remember(id) { mutableStateOf<MasterCarDetail?>(null) }
    var error by remember(id) { mutableStateOf("") }
    LaunchedEffect(id) {
        val r = withContext(Dispatchers.IO) { runCatching { MasterSession.client.car(id) } }
        r.onSuccess { detail = it; if (it == null) error = "Auto no encontrado." }.onFailure { error = it.message ?: "Error" }
    }
    val d = detail
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (error.isNotBlank()) item { Text(error, color = Crit) }
        if (d == null && error.isBlank()) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        if (d != null) {
            item {
                SectionCard {
                    Text("${d.car.title} ${d.car.year ?: ""}", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${d.checks.size} chequeos, ${km(d.car.km)}, ${d.quotes} cotizaciones, ${d.repairs} reparaciones registradas",
                        style = MaterialTheme.typography.bodyMedium, color = TextMuted,
                    )
                    val scores = d.checks.mapNotNull { it.score }.reversed()
                    if (scores.size >= 2) {
                        Spacer(Modifier.height(12.dp))
                        Text("Evolución de la salud", style = MaterialTheme.typography.labelLarge, color = TextMuted)
                        Sparkline(scores.map { it.toDouble() }, scoreColor(scores.last()), Modifier.fillMaxWidth().height(72.dp), strokeWidth = 3.dp)
                    }
                }
            }
            items(d.checks) { ch ->
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ch.score?.toString() ?: "–", color = scoreColor(ch.score), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(shortDate(ch.date), style = MaterialTheme.typography.titleSmall)
                            Text(
                                listOfNotNull(
                                    ch.km?.let { "${km(it)}${if (ch.kmSource == "ecu") " (computador)" else if (ch.kmSource == "dashboard") " (tablero)" else ""}" },
                                    ch.samples?.let { "$it lecturas" }, ch.appVersion.ifBlank { null }?.let { "app $it" },
                                ).joinToString(", "),
                                style = MaterialTheme.typography.bodySmall, color = TextMuted,
                            )
                        }
                    }
                    if (ch.findings.isNotEmpty()) Text(ch.findings.joinToString(", ") { HALLAZGOS[it] ?: it }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    if (ch.codes.isNotEmpty() || ch.pending.isNotEmpty()) Text((ch.codes + ch.pending.map { "$it (pendiente)" }).joinToString("  "),
                        style = MaterialTheme.typography.bodySmall, color = Accent, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

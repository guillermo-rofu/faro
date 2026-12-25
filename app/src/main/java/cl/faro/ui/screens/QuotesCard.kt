package cl.faro.ui.screens

import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import cl.faro.ui.components.keepVisible
import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.Offer
import cl.faro.location.ApproxLocation
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.QuoteRequestView
import cl.faro.monitor.UiState
import cl.faro.ui.components.Pill
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import kotlinx.coroutines.launch

private fun clp(v: Long) = CostEstimator.formatClp(v)

/** Pedir cotizaciones a talleres adheridos cercanos y comparar sus ofertas. */
@Composable
fun QuotesCard(state: UiState) {
    LaunchedEffect(state.activeCarId) { MonitorManager.refreshQuotes() }
    val quotes = state.activeQuotes
    val live = quotes.firstOrNull { val s = it.status?.status; s == null || s == "abierta" || s == "adjudicada" }
    SectionCard(title = "Cotizar en talleres") {
        if (live == null) RequestForm(state) else RequestBlock(live)
        if (state.quoteMessage.isNotBlank()) {
            Text(state.quoteMessage, style = MaterialTheme.typography.bodySmall, color = if (live != null) Ok else Warn, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun RequestForm(state: UiState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(state.settings.contactName) }
    var phone by rememberSaveable { mutableStateOf(state.settings.contactPhone) }
    var comuna by rememberSaveable { mutableStateOf(state.settings.comuna) }
    var note by rememberSaveable { mutableStateOf("") }
    var useLocation by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }

    fun send(lat: Double?, lng: Double?) {
        if (lat == null && comuna.isBlank()) { error = "No pude leer tu ubicación: escribe tu comuna."; return }
        MonitorManager.requestQuotes(name, phone, comuna, note, lat, lng)
    }
    fun sendWithLocation() = scope.launch {
        val loc = ApproxLocation.get(context)
        send(loc?.first, loc?.second)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) sendWithLocation() else send(null, null)
    }

    Text(
        "Envía este diagnóstico a talleres adheridos a Faro cerca de ti. Ellos ven el auto y las fallas, pero no tu nombre ni teléfono: " +
            "solo los conoce el taller cuya oferta elijas. Tienen 72 horas para cotizar.",
        style = MaterialTheme.typography.bodySmall, color = TextMuted,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(name, { name = it.take(60) }, label = { Text("Tu nombre") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next), modifier = Modifier.keepVisible().fillMaxWidth())
    OutlinedTextField(phone, { phone = it.take(20) }, label = { Text("Teléfono / WhatsApp") }, singleLine = true, modifier = Modifier.keepVisible().fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next))
    OutlinedTextField(comuna, { comuna = it.take(60) }, label = { Text("Comuna") }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next), modifier = Modifier.keepVisible().fillMaxWidth())
    OutlinedTextField(note, { note = it.take(500) }, label = { Text("Comentario para el taller (opcional)") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), modifier = Modifier.keepVisible().fillMaxWidth(), minLines = 2)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Usar mi ubicación aproximada", style = MaterialTheme.typography.bodyMedium)
            Text("Redondeada a ~1 km, para calcular la distancia a cada taller.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        Switch(checked = useLocation, onCheckedChange = { useLocation = it })
    }
    if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodySmall, color = Crit)
    if (state.quoteSending) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Accent)
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            error = ""
            when {
                name.isBlank() || phone.count { it.isDigit() } < 8 -> error = "Escribe tu nombre y un teléfono válido."
                state.analysis == null -> error = "Conecta el auto primero para tener un diagnóstico que enviar."
                !useLocation -> send(null, null)
                ApproxLocation.hasPermission(context) -> sendWithLocation()
                else -> permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        },
        enabled = !state.quoteSending,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Pedir cotizaciones") }
}

@Composable
private fun RequestBlock(q: QuoteRequestView) {
    val s = q.status
    val accepted = s?.accepted
    Row(verticalAlignment = Alignment.CenterVertically) {
        val (label, color) = when {
            accepted != null -> "Taller elegido" to Ok
            s == null -> "Enviada" to InfoColor
            s.offers.isEmpty() -> "Esperando ofertas" to Warn
            else -> "${s.offers.size} oferta(s)" to Accent
        }
        Pill(label, color)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { MonitorManager.refreshQuotes() }, enabled = !q.loading) { Text("Actualizar") }
    }
    if (q.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
    if (q.message.isNotBlank()) Text(q.message, style = MaterialTheme.typography.bodySmall, color = Warn)

    if (accepted != null) {
        AcceptedOffer(accepted)
        return
    }
    if (s != null && s.offers.isEmpty()) {
        Text(
            "Los talleres adheridos cercanos ya pueden ver tu solicitud. Vuelve en unas horas o toca Actualizar.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp),
        )
    }
    var choose by remember { mutableStateOf<Offer?>(null) }
    s?.offers?.forEachIndexed { i, o -> OfferRow(o, cheapest = i == 0 && s.offers.size > 1) { choose = o } }
    TextButton(onClick = { MonitorManager.cancelQuoteRequest(q.record.id) }, enabled = !q.loading) { Text("Cancelar solicitud", color = Crit) }

    choose?.let { o ->
        AlertDialog(
            onDismissRequest = { choose = null },
            title = { Text("¿Elegir ${o.workshop}?") },
            text = { Text("Por ${clp(o.totalClp)}. Le compartiremos tu nombre y teléfono, y tú verás su contacto y dirección. Las demás ofertas se cierran.") },
            confirmButton = { TextButton(onClick = { MonitorManager.acceptOffer(q.record.id, o.id); choose = null }) { Text("Elegir") } },
            dismissButton = { TextButton(onClick = { choose = null }) { Text("Volver") } },
        )
    }
}

@Composable
private fun OfferRow(o: Offer, cheapest: Boolean, onChoose: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp)
            .border(1.dp, if (cheapest) Accent else Outline, RoundedCornerShape(14.dp)).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(o.workshop, fontWeight = FontWeight.SemiBold)
                Text(
                    listOfNotNull(o.distanceKm?.let { "a %.1f km".format(java.util.Locale("es", "CL"), it) }, o.comuna.ifBlank { null },
                        if (o.days <= 1) "listo en 1 día" else "listo en ${o.days} días", if (o.pickup) "retira el auto" else null).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(clp(o.totalClp), style = MaterialTheme.typography.titleMedium)
                if (cheapest) Text("Más económica", style = MaterialTheme.typography.labelSmall, color = Accent)
            }
        }
        if (o.message.isNotBlank()) Text("“${o.message}”", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        if (open) o.items.forEach { i ->
            Text("• ${i.name}: repuestos ${clp(i.partsClp)} + mano de obra ${clp(i.laborClp)}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar detalle" else "Ver detalle") }
            Spacer(Modifier.weight(1f))
            Button(onClick = onChoose) { Text("Elegir") }
        }
    }
}

@Composable
private fun AcceptedOffer(o: Offer) {
    val context = LocalContext.current
    val c = o.contact
    Column(Modifier.padding(top = 8.dp)) {
        Text(o.workshop, style = MaterialTheme.typography.titleMedium)
        Text("${clp(o.totalClp)} · ${if (o.days <= 1) "1 día" else "${o.days} días"}${if (o.pickup) " · retira el auto" else ""}",
            style = MaterialTheme.typography.bodySmall, color = TextMuted)
        if (c == null) {
            Text("Cargando el contacto del taller…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            return
        }
        if (c.address.isNotBlank()) Text(c.address, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        Text("El taller ya tiene tu nombre y teléfono para coordinar.", style = MaterialTheme.typography.bodySmall, color = Ok)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            Button(onClick = { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${c.phone}"))) }) { Text("Llamar") }
            OutlinedButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${c.phone.filter { it.isDigit() }}")))
            }) { Text("WhatsApp") }
            if (c.address.isNotBlank()) OutlinedButton(onClick = {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(c.address)}")))
            }) { Text("Cómo llegar") }
        }
    }
}

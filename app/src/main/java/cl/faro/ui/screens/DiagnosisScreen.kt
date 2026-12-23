package cl.faro.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.diagnosis.CostEstimator
import cl.faro.diagnosis.DtcLibrary
import cl.faro.diagnosis.PriceSource
import cl.faro.diagnosis.PricedFinding
import cl.faro.diagnosis.ShareReport
import cl.faro.monitor.UiState
import cl.faro.ui.components.EmptyState
import cl.faro.ui.components.Pill
import cl.faro.ui.components.ProgressBar
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.SeverityPill
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn
import cl.faro.ui.theme.severityColor
import kotlin.math.roundToInt

@Composable
fun DiagnosisScreen(state: UiState) {
    val context = LocalContext.current
    val a = state.analysis
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Diagnóstico", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                    FilledTonalButton(
                        enabled = a != null,
                        onClick = {
                            val text = ShareReport.build(
                                state.profile.displayName, state.vin ?: state.profile.vin, a,
                                state.storedDtcs, state.pendingDtcs,
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Prediagnóstico ${state.profile.displayName}")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(send, "Compartir diagnóstico"))
                        },
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Compartir")
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    if (state.cloudEnabled) "Prediagnóstico calculado en tu teléfono con los sensores, haya o no códigos de falla. Los precios vienen de cotizaciones reales cuando existen, o de IA con búsqueda web; el taller debe confirmarlos."
                    else "Prediagnóstico calculado en tu teléfono con los sensores, haya o no códigos de falla. Los costos son referenciales en CLP y el taller debe confirmarlos.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
        }
        if (a != null) item { PlainCard(a, maxItems = 10) }
        if (state.monitor != null || state.storedDtcs.isNotEmpty() || state.pendingDtcs.isNotEmpty()) {
            item { CodesCard(state) }
        }
        if (a != null) item { ExpertCard(state) }
        if (a != null) item { QuotesCard(state) }
        when {
            a == null -> item { EmptyState("Aún no hay análisis", "Conecta el escáner o inicia el modo demo. El primer resultado aparece en segundos y mejora a medida que manejas.") }
            a.findings.isEmpty() -> item {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Ok)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("Sin anomalías detectadas", style = MaterialTheme.typography.titleMedium)
                            Text("Todos los patrones de sensores están dentro de los rangos de tu vehículo.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                    }
                }
            }
            else -> items(a.findings, key = { it.finding.id }) { pf -> FindingCard(pf) }
        }
    }
}

@Composable
private fun CodesCard(state: UiState) {
    SectionCard(title = "Computador del auto") {
        state.monitor?.let { m ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Check engine", Modifier.weight(1f))
                Pill(if (m.milOn) "Encendido" else "Apagado", if (m.milOn) Crit else Ok)
            }
            Spacer(Modifier.height(6.dp))
            Row {
                Text("Autodiagnósticos completos", Modifier.weight(1f))
                Text("${m.monitorsAvailable - m.monitorsIncomplete}/${m.monitorsAvailable}", fontWeight = FontWeight.SemiBold)
            }
        }
        val codes = state.storedDtcs.map { it to true } + state.pendingDtcs.filter { it !in state.storedDtcs }.map { it to false }
        if (codes.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("Sin códigos de falla.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
        }
        codes.forEach { (code, stored) ->
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(code, fontWeight = FontWeight.Bold, color = Accent, modifier = Modifier.width(70.dp))
                Text(DtcLibrary.lookup(code).description, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
                Pill(if (stored) "Almacenado" else "Pendiente", if (stored) Warn else Accent2)
            }
        }
    }
}

@Composable
private fun FindingCard(pf: PricedFinding) {
    val f = pf.finding
    var expanded by rememberSaveable(f.id) { mutableStateOf(false) }
    SectionCard(Modifier.clickable { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SeverityPill(f.severity)
            Spacer(Modifier.weight(1f))
            Text("Confianza ${(f.confidence * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = TextMuted)
        }
        Spacer(Modifier.height(8.dp))
        Text(f.title, style = MaterialTheme.typography.titleMedium)
        val plain = cl.faro.diagnosis.PlainLanguage.translate(pf)
        if (plain.title != f.title) Text("En simple: ${plain.title}.", style = MaterialTheme.typography.bodyMedium)
        Text(
            if (f.kind == cl.faro.diagnosis.FindingKind.RULE) f.system.label else "${f.system.label} · ${f.kind.label}",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        pf.cost?.let {
            Spacer(Modifier.height(8.dp))
            Text("Costo estimado: ${CostEstimator.formatRange(it)}", color = severityColor(f.severity), fontWeight = FontWeight.SemiBold)
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                Spacer(Modifier.height(12.dp))
                Text("POR QUÉ LO DETECTAMOS", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                f.evidence.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
                if (pf.causes.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("CAUSAS PROBABLES", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    pf.causes.forEach { c ->
                        Spacer(Modifier.height(8.dp))
                        Row {
                            Text(c.repair.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text("${(c.probability * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                        }
                        ProgressBar(c.probability.toFloat(), Accent, Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        Text(CostEstimator.formatRange(c.cost) + if (c.repair.note.isNotBlank()) " · ${c.repair.note}" else "", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        Text(
                            "Precio: ${c.source.label}" + (c.laborHours?.let { " · mano de obra ≈ ${"%.1f".format(java.util.Locale.US, it)} h" } ?: ""),
                            style = MaterialTheme.typography.labelSmall, color = if (c.source == PriceSource.LOCAL) TextMuted else Ok,
                        )
                        if (c.offers.isNotEmpty()) PartOffers(c.offers)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("RECOMENDACIÓN", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                Text(f.recommendation, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (expanded) "Ocultar detalle" else "Ver detalle y causas", style = MaterialTheme.typography.labelMedium, color = Accent)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = Accent)
        }
    }
}

@Composable
private fun PartOffers(offers: List<cl.faro.diagnosis.PartOffer>) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text("REPUESTOS EN TIENDAS CHILENAS", style = MaterialTheme.typography.labelSmall, color = TextMuted)
        offers.forEach { o ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clickable(enabled = o.url.startsWith("https://")) {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(o.url))) }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(o.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOf(o.store, o.brand, if (o.partNumber.isNotBlank()) "N° ${o.partNumber}" else "").filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = TextMuted,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(CostEstimator.formatClp(o.priceClp), style = MaterialTheme.typography.bodyMedium, color = Accent, fontWeight = FontWeight.SemiBold)
                    Pill(if (o.verified) "Verificado" else "Por confirmar", if (o.verified) Ok else Warn)
                }
            }
        }
        Text(
            "Precios encontrados por búsqueda web; pueden cambiar. Toca una oferta para abrir la tienda.",
            style = MaterialTheme.typography.labelSmall, color = TextMuted, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

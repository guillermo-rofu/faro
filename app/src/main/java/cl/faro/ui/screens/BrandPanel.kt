package cl.faro.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.faro.brand.BrandCatalog
import cl.faro.brand.BrandLevel
import cl.faro.monitor.UiState
import cl.faro.ui.components.SectionCard
import cl.faro.ui.components.SkeletonText
import cl.faro.ui.components.rememberTabListState
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.InfoColor
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn

/** Datos propios de Mitsubishi (servicio 21 de fábrica), leídos con la base abierta OBDb. */
@Composable
fun BrandPanel(state: UiState) {
    val brand = state.brand ?: return
    LazyColumn(state = rememberTabListState(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            SectionCard(title = "Datos de fábrica de Mitsubishi") {
                Text(
                    "Además del estándar OBD2, Faro le pide a los computadores de tu auto datos que solo usan los escáneres de la marca: " +
                        "temperatura de la caja, presión del riel, kilometraje del tablero, giro de cada rueda y más. Solo lectura.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
                if (brand.exploring) {
                    Spacer(Modifier.height(10.dp))
                    Text("Buscando qué datos entrega tu auto…", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    SkeletonText(3)
                } else if (brand.supported.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Tu auto no respondió a los comandos de fábrica conocidos. Puede ser un modelo que aún no está en la base, o que use otro protocolo.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        brand.findings.forEach { f ->
            item {
                SectionCard(title = f.title) {
                    Text(
                        f.detail, style = MaterialTheme.typography.bodyMedium,
                        color = when (f.level) { BrandLevel.CRIT -> Crit; BrandLevel.WARN -> Warn; BrandLevel.INFO -> MaterialTheme.colorScheme.onSurface },
                    )
                }
            }
        }
        brand.grouped().forEach { (group, items) ->
            item {
                SectionCard(title = group) {
                    items.forEach { (sg, v) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(sg.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(sg.format(v), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Text(
                "Experimental: un mismo comando puede significar otra cosa en otro modelo; si un valor no tiene sentido, ignóralo. " + BrandCatalog.CREDIT,
                style = MaterialTheme.typography.bodySmall, color = InfoColor,
            )
        }
    }
}

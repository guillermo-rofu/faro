package cl.faro.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.ui.components.SectionCard
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.Warn

/** "Mis autos": cada auto con su ficha, km del tablero e historial. Faro cambia solo según el VIN conectado. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageCard(state: UiState) {
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val active = state.activeCar
    SectionCard(title = "Mis autos") {
        Text(
            "Al conectar el scanner, Faro abre el auto según su VIN. Si conectas uno nuevo, lo agrega sin tocar los demás.",
            style = MaterialTheme.typography.bodySmall, color = TextMuted,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.cars.sortedByDescending { it.lastSeen }.forEach { car ->
                FilterChip(
                    selected = car.id == state.activeCarId,
                    onClick = { if (car.id != state.activeCarId) MonitorManager.switchCar(car.id) },
                    label = { Text(car.title(), maxLines = 1) },
                )
            }
            AssistChip(onClick = { MonitorManager.addCar() }, label = { Text("+ Agregar") })
        }
        if (active != null && !active.isEmpty) {
            TextButton(onClick = { confirmDelete = true }) { Text("Eliminar este auto", color = Crit) }
        }
    }
    if (confirmDelete && active != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Eliminar ${active.title()}?") },
            text = { Text("Se borran su ficha, el kilometraje ingresado y su historial de salud en este teléfono. No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; MonitorManager.deleteCar(active.id) }) { Text("Eliminar", color = Crit) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }
}

/** El auto conectado no entregó su VIN: se pregunta cuál es en vez de usar la ficha de otro. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhichCarBanner(state: UiState) {
    if (!state.askWhichCar) return
    SectionCard(title = "¿Qué auto conectaste?") {
        Text(
            "Este auto no entregó su VIN. Elige cuál es para usar los rangos y el historial correctos.",
            style = MaterialTheme.typography.bodySmall, color = Warn,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.cars.filter { !it.isEmpty }.sortedByDescending { it.lastSeen }.forEach { car ->
                AssistChip(onClick = { MonitorManager.answerWhichCar(car.id) }, label = { Text(car.title(), maxLines = 1) })
            }
            AssistChip(onClick = { MonitorManager.answerWhichCar(null) }, label = { Text("Otro auto") })
        }
    }
}

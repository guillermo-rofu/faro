package cl.faro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.UiState
import cl.faro.ui.components.Hairline
import cl.faro.ui.components.IconBadge
import cl.faro.ui.components.ListRow
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Bg
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.scoreColor

/** "Mi auto": la ficha del auto activo y los ajustes, como pantalla propia (se abre desde la barra superior). */
@Composable
fun MyCarScreen(state: UiState, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver")
            }
            Column(Modifier.padding(start = 4.dp)) {
                Text("Mi auto", style = MaterialTheme.typography.headlineMedium)
                Text(state.activeCar?.title() ?: "Ficha y ajustes", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
        }
        Box(Modifier.weight(1f)) { VehicleScreen(state) }
    }
}

/** Selector de autos: cambiar de auto, agregar uno o abrir su ficha. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarPickerSheet(state: UiState, onDismiss: () -> Unit, onMyCar: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Surface1) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Tus autos", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            state.cars.sortedByDescending { it.lastSeen }.forEachIndexed { i, c ->
                if (i > 0) Hairline()
                val last = c.history.lastOrNull()
                ListRow(
                    title = c.title(),
                    subtitle = last?.let { "Nota ${it.score} · ${ago(it.timestamp)}" } ?: "Sin revisiones",
                    leading = { IconBadge(Icons.Rounded.DirectionsCar, if (last != null) scoreColor(last.score) else TextMuted) },
                    trailing = { if (c.id == state.activeCarId) Icon(Icons.Rounded.CheckCircle, contentDescription = "Activo", tint = Ok) },
                    onClick = { MonitorManager.switchCar(c.id); onDismiss() },
                    chevron = false,
                )
            }
            Spacer(Modifier.height(8.dp))
            Hairline()
            ListRow("Agregar otro auto", leading = { IconBadge(Icons.Rounded.Add, Accent) }, onClick = { MonitorManager.addCar(); onDismiss() }, chevron = false)
            ListRow("Ficha y ajustes del auto activo", leading = { IconBadge(Icons.Rounded.Tune, Accent) }, onClick = onMyCar)
        }
    }
}

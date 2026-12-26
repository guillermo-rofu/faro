package cl.faro.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.faro.ui.components.CarIllustration
import cl.faro.ui.components.FaroMark
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.Bg
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.TextMuted
import kotlinx.coroutines.launch

private const val PAGES = 3

/** Primer uso: qué es Faro, cómo se enchufa y por qué pedimos permisos. Se muestra una sola vez. */
@Composable
fun OnboardingScreen(onDone: () -> Unit, shareData: Boolean = false, onShareData: (Boolean) -> Unit = {}) {
    val pager = rememberPagerState { PAGES }
    val scope = rememberCoroutineScope()
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onDone() }
    val last = pager.currentPage == PAGES - 1

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            if (!last) TextButton(onClick = onDone) { Text("Saltar", color = TextMuted) }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
            when (page) {
                0 -> Page(
                    art = { FaroMark(Modifier.width(150.dp).height(92.dp)) },
                    title = "Tu auto, explicado en simple",
                    body = "Faro lee el computador de tu auto y te dice cómo está, qué conviene revisar y cuánto podría costar.",
                )
                1 -> Page(
                    art = { CarIllustration(null, Modifier.fillMaxWidth().height(130.dp)) },
                    title = "Enchufa y conecta",
                    body = "Enchufa el escáner bajo el volante, pon el contacto en ON y toca Conectar. En dos minutos tienes el resultado.",
                )
                else -> PermissionsPage(shareData, onShareData)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.Center) {
            repeat(PAGES) { i ->
                val selected = pager.currentPage == i
                val w by animateDpAsState(if (selected) 24.dp else 8.dp, label = "dot")
                val c by animateColorAsState(if (selected) Accent else Outline, label = "dotColor")
                Box(Modifier.padding(horizontal = 4.dp).width(w).height(8.dp).clip(CircleShape).background(c))
            }
        }
        Button(
            onClick = {
                if (last) askPermissions.launch(requiredPermissions())
                else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Accent),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text(if (last) "Permitir y empezar" else "Siguiente", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            if (last) TextButton(onClick = onDone) { Text("Ahora no", color = TextMuted) }
        }
    }
}

@Composable
private fun Page(art: @Composable () -> Unit, title: String, body: String) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        art()
        Spacer(Modifier.height(36.dp))
        Text(title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = TextMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PermissionsPage(shareData: Boolean, onShareData: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        Text("Antes de empezar", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))
        Text("Faro te pedirá dos permisos. Esto es para qué sirven:", style = MaterialTheme.typography.bodyLarge, color = TextMuted)
        Spacer(Modifier.height(24.dp))
        Reason(Icons.Rounded.Bluetooth, "Dispositivos cercanos", "Para hablar con el escáner por Bluetooth.")
        Reason(Icons.Rounded.Notifications, "Notificaciones", "Para avisarte si algo cambia mientras manejas.")
        Reason(Icons.Rounded.Lock, "Tus datos son tuyos", "Se quedan en tu teléfono, salvo que tú decidas compartirlos.")
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ayudar a mejorar Faro", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Enviar las revisiones sin datos personales (el VIN va cifrado) para que los diagnósticos aprendan de autos como el tuyo.",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted,
                )
            }
            androidx.compose.material3.Switch(checked = shareData, onCheckedChange = onShareData, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun Reason(icon: ImageVector, title: String, body: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Accent)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
        }
    }
}

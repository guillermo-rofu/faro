package cl.faro

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import android.content.res.Configuration
import androidx.compose.runtime.LaunchedEffect
import cl.faro.ui.theme.ThemeMode
import cl.faro.ui.theme.ThemeState
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cl.faro.monitor.MonitorManager
import cl.faro.monitor.MonitorService
import cl.faro.monitor.UiState
import cl.faro.ui.screens.ConnectSheet
import cl.faro.ui.screens.DiagnosisScreen
import cl.faro.ui.screens.HomeScreen
import cl.faro.ui.screens.LiveScreen
import cl.faro.ui.screens.PurchaseScreen
import cl.faro.ui.screens.VehicleScreen
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.FaroTheme
import cl.faro.ui.theme.Bg
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.TextMuted

class FaroApp : Application() {
    override fun onCreate() {
        super.onCreate()
        MonitorManager.init(this)
        ThemeState.mode = ThemeMode.of(MonitorManager.state.value.settings.theme)
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeState.systemDark =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        applySystemBars(ThemeState.palette.dark)
        setContent {
            // íconos de las barras del sistema claros u oscuros según el tema elegido en Faro (no el del teléfono)
            val dark = ThemeState.palette.dark
            LaunchedEffect(dark) { applySystemBars(dark) }
            FaroTheme { AppRoot() }
        }
    }

    private fun applySystemBars(dark: Boolean) {
        val t = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(t) else SystemBarStyle.light(t, t)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}

private data class Tab(val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("Salud", Icons.Rounded.Favorite),
    Tab("En vivo", Icons.Rounded.Speed),
    Tab("Diagnóstico", Icons.Rounded.Build),
    Tab("Compra", Icons.Rounded.ShoppingCart),
    Tab("Vehículo", Icons.Rounded.DirectionsCar),
)

fun stopMonitoring(context: Context, state: UiState) {
    if (state.simulated) MonitorManager.stop() else MonitorService.stop(context)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppRoot() {
    val state by MonitorManager.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showConnect by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    // cada pestaña recuerda hasta dónde bajaste aunque cambies de pestaña
    val tabStates = rememberSaveableStateHolder()
    // tocar la pestaña en la que ya estás te devuelve arriba
    var scrollTop by remember { mutableIntStateOf(0) }
    if (!state.settings.onboarded) {
        cl.faro.ui.screens.OnboardingScreen(onDone = { MonitorManager.updateSettings { it.copy(onboarded = true) } })
        return
    }
    // "atrás" en otra pestaña vuelve a Salud en vez de cerrar la app
    BackHandler(enabled = tab != 0 && !imeVisible) { tab = 0 }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            // mientras escribes, la barra inferior se esconde para dar espacio al teclado
            if (!imeVisible) NavigationBar(containerColor = Surface1) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { if (tab == i) scrollTop++ else tab = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Accent,
                            selectedTextColor = Accent,
                            indicatorColor = Accent.copy(alpha = 0.14f),
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(
            Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()
                // tocar fuera de un campo cierra el teclado
                .pointerInput(Unit) { detectTapGestures(onTap = { focus.clearFocus() }) },
        ) {
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(90)) }, label = "tab") { t ->
            tabStates.SaveableStateProvider(t) {
            androidx.compose.runtime.CompositionLocalProvider(cl.faro.ui.components.LocalScrollToTop provides scrollTop) {
            when (t) {
                0 -> HomeScreen(
                    state = state,
                    onConnect = { showConnect = true },
                    onStop = { stopMonitoring(context, state) },
                    onOpenDiagnosis = { tab = 2 },
                )
                1 -> LiveScreen(state, onConnect = { showConnect = true })
                2 -> DiagnosisScreen(state)
                3 -> PurchaseScreen(state, onConnect = { showConnect = true })
                else -> VehicleScreen(state)
            }
            }
            }
            }
        }
    }
    if (showConnect) ConnectSheet(onDismiss = { showConnect = false })
    if (cl.faro.ui.screens.MasterSession.open) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { cl.faro.ui.screens.MasterSession.open = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) { cl.faro.ui.screens.MasterScreen() }
    }
}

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
import cl.faro.ui.screens.PurchaseScreen
import cl.faro.ui.screens.VehicleScreen
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import cl.faro.monitor.Phase
import cl.faro.ui.components.FaroBottomBar
import cl.faro.ui.components.FaroTopBar
import cl.faro.ui.components.NavItem
import cl.faro.ui.screens.CarPickerSheet
import cl.faro.ui.screens.HistoryScreen
import cl.faro.ui.screens.MyCarScreen
import cl.faro.ui.screens.TechScreen
import cl.faro.ui.screens.TodayScreen
import cl.faro.ui.theme.Accent2
import cl.faro.ui.theme.Crit
import cl.faro.ui.theme.Ok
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
        // "Quitar animaciones" del teléfono (accesibilidad): sin barridos del faro ni conteos animados
        ThemeState.reduceMotion = runCatching {
            android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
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

private val navItems = listOf(
    NavItem("Hoy", Icons.Outlined.Explore, Icons.Rounded.Explore),
    NavItem("Historial", Icons.Outlined.History, Icons.Rounded.History),
    NavItem("Comprar", Icons.Outlined.FactCheck, Icons.Rounded.FactCheck),
    NavItem("Técnico", Icons.Outlined.Insights, Icons.Rounded.Insights),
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
    var showCars by rememberSaveable { mutableStateOf(false) }
    var showMyCar by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    // cada pestaña recuerda hasta dónde bajaste aunque cambies de pestaña
    val tabStates = rememberSaveableStateHolder()
    // tocar la pestaña en la que ya estás te devuelve arriba
    var scrollTop by remember { mutableIntStateOf(0) }
    if (!state.settings.onboarded) {
        cl.faro.ui.screens.OnboardingScreen(
            onDone = { MonitorManager.updateSettings { it.copy(onboarded = true) } },
            shareData = state.settings.shareData,
            onShareData = { v -> MonitorManager.updateSettings { it.copy(shareData = v) } },
        )
        return
    }
    // "atrás" en otra pestaña vuelve a Hoy en vez de cerrar la app
    BackHandler(enabled = tab != 0 && !imeVisible) { tab = 0 }

    val (statusText, statusColor) = when (state.phase) {
        Phase.IDLE -> (state.history.lastOrNull()?.let { "Última revisión " + cl.faro.ui.screens.ago(it.timestamp) } ?: "Sin conectar") to TextMuted
        Phase.CONNECTING -> "Conectando…" to Accent2
        Phase.MONITORING -> (if (state.simulated) "Demostración en vivo" else "En vivo") to Ok
        Phase.ERROR -> "Se cortó la conexión" to Crit
    }

    Scaffold(
        containerColor = Bg,
        topBar = {
            Box(Modifier.windowInsetsPadding(WindowInsets.statusBars)) {
                FaroTopBar(
                    carName = state.activeCar?.title() ?: "Mi auto",
                    status = statusText, statusColor = statusColor,
                    onCar = { showCars = true }, onSettings = { showMyCar = true },
                )
            }
        },
        bottomBar = {
            // mientras escribes, la barra inferior se esconde para dar espacio al teclado
            if (!imeVisible) Box(Modifier.windowInsetsPadding(WindowInsets.navigationBars).background(Surface1)) {
                FaroBottomBar(navItems, tab, onSelect = { i -> if (tab == i) scrollTop++ else tab = i })
            }
        },
    ) { padding ->
        Box(
            Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()
                // tocar fuera de un campo cierra el teclado
                .pointerInput(Unit) { detectTapGestures(onTap = { focus.clearFocus() }) },
        ) {
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(100)) }, label = "tab") { t ->
                tabStates.SaveableStateProvider(t) {
                    androidx.compose.runtime.CompositionLocalProvider(cl.faro.ui.components.LocalScrollToTop provides scrollTop) {
                        when (t) {
                            0 -> TodayScreen(
                                state = state,
                                onConnect = { showConnect = true },
                                onStop = { stopMonitoring(context, state) },
                                onOpenTech = { tab = 3 },
                                onOpenHistory = { tab = 1 },
                            )
                            1 -> HistoryScreen(state)
                            2 -> PurchaseScreen(state, onConnect = { showConnect = true })
                            else -> TechScreen(state, onConnect = { showConnect = true })
                        }
                    }
                }
            }
        }
    }
    if (showConnect) ConnectSheet(onDismiss = { showConnect = false })
    if (showCars) CarPickerSheet(state, onDismiss = { showCars = false }, onMyCar = { showCars = false; showMyCar = true })
    if (showMyCar) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { showMyCar = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) { MyCarScreen(state, onBack = { showMyCar = false }) }
    }
    if (cl.faro.ui.screens.MasterSession.open) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { cl.faro.ui.screens.MasterSession.open = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) { cl.faro.ui.screens.MasterScreen() }
    }
}

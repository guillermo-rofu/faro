package cl.faro.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import cl.faro.data.AppSettings
import cl.faro.data.CarRecord
import cl.faro.data.HealthRecord
import cl.faro.diagnosis.AnalysisInput
import cl.faro.diagnosis.DiagnosisEngine
import cl.faro.diagnosis.Sample
import cl.faro.monitor.Phase
import cl.faro.monitor.ScanSteps
import cl.faro.monitor.StepStatus
import cl.faro.monitor.UiState
import cl.faro.obd.Elm327
import cl.faro.obd.Sensor
import cl.faro.obd.SimulatedTransport
import cl.faro.obd.SimulatedTransport.Scenario
import cl.faro.ui.components.FaroBottomBar
import cl.faro.ui.components.FaroTopBar
import cl.faro.ui.components.NavItem
import cl.faro.ui.screens.HistoryScreen
import cl.faro.ui.screens.TechScreen
import cl.faro.ui.screens.TodayScreen
import cl.faro.ui.theme.Bg
import cl.faro.ui.theme.FaroTheme
import cl.faro.ui.theme.Ok
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.ThemeMode
import cl.faro.ui.theme.ThemeState
import cl.faro.vehicle.RangeProfileFactory
import cl.faro.vehicle.VinDecoder
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Dibuja las pantallas principales con datos realistas (el simulador de Faro corriendo un escenario)
 * y guarda una imagen por pantalla y tema en app/build/screens. GitHub las publica en la rama "screens".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ScreensShotTest {

    private val nav = listOf(
        NavItem("Hoy", Icons.Outlined.Explore, Icons.Rounded.Explore),
        NavItem("Historial", Icons.Outlined.History, Icons.Rounded.History),
        NavItem("Comprar", Icons.Outlined.FactCheck, Icons.Rounded.FactCheck),
        NavItem("Técnico", Icons.Outlined.Insights, Icons.Rounded.Insights),
    )

    /** Corre un escenario del simulador ~8 minutos (tiempo virtual) y arma el estado de la app con su resultado. */
    private fun demo(sc: Scenario, phase: Phase = Phase.MONITORING): UiState = runBlocking {
        var now = 1_766_000_000_000L
        val t = SimulatedTransport(sc, timeScale = 6.0, clock = { now }, latencyMs = 0)
        t.connect()
        val elm = Elm327(t)
        elm.initialize()
        val pids = elm.supportedPids()
        val sensors = Sensor.entries.filter { it.pid > 0 && it.pid in pids }
        val vin = elm.readVin()!!
        val profile = VinDecoder.toProfile(VinDecoder.decode(vin, 2026), null).copy(model = "Accent", year = 2014)
        val ranges = RangeProfileFactory.build(profile)
        val stored = elm.readStoredDtcs()
        val pending = elm.readPendingDtcs()
        val monitor = elm.readMonitorStatus()
        val latest = mutableMapOf<Sensor, Double>()
        val samples = mutableListOf<Sample>()
        repeat(500) { cycle ->
            val list = if (cycle % 8 == 0) sensors + Sensor.BATTERY_VOLTAGE else sensors.filter { it.fast }
            for (s in list) { elm.readSensor(s)?.let { latest[s] = it }; now += 60 }
            samples += Sample(now, latest.toMap())
        }
        val analysis = DiagnosisEngine.analyze(AnalysisInput(samples, stored, pending, monitor, profile, ranges), now, 2026)
        val day = 86_400_000L
        val history = listOf(96, 95, 93, 90, 86, analysis.health.score).mapIndexed { i, s ->
            HealthRecord(now - (5 - i) * 9 * day, s, "", if (i == 5) analysis.nextRepair?.finding?.title else null, km = 141_200 + i * 610, upload = if (i % 2 == 0) "ok" else "")
        }
        val car = CarRecord("a", profile, history = history, lastSeen = now)
        val montero = CarRecord(
            "b", VinDecoder.toProfile(VinDecoder.decode("MMBGUKS10FH001234", 2026), null).copy(make = "Mitsubishi", model = "Montero", year = 2015),
            history = listOf(HealthRecord(now - 2 * day, 71, "", null, km = 182_340)), lastSeen = now - 2 * day,
        )
        UiState(
            phase = phase, profile = profile, ranges = ranges, live = latest, supported = sensors + Sensor.BATTERY_VOLTAGE,
            analysis = if (phase == Phase.MONITORING) analysis else null, storedDtcs = stored, pendingDtcs = pending,
            history = history, cars = listOf(car, montero), activeCarId = "a", settings = AppSettings(onboarded = true),
            adapterName = "OBDLink MX+", adapterFast = true, readsPerSecond = 38, protocol = "ISO 15765-4 CAN (11 bit, 500 kbaud)",
            scanSteps = ScanSteps.initial().map { it.copy(status = StepStatus.DONE) },
        )
    }

    private fun shot(name: String, tab: Int, state: UiState, content: @Composable () -> Unit) {
        for (dark in listOf(true, false)) {
            ThemeState.mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
            ThemeState.reduceMotion = true          // dial y conteos quietos: la captura es estable
            captureRoboImage("build/screens/$name-${if (dark) "noche" else "dia"}.png") {
                FaroTheme {
                    Column(Modifier.fillMaxSize().background(Bg)) {
                        FaroTopBar(state.activeCar?.title() ?: "Mi auto", if (state.phase == Phase.MONITORING) "En vivo" else "Última revisión hace 9 días",
                            if (state.phase == Phase.MONITORING) Ok else TextMuted, {}, {})
                        Box(Modifier.weight(1f)) { content() }
                        FaroBottomBar(nav, tab, {})
                    }
                }
            }
        }
    }

    @Test fun hoyConResultado() {
        val s = demo(Scenario.VACUUM_LEAK)
        shot("01-hoy-resultado", 0, s) { TodayScreen(s, {}, {}, {}, {}) }
    }

    @Test fun hoySano() {
        val s = demo(Scenario.HEALTHY)
        shot("02-hoy-sano", 0, s) { TodayScreen(s, {}, {}, {}, {}) }
    }

    @Test fun hoySinConectar() {
        val s = demo(Scenario.HEALTHY, Phase.IDLE)
        shot("03-hoy-sin-conectar", 0, s) { TodayScreen(s, {}, {}, {}, {}) }
    }

    @Test fun hoyPrimeraVez() {
        val s = UiState(settings = AppSettings(onboarded = true))
        shot("04-hoy-primera-vez", 0, s) { TodayScreen(s, {}, {}, {}, {}) }
    }

    @Test fun historial() {
        val s = demo(Scenario.MISFIRE, Phase.IDLE)
        shot("05-historial", 1, s) { HistoryScreen(s) }
    }

    @Test fun tecnico() {
        val s = demo(Scenario.MISFIRE)
        shot("06-tecnico-diagnostico", 3, s) { TechScreen(s, {}) }
    }

    @Test fun sensores() {
        val s = demo(Scenario.MISFIRE)
        shot("07-tecnico-sensores", 3, s) { TechScreen(s, {}, initialSection = 1) }
    }

    @Test fun comprar() {
        val s = demo(Scenario.CATALYST)
        shot("08-comprar", 2, s) { cl.faro.ui.screens.PurchaseScreen(s, onConnect = {}) }
    }

    @Test fun miAuto() {
        val s = demo(Scenario.HEALTHY, Phase.IDLE)
        for (dark in listOf(true, false)) {
            ThemeState.mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
            ThemeState.reduceMotion = true
            captureRoboImage("build/screens/09-mi-auto-${if (dark) "noche" else "dia"}.png") { FaroTheme { cl.faro.ui.screens.MyCarScreen(s, onBack = {}) } }
        }
    }

    @Test fun bienvenida() {
        for (dark in listOf(true, false)) {
            ThemeState.mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
            ThemeState.reduceMotion = true
            captureRoboImage("build/screens/10-bienvenida-${if (dark) "noche" else "dia"}.png") { FaroTheme { cl.faro.ui.screens.OnboardingScreen(onDone = {}) } }
        }
    }
}

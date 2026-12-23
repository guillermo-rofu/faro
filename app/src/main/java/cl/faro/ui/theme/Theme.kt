package cl.faro.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.Severity
import cl.faro.vehicle.RangeStatus

/**
 * Paletas de Faro. Los colores se leen desde [ThemeState], así que cambiar el tema en Configuración
 * repinta toda la app al instante (también lo que se dibuja a mano en Canvas).
 * Los colores de estado (verde, ámbar, rojo) cumplen contraste ≥ 4,5:1 sobre su fondo.
 */
data class FaroPalette(
    val dark: Boolean,
    val bg: Color, val surface1: Color, val surface2: Color, val outline: Color,
    val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color, val accent2: Color, val accentSoft: Color,
    val beam: Color,
    val ok: Color, val warn: Color, val crit: Color, val info: Color,
    // ilustración del auto
    val carBody: Color, val carEdge: Color, val carGlass: Color, val carRim: Color,
)

/** "Costa" (claro): arena, navy y el rojo de los faros. */
val Costa = FaroPalette(
    dark = false,
    bg = Color(0xFFF5F3EE), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFEFEBE3), outline = Color(0xFFE2DED4),
    text = Color(0xFF14202E), muted = Color(0xFF5E6B78),
    accent = Color(0xFF0B3D91), onAccent = Color(0xFFFFFFFF), accent2 = Color(0xFF2C63C4), accentSoft = Color(0xFFDCE6F7),
    beam = Color(0xFFE63946),
    ok = Color(0xFF16804F), warn = Color(0xFF9A6200), crit = Color(0xFFC62839), info = Color(0xFF5F6B7A),
    carBody = Color(0xFFFFFFFF), carEdge = Color(0xFFC9C3B6), carGlass = Color(0xFF1E2A3A), carRim = Color(0xFF8A94A0),
)

/** "Océano" (oscuro): azul profundo con el mismo rojo de faro en el logo, para que la marca no cambie con el tema. */
val Oceano = FaroPalette(
    dark = true,
    bg = Color(0xFF0A1628), surface1 = Color(0xFF11223A), surface2 = Color(0xFF18304F), outline = Color(0xFF1F3654),
    text = Color(0xFFEAF1F8), muted = Color(0xFF8DA2BA),
    accent = Color(0xFF3BA4FF), onAccent = Color(0xFF06111F), accent2 = Color(0xFF7CC4FF), accentSoft = Color(0xFF173A63),
    beam = Color(0xFFE63946),
    ok = Color(0xFF3DDC97), warn = Color(0xFFFFB020), crit = Color(0xFFFF5C6C), info = Color(0xFF8DA2BA),
    carBody = Color(0xFF1C2F4A), carEdge = Color(0xFF2C4566), carGlass = Color(0xFF07101D), carRim = Color(0xFF4C6585),
)

enum class ThemeMode(val code: String, val label: String) {
    AUTO("auto", "Automático"), LIGHT("light", "Claro"), DARK("dark", "Oscuro");

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/** Estado global del tema: Compose redibuja todo lo que lee estos colores cuando cambian. */
object ThemeState {
    var mode by mutableStateOf(ThemeMode.AUTO)
    /** Modo oscuro del teléfono; lo actualiza MainActivity (Android recrea la pantalla al cambiarlo). */
    var systemDark by mutableStateOf(false)
    val palette: FaroPalette get() = when (mode) {
        ThemeMode.LIGHT -> Costa
        ThemeMode.DARK -> Oceano
        ThemeMode.AUTO -> if (systemDark) Oceano else Costa
    }
}

val Bg: Color get() = ThemeState.palette.bg
val Surface1: Color get() = ThemeState.palette.surface1
val Surface2: Color get() = ThemeState.palette.surface2
val Outline: Color get() = ThemeState.palette.outline
val TextPrimary: Color get() = ThemeState.palette.text
val TextMuted: Color get() = ThemeState.palette.muted
val Accent: Color get() = ThemeState.palette.accent
val Accent2: Color get() = ThemeState.palette.accent2
val Beam: Color get() = ThemeState.palette.beam          // rojo faro: SOLO en el logo
val Ok: Color get() = ThemeState.palette.ok
val Warn: Color get() = ThemeState.palette.warn
val Crit: Color get() = ThemeState.palette.crit
val InfoColor: Color get() = ThemeState.palette.info

private fun schemeOf(p: FaroPalette) = (if (p.dark) darkColorScheme() else lightColorScheme()).copy(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentSoft,
    onPrimaryContainer = if (p.dark) p.text else p.accent,
    secondary = p.accent2,
    secondaryContainer = p.accentSoft,
    onSecondaryContainer = if (p.dark) p.text else p.accent,
    background = p.bg,
    onBackground = p.text,
    surface = p.surface1,
    onSurface = p.text,
    surfaceVariant = p.surface2,
    onSurfaceVariant = p.muted,
    surfaceContainer = p.surface1,
    surfaceContainerLow = p.surface1,
    surfaceContainerHigh = p.surface2,
    surfaceContainerHighest = p.surface2,
    outline = p.outline,
    error = p.crit,
)

private val base = Typography()
private val typography = base.copy(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
    // textos de lectura un poco más grandes y aireados: el relato tiene que leerse sin esfuerzo
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 30.sp),
    bodyLarge = base.bodyLarge.copy(fontSize = 17.sp, lineHeight = 25.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
)

@Composable
fun FaroTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = schemeOf(ThemeState.palette), typography = typography, content = content)
}

fun severityColor(s: Severity): Color = when (s) {
    Severity.INFO -> InfoColor
    Severity.WATCH -> Accent2
    Severity.WARNING -> Warn
    Severity.CRITICAL -> Crit
}

fun statusColor(s: RangeStatus): Color = when (s) {
    RangeStatus.OK -> Ok
    RangeStatus.WARN -> Warn
    RangeStatus.CRIT -> Crit
    RangeStatus.UNKNOWN -> InfoColor
}

fun scoreColor(score: Int?): Color = when {
    score == null -> InfoColor
    score >= 90 -> Ok
    score >= 75 -> Accent
    score >= 55 -> Warn
    else -> Crit
}

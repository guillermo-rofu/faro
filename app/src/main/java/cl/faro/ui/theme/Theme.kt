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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cl.faro.R
import cl.faro.diagnosis.Severity
import cl.faro.vehicle.RangeStatus

/**
 * Sistema de diseño de Faro.
 *
 * Concepto: un faro en la costa. De noche, mar azul profundo y una luz cálida que guía (el acento es esa luz,
 * marfil cálido, no un azul genérico). De día, papel frío y el azul marino de la marca. El rojo, el ámbar y el
 * verde se reservan para el estado del auto, como en el tablero: nunca decoran.
 * Los colores se leen desde [ThemeState]: cambiar el tema repinta todo al instante (también lo dibujado en Canvas).
 */
data class FaroPalette(
    val dark: Boolean,
    val bg: Color, val surface1: Color, val surface2: Color, val outline: Color,
    val text: Color, val muted: Color,
    /** Acción principal (botones, selección). */
    val accent: Color, val onAccent: Color,
    /** Enlaces e información secundaria. */
    val accent2: Color, val accentSoft: Color,
    /** La luz del faro: el haz del dial y los destellos de marca. */
    val beam: Color,
    val ok: Color, val warn: Color, val crit: Color, val info: Color,
    // ilustración del auto
    val carBody: Color, val carEdge: Color, val carGlass: Color, val carRim: Color,
)

/** "Noche": mar azul profundo y luz de faro marfil. */
val Noche = FaroPalette(
    dark = true,
    bg = Color(0xFF07101D), surface1 = Color(0xFF0E1A2D), surface2 = Color(0xFF15243B), outline = Color(0xFF1F3150),
    text = Color(0xFFEEF2F8), muted = Color(0xFF8C9DB6),
    accent = Color(0xFFF3E7C8), onAccent = Color(0xFF0A1424),
    accent2 = Color(0xFF8DB8FF), accentSoft = Color(0xFF1A2A44),
    beam = Color(0xFFFFE3A3),
    ok = Color(0xFF52D6A2), warn = Color(0xFFFFB547), crit = Color(0xFFFF6B6B), info = Color(0xFF8C9DB6),
    carBody = Color(0xFF16263F), carEdge = Color(0xFF2A4064), carGlass = Color(0xFF050B15), carRim = Color(0xFF4A6286),
)

/** "Día": papel frío, azul marino de la marca. */
val Dia = FaroPalette(
    dark = false,
    bg = Color(0xFFF2F4F8), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFE8ECF3), outline = Color(0xFFD7DDE7),
    text = Color(0xFF0A1830), muted = Color(0xFF55647A),
    accent = Color(0xFF0B3D91), onAccent = Color(0xFFFFFFFF),
    accent2 = Color(0xFF2759B8), accentSoft = Color(0xFFDDE6F6),
    beam = Color(0xFFE8A93A),
    ok = Color(0xFF0E8A5E), warn = Color(0xFFA86100), crit = Color(0xFFC72A3B), info = Color(0xFF55647A),
    carBody = Color(0xFFFFFFFF), carEdge = Color(0xFFC3CBD8), carGlass = Color(0xFF15233A), carRim = Color(0xFF7D8899),
)

/** "Sol" (alto contraste): fondo blanco puro, texto negro y colores más saturados, para leer dentro del auto a pleno sol. */
val Sol = FaroPalette(
    dark = false,
    bg = Color(0xFFFFFFFF), surface1 = Color(0xFFFFFFFF), surface2 = Color(0xFFF0F0F0), outline = Color(0xFF8A8A8A),
    text = Color(0xFF000000), muted = Color(0xFF2E3640),
    accent = Color(0xFF00307A), onAccent = Color(0xFFFFFFFF), accent2 = Color(0xFF0047B3), accentSoft = Color(0xFFD6E2F5),
    beam = Color(0xFFB87300),
    ok = Color(0xFF00663A), warn = Color(0xFF7A4A00), crit = Color(0xFFB00020), info = Color(0xFF2E3640),
    carBody = Color(0xFFFFFFFF), carEdge = Color(0xFF3A3A3A), carGlass = Color(0xFF101820), carRim = Color(0xFF3A3A3A),
)

enum class ThemeMode(val code: String, val label: String) {
    AUTO("auto", "Automático"), LIGHT("light", "Día"), DARK("dark", "Noche"), SUN("sun", "Sol (alto contraste)");

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/** Estado global del tema: Compose redibuja todo lo que lee estos colores cuando cambian. */
object ThemeState {
    var mode by mutableStateOf(ThemeMode.AUTO)
    /** Modo oscuro del teléfono; lo actualiza MainActivity (Android recrea la pantalla al cambiarlo). */
    var systemDark by mutableStateOf(true)
    /** Animaciones reducidas (accesibilidad del teléfono): sin barridos ni conteos animados. */
    var reduceMotion by mutableStateOf(false)
    val palette: FaroPalette get() = when (mode) {
        ThemeMode.LIGHT -> Dia
        ThemeMode.DARK -> Noche
        ThemeMode.SUN -> Sol
        ThemeMode.AUTO -> if (systemDark) Noche else Dia
    }
}

val Bg: Color get() = ThemeState.palette.bg
val Surface1: Color get() = ThemeState.palette.surface1
val Surface2: Color get() = ThemeState.palette.surface2
val Outline: Color get() = ThemeState.palette.outline
val TextPrimary: Color get() = ThemeState.palette.text
val TextMuted: Color get() = ThemeState.palette.muted
val Accent: Color get() = ThemeState.palette.accent
val OnAccent: Color get() = ThemeState.palette.onAccent
val Accent2: Color get() = ThemeState.palette.accent2
val AccentSoft: Color get() = ThemeState.palette.accentSoft
val Beam: Color get() = ThemeState.palette.beam
val Ok: Color get() = ThemeState.palette.ok
val Warn: Color get() = ThemeState.palette.warn
val Crit: Color get() = ThemeState.palette.crit
val InfoColor: Color get() = ThemeState.palette.info

// ------------------------------------------------------------------------------------------------ tipografía
/** Archivo (Omnibus-Type, licencia OFL): la misma familia de los sitios web de Faro. */
val Archivo = FontFamily(
    Font(R.font.archivo_regular, FontWeight.Normal),
    Font(R.font.archivo_medium, FontWeight.Medium),
    Font(R.font.archivo_semibold, FontWeight.SemiBold),
    Font(R.font.archivo_bold, FontWeight.Bold),
)

/** Archivo Expanded: títulos y cifras grandes. El ancho extra es la voz de la marca. */
val ArchivoExpanded = FontFamily(
    Font(R.font.archivo_expanded_bold, FontWeight.Bold),
    Font(R.font.archivo_expanded_extrabold, FontWeight.ExtraBold),
)

/** Archivo SemiCondensed: datos técnicos densos (sensores, códigos), con cifras tabulares. */
val ArchivoData = FontFamily(
    Font(R.font.archivo_semicondensed_medium, FontWeight.Medium),
    Font(R.font.archivo_semicondensed_semibold, FontWeight.SemiBold),
)

/** Estilos fuera de la escala de Material. */
object FaroType {
    /** La nota del auto dentro del dial. */
    val score = TextStyle(fontFamily = ArchivoExpanded, fontWeight = FontWeight.ExtraBold, fontSize = 64.sp, lineHeight = 64.sp, letterSpacing = (-2).sp, fontFeatureSettings = "tnum")
    /** Cifras grandes (costos, kilómetros) en tarjetas. */
    val figure = TextStyle(fontFamily = ArchivoExpanded, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp, fontFeatureSettings = "tnum")
    /** Valor de un sensor. */
    val data = TextStyle(fontFamily = ArchivoData, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 26.sp, fontFeatureSettings = "tnum")
    val dataSmall = TextStyle(fontFamily = ArchivoData, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum")
    /** Códigos de falla y direcciones: técnicos, pero legibles. */
    val code = TextStyle(fontFamily = ArchivoData, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.4.sp, fontFeatureSettings = "tnum")
}

private val base = Typography()
private fun TextStyle.archivo(w: FontWeight) = copy(fontFamily = Archivo, fontWeight = w)
private fun TextStyle.expanded(w: FontWeight = FontWeight.Bold) = copy(fontFamily = ArchivoExpanded, fontWeight = w)

/** Escala de tipos (1,2 de proporción, interlineado amplio para leer sin esfuerzo). */
private val typography = Typography(
    displayLarge = base.displayLarge.expanded(FontWeight.ExtraBold).copy(fontSize = 52.sp, lineHeight = 56.sp, letterSpacing = (-1.5).sp),
    displayMedium = base.displayMedium.expanded(FontWeight.ExtraBold).copy(fontSize = 40.sp, lineHeight = 46.sp, letterSpacing = (-1).sp),
    displaySmall = base.displaySmall.expanded().copy(fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.6).sp),
    headlineLarge = base.headlineLarge.expanded().copy(fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.5).sp),
    headlineMedium = base.headlineMedium.expanded().copy(fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.4).sp),
    headlineSmall = base.headlineSmall.expanded().copy(fontSize = 20.sp, lineHeight = 27.sp, letterSpacing = (-0.2).sp),
    titleLarge = base.titleLarge.archivo(FontWeight.SemiBold).copy(fontSize = 19.sp, lineHeight = 25.sp),
    titleMedium = base.titleMedium.archivo(FontWeight.SemiBold).copy(fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.archivo(FontWeight.SemiBold).copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = base.bodyLarge.archivo(FontWeight.Normal).copy(fontSize = 17.sp, lineHeight = 26.sp, letterSpacing = 0.sp),
    bodyMedium = base.bodyMedium.archivo(FontWeight.Normal).copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    bodySmall = base.bodySmall.archivo(FontWeight.Normal).copy(fontSize = 13.5.sp, lineHeight = 19.sp, letterSpacing = 0.sp),
    labelLarge = base.labelLarge.archivo(FontWeight.SemiBold).copy(fontSize = 15.sp, letterSpacing = 0.1.sp),
    labelMedium = base.labelMedium.archivo(FontWeight.Medium).copy(fontSize = 13.sp, letterSpacing = 0.1.sp),
    labelSmall = base.labelSmall.archivo(FontWeight.Medium).copy(fontSize = 12.sp, letterSpacing = 0.2.sp),
)

private fun schemeOf(p: FaroPalette) = (if (p.dark) darkColorScheme() else lightColorScheme()).copy(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentSoft,
    onPrimaryContainer = p.text,
    secondary = p.accent2,
    onSecondary = p.onAccent,
    secondaryContainer = p.accentSoft,
    onSecondaryContainer = p.text,
    tertiary = p.beam,
    background = p.bg,
    onBackground = p.text,
    surface = p.surface1,
    onSurface = p.text,
    surfaceVariant = p.surface2,
    onSurfaceVariant = p.muted,
    surfaceContainerLowest = p.bg,
    surfaceContainer = p.surface1,
    surfaceContainerLow = p.surface1,
    surfaceContainerHigh = p.surface2,
    surfaceContainerHighest = p.surface2,
    outline = p.outline,
    outlineVariant = p.outline,
    error = p.crit,
)

@Composable
fun FaroTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = schemeOf(ThemeState.palette), typography = typography) {
        // el color de texto por defecto es el del tema en TODAS las pantallas (también en las que se abren encima)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides ThemeState.palette.text, content = content)
    }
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
    score >= 85 -> Ok
    score >= 60 -> Warn
    else -> Crit
}

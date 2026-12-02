package cl.faro.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.Severity
import cl.faro.vehicle.RangeStatus

val Bg = Color(0xFF0B0F14)
val Surface1 = Color(0xFF131A22)
val Surface2 = Color(0xFF1B2531)
val Outline = Color(0xFF263241)
val TextPrimary = Color(0xFFE8EEF4)
val TextMuted = Color(0xFF8C9BAB)
val Accent = Color(0xFF2EE6C5)
val Accent2 = Color(0xFF4DA3FF)
val Ok = Color(0xFF34D399)
val Warn = Color(0xFFFFB020)
val Crit = Color(0xFFFF4D5E)
val InfoColor = Color(0xFF7C8DA0)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00201A),
    secondary = Accent2,
    background = Bg,
    onBackground = TextPrimary,
    surface = Surface1,
    onSurface = TextPrimary,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextMuted,
    surfaceContainer = Surface1,
    surfaceContainerHigh = Surface2,
    outline = Outline,
    error = Crit,
)

private val base = Typography()
private val typography = base.copy(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
)

@Composable
fun FaroTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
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

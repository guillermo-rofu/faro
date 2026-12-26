package cl.faro.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cl.faro.ui.theme.Accent
import cl.faro.ui.theme.AccentSoft
import cl.faro.ui.theme.Beam
import cl.faro.ui.theme.FaroType
import cl.faro.ui.theme.OnAccent
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.Surface2
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.TextPrimary
import cl.faro.ui.theme.ThemeState

// ================================================================================================ dial-faro
private const val DIAL_START = 135f      // el arco abre hacia abajo, como un velocímetro
private const val DIAL_SWEEP = 270f

/**
 * El dial-faro: la pieza protagonista de Faro.
 * - Leyendo el auto: un haz de luz lo recorre como el de un faro.
 * - Con resultado: el arco se llena hasta la nota con el color del estado y el número cuenta hasta ella.
 */
@Composable
fun LighthouseDial(
    score: Int?,
    color: Color,
    scanning: Boolean,
    caption: String,
    modifier: Modifier = Modifier,
    size: Dp = 248.dp,
) {
    val reduce = ThemeState.reduceMotion
    val fill = remember { Animatable(0f) }
    LaunchedEffect(score) {
        val target = (score ?: 0) / 100f
        if (reduce) fill.snapTo(target) else fill.animateTo(target, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessVeryLow))
    }
    val shown = (fill.value * 100).toInt().coerceIn(0, 100)
    val arcColor by animateColorAsState(color, tween(600), label = "dialColor")
    // el haz solo gira mientras lee (y si el teléfono no pidió quitar animaciones)
    val beamAngle = if (scanning && !reduce) {
        rememberInfiniteTransition(label = "beam").animateFloat(
            0f, 360f, infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart), label = "beamAngle",
        ).value
    } else 0f
    val glow by animateFloatAsState(if (scanning) 1f else 0f, tween(500), label = "glow")
    val track = Surface2
    val tick = Outline
    val beam = Beam

    Box(
        modifier
            // el arco abre hacia abajo: el último 15% del cuadrado queda vacío, así que se ocupa menos alto
            .layout { m, c -> val p = m.measure(c); layout(p.width, (p.height * 0.86f).toInt()) { p.place(0, 0) } }
            .size(size)
            .semantics { contentDescription = if (score != null) "Salud del auto: $score de 100. $caption" else caption },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = this.size.minDimension * 0.06f
            val inset = stroke / 2 + this.size.minDimension * 0.04f
            val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            // halo del haz mientras lee
            if (glow > 0f) drawCircle(
                Brush.radialGradient(listOf(beam.copy(alpha = 0.16f * glow), Color.Transparent)),
                radius = this.size.minDimension / 2,
            )
            // marcas cada 10 puntos
            val r = this.size.minDimension / 2
            for (i in 0..10) {
                val a = Math.toRadians((DIAL_START + DIAL_SWEEP * i / 10f).toDouble())
                val r1 = r - inset * 0.25f
                val r2 = r1 - this.size.minDimension * (if (i % 5 == 0) 0.035f else 0.02f)
                drawLine(
                    tick, Offset(center.x + (r1 * Math.cos(a)).toFloat(), center.y + (r1 * Math.sin(a)).toFloat()),
                    Offset(center.x + (r2 * Math.cos(a)).toFloat(), center.y + (r2 * Math.sin(a)).toFloat()),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                )
            }
            drawArc(track, DIAL_START, DIAL_SWEEP, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            // el degradado se rota junto con el arco para que no haya un corte de color en las 3 en punto
            if (fill.value > 0.005f) rotate(DIAL_START) {
                drawArc(
                    Brush.sweepGradient(0f to arcColor.copy(alpha = 0.55f), DIAL_SWEEP / 360f to arcColor, 1f to arcColor, center = center),
                    0f, DIAL_SWEEP * fill.value, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            // el haz del faro
            if (glow > 0f && !reduce) rotate(beamAngle) {
                drawArc(
                    Brush.sweepGradient(
                        0f to Color.Transparent, 0.08f to beam.copy(alpha = 0.32f * glow), 0.11f to beam.copy(alpha = 0.05f * glow), 0.12f to Color.Transparent,
                        center = center,
                    ),
                    0f, 360f, true, Offset.Zero, this.size,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (score == null) FaroMark(Modifier.width(size * 0.34f).height(size * 0.21f), color = TextMuted)
            else Text("$shown", style = FaroType.score, color = TextPrimary)
            Spacer(Modifier.height(4.dp))
            Text(
                caption, style = MaterialTheme.typography.labelLarge, color = if (score == null) TextMuted else arcColor,
                textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.width(size * 0.62f),
            )
        }
    }
}

// ================================================================================================ botones
enum class FaroButtonStyle { PRIMARY, SECONDARY, QUIET }

/** Botón de Faro: grande (56 dp), con una leve contracción al tocarlo. */
@Composable
fun FaroButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: FaroButtonStyle = FaroButtonStyle.PRIMARY,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && !ThemeState.reduceMotion) 0.97f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "press")
    val (bg, fg, border) = when (style) {
        FaroButtonStyle.PRIMARY -> Triple(Accent, OnAccent, Color.Transparent)
        FaroButtonStyle.SECONDARY -> Triple(Surface1, TextPrimary, Outline)
        FaroButtonStyle.QUIET -> Triple(Color.Transparent, TextPrimary, Color.Transparent)
    }
    Row(
        modifier
            .scale(scale)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.4f))
            .border(1.dp, border, RoundedCornerShape(18.dp))
            .clickable(source, ripple(), enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) fg else fg.copy(alpha = 0.6f))
    }
}

// ================================================================================================ estructura
/** Encabezado de un grupo de contenido (sin tarjeta): título, bajada opcional y una acción a la derecha. */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 2.dp))
        }
        if (action != null && onAction != null) Text(
            action, style = MaterialTheme.typography.labelLarge, color = Accent,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onAction).padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

/** Fila de lista: lo que va a la izquierda (ícono, punto de color), título, bajada y lo que va a la derecha. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    chevron: Boolean = onClick != null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextMuted, modifier = Modifier.padding(top = 2.dp))
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
        if (chevron) Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = TextMuted, modifier = Modifier.padding(start = 4.dp))
    }
}

/** Ícono dentro de un cuadrado suave, para encabezar filas. */
@Composable
fun IconBadge(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** Línea divisoria fina (entre filas de una lista). */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Outline.copy(alpha = 0.6f)))
}

// ================================================================================================ barra superior
/** Barra superior: el auto activo (toca para cambiarlo) y el acceso a "Mi auto". */
@Composable
fun FaroTopBar(carName: String, status: String, statusColor: Color, onCar: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = onCar).padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(carName, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Cambiar de auto", tint = TextMuted)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
                Spacer(Modifier.width(6.dp))
                Text(status, style = MaterialTheme.typography.labelMedium, color = TextMuted)
            }
        }
        Box(
            Modifier.size(46.dp).clip(CircleShape).background(Surface1).border(1.dp, Outline, CircleShape).clickable(onClick = onSettings),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Tune, contentDescription = "Mi auto y ajustes", tint = TextPrimary) }
    }
}

// ================================================================================================ pestañas internas
/** Selector de secciones con indicador animado (Técnico: Diagnóstico, Sensores, Módulos…). */
@Composable
fun SegmentedTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            val bg by animateColorAsState(if (on) Accent else Surface1, tween(220), label = "tabBg")
            val fg by animateColorAsState(if (on) OnAccent else TextPrimary, tween(220), label = "tabFg")
            Text(
                label, style = MaterialTheme.typography.labelLarge, color = fg,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .border(1.dp, if (on) Color.Transparent else Outline, RoundedCornerShape(50))
                    .clickable { onSelect(i) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

// ================================================================================================ navegación inferior
data class NavItem(val label: String, val icon: ImageVector, val iconOn: ImageVector)

/** Barra inferior propia: la pestaña activa se marca con una cápsula que se desliza y crece. */
@Composable
fun FaroBottomBar(items: List<NavItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .drawBehind { drawLine(Outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .background(Surface1.copy(alpha = 0.97f))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        items.forEachIndexed { i, item ->
            val on = i == selected
            val pill by animateDpAsState(if (on) 56.dp else 0.dp, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium), label = "navPill")
            val tint by animateColorAsState(if (on) TextPrimary else TextMuted, tween(200), label = "navTint")
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable { onSelect(i) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.height(32.dp)) {
                    Box(Modifier.width(pill).height(32.dp).clip(RoundedCornerShape(50)).background(AccentSoft))
                    Icon(if (on) item.iconOn else item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.height(4.dp))
                Text(item.label, style = MaterialTheme.typography.labelMedium, color = tint)
            }
        }
    }
}

/** Cifra destacada con su etiqueta debajo (costos, kilómetros). */
@Composable
fun Figure(value: String, label: String, modifier: Modifier = Modifier, color: Color = TextPrimary) {
    Column(modifier) {
        Text(value, style = FaroType.figure, color = color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
    }
}

/** Animación de entrada suave para los ítems de una lista (respeta "reducir animaciones"). */
@Composable
fun rememberEntrance(key: Any?): Float {
    val a = remember(key) { Animatable(if (ThemeState.reduceMotion) 1f else 0f) }
    LaunchedEffect(key) { if (a.value < 1f) a.animateTo(1f, tween(380, easing = FastOutSlowInEasing)) }
    return a.value
}

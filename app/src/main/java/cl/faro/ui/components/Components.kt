package cl.faro.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.faro.diagnosis.Severity
import cl.faro.ui.theme.Outline
import cl.faro.ui.theme.Surface1
import cl.faro.ui.theme.Surface2
import cl.faro.ui.theme.TextMuted
import cl.faro.ui.theme.scoreColor
import cl.faro.ui.theme.severityColor

/** Símbolo de Faro (lente + tres haces), dibujado en vector para cualquier tamaño. */
@Composable
fun FaroMark(
    modifier: Modifier = Modifier,
    color: Color = cl.faro.ui.theme.Accent,
    core: Color = cl.faro.ui.theme.TextPrimary,
    beam: Color = cl.faro.ui.theme.Beam,
) {
    Canvas(modifier) {
        val k = this.size.width / 120f
        val c = Offset(36f * k, 36f * k + (this.size.height - 72f * k) / 2f)
        drawCircle(color, radius = 22f * k, center = c, style = Stroke(9f * k))
        drawCircle(core, radius = 7f * k, center = c)
        val dy = c.y - 36f * k
        val rays = listOf(
            Offset(70f, 36f) to Offset(114f, 36f),
            Offset(68f, 22f) to Offset(104f, 9f),
            Offset(68f, 50f) to Offset(104f, 63f),
        )
        rays.forEach { (a, b) ->
            drawLine(beam, Offset(a.x * k, a.y * k + dy), Offset(b.x * k, b.y * k + dy), strokeWidth = 7f * k, cap = StrokeCap.Round)
        }
    }
}

/** Indicador circular de salud (0–100) con animación. */
@Composable
fun HealthGauge(score: Int?, label: String, caption: String, size: Dp = 220.dp) {
    val target = (score ?: 0) / 100f
    val progress by animateFloatAsState(targetValue = target, animationSpec = tween(900), label = "gauge")
    val color = scoreColor(score)
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Canvas(Modifier.size(size)) {
            val stroke = 18.dp.toPx()
            val inset = stroke / 2
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(
                color = Surface2, startAngle = 135f, sweepAngle = 270f, useCenter = false,
                topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round),
            )
            if (score != null) {
                drawArc(
                    brush = Brush.linearGradient(listOf(color.copy(alpha = 0.55f), color)),
                    startAngle = 135f, sweepAngle = 270f * progress, useCenter = false,
                    topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = score?.toString() ?: "--",
                fontSize = 64.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground,
            )
            Text(label, style = MaterialTheme.typography.titleMedium, color = color)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

@Composable
fun Sparkline(values: List<Double>, color: Color, modifier: Modifier = Modifier, strokeWidth: Dp = 2.dp) {
    if (values.size < 2) {
        Spacer(modifier)
        return
    }
    Canvas(modifier) {
        val min = values.min()
        val max = values.max()
        val span = (max - min).takeIf { it > 1e-6 } ?: 1.0
        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * stepX
            val y = size.height - ((v - min) / span * size.height).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(strokeWidth.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Surface1)
            .border(1.dp, Outline.copy(alpha = 0.6f), RoundedCornerShape(22.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
fun SeverityPill(s: Severity) = Pill(s.label, severityColor(s))

@Composable
fun ProgressBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(8.dp)
            .clip(RoundedCornerShape(50))
            .background(Surface2),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(color),
        )
    }
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
    }
}

/**
 * Ilustración del auto según su carrocería (SUV, sedán, pickup, 4x4…), con el faro encendido.
 * Misma geometría que el diseño; si hay hallazgos, el punto ámbar marca el motor.
 */
@Composable
fun CarIllustration(
    style: cl.faro.vehicle.BodyStyle?,
    modifier: Modifier = Modifier,
    alert: Boolean = false,
    zones: Set<cl.faro.diagnosis.CarZone> = emptySet(),
    zoneColor: Color = cl.faro.ui.theme.Warn,
) {
    // las zonas con problema laten suavemente para llamar la atención sin asustar
    // (solo si hay zonas y el teléfono no pidió quitar animaciones)
    val pulse = if (zones.isNotEmpty() && !cl.faro.ui.theme.ThemeState.reduceMotion) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "zonas").animateFloat(
            initialValue = 0.25f, targetValue = 0.6f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(tween(1100), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "pulso",
        ).value
    } else 0.45f
    val g = remember(style) { cl.faro.vehicle.CarGeometry.of(style) }
    val paths = remember(g) {
        fun p(d: String) = PathParser().parsePathString(d).toPath()
        Triple(p(g.body), p(g.windows), p(g.rays))
    }
    // colores del auto según el tema (claro: auto blanco; oscuro: auto azul noche)
    val pal = cl.faro.ui.theme.ThemeState.palette
    val body = pal.carBody; val edge = pal.carEdge; val dark = pal.carGlass; val rim = pal.carRim
    Canvas(modifier) {
        val k = minOf(size.width / cl.faro.vehicle.CarGeometry.WIDTH, size.height / cl.faro.vehicle.CarGeometry.HEIGHT)
        val dx = (size.width - cl.faro.vehicle.CarGeometry.WIDTH * k) / 2f
        val dy = (size.height - cl.faro.vehicle.CarGeometry.HEIGHT * k) / 2f
        withTransform({ translate(dx, dy); scale(k, k, Offset.Zero) }) {
            drawOval(cl.faro.ui.theme.Accent.copy(alpha = 0.12f), topLeft = Offset(40f, 112f), size = Size(270f, 12f))
            if (g.spare) {
                drawCircle(dark, 15f, Offset(28f, 62f)); drawCircle(rim, 15f, Offset(28f, 62f), style = Stroke(5f))
            }
            drawPath(paths.first, body); drawPath(paths.first, edge, style = Stroke(2f))
            drawPath(paths.second, dark); drawPath(paths.second, edge, style = Stroke(1.5f))
            listOf(g.wheel1, g.wheel2).forEach { x ->
                drawCircle(dark, g.wheelR, Offset(x, g.wheelY)); drawCircle(rim, g.wheelR, Offset(x, g.wheelY), style = Stroke(5f))
                drawCircle(rim, 7f, Offset(x, g.wheelY))
            }
            drawRoundRect(cl.faro.ui.theme.Accent, Offset(g.lampX, g.lampY), Size(10f, 7f), CornerRadius(2f))
            drawPath(paths.third, cl.faro.ui.theme.Accent.copy(alpha = 0.85f), style = Stroke(3f, cap = StrokeCap.Round))
            if (alert && zones.isEmpty()) {
                drawCircle(cl.faro.ui.theme.Warn.copy(alpha = 0.18f), 13f, Offset(g.alertX, g.alertY))
                drawCircle(cl.faro.ui.theme.Warn, 5f, Offset(g.alertX, g.alertY))
            }
            zones.forEach { z ->
                if (z == cl.faro.diagnosis.CarZone.BRAKES) {
                    listOf(g.wheel1, g.wheel2).forEach { x ->
                        drawCircle(zoneColor.copy(alpha = pulse), g.wheelR + 7f, Offset(x, g.wheelY), style = Stroke(5f))
                    }
                } else {
                    val c = zonePoint(g, z)
                    drawCircle(zoneColor.copy(alpha = pulse * 0.6f), 17f, c)
                    drawCircle(zoneColor, 6f, c)
                }
            }
        }
    }
}

/** Dónde queda cada parte en el dibujo (el auto mira a la derecha: el faro es el frente). */
private fun zonePoint(g: cl.faro.vehicle.CarGeometry, z: cl.faro.diagnosis.CarZone): Offset {
    val span = g.wheel2 - g.wheel1
    return when (z) {
        cl.faro.diagnosis.CarZone.ENGINE -> Offset(g.alertX, g.alertY)
        cl.faro.diagnosis.CarZone.COOLING -> Offset(g.lampX + 4f, g.lampY + 18f)
        cl.faro.diagnosis.CarZone.BATTERY -> Offset(g.alertX - 22f, g.alertY - 6f)
        cl.faro.diagnosis.CarZone.TURBO -> Offset(g.alertX - 30f, g.alertY + 12f)
        cl.faro.diagnosis.CarZone.FUEL -> Offset(g.wheel1 + span * 0.3f, g.wheelY - 20f)
        cl.faro.diagnosis.CarZone.TRANSMISSION -> Offset(g.wheel1 + span * 0.62f, g.wheelY - 18f)
        cl.faro.diagnosis.CarZone.EXHAUST -> Offset(g.wheel1 - 34f, g.wheelY - 4f)
        cl.faro.diagnosis.CarZone.AIRBAG -> Offset(g.wheel2 - 48f, g.wheelY - 56f)
        cl.faro.diagnosis.CarZone.BODY -> Offset(g.wheel1 + span * 0.45f, g.wheelY - 50f)
        cl.faro.diagnosis.CarZone.NETWORK -> Offset(g.wheel1 + span * 0.5f, g.wheelY - 32f)
        cl.faro.diagnosis.CarZone.BRAKES -> Offset(g.wheel2, g.wheelY)
    }
}

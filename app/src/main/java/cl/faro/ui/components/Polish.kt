package cl.faro.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ------------------------------------------------------------------------------------- volver arriba
/** Sube en 1 cada vez que tocas la pestaña en la que ya estás. */
val LocalScrollToTop = compositionLocalOf { 0 }

/**
 * Estado de la lista de una pestaña: recuerda la posición y vuelve arriba (con animación)
 * cuando el dueño toca otra vez la pestaña activa, como en las apps grandes.
 */
@Composable
fun rememberTabListState(): LazyListState {
    val state = rememberLazyListState()
    val signal = LocalScrollToTop.current
    val atStart = remember { signal }
    LaunchedEffect(signal) {
        if (signal != atStart) {
            if (state.firstVisibleItemIndex > 12) state.scrollToItem(6)
            state.animateScrollToItem(0)
        }
    }
    return state
}

// ------------------------------------------------------------------------------------- esqueletos
/** Brillo que recorre los bloques grises mientras algo carga. */
@Composable
private fun shimmerBrush(): Brush {
    val base = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    val shine = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    if (cl.faro.ui.theme.ThemeState.reduceMotion) return Brush.linearGradient(listOf(base, base))
    val t by rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = -400f, targetValue = 1400f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "x",
    )
    return Brush.linearGradient(listOf(base, shine, base), start = Offset(t, 0f), end = Offset(t + 400f, 0f))
}

@Composable
fun SkeletonLine(width: Float = 1f, height: Dp = 14.dp, brush: Brush = shimmerBrush()) {
    Box(Modifier.fillMaxWidth(width).height(height).clip(RoundedCornerShape(6.dp)).background(brush))
}

/** Bloque de texto en espera: varias líneas grises de largo decreciente. */
@Composable
fun SkeletonText(lines: Int = 3) {
    val brush = shimmerBrush()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(lines) { i -> SkeletonLine(if (i == lines - 1) 0.6f else 1f, brush = brush) }
    }
}

/** Anticipa la forma del resultado (semáforo + relato) mientras Faro lee el auto. */
@Composable
fun SkeletonResultCard() {
    val brush = shimmerBrush()
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { Box(Modifier.size(24.dp).clip(CircleShape).background(brush)) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkeletonLine(0.55f, 26.dp, brush)
                SkeletonLine(1f, brush = brush)
                SkeletonLine(0.8f, brush = brush)
            }
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(14.dp)).background(brush))
    }
}

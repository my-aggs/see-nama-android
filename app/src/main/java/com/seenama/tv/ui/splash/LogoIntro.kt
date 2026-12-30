package com.seenama.tv.ui.splash

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.seenama.tv.R
import com.seenama.tv.ui.theme.Palette

/** Length of [LogoIntro]; the app loads behind it. */
const val INTRO_MS = 1_500

private class Stripe(val path: Path, val color: Color)

/** Fast start, long soft landing. */
private val Settle = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** Progress (0..1) of a step that starts at [from] ms and takes [length] ms. */
private fun step(ms: Float, from: Float, length: Float) = ((ms - from) / length).coerceIn(0f, 1f)

/**
 * The launcher icon's striped S assembles itself: the stripes of its two half discs slide in from opposite
 * corners along their own diagonal, light runs across them, and the name rises in underneath.
 *
 * [timeMs] (0..[INTRO_MS]) and [exit] (0..1) are only read while drawing, so no frame recomposes or lays out.
 */
@Composable
fun LogoIntro(timeMs: () -> Float, exit: () -> Float, modifier: Modifier = Modifier) {
    val icon = ImageVector.vectorResource(R.drawable.ic_launcher_foreground)
    // Two equal runs of stripes (upper half disc, then lower), each from the dark middle to the light edge.
    val stripes = remember(icon) {
        icon.root.filterIsInstance<VectorPath>().map { Stripe(it.pathData.toPath(), (it.fill as SolidColor).value) }
    }
    val perHalf = stripes.size / 2
    Box(
        modifier.fillMaxSize().graphicsLayer {
            val e = exit()
            alpha = 1f - e
            scaleX = 1f + 0.12f * e
            scaleY = scaleX
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val ms = timeMs()
            val unit = 4.2.dp.toPx() // one unit of the icon's own grid
            val middle = Offset(size.width / 2, size.height / 2 - 44.dp.toPx())

            val glow = step(ms, 350f, 900f)
            if (glow > 0f) {
                val radius = 260.dp.toPx()
                drawCircle(
                    Brush.radialGradient(listOf(Palette.Red.copy(alpha = 0.20f * glow), Color.Transparent), middle, radius),
                    radius, middle,
                )
            }

            val light = step(ms, 780f, 520f) * (perHalf * 2 + 8) - 4 // which stripe the light is on
            stripes.forEachIndexed { i, s ->
                val upper = i < perHalf
                val depth = i % perHalf // 0 = middle of the S
                val p = Settle.transform(step(ms, (perHalf - 1 - depth) * 24f, 700f))
                if (p == 0f) return@forEachIndexed
                val away = (1f - p) * 75f * if (upper) 1f else -1f
                // Across the whole S, corner to corner: upper edge → middle → lower edge.
                val place = if (upper) perHalf - 1 - depth else perHalf + depth
                val lit = (1f - kotlin.math.abs(place - light) / 4f).coerceIn(0f, 1f)
                withTransform({
                    translate(middle.x, middle.y)
                    scale(unit, unit, Offset.Zero)
                    translate(-icon.viewportWidth / 2 + away, -icon.viewportHeight / 2 - away)
                }) { drawPath(s.path, lerp(s.color, Color.White, lit * 0.85f), alpha = p) }
            }
        }
        Text(
            "See-Nama",
            style = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 40.sp, fontWeight = FontWeight.Black, color = Color.White),
            modifier = Modifier.offset(y = 108.dp).graphicsLayer {
                val p = Settle.transform(step(timeMs(), 620f, 600f))
                alpha = p
                translationY = (1f - p) * 24.dp.toPx()
            },
        )
    }
}

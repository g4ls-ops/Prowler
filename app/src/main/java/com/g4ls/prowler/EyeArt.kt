package com.g4ls.prowler

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.abs

enum class Mood { CALM, SCAN, ALERT }

// Red when calm, brighter when something moves. Light, main, deep.
private val LidCalm = listOf(Color(0xFFFFC2C8), Color(0xFFFF3347), Color(0xFF8E1020))
private val LidAlert = listOf(Color(0xFFFFFFFF), Color(0xFFFF5A5A), Color(0xFFD01028))
private val EyeIrisCalm = listOf(Color(0xFF160205), Color(0xFF5E0A16), Color(0xFFD12236), Color(0xFFFF7A86), Color(0xFF8E1020))
private val EyeIrisAlert = listOf(Color(0xFF220104), Color(0xFF9A0F1F), Color(0xFFFF2F45), Color(0xFFFFC2C8), Color(0xFFD01028))

/**
 * The Prowler eye, drawn like Tracer's, on a 120 × 80 design box, with room around it for the glow and beam.
 * open: 0 closed … 1 open · gaze: -1 left … 1 right · focus: 0 relaxed … 1 narrowed.
 */
@Composable
fun FineEye(
    modifier: Modifier, open: Float, gaze: Float = 0f, focus: Float = 0f,
    danger: Boolean = false, ambient: Float = 1f, pupilScale: Float = 1f
) {
    Canvas(modifier) {
        if (size.minDimension <= 1f) return@Canvas   // Android rejects radial gradients with a zero radius
        val s = minOf(size.width / 144f, size.height / 108f)
        val ox = (size.width - 144f * s) / 2f + 12f * s
        val oy = (size.height - 108f * s) / 2f + 14f * s
        fun x(v: Float) = ox + v * s
        fun y(v: Float) = oy + v * s
        val lid = if (danger) LidAlert else LidCalm
        val iris = if (danger) EyeIrisAlert else EyeIrisCalm
        val accent = lid[1]
        val cy = 40f
        val dx = gaze.coerceIn(-1f, 1f) * 13f
        val o = open.coerceIn(0f, 1f)

        val glow = Offset(x(60f + dx * 1.8f), y(cy))
        val r = 72f * s
        drawCircle(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.34f * ambient * (0.5f + 0.5f * o)), accent.copy(alpha = 0.09f * ambient), Color.Transparent),
                center = glow, radius = r
            ), r, glow
        )

        val beam = abs(gaze).coerceIn(0f, 1f) * 0.26f * ambient * o
        if (beam > 0.01f) {
            val dir = if (gaze < 0f) -1f else 1f
            val sx0 = x(60f + dx)
            val sy0 = y(cy + 2.2f * focus)
            val far = x(60f + dx + dir * 92f)
            val cone = Path().apply {
                moveTo(sx0, sy0 - 4f * s); lineTo(far, sy0 - 26f * s); lineTo(far, sy0 + 26f * s); lineTo(sx0, sy0 + 4f * s); close()
            }
            val stops = if (dir > 0f) listOf(accent.copy(alpha = beam), Color.Transparent) else listOf(Color.Transparent, accent.copy(alpha = beam))
            drawPath(cone, Brush.horizontalGradient(stops, startX = minOf(sx0, far), endX = maxOf(sx0, far)))
        }

        if (o < 0.07f) {
            val closed = Path().apply {
                moveTo(x(10f), y(cy)); cubicTo(x(40f), y(cy + 11f), x(80f), y(cy + 11f), x(110f), y(cy))
                cubicTo(x(80f), y(cy + 12.8f), x(40f), y(cy + 12.8f), x(10f), y(cy)); close()
            }
            drawPath(closed, Brush.verticalGradient(lid, startY = y(cy), endY = y(cy + 13f)))
            return@Canvas
        }

        val kt = 30f * o * (1f - 0.33f * focus)
        val kb = 30f * o * (1f - 0.04f * focus)
        fun almond(t: Float, b: Float, x0: Float, x1: Float) = Path().apply {
            val a = x0 + (x1 - x0) * 0.24f
            val c = x0 + (x1 - x0) * 0.76f
            moveTo(x(x0), y(cy)); cubicTo(x(a), y(cy - t), x(c), y(cy - t), x(x1), y(cy))
            cubicTo(x(c), y(cy + b), x(a), y(cy + b), x(x0), y(cy)); close()
        }
        val inner = almond(maxOf(kt - 2.4f, 0.3f), maxOf(kb - 2.4f, 0.3f), 11.6f, 108.4f)

        clipPath(inner) {
            val ic = Offset(x(60f + dx), y(cy + 2.2f * focus))
            val ir = 16.4f * s
            drawCircle(
                Brush.radialGradient(
                    0f to iris[0], 0.44f to iris[1], 0.72f to iris[2], 0.85f to iris[3], 0.95f to iris[4], 1f to Color.Transparent,
                    center = ic, radius = ir
                ), ir, ic
            )
            val lift = Offset(ic.x, ic.y + 6f * s)
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.2f), Color.Transparent), center = lift, radius = 9f * s), 9f * s, lift)
            val pr = (7.2f - 2f * focus) * pupilScale * s
            drawCircle(Brush.radialGradient(0f to Color.Black, 0.72f to Color.Black, 1f to Color.Transparent, center = ic, radius = pr), pr, ic)
            val spec = Offset(x(54.8f + dx * 1.2f), y(cy - 5.6f + 2.2f * focus))
            rotate(-18f, spec) {
                drawOval(Color.White.copy(alpha = 0.95f), topLeft = Offset(spec.x - 3.3f * s, spec.y - 2.4f * s), size = Size(6.6f * s, 4.8f * s))
            }
            drawCircle(Color.White.copy(alpha = 0.3f), 0.75f * s, Offset(spec.x + 8.2f * s, spec.y + 7.6f * s))
        }

        val outline = almond(kt, kb, 10f, 110f).apply { fillType = PathFillType.EvenOdd; addPath(inner) }
        drawPath(outline, Brush.verticalGradient(lid, startY = y(cy - kt), endY = y(cy + kb)))
    }
}

/**
 * The eye as a live status. Calm: slow blink. Scan: sweeping left and right with a light beam
 * while it searches. Alert: bright, narrowed, small pulsing pupil and a double blink. Still when animations are off.
 */
@Composable
fun LiveEye(mood: Mood, modifier: Modifier, danger: Boolean = mood == Mood.ALERT, ambient: Float = 1f, animate: Boolean = true) {
    val focus = if (mood == Mood.CALM) 0f else 1f
    if (!animate) { FineEye(modifier, 1f, 0f, focus, danger, ambient); return }
    val t = rememberInfiniteTransition(label = "eye")
    val blinkSpec = remember(mood) {
        val period = when (mood) { Mood.CALM -> 5200; Mood.SCAN -> 4300; Mood.ALERT -> 2800 }
        infiniteRepeatable<Float>(keyframes {
            durationMillis = period
            1f at 0
            1f at period - 760
            if (mood == Mood.ALERT) {
                0.04f at period - 640 using FastOutSlowInEasing
                1f at period - 520 using FastOutSlowInEasing
            }
            1f at period - 400
            0.04f at period - 220 using FastOutSlowInEasing
            1f at period - 40 using FastOutSlowInEasing
            1f at period
        })
    }
    val open by t.animateFloat(1f, 1f, blinkSpec, label = "open")
    val gaze by t.animateFloat(0f, 0f, infiniteRepeatable(keyframes {
        durationMillis = 4200
        0f at 0; 0f at 300
        -1f at 1000 using FastOutSlowInEasing; -1f at 1500
        1f at 2500 using FastOutSlowInEasing; 1f at 3000
        0f at 3800 using FastOutSlowInEasing; 0f at 4200
    }), label = "gaze")
    val pulse by t.animateFloat(0.82f, 1.02f, infiniteRepeatable(tween(840, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val g = when (mood) { Mood.CALM -> 0f; Mood.SCAN -> gaze; Mood.ALERT -> gaze * 0.3f }
    FineEye(modifier, open, g, focus, danger, ambient, if (mood == Mood.ALERT) pulse * 0.75f else 1f)
}

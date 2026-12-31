package com.audio8.tts.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import com.audio8.tts.audio.ToneBand
import com.audio8.tts.audio.TonePreset
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val CURVE_POINTS = 33
private val CURVE_FREQS: FloatArray = FloatArray(CURVE_POINTS) { i ->
    45f * (16000f / 45f).pow(i.toFloat() / (CURVE_POINTS - 1))
}

/**
 * Computes cascaded magnitude response (in dB) of [TonePreset.bands] at [freqsHz], using the exact
 * RBJ biquad cookbook formulas from `ToneEqualizer` so the drawn curve matches what the ear hears.
 * Pure JVM math (unit-testable).
 */
fun toneFrequencyResponseDb(tone: TonePreset, freqsHz: FloatArray, sampleRate: Int = 44100): FloatArray {
    if (tone.bands.isEmpty()) return FloatArray(freqsHz.size) { 0f }
    val sections = tone.bands.map { biquadCoeffs(it, sampleRate) }
    return FloatArray(freqsHz.size) { i ->
        val w = 2.0 * PI * freqsHz[i].coerceIn(20f, sampleRate * 0.45f) / sampleRate
        val cos1 = cos(w)
        val sin1 = sin(w)
        val cos2 = cos(2.0 * w)
        val sin2 = sin(2.0 * w)
        var db = 0.0
        for (s in sections) {
            val b0 = s[0]; val b1 = s[1]; val b2 = s[2]
            val a1 = s[3]; val a2 = s[4]
            val nr = b0 + b1 * cos1 + b2 * cos2
            val ni = -(b1 * sin1 + b2 * sin2)
            val dr = 1.0 + a1 * cos1 + a2 * cos2
            val di = -(a1 * sin1 + a2 * sin2)
            val mag = sqrt((nr * nr + ni * ni) / (dr * dr + di * di).coerceAtLeast(1e-18))
            db += 20.0 * log10(mag.coerceAtLeast(1e-9))
        }
        db.toFloat()
    }
}

private fun biquadCoeffs(band: ToneBand, sampleRate: Int): DoubleArray {
    val nyquist = sampleRate * 0.5
    val f0 = band.freqHz.toDouble().coerceIn(20.0, nyquist * 0.9)
    val w0 = 2.0 * PI * f0 / sampleRate
    val cosW0 = cos(w0)
    val sinW0 = sin(w0)
    val q = band.q.toDouble().coerceAtLeast(0.1)
    val alpha = sinW0 / (2.0 * q)
    val a = 10.0.pow(band.gainDb / 40.0)
    val raw = when (band.kind) {
        ToneBand.Kind.PEAK -> doubleArrayOf(
            1.0 + alpha * a, -2.0 * cosW0, 1.0 - alpha * a,
            1.0 + alpha / a, -2.0 * cosW0, 1.0 - alpha / a,
        )
        ToneBand.Kind.LOW_SHELF -> {
            val s = 2.0 * sqrt(a) * alpha
            doubleArrayOf(
                a * ((a + 1.0) - (a - 1.0) * cosW0 + s),
                2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
                a * ((a + 1.0) - (a - 1.0) * cosW0 - s),
                (a + 1.0) + (a - 1.0) * cosW0 + s,
                -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
                (a + 1.0) + (a - 1.0) * cosW0 - s,
            )
        }
        ToneBand.Kind.HIGH_SHELF -> {
            val s = 2.0 * sqrt(a) * alpha
            doubleArrayOf(
                a * ((a + 1.0) + (a - 1.0) * cosW0 + s),
                -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
                a * ((a + 1.0) + (a - 1.0) * cosW0 - s),
                (a + 1.0) - (a - 1.0) * cosW0 + s,
                2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
                (a + 1.0) - (a - 1.0) * cosW0 - s,
            )
        }
        ToneBand.Kind.HIGH_PASS -> doubleArrayOf(
            (1.0 + cosW0) / 2.0, -(1.0 + cosW0), (1.0 + cosW0) / 2.0,
            1.0 + alpha, -2.0 * cosW0, 1.0 - alpha,
        )
    }
    val b0 = raw[0]; val b1 = raw[1]; val b2 = raw[2]
    val a0 = raw[3]; val a1 = raw[4]; val a2 = raw[5]
    return doubleArrayOf(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
}

private fun catmullRomPath(xs: FloatArray, ys: FloatArray): Path {
    val p = Path()
    if (xs.isEmpty()) return p
    p.moveTo(xs[0], ys[0])
    for (i in 0 until xs.size - 1) {
        val x0 = if (i == 0) xs[0] else xs[i - 1]
        val y0 = if (i == 0) ys[0] else ys[i - 1]
        val x1 = xs[i]; val y1 = ys[i]
        val x2 = xs[i + 1]; val y2 = ys[i + 1]
        val x3 = if (i + 2 >= xs.size) xs.last() else xs[i + 2]
        val y3 = if (i + 2 >= ys.size) ys.last() else ys[i + 2]
        p.cubicTo(
            x1 + (x2 - x0) / 6f, y1 + (y2 - y0) / 6f,
            x2 - (x3 - x1) / 6f, y2 - (y3 - y1) / 6f,
            x2, y2,
        )
    }
    return p
}

private fun catmullAt(values: FloatArray, pos: Float): Float {
    val i = pos.toInt().coerceIn(0, values.size - 2)
    val u = (pos - i).coerceIn(0f, 1f)
    val p0 = values[(i - 1).coerceAtLeast(0)]
    val p1 = values[i]
    val p2 = values[(i + 1).coerceAtMost(values.lastIndex)]
    val p3 = values[(i + 2).coerceAtMost(values.lastIndex)]
    val a = 2f * p1
    val b = p2 - p0
    val c = 2f * p0 - 5f * p1 + 4f * p2 - p3
    val d = -p0 + 3f * p1 - 3f * p2 + p3
    return 0.5f * (a + b * u + c * u * u + d * u * u * u)
}

/**
 * Liquid-morphing frequency response curve with a luminous bead riding along it.
 * Curve shape, area fill and the bead's cruising tempo all express the timbre without any prose.
 */
@Composable
fun ToneCurveMorph(tone: TonePreset, modifier: Modifier = Modifier, beadTempoScale: Float = 1f) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val targetDb = remember(tone) { toneFrequencyResponseDb(tone, CURVE_FREQS, 44100) }
    val ysDb = FloatArray(CURVE_POINTS) { i ->
        val v by animateFloatAsState(
            targetValue = targetDb[i],
            animationSpec = if (animationsEnabled) {
                spring(dampingRatio = 0.74f, stiffness = 210f + i * 5f, visibilityThreshold = 0.01f)
            } else tween(0),
            label = "toneCurvePt$i",
        )
        v
    }

    val periodMs = when (tone) {
        TonePreset.WARM, TonePreset.DEEP -> 6800
        TonePreset.NATURAL -> 5600
        TonePreset.CLEAR -> 4800
        TonePreset.BRIGHT -> 4200
    }
    val scaledMs = (periodMs / beadTempoScale).toInt().coerceAtLeast(1500)
    val transition = rememberInfiniteTransition(label = "toneCurveBead")
    val beadT by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(scaledMs, easing = LinearEasing)),
        label = "toneBeadT",
    )
    val sweepAlpha by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(420),
        label = "toneCurveAlpha",
    )

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val padX = 6.dp.toPx()
        val padY = 10.dp.toPx()
        val innerW = (w - 2f * padX).coerceAtLeast(1f)
        val innerH = (h - 2f * padY).coerceAtLeast(1f)
        val centerY = h * 0.5f
        val halfRangeDb = 9f

        val xs = FloatArray(CURVE_POINTS) { i -> padX + innerW * i / (CURVE_POINTS - 1) }
        val ys = FloatArray(CURVE_POINTS) { i ->
            val norm = (ysDb[i] / halfRangeDb).coerceIn(-1.15f, 1.15f)
            centerY - norm * (innerH * 0.5f)
        }

        // Quiet 0 dB reference dots (only dots, no ruler lines).
        for (k in 0 until 9) {
            val dx = padX + innerW * k / 8f
            drawCircle(c.fg.copy(alpha = 0.14f * sweepAlpha), radius = 1.1.dp.toPx(), center = Offset(dx, centerY))
        }

        val line = catmullRomPath(xs, ys)
        val area = Path().apply {
            addPath(line)
            lineTo(xs.last(), h)
            lineTo(xs.first(), h)
            close()
        }
        drawPath(
            path = area,
            brush = Brush.verticalGradient(
                colors = listOf(c.fg.copy(alpha = 0.15f * sweepAlpha), Color.Transparent),
                startY = centerY - innerH * 0.5f,
                endY = h,
            ),
        )
        drawPath(
            path = line,
            color = c.fg.copy(alpha = 0.92f * sweepAlpha),
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Luminous bead riding the response curve.
        val pos = (if (animationsEnabled) beadT else 0.62f) * (CURVE_POINTS - 1)
        val bx = padX + innerW * pos / (CURVE_POINTS - 1)
        val by = catmullAt(ys, pos)
        drawCircle(c.fg.copy(alpha = 0.14f), radius = 11.dp.toPx(), center = Offset(bx, by))
        drawCircle(c.fg.copy(alpha = 0.28f), radius = 6.5.dp.toPx(), center = Offset(bx, by))
        drawCircle(c.bg, radius = 4.2.dp.toPx(), center = Offset(bx, by))
        drawCircle(c.fg, radius = 2.8.dp.toPx(), center = Offset(bx, by))

    }
}

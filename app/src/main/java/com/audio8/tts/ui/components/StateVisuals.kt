package com.audio8.tts.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import com.audio8.tts.audio.ReferenceQuality
import com.audio8.tts.ui.SynthesisPhase
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Wordless synthesis status indicator: idle breathing ring, loading arc, level-reactive core with
 * ripples during generation, decoding orbit, check-stroke on completion, red pulse on error.
 * Callers should attach a `semantics { contentDescription = ... }` for screen readers.
 */
@Composable
fun StudioStatusOrb(
    phase: SynthesisPhase,
    level: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val trans = rememberInfiniteTransition(label = "statusOrb")
    val spin by trans.animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "orbSpin")
    val breath by trans.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(2000, easing = LinearEasing), repeatMode = RepeatMode.Reverse),
        label = "orbBreath",
    )
    val ripple by trans.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "orbRipple")

    val checkDraw = remember { Animatable(0f) }
    LaunchedEffect(phase, animationsEnabled) {
        if (phase == SynthesisPhase.COMPLETED) {
            if (animationsEnabled) checkDraw.animateTo(1f, tween(420)) else checkDraw.snapTo(1f)
        } else {
            checkDraw.snapTo(0f)
        }
    }

    Canvas(modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val center = Offset(cx, cy)
        val maxR = size.minDimension * 0.43f
        val strokeW = 1.8.dp.toPx()
        val thinStroke = Stroke(width = 1.3.dp.toPx())

        when (phase) {
            SynthesisPhase.IDLE, SynthesisPhase.CANCELLED -> {
                val a = if (animationsEnabled) 0.26f + 0.18f * breath else 0.36f
                drawCircle(c.fg.copy(alpha = a), radius = maxR, center = center, style = thinStroke)
                drawCircle(c.fg, radius = maxR * 0.32f, center = center)
            }
            SynthesisPhase.LOADING, SynthesisPhase.PREPARING -> {
                val start = if (animationsEnabled) spin * 360f - 90f else -90f
                drawArc(
                    color = c.fg,
                    startAngle = start,
                    sweepAngle = 125f,
                    useCenter = false,
                    topLeft = Offset(cx - maxR, cy - maxR),
                    size = Size(maxR * 2f, maxR * 2f),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round),
                )
                drawCircle(c.fg, radius = maxR * 0.26f, center = center)
            }
            SynthesisPhase.GENERATING -> {
                val lv = level.coerceIn(0f, 1f)
                drawCircle(c.fg.copy(alpha = 0.22f), radius = maxR, center = center, style = thinStroke)
                if (animationsEnabled) {
                    val rr = maxR * (0.35f + 0.65f * ripple)
                    drawCircle(c.fg.copy(alpha = (1f - ripple) * 0.35f), radius = rr, center = center, style = thinStroke)
                }
                val coreR = maxR * (0.38f + 0.46f * lv)
                drawCircle(c.fg, radius = coreR, center = center)
            }
            SynthesisPhase.DECODING -> {
                val base = if (animationsEnabled) spin * 360f else 0f
                drawArc(c.fg, startAngle = base - 90f, sweepAngle = 210f, useCenter = false, topLeft = Offset(cx - maxR, cy - maxR), size = Size(maxR * 2f, maxR * 2f), style = Stroke(width = strokeW, cap = StrokeCap.Round))
                val ox = if (animationsEnabled) sin(spin * 2f * PI.toFloat()) * maxR * 0.38f else 0f
                drawCircle(c.fg, radius = maxR * 0.24f, center = Offset(cx + ox, cy))
            }
            SynthesisPhase.COMPLETED -> {
                drawCircle(c.fg, radius = maxR, center = center, style = Stroke(width = 1.4.dp.toPx()))
                val p = checkDraw.value.coerceIn(0f, 1f)
                if (p > 0.001f) {
                    val x0 = cx - maxR * 0.40f; val y0 = cy + maxR * 0.04f
                    val x1 = cx - maxR * 0.10f; val y1 = cy + maxR * (0.34f)
                    val y2 = cy - maxR * 0.32f
                    val p2x = cx + maxR * 0.42f
                    val seg1End = (p / 0.4f).coerceIn(0f, 1f)
                    val seg2End = ((p - 0.4f) / 0.6f).coerceIn(0f, 1f)
                    drawLine(c.fg, Offset(x0, y0), Offset(x0 + (x1 - x0) * seg1End, y0 + (y1 - y0) * seg1End), strokeWidth = 1.9.dp.toPx(), cap = StrokeCap.Round)
                    if (seg2End > 0f) {
                        drawLine(c.fg, Offset(x1, y1), Offset(x1 + (p2x - x1) * seg2End, y1 + (y2 - y1) * seg2End), strokeWidth = 1.9.dp.toPx(), cap = StrokeCap.Round)
                    }
                }
            }
            SynthesisPhase.ERROR -> {
                drawCircle(c.danger, radius = maxR, center = center, style = Stroke(width = strokeW))
                drawCircle(c.danger, radius = maxR * (0.28f + 0.12f * breath), center = center)
            }
        }
    }
}

/**
 * Reference audio quality rendered purely as seven rounded energy capsules:
 * GOOD = steady healthy contour; LOW = lifting wave; CLIPPED = bars pinned against a ceiling; SILENT = flatline.
 */
@Composable
fun QualityMeter(quality: ReferenceQuality, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val trans = rememberInfiniteTransition(label = "qualityMeter")
    val t by trans.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "qmT")

    val a11y = quality.label + if (quality.advice.isNotBlank()) "，${quality.advice}" else ""
    Canvas(modifier.semantics { contentDescription = a11y }) {
        val w = size.width
        val h = size.height
        val barCount = 7
        val bw = 3.dp.toPx()
        val gap = (w - barCount * bw) / (barCount - 1)
        val corner = CornerRadius(bw / 2f, bw / 2f)
        val baseShape = floatArrayOf(0.52f, 0.76f, 0.94f, 1f, 0.88f, 0.72f, 0.50f)
        for (i in 0 until barCount) {
            val phase = if (animationsEnabled) t else 0.3f
            val frac: Float
            val color = when (quality) {
                ReferenceQuality.GOOD -> {
                    frac = baseShape[i]
                    c.fg.copy(alpha = 0.88f)
                }
                ReferenceQuality.LOW -> {
                    val wave = 0.5f + 0.5f * sin((phase * 2f * PI + i * 0.65f)).toFloat()
                    frac = 0.38f + 0.36f * wave
                    c.fg.copy(alpha = 0.78f)
                }
                ReferenceQuality.CLIPPED -> {
                    val jitter = if (animationsEnabled) 0.05f * sin(phase * 26f + i * 2.3f) else 0f
                    frac = (0.94f + jitter).coerceIn(0.7f, 1f)
                    c.danger
                }
                ReferenceQuality.SILENT -> {
                    frac = 0.10f + if (animationsEnabled) 0.03f * sin(phase * 6.28f + i).toFloat() else 0f
                    c.fgTertiary.copy(alpha = 0.42f)
                }
            }
            val bh = (h * 0.82f * frac).coerceAtLeast(bw * 0.7f)
            val x = i * (bw + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, (h - bh) * 0.5f + h * 0.08f),
                size = Size(bw, bh),
                cornerRadius = corner,
            )
        }
        if (quality == ReferenceQuality.CLIPPED) {
            // Ceiling bar that the clipped capsules hit against.
            drawLine(c.danger.copy(alpha = 0.75f), Offset(0f, h * 0.08f), Offset(w, h * 0.08f), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

/** Flowing capsules whose velocity scales with playback [speechRate] (continuous phase, no jump on change). */
@Composable
fun SpeechRatePreview(speechRate: Float, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val smoothRate by animateFloatAsState(
        targetValue = speechRate.coerceIn(0.3f, 2.5f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 180f),
        label = "rateSmooth",
    )
    val trans = rememberInfiniteTransition(label = "rateFlow")
    val tSec by trans.animateFloat(
        0f, 1000f,
        infiniteRepeatable(tween(1_000_000, easing = LinearEasing)),
        label = "rateSeconds",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cy = h * 0.5f
        val count = 7
        val t = if (animationsEnabled) tSec else 0f
        for (i in 0 until count) {
            val raw = i.toFloat() / count + t * 0.32f * smoothRate
            val u = ((raw % 1f) + 1f) % 1f
            val x = u * w
            val envelope = sin((u * PI).toFloat())
            val bw = (8.dp.toPx() + 6.dp.toPx() * (smoothRate - 1f).coerceIn(-0.5f, 1f) * 0.6f)
            val bh = (2.dp.toPx() + (h * 0.34f) * envelope * (0.7f + 0.3f * cos(i * 1.3f))).coerceAtLeast(2.dp.toPx())
            drawRoundRect(
                color = c.fg.copy(alpha = (0.25f + 0.55f * envelope).coerceIn(0f, 1f)),
                topLeft = Offset(x - bw / 2f, cy - bh / 2f),
                size = Size(bw, bh),
                cornerRadius = CornerRadius(bh / 2f, bh / 2f),
            )
        }
    }
}

/** Dual sine waves: faint reference pitch vs solid shifted pitch (density and vertical lift follow semitones). */
@Composable
fun PitchPreview(semitones: Float, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val smoothPitch by animateFloatAsState(
        targetValue = semitones,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 200f),
        label = "pitchSmooth",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cy = h * 0.5f
        val baseCycles = 1.6f
        val freqRatio = 2.0.pow((smoothPitch / 12.0)).toFloat()
        val shiftedCycles = baseCycles * freqRatio.coerceIn(0.5f, 2.4f)
        val lift = (-smoothPitch.coerceIn(-12f, 12f) / 12f) * (h * 0.22f)

        val refPath = Path()
        val curPath = Path()
        val steps = 72
        for (s in 0..steps) {
            val u = s.toFloat() / steps
            val x = u * w
            val env = sin((u * PI).toFloat())
            val yRef = cy + sin((u * baseCycles * 2f * PI).toFloat()) * (h * 0.26f) * env
            val yCur = cy + lift + sin((u * shiftedCycles * 2f * PI).toFloat()) * (h * 0.28f) * env
            if (s == 0) {
                refPath.moveTo(x, yRef); curPath.moveTo(x, yCur)
            } else {
                refPath.lineTo(x, yRef); curPath.lineTo(x, yCur)
            }
        }
        drawPath(refPath, c.fg.copy(alpha = 0.22f), style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round))
        drawPath(curPath, c.fg, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

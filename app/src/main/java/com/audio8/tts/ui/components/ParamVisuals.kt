package com.audio8.tts.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.AdvancedParamKey
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.InferenceBackendOption
import com.audio8.tts.ui.QuantizationOption
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Live animated explanation of an advanced synthesis parameter. Instead of a paragraph of prose,
 * each parameter gets its own miniature physical model that moves and reacts to the current value.
 */
@Composable
fun ParamVisualizer(key: AdvancedParamKey, state: Audio8UiState, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val s = state.settings
    Box(
        modifier = modifier.background(c.tonal, RoundedCornerShape(MonoDimens.radiusCard)),
        contentAlignment = Alignment.Center,
    ) {
        when (key) {
            AdvancedParamKey.SPEECH_RATE -> SpeechRatePreview(
                speechRate = s.speechRate,
                modifier = Modifier.fillMaxWidth().height(96.dp).padding(horizontal = 24.dp),
            )
            AdvancedParamKey.PITCH_SEMITONES -> PitchPreview(
                semitones = s.pitchSemitones,
                modifier = Modifier.fillMaxWidth().height(96.dp).padding(horizontal = 24.dp),
            )
            AdvancedParamKey.TONE -> ToneCurveMorph(
                tone = s.tone,
                modifier = Modifier.fillMaxWidth().height(116.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            )
            else -> ParamSceneCanvas(
                key = key,
                state = state,
                modifier = Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 22.dp, vertical = 16.dp),
            )
        }
    }
}

@Composable
private fun ParamSceneCanvas(key: AdvancedParamKey, state: Audio8UiState, modifier: Modifier = Modifier) {
    val c = LocalMonoColors.current
    val s = state.settings
    val seedPoints = remember(s.seed) { val rng = Random(s.seed); List(30) { Offset(rng.nextFloat(), rng.nextFloat()) } }
    val animationsEnabled = LocalAnimationsEnabled.current
    val trans = rememberInfiniteTransition(label = "paramScene")

    // Long linear clock in seconds: continuous, never wraps perceptibly, speed scales smoothly.
    val clock by trans.animateFloat(
        0f, 1000f,
        infiniteRepeatable(tween(1_000_000, easing = LinearEasing)),
        label = "sceneClock",
    )
    val unitT by trans.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "sceneUnitT",
    )

    val temp by animateFloatAsState(s.temperature, spring(0.86f, 220f), label = "vTemp")
    val topP by animateFloatAsState(s.topP, spring(0.86f, 220f), label = "vTopP")
    val topK = s.topK
    val repPen by animateFloatAsState(s.repetitionPenalty, spring(0.86f, 220f), label = "vRepPen")
    val normAnim by animateFloatAsState(if (s.volumeNormalization) 1f else 0f, tween(520), label = "vNorm")
    val largeModel by animateFloatAsState(
        if (state.currentModel == Audio8ModelId.PREVIEW_0_6B) 1f else 0f,
        spring(0.82f, 220f),
        label = "vModelSize",
    )
    val nnapiAnim by animateFloatAsState(
        if (s.backend == InferenceBackendOption.NNAPI) 1f else 0f,
        tween(460),
        label = "vBackend",
    )

    // 20 bars for top-p nucleus heights, animated smoothly per bar.
    val topPWeights = remember { FloatArray(20) { i -> (0.24 * (0.83.pow(i))).toFloat() }.let { arr -> val sum = arr.sum(); FloatArray(20) { arr[it] / sum } } }
    val cumTopP = remember { FloatArray(20).also { cArr -> var acc = 0f; for (i in 0 until 20) { acc += topPWeights[i]; cArr[i] = acc } } }
    val cutIndex = (0 until 20).firstOrNull { cumTopP[it] >= topP - 0.001f } ?: 19
    val topPBarAlpha = FloatArray(20) { i ->
        val a by animateFloatAsState(if (i <= cutIndex) 0.88f else 0.14f, tween(320), label = "topPAlpha$i")
        a
    }
    val topPBarScale = FloatArray(20) { i ->
        val sc by animateFloatAsState(if (i <= cutIndex) 1f else 0.30f, tween(320), label = "topPScale$i")
        sc
    }

    val topKLikelihoods = remember { Random(7).let { rng -> FloatArray(26) { i -> (0.5f + rng.nextFloat() * 0.5f) * (0.90f.pow(i)) } } }
    val litCount = ((topK.coerceIn(1, 200) / 200f).coerceIn(0.04f, 1f) * 26f).roundToInt().coerceIn(1, 26)
    val topKAlpha = FloatArray(26) { i ->
        val a by animateFloatAsState(if (i < litCount) 0.88f else 0.12f, tween(260), label = "topKAlpha$i")
        a
    }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val clk = if (animationsEnabled) clock else 0.5f
        val ut = if (animationsEnabled) unitT else 0.25f
        val twoPi = (2f * PI).toFloat()

        when (key) {
            AdvancedParamKey.TEMPERATURE -> {
                val n = 19
                val sigma = (0.55 + temp * 2.3).toFloat()
                val mean = 5.2f
                val probs = FloatArray(n) { i -> exp(-((i - mean) * (i - mean)) / (2f * sigma * sigma)) }
                val pSum = probs.sum()
                for (i in 0 until n) probs[i] /= pSum
                val maxP = probs.maxOrNull() ?: 1f
                val slot = w / n
                val bw = (slot * 0.56f).coerceAtMost(8.dp.toPx())
                val corner = CornerRadius(bw / 2f, bw / 2f)
                val baseY = h * 0.88f
                for (i in 0 until n) {
                    val rel = probs[i] / maxP
                    val bh = (h * 0.70f * rel).coerceAtLeast(3.dp.toPx())
                    drawRoundRect(
                        color = c.fg.copy(alpha = 0.20f + 0.68f * rel),
                        topLeft = Offset(i * slot + (slot - bw) / 2f, baseY - bh),
                        size = Size(bw, bh),
                        cornerRadius = corner,
                    )
                }
                // Two consecutive samples from the distribution so the ball hops between peaks.
                val hopCycle = clk * 2.6f
                val k0 = hopCycle.toInt()
                val frac = (hopCycle - k0).coerceIn(0f, 1f)
                val eased = frac * frac * (3f - 2f * frac)
                fun drawPick(seed: Int): Int {
                    val r = Random(seed).nextFloat()
                    var acc = 0f
                    for (i in 0 until n) { acc += probs[i]; if (r <= acc) return i }
                    return n - 1
                }
                val aIdx = drawPick(k0 * 1103 + 17)
                val bIdx = drawPick((k0 + 1) * 1103 + 17)
                val fromX = aIdx * slot + slot / 2f
                val toX = bIdx * slot + slot / 2f
                val bx = fromX + (toX - fromX) * eased
                val arcH = sin((frac * PI).toFloat()) * (14.dp.toPx() + (toX - fromX).let { kotlin.math.abs(it) } * 0.25f)
                val by = baseY - h * 0.22f - arcH
                drawCircle(c.fg.copy(alpha = 0.18f), radius = 8.dp.toPx(), center = Offset(bx, by))
                drawCircle(c.fg, radius = 4.2.dp.toPx(), center = Offset(bx, by))
            }

            AdvancedParamKey.TOP_P -> {
                val n = 20
                val slot = w / n
                val bw = (slot * 0.58f).coerceAtMost(9.dp.toPx())
                val baseY = h * 0.86f
                val maxMass = topPWeights.max()
                val corner = CornerRadius(bw / 2f, bw / 2f)
                val boxEndX = (cutIndex + 1) * slot - slot * 0.12f
                drawRoundRect(
                    color = c.fg.copy(alpha = 0.055f),
                    topLeft = Offset(0f, h * 0.06f),
                    size = Size(boxEndX, baseY - h * 0.06f),
                    cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx()),
                )
                for (i in 0 until n) {
                    val mh = h * 0.66f * (topPWeights[i] / maxMass) * topPBarScale[i]
                    val bh = mh.coerceAtLeast(3.dp.toPx())
                    drawRoundRect(
                        color = c.fg.copy(alpha = topPBarAlpha[i]),
                        topLeft = Offset(i * slot + (slot - bw) / 2f, baseY - bh),
                        size = Size(bw, bh),
                        cornerRadius = corner,
                    )
                }
                val ping = 0.5f + 0.5f * sin(clk * twoPi * 0.7f)
                val dotX = slot * 0.5f + ping * (boxEndX - slot).coerceAtLeast(1f)
                drawCircle(c.bg, radius = 5.5.dp.toPx(), center = Offset(dotX, baseY - h * 0.72f))
                drawCircle(c.fg, radius = 4.dp.toPx(), center = Offset(dotX, baseY - h * 0.72f))
            }

            AdvancedParamKey.TOP_K -> {
                val n = 26
                val slot = w / n
                val bw = (slot * 0.56f).coerceAtMost(7.dp.toPx())
                val baseY = h * 0.88f
                val maxL = topKLikelihoods[0]
                val corner = CornerRadius(bw / 2f, bw / 2f)
                for (i in 0 until n) {
                    val bh = (h * 0.72f * (topKLikelihoods[i] / maxL)).coerceAtLeast(3.dp.toPx()) * (0.4f + 0.6f * topKAlpha[i] / 0.88f).coerceIn(0.32f, 1f)
                    drawRoundRect(
                        color = c.fg.copy(alpha = topKAlpha[i]),
                        topLeft = Offset(i * slot + (slot - bw) / 2f, baseY - bh),
                        size = Size(bw, bh),
                        cornerRadius = corner,
                    )
                }
                // Active sampling zone boundary as a soft glowing pill marker.
                val markerX = (litCount * slot - slot * 0.15f).coerceIn(8.dp.toPx(), w)
                drawRoundRect(
                    color = c.fg,
                    topLeft = Offset(markerX - 1.dp.toPx(), h * 0.04f),
                    size = Size(2.dp.toPx(), baseY - h * 0.04f),
                    cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                    alpha = 0.55f,
                )
            }

            AdvancedParamKey.REPETITION_PENALTY -> {
                val cx = w * 0.5f; val cy = h * 0.5f
                val dampReach = (1.0 / (repPen.toDouble().coerceAtLeast(0.5).pow(1.6))).toFloat().coerceIn(0.18f, 1.25f)
                drawCircle(c.fg, radius = 3.5.dp.toPx(), center = Offset(cx, cy))
                for (ring in 0 until 4) {
                    val phase = (ut + ring * 0.25f) % 1f
                    val r = (phase * h * 0.52f * dampReach).coerceAtLeast(2.dp.toPx())
                    val alpha = (1f - phase) * 0.85f
                    drawCircle(c.fg.copy(alpha = alpha.coerceIn(0f, 1f)), radius = r, center = Offset(cx, cy), style = Stroke(width = (2.6.dp.toPx() * (1f - phase * 0.5f))))
                }
                for (k in 0 until 8) {
                    val ang = k * twoPi / 8f
                    val rDot = h * 0.38f * dampReach.coerceAtMost(1f)
                    drawCircle(
                        c.fgSecondary.copy(alpha = 0.5f),
                        radius = 2.dp.toPx(),
                        center = Offset(cx + cos(ang) * rDot, cy + sin(ang) * rDot),
                    )
                }
            }

            AdvancedParamKey.SEED -> {
                val pts = seedPoints
                val starPt = 0
                for (i in pts.indices) {
                    for (j in i + 1 until pts.size) {
                        val a = pts[i]; val b = pts[j]
                        if ((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) < 0.045f) {
                            drawLine(c.fg.copy(alpha = 0.10f), Offset(a.x * w, a.y * h), Offset(b.x * w, b.y * h), strokeWidth = 1.2.dp.toPx(), cap = StrokeCap.Round)
                        }
                    }
                }
                for (i in pts.indices) {
                    val p = pts[i]
                    val ox = sin(clk * 0.8f + i) * 3.dp.toPx()
                    val oy = cos(clk * 0.7f + i * 1.3f) * 3.dp.toPx()
                    drawCircle(c.fg.copy(alpha = if (i % 6 == starPt) 0.95f else 0.65f), radius = if (i % 6 == 0) 3.4.dp.toPx() else 2.1.dp.toPx(), center = Offset(p.x * w + ox, p.y * h + oy))
                }
            }

            AdvancedParamKey.SAMPLE_RATE -> {
                val n = (s.sampleRate / 1200f).roundToInt().coerceIn(12, 44)
                val shift = (clk * 0.12f) % 1f
                val amp = h * 0.28f
                val cy = h * 0.52f
                val curve = Path()
                for (sIdx in 0..80) {
                    val u = sIdx / 80f
                    val y = cy + sin(((u + shift) * twoPi * 1.4f).toFloat()) * amp
                    if (sIdx == 0) curve.moveTo(u * w, y) else curve.lineTo(u * w, y)
                }
                drawPath(curve, c.fg.copy(alpha = 0.25f), style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round))
                for (k in 0..n) {
                    val u = k.toFloat() / n
                    val x = u * w
                    val y = cy + sin(((u + shift) * twoPi * 1.4f).toFloat()) * amp
                    drawLine(c.fg.copy(alpha = 0.20f), Offset(x, cy), Offset(x, y), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(c.fg, radius = 2.5.dp.toPx(), center = Offset(x, y))
                }
            }

            AdvancedParamKey.THREADS -> {
                val n = s.threads.coerceIn(1, 8)
                val laneGap = h / (n + 1f)
                val capW = 26.dp.toPx()
                val capH = (laneGap * 0.46f).coerceIn(4.dp.toPx(), 9.dp.toPx())
                for (i in 0 until n) {
                    val y = laneGap * (i + 1)
                    drawLine(c.fg.copy(alpha = 0.10f), Offset(0f, y), Offset(w, y), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    val u = (ut + i * 0.012f) % 1f
                    val x = u * (w - capW)
                    drawRoundRect(
                        color = c.fg.copy(alpha = 0.85f),
                        topLeft = Offset(x, y - capH / 2f),
                        size = Size(capW, capH),
                        cornerRadius = CornerRadius(capH / 2f, capH / 2f),
                    )
                }
            }

            AdvancedParamKey.CHUNK_FRAMES -> {
                val cf = s.chunkFrames.coerceIn(4, 128).toFloat()
                val blockW = w * (cf / 140f).coerceIn(0.03f, 0.78f)
                val gap = 8.dp.toPx()
                val period = blockW + gap
                val speedPx = 42.dp.toPx() * (18f / cf).coerceIn(0.32f, 3.2f)
                val shift = (clk * speedPx) % period
                val trackY = h * 0.60f
                drawLine(c.fg.copy(alpha = 0.12f), Offset(0f, trackY + h * 0.12f), Offset(w, trackY + h * 0.12f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                var x = -shift
                while (x < w) {
                    val left = x.coerceIn(0f, w)
                    val right = (x + blockW).coerceAtMost(w)
                    if (right - left > 2f) {
                        drawRoundRect(
                            color = c.fg.copy(alpha = 0.85f),
                            topLeft = Offset(left, trackY - h * 0.12f),
                            size = Size(right - left, h * 0.28f),
                            cornerRadius = CornerRadius(h * 0.07f, h * 0.07f),
                        )
                    }
                    x += period
                }
            }

            AdvancedParamKey.STREAMING -> {
                val sOn = s.streaming
                val topA = if (sOn) 0.92f else 0.18f
                val botA = if (!sOn) 0.92f else 0.18f
                val yTop = h * 0.30f
                val yBot = h * 0.74f
                // Top lane: continuous blocks arriving immediately (streaming).
                val trackLeft = 0f
                drawLine(c.fg.copy(alpha = 0.08f), Offset(trackLeft, yTop), Offset(w, yTop), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                val segW = w * 0.15f
                val gap = w * 0.035f
                val period = segW + gap
                val scroll = (clk * 34.dp.toPx()) % period
                var sx = -scroll
                while (sx < w) {
                    val l = sx.coerceAtLeast(0f)
                    val r = (sx + segW).coerceAtMost(w)
                    if (r > l) {
                        drawRoundRect(
                            color = c.fg.copy(alpha = topA),
                            topLeft = Offset(l, yTop - h * 0.085f),
                            size = Size(r - l, h * 0.17f),
                            cornerRadius = CornerRadius(h * 0.04f, h * 0.04f),
                        )
                    }
                    sx += period
                }
                // Bottom lane: empty wait then a single full block appears (non-streaming).
                drawLine(c.fg.copy(alpha = 0.10f), Offset(0f, yBot), Offset(w, yBot), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                if (ut >= 0.72f) {
                    val fade = (1f - (ut - 0.72f) / 0.28f).coerceIn(0f, 1f)
                    drawRoundRect(
                        color = c.fg.copy(alpha = botA * (0.45f + 0.55f * fade)),
                        topLeft = Offset(0f, yBot - h * 0.085f),
                        size = Size(w, h * 0.17f),
                        cornerRadius = CornerRadius(h * 0.04f, h * 0.04f),
                    )
                } else {
                    drawCircle(c.fg.copy(alpha = botA * 0.6f), radius = 2.6.dp.toPx(), center = Offset(w * 0.5f, yBot))
                }
            }

            AdvancedParamKey.MAX_FRAMES -> {
                val ratio = ((s.maxFrames.toFloat() - 32f) / (1024f - 32f)).coerceIn(0f, 1f)
                val gateX = w * (0.16f + 0.74f * ratio)
                val prog = (ut * 1.8f).coerceAtMost(1f) * gateX
                val n = 24
                val slot = w / n
                val bw = (slot * 0.42f).coerceAtMost(5.dp.toPx())
                val baseY = h * 0.82f
                val cy = h * 0.50f
                for (i in 0 until n) {
                    val cxBar = i * slot + slot / 2f
                    val inside = cxBar <= gateX
                    val wave = 0.5f + 0.5f * sin((clk * twoPi * 0.8f - i * 0.45f).toFloat())
                    val bh = if (inside) (h * 0.46f * wave).coerceAtLeast(4.dp.toPx()) else 4.dp.toPx()
                    val alpha = if (cxBar <= prog) 0.90f else if (inside) 0.35f else 0.10f
                    drawRoundRect(
                        color = c.fg.copy(alpha = alpha),
                        topLeft = Offset(cxBar - bw / 2f, cy - bh / 2f),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(bw / 2f, bw / 2f),
                    )
                }
                // Rounded gate bar showing the hard cap.
                drawRoundRect(
                    color = c.fg,
                    topLeft = Offset(gateX - 1.3.dp.toPx(), h * 0.06f),
                    size = Size(2.6.dp.toPx(), h * 0.88f),
                    cornerRadius = CornerRadius(1.3.dp.toPx(), 1.3.dp.toPx()),
                    alpha = 0.85f,
                )
                drawCircle(c.bg, radius = 5.dp.toPx(), center = Offset(prog.coerceIn(0f, w), baseY + h * 0.10f))
            }

            AdvancedParamKey.VOLUME_NORMALIZATION -> {
                val cy = h * 0.5f
                fun envA(u: Float): Float { val e = sin((u * PI).toFloat()); return e * e * 0.95f }
                fun envB(u: Float): Float { val e = sin((u * PI).toFloat()); return e * e * e * e * e * 0.98f }
                fun envC(u: Float): Float { val e = sin((u * PI).toFloat()); return 0.35f * e * e }
                fun targetShape(u: Float): Float { val e = sin((u * PI).toFloat()); return e * e * 0.92f }
                val shapes = listOf(::envA, ::envB, ::envC)
                val strokes = listOf(0.20f, 0.34f, 0.50f)
                // Ceiling guide lines showing uniform target loudness.
                val guideAlpha = 0.12f + 0.38f * normAnim
                val gyTop = cy - h * 0.37f
                val gyBot = cy + h * 0.37f
                drawLine(c.fg.copy(alpha = guideAlpha), Offset(w * 0.06f, gyTop), Offset(w * 0.94f, gyTop), strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)
                drawLine(c.fg.copy(alpha = guideAlpha), Offset(w * 0.06f, gyBot), Offset(w * 0.94f, gyBot), strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)
                for (k in shapes.indices) {
                    val fn = shapes[k]
                    val top = Path()
                    val bot = Path()
                    val steps = 64
                    for (sIdx in 0..steps) {
                        val u = sIdx.toFloat() / steps
                        val raw = fn(u)
                        val target = targetShape(u)
                        val v = (raw + (target - raw) * normAnim) * (h * 0.40f)
                        val x = u * w
                        if (sIdx == 0) { top.moveTo(x, cy - v); bot.moveTo(x, cy + v) }
                        else { top.lineTo(x, cy - v); bot.lineTo(x, cy + v) }
                    }
                    top.lineTo(w, cy + 0.1f); top.lineTo(0f, cy + 0.1f); top.close()
                    drawPath(top, c.fg.copy(alpha = 0.11f + 0.05f * k))
                    drawPath(bot, c.fg.copy(alpha = 0.11f + 0.05f * k))
                    val strokePath = Path()
                    for (sIdx in 0..steps) {
                        val u = sIdx.toFloat() / steps
                        val raw = fn(u)
                        val v = (raw + (targetShape(u) - raw) * normAnim) * (h * 0.40f)
                        if (sIdx == 0) strokePath.moveTo(u * w, cy - v) else strokePath.lineTo(u * w, cy - v)
                    }
                    drawPath(strokePath, c.fg.copy(alpha = strokes[k]), style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round))
                }
            }

            AdvancedParamKey.BACKEND -> {
                val yCpu = h * 0.28f
                val yNn = h * 0.72f
                val cpuAlpha = 0.95f - 0.80f * nnapiAnim
                val nnAlpha = 0.15f + 0.80f * nnapiAnim
                // CPU: sequential chain, single pulse moving node by node.
                val nCpu = 5
                for (i in 0 until nCpu - 1) {
                    val x1 = (i + 0.5f) * w / nCpu
                    val x2 = (i + 1.5f) * w / nCpu
                    drawLine(c.fg.copy(alpha = cpuAlpha * 0.35f), Offset(x1, yCpu), Offset(x2, yCpu), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                }
                for (i in 0 until nCpu) {
                    drawCircle(c.fg.copy(alpha = cpuAlpha), radius = 4.2.dp.toPx(), center = Offset((i + 0.5f) * w / nCpu, yCpu))
                }
                val uSeq = (clk * 1.3f) % 1f
                val posCpu = uSeq * (nCpu - 1)
                val segC = posCpu.toInt().coerceIn(0, nCpu - 2)
                val fC = posCpu - segC
                val pxCpu = ((segC + 0.5f + fC) * w / nCpu)
                drawCircle(c.bg, radius = 6.dp.toPx(), center = Offset(pxCpu, yCpu))
                drawCircle(c.fg.copy(alpha = cpuAlpha), radius = 4.dp.toPx(), center = Offset(pxCpu, yCpu))

                // NNAPI: three parallel lanes with simultaneous pulses.
                val laneOffsets = floatArrayOf(-h * 0.14f, 0f, h * 0.14f)
                for (lane in laneOffsets.indices) {
                    val ly = yNn + laneOffsets[lane] * 0.78f
                    drawLine(c.fg.copy(alpha = nnAlpha * 0.16f), Offset(w * 0.06f, ly), Offset(w * 0.94f, ly), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    val pu = (ut * 1.4f + lane * 0.22f) % 1f
                    val lx = w * 0.06f + pu * (w * 0.88f)
                    drawCircle(c.fg.copy(alpha = nnAlpha), radius = 3.8.dp.toPx(), center = Offset(lx, ly))
                    drawCircle(c.fg.copy(alpha = nnAlpha * 0.55f), radius = 3.2.dp.toPx(), center = Offset(w - lx, ly))
                }
            }

            AdvancedParamKey.MODEL -> {
                val cx = w * 0.5f; val cy = h * 0.5f
                drawCircle(c.fg, radius = 4.5.dp.toPx(), center = Offset(cx, cy))
                val rings = listOf(
                    Triple(h * 0.22f, 7, 1f),
                    Triple(h * 0.34f * (0.45f + 0.55f * largeModel), 12, 1.0f * largeModel),
                    Triple(h * 0.45f * (0.40f + 0.60f * largeModel), 16, largeModel),
                )
                for (rIdx in rings.indices) {
                    val (rad, cnt, alpha) = rings[rIdx]
                    if (alpha < 0.01f) continue
                    val dir = if (rIdx % 2 == 0) 1f else -1f
                    drawCircle(c.fg.copy(alpha = 0.16f * alpha), radius = rad, center = Offset(cx, cy), style = Stroke(width = 1.2.dp.toPx()))
                    for (nIdx in 0 until cnt) {
                        val ang = clk * dir * 0.35f + nIdx * twoPi / cnt + rIdx
                        val px = cx + cos(ang) * rad * 1.35f
                        val py = cy + sin(ang) * rad * 0.86f
                        val p = Offset(px, py)
                        drawCircle(c.fg.copy(alpha = 0.85f * alpha), radius = 2.6.dp.toPx(), center = p)
                    }
                }
            }

            AdvancedParamKey.QUANTIZATION -> {
                val levels = when (s.quantization) {
                    QuantizationOption.INT4 -> 5
                    QuantizationOption.INT8 -> 9
                    QuantizationOption.AUTO -> 14
                    else -> 14
                }
                val cy = h * 0.5f
                val amp = h * 0.32f
                val shift = (clk * 0.3f) % 1f
                val rawPath = Path()
                val qPath = Path()
                val steps = 220
                val stepSize = 2f / (levels - 1)
                var prevY = cy
                for (i in 0..steps) {
                    val u = i.toFloat() / steps
                    val v = sin(((u + shift) * twoPi * 1.5f).toFloat())
                    val qv = kotlin.math.round(v / stepSize) * stepSize
                    val x = u * w
                    val yv = cy - qv * amp
                    if (i == 0) { rawPath.moveTo(x, cy - v * amp); qPath.moveTo(x, yv) }
                    else {
                        rawPath.lineTo(x, cy - v * amp)
                        if (yv != prevY) { qPath.lineTo(x, prevY); qPath.lineTo(x, yv) }
                        else { qPath.lineTo(x, yv) }
                    }
                    prevY = yv
                }
                drawPath(rawPath, c.fg.copy(alpha = 0.22f), style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round))
                drawPath(qPath, c.fg, style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            else -> Unit
        }
    }
}

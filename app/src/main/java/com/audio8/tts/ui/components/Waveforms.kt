package com.audio8.tts.ui.components

import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.SynthesisPhase
import com.audio8.tts.ui.UiFormat
import com.audio8.tts.ui.canSynthesize
import com.audio8.tts.ui.resultReady
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoEasing
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------------------------
// WAV peak extraction (random-access bucket sampling, supports PCM 8/16/24/32 and Float32/64)
// ---------------------------------------------------------------------------------------------

private object WavPeakReader {
    private val cache = LruCache<String, FloatArray>(32)

    suspend fun load(path: String?, buckets: Int): FloatArray = withContext(Dispatchers.IO) {
        if (path.isNullOrBlank()) return@withContext FloatArray(buckets)
        val file = File(path)
        if (!file.isFile || file.length() < 44L) return@withContext FloatArray(buckets)
        val key = "${file.absolutePath}:$buckets:${file.length()}:${file.lastModified()}"
        cache.get(key)?.let { return@withContext it }
        val out = runCatching { compute(file, buckets) }.getOrElse { FloatArray(buckets) }
        cache.put(key, out)
        out
    }

    private fun compute(file: File, buckets: Int): FloatArray {
        RandomAccessFile(file, "r").use { raf ->
            val fileLen = raf.length()
            val head = ByteArray(12)
            raf.readFully(head)
            if (!tagEquals(head, 0, "RIFF") || !tagEquals(head, 8, "WAVE")) return FloatArray(buckets)

            var format = 1
            var channels = 1
            var bits = 16
            var dataOff = -1L
            var dataLen = 0L

            while (raf.filePointer + 8 <= fileLen) {
                val hdr = ByteArray(8)
                raf.readFully(hdr)
                val size = leUInt32(hdr, 4)
                val body = raf.filePointer
                if (size <= 0L || body + size > fileLen + 2L) {
                    if (tagEquals(hdr, 0, "data")) {
                        dataOff = body
                        dataLen = (fileLen - body).coerceAtLeast(0L)
                    }
                    break
                }
                when {
                    tagEquals(hdr, 0, "fmt ") && size >= 16 -> {
                        val fb = ByteArray(minOf(size, 64L).toInt())
                        raf.readFully(fb)
                        format = leU16(fb, 0)
                        channels = leU16(fb, 2).coerceAtLeast(1)
                        bits = leU16(fb, 14)
                        if (format == 0xFFFE && size >= 40) format = leU16(fb, 24)
                    }
                    tagEquals(hdr, 0, "data") -> {
                        dataOff = body
                        dataLen = minOf(size, fileLen - body)
                        break
                    }
                }
                raf.seek(body + size + (size and 1L))
            }

            if (dataOff < 0L || dataLen <= 0L || bits !in listOf(8, 16, 24, 32, 64)) return FloatArray(buckets)
            val bytesPerSample = bits / 8
            val frameBytes = bytesPerSample * channels
            val totalFrames = dataLen / frameBytes
            if (totalFrames <= 0L) return FloatArray(buckets)

            val raw = FloatArray(buckets)
            val sampleBytes = ByteArray(bytesPerSample)
            val channelsToRead = minOf(channels, 2)
            val probesPerBucket = 16
            for (b in 0 until buckets) {
                val fStart = (b.toLong() * totalFrames) / buckets
                val fEnd = maxOf(fStart + 1L, ((b + 1).toLong() * totalFrames) / buckets).coerceAtMost(totalFrames)
                val span = fEnd - fStart
                val stride = maxOf(1L, span / probesPerBucket)
                var peak = 0f
                var posFrame = fStart
                while (posFrame < fEnd) {
                    var pos = dataOff + posFrame * frameBytes
                    var frameMax = 0f
                    for (ch in 0 until channelsToRead) {
                        raf.seek(pos)
                        raf.readFully(sampleBytes)
                        val v = decodeSample(sampleBytes, format, bits)
                        val av = abs(v)
                        if (av > frameMax) frameMax = av
                        pos += bytesPerSample
                    }
                    if (frameMax > peak) peak = frameMax
                    posFrame += stride
                }
                raw[b] = peak
            }

            // Slight neighbor-max smoothing so consonants read as a continuous waveform.
            val smoothed = FloatArray(buckets) { i ->
                max(raw[i], 0.7f * max(raw.getOrElse(i - 1) { 0f }, raw.getOrElse(i + 1) { 0f }))
            }
            val maxVal = smoothed.maxOrNull() ?: 0f
            if (maxVal < 0.004f) return smoothed
            val gain = (0.92f / maxVal).coerceIn(1f, 6f)
            for (i in 0 until buckets) {
                val v = (smoothed[i] * gain).coerceIn(0f, 1f)
                smoothed[i] = if (v < 0.02f) 0f else v.coerceAtLeast(0.07f)
            }
            return smoothed
        }
    }

    private fun decodeSample(b: ByteArray, format: Int, bits: Int): Float {
        return when (format) {
            3 -> when (bits) {
                32 -> java.lang.Float.intBitsToFloat(leInt(b, 0)).coerceIn(-1f, 1f)
                64 -> java.lang.Double.longBitsToDouble(leLong(b, 0)).toFloat().coerceIn(-1f, 1f)
                else -> 0f
            }
            else -> when (bits) {
                8 -> ((b[0].toInt() and 0xFF) - 128) / 128f
                16 -> ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toFloat() / 32768f
                24 -> {
                    var v = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16)
                    if (v and 0x800000 != 0) v = v or -0x1000000
                    v / 8388608f
                }
                32 -> ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toFloat() / 2147483648f
                else -> 0f
            }
        }
    }

    private fun tagEquals(b: ByteArray, off: Int, s: String): Boolean =
        off + 4 <= b.size && b[off] == s[0].code.toByte() && b[off + 1] == s[1].code.toByte() &&
            b[off + 2] == s[2].code.toByte() && b[off + 3] == s[3].code.toByte()

    private fun leU16(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
    private fun leUInt32(b: ByteArray, off: Int): Long = leInt(b, off).toLong() and 0xFFFFFFFFL
    private fun leLong(b: ByteArray, off: Int): Long = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
}

@Composable
fun rememberWavPeaks(path: String?, buckets: Int): FloatArray {
    val peaks by produceState(initialValue = FloatArray(buckets), path, buckets) {
        value = WavPeakReader.load(path, buckets)
    }
    return peaks
}

private class SmoothProgressState(initialMs: Float) {
    var anchorMs: Long = initialMs.toLong()
    var anchorNs: Long = System.nanoTime()
    var displayMs: Float = initialMs
}

/** Frame-interpolated progress fraction in 0..1, read only inside draw blocks. */
@Composable
fun rememberSmoothProgress(isPlaying: Boolean, positionMs: Long, durationMs: Long): () -> Float {
    val holder = remember { SmoothProgressState(positionMs.toFloat()) }
    val frameTick = remember { mutableLongStateOf(0L) }
    val animationsEnabled = LocalAnimationsEnabled.current

    LaunchedEffect(positionMs, isPlaying, durationMs) {
        holder.anchorMs = positionMs
        holder.anchorNs = System.nanoTime()
        if (!isPlaying) holder.displayMs = positionMs.toFloat()
    }
    LaunchedEffect(isPlaying, animationsEnabled) {
        while (isActive && isPlaying) {
            androidx.compose.runtime.withFrameNanos { frameTick.longValue = it }
        }
    }
    return {
        val ignored = frameTick.longValue
        val dur = durationMs.coerceAtLeast(1L)
        val target = if (isPlaying) {
            val elapsedMs = ((System.nanoTime() - holder.anchorNs) / 1_000_000L).coerceAtLeast(0L)
            (holder.anchorMs + elapsedMs).coerceAtMost(dur).toFloat()
        } else positionMs.toFloat().coerceIn(0f, dur.toFloat())
        holder.displayMs = if (animationsEnabled) {
            holder.displayMs + (target - holder.displayMs) * 0.28f
        } else target
        if (kotlin.math.abs(holder.displayMs - target) < 1f) holder.displayMs = target
        (holder.displayMs / dur.toFloat()).coerceIn(0f, 1f)
    }
}

private fun DrawScope.drawBracketFrame(color: Color) {
    val leg = 10.dp.toPx()
    val w = size.width
    val h = size.height
    val s = 1f
    // Top-left
    drawLine(color, Offset(0f, 0f), Offset(leg, 0f), strokeWidth = s)
    drawLine(color, Offset(0f, 0f), Offset(0f, leg), strokeWidth = s)
    // Top-right
    drawLine(color, Offset(w - leg, 0f), Offset(w, 0f), strokeWidth = s)
    drawLine(color, Offset(w, 0f), Offset(w, leg), strokeWidth = s)
    // Bottom-left
    drawLine(color, Offset(0f, h), Offset(leg, h), strokeWidth = s)
    drawLine(color, Offset(0f, h - leg), Offset(0f, h), strokeWidth = s)
    // Bottom-right
    drawLine(color, Offset(w - leg, h), Offset(w, h), strokeWidth = s)
    drawLine(color, Offset(w, h - leg), Offset(w, h), strokeWidth = s)
}

private fun DrawScope.drawBaselineTicks(color: Color, baselineY: Float) {
    drawLine(color, Offset(0f, baselineY), Offset(size.width, baselineY), strokeWidth = 1f)
    val ticks = 33
    val tickColor = color.copy(alpha = (color.alpha * 0.7f).coerceIn(0f, 1f))
    for (i in 0..ticks) {
        val x = size.width * i / ticks
        val tall = if (i % 4 == 0) 5.dp.toPx() else 2.5.dp.toPx()
        drawLine(tickColor, Offset(x, baselineY - tall), Offset(x, baselineY + tall), strokeWidth = 1f)
    }
}

// ---------------------------------------------------------------------------------------------
// Studio wave stage
// ---------------------------------------------------------------------------------------------

@Composable
fun SynthWaveStage(
    state: Audio8UiState,
    actions: Audio8Actions,
    onOpenDetails: () -> Unit,
    onRegenerate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val syn = state.synthesis
    val phase = syn.phase
    val result = syn.result

    val phaseLabel = when (phase) {
        SynthesisPhase.IDLE -> "待机"
        SynthesisPhase.LOADING -> "载入引擎"
        SynthesisPhase.PREPARING -> "预编码"
        SynthesisPhase.GENERATING -> "生成中"
        SynthesisPhase.DECODING -> "解码中"
        SynthesisPhase.COMPLETED -> "已完成"
        SynthesisPhase.ERROR -> "出错"
        SynthesisPhase.CANCELLED -> "已取消"
    }

    val showRegenerate = state.resultReady && result != null && syn.text == result.text
    val durMs = if (state.playback.durationMs > 0L) state.playback.durationMs else (result?.durationMs ?: 0L)
    val rightReadout = when {
        state.playback.isPlaying && state.playback.target == PlaybackTarget.RESULT && phase == SynthesisPhase.COMPLETED ->
            "${UiFormat.clock(state.playback.positionMs)} / ${UiFormat.clock(durMs)}"
        phase.isActive -> "${syn.framesGenerated} 帧"
        state.resultReady && result != null -> UiFormat.durationSec(result.durationMs, 2)
        else -> String.format(Locale.US, "%.1f kHz", state.settings.sampleRate / 1000.0)
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(38.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                phaseLabel,
                style = MonoType.label,
                color = if (phase == SynthesisPhase.ERROR) c.danger else c.fg,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            if (showRegenerate && !phase.isActive) {
                MonoTextButton(
                    text = "重新生成",
                    onClick = onRegenerate,
                    enabled = state.canSynthesize,
                    color = c.fgSecondary,
                )
            }
            Text(
                text = rightReadout,
                style = MonoType.monoSmall,
                color = c.fgSecondary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .then(
                        if (state.resultReady || phase == SynthesisPhase.ERROR) {
                            Modifier.clickable(onClick = onOpenDetails)
                        } else Modifier,
                    )
                    .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            )
        }

        val bracketColor = c.fg.copy(alpha = 0.38f)
        Box(
            Modifier
                .fillMaxWidth()
                .height(104.dp)
                .drawBehind { drawBracketFrame(bracketColor) },
            contentAlignment = Alignment.Center,
        ) {
            val peaks = rememberWavPeaks(if (phase == SynthesisPhase.COMPLETED) result?.audioPath else null, 64)
            val progress = rememberSmoothProgress(
                isPlaying = state.playback.isPlaying && state.playback.target == PlaybackTarget.RESULT,
                positionMs = state.playback.positionMs,
                durationMs = durMs,
            )
            WaveStageCanvas(
                phase = phase,
                amplitudes = syn.amplitudes,
                peaks = peaks,
                progress = progress,
                animationsEnabled = animationsEnabled,
                fg = c.fg,
            )
        }

        if (phase == SynthesisPhase.ERROR) {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = syn.error ?: syn.statusMessage.orEmpty(),
                    style = MonoType.meta,
                    color = c.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clickable(onClick = onOpenDetails),
                )
                Spacer(Modifier.width(8.dp))
                MonoTextButton("重试", onClick = { actions.onSynthesize() }, enabled = state.canSynthesize)
            }
        }
    }
}

@Composable
private fun WaveStageCanvas(
    phase: SynthesisPhase,
    amplitudes: List<Float>,
    peaks: FloatArray,
    progress: () -> Float,
    animationsEnabled: Boolean,
    fg: Color,
) {
    val barCount = 56
    val display = remember { FloatArray(barCount) }
    val targets = remember { FloatArray(barCount) }
    val lastDataNs = remember { mutableLongStateOf(0L) }
    val lastFrameNs = remember { mutableLongStateOf(0L) }
    val frameTick = remember { mutableLongStateOf(0L) }

    // Reveal animation for the finished waveform: bars grow out of the baseline in a left-to-right
    // cascade whenever a new result's peaks arrive (keyed on the peaks array identity).
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(peaks, phase, animationsEnabled) {
        if (phase == SynthesisPhase.COMPLETED && animationsEnabled && peaks.isNotEmpty()) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, MonoMotion.reveal)
        } else {
            reveal.snapTo(1f)
        }
    }

    LaunchedEffect(amplitudes, phase) {
        if (amplitudes.isNotEmpty() && (phase == SynthesisPhase.GENERATING || phase == SynthesisPhase.DECODING || phase.isActive)) {
            val n = minOf(barCount, amplitudes.size)
            for (i in 0 until barCount) {
                val srcIdx = amplitudes.size - n + (i - (barCount - n))
                targets[i] = if (srcIdx >= 0) amplitudes[srcIdx].coerceIn(0f, 1f) else 0f
            }
            lastDataNs.longValue = System.nanoTime()
        } else if (amplitudes.isEmpty()) {
            for (i in 0 until barCount) targets[i] = 0f
        }
    }

    val tickerActive = phase.isActive
    LaunchedEffect(tickerActive, animationsEnabled) {
        if (!tickerActive) return@LaunchedEffect
        lastFrameNs.longValue = System.nanoTime()
        while (isActive) {
            if (!animationsEnabled) {
                kotlinx.coroutines.delay(120L)
            } else {
                androidx.compose.runtime.withFrameNanos { now ->
                    frameTick.longValue = now
                }
            }
            val now = System.nanoTime()
            val dt = ((now - lastFrameNs.longValue).coerceIn(1_000_000L, 100_000_000L)) / 1_000_000_000f
            lastFrameNs.longValue = now
            val idleMs = (now - lastDataNs.longValue) / 1_000_000L
            // Critically-damped exponential approach: fast attack, soft settle, zero wobble.
            val alpha = 1f - exp(-dt * 16f)
            for (i in 0 until barCount) {
                val target = if (idleMs > 220L) targets[i] * 0.95f else targets[i]
                if (idleMs > 220L) targets[i] = target
                display[i] += (target - display[i]) * alpha
                if (display[i] < 0.002f) display[i] = 0f
            }
        }
    }

    val scanning = phase == SynthesisPhase.LOADING || phase == SynthesisPhase.PREPARING
    val scanAnim = if (scanning && animationsEnabled) {
        val tr = rememberInfiniteTransition(label = "scan")
        tr.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(MonoMotion.scan, RepeatMode.Reverse),
            label = "scanPos",
        )
    } else null
    // Soft breathing pulse for the live-generation marker.
    val pulse = if (animationsEnabled) {
        val tr = rememberInfiniteTransition(label = "livePulse")
        tr.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 760, easing = LinearEasing), RepeatMode.Reverse),
            label = "livePulseValue",
        )
    } else null

    val baselineColor = fg.copy(alpha = 0.24f)
    Canvas(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f

        if (phase == SynthesisPhase.COMPLETED && peaks.isNotEmpty()) {
            drawBaselineTicks(baselineColor.copy(alpha = 0.16f), cy)
            val p = progress()
            val n = peaks.size
            val gap = w / n
            val barW = (gap * 0.52f).coerceIn(2.dp.toPx(), 5.dp.toPx())
            val maxBarH = h * 0.86f
            val minBar = 2.dp.toPx()
            val rv = if (animationsEnabled) reveal.value else 1f
            // Staggered rise: leading bars reach full height first, the tail fans in behind them.
            fun barHeight(i: Int): Float {
                val stagger = (i.toFloat() / n.toFloat()) * 0.55f
                val t = ((rv * (1f + 0.55f)) - stagger).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t) * (1f - t)
                return max(minBar, peaks[i] * maxBarH * eased)
            }
            // Pass 1 — whole waveform, dimmed.
            for (i in 0 until n) {
                val bh = barHeight(i)
                val x = i * gap + (gap - barW) / 2f
                drawRoundRect(
                    color = fg.copy(alpha = 0.22f),
                    topLeft = Offset(x, cy - bh / 2f),
                    size = Size(barW, bh),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
                )
            }
            // Pass 2 — everything left of the playhead is drawn at full strength. Clipping the same
            // bars instead of per-bar binary fill makes the playhead sweep across bars continuously.
            val playX = (w * p).coerceIn(0f, w)
            if (p > 0.0004f) {
                clipRect(left = 0f, top = 0f, right = playX, bottom = h) {
                    for (i in 0 until n) {
                        val bh = barHeight(i)
                        val x = i * gap + (gap - barW) / 2f
                        drawRoundRect(
                            color = fg,
                            topLeft = Offset(x, cy - bh / 2f),
                            size = Size(barW, bh),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
                        )
                    }
                }
            }
            if (p > 0.001f) {
                // Soft light spill around the playhead, then a hairline with faded ends and a knob.
                val haloW = 18.dp.toPx()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(fg.copy(alpha = 0f), fg.copy(alpha = 0.10f), fg.copy(alpha = 0f)),
                        startX = playX - haloW,
                        endX = playX + haloW,
                    ),
                    topLeft = Offset(playX - haloW, h * 0.05f),
                    size = Size(haloW * 2f, h * 0.90f),
                )
                drawLine(
                    brush = Brush.verticalGradient(
                        colors = listOf(fg.copy(alpha = 0f), fg, fg, fg.copy(alpha = 0f)),
                        startY = h * 0.04f,
                        endY = h * 0.96f,
                    ),
                    start = Offset(playX, h * 0.04f),
                    end = Offset(playX, h * 0.96f),
                    strokeWidth = 1.5.dp.toPx(),
                )
                drawCircle(fg, radius = 2.4.dp.toPx(), center = Offset(playX, h * 0.045f))
            }
            return@Canvas
        }

        drawBaselineTicks(baselineColor, cy)

        when {
            scanning -> {
                // Three trailing bands give the scan a comet-like smear instead of a lone block.
                val bandW = 56.dp.toPx()
                val travel = w + bandW
                val base = scanAnim?.value ?: 0.5f
                for (k in 0..2) {
                    val pp = base - k * 0.06f
                    val left = pp * travel - bandW
                    val bw = bandW * (1f - k * 0.18f)
                    val a = 0.95f * (1f - k * 0.36f)
                    val brush = Brush.horizontalGradient(
                        colors = listOf(fg.copy(alpha = 0f), fg.copy(alpha = a), fg.copy(alpha = 0f)),
                        startX = left,
                        endX = left + bw,
                    )
                    drawRect(brush, topLeft = Offset(left, cy - 1.dp.toPx()), size = Size(bw, 2.dp.toPx()))
                }
            }
            phase == SynthesisPhase.GENERATING || phase == SynthesisPhase.DECODING -> {
                val tick = frameTick.longValue
                if (!animationsEnabled) {
                    // Static honest readout of latest real amplitudes when animations disabled.
                    val n = minOf(barCount, amplitudes.size)
                    for (i in 0 until n) {
                        display[barCount - n + i] = amplitudes[amplitudes.size - n + i].coerceIn(0f, 1f)
                    }
                }
                val gap = w / barCount
                val barW = (gap * 0.55f).coerceIn(1.8.dp.toPx(), 2.8.dp.toPx())
                val maxBarH = h * 0.86f
                var newest = -1
                for (i in 0 until barCount) {
                    val v = display[i]
                    if (v > 0.01f) newest = i
                    val bh = max(2.dp.toPx(), v * maxBarH)
                    val x = i * gap + (gap - barW) / 2f
                    val alpha = 0.28f + 0.72f * (i.toFloat() / (barCount - 1))
                    drawRoundRect(
                        color = fg.copy(alpha = alpha),
                        topLeft = Offset(x, cy - bh / 2f),
                        size = Size(barW, bh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
                    )
                }
                // Leading-edge dot hovering over the newest sample, breathing while audio streams in.
                if (newest >= 0) {
                    val nx = newest * gap + gap / 2f
                    val pa = 0.45f + 0.55f * (pulse?.value ?: 1f)
                    drawCircle(fg.copy(alpha = pa), radius = 1.8.dp.toPx(), center = Offset(nx.coerceAtMost(w - 2.dp.toPx()), 5.dp.toPx()))
                }
                // Latest position marker square, gently pulsing.
                val markerX = w - barW
                val ma = 0.35f + 0.65f * (pulse?.value ?: 1f)
                drawRect(fg.copy(alpha = ma), topLeft = Offset(markerX, 4.dp.toPx()), size = Size(barW, barW))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Live microphone waveform for clone recording
// ---------------------------------------------------------------------------------------------

@Composable
fun RecordingWaveform(
    level: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val count = 40
    val targets = remember { FloatArray(count) }
    val display = remember { FloatArray(count) }
    val frameTick = remember { mutableLongStateOf(0L) }
    // Peak hold: the highest recent level, slowly decaying, drawn as a hairline above the bars.
    var heldPeak by remember { mutableFloatStateOf(0f) }
    var peakHoldNs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(level) {
        if (active) {
            for (i in 0 until count - 1) targets[i] = targets[i + 1]
            // Gentle compression so quiet syllables stay visible without clipping loud ones.
            val shaped = level.coerceIn(0f, 1f).pow(0.8f)
            targets[count - 1] = shaped
            val now = System.nanoTime()
            if (shaped >= heldPeak || now - peakHoldNs > 700_000_000L) {
                heldPeak = shaped
                peakHoldNs = now
            }
        } else {
            for (i in 0 until count) targets[i] = 0f
            heldPeak = 0f
        }
    }

    LaunchedEffect(active, animationsEnabled) {
        while (isActive) {
            if (animationsEnabled) {
                androidx.compose.runtime.withFrameNanos { frameTick.longValue = it }
            } else {
                kotlinx.coroutines.delay(100L)
            }
            val dt = 1f / 60f
            val alpha = 1f - exp(-dt * 22f)
            val decay = 1f - exp(-dt * 0.9f)
            for (i in 0 until count) {
                display[i] += (targets[i] - display[i]) * alpha
                if (display[i] < 0.002f) display[i] = 0f
            }
            heldPeak *= (1f - decay)
            if (!active && display.maxOrNull()!! < 0.005f && heldPeak < 0.005f) break
        }
    }

    Canvas(modifier.fillMaxWidth().height(96.dp)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val minBar = 2.dp.toPx()
        // Center hairline + symmetric tick marks.
        drawLine(c.hairlineStrong, Offset(0f, cy), Offset(w, cy), strokeWidth = 1f)
        val tick = frameTick.longValue
        val gap = w / count
        val barW = (gap * 0.44f).coerceIn(2.dp.toPx(), 3.5.dp.toPx())
        val maxBarH = h * 0.92f
        for (i in 0 until count) {
            val v = display[i]
            // Soft mirrored reflection underneath (very faint) adds depth without color.
            val reflH = max(0f, v * maxBarH * 0.22f)
            if (reflH > minBar) {
                val x = i * gap + (gap - barW) / 2f
                drawRoundRect(
                    color = c.fg.copy(alpha = 0.10f),
                    topLeft = Offset(x, cy + (max(minBar, v * maxBarH) / 2f) + 1.5.dp.toPx()),
                    size = Size(barW, reflH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
                )
            }
            val bh = max(minBar, v * maxBarH)
            val x = i * gap + (gap - barW) / 2f
            drawRoundRect(
                color = c.fg.copy(alpha = 0.30f + 0.70f * (i.toFloat() / (count - 1))),
                topLeft = Offset(x, cy - bh / 2f),
                size = Size(barW, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
            )
        }
        // Live level marker on the newest sample: a small dot that rides the wave's leading edge.
        if (active) {
            val headH = max(minBar, display[count - 1] * maxBarH)
            val hx = (count - 1) * gap + gap / 2f
            drawCircle(c.fg, radius = 2.dp.toPx(), center = Offset(hx.coerceAtMost(w - 2.dp.toPx()), cy - headH / 2f - 5.dp.toPx()))
        }
        // Peak-hold hairline with faded ends.
        if (heldPeak > 0.06f) {
            val peakY = (cy - heldPeak * maxBarH / 2f).coerceAtLeast(1.dp.toPx())
            drawLine(
                brush = Brush.horizontalGradient(
                    listOf(c.fg.copy(alpha = 0f), c.fg.copy(alpha = 0.45f), c.fg.copy(alpha = 0.45f), c.fg.copy(alpha = 0f)),
                ),
                start = Offset(0f, peakY),
                end = Offset(w, peakY),
                strokeWidth = 1f,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Compact static preview waveform (clone draft / voice preview)
// ---------------------------------------------------------------------------------------------

@Composable
fun PreviewWaveform(
    audioPath: String?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
    buckets: Int = 56,
    playingColor: Color = LocalMonoColors.current.fg,
) {
    val c = LocalMonoColors.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val peaks = rememberWavPeaks(audioPath, buckets)
    val progress = rememberSmoothProgress(isPlaying, positionMs, durationMs)
    // Bars breathe up from the baseline when audio data arrives (not when it is empty).
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(audioPath, peaks, animationsEnabled) {
        if (peaks.any { it > 0f }) {
            if (animationsEnabled) {
                reveal.snapTo(0f)
                reveal.animateTo(1f, MonoMotion.reveal)
            } else {
                reveal.snapTo(1f)
            }
        } else {
            reveal.snapTo(1f)
        }
    }
    Canvas(modifier.fillMaxWidth().height(44.dp)) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        val n = buckets
        val gap = w / n
        val barW = (gap * 0.5f).coerceIn(1.5.dp.toPx(), 3.5.dp.toPx())
        val p = progress()
        val playX = w * p
        val rv = if (animationsEnabled) reveal.value else 1f
        val minBar = 2.dp.toPx()
        fun barHeight(i: Int): Float {
            val stagger = (i.toFloat() / n) * 0.5f
            val t = ((rv * 1.5f) - stagger).coerceIn(0f, 1f)
            val eased = 1f - (1f - t) * (1f - t)
            val v = peaks.getOrElse(i) { 0f }
            return max(minBar, v * h * 0.92f * eased)
        }
        for (i in 0 until n) {
            val bh = barHeight(i)
            val x = i * gap + (gap - barW) / 2f
            drawRoundRect(
                color = c.fg.copy(alpha = 0.22f),
                topLeft = Offset(x, cy - bh / 2f),
                size = Size(barW, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
            )
        }
        if (p > 0.0005f) {
            clipRect(left = 0f, top = 0f, right = playX, bottom = h) {
                for (i in 0 until n) {
                    val bh = barHeight(i)
                    val x = i * gap + (gap - barW) / 2f
                    drawRoundRect(
                        color = playingColor,
                        topLeft = Offset(x, cy - bh / 2f),
                        size = Size(barW, bh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }
            if (isPlaying) {
                drawLine(
                    color = playingColor,
                    start = Offset(playX, h * 0.06f),
                    end = Offset(playX, h * 0.94f),
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

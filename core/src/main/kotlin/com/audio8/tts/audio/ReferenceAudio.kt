package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Quality grade of a reference recording, derived from raw input before any conditioning. */
enum class ReferenceQuality(val label: String, val advice: String) {
    GOOD("音质良好", ""),
    LOW("音量偏小", "已自动增益"),
    CLIPPED("检测到削波", "建议重录"),
    SILENT("近乎无声", "建议重录"),
}

/** Input/output diagnostics captured while conditioning a reference recording. */
data class ReferenceReport(
    val inputPeak: Float,
    val inputRmsDbfs: Float,
    val clippedRatio: Float,
    val clipped: Boolean,
    val trimmedHeadMs: Int,
    val trimmedTailMs: Int,
    val outputPeak: Float,
    val outputRmsDbfs: Float,
    val quality: ReferenceQuality,
)

data class CleanedReference(val samples: FloatArray, val report: ReferenceReport)

/**
 * Conditions a raw microphone recording / imported clip before it is stored as a voice reference
 * or fed to the codec voice encoder.
 *
 * Why this exists: the voice encoder is very sensitive to DC offset, rumble, dead air and clipped
 * (overloaded) input. A recording that clips on the phone used to be saved as-is and produced
 * unstable, buzzing synthesis; dead air at the head also shifted the prompt alignment.
 *
 * Chain (all pure Kotlin, O(n), safe for 30 s+ clips at any sample rate):
 *  1. leading & trailing silence trim on the raw signal with 80 ms guard (keeps at least 400 ms);
 *  2. DC offset removal;
 *  3. 2nd-order high-pass at 60 Hz (rumble / handling noise);
 *  4. soft-knee limiter for overloaded peaks (tames hard clipping distortion);
 *  5. short raised-cosine edge fades (8 ms in / 20 ms out) to avoid start/stop clicks;
 *  6. gain to -3 dBFS peak measured after fades (skipped for near-silent input so noise is never
 *     amplified to full scale).
 */
object ReferenceAudio {
    const val TARGET_PEAK_DBFS = -3.0
    private const val CLIP_LEVEL = 0.985f
    private const val SILENT_PEAK = 0.02f
    private const val LOW_PEAK = 0.10f
    private const val HIGH_PASS_HZ = 60.0
    private const val GUARD_MS = 80

    fun clean(samples: FloatArray, sampleRate: Int): CleanedReference {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        val n = samples.size
        if (n == 0) {
            return CleanedReference(FloatArray(0), ReferenceReport(0f, -120f, 0f, false, 0, 0, 0f, -120f, ReferenceQuality.SILENT))
        }
        val work = FloatArray(n)
        var peak = 0f
        var clippedCount = 0
        var run = 0
        var hardClipped = false
        var rawSum = 0.0
        for (i in 0 until n) {
            val raw = samples[i]
            val v = if (raw.isFinite()) raw else 0f
            work[i] = v
            rawSum += v.toDouble() * v
            val a = abs(v)
            if (a > peak) peak = a
            if (a >= CLIP_LEVEL) {
                clippedCount++
                run++
                if (run >= 3) hardClipped = true
            } else {
                run = 0
            }
        }
        val inputRms = sqrt(rawSum / n)
        val clippedRatio = clippedCount.toFloat() / n
        val clipped = clippedRatio >= 0.0008f || hardClipped

        // 1. Trim silence on the raw signal (before any filter can smear transients into silence).
        val win = max(1, sampleRate / 50)
        val windows = (n + win - 1) / win
        val env = FloatArray(windows)
        var rawPeak = 0f
        for (w in 0 until windows) {
            var m = 0f
            val from = w * win
            val to = min(n, from + win)
            for (i in from until to) {
                val a = abs(work[i])
                if (a > m) m = a
            }
            env[w] = m
            if (m > rawPeak) rawPeak = m
        }
        var start = 0
        var end = n
        if (rawPeak >= 0.01f && windows > 1) {
            val threshold = max(0.004f, rawPeak * 0.02f)
            var first = 0
            while (first < windows && env[first] < threshold) first++
            var last = windows - 1
            while (last > first && env[last] < threshold) last--
            if (first <= last) {
                val pad = sampleRate * GUARD_MS / 1000
                val s = max(0, first * win - pad)
                val e = min(n, (last + 1) * win + pad)
                val minKeep = min(n, (sampleRate * 0.4).toInt().coerceAtLeast(1))
                if (e - s >= minKeep) {
                    start = s
                    end = e
                }
            }
        }
        val len = end - start
        var out = FloatArray(len)
        System.arraycopy(work, start, out, 0, len)

        // 2. DC removal.
        var sum = 0.0
        for (v in out) sum += v
        val dc = (sum / len).toFloat()
        for (i in 0 until len) out[i] -= dc

        // 3. High-pass (RBJ HPF, Q≈0.707), double precision transposed direct form II.
        highPass(out, sampleRate, HIGH_PASS_HZ, 0.7071)

        // 4. Soft-knee limiter for overloaded peaks.
        var outPeak = 0f
        for (v in out) { val a = abs(v); if (a > outPeak) outPeak = a }
        if (outPeak > 0.9f) {
            val knee = 0.84f
            val ceiling = 0.99f
            val span = (ceiling - knee).toDouble()
            var limitedPeak = 0f
            for (i in out.indices) {
                val v = out[i]
                val a = abs(v)
                if (a > knee) {
                    val y = (knee + span * tanh((a - knee) / span)).toFloat()
                    out[i] = if (v < 0f) -y else y
                    if (y > limitedPeak) limitedPeak = y
                } else if (a > limitedPeak) {
                    limitedPeak = a
                }
            }
            outPeak = limitedPeak
        }

        // 5. Edge fades (8 ms in / 20 ms out).
        val fadeIn = min(len, (sampleRate * 0.008).toInt())
        val fadeOut = min(len, (sampleRate * 0.020).toInt())
        for (i in 0 until fadeIn) out[i] *= (0.5 - 0.5 * cos(PI * (i + 1) / (fadeIn + 1))).toFloat()
        for (i in 0 until fadeOut) out[len - 1 - i] *= (0.5 - 0.5 * cos(PI * (i + 1) / (fadeOut + 1))).toFloat()

        // 6. Normalize to target peak measured after fades; never amplify near-silence to full scale.
        var fadedPeak = 0f
        for (v in out) { val a = abs(v); if (a > fadedPeak) fadedPeak = a }
        if (peak >= SILENT_PEAK && fadedPeak > 1e-4f) {
            val target = 10.0.pow(TARGET_PEAK_DBFS / 20.0).toFloat()
            val gain = target / fadedPeak
            for (i in out.indices) out[i] *= gain
        }
        var finalPeak = 0f
        var outSum = 0.0
        for (v in out) { val a = abs(v); if (a > finalPeak) finalPeak = a; outSum += v.toDouble() * v }
        val outRms = sqrt(outSum / len)
        val quality = when {
            peak < SILENT_PEAK -> ReferenceQuality.SILENT
            clipped -> ReferenceQuality.CLIPPED
            peak < LOW_PEAK -> ReferenceQuality.LOW
            else -> ReferenceQuality.GOOD
        }
        val report = ReferenceReport(
            inputPeak = peak,
            inputRmsDbfs = dbfs(inputRms),
            clippedRatio = clippedRatio,
            clipped = clipped,
            trimmedHeadMs = (start * 1000 / sampleRate),
            trimmedTailMs = ((n - end) * 1000 / sampleRate),
            outputPeak = finalPeak,
            outputRmsDbfs = dbfs(outRms),
            quality = quality,
        )
        return CleanedReference(out, report)
    }

    private fun dbfs(v: Double): Float = if (v <= 1e-6) -120f else (20.0 * log10(v)).toFloat()

    private fun highPass(buf: FloatArray, sampleRate: Int, freqHz: Double, q: Double) {
        val f0 = freqHz.coerceAtMost(sampleRate * 0.25)
        val w0 = 2.0 * PI * f0 / sampleRate
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        val b0 = (1.0 + cosW0) / 2.0 / a0
        val b1 = -(1.0 + cosW0) / a0
        val b2 = b0
        val a1 = -2.0 * cosW0 / a0
        val a2 = (1.0 - alpha) / a0
        var z1 = 0.0
        var z2 = 0.0
        for (i in buf.indices) {
            val x = buf[i].toDouble()
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            buf[i] = y.toFloat()
        }
    }
}

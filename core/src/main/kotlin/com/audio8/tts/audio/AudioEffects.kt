package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Offline, dependency-free audio effects on normalized mono float PCM.
 *
 * Speed and pitch are independent: speed uses WSOLA (waveform-similarity
 * overlap-add) without resampling, while pitch uses a band-limited resample
 * followed by WSOLA to restore the original duration. No effect changes the
 * caller's arrays. Non-finite input samples are treated as silence.
 */
object AudioEffects {
    private const val MIN_SPEED = 0.5f
    private const val MAX_SPEED = 2.0f
    private const val MIN_SEMITONES = -12f
    private const val MAX_SEMITONES = 12f
    private const val HOP_SECONDS = 0.015
    private const val MIN_HOP = 32

    /**
     * Scales the signal so its largest absolute sample equals [targetDbfs].
     * The target is constrained to at most 0 dBFS. Exact digital silence is
     * returned unchanged (as a copy), never boosted.
     */
    fun normalizePeak(samples: FloatArray, targetDbfs: Double = -1.0): FloatArray {
        require(targetDbfs.isFinite() && targetDbfs <= 0.0) {
            "targetDbfs must be finite and no greater than 0 dBFS, got $targetDbfs"
        }
        var peak = 0.0
        for (sample in samples) {
            if (sample.isFinite()) peak = max(peak, abs(sample.toDouble()))
        }
        val out = FloatArray(samples.size)
        if (peak == 0.0) {
            for (i in samples.indices) if (samples[i].isFinite()) out[i] = samples[i]
            return out
        }
        val gain = 10.0.pow(targetDbfs / 20.0) / peak
        for (i in samples.indices) {
            val sample = samples[i]
            if (sample.isFinite()) out[i] = (sample * gain).toFloat()
        }
        return out
    }

    /**
     * WSOLA time-scale modification, preserving pitch.
     *
     * [speed] must be in 0.5..2.0. The output has about `samples.size / speed`
     * samples at the same [sampleRate]. A fixed synthesis hop of about 15 ms
     * is overlapped with a twice-as-long Hann window; analysis hops advance at
     * `hop × speed`, so faster playback consumes the source faster and the output
     * lasts `samples.size / speed` samples. Each analysis frame is selected within a bounded search
     * region to maximize normalized waveform correlation with the natural
     * continuation of the preceding selected frame. The overlapping frames are
     * summed and divided by their accumulated window weights.
     *
     * This is an offline operation: memory use is O(output length) and the
     * work is O(frames × window × search candidates).
     */
    fun changeSpeed(samples: FloatArray, sampleRate: Int, speed: Float): FloatArray {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(speed.isFinite() && speed >= MIN_SPEED && speed <= MAX_SPEED) {
            "speed must be in $MIN_SPEED..$MAX_SPEED, got $speed"
        }
        if (samples.isEmpty()) return FloatArray(0)
        if (speed == 1f) return samples.copyOf()
        val inputLength = samples.size
        val outputLength = (inputLength.toDouble() / speed).roundToInt().coerceAtLeast(1)
        val source = FloatArray(inputLength) { i -> samples[i].takeIf { it.isFinite() } ?: 0f }
        val hop = max(MIN_HOP, (sampleRate * HOP_SECONDS).roundToInt())
        val windowLength = 2 * hop
        val window = FloatArray(windowLength) { j -> (0.5 - 0.5 * cos(2.0 * PI * (j + 0.5) / windowLength)).toFloat() }
        val windowSum = window.sumOf { it.toDouble() }.toFloat()
        val analysisStep = hop.toDouble() * speed.toDouble()
        val tolerance = max(1, (analysisStep / 2.0).roundToInt())
        val prefixEnergy = DoubleArray(inputLength + 1)
        for (i in 0 until inputLength) {
            val v = source[i].toDouble()
            prefixEnergy[i + 1] = prefixEnergy[i] + v * v
        }
        val output = FloatArray(outputLength)
        val weights = FloatArray(outputLength)
        val frameCount = (outputLength - 1) / hop + 1
        var previousStart = 0
        for (frame in 0 until frameCount) {
            val outputStart = frame * hop
            val nominal = (frame * analysisStep).roundToInt()
            var start = nominal
            if (frame > 0) {
                // Match candidate frame onsets against the previous frame's
                // natural continuation one synthesis hop later.
                val targetStart = previousStart + hop
                val targetEnd = min(inputLength, targetStart + hop)
                val targetEnergy = if (targetStart < targetEnd) {
                    prefixEnergy[targetEnd] - prefixEnergy[targetStart]
                } else 0.0
                if (targetEnergy > 1e-12) {
                    val lo = max(-tolerance, -nominal)
                    val hi = min(tolerance, max(0, inputLength - 1) - nominal)
                    if (lo <= hi) {
                        val stride = max(1, tolerance / 40)
                        var bestOffset = 0
                        var bestScore = -1.0
                        var offset = lo
                        while (offset <= hi) {
                            val score = wsolaScore(source, prefixEnergy, targetStart, targetEnd, targetEnergy, nominal + offset, hop)
                            if (score > bestScore) {
                                bestScore = score
                                bestOffset = offset
                            }
                            offset += stride
                        }
                        // Refine around the coarse maximum, including offsets
                        // between the last coarse candidate and hi.
                        val fineLo = max(lo, bestOffset - stride + 1)
                        val fineHi = min(hi, bestOffset + stride - 1)
                        for (candidate in fineLo..fineHi) {
                            val score = wsolaScore(source, prefixEnergy, targetStart, targetEnd, targetEnergy, nominal + candidate, hop)
                            if (score > bestScore) {
                                bestScore = score
                                bestOffset = candidate
                            }
                        }
                        start = nominal + bestOffset
                    }
                }
            }
            previousStart = start
            var j = 0
            while (j < windowLength && outputStart + j < outputLength) {
                val inputIndex = start + j
                if (inputIndex in 0 until inputLength) {
                    val w = window[j]
                    output[outputStart + j] += w * source[inputIndex]
                    weights[outputStart + j] += w
                }
                j++
            }
        }
        for (i in 0 until outputLength) {
            val w = weights[i]
            output[i] = if (w > 1e-7f) output[i] / w else 0f
        }
        return output
    }

    private fun wsolaScore(
        source: FloatArray,
        prefixEnergy: DoubleArray,
        targetStart: Int,
        targetEnd: Int,
        targetEnergy: Double,
        candidateStart: Int,
        length: Int,
    ): Double {
        if (candidateStart < 0 || candidateStart >= source.size) return -1.0
        val candidateEnd = min(source.size, candidateStart + length)
        val candidateEnergy = prefixEnergy[candidateEnd] - prefixEnergy[candidateStart]
        if (candidateEnergy <= 1e-12) return -1.0
        val overlapLength = min(targetEnd - targetStart, candidateEnd - candidateStart)
        var dot = 0.0
        for (j in 0 until overlapLength) {
            dot += source[targetStart + j].toDouble() * source[candidateStart + j].toDouble()
        }
        return dot / sqrt(targetEnergy * candidateEnergy)
    }

    /**
     * Independent pitch shift in equal-tempered semitones, -12..12 inclusive.
     * Positive values raise pitch, negative values lower it, and the returned
     * array has exactly the input length (duration is preserved).
     *
     * Implementation: resample by `r = 2^(-semitones/12)` (changing length and
     * pitch together), then WSOLA with speed `r` to restore the duration while
     * retaining the new pitch. At 0 semitones this is an exact copy.
     */
    fun shiftPitch(samples: FloatArray, sampleRate: Int, semitones: Float): FloatArray {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(semitones.isFinite() && semitones >= MIN_SEMITONES && semitones <= MAX_SEMITONES) {
            "semitones must be in $MIN_SEMITONES..$MAX_SEMITONES, got $semitones"
        }
        if (samples.isEmpty()) return FloatArray(0)
        if (semitones == 0f) return samples.copyOf()
        val ratio = 2.0.pow(-semitones.toDouble() / 12.0)
        val resampled = Resampler.resampleByRatio(samples, ratio)
        val restored = changeSpeed(resampled, sampleRate, ratio.toFloat())
        return restored.copyOf(samples.size)
    }

    /**
     * Transparent safety limiter: samples below [knee] (90% of [ceiling]) are untouched; above it the
     * curve bends with tanh so the output never exceeds [ceiling]. Used after EQ boosts when peak
     * normalization is off, so the result can never wrap or hard-clip on playback.
     */
    fun softLimit(samples: FloatArray, ceiling: Float = 0.98f): FloatArray {
        require(ceiling.isFinite() && ceiling > 0.05f && ceiling <= 1f) { "ceiling must be in (0.05, 1], got $ceiling" }
        val knee = ceiling * 0.9f
        val span = (ceiling - knee).toDouble()
        val out = FloatArray(samples.size)
        for (i in samples.indices) {
            val s = samples[i]
            if (!s.isFinite()) continue
            val a = abs(s)
            out[i] = if (a <= knee) s else (sign(s) * (knee + span * tanh((a - knee) / span))).toFloat()
        }
        return out
    }

    /**
     * Short raised-cosine fades on both edges. Removes start/stop pops when a clip begins or ends on
     * a non-zero sample (decoder tails, trimmed references, playback stop). With tiny durations
     * (default 3 ms in / 14 ms out) speech is unaffected.
     */
    fun fadeEdges(samples: FloatArray, sampleRate: Int, fadeInMs: Float = 3f, fadeOutMs: Float = 14f): FloatArray {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(fadeInMs >= 0f && fadeOutMs >= 0f && fadeInMs.isFinite() && fadeOutMs.isFinite()) {
            "fade durations must be finite and non-negative"
        }
        val out = samples.copyOf()
        val n = out.size
        if (n == 0) return out
        val fadeIn = min(n, (sampleRate * fadeInMs / 1000.0).roundToInt())
        val fadeOut = min(n, (sampleRate * fadeOutMs / 1000.0).roundToInt())
        for (i in 0 until fadeIn) {
            val g = (0.5 - 0.5 * cos(PI * i / fadeIn)).toFloat()
            if (out[i].isFinite()) out[i] *= g else out[i] = 0f
        }
        for (i in 0 until fadeOut) {
            val idx = n - 1 - i
            val g = (0.5 - 0.5 * cos(PI * i / fadeOut)).toFloat()
            if (out[idx].isFinite()) out[idx] *= g else out[idx] = 0f
        }
        return out
    }

    /**
     * Combined effect chain, applied in this documented order:
     * 1. [shiftPitch] (preserves duration; skipped for 0 semitones);
     * 2. [changeSpeed] (changes duration by /speed; skipped for speed 1);
     * 3. [ToneEqualizer] for [tone] (exact bypass for [TonePreset.NATURAL]);
     * 4. [fadeEdges] when [edgeFadeMs] > 0 (click-free clip start / end, first/last sample are 0);
     * 5. [normalizePeak] (optional final peak scaling) or [softLimit] guard when EQ is active
     *    without normalization.
     *
     * Empty input yields an empty array. Speed must be 0.5..2.0, pitch -12..12 semitones.
     * With the default parameters (NATURAL, edgeFadeMs = 0) this is the original chain and
     * normalization last guarantees the requested output peak exactly.
     */
    fun process(
        samples: FloatArray,
        sampleRate: Int,
        speed: Float,
        pitchSemitones: Float,
        normalize: Boolean,
        targetDbfs: Double = -1.0,
        tone: TonePreset = TonePreset.NATURAL,
        edgeFadeMs: Float = 0f,
    ): FloatArray {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
        require(speed.isFinite() && speed >= MIN_SPEED && speed <= MAX_SPEED) {
            "speed must be in $MIN_SPEED..$MAX_SPEED, got $speed"
        }
        require(pitchSemitones.isFinite() && pitchSemitones >= MIN_SEMITONES && pitchSemitones <= MAX_SEMITONES) {
            "pitchSemitones must be in $MIN_SEMITONES..$MAX_SEMITONES, got $pitchSemitones"
        }
        require(edgeFadeMs.isFinite() && edgeFadeMs >= 0f) { "edgeFadeMs must be finite and non-negative, got $edgeFadeMs" }
        if (normalize) {
            require(targetDbfs.isFinite() && targetDbfs <= 0.0) {
                "targetDbfs must be finite and no greater than 0 dBFS, got $targetDbfs"
            }
        }
        if (samples.isEmpty()) return FloatArray(0)
        var out = if (pitchSemitones == 0f) samples.copyOf() else shiftPitch(samples, sampleRate, pitchSemitones)
        if (speed != 1f) out = changeSpeed(out, sampleRate, speed)
        if (tone != TonePreset.NATURAL) out = ToneEqualizer(tone, sampleRate).process(out)
        if (edgeFadeMs > 0f) {
            out = fadeEdges(out, sampleRate, fadeInMs = min(3f, edgeFadeMs * 0.25f), fadeOutMs = edgeFadeMs)
        }
        if (normalize) {
            out = normalizePeak(out, targetDbfs)
        } else if (tone != TonePreset.NATURAL) {
            out = softLimit(out, 0.98f)
        }
        return out
    }
}

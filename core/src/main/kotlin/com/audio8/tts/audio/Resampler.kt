package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Band-limited sample-rate conversion using a Kaiser-windowed sinc kernel.
 *
 * The kernel is tabulated with 256 sub-sample phases and linearly interpolated.
 * Its cutoff is 94% of the lower Nyquist frequency, with 56 input-rate
 * zero-crossings on each side of the centre (beta = 9.5, roughly 100 dB of
 * stop-band attenuation). Edge coefficients are normalized to preserve DC gain.
 * This is a pure offline converter; callers should run it on a worker thread
 * for long recordings.
 */
object Resampler {
    private const val CUTOFF_FRACTION = 0.94
    private const val HALF_TAPS = 56.0
    private const val KAISER_BETA = 9.5
    private const val PHASES = 256
    private const val MIN_RATIO = 1.0 / 64.0
    private const val MAX_RATIO = 64.0
    private const val CACHE_CAPACITY = 8

    private data class Kernel(val halfWidth: Int, val table: DoubleArray)

    private val kernels = object : LinkedHashMap<Double, Kernel>(CACHE_CAPACITY + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Double, Kernel>?): Boolean =
            size > CACHE_CAPACITY
    }

    /**
     * Resamples mono [samples] from [fromRate] to [toRate] Hz.
     * Output length is `round(samples.size * toRate / fromRate)`; empty input
     * returns an empty array. Equal rates return a defensive copy.
     */
    fun resample(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        require(fromRate > 0) { "fromRate must be positive, got $fromRate" }
        require(toRate > 0) { "toRate must be positive, got $toRate" }
        if (samples.isEmpty()) return FloatArray(0)
        if (fromRate == toRate) return samples.copyOf()
        return resampleByRatio(samples, toRate.toDouble() / fromRate.toDouble())
    }

    /** Convenience alias: resampling a mono stream already produces mono output. */
    fun resampleToMono(samples: FloatArray, fromRate: Int, toRate: Int): FloatArray =
        resample(samples, fromRate, toRate)

    /**
     * Resamples by an arbitrary output/input length ratio. A ratio below one
     * shortens and raises pitch if the output is played at the original rate;
     * a ratio above one lengthens and lowers it. Supported ratios are 1/64..64.
     * Non-finite input samples are treated as silence.
     */
    fun resampleByRatio(samples: FloatArray, ratio: Double): FloatArray {
        require(ratio.isFinite() && ratio >= MIN_RATIO && ratio <= MAX_RATIO) {
            "Resampling ratio must be finite and in $MIN_RATIO..$MAX_RATIO, got $ratio"
        }
        if (samples.isEmpty()) return FloatArray(0)
        val length = (samples.size.toDouble() * ratio).roundToInt()
        require(length >= 0) { "Output length overflow for ${samples.size} samples and ratio $ratio" }
        if (length == 0) return FloatArray(0)
        val kernel = kernelFor(ratio)
        val half = kernel.halfWidth
        val table = kernel.table
        val lastTableIndex = table.size - 1
        val out = FloatArray(length)
        val inverseRatio = 1.0 / ratio
        val taps = 2 * half

        for (i in 0 until length) {
            val t = i.toDouble() * inverseRatio
            val center = floor(t).toInt()
            val frac = t - center
            // First tap k = -half + 1, distance d = k - frac, index = (d + half) * PHASES.
            val firstIndex = (1.0 - frac) * PHASES
            var sum = 0.0
            var weights = 0.0
            var sourceIndex = center - half + 1
            for (tap in 0 until taps) {
                if (sourceIndex in samples.indices) {
                    val position = firstIndex + tap.toDouble() * PHASES
                    val index = position.toInt()
                    val coeff = if (index >= lastTableIndex) {
                        table[lastTableIndex]
                    } else {
                        val a = table[index]
                        a + (table[index + 1] - a) * (position - index)
                    }
                    val value = samples[sourceIndex].toDouble()
                    if (value.isFinite()) {
                        sum += value * coeff
                        weights += coeff
                    }
                }
                sourceIndex++
            }
            out[i] = if (weights > 1e-12) (sum / weights).toFloat() else 0f
        }
        return out
    }

    private fun kernelFor(ratio: Double): Kernel = synchronized(kernels) {
        kernels[ratio]?.let { return it }
        val cutoff = CUTOFF_FRACTION * min(1.0, ratio)
        val half = ceil(HALF_TAPS / cutoff).toInt().coerceAtLeast(1)
        val last = 2 * half * PHASES
        val table = DoubleArray(last + 1)
        val normalization = i0(KAISER_BETA)
        for (j in 0..last) {
            val distance = j.toDouble() / PHASES - half
            val u = distance / half
            // cutoff is measured against the input Nyquist: the low-pass
            // prototype is cutoff * sinc(cutoff * distance). (Its cutoff in
            // cycles/sample is cutoff/2, so zeros sit at distance = n/cutoff.)
            val argument = cutoff * distance
            val sinc = if (abs(argument) < 1e-12) 1.0 else sin(PI * argument) / (PI * argument)
            val window = if (abs(u) >= 1.0) 0.0 else i0(KAISER_BETA * sqrt(1.0 - u * u)) / normalization
            table[j] = cutoff * sinc * window
        }
        val kernel = Kernel(half, table)
        kernels[ratio] = kernel
        kernel
    }

    /** Modified Bessel function of the first kind, order zero (power series). */
    private fun i0(x: Double): Double {
        val y = x * x * 0.25
        var sum = 1.0
        var term = 1.0
        var k = 1
        while (k < 80) {
            term *= y / (k.toDouble() * k.toDouble())
            sum += term
            if (term <= sum * 1e-17) break
            k++
        }
        return sum
    }
}

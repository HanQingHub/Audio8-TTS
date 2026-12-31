package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stateful RBJ biquad cascade for [TonePreset].
 *
 * One instance can process an arbitrary number of chunks sequentially (streaming playback keeps the
 * filter state between chunks); call [reset] to start a new signal. Processing is done in double
 * precision transposed direct form II which keeps noise low even for the low shelves.
 */
class ToneEqualizer(val preset: TonePreset, sampleRate: Int) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive, got $sampleRate" }
    }

    private val sections: Array<Section> = Array(preset.bands.size) { i -> toSection(preset.bands[i], sampleRate) }

    val isBypass: Boolean get() = sections.isEmpty()

    fun reset() {
        for (s in sections) s.reset()
    }

    /** Returns a new processed array; [input] is not modified. */
    fun process(input: FloatArray): FloatArray {
        val out = FloatArray(input.size)
        processInto(input, out, input.size)
        return out
    }

    /** Processes the first [count] samples of [input] into [output]. */
    fun processInto(input: FloatArray, output: FloatArray, count: Int) {
        if (sections.isEmpty()) {
            for (i in 0 until count) {
                val v = input[i]
                output[i] = if (v.isFinite()) v else 0f
            }
            return
        }
        for (i in 0 until count) {
            var x = input[i].toDouble()
            if (!x.isFinite()) x = 0.0
            for (s in sections) x = s.process(x)
            output[i] = x.toFloat()
        }
    }

    /** Processes the array in place and returns the same array. */
    fun processInPlace(samples: FloatArray): FloatArray {
        if (sections.isEmpty()) return samples
        for (i in samples.indices) {
            var x = samples[i].toDouble()
            if (!x.isFinite()) x = 0.0
            for (s in sections) x = s.process(x)
            samples[i] = x.toFloat()
        }
        return samples
    }

    private class Section(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        private val b0n = b0 / a0
        private val b1n = b1 / a0
        private val b2n = b2 / a0
        private val a1n = a1 / a0
        private val a2n = a2 / a0
        private var z1 = 0.0
        private var z2 = 0.0

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(x: Double): Double {
            val y = b0n * x + z1
            z1 = b1n * x - a1n * y + z2
            z2 = b2n * x - a2n * y
            return y
        }
    }

    companion object {
        private fun toSection(band: ToneBand, sampleRate: Int): Section {
            val nyquist = sampleRate * 0.5
            val f0 = band.freqHz.toDouble().coerceIn(20.0, nyquist * 0.9)
            val w0 = 2.0 * PI * f0 / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val q = band.q.toDouble().coerceAtLeast(0.1)
            val alpha = sinW0 / (2.0 * q)
            val a = 10.0.pow(band.gainDb / 40.0)

            return when (band.kind) {
                ToneBand.Kind.PEAK -> Section(
                    b0 = 1.0 + alpha * a,
                    b1 = -2.0 * cosW0,
                    b2 = 1.0 - alpha * a,
                    a0 = 1.0 + alpha / a,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha / a,
                )
                ToneBand.Kind.LOW_SHELF -> {
                    val sqrtA2Alpha = 2.0 * sqrt(a) * alpha
                    Section(
                        b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + sqrtA2Alpha),
                        b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0),
                        b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - sqrtA2Alpha),
                        a0 = (a + 1.0) + (a - 1.0) * cosW0 + sqrtA2Alpha,
                        a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0),
                        a2 = (a + 1.0) + (a - 1.0) * cosW0 - sqrtA2Alpha,
                    )
                }
                ToneBand.Kind.HIGH_SHELF -> {
                    val sqrtA2Alpha = 2.0 * sqrt(a) * alpha
                    Section(
                        b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + sqrtA2Alpha),
                        b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0),
                        b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - sqrtA2Alpha),
                        a0 = (a + 1.0) - (a - 1.0) * cosW0 + sqrtA2Alpha,
                        a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0),
                        a2 = (a + 1.0) - (a - 1.0) * cosW0 - sqrtA2Alpha,
                    )
                }
                ToneBand.Kind.HIGH_PASS -> Section(
                    b0 = (1.0 + cosW0) / 2.0,
                    b1 = -(1.0 + cosW0),
                    b2 = (1.0 + cosW0) / 2.0,
                    a0 = 1.0 + alpha,
                    a1 = -2.0 * cosW0,
                    a2 = 1.0 - alpha,
                )
            }
        }
    }
}

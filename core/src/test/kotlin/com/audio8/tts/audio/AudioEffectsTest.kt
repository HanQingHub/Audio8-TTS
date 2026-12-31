package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioEffectsTest {
    private fun sine(freq: Double, sampleRate: Int, seconds: Double, amplitude: Double = 0.5): FloatArray =
        FloatArray((sampleRate * seconds).toInt()) { i -> (amplitude * sin(2 * PI * freq * i / sampleRate)).toFloat() }

    /** Frequency from interpolated rising zero crossings, skipping edges where WSOLA fades in/out. */
    private fun zeroCrossingFrequency(samples: FloatArray, sampleRate: Int): Double {
        val first = samples.size / 6
        val last = samples.size - first
        val crossings = ArrayList<Double>()
        for (i in first + 1 until last) {
            val a = samples[i - 1]
            val b = samples[i]
            if (a <= 0f && b > 0f) crossings.add(i - 1 + (-a / (b - a)).toDouble())
        }
        assertTrue("Need several zero crossings, got ${crossings.size}", crossings.size >= 5)
        return sampleRate * (crossings.size - 1) / (crossings.last() - crossings.first())
    }

    /** Windowed single-bin DFT magnitude, normalized so a pure sine of amplitude A reads A. */
    private fun amplitudeAt(samples: FloatArray, sampleRate: Int, freq: Double): Double {
        val n = samples.size
        var re = 0.0
        var im = 0.0
        var wsum = 0.0
        for (i in 0 until n) {
            val w = 0.5 - 0.5 * kotlin.math.cos(2 * PI * i / (n - 1))
            val x = samples[i]
            val phase = 2 * PI * freq * i / sampleRate
            re += x * w * kotlin.math.cos(phase)
            im -= x * w * kotlin.math.sin(phase)
            wsum += w
        }
        return 2 * sqrt(re * re + im * im) / wsum
    }

    private fun rms(samples: FloatArray): Double = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

    @Test
    fun normalizePeakScalesUpAndDownToRequestedLevel() {
        val quiet = sine(440.0, 16000, 0.25, 0.1)
        for (target in listOf(-1.0, -3.0, -6.0, -20.0, 0.0)) {
            val out = AudioEffects.normalizePeak(quiet, target)
            val expected = 10.0.pow(target / 20.0)
            assertEquals("peak for $target dBFS", expected, out.maxOf { abs(it).toDouble() }, 1e-6)
            val gain = expected / 0.1
            for (i in quiet.indices) assertEquals((quiet[i] * gain).toFloat(), out[i], 1e-6f)
            assertTrue(out.all { it.isFinite() })
            assertTrue(out.maxOf { abs(it).toDouble() } <= expected + 1e-7)
        }
        val loud = floatArrayOf(2.0f, -1.5f, 0.5f)
        val reduced = AudioEffects.normalizePeak(loud)
        assertEquals(10.0.pow(-1.0 / 20.0), reduced[0].toDouble(), 1e-6)
        assertEquals(10.0.pow(-1.0 / 20.0) / 4.0, reduced[2].toDouble(), 1e-6)
        assertTrue(reduced[1] < 0f)
    }

    @Test
    fun normalizePeakSilenceNonFiniteAndInvalidTarget() {
        val silence = FloatArray(17)
        val out = AudioEffects.normalizePeak(silence)
        assertArrayEquals(silence, out, 0f)
        assertTrue(out !== silence)
        assertArrayEquals(FloatArray(0), AudioEffects.normalizePeak(FloatArray(0)), 0f)
        val odd = floatArrayOf(0f, Float.NaN, 0.25f, Float.POSITIVE_INFINITY, -0.1f, Float.NEGATIVE_INFINITY)
        val normalized = AudioEffects.normalizePeak(odd, -6.0)
        assertEquals(10.0.pow(-6.0 / 20.0), normalized[2].toDouble(), 1e-6)
        assertTrue(normalized.all { it.isFinite() })
        assertEquals(0f, normalized[1], 0f)
        assertEquals(0f, normalized[3], 0f)
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.normalizePeak(silence, 0.1) }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.normalizePeak(silence, Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.normalizePeak(silence, Double.NEGATIVE_INFINITY) }
        // Input is never modified.
        val original = loudSnapshot()
        val snapshot = original.copyOf()
        AudioEffects.normalizePeak(original, -6.0)
        assertArrayEquals(snapshot, original, 0f)
    }
    private fun loudSnapshot() = floatArrayOf(0.3f, -0.8f, 0.5f)

    @Test
    fun speedChangesDurationWithoutChangingPitch() {
        val rate = 16000
        val frequency = 440.0
        val input = sine(frequency, rate, 0.6)
        for (speed in listOf(0.5f, 0.75f, 1.25f, 1.5f, 2.0f)) {
            val out = AudioEffects.changeSpeed(input, rate, speed)
            assertEquals("speed $speed length", Math.round(input.size / speed).toInt(), out.size)
            assertEquals("speed $speed duration", input.size.toDouble() / rate / speed, out.size.toDouble() / rate, 1.0 / rate)
            assertTrue(out.all { it.isFinite() })
            val measured = zeroCrossingFrequency(out, rate)
            assertEquals("speed $speed must keep pitch", frequency, measured, frequency * 0.02)
            val fundamental = amplitudeAt(out.copyOfRange(out.size / 8, out.size - out.size / 8), rate, frequency)
            assertTrue("speed $speed keeps audible tone: $fundamental", fundamental > 0.35)
            // The dominant output is still at the original frequency, not a resampled one.
            val wrong = amplitudeAt(out.copyOfRange(out.size / 8, out.size - out.size / 8), rate, frequency * speed)
            assertTrue("speed $speed must not just relabel the rate", wrong < fundamental * 0.15)
        }
    }

    @Test
    fun speedIdentityEmptyAndValidation() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f)
        val same = AudioEffects.changeSpeed(input, 16000, 1f)
        assertArrayEquals(input, same, 0f)
        assertTrue(same !== input)
        assertArrayEquals(FloatArray(0), AudioEffects.changeSpeed(FloatArray(0), 16000, 1.5f), 0f)
        for (bad in listOf(0.49f, 2.01f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { AudioEffects.changeSpeed(input, 16000, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.changeSpeed(input, 0, 1.5f) }
        val odd = floatArrayOf(Float.NaN, 0.25f, Float.POSITIVE_INFINITY, -0.25f, Float.NEGATIVE_INFINITY)
        assertTrue(AudioEffects.changeSpeed(odd, 8000, 1.3f).all { it.isFinite() })
        assertTrue(AudioEffects.changeSpeed(FloatArray(1) { 0.5f }, 8000, 2f).all { it.isFinite() })
        assertTrue(AudioEffects.changeSpeed(FloatArray(7) { 0.5f }, 8000, 0.5f).all { it.isFinite() })
    }

    @Test
    fun pitchShiftChangesFrequencyWhileKeepingLength() {
        val rate = 44100
        val base = 440.0
        val input = sine(base, rate, 0.45)
        for (semitones in listOf(-12f, -7f, -5f, 5f, 7f, 12f)) {
            val out = AudioEffects.shiftPitch(input, rate, semitones)
            assertEquals("pitch $semitones preserves exact sample length", input.size, out.size)
            assertTrue(out.all { it.isFinite() })
            val expected = base * 2.0.pow(semitones / 12.0)
            val measured = zeroCrossingFrequency(out, rate)
            assertEquals("pitch $semitones expected $expected Hz", expected, measured, expected * 0.025)
            assertTrue("pitch $semitones must really move", abs(measured - base) > 20.0)
            val steady = out.copyOfRange(out.size / 8, out.size - out.size / 8)
            val fundamental = amplitudeAt(steady, rate, expected)
            assertTrue("pitch $semitones keeps tone energy ($fundamental)", fundamental > 0.30)
        }
    }

    @Test
    fun pitchShiftIdentityEmptyAndValidation() {
        val input = sine(440.0, 16000, 0.1)
        val same = AudioEffects.shiftPitch(input, 16000, 0f)
        assertArrayEquals(input, same, 0f)
        assertTrue(same !== input)
        assertArrayEquals(FloatArray(0), AudioEffects.shiftPitch(FloatArray(0), 16000, 7f), 0f)
        for (bad in listOf(-12.1f, 12.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { AudioEffects.shiftPitch(input, 16000, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.shiftPitch(input, -16000, 2f) }
        val odd = floatArrayOf(Float.NaN, 0.25f, Float.POSITIVE_INFINITY, -0.25f, Float.NEGATIVE_INFINITY)
        assertTrue(AudioEffects.shiftPitch(odd, 8000, 3f).all { it.isFinite() })
        // Short and non-periodic inputs must not throw or produce NaN.
        for (n in intArrayOf(1, 2, 3, 17, 257)) {
            val tiny = FloatArray(n) { ((it * 37) % 19 - 9) / 10f }
            for (semitones in listOf(-12f, -3.5f, 12f)) {
                val out = AudioEffects.shiftPitch(tiny, 8000, semitones)
                assertEquals(n, out.size)
                assertTrue(out.all { it.isFinite() })
            }
        }
    }

    @Test
    fun processAppliesIndependentControlsInDocumentedOrder() {
        val rate = 44100
        val base = 440.0
        val input = sine(base, rate, 0.4, 0.25)

        val pitchOnly = AudioEffects.process(input, rate, speed = 1f, pitchSemitones = 7f, normalize = false)
        assertEquals(input.size, pitchOnly.size)
        assertEquals(base * 2.0.pow(7.0 / 12.0), zeroCrossingFrequency(pitchOnly, rate), 9.0)

        val speedOnly = AudioEffects.process(input, rate, speed = 1.5f, pitchSemitones = 0f, normalize = false)
        assertEquals(Math.round(input.size / 1.5f), speedOnly.size)
        assertEquals(base, zeroCrossingFrequency(speedOnly, rate), 9.0)

        val both = AudioEffects.process(input, rate, speed = 0.8f, pitchSemitones = -5f, normalize = true, targetDbfs = -3.0)
        val expectedHz = base * 2.0.pow(-5.0 / 12.0)
        assertEquals(Math.round(input.size / 0.8f), both.size)
        assertEquals("pitch and speed independent", expectedHz, zeroCrossingFrequency(both, rate), expectedHz * 0.025)
        val expectedPeak = 10.0.pow(-3.0 / 20.0)
        assertEquals("normalize is last", expectedPeak, both.maxOf { abs(it).toDouble() }, 1e-6)
        assertTrue(both.all { it.isFinite() })

        // Pitch is shifted, not achieved by playing faster/slower.
        assertFalse(abs(pitchOnly.size - input.size / 1.5f) < 10)
        val fast = AudioEffects.process(input, rate, speed = 2f, pitchSemitones = 0f, normalize = false)
        assertEquals(base, zeroCrossingFrequency(fast, rate), 9.0)
        val high = AudioEffects.process(input, rate, speed = 1f, pitchSemitones = 12f, normalize = false)
        assertEquals(base * 2.0, zeroCrossingFrequency(high, rate), 18.0)
        assertEquals(input.size, high.size)
    }

    @Test
    fun processIdentityEmptyValidationAndInputPreservation() {
        val input = sine(330.0, 16000, 0.1, 0.4)
        val snapshot = input.copyOf()
        assertArrayEquals(input, AudioEffects.process(input, 16000, 1f, 0f, false), 0f)
        assertArrayEquals(snapshot, input, 0f)
        assertArrayEquals(FloatArray(0), AudioEffects.process(FloatArray(0), 16000, 1.5f, 5f, true), 0f)
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.process(input, 16000, 0.4f, 0f, false) }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.process(input, 16000, 1f, 13f, false) }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.process(input, 16000, Float.NaN, 0f, false) }
        assertThrows(IllegalArgumentException::class.java) { AudioEffects.process(input, 16000, 1f, 0f, true, 1.0) }
        // The target is only validated when normalization is requested.
        assertArrayEquals(input, AudioEffects.process(input, 16000, 1f, 0f, false, 10.0), 0f)
        val quiet = AudioEffects.process(input, 16000, 1.1f, 0.5f, true, -6.0)
        assertEquals(10.0.pow(-6.0 / 20.0), quiet.maxOf { abs(it).toDouble() }, 1e-6)
    }

    @Test
    fun speedHalfAndDoubleKeepDurationAndPitchAtSixteenKilohertz() {
        // Separate rate and frequency from the 44.1 kHz cases, and check the
        // slowest/fastest allowed speeds end-to-end with RMS continuity.
        val rate = 16000
        val input = sine(350.0, rate, 0.5, 0.4)
        for (speed in listOf(0.5f, 2.0f)) {
            val out = AudioEffects.changeSpeed(input, rate, speed)
            assertEquals(Math.round(input.size / speed), out.size)
            assertEquals(350.0, zeroCrossingFrequency(out, rate), 7.0)
            val steady = out.copyOfRange(out.size / 8, out.size - out.size / 8)
            assertTrue("tone RMS at speed $speed", rms(steady) > 0.2)
            assertTrue("bounded at speed $speed", steady.maxOf { abs(it) } < 0.55f)
        }
    }
}

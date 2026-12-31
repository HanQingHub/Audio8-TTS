package com.audio8.tts.audio

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResamplerTest {
    private fun tone(freq: Double, sampleRate: Int, seconds: Double, amplitude: Double = 0.5): FloatArray =
        FloatArray((sampleRate * seconds).toInt()) { i -> (amplitude * sin(2 * PI * freq * i / sampleRate)).toFloat() }

    /** Magnitude of one frequency via a Hann-windowed single-bin DFT (frequency in Hz). */
    private fun amplitudeAt(samples: FloatArray, sampleRate: Int, frequency: Double, start: Int = 0, count: Int = samples.size - start): Double {
        var re = 0.0
        var im = 0.0
        var windowSum = 0.0
        for (i in 0 until count) {
            val w = 0.5 - 0.5 * kotlin.math.cos(2 * PI * i / (count - 1))
            val x = samples[start + i]
            val phase = 2 * PI * frequency * (start + i) / sampleRate
            re += x * w * kotlin.math.cos(phase)
            im -= x * w * kotlin.math.sin(phase)
            windowSum += w
        }
        return 2.0 * sqrt(re * re + im * im) / windowSum
    }

    private fun rms(samples: FloatArray): Double = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
    private fun db(value: Double): Double = 20.0 * kotlin.math.log10(value.coerceAtLeast(1e-15))

    @Test
    fun emptyAndIdentityAndInvalidRates() {
        assertArrayEquals(FloatArray(0), Resampler.resample(FloatArray(0), 44100, 16000), 0f)
        assertArrayEquals(FloatArray(0), Resampler.resampleToMono(FloatArray(0), 16000, 48000), 0f)
        val input = floatArrayOf(0.25f, -0.5f, 0.75f)
        val same = Resampler.resample(input, 44100, 44100)
        assertArrayEquals(input, same, 0f)
        assertTrue(same !== input)
        assertThrows(IllegalArgumentException::class.java) { Resampler.resample(input, 0, 16000) }
        assertThrows(IllegalArgumentException::class.java) { Resampler.resample(input, 44100, -1) }
        assertThrows(IllegalArgumentException::class.java) { Resampler.resampleByRatio(input, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Resampler.resampleByRatio(input, 65.0) }
    }

    @Test
    fun outputLengthAndDurationMatchForCommonConversions() {
        val cases = listOf(44100 to 16000, 44100 to 48000, 48000 to 16000, 16000 to 44100, 22050 to 8000, 48000 to 24000, 8000 to 48000)
        for ((from, to) in cases) {
            val input = tone(440.0, from, 0.75)
            val output = Resampler.resample(input, from, to)
            val expected = Math.round(input.size.toDouble() * to / from).toInt()
            assertEquals("length $from->$to", expected, output.size)
            val inputSeconds = input.size.toDouble() / from
            val outputSeconds = output.size.toDouble() / to
            assertTrue("duration $from->$to", abs(inputSeconds - outputSeconds) < 1.0 / to)
            assertTrue(output.all { it.isFinite() })
        }
    }

    @Test
    fun sineFrequencyAndGainArePreserved() {
        for ((from, to) in listOf(44100 to 16000, 44100 to 48000, 48000 to 16000, 16000 to 48000, 16000 to 8000)) {
            val frequency = minOf(440.0, to * 0.1)
            val input = tone(frequency, from, 1.0, 0.6)
            val output = Resampler.resample(input, from, to)
            val steady = output.copyOfRange(to / 5, output.size - to / 5)
            val gain = amplitudeAt(steady, to, frequency)
            assertEquals("gain $from->$to at $frequency", 0.6, gain, 0.006)
            val wrong = amplitudeAt(steady, to, frequency + to * 0.07)
            assertTrue("tone is not a different frequency $from->$to", wrong < gain * 0.02)
            val measuredFreq = estimateFrequency(steady, to)
            assertEquals("frequency $from->$to", frequency, measuredFreq, 0.5)
            // Nothing explodes and no sample leaves the input's amplitude range by much.
            assertTrue(output.maxOf { abs(it) } < 0.7f)
        }
    }

    /** Rising zero crossings with linear interpolation over a steady window. */
    private fun estimateFrequency(samples: FloatArray, rate: Int): Double {
        val crossings = ArrayList<Double>()
        for (i in 1 until samples.size) {
            if (samples[i - 1] <= 0f && samples[i] > 0f) {
                val frac = -samples[i - 1] / (samples[i] - samples[i - 1])
                crossings.add(i - 1 + frac.toDouble())
            }
        }
        return (crossings.last() - crossings.first()).let { rate.toDouble() * (crossings.size - 1) / it }
    }

    @Test
    fun downsamplingUsesAnAntiAliasingLowpass() {
        // 12 kHz is below the 22.05 kHz Nyquist of the source but far above the
        // 8 kHz Nyquist of the 16 kHz output: a header-only change would alias it.
        val from = 44100
        val to = 16000
        val passband = Resampler.resample(tone(1500.0, from, 1.0, 0.5), from, to)
        val stopband = Resampler.resample(tone(12000.0, from, 1.0, 0.5), from, to)
        val passRms = rms(passband.copyOfRange(2000, passband.size - 2000))
        val stopRms = rms(stopband.copyOfRange(2000, stopband.size - 2000))
        assertEquals("passband RMS", 0.5 / sqrt(2.0), passRms, 0.004)
        assertTrue("12 kHz should be attenuated, RMS was $stopRms", db(stopRms / passRms) < -60.0)
        assertTrue("no aliased image around 4 kHz", amplitudeAt(stopband.copyOfRange(2000, stopband.size - 2000), to, 4000.0) < 0.001)
        // Frequencies inside the new passband survive.
        val inside = Resampler.resample(tone(6500.0, from, 1.0, 0.5), from, to)
        val insideRms = rms(inside.copyOfRange(2000, inside.size - 2000))
        assertTrue("6.5 kHz remains in passband", db(insideRms / passRms) > -2.0)
    }

    @Test
    fun upsamplingSuppressesSpectralImages() {
        val from = 16000
        val to = 48000
        val toneHz = 3000.0
        val out = Resampler.resample(tone(toneHz, from, 0.5, 0.5), from, to)
        val steady = out.copyOfRange(3000, out.size - 3000)
        val image = amplitudeAt(steady, to, from - toneHz) // first spectral image of 3 kHz around 16 kHz is at 13 kHz
        val fundamental = amplitudeAt(steady, to, toneHz)
        assertEquals(0.5, fundamental, 0.006)
        assertTrue("image ${db(image / fundamental)} dB", db(image / fundamental) < -70.0)
        // Source sample values are preserved at the original-rate sample instants.
        val source = tone(toneHz, from, 0.5, 0.5)
        for (i in 100 until 600) assertEquals(source[i], out[i * 3], 2e-4f)
    }

    @Test
    fun dcAndImpulsesAndEdgesAreWellBehaved() {
        val dc = FloatArray(1234) { 0.75f }
        for ((from, to) in listOf(44100 to 16000, 16000 to 48000, 48000 to 22050)) {
            val out = Resampler.resample(dc, from, to)
            assertTrue(out.all { it.isFinite() })
            for (v in out) assertEquals("DC $from->$to", 0.75f, v, 1e-5f)
        }
        val impulse = FloatArray(501).also { it[250] = 1f }
        val converted = Resampler.resample(impulse, 44100, 16000)
        assertTrue(converted.all { it.isFinite() && abs(it) < 0.6f })
        assertTrue(converted.any { it > 0.1f })
        val tiny = Resampler.resample(floatArrayOf(0.8f), 44100, 48000)
        assertEquals(1, tiny.size)
        assertTrue(tiny[0].isFinite() && abs(tiny[0]) <= 1f)
    }

    @Test
    fun nonFiniteInputSamplesBecomeSilenceAndInputIsUntouched() {
        val input = floatArrayOf(Float.NaN, 0.5f, Float.POSITIVE_INFINITY, -0.5f, Float.NEGATIVE_INFINITY, 0.25f)
        val snapshot = input.copyOf()
        val out = Resampler.resample(input, 48000, 16000)
        assertTrue(out.all { it.isFinite() })
        assertArrayEquals(snapshot, input, 0f)
        val noisy = FloatArray(16000) { if (it % 997 == 0) Float.NaN else (0.3 * sin(it * 0.02)).toFloat() }
        assertTrue(Resampler.resample(noisy, 16000, 44100).all { it.isFinite() })
    }

    @Test
    fun oddLengthsAndExtremeRatiosDoNotCrash() {
        val random = Random(42)
        val samples = FloatArray(999) { random.nextFloat() * 2 - 1 }
        for ((from, to) in listOf(44100 to 16000, 16000 to 44100, 48000 to 44100, 44100 to 48000, 192000 to 8000, 8000 to 96000)) {
            val out = Resampler.resample(samples, from, to)
            assertEquals(Math.round(samples.size.toDouble() * to / from).toInt(), out.size)
            assertTrue(out.all { it.isFinite() })
        }
        assertThrows(IllegalArgumentException::class.java) { Resampler.resampleByRatio(samples, Double.NaN) }
    }

    @Test
    fun thirtySecondsAt44kTo16kIsPractical() {
        val input = tone(440.0, 44100, 30.0)
        val start = System.nanoTime()
        val out = Resampler.resample(input, 44100, 16000)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(480000, out.size)
        assertTrue(out.all { it.isFinite() })
        assertEquals(0.5, amplitudeAt(out.copyOfRange(8000, out.size - 8000), 16000, 440.0), 0.006)
        println("Resampler 30 s 44.1k->16k: ${elapsedMs} ms")
        // Generous bound to avoid flaky failures on a loaded CI worker; the
        // algorithm is O(N × taps), not a placeholder that skips the work.
        assertTrue("30 s conversion took ${elapsedMs} ms", elapsedMs < 30_000)
    }
}

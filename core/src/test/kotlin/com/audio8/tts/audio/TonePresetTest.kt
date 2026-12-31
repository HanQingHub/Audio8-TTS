package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TonePresetTest {
    private val rates = intArrayOf(16000, 24000, 44100, 48000)

    private fun sine(freq: Double, rate: Int, seconds: Double = 0.6, amp: Double = 0.25): FloatArray =
        FloatArray((rate * seconds).toInt()) { i -> (amp * sin(2 * PI * freq * i / rate)).toFloat() }

    private fun rms(samples: FloatArray, from: Int, to: Int): Double {
        var s = 0.0
        for (i in from until to) s += samples[i].toDouble() * samples[i]
        return kotlin.math.sqrt(s / (to - from))
    }

    /** Steady-state gain in dB of [preset] at [freq] (skips the first 30% for filter settling). */
    private fun gainDb(preset: TonePreset, freq: Double, rate: Int): Double {
        val input = sine(freq, rate)
        val out = ToneEqualizer(preset, rate).process(input)
        val from = input.size / 3
        return 20.0 * kotlin.math.log10(rms(out, from, out.size) / rms(input, from, input.size))
    }

    @Test
    fun naturalPresetIsExactBypass() {
        val input = sine(440.0, 44100, 0.2)
        val eq = ToneEqualizer(TonePreset.NATURAL, 44100)
        assertTrue(eq.isBypass)
        assertArrayEquals(input, eq.process(input), 0f)
        val snapshot = input.copyOf()
        assertArrayEquals(input, eq.processInPlace(input), 0f)
        assertArrayEquals(snapshot, input, 0f)
    }

    @Test
    fun warmPresetLiftsLowsAndSoftensHighs() {
        for (rate in rates) {
            assertTrue("warm low @$rate", gainDb(TonePreset.WARM, 90.0, rate) > 1.5)
            assertTrue("warm mid @$rate", abs(gainDb(TonePreset.WARM, 1000.0, rate)) < 1.0)
            assertTrue("warm high @$rate", gainDb(TonePreset.WARM, minOf(8000.0, rate * 0.35), rate) < -1.0)
        }
    }

    @Test
    fun clearPresetAddsPresenceAndTrimsLowEnd() {
        for (rate in rates) {
            assertTrue("clear presence @$rate", gainDb(TonePreset.CLEAR, 3100.0, rate) > 1.5)
            assertTrue("clear low @$rate", gainDb(TonePreset.CLEAR, 90.0, rate) < -0.4)
            assertTrue("clear mid @$rate", abs(gainDb(TonePreset.CLEAR, 1000.0, rate)) < 0.7)
        }
    }

    @Test
    fun deepPresetThickensBodyAndRollsOffTop() {
        for (rate in rates) {
            assertTrue("deep low @$rate", gainDb(TonePreset.DEEP, 90.0, rate) > 2.5)
            assertTrue("deep high @$rate", gainDb(TonePreset.DEEP, minOf(8000.0, rate * 0.35), rate) < -1.5)
        }
    }

    @Test
    fun brightPresetOpensAirAndThinsSubLow() {
        for (rate in rates) {
            assertTrue("bright high @$rate", gainDb(TonePreset.BRIGHT, minOf(8000.0, rate * 0.42), rate) > 0.8)
            assertTrue("bright low @$rate", gainDb(TonePreset.BRIGHT, 90.0, rate) < -0.2)
            assertTrue("bright mid @$rate", abs(gainDb(TonePreset.BRIGHT, 1000.0, rate)) < 0.8)
        }
    }

    @Test
    fun streamingChunksMatchWholeProcessing() {
        val input = sine(220.0, 48000, 0.8, 0.4).also { a ->
            val rnd = Random(7)
            for (i in a.indices) a[i] += (rnd.nextFloat() - 0.5f) * 0.05f
        }
        for (preset in TonePreset.entries) {
            val whole = ToneEqualizer(preset, 48000).process(input)
            val chunkedCarrier = ToneEqualizer(preset, 48000)
            val chunked = FloatArray(input.size)
            var pos = 0
            val sizes = intArrayOf(1, 37, 1024, 513, 4096, 12)
            var k = 0
            while (pos < input.size) {
                val n = minOf(sizes[k % sizes.size], input.size - pos)
                val part = input.copyOfRange(pos, pos + n)
                val done = chunkedCarrier.process(part)
                System.arraycopy(done, 0, chunked, pos, n)
                pos += n
                k++
            }
            for (i in input.indices) assertEquals("preset $preset sample $i", whole[i], chunked[i], 2e-5f)
        }
    }

    @Test
    fun equalizerIsStableAndFiniteOnEdgeInputs() {
        val presets = TonePreset.entries
        for (preset in presets) {
            for (rate in intArrayOf(8000, 16000, 44100, 48000)) {
                val eq = ToneEqualizer(preset, rate)
                val odd = floatArrayOf(Float.NaN, 0.9f, Float.POSITIVE_INFINITY, -0.9f, 0f, Float.NEGATIVE_INFINITY)
                val out = eq.process(odd)
                assertTrue(out.all { it.isFinite() })
                eq.reset()
                val silence = eq.process(FloatArray(500))
                assertTrue(silence.all { abs(it) < 1e-5f })
                // Long low tone must not diverge.
                eq.reset()
                val long = sine(60.0, rate, 3.0, 0.8)
                val processed = eq.process(long)
                assertTrue(processed.all { it.isFinite() && abs(it) < 4f })
            }
        }
    }

    @Test
    fun processChainAppliesToneThenNormalizesAndLimitsEdges() {
        val rate = 44100
        val input = sine(440.0, rate, 0.5, 0.5)
        // tone + normalize: output peak exactly at target.
        val out = AudioEffects.process(input, rate, 1f, 0f, normalize = true, targetDbfs = -1.5, tone = TonePreset.DEEP, edgeFadeMs = 14f)
        assertEquals(10.0.pow(-1.5 / 20.0), out.maxOf { abs(it).toDouble() }, 1e-4)
        assertTrue(out.all { it.isFinite() })
        // edges faded: first & last sample are (near) zero.
        assertTrue(abs(out.first()) < 1e-4f)
        assertTrue(abs(out.last()) < 1e-4f)
        // tone without normalize is guarded by the soft limiter.
        val loud = sine(300.0, rate, 0.4, 0.99)
        val guarded = AudioEffects.process(loud, rate, 1f, 0f, normalize = false, tone = TonePreset.DEEP)
        assertTrue(guarded.maxOf { abs(it) } <= 0.9801f)
        // default parameters keep the legacy behavior exactly.
        assertArrayEquals(input, AudioEffects.process(input, 16000, 1f, 0f, false), 0f)
        // invalid fade duration is rejected.
        var threw = false
        try { AudioEffects.process(input, rate, 1f, 0f, false, edgeFadeMs = -1f) } catch (e: IllegalArgumentException) { threw = true }
        assertTrue(threw)
    }

    @Test
    fun presetLookupIsTotal() {
        for (p in TonePreset.entries) assertEquals(p, TonePreset.fromId(p.id))
        assertEquals(TonePreset.NATURAL, TonePreset.fromId("nope"))
        assertEquals(TonePreset.NATURAL, TonePreset.fromId(null))
        assertEquals(5, TonePreset.entries.size)
        assertFalse(TonePreset.entries.any { it.id.isBlank() || it.label.isBlank() })
    }
}

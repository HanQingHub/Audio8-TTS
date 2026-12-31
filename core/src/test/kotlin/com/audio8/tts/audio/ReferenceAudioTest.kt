package com.audio8.tts.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceAudioTest {
    private fun tone(freq: Double, rate: Int, seconds: Double, amp: Double = 0.2): FloatArray =
        FloatArray((rate * seconds).toInt()) { i -> (amp * sin(2 * PI * freq * i / rate)).toFloat() }

    private fun concat(vararg parts: FloatArray): FloatArray {
        val total = parts.sumOf { it.size }
        val out = FloatArray(total)
        var pos = 0
        for (p in parts) { System.arraycopy(p, 0, out, pos, p.size); pos += p.size }
        return out
    }

    private fun peak(a: FloatArray): Float = a.maxOf { abs(it) }

    private fun mean(a: FloatArray): Double = a.sumOf { it.toDouble() } / a.size

    @Test
    fun removesDcAndTrimsSilenceFromRecordingWithHeadAndTailDeadAir() {
        val rate = 48000
        val voice = FloatArray(rate) { i -> (0.25 * sin(2 * PI * 220 * i / rate) + 0.12).toFloat() }
        val input = concat(FloatArray(rate * 3 / 10), voice, FloatArray(rate * 4 / 10))
        val cleaned = ReferenceAudio.clean(input, rate)
        // trimmed to roughly the voice length plus 2 × 80 ms guard
        val ms = cleaned.samples.size * 1000.0 / rate
        assertTrue("trimmed duration $ms ms", ms in 1000.0..1300.0)
        // DC gone
        assertTrue("mean ${mean(cleaned.samples)}", abs(mean(cleaned.samples)) < 0.01)
        // normalized to -3 dBFS
        assertEquals(10.0.pow(-3.0 / 20.0).toFloat(), peak(cleaned.samples), 0.01f)
        assertEquals(ReferenceQuality.GOOD, cleaned.report.quality)
        assertTrue(cleaned.report.trimmedHeadMs in 150..280)
        assertTrue(cleaned.report.trimmedTailMs in 250..380)
        assertTrue(cleaned.samples.all { it.isFinite() })
    }

    @Test
    fun quietRecordingIsBoostedAndFlaggedLow() {
        val rate = 44100
        val quiet = tone(300.0, rate, 1.2, 0.06)
        val cleaned = ReferenceAudio.clean(quiet, rate)
        assertEquals(ReferenceQuality.LOW, cleaned.report.quality)
        assertEquals(10.0.pow(-3.0 / 20.0).toFloat(), peak(cleaned.samples), 0.01f)
        assertTrue(cleaned.report.inputPeak < 0.1f)
    }

    @Test
    fun clippedRecordingIsLimitedAndFlagged() {
        val rate = 48000
        // hard-clipped voice-like signal: drive ×8 into a clipper at ±1
        val clipped = FloatArray(rate) { i ->
            val v = 0.6 * sin(2 * PI * 180 * i / rate) + 0.35 * sin(2 * PI * 540 * i / rate)
            (v * 8.0).coerceIn(-1.0, 1.0).toFloat()
        }
        val cleaned = ReferenceAudio.clean(clipped, rate)
        assertTrue(cleaned.report.clipped)
        assertEquals(ReferenceQuality.CLIPPED, cleaned.report.quality)
        assertTrue(cleaned.report.clippedRatio > 0.01f)
        // no sample survives above the ceiling, and peak sits at the -3 dBFS target
        assertTrue(cleaned.samples.all { abs(it) <= 0.99f })
        assertEquals(10.0.pow(-3.0 / 20.0).toFloat(), peak(cleaned.samples), 0.01f)
    }

    @Test
    fun silenceIsNeverAmplifiedToFullScale() {
        val cleaned = ReferenceAudio.clean(FloatArray(24000), 48000)
        assertEquals(ReferenceQuality.SILENT, cleaned.report.quality)
        assertTrue(peak(cleaned.samples) < 1e-3f)
        assertTrue(cleaned.samples.all { it == 0f })
        // near silence: still not boosted
        val hiss = FloatArray(24000) { i -> (0.001 * sin(i * 0.3)).toFloat() }
        val h = ReferenceAudio.clean(hiss, 48000)
        assertEquals(ReferenceQuality.SILENT, h.report.quality)
        assertTrue(peak(h.samples) < 0.01f)
    }

    @Test
    fun worksAcrossSampleRatesAndRejectsNonFiniteInput() {
        for (rate in intArrayOf(16000, 24000, 44100, 48000, 96000)) {
            val signal = FloatArray(rate) { i -> (0.2 * sin(2 * PI * 180 * i / rate) + 0.03).toFloat() }
            signal[100] = Float.NaN
            signal[200] = Float.POSITIVE_INFINITY
            val cleaned = ReferenceAudio.clean(signal, rate)
            assertTrue("rate $rate finite", cleaned.samples.all { it.isFinite() })
            assertTrue("rate $rate peak", peak(cleaned.samples) in 0.65f..0.72f)
            assertTrue("rate $rate edge", abs(cleaned.samples.first()) < 1e-4f && abs(cleaned.samples.last()) < 1e-4f)
            assertEquals(ReferenceQuality.GOOD, cleaned.report.quality)
        }
        val empty = ReferenceAudio.clean(FloatArray(0), 44100)
        assertEquals(0, empty.samples.size)
        assertEquals(ReferenceQuality.SILENT, empty.report.quality)
        var threw = false
        try { ReferenceAudio.clean(FloatArray(10), 0) } catch (e: IllegalArgumentException) { threw = true }
        assertTrue(threw)
    }

    @Test
    fun longThirtySecondRecordingIsHandledQuicklyAndKeepsTail() {
        val rate = 48000
        val seconds = 30
        val n = rate * seconds
        val long = FloatArray(n) { i ->
            val t = i / rate.toDouble()
            // speech-ish envelope: bursts with pauses
            val burst = if ((t.toInt() % 3) < 2) 1.0 else 0.15
            (0.3 * burst * sin(2 * PI * 180 * t) * (0.6 + 0.4 * sin(2 * PI * 2.5 * t))).toFloat()
        }
        val started = System.nanoTime()
        val cleaned = ReferenceAudio.clean(long, rate)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("long clean took ${elapsedMs}ms", elapsedMs < 4000)
        // head and tail contain 0.15 s quiet tails inside the 30 s clip → trim less than 1 s total
        val outSeconds = cleaned.samples.size.toDouble() / rate
        assertTrue("long duration $outSeconds", outSeconds in 29.0..30.0)
        assertTrue(peak(cleaned.samples) in 0.65f..0.72f)
        assertEquals(ReferenceQuality.GOOD, cleaned.report.quality)
        assertFalse(cleaned.report.clipped)
    }

    @Test
    fun cleaningTwiceIsStable() {
        val rate = 44100
        val raw = concat(FloatArray(rate / 4), tone(250.0, rate, 1.5, 0.35), FloatArray(rate / 3))
        val once = ReferenceAudio.clean(raw, rate)
        val twice = ReferenceAudio.clean(once.samples, rate)
        assertEquals(ReferenceQuality.GOOD, twice.report.quality)
        assertEquals(peak(once.samples), peak(twice.samples), 0.01f)
        val diff = abs(once.samples.size - twice.samples.size).toDouble() / rate
        assertTrue("duration drift ${diff}s", diff < 0.25)
    }
}

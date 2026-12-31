package com.audio8.tts.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for streaming rate policy and waveform seek slicing. */
class PlaybackPolicyTest {

    @Test
    fun streamTrackRateIsAlwaysNativeRate() {
        for (rate in intArrayOf(16000, 22050, 24000, 32000, 44100, 48000, 96000)) {
            assertEquals(PlaybackPolicy.NATIVE_STREAM_RATE, PlaybackPolicy.streamTrackRate(rate))
            assertEquals(rate, PlaybackPolicy.exportedRate(rate))
        }
        assertEquals(1000L, PlaybackPolicy.streamDurationMs(44100L))
    }

    @Test
    fun seekWindowSlicesFromRequestedFractionAndKeepsTotalDuration() {
        val rate = 44100
        val pcm = FloatArray(rate * 4) { (it % 1000) / 1000f } // 4.000 s
        val mid = PlaybackPolicy.seekWindow(pcm, rate, 0.5f)
        assertEquals("total duration stays 4 s", 4000L, mid.totalMs)
        assertEquals("base offset ≈ 2 s", 2000L, mid.baseMs)
        assertEquals(mid.samples.size, pcm.size - (rate * 2))
        assertEquals("slice starts at mid sample", pcm[rate * 2], mid.samples.first())
        // Original array is never mutated.
        assertEquals(pcm.size, rate * 4)
    }

    @Test
    fun seekWindowClampsOutOfRangeAndNonFiniteInput() {
        val rate = 24000
        val pcm = FloatArray(rate) { 0.5f }
        val neg = PlaybackPolicy.seekWindow(pcm, rate, -1f)
        assertEquals(0L, neg.baseMs)
        assertEquals(pcm.size, neg.samples.size)

        val pastEnd = PlaybackPolicy.seekWindow(pcm, rate, 5f)
        assertTrue("past-end seek leaves non-empty tail", pastEnd.samples.isNotEmpty())
        assertTrue(pastEnd.baseMs < pastEnd.totalMs)

        val nan = PlaybackPolicy.seekWindow(pcm, rate, Float.NaN)
        assertEquals(0L, nan.baseMs)

        val empty = PlaybackPolicy.seekWindow(FloatArray(0), rate, 0.5f)
        assertEquals(0, empty.samples.size)
        assertEquals(0L, empty.totalMs)
    }
}

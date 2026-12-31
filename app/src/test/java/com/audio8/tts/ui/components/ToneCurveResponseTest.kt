package com.audio8.tts.ui.components

import com.audio8.tts.audio.TonePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneCurveResponseTest {

    private val probe = floatArrayOf(60f, 120f, 250f, 1000f, 3000f, 6000f, 10000f)

    @Test
    fun naturalPresetIsFlatZeroDb() {
        val resp = toneFrequencyResponseDb(TonePreset.NATURAL, probe, 44100)
        assertEquals(probe.size, resp.size)
        for (v in resp) {
            assertEquals(0f, v, 1e-4f)
        }
    }

    @Test
    fun warmAndDeepLiftLowEndMoreThanHighEnd() {
        for (tone in listOf(TonePreset.WARM, TonePreset.DEEP)) {
            val r = toneFrequencyResponseDb(tone, probe, 44100)
            assertTrue("$tone response must be finite", r.all { it.isFinite() })
            val lowAvg = (r[0] + r[1]) / 2f
            val highAvg = (r[5] + r[6]) / 2f
            assertTrue("$tone low shelf should exceed high shelf (low=$lowAvg, high=$highAvg)", lowAvg > highAvg + 1.5f)
        }
    }

    @Test
    fun brightAndClearLiftHighEndMoreThanSubBass() {
        for (tone in listOf(TonePreset.BRIGHT, TonePreset.CLEAR)) {
            val r = toneFrequencyResponseDb(tone, probe, 44100)
            assertTrue("$tone response must be finite", r.all { it.isFinite() })
            val airAvg = (r[5] + r[6]) / 2f
            val subAvg = (r[0] + r[1]) / 2f
            assertTrue("$tone high shelf should exceed sub-bass (high=$airAvg, sub=$subAvg)", airAvg > subAvg + 1.5f)
        }
    }

    @Test
    fun sampleRatesAllYieldStableCurves() {
        for (sr in intArrayOf(16000, 24000, 44100, 48000)) {
            for (tone in TonePreset.entries) {
                val r = toneFrequencyResponseDb(tone, probe, sr)
                assertTrue("sr=$sr tone=$tone finite", r.all { it.isFinite() })
                assertTrue("sr=$sr tone=$tone magnitude bounded", r.all { kotlin.math.abs(it) < 30f })
            }
        }
    }
}

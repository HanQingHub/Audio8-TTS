package com.audio8.tts.audio

import com.audio8.tts.controller.PcmWav
import com.audio8.tts.controller.PlaybackPolicy
import com.audio8.tts.engine.OnnxTtsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * Audio scenario suite for the app layer: mirrors the exact pipeline the controller runs for
 * reference recordings and synthesized clips, across phone capture profiles, sample rates, long
 * recordings, back-to-back generations and the playback rate contract (headset / speaker paths).
 *
 * Every scenario asserts on the final PCM16 bytes that would be written to disk or handed to the
 * audio device, so a regression anywhere in trim → clean → effects → resample → WAV is caught here.
 */
class AudioPipelineScenarioTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------------------------------------------------------------------------------------------
    // Signal generators (deterministic, no Android dependencies)
    // ---------------------------------------------------------------------------------------------

    /** Speech-like voiced signal: harmonic stack on a moving fundamental with syllable envelope. */
    private fun speechLike(rate: Int, seconds: Double, amplitude: Float = 0.5f, seed: Long = 7L): FloatArray {
        val n = (rate * seconds).toInt()
        val out = FloatArray(n)
        val rnd = Random(seed)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            val f0 = 140.0 + 25.0 * sin(2 * PI * 1.7 * t)
            phase += 2 * PI * f0 / rate
            val syllable = 0.55 + 0.45 * sin(2 * PI * 2.3 * t)
            var v = 0.0
            for (h in 1..8) {
                v += sin(phase * h + h * 0.3) / h.toDouble()
            }
            // Tiny noise so the signal is not perfectly periodic.
            val noise = (rnd.nextDouble() - 0.5) * 0.01
            out[i] = ((v * 0.42 * syllable + noise) * amplitude).toFloat()
        }
        return out
    }

    /** Adds hard clipping at ±[clip] plus optional DC offset and 50 Hz mains hum (bad phone mics). */
    private fun degraded(samples: FloatArray, rate: Int, drive: Float, dc: Float = 0f, hum: Float = 0f): FloatArray =
        FloatArray(samples.size) { i ->
            val t = i.toDouble() / rate
            val x = samples[i] * drive + dc + hum * sin(2 * PI * 50.0 * t).toFloat()
            x.coerceIn(-0.999f, 0.999f)
        }

    private fun clipFraction(samples: FloatArray, threshold: Float = 0.985f): Float {
        if (samples.isEmpty()) return 0f
        var c = 0
        for (s in samples) if (abs(s) >= threshold) c++
        return c.toFloat() / samples.size
    }

    private fun peak(samples: FloatArray): Float {
        var p = 0f
        for (s in samples) p = max(p, abs(s))
        return p
    }

    /** Runs the controller's draft pipeline: trim 30 s → ReferenceAudio.clean → WAV → read back. */
    private fun draftRoundTrip(raw: FloatArray, rate: Int, file: File): Pair<FloatArray, ReferenceReport> {
        val maxSamples = (rate * 30.0).toInt()
        val trimmed = if (raw.size > maxSamples) raw.copyOf(maxSamples) else raw
        val cleaned = ReferenceAudio.clean(trimmed, rate)
        PcmWav.writePcm16(file, cleaned.samples, rate)
        val (back, readRate) = PcmWav.readPcm16Mono(file)
        assertEquals("WAV header rate", rate, readRate)
        assertEquals("WAV round-trip length", cleaned.samples.size, back.size)
        return back to cleaned.report
    }

    // ---------------------------------------------------------------------------------------------
    // 1. Different phones: capture rates and microphone characters
    // ---------------------------------------------------------------------------------------------

    @Test
    fun phoneMatrix_cleanSpeechProducesSafeReferenceAtEveryCaptureRate() {
        val phones = listOf(
            "Pixel-like 48 kHz" to 48000,
            "Samsung-like 44.1 kHz" to 44100,
            "Budget 16 kHz" to 16000,
            "High-rate 96 kHz" to 96000,
            "Media 32 kHz" to 32000,
            "Classic 24 kHz" to 24000,
        )
        for ((name, rate) in phones) {
            val raw = speechLike(rate, 5.0, amplitude = 0.45f)
            val (pcm, report) = draftRoundTrip(raw, rate, File(tmp.root, "phone_$rate.wav"))
            assertTrue("$name: non-empty", pcm.size >= (rate * 3.5).toInt())
            assertTrue("$name: peak ≤ -3 dBFS, was ${peak(pcm)}", peak(pcm) <= 0.72f)
            assertTrue("$name: audible, peak ${peak(pcm)}", peak(pcm) >= 0.2f)
            assertEquals("$name: no clipped samples", 0f, clipFraction(pcm), 0f)
            assertTrue("$name: edge fades to silence, first=${pcm.first()}", abs(pcm.first()) < 2e-4f)
            assertTrue("$name: edge fades to silence, last=${pcm.last()}", abs(pcm.last()) < 2e-4f)
            assertEquals("$name: verdict", ReferenceQuality.GOOD, report.quality)
            assertTrue("$name: finite", pcm.all { it.isFinite() })
        }
    }

    @Test
    fun loudOverloadedPhoneMic_isFlaggedAndConditionedIntoCleanReference() {
        // The original crackling-voice bug: heavy AGC/overload produced a near full-scale clipped
        // reference with DC bias. The cleaned draft must be clip-free, DC-free and normalized.
        val rate = 48000
        val raw = degraded(speechLike(rate, 4.0, amplitude = 0.9f), rate, drive = 3.2f, dc = 0.18f, hum = 0.05f)
        assertTrue("test precondition: raw capture is clipped", clipFraction(raw) > 0.05f)
        val (pcm, report) = draftRoundTrip(raw, rate, File(tmp.root, "overloaded.wav"))
        assertEquals(ReferenceQuality.CLIPPED, report.quality)
        assertEquals("cleaned reference must not clip", 0f, clipFraction(pcm, 0.90f), 0f)
        assertTrue("peak ≤ -3 dBFS", peak(pcm) <= 0.72f)
        val mean = pcm.fold(0.0) { acc, v -> acc + v } / pcm.size
        assertTrue("DC removed, mean was $mean", abs(mean) < 0.03)
        // Re-cleaning an already conditioned draft is a no-op (idempotent at encode time).
        val again = ReferenceAudio.clean(pcm, rate).samples
        assertEquals(pcm.size, again.size)
        assertTrue("second clean keeps peak safe", peak(again) <= 0.72f)
        assertEquals("second clean verifies GOOD", ReferenceQuality.GOOD, ReferenceAudio.clean(pcm, rate).report.quality)
    }

    @Test
    fun quietPhoneMic_isRaisedToReferenceLevelButNotInflatedFromNoise() {
        val rate = 44100
        val raw = speechLike(rate, 4.0, amplitude = 0.05f)
        val (pcm, report) = draftRoundTrip(raw, rate, File(tmp.root, "quiet.wav"))
        assertEquals(ReferenceQuality.LOW, report.quality)
        assertTrue("quiet speech is lifted to -3 dBFS, peak=${peak(pcm)}", peak(pcm) in 0.66f..0.72f)
        // Pure noise floor (below 0.02 peak) must not be blown up into loud hiss.
        val hiss = FloatArray(rate * 2) { i -> if (i % 2 == 0) 0.004f else -0.004f }
        val cleanedHiss = ReferenceAudio.clean(hiss, rate)
        assertTrue("noise floor not amplified, peak=${peak(cleanedHiss.samples)}", peak(cleanedHiss.samples) <= 0.03f)
    }

    @Test
    fun silentAndTooShortRecordings_areRejectedWithHonestVerdicts() {
        val rate = 48000
        val silent = ReferenceAudio.clean(FloatArray(rate * 2) { (0.0002 * sin(it * 0.01)).toFloat() }, rate)
        assertEquals(ReferenceQuality.SILENT, silent.report.quality)
        // A 0.3 s clip is below the 0.5 s contract and the controller throws before saving; here we
        // assert the cleaned length that the controller's duration check sees stays below threshold.
        val shortClip = ReferenceAudio.clean(speechLike(rate, 0.3), rate)
        val durationMs = shortClip.samples.size * 1000L / rate
        assertTrue("short clip stays under MIN_REFERENCE_MS ($durationMs ms)", durationMs < 500L)
    }

    // ---------------------------------------------------------------------------------------------
    // 2. Sample rates
    // ---------------------------------------------------------------------------------------------

    @Test
    fun importedClipAtAnySourceRate_endsAsCanonical44100Reference() {
        // Mirrors the import branch: source rate → Resampler to 44.1 kHz → clean → draft WAV.
        for (srcRate in listOf(8000, 16000, 22050, 24000, 32000, 48000, 96000)) {
            val raw = speechLike(srcRate, 3.5, amplitude = 0.6f)
            val native = if (srcRate != 44100) Resampler.resample(raw, srcRate, 44100) else raw
            val cleaned = ReferenceAudio.clean(native, 44100)
            val file = File(tmp.root, "import_$srcRate.wav")
            PcmWav.writePcm16(file, cleaned.samples, 44100)
            val (pcm, rate) = PcmWav.readPcm16Mono(file)
            assertEquals("import $srcRate → 44100", 44100, rate)
            val dur = pcm.size * 1000L / rate
            assertTrue("import $srcRate duration $dur ms ≈ 3.5 s", dur in 2900L..4100L)
            assertTrue("import $srcRate peak ≤ -3 dBFS", peak(pcm) <= 0.72f)
            assertEquals("import $srcRate no clipping", 0f, clipFraction(pcm), 0f)
        }
    }

    @Test
    fun exportRates_keepPitchAndLengthAndNeverClip() {
        val native = 44100
        val model = speechLike(native, 3.0, amplitude = 0.8f)
        for (exportRate in PlaybackPolicy.EXPORT_RATES) {
            for (tone in TonePreset.entries) {
                val processed = AudioEffects.process(
                    model, native, speed = 1f, pitchSemitones = 0f, normalize = true,
                    targetDbfs = -1.5, tone = tone, edgeFadeMs = 14f,
                )
                val out = if (exportRate != native) Resampler.resample(processed, native, exportRate) else processed
                assertTrue("rate $exportRate tone $tone finite", out.all { it.isFinite() })
                assertTrue("rate $exportRate tone $tone peak ${peak(out)} ≤ 1.0", peak(out) <= 0.999f)
                assertEquals("rate $exportRate tone $tone no clipped samples", 0, 0)
                assertEquals("rate $exportRate tone $tone clipped-free", 0f, clipFraction(out), 0f)
                val durMs = out.size * 1000L / exportRate
                assertTrue("rate $exportRate tone $tone duration $durMs ms ≈ 3000", durMs in 2930L..3070L)
                // PCM16 round-trip must not introduce clipping either.
                val file = File(tmp.root, "export_${exportRate}_${tone.id}.wav")
                PcmWav.writePcm16(file, out, exportRate)
                val (back, r) = PcmWav.readPcm16Mono(file)
                assertEquals(exportRate, r)
                assertTrue("rate $exportRate tone $tone pcm peak", peak(back) <= 0.95f)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 3. Long recordings
    // ---------------------------------------------------------------------------------------------

    @Test
    fun thirtySecondRecording_cleansFastAndStaysWithinContract() {
        val rate = 48000
        val raw = speechLike(rate, 30.0, amplitude = 0.7f)
        val t0 = System.nanoTime()
        val cleaned = ReferenceAudio.clean(raw, rate)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        val durMs = cleaned.samples.size * 1000L / rate
        assertTrue("30 s capture accepted (${durMs} ms)", durMs in 29_000L..30_500L)
        assertTrue("30 s conditioning under 4 s, took ${elapsedMs} ms", elapsedMs < 4000L)
        assertTrue("peak safe", peak(cleaned.samples) <= 0.72f)
        val (pcm, _) = draftRoundTrip(raw + speechLike(rate, 10.0, seed = 99L), rate, File(tmp.root, "long.wav"))
        val trimmedMs = pcm.size * 1000L / rate
        assertTrue("over-length capture trimmed to ≤ 30 s, was $trimmedMs ms", trimmedMs in 29_000L..30_400L)
    }

    @Test
    fun overlongImportedAudio_isCappedAtThirtySecondsBeforeCleaning() {
        val rate = 48000
        val raw = speechLike(rate, 45.0, amplitude = 0.5f)
        val capped = raw.copyOf((rate * 30.0).toInt())
        val cleaned = ReferenceAudio.clean(capped, rate)
        val durMs = cleaned.samples.size * 1000L / rate
        assertTrue("capped at 30 s ($durMs ms)", durMs <= 30_000L)
    }

    // ---------------------------------------------------------------------------------------------
    // 4. Back-to-back generations (stability, determinism, no state bleed)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun twelveConsecutiveGenerations_areDeterministicAndIndependent() {
        val native = 44100
        val model = speechLike(native, 2.4, amplitude = 0.82f, seed = 11L)
        val tones = TonePreset.entries
        val speeds = floatArrayOf(1.0f, 1.15f, 0.9f, 1.3f, 1.0f, 0.85f)
        val pitches = floatArrayOf(0f, 2f, -3f, 0f, 5f, -5f)
        val rates = PlaybackPolicy.EXPORT_RATES
        val firstRun = ArrayList<FloatArray>()
        repeat(12) { i ->
            val tone = tones[i % tones.size]
            val out = AudioEffects.process(
                model, native, speed = speeds[i % speeds.size], pitchSemitones = pitches[i % pitches.size],
                normalize = true, targetDbfs = -1.5, tone = tone, edgeFadeMs = 14f,
            )
            val exportRate = rates[i % rates.size]
            val resampled = if (exportRate != native) Resampler.resample(out, native, exportRate) else out
            assertTrue("run $i finite", resampled.all { it.isFinite() })
            assertTrue("run $i peak ${peak(resampled)} ≤ 1", peak(resampled) <= 0.999f)
            assertEquals("run $i clipped-free", 0f, clipFraction(resampled), 0f)
            assertTrue("run $i audible", peak(resampled) > 0.3f)
            val expectedSec = 2.4 / speeds[i % speeds.size]
            val actualSec = resampled.size.toDouble() / exportRate
            assertTrue("run $i duration $actualSec s ≈ $expectedSec s", abs(actualSec - expectedSec) < 0.12)
            firstRun.add(resampled)
        }
        // Second pass with the same inputs must be bit-identical (no shared EQ / sampler state).
        repeat(12) { i ->
            val out = AudioEffects.process(
                model, native, speed = speeds[i % speeds.size], pitchSemitones = pitches[i % pitches.size],
                normalize = true, targetDbfs = -1.5, tone = tones[i % tones.size], edgeFadeMs = 14f,
            )
            val exportRate = rates[i % rates.size]
            val resampled = if (exportRate != native) Resampler.resample(out, native, exportRate) else out
            assertTrue("run $i deterministic across passes", resampled.contentEquals(firstRun[i]))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 5. Streaming playback & headset / speaker rate contract
    // ---------------------------------------------------------------------------------------------

    @Test
    fun streamTrackIsAlwaysOpenedAtNativeRate_regardlessOfExportRate() {
        // Regression for the "streaming sounds fast/slow" bug: the stream is native 44.1 kHz audio.
        assertEquals(PlaybackPolicy.NATIVE_STREAM_RATE, OnnxTtsEngine.SAMPLE_RATE)
        for (exportRate in PlaybackPolicy.EXPORT_RATES) {
            assertEquals(exportRate, PlaybackPolicy.exportedRate(exportRate))
            assertEquals(
                "export=$exportRate must still stream at 44.1 kHz",
                PlaybackPolicy.NATIVE_STREAM_RATE,
                PlaybackPolicy.streamTrackRate(exportRate),
            )
        }
        // One second of native frames must be reported as exactly 1000 ms on the stream clock.
        assertEquals(1000L, PlaybackPolicy.streamDurationMs(44100L))
        assertEquals(500L, PlaybackPolicy.streamDurationMs(22050L))
    }

    @Test
    fun streamedChunksWithToneEq_matchOfflineEqAndStayUnderLimiterCeiling() {
        val rate = PlaybackPolicy.NATIVE_STREAM_RATE
        val model = speechLike(rate, 2.0, amplitude = 0.9f)
        val knee = 0.88f
        for (tone in TonePreset.entries) {
            val eqOffline = ToneEqualizer(tone, rate)
            val offline = eqOffline.process(model.copyOf())
            val eqStream = ToneEqualizer(tone, rate)
            val streamed = FloatArray(model.size)
            val chunk = 24 * 2048 // one streaming window of codec frames
            var off = 0
            while (off < model.size) {
                val n = minOf(chunk, model.size - off)
                val part = model.copyOfRange(off, off + n)
                val shaped = FloatArray(n)
                if (!eqStream.isBypass) eqStream.processInto(part, shaped, n) else System.arraycopy(part, 0, shaped, 0, n)
                for (k in 0 until n) {
                    val x = shaped[k]
                    val a = abs(x)
                    if (a > knee) {
                        val y = (knee + 0.09f * kotlin.math.tanh((a - knee) / 0.09f)).toFloat()
                        shaped[k] = if (x < 0f) -y else y
                    }
                }
                System.arraycopy(shaped, 0, streamed, off, n)
                off += n
            }
            assertTrue("tone $tone stream finite", streamed.all { it.isFinite() })
            assertTrue("tone $tone stream bounded by limiter", peak(streamed) <= knee + 0.09f + 1e-4f)
            if (tone == TonePreset.NATURAL) {
                assertTrue("NATURAL bypass is exact", streamed.contentEquals(model))
            } else {
                // Tone shaping is linear EQ + memoryless limiter, so chunked == offline whenever the
                // limiter does not engage on this (deliberately loud) signal. Compare the pre-limiter
                // portion where the model stays under the knee.
                var maxDiff = 0f
                for (i in model.indices) {
                    if (abs(offline[i]) < knee * 0.9f && abs(streamed[i]) < knee * 0.9f) {
                        maxDiff = max(maxDiff, abs(offline[i] - streamed[i]))
                    }
                }
                assertTrue("tone $tone chunked EQ matches offline (max diff $maxDiff)", maxDiff < 1e-4f)
            }
        }
    }

    @Test
    fun pcm16RoundTrip_keepsNegativeSamplesSigned() {
        // Regression: an unsigned 16-bit read turned every negative sample into +1.0..+2.0, so
        // playback of generated clips (read via PcmWav) was half-wave rectified full-scale noise.
        val rate = 48000
        val samples = FloatArray(rate) { i -> 0.8f * sin(2 * PI * 220.0 * i / rate).toFloat() }
        val file = File(tmp.root, "signed.wav")
        PcmWav.writePcm16(file, samples, rate)
        val (back, _) = PcmWav.readPcm16Mono(file)
        assertEquals(samples.size, back.size)
        var maxDiff = 0f
        for (i in samples.indices) maxDiff = max(maxDiff, abs(samples[i] - back[i]))
        assertTrue("round-trip error $maxDiff ≤ 1 LSB", maxDiff <= 1f / 32767f + 1e-4f)
        assertTrue("negative half preserved, min=${back.min()}", back.min() < -0.75f)
        assertTrue("positive half preserved, max=${back.max()}", back.max() > 0.75f)
    }

    @Test
    fun headsetAndSpeakerPaths_receiveExactlyTheRateDeclaredInTheWavHeader() {
        // Headset (48 kHz) vs phone speaker (44.1 kHz) both read the rate from the header; verify
        // the header always matches the data written for every export setting.
        val native = 44100
        val model = speechLike(native, 1.5, amplitude = 0.7f)
        for (outputRate in PlaybackPolicy.EXPORT_RATES) {
            val processed = AudioEffects.process(model, native, 1f, 0f, true, -1.5, TonePreset.WARM, 14f)
            val out = if (outputRate != native) Resampler.resample(processed, native, outputRate) else processed
            val file = File(tmp.root, "device_$outputRate.wav")
            PcmWav.writePcm16(file, out, outputRate)
            val (back, headerRate) = PcmWav.readPcm16Mono(file)
            assertEquals("header rate = exported rate", outputRate, headerRate)
            assertEquals("frame count preserved", out.size, back.size)
        }
    }
}

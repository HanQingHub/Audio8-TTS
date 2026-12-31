package com.audio8.tts.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.sin

/**
 * Real-model integration tests (no mocks). Model locations are resolved from the system property
 * `audio8.models.dir` (or environment variable AUDIO8_MODELS_DIR); when absent, each test probes
 * a few conventional workspace-relative locations. Tests skip with a clear message if the real
 * model files are not present on the machine.
 *
 * Run with:  bash .research/gw.sh --offline :engine:test --tests '*OnnxEngineRealModelTest*'
 */
class OnnxEngineRealModelTest {
    private val modelsDir: Path? = run {
        val candidates = listOfNotNull(
            System.getProperty("audio8.models.dir"),
            System.getenv("AUDIO8_MODELS_DIR"),
            "src/test/resources/models",
            ".research/models",
            "../.research/models",
        ).map { Path.of(it).toAbsolutePath().normalize() }
        candidates.firstOrNull { Files.isRegularFile(it.resolve("0.6B/runtime_manifest.json")) }
    }

    private fun require060(): Path {
        val d = modelsDir
        org.junit.Assume.assumeTrue("0.6B real model not found (set -Daudio8.models.dir=.../.research/models)", d != null)
        val dir = d!!.resolve("0.6B")
        org.junit.Assume.assumeTrue("0.6B slow model missing", Files.isRegularFile(dir.resolve("slow_ar_int4.onnx")))
        return dir
    }

    private fun require010(): Path {
        val d = modelsDir
        org.junit.Assume.assumeTrue("0.1B real model not found (set -Daudio8.models.dir=.../.research/models)", d != null)
        val dir = d!!.resolve("0.1B")
        org.junit.Assume.assumeTrue("0.1B slow model missing", Files.isRegularFile(dir.resolve("slow_ar_int8.onnx")))
        return dir
    }

    private fun stats(a: FloatArray): String {
        var peak = 0f
        var sumSq = 0.0
        for (v in a) {
            val av = kotlin.math.abs(v)
            if (av > peak) peak = av
            sumSq += v.toDouble() * v
        }
        val rms = if (a.isEmpty()) 0.0 else Math.sqrt(sumSq / a.size)
        return "n=${a.size} peak=%.5f rms=%.5f".format(peak, rms)
    }

    private fun tone(seconds: Double, rate: Int = 44100): FloatArray {
        val n = (seconds * rate).toInt()
        val rnd = java.util.SplittableRandom(7)
        return FloatArray(n) { i ->
            val t = i / rate.toDouble()
            (0.3 * sin(2 * PI * 440.0 * t) + 0.1 * sin(2 * PI * 880.0 * t) + 0.05 * (rnd.nextDouble() - 0.5)).toFloat()
        }
    }

    @Test
    fun encoderWorksOnSynthetic44kAnd48kPcm() {
        val dir = require060()
        val cfg = RuntimeConfig(modelDir = dir, modelKind = Audio8ModelKind.PREVIEW_0_6B, threads = 4)
        OnnxVoiceEncoder(cfg).use { enc ->
            val pcm = tone(1.5)
            val t0 = System.nanoTime()
            val codes = enc.encode(pcm, 44100)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            assertEquals(10, codes.size)
            val frames = codes[0].size
            assertTrue("frames>0", frames > 0)
            assertEquals("frames should be ceil(len/2048)", (pcm.size + 2047) / 2048, frames)
            assertTrue(codes.all { it.size == frames && it.all { v -> v in 0 until 4096 } })
            println("[encoder] 44.1k 1.5s -> frames=$frames loadMs=${enc.loadMs} encodeMs=%.1f codes[0][0..7]=%s rowMeans=%s".format(
                ms, codes[0].take(8), codes.map { r -> "%.0f".format(r.average()) }))

            // 48 kHz input must be resampled internally to the same frame count.
            val pcm48 = tone(1.5, 48000)
            val codes48 = enc.encode(pcm48, 48000)
            val len48 = Math.round(pcm48.size * 44100.0 / 48000.0).toInt()
            assertEquals((len48 + 2047) / 2048, codes48[0].size)
            assertEquals(codes[0].size, codes48[0].size)
            assertTrue(codes48.all { it.all { v -> v in 0 until 4096 } })
            // Too short / silent / NaN inputs are rejected with IllegalArgumentException.
            for (bad in listOf(FloatArray(1000) { 0.1f }, FloatArray(44100) { 0f }, FloatArray(44100) { Float.NaN })) {
                val failed = runCatching { enc.encode(bad, 44100) }.exceptionOrNull()
                assertTrue("expected IllegalArgumentException, got $failed", failed is IllegalArgumentException)
            }
            val bytes = pcm.size * 4L
            println("[encoder] loadMs=${enc.loadMs} 48k->frames=${codes48[0].size} bytes=$bytes (max_audio_bytes=52428800)")
        }
    }

    @Test
    fun engine01bStreamingWithBundledReferenceCodes() {
        val d = modelsDir
        org.junit.Assume.assumeTrue("models dir not found", d != null)
        // Prefer the shipped app asset (has reference_codes.npy); fall back to research copy.
        val candidates = listOf(
            Path.of("src/../app/src/main/assets/models/0.1B").toAbsolutePath().normalize(),
            Path.of("app/src/main/assets/models/0.1B").toAbsolutePath().normalize(),
            d!!.resolve("0.1B"),
        ).filter { Files.isRegularFile(it.resolve("slow_ar_int8.onnx")) }
        org.junit.Assume.assumeTrue("0.1B model dir not found", candidates.isNotEmpty())
        val dir = candidates.first()
        org.junit.Assume.assumeTrue("reference_codes.npy not found", Files.isRegularFile(dir.resolve("reference_codes.npy")))
        val manifest = ModelManifest.load(dir.resolve("runtime_manifest.json"), "manifest")
        val refText = manifest.string("reference_text")
        val arr = Npy.load(dir.resolve("reference_codes.npy"))
        assertEquals(2, arr.shape.size)
        assertEquals(10, arr.shape[0])
        val t = arr.shape[1]
        val refCodes = Array(10) { cb -> IntArray(t) { f -> arr.data[cb * t + f].toInt() } }
        val voice = VoiceReference(refCodes, refText)
        val cfg = RuntimeConfig(modelDir = dir, modelKind = Audio8ModelKind.PREVIEW_0_1B, threads = 4)
        println("[0.1B] modelDir=$dir refText=$refText refFrames=$t")
        val chunks = ArrayList<FloatArray>()
        val stages = LinkedHashSet<String>()
        var finalChunks = 0
        var normalChunks = 0
        val tTotal = System.nanoTime()
        OnnxTtsEngine(cfg).use { eng ->
            assertEquals("cpu", eng.activeBackend)
            val req = SynthesisRequest(text = "你好。", voice = voice, maxNewTokens = 8, chunkFrames = 4, streaming = true)
            val res = eng.synthesize(req, object : SynthesisListener {
                override fun onProgress(framesGenerated: Int, stage: String) { stages += stage }
                override fun onAudioChunk(samples: FloatArray, isFinal: Boolean) {
                    chunks += samples
                    if (isFinal) finalChunks++ else normalChunks++
                    println("[0.1B] chunk isFinal=$isFinal len=${samples.size} at ${(System.nanoTime() - tTotal) / 1_000_000} ms")
                }
            })
            val m = res.metrics
            println("[0.1B] metrics=$m")
            println("[0.1B] stages=$stages codes=$normalChunks normalChunks $finalChunks final; firstFrame=${res.codes.map { it.first() }}")
            println("[0.1B] audio ${stats(res.audio)} audioNonZero=${res.audio.any { it != 0f }}")
            assertTrue("frames>0", res.codes[0].isNotEmpty())
            assertTrue("frames <= 8", res.codes[0].size <= 8)
            assertEquals(10, res.codes.size)
            assertEquals(res.codes[0].size, m.framesGenerated)
            assertEquals(1, finalChunks)
            assertEquals(res.audio.size, chunks.sumOf { it.size })
            val joined = FloatArray(chunks.sumOf { it.size })
            var off = 0
            for (c in chunks) { System.arraycopy(c, 0, joined, off, c.size); off += c.size }
            assertTrue(res.audio.contentEquals(joined))
            assertEquals(44100, res.sampleRate)
            assertTrue(res.audio.isNotEmpty())
            assertTrue(res.audio.all { it.isFinite() })
            assertEquals(res.codes[0].size * 2048, res.audio.size)
            assertEquals(res.audio.size * 1000.0 / 44100.0, m.audioMs.toDouble(), 2.0)
            assertTrue(m.rtf > 0.0 && m.totalMs > 0 && m.prefillMs > 0 && m.generationMs > 0 && m.decodeMs > 0)
            assertTrue(m.firstAudioMs > 0 && m.firstAudioMs <= m.totalMs)
            assertTrue("stages contain loading/prefill/generating/decoding/postprocessing", stages.containsAll(listOf("loading", "prefill", "generating", "decoding", "postprocessing")))
            assertTrue(normalChunks >= 1)
        }
    }

    @Test
    fun engine01bNonStreamingMatchesStreamingForSameSeed() {
        val d = modelsDir ?: return
        val dir = listOf(
            Path.of("src/../app/src/main/assets/models/0.1B").toAbsolutePath().normalize(),
            Path.of("app/src/main/assets/models/0.1B").toAbsolutePath().normalize(),
            d.resolve("0.1B"),
        ).firstOrNull { Files.isRegularFile(it.resolve("slow_ar_int8.onnx")) } ?: return
        if (!Files.isRegularFile(dir.resolve("reference_codes.npy"))) return
        val manifest = ModelManifest.load(dir.resolve("runtime_manifest.json"), "manifest")
        val arr = Npy.load(dir.resolve("reference_codes.npy"))
        val t = arr.shape[1]
        val refCodes = Array(10) { cb -> IntArray(t) { f -> arr.data[cb * t + f].toInt() } }
        val voice = VoiceReference(refCodes, manifest.string("reference_text"))
        val cfg = RuntimeConfig(modelDir = dir, modelKind = Audio8ModelKind.PREVIEW_0_1B, threads = 4)
        OnnxTtsEngine(cfg).use { eng ->
            // 4 frames = one chunk: streaming decodes 4 frames, non-streaming decodes the same 4 frames → identical audio.
            val text = "你好。"
            val base = SynthesisRequest(text = text, voice = voice, maxNewTokens = 4, chunkFrames = 4, streaming = true)
            val a = eng.synthesize(base)
            val b = eng.synthesize(base.copy(streaming = false))
            println("[0.1B] repeat#1 metrics=${a.metrics}")
            println("[0.1B] nonstream metrics=${b.metrics}")
            for (cb in 0 until 10) assertTrue("same seed same codes cb=$cb", a.codes[cb].contentEquals(b.codes[cb]))
            assertEquals(a.audio.size, b.audio.size)
            assertTrue("streaming==nonstreaming audio", a.audio.contentEquals(b.audio))
            // Second run must hit the cached reference prefix: prefill only the target suffix.
            val c = eng.synthesize(base.copy(streaming = false))
            println("[0.1B] repeat#2 (prefix cache hit likely) metrics=${c.metrics}")
            assertTrue(c.audio.contentEquals(a.audio))
        }
    }

    private fun sampleStats(name: String, audio: FloatArray): Pair<Float, Double> {
        var peak = 0f; var sumSq = 0.0; var nans = 0; var nonzero = 0
        for (v in audio) {
            if (v.isNaN() || v.isInfinite()) nans++ else { if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v); if (v != 0f) nonzero++ }
            sumSq += v.toDouble() * v
        }
        val rms = if (audio.isEmpty()) 0.0 else Math.sqrt(sumSq / audio.size)
        println("[$name] audio n=${audio.size} peak=$peak rms=$rms nonzero=$nonzero nans=$nans")
        return peak to rms
    }

    @Test
    fun engine06bRealModelSynthesizesWithEncodedReference() {
        val dir = require060()
        val cfg = RuntimeConfig(modelDir = dir, modelKind = Audio8ModelKind.PREVIEW_0_6B, threads = 4)
        val tEnc = System.nanoTime()
        val voice = OnnxVoiceEncoder(cfg).use { enc ->
            val codes = enc.encode(tone(1.5), 44100)
            println("[0.6B] encoder frames=${codes[0].size} tookMs=${(System.nanoTime() - tEnc) / 1_000_000}")
            VoiceReference(codes, "参考音频")
        }
        val chunks = ArrayList<FloatArray>()
        var sawFinal = false
        var sawStreamingChunk = false
        OnnxTtsEngine(cfg).use { eng ->
            assertEquals("cpu", eng.activeBackend)
            val req = SynthesisRequest(text = "你好。", voice = voice, maxNewTokens = 3, chunkFrames = 4, streaming = false)
            val t0 = System.nanoTime()
            val res = eng.synthesize(req, object : SynthesisListener {
                override fun onAudioChunk(samples: FloatArray, isFinal: Boolean) {
                    chunks += samples
                    if (isFinal) sawFinal = true
                    println("[0.6B] chunk isFinal=$isFinal len=${samples.size} at ${(System.nanoTime() - t0) / 1_000_000} ms")
                }
            })
            val m = res.metrics
            println("[0.6B] metrics=$m")
            println("[0.6B] frames=${res.codes[0].size} firstFrame=${res.codes.map { it.first() }}")
            val (peak, rms) = sampleStats("0.6B", res.audio)
            assertTrue("frames>0", res.codes[0].isNotEmpty())
            assertTrue(res.codes[0].size <= 3)
            assertEquals(10, res.codes.size)
            assertEquals(res.codes[0].size, m.framesGenerated)
            assertEquals(44100, res.sampleRate)
            assertTrue(res.audio.isNotEmpty())
            assertTrue(res.audio.all { it.isFinite() })
            assertEquals(res.codes[0].size * 2048, res.audio.size)
            assertTrue("audio non-silent", peak > 1e-3f && rms > 1e-4)
            assertTrue(sawFinal)
            assertTrue(m.rtf > 0.0 && m.totalMs > 0 && m.prefillMs > 0 && m.generationMs > 0 && m.decodeMs > 0)
            // streaming=true on the same engine must also deliver real chunks then a final chunk
            chunks.clear(); sawFinal = false; sawStreamingChunk = false
            val t1 = System.nanoTime()
            val sr = eng.synthesize(req.copy(streaming = true, maxNewTokens = 8), object : SynthesisListener {
                override fun onAudioChunk(samples: FloatArray, isFinal: Boolean) {
                    chunks += samples
                    if (isFinal) sawFinal = true else sawStreamingChunk = true
                    println("[0.6B-stream] chunk isFinal=$isFinal len=${samples.size} at ${(System.nanoTime() - t1) / 1_000_000} ms")
                }
            })
            println("[0.6B-stream] metrics=${sr.metrics} frames=${sr.codes[0].size} totalChunks=${chunks.size} joined=${chunks.sumOf { it.size }} audio=${sr.audio.size} sawStreamingChunk=$sawStreamingChunk")
            assertTrue(sawFinal)
            assertEquals(sr.audio.size, chunks.sumOf { it.size })
            val joined = FloatArray(chunks.sumOf { it.size }); var off = 0
            for (c in chunks) { System.arraycopy(c, 0, joined, off, c.size); off += c.size }
            assertTrue("stream joined == result.audio", sr.audio.contentEquals(joined))
            println("[0.6B] engine loadMs=${eng.loadMs}")
    }
}
}

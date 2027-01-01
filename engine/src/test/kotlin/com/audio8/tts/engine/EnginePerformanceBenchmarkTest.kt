package com.audio8.tts.engine

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.SplittableRandom

/**
 * Manual performance benchmark for the real ONNX models (skipped unless `AUDIO8_BENCH=true`).
 *
 * Run with:
 *   AUDIO8_BENCH=true AUDIO8_BENCH_CACHE=D:/github/3/.research/engine_cache \
 *     bash .research/gw.sh --offline :engine:cleanTest :engine:test \
 *     --tests '*EnginePerformanceBenchmarkTest*' -i
 *
 * It prints per-phase timings (session init raw vs optimized-cache, engine ready, tokenizer load,
 * prefill / generation / decode per request) together with codes/audio hashes so output equality
 * across optimizations can be checked against earlier runs.
 */
class EnginePerformanceBenchmarkTest {
    private val modelsRoot: Path? = listOfNotNull(
        System.getProperty("audio8.models.dir"),
        System.getenv("AUDIO8_MODELS_DIR"),
        ".research/models",
        "../.research/models",
    ).map { Path.of(it).toAbsolutePath().normalize() }.firstOrNull { Files.isRegularFile(it.resolve("0.6B/runtime_manifest.json")) }

    private fun sha16(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(16)

    private fun hashCodes(codes: Array<IntArray>): String {
        val bb = ByteBuffer.allocate(codes.size * codes[0].size * 4)
        for (row in codes) for (v in row) bb.putInt(v)
        return sha16(bb.array())
    }

    private fun hashAudio(audio: FloatArray): String {
        val bb = ByteBuffer.allocate(audio.size * 4)
        for (v in audio) bb.putFloat(v)
        return sha16(bb.array())
    }

    private fun voice01b(dir: Path): VoiceReference {
        val manifest = ModelManifest.load(dir.resolve("runtime_manifest.json"), "manifest")
        val arr = Npy.load(dir.resolve("reference_codes.npy"))
        val t = arr.shape[1]
        val codes = Array(10) { cb -> IntArray(t) { f -> arr.data[cb * t + f].toInt() } }
        return VoiceReference(codes, manifest.string("reference_text"))
    }

    private fun voice06b(): VoiceReference {
        val rnd = SplittableRandom(7)
        return VoiceReference(Array(10) { IntArray(33) { rnd.nextInt(4096) } }, "参考音频")
    }

    private fun ms(block: () -> Unit): Long {
        val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000
    }

    private fun rawSessionCost(dir: Path, kind: Audio8ModelKind): String {
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        val slowName = if (kind == Audio8ModelKind.PREVIEW_0_1B) "slow_ar_int8.onnx" else "slow_ar_int4.onnx"
        val fastName = if (kind == Audio8ModelKind.PREVIEW_0_1B) "fast_ar_int8.onnx" else "fast_ar_int4.onnx"
        val slow = ms { openOrtSession(env, dir.resolve(slowName), " slow ", 4, InferenceBackend.CPU, requireOrt123 = kind == Audio8ModelKind.PREVIEW_0_6B, optimizedCache = false).close() }
        val fast = ms { openOrtSession(env, dir.resolve(fastName), " fast ", 4, InferenceBackend.CPU, optimizedCache = false).close() }
        val dec = ms { openOrtSession(env, dir.resolve("codec_decoder_fp16.onnx"), " decoder ", 4, InferenceBackend.CPU, optimizedCache = false).close() }
        return "slow=${slow}ms fast=${fast}ms decoder=${dec}ms sequentialTotal=${slow + fast + dec}ms"
    }

    private fun runModel(kind: Audio8ModelKind, dir: Path, cacheDir: Path) {
        println("[bench][${kind.id}] raw session init (no caches): ${rawSessionCost(dir, kind)}")
        val tokFile = dir.resolve("tokenizer/tokenizer.json")
        val tokCold = ms { BpeTokenizer.fromFile(tokFile, null) }
        BpeTokenizer.fromFile(tokFile, cacheDir) // ensure compiled cache exists
        val tokCached = ms { BpeTokenizer.fromFile(tokFile, cacheDir) }
        println("[bench][${kind.id}] tokenizer json=${tokCold}ms compiledCache=${tokCached}ms")

        val cfg = RuntimeConfig(modelDir = dir, modelKind = kind, threads = 4, cacheDir = cacheDir)
        val voice = if (kind == Audio8ModelKind.PREVIEW_0_1B) voice01b(dir) else voice06b()

        // First engine in this process (tokenizer/graph caches may be warm from prior runs).
        val construct1 = ms { val e = OnnxTtsEngine(cfg); e.close() }
        // Second engine: fully warm caches.
        lateinit var engine: OnnxTtsEngine
        val construct2 = ms { engine = OnnxTtsEngine(cfg) }
        val decoderWaitStart = System.nanoTime()
        while (engine.decoderReadyMs < 0 && (System.nanoTime() - decoderWaitStart) / 1_000_000 < 120_000) Thread.sleep(10)
        println("[bench][${kind.id}] engine construct coldJvm=${construct1}ms warm=${construct2}ms loadMs=${engine.loadMs} decoderReadyMs=${engine.decoderReadyMs}")
        engine.use { eng ->
            val reqA = SynthesisRequest(text = "你好。", voice = voice, maxNewTokens = 8, chunkFrames = 4, streaming = false, seed = 42)
            val tA = System.nanoTime()
            val rA = eng.synthesize(reqA)
            val wA = (System.nanoTime() - tA) / 1_000_000
            println("[bench][${kind.id}] A nonstream firstSynthInProcess wall=${wA}ms ${rA.metrics} codes=${hashCodes(rA.codes)} audio=${hashAudio(rA.audio)}")
            val reqB = SynthesisRequest(text = "今天天气很好，我们出去散步吧。", voice = voice, maxNewTokens = 6, chunkFrames = 4, streaming = false, seed = 42)
            val tB = System.nanoTime()
            val rB = eng.synthesize(reqB)
            val wB = (System.nanoTime() - tB) / 1_000_000
            println("[bench][${kind.id}] B nonstream wall=${wB}ms ${rB.metrics} codes=${hashCodes(rB.codes)} audio=${hashAudio(rB.audio)}")
            val tC = System.nanoTime()
            val rC = eng.synthesize(reqA.copy(streaming = true))
            val wC = (System.nanoTime() - tC) / 1_000_000
            println("[bench][${kind.id}] C stream(chunk=4) wall=${wC}ms ${rC.metrics} codes=${hashCodes(rC.codes)} audio=${hashAudio(rC.audio)} sameAudioAsA=${rA.audio.contentEquals(rC.audio)}")
        }

        // Fresh engine with the same cacheDir (simulates a new process): the persisted prefix
        // state should turn the first synthesis into a suffix-only prefill.
        val construct3 = ms { engine = OnnxTtsEngine(cfg) }
        engine.use { eng ->
            val reqA = SynthesisRequest(text = "你好。", voice = voice, maxNewTokens = 8, chunkFrames = 4, streaming = false, seed = 42)
            val tA = System.nanoTime()
            val rA = eng.synthesize(reqA)
            val wA = (System.nanoTime() - tA) / 1_000_000
            println("[bench][${kind.id}] freshEngine(cachedPrefix) construct=${construct3}ms loadMs=${eng.loadMs} firstSynth=${wA}ms prefillMs=${rA.metrics.prefillMs} codes=${hashCodes(rA.codes)} audio=${hashAudio(rA.audio)}")
        }
    }

    @Test
    fun benchmark() {
        assumeTrue("set AUDIO8_BENCH=true to run the real-model benchmark", System.getenv("AUDIO8_BENCH") == "true")
        val root = modelsRoot
        assumeTrue("models not found", root != null)
        val cacheDir = (System.getenv("AUDIO8_BENCH_CACHE") ?: System.getProperty("java.io.tmpdir") + "/audio8-bench-cache")
            .let { Path.of(it).toAbsolutePath().normalize() }
        Files.createDirectories(cacheDir)
        println("[bench] models=$root cacheDir=$cacheDir")
        runModel(Audio8ModelKind.PREVIEW_0_1B, root!!.resolve("0.1B"), cacheDir)
        runModel(Audio8ModelKind.PREVIEW_0_6B, root.resolve("0.6B"), cacheDir)
    }
}

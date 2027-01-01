package com.audio8.tts.engine

import java.nio.file.Path

/** The two official Audio8 preview checkpoints with real ONNX exports. */
enum class Audio8ModelKind(val id: String, val displayName: String, val quantization: String) {
    PREVIEW_0_1B("0.1B", "Audio8 TTS Preview 0.1B", "INT8"),
    PREVIEW_0_6B("0.6B", "Audio8 TTS Preview 0.6B", "INT4")
}

enum class InferenceBackend(val id: String, val label: String) { CPU("cpu", "ONNX Runtime CPU"), NNAPI("nnapi", "NNAPI（实验性）") }

data class RuntimeConfig(
    val modelDir: Path,
    val modelKind: Audio8ModelKind,
    val threads: Int = 4,
    val backend: InferenceBackend = InferenceBackend.CPU,
    /** "auto" resolves to the precision declared by the official runtime_manifest.json. */
    val quantization: String = "auto",
    /**
     * Optional directory for engine-owned caches (persisted attention/SSM prefix states, optimized graph
     * caches). When null, caches stay in memory only (or next to the model for optimized graphs).
     */
    val cacheDir: Path? = null
)

/** 10 codebook rows, each containing T frames in [0,4096). */
data class VoiceReference(val codes: Array<IntArray>, val referenceText: String) {
    init {
        require(codes.size == 10 && codes.all { it.isNotEmpty() && it.size == codes[0].size }) { "音色编码必须是 10 行等长的非空矩阵" }
        require(codes.all { row -> row.all { it in 0 until 4096 } }) { "音色编码超出 codebook 范围" }
    }
}

data class SynthesisRequest(
    val text: String,
    val voice: VoiceReference,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 50,
    val repetitionPenalty: Float = 1.0f,
    val seed: Long = 42L,
    val maxNewTokens: Int = 256,
    val chunkFrames: Int = 24,
    val streaming: Boolean = false
)

interface SynthesisListener {
    /** stage: loading, prefill, generating, decoding, postprocessing. */
    fun onProgress(framesGenerated: Int, stage: String) {}
    /** Real PCM chunk decoded from generated codec frames. Always mono float32 at 44.1 kHz. */
    fun onAudioChunk(samples: FloatArray, isFinal: Boolean) {}
}

data class SynthesisMetrics(
    val loadMs: Long = 0,
    val prefillMs: Long = 0,
    val generationMs: Long = 0,
    val decodeMs: Long = 0,
    val totalMs: Long = 0,
    val firstAudioMs: Long = 0,
    val framesGenerated: Int = 0,
    val audioMs: Long = 0,
    val rtf: Double = 0.0
)

data class SynthesisResult(
    val audio: FloatArray,
    val sampleRate: Int = 44100,
    val codes: Array<IntArray>,
    val metrics: SynthesisMetrics
)

interface Audio8TtsEngine : AutoCloseable {
    val config: RuntimeConfig
    val activeBackend: String
    /** Synchronous blocking inference. Call from a worker thread; cancellation is checked between steps. */
    fun synthesize(request: SynthesisRequest, listener: SynthesisListener = object : SynthesisListener {}, isCancelled: () -> Boolean = { false }): SynthesisResult
    /**
     * Precomputes (and, when the engine has a cache directory, persists) the target-independent
     * reference-voice prefix state so the next [synthesize] with this voice only has to run the
     * target-text suffix. Blocking; call from a worker thread.
     */
    fun warmPrefix(voice: VoiceReference, isCancelled: () -> Boolean = { false }) {}
}

/** Encoder used only while registering a reference voice. Loads registration/codec_encoder_fp16.onnx. */
interface Audio8VoiceEncoder : AutoCloseable {
    /** PCM is mono float32; resampling/padding to 44.1 kHz and multiples of 2048 is handled here. */
    fun encode(pcm: FloatArray, sampleRate: Int): Array<IntArray>
}

/** Public factory. Implementations are provided in OnnxTtsEngine.kt. */
object Audio8Engines {
    fun create(config: RuntimeConfig): Audio8TtsEngine = OnnxTtsEngine(config)
    fun createVoiceEncoder(config: RuntimeConfig): Audio8VoiceEncoder = OnnxVoiceEncoder(config)
}

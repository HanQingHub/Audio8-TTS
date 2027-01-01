package com.audio8.tts.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.SplittableRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.util.concurrent.CancellationException

/**
 * Real ONNX Runtime inference engine for the two official Audio8 preview checkpoints.
 *
 *  * [Audio8ModelKind.PREVIEW_0_6B] – full-sequence prefill on a KV-cached slow graph, then one
 *    ten-token fast autoregressive step per codec frame. Caches use the float16 (or float32, as
 *    reported by the graph) per-layer `cache_key_i` / `cache_value_i` inputs.
 *  * [Audio8ModelKind.PREVIEW_0_1B] – hybrid Mamba slow graph that consumes exactly one
 *    `[1,11,1]` column per run with packed `cache_keys` / `cache_values` / `conv_states` /
 *    `ssm_states`; the independent reference-voice prefix state is cached (LRU of 2, SHA-256 of
 *    the packed prefix codes).
 *
 * All caches use direct (off-heap) buffers so ONNX Runtime wraps them without copying; every
 * native tensor is closed after use.
 *
 * @throws EngineException during construction if a model file is missing or ORT cannot
 *   initialise the requested backend (never silently falls back).
 */
class OnnxTtsEngine(override val config: RuntimeConfig) : Audio8TtsEngine {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val manifest: ModelManifest
    private val modelDir: Path = config.modelDir.toAbsolutePath().normalize()
    private val kind: Audio8ModelKind = config.modelKind
    private val threads: Int = config.threads.coerceAtLeast(1)
    private val slow: OrtSession
    private val fast: OrtSession
    @Volatile private var closed = false
    private val decoderLock = Any()
    @Volatile private var decoderSession: OrtSession? = null
    @Volatile private var decoderError: Throwable? = null
    private val decoderReady = CountDownLatch(1)
    @Volatile private var decoderLoadMs: Long = -1L
    @Volatile private var decoderContractChecked = false
    private val promptEncoder: PromptEncoder
    private val semantics: SemanticSpec
    private val numCodebooks: Int
    private val maxSeqLen: Int
    private val hop: Int
    private val streamContextFrames: Int
    private val streamGuardFrames: Int
    private val codebookSize: Int
    private val slowInputs: Map<String, ai.onnxruntime.NodeInfo>
    private val fastInputs: Map<String, ai.onnxruntime.NodeInfo>
    @Volatile private var decoderInput: String = "codes"
    @Volatile private var decoderInputType: OnnxJavaType = OnnxJavaType.INT64

    /** Milliseconds spent constructing the sessions needed for generation (slow + fast, created in parallel). */
    val loadMs: Long

    /** Milliseconds from engine construction until the decoder session finished loading, or -1 while loading. */
    val decoderReadyMs: Long get() = decoderLoadMs

    override val activeBackend: String = config.backend.id

    private val prefixCache = object : LinkedHashMap<String, Slow01State>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Slow01State>?): Boolean = size > PREFIX_CACHE_CAPACITY
    }
    private val prefixCache06 = object : LinkedHashMap<String, Array<RealBuf>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Array<RealBuf>>?): Boolean = size > PREFIX_CACHE_CAPACITY
    }
    private val prefixLock = ReentrantLock()
    private val prefixDisk: PrefixStateCache
    /** Serializes synthesize()/warmPrefix() calls on this engine instance. */
    private val runLock = ReentrantLock()

    // Reused input tensors / buffers for the hot loops (created lazily, closed in close()).
    private var slow01: Slow01Ctx? = null
    private var slow06: Slow06Ctx? = null
    private var fast01Ctx: Fast01Ctx? = null
    private var fast06Ctx: Fast06Ctx? = null
    private var hidden01: RealBuf? = null
    private var hidden06: RealBuf? = null

    init {
        val t0 = System.nanoTime()
        try {
            manifest = ModelManifest.load(modelDir.resolve("runtime_manifest.json"), "runtime_manifest.json")
            val precision = resolvePrecision(manifest, config.quantization)
            val slowName: String
            val fastName: String
            if (kind == Audio8ModelKind.PREVIEW_0_1B) {
                slowName = manifest.stringMap("slow_decode_models")[precision]
                    ?: manifest.string("slow_decode_model", "slow_ar_$precision.onnx")
                fastName = manifest.stringMap("fast_models")[precision]
                    ?: manifest.string("fast_model", "fast_ar_$precision.onnx")
            } else {
                slowName = "slow_ar_$precision.onnx"
                fastName = "fast_ar_$precision.onnx"
            }
            val codecPrecision = manifest.string("default_codec_precision", "fp16")
            val codecModels = manifest.stringMap("codec_models")
            val codecName = codecModels[codecPrecision] ?: codecModels.values.firstOrNull() ?: "codec_decoder_$codecPrecision.onnx"
            numCodebooks = manifest.int("num_codebooks", 10)
            maxSeqLen = manifest.int("max_seq_len", 2048)
            hop = manifest.int("codec_hop_length", manifest.int("codec_frame_size", 2048))
            streamContextFrames = manifest.int("stream_context_frames", 128)
            streamGuardFrames = manifest.int("stream_guard_frames", 1)
            codebookSize = manifest.int("codebook_size", 4096)
            val semanticBegin = manifest.int("semantic_begin_id")
            val semanticEnd = manifest.int("semantic_end_id", semanticBegin + codebookSize - 1)
            val imEnd = if (manifest.has("im_end_id")) manifest.int("im_end_id") else manifest.int("eos_token_id")
            val layout = manifest.string(
                "slow_logits_layout",
                if (kind == Audio8ModelKind.PREVIEW_0_1B) "relative_semantic_then_eos" else "semantic_then_eos",
            )
            val relative = when (layout) {
                "semantic_then_eos" -> false
                "relative_semantic_then_eos" -> true
                else -> throw EngineException("不支持的 slow_logits_layout：$layout")
            }
            if (kind == Audio8ModelKind.PREVIEW_0_1B && !relative) {
                throw EngineException("0.1B 运行时要求 relative_semantic_then_eos logits，manifest 给出 $layout")
            }
            semantics = SemanticSpec(semanticBegin, semanticEnd, imEnd, relative, codebookSize)
            if (numCodebooks != 10) throw EngineException("仅支持 10 个码本，manifest 给出 $numCodebooks")

            // Tokenizer is independent of ORT; load first so malformed packages fail cheaply.
            val tokenizer = Audio8Text.loadTokenizer(modelDir.resolve("tokenizer").resolve("tokenizer.json"), config.cacheDir)
            promptEncoder = Audio8Text.promptEncoder(tokenizer, semanticBegin, numCodebooks)

            val slowPath = resolveModelFile(modelDir, slowName)
            val fastPath = resolveModelFile(modelDir, fastName)
            val decoderPath = resolveModelFile(modelDir, codecName)

            prefixDisk = PrefixStateCache(
                dir = config.cacheDir?.resolve("prefix"),
                tag = kind.id,
                maxFiles = if (kind == Audio8ModelKind.PREVIEW_0_1B) 2 else 4,
                maxTotalBytes = 160L * 1024 * 1024,
            )

            // slow / fast / decoder are independent graphs: initialize them concurrently. The decoder
            // is only needed after the first codec frames exist, so engine readiness waits for slow
            // + fast only and the decoder keeps loading in the background (overlapped with prefill).
            val pool = Executors.newFixedThreadPool(3) { r ->
                Thread(r, "audio8-ort-load").apply { isDaemon = true }
            }
            val slowF = pool.submit<OrtSession> {
                openOrtSession(env, slowPath, " slow ", threads, config.backend, requireOrt123 = true, optimizedCache = true)
            }
            val fastF = pool.submit<OrtSession> {
                openOrtSession(env, fastPath, " fast ", threads, config.backend, optimizedCache = true)
            }
            val decoderF = pool.submit<OrtSession> {
                openOrtSession(env, decoderPath, " decoder ", threads, config.backend, optimizedCache = false)
            }
            // Wait for the decoder in a watcher thread so a closed/failed engine never leaks it.
            Thread({
                var s: OrtSession? = null
                var failure: Throwable? = null
                try {
                    s = decoderF.get()
                } catch (e: Throwable) {
                    failure = (e as? ExecutionException)?.cause ?: e
                } finally {
                    synchronized(decoderLock) {
                        if (s != null && !closed) {
                            decoderSession = s
                            decoderLoadMs = (System.nanoTime() - t0) / 1_000_000L
                        } else {
                            if (s != null) runCatching { s.close() }
                            decoderError = failure ?: EngineException("引擎已关闭，decoder 未加载")
                        }
                    }
                    decoderReady.countDown()
                }
            }, "audio8-decoder-wait").apply { isDaemon = true; start() }

            var sSlow: OrtSession? = null
            var sFast: OrtSession? = null
            try {
                sSlow = try {
                    slowF.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                sFast = try {
                    fastF.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            } catch (t: Throwable) {
                runCatching { sSlow?.close() }
                runCatching { sFast?.close() }
                // The decoder watcher closes a late-arriving decoder session itself once `closed` is set.
                synchronized(decoderLock) { closed = true }
                runCatching { fastF.get(30, TimeUnit.SECONDS)?.close() }
                if (t is Exception) throw t
                throw EngineException("无法加载 ${config.modelKind.id} 引擎：${t.javaClass.name}: ${t.message}", t)
            } finally {
                pool.shutdown()
            }
            slow = sSlow
            fast = sFast
            slowInputs = slow.inputInfo
            fastInputs = fast.inputInfo
        } catch (e: Exception) {
            if (e is EngineException) throw e
            val trace = e.stackTrace.take(8).joinToString(" | ") { it.toString() }
            throw EngineException("无法加载 ${config.modelKind.id} 引擎（${config.modelDir}）：${e.javaClass.name}: ${e.message} @ $trace", e)
        }
        loadMs = (System.nanoTime() - t0) / 1_000_000L
    }

    /** Blocks until the decoder graph finished loading and validates its input contract once. */
    private fun awaitDecoder(): OrtSession {
        if (closed) throw EngineException("引擎已关闭")
        decoderReady.await()
        val s = synchronized(decoderLock) { decoderSession }
        if (s == null) {
            val err = decoderError
            throw EngineException("decoder 模型加载失败：${err?.message ?: err?.javaClass?.simpleName ?: "引擎已关闭"}", err)
        }
        ensureDecoderContract(s)
        return s
    }

    private fun ensureDecoderContract(s: OrtSession) {
        if (decoderContractChecked) return
        synchronized(decoderLock) {
            if (decoderContractChecked) return
            val dIn = s.inputInfo.entries.firstOrNull { it.key == "codes" } ?: s.inputInfo.entries.firstOrNull()
                ?: throw EngineException("decoder 图没有任何输入")
            val dInfo = dIn.value.info as? ai.onnxruntime.TensorInfo ?: throw EngineException("无法读取 decoder 输入 ${dIn.key} 的类型")
            if (dInfo.type != OnnxJavaType.INT64) throw EngineException("decoder 输入 ${dIn.key} 必须是 int64，实际为 ${dInfo.type}")
            decoderInput = dIn.key
            decoderInputType = dInfo.type
            decoderContractChecked = true
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Graph contracts
    // ---------------------------------------------------------------------------------------------

    private data class SemanticSpec(
        val begin: Int,
        val end: Int,
        val stop: Int,
        val relative: Boolean,
        val codebookSize: Int,
    )

    private fun resolvePrecision(m: ModelManifest, requested: String): String {
        val available = m.stringList("available_precisions").ifEmpty { listOf(m.string("default_precision")) }
        val q = requested.trim().lowercase()
        if (q == "auto" || q.isEmpty()) return m.string("default_precision", available.first())
        val normalized = when (q) {
            "fp32", "float32" -> "fp32"
            "fp16", "float16" -> "fp16"
            "int8" -> "int8"
            "int4" -> "int4"
            else -> q
        }
        if (normalized !in available.map { it.lowercase() }) {
            throw EngineException("${config.modelKind.id} 不支持量化精度 \"$requested\"，可用：$available")
        }
        return available.first { it.lowercase() == normalized }
    }

    private fun dtypeOf(name: String, context: String): OnnxJavaType {
        val map = if (context == "slow") slowInputs else fastInputs
        val info = map[name]?.info as? ai.onnxruntime.TensorInfo
            ?: throw EngineException("$context 图缺少输入 $name（实际输入：${map.keys}）")
        return Orts.requireRealDtype(info.type, "$context.$name")
    }

    // ---------------------------------------------------------------------------------------------
    // Public synthesis
    // ---------------------------------------------------------------------------------------------

    override fun close() {
        val dec = synchronized(decoderLock) {
            closed = true
            val d = decoderSession
            decoderSession = null
            d
        }
        decoderReady.countDown()
        if (dec != null) closeQuietly(dec)
        closeQuietly(fast)
        closeQuietly(slow)
        prefixDisk.close()
        fast01Ctx?.close(); fast01Ctx = null
        fast06Ctx?.close(); fast06Ctx = null
        slow01?.close(); slow01 = null
        slow06?.close(); slow06 = null
        hidden01 = null
        hidden06 = null
        decodeCodesScratch = null
        decodeScratch = null
        synchronized(prefixCache) { prefixCache.clear() }
        synchronized(prefixCache06) { prefixCache06.clear() }
    }

    private fun closeQuietly(c: AutoCloseable) {
        try {
            c.close()
        } catch (_: Exception) {
        }
    }

    override fun synthesize(
        request: SynthesisRequest,
        listener: SynthesisListener,
        isCancelled: () -> Boolean,
    ): SynthesisResult = runLock.withLock {
        if (closed) throw EngineException("引擎已关闭")
        synthesizeLocked(request, listener, isCancelled)
    }

    /** Precomputes (and persists when a cache directory is configured) the target-independent prefix state. */
    override fun warmPrefix(voice: VoiceReference, isCancelled: () -> Boolean) {
        if (closed) return
        runLock.withLock {
            if (closed) return
            val prompt = try {
                promptEncoder.build("。", voice.referenceText, voice.codes)
            } catch (_: Exception) {
                return
            }
            if (prompt.isEmpty() || prompt[0].isEmpty()) return
            if (kind == Audio8ModelKind.PREVIEW_0_1B) {
                obtainPrefixState(prompt, voice, isCancelled)
            } else {
                prepare06Prefix(prompt, voice, isCancelled)
            }
        }
    }

    private fun synthesizeLocked(
        request: SynthesisRequest,
        listener: SynthesisListener,
        isCancelled: () -> Boolean,
    ): SynthesisResult {
        val wall0 = System.nanoTime()
        validateRequest(request)
        listener.onProgress(0, "loading")
        // The prompt encoder output is [11][T]; build it before any heavy work.
        val prompt = buildPrompt(request)
        val promptLen = prompt[0].size
        if (promptLen <= 0) throw EngineException("提示词为空，无法合成")
        if (promptLen >= maxSeqLen) throw EngineException("提示词长度 $promptLen 超出最大序列长度 $maxSeqLen")
        val maxFrames = minOf(request.maxNewTokens, maxSeqLen - promptLen)
        checkCancelled(isCancelled)
        listener.onProgress(0, "prefill")

        val rng = SplittableRandom(request.seed)
        val generated = ArrayList<IntArray>(maxFrames.coerceAtMost(4096))
        var prefillNs = 0L
        var generationNs = 0L
        val decodeNs = java.util.concurrent.atomic.AtomicLong(0L)
        val firstAudioNs = java.util.concurrent.atomic.AtomicLong(-1L)

        // Streaming accumulator (official stream() windowing).
        val streaming = request.streaming
        val chunkFrames = request.chunkFrames
        var emittedSamples = 0
        val outChunks = ArrayList<FloatArray>()
        val totalSamples = java.util.concurrent.atomic.AtomicLong(0L)

        fun emit(samples: FloatArray, isFinal: Boolean) {
            if (samples.isNotEmpty()) firstAudioNs.compareAndSet(-1L, System.nanoTime() - wall0)
            listener.onAudioChunk(samples, isFinal)
        }

        // In streaming mode every finished chunk window is decoded on a dedicated worker thread
        // while the slow/fast models keep generating the next frames. The worker processes windows
        // strictly in submission order and delivers chunks (including the final one) from a single
        // thread, so emitted audio and callback ordering are identical to the synchronous path.
        val streamWorker: java.util.concurrent.ExecutorService? = if (streaming) {
            Executors.newSingleThreadExecutor { r -> Thread(r, "audio8-stream-decode").apply { isDaemon = true } }
        } else null
        val streamAborted = java.util.concurrent.atomic.AtomicBoolean(false)
        val workerError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val chunkLock = Any()
        var streamTasksDone: java.util.concurrent.Future<*>? = null

        fun decodeWindowSync(startFrame: Int, endFrameExclusive: Int): FloatArray {
            val d0 = System.nanoTime()
            try {
                val frames = generated.subList(startFrame, endFrameExclusive)
                return decodeFrames(frames, reusableOutput = streaming)
            } finally {
                decodeNs.addAndGet(System.nanoTime() - d0)
            }
        }

        fun submitStreamWindow(isFinal: Boolean) {
            val len = generated.size
            val startFrame = maxOf(0, len - streamContextFrames - chunkFrames)
            val audioLen = (len - startFrame) * hop
            val absoluteStart = startFrame.toLong() * hop
            val guardSamples = if (isFinal) 0 else streamGuardFrames * hop
            val stableEnd = absoluteStart + maxOf(0, audioLen - guardSamples)
            val begin = maxOf(0L, emittedSamples - absoluteStart).toInt().coerceAtMost(audioLen)
            val end = maxOf(begin.toLong(), stableEnd - absoluteStart).toInt().coerceAtMost(audioLen)
            val emitSize = if (isFinal) maxOf(0, audioLen - begin) else maxOf(0, end - begin)
            emittedSamples += emitSize
            // Snapshot the frames for this window: `generated` keeps growing on the caller thread.
            val frames = ArrayList<IntArray>(len - startFrame)
            for (i in startFrame until len) frames.add(generated[i])
            val worker = streamWorker ?: throw IllegalStateException("stream decode worker missing")
            streamTasksDone = worker.submit {
                if (streamAborted.get()) return@submit
                if (emitSize == 0) {
                    if (isFinal && !streamAborted.get()) emit(FloatArray(0), true)
                    return@submit
                }
                val d0 = System.nanoTime()
                try {
                    val audio = decodeFrames(frames, reusableOutput = true)
                    if (streamAborted.get()) return@submit
                    val chunk = audio.copyOfRange(begin, begin + emitSize)
                    synchronized(chunkLock) {
                        outChunks += chunk
                        totalSamples.addAndGet(chunk.size.toLong())
                    }
                    emit(chunk, isFinal)
                } catch (t: Throwable) {
                    workerError.compareAndSet(null, t)
                } finally {
                    decodeNs.addAndGet(System.nanoTime() - d0)
                }
            }
        }

        var lastLogits: FloatArray

        if (kind == Audio8ModelKind.PREVIEW_0_6B) {
            // Prefix-cached prefill: only the target-dependent suffix is run when the voice's
            // reference prefix state is already known (memory or disk).
            lastLogits = run {
                val p0 = System.nanoTime()
                try {
                    val startPos = prepare06Prefix(prompt, request.voice, isCancelled)
                    checkCancelled(isCancelled)
                    prefill06Range(prompt, startPos, promptLen, readLogits = true)
                        ?: throw EngineException("0.6B 提示词 prefill 未返回 logits")
                } finally {
                    prefillNs += System.nanoTime() - p0
                }
            }
        } else {
            val p0 = System.nanoTime()
            var result: Slow01Result? = null
            try {
                val state = obtainPrefixState(prompt, request.voice, isCancelled)
                checkCancelled(isCancelled)
                for (position in state.startPosition until promptLen) {
                    checkCancelled(isCancelled)
                    result = slowStep01(prompt, position, state)
                }
            } finally {
                prefillNs += System.nanoTime() - p0
            }
            val r = result ?: throw EngineException("0.1B 提示词没有产生可用的最终状态")
            lastLogits = r.logits
        }
        listener.onProgress(0, "generating")

        val previous = ArrayDeque<Int>()
        val gStart = System.nanoTime()
        try {
            try {
                var step = 0
                while (step < maxFrames) {
                    checkCancelled(isCancelled)
                    workerError.get()?.let { throw EngineException("codec decoder 推理失败：${it.message}", it) }
                    val semantic = sampleSemantic(lastLogits, previous, request, rng, gumbelStyle = kind == Audio8ModelKind.PREVIEW_0_1B)
                    if (semantic == semantics.stop) break
                    previous.addLast(semantic)
                    while (previous.size > 10) previous.removeFirst()
                    val first: Int = if (kind == Audio8ModelKind.PREVIEW_0_1B) {
                        val rel = semantic - semantics.begin
                        if (rel !in 0 until semantics.codebookSize) {
                            throw EngineException("0.1B 采样得到越界的 semantic token $semantic（期望区间 ${semantics.begin}..${semantics.end} 或 EOS ${semantics.stop}）")
                        }
                        rel
                    } else {
                        (semantic - semantics.begin).coerceIn(0, semantics.codebookSize - 1)
                    }
                    val frame = IntArray(numCodebooks)
                    frame[0] = first
                    if (kind == Audio8ModelKind.PREVIEW_0_6B) {
                        val ctx = ensureFast06()
                        // Fresh fast caches for every frame: clear in place.
                        for (pair in ctx.caches) { pair[0].zero(); pair[1].zero() }
                        var token = first
                        // Step 0 consumes the slow hidden state; the logits of this step are discarded.
                        fastStep06(ctx, tokenId = 0, useSlowHidden = true, position = 0)
                        for (pos in 1 until numCodebooks) {
                            val logits = fastStep06(ctx, token, false, pos)
                            token = sampleToken(logits, request, rng, gumbelStyle = false)
                            frame[pos] = token
                        }
                    } else {
                        val ctx = ensureFast01()
                        // Fresh fast caches for every frame: clear in place.
                        for (pair in ctx.caches) { pair[0].zero(); pair[1].zero() }
                        // First fast step: always use the slow hidden, discard logits (official fast_first).
                        fastStep01(ctx, tokenId = 0, useSlowHidden = true, position = 0)
                        var token = first
                        for (pos in 1 until numCodebooks) {
                            val logits = fastStep01(ctx, token, false, pos)
                            token = sampleToken(logits, request, rng, gumbelStyle = true)
                            frame[pos] = token
                        }
                    }
                    generated += frame
                    listener.onProgress(generated.size, "generating")
                    if (streaming && generated.size % chunkFrames == 0) {
                        listener.onProgress(generated.size, "decoding")
                        submitStreamWindow(isFinal = false)
                        listener.onProgress(generated.size, "generating")
                    }
                    step++
                    if (step >= maxFrames) break
                    checkCancelled(isCancelled)
                    // Advance the slow model with [semantic, frame...].
                    val column = IntArray(numCodebooks + 1)
                    column[0] = semantic
                    for (i in 0 until numCodebooks) column[i + 1] = frame[i]
                    if (kind == Audio8ModelKind.PREVIEW_0_6B) {
                        val position = promptLen + (step - 1)
                        if (position >= maxSeqLen) break
                        lastLogits = slowDecode06(column, position)
                    } else {
                        val position = promptLen + (step - 1)
                        if (position >= maxSeqLen) break
                        val r = slowStep01Single(column, position, ensureSlow01().state)
                        lastLogits = r.logits
                    }
                }
            } finally {
                generationNs += System.nanoTime() - gStart
            }
            if (generated.isEmpty()) {
                throw EngineException("模型未生成任何 codec 帧（第一个 slow 位置即采样到 EOS）")
            }

            // ---------------- decoding / post-processing ----------------
            listener.onProgress(generated.size, "decoding")
            if (streaming) {
                submitStreamWindow(isFinal = true)
                val done = streamTasksDone
                if (done != null) {
                    try {
                        done.get()
                    } catch (e: ExecutionException) {
                        workerError.compareAndSet(null, e.cause ?: e)
                    }
                }
                streamWorker?.shutdown()
                val err = workerError.get()
                if (err != null) {
                    if (err is EngineException) throw err
                    if (err is CancellationException) throw err
                    throw EngineException("codec decoder 推理失败：${err.message}", err)
                }
            } else {
                val audio = decodeWindowSync(0, generated.size)
                outChunks += audio
                totalSamples.addAndGet(audio.size.toLong())
                emit(audio, true)
                firstAudioNs.set(System.nanoTime() - wall0)
            }
        } catch (t: Throwable) {
            val worker = streamWorker
            if (worker != null) {
                // Suppress further chunk delivery and wait for an in-flight decode window so the
                // decoder session is never used after this call returns (or is closed).
                streamAborted.set(true)
                worker.shutdownNow()
                runCatching { worker.awaitTermination(30, TimeUnit.SECONDS) }
            }
            throw t
        }
        listener.onProgress(generated.size, "postprocessing")
        val audio = FloatArray(totalSamples.get().toInt())
        var off = 0
        for (c in outChunks) {
            System.arraycopy(c, 0, audio, off, c.size)
            off += c.size
        }
        if (audio.any { !it.isFinite() }) throw EngineException("decoder 输出了非有限采样值（NaN/Inf）")
        val wallNs = System.nanoTime() - wall0
        val totalMs = wallNs / 1_000_000L
        val audioMs = if (audio.isNotEmpty()) Math.round(audio.size * 1000.0 / SAMPLE_RATE) else 0L
        val firstAudio = firstAudioNs.get()
        val metrics = SynthesisMetrics(
            loadMs = loadMs,
            prefillMs = prefillNs / 1_000_000L,
            generationMs = generationNs / 1_000_000L,
            decodeMs = decodeNs.get() / 1_000_000L,
            totalMs = totalMs,
            firstAudioMs = if (firstAudio >= 0) firstAudio / 1_000_000L else totalMs,
            framesGenerated = generated.size,
            audioMs = audioMs,
            rtf = if (totalMs > 0 && audioMs > 0) totalMs.toDouble() / audioMs else 0.0,
        )
        val codes = Array(numCodebooks) { cb -> IntArray(generated.size) { fi -> generated[fi][cb] } }
        return SynthesisResult(audio, SAMPLE_RATE, codes, metrics)
    }

    // ---------------------------------------------------------------------------------------------
    // Prompt / sampling / decoding helpers
    // ---------------------------------------------------------------------------------------------

    private fun validateRequest(request: SynthesisRequest) {
        val voice = request.voice
        if (voice.codes.size != numCodebooks) throw EngineException("音色编码需要 $numCodebooks 行，实际 ${voice.codes.size}")
        val frames = voice.codes[0].size
        if (frames == 0 || voice.codes.any { it.size != frames }) throw EngineException("音色编码必须是 10 行等长的非空矩阵")
        if (frames > maxSeqLen) throw EngineException("音色参考帧数 $frames 超出最大序列长度 $maxSeqLen")
        if (request.maxNewTokens < 0) throw IllegalArgumentException("maxNewTokens 不能为负：${request.maxNewTokens}")
        if (request.streaming && request.chunkFrames !in 4..128) throw IllegalArgumentException("chunkFrames 必须在 4..128 之间：${request.chunkFrames}")
        val temp = request.temperature
        if (temp.isNaN() || temp < 0f) throw IllegalArgumentException("temperature 必须是非负有限数：$temp")
        val topP = request.topP
        if (topP.isNaN() || topP <= 0f) throw IllegalArgumentException("topP 必须为正数：$topP")
        if (request.topK <= 0) throw IllegalArgumentException("topK 必须为正整数：${request.topK}")
        val penalty = request.repetitionPenalty
        if (penalty.isNaN() || penalty <= 0f) throw IllegalArgumentException("repetitionPenalty 必须为正数：$penalty")
    }

    private fun buildPrompt(request: SynthesisRequest): Array<IntArray> {
        val built: Array<IntArray>
        try {
            built = promptEncoder.build(request.text, request.voice.referenceText, request.voice.codes)
        } catch (e: EngineException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw EngineException("提示词编码失败：${e.message}", e)
        }
        if (built.size != numCodebooks + 1) throw EngineException("提示词编码应返回 ${numCodebooks + 1} 行，实际 ${built.size}")
        val t = built[0].size
        if (t <= 0 || built.any { it.size != t }) throw EngineException("提示词编码返回的矩阵不是非空等长矩阵")
        return built
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("Audio8 合成已取消")
    }

    /** Official `_sample_semantic`: always evaluates normal then high with the same RNG stream. */
    private fun sampleSemantic(
        logits: FloatArray,
        previous: ArrayDeque<Int>,
        request: SynthesisRequest,
        rng: SplittableRandom,
        gumbelStyle: Boolean,
    ): Int {
        val expected = semantics.codebookSize + 1
        if (logits.size != expected) throw EngineException("slow logits 维度异常：${logits.size}，期望 $expected")
        // Copy because the first-frame EOS mask mutates the array.
        var values = logits
        if (kind == Audio8ModelKind.PREVIEW_0_1B) {
            if (previous.isEmpty()) {
                values = logits.copyOf()
                values[values.size - 1] = Float.NEGATIVE_INFINITY
            }
        }
        val temperature = request.temperature.toDouble()
        val topP = request.topP.toDouble()
        val topK = request.topK
        val penalty = request.repetitionPenalty
        val gumbel = gumbelStyle

        // Optional standard repetition penalty on previously generated semantic tokens.
        var penalized: FloatArray? = null
        if (penalty != 1.0f && previous.isNotEmpty()) {
            val p = values.copyOf()
            val begin = semantics.begin
            for (prev in previous) {
                val idx = if (semantics.relative) prev - begin else prev - begin
                if (idx in 0 until p.size - 1) {
                    val v = p[idx].toDouble()
                    if (v.isFinite()) p[idx] = (if (v > 0) v / penalty else v * penalty).toFloat()
                }
            }
            penalized = p
        }
        val samplingInput = penalized ?: values
        val normalIdx = TtsSampling.sample(samplingInput, temperature, topP, topK, rng, gumbel)
        val highIdx = TtsSampling.sample(samplingInput, 1.0, 0.9, topK, rng, gumbel)
        val normal = decodeSemanticIndex(normalIdx, expected)
        val high = decodeSemanticIndex(highIdx, expected)
        return if (normal in semantics.begin..semantics.end && normal in previous) high else normal
    }

    private fun decodeSemanticIndex(index: Int, expected: Int): Int =
        if (index == expected - 1) semantics.stop
        else if (semantics.relative) semantics.begin + index
        else semantics.begin + index

    private fun sampleToken(logits: FloatArray, request: SynthesisRequest, rng: SplittableRandom, gumbelStyle: Boolean): Int {
        if (logits.size != codebookSize) throw EngineException("fast logits 维度异常：${logits.size}，期望 $codebookSize")
        return TtsSampling.sample(logits, request.temperature.toDouble(), request.topP.toDouble(), request.topK, rng, gumbelStyle)
    }

    // ---------------------------------------------------------------------------------------------
    // 0.6B: full-sequence prefill + per-layer KV caches
    // ---------------------------------------------------------------------------------------------

    private fun validSlow06Layers(): Int = manifest.int("num_layers", 24)
    private fun fast06Layers(): Int = manifest.int("num_fast_layers", 4)

    private fun kvShape06(): LongArray = longArrayOf(
        1L,
        manifest.int("n_local_heads", 2).toLong(),
        maxSeqLen.toLong(),
        manifest.int("head_dim", 64).toLong(),
    )

    private fun fastKvShape06(): LongArray = longArrayOf(
        1L,
        manifest.int("fast_n_local_heads", 2).toLong(),
        numCodebooks.toLong(),
        manifest.int("fast_head_dim", 64).toLong(),
    )

    private fun emptySlow06(): Array<RealBuf> {
        val layers = validSlow06Layers()
        val dtype = dtypeOf("cache_key_0", "slow")
        val shape = kvShape06()
        val size = Orts.product(shape).toInt()
        return Array(layers * 2) { RealBuf.zeros(dtype, size) }
    }

    private fun emptyFast06(): Array<Array<RealBuf>> {
        val layers = fast06Layers()
        val dtype = dtypeOf("cache_key_0", "fast")
        val size = Orts.product(fastKvShape06()).toInt()
        return Array(layers) { arrayOf(RealBuf.zeros(dtype, size), RealBuf.zeros(dtype, size)) }
    }

    private class HiddenResult(val first: RealBuf, val second: OnnxJavaType)

    private fun tensorLongs(env: OrtEnvironment, shape: LongArray, values: LongArray): OnnxTensor {
        return OnnxTensor.createTensor(env, java.nio.LongBuffer.wrap(values), shape)
    }

    /** Direct (native-order) long buffer used as a mutable zero-copy input tensor; position stays 0. */
    private fun directLongBuffer(n: Int): LongBuffer =
        java.nio.ByteBuffer.allocateDirect(n * 8).order(java.nio.ByteOrder.nativeOrder()).asLongBuffer()

    private fun floatArrayToTensor(env: OrtEnvironment, data: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    /** Stable SHA-256 key over the packed prefix columns [11][shared] int64, little-endian (matches numpy tobytes). */
    private fun prefixKey(prompt: Array<IntArray>, shared: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteBuffer.allocate(8 * (numCodebooks + 1)).order(ByteOrder.LITTLE_ENDIAN)
        for (col in 0 until shared) {
            chunk.clear()
            for (r in 0 until numCodebooks + 1) chunk.putLong(prompt[r][col].toLong())
            chunk.flip()
            digest.update(chunk)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Persistent slow-model caches and per-step decode inputs for 0.6B (no per-frame tensor churn). */
    private inner class Slow06Ctx {
        val layers = validSlow06Layers()
        /** Reused per-layer/per-head destination offsets for KV delta copies. */
        val kvDst = IntArray(manifest.int("n_local_heads", 2))
        val caches: Array<RealBuf> = emptySlow06()
        val keyNames: Array<String> = Array(layers) { "key_delta_$it" }
        val valueNames: Array<String> = Array(layers) { "value_delta_$it" }
        private val cacheTensors: Array<OnnxTensor> = Array(layers * 2) { i -> caches[i].createTensor(env, kvShape06()) }
        private val decodeCodesBuf = directLongBuffer(numCodebooks + 1)
        private val decodePosBuf = directLongBuffer(1)
        private val decodeCodesT = OnnxTensor.createTensor(env, decodeCodesBuf, longArrayOf(1, (numCodebooks + 1).toLong(), 1))
        private val decodePosT = OnnxTensor.createTensor(env, decodePosBuf, longArrayOf(1))
        val decodeFeeds: LinkedHashMap<String, OnnxTensor> = LinkedHashMap<String, OnnxTensor>().also { feeds ->
            feeds["codes"] = decodeCodesT
            feeds["input_pos"] = decodePosT
            for (i in 0 until layers) {
                feeds["cache_key_$i"] = cacheTensors[2 * i]
                feeds["cache_value_$i"] = cacheTensors[2 * i + 1]
            }
        }
        val logits = FloatArray(codebookSize + 1)

        fun cacheTensor(index: Int): OnnxTensor = cacheTensors[index]

        fun zeroCaches() {
            for (c in caches) c.zero()
        }

        fun setColumn(column: IntArray, position: Int) {
            for (i in column.indices) decodeCodesBuf.put(i, column[i].toLong())
            decodePosBuf.put(0, position.toLong())
        }

        /** Deep copy of all layer caches for prefix snapshots. */
        fun snapshot(): Array<RealBuf> = Array(caches.size) { caches[it].duplicate() }

        fun restore(snapshot: Array<RealBuf>) {
            for (i in caches.indices) caches[i].copyFrom(snapshot[i])
        }

        fun close() {
            runCatching { decodeCodesT.close() }
            runCatching { decodePosT.close() }
            for (t in cacheTensors) runCatching { t.close() }
        }
    }

    private fun ensureSlow06(): Slow06Ctx = slow06 ?: Slow06Ctx().also { slow06 = it }

    private fun putPrefix06Locked(key: String, snapshot: Array<RealBuf>) {
        if (prefixCache06.size >= PREFIX_CACHE_CAPACITY && !prefixCache06.containsKey(key)) {
            prefixCache06.remove(prefixCache06.keys.first())
        }
        prefixCache06[key] = snapshot
    }

    /**
     * Ensures the slow-0.6B KV caches hold the target-independent prefix (reference text + reference
     * frames + chat template tokens) and returns the absolute prompt column where the target suffix
     * starts. The prefix state is looked up in memory (LRU), then on disk, and only computed when
     * both miss; freshly computed states are snapshotted to memory and persisted asynchronously.
     */
    private fun prepare06Prefix(prompt: Array<IntArray>, voice: VoiceReference, isCancelled: () -> Boolean): Int {
        val t = prompt[0].size
        val shared = try {
            promptEncoder.sharedPrefixLength(voice.referenceText, voice.codes).coerceIn(0, t)
        } catch (_: Exception) {
            0
        }
        if (shared <= 0 || shared >= t) return 0
        val ctx = ensureSlow06()
        val key = prefixKey(prompt, shared)
        val cached = prefixLock.withLock { prefixCache06[key] }
        if (cached != null) {
            ctx.restore(cached)
            return shared
        }
        if (prefixDisk.load(key, ctx.caches.toList(), shared)) {
            val snapshot = ctx.snapshot()
            prefixLock.withLock { putPrefix06Locked(key, snapshot) }
            return shared
        }
        ctx.zeroCaches()
        prefill06Range(prompt, 0, shared, readLogits = false)
        val snapshot = ctx.snapshot()
        prefixLock.withLock { putPrefix06Locked(key, snapshot) }
        prefixDisk.saveAsync(key, snapshot, shared)
        return shared
    }

    /**
     * 0.6B slow prefill: runs prompt columns [startPos, endPos) in one session run; caches are read
     * as the KV prefix and their rows [startPos, endPos) are filled from the returned deltas.
     * With [readLogits] the last column's logits are returned and [hidden06] is refreshed.
     */
    private fun prefill06Range(prompt: Array<IntArray>, startPos: Int, endPos: Int, readLogits: Boolean): FloatArray? {
        val layers = validSlow06Layers()
        val ctx = ensureSlow06()
        val len = endPos - startPos
        if (len <= 0) throw EngineException("0.6B prefill 区间为空：[$startPos, $endPos)")
        if (startPos == 0) ctx.zeroCaches()
        val codes = LongArray((numCodebooks + 1) * len)
        for (r in 0 until numCodebooks + 1) {
            val row = prompt[r]
            for (t in 0 until len) codes[r * len + t] = row[startPos + t].toLong()
        }
        val positions = LongArray(len) { (startPos + it).toLong() }
        var codesT: OnnxTensor? = null
        var posT: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            codesT = requireCreate(tensorLongs(env, longArrayOf(1, (numCodebooks + 1).toLong(), len.toLong()), codes), "prefill codes")
            posT = requireCreate(tensorLongs(env, longArrayOf(len.toLong()), positions), "prefill input_pos")
            val feeds = LinkedHashMap<String, OnnxTensor>()
            feeds["codes"] = codesT
            feeds["input_pos"] = posT
            for (i in 0 until layers) {
                feeds["cache_key_$i"] = ctx.cacheTensor(2 * i)
                feeds["cache_value_$i"] = ctx.cacheTensor(2 * i + 1)
            }
            val r = runOrt(slow, feeds, "0.6B prefill")
            result = r
            var logits: FloatArray? = null
            if (readLogits) {
                val logitsT = r.tensor("logits", "0.6B prefill")
                logits = Orts.readRowFloats(logitsT, len, codebookSize + 1, len - 1, "0.6B prefill logits")
                readHidden06(r.tensor("slow_hidden", "0.6B prefill"), "0.6B slow_hidden")
            }
            updatePrefill06(r, ctx, startPos, len)
            return logits
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("0.6B prefill 失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
            runCatching { codesT?.close() }
            runCatching { posT?.close() }
        }
    }

    /** Reads the [1,1,dim] slow hidden state into the reusable buffer [hidden06]. */
    private fun readHidden06(hiddenT: OnnxTensor, context: String) {
        val hType = Orts.requireRealDtype(Orts.tensorType(hiddenT, context), context)
        val hDim = manifest.int("fast_dim", manifest.int("hidden_size", 896))
        val hs = Orts.tensorShape(hiddenT)
        if (hs.size != 3 || hs[0] != 1L || hs[1] != 1L || hs[2] != hDim.toLong()) {
            throw EngineException("0.6B slow_hidden 形状异常：${hs.contentToString()}，期望 [1,1,$hDim]")
        }
        val existing = hidden06
        val hBuf = if (existing != null && existing.dtype == hType && existing.size == hDim) existing
        else RealBuf.zeros(hType, hDim).also { hidden06 = it }
        // slow_hidden[:, -1:, :] for batch 1 is the entire tensor.
        hBuf.readFrom(hiddenT, "0.6B slow_hidden")
    }

    /** Writes every layer's prefill deltas at rows [basePos, basePos + seqLen) of each KV cache. */
    private fun updatePrefill06(r: OrtSession.Result, ctx: Slow06Ctx, basePos: Int, seqLen: Int) {
        val layers = validSlow06Layers()
        val cols = manifest.int("head_dim", 64)
        val heads = manifest.int("n_local_heads", 2)
        for (i in 0 until layers) {
            updateOne06(outOf(r, ctx.keyNames[i]), ctx.caches[2 * i], basePos, seqLen, heads, cols, ctx.keyNames[i], ctx.kvDst)
            updateOne06(outOf(r, ctx.valueNames[i]), ctx.caches[2 * i + 1], basePos, seqLen, heads, cols, ctx.valueNames[i], ctx.kvDst)
        }
    }

    private fun slowDecode06(column: IntArray, position: Int): FloatArray {
        val layers = validSlow06Layers()
        val ctx = ensureSlow06()
        ctx.setColumn(column, position)
        var result: OrtSession.Result? = null
        try {
            val r = runOrt(slow, ctx.decodeFeeds, "0.6B decode")
            result = r
            val logitsT = outOf(r, "logits")
            val shape = Orts.tensorShape(logitsT)
            if (Orts.product(shape).toInt() != codebookSize + 1) throw EngineException("0.6B decode logits 形状异常：${shape.contentToString()}")
            val type = Orts.tensorType(logitsT, "0.6B decode logits")
            when (type) {
                OnnxJavaType.FLOAT -> { val b = logitsT.floatBuffer; b.position(0); b.get(ctx.logits, 0, ctx.logits.size) }
                OnnxJavaType.FLOAT16 -> { val b = logitsT.shortBuffer; b.position(0); for (k in ctx.logits.indices) ctx.logits[k] = Float16.toFloat(b.get()) }
                else -> throw EngineException("0.6B decode logits 类型异常：$type")
            }
            readHidden06(outOf(r, "slow_hidden"), "0.6B slow_hidden")
            val cols = manifest.int("head_dim", 64)
            val heads = manifest.int("n_local_heads", 2)
            for (i in 0 until layers) {
                updateOne06(outOf(r, ctx.keyNames[i]), ctx.caches[2 * i], position, 1, heads, cols, ctx.keyNames[i], ctx.kvDst)
                updateOne06(outOf(r, ctx.valueNames[i]), ctx.caches[2 * i + 1], position, 1, heads, cols, ctx.valueNames[i], ctx.kvDst)
            }
            return ctx.logits
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("0.6B slow 推理失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
        }
    }

    private fun updateOne06(delta: OnnxTensor, cache: RealBuf, position: Int, rows: Int, heads: Int, cols: Int, label: String, dst: IntArray) {
        val shape = Orts.tensorShape(delta)
        val total = Orts.product(shape).toInt()
        if (total == cache.size) {
            cache.readFrom(delta, label)
            return
        }
        if (shape.size != 4 || shape[0] != 1L || shape[1] != heads.toLong() || shape[3] != cols.toLong()) {
            throw EngineException("$label 形状异常：${shape.contentToString()}")
        }
        val len = shape[2].toInt()
        if (position < 0 || position + len > maxSeqLen) throw EngineException("KV cache 写入越界：position=$position len=$len max=$maxSeqLen")
        // [1, heads, len, cols] → [1, heads, maxSeqLen, cols] directly from the tensor's native memory.
        val dtype = Orts.requireRealDtype(Orts.tensorType(delta, label), label)
        if (dtype != cache.dtype) throw EngineException("$label 数据类型 $dtype 与缓存 ${cache.dtype} 不一致")
        val cacheHeadStride = maxSeqLen * cols
        val posOffset = position * cols
        for (h in 0 until heads) dst[h] = h * cacheHeadStride + posOffset
        cache.copySegmentsFromTensor(delta, 0, dst, len * cols, label)
    }

    /** Persistent fast-model inputs (caches, hidden tensor, scalar buffers) for 0.6B. */
    private inner class Fast06Ctx(val hidden: RealBuf) {
        val layers = fast06Layers()
        val kvDst = IntArray(manifest.int("fast_n_local_heads", 2))
        val caches: Array<Array<RealBuf>> = emptyFast06()
        private val hiddenT: OnnxTensor = hidden.createTensor(env, longArrayOf(1, 1, hidden.size.toLong()))
        private val tokenBuf = directLongBuffer(1)
        private val tokenT: OnnxTensor = OnnxTensor.createTensor(env, tokenBuf, longArrayOf(1, 1))
        private val posBuf = directLongBuffer(1)
        private val posT: OnnxTensor = OnnxTensor.createTensor(env, posBuf, longArrayOf(1))
        private val useTrueT: OnnxTensor = OnnxTensor.createTensor(env, booleanArrayOf(true))
        private val useFalseT: OnnxTensor = OnnxTensor.createTensor(env, booleanArrayOf(false))
        private val cacheTensors: Array<Array<OnnxTensor>> = Array(layers) { i ->
            arrayOf(caches[i][0].createTensor(env, fastKvShape06()), caches[i][1].createTensor(env, fastKvShape06()))
        }
        val keyNames: Array<String> = Array(layers) { "key_delta_$it" }
        val valueNames: Array<String> = Array(layers) { "value_delta_$it" }
        val feedsTrue: LinkedHashMap<String, OnnxTensor> = LinkedHashMap<String, OnnxTensor>().also { f ->
            f["slow_hidden"] = hiddenT
            f["token_id"] = tokenT
            f["use_slow_hidden"] = useTrueT
            f["input_pos"] = posT
            for (i in 0 until layers) {
                f["cache_key_$i"] = cacheTensors[i][0]
                f["cache_value_$i"] = cacheTensors[i][1]
            }
        }
        val feedsFalse: LinkedHashMap<String, OnnxTensor> = LinkedHashMap<String, OnnxTensor>().also { f ->
            f["slow_hidden"] = hiddenT
            f["token_id"] = tokenT
            f["use_slow_hidden"] = useFalseT
            f["input_pos"] = posT
            for (i in 0 until layers) {
                f["cache_key_$i"] = cacheTensors[i][0]
                f["cache_value_$i"] = cacheTensors[i][1]
            }
        }
        val logits = FloatArray(codebookSize)

        /** Updates the scalar inputs; returns the feed map for the requested hidden-state flag. */
        fun feedsFor(tokenId: Int, useSlowHidden: Boolean, position: Int): LinkedHashMap<String, OnnxTensor> {
            tokenBuf.put(0, tokenId.toLong())
            posBuf.put(0, position.toLong())
            return if (useSlowHidden) feedsTrue else feedsFalse
        }

        fun close() {
            for (t in listOf(hiddenT, tokenT, posT, useTrueT, useFalseT)) runCatching { t.close() }
            for (pair in cacheTensors) for (t in pair) runCatching { t.close() }
        }
    }

    private fun ensureFast06(): Fast06Ctx {
        val h = hidden06 ?: throw EngineException("0.6B slow_hidden 尚未就绪")
        val cur = fast06Ctx
        if (cur != null && cur.hidden === h) return cur
        cur?.close()
        return Fast06Ctx(h).also { fast06Ctx = it }
    }

    private fun fastStep06(ctx: Fast06Ctx, tokenId: Int, useSlowHidden: Boolean, position: Int): FloatArray {
        val layers = ctx.layers
        val feeds = ctx.feedsFor(tokenId, useSlowHidden, position)
        var result: OrtSession.Result? = null
        try {
            val r = runOrt(fast, feeds, "0.6B fast step")
            result = r
            val logitsT = outOf(r, "logits")
            val logits = ctx.logits
            val shape = Orts.tensorShape(logitsT)
            val total = Orts.product(shape).toInt()
            if (total != codebookSize) throw EngineException("0.6B fast logits 形状异常：${shape.contentToString()}")
            val type = Orts.tensorType(logitsT, "0.6B fast logits")
            when (type) {
                OnnxJavaType.FLOAT -> { val b = logitsT.floatBuffer; b.position(0); b.get(logits, 0, codebookSize) }
                OnnxJavaType.FLOAT16 -> { val b = logitsT.shortBuffer; b.position(0); for (k in 0 until codebookSize) logits[k] = Float16.toFloat(b.get()) }
                else -> throw EngineException("0.6B fast logits 类型异常：$type")
            }
            for (i in 0 until layers) {
                val kLabel = ctx.keyNames[i]
                val vLabel = ctx.valueNames[i]
                updateFast06(outOf(r, kLabel), ctx.caches[i][0], position, kLabel, ctx.kvDst)
                updateFast06(outOf(r, vLabel), ctx.caches[i][1], position, vLabel, ctx.kvDst)
            }
            return logits
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("0.6B fast 推理失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
        }
    }

    private fun updateFast06(delta: OnnxTensor, cache: RealBuf, position: Int, label: String, dst: IntArray) {
        val shape = Orts.tensorShape(delta)
        val total = Orts.product(shape).toInt()
        if (total == cache.size) {
            cache.readFrom(delta, label)
            return
        }
        val layersDim = numCodebooks
        val cols = manifest.int("fast_head_dim", 64)
        val heads = manifest.int("fast_n_local_heads", 2)
        if (shape.size != 4 || shape[0] != 1L || shape[1] != heads.toLong() || shape[3] != cols.toLong()) {
            throw EngineException("$label 形状异常：${shape.contentToString()}")
        }
        val len = shape[2].toInt()
        if (position < 0 || position + len > layersDim) throw EngineException("fast cache 写入越界：position=$position len=$len")
        val dtype = Orts.requireRealDtype(Orts.tensorType(delta, label), label)
        if (dtype != cache.dtype) throw EngineException("$label 数据类型 $dtype 与缓存 ${cache.dtype} 不一致")
        // Fast cache delta is [1, heads, len, cols] at positions [position, position+len).
        val cacheHeadStride = layersDim * cols
        val posOffset = position * cols
        for (h in 0 until heads) dst[h] = h * cacheHeadStride + posOffset
        cache.copySegmentsFromTensor(delta, 0, dst, len * cols, label)
    }

    // ---------------------------------------------------------------------------------------------
    // 0.1B: hybrid Mamba slow graph, one column per run; packed state
    // ---------------------------------------------------------------------------------------------

    private class Slow01Result(val logits: FloatArray, val hidden: HiddenResult)

    private inner class Slow01State(
        val cacheKeys: RealBuf,
        val cacheValues: RealBuf,
        var convStates: RealBuf,
        var ssmStates: RealBuf,
    ) {
        /** Global position of the next column to feed (for a cached prefix this is the prefix length). */
        var startPosition: Int = 0

        fun copyFrom(other: Slow01State) {
            cacheKeys.copyFrom(other.cacheKeys)
            cacheValues.copyFrom(other.cacheValues)
            convStates.copyFrom(other.convStates)
            ssmStates.copyFrom(other.ssmStates)
            startPosition = other.startPosition
        }

        fun zero() {
            cacheKeys.zero()
            cacheValues.zero()
            convStates.zero()
            ssmStates.zero()
        }

        /** Fixed-order buffer view used by the memory snapshot and the disk prefix cache. */
        fun buffers(): Array<RealBuf> = arrayOf(cacheKeys, cacheValues, convStates, ssmStates)

        fun cloneIntoFresh(): Slow01State = Slow01State(
            cacheKeys.duplicate(), cacheValues.duplicate(), convStates.duplicate(), ssmStates.duplicate(),
        ).also { it.startPosition = startPosition }
    }

    /** Persistent working state + input tensors for the 0.1B slow graph (reused across runs). */
    private inner class Slow01Ctx {
        val state: Slow01State = newSlow01State()
        /** Reused logits buffer; valid until the next slow step (callers sample before stepping again). */
        val logits = FloatArray(codebookSize + 1)
        /** Reused per-layer/per-head destination offsets for KV delta copies. */
        val kvDst = IntArray(manifest.int("num_layers", 24) * manifest.int("n_local_heads", 2))
        private val codesBuf = directLongBuffer(numCodebooks + 1)
        private val posBuf = directLongBuffer(1)
        private val codesT = OnnxTensor.createTensor(env, codesBuf, longArrayOf(1, (numCodebooks + 1).toLong(), 1))
        private val posT = OnnxTensor.createTensor(env, posBuf, longArrayOf(1))
        private val cacheTensors: Array<OnnxTensor> = arrayOf(
            state.cacheKeys.createTensor(env, longShapeOf("cache_keys", state.cacheKeys.size)),
            state.cacheValues.createTensor(env, longShapeOf("cache_values", state.cacheValues.size)),
            state.convStates.createTensor(env, longShapeOf("conv_states", state.convStates.size)),
            state.ssmStates.createTensor(env, longShapeOf("ssm_states", state.ssmStates.size)),
        )
        val feeds: LinkedHashMap<String, OnnxTensor> = linkedMapOf(
            "codes" to codesT, "position" to posT,
            "cache_keys" to cacheTensors[0], "cache_values" to cacheTensors[1],
            "conv_states" to cacheTensors[2], "ssm_states" to cacheTensors[3],
        )

        fun setColumnFromPrompt(prompt: Array<IntArray>, position: Int) {
            for (r in 0..numCodebooks) codesBuf.put(r, prompt[r][position].toLong())
            posBuf.put(0, position.toLong())
        }

        fun setColumnFromInts(column: IntArray, position: Int) {
            for (i in column.indices) codesBuf.put(i, column[i].toLong())
            posBuf.put(0, position.toLong())
        }

        fun close() {
            runCatching { codesT.close() }
            runCatching { posT.close() }
            for (t in cacheTensors) runCatching { t.close() }
        }
    }

    private fun ensureSlow01(): Slow01Ctx = slow01 ?: Slow01Ctx().also { slow01 = it }

    private fun newSlow01State(): Slow01State {
        val layers = manifest.int("num_layers", 24)
        val heads = manifest.int("n_local_heads", 2)
        val headDim = manifest.int("head_dim", 64)
        val convDim = manifest.int("mamba_d_ssm", manifest.int("hidden_size", 512) * 2 - manifest.int("hidden_size", 512) /* fallback below */)
        val dConv = manifest.int("mamba_d_conv", 4)
        val nHeads = manifest.int("mamba_n_heads", 24)
        val nGroups = manifest.int("mamba_n_groups", 1)
        val dHead = manifest.int("mamba_d_head", 32)
        val dState = manifest.int("mamba_d_state", 64)
        val convChannels = manifest.int("mamba_d_ssm", 0).let { if (it > 0) it + 2 * nGroups * dState else 896 }

        fun shapeOf(name: String, fallback: LongArray): Pair<LongArray, OnnxJavaType> {
            val ni = slowInputs[name] ?: throw EngineException("0.1B slow 图缺少输入 $name")
            val ti = ni.info as? ai.onnxruntime.TensorInfo ?: throw EngineException("无法读取 $name 的类型")
            val dtype = Orts.requireRealDtype(ti.type, "slow.$name")
            val raw = (ti as? ai.onnxruntime.TensorInfo)?.shape
            val shape = if (raw != null && raw.size == fallback.size && raw.all { it > 0 }) LongArray(raw.size) { raw[it] } else fallback
            return shape to dtype
        }
        val (kShape, kType) = shapeOf("cache_keys", longArrayOf(layers.toLong(), 1, heads.toLong(), maxSeqLen.toLong(), headDim.toLong()))
        val (vShape, vType) = shapeOf("cache_values", kShape)
        val (cShape, cType) = shapeOf("conv_states", longArrayOf(layers.toLong(), 1, convChannels.toLong(), dConv.toLong()))
        val (sShape, sType) = shapeOf("ssm_states", longArrayOf(layers.toLong(), 1, nHeads.toLong(), dHead.toLong(), dState.toLong()))
        return Slow01State(
            RealBuf.zeros(kType, Orts.product(kShape).toInt()),
            RealBuf.zeros(vType, Orts.product(vShape).toInt()),
            RealBuf.zeros(cType, Orts.product(cShape).toInt()),
            RealBuf.zeros(sType, Orts.product(sShape).toInt()),
        )
    }

    private fun obtainPrefixState(prompt: Array<IntArray>, voice: VoiceReference, isCancelled: () -> Boolean): Slow01State {
        val t = prompt[0].size
        val shared = try {
            promptEncoder.sharedPrefixLength(voice.referenceText, voice.codes).coerceIn(0, t)
        } catch (e: Exception) {
            0
        }
        val ctx = ensureSlow01()
        val state = ctx.state
        if (shared <= 0 || shared >= t) {
            state.zero()
            state.startPosition = 0
            return state
        }
        val key = prefixKey(prompt, shared)
        val cached = prefixLock.withLock {
            val hit = prefixCache[key]
            if (hit != null) prefixCache[key] // access order refresh
            hit
        }
        if (cached != null) {
            state.copyFrom(cached)
            state.startPosition = shared
            return state
        }
        // Disk cache: a persisted state from a previous process (or a prewarm) is copied directly into
        // the working buffers, avoiding the whole reference-prefix prefill.
        if (prefixDisk.load(key, state.buffers().toList(), shared)) {
            val snapshot = state.cloneIntoFresh()
            snapshot.startPosition = shared
            prefixLock.withLock {
                if (prefixCache.size >= PREFIX_CACHE_CAPACITY && !prefixCache.containsKey(key)) prefixCache.remove(prefixCache.keys.first())
                prefixCache[key] = snapshot
            }
            state.startPosition = shared
            return state
        }
        // Compute the prefix state fresh, then store a private snapshot (memory + disk).
        state.zero()
        state.startPosition = 0
        for (position in 0 until shared) {
            checkCancelled(isCancelled)
            slowStep01(prompt, position, state)
        }
        val snapshot = state.cloneIntoFresh()
        snapshot.startPosition = shared
        prefixLock.withLock {
            if (prefixCache.size >= PREFIX_CACHE_CAPACITY && !prefixCache.containsKey(key)) prefixCache.remove(prefixCache.keys.first())
            prefixCache[key] = snapshot
        }
        prefixDisk.saveAsync(key, snapshot.buffers(), shared)
        state.startPosition = shared
        return state
    }

    /**
     * Feeds one [1,11,1] column at [position] into the packed 0.1B state.
     * Updates the KV slices at that position and replaces conv/ssm states by the graph outputs.
     */
    private fun slowStep01(prompt: Array<IntArray>, position: Int, state: Slow01State): Slow01Result {
        if (position !in 0 until maxSeqLen) throw EngineException("0.1B slow position $position 超出最大序列长度 $maxSeqLen")
        val ctx = ensureSlow01()
        if (state !== ctx.state) throw EngineException("0.1B slow 内部状态不一致")
        ctx.setColumnFromPrompt(prompt, position)
        return slowStep01Run(ctx, position, state)
    }

    private fun slowStep01Single(columnValues: IntArray, position: Int, state: Slow01State): Slow01Result {
        if (position !in 0 until maxSeqLen) throw EngineException("0.1B slow position $position 超出最大序列长度 $maxSeqLen")
        val ctx = ensureSlow01()
        if (state !== ctx.state) throw EngineException("0.1B slow 内部状态不一致")
        ctx.setColumnFromInts(columnValues, position)
        return slowStep01Run(ctx, position, state)
    }

    private fun slowStep01Run(ctx: Slow01Ctx, position: Int, state: Slow01State): Slow01Result {
        val layers = manifest.int("num_layers", 24)
        val heads = manifest.int("n_local_heads", 2)
        val headDim = manifest.int("head_dim", 64)
        var result: OrtSession.Result? = null
        try {
            val r = runOrt(slow, ctx.feeds, "0.1B slow position=$position")
            result = r
            val logitsT = outOf(r, "logits")
            val logits = ctx.logits
            val lShape = Orts.tensorShape(logitsT)
            if (Orts.product(lShape).toInt() != codebookSize + 1) throw EngineException("0.1B slow logits 形状异常：${lShape.contentToString()}")
            val lType = Orts.tensorType(logitsT, "0.1B slow logits")
            when (lType) {
                OnnxJavaType.FLOAT -> { val b = logitsT.floatBuffer; b.position(0); b.get(logits, 0, logits.size) }
                OnnxJavaType.FLOAT16 -> { val b = logitsT.shortBuffer; b.position(0); for (k in logits.indices) logits[k] = Float16.toFloat(b.get()) }
                else -> throw EngineException("0.1B slow logits 类型异常：$lType")
            }
            val hiddenT = outOf(r, "hidden")
            val hType = Orts.requireRealDtype(Orts.tensorType(hiddenT, "0.1B slow hidden"), "0.1B hidden")
            val hShape = Orts.tensorShape(hiddenT)
            val hDim = Orts.product(hShape).toInt()
            if (hShape.size != 3 || hShape[0] != 1L || hShape[1] != 1L) throw EngineException("0.1B hidden 形状异常：${hShape.contentToString()}")
            val existing = hidden01
            val hBuf = if (existing != null && existing.dtype == hType && existing.size == hDim) existing
            else RealBuf.zeros(hType, hDim).also { hidden01 = it }
            hBuf.readFrom(hiddenT, "0.1B slow hidden")

            // Write KV deltas [layers,1,heads,headDim] at [:, :, :, position, :].
            val kd = outOf(r, "key_delta")
            val vd = outOf(r, "value_delta")
            val kvDeltaSize = layers * heads * headDim
            writeSlow01Kv(kd, state.cacheKeys, position, layers, heads, headDim, kvDeltaSize, "key_delta", ctx.kvDst)
            writeSlow01Kv(vd, state.cacheValues, position, layers, heads, headDim, kvDeltaSize, "value_delta", ctx.kvDst)
            // conv/ssm: replaced in place by the next_* outputs (converted to the cached dtype).
            val nextConv = outOf(r, "next_conv_states")
            val nextSsm = outOf(r, "next_ssm_states")
            state.convStates.readFrom(nextConv, "0.1B next_conv_states")
            state.ssmStates.readFrom(nextSsm, "0.1B next_ssm_states")
            return Slow01Result(logits, HiddenResult(hBuf, hType))
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("0.1B slow 推理失败（position=$position）：${e.message}", e)
        } finally {
            runCatching { result?.close() }
        }
    }

    private fun longShapeOf(name: String, expectedSize: Int): LongArray {
        val ni = slowInputs[name] ?: throw EngineException("0.1B slow 图缺少输入 $name")
        val ti = ni.info as? ai.onnxruntime.TensorInfo ?: throw EngineException("无法读取 $name 的形状")
        val raw = ti.shape
        if (raw != null && raw.size == 5 && raw.all { it > 0 }) return LongArray(raw.size) { raw[it] }
        if (raw != null && raw.size == 4 && raw.all { it > 0 }) return LongArray(raw.size) { raw[it] }
        throw EngineException("0.1B slow 输入 $name 的静态形状不可用：${raw?.contentToString()}")
    }

    private fun writeSlow01Kv(delta: OnnxTensor, cache: RealBuf, position: Int, layers: Int, heads: Int, headDim: Int, expected: Int, label: String, dst: IntArray) {
        val shape = Orts.tensorShape(delta)
        val total = Orts.product(shape).toInt()
        if (total != expected) throw EngineException("$label 元素数 $total 与期望 $expected 不符（形状 ${shape.contentToString()}）")
        val dtype = Orts.requireRealDtype(Orts.tensorType(delta, label), label)
        if (dtype != cache.dtype) throw EngineException("$label 数据类型 $dtype 与缓存 ${cache.dtype} 不一致")
        // cache layout: [layers, 1, heads, maxSeqLen, headDim]
        val cacheHeadStride = maxSeqLen * headDim
        val cacheLayerStride = heads * cacheHeadStride
        val posOffset = position * headDim
        for (idx in 0 until layers * heads) {
            val l = idx / heads
            val h = idx % heads
            dst[idx] = l * cacheLayerStride + h * cacheHeadStride + posOffset
        }
        cache.copySegmentsFromTensor(delta, 0, dst, headDim, label)
    }

    private fun emptyFast01(): Array<Array<RealBuf>> {
        val layers = manifest.int("num_fast_layers", 4)
        val dtype = dtypeOf("cache_key_0", "fast")
        val shape = longArrayOf(1, manifest.int("fast_n_local_heads", 2).toLong(), numCodebooks.toLong(), manifest.int("fast_head_dim", 64).toLong())
        val size = Orts.product(shape).toInt()
        return Array(layers) { arrayOf(RealBuf.zeros(dtype, size), RealBuf.zeros(dtype, size)) }
    }

    /** Persistent fast-model inputs (caches, hidden tensor, scalar buffers) for 0.1B. */
    private inner class Fast01Ctx(val hidden: RealBuf) {
        val layers = manifest.int("num_fast_layers", 4)
        val kvDst = IntArray(manifest.int("fast_n_local_heads", 2))
        val caches: Array<Array<RealBuf>> = emptyFast01()
        private val hiddenT: OnnxTensor = hidden.createTensor(env, longArrayOf(1, 1, hidden.size.toLong()))
        private val tokenBuf = directLongBuffer(1)
        private val tokenT: OnnxTensor = OnnxTensor.createTensor(env, tokenBuf, longArrayOf(1, 1))
        private val posBuf = directLongBuffer(1)
        private val posT: OnnxTensor = OnnxTensor.createTensor(env, posBuf, longArrayOf(1))
        private val useTrueT: OnnxTensor = OnnxTensor.createTensor(env, booleanArrayOf(true))
        private val useFalseT: OnnxTensor = OnnxTensor.createTensor(env, booleanArrayOf(false))
        private val cacheTensors: Array<Array<OnnxTensor>> = Array(layers) { i ->
            val shape = fastCacheShape01()
            arrayOf(caches[i][0].createTensor(env, shape), caches[i][1].createTensor(env, shape))
        }
        val keyNames: Array<String> = Array(layers) { "key_delta_$it" }
        val valueNames: Array<String> = Array(layers) { "value_delta_$it" }
        val feedsTrue: LinkedHashMap<String, OnnxTensor> = linkedMapOf(
            "slow_hidden" to hiddenT, "token_id" to tokenT, "use_slow_hidden" to useTrueT, "input_pos" to posT,
        ).also { f ->
            for (i in 0 until layers) {
                f["cache_key_$i"] = cacheTensors[i][0]
                f["cache_value_$i"] = cacheTensors[i][1]
            }
        }
        val feedsFalse: LinkedHashMap<String, OnnxTensor> = linkedMapOf(
            "slow_hidden" to hiddenT, "token_id" to tokenT, "use_slow_hidden" to useFalseT, "input_pos" to posT,
        ).also { f ->
            for (i in 0 until layers) {
                f["cache_key_$i"] = cacheTensors[i][0]
                f["cache_value_$i"] = cacheTensors[i][1]
            }
        }
        val logits = FloatArray(codebookSize)

        fun feedsFor(tokenId: Int, useSlowHidden: Boolean, position: Int): LinkedHashMap<String, OnnxTensor> {
            tokenBuf.put(0, tokenId.toLong())
            posBuf.put(0, position.toLong())
            return if (useSlowHidden) feedsTrue else feedsFalse
        }

        fun close() {
            for (t in listOf(hiddenT, tokenT, posT, useTrueT, useFalseT)) runCatching { t.close() }
            for (pair in cacheTensors) for (t in pair) runCatching { t.close() }
        }
    }

    private fun fastCacheShape01(): LongArray = longArrayOf(
        1,
        manifest.int("fast_n_local_heads", 2).toLong(),
        numCodebooks.toLong(),
        manifest.int("fast_head_dim", 64).toLong(),
    )

    private fun ensureFast01(): Fast01Ctx {
        val h = hidden01 ?: throw EngineException("0.1B slow hidden 尚未就绪")
        val cur = fast01Ctx
        if (cur != null && cur.hidden === h) return cur
        cur?.close()
        return Fast01Ctx(h).also { fast01Ctx = it }
    }

    private fun fastStep01(ctx: Fast01Ctx, tokenId: Int, useSlowHidden: Boolean, position: Int): FloatArray {
        val layers = ctx.layers
        val feeds = ctx.feedsFor(tokenId, useSlowHidden, position)
        var result: OrtSession.Result? = null
        try {
            val r = runOrt(fast, feeds, "0.1B fast step position=$position")
            result = r
            val logitsT = outOf(r, "logits")
            val lShape = Orts.tensorShape(logitsT)
            if (Orts.product(lShape).toInt() != codebookSize) throw EngineException("0.1B fast logits 形状异常：${lShape.contentToString()}")
            val out = ctx.logits
            val lType = Orts.tensorType(logitsT, "0.1B fast logits")
            when (lType) {
                OnnxJavaType.FLOAT -> { val b = logitsT.floatBuffer; b.position(0); b.get(out, 0, codebookSize) }
                OnnxJavaType.FLOAT16 -> { val b = logitsT.shortBuffer; b.position(0); for (k in 0 until codebookSize) out[k] = Float16.toFloat(b.get()) }
                else -> throw EngineException("0.1B fast logits 类型异常：$lType")
            }
            for (i in 0 until layers) {
                val kLabel = ctx.keyNames[i]
                val vLabel = ctx.valueNames[i]
                updateFast01(outOf(r, kLabel), ctx.caches[i][0], position, kLabel, ctx.kvDst)
                updateFast01(outOf(r, vLabel), ctx.caches[i][1], position, vLabel, ctx.kvDst)
            }
            return out
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("0.1B fast 推理失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
        }
    }

    private fun updateFast01(delta: OnnxTensor, cache: RealBuf, position: Int, label: String, dst: IntArray) {
        val shape = Orts.tensorShape(delta)
        val total = Orts.product(shape).toInt()
        if (total == cache.size) {
            cache.readFrom(delta, label)
            return
        }
        val heads = manifest.int("fast_n_local_heads", 2)
        val cols = manifest.int("fast_head_dim", 64)
        if (shape.size != 4 || shape[0] != 1L || shape[1] != heads.toLong() || shape[3] != cols.toLong()) {
            throw EngineException("$label 形状异常：${shape.contentToString()}")
        }
        val len = shape[2].toInt()
        if (position < 0 || position + len > numCodebooks) throw EngineException("fast cache 写入越界：position=$position len=$len")
        val dtype = Orts.requireRealDtype(Orts.tensorType(delta, label), label)
        if (dtype != cache.dtype) throw EngineException("$label 数据类型 $dtype 与缓存 ${cache.dtype} 不一致")
        val headStride = numCodebooks * cols
        val posOffset = position * cols
        for (h in 0 until heads) dst[h] = h * headStride + posOffset
        cache.copySegmentsFromTensor(delta, 0, dst, len * cols, label)
    }

    // ---------------------------------------------------------------------------------------------
    // Decoder
    // ---------------------------------------------------------------------------------------------

    /** Reusable decoder input (direct int64 buffer) and streaming output scratch — avoids per-window churn. */
    private var decodeCodesScratch: LongBuffer? = null
    private var decodeScratch: FloatArray? = null

    /** frames: list of IntArray(10) in codebook-major layout. Returns mono float32 PCM. */
    private fun decodeFrames(frames: List<IntArray>, reusableOutput: Boolean = false): FloatArray {
        val f = frames.size
        if (f == 0) throw EngineException("没有任何 codec 帧可解码")
        val needed = numCodebooks * f
        var codesBuf = decodeCodesScratch
        if (codesBuf == null || codesBuf.capacity() < needed) {
            codesBuf = directLongBuffer(needed)
            decodeCodesScratch = codesBuf
        }
        codesBuf.clear()
        codesBuf.limit(needed)
        for (i in 0 until f) {
            val fr = frames[i]
            if (fr.size != numCodebooks) throw EngineException("codec 帧维度异常")
            for (cb in 0 until numCodebooks) {
                val v = fr[cb]
                if (v !in 0 until codebookSize) throw EngineException("codec 值越界：$v")
                codesBuf.put(cb * f + i, v.toLong())
            }
        }
        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            val dec = awaitDecoder()
            tensor = requireCreate(OnnxTensor.createTensor(env, codesBuf, longArrayOf(1, numCodebooks.toLong(), f.toLong())), "decoder codes")
            result = runOrt(dec, mapOf(decoderInput to tensor), "codec decoder frames=$f")
            val audioT = outOf(result, "audio")
            val shape = Orts.tensorShape(audioT)
            val type = Orts.tensorType(audioT, "codec decoder audio")
            val expected = f * hop
            val total = Orts.product(shape).toInt()
            if (total != expected) throw EngineException("decoder 输出长度 $total 与期望 $expected 不符（${shape.contentToString()}）")
            val out = if (reusableOutput) {
                val cached = decodeScratch
                if (cached != null && cached.size == total) cached else FloatArray(total).also { decodeScratch = it }
            } else {
                FloatArray(total)
            }
            when (type) {
                OnnxJavaType.FLOAT -> { val b = audioT.floatBuffer; b.position(0); b.get(out, 0, total) }
                OnnxJavaType.FLOAT16 -> { val b = audioT.shortBuffer; b.position(0); for (k in 0 until total) out[k] = Float16.toFloat(b.get()) }
                else -> throw EngineException("decoder 输出类型异常：$type")
            }
            return out
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("codec decoder 推理失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
            runCatching { tensor?.close() }
        }
    }

    private fun requireCreate(t: OnnxTensor, context: String): OnnxTensor = t

    /** Result lookup without per-call lambda allocation (hot paths call this dozens of times per frame). */
    private fun outOf(r: OrtSession.Result, name: String): OnnxTensor {
        val v = r.get(name)
        if (v.isEmpty) throw EngineException("ONNX 图没有返回期望的输出 \"$name\"")
        return v.get() as? OnnxTensor ?: throw EngineException("输出 \"$name\" 不是稠密张量")
    }

    companion object {
        const val SAMPLE_RATE = 44100
        private const val PREFIX_CACHE_CAPACITY = 2
    }
}

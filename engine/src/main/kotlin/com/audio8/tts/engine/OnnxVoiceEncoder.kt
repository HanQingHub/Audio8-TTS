package com.audio8.tts.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reference-voice encoder (official `registration.py` flow): mono PCM at any sample rate →
 * 44.1 kHz → zero padding to a multiple of 2048 samples → `codec_encoder_fp16.onnx` → codes
 * `[10][F]` in `[0, 4096)`.
 *
 * `encode()` is synchronous/blocking (it runs one real ONNX session on the calling thread) and is
 * not interruptible mid-run; cancellation is the caller's responsibility before/after the call.
 * The encoder is stateless across calls and safe to reuse sequentially; concurrent calls on the
 * same instance are not supported.
 *
 * Opened from `config.modelDir/registration/`; a missing directory, manifest or encoder model is
 * reported as [EngineException] with the concrete path.
 */
class OnnxVoiceEncoder(val config: RuntimeConfig) : Audio8VoiceEncoder {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val inputType: OnnxJavaType
    private val sampleRate: Int
    private val numCodebooks: Int
    private val hop: Int
    private val minSamples: Int
    private val maxSamples: Int
    /** Milliseconds spent loading the encoder session. */
    val loadMs: Long

    init {
        val t0 = System.nanoTime()
        val base = config.modelDir.toAbsolutePath().normalize()
        val regDir = base.resolve("registration")
        if (!Files.isDirectory(regDir)) {
            throw EngineException("模型包缺少音色编码器目录：$regDir")
        }
        try {
            val mn = regDir.resolve("registration_manifest.json")
            val m = if (Files.isRegularFile(mn)) ModelManifest.load(mn, "registration_manifest.json") else null
            sampleRate = m?.int("sample_rate", 44100) ?: 44100
            numCodebooks = m?.int("num_codebooks", 10) ?: 10
            hop = m?.int("frame_length", 2048) ?: 2048
            if (numCodebooks != 10) throw EngineException("仅支持 10 个码本，registration_manifest 给出 $numCodebooks")
            if (sampleRate != 44100) throw EngineException("仅支持 44100 Hz 编码器，registration_manifest 给出 $sampleRate")
            val candidates = listOf(m?.string("encoder", "codec_encoder_fp16.onnx") ?: "codec_encoder_fp16.onnx", "codec_encoder_fp16.onnx").distinct()
            val modelPath = candidates.map { resolveModelFile(regDir, it) }.firstOrNull { Files.isRegularFile(it) }
                ?: throw EngineException("registration 目录缺少音色编码器模型：${candidates.joinToString { regDir.resolve(it).toString() }}")
            val created = openOrtSession(env, modelPath, "音色编码器", config.threads.coerceAtLeast(1), config.backend)
            try {
                val inputs = created.inputInfo
                val named = if ("audio" in inputs) inputs["audio"]!! else inputs.values.firstOrNull()
                    ?: throw EngineException("音色编码器图没有任何输入")
                val resolvedName = inputs.entries.firstOrNull { it.value === named }?.key ?: "audio"
                inputName = resolvedName
                val info = named.info as? TensorInfo ?: throw EngineException("无法读取编码器输入类型")
                inputType = Orts.requireRealDtype(info.type, "encoder.$resolvedName")
                val outputs = created.outputInfo
                if ("codes" !in outputs) throw EngineException("音色编码器缺少 codes 输出（实际输出：${outputs.keys}）")
            } catch (e: Exception) {
                runCatching { created.close() }
                throw e
            }
            session = created
        } catch (e: Exception) {
            throw if (e is EngineException) e else EngineException("无法加载音色编码器（$regDir）：${e.message}", e)
        }
        // 0.5 s .. 30 s at the encoder's sample rate.
        minSamples = sampleRate / 2
        maxSamples = sampleRate * 30
        loadMs = (System.nanoTime() - t0) / 1_000_000L
    }

    override fun close() {
        try {
            session.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Encodes mono float32 [pcm] sampled at [sampleRate] Hz. Input outside 0.5..30 s (after
     * resampling to the encoder rate), NaN/Inf samples or all-zero (silent) input are rejected
     * with [IllegalArgumentException]. Returns rows `[10][frames]`; `frames` is the padded sample
     * count divided by 2048.
     */
    override fun encode(pcm: FloatArray, sampleRate: Int): Array<IntArray> {
        if (sampleRate <= 0) throw IllegalArgumentException("sampleRate 必须为正数：$sampleRate")
        if (pcm.isEmpty()) throw IllegalArgumentException("PCM 为空，至少需要 0.5 秒音频")
        for (v in pcm) {
            if (!v.isFinite()) throw IllegalArgumentException("PCM 含 NaN/Inf，无法编码参考音色")
        }
        if (pcm.all { it == 0f }) throw IllegalArgumentException("PCM 全零（静音），无法编码参考音色")
        val srcRate = sampleRate.toDouble()
        val durationSec = pcm.size / srcRate
        if (durationSec < 0.5 - 1e-12 || durationSec > 30.0 + 1e-9) {
            throw IllegalArgumentException("参考音频时长必须在 0.5..30 秒之间，实际 %.3f 秒".format(durationSec))
        }
        val target = if (sampleRate == this.sampleRate) pcm.copyOf() else resampleBandLimited(pcm, srcRate, this.sampleRate.toDouble())
        if (target.isEmpty()) throw IllegalArgumentException("重采样后音频为空")
        val pad = (hop - target.size % hop) % hop
        val padded = if (pad == 0) target else target.copyOf(target.size + pad)

        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            val shape = longArrayOf(1, 1, padded.size.toLong())
            tensor = try {
                // Direct buffers let ONNX Runtime wrap the input without an extra 5 MB copy.
                when (inputType) {
                    OnnxJavaType.FLOAT -> {
                        val bb = ByteBuffer.allocateDirect(padded.size * 4).order(ByteOrder.nativeOrder())
                        val view = bb.asFloatBuffer()
                        view.put(padded)
                        view.position(0)
                        OnnxTensor.createTensor(env, view, shape)
                    }
                    OnnxJavaType.FLOAT16 -> {
                        val bb = ByteBuffer.allocateDirect(padded.size * 2).order(ByteOrder.nativeOrder())
                        val view = bb.asShortBuffer()
                        for (i in padded.indices) view.put(i, Float16.fromFloat(padded[i]))
                        OnnxTensor.createTensor(env, view, shape, OnnxJavaType.FLOAT16)
                    }
                    else -> throw EngineException("音色编码器输入类型不支持：$inputType")
                }
            } catch (e: EngineException) {
                throw e
            } catch (e: Exception) {
                throw EngineException("创建编码器输入张量失败：${e.message}", e)
            }
            val r = runOrt(session, mapOf(inputName to tensor), "音色编码器")
            result = r
            val outT = r.tensor("codes", "音色编码器")
            val outShape = Orts.tensorShape(outT)
            if (outShape.size != 3 || outShape[0] != 1L || outShape[1] != numCodebooks.toLong() || outShape[2] <= 0L) {
                throw EngineException("音色编码器输出形状异常：${outShape.contentToString()}，期望 [1,$numCodebooks,F]")
            }
            val frames = outShape[2].toInt()
            val raw = Orts.readLongs(outT, numCodebooks * frames, "音色编码器 codes")
            val out = Array(numCodebooks) { cb -> IntArray(frames) { f -> raw[cb * frames + f].toInt() } }
            for (row in out) for (v in row) {
                if (v !in 0 until 4096) throw EngineException("音色编码器输出了越界的 codec 值：$v")
            }
            return out
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException("音色编码失败：${e.message}", e)
        } finally {
            runCatching { result?.close() }
            runCatching { tensor?.close() }
        }
    }

    companion object {
        private const val CUTOFF_FRACTION = 0.94
        private const val HALF_TAPS = 56.0
        private const val KAISER_BETA = 9.5
        private const val PHASES = 256

        /** Modified Bessel function of the first kind, order zero (power series). */
        private fun i0(x: Double): Double {
            val y = x * x * 0.25
            var sum = 1.0
            var term = 1.0
            var k = 1
            while (k < 80) {
                term *= y / (k.toDouble() * k.toDouble())
                sum += term
                if (term <= sum * 1e-17) break
                k++
            }
            return sum
        }

        /**
         * Band-limited sample-rate conversion (Kaiser-windowed sinc, 56 zero crossings, ~100 dB
         * stop-band attenuation, 256 interpolated phases). Output sample count is
         * round(len * to / from). The official runtime uses a polyphase FIR; this is the same
         * class of filter and avoids the aliasing/imaging of linear interpolation.
         */
        internal fun resampleBandLimited(pcm: FloatArray, from: Double, to: Double): FloatArray {
            if (from == to) return pcm.copyOf()
            if (pcm.isEmpty()) return FloatArray(0)
            val ratio = to / from
            val outLen = (pcm.size * ratio).roundToInt()
            if (outLen <= 0) return FloatArray(0)
            val cutoff = CUTOFF_FRACTION * min(1.0, ratio)
            val half = ceil(HALF_TAPS / cutoff).toInt().coerceAtLeast(1)
            val last = 2 * half * PHASES
            val table = DoubleArray(last + 1)
            val normalization = i0(KAISER_BETA)
            for (j in 0..last) {
                val distance = j.toDouble() / PHASES - half
                val u = distance / half
                val argument = cutoff * distance
                val sinc = if (abs(argument) < 1e-12) 1.0 else sin(PI * argument) / (PI * argument)
                val window = if (abs(u) >= 1.0) 0.0 else i0(KAISER_BETA * sqrt(1.0 - u * u)) / normalization
                table[j] = cutoff * sinc * window
            }
            val lastTableIndex = table.size - 1
            val out = FloatArray(outLen)
            val inverseRatio = 1.0 / ratio
            val taps = 2 * half
            for (i in 0 until outLen) {
                val t = i * inverseRatio
                val center = floor(t).toInt()
                val frac = t - center
                val firstIndex = (1.0 - frac) * PHASES
                var sum = 0.0
                var weights = 0.0
                var sourceIndex = center - half + 1
                for (tap in 0 until taps) {
                    if (sourceIndex in pcm.indices) {
                        val position = firstIndex + tap * PHASES
                        val index = position.toInt()
                        val coeff = if (index >= lastTableIndex) {
                            table[lastTableIndex]
                        } else {
                            val a = table[index]
                            a + (table[index + 1] - a) * (position - index)
                        }
                        val value = pcm[sourceIndex].toDouble()
                        if (value.isFinite()) {
                            sum += value * coeff
                            weights += coeff
                        }
                    }
                    sourceIndex++
                }
                out[i] = if (weights > 1e-12) (sum / weights).toFloat() else 0f
            }
            return out
        }
    }
}

package com.audio8.tts.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * IEEE-754 binary16 helpers. The ONNX Runtime Java API exchanges float16 tensors as raw 16-bit
 * values in a [ShortBuffer] / `short[]`; the JVM itself has no half-precision primitive.
 * Conversions use round-to-nearest-even and preserve NaN/Inf/subnormals.
 */
internal object Float16 {
    fun fromFloat(value: Float): Short {
        val bits = java.lang.Float.floatToRawIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        val exp = (bits ushr 23) and 0xFF
        val mant = bits and 0x7FFFFF
        if (exp == 0xFF) {
            // Inf or NaN (quiet NaN payload kept in the upper mantissa bits).
            return (sign or 0x7C00 or (if (mant != 0) 0x0200 or (mant ushr 13) else 0)).toShort()
        }
        val halfExp = exp - 127 + 15
        if (halfExp >= 0x1F) return (sign or 0x7C00).toShort()
        if (halfExp <= 0) {
            if (halfExp < -10) return sign.toShort()
            val m = mant or 0x800000
            val shift = 14 - halfExp
            val half = m ushr shift
            val rem = m and ((1 shl shift) - 1)
            val halfway = 1 shl (shift - 1)
            val roundUp = rem > halfway || (rem == halfway && (half and 1) != 0)
            val res = half + if (roundUp) 1 else 0
            return (sign or res).toShort()
        }
        val half = (halfExp shl 10) or (mant ushr 13)
        val rem = mant and 0x1FFF
        val roundUp = rem > 0x1000 || (rem == 0x1000 && (half and 1) != 0)
        val res = half + if (roundUp) 1 else 0
        return (sign or res).toShort()
    }

    fun toFloat(bits16: Short): Float {
        val bits = bits16.toInt() and 0xFFFF
        val sign = (bits and 0x8000) shl 16
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        val out: Int = when {
            exp == 0 -> {
                if (mant == 0) sign
                else {
                    var m = mant
                    var e = 0
                    while ((m and 0x400) == 0) {
                        m = m shl 1
                        e++
                    }
                    sign or ((113 - e) shl 23) or ((m and 0x3FF) shl 13)
                }
            }
            exp == 0x1F -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp + 112) shl 23) or (mant shl 13)
        }
        return java.lang.Float.intBitsToFloat(out)
    }
}

/**
 * Fixed-size numeric buffer used for float16 / float32 KV caches and hidden states. Values live in
 * a direct, native-order buffer. ONNX Runtime wraps direct buffers in its tensors without copying
 * (heap-backed buffers are copied twice per tensor), and tensor outputs are read straight into
 * them. This removes the large per-step copies that dominated the 0.1B slow loop (two ~25 MB cache
 * inputs per token). Memory is reclaimed by the garbage collector when the buffer is no longer
 * referenced; [close] is never required.
 */
internal sealed class RealBuf(val dtype: OnnxJavaType, val size: Int) {
    private val elementBytes: Int = when (dtype) {
        OnnxJavaType.FLOAT -> 4
        OnnxJavaType.FLOAT16 -> 2
        else -> throw EngineException("不支持的激活/缓存数据类型：$dtype（仅支持 float32/float16）")
    }
    /** Size of the backing storage in bytes. */
    val byteSize: Int = Math.multiplyExact(size, elementBytes)
    protected val storage: ByteBuffer =
        ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())

    /** Zeroes the whole buffer with a bulk native-order copy (no per-element JNI writes). */
    open fun zero() {
        val d = storage.duplicate()
        d.position(0).limit(byteSize)
        var remaining = byteSize
        while (remaining > 0) {
            val n = minOf(remaining, zeroChunk.capacity())
            val z = zeroChunk.duplicate()
            z.position(0).limit(n)
            d.put(z)
            remaining -= n
        }
    }

    /**
     * A duplicate byte view of the full buffer (position 0, limit [byteSize]) used for bulk I/O and
     * cross-buffer copies. Mutating the view's content mutates this buffer; positions/limits are
     * independent of other views.
     */
    fun rawView(): ByteBuffer {
        val d = storage.duplicate()
        d.position(0).limit(byteSize)
        return d
    }

    abstract fun copyFrom(src: RealBuf)

    /** dst[dstOffset + i] = src[srcOffset + i]; both buffers must have the same dtype. */
    abstract fun copyElements(dstOffset: Int, src: RealBuf, srcOffset: Int, len: Int)
    abstract fun toFloatArray(): FloatArray
    abstract fun get(index: Int): Float
    abstract fun set(index: Int, value: Float)
    abstract fun fillFromFloats(src: FloatArray, srcOffset: Int = 0, length: Int = src.size)
    abstract fun duplicate(): RealBuf
    abstract fun createTensor(env: OrtEnvironment, shape: LongArray): OnnxTensor
    abstract fun readFrom(tensor: OnnxTensor, context: String)

    /** Copies `len` elements of [tensor] from [srcOffset] into this buffer at [dstOffset]. */
    abstract fun copyFromTensor(tensor: OnnxTensor, dstOffset: Int, srcOffset: Int, len: Int, context: String)

    /** Copies [dstOffsets].size contiguous runs of [segmentLen] elements from tensor [srcOffset]. */
    abstract fun copySegmentsFromTensor(
        tensor: OnnxTensor,
        srcOffset: Int,
        dstOffsets: IntArray,
        segmentLen: Int,
        context: String,
    )

    companion object {
        private val zeroChunk: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024)

        fun zeros(dtype: OnnxJavaType, size: Int): RealBuf = when (dtype) {
            OnnxJavaType.FLOAT -> FloatBuf(size)
            OnnxJavaType.FLOAT16 -> HalfBuf(size)
            else -> throw EngineException("不支持的激活/缓存数据类型：$dtype（仅支持 float32/float16）")
        }

        fun of(dtype: OnnxJavaType, values: FloatArray): RealBuf {
            val buf = zeros(dtype, values.size)
            buf.fillFromFloats(values)
            return buf
        }
    }
}

internal class FloatBuf(size: Int) : RealBuf(OnnxJavaType.FLOAT, size) {
    private val view: FloatBuffer = storage.asFloatBuffer()

    private fun tensorView(tensor: OnnxTensor, context: String): FloatBuffer {
        val type = Orts.tensorType(tensor, context)
        if (type != OnnxJavaType.FLOAT) throw EngineException("$context：期望 FLOAT 张量，实际为 $type")
        return tensor.floatBuffer
    }

    override fun copyFrom(src: RealBuf) {
        if (src !is FloatBuf) throw EngineException("缓存数据类型不一致：FLOAT vs ${src.dtype}")
        val d = view.duplicate(); d.position(0).limit(size)
        val s = src.view.duplicate(); s.position(0).limit(size)
        d.put(s)
    }
    override fun copyElements(dstOffset: Int, src: RealBuf, srcOffset: Int, len: Int) {
        if (src !is FloatBuf) throw EngineException("缓存数据类型不一致：FLOAT vs ${src.dtype}")
        val d = view.duplicate(); d.position(dstOffset).limit(dstOffset + len)
        val s = src.view.duplicate(); s.position(srcOffset).limit(srcOffset + len)
        d.put(s)
    }
    override fun toFloatArray(): FloatArray {
        val out = FloatArray(size)
        val d = view.duplicate(); d.position(0)
        d.get(out, 0, size)
        return out
    }
    override fun get(index: Int): Float = view.get(index)
    override fun set(index: Int, value: Float) { view.put(index, value) }
    override fun fillFromFloats(src: FloatArray, srcOffset: Int, length: Int) {
        val d = view.duplicate(); d.position(0)
        d.put(src, srcOffset, length)
    }
    override fun duplicate(): RealBuf = FloatBuf(size).also { it.copyFrom(this) }
    override fun createTensor(env: OrtEnvironment, shape: LongArray): OnnxTensor {
        val d = view.duplicate(); d.position(0).limit(size)
        return OnnxTensor.createTensor(env, d, shape)
    }
    override fun readFrom(tensor: OnnxTensor, context: String) {
        val s = tensorView(tensor, context)
        if (s.remaining() != size) throw EngineException("$context：元素数 ${s.remaining()} 与期望 $size 不符")
        val d = view.duplicate(); d.position(0).limit(size)
        s.position(0).limit(size)
        d.put(s)
    }
    override fun copyFromTensor(tensor: OnnxTensor, dstOffset: Int, srcOffset: Int, len: Int, context: String) {
        val s = tensorView(tensor, context)
        if (len < 0 || srcOffset < 0 || dstOffset < 0 || srcOffset + len > s.remaining() || dstOffset + len > size) {
            throw EngineException("$context：拷贝越界（src=$srcOffset len=$len dst=$dstOffset 源元素=${s.remaining()} 目标=$size）")
        }
        val d = view.duplicate(); d.position(dstOffset).limit(dstOffset + len)
        s.position(srcOffset).limit(srcOffset + len)
        d.put(s)
    }
    override fun copySegmentsFromTensor(tensor: OnnxTensor, srcOffset: Int, dstOffsets: IntArray, segmentLen: Int, context: String) {
        val s = tensorView(tensor, context)
        val n = dstOffsets.size
        val total = n.toLong() * segmentLen
        if (segmentLen < 0 || srcOffset < 0 || srcOffset + total > s.remaining().toLong()) {
            throw EngineException("$context：分段拷贝越界（src=$srcOffset 段数=$n 段长=$segmentLen 源元素=${s.remaining()}）")
        }
        if (segmentLen == 0) return
        // Bulk slice copies: each contiguous run is a direct memcpy instead of per-element JNI puts/gets.
        val d = view.duplicate()
        val src = s.duplicate()
        var srcBase = srcOffset
        for (i in 0 until n) {
            val dst = dstOffsets[i]
            if (dst < 0 || dst + segmentLen > size) throw EngineException("$context：目标分段越界（dst=$dst len=$segmentLen 目标=$size）")
            d.limit(dst + segmentLen)
            d.position(dst)
            src.limit(srcBase + segmentLen)
            src.position(srcBase)
            d.put(src)
            srcBase += segmentLen
        }
    }
}

internal class HalfBuf(size: Int) : RealBuf(OnnxJavaType.FLOAT16, size) {
    private val view: ShortBuffer = storage.asShortBuffer()

    private fun tensorView(tensor: OnnxTensor, context: String): ShortBuffer {
        val type = Orts.tensorType(tensor, context)
        if (type != OnnxJavaType.FLOAT16) throw EngineException("$context：期望 FLOAT16 张量，实际为 $type")
        return tensor.shortBuffer
    }

    override fun copyFrom(src: RealBuf) {
        if (src !is HalfBuf) throw EngineException("缓存数据类型不一致：FLOAT16 vs ${src.dtype}")
        val d = view.duplicate(); d.position(0).limit(size)
        val s = src.view.duplicate(); s.position(0).limit(size)
        d.put(s)
    }
    override fun copyElements(dstOffset: Int, src: RealBuf, srcOffset: Int, len: Int) {
        if (src !is HalfBuf) throw EngineException("缓存数据类型不一致：FLOAT16 vs ${src.dtype}")
        val d = view.duplicate(); d.position(dstOffset).limit(dstOffset + len)
        val s = src.view.duplicate(); s.position(srcOffset).limit(srcOffset + len)
        d.put(s)
    }
    override fun toFloatArray(): FloatArray {
        val out = FloatArray(size)
        val d = view.duplicate(); d.position(0)
        for (i in out.indices) out[i] = Float16.toFloat(d.get())
        return out
    }
    override fun get(index: Int): Float = Float16.toFloat(view.get(index))
    override fun set(index: Int, value: Float) { view.put(index, Float16.fromFloat(value)) }
    override fun fillFromFloats(src: FloatArray, srcOffset: Int, length: Int) {
        for (i in 0 until length) view.put(i, Float16.fromFloat(src[srcOffset + i]))
    }
    override fun duplicate(): RealBuf = HalfBuf(size).also { it.copyFrom(this) }
    override fun createTensor(env: OrtEnvironment, shape: LongArray): OnnxTensor {
        val d = view.duplicate(); d.position(0).limit(size)
        return OnnxTensor.createTensor(env, d, shape, OnnxJavaType.FLOAT16)
    }
    override fun readFrom(tensor: OnnxTensor, context: String) {
        val s = tensorView(tensor, context)
        if (s.remaining() != size) throw EngineException("$context：元素数 ${s.remaining()} 与期望 $size 不符")
        val d = view.duplicate(); d.position(0).limit(size)
        s.position(0).limit(size)
        d.put(s)
    }
    override fun copyFromTensor(tensor: OnnxTensor, dstOffset: Int, srcOffset: Int, len: Int, context: String) {
        val s = tensorView(tensor, context)
        if (len < 0 || srcOffset < 0 || dstOffset < 0 || srcOffset + len > s.remaining() || dstOffset + len > size) {
            throw EngineException("$context：拷贝越界（src=$srcOffset len=$len dst=$dstOffset 源元素=${s.remaining()} 目标=$size）")
        }
        val d = view.duplicate(); d.position(dstOffset).limit(dstOffset + len)
        s.position(srcOffset).limit(srcOffset + len)
        d.put(s)
    }
    override fun copySegmentsFromTensor(tensor: OnnxTensor, srcOffset: Int, dstOffsets: IntArray, segmentLen: Int, context: String) {
        val s = tensorView(tensor, context)
        val n = dstOffsets.size
        val total = n.toLong() * segmentLen
        if (segmentLen < 0 || srcOffset < 0 || srcOffset + total > s.remaining().toLong()) {
            throw EngineException("$context：分段拷贝越界（src=$srcOffset 段数=$n 段长=$segmentLen 源元素=${s.remaining()}）")
        }
        if (segmentLen == 0) return
        // Bulk slice copies: each contiguous run is a direct memcpy instead of per-element JNI puts/gets.
        val d = view.duplicate()
        val src = s.duplicate()
        var srcBase = srcOffset
        for (i in 0 until n) {
            val dst = dstOffsets[i]
            if (dst < 0 || dst + segmentLen > size) throw EngineException("$context：目标分段越界（dst=$dst len=$segmentLen 目标=$size）")
            d.limit(dst + segmentLen)
            d.position(dst)
            src.limit(srcBase + segmentLen)
            src.position(srcBase)
            d.put(src)
            srcBase += segmentLen
        }
    }
}

/** Typed output-tensor helpers. All reads go through the native buffer views and validate dtype. */
internal object Orts {
    fun tensorType(tensor: OnnxTensor, context: String): OnnxJavaType {
        val info = tensor.info as? TensorInfo ?: throw EngineException("$context：无法读取输出张量信息")
        return info.type
    }

    fun tensorShape(tensor: OnnxTensor): LongArray = (tensor.info as TensorInfo).shape ?: LongArray(0)

    fun requireRealDtype(type: OnnxJavaType, context: String): OnnxJavaType {
        if (type != OnnxJavaType.FLOAT && type != OnnxJavaType.FLOAT16) {
            throw EngineException("$context 仅支持 float32/float16，实际为 $type")
        }
        return type
    }

    fun product(shape: LongArray): Long {
        var n = 1L
        for (d in shape) {
            if (d < 0) return -1
            n *= d
        }
        return n
    }

    fun readFloats(tensor: OnnxTensor, expected: Int, context: String): FloatArray {
        val out = FloatArray(expected)
        readFloatsInto(tensor, out, context)
        return out
    }

    fun readFloatsInto(tensor: OnnxTensor, dst: FloatArray, context: String) {
        val type = tensorType(tensor, context)
        if (type != OnnxJavaType.FLOAT) throw EngineException("$context：期望 FLOAT 张量，实际为 $type")
        val buf = tensor.floatBuffer
        buf.position(0)
        if (buf.remaining() != dst.size) throw EngineException("$context：元素数 ${buf.remaining()} 与期望 ${dst.size} 不符")
        buf.get(dst, 0, dst.size)
    }

    fun readHalvesInto(tensor: OnnxTensor, dst: ShortArray, context: String) {
        val type = tensorType(tensor, context)
        if (type != OnnxJavaType.FLOAT16) throw EngineException("$context：期望 FLOAT16 张量，实际为 $type")
        val buf = tensor.shortBuffer
        buf.position(0)
        if (buf.remaining() != dst.size) throw EngineException("$context：元素数 ${buf.remaining()} 与期望 ${dst.size} 不符")
        buf.get(dst, 0, dst.size)
    }

    fun readLongs(tensor: OnnxTensor, expected: Int, context: String): LongArray {
        val type = tensorType(tensor, context)
        if (type != OnnxJavaType.INT64 && type != OnnxJavaType.INT32) throw EngineException("$context：期望整型张量，实际为 $type")
        val out = LongArray(expected)
        if (type == OnnxJavaType.INT64) {
            val buf = tensor.longBuffer
            buf.position(0)
            if (buf.remaining() != expected) throw EngineException("$context：元素数 ${buf.remaining()} 与期望 $expected 不符")
            buf.get(out, 0, expected)
        } else {
            val ib = tensor.intBuffer
            ib.position(0)
            if (ib.remaining() != expected) throw EngineException("$context：元素数 ${ib.remaining()} 与期望 $expected 不符")
            for (i in 0 until expected) out[i] = ib.get().toLong()
        }
        return out
    }

    /**
     * Reads row [row] (0-based) of the 3-D tensor `[1, rows, cols]` as float32. The leading
     * dimension(s) other than the last two may be anything that multiplies to 1; when the graph
     * collapses a unit dimension the effective row count may be smaller than [rows] (e.g. a
     * `[1,1,T,4097]` slice flattened to `[1,T,4097]` or `[T,4097]`); the row offset is computed
     * from the tensor's real flattened length, so any layout whose last dimension is [cols] and
     * whose rows are contiguous works.
     */
    fun readRowFloats(tensor: OnnxTensor, rows: Int, cols: Int, row: Int, context: String): FloatArray {
        val type = tensorType(tensor, context)
        val shape = tensorShape(tensor)
        val total = product(shape)
        if (total <= 0) throw EngineException("$context：张量元素数未知或为空（${shape.contentToString()}）")
        val out = FloatArray(cols)
        val effectiveRows = total / cols
        if (total % cols != 0L || cols <= 0) {
            throw EngineException("$context：无法从张量 ${shape.contentToString()} 读取第 $row 行（每行 $cols）")
        }
        // The official 0.6B export returns only the last position's logits (shape [1,1,4097])
        // while key/value deltas cover the whole sequence; clamp to the last available row.
        val useRow = row.coerceIn(0, (effectiveRows - 1).toInt())
        when (type) {
            OnnxJavaType.FLOAT -> {
                val buf = tensor.floatBuffer
                buf.position(0)
                if (buf.remaining().toLong() != total) throw EngineException("$context：元素数 ${buf.remaining()} 与形状 ${shape.contentToString()} 不符")
                buf.position(useRow * cols)
                buf.get(out, 0, cols)
            }
            OnnxJavaType.FLOAT16 -> {
                val buf = tensor.shortBuffer
                buf.position(0)
                if (buf.remaining().toLong() != total) throw EngineException("$context：元素数 ${buf.remaining()} 与形状 ${shape.contentToString()} 不符")
                buf.position(useRow * cols)
                for (i in 0 until cols) out[i] = Float16.toFloat(buf.get())
            }
            else -> throw EngineException("$context：期望 float32/float16 张量，实际为 $type")
        }
        return out
    }
}

internal fun OrtSession.Result.tensor(name: String, context: String): OnnxTensor {
    val v = get(name).orElseThrow { EngineException("$context：ONNX 图没有返回期望的输出 \"$name\"") }
    return v as? OnnxTensor ?: throw EngineException("$context：输出 \"$name\" 不是稠密张量")
}

/** Thin wrapper around runtime_manifest.json with typed, error-reporting accessors. */
internal class ModelManifest(private val root: JsonObject, val label: String) {
    fun has(key: String): Boolean = root[key] != null && root[key] !is JsonNull

    fun string(key: String, default: String? = null): String {
        val e = root[key]
        if (e == null || e is JsonNull) {
            return default ?: throw EngineException("$label 缺少必需字段 \"$key\"")
        }
        val p = e as? JsonPrimitive ?: throw EngineException("$label 字段 \"$key\" 不是字符串")
        if (p is JsonNull || !p.isString) throw EngineException("$label 字段 \"$key\" 不是字符串")
        return p.content
    }

    fun int(key: String, default: Int? = null): Int {
        val e = root[key]
        if (e == null || e is JsonNull) {
            return default ?: throw EngineException("$label 缺少必需字段 \"$key\"")
        }
        val p = e as? JsonPrimitive ?: throw EngineException("$label 字段 \"$key\" 不是数字")
        return p.intOrNull ?: throw EngineException("$label 字段 \"$key\" 不是整数：${p.content}")
    }

    fun stringList(key: String): List<String> {
        val e = root[key] ?: return emptyList()
        val arr = e as? JsonArray ?: throw EngineException("$label 字段 \"$key\" 不是数组")
        return arr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw EngineException("$label 数组 \"$key\" 含非字符串元素") }
    }

    fun stringMap(key: String): Map<String, String> {
        val e = root[key] ?: return emptyMap()
        if (e is JsonNull) return emptyMap()
        val obj = e as? JsonObject ?: throw EngineException("$label 字段 \"$key\" 不是对象")
        val out = LinkedHashMap<String, String>()
        for ((k, v) in obj) {
            val p = v as? JsonPrimitive ?: throw EngineException("$label 字段 \"$key.$k\" 不是字符串")
            if (!p.isString) throw EngineException("$label 字段 \"$key.$k\" 不是字符串")
            out[k] = p.content
        }
        return out
    }

    companion object {
        fun load(path: Path, label: String): ModelManifest {
            val text = try {
                String(Files.readAllBytes(path), StandardCharsets.UTF_8)
            } catch (e: IOException) {
                throw EngineException("无法读取 $label：$path", e)
            }
            val obj = try {
                Json.parseToJsonElement(text) as? JsonObject ?: throw EngineException("$label 不是 JSON 对象：$path")
            } catch (e: SerializationException) {
                throw EngineException("$label 不是合法 JSON：$path（${e.message}）", e)
            } catch (e: IllegalArgumentException) {
                throw EngineException("$label 不是合法 JSON：$path（${e.message}）", e)
            }
            return ModelManifest(obj, label)
        }
    }
}

/**
 * Resolves a file named by a manifest inside the model package (same policy as the official
 * runtimes: no absolute paths, drives or `..` components).
 */
internal fun resolveModelFile(modelDir: Path, name: String): Path {
    val normalized = name.replace('\\', '/')
    if (normalized.isEmpty() || normalized.contains('\u0000')) throw EngineException("模型清单给出了无效文件名：\"$name\"")
    val rel: Path = try {
        // java.nio.file.Path.of is only available on Android 13+; resolve from a single Path segment instead.
        (modelDir.fileSystem.getPath("")).resolve(normalized)
    } catch (e: InvalidPathException) {
        throw EngineException("模型清单给出了无效文件名：\"$name\"", e)
    }
    if (rel.isAbsolute || rel.root != null || normalized.contains(':')) throw EngineException("模型清单文件名必须位于模型包内：\"$name\"")
    for (part in rel) if (part.toString() == "..") throw EngineException("模型清单文件名不得越出模型包：\"$name\"")
    val base = modelDir.toAbsolutePath().normalize()
    val resolved = base.resolve(rel).normalize()
    if (!resolved.startsWith(base)) throw EngineException("模型清单文件名不得越出模型包：\"$name\"")
    return resolved
}

/**
 * Creates one ORT session with the configured threading. For [InferenceBackend.NNAPI] the NNAPI
 * execution provider is requested and CPU-EP fallback is disabled
 * (`session.disable_cpu_ep_fallback=1`) so an unsupported graph fails loudly instead of silently
 * running on the CPU while reporting "nnapi". Every failure is surfaced as [EngineException].
 *
 * When [optimizedCache] is true the graph-optimized model is persisted next to the source model
 * (it stays self-contained: the optimized file references the original external `.data` file) and
 * reused on later loads, skipping the expensive graph optimization pass. The cache name embeds the
 * ORT version, backend, optimization level and the source/external-data file size+mtime, so a
 * model update or runtime upgrade simply misses the cache. A corrupt cache file is deleted and the
 * load falls back to the raw model.
 */
internal fun openOrtSession(
    env: OrtEnvironment,
    modelPath: Path,
    label: String,
    threads: Int,
    backend: InferenceBackend,
    requireOrt123: Boolean = false,
    optimizedCache: Boolean = false,
): OrtSession {
    if (!Files.isRegularFile(modelPath)) throw EngineException("找不到${label}模型文件：$modelPath")
    val cacheFile: Path? = if (optimizedCache) optimizedCachePath(env, modelPath, backend) else null
    if (cacheFile != null && Files.isRegularFile(cacheFile)) {
        try {
            return createOrtSession(env, cacheFile, label, threads, backend, requireOrt123, null)
        } catch (e: Exception) {
            // Stale or damaged cache: drop it and fall back to the source model (which rebuilds it).
            runCatching { Files.deleteIfExists(cacheFile) }
        }
    }
    val tmpCache: Path? = cacheFile?.resolveSibling(cacheFile.fileName.toString() + ".tmp")
    val session = createOrtSession(env, modelPath, label, threads, backend, requireOrt123, tmpCache)
    if (cacheFile != null && tmpCache != null && Files.isRegularFile(tmpCache)) {
        try {
            try {
                Files.move(tmpCache, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmpCache, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            cleanupStaleOptimizedCaches(modelPath, cacheFile)
        } catch (_: Exception) {
            runCatching { Files.deleteIfExists(tmpCache) }
        }
    }
    return session
}

private fun createOrtSession(
    env: OrtEnvironment,
    modelPath: Path,
    label: String,
    threads: Int,
    backend: InferenceBackend,
    requireOrt123: Boolean,
    optimizedModelDest: Path?,
): OrtSession {
    var options: OrtSession.SessionOptions? = null
    try {
        val opts = OrtSession.SessionOptions()
        options = opts
        opts.setIntraOpNumThreads(threads)
        opts.setInterOpNumThreads(maxOf(1, threads / 2))
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        if (optimizedModelDest != null) {
            opts.setOptimizedModelFilePath(optimizedModelDest.toAbsolutePath().toString())
        }
        // ORT 1.20.x .. 1.22.x miscompile the 0.6B int4 slow_ar graph: the "-inf" attention-mask
        // constants get constant-folded to NaN, so every logit/hidden comes out NaN (reproduced with
        // stock Python wheels 1.20.1, 1.21.1 and 1.22.0; fixed upstream in 1.23.0). ORT 1.23.x in
        // turn rejects the 0.1B slow_ar external-data graph during extended graph optimisation
        // ("Cannot parse data from external tensors ... /Constant_1_output_0"), so the version
        // actually shipped in build.gradle.kts is 1.27.0, verified to load and run both models.
        // The slow session refuses older runtimes with a clear error instead of emitting NaN audio.
        if (requireOrt123 && !ortVersionAtLeast(env.version, 1, 23, unknownIsOld = true)) {
            throw EngineException(
                "0.6B slow_ar 模型需要 ONNX Runtime >= 1.23.0（当前运行时报告 ${env.version}）：" +
                    "旧版 ORT 的图优化会把 attention mask 的 -inf 常量折成 NaN，导致 logits/hidden 全为 NaN。" +
                    "请将 onnxruntime / onnxruntime-android 依赖升级到 1.27.0。",
            )
        }
        if (backend == InferenceBackend.NNAPI) {
            opts.addNnapi()
            opts.addConfigEntry("session.disable_cpu_ep_fallback", "1")
        }
        return env.createSession(modelPath.toString(), opts)
    } catch (e: EngineException) {
        throw e
    } catch (e: Exception) {
        val trace = e.stackTrace.take(8).joinToString(" | ") { it.toString() }
        throw EngineException(
            "ONNX Runtime 无法初始化${label}（backend=${backend.id}, threads=$threads, 模型=$modelPath, ort=${env.version}）：${e.javaClass.name}: ${e.message} @ $trace",
            e,
        )
    } finally {
        if (options != null) {
            try {
                options.close()
            } catch (_: Exception) {
                // best-effort release of the options handle
            }
        }
    }
}

/** Path of the persisted graph-optimized model for [modelPath], or null when the folder is not writable. */
private fun optimizedCachePath(env: OrtEnvironment, modelPath: Path, backend: InferenceBackend): Path? {
    val dir = modelPath.parent ?: return null
    if (!Files.isDirectory(dir) || !Files.isWritable(dir)) return null
    val modelName = modelPath.fileName.toString()
    val dataPath = dir.resolve("$modelName.data")
    val signature = buildString {
        append(env.version).append('|').append(backend.id).append('|').append("ALL_OPT")
        append('|').append(modelName).append('|').append(Files.size(modelPath)).append('|').append(Files.getLastModifiedTime(modelPath).toMillis())
        if (Files.isRegularFile(dataPath)) {
            append('|').append(Files.size(dataPath)).append('|').append(Files.getLastModifiedTime(dataPath).toMillis())
        }
    }
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray(Charsets.UTF_8))
    val tag = digest.take(6).joinToString("") { "%02x".format(it) }
    return dir.resolve("$modelName.$tag.opt.onnx")
}

/** Removes older optimized-model files for the same source model (other ORT versions / model revisions). */
private fun cleanupStaleOptimizedCaches(modelPath: Path, keep: Path) {
    val dir = modelPath.parent ?: return
    val prefix = modelPath.fileName.toString() + "."
    runCatching {
        Files.newDirectoryStream(dir).use { stream ->
            for (p in stream) {
                val name = p.fileName.toString()
                if (name.startsWith(prefix) && name.endsWith(".opt.onnx") && p != keep) {
                    runCatching { Files.deleteIfExists(p) }
                }
            }
        }
    }
}

/** Runs a session, translating any ORT failure into [EngineException] with the stage name. */
internal fun runOrt(session: OrtSession, feeds: Map<String, OnnxTensor>, stage: String): OrtSession.Result =
    try {
        session.run(feeds)
    } catch (e: OrtException) {
        throw EngineException("ONNX Runtime 推理失败（$stage）：${e.message}", e)
    } catch (e: RuntimeException) {
        throw e
    }

/**
 * Parses the ORT runtime version string (e.g. "1.23.0" or "1.23.0+git...") into (major, minor).
 * Returns null when it cannot be parsed; callers decide how to treat unknown versions.
 */
internal fun ortVersionAtLeast(version: String?, major: Int, minor: Int, unknownIsOld: Boolean): Boolean {
    val m = Regex("^(\\d+)\\.(\\d+)").find(version?.trim().orEmpty()) ?: return !unknownIsOld
    val ma = m.groupValues[1].toIntOrNull() ?: return !unknownIsOld
    val mi = m.groupValues[2].toIntOrNull() ?: return !unknownIsOld
    return ma > major || (ma == major && mi >= minor)
}

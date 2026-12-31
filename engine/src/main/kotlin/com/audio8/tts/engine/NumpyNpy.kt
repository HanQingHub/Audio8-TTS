package com.audio8.tts.engine

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

/** Unchecked failure raised by the ONNX engine (bad model package, ORT failure, malformed output, ...). */
class EngineException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Minimal NumPy `.npy` reader/writer for the small integer matrices used as voice codebooks.
 * Supports versions 1.0/2.0/3.0, C and Fortran order, integer and float dtypes; data is always
 * run through a checked Long conversion so the caller decides the final width.
 */
object Npy {
    class ArrayData(val shape: IntArray, val data: LongArray, val dtype: String) {
        fun get(indices: IntArray): Long {
            require(indices.size == shape.size) { "index rank mismatch" }
            var offset = 0
            for (i in indices.indices) {
                require(indices[i] in 0 until shape[i]) { "index ${indices[i]} out of bounds for dim ${shape[i]}" }
                offset = offset * shape[i] + indices[i]
            }
            return data[offset]
        }
    }

    fun load(path: Path): ArrayData {
        val bytes: ByteArray = try {
            // java.nio.file.Files.readAllBytes is API 26+, fine for the app's minSdk; keep it.
            Files.readAllBytes(path)
        } catch (e: IOException) {
            throw EngineException("无法读取音色编码文件：$path", e)
        }
        return parse(bytes, path.toString())
    }

    fun parse(bytes: ByteArray, label: String = "<npy>"): ArrayData {
        fun fail(msg: String): Nothing = throw EngineException("无效的 .npy 文件 $label：$msg")
        if (bytes.size < 10 || bytes[0] != 0x93.toByte() || bytes[1] != 'N'.code.toByte() ||
            bytes[2] != 'U'.code.toByte() || bytes[3] != 'M'.code.toByte() ||
            bytes[4] != 'P'.code.toByte() || bytes[5] != 'Y'.code.toByte()
        ) fail("magic 不是 \\x93NUMPY")
        val major = bytes[6].toInt() and 0xff
        val minor = bytes[7].toInt() and 0xff
        val headerStart: Int
        val headerLen: Int
        if (major == 1 && minor == 0) {
            headerStart = 10
            headerLen = (bytes[8].toInt() and 0xff) or ((bytes[9].toInt() and 0xff) shl 8)
        } else if (major == 2 && minor == 0) {
            headerStart = 12
            headerLen = ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
        } else if (major == 3 && minor == 0) {
            headerStart = 16
            headerLen = ByteBuffer.wrap(bytes, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
        } else {
            fail("不支持的 npy 版本 $major.$minor")
        }
        if (headerLen < 0 || headerStart + headerLen > bytes.size) fail("header 长度越界")
        val charset = if (major >= 3) Charsets.UTF_8 else Charsets.ISO_8859_1
        val header = String(bytes, headerStart, headerLen, charset)
        val descrMatch = Regex("'descr'\\s*:\\s*'([^']+)'").find(header) ?: fail("缺少 descr")
        val fortranMatch = Regex("'fortran_order'\\s*:\\s*(True|False)").find(header) ?: fail("缺少 fortran_order")
        val shapeMatch = Regex("'shape'\\s*:\\s*\\(([^)]*)\\)").find(header) ?: fail("缺少 shape")
        val descr = descrMatch.groupValues[1]
        val fortran = fortranMatch.groupValues[1] == "True"
        val shape = shapeMatch.groupValues[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .map { it.toIntOrNull() ?: fail("shape 无法解析：$it") }.toIntArray()
        if (shape.any { it < 0 }) fail("shape 为负")
        val dataStart = headerStart + headerLen
        val descrRegex = Regex("^([<>|=])([A-Za-z?])(\\d*)$")
        val m = descrRegex.matchEntire(descr) ?: fail("不支持的 dtype：$descr")
        val byteOrder = when (m.groupValues[1]) {
            "<", "|" -> ByteOrder.LITTLE_ENDIAN
            ">" -> ByteOrder.BIG_ENDIAN
            "=" -> ByteOrder.nativeOrder()
            else -> fail("不支持的字节序：$descr")
        }
        val kind = m.groupValues[2]
        val itemsize = when (kind) {
            "f" -> m.groupValues[3].ifEmpty { "8" }.toInt()
            "?" -> 1
            else -> m.groupValues[3].toIntOrNull() ?: fail("不支持的 dtype：$descr")
        }
        val total = shape.fold(1L) { acc, d -> acc * d }
        if (total > Int.MAX_VALUE) fail("数据过大")
        if (total * itemsize > (bytes.size - dataStart).toLong()) fail("数据区不足（期望 ${total * itemsize} 字节）")
        val buf = ByteBuffer.wrap(bytes, dataStart, total.toInt() * itemsize).order(byteOrder)
        val out = LongArray(total.toInt())
        var offset = 0
        if (fortran) {
            val strides = IntArray(shape.size)
            var stride = 1
            for (d in shape.indices) {
                strides[d] = stride
                stride *= shape[d]
            }
            for (flat in out.indices) {
                // Decode the C-order coordinates from the last dimension, then map them
                // to the file's Fortran (column-major) strides.
                var rem = flat
                var src = 0
                for (d in shape.indices.reversed()) {
                    val coord = rem % shape[d]
                    rem /= shape[d]
                    src += coord * strides[d]
                }
                // duplicate() resets byte order to BIG_ENDIAN; keep the header's byte order.
                val b = buf.duplicate().order(byteOrder)
                // buf's position is the start of the payload, not 0.
                b.position(b.position() + src * itemsize)
                out[flat] = readValue(kind, itemsize, b, label) { fail(it) }
            }
        } else {
            for (i in out.indices) out[i] = readValue(kind, itemsize, buf, label) { fail(it) }
        }
        return ArrayData(shape, out, descr)
    }

    private fun readValue(kind: String, size: Int, buf: ByteBuffer, label: String, fail: (String) -> Nothing): Long {
        return when (kind) {
            "i", "u" -> {
                // Read in the byte order declared by the npy header (e.g. '<i8' is little-endian).
                val start = buf.position()
                var v = 0L
                if (buf.order() == ByteOrder.LITTLE_ENDIAN) {
                    for (i in size - 1 downTo 0) {
                        v = (v shl 8) or (buf.get(start + i).toLong() and 0xff)
                    }
                } else {
                    for (i in 0 until size) {
                        v = (v shl 8) or (buf.get(start + i).toLong() and 0xff)
                    }
                }
                buf.position(start + size)
                if (kind == "u" && size == 8 && v < 0) fail("uint64 超出 Long 范围")
                if (kind == "i" && size < 8) {
                    val shift = 64 - size * 8
                    v = (v shl shift) shr shift
                }
                v
            }
            "b" -> buf.get().toLong()
            "?" -> if (buf.get().toInt() != 0) 1L else 0L
            "f" -> {
                val d = when (size) {
                    4 -> buf.float.toDouble()
                    8 -> buf.double
                    else -> fail("不支持的浮点宽度 $size")
                }
                if (!d.isFinite() || d != Math.rint(d)) fail("浮点数据不是有限整数")
                d.toLong()
            }
            else -> fail("不支持的 dtype 类型 $kind")
        }
    }

    /** Encodes a 2-D little-endian signed int64 array as a v1.0 `.npy` file (compatible with numpy.load). */
    fun encodeInt64Matrix(rows: Int, cols: Int, values: LongArray): ByteArray {
        require(values.size == rows * cols) { "values size mismatch" }
        val headerBase = "{'descr': '<i8', 'fortran_order': False, 'shape': ($rows, $cols), }"
        val prefix = 10
        var pad = 16 - ((prefix + headerBase.length + 1) % 16)
        if (pad == 16) pad = 0
        val header = headerBase + " ".repeat(pad) + "\n"
        require(header.length <= 65535) { "header too long" }
        val out = ByteBuffer.allocate(prefix + header.length + values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        out.put(byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte(), 1, 0))
        out.putShort(header.length.toShort())
        out.put(header.toByteArray(Charsets.ISO_8859_1))
        for (v in values) out.putLong(v)
        return out.array()
    }
}

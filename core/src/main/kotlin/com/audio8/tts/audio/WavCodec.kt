package com.audio8.tts.audio

import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** Raised when bytes are not a supported, structurally valid RIFF/WAVE file. */
class WavFormatException(message: String) : IllegalArgumentException(message)

/**
 * Decoded audio is always mono. [channels] records the channel count of the
 * source file; multichannel PCM/float sources are averaged down to mono.
 * Samples are normalized to [-1, 1].
 */
data class DecodedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
    val channels: Int,
) {
    override fun equals(other: Any?): Boolean =
        other is DecodedAudio && sampleRate == other.sampleRate && channels == other.channels &&
            samples.contentEquals(other.samples)

    override fun hashCode(): Int =
        31 * (31 * samples.contentHashCode() + sampleRate) + channels

    val frameCount: Int get() = samples.size
    val durationSeconds: Double get() = samples.size.toDouble() / sampleRate
}

/**
 * Dependency-free RIFF/WAVE codec for normalized mono float samples.
 *
 * Writer: 16-bit signed PCM or 32-bit IEEE float, little endian, one channel.
 * Reader: PCM unsigned 8-bit, signed 16/24/32-bit and IEEE float32, 1..32
 * channels. All container offsets and sizes are checked before reading data.
 * Both the encoded byte limit and the decoded duration limit are enforced.
 */
object WavCodec {
    const val MAX_FILE_BYTES: Int = 50 * 1024 * 1024
    const val MAX_DURATION_SECONDS: Double = 30.0
    const val MAX_CHANNELS: Int = 32
    const val MAX_SAMPLE_RATE: Int = 384_000

    private const val FORMAT_PCM = 1
    private const val FORMAT_IEEE_FLOAT = 3

    /** Encodes mono PCM16 WAV. Non-finite inputs become silence; others are clipped to [-1, 1]. */
    fun encodePcm16(samples: FloatArray, sampleRate: Int): ByteArray {
        validateEncoding(samples.size, sampleRate, 2)
        val dataBytes = samples.size * 2
        val out = ByteArray(44 + dataBytes)
        writeHeader(out, FORMAT_PCM, 16, 2, sampleRate, dataBytes)
        var pos = 44
        for (sample in samples) {
            val clean = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
            val value = (clean * 32767f).roundToInt().coerceIn(-32768, 32767)
            out[pos++] = value.toByte()
            out[pos++] = (value shr 8).toByte()
        }
        return out
    }

    /**
     * Encodes mono IEEE float32 WAV (format tag 3). Non-finite inputs become
     * silence; finite values are clipped to the normalized [-1, 1] range.
     */
    fun encodeFloat32(samples: FloatArray, sampleRate: Int): ByteArray {
        validateEncoding(samples.size, sampleRate, 4)
        val dataBytes = samples.size * 4
        val out = ByteArray(44 + dataBytes)
        writeHeader(out, FORMAT_IEEE_FLOAT, 32, 4, sampleRate, dataBytes)
        var pos = 44
        for (sample in samples) {
            val clean = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
            val bits = java.lang.Float.floatToRawIntBits(clean)
            out[pos++] = bits.toByte()
            out[pos++] = (bits ushr 8).toByte()
            out[pos++] = (bits ushr 16).toByte()
            out[pos++] = (bits ushr 24).toByte()
        }
        return out
    }

    /**
     * Strictly parses a complete RIFF/WAVE byte array. Unknown ancillary chunks
     * are skipped, including their RIFF word-alignment pad byte.
     *
     * @throws WavFormatException on truncated data, inconsistent sizes, missing
     * fmt/data chunks, unsupported encodings or limits exceeded.
     */
    fun decode(bytes: ByteArray): DecodedAudio {
        if (bytes.size < 12) throw WavFormatException("WAV is truncated: missing RIFF/WAVE header")
        if (bytes.size > MAX_FILE_BYTES) {
            throw WavFormatException("WAV exceeds the ${MAX_FILE_BYTES / (1024 * 1024)} MiB byte limit")
        }
        if (!tagEquals(bytes, 0, "RIFF")) throw WavFormatException("Not a RIFF file: expected 'RIFF' at byte 0")
        if (!tagEquals(bytes, 8, "WAVE")) throw WavFormatException("Not a WAVE file: expected 'WAVE' at byte 8")
        val riffSize = readUInt32(bytes, 4)
        val riffEnd = 8L + riffSize
        if (riffEnd > bytes.size) {
            throw WavFormatException("RIFF size $riffSize declares $riffEnd bytes but the file has only ${bytes.size} bytes")
        }
        if (riffEnd < bytes.size) {
            throw WavFormatException("RIFF size $riffSize does not match the file length ${bytes.size} (trailing data)")
        }
        if (riffSize < 4) throw WavFormatException("RIFF size $riffSize is too small for a WAVE file")

        var format: Format? = null
        var dataOffset = -1L
        var dataSize = -1L
        var pos = 12L
        while (pos < riffEnd) {
            if (riffEnd - pos < 8) {
                throw WavFormatException("Truncated chunk header at byte $pos")
            }
            val id = String(bytes, pos.toInt(), 4, Charsets.ISO_8859_1)
            val size = readUInt32(bytes, pos.toInt() + 4)
            val payload = pos + 8
            val payloadEnd = payload + size
            if (payloadEnd > riffEnd) {
                throw WavFormatException("Chunk '$id' at byte $pos declares $size bytes, beyond the RIFF boundary")
            }
            when (id) {
                "fmt " -> {
                    if (format != null) throw WavFormatException("Duplicate fmt chunk at byte $pos")
                    format = parseFormat(bytes, payload.toInt(), size)
                }
                "data" -> {
                    if (dataOffset >= 0) throw WavFormatException("Duplicate data chunk at byte $pos")
                    dataOffset = payload
                    dataSize = size
                }
            }
            val paddedEnd = payloadEnd + (size and 1L)
            if (paddedEnd > riffEnd) {
                throw WavFormatException("Chunk '$id' at byte $pos is missing its RIFF alignment pad byte")
            }
            pos = paddedEnd
        }
        val fmt = format ?: throw WavFormatException("Missing fmt chunk")
        if (dataOffset < 0) throw WavFormatException("Missing data chunk")
        if (dataSize % fmt.blockAlign != 0L) {
            throw WavFormatException("data size $dataSize is not a whole number of ${fmt.blockAlign}-byte frames")
        }
        val frames = dataSize / fmt.blockAlign
        val duration = frames.toDouble() / fmt.sampleRate
        if (duration > MAX_DURATION_SECONDS) {
            throw WavFormatException("WAV duration %.3f s exceeds the %.1f s limit".format(duration, MAX_DURATION_SECONDS))
        }
        if (frames > Int.MAX_VALUE) throw WavFormatException("Too many audio frames: $frames")

        val samples = FloatArray(frames.toInt())
        val start = dataOffset.toInt()
        val channels = fmt.channels
        when (fmt.formatTag) {
            FORMAT_PCM -> decodePcm(bytes, start, samples, fmt.bitsPerSample, channels)
            FORMAT_IEEE_FLOAT -> decodeFloat(bytes, start, samples, channels)
            else -> throw WavFormatException("Unsupported WAV format tag ${fmt.formatTag}")
        }
        return DecodedAudio(samples, fmt.sampleRate, channels)
    }

    /** Reads and decodes a WAV, checking its on-disk size before allocation. */
    fun read(file: File): DecodedAudio {
        val length = file.length()
        if (length > MAX_FILE_BYTES) {
            throw WavFormatException("WAV ${file.name} is $length bytes, exceeding the $MAX_FILE_BYTES byte limit")
        }
        return decode(file.readBytes())
    }

    fun writePcm16(file: File, samples: FloatArray, sampleRate: Int) {
        writeBytes(file, encodePcm16(samples, sampleRate))
    }

    fun writeFloat32(file: File, samples: FloatArray, sampleRate: Int) {
        writeBytes(file, encodeFloat32(samples, sampleRate))
    }

    private fun writeBytes(file: File, bytes: ByteArray) {
        file.absoluteFile.parentFile?.mkdirs()
        FileOutputStream(file).use { it.write(bytes) }
    }

    private data class Format(
        val formatTag: Int,
        val channels: Int,
        val sampleRate: Int,
        val blockAlign: Int,
        val bitsPerSample: Int,
    )

    private fun parseFormat(bytes: ByteArray, offset: Int, size: Long): Format {
        if (size < 16) throw WavFormatException("fmt chunk is too short: $size bytes (need at least 16)")
        val formatTag = readUInt16(bytes, offset)
        val channels = readUInt16(bytes, offset + 2)
        val sampleRate = readUInt32(bytes, offset + 4)
        val byteRate = readUInt32(bytes, offset + 8)
        val blockAlign = readUInt16(bytes, offset + 12)
        val bits = readUInt16(bytes, offset + 14)
        if (channels !in 1..MAX_CHANNELS) throw WavFormatException("Invalid WAV channel count $channels")
        if (sampleRate !in 1..MAX_SAMPLE_RATE.toLong()) throw WavFormatException("Invalid WAV sample rate $sampleRate")
        val supportedBits = when (formatTag) {
            FORMAT_PCM -> bits == 8 || bits == 16 || bits == 24 || bits == 32
            FORMAT_IEEE_FLOAT -> bits == 32
            else -> throw WavFormatException("Unsupported WAV format tag $formatTag (supported: PCM 8/16/24/32, IEEE float32)")
        }
        if (!supportedBits) throw WavFormatException("Unsupported bit depth $bits for format tag $formatTag")
        val expectedAlign = channels * (bits / 8)
        if (blockAlign != expectedAlign) {
            throw WavFormatException("Invalid blockAlign $blockAlign: expected $expectedAlign for $channels channel(s), $bits-bit")
        }
        val expectedByteRate = sampleRate * expectedAlign
        if (byteRate != expectedByteRate) {
            throw WavFormatException("Invalid byteRate $byteRate: expected $expectedByteRate")
        }
        return Format(formatTag, channels, sampleRate.toInt(), blockAlign, bits)
    }

    private fun decodePcm(bytes: ByteArray, start: Int, out: FloatArray, bits: Int, channels: Int) {
        val step = channels * (bits / 8)
        var pos = start
        for (frame in out.indices) {
            var sum = 0.0
            for (c in 0 until channels) {
                sum += when (bits) {
                    8 -> ((bytes[pos].toInt() and 0xff) - 128) / 128.0
                    16 -> readInt16(bytes, pos) / 32768.0
                    24 -> {
                        val v = (bytes[pos].toInt() and 0xff) or
                            ((bytes[pos + 1].toInt() and 0xff) shl 8) or
                            (bytes[pos + 2].toInt() shl 16)
                        v / 8388608.0
                    }
                    else -> readInt32(bytes, pos) / 2147483648.0
                }
                pos += bits / 8
            }
            out[frame] = (sum / channels).toFloat()
            pos = start + (frame + 1) * step
        }
    }

    private fun decodeFloat(bytes: ByteArray, start: Int, out: FloatArray, channels: Int) {
        var pos = start
        for (frame in out.indices) {
            var sum = 0.0
            for (c in 0 until channels) {
                val value = Float.fromBits(readInt32(bytes, pos))
                if (!value.isFinite()) throw WavFormatException("Non-finite IEEE float sample at byte $pos")
                sum += value.coerceIn(-1f, 1f)
                pos += 4
            }
            out[frame] = (sum / channels).toFloat()
        }
    }

    private fun validateEncoding(frames: Int, sampleRate: Int, bytesPerSample: Int) {
        require(sampleRate in 1..MAX_SAMPLE_RATE) { "sampleRate must be in 1..$MAX_SAMPLE_RATE, got $sampleRate" }
        require(frames.toDouble() / sampleRate <= MAX_DURATION_SECONDS) {
            "Audio duration exceeds the $MAX_DURATION_SECONDS s WAV limit"
        }
        val total = 44L + frames.toLong() * bytesPerSample
        require(total <= MAX_FILE_BYTES) { "Encoded WAV ($total bytes) exceeds the $MAX_FILE_BYTES byte limit" }
    }

    private fun writeHeader(out: ByteArray, formatTag: Int, bits: Int, align: Int, sampleRate: Int, dataBytes: Int) {
        putTag(out, 0, "RIFF")
        putUInt32(out, 4, (36 + dataBytes).toLong())
        putTag(out, 8, "WAVE")
        putTag(out, 12, "fmt ")
        putUInt32(out, 16, 16)
        putUInt16(out, 20, formatTag)
        putUInt16(out, 22, 1)
        putUInt32(out, 24, sampleRate.toLong())
        putUInt32(out, 28, sampleRate.toLong() * align)
        putUInt16(out, 32, align)
        putUInt16(out, 34, bits)
        putTag(out, 36, "data")
        putUInt32(out, 40, dataBytes.toLong())
    }

    private fun tagEquals(bytes: ByteArray, offset: Int, tag: String): Boolean {
        if (offset + 4 > bytes.size) return false
        for (i in 0 until 4) if (bytes[offset + i].toInt() and 0xff != tag[i].code) return false
        return true
    }

    private fun putTag(out: ByteArray, offset: Int, tag: String) {
        for (i in 0 until 4) out[offset + i] = tag[i].code.toByte()
    }

    private fun putUInt16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = value.toByte()
        out[offset + 1] = (value ushr 8).toByte()
    }

    private fun putUInt32(out: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 4) out[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun readUInt16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)

    private fun readInt16(bytes: ByteArray, offset: Int): Int {
        val v = readUInt16(bytes, offset)
        return if (v >= 0x8000) v - 0x10000 else v
    }

    private fun readInt32(bytes: ByteArray, offset: Int): Int {
        val v = readUInt32(bytes, offset)
        return if (v >= 0x80000000L) (v - 0x1_0000_0000L).toInt() else v.toInt()
    }
}

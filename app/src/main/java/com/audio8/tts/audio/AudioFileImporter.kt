package com.audio8.tts.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ImportedAudio(val samples: FloatArray, val sampleRate: Int, val channels: Int) {
    val durationSeconds: Double get() = if (sampleRate > 0) samples.size.toDouble() / sampleRate else 0.0
    val durationMs: Long get() = (durationSeconds * 1000.0).toLong()
}

class AudioImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Imports a user-picked audio document as mono, normalized float PCM at its native sample rate.
 *
 * RIFF/WAVE documents are parsed by [WavCodec]. Other documents are decoded with a software
 * MediaCodec decoder when the platform lists one for the track's MIME type, falling back to the
 * platform's default decoder. [ImportedAudio.channels] describes the returned PCM and is always 1.
 */
object AudioFileImporter {
    private const val MAX_DURATION_SECONDS = 30L
    private const val MAX_SAMPLE_RATE = 384_000
    private const val MAX_CHANNELS = 32
    private const val SNIFF_BYTES = 12
    private const val READ_CHUNK_BYTES = 64 * 1024

    private const val MSG_TOO_LONG = "参考音频超过 30 秒，请截取 0.5–30 秒的片段"
    private const val MSG_EMPTY = "未能从所选文件解码出音频"
    private const val MSG_TOO_LARGE = "音频文件过大或格式不受支持"
    private const val MSG_DAMAGED_OUTPUT = "解码得到的音频数据不完整，请更换文件后重试"

    // Values of AudioFormat.ENCODING_* used by MediaFormat.KEY_PCM_ENCODING on decoder output.
    private const val PCM_DEFAULT = 1
    private const val PCM_16BIT = 2
    private const val PCM_8BIT = 3
    private const val PCM_FLOAT = 4
    private const val PCM_24BIT_PACKED = 21
    private const val PCM_32BIT = 22

    private const val INPUT_TIMEOUT_US = 0L
    private const val OUTPUT_TIMEOUT_US = 10_000L
    private const val STALL_TIMEOUT_NANOS = 30_000_000_000L

    /**
     * Decodes the content behind [uri] to mono float PCM in [-1,1] at its native sample rate.
     * Blocking; call off the main thread.
     *
     * [ImportedAudio.channels] is 1 because both decoding paths mix every decoded frame to mono.
     * @throws AudioImportException if the document cannot be opened or decoded, is empty, or is too large or long.
     */
    @Throws(AudioImportException::class)
    fun decode(context: Context, uri: Uri): ImportedAudio {
        return try {
            val bytes = context.contentResolver.openInputStream(uri)
                ?: throw AudioImportException("无法打开所选音频文件，请确认文件仍然存在")
            val wavBytes: ByteArray? = bytes.use { stream ->
                val head = readHead(stream, SNIFF_BYTES)
                if (matchesTag(head, 0, "RIFF") && matchesTag(head, 8, "WAVE")) {
                    readWaveBytes(head, stream)
                } else {
                    null
                }
            }
            if (wavBytes != null) decodeWave(wavBytes) else decodeWithMediaCodec(context, uri)
        } catch (e: AudioImportException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw AudioImportException(MSG_TOO_LARGE, e)
        } catch (e: Throwable) {
            throw AudioImportException(userMessage(e), e)
        }
    }

    private fun userMessage(error: Throwable): String = when (error) {
        is SecurityException -> "无法读取所选音频文件，请重新选择文件并授予读取权限"
        is FileNotFoundException -> "找不到所选音频文件，请重新选择"
        is MediaCodec.CodecException -> "设备的音频解码器无法处理所选文件（解码错误 ${error.errorCode}）"
        is IOException -> "读取音频文件失败，请确认文件完整且可访问"
        is IllegalArgumentException, is IllegalStateException -> "音频文件格式不受支持或内容已损坏"
        else -> "无法解码所选音频文件，请确认格式受支持且文件未损坏"
    }

    private fun matchesTag(bytes: ByteArray, offset: Int, tag: String): Boolean {
        if (offset < 0 || bytes.size - offset < tag.length) return false
        for (i in tag.indices) {
            if (bytes[offset + i] != tag[i].code.toByte()) return false
        }
        return true
    }

    private fun readHead(stream: InputStream, count: Int): ByteArray {
        val head = ByteArray(count)
        var readTotal = 0
        while (readTotal < count) {
            val n = stream.read(head, readTotal, count - readTotal)
            if (n < 0) break
            if (n == 0) {
                val one = stream.read()
                if (one < 0) break
                head[readTotal++] = one.toByte()
            } else {
                readTotal += n
            }
        }
        return if (readTotal == count) head else head.copyOf(readTotal)
    }

    /** Reads at most WavCodec.MAX_FILE_BYTES + 1 bytes, including the already-consumed header. */
    private fun readWaveBytes(head: ByteArray, stream: InputStream): ByteArray {
        val maxBytes = WavCodec.MAX_FILE_BYTES + 1
        val out = ByteArrayOutputStream(minOf(maxBytes, READ_CHUNK_BYTES))
        out.write(head)
        var total = head.size
        val chunk = ByteArray(READ_CHUNK_BYTES)
        while (total < maxBytes) {
            val wanted = minOf(chunk.size, maxBytes - total)
            val n = stream.read(chunk, 0, wanted)
            if (n < 0) break
            if (n == 0) {
                val one = stream.read()
                if (one < 0) break
                out.write(one)
                total += 1
            } else {
                out.write(chunk, 0, n)
                total += n
            }
        }
        return out.toByteArray()
    }

    private fun decodeWave(bytes: ByteArray): ImportedAudio {
        return try {
            val decoded = WavCodec.decode(bytes)
            if (decoded.samples.isEmpty()) throw AudioImportException(MSG_EMPTY)
            ImportedAudio(decoded.samples, decoded.sampleRate, 1)
        } catch (e: AudioImportException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw e
        } catch (e: Throwable) {
            throw AudioImportException("无法解码 WAV 音频：${e.message ?: "文件格式无效"}", e)
        }
    }

    private fun decodeWithMediaCodec(context: Context, uri: Uri): ImportedAudio {
        val extractor = MediaExtractor()
        var descriptor: ParcelFileDescriptor? = null
        var codec: MediaCodec? = null
        try {
            // Keep the SAF descriptor open for the whole extraction; MediaExtractor only borrows it.
            try {
                descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Exception) {
                // Some providers only support the context/Uri variant; tried below.
            }
            var attached = false
            val pfd = descriptor
            if (pfd != null) {
                try {
                    extractor.setDataSource(pfd.fileDescriptor)
                    attached = true
                } catch (_: Exception) {
                    // Fall through to MediaExtractor's provider-aware Uri overload.
                }
            }
            if (!attached) {
                try {
                    extractor.setDataSource(context, uri, null)
                } catch (e: Exception) {
                    throw AudioImportException("无法读取所选音频文件，请确认文件存在并已授予访问权限", e)
                }
            }

            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            var mime: String? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                val candidateMime = optionalString(candidate, MediaFormat.KEY_MIME)
                if (candidateMime != null && candidateMime.startsWith("audio/", ignoreCase = true)) {
                    trackIndex = index
                    inputFormat = candidate
                    mime = candidateMime
                    break
                }
            }
            val format = inputFormat
            val trackMime = mime
            if (trackIndex < 0 || format == null || trackMime == null) {
                throw AudioImportException("所选文件不包含可解码的音频轨道")
            }
            extractor.selectTrack(trackIndex)

            val activeCodec = createStartedDecoder(format, trackMime)
            codec = activeCodec

            var sampleRate = optionalInt(format, MediaFormat.KEY_SAMPLE_RATE) ?: 0
            var channelCount = optionalInt(format, MediaFormat.KEY_CHANNEL_COUNT) ?: 0
            var encoding = pcmEncoding(format, PCM_16BIT)
            var pcm: PcmCollector? = null

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastProgressNanos = System.nanoTime()

            while (!outputDone) {
                var progressed = false
                if (!inputDone) {
                    val inputIndex = activeCodec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                            ?: throw AudioImportException("音频解码器未能提供输入缓冲区")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            activeCodec.queueInputBuffer(
                                inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            activeCodec.queueInputBuffer(
                                inputIndex, 0, sampleSize, extractor.sampleTime, 0,
                            )
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                val outputIndex = activeCodec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
                when {
                    outputIndex >= 0 -> {
                        progressed = true
                        try {
                            // Codec-config bytes are not PCM; an EOS marker may arrive with zero bytes.
                            if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                val outputBuffer = activeCodec.getOutputBuffer(outputIndex)
                                    ?: throw AudioImportException("音频解码器未能提供输出缓冲区")
                                val view = outputBuffer.duplicate()
                                val offset = info.offset
                                val size = info.size
                                if (offset < 0 || size < 0 || offset > view.capacity() - size) {
                                    throw AudioImportException("音频解码器返回了无效的音频数据")
                                }
                                view.clear()
                                view.position(offset)
                                view.limit(offset + size)
                                val collector = pcm ?: PcmCollector(sampleRate, channelCount, encoding)
                                pcm = collector
                                collector.append(view.slice())
                            }
                        } finally {
                            activeCodec.releaseOutputBuffer(outputIndex, false)
                        }
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val changed = activeCodec.outputFormat
                        val newRate = optionalInt(changed, MediaFormat.KEY_SAMPLE_RATE) ?: sampleRate
                        val newChannels = optionalInt(changed, MediaFormat.KEY_CHANNEL_COUNT) ?: channelCount
                        val newEncoding = pcmEncoding(changed, PCM_16BIT)
                        val existing = pcm
                        if (existing != null &&
                            (newRate != existing.sampleRate ||
                                newChannels != existing.channels ||
                                newEncoding != existing.encoding)
                        ) {
                            throw AudioImportException("音频流格式在解码过程中发生变化，暂不支持")
                        }
                        sampleRate = newRate
                        channelCount = newChannels
                        encoding = newEncoding
                    }
                    // INFO_TRY_AGAIN_LATER and the deprecated INFO_OUTPUT_BUFFERS_CHANGED just retry.
                }

                val now = System.nanoTime()
                if (progressed) {
                    lastProgressNanos = now
                } else if (now - lastProgressNanos > STALL_TIMEOUT_NANOS) {
                    throw AudioImportException("音频解码超时，请更换文件后重试")
                }
            }

            val collector = pcm ?: throw AudioImportException(MSG_EMPTY)
            return ImportedAudio(collector.finish(), collector.sampleRate, 1)
        } finally {
            val active = codec
            if (active != null) {
                try {
                    active.release()
                } catch (_: Exception) {
                }
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            val pfd = descriptor
            if (pfd != null) {
                try {
                    pfd.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun optionalInt(format: MediaFormat, key: String): Int? {
        return try {
            if (format.containsKey(key)) format.getInteger(key) else null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun optionalString(format: MediaFormat, key: String): String? {
        return try {
            if (format.containsKey(key)) format.getString(key) else null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun pcmEncoding(format: MediaFormat, fallback: Int): Int {
        val value = optionalInt(format, MediaFormat.KEY_PCM_ENCODING) ?: return fallback
        return if (value == PCM_DEFAULT) PCM_16BIT else value
    }

    /**
     * Tries each software decoder listed for [mime] before the platform default. A configured
     * candidate is returned already started so that the caller only owns stop/release cleanup.
     */
    private fun createStartedDecoder(format: MediaFormat, mime: String): MediaCodec {
        val softwareNames = LinkedHashSet<String>()
        try {
            for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (info.isEncoder || !isSoftwareCodec(info)) continue
                if (info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) {
                    softwareNames.add(info.name)
                }
            }
        } catch (_: Exception) {
            // Enumeration is a preference only; createDecoderByType below is still attempted.
        }

        var lastError: Exception? = null
        for (name in softwareNames) {
            var candidate: MediaCodec? = null
            try {
                candidate = MediaCodec.createByCodecName(name)
                candidate.configure(format, null, null, 0)
                candidate.start()
                return candidate
            } catch (e: Exception) {
                lastError = e
                if (candidate != null) {
                    try {
                        candidate.release()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        val fallback = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw AudioImportException(
                "无法找到可解码此音频格式的组件，请更换为 WAV、MP3、M4A、FLAC 或 OGG",
                lastError ?: e,
            )
        }
        try {
            fallback.configure(format, null, null, 0)
            fallback.start()
            return fallback
        } catch (e: Exception) {
            try {
                fallback.release()
            } catch (_: Exception) {
            }
            if (lastError != null) e.addSuppressed(lastError)
            throw AudioImportException("设备的音频解码器无法打开该文件，请更换音频格式后重试", e)
        }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isSoftwareOnly
        val name = info.name
        return name.startsWith("OMX.google.") || name.startsWith("OMX.android.") ||
            name.startsWith("OMX.ffmpeg.") || name.startsWith("c2.android.")
    }

    /**
     * Accumulates 16/24/32-bit integer or 32-bit float interleaved PCM as normalized mono float.
     * Output buffers are copied through a tiny carry buffer so frames split across buffers survive.
     */
    private class PcmCollector(sampleRate: Int, channels: Int, encoding: Int) {
        val sampleRate: Int
        val channels: Int
        val encoding: Int
        private val frameBytes: Int
        private val maxFrames: Long
        private val carry: ByteArray
        private var carrySize = 0
        private var data = FloatArray(0)
        private var frames = 0

        init {
            if (sampleRate !in 1..MAX_SAMPLE_RATE) {
                throw AudioImportException("音频采样率不受支持（$sampleRate Hz）")
            }
            if (channels !in 1..MAX_CHANNELS) {
                throw AudioImportException("音频声道数不受支持（$channels）")
            }
            val bytesPerSample = bytesPerSample(encoding)
            this.sampleRate = sampleRate
            this.channels = channels
            this.encoding = encoding
            this.frameBytes = channels * bytesPerSample
            this.maxFrames = sampleRate.toLong() * MAX_DURATION_SECONDS
            this.carry = ByteArray(frameBytes)
        }

        fun append(source: ByteBuffer) {
            val incoming = source.remaining()
            if (incoming == 0) return
            val totalLong = carrySize.toLong() + incoming.toLong()
            if (totalLong > Int.MAX_VALUE) throw AudioImportException(MSG_TOO_LARGE)
            val total = totalLong.toInt()
            val newFrames = total / frameBytes
            val needed = frames.toLong() + newFrames.toLong()
            // Reject before allocating or converting a frame beyond the rate * 30 limit.
            if (needed > maxFrames) throw AudioImportException(MSG_TOO_LONG)

            val merged = ByteArray(total)
            if (carrySize > 0) System.arraycopy(carry, 0, merged, 0, carrySize)
            source.get(merged, carrySize, incoming)
            val completeBytes = newFrames * frameBytes
            if (newFrames > 0) {
                ensureCapacity(needed.toInt())
                decodeFrames(merged, newFrames, data, frames)
                frames = needed.toInt()
            }
            carrySize = total - completeBytes
            if (carrySize > 0) System.arraycopy(merged, completeBytes, carry, 0, carrySize)
        }

        fun finish(): FloatArray {
            if (frames == 0) throw AudioImportException(MSG_EMPTY)
            if (carrySize != 0) throw AudioImportException(MSG_DAMAGED_OUTPUT)
            return data.copyOf(frames)
        }

        private fun ensureCapacity(needed: Int) {
            if (needed <= data.size) return
            var capacity = if (data.isEmpty()) minOf(maxFrames, 4096L).toInt() else data.size
            while (capacity < needed) {
                val doubled = capacity.toLong() * 2L
                capacity = if (doubled > maxFrames) maxFrames.toInt() else doubled.toInt()
            }
            data = data.copyOf(capacity)
        }

        /** [frameCount] complete interleaved frames at the start of [bytes], little endian. */
        private fun decodeFrames(bytes: ByteArray, frameCount: Int, out: FloatArray, outOffset: Int) {
            val source = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val channelTotal = channels.toDouble()
            when (encoding) {
                PCM_FLOAT -> {
                    val input = source.asFloatBuffer()
                    for (frame in 0 until frameCount) {
                        var sum = 0.0
                        for (channel in 0 until channels) {
                            val value = input.get()
                            if (value.isFinite()) sum += value.coerceIn(-1f, 1f)
                        }
                        out[outOffset + frame] = (sum / channelTotal).toFloat().coerceIn(-1f, 1f)
                    }
                }
                PCM_16BIT -> {
                    val input = source.asShortBuffer()
                    val scale = 32768.0 * channelTotal
                    for (frame in 0 until frameCount) {
                        var sum = 0L
                        for (channel in 0 until channels) sum += input.get().toLong()
                        out[outOffset + frame] = (sum / scale).toFloat().coerceIn(-1f, 1f)
                    }
                }
                PCM_8BIT -> {
                    val scale = 128.0 * channelTotal
                    for (frame in 0 until frameCount) {
                        var sum = 0L
                        for (channel in 0 until channels) {
                            sum += ((source.get().toInt() and 0xff) - 128).toLong()
                        }
                        out[outOffset + frame] = (sum / scale).toFloat().coerceIn(-1f, 1f)
                    }
                }
                PCM_24BIT_PACKED -> {
                    val scale = 8388608.0 * channelTotal
                    for (frame in 0 until frameCount) {
                        var sum = 0L
                        for (channel in 0 until channels) {
                            val low = source.get().toInt() and 0xff
                            val middle = (source.get().toInt() and 0xff) shl 8
                            // Shifting the signed high byte sign-extends the 24-bit two's complement.
                            val high = source.get().toInt() shl 16
                            sum += (low or middle or high).toLong()
                        }
                        out[outOffset + frame] = (sum / scale).toFloat().coerceIn(-1f, 1f)
                    }
                }
                PCM_32BIT -> {
                    val input = source.asIntBuffer()
                    val scale = 2147483648.0 * channelTotal
                    for (frame in 0 until frameCount) {
                        var sum = 0L
                        for (channel in 0 until channels) sum += input.get().toLong()
                        out[outOffset + frame] = (sum / scale).toFloat().coerceIn(-1f, 1f)
                    }
                }
                else -> throw AudioImportException("音频解码器输出了不支持的 PCM 编码（$encoding）")
            }
        }
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        PCM_8BIT -> 1
        PCM_16BIT -> 2
        PCM_24BIT_PACKED -> 3
        PCM_32BIT, PCM_FLOAT -> 4
        else -> throw AudioImportException("音频解码器输出了不支持的 PCM 编码（$encoding）")
    }
}

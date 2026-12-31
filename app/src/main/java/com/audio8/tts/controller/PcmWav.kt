package com.audio8.tts.controller

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * WAV helper for the app's own generated clips and reference drafts.
 *
 * The core [com.audio8.tts.audio.WavCodec] deliberately enforces a 30 s / 50 MiB import-safety limit.
 * Synthesised clips can legitimately be longer (up to 1024 codec frames ≈ 47.5 s, plus slow speech
 * rate or pitch processing), so generated audio is written and re-read through this small canonical
 * mono PCM16 writer/reader instead. Reference drafts stay within 30 s and use the same canonical
 * format, which VoiceStore / WavCodec can also read.
 */
internal object PcmWav {
    fun writePcm16(file: File, samples: FloatArray, sampleRate: Int) {
        require(sampleRate in 1..384_000) { "sampleRate out of range: $sampleRate" }
        val dataBytes = samples.size.toLong() * 2L
        require(dataBytes + 44L <= 0x7FF0_0000L) { "audio too long for a WAV file" }
        val parent = file.absoluteFile.parentFile ?: throw IllegalArgumentException("no parent for ${file.path}")
        if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("无法创建目录：${parent.path}")
        val tmp = File(parent, file.name + ".writing")
        BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { out ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt((36L + dataBytes).toInt())
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16)
            header.putShort(1)
            header.putShort(1)
            header.putInt(sampleRate)
            header.putInt(sampleRate * 2)
            header.putShort(2)
            header.putShort(16)
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataBytes.toInt())
            out.write(header.array())
            val buf = ByteArray(1 shl 14)
            var i = 0
            val n = samples.size
            while (i < n) {
                var j = 0
                while (j < buf.size / 2 && i < n) {
                    val s = samples[i]
                    val clean = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
                    val v = (clean * 32767f).roundToInt().coerceIn(-32768, 32767)
                    buf[j * 2] = (v and 0xFF).toByte()
                    buf[j * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                    j++
                    i++
                }
                out.write(buf, 0, j * 2)
            }
            out.flush()
        }
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    /** Reads canonical mono PCM16 (or any PCM16 mono WAV with a conventional header). */
    fun readPcm16Mono(file: File): Pair<FloatArray, Int> {
        val bytes = file.readBytes()
        require(bytes.size >= 44 && tag(bytes, 0) == "RIFF" && tag(bytes, 8) == "WAVE") { "不是有效的 WAV 文件：${file.name}" }
        var pos = 12
        var format = -1
        var channels = 0
        var rate = 0
        var bits = 0
        var dataOff = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(bytes, pos)
            val size = leInt(bytes, pos + 4)
            val body = pos + 8
            if (size < 0 || body.toLong() + size > bytes.size.toLong() + 1L) {
                // Tolerate a truncated final data chunk, reject impossible sizes for other chunks.
                if (id == "data") {
                    dataOff = body
                    dataLen = bytes.size - body
                }
                break
            }
            if (id == "fmt ") {
                format = leShort(bytes, body)
                channels = leShort(bytes, body + 2)
                rate = leInt(bytes, body + 4)
                bits = leShort(bytes, body + 14)
            } else if (id == "data") {
                dataOff = body
                dataLen = minOf(size, bytes.size - body)
                break
            }
            pos = body + size + (size and 1)
        }
        require(format == 1 && channels == 1 && bits == 16 && rate > 0 && dataOff > 0) {
            "仅支持单声道 PCM16 WAV：${file.name}"
        }
        val frames = dataLen / 2
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            out[i] = leShort(bytes, dataOff + i * 2) / 32768f
        }
        return out to rate
    }

    private fun tag(b: ByteArray, off: Int): String = String(b, off, 4, Charsets.US_ASCII)
    /**
     * Signed 16-bit little-endian read. Must sign-extend: without it every negative sample comes
     * back as 32768..65535 (≈ +1.0..+2.0), which turned half of every played clip into full-scale
     * positive spikes — heard as harsh crackle / clipping distortion on generated audio.
     */
    private fun leShort(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)).toShort().toInt()

    private fun leInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)
}

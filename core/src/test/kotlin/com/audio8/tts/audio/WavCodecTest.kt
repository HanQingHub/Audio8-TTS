package com.audio8.tts.audio

import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WavCodecTest {
    private fun sine(frames: Int, sampleRate: Int = 44100, frequency: Double = 440.0, amplitude: Double = 0.8): FloatArray =
        FloatArray(frames) { i -> (amplitude * sin(2.0 * PI * frequency * i / sampleRate)).toFloat() }

    private fun intLe(value: Int): ByteArray =
        byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())

    private fun shortLe(value: Int): ByteArray = byteArrayOf(value.toByte(), (value ushr 8).toByte())

    /** Builds a WAV with a raw data payload and a standard 16-byte fmt chunk. */
    private fun rawWav(
        formatTag: Int,
        channels: Int,
        sampleRate: Int,
        bits: Int,
        payload: ByteArray,
        extraChunks: ByteArray = ByteArray(0),
    ): ByteArray {
        val align = channels * bits / 8
        val fmt = "fmt ".toByteArray() + intLe(16) + shortLe(formatTag) + shortLe(channels) +
            intLe(sampleRate) + intLe(sampleRate * align) + shortLe(align) + shortLe(bits)
        val data = "data".toByteArray() + intLe(payload.size) + payload + if (payload.size % 2 == 1) ByteArray(1) else ByteArray(0)
        val body = "WAVE".toByteArray() + fmt + extraChunks + data
        return "RIFF".toByteArray() + intLe(body.size) + body
    }

    private fun pcm24(vararg values: Int): ByteArray {
        val out = ByteArray(values.size * 3)
        for ((i, v) in values.withIndex()) {
            out[i * 3] = v.toByte()
            out[i * 3 + 1] = (v shr 8).toByte()
            out[i * 3 + 2] = (v shr 16).toByte()
        }
        return out
    }

    @Test
    fun pcm16HeaderIsStandardRiffWave() {
        val samples = sine(4410)
        val bytes = WavCodec.encodePcm16(samples, 44100)
        assertEquals(44 + samples.size * 2, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        fun u32(offset: Int): Int = (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or ((bytes[offset + 3].toInt() and 0xff) shl 24)
        fun u16(offset: Int): Int = (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
        assertEquals(bytes.size - 8, u32(4))
        assertEquals(16, u32(16))
        assertEquals(1, u16(20))
        assertEquals(1, u16(22))
        assertEquals(44100, u32(24))
        assertEquals(88200, u32(28))
        assertEquals(2, u16(32))
        assertEquals(16, u16(34))
        assertEquals(samples.size * 2, u32(40))
        val decoded = WavCodec.decode(bytes)
        assertEquals(44100, decoded.sampleRate)
        assertEquals(1, decoded.channels)
        assertEquals(samples.size, decoded.frameCount)
        assertEquals(0.1, decoded.durationSeconds, 1e-12)
    }

    @Test
    fun pcm16RoundtripAcrossSampleRatesStaysWithinOneLsb() {
        for (rate in intArrayOf(8000, 16000, 22050, 44100, 48000, 96000)) {
            val samples = sine(rate / 4 + 17, rate, rate / 37.0)
            val decoded = WavCodec.decode(WavCodec.encodePcm16(samples, rate))
            assertEquals(rate, decoded.sampleRate)
            assertEquals(1, decoded.channels)
            assertEquals(samples.size, decoded.samples.size)
            var maxError = 0.0
            for (i in samples.indices) {
                assertTrue(decoded.samples[i].isFinite())
                assertTrue(abs(decoded.samples[i]) <= 1f)
                maxError = maxOf(maxError, abs(samples[i] - decoded.samples[i]).toDouble())
            }
            // Encoding rounds to a signed 16-bit integer and decoding scales by 1/32768:
            // worst case is half a quantization step plus the 32767/32768 gain difference.
            assertTrue("rate $rate error $maxError", maxError <= 1.6 / 32768.0)
        }
    }

    @Test
    fun pcm16ClipsAndSilencesNonFiniteSamples() {
        val input = floatArrayOf(-3f, -1f, -0.5f, 0f, 0.5f, 1f, 2.5f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        val decoded = WavCodec.decode(WavCodec.encodePcm16(input, 16000))
        assertArrayEquals(floatArrayOf(-1f, -1f, -0.5f, 0f, 0.5f, 1f, 1f, 0f, 0f, 0f), decoded.samples, 1.1e-4f)
        for (s in decoded.samples) assertTrue(s.isFinite() && abs(s) <= 1f)
        // Byte values never wrap around on overflow.
        val raw = WavCodec.encodePcm16(floatArrayOf(1f, -1f), 16000)
        val first = (raw[44].toInt() and 0xff) or (raw[45].toInt() shl 8)
        val second = (raw[46].toInt() and 0xff) or (raw[47].toInt() shl 8)
        assertEquals(32767, first)
        assertEquals(-32767, second)
    }

    @Test
    fun emptyAudioEncodesAndDecodesAsValidWav() {
        for (bytes in listOf(WavCodec.encodePcm16(FloatArray(0), 16000), WavCodec.encodeFloat32(FloatArray(0), 48000))) {
            assertEquals(44, bytes.size)
            val decoded = WavCodec.decode(bytes)
            assertEquals(0, decoded.samples.size)
            assertEquals(0.0, decoded.durationSeconds, 0.0)
        }
    }

    @Test
    fun float32HeaderAndRoundtrip() {
        val samples = FloatArray(1234) { i -> (sin(i * 0.031) * 0.9).toFloat() }
        samples[17] = 0f
        samples[18] = -1f
        samples[19] = 1f
        val bytes = WavCodec.encodeFloat32(samples, 48000)
        assertEquals(44 + samples.size * 4, bytes.size)
        assertEquals(3, (bytes[20].toInt() and 0xff) or (bytes[21].toInt() and 0xff shl 8))
        assertEquals(1, (bytes[22].toInt() and 0xff))
        assertEquals(32, bytes[34].toInt() and 0xff)
        assertEquals(4, bytes[32].toInt() and 0xff)
        assertEquals(48000 * 4, (bytes[28].toInt() and 0xff) or ((bytes[29].toInt() and 0xff) shl 8) or ((bytes[30].toInt() and 0xff) shl 16) or ((bytes[31].toInt() and 0xff) shl 24))
        val decoded = WavCodec.decode(bytes)
        assertEquals(48000, decoded.sampleRate)
        assertEquals(1, decoded.channels)
        assertArrayEquals(samples, decoded.samples, 0f)
    }

    @Test
    fun float32IsClippedAndNonFiniteEncodedAsSilence() {
        val encoded = WavCodec.encodeFloat32(floatArrayOf(-2f, 2f, Float.NaN, Float.POSITIVE_INFINITY, 0.25f), 16000)
        val decoded = WavCodec.decode(encoded)
        assertArrayEquals(floatArrayOf(-1f, 1f, 0f, 0f, 0.25f), decoded.samples, 0f)
    }

    @Test
    fun decodesPcm8Unsigned() {
        val payload = byteArrayOf(0, 128.toByte(), 255.toByte(), 64)
        val decoded = WavCodec.decode(rawWav(1, 1, 8000, 8, payload))
        assertArrayEquals(floatArrayOf(-1f, 0f, 127f / 128f, -0.5f), decoded.samples, 1e-7f)
        assertEquals(8000, decoded.sampleRate)
    }

    @Test
    fun decodesPcm24Signed() {
        val payload = pcm24(-8388608, 0, 8388607, -4194304)
        val decoded = WavCodec.decode(rawWav(1, 1, 22050, 24, payload))
        assertArrayEquals(floatArrayOf(-1f, 0f, 8388607f / 8388608f, -0.5f), decoded.samples, 1e-7f)
        assertEquals(4, decoded.frameCount)
    }

    @Test
    fun decodesPcm32Signed() {
        val payload = intLe(Int.MIN_VALUE) + intLe(0) + intLe(Int.MAX_VALUE) + intLe(Int.MIN_VALUE / 2)
        val decoded = WavCodec.decode(rawWav(1, 1, 48000, 32, payload))
        assertArrayEquals(floatArrayOf(-1f, 0f, Int.MAX_VALUE / 2147483648f, -0.5f), decoded.samples, 1e-7f)
    }

    @Test
    fun multichannelSourcesAreAveragedDownToMono() {
        // Stereo 16-bit: L = +0.5, R = -0.5 -> 0; L = 1, R = 1 -> 1; L = -1, R = 0 -> -0.5.
        val stereo = shortLe(16384) + shortLe(-16384) + shortLe(32767) + shortLe(32767) + shortLe(-32768) + shortLe(0)
        val stereoDecoded = WavCodec.decode(rawWav(1, 2, 44100, 16, stereo))
        assertEquals(2, stereoDecoded.channels)
        assertEquals(3, stereoDecoded.frameCount)
        assertArrayEquals(floatArrayOf(0f, 32767f / 32768f, -0.5f), stereoDecoded.samples, 1e-6f)

        // 3-channel float32: average (0.9, 0.3, -0.3) = 0.3.
        fun f(v: Float): ByteArray = intLe(java.lang.Float.floatToRawIntBits(v))
        val floatDecoded = WavCodec.decode(rawWav(3, 3, 48000, 32, f(0.9f) + f(0.3f) + f(-0.3f) + f(0.1f) + f(0.2f) + f(0.3f)))
        assertEquals(3, floatDecoded.channels)
        assertArrayEquals(floatArrayOf(0.3f, 0.2f), floatDecoded.samples, 1e-7f)
    }

    @Test
    fun ancillaryChunksAndOddPaddingAreSkipped() {
        val payload = shortLe(1000) + shortLe(-1000) + shortLe(2000)
        // Odd-sized JUNK chunk (3 data bytes + one RIFF pad byte) before data.
        val junk = "JUNK".toByteArray() + intLe(3) + byteArrayOf(1, 2, 3, 0)
        val decoded = WavCodec.decode(rawWav(1, 1, 16000, 16, payload, junk))
        assertEquals(3, decoded.frameCount)
        assertArrayEquals(floatArrayOf(1000 / 32768f, -1000 / 32768f, 2000 / 32768f), decoded.samples, 1e-8f)

        // Odd-sized data payload is padded in the container; the pad is not audio.
        val odd = WavCodec.decode(rawWav(1, 1, 16000, 8, byteArrayOf(128.toByte(), 0, 255.toByte())))
        assertEquals(3, odd.frameCount)
        assertArrayEquals(floatArrayOf(0f, -1f, 127f / 128f), odd.samples, 1e-7f)

        // A trailing LIST chunk after data is valid.
        val base = rawWav(1, 1, 16000, 16, payload)
        val withTrailing = base + "LIST".toByteArray() + intLe(2) + byteArrayOf(9, 0)
        val patched = withTrailing.copyOf()
        val newRiffSize = withTrailing.size - 8
        patched[4] = newRiffSize.toByte()
        patched[5] = (newRiffSize ushr 8).toByte()
        patched[6] = (newRiffSize ushr 16).toByte()
        patched[7] = (newRiffSize ushr 24).toByte()
        assertEquals(3, WavCodec.decode(patched).frameCount)
    }

    @Test
    fun everyTruncationOfAValidFileIsRejected() {
        val full = WavCodec.encodePcm16(sine(24), 16000)
        for (length in 0 until full.size) {
            val truncated = full.copyOf(length)
            val error = assertThrows(WavFormatException::class.java) { WavCodec.decode(truncated) }
            assertTrue(error.message!!.isNotBlank())
        }
    }

    @Test
    fun malformedHeadersProduceClearFormatErrors() {
        val valid = WavCodec.encodePcm16(sine(100), 16000)
        fun patched(offset: Int, bytes: ByteArray): ByteArray = valid.copyOf().also { bytes.copyInto(it, offset) }
        val cases = listOf(
            "RIFF" to patched(0, "RIFX".toByteArray()),
            "WAVE" to patched(8, "WAVX".toByteArray()),
            "RIFF size" to patched(4, intLe(valid.size - 7)),
            "does not match the file length" to patched(4, intLe(valid.size - 9)),
            "Missing fmt" to patched(12, "fxx ".toByteArray()),
            "Missing data" to patched(36, "dxxx".toByteArray()),
            "fmt chunk is too short" to patched(16, intLe(14)),
            "Unsupported WAV format tag" to patched(20, shortLe(2)),
            "Invalid WAV channel count" to patched(22, shortLe(0)),
            "Invalid WAV sample rate" to patched(24, intLe(0)),
            "Invalid byteRate" to patched(28, intLe(1)),
            "Invalid blockAlign" to patched(32, shortLe(4)),
            "Unsupported bit depth" to patched(34, shortLe(12)),
            "beyond the RIFF boundary" to patched(40, intLe(valid.size)),
        )
        for ((fragment, bytes) in cases) {
            val error = assertThrows("Expected failure for $fragment", WavFormatException::class.java) { WavCodec.decode(bytes) }
            assertTrue("Expected '$fragment' in '${error.message}'", error.message!!.contains(fragment))
        }

        // Insert a second copy of the complete fmt chunk before data and fix the outer RIFF size.
        val fmtCopy = valid.copyOfRange(12, 36)
        val duplicateFmt = valid.copyOfRange(0, 36) + fmtCopy + valid.copyOfRange(36, valid.size)
        intLe(duplicateFmt.size - 8).copyInto(duplicateFmt, 4)
        val duplicateError = assertThrows(WavFormatException::class.java) { WavCodec.decode(duplicateFmt) }
        assertTrue(duplicateError.message!!.contains("Duplicate fmt"))
    }

    @Test
    fun partialFramesAndMissingPadAreRejected() {
        val stereo = rawWav(1, 2, 16000, 16, shortLe(1) + shortLe(2) + shortLe(3) + shortLe(4))
        // Six declared data bytes are not a whole number of four-byte stereo frames.
        val oddFrame = stereo.copyOf(stereo.size - 2)
        val riffSize = oddFrame.size - 8
        intLe(riffSize).copyInto(oddFrame, 4)
        intLe(oddFrame.size - 44).copyInto(oddFrame, 40)
        val error = assertThrows(WavFormatException::class.java) { WavCodec.decode(oddFrame) }
        assertTrue(error.message!!.contains("whole number"))

        // Odd data size with no room for the alignment pad byte.
        val unpadded = rawWav(1, 1, 16000, 8, byteArrayOf(1, 2, 3))
        val missingPad = unpadded.copyOf(unpadded.size - 1)
        intLe(missingPad.size - 8).copyInto(missingPad, 4)
        val padError = assertThrows(WavFormatException::class.java) { WavCodec.decode(missingPad) }
        assertTrue(padError.message!!.contains("alignment pad"))
    }

    @Test
    fun duplicateDataAndFloatBitDepthAreRejected() {
        val valid = rawWav(3, 1, 16000, 32, intLe(0) + intLe(0))
        val float16 = valid.copyOf().also { shortLe(16).copyInto(it, 34) }
        assertThrows(WavFormatException::class.java) { WavCodec.decode(float16) }

        // Append a second data chunk and fix the outer RIFF size.
        val duplicate = valid + "data".toByteArray() + intLe(0)
        intLe(duplicate.size - 8).copyInto(duplicate, 4)
        val error = assertThrows(WavFormatException::class.java) { WavCodec.decode(duplicate) }
        assertTrue(error.message!!.contains("Duplicate data"))

        // Unknown format tag 0xFFFE (extensible) is intentionally unsupported.
        val ext = valid.copyOf().also { shortLe(0xFFFE).copyInto(it, 20) }
        assertThrows(WavFormatException::class.java) { WavCodec.decode(ext) }
    }

    @Test
    fun nonFiniteFloatPayloadIsRejected() {
        val valid = rawWav(3, 1, 16000, 32, intLe(java.lang.Float.floatToRawIntBits(Float.NaN)))
        val error = assertThrows(WavFormatException::class.java) { WavCodec.decode(valid) }
        assertTrue(error.message!!.contains("Non-finite"))
    }

    @Test
    fun limitsRejectOversizeDurationAndByteCounts() {
        // 30.0001 s at 384 kHz mono 8-bit is about 11.5 MiB of payload, under 50 MiB but over 30 s.
        val sampleRate = 384000
        val frames = (sampleRate * 30.0001).toInt()
        val tooLong = rawWav(1, 1, sampleRate, 8, ByteArray(frames) { 128.toByte() })
        assertTrue(tooLong.size < WavCodec.MAX_FILE_BYTES)
        val durationError = assertThrows(WavFormatException::class.java) { WavCodec.decode(tooLong) }
        assertTrue(durationError.message!!.contains("exceeds"))

        // Exactly 30 s is accepted.
        val exact = rawWav(1, 1, 8000, 8, ByteArray(240000) { 128.toByte() })
        assertEquals(240000, WavCodec.decode(exact).frameCount)

        // Decode rejects a byte array above 50 MiB before parsing its header.
        val oversize = ByteArray(WavCodec.MAX_FILE_BYTES + 1)
        "RIFF".toByteArray().copyInto(oversize, 0)
        val sizeError = assertThrows(WavFormatException::class.java) { WavCodec.decode(oversize) }
        assertTrue(sizeError.message!!.contains("MiB"))

        // Encode side limits.
        assertThrows(IllegalArgumentException::class.java) { WavCodec.encodePcm16(FloatArray(240001), 8000) }
        assertThrows(IllegalArgumentException::class.java) { WavCodec.encodeFloat32(FloatArray(1), 0) }
        assertThrows(IllegalArgumentException::class.java) { WavCodec.encodeFloat32(FloatArray(1), WavCodec.MAX_SAMPLE_RATE + 1) }
        assertThrows(IllegalArgumentException::class.java) { WavCodec.encodePcm16(FloatArray(384000 * 30 + 1), 384000) }
        // 16-bit mono at 384 kHz for 30 s fits the byte cap; it is bounded by duration only.
        val longest = WavCodec.encodePcm16(FloatArray(384000 * 30), 384000)
        assertEquals(44 + 384000 * 30 * 2, longest.size)
        assertEquals(30.0, WavCodec.decode(longest).durationSeconds, 0.0)
    }

    @Test
    fun fileHelpersWriteAndReadAndRejectHugeFilesEarly() {
        val dir = Files.createTempDirectory("audio8-wav-test").toFile()
        try {
            val samples = sine(1600, 16000, 500.0, 0.6)
            val pcmFile = File(dir, "nested/pcm.wav")
            WavCodec.writePcm16(pcmFile, samples, 16000)
            val decoded = WavCodec.read(pcmFile)
            assertEquals(16000, decoded.sampleRate)
            assertArrayEquals(WavCodec.decode(WavCodec.encodePcm16(samples, 16000)).samples, decoded.samples, 0f)

            val floatFile = File(dir, "nested/float.wav")
            WavCodec.writeFloat32(floatFile, samples, 16000)
            assertArrayEquals(samples, WavCodec.read(floatFile).samples, 0f)
            assertEquals(44 + 1600 * 4, floatFile.length().toInt())

            val garbage = File(dir, "garbage.wav")
            garbage.writeText("not audio")
            assertThrows(WavFormatException::class.java) { WavCodec.read(garbage) }
            assertFalse(pcmFile.length() > WavCodec.MAX_FILE_BYTES)
        } finally {
            dir.deleteRecursively()
        }
    }
}

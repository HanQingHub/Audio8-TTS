package com.audio8.tts.audio

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VoiceStoreTest {
    private lateinit var sandbox: File
    private lateinit var root: File
    private lateinit var store: VoiceStore

    @Before
    fun setUp() {
        // Keep the store root lazy so tests can verify that rejected operations
        // never create it. The sandbox itself is always created and cleaned up.
        sandbox = Files.createTempDirectory("audio8-voice-store-test-").toFile().absoluteFile
        root = File(sandbox, "store")
        store = VoiceStore(root)
    }

    @After
    fun tearDown() {
        assertTrue("temporary test directory should be removable: $sandbox", sandbox.deleteRecursively())
    }

    private fun validCodes(frames: Int = 16, seed: Int = 0): Array<IntArray> =
        Array(VoiceStore.ROWS) { row -> IntArray(frames) { t -> (seed + row * 317 + t * 29) % 4096 } }

    private fun voice(
        id: String = "voice-1",
        name: String = "Default Voice",
        codes: Array<IntArray> = validCodes(),
        createdAt: Long = 1_700_000_000_000L,
        displayName: String? = null,
        fingerprint: String? = "audio8-0.1B-sha256:fixture",
    ) = StoredVoice(
        id = id,
        name = name,
        displayName = displayName,
        referenceText = "你好，Audio8。这是一段本地音色参考文本。",
        codes = codes,
        modelFingerprint = fingerprint,
        createdAtEpochMs = createdAt,
    )

    private fun invalidArgument(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private fun storeFailure(expected: String? = null, block: () -> Unit) {
        val error = assertThrows(VoiceStoreException::class.java) { block() }
        if (expected != null) {
            assertTrue("expected '$expected' in error '${error.message}'", error.message.orEmpty().contains(expected, ignoreCase = true))
        }
    }

    private fun putU16(bytes: ByteArray, pos: Int, value: Int) {
        bytes[pos] = value.toByte()
        bytes[pos + 1] = (value ushr 8).toByte()
    }

    private fun putU32(bytes: ByteArray, pos: Int, value: Long) {
        for (i in 0 until 4) bytes[pos + i] = (value ushr (8 * i)).toByte()
    }

    private fun putI64(bytes: ByteArray, pos: Int, value: Long) {
        for (i in 0 until 8) bytes[pos + i] = (value ushr (8 * i)).toByte()
    }

    private fun readU16(bytes: ByteArray, pos: Int): Int =
        (bytes[pos].toInt() and 0xff) or ((bytes[pos + 1].toInt() and 0xff) shl 8)

    private fun readU32(bytes: ByteArray, pos: Int): Long {
        var result = 0L
        for (i in 0 until 4) result = result or ((bytes[pos + i].toLong() and 0xff) shl (8 * i))
        return result
    }

    private fun updateCrc(bytes: ByteArray) {
        val crc = CRC32()
        crc.update(bytes, 0, bytes.size - 4)
        putU32(bytes, bytes.size - 4, crc.value)
    }

    private fun assertCodesEqual(expected: Array<IntArray>, actual: Array<IntArray>) {
        assertEquals("row count", expected.size, actual.size)
        for (row in expected.indices) assertArrayEquals("codes row $row", expected[row], actual[row])
    }

    @Test
    fun saveListLoadDeleteRoundTripWithLocalReferenceWav() {
        val id = store.createId("我的音色 / 温柔版")
        assertTrue("id should be an ASCII filesystem-safe string: $id", Regex("[a-z0-9_-]+").matches(id))
        val referenceText = "你好，世界！这是一段用于克隆的参考文本。"
        val codes = validCodes(frames = 24, seed = 3)
        val audio = FloatArray(16000) { i -> (0.4 * sin(2 * PI * 440.0 * i / 16000)).toFloat() }
        val voice = StoredVoice(
            id = id,
            name = "中文 / 温柔女声",
            displayName = "原始显示名",
            referenceText = referenceText,
            codes = codes,
            modelFingerprint = "sha256:0.1B-fixture",
            createdAtEpochMs = 1_700_000_000_123L,
            sourceKind = "recorded",
        )
        val saved = store.save(voice, audio, 16000)
        // save takes a defensive copy of codes, not the caller's mutable arrays.
        val originalFirst = codes[0][0]
        codes[0][0] = (codes[0][0] + 1) % 4096
        audio[0] = 0.9f
        assertEquals("reference.wav", saved.sourceAudioFile)
        assertEquals(16000, saved.sourceSampleRate)
        assertEquals(1.0, saved.durationSeconds!!, 0.0)
        assertEquals(voice.createdAtEpochMs, saved.createdAtEpochMs)
        assertEquals("sha256:0.1B-fixture", saved.modelFingerprint)
        assertEquals("原始显示名", saved.displayName)

        val loaded = store.load(id)!!
        assertEquals(saved, loaded)
        assertCodesEqual(saved.codes, loaded.codes)
        assertEquals(originalFirst, loaded.codes[0][0])
        assertEquals(referenceText, loaded.referenceText)
        assertEquals("中文 / 温柔女声", loaded.name)
        assertEquals(listOf(saved), store.list())
        val entries = root.listFiles()!!.filter { it.isDirectory }
        assertEquals("one directory per voice", 1, entries.size)
        assertTrue(Regex("[a-z0-9_-]+").matches(entries.single().name))
        assertTrue(File(entries.single(), "meta.json").isFile)
        assertTrue(File(entries.single(), "codes.bin").isFile)
        assertTrue(File(entries.single(), "reference.wav").isFile)
        assertTrue(File(entries.single(), "meta.json").readText(Charsets.UTF_8).contains(referenceText))

        val reference = store.referenceAudioFile(id)!!
        assertEquals("reference.wav", reference.name)
        assertEquals(entries.single().absoluteFile, reference.parentFile.absoluteFile)
        assertTrue(reference.canonicalPath.startsWith(root.canonicalPath + File.separator))
        val decoded = WavCodec.read(reference)
        assertEquals(16000, decoded.sampleRate)
        assertEquals(1, decoded.channels)
        assertEquals(16000, decoded.samples.size)
        // The local copy is PCM16, so compare against the quantized input with its rounding tolerance.
        val untouched = FloatArray(16000) { i -> (0.4 * sin(2 * PI * 440.0 * i / 16000)).toFloat() }
        for (i in decoded.samples.indices) assertEquals(untouched[i], decoded.samples[i], 1.0f / 32767f + 1e-6f)

        assertTrue(store.delete(id))
        assertFalse(store.delete(id))
        assertNull(store.load(id))
        assertNull(store.referenceAudioFile(id))
        assertFalse(entries.single().exists())
        assertTrue(store.list().isEmpty())
        assertTrue(store.scan().errors.isEmpty())
    }

    @Test
    fun metadataOnlyVoicesOrderRenameAndMissingIds() {
        val z = store.save(voice("voice-z", "英文 English", validCodes(5, 1), 300L))
        val a = store.save(voice("voice-a", "中文", validCodes(7, 2), 100L))
        val m = store.save(voice("voice-m", "中文二", validCodes(9, 3), 200L, displayName = "Original Label"))
        val sameTime = store.save(voice("voice-b", "同时间", validCodes(6, 4), 300L))
        assertNull(z.sourceAudioFile)
        assertNull(z.sourceSampleRate)
        assertNull(z.durationSeconds)
        assertNull(store.referenceAudioFile("voice-z"))
        assertEquals(listOf("voice-a", "voice-m", "voice-b", "voice-z"), store.list().map { it.id })
        assertEquals(listOf(a, m, sameTime, z), store.list())
        assertTrue(store.scan().errors.isEmpty())
        val renamed = store.rename("voice-m", "新的名字 ✨")!!
        assertEquals("新的名字 ✨", renamed.name)
        assertEquals("Original Label", renamed.displayName)
        assertEquals(m.copy(name = "新的名字 ✨"), renamed)
        assertEquals(renamed, store.load("voice-m"))
        assertCodesEqual(m.codes, store.load("voice-m")!!.codes)
        assertNull(store.rename("missing", "ignored"))
        assertNull(store.load("missing"))
        invalidArgument { store.rename("voice-m", "  ") }
        assertEquals(renamed, store.load("voice-m"))
    }

    @Test
    fun overwritingSameIdAtomicallyLeavesLatestEntryOnly() {
        val id = "stable-id"
        store.save(voice(id, "旧名字", validCodes(8, 1), 10L), FloatArray(8000) { 0.1f }, 8000)
        val newer = voice(id, "新名字", validCodes(12, 7), 20L)
        val saved = store.save(newer, FloatArray(9000) { -0.2f }, 9000)
        assertEquals(saved, store.load(id))
        assertEquals(listOf(id), store.list().map { it.id })
        assertCodesEqual(newer.codes, store.load(id)!!.codes)
        val reference = store.referenceAudioFile(id)!!
        assertEquals(9000, WavCodec.read(reference).samples.size)
        assertEquals(9000, saved.sourceSampleRate!! * saved.durationSeconds!!.toInt())
        val children = root.listFiles()!!.map { it.name }
        assertEquals("no staging/backup residue", 1, children.size)
        assertFalse(children.any { it.startsWith(".") })
        // Repeating the same save is idempotent at the logical level.
        assertEquals(saved, store.save(saved))
        assertEquals(saved, store.load(id))
        assertEquals(1, root.listFiles()!!.size)
    }

    @Test
    fun saveRejectsInvalidMatrixTextAndMetadataWithoutWriting() {
        invalidArgument { store.save(voice(codes = Array(9) { IntArray(4) })) }
        invalidArgument { store.save(voice(codes = Array(11) { IntArray(4) })) }
        invalidArgument { store.save(voice(codes = Array(10) { IntArray(0) })) }
        val shortLast = validCodes(8).also { it[9] = IntArray(7) }
        invalidArgument { store.save(voice(codes = shortLast)) }
        val longLast = validCodes(8).also { it[9] = IntArray(9) }
        invalidArgument { store.save(voice(codes = longLast)) }
        val negative = validCodes(8).also { it[3][5] = -1 }
        invalidArgument { store.save(voice(codes = negative)) }
        val tooLarge = validCodes(8).also { it[7][2] = 4096 }
        invalidArgument { store.save(voice(codes = tooLarge)) }
        val tooLargeInt = validCodes(8).also { it[0][0] = Int.MAX_VALUE }
        invalidArgument { store.save(voice(codes = tooLargeInt)) }

        val base = voice()
        for (blank in listOf("", " ", "\n\t")) {
            invalidArgument { store.save(base.copy(referenceText = blank)) }
            invalidArgument { store.save(base.copy(name = blank)) }
            invalidArgument { store.save(base.copy(id = blank)) }
        }
        invalidArgument { store.save(base.copy(referenceText = "x".repeat(VoiceStore.MAX_REFERENCE_TEXT_CHARS + 1))) }
        invalidArgument { store.save(base.copy(name = "x".repeat(VoiceStore.MAX_NAME_CHARS + 1))) }
        invalidArgument { store.save(base.copy(id = "x".repeat(VoiceStore.MAX_ID_CHARS + 1))) }
        invalidArgument { store.save(base.copy(id = "bad\u0000id")) }
        invalidArgument { store.save(base.copy(id = "bad\nid")) }
        invalidArgument { store.save(base.copy(createdAtEpochMs = -1L)) }
        invalidArgument { store.save(base.copy(modelFingerprint = " ")) }
        invalidArgument { store.save(base.copy(modelFingerprint = "f".repeat(VoiceStore.MAX_FINGERPRINT_CHARS + 1))) }
        invalidArgument { store.save(base.copy(displayName = " ")) }
        invalidArgument { store.save(base.copy(sourceKind = " ")) }
        invalidArgument { store.save(base.copy(sourceAudioFile = " ")) }
        invalidArgument { store.save(base.copy(durationSeconds = 0.499)) }
        invalidArgument { store.save(base.copy(durationSeconds = 30.001)) }
        invalidArgument { store.save(base.copy(durationSeconds = Double.NaN)) }
        invalidArgument { store.save(base.copy(durationSeconds = Double.POSITIVE_INFINITY)) }
        invalidArgument { store.save(base.copy(sourceSampleRate = 0)) }
        invalidArgument { store.save(base.copy(sourceSampleRate = WavCodec.MAX_SAMPLE_RATE + 1)) }
        invalidArgument { store.save(base.copy(codes = validCodes(5, 1).also { it[1][1] = 4096 })) }
        assertFalse("failed validation must not create the root", root.exists())
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun saveValidatesReferenceAudioLengthRateFiniteValuesAndSize() {
        val base = voice()
        val good = FloatArray(8000) { 0.05f }
        invalidArgument { store.save(base, good, null) }
        invalidArgument { store.save(base, null, 16000) }
        invalidArgument { store.save(base, FloatArray(0), 16000) }
        invalidArgument { store.save(base, good, 0) }
        invalidArgument { store.save(base, good, -16000) }
        invalidArgument { store.save(base, good, WavCodec.MAX_SAMPLE_RATE + 1) }
        invalidArgument { store.save(base, FloatArray(8000) { if (it == 5) Float.NaN else 0.1f }, 16000) }
        invalidArgument { store.save(base, FloatArray(8000) { if (it == 5) Float.POSITIVE_INFINITY else 0.1f }, 16000) }
        invalidArgument { store.save(base, FloatArray(8000) { if (it == 5) Float.NEGATIVE_INFINITY else 0.1f }, 16000) }
        invalidArgument { store.save(base, FloatArray(7999) { 0.1f }, 16000) }
        invalidArgument { store.save(base, FloatArray(480_001) { 0.1f }, 16000) }
        assertFalse("failed audio validation must not write", root.exists())
        assertTrue(store.scan().voices.isEmpty())
    }

    @Test
    fun boundaryValuesAndMaxTextLengthsAreAccepted() {
        val codes = Array(VoiceStore.ROWS) { row -> IntArray(3) { col -> if ((row + col) % 2 == 0) 0 else 4095 } }
        val maxed = StoredVoice(
            id = "i".repeat(VoiceStore.MAX_ID_CHARS),
            name = "音".repeat(VoiceStore.MAX_NAME_CHARS),
            displayName = "名".repeat(VoiceStore.MAX_NAME_CHARS),
            referenceText = "文".repeat(VoiceStore.MAX_REFERENCE_TEXT_CHARS),
            codes = codes,
            modelFingerprint = "f".repeat(VoiceStore.MAX_FINGERPRINT_CHARS),
            createdAtEpochMs = 0L,
            sourceAudioFile = "s".repeat(VoiceStore.MAX_SOURCE_FILE_CHARS),
            sourceSampleRate = WavCodec.MAX_SAMPLE_RATE,
            durationSeconds = 30.0,
            sourceKind = "k".repeat(VoiceStore.MAX_SOURCE_KIND_CHARS),
        )
        val saved = store.save(maxed)
        assertEquals(maxed, saved)
        assertEquals(maxed, store.load(maxed.id))
        assertEquals(4095, saved.codes[0][1])
        assertEquals(0, saved.codes[0][0])
        assertTrue(root.listFiles()!!.single().name.length < 80)
    }

    @Test
    fun constructorAndCustomReferenceLimitsAreEnforcedInclusively() {
        invalidArgument { VoiceStore(root, maxReferenceBytes = 43) }
        invalidArgument { VoiceStore(root, maxReferenceBytes = WavCodec.MAX_FILE_BYTES + 1) }
        invalidArgument { VoiceStore(root, maxReferenceSeconds = 0.0) }
        invalidArgument { VoiceStore(root, minReferenceSeconds = 0.0) }
        invalidArgument { VoiceStore(root, minReferenceSeconds = Double.NaN) }
        invalidArgument { VoiceStore(root, maxReferenceSeconds = 30.1) }
        invalidArgument { VoiceStore(root, maxReferenceSeconds = 0.4, minReferenceSeconds = 0.5) }
        assertFalse(root.exists())

        val custom = VoiceStore(root, maxReferenceBytes = 44 + 2000 * 2, maxReferenceSeconds = 1.0, minReferenceSeconds = 0.25)
        val id = "limit"
        val minAudio = FloatArray(2000) { 0.2f }
        val saved = custom.save(voice(id, "Limit"), minAudio, 8000)
        assertEquals(0.25, saved.durationSeconds!!, 0.0)
        assertEquals(4044, custom.referenceAudioFile(id)!!.length().toInt())
        invalidArgument { custom.save(voice(id, "Limit"), FloatArray(2001) { 0.2f }, 8000) }
        invalidArgument { custom.save(voice(id, "Limit"), FloatArray(1999) { 0.2f }, 8000) }
        invalidArgument { custom.save(voice(id, "Limit"), FloatArray(8001) { 0.2f }, 8000) }
        // A rejected replacement must leave the previously committed voice intact.
        assertEquals(saved, custom.load(id))
        assertEquals(1, root.listFiles()!!.count { !it.name.startsWith(".") })

        val roomy = VoiceStore(root.resolve("duration"), maxReferenceBytes = 20_044, maxReferenceSeconds = 1.0, minReferenceSeconds = 0.25)
        val oneSecond = roomy.save(voice("second", "One second"), FloatArray(8000) { 0.2f }, 8000)
        assertEquals(1.0, oneSecond.durationSeconds!!, 0.0)
        assertEquals(16_044, roomy.referenceAudioFile("second")!!.length().toInt())
        invalidArgument { roomy.save(voice("too-long", "Too long"), FloatArray(8001) { 0.2f }, 8000) }

        val byteBound = VoiceStore(root.resolve("bytes"), maxReferenceBytes = 2044, maxReferenceSeconds = 30.0, minReferenceSeconds = 0.25)
        invalidArgument { byteBound.save(voice("too-big", "Too big"), FloatArray(2000) { 0.2f }, 8000) }
        assertFalse(root.resolve("bytes").exists())
    }

    @Test
    fun exportedCodesBinLayoutChecksumAndBoundariesRoundTrip() {
        val codes = validCodes(frames = 110, seed = 19)
        codes[0][0] = 0
        codes[0][109] = 4095
        codes[9][0] = 4095
        codes[9][109] = 0
        val bytes = store.exportCodesBin(codes)
        assertEquals(12 + 10 * 110 * 2 + 4, bytes.size)
        assertEquals(2216, bytes.size)
        assertArrayEquals(byteArrayOf('A'.code.toByte(), '8'.code.toByte(), 'V'.code.toByte(), 'C'.code.toByte()), bytes.copyOfRange(0, 4))
        assertEquals(1, readU16(bytes, 4))
        assertEquals(10, readU16(bytes, 6))
        assertEquals(110L, readU32(bytes, 8))
        // Compare every value with an independently serialized little-endian int16 stream.
        var pos = 12
        for (row in 0 until 10) for (t in 0 until 110) {
            val expected = codes[row][t]
            val actual = readU16(bytes, pos)
            assertEquals("row $row frame $t", expected, actual)
            assertEquals(expected.toByte(), bytes[pos])
            assertEquals((expected ushr 8).toByte(), bytes[pos + 1])
            pos += 2
        }
        assertEquals(pos + 4, bytes.size)
        assertEquals(CRC32().apply { update(bytes, 0, pos) }.value, readU32(bytes, pos))
        assertCodesEqual(codes, store.importCodesBin(bytes))

        // A single 0 code, frame count 1, and maximum frame count arithmetic.
        val single = Array(10) { IntArray(1) { it * 17 } }
        val one = store.exportCodesBin(single)
        assertEquals(12 + 20 + 4, one.size)
        assertCodesEqual(single, store.importCodesBin(one))
    }

    @Test
    fun importCodesBinRejectsEveryCorruptionCategory() {
        val bytes = store.exportCodesBin(validCodes(frames = 11, seed = 5))
        storeFailure("truncated") { store.importCodesBin(bytes.copyOf(bytes.size - 1)) }
        storeFailure("truncated") { store.importCodesBin(ByteArray(0)) }
        storeFailure("length") { store.importCodesBin(bytes + byteArrayOf(0)) }
        storeFailure("magic") { store.importCodesBin(bytes.copyOf().also { it[0] = 'X'.code.toByte() }) }
        storeFailure("version") { store.importCodesBin(bytes.copyOf().also { putU16(it, 4, 2) }) }
        storeFailure("rows") { store.importCodesBin(bytes.copyOf().also { putU16(it, 6, 9) }) }
        storeFailure("frame count") { store.importCodesBin(bytes.copyOf().also { putU32(it, 8, 0) }) }
        storeFailure("frame count") { store.importCodesBin(bytes.copyOf().also { putU32(it, 8, 0xffffffffL) }) }
        storeFailure("frame count") { store.importCodesBin(bytes.copyOf().also { putU32(it, 8, 12) }) }
        storeFailure("length") { store.importCodesBin(bytes.copyOf().also { putU32(it, 8, 10) }) }
        storeFailure("CRC-32 mismatch") { store.importCodesBin(bytes.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }) }
        storeFailure("CRC-32 mismatch") { store.importCodesBin(bytes.copyOf().also { it[bytes.size - 1] = (it[bytes.size - 1].toInt() xor 0x80).toByte() }) }
        // Valid checksum but illegal code values must still be rejected.
        storeFailure("outside 0..4095") {
            store.importCodesBin(bytes.copyOf().also { putU16(it, 12, 4096); updateCrc(it) })
        }
        storeFailure("outside 0..4095") {
            store.importCodesBin(bytes.copyOf().also { putU16(it, 12, 0xffff); updateCrc(it) })
        }
        invalidArgument { store.exportCodesBin(Array(9) { IntArray(2) }) }
        invalidArgument { store.exportCodesBin(validCodes(5).also { it[0][0] = 4096 }) }
        invalidArgument { store.exportCodesBin(validCodes(5).also { it[2][2] = -3 }) }
        invalidArgument { store.exportCodesBin(validCodes(5).also { it[8] = IntArray(4) }) }
    }

    @Test
    fun realReferenceCodesNpyImportsLosslesslyAndCanBeSavedAsDefaultVoice() {
        val fixture = listOf(
            File("../.research/models/0.1B/reference_codes.npy"),
            File(".research/models/0.1B/reference_codes.npy"),
        ).firstOrNull { it.isFile } ?: throw AssertionError("missing 0.1B reference_codes.npy fixture")
        val codes = store.importCodesFromNpy(fixture)
        assertEquals(10, codes.size)
        assertTrue(codes.all { it.size == 110 })
        assertEquals(0, codes.minOf { row -> row.min() })
        assertEquals(4069, codes.maxOf { row -> row.max() })
        assertArrayEquals(intArrayOf(3499, 621, 2013, 1733, 1679, 907, 2470, 3604), codes[0].copyOfRange(0, 8))
        assertArrayEquals(intArrayOf(725, 836, 613, 903, 453, 850, 903, 390), codes[4].copyOfRange(10, 18))
        assertArrayEquals(intArrayOf(245, 945, 763), codes[9].copyOfRange(107, 110))

        // Independent fixture digest: numpy.load(...).astype('<i2').tobytes(order='C').
        val bin = store.exportCodesBin(codes)
        val payload = bin.copyOfRange(12, bin.size - 4)
        assertEquals(2200, payload.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("1935f100584f4193e035007882dca8fffa4f867133e505b36eefe9ff57268e9a", digest)
        assertCodesEqual(codes, store.importCodesBin(bin))
        val saved = store.save(
            StoredVoice(
                id = store.createId("默认音色 0.1B"),
                name = "默认音色 · 0.1B",
                referenceText = "这是一段用于测试本地默认音色保存的参考文本。",
                codes = codes,
                modelFingerprint = "audio8-0.1B:${fixture.length()}:${fixture.lastModified()}",
                createdAtEpochMs = 1_700_000_100_000L,
                sourceKind = "default",
            )
        )
        assertEquals(saved, store.load(saved.id))
        assertCodesEqual(codes, store.list().single().codes)
        assertEquals("default", saved.sourceKind)
        assertNull(store.referenceAudioFile(saved.id))
    }

    private fun npyHeader(text: String, major: Int = 1, minor: Int = 0): ByteArray {
        val prefix = if (major == 1) 10 else 12
        val minimum = prefix + text.toByteArray(Charsets.US_ASCII).size + 1
        val total = ((minimum + 63) / 64) * 64
        val headerLength = total - prefix
        val out = ByteArray(total)
        byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte()).copyInto(out)
        out[6] = major.toByte()
        out[7] = minor.toByte()
        if (major == 1) putU16(out, 8, headerLength) else putU32(out, 8, headerLength.toLong())
        val header = ByteArray(headerLength) { ' '.code.toByte() }
        text.toByteArray(Charsets.US_ASCII).copyInto(header)
        header[headerLength - 1] = '\n'.code.toByte()
        header.copyInto(out, prefix)
        return out
    }

    private fun npyPayload(codes: Array<IntArray>, fortran: Boolean): ByteArray {
        val rows = codes.size
        val cols = codes[0].size
        val payload = ByteArray(rows * cols * 8)
        for (r in 0 until rows) for (c in 0 until cols) {
            val index = if (fortran) c.toLong() * rows + r else r.toLong() * cols + c
            putI64(payload, (index * 8).toInt(), codes[r][c].toLong())
        }
        return payload
    }

    private fun syntheticNpy(codes: Array<IntArray>, major: Int = 1, fortran: Boolean = false, descr: String = "<i8"): ByteArray {
        val rows = codes.size
        val cols = codes[0].size
        val header = "{'descr': '$descr', 'fortran_order': ${if (fortran) "True" else "False"}, 'shape': ($rows, $cols), }"
        return npyHeader(header, major) + npyPayload(codes, fortran)
    }

    @Test
    fun syntheticNpySupportsCAndFortranOrderAndV1AndV2Headers() {
        val codes = validCodes(frames = 13, seed = 17)
        codes[0][0] = 0
        codes[9][12] = 4095
        codes[4][6] = 4095
        codes[5][0] = 0
        for ((major, fortran, descr) in listOf(
            Triple(1, false, "<i8"),
            Triple(1, true, "<i8"),
            Triple(2, false, "<i8"),
            Triple(2, true, "<i8"),
            Triple(1, false, "|i8"),
        )) {
            val bytes = syntheticNpy(codes, major, fortran, descr)
            val payloadOffset = if (major == 1) 10 + readU16(bytes, 8) else 12 + readU32(bytes, 8).toInt()
            assertEquals("the NPY header, not the int64 payload, is padded to 64 bytes", 0, payloadOffset % 64)
            assertCodesEqual(codes, store.importCodesFromNpy(bytes))
        }
        val path = File(sandbox, "fixture.npy")
        path.writeBytes(syntheticNpy(codes, fortran = true))
        assertCodesEqual(codes, store.importCodesFromNpy(path))
        assertThrows(IOException::class.java) { store.importCodesFromNpy(File(root, "does-not-exist.npy")) }
    }

    @Test
    fun importCodesFromNpyRejectsMalformedHeadersPayloadsAndOutOfRangeValues() {
        val codes = validCodes(frames = 7, seed = 9)
        val valid = syntheticNpy(codes)
        val headerLength = readU16(valid, 8)
        val payloadStart = 10 + headerLength
        storeFailure("Not a NumPy") { store.importCodesFromNpy(valid.copyOf().also { it[0] = 0 }) }
        storeFailure("truncated") { store.importCodesFromNpy(ByteArray(0)) }
        storeFailure("truncated") { store.importCodesFromNpy(valid.copyOf(9)) }
        storeFailure("truncated") { store.importCodesFromNpy(valid.copyOf(11)) }
        storeFailure("version") { store.importCodesFromNpy(valid.copyOf().also { it[6] = 3 }) }
        storeFailure("version") { store.importCodesFromNpy(valid.copyOf().also { it[7] = 1 }) }
        storeFailure("header length") { store.importCodesFromNpy(valid.copyOf().also { putU16(it, 8, 0) }) }
        storeFailure("extends past") { store.importCodesFromNpy(valid.copyOf().also { putU16(it, 8, 65535) }) }
        storeFailure("header") { store.importCodesFromNpy(valid.copyOf(13).also { putU32(it, 8, 10_000) }) }
        storeFailure("payload") { store.importCodesFromNpy(valid.copyOf(valid.size - 1)) }
        storeFailure("payload") { store.importCodesFromNpy(valid + byteArrayOf(0)) }
        storeFailure("payload") { store.importCodesFromNpy(valid.copyOf(payloadStart)) }

        fun headerText(descr: String = "<i8", fortran: String = "False", shape: String = "(10, 7)") =
            "{'descr': '$descr', 'fortran_order': $fortran, 'shape': $shape, }"
        val payload = npyPayload(codes, false)
        storeFailure("dtype") { store.importCodesFromNpy(npyHeader(headerText(descr = "<i4")) + payload) }
        storeFailure("dtype") { store.importCodesFromNpy(npyHeader(headerText(descr = ">i8")) + payload) }
        storeFailure("dtype") { store.importCodesFromNpy(npyHeader(headerText(descr = "<f8")) + payload) }
        storeFailure("no descr") { store.importCodesFromNpy(npyHeader(headerText(descr = "")) + payload) }
        storeFailure("fortran_order") { store.importCodesFromNpy(npyHeader(headerText(fortran = "true")) + payload) }
        storeFailure("fortran_order") { store.importCodesFromNpy(npyHeader(headerText(fortran = "maybe")) + payload) }
        storeFailure("shape") { store.importCodesFromNpy(npyHeader(headerText(shape = "(70,)")) + payload) }
        storeFailure("shape") { store.importCodesFromNpy(npyHeader(headerText(shape = "(10, 7, 1)")) + payload) }
        storeFailure("shape") { store.importCodesFromNpy(npyHeader(headerText(shape = "(10, -7)")) + payload) }
        storeFailure("expected 10 rows") { store.importCodesFromNpy(npyHeader(headerText(shape = "(9, 7)")) + payload) }
        storeFailure("frame count") { store.importCodesFromNpy(npyHeader(headerText(shape = "(10, 0)")) + payload) }
        storeFailure("frame count") { store.importCodesFromNpy(npyHeader(headerText(shape = "(10, 999999999999)")) + payload) }
        storeFailure("payload") { store.importCodesFromNpy(npyHeader(headerText(shape = "(10, 8)")) + payload) }

        storeFailure("outside 0..4095") {
            store.importCodesFromNpy(valid.copyOf().also { putI64(it, payloadStart, -1L) })
        }
        storeFailure("outside 0..4095") {
            store.importCodesFromNpy(valid.copyOf().also { putI64(it, payloadStart + 6 * 8, 4096L) })
        }
        storeFailure("outside 0..4095") {
            store.importCodesFromNpy(valid.copyOf().also { putI64(it, payloadStart + payload.size - 8, Long.MAX_VALUE) })
        }
        // A bad element in the final row is also caught.
        storeFailure("outside 0..4095") {
            store.importCodesFromNpy(valid.copyOf().also { putI64(it, valid.size - 8, Long.MIN_VALUE) })
        }
    }

    @Test
    fun damagedEntriesAreSkippedAndReportedWhileHealthyEntriesStillLoad() {
        val audio = FloatArray(4000) { 0.05f }
        val good = store.save(voice("good", "Healthy", validCodes(5, 1)), audio, 8000)
        val other = store.save(voice("other", "Also healthy", validCodes(6, 2)), audio, 8000)
        val badCrc = store.save(voice("bad-crc", "Bad checksum", validCodes(7, 3)), audio, 8000)
        val badJson = store.save(voice("bad-json", "Bad JSON", validCodes(8, 4)), audio, 8000)
        val missingCodes = store.save(voice("missing-codes", "Missing codes", validCodes(9, 5)), audio, 8000)
        val wrongId = store.save(voice("wrong-id", "Wrong id", validCodes(10, 6)), audio, 8000)
        fun dirOf(v: StoredVoice): File = store.referenceAudioFile(v.id)!!.parentFile

        File(dirOf(badCrc), "codes.bin").apply {
            val bytes = readBytes()
            bytes[15] = (bytes[15].toInt() xor 1).toByte()
            writeBytes(bytes)
        }
        File(dirOf(badJson), "meta.json").writeText("{ definitely not json", Charsets.UTF_8)
        assertTrue(File(dirOf(missingCodes), "codes.bin").delete())
        val wrongMeta = File(dirOf(wrongId), "meta.json")
        val originalMeta = wrongMeta.readText(Charsets.UTF_8)
        assertTrue(originalMeta.contains("\"id\":\"wrong-id\""))
        wrongMeta.writeText(originalMeta.replace("\"id\":\"wrong-id\"", "\"id\":\"other\""), Charsets.UTF_8)

        val scan = store.scan()
        assertEquals(listOf(good, other), scan.voices)
        assertEquals(listOf(good, other), store.list())
        val reported = scan.errors.associate { it.directory to it.reason }
        assertEquals(4, reported.size)
        assertTrue(reported[dirOf(badCrc).name].orEmpty().contains("CRC-32 mismatch"))
        assertTrue(reported[dirOf(badJson).name].orEmpty().contains("Invalid metadata JSON"))
        assertTrue(reported[dirOf(missingCodes).name].orEmpty().contains("Missing codes.bin"))
        assertTrue(reported[dirOf(wrongId).name].orEmpty().contains("does not match", ignoreCase = true))
        for (v in listOf(badCrc, badJson, missingCodes, wrongId)) {
            storeFailure { store.load(v.id) }
        }
        assertEquals(good, store.load("good"))
        assertEquals(other, store.load("other"))

        // Hidden atomic-write staging directories and unrelated files are not voices.
        val hidden = File(root, ".staging-leftover").also { it.mkdirs() }
        File(hidden, "meta.json").writeText("{}")
        File(root, "stray-file.txt").writeText("ignore me")
        assertEquals(listOf(good, other), store.list())
        assertEquals(4, store.scan().errors.size)
        assertTrue("damage is local to the entry", File(dirOf(badJson), "codes.bin").isFile)
        assertTrue("deleting a damaged entry is possible", store.delete(badCrc.id))
        assertNull(store.load(badCrc.id))
        assertEquals(listOf(good, other), store.list())
    }

    @Test
    fun arbitraryIdsCannotEscapeTheStoreRoot() {
        val outside = File(root.parentFile, "audio8-escape-sentinel-${System.nanoTime()}.txt")
        val outsideDirectory = File(root.parentFile, "audio8-escape-dir-${System.nanoTime()}")
        try {
            outside.writeText("untouched")
            assertTrue(outsideDirectory.mkdirs())
            val tricky = listOf("../outside", "..\\outside", "/etc/passwd", "C:\\Windows\\System32", "a/../../b", "..", ".", "CON", "中文/音色")
            val saved = tricky.mapIndexed { index, id -> store.save(voice(id, "Tricky $index", validCodes(4, index), index.toLong())) }
            assertEquals(tricky.toSet(), store.list().map { it.id }.toSet())
            for ((index, id) in tricky.withIndex()) {
                val loaded = store.load(id)!!
                assertEquals(saved[index], loaded)
                val dir = root.listFiles()!!.filter { it.isDirectory }.single { d ->
                    File(d, "meta.json").readText(Charsets.UTF_8).contains("\"createdAtEpochMs\":$index")
                }
                assertEquals(root.absoluteFile, dir.parentFile.absoluteFile)
                assertTrue(Regex("[a-z0-9_-]+").matches(dir.name))
            }
            assertEquals("untouched", outside.readText())
            assertTrue(outsideDirectory.isDirectory)
            assertEquals(0, outsideDirectory.listFiles()!!.size)
            assertNull(store.load("../../not-a-real-voice"))
            assertFalse(store.delete("../../not-a-real-voice"))
            assertTrue(outside.exists())
            assertTrue(store.delete(".."))
            assertTrue(outsideDirectory.isDirectory)
            assertTrue(outside.exists())
            val ids = (0 until 30).map { store.createId("同一名字") }
            assertEquals("generated ids must not collide", 30, ids.toSet().size)
            assertTrue(ids.all { Regex("[a-z0-9_-]+").matches(it) })
            assertTrue(ids.all { it.startsWith("voice-") })
        } finally {
            outside.delete()
            outsideDirectory.deleteRecursively()
        }
    }
}

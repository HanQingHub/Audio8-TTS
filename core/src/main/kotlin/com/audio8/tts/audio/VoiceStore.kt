package com.audio8.tts.audio

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Error reading or writing a persisted voice entry (bad JSON, codes checksum, I/O). */
class VoiceStoreException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A locally stored voice. [codes] is a 10-row codebook matrix: every row is a
 * codebook of the same positive length and every code is in 0..4095.
 *
 * [id] is the stable logical identifier; [name] is the user-visible name (any
 * language). [modelFingerprint] identifies the model whose codebooks produced
 * [codes], because codebooks from different models must not be mixed.
 * [sourceAudioFile] is "reference.wav" when a local reference was saved.
 */
data class StoredVoice(
    val id: String,
    val name: String,
    val displayName: String? = null,
    val referenceText: String,
    val codes: Array<IntArray>,
    val modelFingerprint: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val sourceAudioFile: String? = null,
    val sourceSampleRate: Int? = null,
    val durationSeconds: Double? = null,
    val sourceKind: String = "reference",
) {
    override fun equals(other: Any?): Boolean =
        other is StoredVoice && id == other.id && name == other.name &&
            displayName == other.displayName && referenceText == other.referenceText &&
            codes.contentDeepEquals(other.codes) && modelFingerprint == other.modelFingerprint &&
            createdAtEpochMs == other.createdAtEpochMs && sourceAudioFile == other.sourceAudioFile &&
            sourceSampleRate == other.sourceSampleRate && durationSeconds == other.durationSeconds &&
            sourceKind == other.sourceKind

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + (displayName?.hashCode() ?: 0)
        result = 31 * result + referenceText.hashCode()
        result = 31 * result + codes.contentDeepHashCode()
        result = 31 * result + (modelFingerprint?.hashCode() ?: 0)
        result = 31 * result + createdAtEpochMs.hashCode()
        result = 31 * result + (sourceAudioFile?.hashCode() ?: 0)
        result = 31 * result + (sourceSampleRate ?: 0)
        result = 31 * result + durationSeconds.hashCode()
        result = 31 * result + sourceKind.hashCode()
        return result
    }
}

/** A directory skipped by [VoiceStore.scan], with the reason it could not be loaded. */
data class VoiceScanError(val directory: String, val reason: String)

/** Result of scanning the store; [voices] are valid entries and [errors] are damaged ones. */
data class VoiceScan(val voices: List<StoredVoice>, val errors: List<VoiceScanError>)

/**
 * Local-only voice bank. Nothing in this class performs network access.
 *
 * Layout: `rootDir/<slug>-<sha256-prefix>/meta.json`, `codes.bin`, and
 * optionally `reference.wav`. The directory name is derived from [StoredVoice.id]
 * and contains only ASCII path characters, so arbitrary Unicode IDs cannot
 * traverse outside [rootDir]. Display names are stored verbatim in meta.json.
 *
 * `codes.bin` is little endian: magic "A8VC" (4 bytes), version u16 (=1),
 * rows u16 (=10), frames u32, then rows×frames signed int16 values (values
 * validated 0..4095), then CRC-32 (IEEE) u32 over all preceding bytes.
 *
 * Saves are staged in a hidden sibling directory, fsynced, and swapped into
 * place with atomic directory renames; a failed save keeps the previous entry.
 * Metadata writes are likewise temp-file + atomic rename. Scans ignore hidden
 * work directories and report damaged entries instead of throwing.
 *
 * Reference audio is saved only on explicit [save] with [referenceAudio], as
 * mono PCM16 WAV, and must fit both [maxReferenceBytes] and the duration bounds.
 * [WavCodec]'s absolute 50 MiB / 30 s limits remain hard upper bounds.
 */
class VoiceStore(
    rootDir: File,
    private val maxReferenceBytes: Int = WavCodec.MAX_FILE_BYTES,
    private val maxReferenceSeconds: Double = WavCodec.MAX_DURATION_SECONDS,
    private val minReferenceSeconds: Double = 0.5,
) {
    private val rootDir: File = rootDir.absoluteFile.normalize()
    private val lock = Any()

    init {
        require(maxReferenceBytes in 44..WavCodec.MAX_FILE_BYTES) {
            "maxReferenceBytes must be in 44..${WavCodec.MAX_FILE_BYTES}, got $maxReferenceBytes"
        }
        require(minReferenceSeconds.isFinite() && minReferenceSeconds > 0.0) {
            "minReferenceSeconds must be finite and positive, got $minReferenceSeconds"
        }
        require(maxReferenceSeconds.isFinite() && maxReferenceSeconds >= minReferenceSeconds &&
            maxReferenceSeconds <= WavCodec.MAX_DURATION_SECONDS) {
            "maxReferenceSeconds must be in $minReferenceSeconds..${WavCodec.MAX_DURATION_SECONDS}, got $maxReferenceSeconds"
        }
    }

    /**
     * Validates and saves [voice]. A null [referenceAudio] leaves out reference
     * audio; when present, [referenceSampleRate] is required and a local
     * reference.wav is written. With audio, durationSeconds/sourceSampleRate/
     * sourceAudioFile in the returned voice describe the saved WAV. Without
     * audio, an explicitly supplied durationSeconds must lie within the bounds.
     *
     * @throws IllegalArgumentException for invalid voice fields, codes, audio
     * length, sample rate, duration or size.
     * @throws VoiceStoreException for persistence failures.
     */
    fun save(
        voice: StoredVoice,
        referenceAudio: FloatArray? = null,
        referenceSampleRate: Int? = null,
    ): StoredVoice = synchronized(lock) {
        validateVoiceFields(voice)
        validateCodes(voice.codes)
        var normalized = voice.copy(codes = copyCodes(voice.codes))
        var wav: ByteArray? = null
        if (referenceAudio != null) {
            requireNotNull(referenceSampleRate) { "referenceSampleRate is required with referenceAudio" }
            require(referenceSampleRate in 1..WavCodec.MAX_SAMPLE_RATE) {
                "referenceSampleRate must be in 1..${WavCodec.MAX_SAMPLE_RATE}, got $referenceSampleRate"
            }
            require(referenceAudio.isNotEmpty()) { "referenceAudio must not be empty" }
            require(referenceAudio.all { it.isFinite() }) { "referenceAudio contains NaN or infinite samples" }
            val duration = referenceAudio.size.toDouble() / referenceSampleRate.toDouble()
            validateDuration(duration)
            wav = try {
                WavCodec.encodePcm16(referenceAudio, referenceSampleRate)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("referenceAudio cannot be encoded as WAV: ${e.message}", e)
            }
            require(wav.size <= maxReferenceBytes) {
                "Reference WAV is ${wav.size} bytes, exceeding maxReferenceBytes=$maxReferenceBytes"
            }
            normalized = normalized.copy(
                sourceAudioFile = REFERENCE_AUDIO_FILE,
                sourceSampleRate = referenceSampleRate,
                durationSeconds = duration,
            )
        } else {
            require(referenceSampleRate == null) {
                "referenceSampleRate was supplied without referenceAudio"
            }
            normalized.durationSeconds?.let { validateDuration(it) }
            normalized.sourceSampleRate?.let {
                require(it in 1..WavCodec.MAX_SAMPLE_RATE) { "sourceSampleRate must be in 1..${WavCodec.MAX_SAMPLE_RATE}, got $it" }
            }
        }
        validateVoiceFields(normalized)
        val codesBytes = exportCodesBin(normalized.codes)
        val meta = VoiceMeta(
            id = normalized.id,
            name = normalized.name,
            displayName = normalized.displayName,
            referenceText = normalized.referenceText,
            modelFingerprint = normalized.modelFingerprint,
            createdAtEpochMs = normalized.createdAtEpochMs,
            sourceAudioFile = normalized.sourceAudioFile,
            sourceSampleRate = normalized.sourceSampleRate,
            durationSeconds = normalized.durationSeconds,
            sourceKind = normalized.sourceKind,
        )
        val metaBytes = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
        require(metaBytes.size <= MAX_META_BYTES) { "Encoded metadata exceeds $MAX_META_BYTES bytes" }

        val target = entryDir(normalized.id)
        ensureRoot()
        val token = UUID.randomUUID().toString()
        val staging = File(rootDir, ".staging-$token")
        val backup = File(rootDir, ".backup-$token")
        try {
            if (!staging.mkdirs()) throw IOException("Cannot create staging directory ${staging.name}")
            writeSynced(File(staging, CODES_FILE), codesBytes)
            if (wav != null) writeSynced(File(staging, REFERENCE_AUDIO_FILE), wav)
            writeSynced(File(staging, META_FILE), metaBytes)
            val hadOld = target.exists()
            if (hadOld) moveAtomically(target, backup)
            try {
                moveAtomically(staging, target)
            } catch (e: IOException) {
                if (hadOld && backup.exists() && !target.exists()) {
                    runCatching { moveAtomically(backup, target) }
                }
                throw e
            }
            if (hadOld) runCatching { backup.deleteRecursively() }
            normalized
        } catch (e: VoiceStoreException) {
            cleanupStaging(staging)
            throw e
        } catch (e: IOException) {
            cleanupStaging(staging)
            throw VoiceStoreException("Failed to save voice '${normalized.id}'", e)
        }
    }

    /**
     * Returns all valid voices ordered by createdAtEpochMs, then id. Damaged
     * directories are skipped; use [scan] to obtain their diagnostics.
     */
    fun list(): List<StoredVoice> = scan().voices

    /** Scans without throwing for individual damaged entries. Missing root = empty store. */
    fun scan(): VoiceScan = synchronized(lock) {
        if (!rootDir.exists()) return VoiceScan(emptyList(), emptyList())
        if (!rootDir.isDirectory) return VoiceScan(emptyList(), listOf(VoiceScanError(rootDir.name, "Store root is not a directory")))
        val children = rootDir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
        val voices = ArrayList<StoredVoice>()
        val errors = ArrayList<VoiceScanError>()
        for (dir in children.sortedBy { it.name }) {
            try {
                val voice = readEntry(dir)
                if (dir.name != entryName(voice.id)) {
                    throw VoiceStoreException("Metadata id does not match directory name '${dir.name}'")
                }
                voices.add(voice)
            } catch (e: Exception) {
                errors.add(VoiceScanError(dir.name, e.message ?: e.javaClass.simpleName))
            }
        }
        VoiceScan(voices.sortedWith(compareBy<StoredVoice> { it.createdAtEpochMs }.thenBy { it.id }), errors)
    }

    /**
     * Loads the voice with logical [id]. Returns null if no entry exists.
     * @throws VoiceStoreException if the entry exists but metadata/codes are damaged.
     */
    fun load(id: String): StoredVoice? = synchronized(lock) {
        validateId(id)
        val dir = entryDir(id)
        if (!dir.exists()) return null
        try {
            val voice = readEntry(dir)
            if (voice.id != id) throw VoiceStoreException("Stored voice id '${voice.id}' does not match requested '$id'")
            voice
        } catch (e: VoiceStoreException) {
            throw e
        } catch (e: IOException) {
            throw VoiceStoreException("Failed to load voice '$id'", e)
        }
    }

    /** Deletes the entry directory, including local reference audio. Returns false if absent. */
    fun delete(id: String): Boolean = synchronized(lock) {
        validateId(id)
        val target = entryDir(id)
        if (!target.exists()) return false
        try {
            if (!target.deleteRecursively()) throw IOException("Could not remove all files of '${target.name}'")
            true
        } catch (e: IOException) {
            throw VoiceStoreException("Failed to delete voice '$id'", e)
        }
    }

    /**
     * Changes the user-visible [newName] while keeping id, codes and reference
     * audio. Returns the updated voice, or null if [id] does not exist.
     * A damaged entry throws [VoiceStoreException].
     */
    fun rename(id: String, newName: String): StoredVoice? = synchronized(lock) {
        validateName(newName)
        val existing = load(id) ?: return null
        val updated = existing.copy(name = newName)
        validateVoiceFields(updated)
        val meta = VoiceMeta(
            id = updated.id,
            name = updated.name,
            displayName = updated.displayName,
            referenceText = updated.referenceText,
            modelFingerprint = updated.modelFingerprint,
            createdAtEpochMs = updated.createdAtEpochMs,
            sourceAudioFile = updated.sourceAudioFile,
            sourceSampleRate = updated.sourceSampleRate,
            durationSeconds = updated.durationSeconds,
            sourceKind = updated.sourceKind,
        )
        val bytes = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
        val dir = entryDir(id)
        val temp = File(dir, ".meta-${UUID.randomUUID()}.tmp")
        try {
            writeSynced(temp, bytes)
            replaceAtomically(temp, File(dir, META_FILE))
        } catch (e: IOException) {
            runCatching { temp.delete() }
            throw VoiceStoreException("Failed to rename voice '$id'", e)
        }
        updated
    }

    /** Returns the local reference WAV if the entry exists and has one, else null. */
    fun referenceAudioFile(id: String): File? = synchronized(lock) {
        validateId(id)
        val file = File(entryDir(id), REFERENCE_AUDIO_FILE)
        if (file.isFile) file else null
    }

    /** Generates a collision-resistant ASCII id; [displayName] is only used as a readable prefix. */
    fun createId(displayName: String = "voice"): String {
        val prefix = slug(displayName).take(24).trim('-').ifEmpty { "voice" }
        return "$prefix-${UUID.randomUUID()}"
    }

    /**
     * Serializes codes to the compact `codes.bin` format described on this class.
     * @throws IllegalArgumentException for a malformed matrix or invalid code.
     */
    fun exportCodesBin(codes: Array<IntArray>): ByteArray {
        validateCodes(codes)
        val frames = codes[0].size
        val total = CODES_HEADER_BYTES + frames * ROWS * 2 + 4
        val out = ByteArray(total)
        out[0] = 'A'.code.toByte()
        out[1] = '8'.code.toByte()
        out[2] = 'V'.code.toByte()
        out[3] = 'C'.code.toByte()
        putU16(out, 4, CODES_VERSION)
        putU16(out, 6, ROWS)
        putU32(out, 8, frames.toLong())
        var pos = CODES_HEADER_BYTES
        for (row in 0 until ROWS) {
            val values = codes[row]
            for (t in 0 until frames) {
                val v = values[t]
                out[pos++] = v.toByte()
                out[pos++] = (v ushr 8).toByte()
            }
        }
        val crc = CRC32()
        crc.update(out, 0, pos)
        putU32(out, pos, crc.value)
        return out
    }

    /**
     * Parses and verifies `codes.bin`: size, magic, version, 10 rows, CRC-32
     * and every code in 0..4095.
     * @throws VoiceStoreException with a specific reason if corrupt.
     */
    fun importCodesBin(bytes: ByteArray): Array<IntArray> {
        if (bytes.size < CODES_HEADER_BYTES + ROWS * 2 + 4) throw VoiceStoreException("codes.bin is truncated (${bytes.size} bytes)")
        if (bytes.size > MAX_CODES_BYTES) throw VoiceStoreException("codes.bin exceeds the $MAX_CODES_BYTES byte limit")
        if (!(bytes[0] == 'A'.code.toByte() && bytes[1] == '8'.code.toByte() && bytes[2] == 'V'.code.toByte() && bytes[3] == 'C'.code.toByte())) {
            throw VoiceStoreException("Invalid codes.bin magic")
        }
        val version = readU16(bytes, 4)
        if (version != CODES_VERSION) throw VoiceStoreException("Unsupported codes.bin version $version")
        val rows = readU16(bytes, 6)
        if (rows != ROWS) throw VoiceStoreException("codes.bin has $rows rows; expected $ROWS")
        val framesLong = readU32(bytes, 8)
        if (framesLong <= 0 || framesLong > MAX_CODE_FRAMES) throw VoiceStoreException("Invalid codes.bin frame count $framesLong")
        val frames = framesLong.toInt()
        val expected = CODES_HEADER_BYTES.toLong() + rows.toLong() * frames * 2L + 4L
        if (bytes.size.toLong() < expected) {
            val payloadBytes = bytes.size - CODES_HEADER_BYTES - 4
            if (payloadBytes > 0 && payloadBytes % (ROWS * 2) == 0) {
                throw VoiceStoreException(
                    "Invalid codes.bin frame count $frames: the file contains ${payloadBytes / (ROWS * 2)} frames"
                )
            }
            throw VoiceStoreException("codes.bin is truncated: got ${bytes.size} bytes, expected $expected")
        }
        if (bytes.size.toLong() != expected) throw VoiceStoreException("codes.bin length ${bytes.size} does not match expected $expected")
        val payloadEnd = bytes.size - 4
        val crc = CRC32()
        crc.update(bytes, 0, payloadEnd)
        val storedCrc = readU32(bytes, payloadEnd)
        if (crc.value != storedCrc) throw VoiceStoreException("codes.bin CRC-32 mismatch")
        val codes = Array(ROWS) { IntArray(frames) }
        var pos = CODES_HEADER_BYTES
        for (row in 0 until ROWS) {
            val values = codes[row]
            for (t in 0 until frames) {
                val v = (bytes[pos].toInt() and 0xff) or ((bytes[pos + 1].toInt() and 0xff) shl 8)
                if (v > MAX_CODE) throw VoiceStoreException("codes.bin contains code $v outside 0..$MAX_CODE at row $row, frame $t")
                values[t] = v
                pos += 2
            }
        }
        return codes
    }

    /**
     * Reads a simple NumPy `.npy` matrix of int64 with shape (10, T), such as
     * the reference codes used by the bundled 0.1B model. Supports NPY v1.0
     * (and the equivalent v2.0 header), C or Fortran order, little-endian
     * `<i8` (and order-neutral `|i8`). Returns a validated 10×T matrix.
     * @throws VoiceStoreException on unsupported dtype/rank/order, size mismatch,
     * non-finite (impossible for int64) or out-of-range codes, or bad header.
     */
    fun importCodesFromNpy(file: File): Array<IntArray> {
        val length = file.length()
        if (length > MAX_NPY_BYTES) throw VoiceStoreException("NPY file is $length bytes, exceeding $MAX_NPY_BYTES")
        return importCodesFromNpy(file.readBytes())
    }

    /** In-memory variant of [importCodesFromNpy]. */
    fun importCodesFromNpy(bytes: ByteArray): Array<IntArray> {
        if (bytes.size > MAX_NPY_BYTES) throw VoiceStoreException("NPY is ${bytes.size} bytes, exceeding the $MAX_NPY_BYTES byte limit")
        if (bytes.size < 10) throw VoiceStoreException("NPY is truncated: missing header")
        val magic = byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte())
        for (i in magic.indices) if (bytes[i] != magic[i]) throw VoiceStoreException("Not a NumPy .npy file")
        val major = bytes[6].toInt() and 0xff
        val minor = bytes[7].toInt() and 0xff
        val headerLength: Int
        val headerStart: Int
        when {
            major == 1 && minor == 0 -> {
                headerLength = readU16(bytes, 8)
                headerStart = 10
            }
            major == 2 && minor == 0 -> {
                if (bytes.size < 12) throw VoiceStoreException("NPY v2.0 is truncated")
                val len = readU32(bytes, 8)
                if (len > MAX_NPY_HEADER) throw VoiceStoreException("NPY header is too large: $len")
                headerLength = len.toInt()
                headerStart = 12
            }
            else -> throw VoiceStoreException("Unsupported NPY version $major.$minor (expected 1.0 or 2.0)")
        }
        if (headerLength <= 0 || headerLength > MAX_NPY_HEADER) throw VoiceStoreException("Invalid NPY header length $headerLength")
        val payloadStart = headerStart + headerLength
        if (payloadStart > bytes.size) throw VoiceStoreException("NPY is truncated: header extends past end of file")
        val header = String(bytes, headerStart, headerLength, Charsets.US_ASCII)
        val descr = Regex("['\"]descr['\"]\\s*:\\s*['\"]([^'\"]+)['\"]").find(header)?.groupValues?.get(1)
            ?: throw VoiceStoreException("NPY header has no descr")
        if (descr != "<i8" && descr != "|i8") throw VoiceStoreException("Unsupported NPY dtype '$descr'; expected little-endian int64 <i8")
        val fortranText = Regex("['\"]fortran_order['\"]\\s*:\\s*(True|False)").find(header)?.groupValues?.get(1)
            ?: throw VoiceStoreException("NPY header has no fortran_order")
        val fortran = fortranText == "True"
        val shapeMatch = Regex("['\"]shape['\"]\\s*:\\s*\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,?\\s*\\)").find(header)
            ?: throw VoiceStoreException("NPY shape is not a two-dimensional matrix")
        val rows = shapeMatch.groupValues[1].toLongOrNull() ?: throw VoiceStoreException("Invalid NPY row count")
        val cols = shapeMatch.groupValues[2].toLongOrNull() ?: throw VoiceStoreException("Invalid NPY column count")
        if (rows != ROWS.toLong()) throw VoiceStoreException("NPY shape is ($rows, $cols); expected $ROWS rows")
        if (cols <= 0 || cols > MAX_CODE_FRAMES) throw VoiceStoreException("NPY frame count $cols is outside 1..$MAX_CODE_FRAMES")
        val frames = cols.toInt()
        val expectedPayload = rows * cols * 8L
        val actualPayload = bytes.size.toLong() - payloadStart.toLong()
        if (actualPayload != expectedPayload) {
            throw VoiceStoreException("NPY payload is $actualPayload bytes; expected $expectedPayload for shape ($rows, $cols) int64")
        }
        val codes = Array(ROWS) { IntArray(frames) }
        for (r in 0 until ROWS) {
            for (c in 0 until frames) {
                val elementIndex = if (fortran) c.toLong() * rows + r else r.toLong() * cols + c
                val pos = payloadStart + (elementIndex * 8L).toInt()
                val value = readI64(bytes, pos)
                if (value < 0 || value > MAX_CODE) {
                    throw VoiceStoreException("NPY code $value at row $r, frame $c is outside 0..$MAX_CODE")
                }
                codes[r][c] = value.toInt()
            }
        }
        validateCodes(codes)
        return codes
    }

    private fun readEntry(dir: File): StoredVoice {
        if (!dir.isDirectory) throw VoiceStoreException("Entry is not a directory: ${dir.name}")
        val metaFile = File(dir, META_FILE)
        val codesFile = File(dir, CODES_FILE)
        if (!metaFile.isFile) throw VoiceStoreException("Missing $META_FILE")
        if (!codesFile.isFile) throw VoiceStoreException("Missing $CODES_FILE")
        if (metaFile.length() > MAX_META_BYTES) throw VoiceStoreException("Metadata is too large (${metaFile.length()} bytes)")
        if (codesFile.length() > MAX_CODES_BYTES) throw VoiceStoreException("Codes are too large (${codesFile.length()} bytes)")
        val meta = try {
            json.decodeFromString<VoiceMeta>(metaFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            throw VoiceStoreException("Invalid metadata JSON: ${e.message}", e)
        }
        if (meta.schemaVersion != SCHEMA_VERSION) throw VoiceStoreException("Unsupported metadata schema ${meta.schemaVersion}")
        val codes = importCodesBin(codesFile.readBytes())
        val voice = StoredVoice(
            id = meta.id,
            name = meta.name,
            displayName = meta.displayName,
            referenceText = meta.referenceText,
            codes = codes,
            modelFingerprint = meta.modelFingerprint,
            createdAtEpochMs = meta.createdAtEpochMs,
            sourceAudioFile = meta.sourceAudioFile,
            sourceSampleRate = meta.sourceSampleRate,
            durationSeconds = meta.durationSeconds,
            sourceKind = meta.sourceKind,
        )
        validateVoiceFields(voice)
        return voice
    }

    private fun validateVoiceFields(voice: StoredVoice) {
        validateId(voice.id)
        validateName(voice.name)
        voice.displayName?.let {
            require(it.isNotBlank()) { "displayName must not be blank when present" }
            require(it.length <= MAX_NAME_CHARS) { "displayName exceeds $MAX_NAME_CHARS characters" }
        }
        require(voice.referenceText.isNotBlank()) { "referenceText must not be blank" }
        require(voice.referenceText.length <= MAX_REFERENCE_TEXT_CHARS) {
            "referenceText exceeds $MAX_REFERENCE_TEXT_CHARS characters"
        }
        require(voice.createdAtEpochMs >= 0L) { "createdAtEpochMs must not be negative" }
        voice.modelFingerprint?.let {
            require(it.isNotBlank()) { "modelFingerprint must not be blank when present" }
            require(it.length <= MAX_FINGERPRINT_CHARS) { "modelFingerprint exceeds $MAX_FINGERPRINT_CHARS characters" }
        }
        require(voice.sourceKind.isNotBlank()) { "sourceKind must not be blank" }
        require(voice.sourceKind.length <= MAX_SOURCE_KIND_CHARS) { "sourceKind exceeds $MAX_SOURCE_KIND_CHARS characters" }
        voice.sourceAudioFile?.let {
            require(it.isNotBlank()) { "sourceAudioFile must not be blank when present" }
            require(it.length <= MAX_SOURCE_FILE_CHARS) { "sourceAudioFile exceeds $MAX_SOURCE_FILE_CHARS characters" }
        }
        validateCodes(voice.codes)
    }

    private fun validateId(id: String) {
        require(id.isNotBlank()) { "Voice id must not be blank" }
        require(id.length <= MAX_ID_CHARS) { "Voice id exceeds $MAX_ID_CHARS characters" }
        require(id.none { it.isISOControl() }) { "Voice id must not contain control characters" }
    }

    private fun validateName(name: String) {
        require(name.isNotBlank()) { "Voice name must not be blank" }
        require(name.length <= MAX_NAME_CHARS) { "Voice name exceeds $MAX_NAME_CHARS characters" }
    }

    private fun validateDuration(seconds: Double) {
        require(seconds.isFinite() && seconds >= minReferenceSeconds && seconds <= maxReferenceSeconds) {
            "Reference duration $seconds s is outside $minReferenceSeconds..$maxReferenceSeconds s"
        }
    }

    private fun validateCodes(codes: Array<IntArray>) {
        require(codes.size == ROWS) { "codes must have exactly $ROWS rows, got ${codes.size}" }
        val frames = codes[0].size
        require(frames in 1..MAX_CODE_FRAMES) { "codes must have 1..$MAX_CODE_FRAMES frames, got $frames" }
        for (row in 0 until ROWS) {
            val values = codes[row]
            require(values.size == frames) { "codes row $row has ${values.size} frames; expected $frames (all rows must be equal length)" }
            for (t in 0 until frames) {
                val v = values[t]
                require(v in 0..MAX_CODE) { "code ${values[t]} at row $row, frame $t is outside 0..$MAX_CODE" }
            }
        }
    }

    private fun copyCodes(codes: Array<IntArray>): Array<IntArray> = Array(codes.size) { codes[it].copyOf() }

    private fun ensureRoot() {
        if (rootDir.exists() && !rootDir.isDirectory) throw VoiceStoreException("Store root exists but is not a directory")
        if (!rootDir.exists() && !rootDir.mkdirs() && !rootDir.isDirectory) throw VoiceStoreException("Cannot create store root")
    }

    private fun entryName(id: String): String {
        val prefix = slug(id).take(32).trim('-').ifEmpty { "voice" }
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "$prefix-$hex"
    }

    private fun entryDir(id: String): File {
        val dir = File(rootDir, entryName(id))
        check(dir.parentFile == rootDir) { "Unsafe voice directory" }
        return dir
    }

    private fun slug(text: String): String {
        val out = StringBuilder()
        for (ch in text.lowercase()) {
            if (out.length >= 32) break
            if (ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_') out.append(ch)
            else if (out.isNotEmpty() && out.last() != '-') out.append('-')
        }
        return out.toString().trim('-')
    }

    private fun cleanupStaging(staging: File) {
        if (staging.exists()) runCatching { staging.deleteRecursively() }
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath())
        }
    }

    private fun replaceAtomically(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun putU16(out: ByteArray, pos: Int, value: Int) {
        out[pos] = value.toByte()
        out[pos + 1] = (value ushr 8).toByte()
    }

    private fun putU32(out: ByteArray, pos: Int, value: Long) {
        out[pos] = value.toByte()
        out[pos + 1] = (value ushr 8).toByte()
        out[pos + 2] = (value ushr 16).toByte()
        out[pos + 3] = (value ushr 24).toByte()
    }

    private fun readU16(bytes: ByteArray, pos: Int): Int =
        (bytes[pos].toInt() and 0xff) or ((bytes[pos + 1].toInt() and 0xff) shl 8)

    private fun readU32(bytes: ByteArray, pos: Int): Long =
        (bytes[pos].toLong() and 0xff) or
            ((bytes[pos + 1].toLong() and 0xff) shl 8) or
            ((bytes[pos + 2].toLong() and 0xff) shl 16) or
            ((bytes[pos + 3].toLong() and 0xff) shl 24)

    private fun readI64(bytes: ByteArray, pos: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = value or ((bytes[pos + i].toLong() and 0xff) shl (8 * i))
        return value
    }

    @Serializable
    private data class VoiceMeta(
        val schemaVersion: Int = SCHEMA_VERSION,
        val id: String,
        val name: String,
        val displayName: String? = null,
        val referenceText: String,
        val modelFingerprint: String? = null,
        val createdAtEpochMs: Long,
        val sourceAudioFile: String? = null,
        val sourceSampleRate: Int? = null,
        val durationSeconds: Double? = null,
        val sourceKind: String,
    )

    companion object {
        const val ROWS: Int = 10
        const val MAX_CODE: Int = 4095
        const val CODES_VERSION: Int = 1
        const val CODES_HEADER_BYTES: Int = 12
        const val MAX_CODES_BYTES: Int = 50 * 1024 * 1024
        const val MAX_CODE_FRAMES: Int = (MAX_CODES_BYTES - CODES_HEADER_BYTES - 4) / (ROWS * 2)
        const val MAX_REFERENCE_TEXT_CHARS: Int = 20_000
        const val MAX_NAME_CHARS: Int = 128
        const val MAX_ID_CHARS: Int = 200
        const val MAX_FINGERPRINT_CHARS: Int = 256
        const val MAX_SOURCE_KIND_CHARS: Int = 64
        const val MAX_SOURCE_FILE_CHARS: Int = 512
        private const val SCHEMA_VERSION = 1
        private const val META_FILE = "meta.json"
        private const val CODES_FILE = "codes.bin"
        private const val REFERENCE_AUDIO_FILE = "reference.wav"
        private const val MAX_META_BYTES = 128 * 1024
        private const val MAX_NPY_BYTES = 128 * 1024 * 1024
        private const val MAX_NPY_HEADER = 64 * 1024
        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = false
        }
    }
}

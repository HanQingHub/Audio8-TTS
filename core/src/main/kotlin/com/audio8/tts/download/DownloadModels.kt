package com.audio8.tts.download

import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Lifecycle of one [ModelDownloadManager]. */
enum class DownloadStatus { Idle, Running, Paused, WaitingForWifi, Verifying, Completed, Failed, Cancelled }

/** Machine-readable error categories surfaced in [DownloadError.code]. */
enum class DownloadErrorCode {
    Network,
    Timeout,
    HttpError,
    RangeNotSupported,
    ProtocolError,
    ChecksumMismatch,
    SizeMismatch,
    InsufficientStorage,
    WifiRequired,
    NoAvailableSource,
    StorageError,
    Unexpected,
}

/** A human-readable, structured error. [requiredBytes]/[availableBytes] are set for storage errors. */
data class DownloadError(
    val code: DownloadErrorCode,
    val message: String,
    val sourceId: String? = null,
    val filePath: String? = null,
    val httpStatus: Int? = null,
    val requiredBytes: Long? = null,
    val availableBytes: Long? = null,
)

/** Result of one network attempt against one source. */
enum class AttemptOutcome { Success, HttpError, RetryableHttp, NetworkError, Timeout, InvalidResponse, RangeError, ChecksumMismatch, SizeMismatch, Skipped }

/** One entry in the bounded attempt log (newest last). */
data class SourceAttempt(
    val sequence: Long,
    val timestampMillis: Long,
    val filePath: String,
    val sourceId: String,
    val rangeStart: Long,
    val rangeEnd: Long,
    val outcome: AttemptOutcome,
    val httpStatus: Int? = null,
    val bytesTransferred: Long = 0,
    val message: String? = null,
)

/** Rolling health information for a configured source. */
data class SourceHealth(
    val sourceId: String,
    val attempts: Int = 0,
    val successes: Int = 0,
    val consecutiveFailures: Int = 0,
    val healthy: Boolean = true,
    val lastError: String? = null,
    val cooldownUntilMillis: Long = 0L,
)

/**
 * Immutable snapshot emitted through [ModelDownloadManager.progress].
 *
 * [downloadedBytes] counts durable bytes on disk: verified installed files plus bytes already
 * flushed into `.partial` part files. [etaSeconds] is null while the speed is unknown or the
 * download is not running.
 */
data class DownloadProgress(
    val packageId: String,
    val status: DownloadStatus = DownloadStatus.Idle,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    val etaSeconds: Long? = null,
    val currentFile: String? = null,
    val currentFileBytes: Long = 0,
    val currentFileTotal: Long = 0,
    val currentSourceId: String? = null,
    val currentSourceLabel: String? = null,
    val filesCompleted: Int = 0,
    val filesTotal: Int = 0,
    val error: DownloadError? = null,
    val health: List<SourceHealth> = emptyList(),
    val attempts: List<SourceAttempt> = emptyList(),
    val sourceOrder: List<String> = emptyList(),
    val disabledSources: Set<String> = emptySet(),
    val wifiOnly: Boolean = false,
) {
    val fraction: Float
        get() = if (totalBytes <= 0) 0f else (downloadedBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()

    val remainingBytes: Long get() = (totalBytes - downloadedBytes).coerceAtLeast(0)
}

/** Tunables for [ModelDownloadManager]; defaults are the production values. */
data class DownloadConfig(
    val partSizeBytes: Long = DEFAULT_PART_SIZE_BYTES,
    val safetyMarginBytes: Long = DEFAULT_SAFETY_MARGIN_BYTES,
    val retryDelayMillis: Long = 500,
    val unhealthyCooldownMillis: Long = 30_000,
    val emitIntervalMillis: Long = 150,
    val bufferSizeBytes: Int = 64 * 1024,
    val speedWindowMillis: Long = 5_000,
    val maxAttemptLogEntries: Int = 200,
    val wifiPollMillis: Long = 500,
) {
    init {
        require(partSizeBytes > 0) { "partSizeBytes 必须 > 0" }
        require(safetyMarginBytes >= 0) { "safetyMarginBytes 不能为负" }
        require(retryDelayMillis >= 0) { "retryDelayMillis 不能为负" }
        require(unhealthyCooldownMillis >= 0) { "unhealthyCooldownMillis 不能为负" }
        require(emitIntervalMillis >= 0) { "emitIntervalMillis 不能为负" }
        require(bufferSizeBytes > 0) { "bufferSizeBytes 必须 > 0" }
        require(speedWindowMillis > 0) { "speedWindowMillis 必须 > 0" }
        require(maxAttemptLogEntries > 0) { "maxAttemptLogEntries 必须 > 0" }
        require(wifiPollMillis > 0) { "wifiPollMillis 必须 > 0" }
    }

    companion object {
        const val DEFAULT_PART_SIZE_BYTES: Long = 8L * 1024 * 1024
        const val DEFAULT_SAFETY_MARGIN_BYTES: Long = 64L * 1024 * 1024
    }
}

/**
 * Platform network state abstraction. The Android app implements it with ConnectivityManager
 * (Wi-Fi transport + NET_CAPABILITY_INTERNET); the core module only depends on this interface.
 */
interface NetworkPolicy {
    fun isWifiConnected(): Boolean
    fun isAnyNetworkConnected(): Boolean
}

/** Free-space probe; defaults to [File.usableSpace] on the nearest existing ancestor. */
fun interface StorageSpaceProvider {
    fun availableBytes(dir: File): Long

    companion object {
        val FILE_USABLE_SPACE: StorageSpaceProvider = StorageSpaceProvider { dir ->
            var cursor: File? = dir.absoluteFile
            while (cursor != null && !cursor.exists()) cursor = cursor.parentFile
            cursor?.usableSpace ?: 0L
        }
    }
}

enum class FileStatus { Ok, Missing, SizeMismatch, ChecksumMismatch, Unreadable }

/** Per-file result of [ModelDownloadManager.verifyInstalled]. */
data class FileVerification(
    val path: String,
    val status: FileStatus,
    val expectedSize: Long,
    val actualSize: Long?,
    val expectedSha256: String,
    val actualSha256: String?,
    val message: String? = null,
) {
    val ok: Boolean get() = status == FileStatus.Ok
}

/** Result of [ModelDownloadManager.verifyInstalled]; [missing] and [corrupted] are relative paths. */
data class VerificationReport(
    val packageId: String,
    val files: List<FileVerification>,
) {
    val ok: Boolean get() = files.all { it.ok }
    val missing: List<String> get() = files.filter { it.status == FileStatus.Missing }.map { it.path }
    /** Invalid files: missing, size mismatch, checksum mismatch or unreadable, in manifest order (superset of [missing]). */
    val corrupted: List<String> get() = files.filter { !it.ok }.map { it.path }
    /** All files that need (re)downloading: equivalent to [corrupted], in manifest order. */
    val needsDownload: List<String> get() = files.filter { !it.ok }.map { it.path }
    val verifiedBytes: Long get() = files.filter { it.ok }.sumOf { it.expectedSize }
    val totalBytes: Long get() = files.sumOf { it.expectedSize }
    val badFiles: List<FileVerification> get() = files.filter { !it.ok }
}

/** Small hashing helpers shared by the downloader and callers that verify bundled assets. */
object ModelHashing {
    private val HEX = "0123456789abcdef".toCharArray()

    fun hex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(out)
    }

    fun sha256Hex(file: File): String = file.inputStream().use { sha256Hex(it) }

    fun sha256Hex(input: java.io.InputStream): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) digest.update(buffer, 0, n)
        }
        return hex(digest.digest())
    }
}

/** Convenience: [ModelDownloadManager.progress] typed as a read-only flow. */
typealias DownloadProgressFlow = StateFlow<DownloadProgress>

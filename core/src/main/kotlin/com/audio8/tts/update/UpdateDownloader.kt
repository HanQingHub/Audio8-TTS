package com.audio8.tts.update

import com.audio8.tts.download.HttpTransport
import com.audio8.tts.download.HttpTransportResponse
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Abort bridge for one running download: [abort] closes the active HTTP response from the
 * controlling thread so a blocked socket read wakes up immediately instead of waiting for the
 * next chunk (cooperative [isCancelled] is still checked between reads).
 */
class UpdateDownloadHandle {
    @Volatile
    private var current: HttpTransportResponse? = null

    @Volatile
    private var aborted: Boolean = false

    fun attach(response: HttpTransportResponse) {
        current = response
        if (aborted) runCatching { response.close() }
    }

    fun detach(response: HttpTransportResponse) {
        if (current === response) current = null
    }

    fun abort() {
        aborted = true
        runCatching { current?.close() }
    }

    val isAborted: Boolean get() = aborted
}

/**
 * Downloads the release APK with HTTP Range resume, reports byte progress, and verifies size
 * and SHA-256 (the GitHub asset digest) before handing the file to the system installer.
 * Blocking; call from an IO dispatcher. Cancellation is cooperative through [isCancelled],
 * and [handle] lets another thread abort a blocked read immediately.
 */
class UpdateDownloader(
    private val transport: HttpTransport,
    private val dir: File,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {
    fun apkFile(release: UpdateRelease): File = File(dir, safeName(release.apkName))

    fun partFile(release: UpdateRelease): File = File(dir, safeName(release.apkName) + ".part")

    fun download(
        release: UpdateRelease,
        isCancelled: () -> Boolean = { false },
        handle: UpdateDownloadHandle? = null,
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
    ): File {
        ensureDir()
        val target = apkFile(release)
        val part = partFile(release)
        // An already verified package is reused without touching the network.
        if (target.isFile && verifyFile(target, release)) {
            onProgress(target.length(), target.length())
            return target
        }
        if (target.isFile) target.delete()

        val existing = if (part.isFile) part.length().coerceAtLeast(0L) else 0L
        val headers = mutableMapOf("Accept" to "application/octet-stream", "User-Agent" to userAgent)
        if (existing > 0L) headers["Range"] = "bytes=$existing-"

        val response = try {
            transport.get(release.apkUrl, headers)
        } catch (e: Exception) {
            throw UpdateException("无法下载更新包：${e.message ?: e.javaClass.simpleName}", e)
        }
        handle?.attach(response)

        var downloaded = 0L
        var total: Long? = release.sizeBytes
        try {
            response.use { r ->
                val out: FileOutputStream
                val startAt: Long
                when {
                    r.code == 206 && existing > 0L -> {
                        val range = parseContentRange(r.contentRange)
                        if (range == null || range.first != existing) {
                            part.delete()
                            throw UpdateException("更新服务续传响应异常，请重试")
                        }
                        total = range.total ?: release.sizeBytes ?: r.contentLength?.let { existing + it }
                        out = FileOutputStream(part, true)
                        startAt = existing
                    }
                    r.code == 200 -> {
                        // Server ignored Range (or this is a fresh download): start over from zero.
                        total = r.contentLength ?: release.sizeBytes
                        out = FileOutputStream(part, false)
                        startAt = 0L
                    }
                    r.code == 416 -> {
                        part.delete()
                        throw UpdateException("续传已失效，请重新下载")
                    }
                    else -> throw UpdateException("下载更新包失败（HTTP ${r.code}）")
                }
                out.use { o ->
                    var cur = startAt
                    onProgress(cur, total)
                    val buf = ByteArray(BUFFER_SIZE)
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) throw UpdateCancelledException()
                        val n = r.input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        o.write(buf, 0, n)
                        cur += n
                        val t = System.currentTimeMillis()
                        if (t - lastReport >= PROGRESS_INTERVAL_MS) {
                            lastReport = t
                            onProgress(cur, total)
                        }
                    }
                    o.flush()
                    downloaded = cur
                }
            }
        } catch (e: IOException) {
            // A closed socket is how abort() wakes a blocked read: report cancellation, not failure.
            if (isCancelled() || handle?.isAborted == true) throw UpdateCancelledException()
            throw UpdateException("下载更新包中断：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            handle?.detach(response)
        }

        if (release.sizeBytes != null && downloaded != release.sizeBytes) {
            // Keep the .part so a retry can resume instead of starting over.
            throw UpdateException("安装包大小不匹配（期望 ${release.sizeBytes} 字节，实际 $downloaded 字节）")
        }
        if (!part.renameTo(target)) {
            try {
                part.copyTo(target, overwrite = true)
            } finally {
                part.delete()
            }
        }
        if (release.sha256 != null && !verifyFile(target, release)) {
            target.delete()
            throw UpdateException("安装包 SHA-256 校验失败，已删除损坏文件")
        }
        onProgress(downloaded, total)
        return target
    }

    fun verifyFile(file: File, release: UpdateRelease): Boolean =
        verifyFile(file, release.sizeBytes, release.sha256)

    fun verifyFile(file: File, sizeBytes: Long?, sha256: String?): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        if (sizeBytes != null && file.length() != sizeBytes) return false
        if (sha256 != null && !sha256Hex(file).equals(sha256, ignoreCase = true)) return false
        return true
    }

    fun deletePartial(release: UpdateRelease) {
        runCatching { partFile(release).delete() }
    }

    fun cleanup(release: UpdateRelease) {
        runCatching { apkFile(release).delete() }
        runCatching { partFile(release).delete() }
    }

    private fun safeName(name: String): String {
        val base = File(name).name
        return if (base.isBlank() || base == "." || base == "..") FALLBACK_NAME else base
    }

    private fun ensureDir() {
        if (dir.isDirectory) return
        if (!dir.mkdirs() && !dir.isDirectory) throw UpdateException("无法创建更新缓存目录")
    }

    private fun parseContentRange(header: String?): ContentRange? {
        val m = CONTENT_RANGE.find(header.orEmpty()) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val total = m.groupValues[3].toLongOrNull()
        return ContentRange(start, total)
    }

    private data class ContentRange(val first: Long, val total: Long?)

    companion object {
        const val DEFAULT_USER_AGENT = "Audio8TTS-Android-Updater"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 80L
        private const val FALLBACK_NAME = "update.apk"
        private val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)

        fun sha256Hex(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

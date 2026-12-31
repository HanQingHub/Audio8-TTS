package com.audio8.tts.download

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking

/** Test fixture: a real HTTP/1.1 origin server built on the JDK's [com.sun.net.httpserver.HttpServer]. */
internal class TestOrigin : Closeable {
    enum class Mode { NORMAL, IGNORE_RANGE, CR_PLUS_200, NO_CONTENT_RANGE, WRONG_CONTENT_RANGE, WRONG_TOTAL, THROTTLED_429, UNAVAILABLE_503, SERVER_ERROR_500, NOT_FOUND, TRICKLE }

    class Asset(val bytes: ByteArray, val sha256: String)

    private val files = ConcurrentHashMap<String, Asset>()
    private val modes = ConcurrentHashMap<String, Mode>()
    private val scripted = ConcurrentHashMap<String, ArrayDeque<Pair<Int, String?>>>()
    val requests = CopyOnWriteArrayList<RequestLog>()
    val bytesServed = AtomicLong()
    val openResponses = AtomicInteger()
    private val executor = Executors.newCachedThreadPool { r -> Thread(r, "test-origin").apply { isDaemon = true } }
    private val server: com.sun.net.httpserver.HttpServer = com.sun.net.httpserver.HttpServer.create(
        java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0,
    )
    val port: Int = server.address.port
    val baseUrl: String = "http://127.0.0.1:$port"

    data class RequestLog(val path: String, val range: String?, val userAgent: String?, val status: Int)

    init {
        server.executor = executor
        server.createContext("/") { ex -> handle(ex) }
        server.start()
    }

    fun put(path: String, bytes: ByteArray, mode: Mode = Mode.NORMAL) {
        files[path] = Asset(bytes, sha256Hex(bytes))
        modes[path] = mode
    }

    fun setMode(path: String, mode: Mode) {
        modes[path] = mode
    }

    /** Enqueue one-shot (status, optional body) responses served before normal behaviour. */
    fun script(path: String, vararg responses: Pair<Int, String?>) {
        scripted[path] = ArrayDeque(responses.toList())
    }

    fun requestsFor(path: String): List<RequestLog> = requests.filter { it.path == path }

    private fun handle(ex: com.sun.net.httpserver.HttpExchange) {
        val path = ex.requestURI.path.removePrefix("/").let { java.net.URLDecoder.decode(it, "UTF-8") }
        val rangeHeader = ex.requestHeaders.getFirst("Range")
        val ua = ex.requestHeaders.getFirst("User-Agent")
        var status = 200
        try {
            val asset = files[path]
            if (asset == null) {
                status = 404
                ex.sendResponseHeaders(404, -1)
                return
            }
            val once = synchronized(scripted) { scripted[path]?.removeFirstOrNull() }
            if (once != null) {
                status = once.first
                val body = once.second?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                ex.responseHeaders.add("Content-Type", "text/plain")
                if (body.isEmpty()) ex.sendResponseHeaders(status, -1) else {
                    ex.sendResponseHeaders(status, body.size.toLong())
                    ex.responseBody.write(body)
                }
                return
            }
            val mode = modes[path] ?: Mode.NORMAL
            val data = asset.bytes
            val total = data.size.toLong()
            when (mode) {
                Mode.THROTTLED_429 -> { status = 429; ex.sendResponseHeaders(429, -1); return }
                Mode.UNAVAILABLE_503 -> { status = 503; ex.sendResponseHeaders(503, -1); return }
                Mode.SERVER_ERROR_500 -> { status = 500; ex.sendResponseHeaders(500, -1); return }
                Mode.NOT_FOUND -> { status = 404; ex.sendResponseHeaders(404, -1); return }
                else -> {}
            }
            val range = parseRange(rangeHeader)
            if (mode == Mode.NO_CONTENT_RANGE && range != null && range.first < total) {
                status = 206
                val last = minOf(range.second ?: (total - 1), total - 1)
                val len = last - range.first + 1
                ex.responseHeaders.add("Content-Type", "application/octet-stream")
                ex.sendResponseHeaders(206, len)
                serveSlice(ex, data, range.first, len.toInt(), mode)
                return
            }
            if (mode == Mode.WRONG_CONTENT_RANGE && range != null) {
                status = 206
                val start = range.first
                val last = minOf(range.second ?: (total - 1), total - 1)
                val len = last - start + 1
                ex.responseHeaders.add("Content-Range", "bytes ${start + 1}-$last/$total")
                ex.sendResponseHeaders(206, len)
                serveSlice(ex, data, start, len.toInt(), mode)
                return
            }
            if (mode == Mode.WRONG_TOTAL && range != null) {
                status = 206
                val start = range.first
                val last = minOf(range.second ?: (total - 1), total - 1)
                val len = last - start + 1
                ex.responseHeaders.add("Content-Range", "bytes $start-$last/${total + 7}")
                ex.sendResponseHeaders(206, len)
                serveSlice(ex, data, start, len.toInt(), mode)
                return
            }
            if (range == null || mode == Mode.IGNORE_RANGE || range.first >= total) {
                if (range != null && mode != Mode.IGNORE_RANGE && range.first >= total) {
                    status = 416
                    ex.responseHeaders.add("Content-Range", "bytes */$total")
                    ex.sendResponseHeaders(416, -1)
                    return
                }
                status = 200
                ex.responseHeaders.add("Content-Type", "application/octet-stream")
                ex.sendResponseHeaders(200, total)
                serveSlice(ex, data, 0L, total.toInt(), mode)
                return
            }
            val start = range.first
            val last = minOf(range.second ?: (total - 1), total - 1)
            val len = last - start + 1
            if (mode == Mode.CR_PLUS_200) {
                status = 200
                ex.responseHeaders.add("Content-Range", "bytes $start-$last/$total")
                ex.sendResponseHeaders(200, len)
            } else {
                status = 206
                ex.responseHeaders.add("Content-Range", "bytes $start-$last/$total")
                ex.sendResponseHeaders(206, len)
            }
            serveSlice(ex, data, start, len.toInt(), mode)
        } catch (_: IOException) {
            // Client aborted the connection (expected in pause/cancel tests).
        } finally {
            try {
                ex.close()
            } catch (_: Exception) {
            }
            requests.add(RequestLog(path, rangeHeader, ua, status))
        }
    }

    private fun serveSlice(ex: com.sun.net.httpserver.HttpExchange, data: ByteArray, offset: Long, len: Int, mode: Mode) {
        val out = ex.responseBody
        openResponses.incrementAndGet()
        try {
            if (mode == Mode.TRICKLE) {
                // Emit 256 bytes at a time with pauses so pause/cancel can be observed mid-part.
                var sent = 0
                while (sent < len) {
                    val n = minOf(64, len - sent)
                    out.write(data, offset.toInt() + sent, n)
                    out.flush()
                    sent += n
                    bytesServed.addAndGet(n.toLong())
                    Thread.sleep(15)
                }
            } else {
                out.write(data, offset.toInt(), len)
                out.flush()
                bytesServed.addAndGet(len.toLong())
            }
        } finally {
            openResponses.decrementAndGet()
        }
    }

    override fun close() {
        try {
            server.stop(0)
        } catch (_: Exception) {
        }
        executor.shutdownNow()
    }

    private fun parseRange(h: String?): Pair<Long, Long?>? {
        if (h == null) return null
        val m = Regex("^bytes=(\\d+)-(\\d*)$").matchEntire(h.trim()) ?: return null
        val s = m.groupValues[1].toLong()
        val e = m.groupValues[2].toLongOrNull()
        return s to e
    }

    companion object {
        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun pattern(size: Int, seed: Int = 0): ByteArray = ByteArray(size) { i -> ((i * 31 + seed * 17 + (i shr 8)) and 0xFF).toByte() }
    }
}

internal fun sha256HexFile(f: java.io.File): String = ModelHashing.sha256Hex(f)

internal fun tempDir(prefix: String = "audio8dl"): java.io.File =
    Files.createTempDirectory(prefix).toFile().also { it.deleteOnExit() }

/**
 * Builds a one-package catalog for tests. Source templates point at the local [TestOrigin]:
 *   /{revision}/{path} style is simulated with `{repo}/{revision}/{path}` where repo is the source id.
 */
internal fun testCatalog(
    originBase: String,
    files: List<ModelFile>,
    sourceIds: List<String> = listOf("modelscope", "hf-mirror", "huggingface"),
    order: List<String> = sourceIds,
    repo: String = "repo",
): ModelCatalog {
    val sources = sourceIds.map { id ->
        MirrorSource(id = id, label = "源-$id", urlTemplate = "$originBase/$id/{revision}/{path}", domestic = id != "huggingface", repo = repo, revision = "")
    }
    val pkg = ModelPackage(id = "0.6B", displayName = "测试包", totalBytes = files.sumOf { it.size }, files = files, sources = sources)
    val doc = ModelCatalogDocument(schemaVersion = 1, defaultSourceOrder = order, packages = listOf(pkg))
    return ModelCatalog.fromDocument(doc)
}

internal fun testFile(path: String, bytes: ByteArray, sourceIds: List<String> = listOf("modelscope", "hf-mirror", "huggingface"), rev: String = "r1"): ModelFile =
    ModelFile(path = path, size = bytes.size.toLong(), sha256 = TestOrigin.sha256Hex(bytes), sourceRevisions = sourceIds.associateWith { "$rev-$it" })

internal fun fastConfig(partSize: Long = 1024, margin: Long = 0): DownloadConfig = DownloadConfig(
    partSizeBytes = partSize,
    safetyMarginBytes = margin,
    retryDelayMillis = 20,
    unhealthyCooldownMillis = 60_000,
    emitIntervalMillis = 0,
    bufferSizeBytes = 4096,
    speedWindowMillis = 5_000,
    wifiPollMillis = 20,
)

/** Polls [cond] until true or [timeoutMs] elapses. */
internal fun awaitTrue(timeoutMs: Long = 15_000, message: String = "condition", cond: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (cond()) return
        Thread.sleep(5)
    }
    if (!cond()) throw AssertionError("Timed out waiting for: $message")
}

internal fun waitTerminal(mgr: ModelDownloadManager, timeoutMs: Long = 20_000): DownloadProgress {
    // A previous run's terminal snapshot (e.g. Paused/Cancelled) may still be visible right after resume();
    // Completed and Failed are final for the job, so prefer them once they appear.
    awaitTrue(timeoutMs, "terminal status, last=${mgr.progress.value}") {
        val st = mgr.progress.value.status
        st == DownloadStatus.Completed || st == DownloadStatus.Failed
    }
    return mgr.progress.value
}

internal val TERMINAL = setOf(DownloadStatus.Completed, DownloadStatus.Failed, DownloadStatus.Paused, DownloadStatus.Cancelled)

internal fun runBlockingDownload(block: suspend () -> Unit) = runBlocking { block() }

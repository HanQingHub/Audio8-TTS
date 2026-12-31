package com.audio8.tts.download

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One HTTP response as seen by the download engine. The body stream is opened lazily. */
class HttpTransportResponse(
    val code: Int,
    val contentLength: Long?,
    val contentRange: String?,
    val finalUrl: String,
    private val stream: InputStream,
    private val closer: () -> Unit,
) : AutoCloseable {
    val input: InputStream get() = stream
    override fun close() {
        try {
            stream.close()
        } catch (_: IOException) {
        }
        try {
            closer()
        } catch (_: Exception) {
        }
    }
}

/** Transport abstraction: production uses [HttpUrlConnectionTransport]; tests may inject a fake. */
interface HttpTransport {
    /**
     * Blocking GET of [url]. Implementations must return a response for every HTTP status
     * (including 4xx/5xx) and throw [IOException] on network failures.
     */
    @Throws(IOException::class)
    fun get(url: String, headers: Map<String, String>): HttpTransportResponse
}

/**
 * Default transport on `java.net.HttpURLConnection` (available on every Android API level and
 * on plain JVM). It only uses `java.net` APIs; the engine drives it from an IO dispatcher and
 * [AbortHandle] disconnects the connection from the controlling thread to stop a blocked
 * connect or body read.
 */
class HttpUrlConnectionTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val userAgent: String = DEFAULT_USER_AGENT,
) : HttpTransport {

    init {
        require(connectTimeoutMs > 0) { "connectTimeoutMs 必须 > 0" }
        require(readTimeoutMs > 0) { "readTimeoutMs 必须 > 0" }
    }

    override fun get(url: String, headers: Map<String, String>): HttpTransportResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            configure(conn, headers)
            val code = conn.responseCode
            return responseOf(conn, code)
        } catch (e: Exception) {
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
            throw if (e is IOException) e else IOException(e.message, e)
        }
    }

    internal fun configure(conn: HttpURLConnection, headers: Map<String, String>) {
        conn.requestMethod = "GET"
        conn.instanceFollowRedirects = true
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept-Encoding", "identity")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
    }

    internal fun responseOf(conn: HttpURLConnection, code: Int): HttpTransportResponse {
        val stream: InputStream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: ByteArrayInputStream(ByteArray(0)))
        val length = conn.contentLengthLong.takeIf { it >= 0 }
        return HttpTransportResponse(
            code = code,
            contentLength = length,
            contentRange = conn.getHeaderField("Content-Range"),
            finalUrl = conn.url.toString(),
            stream = stream,
            closer = { conn.disconnect() },
        )
    }

    companion object {
        const val DEFAULT_USER_AGENT = "Audio8TTS/1.0 (Android; model-downloader)"
    }
}

/** A response whose body read can be aborted from another thread via [abort]. */
internal interface AbortableResponse : AutoCloseable {
    val code: Int
    val contentLength: Long?
    val contentRange: String?
    val input: InputStream
    fun abort()
}

/** Wraps a connection before its status line arrives so an abort can interrupt connect/read. */
private class RealAbortableResponse(private val conn: HttpURLConnection) : AbortableResponse {
    @Volatile
    var response: HttpTransportResponse? = null

    override val code: Int get() = response?.code ?: -1
    override val contentLength: Long? get() = response?.contentLength
    override val contentRange: String? get() = response?.contentRange
    override val input: InputStream
        get() = response?.input ?: throw IOException("HTTP 响应尚未就绪")
    override fun abort() {
        try {
            conn.disconnect()
        } catch (_: Exception) {
        }
        try {
            response?.close()
        } catch (_: Exception) {
        }
    }
    override fun close() {
        try {
            response?.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * Coroutine-facing transport used by the engine. [open] suspends until response headers arrive;
 * [AbortHandle] is attached to the underlying connection as early as possible so `pause()` /
 * `cancel()` can disconnect it from another thread.
 */
internal interface CancellableTransport {
    suspend fun open(url: String, headers: Map<String, String>, handle: AbortHandle): AbortableResponse
}

internal class DefaultCancellableTransport(private val transport: HttpTransport) : CancellableTransport {
    override suspend fun open(url: String, headers: Map<String, String>, handle: AbortHandle): AbortableResponse {
        if (transport is HttpUrlConnectionTransport) {
            return withContext(Dispatchers.IO) {
                val conn = URL(url).openConnection() as HttpURLConnection
                val wrapper = RealAbortableResponse(conn)
                try {
                    transport.configure(conn, headers)
                } catch (e: Exception) {
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                    throw if (e is IOException) e else IOException(e.message, e)
                }
                handle.attach(wrapper)
                try {
                    val code = conn.responseCode
                    wrapper.response = transport.responseOf(conn, code)
                    wrapper
                } catch (e: Exception) {
                    try {
                        conn.disconnect()
                    } catch (_: Exception) {
                    }
                    throw if (e is IOException) e else IOException(e.message, e)
                }
            }
        }
        // Injected transport (tests / custom). Header retrieval is blocking; run on IO.
        val resp = withContext(Dispatchers.IO) { transport.get(url, headers) }
        val wrapped = object : AbortableResponse {
            override val code: Int get() = resp.code
            override val contentLength: Long? get() = resp.contentLength
            override val contentRange: String? get() = resp.contentRange
            override val input: InputStream get() = resp.input
            override fun abort() = resp.close()
            override fun close() = resp.close()
        }
        handle.attach(wrapped)
        return wrapped
    }
}

/** Thread-safe bridge letting control methods abort the response currently being opened/read. */
internal class AbortHandle {
    @Volatile
    private var current: AbortableResponse? = null

    @Volatile
    private var aborted: Boolean = false

    fun reset() {
        aborted = false
        current = null
    }

    fun attach(response: AbortableResponse) {
        current = response
        if (aborted) {
            try {
                response.abort()
            } catch (_: Exception) {
            }
        }
    }

    fun detach(response: AbortableResponse) {
        if (current === response) current = null
    }

    fun abort() {
        aborted = true
        try {
            current?.abort()
        } catch (_: Exception) {
        }
    }
}

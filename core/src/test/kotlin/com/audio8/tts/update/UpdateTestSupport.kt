package com.audio8.tts.update

import com.audio8.tts.download.HttpTransport
import com.audio8.tts.download.HttpTransportResponse
import java.io.ByteArrayInputStream

internal class FakeTransport(
    private val handler: (url: String, headers: Map<String, String>) -> HttpTransportResponse,
) : HttpTransport {
    data class Request(val url: String, val headers: Map<String, String>)

    val requests = mutableListOf<Request>()

    override fun get(url: String, headers: Map<String, String>): HttpTransportResponse {
        requests.add(Request(url, HashMap(headers)))
        return handler(url, headers)
    }

    companion object {
        fun json(body: String, code: Int = 200): HttpTransportResponse =
            respond(code = code, bytes = body.toByteArray(Charsets.UTF_8))

        fun respond(
            code: Int,
            bytes: ByteArray,
            contentRange: String? = null,
            lengthOverride: Long? = null,
            finalUrl: String = "https://objects.githubusercontent.com/asset",
        ): HttpTransportResponse = HttpTransportResponse(
            code = code,
            contentLength = lengthOverride ?: if (code in 200..299) bytes.size.toLong() else null,
            contentRange = contentRange,
            finalUrl = finalUrl,
            stream = ByteArrayInputStream(bytes),
            closer = {},
        )
    }
}

internal object Fixtures {
    fun releaseJson(
        tag: String = "v1.2.0",
        body: String? = "## 更新\n- 修复问题\n- 新增功能",
        apkName: String = "Audio8-TTS-1.2.0.apk",
        apkUrl: String = "https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/Audio8-TTS-1.2.0.apk",
        size: Long = 73_762_029L,
        digest: String? = "sha256:" + "a".repeat(64),
        publishedAt: String = "2026-12-31T14:20:10Z",
        extraAssets: List<String> = emptyList(),
    ): String {
        val digestField = if (digest != null) ""","digest":"$digest"""" else ""
        val apkAsset = """{"name":"$apkName","size":$size,"browser_download_url":"$apkUrl","content_type":"application/vnd.android.package-archive"$digestField}"""
        val assets = (extraAssets + apkAsset).joinToString(",")
        val bodyField = if (body != null) ""","body":${quote(body)}""" else ""
        return """{"tag_name":"$tag","name":"Release $tag","draft":false,"prerelease":false,"published_at":"$publishedAt"$bodyField,"assets":[$assets]}"""
    }

    fun quote(text: String): String = buildString {
        append('"')
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }
}

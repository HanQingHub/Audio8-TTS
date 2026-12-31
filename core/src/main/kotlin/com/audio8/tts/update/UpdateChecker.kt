package com.audio8.tts.update

import com.audio8.tts.download.HttpTransport
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Checks GitHub Releases for a newer build. Blocking; call from an IO dispatcher.
 * Mirrors PaperLens' updater check: one remote manifest fetch, semantic version compare,
 * and a timeout so a hanging network cannot stall the caller.
 */
class UpdateChecker(
    private val transport: HttpTransport,
    private val repo: String = DEFAULT_REPO,
    private val apiBase: String = DEFAULT_API_BASE,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {
    fun fetchLatest(currentVersion: String): UpdateCheckResult {
        val url = "${apiBase.trimEnd('/')}/repos/$repo/releases/latest"
        val headers = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to userAgent,
        )
        val response = try {
            transport.get(url, headers)
        } catch (e: Exception) {
            throw UpdateException("无法连接更新服务：${e.message ?: e.javaClass.simpleName}", e)
        }
        response.use { r ->
            val body = readBody(r.input, MAX_BODY_BYTES)
            when (r.code) {
                404 -> throw UpdateException("还没有可用的发布版本（HTTP 404）")
                403, 429 -> {
                    val detail = UpdateReleaseParser.parseApiError(body)
                    val suffix = if (detail != null) "：$detail" else ""
                    throw UpdateException("GitHub 更新服务访问受限（HTTP ${r.code}$suffix），请稍后重试")
                }
            }
            if (r.code !in 200..299) throw UpdateException("更新服务返回错误（HTTP ${r.code}）")
            val release = UpdateReleaseParser.parseGitHubRelease(body)
            return if (UpdateVersion.isNewer(release.version, currentVersion)) {
                UpdateCheckResult.Available(release)
            } else {
                UpdateCheckResult.UpToDate
            }
        }
    }

    private fun readBody(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw UpdateException("更新信息响应过大")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val DEFAULT_REPO = "HanQingHub/Audio8-TTS"
        const val DEFAULT_API_BASE = "https://api.github.com"
        const val DEFAULT_USER_AGENT = "Audio8TTS-Android-Updater"
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    }
}

package com.audio8.tts.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Parses the GitHub Releases "latest" payload into an [UpdateRelease]. */
object UpdateReleaseParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun parseGitHubRelease(body: String): UpdateRelease {
        val root = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            throw UpdateException("更新信息解析失败：响应不是合法 JSON", e)
        }
        val obj = root as? JsonObject ?: throw UpdateException("更新信息解析失败：响应结构异常")

        val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val version = UpdateVersion.normalizeTag(tag)
            ?: throw UpdateException("发布标签无法识别：${tag.ifEmpty { "（空）" }}")

        val assets = (obj["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val apk = assets.firstOrNull { asset ->
            val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.endsWith(".apk", ignoreCase = true)
        } ?: throw UpdateException("v$version 的发布中没有 APK 安装包")

        val apkName = apk["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!isSafeFileName(apkName)) throw UpdateException("安装包文件名无效：$apkName")

        val apkUrl = apk["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!apkUrl.startsWith("https://")) throw UpdateException("安装包下载地址无效")

        val size = apk["size"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L }
        val digest = apk["digest"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val sha256 = digest?.removePrefix("sha256:")?.takeIf { SHA256.matches(it) }

        val notes = obj["body"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val publishedAt = obj["published_at"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        return UpdateRelease(
            version = version,
            notes = notes,
            publishedAt = publishedAt,
            apkName = apkName,
            apkUrl = apkUrl,
            sizeBytes = size,
            sha256 = sha256,
        )
    }

    /** Extracts the human message from a GitHub error payload (`{"message": "..."}`), if present. */
    fun parseApiError(body: String): String? = runCatching {
        val obj = json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
        obj["message"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun isSafeFileName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && !name.contains('/') && !name.contains('\\')
}

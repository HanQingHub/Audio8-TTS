package com.audio8.tts.update

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Metadata of a downloaded-but-not-yet-installed update, persisted across launches. */
@Serializable
data class PendingUpdate(
    val version: String,
    val notes: String? = null,
    val publishedAt: String? = null,
    val apkName: String,
    val apkUrl: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
) {
    fun toRelease(): UpdateRelease = UpdateRelease(
        version = version,
        notes = notes,
        publishedAt = publishedAt,
        apkName = apkName,
        apkUrl = apkUrl,
        sizeBytes = sizeBytes,
        sha256 = sha256,
    )
}

/** Small JSON sidecar (`update/pending.json`) next to the cached APK; corrupt files read as null. */
class PendingUpdateStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun load(): PendingUpdate? {
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<PendingUpdate>(file.readText()) }.getOrNull()
    }

    fun save(pending: PendingUpdate) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(pending))
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun clear() {
        runCatching { file.delete() }
    }

    fun file(): File = file
}

package com.audio8.tts.data

import com.audio8.tts.ui.Audio8Language
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.HistoryEntry
import com.audio8.tts.ui.HistoryStatus
import com.audio8.tts.ui.SynthesisMetricsInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Persistent synthesis history. Metadata lives in `history.json`; generated WAV files live in
 * `audio/<id>.wav`. Failed / cancelled attempts are recorded with status + error and no audio file.
 */
class HistoryStore(private val rootDir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val indexFile: File get() = File(rootDir, "history.json")
    val audioDir: File get() = File(rootDir, "audio")
    private val lock = Any()

    @Serializable
    private data class Dto(
        val id: String,
        val createdAtEpochMs: Long,
        val text: String,
        val model: String,
        val quantization: String = "",
        val voiceId: String? = null,
        val voiceName: String = "",
        val audioFile: String? = null,
        val durationMs: Long = 0L,
        val sampleRate: Int = 44100,
        val status: String = "COMPLETED",
        val metrics: MetricsDto? = null,
        val error: String? = null,
        val language: String? = null,
    )

    @Serializable
    private data class MetricsDto(
        val coldStartMs: Long = 0L,
        val loadMs: Long = 0L,
        val firstAudioMs: Long = 0L,
        val totalMs: Long = 0L,
        val rtf: Double = 0.0,
        val peakMemoryBytes: Long = 0L,
        val framesGenerated: Int = 0,
    )

    fun load(): List<HistoryEntry> = synchronized(lock) {
        if (!indexFile.isFile) return emptyList()
        val text = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val list = runCatching { json.decodeFromString(ListSerializer(Dto.serializer()), text) }.getOrNull()
            ?: return emptyList()
        list.mapNotNull { dto ->
            runCatching {
                HistoryEntry(
                    id = dto.id,
                    createdAtEpochMs = dto.createdAtEpochMs,
                    text = dto.text,
                    model = Audio8ModelId.entries.firstOrNull { it.name == dto.model } ?: return@runCatching null,
                    quantization = dto.quantization,
                    voiceId = dto.voiceId,
                    voiceName = dto.voiceName,
                    audioPath = dto.audioFile?.let { File(audioDir, it).absolutePath },
                    durationMs = dto.durationMs,
                    sampleRate = dto.sampleRate,
                    status = HistoryStatus.entries.firstOrNull { it.name == dto.status } ?: HistoryStatus.COMPLETED,
                    metrics = dto.metrics?.let {
                        SynthesisMetricsInfo(it.coldStartMs, it.loadMs, it.firstAudioMs, it.totalMs, it.rtf, it.peakMemoryBytes, it.framesGenerated)
                    },
                    error = dto.error,
                    language = dto.language?.let { code -> Audio8Language.entries.firstOrNull { it.code == code } },
                )
            }.getOrNull()
        }.sortedByDescending { it.createdAtEpochMs }
    }

    suspend fun save(entries: List<HistoryEntry>) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            runCatching {
                rootDir.mkdirs()
                val dtos = entries.map { e ->
                    Dto(
                        id = e.id,
                        createdAtEpochMs = e.createdAtEpochMs,
                        text = e.text,
                        model = e.model.name,
                        quantization = e.quantization,
                        voiceId = e.voiceId,
                        voiceName = e.voiceName,
                        audioFile = e.audioPath?.let { File(it).name },
                        durationMs = e.durationMs,
                        sampleRate = e.sampleRate,
                        status = e.status.name,
                        metrics = e.metrics?.let { MetricsDto(it.coldStartMs, it.loadMs, it.firstAudioMs, it.totalMs, it.rtf, it.peakMemoryBytes, it.framesGenerated) },
                        error = e.error,
                        language = e.language?.code,
                    )
                }
                val tmp = File(rootDir, "history.json.tmp")
                tmp.writeText(json.encodeToString(ListSerializer(Dto.serializer()), dtos), Charsets.UTF_8)
                if (indexFile.exists()) indexFile.delete()
                if (!tmp.renameTo(indexFile)) {
                    indexFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    fun deleteAudio(entry: HistoryEntry) {
        val p = entry.audioPath ?: return
        runCatching { File(p).delete() }
    }

    fun clearAudio(entries: List<HistoryEntry>) {
        entries.forEach { deleteAudio(it) }
        runCatching { audioDir.listFiles()?.forEach { it.delete() } }
    }

    fun totalBytes(): Long {
        val index = indexFile.length()
        val audio = audioDir.listFiles()?.sumOf { it.length() } ?: 0L
        return index + audio
    }
}

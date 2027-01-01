package com.audio8.tts.ui

import com.audio8.tts.audio.ReferenceQuality
import com.audio8.tts.audio.TonePreset
import com.audio8.tts.update.UpdatePolicy

/**
 * Audio8 UI contract — the only surface the controller needs to drive the Compose layer.
 *
 * Design rules:
 *  - [Audio8Root] is a pure function of [Audio8UiState] + [Audio8Actions]. It never touches engine,
 *    storage, audio players, network or permissions directly; every side effect is a callback.
 *  - The UI never fabricates progress, voices, synthesis results or downloads. Empty state renders
 *    honest empty / idle visuals. Default values below are only the initial "nothing happened yet" state.
 *  - All durations are milliseconds unless the field name says otherwise; all sizes are bytes;
 *    fractions are in 0f..1f. Timestamps are epoch milliseconds (wall clock).
 *
 * Typical controller wiring:
 *    Audio8Root(state = viewModel.uiState.collectAsStateWithLifecycle().value, actions = viewModel.actions)
 */

// ---------------------------------------------------------------------------------------------
// Navigation, theme, appearance
// ---------------------------------------------------------------------------------------------

/** Bottom-level destinations. [ADVANCED] is intentionally not a tab; it is an unlocked overlay. */
enum class Audio8Tab(val label: String) {
    STUDIO("合成"),
    VOICES("音色"),
    CLONE("克隆"),
    MODELS("模型"),
    HISTORY("历史"),
    SETTINGS("设置")
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** The two official checkpoints. [quantization] is the official precision of the model package. */
enum class Audio8ModelId(val shortName: String, val title: String, val quantization: String) {
    PREVIEW_0_1B("0.1B", "0.1B 轻量", "INT8"),
    PREVIEW_0_6B("0.6B", "0.6B 高质量", "INT4")
}

/** Eleven languages supported by both checkpoints. [code] is the model-side language code. */
enum class Audio8Language(val code: String, val label: String) {
    ZH("zh", "中文"),
    EN("en", "英语"),
    YUE("yue", "粤语"),
    JA("ja", "日语"),
    KO("ko", "韩语"),
    FR("fr", "法语"),
    DE("de", "德语"),
    ES("es", "西班牙语"),
    IT("it", "意大利语"),
    NL("nl", "荷兰语"),
    PL("pl", "波兰语");

    companion object {
        fun fromCode(code: String): Audio8Language = entries.firstOrNull { it.code == code } ?: ZH
    }
}

/** Runtime backend exposed in the advanced panel. NNAPI is experimental and gated by hardware support. */
enum class InferenceBackendOption(val label: String) { CPU("CPU"), NNAPI("NNAPI（实验性）") }

/** Quantization selection in the advanced panel. Explicit INT8/INT4 only matches the corresponding model. */
enum class QuantizationOption(val label: String) { AUTO("auto"), INT8("INT8"), INT4("INT4") }

// ---------------------------------------------------------------------------------------------
// Hardware, recommendation, benchmark
// ---------------------------------------------------------------------------------------------

/** Read-only hardware snapshot for the model manager. All fields nullable until detected. */
data class HardwareSnapshot(
    val isDetecting: Boolean = false,
    val detected: Boolean = false,
    val abi: String? = null,
    val androidRelease: String? = null,
    val sdkInt: Int? = null,
    val totalMemoryBytes: Long? = null,
    val availableMemoryBytes: Long? = null,
    val cpuCores: Int? = null,
    val cpuMaxFreqMhz: Int? = null,
    val cpuModel: String? = null,
    val gpu: String? = null,
    val nnapiAvailable: Boolean? = null,
    /** Extra explanation, e.g. why NNAPI cannot be used on this device. */
    val nnapiNote: String? = null,
    val availableStorageBytes: Long? = null,
    val totalStorageBytes: Long? = null,
    val error: String? = null
)

/**
 * Recommendation shown on the model manager. [estimatedSpeed] is a human readable estimate supplied by
 * the controller (e.g. "约 0.8× 实时" or a benchmark-derived range); the UI never invents one.
 */
data class ModelRecommendation(
    val model: Audio8ModelId,
    val quantization: String,
    val modelSizeBytes: Long? = null,
    val estimatedMemoryBytes: Long? = null,
    val estimatedSpeed: String? = null,
    val reasons: List<String> = emptyList(),
    /** Reasons for downgrading / choosing the lighter fallback. Empty when not a fallback. */
    val fallbackReasons: List<String> = emptyList(),
    val isFallback: Boolean = false
)

/** On-device benchmark state. [summary] is optional free text; numeric fields are shown when non-null. */
data class BenchmarkState(
    val isRunning: Boolean = false,
    val progress: Float? = null,
    val stage: String? = null,
    val summary: String? = null,
    val rtf: Double? = null,
    val framesPerSecond: Double? = null,
    val peakMemoryBytes: Long? = null,
    val measuredAtEpochMs: Long? = null,
    val error: String? = null
)

// ---------------------------------------------------------------------------------------------
// Models and downloads
// ---------------------------------------------------------------------------------------------

/** Lifecycle of the online 0.1B package (split download volumes + encoder). */
enum class LightModelStatus { NOT_DOWNLOADED, DOWNLOADING, PAUSED, VERIFYING, READY, LOADING, FAILED }

data class LightModelState(
    val status: LightModelStatus = LightModelStatus.NOT_DOWNLOADED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = Audio8ModelSpecs.LIGHT_TOTAL_BYTES,
    val speedBytesPerSec: Double = 0.0,
    val etaSeconds: Long? = null,
    val currentSource: String? = null,
    val currentFile: String? = null,
    val pauseReason: String? = null,
    val error: String? = null,
    val sha256Verified: Boolean = false,
    val sha256Note: String? = null,
    /** True while the inference engine currently holds the 0.1B model loaded in memory. */
    val loaded: Boolean = false
)

/** Lifecycle of the online 0.6B package (split download volumes + encoder). */
enum class QualityModelStatus { NOT_DOWNLOADED, DOWNLOADING, PAUSED, VERIFYING, INSTALLED, LOADING, FAILED }

data class QualityModelState(
    val status: QualityModelStatus = QualityModelStatus.NOT_DOWNLOADED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = Audio8ModelSpecs.QUALITY_TOTAL_BYTES,
    val speedBytesPerSec: Double = 0.0,
    val etaSeconds: Long? = null,
    /** Display name of the source currently in use, e.g. "ModelScope". */
    val currentSource: String? = null,
    /** Current volume / file being fetched, e.g. "model_0003.onnx". */
    val currentFile: String? = null,
    /** Why the download is paused (user pause, Wi-Fi-only, network lost...). */
    val pauseReason: String? = null,
    val error: String? = null,
    val sha256Verified: Boolean = false,
    /** Optional verification detail (expected / actual digest, checked files...). */
    val sha256Note: String? = null,
    /** True while the inference engine currently holds the 0.6B model loaded in memory. */
    val loaded: Boolean = false
)

data class ModelStoreState(
    val light: LightModelState = LightModelState(),
    val quality: QualityModelState = QualityModelState()
)

/** One entry of the ordered download-source list. The UI renders exactly what the controller supplies. */
data class DownloadSource(
    val id: String,
    val displayName: String,
    val detail: String = "",
    val url: String = "",
    val isPrimary: Boolean = false
)

data class DownloadSourcesState(
    val sources: List<DownloadSource> = emptyList(),
    /** Id of the source currently selected / being used, if any. */
    val activeSourceId: String? = null
)

/** UI copy constants for the two official packages. Values are display strings, not runtime state. */
object Audio8ModelSpecs {
    const val LIGHT_PACKAGE_LABEL = "约 0.86 GB"
    const val LIGHT_MEMORY_LABEL = "约 0.6 GB+"
    /** 0.1B complete package (online files + FP16 codec encoder + reference files). */
    const val LIGHT_TOTAL_BYTES: Long = 858_086_392L
    const val QUALITY_PACKAGE_LABEL = "约 1.015 GB"
    const val QUALITY_MEMORY_LABEL = "约 1.1–1.2 GB"
    const val LIGHT_LICENSE = "Audio8 Community License v1.0（非 Apache）"
    const val QUALITY_LICENSE = "Apache 2.0"
    /** ~1.015 GiB split volumes + encoder; controller should overwrite with the exact content length. */
    const val QUALITY_TOTAL_BYTES: Long = 1_089_848_000L
    const val MIN_REFERENCE_MS: Long = 500L
    const val MAX_REFERENCE_MS: Long = 30_000L
    const val RECOMMENDED_TEXT_CHARS: Int = 200
}

/** Optional storage breakdown shown in Settings. Null means "not reported". */
data class StorageUsage(
    val modelsBytes: Long? = null,
    val voicesBytes: Long? = null,
    val historyBytes: Long? = null,
    val cacheBytes: Long? = null,
    val totalBytes: Long? = null
)

/** Runtime auto-fallback banner, e.g. 0.6B was recommended but failed to load and 0.1B took over. */
data class FallbackNotice(
    val message: String,
    val fromModel: Audio8ModelId? = null,
    val toModel: Audio8ModelId = Audio8ModelId.PREVIEW_0_1B
)

// ---------------------------------------------------------------------------------------------
// Voices, synthesis, playback
// ---------------------------------------------------------------------------------------------

enum class VoiceOrigin { DEFAULT, CLONED }

/**
 * A selectable voice. [compatibleModel] is the model whose codec codes this voice was encoded with;
 * 0.1B and 0.6B codes are NOT interchangeable, so compatibility is simply [compatibleModel] == current model.
 */
data class VoiceProfile(
    val id: String,
    val displayName: String,
    val referenceText: String,
    val compatibleModel: Audio8ModelId,
    val origin: VoiceOrigin,
    val durationMs: Long = 0L,
    /** Epoch ms. 0 for bundled/default voices without a meaningful creation time. */
    val createdAtEpochMs: Long = 0L,
    /** Local reference audio path (or bundled asset path for defaults). Null when unavailable. */
    val audioPath: String? = null
)

/** Synthesis lifecycle. Active phases are LOADING, PREPARING, GENERATING and DECODING. */
enum class SynthesisPhase {
    IDLE, LOADING, PREPARING, GENERATING, DECODING, COMPLETED, ERROR, CANCELLED;

    val isActive: Boolean get() = this == LOADING || this == PREPARING || this == GENERATING || this == DECODING
}

/** Timing / memory metrics of one synthesis run. Zero means "not reported yet" and renders as "—". */
data class SynthesisMetricsInfo(
    /** Cold start overhead (model load from cold state), ms. */
    val coldStartMs: Long = 0L,
    /** Time spent loading / warming the engine, ms. */
    val loadMs: Long = 0L,
    /** Time to first audio chunk ("首包"), ms. */
    val firstAudioMs: Long = 0L,
    /** Total wall time of the run, ms. */
    val totalMs: Long = 0L,
    /** Real-time factor = compute time / audio duration. */
    val rtf: Double = 0.0,
    val peakMemoryBytes: Long = 0L,
    val framesGenerated: Int = 0
)

/** Metadata of the latest generated clip. [audioPath] points to the locally saved audio file. */
data class SynthesisResultInfo(
    val id: String = "",
    val audioPath: String,
    val durationMs: Long,
    val sampleRate: Int = 44100,
    val channels: Int = 1,
    val metrics: SynthesisMetricsInfo = SynthesisMetricsInfo(),
    val model: Audio8ModelId,
    /** Display precision such as "INT8" / "INT4". Empty falls back to [model].quantization. */
    val quantization: String = "",
    val voiceId: String,
    val voiceName: String,
    val text: String = "",
    val language: Audio8Language? = null,
    val streaming: Boolean = false
)

data class SynthesisState(
    /** Editable prompt on the studio page. */
    val text: String = "",
    val language: Audio8Language = Audio8Language.ZH,
    val phase: SynthesisPhase = SynthesisPhase.IDLE,
    val framesGenerated: Int = 0,
    /** Real PCM amplitude envelope samples in 0f..1f, oldest first, newest last. Empty until real audio exists. */
    val amplitudes: List<Float> = emptyList(),
    /** Optional secondary stage text from the controller. */
    val statusMessage: String? = null,
    val error: String? = null,
    /** Latest (or last successful) result. May stay non-null while a new run is active or after an error. */
    val result: SynthesisResultInfo? = null
)

enum class PlaybackTarget { NONE, RESULT, HISTORY, VOICE_REFERENCE, CLONE_REFERENCE }

/** Single global playback slot shared by result, history, voice preview and clone reference preview. */
data class PlaybackState(
    val target: PlaybackTarget = PlaybackTarget.NONE,
    /** History entry id or voice id depending on [target]. */
    val itemId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val error: String? = null
)

// ---------------------------------------------------------------------------------------------
// Clone flow
// ---------------------------------------------------------------------------------------------

data class CloneAudio(
    /** Local path of the recorded / decoded reference audio. Null means no reference audio yet. */
    val path: String? = null,
    /** File name or a display label for the audio. */
    val displayName: String? = null,
    /** True when imported from a file, false when captured by the microphone. */
    val isImported: Boolean = false,
    val durationMs: Long = 0L,
    val sampleRateHz: Int? = null,
    val channels: Int? = null,
    val sizeBytes: Long? = null
)

/**
 * Clone draft + encoder progress. Preview playback is derived from [Audio8UiState.playback]
 * (target == [PlaybackTarget.CLONE_REFERENCE]); success is indicated by [lastSavedVoiceId] and/or a message.
 */
data class CloneState(
    val audio: CloneAudio = CloneAudio(),
    val isRequestingPermission: Boolean = false,
    val isRecording: Boolean = false,
    val recordingElapsedMs: Long = 0L,
    val maxRecordingMs: Long = Audio8ModelSpecs.MAX_REFERENCE_MS,
    val isImporting: Boolean = false,
    val referenceText: String = "",
    val name: String = "",
    val isEncoding: Boolean = false,
    /** 0f..1f encoding progress. */
    val encodeProgress: Float = 0f,
    /** Optional stage text, e.g. "正在提取音频特征…". */
    val encodeStage: String? = null,
    val permissionDenied: Boolean = false,
    val error: String? = null,
    /** Set after a successful save; cleared by the controller when a new draft starts. */
    val lastSavedVoiceId: String? = null,
    /** Real microphone RMS level mapped to 0f..1f while recording; 0 when idle. */
    val recordingLevel: Float = 0f,
    /** Quality of the current reference audio as judged on the raw recording before conditioning; null when no audio yet. */
    val referenceQuality: ReferenceQuality? = null
)

// ---------------------------------------------------------------------------------------------
// History, config transfer, global messages
// ---------------------------------------------------------------------------------------------

enum class HistoryStatus { COMPLETED, FAILED, CANCELLED }

data class HistoryEntry(
    val id: String,
    val createdAtEpochMs: Long,
    val text: String,
    val model: Audio8ModelId,
    val quantization: String = "",
    val voiceId: String? = null,
    val voiceName: String = "",
    /** Null for failed / cancelled entries that produced no audio. */
    val audioPath: String? = null,
    val durationMs: Long = 0L,
    val sampleRate: Int = 44100,
    val status: HistoryStatus = HistoryStatus.COMPLETED,
    val metrics: SynthesisMetricsInfo? = null,
    val error: String? = null,
    val language: Audio8Language? = null
)

data class ConfigTransferState(
    val isBusy: Boolean = false,
    val lastExportedPath: String? = null,
    val exportedAtEpochMs: Long? = null,
    /** Validation error of the last import attempt; shown prominently in the advanced panel. */
    val importError: String? = null,
    /** Success notice of the last import, e.g. "已导入 15 项设置". */
    val importNotice: String? = null,
    val lastImportedAtEpochMs: Long? = null
)

enum class UiMessageKind { INFO, SUCCESS, WARNING, ERROR }

/** Optional action rendered on the global snackbar. */
enum class UiMessageAction { NONE, RETRY_SYNTHESIS, OPEN_MODELS, OPEN_CLONE, RELOAD_ENGINE }

data class UiMessage(
    val id: Long,
    val kind: UiMessageKind = UiMessageKind.INFO,
    val text: String,
    val actionLabel: String? = null,
    val action: UiMessageAction = UiMessageAction.NONE
)

// ---------------------------------------------------------------------------------------------
// App updates (ported from PaperLens: check → available → downloading → ready → install)
// ---------------------------------------------------------------------------------------------

/** Lifecycle of an in-app update. Mirrors PaperLens' updater phases. */
enum class UpdatePhase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, READY, ERROR }

/** The release currently offered by the update channel. [notes] is the raw release body (markdown). */
data class UpdateInfo(
    val version: String,
    val notes: String? = null,
    val publishedAt: String? = null,
    val apkName: String,
    val apkUrl: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null
)

data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val policy: UpdatePolicy = UpdatePolicy.ASK,
    val currentVersion: String = Audio8AppInfo.VERSION_NAME,
    val update: UpdateInfo? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val speedBytesPerSec: Double = 0.0,
    val etaSeconds: Long? = null,
    val error: String? = null,
    val lastCheckAtEpochMs: Long? = null,
    /** Whether the bottom-sheet update panel is visible. */
    val sheetOpen: Boolean = false,
    /** True when Android allows this app to install packages (REQUEST_INSTALL_PACKAGES granted). */
    val canInstallPackages: Boolean = false
) {
    /** 0f..1f download fraction, or null while the total size is unknown. */
    val progress: Float?
        get() = totalBytes?.takeIf { it > 0L }?.let { (downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }
}

// ---------------------------------------------------------------------------------------------
// Advanced settings
// ---------------------------------------------------------------------------------------------

/** All advanced parameters. Defaults match the engine contract / model cards. */
data class AppSettings(
    val backend: InferenceBackendOption = InferenceBackendOption.CPU,
    val quantization: QuantizationOption = QuantizationOption.AUTO,
    /** ONNX Runtime intra-op threads, 1..8. */
    val threads: Int = 4,
    /** Output sample rate in Hz: 16000 / 24000 / 44100 (native) / 48000. */
    val sampleRate: Int = 44100,
    /** Speech rate multiplier, 0.5f..2.0f. */
    val speechRate: Float = 1.0f,
    /** Pitch shift in semitones, -12f..12f. */
    val pitchSemitones: Float = 0.0f,
    val volumeNormalization: Boolean = true,
    /** Tone shaping layered on the synthesized voice (listening character, not pitch / accent). */
    val tone: TonePreset = TonePreset.NATURAL,
    /** Sampling temperature, 0.10f..2.00f. */
    val temperature: Float = 0.7f,
    /** Nucleus sampling top-p, 0.05f..1.00f. */
    val topP: Float = 0.9f,
    /** top-k, 1..200. */
    val topK: Int = 50,
    /** Repetition penalty, 0.80f..2.00f. */
    val repetitionPenalty: Float = 1.0f,
    /** Random seed, 0..4294967295. */
    val seed: Long = 42L,
    /** Streaming decode chunk size in frames, 4..128. */
    val chunkFrames: Int = 24,
    val streaming: Boolean = false,
    /** Maximum frames per synthesis (maps to maxNewTokens), 32..1024. */
    val maxFrames: Int = 256
) {
    companion object {
        val Default = AppSettings()
    }
}

enum class SettingApplyMode(val label: String) { IMMEDIATE("立即生效"), RELOAD_REQUIRED("需重载引擎") }

data class AdvancedParameterInfo(
    val key: AdvancedParamKey,
    val label: String,
    val defaultValue: String,
    val range: String,
    val description: String,
    val applyMode: SettingApplyMode
)

enum class AdvancedParamKey {
    MODEL, BACKEND, QUANTIZATION, THREADS,
    SAMPLE_RATE, SPEECH_RATE, PITCH_SEMITONES, VOLUME_NORMALIZATION, TONE,
    TEMPERATURE, TOP_P, TOP_K, REPETITION_PENALTY, SEED, CHUNK_FRAMES, STREAMING, MAX_FRAMES
}

/** Single source of truth for labels, defaults, ranges, help text and apply semantics of each parameter. */
object AdvancedParameters {
    val ALL: List<AdvancedParameterInfo> = listOf(
        AdvancedParameterInfo(
            AdvancedParamKey.MODEL, "模型", "0.1B 轻量（在线下载）", "0.1B 轻量 / 0.6B 高质量",
            "选择要加载并用于合成的模型。两款模型首次使用都需先下载安装；切换模型会重载引擎。音色编码与模型绑定，不跨模型通用。",
            SettingApplyMode.RELOAD_REQUIRED
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.BACKEND, "推理后端", "CPU", "CPU / NNAPI（实验性）",
            "NNAPI 为实验性后端，仅在设备支持且模型算子可委托时生效；部分算子不支持时可能失败或回退。",
            SettingApplyMode.RELOAD_REQUIRED
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.QUANTIZATION, "量化档位", "auto", "auto / INT8 / INT4",
            "auto 使用所选模型的官方精度；显式档位仅在与模型匹配时生效（0.1B = INT8，0.6B = INT4）。",
            SettingApplyMode.RELOAD_REQUIRED
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.THREADS, "线程数", "4", "1–8 线程",
            "ONNX Runtime 推理线程数。线程越多不一定越快，受 CPU 大小核、温控与内存带宽影响。",
            SettingApplyMode.RELOAD_REQUIRED
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.SAMPLE_RATE, "采样率", "44100 Hz（原生）", "16000 / 24000 / 44100 / 48000 Hz",
            "模型原生输出为 44.1 kHz 单声道；其他采样率在输出阶段重采样。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.SPEECH_RATE, "语速", "1.00×", "0.50–2.00×，步进 0.05",
            "调整语速；高于 1.00× 更快，低于 1.00× 更慢。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.PITCH_SEMITONES, "音高（半音）", "0 半音", "−12 至 +12 半音，步进 1",
            "整体升降音高；0 保持原始音高，正数升高、负数降低。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.VOLUME_NORMALIZATION, "音量归一化", "开启", "开启 / 关闭",
            "对生成音频做响度归一化，避免音量过小或削波；关闭则保持模型原始输出电平。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.TONE, "音色风格", "自然", "自然 / 温暖 / 清晰 / 低沉 / 明亮",
            "在模型原始声线上做轻度听感塑形：温暖更厚实松弛，清晰更透亮利落，低沉加强胸腔共鸣，明亮提升高频空气感；不改变发音内容与音高。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.TEMPERATURE, "temperature", "0.70", "0.10–2.00，步进 0.05",
            "采样温度；越高越发散、表现更丰富，越低越稳定保守。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.TOP_P, "top_p", "0.90", "0.05–1.00，步进 0.01",
            "核采样累计概率阈值；只从累计概率达到该值的候选集合中采样。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.TOP_K, "top_k", "50", "1–200 的整数",
            "每步仅保留概率最高的 K 个候选；越小越保守。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.REPETITION_PENALTY, "repetition_penalty", "1.00", "0.80–2.00，步进 0.05",
            "对重复 token 施加惩罚；1.00 表示不惩罚，过高可能影响自然度。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.SEED, "seed", "42", "0–4294967295 的整数",
            "随机种子；相同设置与种子有助于复现结果，但不同后端不保证逐样本一致。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.CHUNK_FRAMES, "分块长度", "24", "4–128 帧的整数",
            "流式分块解码的帧数；较小首包更快但分块更频繁，仅流式开启时起作用。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.STREAMING, "流式输出", "关闭", "开启 / 关闭",
            "开启后按分块解码并输出音频（流式）；关闭则整段生成后解码（非流式）。",
            SettingApplyMode.IMMEDIATE
        ),
        AdvancedParameterInfo(
            AdvancedParamKey.MAX_FRAMES, "最大帧数", "256", "32–1024 帧的整数",
            "单次合成允许生成的最大帧数上限，用于控制最长时长并防止失控；过高会增加耗时与内存。",
            SettingApplyMode.IMMEDIATE
        )
    )

    fun info(key: AdvancedParamKey): AdvancedParameterInfo = ALL.first { it.key == key }
}

// ---------------------------------------------------------------------------------------------
// Root state
// ---------------------------------------------------------------------------------------------

data class Audio8UiState(
    val tab: Audio8Tab = Audio8Tab.STUDIO,
    /**
     * True while the controller is still restoring persisted data (voices, history, model file
     * checks) off the main thread. The root draws a plain themed background until this turns false,
     * so the first frame never shows stale/empty state.
     */
    val booting: Boolean = false,
    /** First-run privacy notice accepted. While false the root shows only the privacy gate. */
    val privacyAccepted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val hardware: HardwareSnapshot = HardwareSnapshot(),
    val recommendation: ModelRecommendation? = null,
    val models: ModelStoreState = ModelStoreState(),
    /** The model the user wants to use for new synthesis. 0.1B by default. */
    val currentModel: Audio8ModelId = Audio8ModelId.PREVIEW_0_1B,
    val voices: List<VoiceProfile> = emptyList(),
    val selectedVoiceId: String? = null,
    val synthesis: SynthesisState = SynthesisState(),
    val clone: CloneState = CloneState(),
    val playback: PlaybackState = PlaybackState(),
    val downloads: DownloadSourcesState = DownloadSourcesState(),
    /** All advanced parameters (see [AdvancedParameters]). */
    val settings: AppSettings = AppSettings.Default,
    /** Wi-Fi-only download policy. When true the controller pauses cellular downloads. */
    val wifiOnly: Boolean = true,
    val history: List<HistoryEntry> = emptyList(),
    val storageUsage: StorageUsage = StorageUsage(),
    val benchmark: BenchmarkState = BenchmarkState(),
    val config: ConfigTransferState = ConfigTransferState(),
    /** In-app update channel: policy, phase and download progress. */
    val update: UpdateState = UpdateState(),
    /** True after the 7-tap version gesture succeeded; persisted by the controller. */
    val advancedUnlocked: Boolean = false,
    /** Whether the advanced overlay is open. Only effective when [advancedUnlocked] is true. */
    val advancedOpen: Boolean = false,
    /** True when a reload-required parameter differs from the engine's applied runtime config. */
    val pendingReload: Boolean = false,
    val fallbackNotice: FallbackNotice? = null,
    /** One-shot global snackbar message. Dismiss by calling onDismissMessage(id). */
    val message: UiMessage? = null
)

// ---------------------------------------------------------------------------------------------
// Derived helpers (pure, safe for controller and UI to share)
// ---------------------------------------------------------------------------------------------

/** Voice currently chosen for synthesis, regardless of compatibility. */
val Audio8UiState.selectedVoice: VoiceProfile?
    get() = selectedVoiceId?.let { id -> voices.firstOrNull { it.id == id } }

/** Model currently loaded in the inference engine, if any. */
val Audio8UiState.loadedModel: Audio8ModelId?
    get() = when {
        models.quality.loaded -> Audio8ModelId.PREVIEW_0_6B
        models.light.loaded -> Audio8ModelId.PREVIEW_0_1B
        else -> null
    }

/** Installed and not currently transitioning (ready to be used for synthesis or switching). */
fun Audio8UiState.isModelReady(model: Audio8ModelId): Boolean = when (model) {
    Audio8ModelId.PREVIEW_0_1B -> models.light.status == LightModelStatus.READY
    Audio8ModelId.PREVIEW_0_6B -> models.quality.status == QualityModelStatus.INSTALLED
}

/** Installed/available, including a model that is loaded right now. */
fun Audio8UiState.isModelInstalled(model: Audio8ModelId): Boolean = isModelReady(model) || when (model) {
    Audio8ModelId.PREVIEW_0_1B -> models.light.loaded
    Audio8ModelId.PREVIEW_0_6B -> models.quality.loaded
}

fun Audio8UiState.isVoiceCompatible(voice: VoiceProfile): Boolean = voice.compatibleModel == currentModel

val Audio8UiState.compatibleVoices: List<VoiceProfile>
    get() = voices.filter { it.compatibleModel == currentModel }

/** All preconditions for pressing "合成语音": text, ready model, and a selected voice encoded for that model. */
val Audio8UiState.canSynthesize: Boolean
    get() = synthesis.text.isNotBlank() &&
        isModelReady(currentModel) &&
        selectedVoice?.compatibleModel == currentModel

/** Latest result is complete and its audio can be played / exported / shared. */
val Audio8UiState.resultReady: Boolean
    get() = synthesis.phase == SynthesisPhase.COMPLETED && synthesis.result?.audioPath?.isNotBlank() == true

val Audio8UiState.isResultPlaying: Boolean
    get() = playback.isPlaying && playback.target == PlaybackTarget.RESULT

val Audio8UiState.isCloneReferencePlaying: Boolean
    get() = playback.isPlaying && playback.target == PlaybackTarget.CLONE_REFERENCE

val Audio8UiState.hasCloneAudio: Boolean
    get() = !clone.audio.path.isNullOrBlank()

/** Whether the clone draft can be submitted to the encoder. Duration must be 0.5–30 s. */
val Audio8UiState.canSaveVoice: Boolean
    get() = hasCloneAudio &&
        clone.audio.durationMs in Audio8ModelSpecs.MIN_REFERENCE_MS..Audio8ModelSpecs.MAX_REFERENCE_MS &&
        clone.referenceText.isNotBlank() &&
        clone.name.isNotBlank() &&
        !clone.isRecording &&
        !clone.isRequestingPermission &&
        !clone.isImporting &&
        !clone.isEncoding

// ---------------------------------------------------------------------------------------------
// Actions — every user intent is reported through these callbacks. All default to no-op so tests and
// previews can override only what they need. The controller owns all state transitions.
// ---------------------------------------------------------------------------------------------

data class Audio8Actions(
    // Privacy, navigation, appearance, global
    val onAcceptPrivacy: () -> Unit = {},
    val onSelectTab: (Audio8Tab) -> Unit = {},
    val onThemeModeChange: (ThemeMode) -> Unit = {},
    val onWifiOnlyChange: (Boolean) -> Unit = {},
    val onDismissMessage: (Long) -> Unit = {},
    val onDismissFallbackNotice: () -> Unit = {},

    // Studio
    val onTextChange: (String) -> Unit = {},
    val onClearText: () -> Unit = {},
    val onLanguageChange: (Audio8Language) -> Unit = {},
    /** Select a voice for synthesis (voice id). Also used by "设为合成音色" in the voice library. */
    val onSelectVoice: (String) -> Unit = {},
    /**
     * Choose the model to use. The UI only calls this for an installed/ready model (READY / INSTALLED or
     * already loaded). When the target is not installed the UI navigates to MODELS instead.
     * The controller sets currentModel and switches/loads the engine; voice compatibility follows currentModel.
     */
    val onSelectModel: (Audio8ModelId) -> Unit = {},
    /** Reload the inference engine with the current model and settings (applies pending reload-required params). */
    val onReloadEngine: () -> Unit = {},
    val onSynthesize: () -> Unit = {},
    val onCancelSynthesis: () -> Unit = {},
    val onToggleResultPlayback: () -> Unit = {},
    /** Seek a file-backed playback target ([fraction] in 0..1) and start playing from there. */
    val onSeekPlayback: (target: PlaybackTarget, fraction: Float) -> Unit = { _, _ -> },
    val onExportResultWav: () -> Unit = {},
    val onShareResult: () -> Unit = {},

    // Voices
    /** Play/stop the reference audio of a voice (voice id). */
    val onToggleVoicePreview: (String) -> Unit = {},
    /** Delete a cloned voice by id (default voices are never passed). */
    val onDeleteVoice: (String) -> Unit = {},

    // Clone flow
    /** Start a new recording. Controller requests RECORD_AUDIO permission if needed. Replaces any draft audio. */
    val onStartRecording: () -> Unit = {},
    val onStopRecording: () -> Unit = {},
    /** Open the system file picker and decode WAV/MP3/FLAC etc. locally. */
    val onImportReferenceAudio: () -> Unit = {},
    val onToggleClonePreview: () -> Unit = {},
    val onCloneTextChange: (String) -> Unit = {},
    val onCloneNameChange: (String) -> Unit = {},
    /** Encode the current reference + text and save a voice bound to currentModel. */
    val onSaveVoice: () -> Unit = {},

    // 0.1B download & models
    val onDownloadLight: () -> Unit = {},
    val onPauseLightDownload: () -> Unit = {},
    val onResumeLightDownload: () -> Unit = {},
    val onCancelLightDownload: () -> Unit = {},
    /** Verify SHA-256 of the installed 0.1B files. */
    val onVerifyLight: () -> Unit = {},
    /** Retry after a failed 0.1B download / verification / installation / load. */
    val onRetryLight: () -> Unit = {},

    // 0.6B download & models
    val onDownloadQuality: () -> Unit = {},
    val onPauseDownload: () -> Unit = {},
    val onResumeDownload: () -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    /** Verify SHA-256 of the installed (or partially available) 0.6B files. */
    val onVerifyQuality: () -> Unit = {},
    /** Retry after a failed 0.6B download / verification / installation / load. */
    val onRetryQuality: () -> Unit = {},
    /** Move a download source up or down in priority order. */
    val onMoveDownloadSource: (sourceId: String, moveUp: Boolean) -> Unit = { _, _ -> },
    val onResetDownloadSources: () -> Unit = {},
    val onDetectHardware: () -> Unit = {},
    val onRunBenchmark: () -> Unit = {},

    // History
    val onToggleHistoryPlayback: (entryId: String) -> Unit = {},
    val onExportHistoryWav: (entryId: String) -> Unit = {},
    val onDeleteHistory: (entryId: String) -> Unit = {},
    val onClearHistory: () -> Unit = {},

    // Hidden advanced panel & config transfer
    /** Called by the UI when the version row has been tapped 7 times. Controller sets advancedUnlocked = true. */
    val onUnlockAdvanced: () -> Unit = {},
    val onOpenAdvanced: () -> Unit = {},
    val onCloseAdvanced: () -> Unit = {},
    val onResetAdvancedSettings: () -> Unit = {},
    val onExportConfig: () -> Unit = {},
    val onImportConfig: () -> Unit = {},

    // Advanced parameters (all values sent are already clamped to the documented ranges)
    val onBackendChange: (InferenceBackendOption) -> Unit = {},
    val onQuantizationChange: (QuantizationOption) -> Unit = {},
    val onThreadsChange: (Int) -> Unit = {},
    val onSampleRateChange: (Int) -> Unit = {},
    val onSpeechRateChange: (Float) -> Unit = {},
    val onPitchSemitonesChange: (Float) -> Unit = {},
    val onVolumeNormalizationChange: (Boolean) -> Unit = {},
    /** Select a tone (listening character) applied to new synthesis. */
    val onToneChange: (TonePreset) -> Unit = {},
    val onTemperatureChange: (Float) -> Unit = {},
    val onTopPChange: (Float) -> Unit = {},
    val onTopKChange: (Int) -> Unit = {},
    val onRepetitionPenaltyChange: (Float) -> Unit = {},
    val onSeedChange: (Long) -> Unit = {},
    val onChunkFramesChange: (Int) -> Unit = {},
    val onStreamingChange: (Boolean) -> Unit = {},
    val onMaxFramesChange: (Int) -> Unit = {},

    // App updates
    /** Persist the device-level update policy (ask / auto / off). */
    val onSetUpdatePolicy: (UpdatePolicy) -> Unit = {},
    /** Manual check; reports up-to-date inline and failures through the global message bar. */
    val onCheckUpdate: () -> Unit = {},
    /** Download (or resume) the offered release. */
    val onDownloadUpdate: () -> Unit = {},
    val onCancelUpdateDownload: () -> Unit = {},
    /** Launch the system installer (or the unknown-sources permission page first). */
    val onInstallUpdate: () -> Unit = {},
    val onOpenUpdateSheet: () -> Unit = {},
    val onCloseUpdateSheet: () -> Unit = {}
)

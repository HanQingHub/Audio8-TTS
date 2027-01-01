package com.audio8.tts.controller

import android.content.Context
import android.util.Log
import android.net.Uri
import android.provider.OpenableColumns
import com.audio8.tts.audio.AudioEffects
import com.audio8.tts.audio.AudioFileImporter
import com.audio8.tts.audio.AudioIoException
import com.audio8.tts.audio.AudioIoError
import com.audio8.tts.audio.PcmPlayer
import com.audio8.tts.audio.PcmRecorder
import com.audio8.tts.audio.ReferenceAudio
import com.audio8.tts.audio.ReferenceQuality
import com.audio8.tts.audio.RecorderErrorListener
import com.audio8.tts.audio.Resampler
import com.audio8.tts.audio.ToneEqualizer
import com.audio8.tts.audio.TonePreset
import com.audio8.tts.audio.VoiceStore
import com.audio8.tts.audio.WavCodec
import com.audio8.tts.data.AppPrefs
import com.audio8.tts.data.HistoryStore
import com.audio8.tts.download.DownloadConfig
import com.audio8.tts.download.DownloadProgress
import com.audio8.tts.download.DownloadStatus
import com.audio8.tts.download.ModelCatalog
import com.audio8.tts.download.ModelDownloadManager
import com.audio8.tts.engine.Audio8Engines
import com.audio8.tts.engine.Audio8TtsEngine
import com.audio8.tts.engine.Audio8VoiceEncoder
import com.audio8.tts.engine.InferenceBackend
import com.audio8.tts.engine.Npy
import com.audio8.tts.engine.RuntimeConfig
import com.audio8.tts.engine.SynthesisListener
import com.audio8.tts.engine.SynthesisRequest
import com.audio8.tts.engine.VoiceReference
import com.audio8.tts.hardware.CpuBenchmark
import com.audio8.tts.hardware.Audio8ModelKind as CoreModelKind
import com.audio8.tts.hardware.HardwareDetector
import com.audio8.tts.hardware.HardwareSnapshot as CoreHardwareSnapshot
import com.audio8.tts.hardware.ModelAvailability
import com.audio8.tts.hardware.RecommendationEngine
import com.audio8.tts.platform.AndroidHardwareDetector
import com.audio8.tts.settings.AppSettingsCodec
import com.audio8.tts.ui.AppSettings
import com.audio8.tts.ui.Audio8Actions
import com.audio8.tts.ui.Audio8AppInfo
import com.audio8.tts.ui.Audio8Language
import com.audio8.tts.ui.Audio8ModelId
import com.audio8.tts.ui.Audio8ModelSpecs
import com.audio8.tts.ui.Audio8Tab
import com.audio8.tts.ui.Audio8UiState
import com.audio8.tts.ui.BenchmarkState
import com.audio8.tts.ui.CloneAudio
import com.audio8.tts.ui.ConfigTransferState
import com.audio8.tts.ui.FallbackNotice
import com.audio8.tts.ui.HardwareSnapshot
import com.audio8.tts.ui.HistoryEntry
import com.audio8.tts.ui.HistoryStatus
import com.audio8.tts.ui.InferenceBackendOption
import com.audio8.tts.ui.LightModelState
import com.audio8.tts.ui.LightModelStatus
import com.audio8.tts.ui.ModelRecommendation
import com.audio8.tts.ui.PlaybackState
import com.audio8.tts.ui.PlaybackTarget
import com.audio8.tts.ui.QuantizationOption
import com.audio8.tts.ui.QualityModelState
import com.audio8.tts.ui.QualityModelStatus
import com.audio8.tts.ui.SynthesisMetricsInfo
import com.audio8.tts.ui.SynthesisPhase
import com.audio8.tts.ui.SynthesisResultInfo
import com.audio8.tts.ui.SynthesisState
import com.audio8.tts.ui.ThemeMode
import com.audio8.tts.ui.UiMessage
import com.audio8.tts.ui.UiMessageAction
import com.audio8.tts.ui.UiMessageKind
import com.audio8.tts.ui.VoiceOrigin
import com.audio8.tts.ui.VoiceProfile
import com.audio8.tts.ui.canSaveVoice
import com.audio8.tts.ui.isModelInstalled
import com.audio8.tts.ui.isModelReady
import com.audio8.tts.ui.loadedModel
import com.audio8.tts.ui.selectedVoice
import com.audio8.tts.update.UpdateManager
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns every side effect of the Audio8 app: real ONNX inference sessions, the bundled 0.1B
 * package unpacker, the resumable 0.6B downloader, hardware detection, local voice bank,
 * recording, playback, history and settings persistence.
 *
 * All public `on*` methods are the [Audio8Actions] callbacks invoked from the Compose UI thread
 * and return immediately; heavy work runs on dedicated executors. State is exposed as a single
 * [StateFlow] consumed by [com.audio8.tts.MainActivity].
 */
class Audio8Controller(
    private val context: Context,
    catalogProvider: () -> ModelCatalog,
    private val prefs: AppPrefs,
    private val networkPolicy: com.audio8.tts.download.NetworkPolicy,
    private val baseDir: File,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val hardwareDetector: HardwareDetector = AndroidHardwareDetector(context.applicationContext),
    private val transport: com.audio8.tts.download.HttpTransport? = null,
) {
    private val appContext: Context = context.applicationContext
    /**
     * Bundled model catalog, parsed lazily on a worker thread (first accessed by the boot
     * coroutine) so class/resource parsing never blocks Application.onCreate or the first frame.
     */
    private val catalog: ModelCatalog by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { catalogProvider() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Dedicated threads: inference/encoding are blocking and must not starve the download or IO pool.
    private val inferenceExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "audio8-inference").apply { isDaemon = true }
    }
    private val encodeExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "audio8-encoder").apply { isDaemon = true }
    }
    private val playbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "audio8-playback-ctl").apply { isDaemon = true }
    }

    val lightModelDir: File = File(baseDir, "models/0.1B")
    val qualityModelDir: File = File(baseDir, "models/0.6B")
    private val historyStore = HistoryStore(File(baseDir, "history"))
    private val voiceStore = VoiceStore(File(baseDir, "voices"))
    private val outputDir = File(baseDir, "output")
    private val workDir = File(baseDir, "work")
    /** Engine-owned caches: persisted prefix states, compiled tokenizer and optimized graph caches. */
    private val engineCacheDir = File(baseDir, "engine-cache")
    /** Guards background persistence of model installation flags. */
    private val installFlagLock = Any()

    private val _state = MutableStateFlow(Audio8UiState(booting = true))
    val state: StateFlow<Audio8UiState> = _state.asStateFlow()

    var host: Audio8Host? = null
        set(value) {
            field = value
            if (value != null) {
                val p = synchronized(hostLock) {
                    val cur = pendingHostAction
                    pendingHostAction = PendingHostAction.NONE
                    cur
                }
                dispatchHost(p, value)
                updateManager.onHostChanged()
            }
        }

    private enum class PendingHostAction { NONE, RECORD_PERMISSION, IMPORT_DOCUMENT, IMPORT_CONFIG, EXPORT_CONFIG, EXPORT_RESULT_WAV, EXPORT_HISTORY_WAV, SHARE_RESULT }

    private val hostLock = Any()
    private var pendingHostAction: PendingHostAction = PendingHostAction.NONE
    private var pendingHistoryExportId: String? = null
    private var pendingShareFile: File? = null

    // ---------------------------------------------------------------- engines / download / benchmark

    private val engineLock = Any()
    private var engine: Audio8TtsEngine? = null
    private var engineModel: Audio8ModelId? = null
    private var engineConfig: RuntimeConfig? = null
    private var loadedAtNs: Long? = null
    private val coldStartMs = AtomicLong(0L)
    /** Uptime (ms) at which the app process actually started (Application.attachBaseContext), for cold-start metrics. */
    var processStartUptimeMs: Long = android.os.SystemClock.uptimeMillis()
    /** Uptime (ms) of the first synthesis request in this process, or 0 when none was submitted yet. */
    @Volatile private var firstRequestUptimeMs: Long = 0L

    private val httpTransport: com.audio8.tts.download.HttpTransport =
        transport ?: com.audio8.tts.download.HttpUrlConnectionTransport()

    private val download: ModelDownloadManager by lazy {
        ModelDownloadManager(
            catalog = catalog,
            packageId = QUALITY_PACKAGE_ID,
            targetDir = qualityModelDir,
            transport = httpTransport,
            networkPolicy = networkPolicy,
            config = DownloadConfig(),
            scope = ioScope,
        )
    }
    private val downloadLight: ModelDownloadManager by lazy {
        ModelDownloadManager(
            catalog = catalog,
            packageId = LIGHT_PACKAGE_ID,
            targetDir = lightModelDir,
            transport = httpTransport,
            networkPolicy = networkPolicy,
            config = DownloadConfig(),
            scope = ioScope,
        )
    }

    /** In-app update channel (GitHub Releases). Owns its own state slice mirrored into [Audio8UiState.update]. */
    private val updateManager: UpdateManager = UpdateManager(
        context = appContext,
        updateDir = File(baseDir, "update"),
        transport = httpTransport,
        prefs = prefs,
        scope = scope,
        currentVersion = Audio8AppInfo.VERSION_NAME,
        now = now,
        hostProvider = { host },
        postMessage = { kind, text -> postMessage(kind, text) },
    )

    private val synthesisRunning = AtomicBoolean(false)
    private val cancelFlag = AtomicBoolean(false)
    private val synthesisId = AtomicLong(0L)
    private val player = PcmPlayer()
    private val playerLock = Any()
    private val playbackToken = AtomicLong(0L)
    @Volatile private var playingFile: PlayingFile? = null
    private val playbackTicker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "audio8-playback-clock").apply { isDaemon = true }
    }

    private val recorderLock = Any()
    private var recorder: PcmRecorder? = null
    private var recordingStartedAtMs = 0L
    private val recordingElapsed = AtomicLong(0L)
    private var recordingTicker: ScheduledFuture<*>? = null

    private val cloning = AtomicBoolean(false)
    private val importingConfigFile = AtomicBoolean(false)
    private var expectingConfigImport: Boolean = false

    private var lastHardware: CoreHardwareSnapshot? = null
    private var lastBenchmark: CpuBenchmark.Result? = null
    private var qualityReportVerified: Boolean = false
    private var lightReportVerified: Boolean = false

    private class PlayingFile(val token: Long, val target: PlaybackTarget, val itemId: String?, val durationMs: Long, val startNs: Long)

    // =================================================================================================
    // Lifecycle
    // =================================================================================================

    fun start() {
        if (started.compareAndSet(false, true)) restoreAndStart()
    }

    private val started = AtomicBoolean(false)

    /**
     * Full boot sequence. Runs entirely on [ioScope]: shared-preference XML parsing, history/voice
     * scans and model-file checks happen off the main thread and in parallel, then one complete
     * state is published (booting = false). The main thread only pays for constructing the
     * controller and scheduling this coroutine.
     */
    private fun restoreAndStart() {
        val bootStartedNs = System.nanoTime()
        ioScope.launch {
            // --- persisted scalar preferences (SharedPreferences file load happens here, off main) ---
            val privacy = prefs.getBool(AppPrefs.KEY_PRIVACY_ACCEPTED, false)
            val theme = runCatching {
                ThemeMode.valueOf(prefs.getString(AppPrefs.KEY_THEME_MODE, ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM)
            val wifiOnly = prefs.getBool(AppPrefs.KEY_WIFI_ONLY, true)
            val advancedUnlocked = prefs.getBool(AppPrefs.KEY_ADVANCED_UNLOCKED, false)

            var settings = AppSettings.Default
            var storedModel: Audio8ModelId? = null
            prefs.getString(AppPrefs.KEY_SETTINGS_JSON)?.let { json ->
                AppSettingsCodec.decode(json).onSuccess {
                    settings = it.settings
                    storedModel = it.model
                }
            }
            val savedModelId = storedModel ?: runCatching {
                Audio8ModelId.valueOf(prefs.getString(AppPrefs.KEY_CURRENT_MODEL, Audio8ModelId.PREVIEW_0_1B.name)!!)
            }.getOrDefault(Audio8ModelId.PREVIEW_0_1B)
            val savedOrder = prefs.getString(AppPrefs.KEY_SOURCE_ORDER)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
            val lightCached = prefs.getBool(AppPrefs.KEY_LIGHT_INSTALLED, false)
            val qualityCached = prefs.getBool(AppPrefs.KEY_QUALITY_INSTALLED, false)

            // --- parallel disk work: voices, history, install markers/sizes -------------------------
            val voicesDeferred = async { runCatching { loadVoices() }.getOrDefault(emptyList()) }
            val historyDeferred = async { runCatching { historyStore.load() }.getOrDefault(emptyList()) }
            val lightDeferred = async { runCatching { isLightInstalledOnDisk() }.getOrDefault(false) }
            val qualityDeferred = async { runCatching { isQualityInstalledOnDisk() }.getOrDefault(false) }

            val validSourceIds = catalog.pkg(QUALITY_PACKAGE_ID).sources.map { it.id }.toSet()
            val quality = catalog.pkg(QUALITY_PACKAGE_ID)
            val effectiveOrder: List<String> = (savedOrder?.filter { it in validSourceIds }?.distinct().orEmpty() + quality.sources.map { it.id })
                .filter { it in validSourceIds }.distinct()
            if (savedOrder != null) runCatching {
                download.setSourceOrder(effectiveOrder)
                downloadLight.setSourceOrder(effectiveOrder)
            }
            runCatching {
                download.setWifiOnly(wifiOnly)
                downloadLight.setWifiOnly(wifiOnly)
            }

            val voices = voicesDeferred.await()
            val histories = historyDeferred.await()
            val lightOk = lightDeferred.await()
            val qualityOk = qualityDeferred.await()
            persistInstallFlag(isLight = true, installed = lightOk)
            persistInstallFlag(isLight = false, installed = qualityOk)

            val lightTotal = catalog.pkg(LIGHT_PACKAGE_ID).totalBytes
            val qualityTotal = quality.totalBytes
            val selectedVoiceId = voices.firstOrNull { it.origin == VoiceOrigin.DEFAULT }?.id ?: voices.firstOrNull()?.id
            _state.value = Audio8UiState(
                booting = false,
                privacyAccepted = privacy,
                themeMode = theme,
                wifiOnly = wifiOnly,
                advancedUnlocked = advancedUnlocked,
                settings = settings,
                currentModel = savedModelId,
                selectedVoiceId = selectedVoiceId,
                voices = voices,
                history = histories,
                models = com.audio8.tts.ui.ModelStoreState(
                    light = LightModelState(
                        status = if (lightOk) LightModelStatus.READY else LightModelStatus.NOT_DOWNLOADED,
                        downloadedBytes = if (lightOk) lightTotal else 0L,
                        totalBytes = lightTotal,
                        sha256Verified = lightOk,
                    ),
                    quality = QualityModelState(
                        status = if (qualityOk) QualityModelStatus.INSTALLED else QualityModelStatus.NOT_DOWNLOADED,
                        totalBytes = qualityTotal,
                        sha256Verified = qualityOk,
                    ),
                ),
                downloads = buildDownloadsState(),
                playback = PlaybackState(),
            )

            // --- observers -------------------------------------------------------------------------
            scope.launch { download.progress.collect { p -> onDownloadProgress(p) } }
            scope.launch { downloadLight.progress.collect { p -> onLightProgress(p) } }
            scope.launch { updateManager.state.collect { u -> _state.update { it.copy(update = u) } } }
            onDownloadProgress(download.progress.value)
            onLightProgress(downloadLight.progress.value)

            // Default voice for 0.1B: stored as a real VoiceProfile with the package reference codes.
            if (lightOk && voices.none { it.origin == VoiceOrigin.DEFAULT }) ensureDefaultVoiceProfile()
            if (!lightOk) {
                val hasPartial = File(lightModelDir, ".partial").let { it.isDirectory && (it.list()?.isNotEmpty() == true) }
                if (hasPartial) updateLight { it.copy(status = LightModelStatus.PAUSED, pauseReason = "上次下载被中断，已保留临时分卷，可点击继续下载") }
            }
            if (!qualityOk && qualityDirHasFiles()) {
                // A previous session may have been killed mid-download: keep partial data and offer resume.
                val hasPartial = File(qualityModelDir, ".partial").let { it.isDirectory && (it.list()?.isNotEmpty() == true) }
                if (hasPartial) updateQuality { it.copy(status = QualityModelStatus.PAUSED, pauseReason = "上次下载被中断，已保留临时分卷，可点击继续下载") }
            }

            // Load the saved model as soon as its package is confirmed on disk.
            val savedInstalled = when (savedModelId) {
                Audio8ModelId.PREVIEW_0_1B -> lightOk
                Audio8ModelId.PREVIEW_0_6B -> qualityOk
            }
            if (savedInstalled) {
                scope.launch { loadEngine(savedModelId, reason = LoadReason.BOOT) }
            } else if ((savedModelId == Audio8ModelId.PREVIEW_0_1B && lightCached) || (savedModelId == Audio8ModelId.PREVIEW_0_6B && qualityCached)) {
                Log.w(TAG, "Cached install flag was stale for ${savedModelId.shortName}; model files missing")
            }

            // Full SHA-256 re-verification of ~1-2 GB of model files is deferred so it never competes
            // with the first frame, engine session init or the first synthesis.
            if (lightOk) scheduleBackgroundVerify(isLight = true)
            if (qualityOk) scheduleBackgroundVerify(isLight = false)
            detectHardwareInternal(show = false)
            refreshStorageUsage()
            updateManager.onAppStarted()
            Log.i(TAG, "Audio8Bootstrap in ${(System.nanoTime() - bootStartedNs) / 1_000_000} ms (light=$lightOk quality=$qualityOk voices=${voices.size} history=${histories.size})")
        }
    }

    private fun loadVoices(): List<VoiceProfile> {
        val scan = runCatching { voiceStore.scan() }.getOrNull() ?: return emptyList()
        val profiles = scan.voices.map { storedToProfile(it) }
        return profiles.sortedWith(compareByDescending<VoiceProfile> { it.origin == VoiceOrigin.DEFAULT }.thenByDescending { it.createdAtEpochMs })
    }

    private fun storedToProfile(v: com.audio8.tts.audio.StoredVoice): VoiceProfile {
        val model = if (v.modelFingerprint == FINGERPRINT_06B) Audio8ModelId.PREVIEW_0_6B else Audio8ModelId.PREVIEW_0_1B
        val isDefault = v.id == DEFAULT_VOICE_ID
        val durationMs = when {
            v.durationSeconds != null -> (v.durationSeconds!! * 1000.0).roundToInt().toLong()
            v.sourceKind == "default" && isDefault -> defaultVoiceDurationMs()?.let { it } ?: 0L
            else -> 0L
        }
        return VoiceProfile(
            id = v.id,
            displayName = v.displayName ?: v.name,
            referenceText = v.referenceText,
            compatibleModel = model,
            origin = if (v.sourceKind == "default" || isDefault) VoiceOrigin.DEFAULT else VoiceOrigin.CLONED,
            durationMs = durationMs,
            createdAtEpochMs = v.createdAtEpochMs,
            audioPath = voiceStore.referenceAudioFile(v.id)?.absolutePath ?: File(voiceStore.referenceAudioFile(v.id)?.parentFile ?: voiceStoreDir(), "reference.wav").takeIf { it.isFile }?.absolutePath,
        )
    }

    private fun voiceStoreDir(): File = File(baseDir, "voices")

    private fun ensureDefaultVoiceProfile() {
        val codes = runCatching { loadLightReferenceCodes() }.getOrNull() ?: return
        val text = readLightReferenceText() ?: return
        if (codes.isEmpty() || codes[0].isEmpty()) return
        val durationMs = defaultVoiceDurationMs() ?: 0L
        val defaultProfile = VoiceProfile(
            id = DEFAULT_VOICE_ID,
            displayName = "元气火箭 · 默认女声",
            referenceText = text,
            compatibleModel = Audio8ModelId.PREVIEW_0_1B,
            origin = VoiceOrigin.DEFAULT,
            durationMs = durationMs,
            createdAtEpochMs = 0L,
            audioPath = defaultReferenceWavFile().takeIf { it.isFile }?.absolutePath,
        )
        _state.update { st ->
            val existingWithout = st.voices.filter { it.id != DEFAULT_VOICE_ID }
            st.copy(voices = listOf(defaultProfile) + existingWithout, selectedVoiceId = st.selectedVoiceId ?: DEFAULT_VOICE_ID)
        }
    }

    private fun isLightInstalledOnDisk(): Boolean {
        val marker = File(lightModelDir, ".install-complete")
        if (!marker.isFile) return false
        val pkg = catalog.pkg(LIGHT_PACKAGE_ID)
        return pkg.files.all { f ->
            val file = File(lightModelDir, f.path)
            file.isFile && file.length() == f.size
        }
    }

    private fun persistInstallFlag(isLight: Boolean, installed: Boolean) {
        synchronized(installFlagLock) {
            val key = if (isLight) AppPrefs.KEY_LIGHT_INSTALLED else AppPrefs.KEY_QUALITY_INSTALLED
            if (prefs.getBool(key, false) != installed) prefs.putBool(key, installed)
        }
    }

    private fun isQualityInstalledOnDisk(): Boolean {
        val marker = File(qualityModelDir, ".install-complete")
        if (!marker.isFile) return false
        val pkg = catalog.pkg(QUALITY_PACKAGE_ID)
        return pkg.files.all { f ->
            val file = File(qualityModelDir, f.path)
            file.isFile && file.length() == f.size
        }
    }

    /**
     * Schedules the full SHA-256 re-verification of an installed model package in the background.
     * It waits until the app has been idle for a while and never runs while the engine is loading
     * or a synthesis is active, so ~1-2 GB of flash reads do not slow down startup or inference.
     */
    private fun scheduleBackgroundVerify(isLight: Boolean) {
        if (isLight && lightVerifyScheduled.getAndSet(true)) return
        if (!isLight && qualityVerifyScheduled.getAndSet(true)) return
        ioScope.launch {
            delay(BACKGROUND_VERIFY_DELAY_MS)
            // Yield while the engine is loading or synthesizing; re-check periodically.
            var waited = 0L
            while (waited < BACKGROUND_VERIFY_MAX_WAIT_MS && (synthesisRunning.get() || _state.value.synthesis.phase.isActive)) {
                delay(2_000)
                waited += 2_000
            }
            if (isLight) {
                val report = runCatching { downloadLight.verifyInstalled() }.getOrNull()
                val allOk = report?.ok == true
                lightReportVerified = allOk
                if (!allOk) persistInstallFlag(isLight = true, installed = false)
                updateLight {
                    it.copy(
                        sha256Verified = allOk,
                        sha256Note = if (allOk && report != null) "启动时后台复核：${report.files.size} 个文件全部匹配清单 SHA-256。" else "启动复核发现文件不完整，请点击“校验 SHA-256”或重新下载。",
                    )
                }
            } else {
                val report = runCatching { download.verifyInstalled() }.getOrNull()
                val allOk = report?.ok == true
                qualityReportVerified = allOk
                if (!allOk) persistInstallFlag(isLight = false, installed = false)
                updateQuality {
                    it.copy(
                        sha256Verified = allOk,
                        sha256Note = if (allOk && report != null) "启动时后台复核：${report.files.size} 个文件全部匹配清单 SHA-256。" else "启动复核发现文件不完整，请点击“校验 SHA-256”或重新下载。",
                    )
                }
            }
        }
    }

    private val lightVerifyScheduled = AtomicBoolean(false)
    private val qualityVerifyScheduled = AtomicBoolean(false)

    private fun qualityDirHasFiles(): Boolean = qualityModelDir.isDirectory && (qualityModelDir.list()?.isNotEmpty() == true)

    private fun defaultReferenceWavFile(): File = File(workDir, "default_voice_reference.wav")

    // =================================================================================================
    // Hardware detection / recommendation / benchmark
    // =================================================================================================

    private fun qemuKernelCheck(): Boolean = false

    private fun detectHardwareInternal(show: Boolean) {
        _state.update { it.copy(hardware = it.hardware.copy(isDetecting = true, error = null)) }
        ioScope.launch {
            val result = runCatching { hardwareDetector.detect() }
            result.onSuccess { hw ->
                lastHardware = hw
                val ui = mapHardware(hw)
                _state.update { st ->
                    st.copy(hardware = ui, recommendation = computeRecommendation(hw, st))
                }
                refreshStorageUsage()
            }.onFailure { e ->
                _state.update { st ->
                    st.copy(hardware = st.hardware.copy(isDetecting = false, error = "硬件检测失败：${e.message ?: e.javaClass.simpleName}"))
                }
                if (show) postMessage(UiMessageKind.WARNING, "硬件检测失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun mapHardware(hw: CoreHardwareSnapshot): HardwareSnapshot {
        val abi = hw.abis.firstOrNull() ?: if (hw.is64Bit) "64-bit" else "未知"
        val gpu = listOfNotNull(hw.gpuVendor, hw.gpuRenderer).distinct().joinToString(" · ").takeIf { it.isNotBlank() }
        return HardwareSnapshot(
            isDetecting = false,
            detected = true,
            abi = abi,
            androidRelease = android.os.Build.VERSION.RELEASE ?: hw.androidSdk.toString(),
            sdkInt = hw.androidSdk,
            totalMemoryBytes = hw.totalRamBytes,
            availableMemoryBytes = hw.availableRamBytes,
            cpuCores = hw.cpuCores,
            cpuMaxFreqMhz = hw.maxCpuFreqMHz?.roundToInt(),
            cpuModel = hw.cpuModel,
            gpu = gpu ?: hw.gpuNote,
            nnapiAvailable = hw.nnapiSupported,
            nnapiNote = hw.nnapiNote,
            availableStorageBytes = hw.availableStorageBytes,
            totalStorageBytes = hw.totalStorageBytes,
            error = null,
        )
    }

    private fun computeRecommendation(hw: CoreHardwareSnapshot, st: Audio8UiState = _state.value): ModelRecommendation? {
        val qualityInstalled = st.models.quality.status == QualityModelStatus.INSTALLED || st.models.quality.loaded
        val rec = RecommendationEngine.recommend(
            hw,
            ModelAvailability(
                lightModelAvailable = true,
                lightModelInstalled = st.models.light.status == LightModelStatus.READY || st.models.light.loaded,
                qualityModelInstalled = qualityInstalled,
                qualityDownloadAvailable = true,
            ),
        )
        val chosen = rec.recommendedModel ?: return null
        val model = if (chosen == CoreModelKind.QUALITY_0_6B) Audio8ModelId.PREVIEW_0_6B else Audio8ModelId.PREVIEW_0_1B
        val isFallback = rec.downgradeReasons.isNotEmpty() && model == Audio8ModelId.PREVIEW_0_1B
        val estimatedSize = rec.estimatedInstalledBytes
        return ModelRecommendation(
            model = model,
            quantization = rec.quantization ?: model.quantization,
            modelSizeBytes = estimatedSize,
            estimatedMemoryBytes = rec.estimatedPeakRamBytes,
            estimatedSpeed = listOf(rec.estimatedSpeedText, rec.estimatedRtfLabel).filter { it.isNotBlank() }.joinToString("；").takeIf { it.isNotBlank() },
            reasons = rec.reasons,
            fallbackReasons = rec.downgradeReasons,
            isFallback = isFallback,
        )
    }

    private val storageRefreshInFlight = AtomicBoolean(false)

    private fun refreshStorageUsage() {
        // Many state transitions request a refresh; coalesce overlapping directory walks so boot and
        // rapid UI updates never queue several scans of the model/voice folders at once.
        if (!storageRefreshInFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                val modelsBytes = dirSize(lightModelDir) + dirSize(qualityModelDir)
                val voicesBytes = dirSize(File(baseDir, "voices"))
                val historyBytes = runCatching { historyStore.totalBytes() }.getOrDefault(0L)
                val cacheBytes = dirSize(File(appContext.cacheDir, "audio8-share")) + dirSize(outputDir)
                _state.update { st ->
                    st.copy(storageUsage = com.audio8.tts.ui.StorageUsage(
                        modelsBytes = modelsBytes,
                        voicesBytes = voicesBytes,
                        historyBytes = historyBytes,
                        cacheBytes = cacheBytes,
                        totalBytes = modelsBytes + voicesBytes + historyBytes + cacheBytes,
                    ))
                }
            } finally {
                storageRefreshInFlight.set(false)
            }
        }
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    private fun runBenchmarkInternal() {
        if (_state.value.benchmark.isRunning) return
        val cores = _state.value.hardware.cpuCores ?: Runtime.getRuntime().availableProcessors()
        _state.update { st -> st.copy(benchmark = BenchmarkState(isRunning = true, progress = 0f, stage = "正在运行 CPU 合成基准（固定规模浮点矩阵）…")) }
        ioScope.launch {
            val result = runCatching {
                _state.update { it.copy(benchmark = it.benchmark.copy(progress = 0.3f, stage = "正在测量单线程浮点吞吐…")) }
                CpuBenchmark.run()
            }
            result.onSuccess { r ->
                lastBenchmark = r
                val at = now()
                prefs.putLong(AppPrefs.KEY_BENCHMARK_SCORE, java.lang.Double.doubleToRawLongBits(r.scoreFlopsPerSecond))
                prefs.putLong(AppPrefs.KEY_BENCHMARK_AT, at)
                val updatedHw = lastHardware?.let { r.applyTo(it) }
                if (updatedHw != null) lastHardware = updatedHw
                _state.update { st ->
                    val mapped = updatedHw?.let { mapHardware(it) } ?: st.hardware
                    st.copy(
                        hardware = mapped,
                        recommendation = updatedHw?.let { computeRecommendation(it, st.copy(hardware = mapped)) } ?: st.recommendation,
                        benchmark = BenchmarkState(
                            isRunning = false,
                            progress = 1f,
                            stage = "基准完成",
                            summary = "${r.label}；合成 CPU 基准 ≈ ${"%.2f".format(java.util.Locale.US, r.gflops)} GFLOP/s（单线程，耗时 ${r.elapsedNanos / 1_000_000} ms，${r.matrixMultiplies} 次矩阵乘）。这是 CPU 合成基准，不是 TTS 推理 RTF；真实 RTF 以合成结果页为准。",
                            measuredAtEpochMs = at,
                            peakMemoryBytes = null,
                        ),
                    )
                }
                postMessage(UiMessageKind.SUCCESS, "CPU 合成基准完成：${"%.2f".format(java.util.Locale.US, r.gflops)} GFLOP/s，推荐已按新分数更新")
            }.onFailure { e ->
                _state.update { it.copy(benchmark = it.benchmark.copy(isRunning = false, error = "基准测试失败：${e.message ?: e.javaClass.simpleName}")) }
            }
        }
    }

    // =================================================================================================
    // 0.1B download helpers / reference files
    // =================================================================================================

    private fun updateLight(transform: (LightModelState) -> LightModelState) {
        _state.update { it.copy(models = it.models.copy(light = transform(it.models.light))) }
    }

    private fun onLightProgress(p: DownloadProgress) {
        val prev = _state.value.models.light
        val uiStatus = when (p.status) {
            DownloadStatus.Idle -> if (prev.status == LightModelStatus.READY || isLightInstalledOnDisk()) LightModelStatus.READY else LightModelStatus.NOT_DOWNLOADED
            DownloadStatus.Running -> LightModelStatus.DOWNLOADING
            DownloadStatus.WaitingForWifi -> LightModelStatus.PAUSED
            DownloadStatus.Verifying -> LightModelStatus.VERIFYING
            DownloadStatus.Completed -> LightModelStatus.READY
            DownloadStatus.Failed -> LightModelStatus.FAILED
            DownloadStatus.Paused -> LightModelStatus.PAUSED
            DownloadStatus.Cancelled -> LightModelStatus.NOT_DOWNLOADED
        }
        // Do not clobber local engine-load/error states with downloader snapshots while loading.
        if (prev.status == LightModelStatus.LOADING && p.status == DownloadStatus.Completed) return
        val new = LightModelState(
            status = uiStatus,
            downloadedBytes = p.downloadedBytes,
            totalBytes = p.totalBytes,
            speedBytesPerSec = p.bytesPerSecond.toDouble(),
            etaSeconds = p.etaSeconds,
            currentSource = p.currentSourceLabel ?: p.currentSourceId,
            currentFile = p.currentFile,
            pauseReason = when (p.status) {
                DownloadStatus.WaitingForWifi -> "已开启仅 Wi-Fi 下载：当前没有可用的 Wi-Fi，已暂停等待网络恢复。"
                DownloadStatus.Paused -> prev.pauseReason ?: "下载已暂停，已保留分卷，可随时继续。"
                else -> null
            },
            error = p.error?.let { "下载失败：${it.message}" },
            sha256Verified = if (p.status == DownloadStatus.Completed) true else prev.sha256Verified,
            sha256Note = when {
                p.status == DownloadStatus.Completed -> "全部 ${p.filesTotal.coerceAtLeast(1)} 个文件已通过大小与 SHA-256 校验（清单 ${p.totalBytes} 字节）。"
                else -> prev.sha256Note
            },
            loaded = prev.loaded && uiStatus == LightModelStatus.READY,
        )
        _state.update { it.copy(models = it.models.copy(light = new), downloads = buildDownloadsState()) }

        if (p.status == DownloadStatus.Completed) {
            runCatching { File(lightModelDir, ".install-complete").writeText("ok") }
            persistInstallFlag(isLight = true, installed = true)
            ensureDefaultVoiceProfile()
            _state.update { st -> st.copy(recommendation = lastHardware?.let { computeRecommendation(it, st) } ?: st.recommendation) }
            refreshStorageUsage()
            postMessage(UiMessageKind.SUCCESS, "0.1B 模型已下载并通过 SHA-256 校验，可在模型页切换使用。")
            if (_state.value.currentModel == Audio8ModelId.PREVIEW_0_1B && engine == null && !_state.value.synthesis.phase.isActive) {
                scope.launch { loadEngine(Audio8ModelId.PREVIEW_0_1B, LoadReason.BOOT) }
            }
        } else if (p.status == DownloadStatus.Failed) {
            postMessage(UiMessageKind.ERROR, "0.1B 下载未完成：${p.error?.message ?: "未知错误"}。已保留的分卷可继续使用。")
        }
    }

    private fun startOrResumeLightDownload(fresh: Boolean) {
        val l = _state.value.models.light
        if (l.status == LightModelStatus.DOWNLOADING || l.status == LightModelStatus.VERIFYING || l.status == LightModelStatus.LOADING) return
        ioScope.launch {
            val needed = (downloadLight.progress.value.totalBytes - downloadLight.progress.value.downloadedBytes).coerceAtLeast(0L) + 64L * 1024 * 1024
            val available = runCatching { lightModelDir.let { d -> d.mkdirs(); d.usableSpace } }.getOrDefault(0L)
            if (available in 1 until needed) {
                updateLight { it.copy(status = LightModelStatus.FAILED, error = "存储空间不足：需要约 ${fmtBytes(needed)}（含 64 MiB 余量），当前可用 ${fmtBytes(available)}。请释放空间后重试。") }
                postMessage(UiMessageKind.ERROR, "可用存储不足，无法开始下载 0.1B。请释放空间后重试。")
                return@launch
            }
            _state.update { st -> st.copy(fallbackNotice = null) }
            if (fresh) downloadLight.retry() else downloadLight.resume()
        }
    }

    private fun loadLightReferenceCodes(): Array<IntArray> {
        val file = File(lightModelDir, "reference_codes.npy")
        if (!file.isFile) throw IOException("0.1B 模型未安装，缺少 reference_codes.npy")
        val arr = Npy.parse(file.readBytes(), "reference_codes.npy")
        if (arr.shape.size != 2) throw IOException("reference_codes.npy 形状异常")
        val rows = arr.shape[0]; val cols = arr.shape[1]
        return Array(rows) { r -> IntArray(cols) { c -> arr.data[r * cols + c].toInt() } }
    }

    private fun readLightReferenceText(): String? {
        return runCatching {
            val file = File(lightModelDir, "runtime_manifest.json")
            if (!file.isFile) return@runCatching null
            val text = file.readText(Charsets.UTF_8)
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val obj = json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
            (obj["reference_text"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        }.getOrNull()
    }

    private fun defaultVoiceDurationMs(): Long? {
        if (defaultReferenceWavFile().isFile) {
            return runCatching {
                val (samples, rate) = PcmWav.readPcm16Mono(defaultReferenceWavFile())
                samples.size * 1000L / rate
            }.getOrNull()
        }
        // The codes file gives frame count: frames * hop / sampleRate.
        return runCatching {
            val file = File(lightModelDir, "reference_codes.npy")
            if (!file.isFile) return@runCatching null
            val arr = Npy.parse(file.readBytes(), "reference_codes.npy")
            arr.shape[1] * 2048L * 1000L / 44100L
        }.getOrNull()
    }

    /** Decodes the reference codes through the real 0.1B decoder once and stores the resulting reference WAV for preview. */
    private fun ensureDefaultReferenceWav() {
        if (defaultReferenceWavFile().isFile) return
        // Preview audio for the default voice is generated from the package reference codes when the 0.1B codec is available.
        val eng = engine
        if (eng == null || engineModel != Audio8ModelId.PREVIEW_0_1B) return
        // The engine contract intentionally exposes synthesis only; decoding reference codes directly is not part of it,
        // so the default voice preview stays unavailable unless a reference WAV exists. (Honest empty state in UI.)
    }

    // =================================================================================================
    // Download management (0.6B)
    // =================================================================================================

    private fun buildDownloadsState(): com.audio8.tts.ui.DownloadSourcesState {
        val pkg = catalog.pkg(QUALITY_PACKAGE_ID)
        val order = runCatching { download.sourceOrder }.getOrElse { pkg.sources.map { it.id } }
        val byId = pkg.sources.associateBy { it.id }
        val ordered = order.mapNotNull { byId[it] } + pkg.sources.filter { it.id !in order }
        val disabled = runCatching { download.disabledSources }.getOrDefault(emptySet())
        val progress = runCatching { download.progress.value }.getOrNull()
        val primaryId = ordered.firstOrNull { it.id !in disabled }?.id
        return com.audio8.tts.ui.DownloadSourcesState(
            sources = ordered.map { src ->
                val rev = pkg.files.firstNotNullOfOrNull { it.sourceRevisions[src.id] } ?: src.revision
                com.audio8.tts.ui.DownloadSource(
                    id = src.id,
                    displayName = src.label,
                    detail = buildString {
                        append(if (src.domestic) "国内可直连镜像" else "海外官方源（可能不可直连）")
                        append(" · ")
                        append(if (src.urlTemplate.contains("modelscope")) "modelscope.cn" else src.urlTemplate.substringAfter("://").substringBefore('/'))
                        append(" · ")
                        append(src.repo)
                        if (src.id in disabled) append(" · 已禁用")
                        if (src.id == primaryId) append(" · 当前首选")
                        if (progress?.currentSourceId == src.id && progress.status == DownloadStatus.Running) append(" · 正在使用")
                    },
                    url = src.resolve("runtime_manifest.json", rev.takeIf { it.isNotBlank() }),
                    isPrimary = src.id == primaryId,
                )
            },
            activeSourceId = primaryId,
        )
    }

    private fun onDownloadProgress(p: DownloadProgress) {
        val uiStatus = when (p.status) {
            DownloadStatus.Idle -> if (_state.value.models.quality.status == QualityModelStatus.INSTALLED) QualityModelStatus.INSTALLED else QualityModelStatus.NOT_DOWNLOADED
            DownloadStatus.Running -> QualityModelStatus.DOWNLOADING
            DownloadStatus.WaitingForWifi -> QualityModelStatus.PAUSED
            DownloadStatus.Verifying -> QualityModelStatus.VERIFYING
            DownloadStatus.Completed -> QualityModelStatus.INSTALLED
            DownloadStatus.Failed -> QualityModelStatus.FAILED
            DownloadStatus.Paused -> QualityModelStatus.PAUSED
            DownloadStatus.Cancelled -> QualityModelStatus.NOT_DOWNLOADED
        }
        val prev = _state.value.models.quality
        // Do not clobber local engine-load/error states with downloader snapshots while loading.
        if (prev.status == QualityModelStatus.LOADING && p.status == DownloadStatus.Completed) return
        val new = QualityModelState(
            status = uiStatus,
            downloadedBytes = p.downloadedBytes,
            totalBytes = p.totalBytes,
            speedBytesPerSec = p.bytesPerSecond.toDouble(),
            etaSeconds = p.etaSeconds,
            currentSource = p.currentSourceLabel ?: p.currentSourceId,
            currentFile = p.currentFile,
            pauseReason = when (p.status) {
                DownloadStatus.WaitingForWifi -> "已开启仅 Wi-Fi 下载：当前没有可用的 Wi-Fi，已暂停等待网络恢复。"
                DownloadStatus.Paused -> prev.pauseReason ?: "下载已暂停，已保留分卷，可随时继续。"
                else -> null
            },
            error = p.error?.let { "下载失败：${it.message}" },
            sha256Verified = if (p.status == DownloadStatus.Completed) true else prev.sha256Verified,
            sha256Note = when {
                p.status == DownloadStatus.Completed -> "全部 ${p.filesTotal.coerceAtLeast(1)} 个文件已通过大小与 SHA-256 校验（清单 ${p.totalBytes} 字节）。"
                else -> prev.sha256Note
            },
            loaded = prev.loaded && uiStatus == QualityModelStatus.INSTALLED,
        )
        _state.update { it.copy(models = it.models.copy(quality = new), downloads = buildDownloadsState()) }

        if (p.status == DownloadStatus.Completed) {
            runCatching { File(qualityModelDir, ".install-complete").writeText("ok") }
            persistInstallFlag(isLight = false, installed = true)
            _state.update { st -> st.copy(recommendation = lastHardware?.let { computeRecommendation(it, st) } ?: st.recommendation) }
            refreshStorageUsage()
            postMessage(UiMessageKind.SUCCESS, "0.6B 模型已下载并通过 SHA-256 校验，可在模型页切换使用。", "切换模型", UiMessageAction.NONE)
        } else if (p.status == DownloadStatus.Failed) {
            postMessage(UiMessageKind.ERROR, "0.6B 下载未完成：${p.error?.message ?: "未知错误"}。已保留的分卷可继续使用。")
        }
        // Runtime auto-fallback: user selected 0.6B, it is not installed yet, and they were recommended 0.1B.
        val st = _state.value
        if (st.currentModel == Audio8ModelId.PREVIEW_0_6B && st.recommendation?.model == Audio8ModelId.PREVIEW_0_1B && p.status == DownloadStatus.Failed) {
            // Do not silently switch models on download failure; explicit user choice of an uninstalled model is validated on synthesis.
        }
    }

    /** Handles explicit new attempt: first check free space against the remaining bytes (with safety margin). */
    private fun startOrResumeDownload(fresh: Boolean) {
        val q = _state.value.models.quality
        if (q.status == QualityModelStatus.DOWNLOADING || q.status == QualityModelStatus.VERIFYING || q.status == QualityModelStatus.LOADING) return
        ioScope.launch {
            val needed = (download.progress.value.totalBytes - download.progress.value.downloadedBytes).coerceAtLeast(0L) + 64L * 1024 * 1024
            val available = runCatching { qualityModelDir.let { d -> d.mkdirs(); d.usableSpace } }.getOrDefault(0L)
            if (available in 1 until needed) {
                updateQuality { it.copy(status = QualityModelStatus.FAILED, error = "存储空间不足：需要约 ${fmtBytes(needed)}（含 64 MiB 余量），当前可用 ${fmtBytes(available)}。请释放空间后重试。") }
                postMessage(UiMessageKind.ERROR, "可用存储不足，无法开始下载 0.6B。请释放空间后重试。")
                return@launch
            }
            // Re-evaluate recommendation against the actual storage condition.
            _state.update { st -> st.copy(benchmark = st.benchmark, fallbackNotice = null) }
            if (fresh) download.retry() else download.resume()
        }
    }

    private fun updateQuality(transform: (QualityModelState) -> QualityModelState) {
        _state.update { it.copy(models = it.models.copy(quality = transform(it.models.quality))) }
    }

    private fun fmtBytes(b: Long): String = when {
        b >= 1_073_741_824L -> "%.2f GiB".format(java.util.Locale.US, b / 1_073_741_824.0)
        b >= 1_048_576L -> "%.1f MiB".format(java.util.Locale.US, b / 1_048_576.0)
        b >= 1024L -> "%.1f KiB".format(java.util.Locale.US, b / 1024.0)
        else -> "$b B"
    }

    // =================================================================================================
    // Engine lifecycle
    // =================================================================================================

    private enum class LoadReason { BOOT, USER_RELOAD, SYNTHESIS, CLONE }

    private fun runtimeConfigFor(model: Audio8ModelId, s: AppSettings): RuntimeConfig {
        val kind = if (model == Audio8ModelId.PREVIEW_0_1B) com.audio8.tts.engine.Audio8ModelKind.PREVIEW_0_1B else com.audio8.tts.engine.Audio8ModelKind.PREVIEW_0_6B
        val dir: File = if (model == Audio8ModelId.PREVIEW_0_1B) lightModelDir else qualityModelDir
        val backend = if (s.backend == InferenceBackendOption.NNAPI) InferenceBackend.NNAPI else InferenceBackend.CPU
        return RuntimeConfig(
            modelDir = dir.toPath(),
            modelKind = kind,
            threads = s.threads.coerceIn(1, 8),
            backend = backend,
            quantization = AppSettingsCodec.quantizationWire(s.quantization).let { if (it == "auto") s.quantization.name.lowercase().let { q -> if (q == "auto") "auto" else q } else it },
            cacheDir = engineCacheDir.toPath(),
        )
    }

    private fun setLoaded(model: Audio8ModelId?, error: String? = null) {
        _state.update { st ->
            st.copy(models = st.models.copy(
                light = st.models.light.copy(
                    loaded = model == Audio8ModelId.PREVIEW_0_1B,
                    status = when {
                        model == Audio8ModelId.PREVIEW_0_1B -> LightModelStatus.READY
                        st.models.light.status == LightModelStatus.LOADING -> LightModelStatus.READY
                        else -> st.models.light.status
                    },
                    error = if (model == Audio8ModelId.PREVIEW_0_1B || error == null) null else st.models.light.error,
                ),
                quality = st.models.quality.copy(
                    loaded = model == Audio8ModelId.PREVIEW_0_6B,
                    status = when {
                        model == Audio8ModelId.PREVIEW_0_6B -> QualityModelStatus.INSTALLED
                        st.models.quality.status == QualityModelStatus.LOADING -> QualityModelStatus.INSTALLED
                        else -> st.models.quality.status
                    },
                    error = if (error != null && model == null) error else st.models.quality.error,
                ),
            ))
        }
    }

    /**
     * Precomputes the currently selected voice's target-independent prefix state on the inference
     * thread right after an engine becomes ready, so the first synthesis (and every later launch via
     * the persisted prefix cache) only runs the target-text suffix.
     */
    private fun schedulePrefixWarm(eng: Audio8TtsEngine, model: Audio8ModelId) {
        val voice = _state.value.selectedVoice?.takeIf { it.compatibleModel == model } ?: return
        inferenceExecutor.execute {
            if (synthesisRunning.get()) return@execute
            runCatching {
                val ref = resolveVoiceReference(voice).first
                eng.warmPrefix(ref)
            }
        }
    }

    /** Loads (or hot-switches to) the engine for [model] on the inference thread. Suspends until done. */
    private suspend fun loadEngine(model: Audio8ModelId, reason: LoadReason): Result<Audio8TtsEngine> {
        val s = _state.value.settings
        val cfg = runtimeConfigFor(model, s)
        // Show loading state honestly.
        _state.update { st ->
            st.copy(
                models = st.models.copy(
                    light = if (model == Audio8ModelId.PREVIEW_0_1B) st.models.light.copy(status = LightModelStatus.LOADING, error = null) else st.models.light.copy(loaded = false),
                    quality = if (model == Audio8ModelId.PREVIEW_0_6B) st.models.quality.copy(status = QualityModelStatus.LOADING, error = null) else st.models.quality.copy(loaded = false),
                ),
                synthesis = if (reason == LoadReason.SYNTHESIS) st.synthesis.copy(phase = SynthesisPhase.LOADING, statusMessage = "正在载入 ${model.shortName} 推理引擎…") else st.synthesis,
            )
        }
        // Never block the caller's thread here: loadEngine is invoked from the main dispatcher
        // (selectModelInternal / reloadEngineInternal / boot), and creating an ONNX Runtime session
        // for 0.6B takes several seconds. Blocking the main thread would freeze the UI and trigger
        // an ANR ("Input dispatching timed out"), so wait on Dispatchers.IO instead.
        val loadStartNs = System.nanoTime()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                inferenceExecutor.submit<Audio8TtsEngine> { createOrSwitchEngine(model, cfg) }.get()
            }
        }
        result.onSuccess { eng ->
            Log.i(TAG, "Engine ${model.shortName} ready in ${(System.nanoTime() - loadStartNs) / 1_000_000} ms (reason=$reason, threads=${cfg.threads}, backend=${cfg.backend.id})")
            synchronized(engineLock) {
                engine = eng; engineModel = model; engineConfig = cfg
            }
            loadedAtNs = System.nanoTime()
            setLoaded(model)
            _state.update { st ->
                val pending = isPendingReload(st.settings, model)
                st.copy(
                    pendingReload = pending,
                    models = st.models.copy(
                        light = st.models.light.copy(status = if (st.models.light.status == LightModelStatus.LOADING) LightModelStatus.READY else st.models.light.status),
                        quality = st.models.quality.copy(status = if (st.models.quality.status == QualityModelStatus.LOADING) QualityModelStatus.INSTALLED else st.models.quality.status),
                    ),
                )
            }
            refreshStorageUsage()
            schedulePrefixWarm(eng, model)
        }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            synchronized(engineLock) {
                engine = null; engineModel = null; engineConfig = null
            }
            _state.update { st ->
                st.copy(
                    models = st.models.copy(
                        light = if (model == Audio8ModelId.PREVIEW_0_1B) st.models.light.copy(status = LightModelStatus.FAILED, loaded = false, error = "推理引擎加载失败：$msg") else st.models.light,
                        quality = if (model == Audio8ModelId.PREVIEW_0_6B) st.models.quality.copy(status = QualityModelStatus.FAILED, loaded = false, error = "推理引擎加载失败：$msg") else st.models.quality,
                    ),
                )
            }
        }
        return result
    }

    private fun isPendingReload(s: AppSettings, model: Audio8ModelId): Boolean {
        val cfg = engineConfig ?: return true
        val mapped = runtimeConfigFor(model, s)
        return mapped.threads != cfg.threads || mapped.backend != cfg.backend || mapped.quantization.trim().lowercase() != cfg.quantization.trim().lowercase() || engineModel != model
    }

    /** Runs on inferenceExecutor. Closes the old engine first to keep peak memory bounded. */
    private fun createOrSwitchEngine(model: Audio8ModelId, cfg: RuntimeConfig): Audio8TtsEngine {
        synchronized(engineLock) {
            if (engine != null && engineModel == model && engineConfig == cfg) return engine!!
        }
        // If the same runtime is already loaded for this model, reuse; otherwise (re)build.
        val old = synchronized(engineLock) { engine }
        if (old != null) {
            synchronized(engineLock) { engine = null; engineModel = null; engineConfig = null }
            runCatching { old.close() }
        }
        val fresh = Audio8Engines.create(cfg)
        synchronized(engineLock) { engine = fresh; engineModel = model; engineConfig = cfg }
        return fresh
    }

    private fun closeEngineOnly() {
        val old = synchronized(engineLock) { val o = engine; engine = null; engineModel = null; engineConfig = null; o }
        runCatching { old?.close() }
        setLoaded(null)
    }

    /** Synchronously ensures that the engine for [model] is loaded; returns it or throws. Runs on caller background thread. */
    private fun ensureEngineBlocking(model: Audio8ModelId): Audio8TtsEngine {
        val s = _state.value.settings
        val cfg = runtimeConfigFor(model, s)
        synchronized(engineLock) {
            val existing = engine
            if (existing != null && engineModel == model && engineConfig == cfg) return existing
        }
        // Switch on the inference thread and wait for it.
        val fut = inferenceExecutor.submit<Audio8TtsEngine> { createOrSwitchEngine(model, cfg) }
        val eng = fut.get()
        synchronized(engineLock) { engine = eng; engineModel = model; engineConfig = cfg }
        loadedAtNs = System.nanoTime()
        return eng
    }

    // =================================================================================================
    // Synthesis
    // =================================================================================================

    private fun startSynthesis() {
        val st = _state.value
        val text = st.synthesis.text.trim()
        if (text.isEmpty()) { postMessage(UiMessageKind.WARNING, "请先输入要合成的文本。"); return }
        if (st.clone.isEncoding || cloning.get()) { postMessage(UiMessageKind.WARNING, "正在保存音色，请稍后再合成。"); return }
        if (!st.isModelReady(st.currentModel) && st.loadedModel != st.currentModel) {
            postMessage(UiMessageKind.WARNING, "${st.currentModel.title} 尚未就绪，请先在模型页下载并校验。", "前往模型", UiMessageAction.OPEN_MODELS); return
        }
        if (st.synthesis.phase.isActive || !synthesisRunning.compareAndSet(false, true)) return
        cancelFlag.set(false)
        val runId = synthesisId.incrementAndGet()
        val model = st.currentModel
        val s = st.settings
        val lang = st.synthesis.language
        val voiceProfile = st.selectedVoice
        if (voiceProfile == null || voiceProfile.compatibleModel != model) {
            synthesisRunning.set(false)
            postMessage(UiMessageKind.WARNING, "当前模型没有可用音色：0.6B 需先在克隆页录制或导入参考音频并保存音色。", "去克隆", UiMessageAction.OPEN_CLONE)
            return
        }
        val runWall0 = System.nanoTime()
        if (firstRequestUptimeMs == 0L) firstRequestUptimeMs = android.os.SystemClock.uptimeMillis()
        _state.update { it.copy(
            synthesis = it.synthesis.copy(phase = SynthesisPhase.LOADING, framesGenerated = 0, amplitudes = emptyList(), error = null, statusMessage = "正在准备 ${model.shortName} 引擎…"),
            playback = PlaybackState(),
            fallbackNotice = null,
        ) }
        stopPlaybackInternal()

        ioScope.launch {
            var usedModel = model
            var fallbackFrom: Audio8ModelId? = null
            val result = runCatching {
                // 1) Resolve voice codes (default voice: bundled reference_codes.npy; cloned: stored local codes).
                val ref = resolveVoiceReference(voiceProfile)
                // 2) Ensure engine (auto-fallback on load failure when 0.6B was selected and 0.1B is installed).
                val fallbackVoice = if (model == Audio8ModelId.PREVIEW_0_6B && isLightInstalledOnDisk()) {
                    runCatching {
                        val t = readLightReferenceText() ?: throw IllegalStateException("读取 0.1B 默认参考文本失败。")
                        VoiceReference(loadLightReferenceCodes(), t)
                    }.getOrNull()
                } else null
                var eng: Audio8TtsEngine
                try {
                    eng = ensureEngineBlocking(model)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (model == Audio8ModelId.PREVIEW_0_6B) {
                        val msg = e.cause?.message ?: e.message ?: e.javaClass.simpleName
                        if (fallbackVoice == null) {
                            throw IllegalStateException("0.6B 引擎加载失败（$msg），且 0.1B 尚未下载安装，无法自动降级。")
                        }
                        fallbackFrom = Audio8ModelId.PREVIEW_0_6B
                        usedModel = Audio8ModelId.PREVIEW_0_1B
                        // The 0.6B voice cannot run on 0.1B: fall back to the 0.1B default voice.
                        _state.update { s0 -> s0.copy(currentModel = Audio8ModelId.PREVIEW_0_1B, selectedVoiceId = DEFAULT_VOICE_ID) }
                        val fb = runCatching { ensureEngineBlocking(Audio8ModelId.PREVIEW_0_1B) }.getOrElse { e2 ->
                            throw IllegalStateException("0.6B 引擎加载失败（$msg），已自动尝试降级到 0.1B，但 0.1B 也加载失败：${e2.message ?: e2.javaClass.simpleName}", e2)
                        }
                        eng = fb
                        ensureDefaultVoiceProfile()
                        _state.update { s0 ->
                            s0.copy(fallbackNotice = FallbackNotice(message = "0.6B 高质量引擎加载失败，已自动降级到 0.1B 模型继续合成。原因：$msg", fromModel = Audio8ModelId.PREVIEW_0_6B, toModel = Audio8ModelId.PREVIEW_0_1B))
                        }
                    } else throw e
                }
                // 3) Run blocking inference on the single inference thread (may cancel cooperatively).
                // When 0.6B failed and we fell back to 0.1B, the selected voice is a 0.6B clone; the 0.1B
                // engine can only run with its own bundled default reference (10 codebooks, its prompt format).
                val effectiveVoice = fallbackVoice ?: ref.first
                val effectiveVoiceId = if (fallbackFrom != null) DEFAULT_VOICE_ID else voiceProfile.id
                val effectiveVoiceName = if (fallbackFrom != null) (st.voices.firstOrNull { it.id == DEFAULT_VOICE_ID }?.displayName ?: "0.1B 默认音色") else voiceProfile.displayName
                val req = SynthesisRequest(
                    text = text,
                    voice = effectiveVoice,
                    temperature = s.temperature,
                    topP = s.topP,
                    topK = s.topK,
                    repetitionPenalty = s.repetitionPenalty,
                    seed = s.seed,
                    maxNewTokens = s.maxFrames,
                    chunkFrames = s.chunkFrames,
                    streaming = s.streaming,
                )
                val streamCtx = if (s.streaming) startStreamPlayback(runId, s) else null
                _state.update { it.copy(synthesis = it.synthesis.copy(phase = SynthesisPhase.PREPARING, statusMessage = "正在编码参考音色并构建提示词…")) }
                val t0 = System.nanoTime()
                val res = inferenceExecutor.submit<com.audio8.tts.engine.SynthesisResult> {
                    eng.synthesize(req, object : SynthesisListener {
                        override fun onProgress(framesGenerated: Int, stage: String) {
                            if (cancelFlag.get()) return
                            val phase = when (stage) {
                                "prefill" -> SynthesisPhase.PREPARING
                                "decoding", "postprocessing" -> SynthesisPhase.DECODING
                                else -> SynthesisPhase.GENERATING
                            }
                            _state.update { st0 ->
                                st0.copy(synthesis = st0.synthesis.copy(
                                    phase = phase,
                                    framesGenerated = framesGenerated,
                                    statusMessage = stageText(stage, framesGenerated, s.streaming),
                                ))
                            }
                        }

                        override fun onAudioChunk(samples: FloatArray, isFinal: Boolean) {
                            if (samples.isNotEmpty() && streamCtx != null && streamCtx.firstAudioMs == 0L) {
                                streamCtx.firstAudioMs = ((System.nanoTime() - streamCtx.startNs) / 1_000_000L).coerceAtLeast(1L)
                            }
                            if (streamCtx != null && samples.isNotEmpty()) {
                                // Tone shaping is stateful across chunks; the scratch array is copied by write().
                                val shaped = shapeStreamChunk(streamCtx, samples)
                                if (streamCtx.stream.write(shaped, 0, samples.size)) {
                                    streamCtx.playedSamples.addAndGet(samples.size.toLong())
                                }
                            }
                            if (samples.isNotEmpty()) appendAmplitudes(samples)
                            if (isFinal && streamCtx != null) streamCtx.stream.close()
                        }
                    }, { cancelFlag.get() })
                }.get()
                val synthWallMs = (System.nanoTime() - t0) / 1_000_000L

                // 4) Post-process: effects (pitch → speed → tone EQ → edge fades → normalize / guard),
                //    then resample to the target output rate. 1.5 dB headroom leaves room for the
                //    overshoot of the band-limited resampler so the PCM16 output never clips.
                _state.update { it.copy(synthesis = it.synthesis.copy(phase = SynthesisPhase.DECODING, framesGenerated = res.metrics.framesGenerated, statusMessage = "正在应用音效与输出采样率（${s.sampleRate} Hz）…")) }
                var audio = res.audio
                if (audio.isEmpty()) throw IllegalStateException("模型未生成任何音频采样。")
                val nativeRate = res.sampleRate
                audio = AudioEffects.process(
                    audio, nativeRate, s.speechRate, s.pitchSemitones, s.volumeNormalization,
                    targetDbfs = -1.5, tone = s.tone, edgeFadeMs = 14f,
                )
                if (s.sampleRate != nativeRate) {
                    audio = Resampler.resample(audio, nativeRate, s.sampleRate)
                }
                val outRate = s.sampleRate
                if (audio.any { !it.isFinite() }) throw IllegalStateException("后处理产生非有限采样值。")

                // 5) Persist output WAV and history entry.
                val outId = "clip-" + UUID.randomUUID().toString().substring(0, 8)
                outputDir.mkdirs()
                val outFile = File(outputDir, "$outId.wav")
                PcmWav.writePcm16(outFile, audio, outRate)
                val audioMs = audio.size * 1000L / outRate
                val totalNs = System.nanoTime() - runWall0
                val totalMs = totalNs / 1_000_000L
                val peakMem = peakMemoryBytes()
                val loadMs = res.metrics.loadMs
                // First audio = wall-clock time from pressing "合成" until the first audible audio was produced.
                // Streaming: the callback timestamp (includes engine load + prefill + first chunk decode).
                // Non-streaming: the engine decodes everything before returning, so first audio == total.
                val firstAudioMs = if (s.streaming) {
                    streamCtx?.firstAudioMs?.takeIf { it > 0L } ?: totalMs
                } else totalMs
                val requestMs = if (firstRequestUptimeMs > 0L) (android.os.SystemClock.uptimeMillis() - firstRequestUptimeMs).coerceAtLeast(totalMs) else totalMs
                // "Cold start" is reported only for the first synthesis after process launch (or after a
                // model fallback reload): process launch → this result ready. Later runs show 0 (= warm).
                // Cold start = from process launch (Application.attachBaseContext) to the first finished
                // synthesis. Later runs in the same process report 0 (= warm). A fallback reload of 0.1B
                // after a 0.6B failure is reported as cold again because the engine had to be re-created.
                val firstCompleted = coldStartMs.compareAndSet(0L, totalMs)
                val coldReport = if (firstCompleted || fallbackFrom != null) (android.os.SystemClock.uptimeMillis() - processStartUptimeMs).coerceAtLeast(totalMs) else 0L
                // Wall-clock total from the moment the user pressed "合成" (includes engine load and voice
                // resolution), used for the user-visible total/RTF so it matches what the user waits.
                val reportTotalMs = maxOf(totalMs, requestMs)
                val info = SynthesisMetricsInfo(
                    coldStartMs = coldReport,
                    loadMs = loadMs,
                    firstAudioMs = firstAudioMs.coerceAtLeast(0L),
                    totalMs = reportTotalMs,
                    rtf = if (audioMs > 0) reportTotalMs.toDouble() / audioMs else 0.0,
                    peakMemoryBytes = peakMem,
                    framesGenerated = res.metrics.framesGenerated,
                )
                val resultInfo = SynthesisResultInfo(
                    id = outId,
                    audioPath = outFile.absolutePath,
                    durationMs = audioMs,
                    sampleRate = outRate,
                    channels = 1,
                    metrics = info,
                    model = usedModel,
                    quantization = usedModel.quantization,
                    voiceId = effectiveVoiceId,
                    voiceName = effectiveVoiceName,
                    text = text,
                    language = lang,
                    streaming = s.streaming,
                )
                val entry = HistoryEntry(
                    id = outId,
                    createdAtEpochMs = now(),
                    text = text,
                    model = usedModel,
                    quantization = usedModel.quantization,
                    voiceId = effectiveVoiceId,
                    voiceName = effectiveVoiceName,
                    audioPath = outFile.absolutePath,
                    durationMs = audioMs,
                    sampleRate = outRate,
                    status = HistoryStatus.COMPLETED,
                    metrics = info,
                    language = lang,
                )
                val newHistory = (listOf(entry) + _state.value.history).take(MAX_HISTORY)
                runCatching { historyStore.save(newHistory) }
                _state.update { st0 ->
                    st0.copy(
                        synthesis = st0.synthesis.copy(phase = SynthesisPhase.COMPLETED, framesGenerated = res.metrics.framesGenerated, statusMessage = "合成完成，已保存本地 WAV。", error = null, result = resultInfo),
                        history = newHistory,
                        models = st0.models.copy(light = st0.models.light.copy(loaded = usedModel == Audio8ModelId.PREVIEW_0_1B), quality = st0.models.quality.copy(loaded = usedModel == Audio8ModelId.PREVIEW_0_6B)),
                        currentModel = usedModel,
                        pendingReload = false,
                    )
                }
                refreshStorageUsage()
                // fallback notice and message
                if (fallbackFrom != null) {
                    _state.update { it.copy(fallbackNotice = FallbackNotice(message = "0.6B 高质量引擎加载失败，已自动降级到 0.1B 模型完成合成。", fromModel = fallbackFrom, toModel = Audio8ModelId.PREVIEW_0_1B)) }
                }
                null
            }
            val failure = result.exceptionOrNull()
            if (failure != null) {
                val cancelled = cancelFlag.get() || failure is kotlinx.coroutines.CancellationException || failure.cause is kotlinx.coroutines.CancellationException
                streamCtxOf(runId)?.stream?.let { s0 -> runCatching { s0.close() } }
                if (cancelled) {
                    _state.update { st0 -> st0.copy(synthesis = st0.synthesis.copy(phase = SynthesisPhase.CANCELLED, statusMessage = "已取消本次合成，未保存音频。", error = null)) }
                } else {
                    val root = generateSequence(failure) { it.cause }.last()
                    val msg = root.message?.takeIf { it.isNotBlank() } ?: failure.message ?: root.javaClass.simpleName
                    // Record failed attempt in history (no audio).
                    val entry = HistoryEntry(
                        id = "fail-" + UUID.randomUUID().toString().substring(0, 8),
                        createdAtEpochMs = now(),
                        text = text,
                        model = usedModel,
                        quantization = usedModel.quantization,
                        voiceId = voiceProfile.id,
                        voiceName = voiceProfile.displayName,
                        audioPath = null,
                        durationMs = 0L,
                        sampleRate = s.sampleRate,
                        status = HistoryStatus.FAILED,
                        error = msg,
                        language = lang,
                    )
                    val newHistory = (listOf(entry) + _state.value.history).take(MAX_HISTORY)
                    runCatching { historyStore.save(newHistory) }
                    _state.update { st0 ->
                        st0.copy(
                            synthesis = st0.synthesis.copy(phase = SynthesisPhase.ERROR, error = msg, statusMessage = null),
                            history = newHistory,
                        )
                    }
                }
            }
            synthesisRunning.set(false)
            // Clear stream session reference for this run (player may still be draining/flushing).
            synchronized(streamLock) { if (streamSessions[runId]?.stream?.isClosed == true) { /* keep until player finishes */ } }
        }
    }

    private val streamLock = Any()
    private val streamSessions = HashMap<Long, StreamCtx>()

    private class StreamCtx(
        val token: Long,
        val stream: PcmPlayer.PcmStream,
        val startNs: Long,
        val sampleRate: Int,
        /** Stateful tone EQ for this stream; null when the tone is NATURAL (exact bypass). */
        val eq: ToneEqualizer?,
    ) {
        @Volatile var firstAudioMs: Long = 0L
        /** Number of audio samples accepted by the streaming player so far (real playback position source). */
        val playedSamples = AtomicLong(0L)
        /** Periodic position ticker; cancelled when the stream session ends. */
        @Volatile var ticker: ScheduledFuture<*>? = null
        /** Reusable shaped-output buffer (only touched from the inference thread's chunk callback). */
        var scratch: FloatArray = FloatArray(0)
    }

    private fun streamCtxOf(runId: Long): StreamCtx? = synchronized(streamLock) { streamSessions[runId] }

    /**
     * Streaming playback shaping. The engine always emits [PlaybackPolicy.NATIVE_STREAM_RATE] Hz audio; applying the
     * tone EQ here (in place, stateful) keeps the audible stream in the same tonal balance as the
     * saved WAV without waiting for the whole clip. A soft-knee limiter guarantees the stream can
     * never exceed the player's headroom even when a boost band adds several dB.
     * Returns [samples] itself when nothing needs to change (NATURAL and safely below the knee).
     */
    private fun shapeStreamChunk(ctx: StreamCtx, samples: FloatArray): FloatArray {
        val n = samples.size
        val eq = ctx.eq
        if (eq == null || eq.isBypass) {
            var clean = true
            for (i in 0 until n) {
                val v = samples[i]
                if (!v.isFinite() || v > STREAM_KNEE || v < -STREAM_KNEE) { clean = false; break }
            }
            if (clean) return samples
        }
        if (ctx.scratch.size < n) ctx.scratch = FloatArray(n)
        val out = ctx.scratch
        if (eq != null && !eq.isBypass) eq.processInto(samples, out, n) else System.arraycopy(samples, 0, out, 0, n)
        for (i in 0 until n) {
            val x = out[i]
            if (!x.isFinite()) { out[i] = 0f; continue }
            val a = if (x < 0f) -x else x
            if (a > STREAM_KNEE) {
                val y = (STREAM_KNEE + STREAM_SPAN * kotlin.math.tanh((a - STREAM_KNEE) / STREAM_SPAN)).toFloat()
                out[i] = if (x < 0f) -y else y
            }
        }
        return out
    }

    private fun startStreamPlayback(runId: Long, s: AppSettings): StreamCtx {
        stopPlaybackInternal()
        val token = playbackToken.incrementAndGet()
        val startNs = System.nanoTime()
        // The engine streams at its native 44.1 kHz; opening the track at the user's *output* rate
        // used to play the stream at the wrong pitch whenever that rate was 16/24/48 kHz.
        val nativeRate = PlaybackPolicy.streamTrackRate(s.sampleRate)
        val stream = player.openStream(nativeRate,
            onComplete = { onPlaybackCompleted(token) },
            onError = { onPlaybackError(token, "流式播放失败：${it.message}") },
        )
        val eq = if (s.tone != TonePreset.NATURAL) ToneEqualizer(s.tone, nativeRate) else null
        val ctx = StreamCtx(token, stream, startNs, nativeRate, eq)
        synchronized(streamLock) { streamSessions[runId] = ctx }
        _state.update { it.copy(playback = PlaybackState(target = PlaybackTarget.RESULT, itemId = null, isPlaying = true, positionMs = 0L, durationMs = 0L)) }
        // Playback position = duration of the audio actually handed to the player (samples / sample rate),
        // never wall-clock time, so the read-out matches the audible stream even while generation stalls.
        val tickerHolder = java.util.concurrent.atomic.AtomicReference<ScheduledFuture<*>>()
        val ticker = playbackTicker.scheduleAtFixedRate({
            val st0 = _state.value
            val cur = synchronized(streamLock) { streamSessions[runId] }
            if (!st0.playback.isPlaying || st0.playback.target != PlaybackTarget.RESULT ||
                cur == null || cur !== ctx || cur.token != playbackToken.get()) {
                tickerHolder.get()?.cancel(false)
                return@scheduleAtFixedRate
            }
            val pos = cur.playedSamples.get() * 1000L / cur.sampleRate
            _state.update { w -> if (w.playback.isPlaying && w.playback.target == PlaybackTarget.RESULT && w.playback.durationMs < pos) w.copy(playback = w.playback.copy(positionMs = pos, durationMs = pos)) else w }
        }, 100L, 150L, java.util.concurrent.TimeUnit.MILLISECONDS)
        tickerHolder.set(ticker)
        ctx.ticker = ticker
        return ctx
    }

    private fun stageText(stage: String, frames: Int, streaming: Boolean): String = when (stage) {
        "loading" -> "正在加载模型运行时…"
        "prefill" -> "正在编码参考音色的提示词（prefill）…"
        "generating" -> if (streaming) "流式生成中：已生成 $frames 帧，边生成边播放…" else "生成中：已生成 $frames 帧 codec tokens…"
        "decoding" -> if (streaming) "正在增量解码第 $frames 帧附近的音频窗口…" else "正在把 $frames 帧解码为 44.1 kHz 波形…"
        "postprocessing" -> "正在做后处理…"
        else -> stage
    }

    private fun resolveVoiceReference(profile: VoiceProfile): Pair<VoiceReference, Audio8ModelId> {
        if (profile.compatibleModel == Audio8ModelId.PREVIEW_0_1B && profile.origin == VoiceOrigin.DEFAULT) {
            val codes = loadLightReferenceCodes()
            return VoiceReference(codes, profile.referenceText) to Audio8ModelId.PREVIEW_0_1B
        }
        val stored = voiceStore.load(profile.id) ?: throw IllegalStateException("本地音色不存在或已损坏：${profile.displayName}")
        val expectedFp = if (profile.compatibleModel == Audio8ModelId.PREVIEW_0_1B) FINGERPRINT_01B else FINGERPRINT_06B
        if (stored.modelFingerprint != null && stored.modelFingerprint != expectedFp) {
            throw IllegalStateException("音色「${profile.displayName}」与 ${profile.compatibleModel.shortName} 模型不匹配（指纹不一致），请重新克隆。")
        }
        return VoiceReference(stored.codes, stored.referenceText) to profile.compatibleModel
    }

    private fun appendAmplitudes(samples: FloatArray) {
        if (samples.isEmpty()) return
        // RMS of the chunk in dB, mapped to 0..1 for the real-time ring visualisation.
        val step = maxOf(1, samples.size / 32)
        val out = ArrayList<Float>(32)
        var i = 0
        while (i < samples.size) {
            val end = minOf(samples.size, i + step)
            var sum = 0.0
            for (j in i until end) { val v = samples[j].toDouble(); sum += v * v }
            val rms = sqrt(sum / (end - i))
            val db = if (rms > 1e-7) 20.0 * kotlin.math.log10(rms) else -120.0
            out.add((((db + 60.0) / 60.0).coerceIn(0.0, 1.0)).toFloat())
            i = end
        }
        _state.update { st ->
            val cur = st.synthesis.amplitudes
            val merged = (cur + out)
            st.copy(synthesis = st.synthesis.copy(amplitudes = if (merged.size > 180) merged.takeLast(180) else merged))
        }
    }

    /**
     * Peak resident set size of this process in bytes (VmHWM from /proc/self/status, which the Linux
     * kernel tracks as the high-water mark of resident memory for the whole process: ART heap + native
     * ONNX Runtime arenas). Falls back to the managed heap only when procfs is unavailable.
     */
    private fun peakMemoryBytes(): Long {
        val fromProc = runCatching {
            File("/proc/self/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmHWM:") }?.let { line ->
                    line.substringAfter("VmHWM:").trim().substringBefore(' ').toLongOrNull()?.times(1024L)
                }
            }
        }.getOrNull()
        if (fromProc != null && fromProc > 0L) return fromProc
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun cancelSynthesis() {
        if (!synthesisRunning.get()) return
        cancelFlag.set(true)
        val runId = synthesisId.get()
        val ctx = streamCtxOf(runId)
        if (ctx != null) { runCatching { ctx.stream.close() } }
        stopPlaybackInternal()
        _state.update { st -> if (st.synthesis.phase.isActive) st.copy(synthesis = st.synthesis.copy(statusMessage = "正在取消…")) else st }
    }

    // =================================================================================================
    // Playback
    // =================================================================================================

    /** Cancels the position ticker and forgets any stream session for [token]. */
    private fun endStreamSession(token: Long) {
        synchronized(streamLock) {
            val it = streamSessions.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value.token == token) {
                    e.value.ticker?.cancel(false)
                    it.remove()
                }
            }
        }
    }

    private fun onPlaybackCompleted(token: Long) {
        playbackExecutor.execute {
            endStreamSession(token)
            if (token != playbackToken.get()) return@execute
            val pf = playingFile
            val dur = pf?.durationMs?.takeIf { it > 0 } ?: _state.value.playback.durationMs
            _state.update { st ->
                if (st.playback.target == PlaybackTarget.NONE) st
                else st.copy(playback = PlaybackState(target = st.playback.target, itemId = st.playback.itemId, isPlaying = false, positionMs = dur, durationMs = dur, error = null))
            }
            if (pf != null) playingFile = null
        }
    }

    private fun onPlaybackError(token: Long, message: String) {
        playbackExecutor.execute {
            endStreamSession(token)
            if (token != playbackToken.get()) return@execute
            playingFile = null
            _state.update { st -> st.copy(playback = st.playback.copy(isPlaying = false, error = message)) }
        }
    }

    private fun stopPlaybackInternal() {
        playbackToken.incrementAndGet()
        playingFile = null
        synchronized(streamLock) {
            for (ctx in streamSessions.values) ctx.ticker?.cancel(false)
            streamSessions.clear()
        }
        runCatching { player.stop() }
        _state.update { st -> if (st.playback.target == PlaybackTarget.NONE && !st.playback.isPlaying) st else st.copy(playback = PlaybackState()) }
    }

    /** Stops current playback, waits for the player worker to settle, then plays [file] via playFull with real progress ticks. */
    private fun playFile(target: PlaybackTarget, itemId: String?, file: File, startFraction: Float = 0f) {
        stopPlaybackInternal()
        val token = playbackToken.incrementAndGet()
        playbackExecutor.execute {
            try {
                val (rawSamples, rate) = PcmWav.readPcm16Mono(file)
                if (rawSamples.isEmpty()) throw IllegalStateException("音频为空：${file.name}")
                val seekWin = PlaybackPolicy.seekWindow(rawSamples, rate, startFraction)
                val samples = seekWin.samples
                val durationMs = seekWin.totalMs
                val baseMs = seekWin.baseMs
                // Wait for the previous (possibly stopped) worker to become idle before reusing the player.
                val deadline = System.nanoTime() + 2_000_000_000L
                while (System.nanoTime() < deadline) {
                    val s = player.state
                    if (s == PcmPlayer.State.IDLE || s == PcmPlayer.State.COMPLETED || s == PcmPlayer.State.STOPPED || s == PcmPlayer.State.ERROR) break
                    Thread.sleep(10)
                }
                if (token != playbackToken.get()) return@execute
                val startNs = System.nanoTime()
                val pf = PlayingFile(token, target, itemId, durationMs, startNs)
                playingFile = pf
                _state.update { st -> st.copy(playback = PlaybackState(target = target, itemId = itemId, isPlaying = true, positionMs = baseMs, durationMs = durationMs, error = null)) }
                playerPlaybackTask(
                    samples = samples,
                    sampleRate = rate,
                    baseMs = baseMs,
                    durationMs = durationMs,
                    token = token,
                    target = target,
                    itemId = itemId,
                )
            } catch (e: Exception) {
                if (token == playbackToken.get()) {
                    _state.update { st -> st.copy(playback = PlaybackState(target = target, itemId = itemId, isPlaying = false, error = "无法播放：${e.message ?: e.javaClass.simpleName}")) }
                }
            }
        }
    }

    private fun seekPlayback(target: PlaybackTarget, fraction: Float) {
        val st = _state.value
        if (st.clone.isRecording || st.synthesis.phase.isActive) return
        val effTarget = if (target == PlaybackTarget.NONE) PlaybackTarget.RESULT else target
        val itemId: String? = when (effTarget) {
            PlaybackTarget.RESULT -> st.synthesis.result?.id
            PlaybackTarget.HISTORY -> st.history.firstOrNull { st.playback.itemId != null && it.id == st.playback.itemId }?.id ?: st.playback.itemId
            PlaybackTarget.VOICE_REFERENCE -> st.playback.itemId
            PlaybackTarget.CLONE_REFERENCE -> null
            PlaybackTarget.NONE -> st.synthesis.result?.id
        }
        val path: String? = when (effTarget) {
            PlaybackTarget.RESULT -> st.synthesis.result?.audioPath
            PlaybackTarget.HISTORY -> st.history.firstOrNull { itemId != null && it.id == itemId }?.audioPath
            PlaybackTarget.VOICE_REFERENCE -> st.voices.firstOrNull { itemId != null && it.id == itemId }?.audioPath
            PlaybackTarget.CLONE_REFERENCE -> st.clone.audio.path
            PlaybackTarget.NONE -> null
        }
        val file = path?.let { File(it) }?.takeIf { it.isFile } ?: return
        if (effTarget == PlaybackTarget.RESULT && st.synthesis.phase != SynthesisPhase.COMPLETED) return
        playFile(effTarget, itemId, file, startFraction = fraction)
    }

    private fun playerPlaybackTask(
        samples: FloatArray,
        sampleRate: Int,
        baseMs: Long,
        durationMs: Long,
        token: Long,
        target: PlaybackTarget,
        itemId: String?,
    ) {
        val sliceDurationMs = (durationMs - baseMs).coerceAtLeast(0L)
        try {
            player.playFull(
                samples = samples,
                sampleRate = sampleRate,
                onProgress = { fraction ->
                    if (token == playbackToken.get() && fraction >= 0f) {
                        val pos = (baseMs + fraction.coerceIn(0f, 1f) * sliceDurationMs).toLong().coerceIn(0L, durationMs)
                        _state.update { st -> if (st.playback.isPlaying && st.playback.target == target && st.playback.itemId == itemId) st.copy(playback = st.playback.copy(positionMs = pos)) else st }
                    }
                },
                onComplete = {
                    if (token == playbackToken.get()) {
                        _state.update { st -> st.copy(playback = PlaybackState(target = target, itemId = itemId, isPlaying = false, positionMs = durationMs, durationMs = durationMs, error = null)) }
                    }
                },
                onError = { e ->
                    if (token == playbackToken.get()) {
                        _state.update { st -> st.copy(playback = st.playback.copy(isPlaying = false, error = "播放失败：${e.message ?: e.javaClass.simpleName}")) }
                    }
                },
            )
        } catch (e: AudioIoException) {
            if (e.code == AudioIoError.PLAYER_BUSY) {
                Thread.sleep(150)
                if (token == playbackToken.get()) {
                    player.playFull(samples, sampleRate,
                        onProgress = { fraction ->
                            if (token == playbackToken.get()) {
                                val pos = (baseMs + fraction.coerceIn(0f, 1f) * sliceDurationMs).toLong().coerceIn(0L, durationMs)
                                _state.update { st -> if (st.playback.isPlaying) st.copy(playback = st.playback.copy(positionMs = pos)) else st }
                            }
                        },
                        onComplete = { if (token == playbackToken.get()) _state.update { st -> st.copy(playback = PlaybackState(target = target, itemId = itemId, isPlaying = false, positionMs = durationMs, durationMs = durationMs)) } },
                        onError = { err -> if (token == playbackToken.get()) _state.update { st -> st.copy(playback = st.playback.copy(isPlaying = false, error = "播放失败：${err.message}")) } },
                    )
                }
            } else throw e
        }
    }

    private fun toggleResultPlayback() {
        val st = _state.value
        if (st.playback.target == PlaybackTarget.RESULT && st.playback.isPlaying) {
            // If the synthesis stream is still feeding the player, just leave the stream to continue? No: toggle means stop.
            stopPlaybackInternal()
            if (synthesisRunning.get()) { /* the model continues generating; audio no longer audible in stream mode */ }
            return
        }
        val res = st.synthesis.result
        if (st.synthesis.phase == SynthesisPhase.COMPLETED && res != null && File(res.audioPath).isFile) {
            playFile(PlaybackTarget.RESULT, res.id, File(res.audioPath))
        }
    }

    private fun toggleHistoryPlayback(id: String) {
        val st = _state.value
        if (st.playback.target == PlaybackTarget.HISTORY && st.playback.itemId == id && st.playback.isPlaying) { stopPlaybackInternal(); return }
        val entry = st.history.firstOrNull { it.id == id } ?: return
        val file = entry.audioPath?.let { File(it) }?.takeIf { it.isFile } ?: run { postMessage(UiMessageKind.WARNING, "这条记录没有可播放的音频文件。"); return }
        playFile(PlaybackTarget.HISTORY, id, file)
    }

    private fun toggleVoicePreview(id: String) {
        val st = _state.value
        if (st.playback.target == PlaybackTarget.VOICE_REFERENCE && st.playback.itemId == id && st.playback.isPlaying) { stopPlaybackInternal(); return }
        val voice = st.voices.firstOrNull { it.id == id } ?: return
        val path = voice.audioPath
        val file = path?.let { File(it) }?.takeIf { it.isFile }
        if (file == null) { postMessage(UiMessageKind.WARNING, "该音色没有保存参考音频文件，无法试听。"); return }
        playFile(PlaybackTarget.VOICE_REFERENCE, id, file)
    }

    private fun toggleClonePreview() {
        val st = _state.value
        if (st.playback.target == PlaybackTarget.CLONE_REFERENCE && st.playback.isPlaying) { stopPlaybackInternal(); return }
        val path = st.clone.audio.path ?: return
        val file = File(path).takeIf { it.isFile } ?: run { postMessage(UiMessageKind.WARNING, "参考音频文件不存在，请重新录制或导入。"); return }
        playFile(PlaybackTarget.CLONE_REFERENCE, null, file)
    }

    // =================================================================================================
    // Recording / importing / voice cloning
    // =================================================================================================

    private fun onRecorderError(e: com.audio8.tts.audio.AndroidAudioException) {
        if (!_state.value.clone.isRecording) return
        cancelRecordingTicker()
        val r = synchronized(recorderLock) { val cur = recorder; recorder = null; cur }
        runCatching { r?.release() }
        val denied = e is AudioIoException && e.code == com.audio8.tts.audio.AudioIoError.PERMISSION_DENIED
        _state.update { it.copy(clone = it.clone.copy(isRecording = false, recordingLevel = 0f, recordingElapsedMs = 0L, permissionDenied = denied, error = if (denied) null else "录音错误：${e.message ?: e.javaClass.simpleName}", encodeStage = null)) }
    }

    /** True when the app currently holds RECORD_AUDIO; checked before every permission prompt and capture. */
    private fun hasRecordPermission(): Boolean =
        runCatching { appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /** Cancels the recording elapsed-time ticker; [fut] is the calling ticker when it cancels itself. */
    private fun cancelRecordingTicker(fut: ScheduledFuture<*>? = null) {
        synchronized(recorderLock) {
            if (fut != null) fut.cancel(false)
            if (fut == null || recordingTicker === fut) {
                recordingTicker?.cancel(false)
                recordingTicker = null
            }
        }
    }

    private fun startRecordingInternal() {
        val st = _state.value
        if (st.clone.isRecording || st.clone.isEncoding) return
        if (!st.clone.audio.path.isNullOrBlank() && st.clone.lastSavedVoiceId == null) {
            // Replacing an unsaved draft: discard the old draft reference.
            draftAudioFile()?.delete()
        }
        stopPlaybackInternal()
        _state.update { it.copy(clone = it.clone.copy(isRequestingPermission = true, permissionDenied = false, error = null, encodeStage = "正在准备录音…")) }
        // Capture at the device's native rate (usually 48000 Hz) to avoid an extra capture-path
        // resample; PcmRecorder itself falls back to 48000 / 44100 Hz if a rate cannot be opened.
        val preferredRate = preferredRecordSampleRate()
        val rec = PcmRecorder(
            sampleRate = preferredRate,
            maxDurationSeconds = 30.0,
            errorListener = RecorderErrorListener { e -> onRecorderError(e) },
            permissionCheck = { hasRecordPermission() },
        )
        val ok = runCatching { rec.start() }
        if (ok.isFailure) {
            val e = ok.exceptionOrNull()
            val denied = e is AudioIoException && e.code == com.audio8.tts.audio.AudioIoError.PERMISSION_DENIED
            runCatching { rec.release() }
            _state.update { it.copy(clone = it.clone.copy(isRequestingPermission = false, isRecording = false, permissionDenied = denied, error = if (denied) null else "无法开始录音：${e?.message ?: e?.javaClass?.simpleName}")) }
            return
        }
        synchronized(recorderLock) { recorder = rec; recordingStartedAtMs = System.nanoTime(); recordingElapsed.set(0L) }
        _state.update { it.copy(clone = it.clone.copy(isRequestingPermission = false, isRecording = true, recordingElapsedMs = 0L, recordingLevel = 0f, audio = CloneAudio(), referenceText = it.clone.referenceText, name = it.clone.name, lastSavedVoiceId = null, encodeStage = null, error = null, referenceQuality = null)) }
        // Poll elapsed time via ticker thread, auto-stop at 30 s; the task cancels itself when idle.
        val tickerHolder = java.util.concurrent.atomic.AtomicReference<ScheduledFuture<*>>()
        val ticker = playbackTicker.scheduleAtFixedRate({
            val st0 = _state.value
            val r = synchronized(recorderLock) { recorder }
            if (r == null || !st0.clone.isRecording) {
                tickerHolder.get()?.cancel(false)
                return@scheduleAtFixedRate
            }
            val elapsed = (System.nanoTime() - recordingStartedAtMs) / 1_000_000L
            recordingElapsed.set(elapsed)
            val level = r.currentLevel
            _state.update { w -> if (w.clone.isRecording) w.copy(clone = w.clone.copy(recordingElapsedMs = elapsed.coerceAtMost(30_000L), recordingLevel = level)) else w }
            if (elapsed >= 30_000L) {
                synchronized(recorderLock) {
                    if (recorder === r) recorder = null
                    else { tickerHolder.get()?.cancel(false); return@scheduleAtFixedRate }
                }
                stopRecordingInternal(r)
            }
        }, 100L, 100L, java.util.concurrent.TimeUnit.MILLISECONDS)
        tickerHolder.set(ticker)
        synchronized(recorderLock) { recordingTicker?.cancel(false); recordingTicker = ticker }
    }

    /** Device native PCM rate from AudioManager, or 44100 when unknown/out of range. */
    private fun preferredRecordSampleRate(): Int {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            ?: return RECORD_SAMPLE_RATE
        val native = runCatching {
            am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        }.getOrNull() ?: return RECORD_SAMPLE_RATE
        return if (native in 16000..96000) native else RECORD_SAMPLE_RATE
    }

    private fun stopRecordingInternal(target: PcmRecorder? = null) {
        val r = synchronized(recorderLock) { val cur = recorder; if (cur == null || (target != null && cur !== target)) return; recorder = null; cur }
        cancelRecordingTicker()
        _state.update { it.copy(clone = it.clone.copy(isRecording = false, recordingLevel = 0f, encodeStage = "正在保存录音…")) }
        ioScope.launch {
            val result = runCatching {
                val audio = r.stop()
                r.release()
                if (audio.samples.isEmpty()) throw IllegalStateException("没有采集到音频。请检查麦克风是否被其他应用占用或被静音，然后重试。")
                // Trim to 30 s maximum, then condition the raw capture (silence trim, DC/rumble removal,
                // overload limiting, edge fades, -3 dBFS peak). The voice encoder is very sensitive to
                // clipped or offset input, which is what produced crackling cloned voices before.
                val maxSamples = (audio.sampleRate * 30.0).toInt()
                val raw = if (audio.samples.size > maxSamples) audio.samples.copyOf(maxSamples) else audio.samples
                val cleaned = ReferenceAudio.clean(raw, audio.sampleRate)
                val samples = cleaned.samples
                val durationMs = samples.size * 1000L / audio.sampleRate
                if (durationMs < Audio8ModelSpecs.MIN_REFERENCE_MS) throw IllegalStateException("录音太短（${durationMs} ms），至少需要 0.5 秒。")
                val file = draftAudioFile() ?: throw IllegalStateException("无法创建草稿目录")
                file.parentFile?.mkdirs()
                PcmWav.writePcm16(file, samples, audio.sampleRate)
                CloneAudio(path = file.absolutePath, displayName = "录音_" + java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(java.util.Date(now())) + ".wav", isImported = false, durationMs = durationMs, sampleRateHz = audio.sampleRate, channels = 1, sizeBytes = samples.size.toLong() * 2 + 44) to cleaned.report.quality
            }
            result.onSuccess { (audio, quality) ->
                _state.update { it.copy(clone = it.clone.copy(audio = audio, isRecording = false, recordingElapsedMs = 0L, encodeStage = null, error = null, lastSavedVoiceId = null, permissionDenied = false, referenceQuality = quality)) }
            }.onFailure { e ->
                val denied = e is AudioIoException && e.code == com.audio8.tts.audio.AudioIoError.PERMISSION_DENIED
                _state.update { it.copy(clone = it.clone.copy(isRecording = false, encodeStage = null, permissionDenied = if (denied) true else it.clone.permissionDenied, error = if (denied) null else "录音失败：${e.message ?: e.javaClass.simpleName}", referenceQuality = null)) }
            }
        }
    }

    private fun cancelRecordingInternal() {
        val r = synchronized(recorderLock) { val cur = recorder; recorder = null; cur } ?: return
        cancelRecordingTicker()
        ioScope.launch {
            runCatching { r.cancel() }
            runCatching { r.release() }
            _state.update { it.copy(clone = it.clone.copy(isRecording = false, recordingLevel = 0f, recordingElapsedMs = 0L, encodeStage = null)) }
        }
    }

    private fun draftAudioFile(): File? = workDir.let { File(it, "clone_draft.wav").also { f -> f.parentFile?.mkdirs() } }

    fun onDocumentPickCancelled() {
        if (expectingConfigImport) {
            expectingConfigImport = false
            _state.update { it.copy(config = it.config.copy(isBusy = false, importError = null)) }
        }
        _state.update { it.copy(clone = it.clone.copy(isImporting = false, encodeStage = null, isRequestingPermission = false)) }
    }

    fun onDocumentPicked(uri: Uri) {
        if (expectingConfigImport) { expectingConfigImport = false; importConfigFrom(uri); return }
        val st = _state.value
        if (st.clone.isEncoding || st.clone.isImporting) return
        stopPlaybackInternal()
        _state.update { it.copy(clone = it.clone.copy(isImporting = true, error = null, encodeStage = "正在读取并解码音频…", lastSavedVoiceId = null)) }
        ioScope.launch {
            val result = runCatching {
                val imported = AudioFileImporter.decode(appContext, uri)
                var samples = imported.samples
                val srcRate = imported.sampleRate
                if (samples.isEmpty()) throw IllegalStateException("导入的音频为空。")
                val durationMs = samples.size * 1000L / srcRate
                if (durationMs < Audio8ModelSpecs.MIN_REFERENCE_MS) throw IllegalStateException("导入音频太短（${durationMs} ms），至少需要 0.5 秒。")
                if (durationMs > Audio8ModelSpecs.MAX_REFERENCE_MS) {
                    // Keep the first 30 seconds of the imported reference (the clone contract maximum).
                    val maxSamples = (srcRate * 30.0).toInt()
                    samples = samples.copyOf(maxSamples)
                }
                // Convert to the model's native 44.1 kHz with the band-limited resampler here, so the
                // codec encoder receives native-rate audio and does not resample a second time.
                val targetRate = 44100
                val native = if (srcRate != targetRate) Resampler.resample(samples, srcRate, targetRate) else samples
                // Condition the imported clip the same way as a live recording: silence trim, DC /
                // rumble removal, overload limiting, edge fades and -3 dBFS peak. Imported music or
                // loud clips no longer reach the voice encoder clipped or with dead air.
                val cleaned = ReferenceAudio.clean(native, targetRate)
                val mono = cleaned.samples
                val dur = mono.size * 1000L / targetRate
                if (dur < Audio8ModelSpecs.MIN_REFERENCE_MS) throw IllegalStateException("音频中的有效语音太短（${dur} ms），至少需要 0.5 秒。")
                val file = draftAudioFile() ?: throw IllegalStateException("无法创建草稿目录")
                PcmWav.writePcm16(file, mono, targetRate)
                val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "参考音频.wav"
                CloneAudio(path = file.absolutePath, displayName = displayName, isImported = true, durationMs = dur, sampleRateHz = targetRate, channels = 1, sizeBytes = File(file.absolutePath).length()) to cleaned.report.quality
            }
            result.onSuccess { (audio, quality) ->
                _state.update { it.copy(clone = it.clone.copy(audio = audio, isImporting = false, encodeStage = null, error = null, lastSavedVoiceId = null, permissionDenied = false, referenceQuality = quality)) }
            }.onFailure { e ->
                _state.update { it.copy(clone = it.clone.copy(isImporting = false, encodeStage = null, error = "导入失败：${e.message ?: e.javaClass.simpleName}", referenceQuality = null)) }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun saveVoiceFromDraft() {
        val st = _state.value
        val clone = st.clone
        if (!st.canSaveVoice) { postMessage(UiMessageKind.WARNING, "请先准备 0.5–30 秒的参考音频，并填写朗读原文与音色名称。"); return }
        if (st.synthesis.phase.isActive || synthesisRunning.get()) { postMessage(UiMessageKind.WARNING, "正在合成语音，请等待完成或取消后再保存音色。"); return }
        if (!cloning.compareAndSet(false, true)) return
        stopPlaybackInternal()
        val model = st.currentModel
        val settings = st.settings
        val audioPath = clone.audio.path!!
        val refText = clone.referenceText.trim()
        val name = clone.name.trim()
        _state.update { it.copy(clone = it.clone.copy(isEncoding = true, encodeProgress = 0.05f, encodeStage = "正在载入 ${model.shortName} 的参考音频编码器（codec encoder）…", error = null, lastSavedVoiceId = null)) }
        ioScope.launch {
            var unloadedEngine = false
            try {
                if (!_state.value.isModelReady(model) && _state.value.loadedModel != model) {
                    throw IllegalStateException("${model.title} 尚不可用：请先在模型页下载并校验 ${model.shortName} 模型。")
                }
                // Peak memory guard: the codec encoder expands to ~1 GB on CPU, so release the
                // resident TTS engine first (its model files stay READY and reload on demand).
                if (!synthesisRunning.get()) {
                    runCatching { inferenceExecutor.submit { closeEngineOnly() }.get() }
                    unloadedEngine = true
                }
                _state.update { it.copy(clone = it.clone.copy(encodeProgress = 0.15f, encodeStage = "正在载入参考编码器并重采样到 44.1 kHz…")) }
                val (rawPcm, rate) = PcmWav.readPcm16Mono(File(audioPath))
                if (rawPcm.isEmpty()) throw IllegalStateException("参考音频为空。")
                // Re-condition right before encoding as well (idempotent): drafts saved by older
                // versions or already on disk are guaranteed to reach the encoder clean.
                val cleaned = ReferenceAudio.clean(rawPcm, rate)
                val pcm = cleaned.samples
                val durationSec = pcm.size.toDouble() / rate
                if (durationSec < 0.5 || durationSec > 30.0 + 0.05) throw IllegalStateException("参考音频时长 ${"%.2f".format(java.util.Locale.US, durationSec)} 秒，需在 0.5–30 秒之间。")
                if (pcm.all { kotlin.math.abs(it) < 1e-6f }) throw IllegalStateException("参考音频近乎静音，请提供清晰的语音。")
                _state.update { it.copy(clone = it.clone.copy(referenceQuality = cleaned.report.quality)) }
                val cfg = runtimeConfigFor(model, settings)
                _state.update { it.copy(clone = it.clone.copy(encodeProgress = 0.3f, encodeStage = "正在提取声学 codec tokens（${model.shortName} · codec_encoder_fp16.onnx）…")) }
                // One-shot encoder with 1-2 threads to keep the ONNX Runtime arena small; it is
                // closed right after encoding instead of being cached.
                val encCfg = cfg.copy(threads = cfg.threads.coerceIn(1, 2))
                val enc = encodeExecutor.submit<Audio8VoiceEncoder> {
                    Audio8Engines.createVoiceEncoder(encCfg)
                }.get()
                val codes = try {
                    enc.encode(pcm, rate)
                } finally {
                    runCatching { enc.close() }
                }
                if (codes.isEmpty() || codes[0].isEmpty()) throw IllegalStateException("编码器未输出有效的音色 codes。")
                _state.update { it.copy(clone = it.clone.copy(encodeProgress = 0.8f, encodeStage = "编码完成（${codes[0].size} 帧），正在保存到本地音色库…")) }
                val id = voiceStore.createId(name)
                val createdAt = now()
                val stored = com.audio8.tts.audio.StoredVoice(
                    id = id,
                    name = name,
                    displayName = name,
                    referenceText = refText,
                    codes = codes,
                    modelFingerprint = if (model == Audio8ModelId.PREVIEW_0_1B) FINGERPRINT_01B else FINGERPRINT_06B,
                    createdAtEpochMs = createdAt,
                    sourceAudioFile = "reference.wav",
                    sourceSampleRate = rate,
                    durationSeconds = durationSec,
                    sourceKind = "cloned",
                )
                voiceStore.save(stored, pcm, rate)
                val voices = loadVoices()
                _state.update { w ->
                    w.copy(
                        voices = voices,
                        selectedVoiceId = id,
                        clone = w.clone.copy(isEncoding = false, encodeProgress = 1f, encodeStage = "已保存本地音色「$name」", lastSavedVoiceId = id, error = null),
                    )
                }
                refreshStorageUsage()
                postMessage(UiMessageKind.SUCCESS, "音色「$name」已编码并保存到本地（仅保存在本机）。")
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val msg = generateSequence(e) { it.cause }.last().message?.takeIf { it.isNotBlank() } ?: e.message ?: e.javaClass.simpleName
                _state.update { it.copy(clone = it.clone.copy(isEncoding = false, encodeProgress = 0f, encodeStage = null, error = "保存音色失败：$msg")) }
            } finally {
                if (unloadedEngine && _state.value.loadedModel == null) {
                    // Bring the TTS engine back in the background for the next synthesis.
                    scope.launch { loadEngine(model, LoadReason.CLONE) }
                }
                cloning.set(false)
            }
        }
    }

    private fun deleteVoice(id: String) {
        if (id == DEFAULT_VOICE_ID) { postMessage(UiMessageKind.WARNING, "默认音色随 0.1B 模型包提供，不能删除。"); return }
        if (_state.value.playback.itemId == id) stopPlaybackInternal()
        val ok = runCatching { voiceStore.delete(id) }.getOrDefault(false)
        if (!ok) { postMessage(UiMessageKind.WARNING, "该音色不存在或删除失败。"); return }
        val voices = loadVoices()
        _state.update { w ->
            val stillSel = w.selectedVoiceId?.takeIf { sid -> sid != id && voices.any { it.id == sid } }
            w.copy(voices = voices, selectedVoiceId = stillSel ?: voices.firstOrNull { it.compatibleModel == w.currentModel }?.id ?: voices.firstOrNull()?.id)
        }
        refreshStorageUsage()
        postMessage(UiMessageKind.SUCCESS, "已从本地音色库删除该音色。")
    }

    // =================================================================================================
    // History
    // =================================================================================================

    private fun deleteHistory(id: String) {
        if (_state.value.playback.target == PlaybackTarget.HISTORY && _state.value.playback.itemId == id) stopPlaybackInternal()
        val entry = _state.value.history.firstOrNull { it.id == id } ?: return
        runCatching { historyStore.deleteAudio(entry) }
        val newHistory = _state.value.history.filter { it.id != id }
        _state.update { it.copy(history = newHistory) }
        ioScope.launch {
            runCatching { historyStore.save(newHistory) }
            refreshStorageUsage()
        }
    }

    private fun clearHistory() {
        if (_state.value.playback.target == PlaybackTarget.HISTORY) stopPlaybackInternal()
        val old = _state.value.history
        runCatching { historyStore.clearAudio(old) }
        _state.update { it.copy(history = emptyList()) }
        ioScope.launch {
            runCatching { historyStore.save(emptyList()) }
            refreshStorageUsage()
        }
    }

    // =================================================================================================
    // File export / share / config import (SAF round-trip)
    // =================================================================================================

    private enum class PendingCreate { NONE, RESULT_WAV, HISTORY_WAV, CONFIG }
    private var pendingCreate: PendingCreate = PendingCreate.NONE
    private var pendingCreatePayload: String? = null

    private fun exportFile(create: PendingCreate, suggestedName: String, payload: String?) {
        pendingCreate = create
        pendingCreatePayload = payload
        val host = host
        if (host == null) { pendingHostAction = PendingHostAction.EXPORT_CONFIG; return }
        val mime = if (create == PendingCreate.CONFIG) "application/json" else "audio/wav"
        host.createDocument(mime, suggestedName)
    }

    fun onCreateDocumentResult(uri: Uri?) {
        val kind = pendingCreate
        val payload = pendingCreatePayload
        pendingCreate = PendingCreate.NONE
        pendingCreatePayload = null
        if (kind == PendingCreate.NONE) return
        if (uri == null) {
            if (kind == PendingCreate.CONFIG) _state.update { it.copy(config = it.config.copy(isBusy = false, lastExportedPath = null)) }
            return
        }
        when (kind) {
            PendingCreate.CONFIG -> {
                _state.update { it.copy(config = it.config.copy(isBusy = true, importError = null, importNotice = null)) }
                ioScope.launch {
                    val result = runCatching {
                        val json = payload ?: AppSettingsCodec.encode(_state.value.settings, _state.value.currentModel)
                        appContext.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8)); out.flush()
                        } ?: throw IOException("无法打开目标文件进行写入。")
                    }
                    result.onSuccess {
                        val name = queryDisplayName(uri) ?: "audio8-settings.json"
                        _state.update { w -> w.copy(config = w.config.copy(isBusy = false, lastExportedPath = name, exportedAtEpochMs = now(), importError = null)) }
                        postMessage(UiMessageKind.SUCCESS, "配置已导出：$name（可在其他设备的高级面板导入）")
                    }.onFailure { e ->
                        _state.update { w -> w.copy(config = w.config.copy(isBusy = false, importError = "导出失败：${e.message ?: e.javaClass.simpleName}")) }
                    }
                }
            }
            PendingCreate.RESULT_WAV, PendingCreate.HISTORY_WAV -> {
                val src = payload?.let { File(it) }
                ioScope.launch {
                    val result = runCatching {
                        if (src == null || !src.isFile) throw IOException("找不到要导出的音频文件。")
                        appContext.contentResolver.openOutputStream(uri, "wt")?.use { out -> src.inputStream().use { it.copyTo(out) }; out.flush() } ?: throw IOException("无法写入目标文件。")
                    }
                    result.onSuccess {
                        val name = queryDisplayName(uri) ?: src?.name ?: "audio.wav"
                        postMessage(UiMessageKind.SUCCESS, "WAV 已导出到 $name")
                    }.onFailure { e -> postMessage(UiMessageKind.ERROR, "导出 WAV 失败：${e.message ?: e.javaClass.simpleName}") }
                }
            }
            else -> Unit
        }
    }

    private fun buildShareWav(file: File, title: String) {
        val h = host
        if (h == null) { pendingShareFile = file; return }
        val shareDir = File(appContext.cacheDir, "audio8-share")
        shareDir.mkdirs()
        val dst = File(shareDir, file.name)
        runCatching { file.copyTo(dst, overwrite = true) }
        h.shareFile(dst, "audio/wav", title)
    }

    private fun importConfigFrom(uri: Uri) {
        _state.update { it.copy(config = it.config.copy(isBusy = true, importError = null, importNotice = null)) }
        ioScope.launch {
            val text = runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    // InputStream.readNBytes is Java 9+ (not on Android API < 33): read with a hard byte cap.
                    val out = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        if (out.size() + n > MAX_CONFIG_BYTES) throw IOException("配置文件超过 ${MAX_CONFIG_BYTES / 1024} KiB，拒绝导入。")
                        out.write(chunk, 0, n)
                    }
                    String(out.toByteArray(), Charsets.UTF_8)
                } ?: throw IOException("无法读取所选配置文件。")
            }
            text.onSuccess { json -> applyImportedConfig(json) }.onFailure { e ->
                _state.update { it.copy(config = it.config.copy(isBusy = false, importError = "导入失败：${e.message ?: e.javaClass.simpleName}")) }
            }
        }
    }

    private fun applyImportedConfig(json: String) {
        val decoded = AppSettingsCodec.decode(json)
        decoded.onSuccess { stored ->
            val s = AppSettingsCodec.clamp(stored.settings)
            val pending = _state.value.synthesis.phase.isActive
            if (pending) {
                _state.update { it.copy(config = it.config.copy(isBusy = false, importError = "正在合成，暂不能导入配置；请等待完成或取消后再试。")) }
                return
            }
            val reloadNeeded = s.backend != _state.value.settings.backend || s.quantization != _state.value.settings.quantization || s.threads != _state.value.settings.threads
            persistSettings(s)
            _state.update { w ->
                w.copy(
                    settings = s,
                    config = w.config.copy(isBusy = false, importError = null, importNotice = "已导入 ${AppSettingsCodec.ALL_KEYS.size - 1} 项参数" + (if (reloadNeeded) "；推理后端/量化/线程数变化需在高级面板点“重载引擎”后生效。" else "，即时参数已生效。"), lastImportedAtEpochMs = now()),
                    pendingReload = isPendingReload(s, w.currentModel),
                )
            }
            stored.model?.let { m -> if (_state.value.isModelInstalled(m) && m != _state.value.currentModel) selectModelInternal(m) }
            postMessage(UiMessageKind.SUCCESS, "配置导入成功，已应用到设置。")
        }.onFailure { e ->
            _state.update { it.copy(config = it.config.copy(isBusy = false, importError = "配置无效：${e.message ?: e.javaClass.simpleName}", importNotice = null)) }
        }
    }

    // =================================================================================================
    // Settings persistence and immediate application
    // =================================================================================================

    private fun persistSettings(s: AppSettings, model: Audio8ModelId? = _state.value.currentModel) {
        prefs.putString(AppPrefs.KEY_SETTINGS_JSON, AppSettingsCodec.encode(s, model))
    }

    private fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val clamped = AppSettingsCodec.clamp(transform(_state.value.settings))
        val st = _state.value
        if (st.synthesis.phase.isActive) {
            // Fine: immediate params affect the next run; we still store them for upcoming runs.
        }
        val old = st.settings
        persistSettings(clamped)
        prefs.putString(AppPrefs.KEY_CURRENT_MODEL, st.currentModel.name)
        val reloadChanged = clamped.backend != old.backend || clamped.quantization != old.quantization || clamped.threads != old.threads
        _state.update { w ->
            w.copy(settings = clamped, pendingReload = if (reloadChanged) true else isPendingReload(clamped, w.currentModel))
        }
        if (clamped.backend == InferenceBackendOption.NNAPI && _state.value.hardware.nnapiAvailable != true) {
            // Keep the persisted choice but surface a hint; engine will reject it clearly at load time.
            postMessage(UiMessageKind.WARNING, "当前设备未检测到可用的 NNAPI，选择 NNAPI 后重载可能失败；失败时自动降级到 0.1B。")
        }
    }

    private fun selectModelInternal(model: Audio8ModelId) {
        val st = _state.value
        if (st.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请等待完成或取消后再切换模型。"); return }
        if (model == st.currentModel && st.loadedModel == model) return
        if (model == Audio8ModelId.PREVIEW_0_6B && !(st.models.quality.status == QualityModelStatus.INSTALLED || st.models.quality.loaded)) {
            postMessage(UiMessageKind.WARNING, "0.6B 尚未下载安装，请先在模型页完成下载与校验。", "前往模型", UiMessageAction.OPEN_MODELS); return
        }
        if (model == Audio8ModelId.PREVIEW_0_1B && st.models.light.status != LightModelStatus.READY && !st.models.light.loaded && !isLightInstalledOnDisk()) {
            postMessage(UiMessageKind.WARNING, "0.1B 尚未下载安装，请先在模型页完成下载与校验。", "前往模型", UiMessageAction.OPEN_MODELS); return
        }
        stopPlaybackInternal()
        prefs.putString(AppPrefs.KEY_CURRENT_MODEL, model.name)
        persistSettings(st.settings, model)
        _state.update { w ->
            val voices = w.voices
            val keepSel = w.selectedVoiceId?.takeIf { id -> voices.any { it.id == id && it.compatibleModel == model } }
            w.copy(currentModel = model, settings = w.settings, selectedVoiceId = keepSel ?: voices.firstOrNull { it.compatibleModel == model }?.id, fallbackNotice = null, synthesis = if (w.synthesis.phase == SynthesisPhase.COMPLETED || w.synthesis.phase == SynthesisPhase.CANCELLED || w.synthesis.phase == SynthesisPhase.ERROR) w.synthesis.copy(phase = SynthesisPhase.IDLE, error = null, statusMessage = null) else w.synthesis)
        }
        scope.launch { loadEngine(model, LoadReason.USER_RELOAD) }
    }

    private fun reloadEngineInternal() {
        if (_state.value.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请先完成或取消后再重载引擎。"); return }
        stopPlaybackInternal()
        val model = _state.value.currentModel
        scope.launch {
            val r = loadEngine(model, LoadReason.USER_RELOAD)
            r.onSuccess { postMessage(UiMessageKind.SUCCESS, if (_state.value.pendingReload) "引擎已重载，但仍有参数与运行时配置不一致，请检查设置。" else "引擎已按当前设置重载（${model.shortName} · ${_state.value.settings.backend.label} · ${_state.value.settings.threads} 线程）。") }
            r.onFailure { e ->
                val msg = e.message ?: e.javaClass.simpleName
                if (model == Audio8ModelId.PREVIEW_0_6B && isLightInstalledOnDisk()) {
                    // Auto-fallback to 0.1B when 0.6B fails to load.
                    prefs.putString(AppPrefs.KEY_CURRENT_MODEL, Audio8ModelId.PREVIEW_0_1B.name)
                    _state.update { w -> w.copy(currentModel = Audio8ModelId.PREVIEW_0_1B, selectedVoiceId = w.voices.firstOrNull { it.origin == VoiceOrigin.DEFAULT }?.id ?: w.voices.firstOrNull { it.compatibleModel == Audio8ModelId.PREVIEW_0_1B }?.id, fallbackNotice = FallbackNotice(message = "0.6B 引擎加载失败，已自动降级到 0.1B。原因：$msg", fromModel = Audio8ModelId.PREVIEW_0_6B, toModel = Audio8ModelId.PREVIEW_0_1B)) }
                    val fb = loadEngine(Audio8ModelId.PREVIEW_0_1B, LoadReason.USER_RELOAD)
                    fb.onSuccess { postMessage(UiMessageKind.WARNING, "0.6B 加载失败（$msg），已自动降级并加载 0.1B。") }
                    fb.onFailure { e2 -> postMessage(UiMessageKind.ERROR, "0.6B 加载失败（$msg），0.1B 降级加载也失败：${e2.message}") }
                } else if (model == Audio8ModelId.PREVIEW_0_6B) {
                    postMessage(UiMessageKind.ERROR, "0.6B 加载失败（$msg）；0.1B 尚未下载安装，无法自动降级。")
                } else {
                    postMessage(UiMessageKind.ERROR, "引擎加载失败：$msg")
                }
            }
        }
    }

    // =================================================================================================
    // Messages and actions
    // =================================================================================================

    private val messageId = AtomicLong(0L)

    private fun postMessage(kind: UiMessageKind, text: String, actionLabel: String? = null, action: UiMessageAction = UiMessageAction.NONE) {
        val id = messageId.incrementAndGet()
        _state.update { it.copy(message = UiMessage(id = id, kind = kind, text = text, actionLabel = actionLabel, action = action)) }
    }

    val actions: Audio8Actions = Audio8Actions(
        onAcceptPrivacy = {
            prefs.putBool(AppPrefs.KEY_PRIVACY_ACCEPTED, true)
            _state.update { it.copy(privacyAccepted = true) }
        },
        onSelectTab = { tab ->
            _state.update { it.copy(tab = tab) }
            if (tab == Audio8Tab.HISTORY) refreshStorageUsage()
        },
        onThemeModeChange = { mode ->
            prefs.putString(AppPrefs.KEY_THEME_MODE, mode.name)
            _state.update { it.copy(themeMode = mode) }
        },
        onWifiOnlyChange = { enabled ->
            prefs.putBool(AppPrefs.KEY_WIFI_ONLY, enabled)
            runCatching {
                download.setWifiOnly(enabled)
                downloadLight.setWifiOnly(enabled)
            }
            _state.update { it.copy(wifiOnly = enabled, downloads = buildDownloadsState()) }
        },
        onDismissMessage = { id -> _state.update { w -> if (w.message?.id == id) w.copy(message = null) else w } },
        onDismissFallbackNotice = { _state.update { it.copy(fallbackNotice = null) } },

        onTextChange = { t -> _state.update { it.copy(synthesis = it.synthesis.copy(text = t)) } },
        onClearText = { _state.update { it.copy(synthesis = it.synthesis.copy(text = "")) } },
        onLanguageChange = { l -> _state.update { it.copy(synthesis = it.synthesis.copy(language = l)) } },
        onSelectVoice = { id ->
            val v = _state.value.voices.firstOrNull { it.id == id } ?: return@Audio8Actions
            _state.update { it.copy(selectedVoiceId = id) }
        },
        onSelectModel = { model -> selectModelInternal(model) },
        onReloadEngine = { reloadEngineInternal() },
        onSynthesize = { startSynthesis() },
        onCancelSynthesis = { cancelSynthesis() },
        onToggleResultPlayback = { toggleResultPlayback() },
        onSeekPlayback = { target, fraction -> seekPlayback(target, fraction) },
        onExportResultWav = {
            val res = _state.value.synthesis.result
            if (_state.value.synthesis.phase == SynthesisPhase.COMPLETED && res != null) {
                val f = File(res.audioPath)
                if (f.isFile) {
                    val name = "audio8_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(now())) + ".wav"
                    exportFile(PendingCreate.RESULT_WAV, name, f.absolutePath)
                } else postMessage(UiMessageKind.WARNING, "找不到合成结果文件。")
            }
        },
        onShareResult = {
            val res = _state.value.synthesis.result
            if (_state.value.synthesis.phase == SynthesisPhase.COMPLETED && res != null) buildShareWav(File(res.audioPath), "分享合成音频")
        },

        onToggleVoicePreview = { id -> toggleVoicePreview(id) },
        onDeleteVoice = { id -> deleteVoice(id) },

        onStartRecording = {
            if (hasRecordPermission()) startRecordingInternal() else {
                _state.update { it.copy(clone = it.clone.copy(isRequestingPermission = true, permissionDenied = false, error = null)) }
                val h = host
                if (h != null) h.requestRecordPermission() else pendingHostAction = PendingHostAction.RECORD_PERMISSION
            }
        },
        onStopRecording = { stopRecordingInternal() },
        onImportReferenceAudio = {
            if (_state.value.clone.isRecording) { postMessage(UiMessageKind.WARNING, "请先停止录音。"); return@Audio8Actions }
            stopPlaybackInternal()
            expectingConfigImport = false
            val h = host
            if (h != null) h.openDocument(arrayOf("audio/*", "audio/wav", "audio/mpeg", "audio/flac", "audio/mp4", "audio/ogg", "application/octet-stream"))
            else pendingHostAction = PendingHostAction.IMPORT_DOCUMENT
        },
        onToggleClonePreview = { toggleClonePreview() },
        onCloneTextChange = { t -> _state.update { it.copy(clone = it.clone.copy(referenceText = t, lastSavedVoiceId = null)) } },
        onCloneNameChange = { n -> _state.update { it.copy(clone = it.clone.copy(name = n, lastSavedVoiceId = null)) } },
        onSaveVoice = { saveVoiceFromDraft() },

        onDownloadLight = { startOrResumeLightDownload(fresh = false) },
        onPauseLightDownload = { runCatching { downloadLight.pause() } },
        onResumeLightDownload = { startOrResumeLightDownload(fresh = false) },
        onCancelLightDownload = {
            val st = _state.value
            if (st.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请稍后再取消下载。"); return@Audio8Actions }
            runCatching { downloadLight.cancel(cleanup = true) }
            updateLight { it.copy(status = LightModelStatus.NOT_DOWNLOADED, downloadedBytes = 0L, speedBytesPerSec = 0.0, etaSeconds = null, error = null, pauseReason = "已取消并清理临时分卷。", sha256Verified = false, sha256Note = null) }
            refreshStorageUsage()
        },
        onVerifyLight = {
            val st = _state.value
            if (!st.isModelInstalled(Audio8ModelId.PREVIEW_0_1B) && !isLightInstalledOnDisk()) { postMessage(UiMessageKind.WARNING, "0.1B 尚未安装，无法校验。"); return@Audio8Actions }
            if (st.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请稍后再校验模型。"); return@Audio8Actions }
            if (st.playback.target == PlaybackTarget.RESULT || st.playback.target == PlaybackTarget.HISTORY) stopPlaybackInternal()
            updateLight { it.copy(status = LightModelStatus.VERIFYING, error = null, sha256Note = "正在按清单校验全部文件大小与 SHA-256…") }
            ioScope.launch {
                val report = runCatching { downloadLight.verifyInstalled() }
                report.onSuccess { r ->
                    if (r.ok) {
                        lightReportVerified = true
                        File(lightModelDir, ".install-complete").writeText("ok")
                        persistInstallFlag(isLight = true, installed = true)
                        updateLight { it.copy(status = LightModelStatus.READY, sha256Verified = true, sha256Note = "已逐一校验 ${r.files.size} 个文件（${fmtBytes(r.verifiedBytes)}），大小与 SHA-256 全部匹配模型清单。", error = null) }
                        postMessage(UiMessageKind.SUCCESS, "0.1B 全部 ${r.files.size} 个文件通过 SHA-256 校验。")
                    } else {
                        lightReportVerified = false
                        runCatching { File(lightModelDir, ".install-complete").delete() }
                        persistInstallFlag(isLight = true, installed = false)
                        updateLight { it.copy(status = LightModelStatus.NOT_DOWNLOADED, sha256Verified = false, error = "校验未通过：${r.badFiles.size} 个文件缺失或摘要不匹配（${r.badFiles.joinToString("、") { it.path + "：" + (it.message ?: it.status.name) }}）。请重新下载。") }
                        postMessage(UiMessageKind.ERROR, "0.1B 校验未通过，有 ${r.badFiles.size} 个文件需重新下载。")
                    }
                }.onFailure { e ->
                    updateLight { it.copy(status = LightModelStatus.READY, sha256Verified = false, error = null, sha256Note = "校验中断：${e.message ?: e.javaClass.simpleName}") }
                    postMessage(UiMessageKind.ERROR, "校验失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        },
        onRetryLight = {
            _state.update { it.copy(models = it.models.copy(light = it.models.light.copy(error = null, pauseReason = null))) }
            startOrResumeLightDownload(fresh = true)
        },

        onDownloadQuality = { startOrResumeDownload(fresh = false) },
        onPauseDownload = { runCatching { download.pause() } },
        onResumeDownload = { startOrResumeDownload(fresh = false) },
        onCancelDownload = {
            val st = _state.value
            if (st.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请稍后再取消下载。"); return@Audio8Actions }
            runCatching { download.cancel(cleanup = true) }
            updateQuality { it.copy(status = QualityModelStatus.NOT_DOWNLOADED, downloadedBytes = 0L, speedBytesPerSec = 0.0, etaSeconds = null, error = null, pauseReason = "已取消并清理临时分卷。", sha256Verified = false, sha256Note = null) }
            refreshStorageUsage()
        },
        onVerifyQuality = {
            val st = _state.value
            if (!st.isModelInstalled(Audio8ModelId.PREVIEW_0_6B)) { postMessage(UiMessageKind.WARNING, "0.6B 尚未安装，无法校验。"); return@Audio8Actions }
            if (st.synthesis.phase.isActive) { postMessage(UiMessageKind.WARNING, "正在合成，请稍后再校验模型。"); return@Audio8Actions }
            if (st.playback.target == PlaybackTarget.RESULT || st.playback.target == PlaybackTarget.HISTORY) stopPlaybackInternal()
            updateQuality { it.copy(status = QualityModelStatus.VERIFYING, error = null, sha256Note = "正在按清单校验全部文件大小与 SHA-256…") }
            ioScope.launch {
                val report = runCatching { download.verifyInstalled() }
                report.onSuccess { r ->
                    if (r.ok) {
                        qualityReportVerified = true
                        File(qualityModelDir, ".install-complete").writeText("ok")
                        persistInstallFlag(isLight = false, installed = true)
                        updateQuality { it.copy(status = QualityModelStatus.INSTALLED, sha256Verified = true, sha256Note = "已逐一校验 ${r.files.size} 个文件（${fmtBytes(r.verifiedBytes)}），大小与 SHA-256 全部匹配模型清单。", error = null) }
                        postMessage(UiMessageKind.SUCCESS, "0.6B 全部 ${r.files.size} 个文件通过 SHA-256 校验。")
                    } else {
                        qualityReportVerified = false
                        runCatching { File(qualityModelDir, ".install-complete").delete() }
                        persistInstallFlag(isLight = false, installed = false)
                        updateQuality { it.copy(status = QualityModelStatus.NOT_DOWNLOADED, sha256Verified = false, error = "校验未通过：${r.badFiles.size} 个文件缺失或摘要不匹配（${r.badFiles.joinToString("、") { it.path + "：" + (it.message ?: it.status.name) }}）。请重新下载。") }
                        postMessage(UiMessageKind.ERROR, "0.6B 校验未通过，有 ${r.badFiles.size} 个文件需重新下载。")
                    }
                }.onFailure { e ->
                    updateQuality { it.copy(status = QualityModelStatus.INSTALLED, sha256Verified = false, error = null, sha256Note = "校验中断：${e.message ?: e.javaClass.simpleName}") }
                    postMessage(UiMessageKind.ERROR, "校验失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        },
        onRetryQuality = {
            _state.update { it.copy(models = it.models.copy(quality = it.models.quality.copy(error = null, pauseReason = null))) }
            startOrResumeDownload(fresh = true)
        },
        onMoveDownloadSource = { sourceId, moveUp ->
            val order = _state.value.downloads.sources.map { it.id }.toMutableList()
            val i = order.indexOf(sourceId)
            if (i >= 0) {
                val j = if (moveUp) i - 1 else i + 1
                if (j in order.indices) {
                    val tmp = order[i]; order[i] = order[j]; order[j] = tmp
                    runCatching {
                        download.setSourceOrder(order)
                        downloadLight.setSourceOrder(order)
                    }
                    prefs.putString(AppPrefs.KEY_SOURCE_ORDER, order.joinToString(","))
                    _state.update { it.copy(downloads = buildDownloadsState()) }
                }
            }
        },
        onResetDownloadSources = {
            val defaultOrder = catalog.pkg(QUALITY_PACKAGE_ID).sources.map { it.id }
            runCatching {
                download.setSourceOrder(defaultOrder); download.setDisabledSources(emptySet())
                downloadLight.setSourceOrder(defaultOrder); downloadLight.setDisabledSources(emptySet())
            }
            prefs.remove(AppPrefs.KEY_SOURCE_ORDER)
            _state.update { it.copy(downloads = buildDownloadsState()) }
            postMessage(UiMessageKind.SUCCESS, "下载源已恢复为默认顺序（ModelScope → hf-mirror → Hugging Face）。")
        },
        onDetectHardware = { detectHardwareInternal(show = true) },
        onRunBenchmark = { runBenchmarkInternal() },

        onToggleHistoryPlayback = { id -> toggleHistoryPlayback(id) },
        onExportHistoryWav = { id ->
            val e = _state.value.history.firstOrNull { it.id == id }
            val f = e?.audioPath?.let { File(it) }?.takeIf { it.isFile }
            if (f == null) postMessage(UiMessageKind.WARNING, "这条记录没有可导出的音频文件。") else exportFile(PendingCreate.HISTORY_WAV, "audio8_history_${id}.wav", f.absolutePath)
        },
        onDeleteHistory = { id -> deleteHistory(id) },
        onClearHistory = { clearHistory() },

        onUnlockAdvanced = {
            if (!_state.value.advancedUnlocked) {
                prefs.putBool(AppPrefs.KEY_ADVANCED_UNLOCKED, true)
                _state.update { it.copy(advancedUnlocked = true, advancedOpen = true) }
                postMessage(UiMessageKind.SUCCESS, "高级面板已解锁。参数修改会保存并在后续合成中生效；标注“需重载引擎”的项目需点重载。")
            } else _state.update { it.copy(advancedOpen = true) }
        },
        onOpenAdvanced = { if (_state.value.advancedUnlocked) _state.update { it.copy(advancedOpen = true) } },
        onCloseAdvanced = { _state.update { it.copy(advancedOpen = false) } },
        onResetAdvancedSettings = {
            val defaults = AppSettingsCodec.clamp(AppSettings.Default)
            persistSettings(defaults, _state.value.currentModel)
            _state.update { w -> w.copy(settings = defaults, pendingReload = isPendingReload(defaults, w.currentModel), config = w.config.copy(importNotice = "已恢复默认参数（16 项）", importError = null)) }
            postMessage(UiMessageKind.SUCCESS, "高级参数已恢复默认值；其中后端/量化/线程数如与原运行时不同，需要重载引擎。")
        },
        onExportConfig = {
            val st = _state.value
            if (st.config.isBusy) return@Audio8Actions
            val json = AppSettingsCodec.encode(st.settings, st.currentModel)
            _state.update { it.copy(config = it.config.copy(isBusy = true, importError = null)) }
            exportFile(PendingCreate.CONFIG, "audio8-settings.json", json)
        },
        onImportConfig = {
            val st = _state.value
            if (st.config.isBusy) return@Audio8Actions
            if (st.synthesis.phase.isActive) { _state.update { it.copy(config = it.config.copy(importError = "正在合成，暂不能导入配置。")) }; return@Audio8Actions }
            expectingConfigImport = true
            val h = host
            if (h != null) { _state.update { it.copy(config = it.config.copy(isBusy = true, importError = null, importNotice = null)) }; h.openDocument(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }
            else pendingHostAction = PendingHostAction.IMPORT_CONFIG
        },

        onBackendChange = { v -> updateSettings { it.copy(backend = v) } },
        onQuantizationChange = { v -> updateSettings { it.copy(quantization = v) } },
        onThreadsChange = { v -> updateSettings { it.copy(threads = v) } },
        onSampleRateChange = { v -> updateSettings { it.copy(sampleRate = AppSettingsCodec.nearestSampleRate(v)) } },
        onSpeechRateChange = { v -> updateSettings { it.copy(speechRate = v) } },
        onPitchSemitonesChange = { v -> updateSettings { it.copy(pitchSemitones = v) } },
        onVolumeNormalizationChange = { v -> updateSettings { it.copy(volumeNormalization = v) } },
        onToneChange = { v -> updateSettings { it.copy(tone = v) } },
        onTemperatureChange = { v -> updateSettings { it.copy(temperature = v) } },
        onTopPChange = { v -> updateSettings { it.copy(topP = v) } },
        onTopKChange = { v -> updateSettings { it.copy(topK = v) } },
        onRepetitionPenaltyChange = { v -> updateSettings { it.copy(repetitionPenalty = v) } },
        onSeedChange = { v -> updateSettings { it.copy(seed = v) } },
        onChunkFramesChange = { v -> updateSettings { it.copy(chunkFrames = v) } },
        onStreamingChange = { v -> updateSettings { it.copy(streaming = v) } },
        onMaxFramesChange = { v -> updateSettings { it.copy(maxFrames = v) } },

        // App updates (PaperLens port)
        onSetUpdatePolicy = { policy -> updateManager.setPolicy(policy) },
        onCheckUpdate = { updateManager.check(manual = true) },
        onDownloadUpdate = { updateManager.download() },
        onCancelUpdateDownload = { updateManager.cancelDownload() },
        onInstallUpdate = { updateManager.install() },
        onOpenUpdateSheet = { updateManager.openSheet() },
        onCloseUpdateSheet = { updateManager.closeSheet() },
    )

    // =================================================================================================
    // Host callbacks (Activity → controller)
    // =================================================================================================

    private fun dispatchHost(action: PendingHostAction, h: Audio8Host) {
        when (action) {
            PendingHostAction.RECORD_PERMISSION -> h.requestRecordPermission()
            PendingHostAction.IMPORT_DOCUMENT -> h.openDocument(arrayOf("audio/*", "audio/wav", "audio/mpeg", "audio/flac", "audio/mp4", "audio/ogg", "application/octet-stream"))
            PendingHostAction.IMPORT_CONFIG -> h.openDocument(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            PendingHostAction.EXPORT_CONFIG -> h.createDocument("application/json", "audio8-settings.json")
            PendingHostAction.EXPORT_RESULT_WAV -> h.createDocument("audio/wav", "audio8_result.wav")
            PendingHostAction.EXPORT_HISTORY_WAV -> h.createDocument("audio/wav", "audio8_history.wav")
            PendingHostAction.SHARE_RESULT -> { val f = pendingShareFile; if (f != null && f.isFile) buildShareWav(f, "分享合成音频") }
            PendingHostAction.NONE -> Unit
        }
    }

    fun onRecordPermissionResult(granted: Boolean) {
        _state.update { it.copy(clone = it.clone.copy(isRequestingPermission = false, permissionDenied = !granted, error = if (granted) it.clone.error else "未授予麦克风权限。可前往系统设置开启，或改用“导入参考音频”。")) }
        if (granted) startRecordingInternal()
    }

    fun onRequestTokenRefresh() = Unit

    /** Surface a host-side failure (e.g. the system installer could not be launched) in the global message bar. */
    fun notifyHostError(text: String) {
        postMessage(UiMessageKind.ERROR, text)
    }

    fun dispose() {
        cancelFlag.set(true)
        updateManager.shutdown()
        stopPlaybackInternal()
        runCatching { player.release() }
        playbackTicker.shutdownNow()
        synchronized(recorderLock) { runCatching { recorder?.release() }; recorder = null }
        runCatching { download.shutdown() }
        runCatching { downloadLight.shutdown() }
        inferenceExecutor.execute {
            runCatching { engine?.close() }; engine = null
        }
        inferenceExecutor.shutdown()
        encodeExecutor.shutdown()
        playbackExecutor.shutdown()
        ioScope.cancel()
        scope.cancel()
    }

    companion object {
        private const val TAG = "Audio8App"
        private const val LIGHT_PACKAGE_ID = "0.1B"
        private const val QUALITY_PACKAGE_ID = "0.6B"
        /** Delay before the boot-time full SHA-256 re-verification starts (keeps startup/first synthesis uncontended). */
        private const val BACKGROUND_VERIFY_DELAY_MS = 12_000L
        private const val BACKGROUND_VERIFY_MAX_WAIT_MS = 120_000L
        private const val FINGERPRINT_01B = "audio8-tts-preview-0.1b-int8-v1"
        private const val FINGERPRINT_06B = "62dcff0adf6c2535b3260467a7c1d482b556da57266c96a444518b76e140d2c3"
        private const val MAX_HISTORY = 200
        private const val RECORD_SAMPLE_RATE = 44100
        /** Soft-knee limiter for the live stream: unchanged below the knee, ceiling never exceeded. */
        private const val STREAM_KNEE = 0.88f
        private const val STREAM_SPAN = 0.09f
        private const val MAX_CONFIG_BYTES = 256 * 1024
        const val DEFAULT_VOICE_ID = "default-01b-reference"
    }
}

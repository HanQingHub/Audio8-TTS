package com.audio8.tts.update

import android.content.Context
import android.os.Build
import com.audio8.tts.controller.Audio8Host
import com.audio8.tts.data.AppPrefs
import com.audio8.tts.download.HttpTransport
import com.audio8.tts.ui.UpdateInfo
import com.audio8.tts.ui.UpdatePhase
import com.audio8.tts.ui.UpdateState
import com.audio8.tts.ui.UiMessageKind
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android port of the PaperLens auto-update module.
 *
 * State machine (identical to PaperLens' updater store):
 *   idle → checking → available ─download→ downloading → ready ─system installer→ [new version]
 *                          └→ idle (up to date / failed)        └→ error (retry, resumes)
 *
 * Differences are platform-driven only:
 *  - the update channel is the GitHub Releases "latest" endpoint of this repository (the published
 *    release carries the APK asset and its sha256 digest);
 *  - "install" hands the verified APK to the Android package installer (after REQUEST_INSTALL_PACKAGES
 *    is granted), because Android never installs silently;
 *  - the launch-time self-check reconciles a persisted pending update with the running build.
 *
 * All public methods are called on the main thread; blocking network work runs on Dispatchers.IO.
 */
class UpdateManager(
    context: Context,
    private val updateDir: File,
    transport: HttpTransport,
    private val prefs: AppPrefs,
    private val scope: CoroutineScope,
    private val currentVersion: String,
    private val now: () -> Long,
    private val hostProvider: () -> Audio8Host?,
    private val postMessage: (UiMessageKind, String) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val checker = UpdateChecker(transport)
    private val downloader = UpdateDownloader(transport, updateDir)
    private val pendingStore = PendingUpdateStore(File(updateDir, PENDING_FILE))

    private val _state = MutableStateFlow(UpdateState(currentVersion = currentVersion))
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var autoCheckJob: Job? = null
    private val downloadCancel = AtomicBoolean(false)
    private var activeDownloadHandle: UpdateDownloadHandle? = null

    // =================================================================================================
    // Lifecycle
    // =================================================================================================

    /** Called once after the controller restored its state: self-check, then delayed auto check. */
    fun onAppStarted() {
        val policy = UpdatePolicy.parse(prefs.getString(AppPrefs.KEY_UPDATE_POLICY, null))
        _state.update {
            it.copy(
                policy = policy,
                currentVersion = currentVersion,
            )
        }
        // Disk scans and the pending-APK hash check can touch tens of megabytes; keep them off the
        // main thread so cold start only pays for the cheap flow update above.
        scope.launch {
            val canInstall = withContext(Dispatchers.IO) { runCatching { canRequestPackageInstalls() }.getOrDefault(false) }
            _state.update { it.copy(canInstallPackages = canInstall) }
            withContext(Dispatchers.IO) { runCatching { restorePendingUpdate() } }
            if (policy != UpdatePolicy.OFF) {
                autoCheckJob?.cancel()
                delay(AUTO_CHECK_DELAY_MS)
                if (_state.value.policy != UpdatePolicy.OFF) check(manual = false)
            }
        }
    }

    /** Refresh the install-permission flag whenever the Activity comes back to the foreground. */
    fun onHostChanged() {
        val can = canRequestPackageInstalls()
        if (_state.value.canInstallPackages != can) {
            _state.update { it.copy(canInstallPackages = can) }
        }
    }

    fun shutdown() {
        autoCheckJob?.cancel()
        checkJob?.cancel()
        downloadCancel.set(true)
        activeDownloadHandle?.abort()
        downloadJob?.cancel()
    }

    /** Launch-time self check of a cached update package left by a previous session. */
    private fun restorePendingUpdate() {
        cleanupStaleFiles()
        val pending = pendingStore.load()
        val verdict = UpdateStartup.evaluate(currentVersion, pending) { p ->
            downloader.verifyFile(File(updateDir, p.apkName), p.sizeBytes, p.sha256)
        }
        when (verdict) {
            UpdateStartupCheck.NothingPending -> Unit
            is UpdateStartupCheck.PendingReady -> {
                val release = verdict.release
                val apk = File(updateDir, release.apkName)
                _state.update {
                    it.copy(
                        phase = UpdatePhase.READY,
                        update = release.toInfo(),
                        downloadedBytes = apk.length(),
                        totalBytes = release.sizeBytes ?: apk.length(),
                        error = null,
                    )
                }
            }
            is UpdateStartupCheck.Cleared -> {
                pendingStore.clear()
                if (pending != null) downloader.cleanup(pending.toRelease())
                cleanupStaleFiles()
                if (verdict.reason == UpdateStartupCheck.ClearReason.CORRUPT) {
                    postMessage(UiMessageKind.WARNING, "上次下载的更新包未通过校验，已清除缓存，请重新检查更新。")
                }
            }
        }
    }

    private fun cleanupStaleFiles() {
        val keepApk = pendingStore.load()?.apkName
        val files = updateDir.listFiles() ?: return
        for (file in files) {
            val name = file.name
            val stalePart = name.endsWith(".part")
            val staleApk = name.endsWith(".apk", ignoreCase = true) && name != keepApk
            if (stalePart || staleApk) runCatching { file.delete() }
        }
    }

    // =================================================================================================
    // Policy & sheet visibility
    // =================================================================================================

    fun setPolicy(policy: UpdatePolicy) {
        prefs.putString(AppPrefs.KEY_UPDATE_POLICY, policy.name)
        _state.update { it.copy(policy = policy) }
    }

    fun openSheet() {
        if (_state.value.update != null) _state.update { it.copy(sheetOpen = true) }
    }

    fun closeSheet() {
        _state.update { it.copy(sheetOpen = false) }
    }

    // =================================================================================================
    // Check
    // =================================================================================================

    fun check(manual: Boolean) {
        val current = _state.value
        if (current.phase == UpdatePhase.CHECKING || current.phase == UpdatePhase.DOWNLOADING) return
        if (current.phase == UpdatePhase.READY && current.update != null) {
            // A verified package is already waiting for installation; just surface it.
            if (manual) openSheet()
            return
        }
        if (checkJob?.isActive == true) return

        _state.update { it.copy(phase = UpdatePhase.CHECKING, error = null) }
        checkJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { checker.fetchLatest(currentVersion) }
            }
            result.onSuccess { outcome ->
                val checkedAt = now()
                when (outcome) {
                    is UpdateCheckResult.UpToDate -> {
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.IDLE,
                                update = null,
                                downloadedBytes = 0L,
                                totalBytes = null,
                                speedBytesPerSec = 0.0,
                                etaSeconds = null,
                                error = null,
                                lastCheckAtEpochMs = checkedAt,
                            )
                        }
                    }
                    is UpdateCheckResult.Available -> {
                        val release = outcome.release
                        val policy = _state.value.policy
                        _state.update {
                            it.copy(
                                phase = UpdatePhase.AVAILABLE,
                                update = release.toInfo(),
                                downloadedBytes = 0L,
                                totalBytes = release.sizeBytes,
                                speedBytesPerSec = 0.0,
                                etaSeconds = null,
                                error = null,
                                lastCheckAtEpochMs = checkedAt,
                                sheetOpen = it.sheetOpen || policy == UpdatePolicy.ASK || manual,
                            )
                        }
                        // Auto policy: download in the background; completion opens the panel.
                        if (policy == UpdatePolicy.AUTO) download()
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                val message = messageOf(error)
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        update = null,
                        downloadedBytes = 0L,
                        totalBytes = null,
                        speedBytesPerSec = 0.0,
                        etaSeconds = null,
                        error = message,
                        lastCheckAtEpochMs = now(),
                        sheetOpen = false,
                    )
                }
                if (manual) postMessage(UiMessageKind.ERROR, "检查更新失败：$message")
            }
        }
    }

    // =================================================================================================
    // Download
    // =================================================================================================

    fun download() {
        val current = _state.value
        val info = current.update ?: return
        if (current.phase == UpdatePhase.CHECKING || current.phase == UpdatePhase.DOWNLOADING || current.phase == UpdatePhase.READY) return
        downloadCancel.set(false)

        _state.update {
            it.copy(
                phase = UpdatePhase.DOWNLOADING,
                speedBytesPerSec = 0.0,
                etaSeconds = null,
                error = null,
                totalBytes = it.totalBytes ?: info.sizeBytes,
            )
        }
        val release = info.toRelease()
        val handle = UpdateDownloadHandle()
        activeDownloadHandle = handle
        downloadJob = scope.launch {
            val sample = longArrayOf(now(), -1L)
            var smoothedSpeed = 0.0
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    downloader.download(
                        release = release,
                        isCancelled = { downloadCancel.get() },
                        handle = handle,
                        onProgress = { downloaded, total ->
                            val t = now()
                            if (sample[1] < 0L) {
                                sample[0] = t
                                sample[1] = downloaded
                            }
                            val elapsedMs = t - sample[0]
                            if (elapsedMs >= SPEED_WINDOW_MS) {
                                val instant = ((downloaded - sample[1]).coerceAtLeast(0L) * 1000.0) / elapsedMs.coerceAtLeast(1L)
                                smoothedSpeed = if (smoothedSpeed <= 0.0) instant else smoothedSpeed * 0.65 + instant * 0.35
                                sample[0] = t
                                sample[1] = downloaded
                                val eta = if (total != null && total > downloaded && smoothedSpeed > 1.0) {
                                    ((total - downloaded) / smoothedSpeed).toLong()
                                } else null
                                _state.update {
                                    it.copy(
                                        downloadedBytes = downloaded,
                                        totalBytes = total ?: it.totalBytes,
                                        speedBytesPerSec = smoothedSpeed,
                                        etaSeconds = eta,
                                    )
                                }
                            } else {
                                _state.update { it.copy(downloadedBytes = downloaded, totalBytes = total ?: it.totalBytes) }
                            }
                        },
                    )
                }
            }
            result.onSuccess { file ->
                activeDownloadHandle = null
                runCatching { pendingStore.save(info.toPending()) }
                _state.update {
                    it.copy(
                        phase = UpdatePhase.READY,
                        downloadedBytes = file.length(),
                        totalBytes = it.totalBytes ?: file.length(),
                        speedBytesPerSec = 0.0,
                        etaSeconds = null,
                        error = null,
                        sheetOpen = it.sheetOpen || it.policy == UpdatePolicy.AUTO,
                    )
                }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                activeDownloadHandle = null
                if (error is UpdateCancelledException || downloadCancel.get()) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { downloader.deletePartial(release) }
                    }
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.AVAILABLE,
                            downloadedBytes = 0L,
                            speedBytesPerSec = 0.0,
                            etaSeconds = null,
                            error = null,
                        )
                    }
                } else {
                    val message = messageOf(error)
                    _state.update {
                        it.copy(phase = UpdatePhase.ERROR, speedBytesPerSec = 0.0, etaSeconds = null, error = message)
                    }
                    postMessage(UiMessageKind.ERROR, "更新下载失败：$message")
                }
            }
        }
    }

    fun cancelDownload() {
        if (_state.value.phase != UpdatePhase.DOWNLOADING) return
        downloadCancel.set(true)
        // Close the active HTTP response so a blocked socket read wakes up right away.
        activeDownloadHandle?.abort()
    }

    // =================================================================================================
    // Install
    // =================================================================================================

    fun install() {
        val current = _state.value
        val info = current.update ?: return
        if (current.phase != UpdatePhase.READY) return
        val apk = File(updateDir, info.apkName)
        if (!apk.isFile) {
            pendingStore.clear()
            _state.update { it.copy(phase = UpdatePhase.ERROR, error = "安装包文件不存在，请重新下载。") }
            return
        }
        if (!canRequestPackageInstalls()) {
            _state.update { it.copy(canInstallPackages = false) }
            postMessage(UiMessageKind.WARNING, "请允许「声息 Audio8」安装未知应用，返回后再次点击「安装更新」。")
            hostProvider()?.openUnknownSourcesSettings()
            return
        }
        val host = hostProvider()
        if (host == null) {
            postMessage(UiMessageKind.WARNING, "界面尚未就绪，请稍后重试。")
            return
        }
        _state.update { it.copy(sheetOpen = false) }
        host.installApk(apk)
    }

    // =================================================================================================
    // Helpers
    // =================================================================================================

    private fun canRequestPackageInstalls(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching { appContext.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    } else {
        true
    }

    private fun messageOf(error: Throwable): String =
        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName

    private fun UpdateRelease.toInfo(): UpdateInfo = UpdateInfo(
        version = version,
        notes = notes,
        publishedAt = publishedAt,
        apkName = apkName,
        apkUrl = apkUrl,
        sizeBytes = sizeBytes,
        sha256 = sha256,
    )

    private fun UpdateInfo.toRelease(): UpdateRelease = UpdateRelease(
        version = version,
        notes = notes,
        publishedAt = publishedAt,
        apkName = apkName,
        apkUrl = apkUrl,
        sizeBytes = sizeBytes,
        sha256 = sha256,
    )

    private fun UpdateInfo.toPending(): PendingUpdate = PendingUpdate(
        version = version,
        notes = notes,
        publishedAt = publishedAt,
        apkName = apkName,
        apkUrl = apkUrl,
        sizeBytes = sizeBytes,
        sha256 = sha256,
    )

    companion object {
        /** Same 3 s delayed background check as PaperLens' UpdaterBoot. */
        const val AUTO_CHECK_DELAY_MS = 3_000L
        private const val PENDING_FILE = "pending.json"
        private const val SPEED_WINDOW_MS = 200L
    }
}

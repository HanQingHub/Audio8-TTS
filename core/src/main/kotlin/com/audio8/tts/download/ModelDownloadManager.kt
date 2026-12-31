package com.audio8.tts.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Resumable, checksum-verified, multi-source model downloader written in pure Kotlin/JVM.
 *
 * ### Public API (for controllers)
 * - Construction: `ModelDownloadManager(catalog, packageId, targetDir, transport = HttpUrlConnectionTransport(),
 *   networkPolicy = null, storageSpace = StorageSpaceProvider.FILE_USABLE_SPACE, config = DownloadConfig(), scope = null)`
 * - Observe: [progress] (`StateFlow<DownloadProgress>`); read [packageId], [targetDir].
 * - Commands (non-suspending, safe to call from the main thread): [start], [pause], [resume], [cancel], [retry], [shutdown].
 * - Configuration: [setSourceOrder], [setDisabledSources], [setSourceEnabled], [setWifiOnly], [setNetworkPolicy], [updateCatalog].
 * - Verification: `suspend fun verifyInstalled(onFile: ((FileVerification) -> Unit)? = null): VerificationReport`
 *   (also `ModelDownloadManager.verifyDirectory(pkg, dir)` for assets extracted from the APK).
 * - `suspend fun runUntilFinished(): DownloadProgress` starts (if needed) and suspends until the current job stops.
 *
 * ### Layout
 * - Final files: `targetDir/<manifest path>` (e.g. `targetDir/slow_ar_int4.onnx.data`).
 * - Part files: `targetDir/.partial/<manifest path>/<index>.part` (index = 0-based chunk number).
 * - Assembly scratch: `targetDir/.partial/<manifest path>.assembling` (deleted/renamed on success).
 * - Optional preferences: `targetDir/.download-state.json` (source order, disabled sources, wifiOnly).
 *
 * ### State machine
 * `Idle -> Running -> (WaitingForWifi -> Running)* -> Verifying -> Completed`
 * Pausing/cancelling aborts the in-flight HTTP read immediately and keeps `.partial` bytes on disk;
 * `resume()`/`start()` re-scans the target directory and continues from those bytes. `retry()` is the
 * same as `resume()` but additionally clears source health/cooldowns after a failure.
 */
class ModelDownloadManager(
    catalog: ModelCatalog,
    val packageId: String,
    val targetDir: File,
    private val transport: HttpTransport = HttpUrlConnectionTransport(),
    networkPolicy: NetworkPolicy? = null,
    private val storageSpace: StorageSpaceProvider = StorageSpaceProvider.FILE_USABLE_SPACE,
    private val config: DownloadConfig = DownloadConfig(),
    scope: CoroutineScope? = null,
) : AutoCloseable {

    private val lock = Any()
    private val publishLock = Any()
    private val attemptLock = Any()
    private val attemptSeq = AtomicLong(0)
    private val attemptLog = ArrayDeque<SourceAttempt>()
    private val generation = AtomicLong(0)
    private val health = ConcurrentHashMap<String, SourceHealth>()
    private val cancellable: CancellableTransport = DefaultCancellableTransport(transport)

    private var catalogRef: ModelCatalog = catalog
    private var userOrder: List<String>? = null
    private var disabledSet: Set<String> = emptySet()
    private var wifiOnlyFlag: Boolean = false
    private var policy: NetworkPolicy? = networkPolicy
    private var control: RunControl? = null
    private var activeJob: Job? = null
    private var closed = false
    private val ownsScope = scope == null
    private val workScope: CoroutineScope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _progress = MutableStateFlow(initialProgress(catalog.pkg(packageId)))
    /** Observable download state; updated from the engine thread and from control methods. */
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

    /** Current source preference order (includes disabled sources until filtered). */
    val sourceOrder: List<String> get() = synchronized(lock) { catalogRef.orderedSources(packageId, userOrder, emptySet()).map { it.id } }

    /** Currently disabled source ids. */
    val disabledSources: Set<String> get() = synchronized(lock) { disabledSet }

    val wifiOnly: Boolean get() = synchronized(lock) { wifiOnlyFlag }

    /** True while a start/pause/resume/cancel cycle has an active engine coroutine. */
    val isActive: Boolean get() = activeJob?.isActive == true

    init {
        val pkg = catalog.pkg(packageId)
        loadPersistedState(pkg)
        _progress.value = initialProgress(pkg)
    }

    private fun initialProgress(pkg: ModelPackage): DownloadProgress {
        val order = catalogRef.orderedSources(packageId, userOrder, disabledSet).map { it.id }
        return DownloadProgress(
            packageId = pkg.id,
            status = DownloadStatus.Idle,
            totalBytes = pkg.totalBytes,
            filesTotal = pkg.files.size,
            health = pkg.sources.map { SourceHealth(it.id) },
            sourceOrder = order,
            disabledSources = disabledSet,
            wifiOnly = wifiOnlyFlag,
        )
    }

    // ------------------------------------------------------------------ configuration API

    /** Replaces the source order (first = most preferred). Unknown ids raise [ModelCatalogException]. */
    @Synchronized
    fun setSourceOrder(order: List<String>) {
        synchronized(lock) {
            val known = catalogRef.pkg(packageId).sources.map { it.id }.toSet()
            val unknown = order.filter { it !in known }
            if (unknown.isNotEmpty()) throw ModelCatalogException("源顺序包含未知源: $unknown")
            userOrder = order.distinct()
            persistState()
            refreshConfigInProgress()
        }
    }

    /** Disables the given sources; they are skipped until re-enabled. */
    @Synchronized
    fun setDisabledSources(disabled: Set<String>) {
        synchronized(lock) {
            val known = catalogRef.pkg(packageId).sources.map { it.id }.toSet()
            val unknown = disabled.filter { it !in known }
            if (unknown.isNotEmpty()) throw ModelCatalogException("未知下载源: $unknown")
            disabledSet = disabled.toSet()
            persistState()
            refreshConfigInProgress()
        }
    }

    fun setSourceEnabled(id: String, enabled: Boolean) {
        synchronized(lock) {
            val next = disabledSet.toMutableSet()
            if (enabled) next.remove(id) else next.add(id)
            setDisabledSources(next)
        }
    }

    /** Enables/disables the Wi-Fi-only gate. Takes effect on the next read; dropping Wi-Fi pauses the run. */
    @Synchronized
    fun setWifiOnly(enabled: Boolean) {
        synchronized(lock) {
            wifiOnlyFlag = enabled
            persistState()
            refreshConfigInProgress()
        }
    }

    fun setNetworkPolicy(policy: NetworkPolicy?) {
        synchronized(lock) { this.policy = policy }
    }

    /**
     * Replaces the catalog used for subsequent attempts (external override / updated manifest).
     * The manager's [packageId] must exist in [newCatalog]. Order entries unknown to the new catalog are dropped.
     */
    @Synchronized
    fun updateCatalog(newCatalog: ModelCatalog) {
        synchronized(lock) {
            newCatalog.pkg(packageId)
            catalogRef = newCatalog
            val known = newCatalog.pkg(packageId).sources.map { it.id }.toSet()
            userOrder = userOrder?.filter { it in known }?.takeIf { it.isNotEmpty() }
            disabledSet = disabledSet.filter { it in known }.toSet()
            persistState()
            refreshConfigInProgress()
        }
    }

    private fun refreshConfigInProgress() {
        val pkg = catalogRef.pkg(packageId)
        val order = catalogRef.orderedSources(packageId, userOrder, disabledSet).map { it.id }
        synchronized(publishLock) {
            _progress.value = _progress.value.copy(
                sourceOrder = order,
                disabledSources = disabledSet,
                wifiOnly = wifiOnlyFlag,
                health = pkg.sources.map { health[it.id] ?: SourceHealth(it.id) },
            )
        }
    }

    // ------------------------------------------------------------------ control API

    /** Starts (or restarts after pause/failure/cancel) the engine. Idempotent while a run is active. */
    fun start() = launchRun(resetHealth = false)

    /** Resumes a paused/cancelled/failed download from the part files on disk. */
    fun resume() = launchRun(resetHealth = false)

    /** Like [resume], and also clears source health/cooldown so every enabled source is tried fresh. */
    fun retry() = launchRun(resetHealth = true)

    /**
     * Requests a pause. The in-flight HTTP read is aborted immediately; part files are kept.
     * Status becomes [DownloadStatus.Paused] (unless the run had already finished).
     */
    fun pause() {
        val c: RunControl
        synchronized(lock) {
            val cur = control ?: return
            if (activeJob?.isActive != true || cur.cancelRequested) return
            cur.pauseRequested = true
            c = cur
        }
        abortRun(c)
        synchronized(publishLock) {
            if (control === c && !c.cancelRequested) {
                val cur = _progress.value
                if (cur.status == DownloadStatus.Running || cur.status == DownloadStatus.WaitingForWifi || cur.status == DownloadStatus.Verifying) {
                    _progress.value = cur.copy(status = DownloadStatus.Paused, bytesPerSecond = 0, etaSeconds = null, error = null)
                }
            }
        }
    }

    /**
     * Cancels the active run. Part files are kept for a later [resume], unless [cleanup] is true
     * (then `.partial` is removed after the engine has stopped). Safe to call at any time.
     */
    fun cancel(cleanup: Boolean = false) {
        val c: RunControl
        val prev: Job?
        synchronized(lock) {
            val cur = control ?: return
            if (activeJob?.isActive != true || cur.cancelRequested) return
            cur.cancelRequested = true
            cur.pauseRequested = false
            c = cur
            prev = activeJob
        }
        abortRun(c)
        synchronized(publishLock) {
            if (control === c) {
                _progress.value = _progress.value.copy(status = DownloadStatus.Cancelled, bytesPerSecond = 0, etaSeconds = null, error = null)
            }
        }
        if (cleanup) {
            workScope.launch {
                prev?.join()
                // The cancelled run has stopped (prev joined); always remove its partial data,
                // even if a new run was started in the meantime (the new run owns fresh parts).
                File(targetDir, PARTIAL_DIR).deleteRecursively()
            }
        }
    }

    /** Deletes `.partial` when no run is active. Returns false if a run is active. */
    @Synchronized
    fun clearPartial(): Boolean {
        if (activeJob?.isActive == true) return false
        val dir = File(targetDir, PARTIAL_DIR)
        return !dir.exists() || dir.deleteRecursively()
    }

    /**
     * Suspends until the currently scheduled run stops (Completed, Failed, Paused or Cancelled).
     * Starts a run first if none is active. With Wi-Fi-only waiting, this keeps suspending until
     * Wi-Fi returns (or the run is paused/cancelled).
     */
    suspend fun runUntilFinished(): DownloadProgress {
        start()
        while (true) {
            val job = synchronized(lock) { activeJob }
            if (job == null || !job.isActive) break
            job.join()
        }
        return _progress.value
    }

    /** Stops the engine and cancels the internal scope (if owned). The manager cannot be restarted afterwards. */
    fun shutdown() {
        val c: RunControl?
        synchronized(lock) {
            closed = true
            c = control
            if (c != null) c.cancelRequested = true
        }
        if (c != null) abortRun(c)
        if (ownsScope) workScope.cancel()
    }

    override fun close() = shutdown()

    // ------------------------------------------------------------------ verification API

    /**
     * Verifies every manifest file under [targetDir] by size and SHA-256. Pure read-only check;
     * [onFile] is invoked per file (incremental verification callback).
     */
    suspend fun verifyInstalled(onFile: ((FileVerification) -> Unit)? = null): VerificationReport =
        verifyDirectory(currentPackage(), targetDir, onFile)

    /** The package definition currently in use. */
    fun currentPackage(): ModelPackage = synchronized(lock) { catalogRef.pkg(packageId) }

    /** Human-readable target file location for a manifest entry. */
    fun targetFileFor(path: String): File = File(targetDir, path)

    // ------------------------------------------------------------------ persistence

    @Serializable
    private data class PersistedState(
        val schemaVersion: Int = 1,
        val packageId: String,
        val sourceOrder: List<String>? = null,
        val disabledSources: Set<String> = emptySet(),
        val wifiOnly: Boolean = false,
    )

    private fun stateFile() = File(targetDir, STATE_FILE)

    private fun loadPersistedState(pkg: ModelPackage) {
        val f = stateFile()
        if (!f.isFile) return
        try {
            val st = stateJson.decodeFromString(PersistedState.serializer(), f.readText(Charsets.UTF_8))
            if (st.packageId != pkg.id) return
            val known = pkg.sources.map { it.id }.toSet()
            userOrder = st.sourceOrder?.filter { it in known }?.takeIf { it.isNotEmpty() }
            disabledSet = st.disabledSources.filter { it in known }.toSet()
            wifiOnlyFlag = st.wifiOnly
        } catch (_: Exception) {
            // A corrupt preferences file must never prevent downloads; defaults are used instead.
        }
    }

    /** Caller holds [lock]. Best-effort atomic write. */
    private fun persistState() {
        try {
            if (!targetDir.exists() && !targetDir.mkdirs()) return
            val st = PersistedState(packageId = packageId, sourceOrder = userOrder, disabledSources = disabledSet, wifiOnly = wifiOnlyFlag)
            val tmp = File(targetDir, "$STATE_FILE.tmp")
            tmp.writeText(stateJson.encodeToString(PersistedState.serializer(), st), Charsets.UTF_8)
            val dst = stateFile()
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: Exception) {
            // Preferences persistence is optional; part files are the source of truth for resume.
        }
    }

    // ------------------------------------------------------------------ engine launch

    private class RunControl(val token: Long) {
        @Volatile var pauseRequested: Boolean = false
        @Volatile var cancelRequested: Boolean = false
        @Volatile var abortRequested: Boolean = false
        val abort = AbortHandle()
    }

    private fun abortRun(c: RunControl) {
        c.abortRequested = true
        c.abort.abort()
    }

    private fun launchRun(resetHealth: Boolean) {
        val c: RunControl
        synchronized(lock) {
            if (closed) return
            val prev = activeJob
            val cur = control
            // A run publishes its terminal snapshot just before its coroutine completes. During that short
            // window `prev.isActive` is still true although the run is logically over; a retry (or a restart
            // after failure/cancellation) must be able to supersede it instead of being swallowed as a no-op.
            val status = _progress.value.status
            val logicallyFinished = status == DownloadStatus.Failed || status == DownloadStatus.Cancelled ||
                (resetHealth && status == DownloadStatus.Completed)
            if (prev?.isActive == true && cur != null && !cur.pauseRequested && !cur.cancelRequested && !logicallyFinished) return
            c = RunControl(generation.incrementAndGet())
            c.abort.reset()
            control = c
            if (resetHealth) health.clear()
            val job = workScope.launch {
                try {
                    prev?.join()
                } catch (_: CancellationException) {
                }
                // A newer start/resume/cancel may have superseded this run while it waited for the old job to stop.
                if (control === c) runEngine(c)
            }
            activeJob = job
            // A new run supersedes the previous terminal snapshot: clear Failed/Cancelled/Paused/Completed
            // atomically with the launch (while still holding `lock`, so concurrent start()/resume() calls
            // observe Running and stay idempotent) so callers and waitTerminal-style observers can never
            // mistake the old terminal state for the outcome of the run they just requested.
            synchronized(publishLock) {
                val cur = _progress.value
                if (cur.status != DownloadStatus.Running) {
                    _progress.value = cur.copy(
                        status = DownloadStatus.Running,
                        bytesPerSecond = 0,
                        etaSeconds = null,
                        currentFile = null,
                        currentFileBytes = 0,
                        currentSourceId = null,
                        currentSourceLabel = null,
                        error = null,
                    )
                }
            }
        }
    }

    private fun publish(c: RunControl, transform: (DownloadProgress) -> DownloadProgress): Boolean {
        synchronized(publishLock) {
            if (control !== c || c.cancelRequested) return false
            _progress.value = transform(_progress.value)
            return true
        }
    }

    private suspend fun runEngine(c: RunControl) {
        withContext(Dispatchers.IO) {
            val run = Run(c)
            try {
                run.execute()
            } catch (e: CancellationException) {
                run.emit(force = true, status = DownloadStatus.Cancelled)
                throw e
            } catch (e: Exception) {
                run.fail(DownloadError(DownloadErrorCode.Unexpected, "下载出现未预期错误: ${e.message ?: e.javaClass.simpleName}", filePath = run.currentFile?.path))
            }
        }
    }

    private fun orderedSourcesForRun(): List<MirrorSource> {
        val cat: ModelCatalog
        val order: List<String>?
        val disabled: Set<String>
        synchronized(lock) {
            cat = catalogRef
            order = userOrder
            disabled = disabledSet
        }
        val base = cat.orderedSources(packageId, order, disabled)
        val now = System.currentTimeMillis()
        val ready = ArrayList<MirrorSource>(base.size)
        val cooling = ArrayList<MirrorSource>()
        for (s in base) {
            val h = health[s.id]
            if (h != null && !h.healthy && h.cooldownUntilMillis > now) cooling.add(s) else ready.add(s)
        }
        ready.addAll(cooling)
        return ready
    }

    private fun healthSnapshot(pkg: ModelPackage): List<SourceHealth> = pkg.sources.map { health[it.id] ?: SourceHealth(it.id) }

    private fun attemptSnapshot(): List<SourceAttempt> = synchronized(attemptLock) { attemptLog.toList() }

    private fun recordAttempt(
        f: ModelFile,
        s: MirrorSource,
        rangeStart: Long,
        rangeEnd: Long,
        outcome: AttemptOutcome,
        httpStatus: Int? = null,
        bytes: Long = 0,
        message: String? = null,
    ) {
        val entry = SourceAttempt(attemptSeq.incrementAndGet(), System.currentTimeMillis(), f.path, s.id, rangeStart, rangeEnd, outcome, httpStatus, bytes, message)
        synchronized(attemptLock) {
            attemptLog.addLast(entry)
            while (attemptLog.size > config.maxAttemptLogEntries) attemptLog.removeFirst()
        }
    }

    private fun markSourceSuccess(id: String) {
        health.compute(id) { _, old ->
            val o = old ?: SourceHealth(id)
            o.copy(attempts = o.attempts + 1, successes = o.successes + 1, consecutiveFailures = 0, healthy = true, lastError = null, cooldownUntilMillis = 0)
        }
    }

    private fun markSourceFailure(id: String, message: String) {
        health.compute(id) { _, old ->
            val o = old ?: SourceHealth(id)
            o.copy(
                attempts = o.attempts + 1,
                consecutiveFailures = o.consecutiveFailures + 1,
                healthy = false,
                lastError = message,
                cooldownUntilMillis = System.currentTimeMillis() + config.unhealthyCooldownMillis,
            )
        }
    }

    // ------------------------------------------------------------------ one download run

    private enum class StopReason { Eof, Pause, Cancel, Wifi, Io, Disk }

    private class PumpResult(val stop: StopReason, val written: Long, val error: IOException? = null)

    private sealed class Step {
        object Next : Step()
        /** Body of a 200 response was consumed; re-issue the next Range request from the first incomplete part. */
        object Restart : Step()
        object WaitWifi : Step()
        object Stop : Step()
        object Reset416 : Step()
        data class Fail(val error: DownloadError) : Step()
        data class Retryable(val error: DownloadError) : Step()
    }

    private sealed class SourceOutcome {
        object Done : SourceOutcome()
        object Stopped : SourceOutcome()
        data class Failed(val error: DownloadError) : SourceOutcome()
    }

    private sealed class AssembleOutcome {
        object Ok : AssembleOutcome()
        object Stopped : AssembleOutcome()
        data class Bad(val code: DownloadErrorCode, val message: String) : AssembleOutcome()
    }

    private inner class Run(val c: RunControl) {
        val pkg: ModelPackage = currentPackage()
        var verifiedBytes: Long = 0
        var fileDownloaded: Long = 0
        var completedFiles: Int = 0
        var currentFile: ModelFile? = null
        var currentSource: MirrorSource? = null
        /** Source used by the most recent HTTP attempt (kept after [currentSource] is cleared). */
        var lastRunSource: MirrorSource? = null
        var lastCompletedSource: MirrorSource? = null
        private var lastEmitNanos: Long = 0
        private var lastEmittedBytes: Long = 0
        private val samples = ArrayDeque<Pair<Long, Long>>()
        /** Sources that already delivered a verified file in this run; success health is counted once per source per run. */
        private val succeededSources = HashSet<String>()

        private fun isWifiBlocked(): Boolean {
            val p = synchronized(lock) { policy }
            val w = synchronized(lock) { wifiOnlyFlag }
            return w && p != null && !p.isWifiConnected()
        }

        private fun publishSnapshot(snap: DownloadProgress) {
            publish(c) { snap }
        }

        /**
         * Publishes the current snapshot (throttled unless [force]). [status] defaults to Running;
         * non-Running statuses reset speed/ETA samples.
         */
        fun emit(force: Boolean = false, status: DownloadStatus = DownloadStatus.Running, error: DownloadError? = null) {
            // Never publish an "active" status after a pause was requested; stopped() publishes Paused instead.
            if (c.pauseRequested && (status == DownloadStatus.Running || status == DownloadStatus.WaitingForWifi || status == DownloadStatus.Verifying)) return
            val now = System.nanoTime()
            if (!force && config.emitIntervalMillis > 0 && now - lastEmitNanos < config.emitIntervalMillis * 1_000_000L) return
            lastEmitNanos = now
            val downloaded = if (status == DownloadStatus.Completed) pkg.totalBytes else (verifiedBytes + fileDownloaded).coerceIn(0L, pkg.totalBytes)
            var speed = 0L
            var eta: Long? = null
            if (status == DownloadStatus.Running) {
                if (downloaded < lastEmittedBytes) samples.clear()
                samples.addLast(now to downloaded)
                val windowNanos = config.speedWindowMillis * 1_000_000L
                while (samples.size > 1 && now - samples.first().first > windowNanos) samples.removeFirst()
                val first = samples.first()
                val dt = now - first.first
                val db = downloaded - first.second
                if (dt > 0 && db > 0) {
                    val bps = db.toDouble() * 1_000_000_000.0 / dt.toDouble()
                    speed = bps.toLong().coerceAtLeast(1L)
                    val remaining = (pkg.totalBytes - downloaded).coerceAtLeast(0)
                    eta = Math.round(remaining.toDouble() / bps)
                }
            } else {
                samples.clear()
            }
            lastEmittedBytes = downloaded
            if (status == DownloadStatus.Completed) lastCompletedSource = lastRunSource
            val src = when {
                currentSource != null -> currentSource
                status == DownloadStatus.Completed -> lastCompletedSource
                else -> null
            }
            val f = currentFile
            val order = synchronized(lock) { catalogRef.orderedSources(packageId, userOrder, disabledSet).map { it.id } }
            val snap = DownloadProgress(
                packageId = pkg.id,
                status = status,
                downloadedBytes = downloaded,
                totalBytes = pkg.totalBytes,
                bytesPerSecond = speed,
                etaSeconds = eta,
                currentFile = f?.path,
                currentFileBytes = if (f != null) fileDownloaded else 0L,
                currentFileTotal = f?.size ?: 0L,
                currentSourceId = src?.id,
                currentSourceLabel = src?.label,
                filesCompleted = completedFiles,
                filesTotal = pkg.files.size,
                error = error,
                health = healthSnapshot(pkg),
                attempts = attemptSnapshot(),
                sourceOrder = order,
                disabledSources = synchronized(lock) { disabledSet },
                wifiOnly = synchronized(lock) { wifiOnlyFlag },
            )
            publishSnapshot(snap)
        }

        fun fail(error: DownloadError) {
            emit(force = true, status = DownloadStatus.Failed, error = error)
        }

        /** True if the run must stop; publishes Paused when paused. */
        fun stopped(): Boolean {
            if (c.cancelRequested || control !== c) return true
            if (c.pauseRequested) {
                emit(force = true, status = DownloadStatus.Paused)
                return true
            }
            return false
        }

        private suspend fun ensureWifi(): Boolean {
            var announced = false
            while (true) {
                if (c.cancelRequested || control !== c) return false
                if (c.pauseRequested) {
                    stopped()
                    return false
                }
                if (!isWifiBlocked()) {
                    if (announced) emit(force = true, status = DownloadStatus.Running)
                    return true
                }
                if (!announced) {
                    announced = true
                    emit(
                        force = true,
                        status = DownloadStatus.WaitingForWifi,
                        error = DownloadError(DownloadErrorCode.WifiRequired, "已开启仅 Wi-Fi 下载，等待 Wi-Fi 连接后自动继续"),
                    )
                }
                delay(config.wifiPollMillis)
            }
        }

        // ---------------------------------------------------------- top-level phases

        suspend fun execute() {
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                fail(DownloadError(DownloadErrorCode.StorageError, "无法创建目标目录: ${targetDir.absolutePath}"))
                return
            }
            if (!targetDir.isDirectory) {
                fail(DownloadError(DownloadErrorCode.StorageError, "目标路径不是目录: ${targetDir.absolutePath}"))
                return
            }
            currentFile = null
            currentSource = null
            emit(force = true, status = DownloadStatus.Running)

            // Phase 1: scan existing files and parts.
            val partialRoot = File(targetDir, PARTIAL_DIR)
            val partialBytes = HashMap<String, Long>()
            val verified = HashSet<String>()
            for (f in pkg.files) {
                if (stopped()) return
                val target = File(targetDir, f.path)
                val pdir = File(partialRoot, f.path)
                if (target.isFile && target.length() == f.size) {
                    val actual = try {
                        ModelHashing.sha256Hex(target)
                    } catch (_: IOException) {
                        null
                    }
                    if (actual == f.sha256) {
                        verified.add(f.path)
                        verifiedBytes += f.size
                        completedFiles++
                        if (pdir.exists()) pdir.deleteRecursively()
                        continue
                    }
                }
                // Existing target is corrupt or incomplete: remove it and fetch again.
                if (target.exists() && !target.delete()) {
                    fail(DownloadError(DownloadErrorCode.StorageError, "无法删除损坏的已存在文件: ${target.absolutePath}", filePath = f.path))
                    return
                }
                if (pdir.exists()) {
                    val bytes = sanitizePartialDir(pdir, f, config.partSizeBytes)
                    if (bytes > 0) partialBytes[f.path] = bytes
                }
            }
            if (stopped()) return

            // Phase 2: storage pre-flight.
            var remaining = 0L
            var maxAssemble = 0L
            for (f in pkg.files) {
                if (f.path in verified) continue
                remaining += f.size - (partialBytes[f.path] ?: 0L)
                if (f.size > maxAssemble) maxAssemble = f.size
            }
            val required = remaining + maxAssemble + config.safetyMarginBytes
            val available = storageSpace.availableBytes(targetDir)
            if (available < required) {
                fail(
                    DownloadError(
                        code = DownloadErrorCode.InsufficientStorage,
                        message = "存储空间不足：需要 $required 字节（待下载 $remaining + 拼装预留 $maxAssemble + 安全余量 ${config.safetyMarginBytes}），可用 $available 字节",
                        requiredBytes = required,
                        availableBytes = available,
                    )
                )
                return
            }
            emit(force = true, status = DownloadStatus.Running)

            // Phase 3: download files sequentially.
            for (f in pkg.files) {
                if (stopped()) return
                if (f.path in verified) continue
                currentFile = f
                currentSource = null
                fileDownloaded = partialBytes[f.path] ?: 0L
                val outcome = downloadWithFallback(f, partialRoot)
                when (outcome) {
                    is SourceOutcome.Done -> {
                        verifiedBytes += f.size
                        completedFiles++
                        fileDownloaded = 0
                        currentFile = null
                        currentSource = null
                        emit(force = true, status = DownloadStatus.Running)
                    }
                    is SourceOutcome.Stopped -> {
                        stopped()
                        return
                    }
                    is SourceOutcome.Failed -> {
                        fail(outcome.error)
                        return
                    }
                }
            }
            if (stopped()) return

            // Phase 4: final verification.
            emit(force = true, status = DownloadStatus.Verifying)
            val report = verifyDirectory(pkg, targetDir) { v ->
                if (c.cancelRequested || c.pauseRequested || control !== c) return@verifyDirectory
            }
            if (stopped()) return
            if (!report.ok) {
                val bad = report.badFiles.firstOrNull()
                fail(
                    DownloadError(
                        code = DownloadErrorCode.ChecksumMismatch,
                        message = "下载后完整性校验失败：缺失 ${report.missing.size} 个，损坏 ${report.corrupted.size} 个" +
                            (bad?.let { "（${it.path}: ${it.status}）" } ?: ""),
                        filePath = bad?.path,
                    )
                )
                return
            }
            emit(force = true, status = DownloadStatus.Completed)
        }

        // ---------------------------------------------------------- multi-source fallback

        private suspend fun downloadWithFallback(f: ModelFile, partialRoot: File): SourceOutcome {
            val partialDir = File(partialRoot, f.path)
            if (!partialDir.exists() && !partialDir.mkdirs()) {
                return SourceOutcome.Failed(DownloadError(DownloadErrorCode.StorageError, "无法创建分卷目录: ${partialDir.absolutePath}", filePath = f.path))
            }
            val ordered = orderedSourcesForRun()
            if (ordered.isEmpty()) {
                return SourceOutcome.Failed(DownloadError(DownloadErrorCode.NoAvailableSource, "没有可用的下载源（全部已禁用或未配置）", filePath = f.path))
            }
            val failures = ArrayList<String>()
            var lastError: DownloadError? = null
            for (s in ordered) {
                if (stopped()) return SourceOutcome.Stopped
                // A rejected assembly may have deleted this file's part directory; recreate it before the
                // next source writes its parts (otherwise opening 0.part would fail with a missing path).
                if (!partialDir.exists() && !partialDir.mkdirs()) {
                    return SourceOutcome.Failed(DownloadError(DownloadErrorCode.StorageError, "无法创建分卷目录: ${partialDir.absolutePath}", filePath = f.path))
                }
                currentSource = s
                lastRunSource = s
                fileDownloaded = sumValidParts(partialDir, f, config.partSizeBytes)
                emit(force = true, status = DownloadStatus.Running)
                val outcome = attemptSource(f, s, partialDir)
                when (outcome) {
                    is SourceOutcome.Stopped -> return SourceOutcome.Stopped
                    is SourceOutcome.Failed -> {
                        lastError = outcome.error
                        failures.add("${s.label}(${s.id}): ${outcome.error.message}")
                        // A malformed response is a per-request rejection (engine moves to the next source for
                        // this file); it is not a transport outage, so it must not cool the source down for
                        // other files — the source is still retried in preference order on the next file.
                        if (outcome.error.code != DownloadErrorCode.ProtocolError) markSourceFailure(s.id, outcome.error.message)
                        fileDownloaded = sumValidParts(partialDir, f, config.partSizeBytes)
                        continue
                    }
                    is SourceOutcome.Done -> {
                        emit(force = true, status = DownloadStatus.Running)
                        val asm = assembleAndVerify(f, partialDir)
                        when (asm) {
                            is AssembleOutcome.Ok -> {
                                if (succeededSources.add(s.id)) markSourceSuccess(s.id)
                                return SourceOutcome.Done
                            }
                            is AssembleOutcome.Stopped -> return SourceOutcome.Stopped
                            is AssembleOutcome.Bad -> {
                                val err = DownloadError(asm.code, asm.message, s.id, f.path)
                                lastError = err
                                failures.add("${s.label}(${s.id}): ${asm.message}")
                                recordAssemblyOutcome(f, s, asm)
                                fileDownloaded = sumValidParts(partialDir, f, config.partSizeBytes)
                                markSourceFailure(s.id, asm.message)
                                continue
                            }
                        }
                    }
                }
            }
            val base = lastError
            return SourceOutcome.Failed(
                DownloadError(
                    code = base?.code ?: DownloadErrorCode.NoAvailableSource,
                    message = if (base == null) "没有可用的下载源（文件 ${f.path}）" else "所有下载源均失败（文件 ${f.path}）：" + failures.joinToString("；"),
                    sourceId = base?.sourceId,
                    filePath = f.path,
                    httpStatus = base?.httpStatus,
                )
            )
        }

        /** Records the verification verdict of assembled data as an attempt on [s]. */
        private fun recordAssemblyOutcome(f: ModelFile, s: MirrorSource, asm: AssembleOutcome.Bad) {
            val outcome = when (asm.code) {
                DownloadErrorCode.ChecksumMismatch -> AttemptOutcome.ChecksumMismatch
                DownloadErrorCode.SizeMismatch -> AttemptOutcome.SizeMismatch
                else -> return
            }
            recordAttempt(f, s, 0L, f.size - 1, outcome, null, 0, asm.message)
        }

        // ---------------------------------------------------------- single source, all parts

        private suspend fun attemptSource(f: ModelFile, s: MirrorSource, partialDir: File): SourceOutcome {
            val url = try {
                s.resolve(f.path, f.sourceRevisions[s.id])
            } catch (e: Exception) {
                return SourceOutcome.Failed(DownloadError(DownloadErrorCode.NoAvailableSource, "无法构造 ${s.id} 的下载 URL: ${e.message}", s.id, f.path))
            }
            val partSize = config.partSizeBytes
            val nParts = ((f.size + partSize - 1) / partSize).toInt()
            var partIndex = 0
            // Transient HTTP statuses (429/503) that were already retried for the part currently in flight.
            // The budget is per part per status: a 429 retry must not consume the 503 retry (nor leak into
            // the next part).
            val retriedStatuses = HashSet<Int>()
            var reset416Used = false
            var restartPartFromZero = false
            while (partIndex < nParts) {
                if (stopped()) return SourceOutcome.Stopped
                val partStart = partIndex * partSize
                val partEnd = minOf(partStart + partSize, f.size) - 1
                val expectedLen = partEnd - partStart + 1
                val partFile = File(partialDir, "$partIndex.part")
                var existing = if (partFile.isFile) partFile.length() else 0L
                if (existing > expectedLen) {
                    partFile.delete()
                    existing = 0L
                }
                if (existing == expectedLen) {
                    partIndex++
                    retriedStatuses.clear()
                    reset416Used = false
                    restartPartFromZero = false
                    continue
                }
                if (restartPartFromZero) {
                    // Fresh transfer of this part from its first byte; streamPartial truncates the file.
                    existing = 0L
                    restartPartFromZero = false
                }
                if (!ensureWifi()) return SourceOutcome.Stopped
                fileDownloaded = sumValidParts(partialDir, f, partSize)
                // Each part is a fresh HTTP request: clear the abort latch from the previous part.
                c.abort.reset()
                val reqStart = partStart + existing
                val rangeEnd = partEnd
                val resp: AbortableResponse = try {
                    cancellable.open(url, mapOf("Range" to "bytes=$reqStart-$rangeEnd"), c.abort)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (stopped()) return SourceOutcome.Stopped
                    val timeout = e is SocketTimeoutException || (e.cause is SocketTimeoutException)
                    val outcome = if (timeout) AttemptOutcome.Timeout else AttemptOutcome.NetworkError
                    val msg = "${if (timeout) "请求超时" else "网络错误"}: ${e.javaClass.simpleName}: ${e.message ?: ""}"
                    recordAttempt(f, s, reqStart, rangeEnd, outcome, null, 0, msg)
                    return SourceOutcome.Failed(DownloadError(if (timeout) DownloadErrorCode.Timeout else DownloadErrorCode.Network, "${s.label} $msg", s.id, f.path))
                }
                val step = try {
                    handleResponse(resp, f, s, partialDir, partSize, partIndex, partStart, partEnd, expectedLen, existing, reqStart, partFile, reset416Used)
                } catch (e: IOException) {
                    // Only local file bookkeeping can throw here (e.g. part file cannot be opened).
                    if (stopped()) return SourceOutcome.Stopped
                    Step.Fail(DownloadError(DownloadErrorCode.StorageError, "读写分卷失败: ${e.message}", s.id, f.path))
                } finally {
                    c.abort.detach(resp)
                }
                when (step) {
                    is Step.Next -> {
                        retriedStatuses.clear()
                        // reset416Used deliberately survives: it bounds 416 resets to one per part.
                        partIndex++
                        continue
                    }
                    is Step.Restart -> {
                        retriedStatuses.clear()
                        reset416Used = false
                        // Continue with the first part that is still incomplete.
                        while (partIndex < nParts) {
                            val s0 = partIndex * partSize
                            val len = minOf(s0 + partSize, f.size) - s0
                            val pf = File(partialDir, "$partIndex.part")
                            if (!pf.isFile || pf.length() != len) break
                            partIndex++
                        }
                        fileDownloaded = sumValidParts(partialDir, f, partSize)
                        continue
                    }
                    is Step.WaitWifi -> continue
                    is Step.Reset416 -> {
                        // Unusable Range for this source: keep the bytes on disk (another mirror can resume
                        // from them) and re-request this part from its start from this source only.
                        reset416Used = true
                        restartPartFromZero = true
                        retriedStatuses.clear()
                        fileDownloaded = sumValidParts(partialDir, f, partSize)
                        continue
                    }
                    is Step.Stop -> {
                        stopped()
                        return SourceOutcome.Stopped
                    }
                    is Step.Retryable -> {
                        val status = step.error.httpStatus ?: 0
                        if (retriedStatuses.add(status)) {
                            delay(config.retryDelayMillis)
                            continue
                        }
                        return SourceOutcome.Failed(step.error)
                    }
                    is Step.Fail -> return SourceOutcome.Failed(step.error)
                }
            }
            recordAttempt(f, s, 0, f.size - 1, AttemptOutcome.Success, 206, f.size, null)
            return SourceOutcome.Done
        }

        private fun httpFail(f: ModelFile, s: MirrorSource, status: Int, reqStart: Long, rangeEnd: Long, code: DownloadErrorCode, message: String): Step.Fail {
            recordAttempt(f, s, reqStart, rangeEnd, AttemptOutcome.HttpError, status, 0, message)
            return Step.Fail(DownloadError(code, message, s.id, f.path, status))
        }

        /** Processes one received response. Always closes [resp] before returning. */
        private fun handleResponse(
            resp: AbortableResponse,
            f: ModelFile,
            s: MirrorSource,
            partialDir: File,
            partSize: Long,
            partIndex: Int,
            partStart: Long,
            partEnd: Long,
            expectedLen: Long,
            existing: Long,
            reqStart: Long,
            partFile: File,
            reset416Used: Boolean,
        ): Step {
            try {
                val status = resp.code
                val cr = parseContentRange(resp.contentRange)
                when {
                    status == 206 -> {
                        if (cr == null) {
                            recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.InvalidResponse, status, 0, "206 缺少或无法解析 Content-Range: ${resp.contentRange}")
                            return Step.Fail(DownloadError(DownloadErrorCode.ProtocolError, "${s.label} 返回 206 但 Content-Range 无效: ${resp.contentRange}", s.id, f.path, status))
                        }
                        val err = validateRange(cr, reqStart, partEnd, f.size, resp.contentLength)
                        if (err != null) {
                            recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.InvalidResponse, status, 0, err)
                            return Step.Fail(DownloadError(DownloadErrorCode.ProtocolError, "${s.label} $err", s.id, f.path, status))
                        }
                        return streamPartial(resp, f, s, partFile, existing, reqStart, partEnd, cr.end - cr.start + 1, status)
                    }
                    status == 200 -> {
                        if (cr != null) {
                            // Some servers (verified: ModelScope JSON files) answer 200 with a Content-Range for the slice.
                            if (cr.start == 0L && reqStart == 0L && cr.end == f.size - 1 && (cr.total == null || cr.total == f.size) && (resp.contentLength == null || resp.contentLength == f.size)) {
                                return receiveWhole(resp, f, s, partialDir, partSize)
                            }
                            val err = validateRange(cr, reqStart, partEnd, f.size, resp.contentLength)
                            if (err != null) {
                                recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.InvalidResponse, status, 0, err)
                                return Step.Fail(DownloadError(DownloadErrorCode.ProtocolError, "${s.label} $err", s.id, f.path, status))
                            }
                            return streamPartial(resp, f, s, partFile, existing, reqStart, partEnd, cr.end - cr.start + 1, status)
                        }
                        // Plain 200: the server ignored Range and sends the whole representation from byte 0.
                        // Any existing progress is discarded: all parts are rewritten sequentially from offset 0
                        // in this one response. (Some servers, e.g. ModelScope JSON files, do this for every Range.)
                        if (resp.contentLength != null && resp.contentLength != f.size) {
                            val msg = "${s.label} 返回 200 但 Content-Length=${resp.contentLength} 与清单大小 ${f.size} 不符"
                            recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.InvalidResponse, status, 0, msg)
                            return Step.Fail(DownloadError(DownloadErrorCode.ProtocolError, msg, s.id, f.path, status))
                        }
                        // Range was ignored: the body is the full representation from byte 0, so the
                        // partial progress is discarded and rewritten. Record it even on the first request.
                        recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.RangeError, status, 0, "服务器忽略 Range 返回 HTTP 200 完整内容，丢弃已有进度从头写入")
                        return receiveWhole(resp, f, s, partialDir, partSize)
                    }
                    status == 416 -> {
                        if (existing == expectedLen) {
                            return Step.Next
                        }
                                if (existing > 0 && !reset416Used) {
                            recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.RangeError, status, 0, "HTTP 416，丢弃该分卷后重试一次")
                            return Step.Reset416
                        }
                        val msg = "${s.label} 返回 HTTP 416（Range 无法满足，已有 $existing / $expectedLen 字节）"
                        recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.RangeError, status, 0, msg)
                        return Step.Fail(DownloadError(DownloadErrorCode.HttpError, msg, s.id, f.path, status))
                    }
                    status == 429 || status == 503 -> {
                        val msg = "${s.label} 返回 HTTP $status（服务端限流/暂不可用）"
                        recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.RetryableHttp, status, 0, msg)
                        return Step.Retryable(DownloadError(DownloadErrorCode.HttpError, msg, s.id, f.path, status))
                    }
                    else -> {
                        val msg = "${s.label} 返回 HTTP $status"
                        return httpFail(f, s, status, reqStart, partEnd, DownloadErrorCode.HttpError, msg)
                    }
                }
            } finally {
                resp.close()
            }
        }

        /** Returns an error description, or null if the Content-Range fits the requested slice. */
        private fun validateRange(cr: ByteRange, reqStart: Long, partEnd: Long, fileSize: Long, contentLength: Long?): String? {
            if (cr.start != reqStart) return "Content-Range 起点 ${cr.start} 与请求起点 $reqStart 不一致"
            if (cr.end < cr.start || cr.end > partEnd) return "Content-Range 终点 ${cr.end} 超出请求范围 $reqStart-$partEnd"
            if (cr.total != null && cr.total != fileSize) return "Content-Range 总大小 ${cr.total} 与清单大小 $fileSize 不符"
            val expected = cr.end - cr.start + 1
            if (contentLength != null && contentLength != expected) return "Content-Length=$contentLength 与 Content-Range 长度 $expected 不一致"
            return null
        }

        /** Streams a 206 (or ModelScope-style 200+Content-Range) slice into the part file at [existing]. */
        private fun streamPartial(
            resp: AbortableResponse,
            f: ModelFile,
            s: MirrorSource,
            partFile: File,
            existing: Long,
            reqStart: Long,
            partEnd: Long,
            expectedBytes: Long,
            status: Int,
        ): Step {
            val raf = RandomAccessFile(partFile, "rw")
            val pr: PumpResult
            try {
                raf.setLength(existing)
                raf.seek(existing)
                pr = pump(resp.input, raf, expectedBytes, f)
            } finally {
                try {
                    raf.close()
                } catch (_: IOException) {
                }
            }
            return when (pr.stop) {
                StopReason.Cancel, StopReason.Pause -> Step.Stop
                StopReason.Wifi -> Step.WaitWifi
                StopReason.Disk -> Step.Fail(DownloadError(DownloadErrorCode.StorageError, "写入分卷失败: ${pr.error?.message}", s.id, f.path))
                StopReason.Io -> {
                    if (stopped()) return Step.Stop
                    val timeout = pr.error is SocketTimeoutException
                    val outcome = if (timeout) AttemptOutcome.Timeout else AttemptOutcome.NetworkError
                    val msg = "读取中断（已保存 $existing→${existing + pr.written} 字节）: ${pr.error?.javaClass?.simpleName}: ${pr.error?.message ?: ""}"
                    recordAttempt(f, s, reqStart, partEnd, outcome, status, pr.written, msg)
                    Step.Fail(DownloadError(if (timeout) DownloadErrorCode.Timeout else DownloadErrorCode.Network, "${s.label} $msg", s.id, f.path, status))
                }
                StopReason.Eof -> {
                    if (pr.written < expectedBytes) {
                        val msg = "${s.label} 响应提前结束：期望 $expectedBytes 字节，实际 ${pr.written} 字节"
                        recordAttempt(f, s, reqStart, partEnd, AttemptOutcome.NetworkError, status, pr.written, msg)
                        Step.Fail(DownloadError(DownloadErrorCode.Network, msg, s.id, f.path, status))
                    } else {
                        Step.Next
                    }
                }
            }
        }

        /**
         * Reads a full-file 200 body sequentially into parts 0..n-1 from offset 0 (server ignored Range).
         * Returns Next on completion; the caller then re-scans parts.
         */
        private fun receiveWhole(resp: AbortableResponse, f: ModelFile, s: MirrorSource, partialDir: File, partSize: Long): Step {
            val nParts = ((f.size + partSize - 1) / partSize).toInt()
            // Discard stale progress: a plain 200 always restarts from byte 0 of the representation.
            fileDownloaded = 0
            var index = 0
            while (index < nParts) {
                if (c.cancelRequested || control !== c) return Step.Stop
                if (c.pauseRequested) return Step.Stop
                if (isWifiBlocked()) return Step.WaitWifi
                val start = index * partSize
                val len = minOf(partSize, f.size - start)
                val pf = File(partialDir, "$index.part")
                val raf = RandomAccessFile(pf, "rw")
                val pr: PumpResult
                try {
                    // A partial part may be left here by a pause/cancel during a previous whole-body transfer.
                    raf.setLength(0)
                    raf.seek(0)
                    fileDownloaded = start
                    pr = pump(resp.input, raf, len, f)
                } finally {
                    try {
                        raf.close()
                    } catch (_: IOException) {
                    }
                }
                when (pr.stop) {
                    StopReason.Cancel, StopReason.Pause -> return Step.Stop
                    StopReason.Wifi -> return Step.WaitWifi
                    StopReason.Disk -> return Step.Fail(DownloadError(DownloadErrorCode.StorageError, "写入分卷失败: ${pr.error?.message}", s.id, f.path))
                    StopReason.Io -> {
                        if (stopped()) return Step.Stop
                        val timeout = pr.error is SocketTimeoutException
                        val msg = "读取完整响应中断: ${pr.error?.javaClass?.simpleName}: ${pr.error?.message ?: ""}"
                        recordAttempt(f, s, start, f.size - 1, if (timeout) AttemptOutcome.Timeout else AttemptOutcome.NetworkError, 200, pr.written, msg)
                        return Step.Fail(DownloadError(if (timeout) DownloadErrorCode.Timeout else DownloadErrorCode.Network, "${s.label} $msg", s.id, f.path, 200))
                    }
                    StopReason.Eof -> {
                        if (pr.written < len) {
                            val msg = "${s.label} 响应提前结束：分卷 $index 期望 $len 字节，实际 ${pr.written} 字节"
                            recordAttempt(f, s, start, f.size - 1, AttemptOutcome.NetworkError, 200, pr.written, msg)
                            return Step.Fail(DownloadError(DownloadErrorCode.Network, msg, s.id, f.path, 200))
                        }
                    }
                }
                index++
            }
            fileDownloaded = 0
            return Step.Restart
        }

        /** Copies up to [expected] bytes from [input] to [raf], checking pause/cancel/Wi-Fi on every buffer. */
        private fun pump(input: InputStream, raf: RandomAccessFile, expected: Long, f: ModelFile): PumpResult {
            val buf = ByteArray(config.bufferSizeBytes)
            var written = 0L
            while (written < expected) {
                if (c.cancelRequested || control !== c) return PumpResult(StopReason.Cancel, written)
                if (c.pauseRequested) return PumpResult(StopReason.Pause, written)
                if (isWifiBlocked()) return PumpResult(StopReason.Wifi, written)
                val want = minOf(buf.size.toLong(), expected - written).toInt()
                val n = try {
                    input.read(buf, 0, want)
                } catch (e: IOException) {
                    if (c.cancelRequested || control !== c) return PumpResult(StopReason.Cancel, written)
                    if (c.pauseRequested) return PumpResult(StopReason.Pause, written)
                    return PumpResult(StopReason.Io, written, e)
                }
                if (n < 0) break
                if (n == 0) continue
                try {
                    raf.write(buf, 0, n)
                } catch (e: IOException) {
                    return PumpResult(StopReason.Disk, written, e)
                }
                written += n
                fileDownloaded += n
                emit(force = false, status = DownloadStatus.Running)
            }
            return PumpResult(StopReason.Eof, written)
        }

        // ---------------------------------------------------------- assembly + checksum

        private fun assembleAndVerify(f: ModelFile, partialDir: File): AssembleOutcome {
            val target = File(targetDir, f.path)
            val tmp = File(partialDir.parentFile, partialDir.name + ".assembling")
            val partSize = config.partSizeBytes
            val nParts = ((f.size + partSize - 1) / partSize).toInt()
            try {
                if (tmp.exists()) tmp.delete()
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                val buf = ByteArray(256 * 1024)
                FileOutputStream(tmp).use { out ->
                    for (i in 0 until nParts) {
                        if (c.cancelRequested || control !== c) return AssembleOutcome.Stopped
                        if (c.pauseRequested) {
                            stopped()
                            return AssembleOutcome.Stopped
                        }
                        val start = i * partSize
                        val expectedLen = minOf(partSize, f.size - start)
                        val pf = File(partialDir, "$i.part")
                        if (!pf.isFile || pf.length() != expectedLen) {
                            tmp.delete()
                            partialDir.deleteRecursively()
                            return AssembleOutcome.Bad(DownloadErrorCode.SizeMismatch, "分卷 $i 缺失或长度不符（期望 $expectedLen 字节），已清理分卷")
                        }
                        pf.inputStream().use { inp ->
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                if (n == 0) continue
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                total += n
                            }
                        }
                    }
                    out.flush()
                }
                if (total != f.size) {
                    tmp.delete()
                    partialDir.deleteRecursively()
                    return AssembleOutcome.Bad(DownloadErrorCode.SizeMismatch, "拼装后大小 $total 与清单大小 ${f.size} 不符，已删除分卷")
                }
                val actual = ModelHashing.hex(digest.digest())
                if (actual != f.sha256) {
                    tmp.delete()
                    partialDir.deleteRecursively()
                    return AssembleOutcome.Bad(
                        DownloadErrorCode.ChecksumMismatch,
                        "SHA-256 校验失败（期望 ${f.sha256.take(16)}…，实际 ${actual.take(16)}…），已删除该文件的分卷",
                    )
                }
                val parent = target.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    tmp.delete()
                    return AssembleOutcome.Bad(DownloadErrorCode.StorageError, "无法创建目录: ${parent.absolutePath}")
                }
                moveIntoPlace(tmp, target)
                partialDir.deleteRecursively()
                return AssembleOutcome.Ok
            } catch (e: IOException) {
                try {
                    if (tmp.exists()) tmp.delete()
                } catch (_: Exception) {
                }
                return AssembleOutcome.Bad(DownloadErrorCode.StorageError, "拼装/写入失败: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        private fun moveIntoPlace(tmp: File, target: File) {
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                // Windows may refuse to atomically replace an existing file; retry after removing it.
                if (target.exists() && target.delete()) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } else {
                    throw e
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun sumValidParts(partialDir: File, f: ModelFile, partSize: Long): Long {
        if (!partialDir.isDirectory) return 0
        val nParts = ((f.size + partSize - 1) / partSize).toInt()
        var total = 0L
        for (i in 0 until nParts) {
            val p = File(partialDir, "$i.part")
            if (!p.isFile) continue
            val start = i * partSize
            val expectedLen = minOf(partSize, f.size - start)
            val len = p.length()
            if (len in 1..expectedLen) total += len
        }
        return total
    }

    /**
     * Validates the `.partial/<path>` directory of one file: removes parts that are too large,
     * unexpected files and stale assembly scratch. Returns the sum of valid part bytes.
     */
    private fun sanitizePartialDir(partialDir: File, f: ModelFile, partSize: Long): Long {
        val nParts = ((f.size + partSize - 1) / partSize).toInt()
        val validNames = HashSet<String>()
        var total = 0L
        for (i in 0 until nParts) {
            val name = "$i.part"
            validNames.add(name)
            val p = File(partialDir, name)
            if (!p.isFile) continue
            val start = i * partSize
            val expectedLen = minOf(partSize, f.size - start)
            val len = p.length()
            if (len > expectedLen) {
                p.delete()
            } else if (len > 0) {
                total += len
            }
        }
        for (child in partialDir.listFiles() ?: emptyArray()) {
            if (child.name !in validNames) {
                if (child.isDirectory) child.deleteRecursively() else child.delete()
            }
        }
        return total
    }

    companion object {
        const val PARTIAL_DIR = ".partial"
        const val STATE_FILE = ".download-state.json"

        private val stateJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val CONTENT_RANGE = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)

        internal fun parseContentRange(value: String?): ByteRange? {
            val m = CONTENT_RANGE.matchEntire(value?.trim() ?: return null) ?: return null
            val s = m.groupValues[1].toLongOrNull() ?: return null
            val e = m.groupValues[2].toLongOrNull() ?: return null
            val totalText = m.groupValues[3]
            val t = if (totalText == "*") null else (totalText.toLongOrNull() ?: return null)
            return ByteRange(s, e, t)
        }

        /**
         * Verifies every file of [pkg] under [dir] by size and SHA-256, calling [onFile] per file.
         * Works for any directory layout (e.g. 0.1B assets extracted from the APK).
         */
        suspend fun verifyDirectory(pkg: ModelPackage, dir: File, onFile: ((FileVerification) -> Unit)? = null): VerificationReport =
            withContext(Dispatchers.IO) {
                val results = ArrayList<FileVerification>(pkg.files.size)
                for (f in pkg.files) {
                    val v = verifyOne(f, dir)
                    results.add(v)
                    onFile?.invoke(v)
                }
                VerificationReport(pkg.id, results)
            }

        private fun verifyOne(f: ModelFile, dir: File): FileVerification {
            val target = File(dir, f.path)
            if (!target.isFile) {
                return FileVerification(f.path, FileStatus.Missing, f.size, null, f.sha256, null, "文件缺失")
            }
            val len = target.length()
            if (len != f.size) {
                return FileVerification(f.path, FileStatus.SizeMismatch, f.size, len, f.sha256, null, "大小不符：期望 ${f.size}，实际 $len")
            }
            val actual = try {
                ModelHashing.sha256Hex(target)
            } catch (e: IOException) {
                return FileVerification(f.path, FileStatus.Unreadable, f.size, len, f.sha256, null, "无法读取: ${e.message}")
            }
            return if (actual == f.sha256) {
                FileVerification(f.path, FileStatus.Ok, f.size, len, f.sha256, actual)
            } else {
                FileVerification(f.path, FileStatus.ChecksumMismatch, f.size, len, f.sha256, actual, "SHA-256 不符")
            }
        }
    }
}

/** Parsed `Content-Range: bytes start-end/total` (total is null for `*`). */
internal data class ByteRange(val start: Long, val end: Long, val total: Long?)

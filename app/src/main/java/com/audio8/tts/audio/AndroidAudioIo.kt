package com.audio8.tts.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Result of [PcmRecorder.stop]; samples are normalized mono float PCM16. */
data class RecordedAudio(val samples: FloatArray, val sampleRate: Int) {
    override fun equals(other: Any?): Boolean =
        other is RecordedAudio && sampleRate == other.sampleRate && samples.contentEquals(other.samples)

    override fun hashCode(): Int = 31 * samples.contentHashCode() + sampleRate

    val durationSeconds: Double get() = samples.size.toDouble() / sampleRate
}

/** Base class for recoverable Android audio failures; [message] is safe to display. */
open class AndroidAudioException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A specific failure category for both recorder and player. */
class AudioIoException(val code: AudioIoError, message: String, cause: Throwable? = null) : AndroidAudioException(message, cause)

enum class AudioIoError {
    PERMISSION_DENIED,
    INVALID_ARGUMENT,
    RECORDER_INIT_FAILED,
    RECORDER_START_FAILED,
    RECORDER_READ_FAILED,
    RECORDING_FAILED,
    PLAYER_INIT_FAILED,
    PLAYER_START_FAILED,
    PLAYER_WRITE_FAILED,
    PLAYER_BUSY,
    PLAYER_STATE,
    RELEASED,
    INTERRUPTED,
    TIMEOUT,
    UNKNOWN,
}

/** Called on the recorder's worker thread when a recording stops unexpectedly. */
fun interface RecorderErrorListener {
    fun onError(error: AndroidAudioException)
}

/** Called on the player's worker thread. Progress is monotonic in 0f..1f. */
fun interface PlayerProgressListener {
    fun onProgress(progress: Float)
}

/** Optional delivery of terminal playback outcomes on the player's worker thread. */
interface PlayerEventListener {
    fun onComplete() {}
    fun onError(error: AndroidAudioException) {}
    fun onStopped() {}
}

/** Receives streamed PCM chunks and returns true if the player accepted them. */
fun interface PcmChunkSink {
    fun write(samples: FloatArray): Boolean
}

/**
 * Real microphone recorder backed by [AudioRecord].
 *
 * The app must already hold RECORD_AUDIO permission; this class never requests
 * permissions. [start] initializes AudioRecord and returns after launching a
 * dedicated worker that captures mono PCM16, converts it to normalized float,
 * and stops at [maxDurationSeconds] (capped at 30 s). Minimum-length validation
 * is left to the caller. [stop] joins the worker and returns all samples
 * captured so far (possibly fewer than requested); [cancel] discards them.
 *
 * Lifecycle is single-session and thread-safe: start → stop/cancel, repeat,
 * then release. Calling start while active or after release throws
 * [AudioIoException]; a stopped recorder may be started again. [release] may be
 * called from any thread and is idempotent. A startup or runtime failure is
 * delivered to [errorListener] (when set) on the worker thread and makes
 * [stop] throw [AudioIoException] rather than returning partial audio.
 *
 * Sources are probed in quality order (UNPROCESSED → MIC → VOICE_RECOGNITION → DEFAULT).
 * When a source opens but delivers only digital silence for the first
 * [SILENCE_PROBE_MS] of capture, the recorder drops that dead take and continues on the
 * next source instead of saving an empty reference recording.
 */
class PcmRecorder @JvmOverloads constructor(
    val sampleRate: Int = 44100,
    private val maxDurationSeconds: Double = 30.0,
    private val errorListener: RecorderErrorListener? = null,
    /** Runtime-permission probe owned by the host; false fails [start] with PERMISSION_DENIED. */
    private val permissionCheck: () -> Boolean = { true },
) {
    private enum class State { IDLE, RECORDING, STOPPED, RELEASED }

    private val lock = Any()
    private var state = State.IDLE
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var samples = FloatArray(0)
    private var recordedFrames = 0
    private var stopRequested = false
    private var cancelRequested = false
    private var terminalError: AudioIoException? = null
    private var finished = false

    init {
        require(sampleRate in 8000..192000) { "sampleRate must be in 8000..192000, got $sampleRate" }
        require(maxDurationSeconds.isFinite() && maxDurationSeconds > 0.0) { "maxDurationSeconds must be positive" }
    }

    /** True while the capture worker is active. */
    val isRecording: Boolean get() = synchronized(lock) { state == State.RECORDING && !finished }

    @Volatile private var levelValue: Float = 0f
    @Volatile private var peakHold: Float = 0f
    @Volatile private var clippedFrames: Int = 0
    @Volatile private var capturedFramesTotal: Long = 0L
    private var activeSampleRate: Int = sampleRate

    /** Real-time RMS input level in 0f..1f (dB-mapped for speech), updated per audio read block. */
    val currentLevel: Float get() = levelValue

    /** Peak absolute amplitude of the last finished capture, in 0f..1f. */
    val lastPeak: Float get() = peakHold

    /** Fraction of the last finished capture at or above ~0.985 full scale (clipping indicator). */
    val lastClippedFraction: Float
        get() = if (capturedFramesTotal > 0L) clippedFrames.toFloat() / capturedFramesTotal.toFloat() else 0f

    /** Sample rate actually opened by the last successful [start] (may differ from the requested one after fallback). */
    val effectiveSampleRate: Int get() = synchronized(lock) { activeSampleRate }

    /** True after [release]; a released recorder cannot be restarted. */
    val isReleased: Boolean get() = synchronized(lock) { state == State.RELEASED }

    /**
     * Checks permission and configures [AudioRecord], then launches the capture
     * worker. Call from a background thread if the audio HAL is slow. Throws
     * [AudioIoException] for invalid state, permissions or parameters;
     * hardware start/read errors use [errorListener] and are rethrown from [stop].
     */
    @SuppressLint("MissingPermission")
    fun start() {
        val created: AudioRecord
        val pickedPlan: CapturePlan
        val fallbackPlans: List<CapturePlan>
        synchronized(lock) {
            when (state) {
                State.RECORDING -> throw AudioIoException(AudioIoError.PLAYER_BUSY, "Recorder is already recording")
                State.RELEASED -> throw AudioIoException(AudioIoError.RELEASED, "Recorder has been released")
                else -> Unit
            }
            // The host owns the runtime request, but the recorder verifies the grant too, so a
            // missing permission fails fast instead of opening a source that only yields silence.
            if (!permissionCheck()) throw permissionError(SecurityException("RECORD_AUDIO permission is not granted"))
            // Preferred capture chain, best for a clean voice reference first:
            // UNPROCESSED (raw mic, no AGC/NS when the device exposes it) → MIC → VOICE_RECOGNITION
            // → DEFAULT. Vendor "voice" pipelines often add AGC + noise suppression that pump or hiss,
            // which later shows up as crackle after voice cloning, so they are the last resort.
            // If the requested rate is rejected, retry at the rates every audio HAL supports.
            val sources = intArrayOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.DEFAULT,
            )
            val rateCandidates = intArrayOf(sampleRate, 48000, 44100).distinct()
            val plans = ArrayList<CapturePlan>(rateCandidates.size * sources.size)
            for (rate in rateCandidates) for (source in sources) plans.add(CapturePlan(rate, source))
            var picked: AudioRecord? = null
            var pickedIndex = -1
            var lastError: Exception? = null
            for ((index, plan) in plans.withIndex()) {
                val minBuffer = AudioRecord.getMinBufferSize(
                    plan.rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuffer <= 0) {
                    if (lastError == null) {
                        lastError = AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioRecord does not support ${plan.rate} Hz mono PCM16 (code $minBuffer)")
                    }
                    continue
                }
                // Generous capture buffer (>= 0.5 s and 4x the minimum) so a briefly slow reader
                // never overruns the audio HAL and drops frames while recording a reference voice.
                val bufferBytes = maxOf(minBuffer * 4, plan.rate * 2 / 2)
                try {
                    val candidate = AudioRecord(
                        plan.source,
                        plan.rate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferBytes,
                    )
                    if (candidate.state != AudioRecord.STATE_INITIALIZED) {
                        val s = candidate.state
                        runCatching { candidate.release() }
                        lastError = AudioIoException(AudioIoError.RECORDER_INIT_FAILED, "AudioRecord failed to initialize (state $s); the microphone may be busy")
                        continue
                    }
                    picked = candidate
                    pickedIndex = index
                    break
                } catch (e: SecurityException) {
                    throw permissionError(e)
                } catch (e: AudioIoException) {
                    lastError = e
                } catch (e: IllegalArgumentException) {
                    lastError = AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioRecord rejected the configuration: ${e.message}", e)
                } catch (e: UnsupportedOperationException) {
                    lastError = AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioRecord configuration is not supported: ${e.message}", e)
                } catch (e: Exception) {
                    lastError = AudioIoException(AudioIoError.RECORDER_INIT_FAILED, "Could not create AudioRecord: ${e.message}", e)
                }
            }
            created = picked ?: throw (lastError ?: AudioIoException(AudioIoError.RECORDER_INIT_FAILED, "Could not create AudioRecord"))
            pickedPlan = plans[pickedIndex]
            fallbackPlans = plans.subList(pickedIndex + 1, plans.size).toList()
            activeSampleRate = pickedPlan.rate
            samples = FloatArray(0)
            levelValue = 0f
            peakHold = 0f
            clippedFrames = 0
            capturedFramesTotal = 0L
            recordedFrames = 0
            stopRequested = false
            cancelRequested = false
            terminalError = null
            finished = false
            record = created
            state = State.RECORDING
            worker = thread(name = "audio8-recorder", isDaemon = true, start = true) { captureLoop(created, pickedPlan, fallbackPlans) }
        }
    }

    /**
     * Stops capturing, waits for the worker to finish, and returns mono float
     * samples. If the microphone failed or could not start, throws the stored
     * [AudioIoException] instead. Safe to call when already stopped: the last
     * successful result is returned again (or empty audio before any recording).
     */
    fun stop(): RecordedAudio {
        val joinTarget: Thread?
        synchronized(lock) {
            if (state == State.RELEASED) throw AudioIoException(AudioIoError.RELEASED, "Recorder has been released")
            if (state == State.RECORDING) {
                stopRequested = true
                joinTarget = worker
            } else {
                joinTarget = null
            }
        }
        if (joinTarget != null) joinWithoutSelf(joinTarget)
        synchronized(lock) {
            if (state == State.RELEASED) throw AudioIoException(AudioIoError.RELEASED, "Recorder was released while stopping")
            terminalError?.let { throw AudioIoException(it.code, it.message ?: "Recording failed", it) }
            if (state == State.STOPPED || state == State.IDLE) {
                val frames = minOf(recordedFrames, samples.size)
                return RecordedAudio(samples.copyOf(frames), activeSampleRate)
            }
            throw AudioIoException(AudioIoError.RECORDING_FAILED, "Recorder did not stop cleanly")
        }
    }

    /**
     * Stops and discards the current recording, waiting for the worker so no
     * buffers outlive the call. Does not throw for a failed microphone session;
     * it is safe when idle and idempotent.
     */
    fun cancel() {
        val joinTarget: Thread?
        synchronized(lock) {
            if (state == State.RELEASED) return
            if (state == State.RECORDING) {
                cancelRequested = true
                stopRequested = true
                joinTarget = worker
            } else {
                joinTarget = null
            }
        }
        if (joinTarget != null) joinWithoutSelf(joinTarget)
        synchronized(lock) {
            if (state != State.RELEASED) {
                samples = FloatArray(0)
                recordedFrames = 0
                terminalError = null
                if (state == State.RECORDING) state = State.STOPPED
            }
        }
    }

    /**
     * Stops and frees native resources. Idempotent; safe during capture. The
     * worker notices [release] at the next read and exits without callback.
     */
    fun release() {
        val joinTarget: Thread?
        synchronized(lock) {
            if (state == State.RELEASED) return
            stopRequested = true
            joinTarget = worker
            state = State.RELEASED
        }
        if (joinTarget != null) joinWithoutSelf(joinTarget)
    }

    /** One (sample rate, audio source) pairing the capture worker can open. */
    private data class CapturePlan(val rate: Int, val source: Int)

    /** A successfully opened fallback candidate plus its position in the fallback list. */
    private class OpenedPlan(val plan: CapturePlan, val record: AudioRecord, val index: Int)

    private enum class PlanEnd { STOPPED, SILENT_SWITCH, FAILED }

    private class PlanResult(val end: PlanEnd, val error: AudioIoException? = null)

    /** Frames captured so far plus peak / clipping statistics, shared across plan attempts. */
    private class CaptureState {
        var total = 0
        var peak = 0f
        var clipped = 0
        var capturedFrames = 0L
        var elapsedMs = 0.0
        var readBuffer: ShortArray? = null
        /** Set as soon as any candidate delivers a non-zero sample; disables dead-source probing. */
        var locked = false
        /** Total time already spent probing silent candidates, so a muted mic cannot delay capture forever. */
        var probeMs = 0.0
        private var markTotal = 0
        private var markPeak = 0f
        private var markClipped = 0
        private var markFrames = 0L
        private var markElapsedMs = 0.0

        fun mark() {
            markTotal = total
            markPeak = peak
            markClipped = clipped
            markFrames = capturedFrames
            markElapsedMs = elapsedMs
        }

        fun revert() {
            total = markTotal
            peak = markPeak
            clipped = markClipped
            capturedFrames = markFrames
            elapsedMs = markElapsedMs
        }
    }

    private fun captureLoop(initial: AudioRecord, initialPlan: CapturePlan, fallbacks: List<CapturePlan>) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var failure: AudioIoException? = null
        val cap = CaptureState()
        var recorder: AudioRecord? = initial
        var plan = initialPlan
        var nextFallback = 0
        try {
            while (recorder != null) {
                val rec = recorder
                val canSwitch = !cap.locked && nextFallback < fallbacks.size && cap.probeMs < MAX_SILENT_PROBE_MS
                cap.mark()
                val result = capturePlan(rec, plan, cap, canSwitch)
                if (result.end == PlanEnd.SILENT_SWITCH) cap.probeMs += SILENCE_PROBE_MS
                runCatching { if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop() }
                runCatching { rec.release() }
                if (result.end == PlanEnd.STOPPED) break
                val err = result.error
                val permissionLost = err?.code == AudioIoError.PERMISSION_DENIED
                val retryable = !permissionLost && !cap.locked && nextFallback < fallbacks.size
                val next: OpenedPlan? = if (retryable) {
                    try {
                        openFallback(fallbacks, nextFallback)
                    } catch (e: AudioIoException) {
                        failure = e
                        null
                    }
                } else null
                if (next != null) {
                    // Dead or unusable candidate: drop its contribution and try the next source.
                    cap.revert()
                    nextFallback = next.index + 1
                    plan = next.plan
                    recorder = next.record
                    synchronized(lock) { activeSampleRate = plan.rate }
                    continue
                }
                failure = err
                break
            }
        } catch (t: Throwable) {
            failure = AudioIoException(AudioIoError.UNKNOWN, "Unexpected recording failure: ${t.message}", t)
        } finally {
            runCatching { recorder?.release() }
            val notify: AndroidAudioException?
            synchronized(lock) {
                levelValue = 0f
                recordedFrames = if (cancelRequested) 0 else cap.total
                if (cancelRequested) {
                    samples = FloatArray(0)
                    peakHold = 0f
                    clippedFrames = 0
                    capturedFramesTotal = 0L
                } else {
                    clippedFrames = cap.clipped
                    capturedFramesTotal = cap.capturedFrames
                }
                terminalError = failure
                finished = true
                record = null
                if (state == State.RECORDING) state = State.STOPPED
                notify = if (cancelRequested || state == State.RELEASED) null else failure
            }
            if (notify != null) runCatching { errorListener?.onError(notify) }
        }
    }

    /** Opens the first candidate from [from] on that initializes; null when none can be opened. */
    private fun openFallback(fallbacks: List<CapturePlan>, from: Int): OpenedPlan? {
        for (i in from until fallbacks.size) {
            val plan = fallbacks[i]
            val minBuffer = AudioRecord.getMinBufferSize(
                plan.rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) continue
            val bufferBytes = maxOf(minBuffer * 4, plan.rate * 2 / 2)
            try {
                val candidate = AudioRecord(
                    plan.source,
                    plan.rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
                if (candidate.state != AudioRecord.STATE_INITIALIZED) {
                    runCatching { candidate.release() }
                    continue
                }
                return OpenedPlan(plan, candidate, i)
            } catch (e: SecurityException) {
                throw permissionError(e)
            } catch (e: Exception) {
                // Try the next candidate.
            }
        }
        return null
    }

    /**
     * Captures from one opened [AudioRecord] until the caller stops it, the duration cap is hit, the
     * candidate turns out to deliver digital silence while [canSwitch] is set, or an error occurs.
     */
    private fun capturePlan(rec: AudioRecord, plan: CapturePlan, cap: CaptureState, canSwitch: Boolean): PlanResult {
        val nativeStartError = runCatching { rec.startRecording() }.exceptionOrNull()
        if (nativeStartError != null) {
            return PlanResult(PlanEnd.FAILED, classifyStartFailure(nativeStartError))
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            return PlanResult(PlanEnd.FAILED, AudioIoException(AudioIoError.RECORDER_START_FAILED, "AudioRecord did not enter the recording state"))
        }
        val maxDurationMs = maxDurationSeconds * 1000.0
        var planMs = 0.0
        while (true) {
            if (shouldStop()) return PlanResult(PlanEnd.STOPPED)
            if (cap.elapsedMs >= maxDurationMs) return PlanResult(PlanEnd.STOPPED)
            val wanted = READ_FRAMES
            val buffer = cap.readBuffer ?: ShortArray(wanted).also { cap.readBuffer = it }
            val count = try {
                rec.read(buffer, 0, wanted, AudioRecord.READ_BLOCKING)
            } catch (e: SecurityException) {
                return PlanResult(PlanEnd.FAILED, permissionError(e))
            } catch (e: IllegalStateException) {
                return PlanResult(PlanEnd.FAILED, AudioIoException(AudioIoError.RECORDER_READ_FAILED, "Microphone is no longer readable: ${e.message}", e))
            } catch (e: RuntimeException) {
                return PlanResult(PlanEnd.FAILED, AudioIoException(AudioIoError.RECORDER_READ_FAILED, "Microphone read failed: ${e.message}", e))
            }
            if (count < 0) {
                return PlanResult(PlanEnd.FAILED, AudioIoException(AudioIoError.RECORDER_READ_FAILED, "AudioRecord.read failed with error code $count"))
            }
            if (count == 0) continue
            if (cancelRequested || shouldStop()) return PlanResult(PlanEnd.STOPPED)
            append(buffer, count, cap.total, plan.rate)
            cap.total += count
            cap.capturedFrames += count
            var sumSq = 0.0
            var blockPeak = 0
            for (i in 0 until count) {
                val s = buffer[i].toInt()
                val abs = if (s < 0) -s else s
                if (abs > blockPeak) blockPeak = abs
                if (abs >= CLIP_THRESHOLD_PCM16) cap.clipped++
                val v = s / 32768.0
                sumSq += v * v
            }
            if (blockPeak != 0) cap.locked = true
            if (blockPeak / 32768f > cap.peak) {
                cap.peak = blockPeak / 32768f
                peakHold = cap.peak
            }
            val rms = kotlin.math.sqrt(sumSq / count)
            val db = if (rms > 1e-6) 20.0 * kotlin.math.log10(rms) else -90.0
            levelValue = (((db + 55.0) / 47.0).coerceIn(0.0, 1.0)).toFloat()
            val blockMs = count * 1000.0 / plan.rate
            planMs += blockMs
            cap.elapsedMs += blockMs
            // A live microphone always reports some noise floor; exact digital silence for the whole
            // probe window means this source is not connected (some devices accept UNPROCESSED but
            // never feed it). Hand the take to the next candidate instead of saving a silent clip.
            if (canSwitch && !cap.locked && planMs >= SILENCE_PROBE_MS) {
                return PlanResult(PlanEnd.SILENT_SWITCH)
            }
        }
    }

    /** Called with [lock] held; reallocates geometrically but never past the duration cap. */
    private fun append(buffer: ShortArray, count: Int, alreadyRead: Int, rate: Int) {
        val needed = alreadyRead + count
        if (needed > samples.size) {
            val cap = (rate * maxDurationSeconds).toInt().coerceAtLeast(1)
            val grown = maxOf(needed, minOf(cap, maxOf(samples.size * 2, 8192)))
            samples = samples.copyOf(grown)
        }
        for (i in 0 until count) samples[alreadyRead + i] = buffer[i] / 32768f
    }

    private fun shouldStop(): Boolean = synchronized(lock) { stopRequested || cancelRequested || state == State.RELEASED }

    private fun classifyStartFailure(error: Throwable): AudioIoException = when (error) {
        is SecurityException -> permissionError(error)
        is IllegalStateException -> AudioIoException(AudioIoError.RECORDER_START_FAILED, "Microphone could not start: ${error.message}", error)
        else -> AudioIoException(AudioIoError.RECORDER_START_FAILED, "Microphone could not start: ${error.message}", error)
    }

    private fun permissionError(cause: Throwable): AudioIoException =
        AudioIoException(AudioIoError.PERMISSION_DENIED, "RECORD_AUDIO permission is required to record audio", cause)

    private fun joinWithoutSelf(target: Thread) {
        if (Thread.currentThread() === target) return
        try {
            target.join()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw AudioIoException(AudioIoError.INTERRUPTED, "Interrupted while waiting for the recorder to stop", e)
        }
    }

    private companion object {
        const val READ_FRAMES = 2048
        /** PCM16 magnitude at/above which a sample counts as clipped (~0.985 full scale). */
        const val CLIP_THRESHOLD_PCM16 = 32308
        /** Capture window a source must survive with real signal before it is trusted. */
        const val SILENCE_PROBE_MS = 500.0
        /** Upper bound on time spent probing dead sources before the last candidate is kept as-is. */
        const val MAX_SILENT_PROBE_MS = 1500.0
    }
}

/**
 * Real-time mono PCM player backed by [AudioTrack] in MODE_STREAM.
 *
 * All calls are thread-safe. [playFull] and [openStream] each return
 * immediately after claiming the player; native AudioTrack initialization and
 * blocking writes run on a dedicated playback worker, so UI threads never block
 * on audio I/O. Progress and completion callbacks run on that worker; UI code
 * should marshal them to its own dispatcher if needed.
 *
 * Only one playback session may be active. Starting another while busy throws
 * [AudioIoException] with [AudioIoError.PLAYER_BUSY] (it never interrupts the
 * running session implicitly). Use [stop] to stop and release the native track
 * immediately; a new session may start once the worker has finished exiting.
 *
 * Native initialization/start/write failures are terminal for that session.
 * [playFull] reports them via its onError callback, [openStream] via the
 * returned stream's callback; both also record [lastError] and [state]. No
 * callback is delivered after [stop] or [release] for a stopped session.
 */
class PcmPlayer {
    /** Plain snapshot of player state; never blocks on the audio worker. */
    enum class State { IDLE, PREPARING, PLAYING, COMPLETED, ERROR, STOPPED, RELEASED }

    private val lock = Any()
    private var internalState = State.IDLE
    private var session: PlaybackSession? = null
    private var internalLastError: AndroidAudioException? = null
    private var sessionCounter = 0L
    private var released = false

    val state: State get() = synchronized(lock) { internalState }
    val isPlaying: Boolean get() = synchronized(lock) { internalState == State.PREPARING || internalState == State.PLAYING }
    val lastError: AndroidAudioException? get() = synchronized(lock) { internalLastError }

    /**
     * Plays a complete mono buffer at [sampleRate] Hz using PCM16 at the track's
     * native rate. Output is peak-limited to [-1,1]; non-finite samples are
     * silent. [onProgress] is invoked on the playback worker with monotonically
     * increasing fractions in [0,1]; [onComplete] runs after all samples have
     * been written to the AudioTrack. On failure [onError] runs instead and
     * [onComplete] is not called. Callbacks are not invoked after [stop].
     */
    @JvmOverloads
    fun playFull(
        samples: FloatArray,
        sampleRate: Int,
        onProgress: (Float) -> Unit = {},
        onComplete: () -> Unit = {},
        onError: (AndroidAudioException) -> Unit = {},
    ) {
        requireSampleRate(sampleRate)
        val snapshot = samples.copyOf()
        val newSession: PlaybackSession
        synchronized(lock) {
            checkNotReleased()
            checkIdle()
            newSession = PlaybackSession(++sessionCounter, sampleRate, isStreaming = false)
            newSession.fullSamples = snapshot
            newSession.progressListener = onProgress
            newSession.completeListener = onComplete
            newSession.errorListener = onError
            session = newSession
            internalState = State.PREPARING
            internalLastError = null
        }
        startWorker(newSession)
    }

    /**
     * Opens a streaming session for incremental PCM playback. Blocks of any
     * length may be pushed from any thread with [PcmStream.write] or
     * [PcmStream.writePcm16]; chunks are converted to PCM16 and queued in
     * bounded memory, then written to AudioTrack on the playback worker.
     * [PcmStream.close] marks the final chunk and [PcmStream.awaitCompletion]
     * waits for drain. [onComplete] fires once after the last sample has been
     * written. Streaming does not report percentage progress because total
     * length is unknown. Do not combine this mode with [playFull].
     */
    @JvmOverloads
    fun openStream(
        sampleRate: Int,
        onComplete: () -> Unit = {},
        onError: (AndroidAudioException) -> Unit = {},
    ): PcmStream {
        requireSampleRate(sampleRate)
        val newSession: PlaybackSession
        synchronized(lock) {
            checkNotReleased()
            checkIdle()
            newSession = PlaybackSession(++sessionCounter, sampleRate, isStreaming = true)
            newSession.completeListener = onComplete
            newSession.errorListener = onError
            session = newSession
            internalState = State.PREPARING
            internalLastError = null
        }
        val stream = PcmStream(newSession)
        startWorker(newSession)
        return stream
    }

    /**
     * Stops playback immediately and releases the native AudioTrack. Clears any
     * queued streaming chunks. Safe to call repeatedly or from callbacks; never
     * throws for normal state. The worker exits after the in-flight native call
     * returns, and no further callbacks are delivered for the stopped session.
     */
    fun stop() {
        val active: PlaybackSession?
        synchronized(lock) {
            active = session
            if (active != null && !active.isTerminal()) {
                active.stopRequested = true
                active.abort()
                if (!released) internalState = State.STOPPED
            }
        }
        active?.abort()
    }

    /**
     * Stops playback and permanently prevents new sessions. Idempotent. This
     * does not block waiting for the native worker; it aborts AudioTrack so the
     * worker can unwind promptly.
     */
    fun release() {
        val active: PlaybackSession?
        synchronized(lock) {
            released = true
            active = session
            if (active != null && !active.isTerminal()) {
                active.stopRequested = true
                active.abort()
            }
            internalState = State.RELEASED
        }
        active?.abort()
    }

    private fun requireSampleRate(sampleRate: Int) {
        require(sampleRate in 4000..192000) { "sampleRate must be in 4000..192000, got $sampleRate" }
    }

    private fun checkNotReleased() {
        if (released) throw AudioIoException(AudioIoError.RELEASED, "Player has been released")
    }

    private fun checkIdle() {
        val existing = session
        if (existing != null && !existing.isTerminal()) {
            throw AudioIoException(AudioIoError.PLAYER_BUSY, "A playback session is already active; stop it before starting another")
        }
    }

    private fun startWorker(target: PlaybackSession) {
        target.worker = thread(name = "audio8-player-${target.id}", isDaemon = true, start = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            playbackLoop(target)
        }
    }

    private fun playbackLoop(target: PlaybackSession) {
        var output: Output? = null
        var failure: AudioIoException? = null
        var completed = false
        try {
            if (target.stopRequested || released || session !== target) return@playbackLoop
            output = Output(target.sampleRate, target.isStreaming)
            synchronized(lock) {
                if (target.stopRequested || released || session !== target) return@playbackLoop
                internalState = State.PLAYING
            }
            if (target.isStreaming) {
                completed = pumpStream(target, output)
            } else {
                completed = writeFull(target, output)
            }
        } catch (e: AudioIoException) {
            failure = e
        } catch (e: Throwable) {
            failure = AudioIoException(AudioIoError.UNKNOWN, "Unexpected playback failure: ${e.message}", e)
        } finally {
            output?.release()
            val callbacks = synchronized(lock) {
                if (target.stopRequested || released || session !== target) {
                    target.stopRequested = true
                    null
                } else if (failure != null) {
                    target.failure = failure
                    internalLastError = failure
                    internalState = State.ERROR
                    failure
                } else if (completed) {
                    internalState = State.COMPLETED
                    COMPLETE
                } else {
                    target.stopRequested = true
                    internalState = State.STOPPED
                    STOPPED
                }
            }
            // Release writers only after the terminal result is visible.
            target.markFinished()
            when {
                callbacks === COMPLETE -> runCatching { target.completeListener?.invoke() }
                callbacks === STOPPED -> runCatching { target.stoppedListener?.invoke() }
                callbacks is AudioIoException -> runCatching { target.errorListener?.invoke(callbacks) }
            }
        }
    }

    /**
     * Owns the native [AudioTrack] of one playback session on the worker thread.
     *
     * Keeps the track's lifecycle bookkeeping ({started}, {paused}, rendered-frame baseline) in one
     * place and transparently rebuilds the track when the platform reports DEAD_OBJECT or the track
     * turns invalid mid-stream (e.g. audio focus loss / output device switch), resuming playback
     * where it left off instead of failing the whole session.
     */
    private inner class Output(val sampleRate: Int, val streaming: Boolean) {
        var track: AudioTrack? = createTrackWithFallback(sampleRate, streaming)

        /** Frames considered finished before the current track. */
        private var headBase = 0L

        /** Frames handed to the current track so far. */
        private var writtenToTrack = 0L
        var started = false
            private set
        var paused = false
            private set

        /**
         * Writes [count] samples from [pcm] starting at [offset], blocking until accepted.
         * Returns the number of samples written, or -1 when [cancelled] turned true.
         */
        fun writeBlocking(pcm: ShortArray, offset: Int, count: Int, cancelled: () -> Boolean): Int {
            var off = offset
            var rebuilds = 0
            while (off < offset + count) {
                if (cancelled()) return -1
                val t = track ?: throw AudioIoException(AudioIoError.PLAYER_STATE, "AudioTrack is not available")
                val n = try {
                    t.write(pcm, off, offset + count - off, AudioTrack.WRITE_BLOCKING)
                } catch (e: IllegalStateException) {
                    if (cancelled()) return -1
                    if (rebuilds < MAX_TRACK_REBUILDS) {
                        rebuild()
                        rebuilds++
                        continue
                    }
                    throw AudioIoException(AudioIoError.PLAYER_WRITE_FAILED, "AudioTrack became invalid while playing: ${e.message}", e)
                }
                if (n == AudioTrack.ERROR_DEAD_OBJECT || n == AudioTrack.ERROR_INVALID_OPERATION) {
                    if (cancelled()) return -1
                    if (rebuilds < MAX_TRACK_REBUILDS) {
                        rebuild()
                        rebuilds++
                        continue
                    }
                    throw AudioIoException(AudioIoError.PLAYER_WRITE_FAILED, "AudioTrack.write failed with error code $n")
                }
                if (n < 0) throw AudioIoException(AudioIoError.PLAYER_WRITE_FAILED, "AudioTrack.write failed with error code $n")
                if (n == 0) continue
                off += n
                writtenToTrack += n
            }
            return count
        }

        /** Replaces a dead/invalid track and resumes if playback had already started. */
        private fun rebuild() {
            val old = track
            track = null
            headBase += writtenToTrack
            writtenToTrack = 0L
            if (old != null) {
                runCatching { if (old.playState == AudioTrack.PLAYSTATE_PLAYING) old.stop() }
                runCatching { old.release() }
            }
            val fresh = createTrackWithFallback(sampleRate, streaming)
            track = fresh
            if (started) {
                try {
                    fresh.play()
                } catch (e: IllegalStateException) {
                    throw AudioIoException(AudioIoError.PLAYER_START_FAILED, "AudioTrack could not restart after output change: ${e.message}", e)
                }
                paused = false
            }
        }

        /** Starts or resumes playback. */
        fun start() {
            if (started && !paused) return
            val t = track ?: return
            try {
                t.play()
            } catch (e: IllegalStateException) {
                throw AudioIoException(AudioIoError.PLAYER_START_FAILED, "AudioTrack could not start: ${e.message}", e)
            }
            started = true
            paused = false
        }

        /** Suspends rendering without dropping buffered audio (used while a stream starves). */
        fun pause() {
            val t = track ?: return
            if (!started || paused) return
            runCatching { t.pause() }
            paused = true
        }

        /** Total frames rendered so far, including tracks replaced by [rebuild]. */
        fun headFrames(): Long {
            val head = runCatching { track?.playbackHeadPosition?.toLong() ?: 0L }.getOrDefault(0L) and 0xFFFF_FFFFL
            return headBase + head
        }

        fun release() {
            val t = track
            track = null
            if (t != null) {
                runCatching { if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop() }
                runCatching { t.release() }
            }
        }
    }

    /** Creates a track at [sampleRate], falling back to 48 kHz / 44.1 kHz if the device rejects the rate. */
    private fun createTrackWithFallback(sampleRate: Int, streaming: Boolean): AudioTrack {
        var last: AudioIoException? = null
        for (rate in intArrayOf(sampleRate, 48000, 44100).distinct()) {
            try {
                return createTrack(rate, streaming)
            } catch (e: AudioIoException) {
                last = e
                if (e.code != AudioIoError.INVALID_ARGUMENT) throw e
            }
        }
        throw last ?: AudioIoException(AudioIoError.PLAYER_INIT_FAILED, "Could not create AudioTrack")
    }

    private fun createTrack(sampleRate: Int, streaming: Boolean): AudioTrack {
        val minBuffer: Int
        val track: AudioTrack
        try {
            minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) {
                throw AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioTrack does not support ${sampleRate} Hz mono PCM16 (code $minBuffer)")
            }
            // >= 0.25 s and 4x the minimum: avoids tiny-buffer underruns that sound like crackle.
            val bufferBytes = maxOf(minBuffer * 4, sampleRate * 2 / 4)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setSessionId(0)
                .build()
        } catch (e: AudioIoException) {
            throw e
        } catch (e: SecurityException) {
            throw AudioIoException(AudioIoError.PLAYER_INIT_FAILED, "Audio playback permission denied: ${e.message}", e)
        } catch (e: UnsupportedOperationException) {
            throw AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioTrack configuration is unsupported: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw AudioIoException(AudioIoError.INVALID_ARGUMENT, "AudioTrack rejected the configuration: ${e.message}", e)
        } catch (e: Exception) {
            throw AudioIoException(AudioIoError.PLAYER_INIT_FAILED, "Could not create AudioTrack: ${e.message}", e)
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            val s = track.state
            runCatching { track.release() }
            throw AudioIoException(AudioIoError.PLAYER_INIT_FAILED, "AudioTrack failed to initialize (state $s); audio output may be unavailable")
        }
        return track
    }

    /** @return true when the whole buffer was written; false if stopped. */
    private fun writeFull(target: PlaybackSession, out: Output): Boolean {
        val source = target.fullSamples ?: FloatArray(0)
        if (source.isEmpty()) {
            out.start()
            deliverProgress(target, 1f, force = true)
            return true
        }
        val total = source.size
        val chunkFrames = maxOf(512, minOf(4096, target.sampleRate / 20))
        val pcm = ShortArray(chunkFrames)
        var written = 0
        var lastProgress = -1f
        while (written < total) {
            if (target.stopRequested || released) return false
            val count = minOf(chunkFrames, total - written)
            for (i in 0 until count) pcm[i] = toPcm16(source[written + i])
            val n = out.writeBlocking(pcm, 0, count) { target.stopRequested || released }
            if (n < 0) return false
            written += count
            // Prefill one chunk before starting playback so the track never starts into an underrun.
            if (!out.started) out.start()
            val progress = written.toFloat() / total.toFloat()
            if (progress >= 1f || progress - lastProgress >= PROGRESS_STEP) {
                lastProgress = progress
                deliverProgress(target, progress, force = false)
            }
        }
        // Wait until the track has actually rendered the last frames before the caller stops it.
        return awaitDrain(target, out, total.toLong())
    }

    /**
     * Waits until the track's playback head has passed all [totalFrames] written frames, so the tail
     * of the audio is not cut off when the track is stopped and released right after the last write.
     * Returns false only when the session was stopped/released.
     */
    private fun awaitDrain(target: PlaybackSession, out: Output, totalFrames: Long): Boolean {
        if (totalFrames <= 0L) return true
        val rate = target.sampleRate.coerceAtLeast(1)
        val nominalMs = totalFrames * 1000L / rate
        // The audible tail is usually one track buffer (~100-200 ms); allow a generous bound so slow
        // output paths or head-position latency never cut audio, but never hang forever.
        val timeoutNs = (nominalMs + 2_000L).coerceAtMost(15_000L) * 1_000_000L
        val startNs = System.nanoTime()
        while (true) {
            if (target.stopRequested || released) return false
            val head = try {
                out.headFrames()
            } catch (_: IllegalStateException) {
                return !(target.stopRequested || released)
            }
            if (head >= totalFrames) return true
            if (System.nanoTime() - startNs >= timeoutNs) return true
            try {
                Thread.sleep(10L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return !(target.stopRequested || released)
            }
        }
    }

    /** @return true if the stream was closed normally and drained; false if stopped. */
    private fun pumpStream(target: PlaybackSession, out: Output): Boolean {
        val chunkFrames = maxOf(512, minOf(4096, target.sampleRate / 20))
        val pcm = ShortArray(chunkFrames)
        // ~200 ms of audio before the track starts: enough to ride out normal chunk jitter between
        // synthesis windows without adding a noticeable delay to first sound.
        val prebufferFrames = maxOf(chunkFrames, target.sampleRate / 5)
        var writtenFrames = 0L
        while (true) {
            if (target.stopRequested || released) return false
            val count = target.readStream(pcm)
            if (count < 0) return false
            if (count == 0) {
                if (target.isStreamClosed()) break
                // The producer (synthesis) fell behind: pause the track rather than let it underrun,
                // which is what produces audible clicks/crackle at chunk boundaries.
                if (out.started) out.pause()
                synchronized(target.queueLock) {
                    if (target.queueSize() == 0 && !target.streamClosed && !target.stopRequested) {
                        target.queueLock.wait(20L)
                    }
                }
                continue
            }
            // Resume before writing: a paused track does not drain, so a blocking write could stall.
            if (out.started && out.paused) out.start()
            val n = out.writeBlocking(pcm, 0, count) { target.stopRequested || released }
            if (n < 0) return false
            writtenFrames += count
            // Start the track once the prebuffer is filled (or the stream is already complete).
            if (!out.started && (writtenFrames >= prebufferFrames || target.isStreamClosed())) {
                out.start()
            }
        }
        return awaitDrain(target, out, writtenFrames)
    }

    private fun deliverProgress(target: PlaybackSession, progress: Float, force: Boolean) {
        if (!force && (target.stopRequested || released)) return
        val listener = target.progressListener ?: return
        if (target.stopRequested || released) return
        val clamped = progress.coerceIn(0f, 1f)
        if (!force && clamped <= target.lastReportedProgress) return
        target.lastReportedProgress = clamped
        runCatching { listener(clamped) }
    }

    private fun toPcm16(sample: Float): Short {
        if (!sample.isFinite()) return 0
        return (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
    }

    /**
     * Write end of a streaming playback session. Writes are accepted only while
     * the session is open and the worker is still alive; each write may block
     * briefly when the bounded queue (about one second of audio) is full.
     * [close] is idempotent; [awaitCompletion] is safe from non-worker threads.
     */
    inner class PcmStream internal constructor(internal val target: PlaybackSession) : PcmChunkSink {
        private val closed = AtomicBoolean(false)

        /** True while the worker can still accept chunks. */
        val isOpen: Boolean get() = !closed.get() && !target.isTerminal() && !target.stopRequested

        /** Audio sample rate of this stream, in Hz. */
        val sampleRate: Int get() = target.sampleRate

        /** True once the final chunk has been closed and accepted for draining. */
        val isClosed: Boolean get() = closed.get()

        /**
         * Enqueues normalized mono float samples as PCM16. Empty writes are
         * no-ops. Returns false without throwing when this stream is closed,
         * stopped, failed or released; callers may use that as a back-pressure
         * cancellation signal. Samples are defensively copied.
         */
        override fun write(samples: FloatArray): Boolean = write(samples, 0, samples.size)

        /** Slice variant of [write]. */
        fun write(samples: FloatArray, offset: Int, length: Int): Boolean {
            require(offset >= 0 && length >= 0 && offset <= samples.size - length) { "Invalid sample slice offset=$offset length=$length size=${samples.size}" }
            if (length == 0) return isOpen
            if (!isOpen) return false
            val converted = ShortArray(length) { i -> toPcm16(samples[offset + i]) }
            return enqueue(converted, 0, length)
        }

        /** Enqueues already-quantized little-endian-independent PCM16 samples. */
        fun writePcm16(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset): Boolean {
            require(offset >= 0 && length >= 0 && offset <= samples.size - length) { "Invalid PCM16 slice offset=$offset length=$length size=${samples.size}" }
            if (length == 0) return isOpen
            if (!isOpen) return false
            return enqueue(samples, offset, length)
        }

        /**
         * Marks the end of the stream. Remaining queued audio is still written
         * and completion fires when drained. Idempotent. Returns false if the
         * stream was already aborted/failed.
         */
        fun close(): Boolean {
            if (!closed.compareAndSet(false, true)) return target.isTerminal() && !target.stopRequested
            synchronized(target.queueLock) {
                target.streamClosed = true
                target.queueLock.notifyAll()
            }
            return true
        }

        /**
         * Waits for the playback worker to finish, then returns normally if it
         * completed (or was stopped), or throws the [AndroidAudioException]
         * that caused failure. Must not be called from a player callback (the
         * worker thread): doing so throws IllegalStateException. Interrupted
         * waiters get [AudioIoException] with [AudioIoError.INTERRUPTED].
         */
        @JvmOverloads
        fun awaitCompletion(timeoutMillis: Long = 0L): Boolean {
            require(timeoutMillis >= 0L) { "timeoutMillis must not be negative" }
            val worker = target.worker ?: return !target.hasFailed()
            if (Thread.currentThread() === worker) throw IllegalStateException("Cannot wait for playback from its own callback thread")
            try {
                worker.join(timeoutMillis)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AudioIoException(AudioIoError.INTERRUPTED, "Interrupted while waiting for playback", e)
            }
            if (worker.isAlive) return false
            target.failure?.let { throw it }
            return true
        }

        private fun enqueue(source: ShortArray, offset: Int, length: Int): Boolean {
            synchronized(target.queueLock) {
                var remaining = length
                var readOffset = offset
                while (remaining > 0) {
                    while (!target.stopRequested && !target.isTerminal() && target.queueSize() >= STREAM_QUEUE_CAPACITY) {
                        try {
                            target.queueLock.wait(20L)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw AudioIoException(AudioIoError.INTERRUPTED, "Interrupted while waiting to enqueue audio", e)
                        }
                    }
                    if (target.stopRequested || target.isTerminal()) return false
                    val take = minOf(remaining, STREAM_QUEUE_CAPACITY - target.queueSize())
                    if (take <= 0) continue
                    for (i in 0 until take) target.queueAdd(source[readOffset + i])
                    readOffset += take
                    remaining -= take
                    target.queueLock.notifyAll()
                }
            }
            return true
        }
    }

    internal class PlaybackSession(val id: Long, val sampleRate: Int, val isStreaming: Boolean) {
        @Volatile var stopRequested: Boolean = false
        @Volatile var streamClosed: Boolean = false
        @Volatile var worker: Thread? = null
        @Volatile var fullSamples: FloatArray? = null
        @Volatile var progressListener: ((Float) -> Unit)? = null
        @Volatile var completeListener: (() -> Unit)? = null
        @Volatile var errorListener: ((AndroidAudioException) -> Unit)? = null
        @Volatile var stoppedListener: (() -> Unit)? = null
        @Volatile var lastReportedProgress: Float = -1f
        @Volatile var failure: AndroidAudioException? = null
        private val finishedFlag = AtomicBoolean(false)

        val queueLock = Object()
        private var queue = ShortArray(STREAM_QUEUE_CAPACITY)
        private var queueHead = 0
        private var queueCount = 0

        fun isTerminal(): Boolean = finishedFlag.get()
        fun hasFailed(): Boolean = failure != null

        fun markFinished() {
            finishedFlag.set(true)
            synchronized(queueLock) { queueLock.notifyAll() }
        }

        /** Called with [lock] held. */
        fun abort() {
            synchronized(queueLock) {
                queueCount = 0
                queueHead = 0
                queueLock.notifyAll()
            }
        }

        fun queueSize(): Int = queueCount

        /** Called with [queueLock] held. */
        fun queueAdd(value: Short) {
            val tail = (queueHead + queueCount) % queue.size
            queue[tail] = value
            queueCount++
        }

        /** Called only by the playback worker; never waits for itself. */
        fun readStream(destination: ShortArray): Int {
            synchronized(queueLock) {
                if (queueCount == 0) return 0
                val count = minOf(destination.size, queueCount)
                for (i in 0 until count) {
                    destination[i] = queue[queueHead]
                    queueHead = (queueHead + 1) % queue.size
                }
                queueCount -= count
                queueLock.notifyAll()
                return count
            }
        }

        fun isStreamClosed(): Boolean = streamClosed
    }

    private companion object {
        const val PROGRESS_STEP = 0.01f
        const val STREAM_QUEUE_CAPACITY = 48_000
        const val MAX_TRACK_REBUILDS = 2
        val COMPLETE = Any()
        val STOPPED = Any()
    }
}

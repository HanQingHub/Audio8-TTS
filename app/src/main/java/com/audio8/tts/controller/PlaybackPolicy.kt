package com.audio8.tts.controller

/**
 * Sample-rate contract between the TTS engine's output and the audio device.
 *
 * The codec decoder always produces [NATIVE_STREAM_RATE] Hz audio (see `OnnxTtsEngine.SAMPLE_RATE`).
 *
 * - **Streaming playback** hands engine chunks straight to the player before any offline
 *   post-processing exists, so the output track must be opened at the native rate — *not* at the
 *   user's chosen export rate. Opening a 44.1 kHz stream on a 48 kHz track used to play it ~9 %
 *   fast and sharp (and 16/24 kHz made it slow and dull), which alone made streaming sound broken.
 * - **Non-streaming playback / export** plays the processed WAV file whose header already carries
 *   the final export rate ([exportedRate]), so the player always reads the rate from the file.
 */
internal object PlaybackPolicy {
    /** Native decoder rate; mirrored by `OnnxTtsEngine.SAMPLE_RATE` and asserted in unit tests. */
    const val NATIVE_STREAM_RATE: Int = 44100

    /** Export rates the app offers (Advanced → 采样率). */
    val EXPORT_RATES: IntArray = intArrayOf(16000, 24000, 44100, 48000)

    /**
     * Rate (Hz) at which the streaming track must be opened. Independent of the export rate:
     * streaming audio is always native 44.1 kHz and is tone-shaped but not resampled live.
     */
    fun streamTrackRate(@Suppress("UNUSED_PARAMETER") outputSampleRate: Int): Int = NATIVE_STREAM_RATE

    /** Final sample rate of the saved WAV for a completed synthesis at [outputSampleRate]. */
    fun exportedRate(outputSampleRate: Int): Int = outputSampleRate

    /** Playback clock: milliseconds elapsed for [frames] native-rate frames played on the stream track. */
    fun streamDurationMs(frames: Long): Long = frames * 1000L / NATIVE_STREAM_RATE

    /** Result of slicing PCM for a seek so playback starts at [fraction] while reporting full duration. */
    data class SeekWindow(val samples: FloatArray, val baseMs: Long, val totalMs: Long)

    /**
     * Returns the slice of [samples] from [fraction] (clamped to 0..0.995 so seeking never lands past
     * EOF) to the end, together with the start offset in ms and the total file duration in ms.
     * Callers report `positionMs = baseMs + sliceProgress * (totalMs - baseMs)`.
     */
    fun seekWindow(samples: FloatArray, sampleRate: Int, fraction: Float): SeekWindow {
        require(sampleRate > 0) { "sampleRate must be positive" }
        val totalMs = samples.size * 1000L / sampleRate
        if (samples.isEmpty()) return SeekWindow(FloatArray(0), 0L, 0L)
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 0.995f) else 0f
        val start = ((samples.size * f).toInt()).coerceIn(0, samples.size - 1)
        val slice = samples.copyOfRange(start, samples.size)
        return SeekWindow(slice, start * 1000L / sampleRate, totalMs)
    }
}

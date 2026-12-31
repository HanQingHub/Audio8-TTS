package com.audio8.tts.hardware

/**
 * Immutable, pure-Kotlin hardware snapshot produced by a [HardwareDetector].
 *
 * The snapshot only carries values that were actually observed on the device (or supplied by a
 * deterministic benchmark). Unknown values stay empty / null; nothing here is a made-up default.
 *
 * @property abis `Build.SUPPORTED_ABIS`, in the platform's preferred order.
 * @property androidSdk `Build.VERSION.SDK_INT`.
 * @property totalRamBytes `ActivityManager.MemoryInfo.totalMem`.
 * @property availableRamBytes `ActivityManager.MemoryInfo.availMem` at detection time.
 * @property cpuCores number of processors reported by the runtime.
 * @property cpuMaxFreqKHz maximum frequency per CPU core in kHz, as read from sysfs. Cores whose
 *   `cpuinfo_max_freq` node is missing or unreadable are simply absent from the list; an empty list
 *   means "not obtainable", never "zero".
 * @property cpuModel SoC / CPU model string from `/proc/cpuinfo` or `Build.SOC_MODEL`; null if unavailable.
 * @property gpuVendor `GL_VENDOR` queried from an offscreen EGL context; null if unavailable.
 * @property gpuRenderer `GL_RENDERER` queried from an offscreen EGL context; null if unavailable.
 * @property nnapiSupported whether the platform declares NNAPI availability. This is only a system
 *   capability signal: it does not mean any particular ONNX model/operator can run on NNAPI.
 * @property availableStorageBytes available bytes on the filesystem that holds the app's private files.
 * @property is64Bit true when the process/device reports at least one supported 64-bit ABI.
 * @property benchmarkScore optional single-thread floating-point throughput estimate in FLOP/s from
 *   [CpuBenchmark]. This is a synthetic CPU micro-benchmark, NOT TTS inference speed and NOT a
 *   calibrated phone score.
 * @property totalStorageBytes total bytes of the app-private filesystem, when reported.
 * @property glEsVersion OpenGL ES version string reported by `ConfigurationInfo` (fallback signal only,
 *   it is not a vendor/renderer name).
 * @property gpuNote human-readable note explaining how GPU information was obtained or why it is null.
 * @property nnapiNote human-readable note about the exact meaning (and limits) of [nnapiSupported].
 * @property notes any other non-fatal detection notes (for example unreadable CPU frequency nodes).
 */
data class HardwareSnapshot(
    val abis: List<String>,
    val androidSdk: Int,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val cpuCores: Int,
    val cpuMaxFreqKHz: List<Long>,
    val cpuModel: String?,
    val gpuVendor: String?,
    val gpuRenderer: String?,
    val nnapiSupported: Boolean,
    val availableStorageBytes: Long,
    val is64Bit: Boolean,
    val benchmarkScore: Double? = null,
    val totalStorageBytes: Long? = null,
    val glEsVersion: String? = null,
    val gpuNote: String? = null,
    val nnapiNote: String? = null,
    val notes: List<String> = emptyList(),
) {
    /** Highest reported per-core maximum frequency in kHz, or null when no core frequency was readable. */
    val maxCpuFreqKHz: Long? get() = cpuMaxFreqKHz.maxOrNull()

    /** Highest reported per-core maximum frequency in MHz, or null when unavailable. */
    val maxCpuFreqMHz: Double? get() = maxCpuFreqKHz?.let { it / 1000.0 }
}

/**
 * Contract for hardware probes. [detect] returns a snapshot; Android implementations catch
 * per-probe failures and describe them in [HardwareSnapshot.notes] instead of fabricating values.
 */
interface HardwareDetector {
    fun detect(): HardwareSnapshot
}

package com.audio8.tts.hardware

import java.util.Locale

/**
 * The two official Audio8 preview checkpoints, as seen by the recommendation layer.
 *
 * [quantization] is the only precision officially published for each checkpoint
 * (runtime_manifest.json `available_precisions`: 0.1B = int8, 0.6B = int4).
 */
enum class Audio8ModelKind(val id: String, val displayName: String, val quantization: String) {
    LIGHT_0_1B("0.1B", "Audio8 TTS Preview 0.1B", "INT8"),
    QUALITY_0_6B("0.6B", "Audio8 TTS Preview 0.6B", "INT4");

    companion object {
        fun fromId(id: String): Audio8ModelKind? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/**
 * What the app currently knows about model package availability.
 *
 * @property lightModelAvailable 0.1B can be used now or installed by download; false means it is
 *   unusable right now (for example no network and not installed).
 * @property lightModelInstalled 0.1B (online files + registration encoder) is downloaded,
 *   verified and installed on disk.
 * @property qualityModelInstalled 0.6B (online files + registration encoder) is downloaded,
 *   verified and installed on disk.
 * @property qualityDownloadAvailable 0.6B can be downloaded now (network/channel usable).
 *   Ignored when [qualityModelInstalled] is true.
 */
data class ModelAvailability(
    val lightModelAvailable: Boolean = true,
    val lightModelInstalled: Boolean = false,
    val qualityModelInstalled: Boolean = false,
    val qualityDownloadAvailable: Boolean = true,
) {
    /** True when the app can actually load [kind] (now or after a download). */
    fun isUsable(kind: Audio8ModelKind): Boolean = when (kind) {
        Audio8ModelKind.LIGHT_0_1B -> lightModelAvailable
        Audio8ModelKind.QUALITY_0_6B -> qualityModelInstalled || qualityDownloadAvailable
    }
}

/**
 * Result of [RecommendationEngine.recommend].
 *
 * When [eligible] is false there is no recommendation: [recommendedModel], [quantization] and all
 * size estimates are null and [unavailableReasons] explains why. When [eligible] is true every
 * estimate field is populated.
 *
 * @property recommendedModel null only when [eligible] is false.
 * @property quantization official precision of [recommendedModel] ("INT8" or "INT4").
 * @property estimatedDownloadBytes bytes the user still has to download for this model:
 *   the full package size for either model (even if already installed — check
 *   [requiresDownload] to know whether a download is actually pending).
 * @property estimatedInstalledBytes on-disk footprint after installation/unpacking.
 * @property estimatedPeakRamBytes planning value for peak process memory (official reference plus
 *   allocator headroom); NOT a phone measurement.
 * @property estimatedMemoryText human-readable memory estimate that cites the official reference.
 * @property estimatedSpeedText qualitative speed tier + benchmark info; always marked as an
 *   estimate that has not been calibrated on a real phone.
 * @property estimatedRtfLabel conservative RTF range label; always marked "未在真机校准".
 * @property reasons why this model is recommended (hardware facts, footprint, precision).
 * @property downgradeReasons why 0.6B was not recommended (empty when 0.6B is recommended).
 * @property requiresDownload true when the recommended model is not installed yet.
 * @property unavailableReasons why no model can be recommended (empty when [eligible] is true).
 */
data class ModelRecommendation(
    val recommendedModel: Audio8ModelKind?,
    val quantization: String?,
    val estimatedDownloadBytes: Long?,
    val estimatedInstalledBytes: Long?,
    val estimatedPeakRamBytes: Long?,
    val estimatedMemoryText: String,
    val estimatedSpeedText: String,
    val estimatedRtfLabel: String,
    val reasons: List<String>,
    val downgradeReasons: List<String>,
    val eligible: Boolean,
    val requiresDownload: Boolean = false,
    val unavailableReasons: List<String> = emptyList(),
)

/**
 * Pure-Kotlin, deterministic model recommender.
 *
 * ## Facts used (all verified from the official model cards / runtime manifests)
 * - 0.1B (INT8): downloadable package with `reference_codes.npy`; online files ≈ 0.6 GB after
 *   loading; complete package (incl. FP16 codec encoder) on disk is 858,086,392 bytes (≈0.86 GB).
 *   Official PC reference on 8 threads: slow-AR ≈19 ms/token, fast-AR ≈8 ms/frame. No phone data.
 * - 0.6B (INT4 weight-only, FP16 activations/states): needs a download of 1,015,299,481 bytes
 *   (≈1.015 GB, online files + encoder); official Apple M2 16 GB / 5 ORT threads reference:
 *   ≈1004 MiB after loading, ≈1.1–1.2 GiB synthesis peak, ≈1.55 GiB registration peak.
 *   No official 0.6B timing and no phone data at all.
 * - Both: 44.1 kHz mono output, 11 languages, zero-shot voice cloning via a local codec encoder.
 *
 * ## Thresholds and rationale (heuristics — NOT calibrated on phones)
 * 0.6B (recommended only if ALL pass):
 * - 64-bit ABI `arm64-v8a` or `x86_64`: the only ABIs packaged with ONNX Runtime Android and the
 *   only ones the app ships (abiFilters). 32-bit processes cannot address the model footprint.
 * - total RAM ≥ 6 GiB: the official reference machine has 16 GB. Planning peak is ≈1.6 GiB; a
 *   phone needs headroom for Android, the launcher, audio stack and other apps. 6 GiB leaves
 *   roughly 4.4 GiB for the system, while 4 GiB phones typically have < 2 GiB available for apps.
 * - available RAM ≥ 2 GiB: planning peak ≈1.6 GiB (official 1.1–1.2 GiB peak + ~35 % allocator /
 *   fragmentation headroom) plus audio buffers and UI.
 * - available storage ≥ 2.5 GiB: download ≈1.015 GB + temporary assembly copy ≈1.015 GB (files
 *   are verified/assembled before the old ones are dropped) + ≈0.45 GiB headroom for voices,
 *   history and logs.
 * - optional CPU micro-benchmark: if [HardwareSnapshot.benchmarkScore] is present it must be
 *   ≥ [QUALITY_MIN_BENCHMARK_FLOPS]. Purely a veto against clearly slow single-thread CPUs; a
 *   missing score never blocks 0.6B. Threshold is a rough guess and is uncalibrated.
 *
 * 0.1B (recommended only if ALL pass; otherwise no recommendation is returned):
 * - 64-bit ABI `arm64-v8a` or `x86_64` (same runtime packaging reason).
 * - total RAM ≥ 2 GiB: official loaded footprint ≈0.6 GB; 2 GiB is the smallest common Android
 *   RAM class that can keep the model and the OS alive together.
 * - available RAM ≥ 1 GiB: planning peak ≈0.9 GiB (official loaded ≈0.6 GB + decode/allocator
 *   headroom; official peak not published). Below that loading risks the LMK killing the app.
 * - available storage ≥ 1.5 GiB: downloaded package 0.86 GB + temporary assembly copy / runtime
 *   scratch and user data headroom (≈0.64 GiB).
 *
 * ## Speed estimates
 * Speed tiers and RTF ranges are order-of-magnitude guesses derived from core count and, when
 * available, the synthetic [CpuBenchmark]. They are explicitly labelled "预计/未在真机校准" and
 * must be replaced by measured RTF from real synthesis on the device.
 */
object RecommendationEngine {
    const val GIB: Long = 1_073_741_824L

    /** 64-bit ABIs that the app packages native libraries for. */
    val SUPPORTED_64BIT_ABIS: Set<String> = setOf("arm64-v8a", "x86_64")

    // ---- 0.6B thresholds -------------------------------------------------------------
    const val QUALITY_MIN_TOTAL_RAM_BYTES: Long = 6L * GIB
    const val QUALITY_MIN_AVAILABLE_RAM_BYTES: Long = 2L * GIB
    const val QUALITY_MIN_AVAILABLE_STORAGE_BYTES: Long = 2_684_354_560L // 2.5 GiB

    /**
     * Optional veto threshold for [HardwareSnapshot.benchmarkScore] (FLOP/s from [CpuBenchmark]).
     * 4.0 GFLOP/s single-thread on the fixed 64×64 float32 matmul. Uncalibrated heuristic.
     */
    const val QUALITY_MIN_BENCHMARK_FLOPS: Double = 4.0e9

    // ---- 0.1B thresholds -------------------------------------------------------------
    const val LIGHT_MIN_TOTAL_RAM_BYTES: Long = 2L * GIB
    const val LIGHT_MIN_AVAILABLE_RAM_BYTES: Long = 1L * GIB
    const val LIGHT_MIN_AVAILABLE_STORAGE_BYTES: Long = 1_610_612_736L // 1.5 GiB

    // ---- Verified package sizes (bytes, from the published repositories) ---------------
    /** 0.1B complete package: online sessions + codec encoder + reference codes + tokenizer. */
    const val LIGHT_PACKAGE_BYTES: Long = 858_086_392L
    /** 0.6B complete package: online files (599,933,441 B) + encoder (415,366,040 B). */
    const val QUALITY_PACKAGE_BYTES: Long = 1_015_299_481L

    // ---- Planning memory estimates (official reference + headroom; NOT phone measurements) --
    /** 0.6B: official M2 synthesis peak 1.1–1.2 GiB, planning value 1.6 GiB. */
    const val QUALITY_ESTIMATED_PEAK_RAM_BYTES: Long = 1_717_986_918L
    /** 0.1B: official loaded ≈0.6 GB, peak unpublished; planning value 0.9 GiB. */
    const val LIGHT_ESTIMATED_PEAK_RAM_BYTES: Long = 966_367_642L

    /** Core-count thresholds for the qualitative speed tiers. Heuristic, uncalibrated. */
    const val FAST_TIER_MIN_CORES: Int = 8
    const val MEDIUM_TIER_MIN_CORES: Int = 4
    /** Benchmark level that keeps an 8-core device in the faster tier for 0.1B. */
    const val FAST_TIER_MIN_BENCHMARK_FLOPS: Double = 8.0e9

    /**
     * Computes the recommendation for [snapshot] given what the app knows about packages.
     * Pure function: no I/O, no Android dependencies, deterministic for identical inputs.
     */
    fun recommend(
        snapshot: HardwareSnapshot,
        modelAvailability: ModelAvailability = ModelAvailability(),
    ): ModelRecommendation {
        val qualityBlockers = qualityBlockers(snapshot, modelAvailability)
        if (qualityBlockers.isEmpty()) return qualityRecommendation(snapshot, modelAvailability)

        val lightBlockers = lightBlockers(snapshot, modelAvailability)
        if (lightBlockers.isEmpty()) {
            return lightRecommendation(snapshot, modelAvailability, qualityBlockers)
        }
        return ModelRecommendation(
            recommendedModel = null,
            quantization = null,
            estimatedDownloadBytes = null,
            estimatedInstalledBytes = null,
            estimatedPeakRamBytes = null,
            estimatedMemoryText = "",
            estimatedSpeedText = "",
            estimatedRtfLabel = "",
            reasons = emptyList(),
            downgradeReasons = qualityBlockers,
            eligible = false,
            requiresDownload = false,
            unavailableReasons = lightBlockers,
        )
    }

    /** Reasons that prevent recommending 0.6B on [snapshot]; empty means 0.6B is eligible. */
    fun qualityBlockers(snapshot: HardwareSnapshot, availability: ModelAvailability = ModelAvailability()): List<String> =
        buildList {
            addAll(abiBlockers(snapshot, "0.6B"))
            if (snapshot.totalRamBytes < QUALITY_MIN_TOTAL_RAM_BYTES) {
                add("总内存 ${gib(snapshot.totalRamBytes)} GiB 低于 0.6B 推荐下限 6 GiB（官方参考机为 16 GB，预计峰值约 1.6 GiB，需为系统留出余量）")
            }
            if (snapshot.availableRamBytes < QUALITY_MIN_AVAILABLE_RAM_BYTES) {
                add("当前可用内存 ${gib(snapshot.availableRamBytes)} GiB 低于 0.6B 所需的 2 GiB（预计峰值约 1.6 GiB，另需音频缓冲与运行余量）")
            }
            if (snapshot.availableStorageBytes < QUALITY_MIN_AVAILABLE_STORAGE_BYTES) {
                add("可用存储 ${gib(snapshot.availableStorageBytes)} GiB 低于 0.6B 所需的 2.5 GiB（下载约 1.015 GB + 拼装临时副本 + 余量）")
            }
            val score = snapshot.benchmarkScore
            if (score != null && score < QUALITY_MIN_BENCHMARK_FLOPS) {
                add("合成 CPU 基准 ${gflops(score)} GFLOP/s 低于 0.6B 的参考下限 ${gflops(QUALITY_MIN_BENCHMARK_FLOPS)} GFLOP/s（仅作性能下限参考，未在真机校准）")
            }
            if (!availability.qualityModelInstalled && !availability.qualityDownloadAvailable) {
                add("0.6B 尚未安装，且当前无法下载（需要约 1.015 GB）")
            }
        }

    /** Reasons that make 0.1B unavailable on [snapshot]; empty means eligible. */
    fun lightBlockers(snapshot: HardwareSnapshot, availability: ModelAvailability = ModelAvailability()): List<String> =
        buildList {
            addAll(abiBlockers(snapshot, "0.1B"))
            if (snapshot.totalRamBytes < LIGHT_MIN_TOTAL_RAM_BYTES) {
                add("总内存 ${gib(snapshot.totalRamBytes)} GiB 低于 0.1B 的最低要求 2 GiB（官方参考：加载后约 0.6 GB）")
            }
            if (snapshot.availableRamBytes < LIGHT_MIN_AVAILABLE_RAM_BYTES) {
                add("当前可用内存 ${gib(snapshot.availableRamBytes)} GiB 低于 0.1B 所需的 1 GiB（预计峰值约 0.9 GiB）")
            }
            if (snapshot.availableStorageBytes < LIGHT_MIN_AVAILABLE_STORAGE_BYTES) {
                add("可用存储 ${gib(snapshot.availableStorageBytes)} GiB 低于 0.1B 所需的 1.5 GiB（下载约 0.86 GB + 拼装临时空间与运行余量）")
            }
            if (!availability.lightModelAvailable) {
                add("0.1B 模型当前不可用（尚未下载安装，且当前无法下载）")
            }
            if (!availability.lightModelInstalled && !availability.lightModelAvailable) {
                add("0.1B 需要在线下载约 0.86 GB（下载包 + 本地音色注册 encoder）")
            }
        }

    private fun abiBlockers(snapshot: HardwareSnapshot, modelLabel: String): List<String> {
        val supported = snapshot.abis.filter { it in SUPPORTED_64BIT_ABIS }
        return if (snapshot.is64Bit && supported.isNotEmpty()) emptyList()
        else listOf(
            "$modelLabel 需要 64 位 ABI（arm64-v8a 或 x86_64）；当前检测到 is64Bit=${snapshot.is64Bit}，ABI=${if (snapshot.abis.isEmpty()) "未知" else snapshot.abis.joinToString("/")}",
        )
    }

    private fun qualityRecommendation(snapshot: HardwareSnapshot, availability: ModelAvailability): ModelRecommendation {
        val installed = availability.qualityModelInstalled
        val reasons = buildList {
            add("0.6B 高质量档满足全部硬件条件：64 位 ABI（${snapshot.abis.filter { it in SUPPORTED_64BIT_ABIS }.joinToString("/")}）")
            add("总内存 ${gib(snapshot.totalRamBytes)} GiB ≥ 6 GiB，当前可用内存 ${gib(snapshot.availableRamBytes)} GiB ≥ 2 GiB")
            add("可用存储 ${gib(snapshot.availableStorageBytes)} GiB ≥ 2.5 GiB，足够下载约 1.015 GB、拼装临时副本与余量")
            add(benchmarkReason(snapshot, "0.6B 的参考下限 ${gflops(QUALITY_MIN_BENCHMARK_FLOPS)} GFLOP/s"))
            add(if (installed) "0.6B 已下载安装，可直接加载（在线文件约 572 MiB，含 encoder 完整约 968 MiB）"
            else "0.6B 尚未安装，需要下载约 1.015 GB（在线文件 + 本地音色注册 encoder 的完整包）")
            add("官方精度 INT4（weight-only INT4，激活/状态为 FP16）；官方参考：M2 16 GB、5 线程加载后约 1004 MiB，合成峰值约 1.1–1.2 GiB")
            add("提示：0.6B 没有打包默认 voice codes，使用前需要先本地注册参考音色")
        }
        val speed = estimateSpeed(snapshot, Audio8ModelKind.QUALITY_0_6B)
        return ModelRecommendation(
            recommendedModel = Audio8ModelKind.QUALITY_0_6B,
            quantization = Audio8ModelKind.QUALITY_0_6B.quantization,
            estimatedDownloadBytes = QUALITY_PACKAGE_BYTES,
            estimatedInstalledBytes = QUALITY_PACKAGE_BYTES,
            estimatedPeakRamBytes = QUALITY_ESTIMATED_PEAK_RAM_BYTES,
            estimatedMemoryText = "预计峰值内存约 1.6 GiB（官方 M2 参考实测 1.1–1.2 GiB，此处已加分配器余量；Android 真机未校准）",
            estimatedSpeedText = speed.first,
            estimatedRtfLabel = speed.second,
            reasons = reasons,
            downgradeReasons = emptyList(),
            eligible = true,
            requiresDownload = !installed,
        )
    }

    private fun lightRecommendation(
        snapshot: HardwareSnapshot,
        availability: ModelAvailability,
        qualityBlockers: List<String>,
    ): ModelRecommendation {
        val reasons = buildList {
            add("选择 0.1B 轻量档（INT8）：满足 64 位 ABI、总内存 ≥ 2 GiB、可用内存 ≥ 1 GiB、可用存储 ≥ 1.5 GiB")
            add("当前总内存 ${gib(snapshot.totalRamBytes)} GiB，可用内存 ${gib(snapshot.availableRamBytes)} GiB，可用存储 ${gib(snapshot.availableStorageBytes)} GiB")
            add("0.1B 首次使用需在线下载约 0.86 GB（858,086,392 字节，含 FP16 codec encoder）；安装后占用约 0.86 GB")
            add("官方 PC 参考：加载在线会话后约 0.6 GB；预计峰值约 0.9 GiB（官方未公布峰值，此处为规划估算）")
            add("随包提供 reference_codes.npy 默认音色编码，安装后可直接合成；官方精度 INT8")
            add(benchmarkReason(snapshot, "0.1B 无强制基准门槛"))
            if (qualityBlockers.isNotEmpty()) {
                add("未推荐 0.6B 的原因见 downgradeReasons（共 ${qualityBlockers.size} 项）")
            }
        }
        val speed = estimateSpeed(snapshot, Audio8ModelKind.LIGHT_0_1B)
        return ModelRecommendation(
            recommendedModel = Audio8ModelKind.LIGHT_0_1B,
            quantization = Audio8ModelKind.LIGHT_0_1B.quantization,
            estimatedDownloadBytes = LIGHT_PACKAGE_BYTES,
            estimatedInstalledBytes = LIGHT_PACKAGE_BYTES,
            estimatedPeakRamBytes = LIGHT_ESTIMATED_PEAK_RAM_BYTES,
            estimatedMemoryText = "预计峰值内存约 0.9 GiB（官方 PC 参考：加载后约 0.6 GB，峰值未公布；Android 真机未校准）",
            estimatedSpeedText = speed.first,
            estimatedRtfLabel = speed.second,
            reasons = reasons,
            downgradeReasons = qualityBlockers,
            eligible = true,
            requiresDownload = !availability.lightModelInstalled,
        )
    }

    private fun benchmarkReason(snapshot: HardwareSnapshot, thresholdText: String): String {
        val score = snapshot.benchmarkScore
        return if (score == null) {
            "未运行 CPU 合成基准（可选，不影响本次推荐；$thresholdText；请以真机实测 RTF 为准）"
        } else {
            "合成 CPU 基准 ${gflops(score)} GFLOP/s（单线程固定规模浮点矩阵，非模型推理，未在真机校准；$thresholdText）"
        }
    }

    /**
     * Returns (estimatedSpeedText, estimatedRtfLabel). Both are estimates only: the official
     * 0.1B timings were measured on a PC with 8 threads, and 0.6B has no official timings at all.
     */
    private fun estimateSpeed(snapshot: HardwareSnapshot, model: Audio8ModelKind): Pair<String, String> {
        val cores = snapshot.cpuCores
        val score = snapshot.benchmarkScore
        val benchNote = if (score == null) "" else "；合成 CPU 基准 ${gflops(score)} GFLOP/s（非推理）"
        val pcReference = "官方 PC 8 线程参考 slow ~19 ms/token + fast ~8 ms/frame，仅为 PC 参考，手机未校准"
        return when (model) {
            Audio8ModelKind.LIGHT_0_1B -> {
                val fast = cores >= FAST_TIER_MIN_CORES && (score == null || score >= FAST_TIER_MIN_BENCHMARK_FLOPS)
                when {
                    fast -> "预计较流畅（未在真机校准）：${cores} 核；$pcReference$benchNote" to
                        "预计 RTF 约 0.8–2.0（未在真机校准）"
                    cores >= MEDIUM_TIER_MIN_CORES -> "预计可用（未在真机校准）：${cores} 核；$pcReference$benchNote" to
                        "预计 RTF 约 1.2–3.0（未在真机校准）"
                    else -> "预计较慢（未在真机校准）：仅 ${cores} 核；$pcReference$benchNote" to
                        "预计 RTF 约 2.0–5.0（未在真机校准）"
                }
            }
            Audio8ModelKind.QUALITY_0_6B -> {
                val stronger = cores >= FAST_TIER_MIN_CORES && (score == null || score >= FAST_TIER_MIN_BENCHMARK_FLOPS)
                if (stronger) {
                    "预计中等偏慢（未在真机校准）：${cores} 核；官方未公布 0.6B 耗时，按参数量与同系列 0.1B 的 PC 数据保守外推$benchNote" to
                        "预计 RTF 约 2.0–5.0（粗略经验估算，未在真机校准）"
                } else {
                    "预计较慢（未在真机校准）：${cores} 核；官方未公布 0.6B 耗时，按参数量与同系列 0.1B 的 PC 数据保守外推$benchNote" to
                        "预计 RTF 约 3.0–8.0（粗略经验估算，未在真机校准）"
                }
            }
        }
    }

    /** GiB value with two decimals, e.g. `5.71`. */
    fun gib(bytes: Long): String = String.format(Locale.ROOT, "%.2f", bytes.toDouble() / GIB)

    /** FLOP/s to GFLOP/s with one decimal. */
    fun gflops(flopsPerSecond: Double): String = String.format(Locale.ROOT, "%.1f", flopsPerSecond / 1_000_000_000.0)
}

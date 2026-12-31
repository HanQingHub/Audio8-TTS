package com.audio8.tts.hardware

import java.util.Locale

/**
 * Deterministic, pure-Kotlin CPU micro-benchmark used as an optional signal for model
 * recommendation. It runs a fixed-size dense float32 matrix multiplication in a tight loop on the
 * calling thread and reports estimated floating-point throughput in FLOP/s.
 *
 * This is intentionally NOT a TTS benchmark: it does not load any model, does not call ONNX
 * Runtime, and its score must not be presented as inference speed or RTF. The thresholds used by
 * [RecommendationEngine] are heuristic and have not been calibrated on real phones.
 *
 * Call [run] from a background thread (for example a UI "运行 CPU 基准" button launching a
 * coroutine on `Dispatchers.Default`); a single call blocks for roughly
 * `warmupDurationMs + targetDurationMs`.
 */
object CpuBenchmark {
    /** Bump when the workload changes so stored scores can be invalidated. */
    const val VERSION: Int = 1

    /** Side length of the square matrices; workload per multiply is 2 * N^3 floating-point ops. */
    const val MATRIX_SIZE: Int = 64

    const val DEFAULT_TARGET_DURATION_MS: Long = 800L
    const val DEFAULT_WARMUP_DURATION_MS: Long = 150L

    private const val MIN_DURATION_MS = 50L
    private const val MAX_DURATION_MS = 10_000L

    data class Result(
        /** Estimated floating-point operations per second on one thread (FLOP/s). */
        val scoreFlopsPerSecond: Double,
        /** Wall-clock nanoseconds of the timed section. */
        val elapsedNanos: Long,
        /** Number of matrix multiplications completed in the timed section. */
        val matrixMultiplies: Int,
        /** Checksum of touched outputs (guards against dead-code elimination; deterministic). */
        val checksum: Double,
        val targetDurationMs: Long,
        val version: Int = VERSION,
    ) {
        val gflops: Double get() = scoreFlopsPerSecond / 1_000_000_000.0

        /** Human-readable label; always makes clear this is a synthetic CPU score. */
        val label: String
            get() = String.format(
                Locale.ROOT,
                "%.2f GFLOP/s（单线程固定规模浮点矩阵估算，非模型推理，未在真机校准）",
                gflops,
            )

        /** Returns a copy of [snapshot] carrying this score as its optional benchmark signal. */
        fun applyTo(snapshot: HardwareSnapshot): HardwareSnapshot =
            snapshot.copy(benchmarkScore = scoreFlopsPerSecond)
    }

    /**
     * Runs the benchmark on the calling thread. A warm-up pass runs first so JIT compilation does
     * not dominate the score, then the loop repeats the fixed workload until [targetDurationMs]
     * has elapsed. Only the timed section is scored.
     */
    fun run(
        targetDurationMs: Long = DEFAULT_TARGET_DURATION_MS,
        warmupDurationMs: Long = DEFAULT_WARMUP_DURATION_MS,
    ): Result {
        require(targetDurationMs in MIN_DURATION_MS..MAX_DURATION_MS) {
            "targetDurationMs 必须在 $MIN_DURATION_MS..$MAX_DURATION_MS 毫秒之间"
        }
        require(warmupDurationMs in 0L..MAX_DURATION_MS) {
            "warmupDurationMs 必须在 0..$MAX_DURATION_MS 毫秒之间"
        }
        val n = MATRIX_SIZE
        val a = FloatArray(n * n) { i -> ((i * 17 + 3) % 23 - 11) / 11.0f }
        val b = FloatArray(n * n) { i -> ((i * 29 + 5) % 19 - 9) / 9.0f }
        val c = FloatArray(n * n)
        var checksum = 0.0

        val warmupStart = System.nanoTime()
        while (warmupDurationMs > 0 && System.nanoTime() - warmupStart < warmupDurationMs * 1_000_000L) {
            multiply(a, b, c, n)
            checksum += c[0].toDouble()
        }

        val targetNanos = targetDurationMs * 1_000_000L
        var iterations = 0
        var elapsed = 0L
        val start = System.nanoTime()
        do {
            multiply(a, b, c, n)
            iterations++
            // Touch a deterministic element each round so the compiler cannot drop the multiply.
            checksum += c[(iterations * 37) % c.size].toDouble()
            elapsed = System.nanoTime() - start
        } while (elapsed < targetNanos)

        val flops = 2.0 * n.toDouble() * n * n * iterations
        val seconds = elapsed.coerceAtLeast(1L) / 1_000_000_000.0
        return Result(
            scoreFlopsPerSecond = flops / seconds,
            elapsedNanos = elapsed,
            matrixMultiplies = iterations,
            checksum = checksum,
            targetDurationMs = targetDurationMs,
        )
    }

    /** c = a * b for row-major n x n matrices. Fixed workload; no allocation inside. */
    private fun multiply(a: FloatArray, b: FloatArray, c: FloatArray, n: Int) {
        for (i in 0 until n) {
            val row = i * n
            for (j in 0 until n) {
                var sum = 0.0f
                for (k in 0 until n) {
                    sum += a[row + k] * b[k * n + j]
                }
                c[row + j] = sum
            }
        }
    }
}

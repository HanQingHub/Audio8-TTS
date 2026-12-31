package com.audio8.tts.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareSnapshotAndBenchmarkTest {

    private fun sample() = HardwareSnapshot(
        abis = listOf("arm64-v8a"),
        androidSdk = 34,
        totalRamBytes = 8L shl 30,
        availableRamBytes = 3L shl 30,
        cpuCores = 8,
        cpuMaxFreqKHz = listOf(1_800_000L, 2_400_000L, 2_800_000L),
        cpuModel = "Sample",
        gpuVendor = null,
        gpuRenderer = null,
        nnapiSupported = false,
        availableStorageBytes = 10L shl 30,
        is64Bit = true,
    )

    @Test
    fun maxFrequencyIsDerivedFromListOrNullWhenEmpty() {
        val s = sample()
        assertEquals(2_800_000L, s.maxCpuFreqKHz)
        assertEquals(2800.0, s.maxCpuFreqMHz!!, 1e-9)
        assertEquals(null, s.copy(cpuMaxFreqKHz = emptyList()).maxCpuFreqKHz)
        assertEquals(null, s.copy(cpuMaxFreqKHz = emptyList()).maxCpuFreqMHz)
    }

    @Test
    fun optionalFieldsHaveDefaults() {
        val s = sample()
        assertEquals(null, s.benchmarkScore)
        assertEquals(null, s.totalStorageBytes)
        assertEquals(null, s.glEsVersion)
        assertEquals(null, s.gpuNote)
        assertEquals(null, s.nnapiNote)
        assertTrue(s.notes.isEmpty())
    }

    @Test
    fun benchmarkReturnsPositiveFiniteScoreAndRespectsDuration() {
        val result = CpuBenchmark.run(targetDurationMs = 120, warmupDurationMs = 30)
        assertTrue(result.scoreFlopsPerSecond.isFinite() && result.scoreFlopsPerSecond > 0.0)
        assertTrue(result.elapsedNanos > 0L)
        assertTrue(result.matrixMultiplies > 0)
        assertTrue(result.checksum.isFinite())
        assertEquals(120L, result.targetDurationMs)
        assertEquals(CpuBenchmark.VERSION, result.version)
        assertEquals(result.scoreFlopsPerSecond / 1e9, result.gflops, 1e-9)
        assertTrue(result.label.contains("GFLOP/s"))
        assertTrue(result.label.contains("非模型推理"))
        assertTrue(result.label.contains("未在真机校准"))
        // The timed loop runs until the target duration; elapsed must be at least the target.
        assertTrue("elapsed=${result.elapsedNanos}", result.elapsedNanos >= 120_000_000L)
    }

    @Test
    fun applyToCopiesSnapshotWithScore() {
        val original = sample()
        val result = CpuBenchmark.run(targetDurationMs = 80, warmupDurationMs = 0)
        val updated = result.applyTo(original)
        assertEquals(result.scoreFlopsPerSecond, updated.benchmarkScore!!, 0.0)
        assertEquals(null, original.benchmarkScore)
        assertEquals(original.copy(benchmarkScore = result.scoreFlopsPerSecond), updated)
    }

    @Test
    fun scoreFeedsRecommendation() {
        val slow = sample().copy(totalRamBytes = 3L shl 30, availableRamBytes = 2L shl 30, availableStorageBytes = 8L shl 30)
        val vetoed = slow.copy(benchmarkScore = 1.0)
        val normal = slow.copy(benchmarkScore = 50e9)
        assertTrue(RecommendationEngine.recommend(vetoed).downgradeReasons.any { it.contains("GFLOP/s") })
        assertTrue(RecommendationEngine.recommend(normal).downgradeReasons.none { it.contains("GFLOP/s") })
        assertNotEquals(RecommendationEngine.recommend(vetoed), RecommendationEngine.recommend(normal))
    }

    @Test(expected = IllegalArgumentException::class)
    fun benchmarkRejectsTooShortTarget() {
        CpuBenchmark.run(targetDurationMs = 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun benchmarkRejectsNegativeWarmup() {
        CpuBenchmark.run(targetDurationMs = 100, warmupDurationMs = -1)
    }
}

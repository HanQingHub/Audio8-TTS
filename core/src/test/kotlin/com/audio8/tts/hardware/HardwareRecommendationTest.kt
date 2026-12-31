package com.audio8.tts.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareRecommendationTest {

    private fun snapshot(
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        androidSdk: Int = 34,
        totalRamBytes: Long = 8L * RecommendationEngine.GIB,
        availableRamBytes: Long = 3L * RecommendationEngine.GIB,
        cpuCores: Int = 8,
        availableStorageBytes: Long = 16L * RecommendationEngine.GIB,
        is64Bit: Boolean = true,
        benchmarkScore: Double? = null,
    ) = HardwareSnapshot(
        abis = abis,
        androidSdk = androidSdk,
        totalRamBytes = totalRamBytes,
        availableRamBytes = availableRamBytes,
        cpuCores = cpuCores,
        cpuMaxFreqKHz = listOf(1_800_000L, 2_400_000L),
        cpuModel = "Test SoC",
        gpuVendor = "Test GPU vendor",
        gpuRenderer = "Test GPU renderer",
        nnapiSupported = true,
        availableStorageBytes = availableStorageBytes,
        is64Bit = is64Bit,
        benchmarkScore = benchmarkScore,
    )

    private fun assertQuality(r: ModelRecommendation) {
        assertTrue(r.eligible)
        assertEquals(Audio8ModelKind.QUALITY_0_6B, r.recommendedModel)
        assertEquals("INT4", r.quantization)
        assertEquals(RecommendationEngine.QUALITY_PACKAGE_BYTES, r.estimatedDownloadBytes)
        assertEquals(RecommendationEngine.QUALITY_PACKAGE_BYTES, r.estimatedInstalledBytes)
        assertEquals(RecommendationEngine.QUALITY_ESTIMATED_PEAK_RAM_BYTES, r.estimatedPeakRamBytes)
        assertTrue(r.reasons.isNotEmpty())
        assertTrue(r.downgradeReasons.isEmpty())
        assertTrue(r.unavailableReasons.isEmpty())
    }

    private fun assertLight(r: ModelRecommendation, requiresDownload: Boolean = true) {
        assertTrue(r.eligible)
        assertEquals(Audio8ModelKind.LIGHT_0_1B, r.recommendedModel)
        assertEquals("INT8", r.quantization)
        assertEquals(RecommendationEngine.LIGHT_PACKAGE_BYTES, r.estimatedDownloadBytes)
        assertEquals(RecommendationEngine.LIGHT_PACKAGE_BYTES, r.estimatedInstalledBytes)
        assertEquals(RecommendationEngine.LIGHT_ESTIMATED_PEAK_RAM_BYTES, r.estimatedPeakRamBytes)
        assertEquals(requiresDownload, r.requiresDownload)
        assertTrue(r.reasons.isNotEmpty())
    }

    @Test
    fun strongDeviceGetsQualityModel() {
        val r = RecommendationEngine.recommend(snapshot(), ModelAvailability())
        assertQuality(r)
        assertTrue(r.requiresDownload)
        assertTrue(r.reasons.any { it.contains("1.015 GB") })
        assertTrue(r.reasons.any { it.contains("INT4") })
    }

    @Test
    fun qualityModelAlreadyInstalledNeedsNoDownload() {
        val r = RecommendationEngine.recommend(snapshot(), ModelAvailability(qualityModelInstalled = true))
        assertQuality(r)
        assertFalse(r.requiresDownload)
    }

    // ---- exact threshold boundaries for 0.6B ---------------------------------------------

    @Test
    fun qualityBoundaryAtExactMinimumsPasses() {
        val r = RecommendationEngine.recommend(
            snapshot(
                totalRamBytes = RecommendationEngine.QUALITY_MIN_TOTAL_RAM_BYTES,
                availableRamBytes = RecommendationEngine.QUALITY_MIN_AVAILABLE_RAM_BYTES,
                availableStorageBytes = RecommendationEngine.QUALITY_MIN_AVAILABLE_STORAGE_BYTES,
                benchmarkScore = RecommendationEngine.QUALITY_MIN_BENCHMARK_FLOPS,
            ),
        )
        assertQuality(r)
    }

    @Test
    fun totalRamOneByteBelowThresholdDowngrades() {
        val r = RecommendationEngine.recommend(
            snapshot(totalRamBytes = RecommendationEngine.QUALITY_MIN_TOTAL_RAM_BYTES - 1),
        )
        assertLight(r)
        assertTrue(r.downgradeReasons.any { it.contains("总内存") && it.contains("6 GiB") })
    }

    @Test
    fun availableRamOneByteBelowThresholdDowngrades() {
        val r = RecommendationEngine.recommend(
            snapshot(availableRamBytes = RecommendationEngine.QUALITY_MIN_AVAILABLE_RAM_BYTES - 1),
        )
        assertLight(r)
        assertTrue(r.downgradeReasons.any { it.contains("可用内存") && it.contains("2 GiB") })
    }

    @Test
    fun availableStorageOneByteBelowThresholdDowngrades() {
        val r = RecommendationEngine.recommend(
            snapshot(availableStorageBytes = RecommendationEngine.QUALITY_MIN_AVAILABLE_STORAGE_BYTES - 1),
        )
        assertLight(r)
        assertTrue(r.downgradeReasons.any { it.contains("可用存储") && it.contains("2.5 GiB") })
    }

    @Test
    fun lowBenchmarkVetoesQualityButMissingBenchmarkDoesNot() {
        val noScore = RecommendationEngine.recommend(snapshot(benchmarkScore = null))
        assertQuality(noScore)
        val slow = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB, benchmarkScore = RecommendationEngine.QUALITY_MIN_BENCHMARK_FLOPS - 1.0),
        )
        assertLight(slow)
        assertTrue(slow.downgradeReasons.any { it.contains("GFLOP/s") })
    }

    @Test
    fun thirtyTwoBitAbiIsNeverEligible() {
        val r = RecommendationEngine.recommend(snapshot(abis = listOf("armeabi-v7a", "armeabi"), is64Bit = false))
        assertFalse(r.eligible)
        assertNull(r.recommendedModel)
        assertTrue(r.unavailableReasons.any { it.contains("64 位 ABI") })
        // Even 0.1B is refused.
        assertTrue(RecommendationEngine.lightBlockers(snapshot(abis = listOf("armeabi-v7a"), is64Bit = false)).isNotEmpty())
    }

    @Test
    fun unsupportedAbiIsNotEligibleEvenWhen64BitFlagSet() {
        val r = RecommendationEngine.recommend(snapshot(abis = listOf("riscv64"), is64Bit = true))
        assertFalse(r.eligible)
        assertNull(r.recommendedModel)
    }

    @Test
    fun x8664IsAccepted() {
        val r = RecommendationEngine.recommend(snapshot(abis = listOf("x86_64"), is64Bit = true))
        assertQuality(r)
    }

    @Test
    fun qualityUnavailableOfflineWithTinyStorageLeadsToNoRecommendation() {
        val r = RecommendationEngine.recommend(
            snapshot(abis = listOf("armeabi-v7a"), is64Bit = false, availableStorageBytes = 100L),
            ModelAvailability(lightModelAvailable = false, qualityModelInstalled = false, qualityDownloadAvailable = false),
        )
        assertFalse(r.eligible)
        assertNull(r.recommendedModel)
        assertNull(r.quantization)
        assertNull(r.estimatedDownloadBytes)
        assertNull(r.estimatedInstalledBytes)
        assertNull(r.estimatedPeakRamBytes)
        assertTrue(r.unavailableReasons.size >= 3)
        assertTrue(r.reasons.isEmpty())
    }

    @Test
    fun lightBlockedWhenTotalRamBelow2GiB() {
        val r = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 2L * RecommendationEngine.GIB - 1, availableRamBytes = 1L * RecommendationEngine.GIB),
        )
        assertFalse(r.eligible)
        assertNull(r.recommendedModel)
        assertTrue(r.unavailableReasons.any { it.contains("2 GiB") })
    }

    @Test
    fun lightBlockedWhenAvailableStorageBelow1Point5GiB() {
        val r = RecommendationEngine.recommend(
            snapshot(availableStorageBytes = RecommendationEngine.LIGHT_MIN_AVAILABLE_STORAGE_BYTES - 1),
        )
        assertFalse(r.eligible)
        assertNull(r.recommendedModel)
        assertTrue(r.unavailableReasons.any { it.contains("1.5 GiB") })
    }

    @Test
    fun lightBoundaryPassesAndReportsQualityReasons() {
        val r = RecommendationEngine.recommend(
            snapshot(
                totalRamBytes = RecommendationEngine.LIGHT_MIN_TOTAL_RAM_BYTES,
                availableRamBytes = RecommendationEngine.LIGHT_MIN_AVAILABLE_RAM_BYTES,
                availableStorageBytes = RecommendationEngine.LIGHT_MIN_AVAILABLE_STORAGE_BYTES,
            ),
        )
        assertLight(r)
        assertTrue(r.downgradeReasons.isNotEmpty())
    }

    @Test
    fun lightInstalledNeedsNoDownload() {
        val r = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB),
            ModelAvailability(lightModelInstalled = true),
        )
        assertLight(r, requiresDownload = false)
        assertFalse(r.requiresDownload)
    }

    @Test
    fun lightUnavailableFallsBackToQualityOrNothing() {
        val onStrong = RecommendationEngine.recommend(snapshot(), ModelAvailability(lightModelAvailable = false))
        assertQuality(onStrong)
        val onWeak = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB),
            ModelAvailability(lightModelAvailable = false),
        )
        assertFalse(onWeak.eligible)
        assertNull(onWeak.recommendedModel)
        assertTrue(onWeak.unavailableReasons.any { it.contains("0.1B") })
    }

    @Test
    fun qualityUnavailableOfflineDowngradesToLightWithReason() {
        val r = RecommendationEngine.recommend(
            snapshot(),
            ModelAvailability(qualityModelInstalled = false, qualityDownloadAvailable = false),
        )
        assertLight(r)
        assertTrue(r.downgradeReasons.any { it.contains("无法下载") })
    }

    @Test
    fun estimatesAlwaysCarryUncalibratedLabel() {
        val quality = RecommendationEngine.recommend(snapshot())
        val light = RecommendationEngine.recommend(snapshot(totalRamBytes = 3L * RecommendationEngine.GIB, benchmarkScore = 6.0e9))
        for (r in listOf(quality, light)) {
            assertNotNull(r.estimatedSpeedText)
            assertTrue(r.estimatedSpeedText.contains("预计"))
            assertTrue(r.estimatedSpeedText.contains("未在真机校准"))
            assertTrue(r.estimatedRtfLabel.contains("预计 RTF"))
            assertTrue(r.estimatedRtfLabel.contains("未在真机校准"))
            assertTrue(r.estimatedMemoryText.contains("预计"))
            assertFalse(r.estimatedRtfLabel.contains("实测"))
        }
        // PC reference only appears for 0.1B, clearly marked as PC.
        assertTrue(light.estimatedSpeedText.contains("PC 8 线程参考"))
        assertFalse(quality.estimatedSpeedText.contains("实测"))
    }

    @Test
    fun speedTierUsesCoresAndOptionalBenchmark() {
        val slow = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB, cpuCores = 2),
        )
        assertTrue(slow.estimatedSpeedText.contains("仅 2 核"))
        val many = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB, cpuCores = 8, benchmarkScore = 12.0e9),
        )
        assertTrue(many.estimatedSpeedText.contains("预计较流畅"))
        assertTrue(many.estimatedSpeedText.contains("非推理"))
        val weakEight = RecommendationEngine.recommend(
            snapshot(totalRamBytes = 3L * RecommendationEngine.GIB, cpuCores = 8, benchmarkScore = RecommendationEngine.FAST_TIER_MIN_BENCHMARK_FLOPS - 1.0),
        )
        assertFalse(weakEight.estimatedSpeedText.contains("预计较流畅"))
    }

    @Test
    fun recommendationIsDeterministicAndPure() {
        val s = snapshot()
        val a = RecommendationEngine.recommend(s)
        val b = RecommendationEngine.recommend(s)
        assertEquals(a, b)
        assertNull(s.benchmarkScore)
    }
}

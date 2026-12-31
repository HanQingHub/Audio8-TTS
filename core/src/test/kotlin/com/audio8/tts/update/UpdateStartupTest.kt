package com.audio8.tts.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateStartupTest {
    private fun pending(version: String) = PendingUpdate(
        version = version,
        apkName = "Audio8-TTS-$version.apk",
        apkUrl = "https://github.com/HanQingHub/Audio8-TTS/releases/download/v$version/Audio8-TTS-$version.apk",
        sizeBytes = 100L,
        sha256 = "a".repeat(64),
    )

    @Test
    fun nothingPendingWhenNoMetadata() {
        assertEquals(UpdateStartupCheck.NothingPending, UpdateStartup.evaluate("1.1.0", null) { true })
    }

    @Test
    fun pendingNewerAndIntactIsReady() {
        val verdict = UpdateStartup.evaluate("1.1.0", pending("1.2.0")) { true }
        assertTrue(verdict is UpdateStartupCheck.PendingReady)
        assertEquals("1.2.0", (verdict as UpdateStartupCheck.PendingReady).release.version)
    }

    @Test
    fun pendingCorruptIsClearedAsCorrupt() {
        val verdict = UpdateStartup.evaluate("1.1.0", pending("1.2.0")) { false }
        assertEquals(UpdateStartupCheck.Cleared(UpdateStartupCheck.ClearReason.CORRUPT), verdict)
    }

    @Test
    fun pendingAlreadyInstalledIsCleared() {
        val same = UpdateStartup.evaluate("1.2.0", pending("1.2.0")) { true }
        assertEquals(UpdateStartupCheck.Cleared(UpdateStartupCheck.ClearReason.ALREADY_INSTALLED), same)
        val newerBuild = UpdateStartup.evaluate("1.3.0", pending("1.2.0")) { true }
        assertEquals(UpdateStartupCheck.Cleared(UpdateStartupCheck.ClearReason.ALREADY_INSTALLED), newerBuild)
    }
}

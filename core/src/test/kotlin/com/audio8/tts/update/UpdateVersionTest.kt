package com.audio8.tts.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateVersionTest {
    @Test
    fun normalizesLeadingVAndKeepsSuffixes() {
        assertEquals("1.2.3", UpdateVersion.normalizeTag("v1.2.3"))
        assertEquals("1.2.3", UpdateVersion.normalizeTag("V1.2.3"))
        assertEquals("1.2.3", UpdateVersion.normalizeTag(" 1.2.3 "))
        assertEquals("2.0", UpdateVersion.normalizeTag("v2.0"))
        assertEquals("1.2.0-rc.1", UpdateVersion.normalizeTag("v1.2.0-rc.1"))
        assertEquals("1.2.0+build.7", UpdateVersion.normalizeTag("1.2.0+build.7"))
    }

    @Test
    fun rejectsNonVersionTags() {
        assertNull(UpdateVersion.normalizeTag(null))
        assertNull(UpdateVersion.normalizeTag(""))
        assertNull(UpdateVersion.normalizeTag("latest"))
        assertNull(UpdateVersion.normalizeTag("v"))
        assertNull(UpdateVersion.normalizeTag("nightly-2026"))
        assertNull(UpdateVersion.normalizeTag("1.2.0-"))
        assertNull(UpdateVersion.normalizeTag("1.2.0-rc..1"))
    }

    @Test
    fun comparesNumericSegmentsNumerically() {
        assertTrue(UpdateVersion.isNewer("1.10.0", "1.9.0"))
        assertTrue(UpdateVersion.isNewer("1.2.0", "1.1.9"))
        assertTrue(UpdateVersion.isNewer("2", "1.9.9"))
        assertTrue(UpdateVersion.isNewer("1.2.0.1", "1.2.0"))
        assertFalse(UpdateVersion.isNewer("1.2.0", "1.2.0"))
        assertFalse(UpdateVersion.isNewer("1.1.0", "1.1.0"))
        assertFalse(UpdateVersion.isNewer("1.1.0", "1.2.0"))
        // Missing numeric parts count as zero.
        assertEquals(0, UpdateVersion.compare("1.2", "1.2.0"))
        assertEquals(0, UpdateVersion.compare("v1.2.0", "1.2.0"))
    }

    @Test
    fun prereleaseSortsBelowReleaseAndOrdersIdentifiers() {
        assertTrue(UpdateVersion.compare("1.2.0", "1.2.0-rc.1") > 0)
        assertTrue(UpdateVersion.compare("1.2.0-rc.10", "1.2.0-rc.2") > 0)
        assertTrue(UpdateVersion.compare("1.2.0-beta.2", "1.2.0-beta.1") > 0)
        assertTrue(UpdateVersion.compare("1.2.0-beta", "1.2.0-alpha") > 0)
        assertTrue(UpdateVersion.compare("1.2.0-1", "1.2.0-alpha") < 0)
        assertTrue(UpdateVersion.compare("1.2.0-alpha.1", "1.2.0-alpha") > 0)
        assertFalse(UpdateVersion.isNewer("1.2.0-rc.1", "1.2.0"))
        assertTrue(UpdateVersion.isNewer("1.2.0-rc.1", "1.1.9"))
    }

    @Test
    fun buildMetadataIsIgnored() {
        assertEquals(0, UpdateVersion.compare("1.2.0+abc", "1.2.0+xyz"))
        assertEquals(0, UpdateVersion.compare("1.2.0+abc", "1.2.0"))
        assertFalse(UpdateVersion.isNewer("1.2.0+newer", "1.2.0"))
    }

    @Test
    fun invalidVersionsSortBelowValidOnes() {
        assertTrue(UpdateVersion.isNewer("0.0.1", "dev-build"))
        assertFalse(UpdateVersion.isNewer("dev-build", "1.1.0"))
        assertEquals(0, UpdateVersion.compare("dev", "dev"))
    }

    @Test
    fun policyParsesLenientlyWithAskDefault() {
        assertEquals(UpdatePolicy.ASK, UpdatePolicy.parse(null))
        assertEquals(UpdatePolicy.ASK, UpdatePolicy.parse("unknown"))
        assertEquals(UpdatePolicy.AUTO, UpdatePolicy.parse("auto"))
        assertEquals(UpdatePolicy.OFF, UpdatePolicy.parse(" OFF "))
        assertEquals(UpdatePolicy.ASK, UpdatePolicy.parse("ask"))
    }
}

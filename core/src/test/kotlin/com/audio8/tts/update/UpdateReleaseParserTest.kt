package com.audio8.tts.update

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UpdateReleaseParserTest {
    @Test
    fun parsesGitHubLatestReleasePayload() {
        val release = UpdateReleaseParser.parseGitHubRelease(Fixtures.releaseJson())
        assertEquals("1.2.0", release.version)
        assertEquals("Audio8-TTS-1.2.0.apk", release.apkName)
        assertEquals(
            "https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/Audio8-TTS-1.2.0.apk",
            release.apkUrl,
        )
        assertEquals(73_762_029L, release.sizeBytes)
        assertEquals("a".repeat(64), release.sha256)
        assertEquals("2026-12-31T14:20:10Z", release.publishedAt)
        assertTrue(release.notes!!.contains("修复问题"))
    }

    @Test
    fun picksApkAssetAmongOtherAssets() {
        val json = Fixtures.releaseJson(
            extraAssets = listOf(
                """{"name":"latest.json","size":100,"browser_download_url":"https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/latest.json"}""",
                """{"name":"Audio8-TTS-1.2.0.apk.sha256","size":64,"browser_download_url":"https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/Audio8-TTS-1.2.0.apk.sha256"}""",
            ),
        )
        assertEquals("Audio8-TTS-1.2.0.apk", UpdateReleaseParser.parseGitHubRelease(json).apkName)
    }

    @Test
    fun missingApkAssetFails() {
        val json = """{"tag_name":"v1.2.0","assets":[{"name":"notes.txt","size":10,"browser_download_url":"https://github.com/x/y/releases/download/v1.2.0/notes.txt"}]}"""
        try {
            UpdateReleaseParser.parseGitHubRelease(json)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("APK"))
        }
    }

    @Test
    fun missingOrMalformedDigestYieldsNullSha() {
        val noDigest = Fixtures.releaseJson(digest = null)
        assertNull(UpdateReleaseParser.parseGitHubRelease(noDigest).sha256)
        val badDigest = Fixtures.releaseJson(digest = "sha256:nothex")
        assertNull(UpdateReleaseParser.parseGitHubRelease(badDigest).sha256)
        val md5Digest = Fixtures.releaseJson(digest = "md5:" + "a".repeat(32))
        assertNull(UpdateReleaseParser.parseGitHubRelease(md5Digest).sha256)
    }

    @Test
    fun rejectsUnsafeFileNameAndInsecureUrlAndBadTag() {
        assertFailsWith<UpdateException>("文件名") {
            UpdateReleaseParser.parseGitHubRelease(Fixtures.releaseJson(apkName = "../evil.apk"))
        }
        assertFailsWith<UpdateException>("下载地址") {
            UpdateReleaseParser.parseGitHubRelease(Fixtures.releaseJson(apkUrl = "http://example.com/a.apk"))
        }
        assertFailsWith<UpdateException>("标签") {
            UpdateReleaseParser.parseGitHubRelease(Fixtures.releaseJson(tag = "latest"))
        }
        assertFailsWith<UpdateException>("解析失败") {
            UpdateReleaseParser.parseGitHubRelease("<html>not json</html>")
        }
        assertFailsWith<UpdateException>("解析失败") {
            UpdateReleaseParser.parseGitHubRelease("[]")
        }
    }

    @Test
    fun parsesApiErrorMessage() {
        assertEquals("API rate limit exceeded", UpdateReleaseParser.parseApiError("""{"message":"API rate limit exceeded","documentation_url":"x"}"""))
        assertNull(UpdateReleaseParser.parseApiError("not json"))
        assertNull(UpdateReleaseParser.parseApiError("{}"))
    }

    @Test
    fun acceptsPrereleaseTagAndOmitsEmptyNotes() {
        val json = """{"tag_name":"v2.0.0-rc.1","body":"   ","assets":[{"name":"app.apk","browser_download_url":"https://github.com/a/b/releases/download/v2.0.0-rc.1/app.apk"}]}"""
        val release = UpdateReleaseParser.parseGitHubRelease(json)
        assertEquals("2.0.0-rc.1", release.version)
        assertNull(release.notes)
        assertNull(release.sizeBytes)
        assertNull(release.sha256)
    }

    private inline fun <reified T : Throwable> assertFailsWith(fragment: String, block: () -> Unit) {
        try {
            block()
            fail("expected ${T::class.simpleName}")
        } catch (e: Throwable) {
            if (e !is T) throw e
            assertTrue("message '${e.message}' should contain '$fragment'", e.message.orEmpty().contains(fragment))
        }
    }
}

class UpdateCheckerTest {
    private val current = "1.1.0"

    @Test
    fun newerReleaseIsAvailableAndRequestIsWellFormed() {
        val transport = FakeTransport { _, _ -> FakeTransport.json(Fixtures.releaseJson(tag = "v1.2.0")) }
        val result = UpdateChecker(transport).fetchLatest(current)
        assertTrue(result is UpdateCheckResult.Available)
        val release = (result as UpdateCheckResult.Available).release
        assertEquals("1.2.0", release.version)

        val request = transport.requests.single()
        assertEquals("https://api.github.com/repos/HanQingHub/Audio8-TTS/releases/latest", request.url)
        assertEquals("application/vnd.github+json", request.headers["Accept"])
        assertEquals("2022-11-28", request.headers["X-GitHub-Api-Version"])
        assertEquals(UpdateChecker.DEFAULT_USER_AGENT, request.headers["User-Agent"])
    }

    @Test
    fun sameOrOlderReleaseIsUpToDate() {
        val same = UpdateChecker(FakeTransport { _, _ -> FakeTransport.json(Fixtures.releaseJson(tag = "v1.1.0")) }).fetchLatest(current)
        assertEquals(UpdateCheckResult.UpToDate, same)
        val older = UpdateChecker(FakeTransport { _, _ -> FakeTransport.json(Fixtures.releaseJson(tag = "v1.0.0")) }).fetchLatest(current)
        assertEquals(UpdateCheckResult.UpToDate, older)
        val prerelease = UpdateChecker(FakeTransport { _, _ -> FakeTransport.json(Fixtures.releaseJson(tag = "v1.1.0-rc.1")) }).fetchLatest(current)
        assertEquals(UpdateCheckResult.UpToDate, prerelease)
    }

    @Test
    fun customRepoAndApiBaseAreUsed() {
        val transport = FakeTransport { _, _ -> FakeTransport.json(Fixtures.releaseJson(tag = "v9.0.0")) }
        UpdateChecker(transport, repo = "someone/fork", apiBase = "https://mirror.example.test/").fetchLatest(current)
        assertEquals("https://mirror.example.test/repos/someone/fork/releases/latest", transport.requests.single().url)
    }

    @Test
    fun httpErrorsMapToReadableMessages() {
        assertError("404", FakeTransport { _, _ -> FakeTransport.json("""{"message":"Not Found"}""", code = 404) })
        val rate = assertError(
            "403",
            FakeTransport { _, _ -> FakeTransport.json("""{"message":"API rate limit exceeded for 1.2.3.4."}""", code = 403) },
        )
        assertTrue(rate.contains("rate limit"))
        assertError("HTTP 500", FakeTransport { _, _ -> FakeTransport.json("boom", code = 500) })
    }

    @Test
    fun networkFailureIsWrapped() {
        val transport = FakeTransport { _, _ -> throw IOException("connection reset") }
        val message = assertError("无法连接", transport)
        assertTrue(message.contains("connection reset"))
    }

    private fun assertError(fragment: String, transport: FakeTransport): String {
        val checker = UpdateChecker(transport)
        try {
            checker.fetchLatest(current)
            throw AssertionError("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue("message '${e.message}' should contain '$fragment'", e.message.orEmpty().contains(fragment))
            return e.message.orEmpty()
        }
    }
}

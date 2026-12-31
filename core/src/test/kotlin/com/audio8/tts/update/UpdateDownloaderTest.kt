package com.audio8.tts.update

import com.audio8.tts.download.HttpTransportResponse
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UpdateDownloaderTest {
    private fun tempDir(): File = Files.createTempDirectory("audio8-update-test").toFile().also { it.deleteOnExit() }

    private fun pattern(size: Int): ByteArray = ByteArray(size) { ((it * 31 + 7) % 251).toByte() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun release(
        bytes: ByteArray,
        sha: String? = sha256(bytes),
        size: Long? = bytes.size.toLong(),
    ) = UpdateRelease(
        version = "1.2.0",
        notes = "notes",
        publishedAt = "2026-12-31T14:20:10Z",
        apkName = "Audio8-TTS-1.2.0.apk",
        apkUrl = "https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/Audio8-TTS-1.2.0.apk",
        sizeBytes = size,
        sha256 = sha,
    )

    @Test
    fun freshDownloadVerifiesDigestAndReusesVerifiedFileWithoutNetwork() {
        val dir = tempDir()
        val bytes = pattern(200_000)
        val rel = release(bytes)
        var requests = 0
        val transport = FakeTransport { _, _ ->
            requests++
            FakeTransport.respond(200, bytes)
        }
        val downloader = UpdateDownloader(transport, dir)
        val progress = mutableListOf<Pair<Long, Long?>>()

        val file = downloader.download(rel) { d, t -> progress.add(d to t) }

        assertEquals(File(dir, rel.apkName), file)
        assertTrue(file.readBytes().contentEquals(bytes))
        assertEquals(1, requests)
        assertTrue(progress.isNotEmpty())
        assertEquals(bytes.size.toLong(), progress.last().first)
        assertEquals(bytes.size.toLong(), progress.last().second)
        val rangeHeaders = transport.requests.single().headers["Range"]
        assertNull(rangeHeaders)

        // Second call must trust the verified package and not touch the network.
        val again = downloader.download(rel)
        assertEquals(file, again)
        assertEquals(1, requests)
    }

    @Test
    fun partialFileIsResumedWithRangeAndAppended() {
        val dir = tempDir()
        val full = pattern(1000)
        val rel = release(full)
        val downloader = UpdateDownloader(
            FakeTransport { _, headers ->
                assertEquals("bytes=400-", headers["Range"])
                FakeTransport.respond(
                    code = 206,
                    bytes = full.copyOfRange(400, full.size),
                    contentRange = "bytes 400-999/1000",
                    lengthOverride = 600,
                )
            },
            dir,
        )
        downloader.partFile(rel).writeBytes(full.copyOfRange(0, 400))

        val progress = mutableListOf<Pair<Long, Long?>>()
        val file = downloader.download(rel) { d, t -> progress.add(d to t) }

        assertTrue(file.readBytes().contentEquals(full))
        assertFalse(downloader.partFile(rel).exists())
        assertEquals(400L to 1000L, progress.first())
        assertEquals(1000L to 1000L, progress.last())
    }

    @Test
    fun serverIgnoringRangeRestartsFromZero() {
        val dir = tempDir()
        val full = pattern(1000)
        val rel = release(full)
        val observed = mutableListOf<String?>()
        val downloader = UpdateDownloader(
            FakeTransport { _, headers ->
                observed.add(headers["Range"])
                FakeTransport.respond(200, full)
            },
            dir,
        )
        // Stale partial bytes that would corrupt an append.
        downloader.partFile(rel).writeBytes(ByteArray(400) { 0x7f })

        val file = downloader.download(rel)

        assertEquals(listOf<String?>("bytes=400-"), observed)
        assertTrue(file.readBytes().contentEquals(full))
    }

    @Test
    fun shaMismatchDeletesPackageAndThrows() {
        val dir = tempDir()
        val bytes = pattern(4096)
        val rel = release(bytes, sha = "0".repeat(64))
        val downloader = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(200, bytes) }, dir)
        try {
            downloader.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("SHA-256"))
        }
        assertFalse(downloader.apkFile(rel).exists())
        assertFalse(downloader.partFile(rel).exists())
    }

    @Test
    fun sizeMismatchKeepsPartialForResume() {
        val dir = tempDir()
        val bytes = pattern(1000)
        val rel = release(bytes, sha = null, size = 2000L)
        val downloader = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(200, bytes) }, dir)
        try {
            downloader.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("大小不匹配"))
        }
        assertFalse(downloader.apkFile(rel).exists())
        assertEquals(1000L, downloader.partFile(rel).length())
    }

    @Test
    fun cancelMidwayThrowsAndKeepsPartialUntilCleanup() {
        val dir = tempDir()
        val bytes = pattern(600_000)
        val rel = release(bytes)
        var cancelled = false
        val downloader = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(200, bytes) }, dir)
        try {
            downloader.download(rel, isCancelled = { cancelled }) { downloaded, _ ->
                if (downloaded > 0) cancelled = true
            }
            fail("expected cancellation")
        } catch (e: UpdateCancelledException) {
            // expected
        }
        val part = downloader.partFile(rel)
        assertTrue(part.exists())
        assertTrue("partial length ${part.length()}", part.length() in 1 until bytes.size.toLong())
        assertFalse(downloader.apkFile(rel).exists())

        downloader.deletePartial(rel)
        assertFalse(part.exists())
    }

    @Test
    fun httpErrorAndUnexpectedRangeFailCleanly() {
        val dir = tempDir()
        val bytes = pattern(100)
        val rel = release(bytes)
        val notFound = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(404, ByteArray(0)) }, dir)
        try {
            notFound.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("HTTP 404"))
        }

        val dir2 = tempDir()
        val mismatch = UpdateDownloader(
            FakeTransport { _, _ ->
                FakeTransport.respond(206, bytes.copyOfRange(10, 100), contentRange = "bytes 10-99/100")
            },
            dir2,
        )
        mismatch.partFile(rel).writeBytes(bytes.copyOfRange(0, 50))
        try {
            mismatch.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("续传"))
        }
        assertFalse(mismatch.partFile(rel).exists())
    }

    @Test
    fun transportFailureIsWrapped() {
        val dir = tempDir()
        val rel = release(pattern(10))
        val downloader = UpdateDownloader(FakeTransport { _, _ -> throw java.io.IOException("dns failure") }, dir)
        try {
            downloader.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("无法下载更新包"))
            assertTrue(e.message!!.contains("dns failure"))
        }
    }

    @Test
    fun verifyFileChecksPresenceSizeAndDigest() {
        val dir = tempDir()
        val bytes = pattern(512)
        val rel = release(bytes)
        val downloader = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(200, bytes) }, dir)
        val file = File(dir, "sample.apk").apply { writeBytes(bytes) }

        assertTrue(downloader.verifyFile(file, rel))
        assertTrue(downloader.verifyFile(file, bytes.size.toLong(), sha256(bytes)))
        assertFalse(downloader.verifyFile(file, bytes.size.toLong() + 1, sha256(bytes)))
        assertFalse(downloader.verifyFile(file, bytes.size.toLong(), "f".repeat(64)))
        assertFalse(downloader.verifyFile(File(dir, "missing.apk"), bytes.size.toLong(), sha256(bytes)))
        assertFalse(downloader.verifyFile(file, null, "f".repeat(64)))
    }

    @Test
    fun cleanupRemovesPackageAndPartial() {
        val dir = tempDir()
        val rel = release(pattern(32))
        val downloader = UpdateDownloader(FakeTransport { _, _ -> FakeTransport.respond(500, ByteArray(0)) }, dir)
        downloader.apkFile(rel).writeBytes(ByteArray(4))
        downloader.partFile(rel).writeBytes(ByteArray(4))
        downloader.cleanup(rel)
        assertFalse(downloader.apkFile(rel).exists())
        assertFalse(downloader.partFile(rel).exists())
    }

    @Test
    fun abortHandleClosesAttachedAndLateAttachedResponses() {
        var closes = 0
        fun response(stream: InputStream) = HttpTransportResponse(
            code = 200,
            contentLength = 10,
            contentRange = null,
            finalUrl = "https://example.test/a.apk",
            stream = stream,
            closer = { closes++ },
        )
        val handle = UpdateDownloadHandle()
        handle.attach(response(InputStream.nullInputStream()))
        assertFalse(handle.isAborted)
        handle.abort()
        assertTrue(handle.isAborted)
        assertEquals(1, closes)
        // Responses attached after abort() are closed immediately by attach().
        handle.attach(response(InputStream.nullInputStream()))
        assertEquals(2, closes)
        handle.detach(response(InputStream.nullInputStream()))
    }

    @Test
    fun readFailureIsCancellationWhenAbortedOtherwiseWrapped() {
        val dir = tempDir()
        val rel = release(pattern(10))
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("socket closed")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("socket closed")
        }
        fun transport() = FakeTransport { _, _ ->
            HttpTransportResponse(200, 10, null, "https://example.test/a.apk", failing, closer = {})
        }
        val plain = UpdateDownloader(transport(), tempDir())
        try {
            plain.download(rel)
            fail("expected UpdateException")
        } catch (e: UpdateException) {
            assertTrue(e.message!!.contains("下载更新包中断"))
        }
        val cancelled = UpdateDownloader(transport(), dir)
        try {
            cancelled.download(rel, isCancelled = { true })
            fail("expected cancellation")
        } catch (e: UpdateCancelledException) {
            // expected
        }
    }
}

class PendingUpdateStoreTest {
    @Test
    fun roundTripsAndClearsPendingMetadata() {
        val dir = Files.createTempDirectory("audio8-pending-test").toFile()
        val store = PendingUpdateStore(File(dir, "pending.json"))
        assertNull(store.load())

        val pending = PendingUpdate(
            version = "1.2.0",
            notes = "## 更新\n- 修复",
            publishedAt = "2026-12-31T14:20:10Z",
            apkName = "Audio8-TTS-1.2.0.apk",
            apkUrl = "https://github.com/HanQingHub/Audio8-TTS/releases/download/v1.2.0/Audio8-TTS-1.2.0.apk",
            sizeBytes = 123L,
            sha256 = "a".repeat(64),
        )
        store.save(pending)
        assertTrue(store.file().isFile)
        assertEquals(pending, store.load())
        assertEquals("1.2.0", store.load()!!.toRelease().version)

        store.clear()
        assertFalse(store.file().exists())
        assertNull(store.load())
    }

    @Test
    fun corruptMetadataReadsAsNull() {
        val dir = Files.createTempDirectory("audio8-pending-test").toFile()
        val store = PendingUpdateStore(File(dir, "pending.json"))
        store.file().writeText("{not valid json")
        assertNull(store.load())
    }
}

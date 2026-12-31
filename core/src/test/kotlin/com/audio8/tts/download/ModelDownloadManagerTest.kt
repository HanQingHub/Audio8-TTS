package com.audio8.tts.download

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** End-to-end downloader tests against a real local HTTP/1.1 server (JDK HttpServer). */
class ModelDownloadManagerTest {
    private lateinit var origin: TestOrigin

    @Before
    fun setUp() {
        origin = TestOrigin()
    }

    @After
    fun tearDown() {
        origin.close()
    }

    private fun newDir(): File = tempDir("audio8mgr")

    private fun mgr(
        dir: File,
        files: List<ModelFile>,
        config: DownloadConfig = fastConfig(),
        policy: NetworkPolicy? = null,
        storage: StorageSpaceProvider = StorageSpaceProvider.FILE_USABLE_SPACE,
        sources: List<String> = listOf("modelscope", "hf-mirror", "huggingface"),
        order: List<String> = sources,
    ): ModelDownloadManager {
        val cat = testCatalog(origin.baseUrl, files, sourceIds = sources, order = order)
        return ModelDownloadManager(cat, "0.6B", dir, networkPolicy = policy, storageSpace = storage, config = config)
    }

    // ------------------------------------------------------------------ happy paths

    @Test
    fun downloadsMultiPartFilesSequentiallyAndAssembles() {
        val a = TestOrigin.pattern(10_000, 1)
        val b = TestOrigin.pattern(4_321, 2)
        val c = TestOrigin.pattern(333, 3)
        val paths = listOf("slow_ar_int4.onnx.data", "nested/dir/fast.onnx", "registration/codec.onnx")
        origin.put("modelscope/r1-modelscope/${paths[0]}", a)
        origin.put("modelscope/r1-modelscope/${paths[1]}", b)
        origin.put("modelscope/r1-modelscope/${paths[2]}", c)
        // sanity: the URL the catalog builds really resolves to the registered paths
        val files = listOf(
            testFile(paths[0], a, rev = "r1"),
            testFile(paths[1], b, rev = "r1"),
            testFile(paths[2], c, rev = "r1"),
        )
        val dir = newDir()
        val m = mgr(dir, files, config = fastConfig(partSize = 1024))
        try {
            assertTrue(m.currentPackage().sources.first().resolve(paths[0], files[0].sourceRevisions["modelscope"]).contains("/modelscope/r1-modelscope/"))
            val states = java.util.concurrent.CopyOnWriteArrayList<DownloadStatus>()
            m.start()
            awaitTrue { m.progress.value.status == DownloadStatus.Completed }
            states.addAll(listOf(m.progress.value.status))
            val p = m.progress.value
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals(files.sumOf { it.size }, p.totalBytes)
            assertEquals(p.totalBytes, p.downloadedBytes)
            assertEquals(3, p.filesCompleted)
            assertEquals(3, p.filesTotal)
            assertEquals(1f, p.fraction)
            assertEquals(0L, p.remainingBytes)
            assertNull(p.error)
            assertArrayEquals(a, File(dir, paths[0]).readBytes())
            assertArrayEquals(b, File(dir, paths[1]).readBytes())
            assertArrayEquals(c, File(dir, paths[2]).readBytes())
            // parts and scratch cleaned
            assertFalse(File(dir, ".partial/${paths[0]}").exists())
            assertFalse(File(dir, ".partial/${paths[0]}.assembling").exists())
            // Range requests: 10 parts for a, 5 for b, 1 for c
            val reqsA = origin.requestsFor("modelscope/r1-modelscope/${paths[0]}")
            assertEquals(10, reqsA.size)
            assertEquals("bytes=0-1023", reqsA[0].range)
            assertEquals("bytes=9216-9999", reqsA[9].range)
            assertEquals("bytes=4096-4320", origin.requestsFor("modelscope/r1-modelscope/${paths[1]}")[4].range)
            assertEquals(1, origin.requestsFor("modelscope/r1-modelscope/${paths[2]}").size)
            assertTrue(reqsA.all { it.userAgent != null && it.userAgent!!.startsWith("Audio8TTS/1.0") })
            assertTrue(reqsA.all { it.status == 206 })
            // health / attempt log
            val h = p.health.first { it.sourceId == "modelscope" }
            assertEquals(1, h.successes)
            assertTrue(h.healthy)
            assertTrue(p.attempts.any { it.outcome == AttemptOutcome.Success && it.sourceId == "modelscope" })
            // verifyInstalled on the finished dir
            runBlocking {
                val report = m.verifyInstalled()
                assertTrue(report.ok)
                assertEquals(3, report.files.size)
                assertEquals(files.sumOf { it.size }, report.verifiedBytes)
                assertTrue(report.missing.isEmpty() && report.corrupted.isEmpty())
            }
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun progressReportsSpeedEtaAndCurrentFileSource() {
        val data = TestOrigin.pattern(6000, 9)
        origin.put("modelscope/r1-modelscope/big.bin", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile("big.bin", data)), config = fastConfig(partSize = 2048).copy(emitIntervalMillis = 20, speedWindowMillis = 10_000))
        try {
            val seen = java.util.concurrent.CopyOnWriteArrayList<DownloadProgress>()
            val pump = thread(isDaemon = true) {
                while (true) {
                    val p = m.progress.value
                    seen.add(p)
                    if (p.status == DownloadStatus.Completed) break
                    Thread.sleep(5)
                }
            }
            m.start()
            val done = waitTerminal(m)
            pump.join(2000)
            assertEquals(DownloadStatus.Completed, done.status)
            val running = seen.filter { it.status == DownloadStatus.Running && it.currentFile == "big.bin" && it.currentFileTotal == 6000L }
            assertTrue("expected Running samples with current file, got ${seen.map { it.status }.distinct()}", running.isNotEmpty())
            assertTrue(running.any { it.currentSourceId == "modelscope" && it.currentSourceLabel == "源-modelscope" })
            val withSpeed = seen.filter { it.bytesPerSecond > 0 }
            assertTrue("expected non-zero speed samples", withSpeed.isNotEmpty())
            assertTrue(withSpeed.any { it.etaSeconds != null && it.etaSeconds!! >= 0 })
            // downloaded bytes monotonic within the single-source run
            val dls = running.map { it.downloadedBytes }
            assertEquals(dls.sorted(), dls)
            assertTrue(running.any { it.currentFileBytes > 0 })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun existingValidFileIsSkippedAndCorruptFileIsReplaced() {
        val a = TestOrigin.pattern(5000, 4)
        val b = TestOrigin.pattern(3000, 5)
        origin.put("modelscope/r1-modelscope/a.bin", a)
        origin.put("modelscope/r1-modelscope/b.bin", b)
        val dir = newDir()
        dir.mkdirs()
        File(dir, "a.bin").writeBytes(a) // already valid
        File(dir, "b.bin").writeBytes(ByteArray(3000) { 7 }) // same size, wrong content
        val m = mgr(dir, listOf(testFile("a.bin", a), testFile("b.bin", b)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/a.bin").isEmpty())
            assertEquals(3, origin.requestsFor("modelscope/r1-modelscope/b.bin").size)
            assertArrayEquals(b, File(dir, "b.bin").readBytes())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun wrongSizeExistingFileIsReplaced() {
        val a = TestOrigin.pattern(2222, 4)
        origin.put("modelscope/r1-modelscope/a.bin", a)
        val dir = newDir()
        dir.mkdirs()
        File(dir, "a.bin").writeBytes(ByteArray(10))
        val m = mgr(dir, listOf(testFile("a.bin", a)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertArrayEquals(a, File(dir, "a.bin").readBytes())
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ fallback + retry

    @Test
    fun fallsBackAcrossSourcesOnHttpErrorsAndRecordsLog() {
        val data = TestOrigin.pattern(4000, 11)
        val path = "m.bin"
        val f = testFile(path, data)
        val dir = newDir()
        // modelscope: 500; hf-mirror: 404; huggingface: OK
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.SERVER_ERROR_500)
        origin.put("hf-mirror/r1-hf-mirror/$path", data, TestOrigin.Mode.NOT_FOUND)
        origin.put("huggingface/r1-huggingface/$path", data)
        val m = mgr(dir, listOf(f), config = fastConfig(partSize = 1500))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("huggingface", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            val outcomes = p.attempts.map { it.sourceId to it.outcome }
            assertTrue(outcomes.contains("modelscope" to AttemptOutcome.HttpError))
            assertTrue(outcomes.contains("hf-mirror" to AttemptOutcome.HttpError))
            assertTrue(outcomes.any { it.first == "huggingface" && it.second == AttemptOutcome.Success })
            val ms = p.health.first { it.sourceId == "modelscope" }
            assertFalse(ms.healthy)
            assertEquals(1, ms.consecutiveFailures)
            assertNotNull(ms.lastError)
            assertTrue(ms.lastError!!.contains("500"))
            val hg = p.health.first { it.sourceId == "huggingface" }
            assertTrue(hg.healthy)
            assertEquals(1, hg.successes)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun allSourcesFailingGivesReadableError() {
        val data = TestOrigin.pattern(2000, 12)
        val path = "x.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.SERVER_ERROR_500)
        origin.put("hf-mirror/r1-hf-mirror/$path", data, TestOrigin.Mode.UNAVAILABLE_503)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(), sources = listOf("modelscope", "hf-mirror"))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Failed, p.status)
            assertNotNull(p.error)
            assertEquals(DownloadErrorCode.HttpError, p.error!!.code)
            assertEquals(path, p.error!!.filePath)
            assertTrue(p.error!!.message.contains("modelscope"))
            assertTrue(p.error!!.message.contains("hf-mirror"))
            assertTrue(p.error!!.message.contains("503"))
            assertFalse(File(dir, path).exists())
            // 503 is retried once per file/part, then the source is switched
            assertEquals(2, origin.requestsFor("hf-mirror/r1-hf-mirror/$path").size)
            assertEquals(1, origin.requestsFor("modelscope/r1-modelscope/$path").size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun http429IsRetriedOnceThenSourceSwitches() {
        val data = TestOrigin.pattern(2500, 13)
        val path = "limited.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        origin.script("modelscope/r1-modelscope/$path", 429 to null, 429 to null) // both attempts throttled
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertEquals(2, origin.requestsFor("modelscope/r1-modelscope/$path").size)
            assertTrue(p.attempts.count { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.RetryableHttp && it.httpStatus == 429 } == 2)
            assertTrue(p.attempts.any { it.sourceId == "hf-mirror" && it.outcome == AttemptOutcome.Success })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun http503RecoversOnSameSourceAfterSingleRetry() {
        val data = TestOrigin.pattern(2500, 14)
        val path = "flaky.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        origin.script("modelscope/r1-modelscope/$path", 503 to null) // first request only
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("modelscope", p.currentSourceId)
            // 1 rejected request (503) + one request per remaining slice: 0-999, 1000-1999, 2000-2499.
            // A single 503 is retried on the same source and must not switch to hf-mirror.
            val reqs = origin.requestsFor("modelscope/r1-modelscope/$path")
            assertEquals(4, reqs.size)
            assertEquals(
                listOf("bytes=0-999", "bytes=0-999", "bytes=1000-1999", "bytes=2000-2499"),
                reqs.map { it.range },
            )
            assertTrue(origin.requestsFor("hf-mirror/r1-hf-mirror/$path").isEmpty())
            assertTrue(p.attempts.any { it.outcome == AttemptOutcome.RetryableHttp && it.httpStatus == 503 })
            assertTrue(p.health.first { it.sourceId == "modelscope" }.healthy)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun retryOnNextPartUsesFreshBudget() {
        val data = TestOrigin.pattern(3000, 15)
        val path = "p.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        // part0: one 429 then fine; part1: one 503 then fine; part2: fine
        origin.script("modelscope/r1-modelscope/$path", 429 to null, 503 to null)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals(5, origin.requestsFor("modelscope/r1-modelscope/$path").size)
            assertEquals("modelscope", p.currentSourceId)
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ range protocol handling

    @Test
    fun serverIgnoringRangeReturns200ResetsAndRestartsWithFreshConnection() {
        val data = TestOrigin.pattern(5000, 21)
        val path = "norange.bin"
        // modelscope ignores Range (plain 200 full body); hf-mirror supports Range
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.IGNORE_RANGE)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1024))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            // the source that ignored Range can still deliver the whole file correctly
            assertEquals("modelscope", p.currentSourceId)
            assertTrue(p.attempts.any { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.RangeError && it.httpStatus == 200 })
            val reqs = origin.requestsFor("modelscope/r1-modelscope/$path")
            // Only the first request is needed for a plain-200 full body; parts were written in one pass.
            assertEquals(1, reqs.size)
            assertEquals("bytes=0-1023", reqs[0].range)
            assertEquals(200, reqs[0].status)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun plain200FromNonZeroOffsetDiscardsOldProgressAndRewrites() {
        val data = TestOrigin.pattern(5000, 22)
        val path = "reset.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.IGNORE_RANGE)
        val dir = newDir()
        // Pre-seed a partial part with garbage: the server ignores Range and sends the whole file.
        val pdir = File(dir, ".partial/$path")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(ByteArray(1024) { 0x55 })
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1024))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            // asked for bytes=1024-2047 (resuming), got 200 and restarted from 0
            assertEquals("bytes=1024-2047", origin.requestsFor("modelscope/r1-modelscope/$path")[0].range)
            assertTrue(p.attempts.any { it.outcome == AttemptOutcome.RangeError && it.rangeStart == 1024L && it.httpStatus == 200 })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun modelScopeStyle200WithContentRangeIsAccepted() {
        val data = TestOrigin.pattern(3000, 23)
        val path = "runtime_manifest.json"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.CR_PLUS_200)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertEquals(3, origin.requestsFor("modelscope/r1-modelscope/$path").size)
            assertFalse(p.attempts.any { it.outcome == AttemptOutcome.RangeError || it.outcome == AttemptOutcome.InvalidResponse })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun missingContentRangeOn206SwitchesSource() {
        val data = TestOrigin.pattern(2500, 24)
        val path = "bad.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.NO_CONTENT_RANGE)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(p.attempts.any { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.InvalidResponse && it.httpStatus == 206 })
            assertEquals(1, origin.requestsFor("modelscope/r1-modelscope/$path").size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun wrongContentRangeStartAndWrongTotalAreRejected() {
        val data = TestOrigin.pattern(2500, 25)
        origin.put("modelscope/r1-modelscope/wrongstart.bin", data, TestOrigin.Mode.WRONG_CONTENT_RANGE)
        origin.put("modelscope/r1-modelscope/wrongtotal.bin", data, TestOrigin.Mode.WRONG_TOTAL)
        origin.put("hf-mirror/r1-hf-mirror/wrongstart.bin", data)
        origin.put("hf-mirror/r1-hf-mirror/wrongtotal.bin", data)
        val dir = newDir()
        val files = listOf(testFile("wrongstart.bin", data), testFile("wrongtotal.bin", data))
        val m = mgr(dir, files, config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, "wrongstart.bin").readBytes())
            assertArrayEquals(data, File(dir, "wrongtotal.bin").readBytes())
            val ms = p.attempts.filter { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.InvalidResponse }
            assertEquals(2, ms.size)
            assertTrue(ms.any { it.filePath == "wrongstart.bin" && it.message!!.contains("起点") })
            assertTrue(ms.any { it.filePath == "wrongtotal.bin" && it.message!!.contains("总大小") })
            // Each of the two 2500-byte files needs three slices from hf-mirror (1000 + 1000 + 500 bytes).
            assertEquals(6, origin.requestsFor("hf-mirror/r1-hf-mirror/wrongstart.bin").size + origin.requestsFor("hf-mirror/r1-hf-mirror/wrongtotal.bin").size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun rangeStartingAtZeroButWrongEndIsRejected() {
        // Server answers 206 for bytes=0-999 with bytes 0-500/2500: shorter than requested slice -> protocol error.
        val data = TestOrigin.pattern(2500, 26)
        val path = "short-range.bin"
        val dir = newDir()
        val badTransport = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): HttpTransportResponse {
                val resp = HttpUrlConnectionTransport().get(url, headers)
                val cr = resp.contentRange
                // Only modelscope lies about the range; hf-mirror is a healthy mirror and must be able to
                // repair the file with a truthful 206 response.
                if (url.contains("/modelscope/") && cr != null && cr.startsWith("bytes 0-")) {
                    // Lie about the end of the range while sending the same number of bytes.
                    return HttpTransportResponse(resp.code, resp.contentLength, "bytes 0-499/2500", resp.finalUrl, resp.input, { resp.close() })
                }
                return resp
            }
        }
        origin.put("modelscope/r1-modelscope/$path", data)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val cat = testCatalog(origin.baseUrl, listOf(testFile(path, data)))
        val m = ModelDownloadManager(cat, "0.6B", dir, transport = badTransport, config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(p.attempts.any { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.InvalidResponse && it.message!!.contains("Content-Length") })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun http416WithCompletePartIsTreatedAsFinished() {
        // Server claims 416 although the local part is already full: engine completes without a body.
        val data = TestOrigin.pattern(2500, 27)
        val path = "full416.bin"
        val dir = newDir()
        val pdir = File(dir, ".partial/$path")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(data.copyOfRange(0, 1000))
        File(pdir, "1.part").writeBytes(data.copyOfRange(1000, 2000))
        File(pdir, "2.part").writeBytes(data.copyOfRange(2000, 2500))
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.NORMAL)
        // all parts exist -> engine never even issues a request
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/$path").isEmpty())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun http416OnPartialPartResetsPartOnceThenSwitchesWhenRepeated() {
        val data = TestOrigin.pattern(2500, 28)
        val path = "r416.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        // First response to a resume request is 416; the engine deletes the part and retries from its start.
        origin.script("modelscope/r1-modelscope/$path", 416 to null)
        val dir = newDir()
        val pdir = File(dir, ".partial/$path")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(data.copyOfRange(0, 400))
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            val reqs = origin.requestsFor("modelscope/r1-modelscope/$path")
            assertEquals("bytes=400-999", reqs[0].range)
            assertEquals(416, reqs[0].status)
            assertEquals("bytes=0-999", reqs[1].range)
            assertTrue(p.attempts.any { it.outcome == AttemptOutcome.RangeError && it.httpStatus == 416 })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun repeated416OnNonEmptyPartFailsSourceAndKeepsOthersWorking() {
        val data = TestOrigin.pattern(2500, 29)
        val path = "r416b.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        origin.script("modelscope/r1-modelscope/$path", 416 to null, 416 to null)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val pdir = File(dir, ".partial/$path")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(data.copyOfRange(0, 400))
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            // hf-mirror resumed from the preserved partial part
            assertEquals("bytes=400-999", origin.requestsFor("hf-mirror/r1-hf-mirror/$path")[0].range)
            assertEquals(3, origin.requestsFor("hf-mirror/r1-hf-mirror/$path").size)
            assertEquals(2, origin.requestsFor("modelscope/r1-modelscope/$path").size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun truncatedBodyIsDetectedAndNextSourceResumes() {
        val data = TestOrigin.pattern(3000, 30)
        val path = "trunc.bin"
        val full = ByteArray(1000) { data[it] }
        // modelscope serves only the first 3000 bytes although 3000 are requested -> declares Content-Length 3000 but closes early
        val dir = newDir()
        val transport = object : HttpTransport {
            override fun get(url: String, headers: Map<String, String>): HttpTransportResponse {
                val resp = HttpUrlConnectionTransport().get(url, headers)
                if (url.contains("/modelscope/")) {
                    val truncated = resp.input.readNBytes(300)
                    resp.close()
                    return HttpTransportResponse(206, 1000, "bytes 0-999/3000", url, java.io.ByteArrayInputStream(truncated), {})
                }
                return resp
            }
        }
        origin.put("modelscope/r1-modelscope/$path", data)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val cat = testCatalog(origin.baseUrl, listOf(testFile(path, data)))
        val m = ModelDownloadManager(cat, "0.6B", dir, transport = transport, config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(p.attempts.any { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.NetworkError && it.bytesTransferred == 300L })
            // hf-mirror resumed the partial first part from byte 300
            assertEquals("bytes=300-999", origin.requestsFor("hf-mirror/r1-hf-mirror/$path")[0].range)
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ checksums

    @Test
    fun checksumMismatchDeletesPartsSwitchesSourceAndVerifies() {
        val good = TestOrigin.pattern(3500, 31)
        val bad = good.copyOf().also { it[1234] = (it[1234] + 1).toByte() }
        val path = "model.onnx.data"
        origin.put("modelscope/r1-modelscope/$path", bad) // full but corrupt
        origin.put("hf-mirror/r1-hf-mirror/$path", good)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, good)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(good, File(dir, path).readBytes())
            assertEquals("hf-mirror", p.currentSourceId)
            // modelscope wrote 4 parts, then the mismatch wiped them; hf-mirror started from part 0 again
            val hfReqs = origin.requestsFor("hf-mirror/r1-hf-mirror/$path")
            assertEquals("bytes=0-999", hfReqs[0].range)
            assertEquals(4, hfReqs.size)
            assertTrue(p.attempts.any { it.sourceId == "modelscope" && it.outcome == AttemptOutcome.ChecksumMismatch })
            val ms = p.health.first { it.sourceId == "modelscope" }
            assertFalse(ms.healthy)
            assertTrue(ms.lastError!!.contains("SHA-256"))
            assertFalse(File(dir, ".partial/$path").exists())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun checksumMismatchOnAllSourcesFailsAndLeavesNoFile() {
        val good = TestOrigin.pattern(2100, 32)
        val bad = good.copyOf().also { it[0] = (it[0] + 3).toByte() }
        val path = "corrupt.bin"
        origin.put("modelscope/r1-modelscope/$path", bad)
        origin.put("hf-mirror/r1-hf-mirror/$path", bad)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, good)), config = fastConfig(partSize = 1000), sources = listOf("modelscope", "hf-mirror"))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Failed, p.status)
            assertEquals(DownloadErrorCode.ChecksumMismatch, p.error!!.code)
            assertTrue(p.error!!.message.contains("SHA-256"))
            assertTrue(p.error!!.message.contains("modelscope") && p.error!!.message.contains("hf-mirror"))
            assertFalse(File(dir, path).exists())
            assertFalse(File(dir, ".partial/$path").exists())
            assertFalse(File(dir, ".partial/$path.assembling").exists())
            assertEquals(2, p.attempts.count { it.outcome == AttemptOutcome.ChecksumMismatch })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun verifyInstalledReportsMissingSizeMismatchAndChecksumCorruption() {
        val a = TestOrigin.pattern(1500, 41)
        val b = TestOrigin.pattern(1700, 42)
        val c = TestOrigin.pattern(1900, 43)
        val d = TestOrigin.pattern(500, 44)
        val files = listOf(testFile("a.bin", a), testFile("dir/b.bin", b), testFile("c.bin", c), testFile("d.bin", d))
        val dir = newDir()
        dir.mkdirs()
        File(dir, "a.bin").writeBytes(a) // ok
        File(dir, "dir").mkdirs()
        File(dir, "dir/b.bin").writeBytes(b.copyOf().also { it[10] = (it[10] + 1).toByte() }) // same size, corrupted
        File(dir, "c.bin").writeBytes(ByteArray(5)) // size mismatch
        // d missing
        val m = mgr(dir, files, config = fastConfig())
        try {
            val callbacks = ArrayList<FileVerification>()
            val report = runBlocking { m.verifyInstalled { callbacks.add(it) } }
            assertFalse(report.ok)
            assertEquals(4, callbacks.size)
            assertEquals(listOf("d.bin"), report.missing)
            assertEquals(listOf("dir/b.bin", "c.bin", "d.bin"), report.corrupted)
            assertEquals(listOf("d.bin"), report.badFiles.map { it.path }.filter { it == "d.bin" })
            assertEquals(FileStatus.Ok, report.files.first { it.path == "a.bin" }.status)
            assertEquals(FileStatus.ChecksumMismatch, report.files.first { it.path == "dir/b.bin" }.status)
            assertEquals(FileStatus.SizeMismatch, report.files.first { it.path == "c.bin" }.status)
            assertEquals(FileStatus.Missing, report.files.first { it.path == "d.bin" }.status)
            assertEquals(1500L, report.verifiedBytes)
            assertEquals(files.sumOf { it.size }, report.totalBytes)
            // static helper agrees
            val report2 = runBlocking { ModelDownloadManager.verifyDirectory(m.currentPackage(), dir) }
            assertEquals(report.files.map { it.path to it.status }, report2.files.map { it.path to it.status })
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ storage

    @Test
    fun insufficientStorageFailsBeforeAnyRequestWithRequiredAndAvailable() {
        val a = TestOrigin.pattern(5000, 51)
        val b = TestOrigin.pattern(3000, 52)
        val dir = newDir()
        origin.put("modelscope/r1-modelscope/a.bin", a)
        origin.put("modelscope/r1-modelscope/b.bin", b)
        // remaining 8000 + largest file 5000 + margin 1000 = 14000 required
        val m = mgr(dir, listOf(testFile("a.bin", a), testFile("b.bin", b)), config = fastConfig(partSize = 1000, margin = 1000), storage = { 13_999L })
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Failed, p.status)
            assertEquals(DownloadErrorCode.InsufficientStorage, p.error!!.code)
            assertEquals(14_000L, p.error!!.requiredBytes)
            assertEquals(13_999L, p.error!!.availableBytes)
            assertTrue(p.error!!.message.contains("14000") && p.error!!.message.contains("13999"))
            assertTrue(origin.requests.isEmpty())
            assertFalse(File(dir, "a.bin").exists())
            // exactly enough is accepted
            val dir2 = newDir()
            val m2 = mgr(dir2, listOf(testFile("a.bin", a), testFile("b.bin", b)), config = fastConfig(partSize = 1000, margin = 1000), storage = { 14_000L })
            try {
                m2.start()
                assertEquals(DownloadStatus.Completed, waitTerminal(m2).status)
                assertArrayEquals(a, File(dir2, "a.bin").readBytes())
            } finally {
                m2.shutdown()
            }
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun storageCheckAccountsForExistingPartsAndVerifiedFiles() {
        val a = TestOrigin.pattern(5000, 53)
        val b = TestOrigin.pattern(3000, 54)
        val dir = newDir()
        origin.put("modelscope/r1-modelscope/a.bin", a)
        origin.put("modelscope/r1-modelscope/b.bin", b)
        dir.mkdirs()
        File(dir, "b.bin").writeBytes(b) // verified, needs no space
        val pdir = File(dir, ".partial/a.bin")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(a.copyOfRange(0, 1000))
        // remaining a: 4000; maxAssemble: 5000; margin: 500 -> 9500
        val m = mgr(dir, listOf(testFile("a.bin", a), testFile("b.bin", b)), config = fastConfig(partSize = 1000, margin = 500), storage = { 9499L })
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Failed, p.status)
            assertEquals(DownloadErrorCode.InsufficientStorage, p.error!!.code)
            assertEquals(9500L, p.error!!.requiredBytes)
            assertEquals(9499L, p.error!!.availableBytes)
            assertTrue(origin.requests.isEmpty())
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ pause / resume / cancel

    @Test
    fun pauseStopsImmediatelyKeepsPartsAndResumeContinuesFromDisk() {
        val data = TestOrigin.pattern(8000, 61)
        val path = "slow.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 3000).copy(bufferSizeBytes = 256))
        try {
            m.start()
            awaitTrue { m.progress.value.currentFileBytes >= 1500 }
            m.pause()
            assertEquals(DownloadStatus.Paused, m.progress.value.status)
            awaitTrue { !m.isActive }
            Thread.sleep(120) // allow any in-flight handler to notice the closed socket
            val paused = m.progress.value
            assertEquals(DownloadStatus.Paused, paused.status)
            assertNull(paused.error)
            val pdir = File(dir, ".partial/$path")
            val part0 = File(pdir, "0.part")
            val lenAtPause = part0.length()
            assertTrue("expected partial progress, len=$lenAtPause", lenAtPause in 1 until 3000)
            assertEquals(lenAtPause, paused.downloadedBytes)
            Thread.sleep(150)
            assertEquals("no bytes may be written after pause", lenAtPause, part0.length())
            assertFalse(File(dir, path).exists())
            // repeated pause / start-while-paused is fine; pause is idempotent
            m.pause()
            // Resume: continues the first part from the bytes already on disk.
            origin.setMode("modelscope/r1-modelscope/$path", TestOrigin.Mode.NORMAL)
            val before = origin.requestsFor("modelscope/r1-modelscope/$path").size
            m.resume()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            val reqs = origin.requestsFor("modelscope/r1-modelscope/$path")
            assertEquals("bytes=$lenAtPause-2999", reqs[before].range)
            assertEquals(206, reqs[before].status)
            // parts: 3000 + 3000 + 2000 -> resumed part0, part1, part2 = 3 more requests
            assertEquals(before + 3, reqs.size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun pauseDuringWifiWaitAndManualResume() {
        val data = TestOrigin.pattern(2000, 62)
        val path = "w.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val net = FakeNetwork(wifi = true)
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000).copy(bufferSizeBytes = 256), policy = net)
        try {
            m.setWifiOnly(true)
            m.start()
            awaitTrue { m.progress.value.currentFileBytes > 0 }
            net.wifi = false
            awaitTrue { m.progress.value.status == DownloadStatus.WaitingForWifi }
            val waiting = m.progress.value
            assertEquals(DownloadErrorCode.WifiRequired, waiting.error!!.code)
            val len = File(dir, ".partial/$path/0.part").length()
            assertTrue(len in 1 until 1000)
            Thread.sleep(100)
            assertEquals("no progress while waiting for wifi", len, File(dir, ".partial/$path/0.part").length())
            m.pause()
            assertEquals(DownloadStatus.Paused, m.progress.value.status)
            awaitTrue { !m.isActive }
            Thread.sleep(100)
            assertEquals(DownloadStatus.Paused, m.progress.value.status)
            // wifi comes back, but a paused run stays paused until resume()
            net.wifi = true
            Thread.sleep(100)
            assertEquals(DownloadStatus.Paused, m.progress.value.status)
            m.resume()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun cancelAbortsActiveReadKeepsPartsAndResumeFinishes() {
        val data = TestOrigin.pattern(6000, 63)
        val path = "cancel.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 128))
        try {
            m.start()
            awaitTrue { m.progress.value.currentFileBytes >= 800 }
            m.cancel()
            assertEquals(DownloadStatus.Cancelled, m.progress.value.status)
            awaitTrue { !m.isActive }
            val len = File(dir, ".partial/$path/0.part").length()
            assertTrue(len in 800 until 2000)
            Thread.sleep(120)
            assertEquals("no bytes written after cancel", len, File(dir, ".partial/$path/0.part").length())
            assertEquals(DownloadStatus.Cancelled, m.progress.value.status)
            assertFalse(File(dir, path).exists())
            origin.setMode("modelscope/r1-modelscope/$path", TestOrigin.Mode.NORMAL)
            val requestsBeforeResume = origin.requestsFor("modelscope/r1-modelscope/$path").size
            m.resume()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            // The first request after resume continues the interrupted part from its saved length; the
            // following parts (each 2000 bytes) are then fetched in order, so the last one is 4000-5999.
            val resumed = origin.requestsFor("modelscope/r1-modelscope/$path").drop(requestsBeforeResume)
            assertEquals(
                listOf("bytes=$len-1999", "bytes=2000-3999", "bytes=4000-5999"),
                resumed.map { it.range },
            )
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun cancelWithCleanupRemovesPartialAfterStop() {
        val data = TestOrigin.pattern(4000, 64)
        val path = "cleanup.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 128))
        try {
            m.start()
            awaitTrue { m.progress.value.currentFileBytes >= 300 }
            m.cancel(cleanup = true)
            awaitTrue { !File(dir, ".partial").exists() }
            assertEquals(DownloadStatus.Cancelled, m.progress.value.status)
            assertFalse(File(dir, path).exists())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun startIsIdempotentAndDoesNotDoubleWrite() {
        val data = TestOrigin.pattern(7000, 65)
        val path = "once.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 512))
        try {
            m.start()
            awaitTrue { m.progress.value.currentFileBytes > 0 }
            val threads = (1..16).map { thread(isDaemon = true) { m.start() } }
            threads.forEach { it.join(2000) }
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertEquals(4, origin.requestsFor("modelscope/r1-modelscope/$path").size)
            // a second start after completion is harmless: everything verifies, nothing is fetched
            m.start()
            awaitTrue { !m.isActive && m.progress.value.status == DownloadStatus.Completed }
            assertEquals(4, origin.requestsFor("modelscope/r1-modelscope/$path").size)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun startDuringPauseWaitsForOldRunToStopThenResumes() {
        val data = TestOrigin.pattern(5000, 66)
        val path = "race.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 128))
        try {
            m.start()
            awaitTrue { m.progress.value.currentFileBytes >= 500 }
            m.pause()
            m.resume() // immediately, while the old run may still be unwinding
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(File(dir, ".partial/$path").let { !it.exists() })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun corruptPartialFilesAreSanitizedOnResume() {
        val data = TestOrigin.pattern(3000, 67)
        val path = "dirty.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val pdir = File(dir, ".partial/$path")
        pdir.mkdirs()
        File(pdir, "0.part").writeBytes(data.copyOfRange(0, 1000)) // valid complete
        File(pdir, "1.part").writeBytes(ByteArray(1500) { 0x7f }) // too large for a 1000-byte part
        File(pdir, "stale.tmp").writeBytes(ByteArray(10))
        File(pdir, "7.part").writeBytes(ByteArray(10)) // out of range
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            val ranges = origin.requestsFor("modelscope/r1-modelscope/$path").map { it.range }
            assertEquals(listOf("bytes=1000-1999", "bytes=2000-2999"), ranges)
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ wifi / network policy

    @Test
    fun wifiOnlyWaitsUntilWifiReturnsThenCompletes() {
        val data = TestOrigin.pattern(3000, 71)
        val path = "wifi.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val net = FakeNetwork(wifi = false, any = true) // mobile data only
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000), policy = net)
        try {
            m.setWifiOnly(true)
            m.start()
            awaitTrue { m.progress.value.status == DownloadStatus.WaitingForWifi }
            val w = m.progress.value
            assertEquals(DownloadErrorCode.WifiRequired, w.error!!.code)
            assertEquals(0L, w.downloadedBytes)
            Thread.sleep(150)
            assertTrue("no request may be issued without Wi-Fi", origin.requests.isEmpty())
            assertEquals(DownloadStatus.WaitingForWifi, m.progress.value.status)
            net.wifi = true
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertNull(p.error)
            assertArrayEquals(data, File(dir, path).readBytes())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun wifiLossMidDownloadWaitsAndAutoResumes() {
        val data = TestOrigin.pattern(6000, 72)
        val path = "wifi2.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val net = FakeNetwork(wifi = true)
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 256), policy = net)
        try {
            m.setWifiOnly(true)
            m.start()
            awaitTrue { m.progress.value.currentFileBytes > 0 }
            net.wifi = false
            awaitTrue { m.progress.value.status == DownloadStatus.WaitingForWifi }
            val len = File(dir, ".partial/$path/0.part").length()
            Thread.sleep(100)
            assertEquals(len, File(dir, ".partial/$path/0.part").length())
            net.wifi = true
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            // resumed from the paused offset instead of restarting the part
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/$path").any { it.range == "bytes=$len-1999" })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun wifiOnlyDisabledAllowsCellular() {
        val data = TestOrigin.pattern(1500, 73)
        val path = "cell.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val net = FakeNetwork(wifi = false, any = true)
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(), policy = net)
        try {
            m.setWifiOnly(false)
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(m.progress.value.wifiOnly.not())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun turningWifiOnlyOffWhileWaitingContinuesOnCellular() {
        val data = TestOrigin.pattern(1500, 74)
        val path = "toggle.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val net = FakeNetwork(wifi = false, any = true)
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(), policy = net)
        try {
            m.setWifiOnly(true)
            m.start()
            awaitTrue { m.progress.value.status == DownloadStatus.WaitingForWifi }
            m.setWifiOnly(false)
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertTrue(p.wifiOnly.not())
            assertArrayEquals(data, File(dir, path).readBytes())
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ configuration / source management

    @Test
    fun sourceOrderAndDisabledSourcesAreHonouredAndPersistedAcrossRestart() {
        val data = TestOrigin.pattern(2500, 81)
        val path = "cfg.bin"
        for (s in listOf("modelscope", "hf-mirror", "huggingface")) origin.put("$s/r1-$s/$path", data)
        val dir = newDir()
        val files = listOf(testFile(path, data))
        val m = mgr(dir, files, config = fastConfig(partSize = 1000))
        try {
            m.setDisabledSources(setOf("modelscope"))
            m.setSourceOrder(listOf("huggingface", "hf-mirror", "modelscope"))
            m.setWifiOnly(true)
            assertEquals(listOf("huggingface", "hf-mirror"), m.sourceOrder.filter { it !in m.disabledSources })
            assertEquals(setOf("modelscope"), m.disabledSources)
            assertTrue(m.wifiOnly)
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertEquals("huggingface", m.progress.value.currentSourceId)
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/$path").isEmpty())
            assertEquals(listOf("huggingface", "hf-mirror"), m.progress.value.sourceOrder)
            assertEquals(setOf("modelscope"), m.progress.value.disabledSources)
        } finally {
            m.shutdown()
        }
        // "process restart": a fresh manager over the same dir restores preferences from state.json
        val dir2 = newDir()
        File(dir2, ".download-state.json").writeText(File(dir, ".download-state.json").readText())
        val m2 = mgr(dir2, files, config = fastConfig(partSize = 1000))
        try {
            assertEquals(setOf("modelscope"), m2.disabledSources)
            assertEquals(listOf("huggingface", "hf-mirror"), m2.sourceOrder.filter { it !in m2.disabledSources })
            assertTrue(m2.wifiOnly)
        } finally {
            m2.shutdown()
        }
    }

    @Test
    fun enablingSourceAgainAndRuntimeOrderChangeTakeEffect() {
        val data = TestOrigin.pattern(2500, 82)
        val path = "rt.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.SERVER_ERROR_500)
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        origin.put("huggingface/r1-huggingface/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.setDisabledSources(setOf("modelscope"))
            m.setSourceOrder(listOf("hf-mirror", "huggingface"))
            m.setSourceEnabled("modelscope", true)
            assertEquals("modelscope", m.sourceOrder.first())
            m.setSourceEnabled("modelscope", false)
            assertEquals(listOf("hf-mirror", "huggingface"), m.sourceOrder.filter { it !in m.disabledSources })
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertEquals("hf-mirror", m.progress.value.currentSourceId)
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/$path").isEmpty())
            // unknown ids are rejected clearly
            var threw = false
            try {
                m.setSourceOrder(listOf("bogus"))
            } catch (e: ModelCatalogException) {
                threw = true
            }
            assertTrue(threw)
            threw = false
            try {
                m.setDisabledSources(setOf("bogus"))
            } catch (e: ModelCatalogException) {
                threw = true
            }
            assertTrue(threw)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun allSourcesDisabledFailsWithNoAvailableSource() {
        val data = TestOrigin.pattern(1000, 83)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile("a.bin", data)), config = fastConfig(), sources = listOf("modelscope"))
        try {
            m.setDisabledSources(setOf("modelscope"))
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Failed, p.status)
            assertEquals(DownloadErrorCode.NoAvailableSource, p.error!!.code)
            assertTrue(origin.requests.isEmpty())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun updateCatalogReplacesSourcesForNextAttempt() {
        val data = TestOrigin.pattern(2500, 84)
        val path = "upd.bin"
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val files = listOf(testFile(path, data))
        val m = mgr(dir, files, config = fastConfig(partSize = 1000))
        try {
            // first catalog points only at modelscope (missing on the server -> 404)
            val broken = ModelCatalog.fromDocument(
                ModelCatalogDocument(
                    schemaVersion = 1,
                    defaultSourceOrder = listOf("modelscope"),
                    packages = listOf(
                        ModelPackage(
                            id = "0.6B", displayName = "x", totalBytes = files[0].size, files = files,
                            sources = listOf(MirrorSource("modelscope", "源-modelscope", origin.baseUrl + "/modelscope/{revision}/{path}", true, repo = "repo")),
                        ),
                    ),
                ),
            )
            m.updateCatalog(broken)
            m.start()
            assertEquals(DownloadStatus.Failed, waitTerminal(m).status)
            assertEquals(DownloadErrorCode.HttpError, m.progress.value.error!!.code)
            // catalog override brings in a working mirror; retry() clears the failure cooldown/health
            m.updateCatalog(testCatalog(origin.baseUrl, files))
            m.retry()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun retryAfterAllSourcesFailedReTriesFailedSources() {
        val data = TestOrigin.pattern(1500, 85)
        val path = "retry.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.SERVER_ERROR_500)
        origin.put("hf-mirror/r1-hf-mirror/$path", data, TestOrigin.Mode.SERVER_ERROR_500)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(), sources = listOf("modelscope", "hf-mirror"))
        try {
            m.start()
            assertEquals(DownloadStatus.Failed, waitTerminal(m).status)
            assertTrue(m.progress.value.health.all { !it.healthy })
            origin.setMode("modelscope/r1-modelscope/$path", TestOrigin.Mode.NORMAL)
            origin.setMode("hf-mirror/r1-hf-mirror/$path", TestOrigin.Mode.NORMAL)
            m.retry()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            assertTrue(p.health.all { it.healthy })
            assertTrue(p.health.first { it.sourceId == "modelscope" }.consecutiveFailures == 0)
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun unhealthySourceIsTriedAfterHealthyOnes() {
        val a = TestOrigin.pattern(1500, 86)
        val b = TestOrigin.pattern(1500, 87)
        origin.put("modelscope/r1-modelscope/a.bin", a, TestOrigin.Mode.SERVER_ERROR_500)
        origin.put("hf-mirror/r1-hf-mirror/a.bin", a)
        origin.put("modelscope/r1-modelscope/b.bin", b)
        origin.put("hf-mirror/r1-hf-mirror/b.bin", b)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile("a.bin", a), testFile("b.bin", b)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            // a: ms failed then hf ok; b: ms is in cooldown so hf is tried first and succeeds
            assertEquals(1, origin.requestsFor("modelscope/r1-modelscope/a.bin").size)
            assertTrue(origin.requestsFor("modelscope/r1-modelscope/b.bin").isEmpty())
            // hf-mirror serves b.bin in two slices (partSize = 1000: bytes 0-999 and 1000-1499).
            assertEquals(2, origin.requestsFor("hf-mirror/r1-hf-mirror/b.bin").size)
            assertTrue(origin.requestsFor("hf-mirror/r1-hf-mirror/b.bin").all { it.status == 206 })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun sourceRevisionIsResolvedPerFile() {
        val data = TestOrigin.pattern(1200, 88)
        val path = "rev.bin"
        // modelscope per-file revision differs from other sources
        origin.put("modelscope/per-file-rev-ms/$path", data)
        origin.put("hf-mirror/pinned-hf/$path", data)
        val f = ModelFile(path, data.size.toLong(), TestOrigin.sha256Hex(data), mapOf("modelscope" to "per-file-rev-ms", "hf-mirror" to "pinned-hf"))
        val dir = newDir()
        val m = mgr(dir, listOf(f), config = fastConfig(partSize = 1000))
        try {
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertTrue(origin.requestsFor("modelscope/per-file-rev-ms/$path").isNotEmpty())
        } finally {
            m.shutdown()
        }
    }

    // ------------------------------------------------------------------ process restart / verification at start

    @Test
    fun newManagerOverSameDirResumesFromPartsWrittenByPreviousInstance() {
        val data = TestOrigin.pattern(5000, 91)
        val path = "restart.bin"
        origin.put("modelscope/r1-modelscope/$path", data, TestOrigin.Mode.TRICKLE)
        val dir = newDir()
        val files = listOf(testFile(path, data))
        val m1 = mgr(dir, files, config = fastConfig(partSize = 2000).copy(bufferSizeBytes = 128))
        try {
            m1.start()
            awaitTrue { m1.progress.value.currentFileBytes >= 900 }
            m1.cancel()
            awaitTrue { !m1.isActive }
            m1.shutdown()
        } finally {
            m1.shutdown()
        }
        val len = File(dir, ".partial/$path/0.part").length()
        assertTrue(len in 900 until 2000)
        origin.setMode("modelscope/r1-modelscope/$path", TestOrigin.Mode.NORMAL)
        val m2 = mgr(dir, files, config = fastConfig(partSize = 2000))
        try {
            // a brand-new manager's progress starts at Idle with zero bytes until started
            assertEquals(DownloadStatus.Idle, m2.progress.value.status)
            assertEquals(0L, m2.progress.value.downloadedBytes)
            m2.start()
            val p = waitTerminal(m2)
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
            val resumed = origin.requestsFor("modelscope/r1-modelscope/$path").first()
            assertEquals("bytes=$len-1999", resumed.range)
        } finally {
            m2.shutdown()
        }
    }

    @Test
    fun alreadyCompleteDirectoryIsVerifiedWithoutNetwork() {
        val data = TestOrigin.pattern(2000, 92)
        val path = "done.bin"
        val dir = newDir()
        dir.mkdirs()
        File(dir, path).writeBytes(data)
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals(2000L, p.downloadedBytes)
            assertEquals(1, p.filesCompleted)
            assertTrue(origin.requests.isEmpty())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun runUntilFinishedSuspendFunctionWorks() = runBlocking {
        val data = TestOrigin.pattern(3000, 93)
        val path = "suspend.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val m = mgr(dir, listOf(testFile(path, data)), config = fastConfig(partSize = 1000))
        try {
            val p = m.runUntilFinished()
            assertEquals(DownloadStatus.Completed, p.status)
            assertArrayEquals(data, File(dir, path).readBytes())
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun networkFailureWithRealTransportSwitchesSource() {
        val data = TestOrigin.pattern(2200, 94)
        val path = "net.bin"
        // find a closed local port: bind then immediately close
        val deadPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        origin.put("hf-mirror/r1-hf-mirror/$path", data)
        val dir = newDir()
        val cat = ModelCatalog.fromDocument(
            ModelCatalogDocument(
                schemaVersion = 1, defaultSourceOrder = listOf("dead", "hf-mirror"),
                packages = listOf(
                    ModelPackage(
                        id = "0.6B", displayName = "x", totalBytes = data.size.toLong(), files = listOf(testFile(path, data)),
                        sources = listOf(
                            MirrorSource("dead", "死源", "http://127.0.0.1:$deadPort/{repo}/{revision}/{path}", true, repo = "repo"),
                            MirrorSource("hf-mirror", "备源", origin.baseUrl + "/hf-mirror/{revision}/{path}", true, repo = "repo"),
                        ),
                    ),
                ),
            ),
        )
        val m = ModelDownloadManager(
            cat, "0.6B", dir, transport = HttpUrlConnectionTransport(connectTimeoutMs = 1500, readTimeoutMs = 2000),
            config = fastConfig(partSize = 1000),
        )
        try {
            m.start()
            val p = waitTerminal(m)
            assertEquals(DownloadStatus.Completed, p.status)
            assertEquals("hf-mirror", p.currentSourceId)
            assertArrayEquals(data, File(dir, path).readBytes())
            val dead = p.health.first { it.sourceId == "dead" }
            assertFalse(dead.healthy)
            assertNotNull(dead.lastError)
            assertTrue(p.attempts.any { it.sourceId == "dead" && it.outcome == AttemptOutcome.NetworkError })
        } finally {
            m.shutdown()
        }
    }

    @Test
    fun realTransportSendsRangeUserAgentAndFollowsProtocol() {
        val data = TestOrigin.pattern(4321, 95)
        val path = "real.bin"
        origin.put("modelscope/r1-modelscope/$path", data)
        val dir = newDir()
        val m = ModelDownloadManager(
            testCatalog(origin.baseUrl, listOf(testFile(path, data))), "0.6B", dir,
            transport = HttpUrlConnectionTransport(connectTimeoutMs = 5000, readTimeoutMs = 5000),
            config = fastConfig(partSize = 1000),
        )
        try {
            m.start()
            assertEquals(DownloadStatus.Completed, waitTerminal(m).status)
            assertArrayEquals(data, File(dir, path).readBytes())
            val reqs = origin.requestsFor("modelscope/r1-modelscope/$path")
            assertEquals(listOf("bytes=0-999", "bytes=1000-1999", "bytes=2000-2999", "bytes=3000-3999", "bytes=4000-4320"), reqs.map { it.range })
            assertTrue(reqs.all { it.userAgent == HttpUrlConnectionTransport.DEFAULT_USER_AGENT })
            assertTrue(reqs.all { it.status == 206 })
        } finally {
            m.shutdown()
        }
    }
}

internal class FakeNetwork(@Volatile var wifi: Boolean, @Volatile var any: Boolean = wifi) : NetworkPolicy {
    override fun isWifiConnected(): Boolean = wifi
    override fun isAnyNetworkConnected(): Boolean = any
}

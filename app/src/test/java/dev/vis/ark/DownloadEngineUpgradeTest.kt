package dev.vis.ark

import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.Downloads
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DownloadEngineUpgradeTest {

    @Test
    fun adaptiveConnectionsScaleWithFileSize() {
        assertEquals(1, DownloadEngine.recommendedConnections(1L * 1024 * 1024))
        assertEquals(4, DownloadEngine.recommendedConnections(10L * 1024 * 1024))
        assertEquals(6, DownloadEngine.recommendedConnections(32L * 1024 * 1024))
        assertEquals(8, DownloadEngine.recommendedConnections(200L * 1024 * 1024))
    }

    @Test
    fun initialChunksCoverFileWithoutGapsOrOverlap() {
        val total = 100L * 1024 * 1024 + 17L
        val chunks = DownloadEngine.planInitialChunks(total)
        assertEquals(8, chunks.size)
        assertTrue(DownloadEngine.verifyCoverage(chunks, total))
        assertEquals(total, chunks.sumOf { it.length })
    }

    @Test
    fun workStealingSplitsLargestRemainingChunkCleanly() {
        val donor = DownloadEngine.ChunkState(index = 0, start = 0L, end = 9_999_999L, written = 2_000_000L)
        val split = DownloadEngine.computeSplit(donor, newIndex = 8)
        assertNotNull(split)
        val (updatedDonor, stolen) = split!!
        assertEquals(2_000_000L, updatedDonor.written)
        assertEquals(updatedDonor.end + 1L, stolen.start)
        assertEquals(donor.end, stolen.end)
        assertEquals(0L, stolen.written)
        assertTrue(DownloadEngine.verifyCoverage(listOf(updatedDonor, stolen), 10_000_000L))
        assertEquals("bytes=2000000-${updatedDonor.end}", DownloadEngine.rangeHeaderFor(updatedDonor))
        assertEquals("bytes=${stolen.start}-9999999", DownloadEngine.rangeHeaderFor(stolen))
    }

    @Test
    fun workStealingSkipsSmallRemainingChunks() {
        val tiny = DownloadEngine.ChunkState(index = 0, start = 0L, end = 3_000_000L, written = 500_000L)
        assertNull(DownloadEngine.computeSplit(tiny, newIndex = 1))
    }

    @Test
    fun chunkManifestRoundTripsAndValidatesIdentity() {
        val chunks = listOf(
            DownloadEngine.ChunkState(0, 0L, 4_999_999L, written = 1_234_567L),
            DownloadEngine.ChunkState(1, 5_000_000L, 9_999_999L, written = 500_000L),
        )
        val manifest = DownloadEngine.ChunkManifest(
            url = "https://cdn.example.com/big.bin",
            total = 10_000_000L,
            etag = "\"abc123\"",
            lastModified = "Mon, 01 Jan 2026 00:00:00 GMT",
            chunks = chunks,
            nextChunkIndex = 2,
        )
        val parsed = DownloadEngine.ChunkManifest.fromJson(manifest.toJson())
        assertNotNull(parsed)
        assertEquals(manifest.totalWritten, parsed!!.totalWritten)
        assertEquals(2, parsed.nextChunkIndex)
        assertTrue(parsed.matches("https://cdn.example.com/big.bin", 10_000_000L, "\"abc123\"", ""))
        assertFalse(parsed.matches("https://cdn.example.com/big.bin", 10_000_000L, "\"rotated\"", ""))
        assertFalse(parsed.matches("https://cdn.example.com/other.bin", 10_000_000L, "\"abc123\"", ""))
        assertFalse(parsed.matches("https://cdn.example.com/big.bin", 12_000_000L, "\"abc123\"", ""))
    }

    @Test
    fun cancelRegistryAbortsJobAndCloseableImmediately() {
        val reg = DownloadEngine.CancelRegistry()
        val id = 99_999L
        val closed = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        val job = Job()
        val stream = Closeable {
            closed.set(true)
            latch.countDown()
        }
        reg.registerJob(id, job)
        reg.registerCloseable(id, stream)
        assertEquals(2, reg.activeCount(id))

        reg.abort(id)

        assertTrue(job.isCancelled)
        assertTrue("Stream should close immediately on abort", latch.await(2, TimeUnit.SECONDS))
        assertTrue(closed.get())
        assertEquals(0, reg.activeCount(id))
    }

    @Test
    fun segmentCheckpointResumesFromExactSavedOffsetAndRejectsCorruption() {
        val cp = DownloadEngine.SegmentCheckpoint(
            playlistUrl = "https://cdn.example.com/master/video.m3u8",
            completedCount = 144,
            downloadedBytes = 272_000_000L,
            totalSegments = 2411,
            estimatedTotal = 4_500_000_000L,
            initDone = true,
        )
        val decoded = DownloadEngine.SegmentCheckpoint.fromJson(cp.toJson())
        assertNotNull(decoded)
        assertEquals(144, DownloadEngine.resumableSegmentOffset(decoded, cp.playlistUrl, 2411, 272_000_000L))
        assertEquals(144, DownloadEngine.resumableSegmentOffset(decoded, cp.playlistUrl, 2411, 272_500_000L))
        // Truncated file or wrong playlist must restart cleanly from 0
        assertEquals(0, DownloadEngine.resumableSegmentOffset(decoded, cp.playlistUrl, 2411, 100_000_000L))
        assertEquals(0, DownloadEngine.resumableSegmentOffset(decoded, "https://other/playlist.m3u8", 2411, 272_000_000L))
        assertEquals(0, DownloadEngine.resumableSegmentOffset(decoded, cp.playlistUrl, 1200, 272_000_000L))
    }

    @Test
    fun directResumeHandles206Append200RestartAnd416Complete() {
        val append = DownloadEngine.decideDirectResume(
            statusCode = 206,
            existingBytes = 1000L,
            knownTotal = 5000L,
            contentLength = 4000L,
            contentRangeHeader = "bytes 1000-4999/5000",
        )
        assertTrue(append is DownloadEngine.DirectResumeDecision.Append)
        assertEquals(5000L, (append as DownloadEngine.DirectResumeDecision.Append).expectedTotal)

        val mismatch = DownloadEngine.decideDirectResume(
            statusCode = 206,
            existingBytes = 1000L,
            knownTotal = 5000L,
            contentLength = 5000L,
            contentRangeHeader = "bytes 0-4999/5000",
        )
        assertTrue(mismatch is DownloadEngine.DirectResumeDecision.Restart)

        val restart = DownloadEngine.decideDirectResume(
            statusCode = 200,
            existingBytes = 1000L,
            knownTotal = 5000L,
            contentLength = 5000L,
            contentRangeHeader = null,
        )
        assertTrue(restart is DownloadEngine.DirectResumeDecision.Restart)

        val done = DownloadEngine.decideDirectResume(
            statusCode = 416,
            existingBytes = 5000L,
            knownTotal = 5000L,
            contentLength = -1L,
            contentRangeHeader = "bytes */5000",
        )
        assertTrue(done is DownloadEngine.DirectResumeDecision.AlreadyComplete)
    }

    @Test
    fun persistRulePreservesPausedChunkedDownloadsWithoutUri() {
        assertTrue(
            Downloads.shouldPersistActiveDownload(
                isPrivate = false,
                resumable = true,
                uri = null,
                state = Downloads.State.Paused,
                written = 25_000_000L,
            ),
        )
        assertFalse(
            Downloads.shouldPersistActiveDownload(
                isPrivate = true,
                resumable = true,
                uri = null,
                state = Downloads.State.Paused,
                written = 25_000_000L,
            ),
        )
    }

    @Test
    fun retryBackoffGrowsExponentiallyAndCaps() {
        assertEquals(350L, DownloadEngine.retryBackoffMs(0))
        assertEquals(700L, DownloadEngine.retryBackoffMs(1))
        assertEquals(1400L, DownloadEngine.retryBackoffMs(2))
        assertEquals(8000L, DownloadEngine.retryBackoffMs(10))
    }

    @Test
    fun autoResumeOnlyTriggersForRecoverableActiveDownloads() {
        assertTrue(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = false,
                cancelled = false,
                hasUri = true,
                autoResumesUsed = 0,
            ),
        )
        assertTrue(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = false,
                cancelled = false,
                hasUri = true,
                autoResumesUsed = DownloadEngine.MAX_AUTO_RESUMES - 1,
            ),
        )
        assertFalse(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = false,
                cancelled = false,
                hasUri = true,
                autoResumesUsed = DownloadEngine.MAX_AUTO_RESUMES,
            ),
        )
        assertFalse(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = false,
                isPrivate = false,
                cancelled = false,
                hasUri = true,
                autoResumesUsed = 0,
            ),
        )
        assertFalse(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = true,
                cancelled = false,
                hasUri = true,
                autoResumesUsed = 0,
            ),
        )
        assertFalse(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = false,
                cancelled = true,
                hasUri = true,
                autoResumesUsed = 0,
            ),
        )
        assertFalse(
            DownloadEngine.shouldAutoResumeAfterDrop(
                resumable = true,
                isPrivate = false,
                cancelled = false,
                hasUri = false,
                autoResumesUsed = 0,
            ),
        )
    }

    @Test
    fun backoffConnectionsStepsDownGracefully() {
        assertEquals(8, DownloadEngine.backoffConnectionsOnRetry(8, 0))
        assertEquals(4, DownloadEngine.backoffConnectionsOnRetry(8, 1))
        assertEquals(2, DownloadEngine.backoffConnectionsOnRetry(8, 2))
        assertEquals(1, DownloadEngine.backoffConnectionsOnRetry(8, 3))
        assertEquals(1, DownloadEngine.backoffConnectionsOnRetry(8, 10))
        assertEquals(1, DownloadEngine.backoffConnectionsOnRetry(1, 0))
    }

    @Test
    fun retryBudgetResetsOnlyAfterMeaningfulProgress() {
        assertFalse(DownloadEngine.shouldResetRetryBudget(0L))
        assertFalse(DownloadEngine.shouldResetRetryBudget(DownloadEngine.PROGRESS_RESET_BYTES - 1L))
        assertTrue(DownloadEngine.shouldResetRetryBudget(DownloadEngine.PROGRESS_RESET_BYTES))
        assertTrue(DownloadEngine.shouldResetRetryBudget(2L * 1024L * 1024L))
    }

    @Test
    fun permanentHttpErrorsStopAutoRetry() {
        assertTrue(DownloadEngine.isPermanentHttpError(404))
        assertTrue(DownloadEngine.isPermanentHttpError(410))
        assertFalse(DownloadEngine.isPermanentHttpError(429))
        assertFalse(DownloadEngine.isPermanentHttpError(503))
        assertFalse(DownloadEngine.isPermanentHttpError(403))
        assertFalse(DownloadEngine.isPermanentHttpError(null))
    }

    @Test
    fun sanitizedIfRangeDropsWeakEtagsAndFallsBackToLastModified() {
        assertEquals(
            "\"strong-etag\"",
            DownloadEngine.sanitizedIfRangeHeader("\"strong-etag\"", "Mon, 01 Jan 2026 00:00:00 GMT"),
        )
        assertEquals(
            "Mon, 01 Jan 2026 00:00:00 GMT",
            DownloadEngine.sanitizedIfRangeHeader("W/\"weak-etag\"", "Mon, 01 Jan 2026 00:00:00 GMT"),
        )
        assertEquals(
            "Mon, 01 Jan 2026 00:00:00 GMT",
            DownloadEngine.sanitizedIfRangeHeader("w/\"weak-lower\"", "Mon, 01 Jan 2026 00:00:00 GMT"),
        )
        assertNull(DownloadEngine.sanitizedIfRangeHeader("W/\"weak-only\"", "   "))
        assertNull(DownloadEngine.sanitizedIfRangeHeader(null, null))
    }

    @Test
    fun transientNetworkExceptionRecognizesSocketAndGeckoErrors() {
        assertTrue(DownloadEngine.isTransientNetworkException(java.net.UnknownHostException("offline")))
        assertTrue(DownloadEngine.isTransientNetworkException(java.net.SocketTimeoutException("timeout")))
        assertTrue(DownloadEngine.isTransientNetworkException(java.io.EOFException("unexpected eof")))
        assertTrue(
            DownloadEngine.isTransientNetworkException(
                RuntimeException("wrapper", IllegalStateException("NS_ERROR_OFFLINE")),
            ),
        )
        assertTrue(
            DownloadEngine.isTransientNetworkException(
                javax.net.ssl.SSLException("Connection reset by peer"),
            ),
        )
        assertFalse(DownloadEngine.isTransientNetworkException(kotlinx.coroutines.CancellationException("cancelled")))
        assertFalse(DownloadEngine.isTransientNetworkException(IllegalStateException("HTTP 404 Not Found")))
        assertFalse(DownloadEngine.isTransientNetworkException(null))
    }

    @Test
    fun shouldPauseForNetworkDropGatesByConnectivityAndResumability() {
        val transient = java.net.SocketTimeoutException("timed out")
        assertTrue(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = false,
                hasValidatedInternet = false,
                err = null,
                resumable = true,
                isPrivate = false,
                cancelled = false,
            ),
        )
        assertTrue(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = true,
                hasValidatedInternet = false,
                err = transient,
                resumable = true,
                isPrivate = false,
                cancelled = false,
            ),
        )
        assertFalse(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = true,
                hasValidatedInternet = true,
                err = transient,
                resumable = true,
                isPrivate = false,
                cancelled = false,
            ),
        )
        assertFalse(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = false,
                hasValidatedInternet = false,
                err = transient,
                resumable = true,
                isPrivate = false,
                cancelled = true,
            ),
        )
        assertFalse(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = false,
                hasValidatedInternet = false,
                err = transient,
                resumable = true,
                isPrivate = true,
                cancelled = false,
            ),
        )
        assertFalse(
            DownloadEngine.shouldPauseForNetworkDrop(
                isOnline = false,
                hasValidatedInternet = false,
                err = transient,
                resumable = false,
                isPrivate = false,
                cancelled = false,
            ),
        )
    }
}


package dev.vis.ark

import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.DownloadRules
import dev.vis.ark.browser.Downloads
import dev.vis.ark.media.OnlineSubtitleFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createTempDirectory

class DownloadTierUpgradesTest {

    @Test
    fun scheduleWindowHandlesDaytimeOvernightAndFullDay() {
        assertTrue(DownloadRules.isWithinScheduleWindow(hour = 10, startHour = 9, endHour = 17))
        assertFalse(DownloadRules.isWithinScheduleWindow(hour = 17, startHour = 9, endHour = 17))
        assertFalse(DownloadRules.isWithinScheduleWindow(hour = 8, startHour = 9, endHour = 17))

        assertTrue(DownloadRules.isWithinScheduleWindow(hour = 23, startHour = 22, endHour = 6))
        assertTrue(DownloadRules.isWithinScheduleWindow(hour = 3, startHour = 22, endHour = 6))
        assertFalse(DownloadRules.isWithinScheduleWindow(hour = 12, startHour = 22, endHour = 6))

        assertTrue(DownloadRules.isWithinScheduleWindow(hour = 14, startHour = 5, endHour = 5))
    }

    @Test
    fun msUntilNextWindowStartCalculatesExactWakeupDelay() {
        assertEquals(0L, DownloadRules.msUntilNextWindowStart(currentHour = 10, currentMinute = 30, startHour = 9, endHour = 17))
        assertEquals(90L * 60_000L, DownloadRules.msUntilNextWindowStart(currentHour = 7, currentMinute = 30, startHour = 9, endHour = 17))
        assertEquals(45L * 60_000L, DownloadRules.msUntilNextWindowStart(currentHour = 22, currentMinute = 15, startHour = 23, endHour = 6))
        // Overnight past end wraps to next night start
        assertEquals(13L * 60L * 60_000L, DownloadRules.msUntilNextWindowStart(currentHour = 10, currentMinute = 0, startHour = 23, endHour = 6))
    }

    @Test
    fun evaluateConstraintRespectsPrecedenceAndBypass() {
        val large = DownloadRules.LARGE_FILE_BYTES + 1L
        val small = 1_000_000L

        assertEquals(
            DownloadRules.Constraint.WAITING_WIFI,
            DownloadRules.evaluateConstraint(
                totalBytes = large,
                waitForWifiFlag = true,
                isMetered = true,
                chargingOnlyEnabled = true,
                isCharging = false,
                pauseLowBatteryEnabled = true,
                batteryPercent = 10,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
            ),
        )

        assertEquals(
            DownloadRules.Constraint.LOW_BATTERY,
            DownloadRules.evaluateConstraint(
                totalBytes = small,
                waitForWifiFlag = false,
                isMetered = false,
                chargingOnlyEnabled = false,
                isCharging = false,
                pauseLowBatteryEnabled = true,
                batteryPercent = 12,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
            ),
        )

        assertEquals(
            DownloadRules.Constraint.WAITING_CHARGER,
            DownloadRules.evaluateConstraint(
                totalBytes = large,
                waitForWifiFlag = false,
                isMetered = false,
                chargingOnlyEnabled = true,
                isCharging = false,
                pauseLowBatteryEnabled = false,
                batteryPercent = 80,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
            ),
        )

        // Small file bypasses charger-only gate
        assertEquals(
            DownloadRules.Constraint.WAITING_SCHEDULE,
            DownloadRules.evaluateConstraint(
                totalBytes = small,
                waitForWifiFlag = false,
                isMetered = false,
                chargingOnlyEnabled = true,
                isCharging = false,
                pauseLowBatteryEnabled = false,
                batteryPercent = 80,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
            ),
        )

        // Manual resume bypasses schedule & power rules when Wi-Fi isn't waiting
        assertEquals(
            DownloadRules.Constraint.NONE,
            DownloadRules.evaluateConstraint(
                totalBytes = large,
                waitForWifiFlag = false,
                isMetered = false,
                chargingOnlyEnabled = true,
                isCharging = false,
                pauseLowBatteryEnabled = true,
                batteryPercent = 10,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
                bypassScheduleAndPower = true,
            ),
        )

        // Offline always takes top precedence ahead of Wi-Fi, power, schedule, and manual bypass
        assertEquals(
            DownloadRules.Constraint.WAITING_NETWORK,
            DownloadRules.evaluateConstraint(
                totalBytes = large,
                waitForWifiFlag = true,
                isMetered = true,
                chargingOnlyEnabled = true,
                isCharging = false,
                pauseLowBatteryEnabled = true,
                batteryPercent = 10,
                scheduleEnabled = true,
                scheduleStartHour = 1,
                scheduleEndHour = 5,
                currentHour = 12,
                bypassScheduleAndPower = true,
                isOnline = false,
            ),
        )
    }

    @Test
    fun subfolderClassificationMatchesCategories() {
        assertEquals("Videos", DownloadRules.subfolderFor("clip.mp4", "video/mp4"))
        assertEquals("Audio", DownloadRules.subfolderFor("song.mp3", "audio/mpeg"))
        assertEquals("Images", DownloadRules.subfolderFor("photo.webp", "image/webp"))
        assertEquals("Documents", DownloadRules.subfolderFor("report.pdf", "application/pdf"))
        assertEquals("Archives", DownloadRules.subfolderFor("app.apk", "application/vnd.android.package-archive"))
        assertEquals("Other", DownloadRules.subfolderFor("data.xyz", "application/octet-stream"))
    }

    @Test
    fun clipboardUrlFilterAcceptsFilesAndMediaAndRejectsUnsafeLinks() {
        assertEquals(
            "https://example.com/files/archive.zip",
            DownloadRules.extractDownloadableClipboardUrl("  https://example.com/files/archive.zip  "),
        )
        assertEquals(
            "https://github.com/user/repo/releases/download/v1.0/app.apk",
            DownloadRules.extractDownloadableClipboardUrl("https://github.com/user/repo/releases/download/v1.0/app.apk"),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc123",
            DownloadRules.extractDownloadableClipboardUrl("https://www.youtube.com/watch?v=abc123"),
        )
        assertNull(DownloadRules.extractDownloadableClipboardUrl("http://192.168.1.5/file.zip"))
        assertNull(DownloadRules.extractDownloadableClipboardUrl("http://localhost/test.pdf"))
        assertNull(DownloadRules.extractDownloadableClipboardUrl("https://user:pass@example.com/file.zip"))
        assertNull(DownloadRules.extractDownloadableClipboardUrl("https://example.com/"))
        assertNull(DownloadRules.extractDownloadableClipboardUrl("line1\nhttps://example.com/a.zip"))
        assertNull(DownloadRules.extractDownloadableClipboardUrl("ftp://example.com/a.zip"))
    }

    @Test
    fun clipboardGrabberRoutingSeparatesStreamsFromDirectFiles() {
        assertTrue(DownloadRules.shouldRouteClipboardToGrabber("https://www.youtube.com/watch?v=abc123"))
        assertTrue(DownloadRules.shouldRouteClipboardToGrabber("https://youtu.be/abc123"))
        assertTrue(DownloadRules.shouldRouteClipboardToGrabber("https://www.tiktok.com/@user/video/123"))
        assertTrue(DownloadRules.shouldRouteClipboardToGrabber("https://www.instagram.com/reel/xyz/"))
        assertFalse(DownloadRules.shouldRouteClipboardToGrabber("https://github.com/user/repo/releases/download/v1.0/app.apk"))
        assertFalse(DownloadRules.shouldRouteClipboardToGrabber("https://drive.google.com/file/d/123/view"))
        assertFalse(DownloadRules.shouldRouteClipboardToGrabber("https://example.com/archive.zip"))
        assertFalse(DownloadRules.shouldRouteClipboardToGrabber("https://example.com/video.mp4"))
    }

    @Test
    fun failedBatchUrlsRoundTripAndDeduplicate() {
        val encoded = DownloadRules.encodeFailedBatchUrls(
            listOf(
                "https://example.com/a",
                "https://example.com/a",
                "not-a-url",
                "https://example.com/b",
            ),
        )
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            DownloadRules.decodeFailedBatchUrls(encoded),
        )
        assertTrue(DownloadRules.decodeFailedBatchUrls("").isEmpty())
    }

    @Test
    fun resolveConnectionsSupportsAutoUpTo16AndExplicitOverrides() {
        val mb = 1024L * 1024L
        val autoSmall = DownloadEngine.resolveConnections(0, 2L * mb)
        val autoMedium = DownloadEngine.resolveConnections(0, 20L * mb)
        val autoLarge = DownloadEngine.resolveConnections(0, 300L * mb)
        assertTrue(autoSmall in 1..4)
        assertTrue(autoMedium in 4..12)
        assertTrue(autoLarge in 8..16)
        assertEquals(4, DownloadEngine.resolveConnections(0, 10L * mb))
        assertEquals(6, DownloadEngine.resolveConnections(0, 32L * mb))
        assertEquals(16, DownloadEngine.resolveConnections(0, 100L * mb))
        // Hybrid explicit overrides honor the chosen count down to 512 KB per chunk
        assertEquals(16, DownloadEngine.resolveConnections(16, 10L * mb))
        assertEquals(16, DownloadEngine.resolveConnections(16, 8L * mb))
        assertEquals(8, DownloadEngine.resolveConnections(16, 4L * mb))
        assertEquals(4, DownloadEngine.resolveConnections(16, 2L * mb))
        assertEquals(4, DownloadEngine.resolveConnections(4, 100L * mb))
        assertEquals(8, DownloadEngine.resolveConnections(8, 100L * mb))
        assertEquals(16, DownloadEngine.resolveConnections(16, 100L * mb))
        assertEquals(16, DownloadEngine.resolveConnections(32, 100L * mb))
        assertEquals(1, DownloadEngine.resolveConnections(1, 100L * mb))
        assertEquals("Auto", DownloadRules.formatConnectionsLabel(0))
        assertEquals("16x", DownloadRules.formatConnectionsLabel(16))
    }

    @Test
    fun downloadProfilesMatchesDetectsStaleOverrides() {
        val night = dev.vis.ark.data.DownloadProfiles.Profile.NIGHT
        assertTrue(
            dev.vis.ark.data.DownloadProfiles.matches(
                profile = night,
                speedLimitKbps = night.speedLimitKbps,
                maxConnections = night.maxConnections,
                maxConcurrent = night.maxConcurrent,
                wifiOnlyLarge = night.wifiOnlyLarge,
                scheduleEnabled = night.scheduleEnabled,
                startHour = night.startHour,
                endHour = night.endHour,
            ),
        )
        assertFalse(
            dev.vis.ark.data.DownloadProfiles.matches(
                profile = night,
                speedLimitKbps = night.speedLimitKbps,
                maxConnections = 16,
                maxConcurrent = night.maxConcurrent,
                wifiOnlyLarge = night.wifiOnlyLarge,
                scheduleEnabled = night.scheduleEnabled,
                startHour = night.startHour,
                endHour = night.endHour,
            ),
        )
        val balanced = dev.vis.ark.data.DownloadProfiles.Profile.BALANCED
        assertFalse(
            dev.vis.ark.data.DownloadProfiles.matches(
                profile = balanced,
                speedLimitKbps = 0,
                maxConnections = 0,
                maxConcurrent = 4,
                wifiOnlyLarge = false,
                scheduleEnabled = false,
                startHour = 1,
                endHour = 6,
            ),
        )
    }

    @Test
    fun resolveSegmentWorkersCapsHlsDashConcurrencySafely() {
        assertEquals(DownloadEngine.DEFAULT_SEGMENT_WORKERS, DownloadEngine.resolveSegmentWorkers(0))
        assertEquals(4, DownloadEngine.resolveSegmentWorkers(4))
        assertEquals(DownloadEngine.MAX_SEGMENT_WORKERS_CAP, DownloadEngine.resolveSegmentWorkers(16))
        assertEquals(1, DownloadEngine.resolveSegmentWorkers(1))
    }

    @Test
    fun segmentCheckpointRefreshUrlUpdatesUrlWithoutLosingProgress() {
        val dir = createTempDirectory("ckpt_refresh_test").toFile()
        try {
            val f = File(dir, "hls_video.mp4.ckpt.json")
            DownloadEngine.SegmentCheckpoint.save(
                f,
                DownloadEngine.SegmentCheckpoint(
                    playlistUrl = "https://cdn.example.com/old?sig=1",
                    completedCount = 42,
                    downloadedBytes = 12_345_678L,
                    totalSegments = 100,
                    estimatedTotal = 28_000_000L,
                    initDone = true,
                    trackComplete = false,
                ),
            )
            assertTrue(DownloadEngine.SegmentCheckpoint.refreshUrl(f, "https://cdn.example.com/new?sig=2"))
            val reloaded = DownloadEngine.SegmentCheckpoint.load(f)
            assertNotNull(reloaded)
            assertEquals("https://cdn.example.com/new?sig=2", reloaded!!.playlistUrl)
            assertEquals(42, reloaded.completedCount)
            assertEquals(12_345_678L, reloaded.downloadedBytes)
            assertTrue(reloaded.initDone)
            assertFalse(DownloadEngine.SegmentCheckpoint.refreshUrl(File(dir, "missing.ckpt.json"), "https://x.test/a"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diskSpaceAndSpeedLimitHelpersBehaveAccurately() {
        assertTrue(DownloadEngine.hasEnoughDiskSpace(availableBytes = 100_000_000L, requiredBytes = 50_000_000L))
        assertFalse(DownloadEngine.hasEnoughDiskSpace(availableBytes = 55_000_000L, requiredBytes = 50_000_000L))
        assertTrue(DownloadEngine.hasEnoughDiskSpace(availableBytes = -1L, requiredBytes = 50_000_000L))

        assertEquals(0, DownloadEngine.effectiveSpeedLimitKbps(0, 0))
        assertEquals(512, DownloadEngine.effectiveSpeedLimitKbps(512, 0))
        assertEquals(256, DownloadEngine.effectiveSpeedLimitKbps(0, 256))
        assertEquals(256, DownloadEngine.effectiveSpeedLimitKbps(512, 256))

        val cancelled = AtomicBoolean(true)
        val t0 = System.currentTimeMillis()
        DownloadEngine.interruptibleSleep(3_000L) { cancelled.get() }
        assertTrue(System.currentTimeMillis() - t0 < 500L)
    }

    @Test
    fun notificationIdsStayBoundedWithinProgressChannelRange() {
        for (id in listOf(0L, 1L, 199L, 200L, 899L, 900L, 999L, 123456L, -42L)) {
            val nid = Downloads.notificationId(id)
            assertTrue("Expected $nid in 20000..20899", nid in 20_000..20_899)
        }
    }

    @Test
    fun onlineSubtitleFinderParsesQueriesAndProviderResponses() {
        val tv = OnlineSubtitleFinder.parseMediaQuery("Severance.S02E03.1080p.WEB-DL.x265.mkv")
        assertEquals("Severance", tv.title)
        assertEquals(2, tv.season)
        assertEquals(3, tv.episode)
        assertTrue(tv.isTvEpisode)

        val movie = OnlineSubtitleFinder.parseMediaQuery("Dune.Part.Two.2024.2160p.HDR.mkv")
        assertEquals("Dune Part Two", movie.title)
        assertEquals(2024, movie.year)
        assertFalse(movie.isTvEpisode)

        assertEquals("es", OnlineSubtitleFinder.mapLanguageToIso2("Spanish"))
        assertEquals("el", OnlineSubtitleFinder.mapLanguageToIso2("Greek"))
        assertEquals("cs", OnlineSubtitleFinder.mapLanguageToIso2("Czech"))
        assertEquals("pl", OnlineSubtitleFinder.mapLanguageToIso2("Polish"))
        assertEquals("pt", OnlineSubtitleFinder.mapLanguageToIso2("Portuguese"))
        assertEquals("ja", OnlineSubtitleFinder.mapLanguageToIso2("ja"))

        val showId = OnlineSubtitleFinder.parseGestdownShowId(
            """{"shows":[{"id":"abc-123","name":"Severance"}]}""",
        )
        assertNotNull(showId)
        assertEquals("abc-123", showId)

        val gdSubs = OnlineSubtitleFinder.parseGestdownSubtitles(
            """{"matchingSubtitles":[{"subtitleId":"sub1","version":"WEB-DL","language":"English","hearingImpaired":true,"downloadUri":"/subtitles/download/sub1"}]}""",
            "English",
        )
        assertEquals(1, gdSubs.size)
        assertEquals("gestdown", gdSubs[0].provider)
        assertTrue(gdSubs[0].hearingImpaired)

        val osSubs = OnlineSubtitleFinder.parseOpenSubtitlesResponse(
            """{"data":[{"attributes":{"language":"en","release":"Dune.2024.1080p","hearing_impaired":false,"files":[{"file_id":4242,"file_name":"dune.srt"}]}}]}""",
        )
        assertEquals(1, osSubs.size)
        assertEquals("opensubtitles", osSubs[0].provider)
        assertEquals("4242", osSubs[0].downloadId)
    }
}

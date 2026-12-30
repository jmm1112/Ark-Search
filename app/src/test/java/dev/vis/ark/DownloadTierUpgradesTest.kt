package dev.vis.ark

import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.DownloadRules
import dev.vis.ark.media.OnlineSubtitleFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val autoSmall = DownloadEngine.resolveConnections(0, 2L * 1024L * 1024L)
        val autoMedium = DownloadEngine.resolveConnections(0, 20L * 1024L * 1024L)
        val autoLarge = DownloadEngine.resolveConnections(0, 300L * 1024L * 1024L)
        assertTrue(autoSmall in 1..4)
        assertTrue(autoMedium in 4..12)
        assertTrue(autoLarge in 8..16)
        assertEquals(4, DownloadEngine.resolveConnections(4, 100L * 1024L * 1024L))
        assertEquals(8, DownloadEngine.resolveConnections(8, 100L * 1024L * 1024L))
        assertEquals(16, DownloadEngine.resolveConnections(16, 100L * 1024L * 1024L))
        assertEquals(16, DownloadEngine.resolveConnections(32, 100L * 1024L * 1024L))
        assertEquals("Auto", DownloadRules.formatConnectionsLabel(0))
        assertEquals("16x", DownloadRules.formatConnectionsLabel(16))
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

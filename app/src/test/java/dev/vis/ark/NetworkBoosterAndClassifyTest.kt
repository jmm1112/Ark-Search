package dev.vis.ark

import dev.vis.ark.browser.Downloads
import dev.vis.ark.media.MediaCollection
import dev.vis.ark.media.collectionFor
import dev.vis.ark.net.NetworkBooster
import dev.vis.ark.player.MediaViewerKind
import dev.vis.ark.player.PlayerUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkBoosterAndClassifyTest {

    // ---------------------------------------------------------------- Downloader Classification & MIME Fixes

    @Test
    fun pngMislabeledAsVideoGoesToImages() {
        assertEquals(Downloads.Category.Images, Downloads.classify("photo.png", "video/mp4"))
        assertEquals(
            "image/png",
            Downloads.resolveOpenMimeType("photo.png", "video/mp4", mimeForExtension = { null }),
        )
        assertEquals(MediaViewerKind.IMAGE, PlayerUtils.classifyViewerKind("photo.png", "video/mp4"))
        assertEquals(MediaCollection.PICTURES, collectionFor(null, "video/mp4", "photo.png"))
    }

    @Test
    fun epubMislabeledAsZipGoesToDocuments() {
        assertEquals(Downloads.Category.Documents, Downloads.classify("book.epub", "application/zip"))
        assertEquals(
            "application/epub+zip",
            Downloads.resolveOpenMimeType("book.epub", "application/zip", mimeForExtension = { null }),
        )
    }

    @Test
    fun videoAndAudioExtensionsBeatWrongMime() {
        assertEquals(Downloads.Category.Videos, Downloads.classify("clip.mkv", "image/jpeg"))
        assertEquals(Downloads.Category.Audio, Downloads.classify("song.flac", "application/octet-stream"))
        assertEquals(MediaCollection.MOVIES, collectionFor(null, "image/png", "clip.mp4"))
        assertEquals(MediaCollection.MUSIC, collectionFor(null, "video/mp4", "track.m4a"))
    }

    @Test
    fun svgAndIcoAreNotClassifiedAsViewerImages() {
        assertEquals(null, PlayerUtils.classifyViewerKind("icon.svg", "image/svg+xml"))
        assertEquals(null, PlayerUtils.classifyViewerKind("favicon.ico", "image/x-icon"))
    }

    // ---------------------------------------------------------------- Network Booster Eligibility & Caps

    @Test
    fun eligibilityChecksAllSafetyGuards() {
        assertFalse(
            NetworkBooster.evaluateEligibility(
                enabled = false, isPrivate = false, pauseInPrivate = true,
                batteryPercent = 80, isCharging = false, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        assertFalse(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = true, pauseInPrivate = true,
                batteryPercent = 80, isCharging = false, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        assertTrue(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = true, pauseInPrivate = false,
                batteryPercent = 80, isCharging = false, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        assertFalse(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = false, pauseInPrivate = true,
                batteryPercent = 12, isCharging = false, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        assertTrue(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = false, pauseInPrivate = true,
                batteryPercent = 12, isCharging = true, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        assertFalse(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = false, pauseInPrivate = true,
                batteryPercent = 90, isCharging = true, thermalHot = true,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = 0,
            ).allowed,
        )
        val capBytes = 500L * 1024L * 1024L
        assertFalse(
            NetworkBooster.evaluateEligibility(
                enabled = true, isPrivate = false, pauseInPrivate = true,
                batteryPercent = 90, isCharging = false, thermalHot = false,
                batteryThermalGuard = true, capMb = 500, usedBytesToday = capBytes,
            ).allowed,
        )
    }

    @Test
    fun cellularBudgetHonorsCapAndUnlimited() {
        val used = 200L * 1024L * 1024L
        assertTrue(NetworkBooster.isCellularBudgetAvailable(250, used))
        assertFalse(NetworkBooster.isCellularBudgetAvailable(250, 250L * 1024L * 1024L))
        assertTrue(NetworkBooster.isCellularBudgetAvailable(0, 99L * 1024L * 1024L * 1024L))
    }

    // ---------------------------------------------------------------- Dynamic Weighted Scheduler

    @Test
    fun schedulerProbesUnmeasuredLinkThenWeightsByThroughput() {
        // Idle unmeasured secondary link gets probed first
        assertEquals(
            1,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(4_000_000L, 0L),
                activeCounts = intArrayOf(1, 0),
            ),
        )
        // Faster link (4 MB/s with 1 active) beats slower link (1 MB/s with 0 active): 2/4 = 0.5 < 1/1 = 1.0
        assertEquals(
            0,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(4_000_000L, 1_000_000L),
                activeCounts = intArrayOf(1, 0),
            ),
        )
        // Allowed mask skips IP-locked secondary link
        assertEquals(
            0,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(1_000_000L, 8_000_000L),
                activeCounts = intArrayOf(3, 0),
                allowed = booleanArrayOf(true, false),
            ),
        )
        // All disallowed returns -1
        assertEquals(
            -1,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(1_000_000L),
                activeCounts = intArrayOf(0),
                allowed = booleanArrayOf(false),
            ),
        )
    }

    @Test
    fun ipLockDetectionAndRateFormatting() {
        assertTrue(NetworkBooster.isIpLockError(401))
        assertTrue(NetworkBooster.isIpLockError(403))
        assertTrue(NetworkBooster.isIpLockError(416))
        assertTrue(NetworkBooster.isIpLockError(429))
        assertFalse(NetworkBooster.isIpLockError(206))
        assertFalse(NetworkBooster.isIpLockError(500))
        assertFalse(NetworkBooster.isIpLockError(null))

        assertEquals("0 B/s", NetworkBooster.formatRateShort(0L))
        assertEquals("512 KB/s", NetworkBooster.formatRateShort(512L * 1024L))
        assertEquals("2.5 MB/s", NetworkBooster.formatRateShort((2.5 * 1024 * 1024).toLong()))
        assertEquals("1.25 GB/s", NetworkBooster.formatRateShort((1.25 * 1024 * 1024 * 1024).toLong()))

        assertEquals("0.00" to "MB/s", NetworkBooster.formatRateMbOrGb(0L))
        assertEquals("5.50" to "MB/s", NetworkBooster.formatRateMbOrGb((5.5 * 1024 * 1024).toLong()))
        assertEquals("1.50" to "GB/s", NetworkBooster.formatRateMbOrGb((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("0" to "B/s", NetworkBooster.formatRateDynamic(0L))
        assertEquals("640" to "B/s", NetworkBooster.formatRateDynamic(640L))
        assertEquals("512" to "KB/s", NetworkBooster.formatRateDynamic(512L * 1024L))
        assertEquals("2.5" to "MB/s", NetworkBooster.formatRateDynamic((2.5 * 1024 * 1024).toLong()))
        assertEquals("1.50" to "GB/s", NetworkBooster.formatRateDynamic((1.5 * 1024 * 1024 * 1024).toLong()))

        val agg = NetworkBooster.aggregateLiveSpeeds(
            listOf(
                listOf(
                    NetworkBooster.LinkSpeed(NetworkBooster.LinkKind.WIFI, 2_000_000L),
                    NetworkBooster.LinkSpeed(NetworkBooster.LinkKind.CELLULAR, 1_000_000L),
                ),
                listOf(
                    NetworkBooster.LinkSpeed(NetworkBooster.LinkKind.WIFI, 3_000_000L),
                ),
            ),
        )
        assertEquals(5_000_000L, agg[NetworkBooster.LinkKind.WIFI])
        assertEquals(1_000_000L, agg[NetworkBooster.LinkKind.CELLULAR])
        assertEquals(null, agg[NetworkBooster.LinkKind.ETHERNET])
    }

    @Test
    fun guaranteeActivePerLinkPreventsStarvationAcrossTwoAndThreeLinks() {
        // 2 links: Wi-Fi 10 MB/s (1 active) vs Mobile 2 MB/s (0 active) -> Mobile must get picked
        assertEquals(
            1,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(10_000_000L, 2_000_000L),
                activeCounts = intArrayOf(1, 0),
                guaranteeActivePerLink = true,
            ),
        )
        // 3 links: Ethernet 20 MB/s (1 active), Wi-Fi 10 MB/s (0 active), Mobile 2 MB/s (0 active)
        // First idle pick goes to fastest idle link (Wi-Fi), next goes to Mobile so all 3 run at once
        assertEquals(
            1,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(20_000_000L, 10_000_000L, 2_000_000L),
                activeCounts = intArrayOf(1, 0, 0),
                guaranteeActivePerLink = true,
            ),
        )
        assertEquals(
            2,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(20_000_000L, 10_000_000L, 2_000_000L),
                activeCounts = intArrayOf(1, 1, 0),
                guaranteeActivePerLink = true,
            ),
        )
        // Once all 3 are active, weighted scheduling gives extra stream to Ethernet (2/20 < 2/10 < 2/2)
        assertEquals(
            0,
            NetworkBooster.pickWeightedLinkIndex(
                ratesBps = longArrayOf(20_000_000L, 10_000_000L, 2_000_000L),
                activeCounts = intArrayOf(1, 1, 1),
                guaranteeActivePerLink = true,
            ),
        )
    }

    @Test
    fun smoothedRateHoldsPausesDecaysAndBlendsEma() {
        // First sample uses raw speed directly
        assertEquals(4_000_000L, NetworkBooster.computeSmoothedRate(0.0, 4_000_000.0, 0L))
        // Subsequent active sample blends 0.58 * prev + 0.42 * raw
        assertEquals(3_160_000L, NetworkBooster.computeSmoothedRate(4_000_000.0, 2_000_000.0, 0L))
        // Short TCP pause (< 1200ms) holds speed cleanly instead of dropping to 0
        assertEquals(4_000_000L, NetworkBooster.computeSmoothedRate(4_000_000.0, 0.0, 800L))
        // Medium idle (1200..3499ms) decays smoothly by half
        assertEquals(2_000_000L, NetworkBooster.computeSmoothedRate(4_000_000.0, 0.0, 2_000L))
        // Extended stall (>= 3500ms) ramps cleanly to 0
        assertEquals(0L, NetworkBooster.computeSmoothedRate(4_000_000.0, 0.0, 3_500L))
    }

    @Test
    fun hardIpLockDistinguishesRateLimit429() {
        assertTrue(NetworkBooster.isHardIpLockError(401))
        assertTrue(NetworkBooster.isHardIpLockError(403))
        assertTrue(NetworkBooster.isHardIpLockError(416))
        assertFalse(NetworkBooster.isHardIpLockError(429))
        assertFalse(NetworkBooster.isHardIpLockError(503))
        assertFalse(NetworkBooster.isHardIpLockError(null))
    }
}

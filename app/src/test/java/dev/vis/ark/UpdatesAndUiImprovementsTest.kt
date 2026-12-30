package dev.vis.ark

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.ui.InterfaceDensity
import dev.vis.ark.ui.UI_SCALE_MAX
import dev.vis.ark.ui.UI_SCALE_MIN
import dev.vis.ark.ui.computeDeckCardTransform
import dev.vis.ark.ui.tabCardWidthDp
import dev.vis.ark.update.Release
import dev.vis.ark.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesAndUiImprovementsTest {

    // ------------------------------------------------------------------ Tablet Card Sizing & 120-144 Hz Deck

    @Test
    fun tabCardWidthDpStaysProportionalOnPhonesAndCapsCleanlyOnTabletsAndLandscape() {
        // Compact phone (360 x 720)
        val compact = tabCardWidthDp(availableWidthDp = 360f, availableHeightDp = 720f)
        assertTrue("Expected ~266dp on 360dp phone, got $compact", compact in 250f..280f)

        // Standard phone (412 x 860)
        val phone = tabCardWidthDp(availableWidthDp = 412f, availableHeightDp = 860f)
        assertTrue("Expected ~305dp on 412dp phone, got $phone", phone in 290f..320f)

        // Foldable / tablet portrait (600+ dp wide): capped so card doesn't span whole screen
        val tablet600 = tabCardWidthDp(availableWidthDp = 600f, availableHeightDp = 960f)
        val tablet900 = tabCardWidthDp(availableWidthDp = 900f, availableHeightDp = 1200f)
        assertEquals(380f, tablet600, 0.01f)
        assertEquals(380f, tablet900, 0.01f)

        // Short landscape / split-screen (800 x 360): height-safe so card + header never clip
        val landscape = tabCardWidthDp(availableWidthDp = 800f, availableHeightDp = 360f)
        assertTrue("Expected <= 195dp on 360dp tall landscape, got $landscape", landscape <= 195f)
        assertTrue(landscape >= 180f)
    }

    @Test
    fun computeDeckCardTransformLayersCardsCleanlyWithMonotonicOverlapAndDepth() {
        val cardW = 1000f
        val cascadePx = 12f

        val center = computeDeckCardTransform(signedDistance = 0f, cardWidthPx = cardW, cascadeStepPx = cascadePx)
        assertEquals(1f, center.scale, 0.0001f)
        assertEquals(1f, center.alpha, 0.0001f)
        assertEquals(0f, center.translationX, 0.0001f)
        assertEquals(0f, center.translationY, 0.0001f)
        assertEquals(0f, center.zIndex, 0.0001f)

        val right1 = computeDeckCardTransform(signedDistance = 1f, cardWidthPx = cardW, cascadeStepPx = cascadePx)
        val left1 = computeDeckCardTransform(signedDistance = -1f, cardWidthPx = cardW, cascadeStepPx = cascadePx)
        val right2 = computeDeckCardTransform(signedDistance = 2f, cardWidthPx = cardW, cascadeStepPx = cascadePx)

        // Neighboring cards tuck inward toward center and step back in scale, alpha, and z-order.
        assertTrue(right1.translationX < 0f)
        assertTrue(left1.translationX > 0f)
        assertEquals(-right1.translationX, left1.translationX, 0.001f)
        assertEquals(right1.scale, left1.scale, 0.001f)
        assertTrue(center.zIndex > right1.zIndex && right1.zIndex > right2.zIndex)
        assertTrue(center.scale > right1.scale && right1.scale > right2.scale)
        assertTrue(center.alpha > right1.alpha && right1.alpha > right2.alpha)

        // Visual horizontal centers remain strictly ordered (slot offset + tuck).
        val visualX0 = 0f * cardW + center.translationX
        val visualX1 = 1f * cardW + right1.translationX
        val visualX2 = 2f * cardW + right2.translationX
        assertTrue(visualX0 < visualX1 && visualX1 < visualX2)
    }

    // ------------------------------------------------------------------ Updater Fallback & Repo Pinning

    @Test
    fun updaterRemainsPinnedToForkRepoAndSupportsWebRedirectFallback() {
        assertEquals("jmm1112/Ark-Search", BuildConfig.UPDATE_REPO)
        assertEquals("https://github.com/jmm1112/Ark-Search/releases/latest", Updater.LATEST_PAGE)

        val apiRel = Release("2.1.0", "notes", "https://github.com/jmm1112/Ark-Search/releases/download/v2.1.0/app-release.apk", 10L, "https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0")
        val webRel = Release("2.1.0", "", "https://github.com/jmm1112/Ark-Search/releases/download/v2.1.0/Ark.apk", 10L, "https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0")

        // Uses API when available
        assertEquals(apiRel, Updater.fetchLatest(api = { apiRel }, web = { webRel }))
        // Falls back to GitHub Releases web redirect when API fails
        assertEquals(webRel, Updater.fetchLatest(api = { error("HTTP 403") }, web = { webRel }))
    }

    @Test
    fun parseReleaseFromRedirectValidatesForkRepoHostAndStableTag() {
        val valid = Updater.parseReleaseFromRedirect("https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0")
        assertNotNull(valid)
        assertEquals("2.1.0", valid!!.first)
        assertEquals("https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0", valid.second)

        val validNoPrefix = Updater.parseReleaseFromRedirect("https://github.com/jmm1112/Ark-Search/releases/tag/2.1.0")
        assertNotNull(validNoPrefix)
        assertEquals("2.1.0", validNoPrefix!!.first)
        assertEquals("https://github.com/jmm1112/Ark-Search/releases/tag/2.1.0", validNoPrefix.second)

        val validRelative = Updater.parseReleaseFromRedirect("/jmm1112/Ark-Search/releases/tag/v2.1.3?foo=bar")
        assertNotNull(validRelative)
        assertEquals("2.1.3", validRelative!!.first)
        assertEquals("https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.3", validRelative.second)

        // Rejects upstream/other repos, non-HTTPS, external hosts, and pre-release tags
        assertNull(Updater.parseReleaseFromRedirect("https://github.com/visiuun/ark-browser/releases/tag/v2.1.0"))
        assertNull(Updater.parseReleaseFromRedirect("https://github.com/other/ark-browser/releases/tag/v2.1.0"))
        assertNull(Updater.parseReleaseFromRedirect("http://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0"))
        assertNull(Updater.parseReleaseFromRedirect("https://evil.example/jmm1112/Ark-Search/releases/tag/v2.1.0"))
        assertNull(Updater.parseReleaseFromRedirect("https://github.com/jmm1112/Ark-Search/releases/tag/v2.1.0-rc1"))
    }

    @Test
    fun updaterCandidatesCoverAbiForkNamesAndRefreshCadence() {
        val candidates = Updater.apkCandidateNames(arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("Ark-arm64-v8a.apk", candidates.first())
        assertTrue("Ark-Search-arm64-v8a.apk" in candidates)
        assertTrue("Ark.apk" in candidates)
        assertTrue("Ark-Search.apk" in candidates)
        assertTrue("Ark-universal.apk" in candidates)
        assertTrue("Ark-Search-universal.apk" in candidates)
        assertTrue("app-release.apk" in candidates)

        val now = 1_700_000_000_000L
        val min = 60_000L

        // Cold app open checks immediately without waiting for the cooldown interval
        assertTrue(Updater.isDue(now, lastSuccess = now - 2 * min, lastFailure = 0L, firstCheckInSession = true))

        // Failed check waits 15 minutes within an active session
        assertFalse(Updater.isDue(now, lastSuccess = now - 90 * min, lastFailure = now - 14 * min, firstCheckInSession = false))
        assertTrue(Updater.isDue(now, lastSuccess = now - 90 * min, lastFailure = now - 15 * min, firstCheckInSession = false))

        // Successful check refreshes every hour while the app stays open
        assertFalse(Updater.isDue(now, lastSuccess = now - 59 * min, lastFailure = 0L, firstCheckInSession = false))
        assertTrue(Updater.isDue(now, lastSuccess = now - 60 * min, lastFailure = 0L, firstCheckInSession = false))
    }

    @Test
    fun updaterPersistsCachedReleaseJsonAndDeduplicatesNotifications() {
        val rel = Release(
            version = "1.2.2",
            notes = "## What's New\n- Faster updates\n- Better `size` display",
            apkUrl = "https://github.com/jmm1112/Ark-Search/releases/download/v1.2.2/Ark-arm64-v8a.apk",
            apkSize = 84_512_345L,
            page = "https://github.com/jmm1112/Ark-Search/releases/tag/v1.2.2",
        )
        val encoded = Updater.encodeReleaseJson(rel)
        assertEquals(rel, Updater.decodeReleaseJson(encoded))
        assertNull(Updater.decodeReleaseJson(""))
        assertNull(Updater.decodeReleaseJson("{}"))

        assertTrue(Updater.shouldNotify("1.2.2", ""))
        assertTrue(Updater.shouldNotify("1.2.2", "1.2.1"))
        assertFalse(Updater.shouldNotify("1.2.2", "1.2.2"))
        assertFalse(Updater.shouldNotify("", ""))

        val summary = Updater.summarizeReleaseNotes(rel.notes)
        assertEquals("What's New · Faster updates · Better size display", summary)

        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateCachedRelease"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateNotifiedVersion"))
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("updateIncludePreRelease"))
    }

    @Test
    fun updaterHandlesPreReleaseOrderingFilteringAndPersistence() {
        assertTrue(Updater.isNewer("1.3.0-beta.1", "1.2.9"))
        assertTrue(Updater.isNewer("1.3.0-beta.2", "1.3.0-beta.1"))
        assertTrue(Updater.isNewer("1.3.0-beta.10", "1.3.0-beta.2"))
        assertTrue(Updater.isNewer("1.3.0", "1.3.0-beta.1"))
        assertFalse(Updater.isNewer("1.3.0-beta.1", "1.3.0"))
        assertFalse(Updater.isNewer("1.2.9-rc.1", "1.2.9"))

        val preRel = Release(
            version = "1.3.0-beta.1",
            notes = "Preview notes",
            apkUrl = "https://github.com/jmm1112/Ark-Search/releases/download/v1.3.0-beta.1/Ark-arm64-v8a.apk",
            apkSize = 90_000_000L,
            page = "https://github.com/jmm1112/Ark-Search/releases/tag/v1.3.0-beta.1",
            isPreRelease = true,
        )
        assertEquals(preRel, Updater.decodeReleaseJson(Updater.encodeReleaseJson(preRel)))
        assertFalse(Updater.isEligibleRelease(preRel, installedVersion = "1.2.9", includePreReleases = false))
        assertTrue(Updater.isEligibleRelease(preRel, installedVersion = "1.2.9", includePreReleases = true))
        assertFalse(Updater.isEligibleRelease(preRel, installedVersion = "1.3.0", includePreReleases = true))

        val rawReleases = """
            [
              {
                "tag_name": "v2.0.0-alpha.1",
                "draft": true,
                "prerelease": true,
                "body": "Draft build",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v2.0.0-alpha.1",
                "assets": [{"name": "Ark-arm64-v8a.apk", "browser_download_url": "https://example.com/draft.apk", "size": 100}]
              },
              {
                "tag_name": "v1.3.0-beta.1",
                "draft": false,
                "prerelease": true,
                "body": "Beta build",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v1.3.0-beta.1",
                "assets": [{"name": "Ark-arm64-v8a.apk", "browser_download_url": "https://example.com/beta.apk", "size": 200}]
              },
              {
                "tag_name": "v1.2.9",
                "draft": false,
                "prerelease": false,
                "body": "Stable build",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v1.2.9",
                "assets": [{"name": "Ark-arm64-v8a.apk", "browser_download_url": "https://example.com/stable.apk", "size": 300}]
              }
            ]
        """.trimIndent()
        val abis = arrayOf("arm64-v8a")
        val stableOnly = Updater.pickLatestReleaseFromJson(rawReleases, includePreReleases = false, abis = abis)
        assertEquals("1.2.9", stableOnly?.version)
        assertFalse(stableOnly?.isPreRelease ?: true)

        val withPre = Updater.pickLatestReleaseFromJson(rawReleases, includePreReleases = true, abis = abis)
        assertEquals("1.3.0-beta.1", withPre?.version)
        assertTrue(withPre?.isPreRelease == true)
    }

    @Test
    fun updaterParsesChangelogChronologicallyAndFormatsDates() {
        val raw = """
            [
              {
                "tag_name": "v1.2.8",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-20T10:00:00Z",
                "body": "- Earlier release",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v1.2.8",
                "assets": []
              },
              {
                "tag_name": "v2.0.0-draft",
                "draft": true,
                "prerelease": true,
                "published_at": "2026-12-27T12:00:00Z",
                "body": "Hidden draft",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v2.0.0-draft",
                "assets": []
              },
              {
                "tag_name": "v1.3.0-beta.1",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-27T08:00:00Z",
                "body": "Beta notes",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v1.3.0-beta.1",
                "assets": []
              },
              {
                "tag_name": "v1.2.9",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-26T09:00:00Z",
                "body": "## Highlights\n- New About & Changelog",
                "html_url": "https://github.com/jmm1112/Ark-Search/releases/tag/v1.2.9",
                "assets": []
              }
            ]
        """.trimIndent()

        val stable = Updater.parseChangelogFromJson(raw, includePreReleases = false)
        assertEquals(listOf("1.2.9", "1.2.8"), stable.map { it.version })

        val all = Updater.parseChangelogFromJson(raw, includePreReleases = true)
        assertEquals(listOf("1.3.0-beta.1", "1.2.9", "1.2.8"), all.map { it.version })
        assertTrue(all.first().isPreRelease)

        assertEquals("", Updater.formatReleaseDate(""))
        assertTrue(Updater.formatReleaseDate("2026-12-26T09:00:00Z").contains("2026"))
        assertEquals("2026-12-26", Updater.formatReleaseDate("2026-12-26-invalid"))
    }

    @Test
    fun updaterParsesSha256AndVerifiesPortabilityOfSyncAndBackupPrefs() {
        val hash = "a".repeat(64)
        val other = "b".repeat(64)
        assertEquals(hash, dev.vis.ark.update.UpdateDownloader.parseSha256Text("$hash  Ark-arm64-v8a.apk\n", "Ark-arm64-v8a.apk"))
        assertEquals(hash, dev.vis.ark.update.UpdateDownloader.parseSha256Text("$other  other.apk\n$hash *Ark-arm64-v8a.apk\n", "Ark-arm64-v8a.apk"))
        assertEquals(hash, dev.vis.ark.update.UpdateDownloader.parseSha256Text(hash.uppercase(), "Ark-arm64-v8a.apk"))
        assertNull(dev.vis.ark.update.UpdateDownloader.parseSha256Text("not-a-hash  Ark.apk", "Ark.apk"))
        assertNull(dev.vis.ark.update.UpdateDownloader.parseSha256Text(""))

        // Portable prefs (included in Local Sync & encrypted .arkbackup)
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("autoUpdate"))
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("updateIncludePreRelease"))
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("updateWifiOnly"))

        // Device-local updater cache/bookkeeping (excluded from sync & backup)
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateEtag"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateEtagChannel"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateChangelogEtag"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateDownloadedVersion"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("updateDownloadedSha256"))
    }

    @Test
    fun updaterResumeStateStorageCheckEtaAndPartialChunkAccountingWork() {
        val state = dev.vis.ark.update.ResumeState(
            version = "1.3.8",
            url = "https://github.com/jmm1112/Ark-Search/releases/download/v1.3.8/Ark-arm64-v8a.apk",
            total = 84_000_000L,
            mode = "parts",
            completedChunks = setOf(0, 2, 5),
            partialChunks = mapOf(1 to 1_500_000L, 3 to 750_000L),
        )
        val encoded = dev.vis.ark.update.UpdateDownloader.encodeResumeState(state)
        assertEquals(state, dev.vis.ark.update.UpdateDownloader.decodeResumeState(encoded))
        assertNull(dev.vis.ark.update.UpdateDownloader.decodeResumeState("{}"))

        // Legacy state JSON without partialChunks still decodes cleanly.
        val legacyJson = """{"version":"1.3.8","url":"https://example.com/a.apk","total":175000000,"mode":"parts","completedChunks":[]}"""
        val decodedLegacy = dev.vis.ark.update.UpdateDownloader.decodeResumeState(legacyJson)
        assertNotNull(decodedLegacy)
        assertEquals(emptyMap<Int, Long>(), decodedLegacy!!.partialChunks)

        // 0 completed chunks, but 8 active connections each downloaded 2 MiB (~9% of 175 MB APK):
        // resumable bytes must reflect all 16 MiB instead of resetting to 0.
        val earlyPartialState = dev.vis.ark.update.ResumeState(
            version = "1.3.8",
            url = "https://example.com/a.apk",
            total = 175_000_000L,
            mode = "parts",
            completedChunks = emptySet(),
            partialChunks = (0..7).associateWith { 2L * 1024 * 1024 },
        )
        assertEquals(16L * 1024 * 1024, dev.vis.ark.update.UpdateDownloader.computeResumablePartBytes(earlyPartialState))

        assertFalse(dev.vis.ark.update.UpdateDownloader.hasEnoughStorage(availableBytes = 100L * 1024 * 1024, apkSize = 80L * 1024 * 1024))
        assertTrue(dev.vis.ark.update.UpdateDownloader.hasEnoughStorage(availableBytes = 250L * 1024 * 1024, apkSize = 80L * 1024 * 1024))
        assertTrue(dev.vis.ark.update.UpdateDownloader.hasEnoughStorage(availableBytes = 110L * 1024 * 1024, apkSize = 80L * 1024 * 1024, alreadyDownloaded = 70L * 1024 * 1024))

        assertEquals("", Updater.formatEta(-1L))
        assertEquals("45s", Updater.formatEta(45L))
        assertEquals("2m 5s", Updater.formatEta(125L))
        assertEquals("1h 10m", Updater.formatEta(4200L))

        val rel = Release("1.3.8", "notes", "https://example.com/a.apk", 100L, "https://example.com", sha256 = "c".repeat(64))
        assertEquals(rel, Updater.decodeReleaseJson(Updater.encodeReleaseJson(rel)))
        assertTrue(Updater.isEligibleRelease(rel, installedVersion = "1.3.7", includePreReleases = false))
        assertFalse(Updater.isEligibleRelease(rel, installedVersion = "1.3.8", includePreReleases = false))
    }

    @Test
    fun multiPartDownloadPausesBelowTwentyPercentAndResumesExactBytesToValidSha256() {
        val totalSize = 16 * 1024 * 1024 // 4 x 4 MiB chunks
        val payload = ByteArray(totalSize) { i -> ((i * 31 + (i ushr 12)) and 0xFF).toByte() }
        val expectedSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload).joinToString("") { "%02x".format(it) }

        val serverRunning = java.util.concurrent.atomic.AtomicBoolean(true)
        val throttleWrites = java.util.concurrent.atomic.AtomicBoolean(true)
        val server = java.net.ServerSocket(0, 32, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = kotlin.concurrent.thread {
            while (serverRunning.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                kotlin.concurrent.thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(':').trim()
                            }
                        }
                        val out = s.getOutputStream()
                        val match = Regex("""bytes=(\d+)-(\d*)""").find(rangeHeader.orEmpty())
                        val start = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                        val end = match?.groupValues?.get(2)?.toLongOrNull() ?: (totalSize - 1L)
                        val clampedStart = start.coerceIn(0L, totalSize - 1L).toInt()
                        val clampedEnd = end.coerceIn(clampedStart.toLong(), totalSize - 1L).toInt()
                        val len = clampedEnd - clampedStart + 1
                        val headers = buildString {
                            append("HTTP/1.1 206 Partial Content\r\n")
                            append("Content-Length: $len\r\n")
                            append("Content-Range: bytes $clampedStart-$clampedEnd/$totalSize\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(headers.toByteArray(Charsets.US_ASCII))
                        var offset = clampedStart
                        val step = 64 * 1024
                        while (offset <= clampedEnd && serverRunning.get()) {
                            val n = minOf(step, clampedEnd - offset + 1)
                            runCatching {
                                out.write(payload, offset, n)
                                out.flush()
                            }.onFailure { return@thread }
                            offset += n
                            if (throttleWrites.get()) Thread.sleep(3)
                        }
                    }
                }
            }
        }

        val tempDir = java.nio.file.Files.createTempDirectory("ark_upd_resume_test").toFile()
        try {
            val rel = Release(
                version = "1.3.8",
                notes = "notes",
                apkUrl = "http://127.0.0.1:${server.localPort}/Ark.apk",
                apkSize = totalSize.toLong(),
                page = "https://example.com",
            )
            // Phase 1: Cancel around ~12% (before ANY 4 MiB chunk finishes)
            val s1 = dev.vis.ark.update.UpdateDownloader.Session()
            var cancelledEarly = false
            try {
                dev.vis.ark.update.UpdateDownloader.downloadToDir(tempDir, rel, "ArkTest/1.0", s1) { p ->
                    if (p.downloadedBytes >= 1_500_000L) {
                        s1.cancel()
                    }
                }
            } catch (_: dev.vis.ark.update.DownloadCancelledException) {
                cancelledEarly = true
            }
            assertTrue("Expected early pause exception", cancelledEarly)

            val savedState = dev.vis.ark.update.UpdateDownloader.readResumeStateInDir(tempDir)
            assertNotNull(savedState)
            val resumable = dev.vis.ark.update.UpdateDownloader.resumableBytesForDir(tempDir, rel)
            assertTrue("Expected >= 1.4 MiB saved despite < 25% pause, got $resumable", resumable >= 1_400_000L)
            assertTrue("Partial chunks map should record active progress", savedState!!.partialChunks.isNotEmpty())

            // Phase 2: Resume at full speed and ensure it continues from >= resumable bytes and completes intact
            throttleWrites.set(false)
            var firstResumeBytes = -1L
            val s2 = dev.vis.ark.update.UpdateDownloader.Session()
            val outApk = dev.vis.ark.update.UpdateDownloader.downloadToDir(tempDir, rel, "ArkTest/1.0", s2) { p ->
                if (firstResumeBytes < 0L) firstResumeBytes = p.downloadedBytes
            }
            assertTrue("Resume started at $firstResumeBytes instead of saved $resumable", firstResumeBytes >= resumable)
            assertEquals(totalSize.toLong(), outApk.length())
            assertEquals(expectedSha, dev.vis.ark.update.UpdateDownloader.computeFileSha256(outApk))
        } finally {
            serverRunning.set(false)
            runCatching { server.close() }
            runCatching { acceptThread.join(1000) }
            tempDir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ Independent Interface Text Scaling

    @Test
    fun interfaceDensityScalesLayoutAndTextIndependentlyWithoutDrifting() {
        val system = Density(density = 3f, fontScale = 1f)
        val compactUiFullText = InterfaceDensity(system, layout = 0.75f, text = 1.0f)
        with(compactUiFullText) {
            // Layout dp shrinks to 75%: 16 * 3 * 0.75 = 36 px
            assertEquals(36f, 16.dp.toPx(), 0.01f)
            // Interface sp stays at 100%: 16 * 3 * 1.0 = 48 px
            assertEquals(48f, 16.sp.toPx(), 0.01f)
        }

        val systemLargeFont = Density(density = 3f, fontScale = 1.2f)
        val expectedBaseTextPx = with(systemLargeFont) { 16.sp.toPx() }
        val compactUiLargeText = InterfaceDensity(systemLargeFont, layout = 0.75f, text = 1.25f)
        with(compactUiLargeText) {
            assertEquals(36f, 16.dp.toPx(), 0.01f)
            assertEquals(expectedBaseTextPx * 1.25f, 16.sp.toPx(), 0.01f)
            assertEquals(16f, 16.sp.toDp().toSp().value, 0.01f)
        }

        val clamped = InterfaceDensity(system, layout = 0.1f, text = 9f)
        assertEquals(UI_SCALE_MIN, clamped.layoutScale, 0.0001f)
        assertEquals(UI_SCALE_MAX, clamped.textScale, 0.0001f)
    }
}

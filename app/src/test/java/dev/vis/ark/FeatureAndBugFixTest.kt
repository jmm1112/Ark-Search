package dev.vis.ark

import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Tab
import dev.vis.ark.browser.selectFallbackTab
import dev.vis.ark.browser.shouldShowBackgroundMediaPill
import dev.vis.ark.data.Backup
import dev.vis.ark.data.DomainRules
import dev.vis.ark.data.OfflineReader
import dev.vis.ark.data.Saved
import dev.vis.ark.net.Net
import dev.vis.ark.security.AiSettingsPolicy
import dev.vis.ark.sync.LocalSyncMerge
import androidx.compose.ui.graphics.toArgb
import dev.vis.ark.ui.ArkDark
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.BackupReminderPolicy
import dev.vis.ark.ui.MenuLayout
import dev.vis.ark.ui.nextSwitcherPage
import dev.vis.ark.ui.pagerTabKey
import dev.vis.ark.ui.quickToolIds
import dev.vis.ark.ui.tabGridItemIndex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class FeatureAndBugFixTest {

    // ------------------------------------------------------------------ 1. Space-aware fallback tab selection

    @Test
    fun pickFallbackTabPrefersSameSpaceAndIsolatesPrivateTabs() {
        val workA = Tab(1L, private = false, initialUrl = "https://work.example/1").apply { space = 2 }
        val homeB = Tab(2L, private = false, initialUrl = "https://home.example").apply { space = 0 }
        val workC = Tab(3L, private = false, initialUrl = "https://work.example/2").apply { space = 2 }
        val privD = Tab(4L, private = true, initialUrl = "https://private.example").apply { space = 0 }

        val candidates = listOf(workA, homeB, workC, privD)

        // Prefers the latest tab in active space 2 rather than leaking to another space or private tab.
        assertEquals(workC, selectFallbackTab(candidates, private = false, space = 2))
        // When space 9 has no tabs left, falls back to the latest non-private tab.
        assertEquals(workC, selectFallbackTab(candidates, private = false, space = 9))
        // Private close never selects a regular tab.
        assertEquals(privD, selectFallbackTab(candidates, private = true, space = 2))
        assertNull(selectFallbackTab(listOf(workA, homeB), private = true, space = 0))
    }

    // ------------------------------------------------------------------ 2. Download filename sanitization & CD parsing

    @Test
    fun downloadFilenameSanitizationStripsTraversalAndExtractsRfc5987() {
        assertEquals(
            "report 2026.pdf",
            Downloads.extractContentDispositionName("attachment; filename*=UTF-8''report%202026.pdf; filename=\"fallback.pdf\""),
        )
        assertEquals(
            "notes.txt",
            Downloads.extractContentDispositionName("""inline; filename="notes.txt""""),
        )
        assertNull(Downloads.extractContentDispositionName("   "))

        assertEquals(
            "evil.apk",
            Downloads.sanitizeDownloadName("../../../../sdcard/evil.apk", "application/vnd.android.package-archive") { "apk" },
        )
        assertEquals(
            "file_name__.txt",
            Downloads.sanitizeDownloadName("..\\.\\.hidden/file:name\u0000?.txt", "text/plain") { "txt" },
        )
        assertEquals(
            "download.pdf",
            Downloads.sanitizeDownloadName("..", "application/pdf") { "pdf" },
        )
        assertEquals(
            "archive.zip",
            Downloads.sanitizeDownloadName("archive", "application/zip") { "zip" },
        )
    }

    // ------------------------------------------------------------------ 3. AI Master Toggle consistency

    @Test
    fun aiHiddenOverridesBrowseForMeAndPinchWithoutChangingStoredPrefs() {
        val policy = AiSettingsPolicy.visibilityFor(
            aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
            browseForMePref = true,
            aiHidden = true,
        )
        assertFalse(policy.aiEnabled)
        assertFalse(policy.showAiMaster)
        assertFalse(policy.showBrowseForMe)
        assertFalse(policy.showPinchToSummarize)
        assertFalse(AiSettingsPolicy.canUseBrowseForMe(AiSettingsPolicy.STATE_ENABLED, browseForMePref = true, aiHidden = true))
        assertFalse(AiSettingsPolicy.canUsePinchToSummarize(AiSettingsPolicy.STATE_ENABLED, pinchPref = true, aiHidden = true))
    }

    // ------------------------------------------------------------------ 4. Local Sync Bookmarks & Reading List merge

    @Test
    fun mergeSavedItemsUnionsLocalAndRemoteAndAppliesTombstones() {
        val local = listOf(
            Saved.Item(url = "https://kotlinlang.org/", title = "Kotlin", reading = false, folder = "Dev", at = 100L),
            Saved.Item(url = "https://news.ycombinator.com", title = "HN", reading = true, read = true, at = 200L),
            Saved.Item(url = "https://deleted.example", title = "Old", reading = false, at = 50L),
        )
        val remote = listOf(
            Saved.Item(url = "HTTPS://kotlinlang.org", title = "Kotlin Remote", reading = false, folder = "Work", at = 50L),
            Saved.Item(url = "https://developer.android.com", title = "Android Docs", reading = false, folder = "Dev", at = 300L),
        )
        val tombstones = mapOf(LocalSyncMerge.savedKey("https://deleted.example", reading = false) to 90L)

        val merged = LocalSyncMerge.mergeSaved(local, remote, tombstones)
        assertEquals(3, merged.size)
        // Newer local version ("Kotlin", at = 100L) beats older remote (at = 50L).
        assertEquals("Kotlin", merged.first { it.url.contains("kotlinlang", ignoreCase = true) }.title)
        assertTrue(merged.any { !it.reading && it.url == "https://developer.android.com" })
        // Tombstone deleted item at 90L > 50L must be excluded.
        assertFalse(merged.any { it.url == "https://deleted.example" })
    }

    // ------------------------------------------------------------------ 5. Offline Reader HTML & Text extraction

    @Test
    fun offlineReaderExtractsCleanArticleAndComputesReadTime() {
        val bodyParagraph = "Jetpack Compose makes building native Android interfaces declarative, predictable, and easy to reason about across window sizes. ".repeat(6)
        val html = """
            <html>
              <head>
                <title>Fallback Title</title>
                <meta property="og:title" content="Compose Architecture Guide" />
                <meta property="og:site_name" content="Android Dev" />
                <meta name="author" content="Alex" />
                <script>alert('tracking');</script>
                <style>.ad { display: none; }</style>
              </head>
              <body>
                <nav>Home · About · Sign in</nav>
                <article>
                  <h1>Compose Architecture Guide</h1>
                  <h2>State Hoisting</h2>
                  <p>$bodyParagraph</p>
                  <p>Keeping UI stateless improves testability and reuse.</p>
                </article>
                <footer>Copyright 2026</footer>
              </body>
            </html>
        """.trimIndent()

        val snap = OfflineReader.extractArticleFromHtml(
            html = html,
            url = "https://developer.android.com/compose",
            fallbackTitle = "Unused",
            nowMs = 1_700_000_000_000L,
        )
        assertEquals("Compose Architecture Guide", snap.title)
        assertEquals("Android Dev", snap.siteName)
        assertEquals("Alex", snap.byline)
        assertTrue(snap.wordCount >= 80)
        assertTrue(snap.readMinutes >= 1)
        val joined = snap.blocks.joinToString("\n") { it.text }
        assertFalse(joined.contains("tracking"))
        assertFalse(joined.contains("Sign in"))
        assertFalse(joined.contains("Copyright 2026"))
        assertTrue(snap.blocks.any { it.heading && it.text == "State Hoisting" })
        assertTrue(joined.contains("Stateless".lowercase(), ignoreCase = true))

        val fromText = OfflineReader.extractArticleFromText(
            text = "Why Local First Matters\n\nKeeping offline copies on device guarantees instant loading without cell service.\n\nFast Recovery\nSecond paragraph content.",
            url = "https://example.org/post",
            title = "Why Local First Matters",
            siteName = "example.org",
            nowMs = 1_700_000_000_000L,
        )
        assertEquals("Why Local First Matters", fromText.title)
        assertTrue(fromText.blocks.any { !it.heading && it.text.contains("instant loading") })
        assertTrue(fromText.blocks.any { it.heading && it.text == "Fast Recovery" })
    }

    // ------------------------------------------------------------------ 6. Smart Link Routing (DomainRules)

    @Test
    fun domainRulesNormalizeHostsAndResolveDestinationWithOverrides() {
        assertEquals("github.com", DomainRules.normalizeHost("https://www.GitHub.com:443/visiuun/ark-browser?tab=1"))
        assertEquals("news.ycombinator.com", DomainRules.normalizeHost("  news.ycombinator.com/newest  "))

        val rulesJson = DomainRules.serializeMap(
            mapOf(
                "private.example" to DomainRules.CODE_PRIVATE,
                "github.com" to 3,
                "deletedspace.example" to 99,
            ),
        )

        val privDest = DomainRules.resolveDestination(
            url = "https://www.private.example/login",
            explicitPrivate = false,
            spaceOverride = null,
            handover = false,
            rulesJson = rulesJson,
            spaceExists = { it == 3 },
        )
        assertEquals(DomainRules.Destination(private = true, space = 0), privDest)

        val spaceDest = DomainRules.resolveDestination(
            url = "https://github.com/visiuun/ark-browser",
            explicitPrivate = false,
            spaceOverride = null,
            handover = false,
            rulesJson = rulesJson,
            spaceExists = { it == 3 },
        )
        assertEquals(DomainRules.Destination(private = false, space = 3), spaceDest)

        // Deleted space is ignored safely.
        assertNull(
            DomainRules.resolveDestination(
                url = "https://deletedspace.example/page",
                explicitPrivate = false,
                spaceOverride = null,
                handover = false,
                rulesJson = rulesJson,
                spaceExists = { it == 3 },
            ),
        )

        // Explicit overrides and handovers always win.
        assertNull(
            DomainRules.resolveDestination(
                url = "https://github.com/visiuun/ark-browser",
                explicitPrivate = true,
                spaceOverride = null,
                handover = false,
                rulesJson = rulesJson,
                spaceExists = { it == 3 },
            ),
        )
        assertNull(
            DomainRules.resolveDestination(
                url = "https://github.com/visiuun/ark-browser",
                explicitPrivate = false,
                spaceOverride = 1,
                handover = false,
                rulesJson = rulesJson,
                spaceExists = { it == 3 },
            ),
        )
        assertNull(
            DomainRules.resolveDestination(
                url = "https://github.com/visiuun/ark-browser",
                explicitPrivate = false,
                spaceOverride = null,
                handover = true,
                rulesJson = rulesJson,
                spaceExists = { it == 3 },
            ),
        )
    }

    // ------------------------------------------------------------------ 7. Background Media Pill visibility

    @Test
    fun backgroundMediaPillShowsOnlyForBackgroundTabWithoutOverlays() {
        assertTrue(shouldShowBackgroundMediaPill(mediaTabId = 2L, currentTabId = 1L, hasOverlay = false))
        assertFalse(shouldShowBackgroundMediaPill(mediaTabId = 1L, currentTabId = 1L, hasOverlay = false))
        assertFalse(shouldShowBackgroundMediaPill(mediaTabId = null, currentTabId = 1L, hasOverlay = false))
        assertFalse(shouldShowBackgroundMediaPill(mediaTabId = 2L, currentTabId = 1L, hasOverlay = true))
    }

    // ------------------------------------------------------------------ 8. Menu Layout & Quick Tiles

    @Test
    fun menuGridRemainsBalancedWithoutDarkTile() {
        assertEquals(20, MenuLayout.GRID.size)
        assertTrue(listOf("local_media", "screenshot", "reopen", "duplicate", "private").all { it in MenuLayout.GRID })
        assertFalse("batch_playlist" in MenuLayout.GRID)
        assertFalse("dark" in MenuLayout.GRID)
        assertFalse("dark" in MenuLayout.ALL)
        val quick = quickToolIds("", MenuLayout.QUICK_TOOLS.toSet())
        assertEquals(4, quick.size)
        assertNotNull(quick.firstOrNull())
    }

    // ------------------------------------------------------------------ 9. Backup Reminder Hygiene

    @Test
    fun backupReminderPolicyRespectsThresholdsStalenessChangesAndSnooze() {
        val now = 100L * 24 * 60 * 60 * 1000L
        val day = 24L * 60 * 60 * 1000L

        // Fewer than 3 items: never nag.
        assertFalse(BackupReminderPolicy.shouldShow(itemCount = 2, lastBackupAt = 0L, changesSinceBackup = 10, dismissedAt = 0L, nowMs = now))
        // 3+ items, never backed up: show.
        assertTrue(BackupReminderPolicy.shouldShow(itemCount = 3, lastBackupAt = 0L, changesSinceBackup = 0, dismissedAt = 0L, nowMs = now))
        // Recent backup with < 5 changes: stay quiet.
        assertFalse(BackupReminderPolicy.shouldShow(itemCount = 10, lastBackupAt = now - 5 * day, changesSinceBackup = 4, dismissedAt = 0L, nowMs = now))
        // 5+ new changes since last backup: show.
        assertTrue(BackupReminderPolicy.shouldShow(itemCount = 10, lastBackupAt = now - 5 * day, changesSinceBackup = 5, dismissedAt = 0L, nowMs = now))
        // Stale backup (> 30 days): show.
        assertTrue(BackupReminderPolicy.shouldShow(itemCount = 10, lastBackupAt = now - 31 * day, changesSinceBackup = 0, dismissedAt = 0L, nowMs = now))
        // Snoozed within 7 days: suppress even if stale or changed.
        assertFalse(BackupReminderPolicy.shouldShow(itemCount = 10, lastBackupAt = now - 40 * day, changesSinceBackup = 9, dismissedAt = now - 3 * day, nowMs = now))
        // Snooze expired (> 7 days): show again.
        assertTrue(BackupReminderPolicy.shouldShow(itemCount = 10, lastBackupAt = now - 40 * day, changesSinceBackup = 9, dismissedAt = now - 8 * day, nowMs = now))
    }

    // ------------------------------------------------------------------ 10. URL Case Sensitivity & Tombstone Isolation in Local Sync

    @Test
    fun localSyncPreservesCaseDistinctBookmarksAndTombstones() {
        val upper = Saved.Item(url = "https://example.com/Guide", title = "Guide Upper", reading = false, at = 100L)
        val lower = Saved.Item(url = "https://example.com/guide", title = "guide lower", reading = false, at = 100L)

        // 1. Both /Guide and /guide survive sync without collapsing
        val merged = LocalSyncMerge.mergeSaved(listOf(upper), listOf(lower), emptyMap())
        assertEquals(2, merged.size)
        assertTrue(merged.any { it.url == "https://example.com/Guide" && it.title == "Guide Upper" })
        assertTrue(merged.any { it.url == "https://example.com/guide" && it.title == "guide lower" })

        // 2. Saved.same distinguishes case-distinct paths and non-root trailing slashes
        assertFalse(Saved.same("https://example.com/Guide", "https://example.com/guide"))
        assertTrue(Saved.same("https://example.com/Guide", "HTTPS://EXAMPLE.COM/Guide"))
        assertFalse(Saved.same("https://example.com/Guide", "https://example.com/Guide/"))
        // But treats empty path and / as equivalent at the root only
        assertTrue(Saved.same("https://example.com", "https://example.com/"))

        // 3. Deleting /guide via tombstone leaves /Guide intact
        val tombstones = mapOf(LocalSyncMerge.savedKey("https://example.com/guide", reading = false) to 200L)
        val afterDelete = LocalSyncMerge.mergeSaved(listOf(upper, lower), emptyList(), tombstones)
        assertEquals(1, afterDelete.size)
        assertEquals("https://example.com/Guide", afterDelete.first().url)

        // 4. Reading list items with case-distinct paths also survive
        val readUpper = Saved.Item(url = "https://example.com/Article", title = "Article", reading = true, at = 100L)
        val readLower = Saved.Item(url = "https://example.com/article", title = "article", reading = true, at = 100L)
        val mergedReading = LocalSyncMerge.mergeSaved(listOf(readUpper), listOf(readLower), emptyMap())
        assertEquals(2, mergedReading.size)
        assertTrue(mergedReading.any { it.url == "https://example.com/Article" })
        assertTrue(mergedReading.any { it.url == "https://example.com/article" })

        // 5. Deleting reading item /article does not delete bookmark /article or reading item /Article
        val readTomb = mapOf(LocalSyncMerge.savedKey("https://example.com/article", reading = true) to 200L)
        val afterReadDelete = LocalSyncMerge.mergeSaved(listOf(readUpper, readLower, lower), emptyList(), readTomb)
        assertEquals(2, afterReadDelete.size)
        assertTrue(afterReadDelete.any { it.url == "https://example.com/Article" && it.reading })
        assertTrue(afterReadDelete.any { it.url == "https://example.com/guide" && !it.reading })
    }

    // ------------------------------------------------------------------ 11. Storage Output Stream Null Handling

    @Test
    fun nullOutputStreamTriggersFailureAndLeavesRemindersIntact() {
        var lastBackupAt = 0L
        var lastBackupChanges = 7
        var snackMessage: String? = null

        val nullStream: java.io.OutputStream? = null
        val bytes = "dummy-backup-payload".toByteArray()

        runCatching {
            val stream = nullStream ?: error("Cannot open output stream for backup")
            stream.use { it.write(bytes) }
        }.onSuccess {
            lastBackupAt = 1000L
            lastBackupChanges = 0
            snackMessage = "Backup saved"
        }.onFailure {
            snackMessage = "Couldn't save the backup"
        }

        assertEquals("Couldn't save the backup", snackMessage)
        assertEquals(0L, lastBackupAt)
        assertEquals(7, lastBackupChanges)
    }

    // ------------------------------------------------------------------ 12. Auto-open Keyboard Lifecycle & Triggers

    @Test
    fun autoSearchTriggerIncrementsWhenNoTabsAndResetsOnBackExit() {
        MainActivity.autoSearchTrigger = 0
        MainActivity.exitedViaBack = false
        MainActivity.pendingAutoSearchOnUnlock = false

        // 1. With 0 tabs and not locked, triggerAutoSearchIfEligible() increments the trigger
        dev.vis.ark.browser.Browser.tabs.clear()
        MainActivity.triggerAutoSearchIfEligible()
        assertEquals(1, MainActivity.autoSearchTrigger)

        // 2. Marking back exit sets exitedViaBack
        MainActivity.exitedViaBack = true
        assertTrue(MainActivity.exitedViaBack)

        // 3. If tabs are open, triggerAutoSearchIfEligible() does not increment
        val testTab = Tab(999L, private = false, initialUrl = "https://example.com")
        dev.vis.ark.browser.Browser.tabs.add(testTab)
        MainActivity.triggerAutoSearchIfEligible()
        assertEquals(1, MainActivity.autoSearchTrigger) // unchanged

        // 4. If an overlay screen (Downloads, Local Media, etc.) is open, auto-search must not fire
        dev.vis.ark.browser.Browser.tabs.clear()
        MainActivity.hasOverlayScreenOpen = true
        MainActivity.pendingAutoSearchOnUnlock = true
        MainActivity.triggerAutoSearchIfEligible()
        assertEquals(1, MainActivity.autoSearchTrigger)
        assertFalse(MainActivity.pendingAutoSearchOnUnlock)

        // 5. Pure policy guard blocks auto-search while a media viewer or overlay is open
        assertTrue(MainActivity.shouldTriggerAutoSearch(hasOpenTabs = false, hasMediaViewer = false, hasOverlayScreen = false))
        assertFalse(MainActivity.shouldTriggerAutoSearch(hasOpenTabs = false, hasMediaViewer = true, hasOverlayScreen = false))
        assertFalse(MainActivity.shouldTriggerAutoSearch(hasOpenTabs = false, hasMediaViewer = false, hasOverlayScreen = true))

        // Cleanup
        dev.vis.ark.browser.Browser.tabs.clear()
        MainActivity.hasOverlayScreenOpen = false
        MainActivity.autoSearchTrigger = 0
        MainActivity.exitedViaBack = false
        MainActivity.pendingAutoSearchOnUnlock = false
    }

    // ------------------------------------------------------------------ 13. Pre-release Data-Preservation & Correctness Fixes

    @Test
    fun restoreProfileOverflowNeverFallsBackToPersonal() {
        assertEquals(3, Backup.resolveRestoreProfileId(matchedId = 3, addedId = null))
        assertEquals(4, Backup.resolveRestoreProfileId(matchedId = null, addedId = 4))
        // All 5 slots full and unmatched: must return null (skip), never 0 (Personal).
        assertNull(Backup.resolveRestoreProfileId(matchedId = null, addedId = null))
    }

    @Test
    fun restorePhotoChecksTimestampAndReplacesAtomically() {
        // Older backup must NOT overwrite an existing newer photo
        assertFalse(Backup.shouldRestorePhoto(isNewProfile = false, backupPhotoTs = 100L, currentPhoto = 200L, currentPhotoUpdatedAt = 200L))
        // Newer or equal backup updates existing photo
        assertTrue(Backup.shouldRestorePhoto(isNewProfile = false, backupPhotoTs = 200L, currentPhoto = 200L, currentPhotoUpdatedAt = 200L))
        assertTrue(Backup.shouldRestorePhoto(isNewProfile = false, backupPhotoTs = 300L, currentPhoto = 200L, currentPhotoUpdatedAt = 200L))
        // New profile or profile with no photo restores even old backup photo
        assertTrue(Backup.shouldRestorePhoto(isNewProfile = true, backupPhotoTs = 1L, currentPhoto = 0L, currentPhotoUpdatedAt = 0L))
        assertTrue(Backup.shouldRestorePhoto(isNewProfile = false, backupPhotoTs = 1L, currentPhoto = 0L, currentPhotoUpdatedAt = 500L))
        // Zero backup timestamp never restores
        assertFalse(Backup.shouldRestorePhoto(isNewProfile = true, backupPhotoTs = 0L, currentPhoto = 0L, currentPhotoUpdatedAt = 0L))

        val dir = Files.createTempDirectory("ark_photo_test").toFile()
        try {
            val target = File(dir, "profile_1.jpg")
            val original = "original-photo-bytes".toByteArray()
            val updated = "updated-photo-bytes".toByteArray()
            assertTrue(Backup.replaceFileAtomically(target, original))
            assertArrayEquals(original, target.readBytes())

            // Failed write (empty bytes) preserves existing file and leaves no temp file
            assertFalse(Backup.replaceFileAtomically(target, ByteArray(0)))
            assertArrayEquals(original, target.readBytes())
            assertEquals(listOf("profile_1.jpg"), dir.list()?.toList())

            // Successful replacement swaps bytes cleanly with no leftover temp file
            assertTrue(Backup.replaceFileAtomically(target, updated))
            assertArrayEquals(updated, target.readBytes())
            assertEquals(listOf("profile_1.jpg"), dir.list()?.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localSyncPreservesNonRootTrailingSlashAndRootEquivalence() {
        assertEquals(
            LocalSyncMerge.normalizeUrlKey("https://example.com"),
            LocalSyncMerge.normalizeUrlKey("HTTPS://EXAMPLE.COM/"),
        )
        assertFalse(
            LocalSyncMerge.normalizeUrlKey("https://example.com/docs") ==
                LocalSyncMerge.normalizeUrlKey("https://example.com/docs/"),
        )

        val noSlash = Saved.Item(url = "https://example.com/docs", title = "Docs File", reading = false, at = 100L)
        val withSlash = Saved.Item(url = "https://example.com/docs/", title = "Docs Dir", reading = false, at = 100L)

        // Both survive sync
        val merged = LocalSyncMerge.mergeSaved(listOf(noSlash), listOf(withSlash), emptyMap())
        assertEquals(2, merged.size)
        assertTrue(merged.any { it.url == "https://example.com/docs" && it.title == "Docs File" })
        assertTrue(merged.any { it.url == "https://example.com/docs/" && it.title == "Docs Dir" })

        // Deleting /docs leaves /docs/ intact
        val tombNoSlash = mapOf(LocalSyncMerge.savedKey("https://example.com/docs", reading = false) to 200L)
        val afterDeleteNoSlash = LocalSyncMerge.mergeSaved(listOf(noSlash, withSlash), emptyList(), tombNoSlash)
        assertEquals(1, afterDeleteNoSlash.size)
        assertEquals("https://example.com/docs/", afterDeleteNoSlash.first().url)

        // Deleting /docs/ leaves /docs intact
        val tombWithSlash = mapOf(LocalSyncMerge.savedKey("https://example.com/docs/", reading = false) to 200L)
        val afterDeleteWithSlash = LocalSyncMerge.mergeSaved(listOf(noSlash, withSlash), emptyList(), tombWithSlash)
        assertEquals(1, afterDeleteWithSlash.size)
        assertEquals("https://example.com/docs", afterDeleteWithSlash.first().url)
    }

    @Test
    fun turboDownloadValidatesContentRangeSegmentLengthsAndTotalSize() {
        val total = 8L * 1024 * 1024 // 8 MiB (> 5 MiB minimum) -> 4 equal 2 MiB segments
        val parts = Downloads.planSegments(total, parts = 4)
        assertEquals(4, parts.size)

        val seg0 = parts[0]
        val seg1 = parts[1]
        val seg1Len = seg1.last - seg1.first + 1L
        val expectedLengths = parts.map { it.last - it.first + 1L }

        // Valid 206 with exact Content-Range and matching Content-Length derived from planned range
        assertTrue(
            Downloads.isValidSegmentResponse(
                statusCode = 206,
                contentRangeHeader = "bytes ${seg1.first}-${seg1.last}/$total",
                contentLengthHeader = seg1Len.toString(),
                expectedRange = seg1,
                expectedTotal = total,
            ),
        )
        // Right length, WRONG offset -> MUST reject!
        assertFalse(
            Downloads.isValidSegmentResponse(
                statusCode = 206,
                contentRangeHeader = "bytes ${seg0.first}-${seg0.last}/$total",
                contentLengthHeader = seg1Len.toString(),
                expectedRange = seg1,
                expectedTotal = total,
            ),
        )
        // Wrong total -> reject
        assertFalse(
            Downloads.isValidSegmentResponse(
                statusCode = 206,
                contentRangeHeader = "bytes ${seg1.first}-${seg1.last}/${total + 1L}",
                contentLengthHeader = seg1Len.toString(),
                expectedRange = seg1,
                expectedTotal = total,
            ),
        )
        // Missing or wildcard Content-Range -> reject
        assertFalse(Downloads.isValidSegmentResponse(206, null, seg1Len.toString(), seg1, total))
        assertFalse(Downloads.isValidSegmentResponse(206, "bytes ${seg1.first}-${seg1.last}/*", seg1Len.toString(), seg1, total))
        // Mismatched Content-Length -> reject
        assertFalse(Downloads.isValidSegmentResponse(206, "bytes ${seg1.first}-${seg1.last}/$total", (seg1Len - 1L).toString(), seg1, total))
        // Non-206 status -> reject
        assertFalse(Downloads.isValidSegmentResponse(200, "bytes ${seg1.first}-${seg1.last}/$total", seg1Len.toString(), seg1, total))

        // Segment completion checks derived from planned segment lengths
        assertTrue(Downloads.areSegmentsComplete(parts, expectedLengths, total))
        assertFalse(Downloads.areSegmentsComplete(parts, expectedLengths.toMutableList().apply { this[1] -= 1L }, total))
        assertFalse(Downloads.areSegmentsComplete(parts, expectedLengths.toMutableList().apply { this[3] += 1L }, total))
        assertFalse(Downloads.areSegmentsComplete(parts, expectedLengths.toMutableList().apply { this[2] = -1L }, total))
    }

    @Test
    fun turboPlannerUsesSingleRangeBelowMinimumThreshold() {
        val total = 4_000_000L // below 5 MiB SEGMENT_MIN_BYTES
        val parts = Downloads.planSegments(total, parts = 4)
        assertEquals(1, parts.size)
        assertEquals(0L until total, parts.first())
    }

    @Test
    fun turboFallbackForcesSingleStreamAndIgnoresSubsequentAcceptRanges() {
        var segmentAttempts = 0
        var fullSingleAttempts = 0
        val download = Downloads.Active(
            id = 42L,
            name = "test.bin",
            url = "https://example.com/test.bin",
            mime = "application/octet-stream",
            private = false,
            referrer = null,
            total = Downloads.SEGMENT_MIN_BYTES,
            written = 0L,
            uri = null,
            state = Downloads.State.Paused,
            acceptRanges = true,
        )
        // Attempt 1: server advertises ranges -> Turbo starts
        if (Downloads.shouldUseTurboSegments(
                turboSettingEnabled = true,
                forceSingleStream = download.forceSingleStream,
                resumable = download.resumable,
                isPrivate = download.private,
                acceptRanges = download.acceptRanges,
                totalBytes = download.total,
                append = false,
                writtenBytes = download.written,
            )
        ) {
            segmentAttempts++
            // Simulate wrong Content-Range -> fallback sets forceSingleStream = true
            download.forceSingleStream = true
            download.acceptRanges = false
            download.written = 0L
        }
        // Attempt 2: server answers full 200 and advertises Accept-Ranges: bytes again
        val serverAdvertisedRangesAgain = true
        if (!download.forceSingleStream && serverAdvertisedRangesAgain) download.acceptRanges = true
        if (Downloads.shouldUseTurboSegments(
                turboSettingEnabled = true,
                forceSingleStream = download.forceSingleStream,
                resumable = download.resumable,
                isPrivate = download.private,
                acceptRanges = download.acceptRanges,
                totalBytes = download.total,
                append = false,
                writtenBytes = download.written,
            )
        ) {
            segmentAttempts++
        } else {
            fullSingleAttempts++
        }
        assertEquals(1, segmentAttempts)
        assertEquals(1, fullSingleAttempts)
        assertTrue(download.forceSingleStream)
        assertFalse(download.acceptRanges)
    }

    @Test
    fun singleStreamValidatesResumeResponsesEofLengthAndZeroByteRetryCap() {
        // 1. Unsolicited 206 when no range was requested (from == 0) must be rejected and not keep partial
        val unsolicited = Downloads.validateResumeResponse(
            statusCode = 206,
            requestedFrom = 0L,
            knownTotal = 1000L,
            contentRangeHeader = "bytes 0-999/1000",
            contentLengthHeader = "1000",
            contentEncodingHeader = null,
        )
        assertTrue(unsolicited is Downloads.ResumeValidation.Reject)
        assertFalse((unsolicited as Downloads.ResumeValidation.Reject).keepPartial)

        // 2. Wrong resume offset 206 must be rejected (keep existing safe partial)
        val wrongOffset = Downloads.validateResumeResponse(
            statusCode = 206,
            requestedFrom = 500L,
            knownTotal = 1000L,
            contentRangeHeader = "bytes 0-999/1000",
            contentLengthHeader = "1000",
            contentEncodingHeader = null,
        )
        assertTrue(wrongOffset is Downloads.ResumeValidation.Reject)
        assertTrue((wrongOffset as Downloads.ResumeValidation.Reject).keepPartial)

        // 3. Total changed on server must reject and discard stale partial
        val changedTotal = Downloads.validateResumeResponse(
            statusCode = 206,
            requestedFrom = 500L,
            knownTotal = 1000L,
            contentRangeHeader = "bytes 500-1199/1200",
            contentLengthHeader = "700",
            contentEncodingHeader = null,
        )
        assertTrue(changedTotal is Downloads.ResumeValidation.Reject)
        assertFalse((changedTotal as Downloads.ResumeValidation.Reject).keepPartial)

        // 3b. Compressed (gzip) 206 must be rejected with keepPartial = false so resume restarts from byte zero
        val gzipPartial = Downloads.validateResumeResponse(
            statusCode = 206,
            requestedFrom = 500L,
            knownTotal = 1000L,
            contentRangeHeader = "bytes 500-999/1000",
            contentLengthHeader = "500",
            contentEncodingHeader = "gzip",
        )
        assertTrue(gzipPartial is Downloads.ResumeValidation.Reject)
        assertFalse((gzipPartial as Downloads.ResumeValidation.Reject).keepPartial)

        // 4. Valid resume 206 appends with matching total
        val validResume = Downloads.validateResumeResponse(
            statusCode = 206,
            requestedFrom = 500L,
            knownTotal = 1000L,
            contentRangeHeader = "bytes 500-999/1000",
            contentLengthHeader = "500",
            contentEncodingHeader = null,
        )
        assertEquals(Downloads.ResumeValidation.PartialAppend(expectedDecodedTotal = 1000L, remoteTotal = 1000L), validResume)

        // 5. Full 200 restarts cleanly; gzip encoding skips decoded byte-length check; missing length is unknown (-1)
        assertEquals(
            Downloads.ResumeValidation.FullRestart(expectedDecodedTotal = 1000L),
            Downloads.validateResumeResponse(200, 500L, 1000L, null, "1000", null),
        )
        assertEquals(
            Downloads.ResumeValidation.FullRestart(expectedDecodedTotal = -1L),
            Downloads.validateResumeResponse(200, 0L, -1L, null, "400", "gzip"),
        )
        assertEquals(
            Downloads.ResumeValidation.FullRestart(expectedDecodedTotal = -1L),
            Downloads.validateResumeResponse(200, 0L, -1L, null, null, null),
        )

        // 6. EOF byte-count validation: short fails (keeps partial when safe), oversized fails (discards), unknown completes
        assertEquals(
            Downloads.StreamCompletionCheck.Complete,
            Downloads.validateStreamCompletion(writtenBytes = 1000L, expectedDecodedTotal = 1000L, resumable = true, isPrivate = false),
        )
        val shortResumable = Downloads.validateStreamCompletion(writtenBytes = 600L, expectedDecodedTotal = 1000L, resumable = true, isPrivate = false)
        assertTrue(shortResumable is Downloads.StreamCompletionCheck.Incomplete && shortResumable.keepPartial)
        val oversized = Downloads.validateStreamCompletion(writtenBytes = 1100L, expectedDecodedTotal = 1000L, resumable = true, isPrivate = false)
        assertTrue(oversized is Downloads.StreamCompletionCheck.Incomplete && !oversized.keepPartial)
        assertEquals(
            Downloads.StreamCompletionCheck.Complete,
            Downloads.validateStreamCompletion(writtenBytes = 600L, expectedDecodedTotal = -1L, resumable = true, isPrivate = false),
        )

        // 7. Zero-byte silent refetch capped to one attempt per sequence
        assertTrue(Downloads.shouldAutoRefetchZeroByteFailure(0L, resumable = true, cancelled = false, append = false, autoRefetchUsed = false))
        assertFalse(Downloads.shouldAutoRefetchZeroByteFailure(0L, resumable = true, cancelled = false, append = false, autoRefetchUsed = true))
        assertFalse(Downloads.shouldAutoRefetchZeroByteFailure(100L, resumable = true, cancelled = false, append = false, autoRefetchUsed = false))
        assertFalse(Downloads.shouldAutoRefetchZeroByteFailure(0L, resumable = true, cancelled = true, append = false, autoRefetchUsed = false))
        assertFalse(Downloads.shouldAutoRefetchZeroByteFailure(0L, resumable = true, cancelled = false, append = true, autoRefetchUsed = false))
    }

    @Test
    fun groupedTabGridIndexAccountsForHeadersAndRenderedOrder() {
        val t1 = Tab(10L, private = false, initialUrl = "https://a.example/1")
        val t2 = Tab(20L, private = false, initialUrl = "https://b.example/1")
        val t3 = Tab(30L, private = false, initialUrl = "https://a.example/2")
        val t4 = Tab(40L, private = false, initialUrl = "https://c.example/1")
        val flat = listOf(t1, t2, t3, t4)
        // Rendered groups order:
        // [0] header "a.example", [1] t1, [2] t3,
        // [3] header "b.example", [4] t2,
        // [5] header "c.example", [6] t4
        val groups = listOf(
            "a.example" to listOf(t1, t3),
            "b.example" to listOf(t2),
            "c.example" to listOf(t4),
        )

        // Flat mode uses raw list index
        assertEquals(0, tabGridItemIndex(flat, groups, grouped = false, targetTabId = 10L))
        assertEquals(1, tabGridItemIndex(flat, groups, grouped = false, targetTabId = 20L))
        assertEquals(2, tabGridItemIndex(flat, groups, grouped = false, targetTabId = 30L))
        assertEquals(3, tabGridItemIndex(flat, groups, grouped = false, targetTabId = 40L))

        // Grouped mode accounts for every preceding header and rendered group order
        assertEquals(1, tabGridItemIndex(flat, groups, grouped = true, targetTabId = 10L))
        assertEquals(2, tabGridItemIndex(flat, groups, grouped = true, targetTabId = 30L))
        assertEquals(4, tabGridItemIndex(flat, groups, grouped = true, targetTabId = 20L))
        assertEquals(6, tabGridItemIndex(flat, groups, grouped = true, targetTabId = 40L))
        assertEquals(0, tabGridItemIndex(flat, groups, grouped = true, targetTabId = 999L))
        assertEquals(0, tabGridItemIndex(flat, groups, grouped = true, targetTabId = null))
    }

    @Test
    fun activeDownloadPersistenceKeepsFailedWithoutUriAndExcludesPrivate() {
        // Non-private retryable failed download with no URI yet must survive process restart.
        assertTrue(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = null, state = Downloads.State.Failed))
        assertTrue(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = "", state = Downloads.State.Failed))
        // Private downloads must never be persisted, even with a URI.
        assertFalse(Downloads.shouldPersistActiveDownload(isPrivate = true, resumable = true, uri = null, state = Downloads.State.Failed))
        assertFalse(Downloads.shouldPersistActiveDownload(isPrivate = true, resumable = true, uri = "content://media/external/downloads/1", state = Downloads.State.Failed))
        // Non-resumable downloads are not persisted.
        assertFalse(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = false, uri = null, state = Downloads.State.Failed))
        // WaitingWifi / Queued without URI still persist; Running/Paused without URI do not.
        assertTrue(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = null, state = Downloads.State.WaitingWifi))
        assertTrue(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = null, state = Downloads.State.Queued))
        assertFalse(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = null, state = Downloads.State.Paused))
        assertFalse(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = null, state = Downloads.State.Running))
        // With a URI, non-private resumable paused downloads persist.
        assertTrue(Downloads.shouldPersistActiveDownload(isPrivate = false, resumable = true, uri = "content://media/external/downloads/2", state = Downloads.State.Paused))
    }

    @Test
    fun defaultArkOrangeSchemesHaveNoMaterialBaselinePurpleTokens() {
        val m3BaselineTokens = setOf(
            0xFFD0BCFF.toInt(),
            0xFFCCC2DC.toInt(),
            0xFFEFB8C8.toInt(),
            0xFFEADDFF.toInt(),
            0xFFE8DEF8.toInt(),
            0xFFFFD8E4.toInt(),
            0xFF6750A4.toInt(),
        )
        listOf("ArkLight" to ArkLight, "ArkDark" to ArkDark).forEach { (name, scheme) ->
            val checkedTokens = listOf(
                "primaryFixed" to scheme.primaryFixed.toArgb(),
                "primaryFixedDim" to scheme.primaryFixedDim.toArgb(),
                "onPrimaryFixed" to scheme.onPrimaryFixed.toArgb(),
                "onPrimaryFixedVariant" to scheme.onPrimaryFixedVariant.toArgb(),
                "secondaryFixed" to scheme.secondaryFixed.toArgb(),
                "secondaryFixedDim" to scheme.secondaryFixedDim.toArgb(),
                "onSecondaryFixed" to scheme.onSecondaryFixed.toArgb(),
                "onSecondaryFixedVariant" to scheme.onSecondaryFixedVariant.toArgb(),
                "tertiaryFixed" to scheme.tertiaryFixed.toArgb(),
                "tertiaryFixedDim" to scheme.tertiaryFixedDim.toArgb(),
                "onTertiaryFixed" to scheme.onTertiaryFixed.toArgb(),
                "onTertiaryFixedVariant" to scheme.onTertiaryFixedVariant.toArgb(),
                "inversePrimary" to scheme.inversePrimary.toArgb(),
            )
            checkedTokens.forEach { (token, argb) ->
                assertFalse("$name.$token must not use M3 baseline purple/pink token", argb in m3BaselineTokens)
            }
            assertEquals("$name.primaryFixedDim should stay warm orange", 0xFFFFB68E.toInt(), scheme.primaryFixedDim.toArgb())
        }
        assertEquals(0xFFFFB68E.toInt(), ArkLight.inversePrimary.toArgb())
        assertEquals(0xFF9C4300.toInt(), ArkDark.inversePrimary.toArgb())
    }

    @Test
    fun tabSwitcherPagerKeyAndCloseUndoIndexStayInBounds() {
        val t1 = Tab(101L, private = false, initialUrl = "https://one.example")
        val t2 = Tab(202L, private = false, initialUrl = "https://two.example")
        val list = listOf(t1, t2)

        assertEquals(101L, pagerTabKey(list, 0))
        assertEquals(202L, pagerTabKey(list, 1))
        // Out-of-bounds indices during rapid Close -> Undo must produce unique negative fallback keys instead of throwing.
        assertEquals(-1L, pagerTabKey(emptyList(), 0))
        assertEquals(-3L, pagerTabKey(list, 2))
        assertEquals(-10L, pagerTabKey(list, 9))

        // Closing the active last tab and immediately undoing selects the reopened tab cleanly.
        assertEquals(0, nextSwitcherPage(listOf(101L, 202L), listOf(101L), currentPage = 1, activeTabId = 101L, lastActiveTabId = 202L, keepPosition = true))
        assertEquals(1, nextSwitcherPage(listOf(101L), listOf(101L, 303L), currentPage = 0, activeTabId = 303L, lastActiveTabId = 101L, keepPosition = true))
        assertEquals(0, nextSwitcherPage(listOf(101L), emptyList(), currentPage = 0, activeTabId = null, lastActiveTabId = 101L, keepPosition = true))
    }

    @Test
    fun readBoundedBytesRespectsCapAndRejectsEmptyOrOversizedStreams() {
        // Empty stream returns null so no empty cache entry is decoded or saved.
        assertNull(Net.readBoundedBytes(ByteArrayInputStream(ByteArray(0)), maxBytes = 64))

        // Normal read within cap returns exact bytes.
        val small = byteArrayOf(1, 2, 3, 4, 5)
        assertArrayEquals(small, Net.readBoundedBytes(ByteArrayInputStream(small), maxBytes = 64))

        // Exact cap succeeds.
        val exact = ByteArray(16) { it.toByte() }
        assertArrayEquals(exact, Net.readBoundedBytes(ByteArrayInputStream(exact), maxBytes = 16))

        // One byte over cap is rejected.
        val over = ByteArray(17) { it.toByte() }
        assertNull(Net.readBoundedBytes(ByteArrayInputStream(over), maxBytes = 16))

        // Multi-chunk read (> 8 KiB buffer) works inside cap and fails cleanly past cap.
        val multi = ByteArray(10_000) { (it % 127).toByte() }
        assertArrayEquals(multi, Net.readBoundedBytes(ByteArrayInputStream(multi), maxBytes = 10_000))
        assertNull(Net.readBoundedBytes(ByteArrayInputStream(multi), maxBytes = 9_999))
    }

    @Test
    fun kiloReplacesLegacyPollinationsAndParsesBothErrorShapes() {
        val ai = dev.vis.ark.browser.Ai
        val legacy = dev.vis.ark.browser.Ai.Setup("pollinations", "", "", "openai-fast")
        assertEquals(ai.FREE, legacy.provider.id)
        assertEquals(ai.DEFAULT_KILO_MODEL, legacy.model)
        assertEquals(ai.KILO_BASE_URL, ai.base(legacy))
        assertTrue(legacy.free)
        assertTrue(legacy.kiloFree)
        assertFalse(ai.openAiHeaders(legacy).containsKey("Authorization"))
        assertEquals(ai.KILO_MODELS_URL, ai.modelsUrl(legacy))

        assertEquals("No such model", ai.errorDetail("""{"error":{"message":"No such model","code":400}}"""))
        assertEquals("None free", ai.errorDetail("""{"error":"None free","error_type":"x","message":"None free"}"""))
        assertEquals("Oops", ai.errorDetail("""{"error":"Oops"}"""))
        assertNull(ai.errorDetail("<html>502</html>"))
    }

    @Test
    fun downloadSettingsScreenAndShortcutIconTogglesArePortableAndSearchable() {
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("downloadShowLocalMediaIcon"))
        assertFalse(dev.vis.ark.data.Prefs.isNonPortableKey("downloadShowLinkPlaylistIcon"))

        val entries = dev.vis.ark.ui.buildSettingsSearchIndex()
        val settingsEntry = entries.firstOrNull { it.englishTitle == "Download settings" }
        assertEquals(dev.vis.ark.ui.Screen.DownloadSettings, settingsEntry?.directScreen)

        val localMediaIconEntry = entries.firstOrNull { it.englishTitle == "Enable Local media icon" }
        assertEquals(dev.vis.ark.ui.Screen.DownloadSettings, localMediaIconEntry?.directScreen)
        assertNotNull(localMediaIconEntry?.toggle)
        assertNotNull(localMediaIconEntry?.onToggle)

        val linkPlaylistIconEntry = entries.firstOrNull { it.englishTitle == "Enable Link & playlist icon" }
        assertEquals(dev.vis.ark.ui.Screen.DownloadSettings, linkPlaylistIconEntry?.directScreen)
        assertNotNull(linkPlaylistIconEntry?.toggle)
        assertNotNull(linkPlaylistIconEntry?.onToggle)
    }
}



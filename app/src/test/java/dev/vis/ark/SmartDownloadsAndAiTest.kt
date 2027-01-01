package dev.vis.ark

import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.BrowseForMe
import dev.vis.ark.browser.DownloadAiHelper
import dev.vis.ark.browser.DownloadService
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.buildErrorPageHtml
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartDownloadsAndAiTest {
    @Test
    fun classifyCategorizesByExtensionAndMime() {
        assertEquals(Downloads.Category.Documents, Downloads.classify("quarterly-report.pdf", "application/octet-stream"))
        assertEquals(Downloads.Category.Documents, Downloads.classify("notes", "text/markdown"))
        assertEquals(Downloads.Category.Images, Downloads.classify("photo.webp", "application/octet-stream"))
        assertEquals(Downloads.Category.Videos, Downloads.classify("clip.mp4", "video/mp4"))
        assertEquals(Downloads.Category.Audio, Downloads.classify("podcast.opus", "audio/ogg"))
        assertEquals(Downloads.Category.PackagesAndArchives, Downloads.classify("app-release.apk", "application/vnd.android.package-archive"))
        assertEquals(Downloads.Category.PackagesAndArchives, Downloads.classify("bundle.tar.gz", "application/gzip"))
        assertEquals(Downloads.Category.Other, Downloads.classify("unknown.dat", "application/octet-stream"))
    }

    @Test
    fun riskyFileDetectsInstallersAndScriptsOnly() {
        assertTrue(Downloads.isRiskyFile("app.apk", "application/octet-stream"))
        assertTrue(Downloads.isRiskyFile("setup.exe", "application/x-msdownload"))
        assertTrue(Downloads.isRiskyFile("install.sh", "application/x-sh"))
        assertFalse(Downloads.isRiskyFile("manual.pdf", "application/pdf"))
        assertFalse(Downloads.isRiskyFile("archive.zip", "application/zip"))
        assertFalse(Downloads.isRiskyFile("wallpaper.jpg", "image/jpeg"))
    }

    @Test
    fun suggestUniqueNameHandlesDuplicatesAndCompoundExtensions() {
        assertEquals(
            "report.pdf",
            Downloads.suggestUniqueName("report.pdf", listOf("notes.txt")),
        )
        assertEquals(
            "report (1).pdf",
            Downloads.suggestUniqueName("report.pdf", listOf("Report.pdf")),
        )
        assertEquals(
            "report (3).pdf",
            Downloads.suggestUniqueName("report.pdf", listOf("report.pdf", "report (1).pdf", "report (2).pdf")),
        )
        assertEquals(
            "backup (2).tar.gz",
            Downloads.suggestUniqueName("backup.tar.gz", listOf("backup.tar.gz", "backup (1).tar.gz")),
        )
        assertEquals(
            "README (1)",
            Downloads.suggestUniqueName("README", listOf("readme")),
        )
    }

    @Test
    fun planSegmentsCoversTotalBytesContiguously() {
        assertEquals(emptyList<LongRange>(), Downloads.planSegments(0L, 4))
        val small = Downloads.planSegments(2L * 1024 * 1024, 4)
        assertEquals(1, small.size)
        assertEquals(0L..(2L * 1024 * 1024 - 1), small.first())

        val total = 17L * 1024 * 1024 + 123L
        val parts = Downloads.planSegments(total, 4)
        assertEquals(4, parts.size)
        assertEquals(0L, parts.first().first)
        assertEquals(total - 1, parts.last().last)
        for (i in 1 until parts.size) {
            assertEquals(parts[i - 1].last + 1, parts[i].first)
        }
        assertEquals(total, parts.sumOf { (it.last - it.first + 1) })
    }

    @Test
    fun downloadAiHelperStripsScriptsAndFormatsHtml() {
        val html = """
            <html><head><script>console.log('ignored');</script><style>body{color:red}</style></head>
            <body><h1>Annual Report</h1><p>Revenue grew &amp; costs dropped.</p></body></html>
        """.trimIndent()
        val text = DownloadAiHelper.stripHtmlToText(html)
        assertFalse(text.contains("console.log"))
        assertFalse(text.contains("color:red"))
        assertTrue(text.contains("Annual Report"))
        assertTrue(text.contains("Revenue grew & costs dropped."))
    }

    @Test
    fun waterFillRedistributesUnusedCharBudgetToLongSources() {
        val budgets = BrowseForMe.allocateWaterFillBudgets(
            lengths = listOf(600, 12_000),
            totalBudget = 8_000,
            minPer = 500,
            maxPer = 10_000,
        )
        assertEquals(600, budgets[0])
        assertEquals(7_400, budgets[1])
    }

    @Test
    fun readAllPagesWaitsForSlowValidSourcesWithoutEarlyCutoff() = runBlocking {
        val candidates = (1..12).map { idx ->
            "https://site$idx.example/article" to "Site $idx"
        }
        val poolResult = mutableListOf<BrowseForMe.Source>()
        BrowseForMe.runDynamicSourcePool(
            targetSources = poolResult,
            allCandidates = candidates,
            snippets = emptyMap(),
            minNeeded = 6,
            initialBatchSize = 12,
            softDeadlineMs = 100L,
            hardDeadlineMs = 5_000L,
            graceMs = 80L,
            readAllPages = true,
            fetcher = { s ->
                // Make last 4 sources slower than softDeadline+graceMs (450ms vs 180ms)
                val num = s.url.substringAfter("site").substringBefore(".").toInt()
                if (num > 8) delay(450L) else delay(15L)
                BrowseForMe.FetchedPage(
                    text = "Detailed article body for ${s.url} explaining many concrete facts and figures cleanly. ".repeat(6),
                    images = emptyList(),
                )
            },
        )
        assertEquals(12, poolResult.count { it.status.value == BrowseForMe.Status.Read })
    }

    @Test
    fun prepareFullCoverageTextCoversStartMiddleAndEndOfLongDocument() {
        val intro = "INTRO_ANCHOR: " + "alpha ".repeat(400)
        val middle = "alpha ".repeat(260) + " MIDDLE_ANCHOR " + "beta ".repeat(450)
        val ending = "gamma ".repeat(400) + " FINAL_CONCLUSION_ANCHOR"
        val doc = "$intro\n\n$middle\n\n$ending"
        val covered = runBlocking {
            AiSummary.prepareFullCoverageText(
                title = "Long Doc",
                url = "https://doc.example/report",
                rawText = doc,
                headings = listOf("Intro", "Middle", "End"),
                maxChars = 4_000,
                readAllPages = false,
            )
        }
        assertTrue(covered.contains("INTRO_ANCHOR"))
        assertTrue(covered.contains("MIDDLE_ANCHOR"))
        assertTrue(covered.contains("FINAL_CONCLUSION_ANCHOR"))
    }

    @Test
    fun extractPdfTextReadsPlainContentStreamOperators() {
        val fakePdf = """
            %PDF-1.4
            1 0 obj
            << /Length 64 >>
            stream
            BT /F1 12 Tf 72 720 Td (Quarter Summary 2026) Tj T* (Revenue up 24%) Tj ET
            endstream
            endobj
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)
        val extracted = DownloadAiHelper.extractPdfText(fakePdf)
        assertTrue(extracted.contains("Quarter Summary 2026"))
        assertTrue(extracted.contains("Revenue up 24%"))
    }

    @Test
    fun percentCalculationAndNotificationDetailFormattingWork() {
        assertEquals(null, Downloads.percentOf(512L, -1L))
        assertEquals(null, Downloads.percentOf(512L, 0L))
        assertEquals(0, Downloads.percentOf(0L, 1_000L))
        assertEquals(48, Downloads.percentOf(480L, 1_000L))
        assertEquals(100, Downloads.percentOf(1_200L, 1_000L))

        assertEquals("48% · 2.1 MB/s · 10 s left", Downloads.formatProgressDetail(48, "2.1 MB/s · 10 s left"))
        assertEquals("48%", Downloads.formatProgressDetail(48, ""))
        assertEquals("2.1 MB/s", Downloads.formatProgressDetail(null, "2.1 MB/s"))
        assertEquals("", Downloads.formatProgressDetail(null, ""))

        assertEquals(
            "46% · 1.2 GB / 2.6 GB · 29 MB/s · 52 s left",
            Downloads.formatNotificationDetail(46, "1.2 GB / 2.6 GB", "29 MB/s · 52 s left"),
        )
        assertEquals(
            "42 MB · 4.0 MB/s",
            Downloads.formatNotificationDetail(null, "42 MB", "4.0 MB/s"),
        )
        assertEquals(
            "100% · 512 MB / 512 MB",
            Downloads.formatNotificationDetail(100, "512 MB / 512 MB", ""),
        )
    }

    @Test
    fun errorPageUsesDynamicCssTokensAndArcSadFaceWithoutTriangle() {
        val html = buildErrorPageHtml(
            uri = "https://github.com/jmm1112",
            title = "Can't connect",
            desc = "github.com refused the connection. The site may be down.",
            errorLabel = "error 67",
            editLabel = "Edit address",
            retryLabel = "Try again",
            colorSchemeMeta = "dark",
            cssThemeRules = ":root{--bg:#18120f;--fg:#ede0da;--mut:#d7c2b9;--acc:#ffb68e;--on-acc:#542100;--chip:#ffb68e;--on-chip:#341100}",
            themeColorHex = "#18120f",
        )
        assertFalse(html.contains("⚠"))
        assertFalse(html.contains("#8e3f63"))
        assertFalse(html.contains("#ffd8e6"))
        assertFalse(html.contains("<rect"))
        assertTrue(html.contains("name=\"darkreader-lock\""))
        assertTrue(html.contains("name=\"theme-color\" content=\"#18120f\""))
        assertTrue(html.contains("box-sizing:border-box"))
        assertTrue(html.contains("--acc:#ffb68e"))
        assertTrue(html.contains("--on-acc:#542100"))
        assertTrue(html.contains("--on-chip:#341100"))
        assertTrue(html.contains("<svg"))
        assertTrue(html.contains("M 35 25 L 35 42"))
        assertTrue(html.contains("M 61 25 L 61 42"))
        assertTrue(html.contains("M 27 66 Q 48 51 69 66"))
    }

    @Test
    fun inlineRichTextCitationsUseHighContrastForegroundAndSeparateAdjacentChips() {
        val accent = androidx.compose.ui.graphics.Color(0xFFFFB68E)
        val highlightBg = androidx.compose.ui.graphics.Color(0xFFFFB68E).copy(alpha = 0.72f)
        val highlightFg = androidx.compose.ui.graphics.Color(0xFF341100)
        val annotated = dev.vis.ark.ui.inlineRichText(
            text = "Portal [5][2] and Kendra [5] [3].",
            accent = accent,
            codeBg = androidx.compose.ui.graphics.Color.DarkGray,
            highlightBg = highlightBg,
            highlightFg = highlightFg,
            onCitationClick = {},
        )
        assertEquals("Portal \u00A05\u00A0 \u00A02\u00A0 and Kendra \u00A05\u00A0 \u00A03\u00A0.", annotated.text)
        val links = annotated.getLinkAnnotations(0, annotated.text.length)
        assertEquals(4, links.size)
        links.forEach { range ->
            val link = range.item as androidx.compose.ui.text.LinkAnnotation.Clickable
            assertEquals(highlightFg, link.styles?.style?.color)
            assertEquals(highlightBg, link.styles?.style?.background)
        }
    }

    @Test
    fun restoredCandidateMatchingAndManualRelinkPreserveConsistency() {
        assertTrue(
            Downloads.isCandidateMatch(
                itemName = "ark-src.zip",
                itemSize = 2_048_000L,
                candidateName = "ARK-SRC.zip",
                candidateSize = 2_048_000L,
                isTrashed = false,
            ),
        )
        assertFalse(
            Downloads.isCandidateMatch(
                itemName = "ark-src.zip",
                itemSize = 2_048_000L,
                candidateName = "ark-src.zip",
                candidateSize = 2_048_000L,
                isTrashed = true,
            ),
        )
        assertFalse(
            Downloads.isCandidateMatch(
                itemName = "ark-src.zip",
                itemSize = 2_048_000L,
                candidateName = "ark-src.zip",
                candidateSize = 1_024L,
                isTrashed = false,
            ),
        )
        assertTrue(
            Downloads.isCandidateMatch(
                itemName = "ark-src.zip",
                itemSize = 0L,
                candidateName = "ark-src.zip",
                candidateSize = 512L,
                isTrashed = false,
            ),
        )

        val original = Downloads.Item(
            id = 42L,
            name = "ark-src.zip",
            uri = "content://media/external/downloads/100",
            mime = "application/zip",
            size = 2_048_000L,
            time = 1_700_000_000_000L,
            source = "https://github.com/org/repo/archive/main.zip",
        )
        val relinked = Downloads.resolveRelinkedItem(
            item = original,
            newUri = "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fark-src.zip",
            resolvedName = "ark-src (1).zip",
            resolvedSize = 2_048_512L,
        )
        assertEquals(42L, relinked.id)
        assertEquals("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fark-src.zip", relinked.uri)
        assertEquals("ark-src (1).zip", relinked.name)
        assertEquals(2_048_512L, relinked.size)
        assertEquals(original.source, relinked.source)
    }

    @Test
    fun nextDownloadIdIsStrictlyMonotonicWithinSameMillisecond() {
        val t = 1_800_000_000_000L
        val id1 = Downloads.nextDownloadId(t)
        val id2 = Downloads.nextDownloadId(t)
        val id3 = Downloads.nextDownloadId(t - 500L)
        val id4 = Downloads.nextDownloadId(t + 10_000L)
        assertTrue(id2 > id1)
        assertTrue(id3 > id2)
        assertEquals(t + 10_000L, id4)
    }

    @Test
    fun downloadServiceSyncRespectsPendingForegroundStartContract() {
        assertEquals(
            DownloadService.SyncAction.START_FOREGROUND,
            DownloadService.decideSyncAction(activeCount = 1, serviceRunning = false, startPending = false),
        )
        assertEquals(
            DownloadService.SyncAction.NOOP,
            DownloadService.decideSyncAction(activeCount = 1, serviceRunning = false, startPending = true),
        )
        assertEquals(
            DownloadService.SyncAction.UPDATE_NOTIFICATION,
            DownloadService.decideSyncAction(activeCount = 1, serviceRunning = true, startPending = false),
        )
        // Crucial case: download failed/finished right after startForegroundService() before onStartCommand() ran.
        assertEquals(
            DownloadService.SyncAction.NOOP,
            DownloadService.decideSyncAction(activeCount = 0, serviceRunning = false, startPending = true),
        )
        assertEquals(
            DownloadService.SyncAction.STOP_SERVICE,
            DownloadService.decideSyncAction(activeCount = 0, serviceRunning = true, startPending = false),
        )
        assertEquals(
            DownloadService.SyncAction.STOP_SERVICE,
            DownloadService.decideSyncAction(activeCount = 0, serviceRunning = false, startPending = false),
        )
    }
}

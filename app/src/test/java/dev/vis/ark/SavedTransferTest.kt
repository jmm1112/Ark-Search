package dev.vis.ark

import dev.vis.ark.data.PageArchive
import dev.vis.ark.data.Saved
import dev.vis.ark.data.SavedTransfer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class SavedTransferTest {

    @Test
    fun streamingHtmlRoundTripHandlesLargeListAndNestedFolders() {
        val count = 2_500
        val items = (0 until count).map { idx ->
            Saved.Item(
                url = "https://example.com/article/$idx?a=1&b=2",
                title = "Article #$idx & \"Notes\"",
                folder = if (idx % 3 == 0) "Tech / Android" else if (idx % 3 == 1) "Reading" else "",
                at = 1_700_000_000_000L + idx * 1000L,
            )
        }
        val out = ByteArrayOutputStream()
        Saved.writeHtml(items, out, title = "Reading List")
        val bytes = out.toByteArray()

        val parsed = Saved.parseStream(ByteArrayInputStream(bytes), readingDefault = true)
        assertEquals(count, parsed.size)
        assertTrue(parsed.all { it.reading })
        val sample = parsed.first { it.url == "https://example.com/article/0?a=1&b=2" }
        assertEquals("Article #0 & \"Notes\"", sample.title)
        assertEquals("Tech / Android", sample.folder)
        assertEquals(1_700_000_000_000L, sample.at)
    }

    @Test
    fun sanitizeFileNamePreventsPathTraversal() {
        val evil = "../../etc/passwd\\evil.php"
        val clean = PageArchive.sanitizeFileName(evil)
        assertFalse(clean.contains(".."))
        assertFalse(clean.contains("/"))
        assertFalse(clean.contains("\\"))
        assertTrue(clean.endsWith(".html"))
    }

    @Test
    fun manifestRoundTripPreservesBookmarksReadingAndOfflineMetadata() {
        val bookmarks = listOf(Saved.Item("https://a.example", "Site A", folder = "Work", at = 100L, reading = false))
        val reading = listOf(Saved.Item("https://b.example", "Article B", at = 200L, reading = true, read = true))
        val pages = listOf(
            PageArchive.Entry(
                id = "id-1",
                url = "https://c.example",
                title = "Offline C",
                host = "c.example",
                fileName = "c_example_1.html",
                sizeBytes = 4096L,
                savedAt = 300L,
            ),
        )
        val manifest = SavedTransfer.buildManifestJson(SavedTransfer.BUNDLE_SAVED, bookmarks, reading, pages)
        assertEquals(SavedTransfer.BUNDLE_SAVED, manifest.getString("type"))

        val parsedBm = SavedTransfer.parseSavedJsonArray(manifest.getJSONArray("bookmarks"), readingDefault = false)
        val parsedRl = SavedTransfer.parseSavedJsonArray(manifest.getJSONArray("reading"), readingDefault = true)
        assertEquals(1, parsedBm.size)
        assertEquals("Work", parsedBm[0].folder)
        assertFalse(parsedBm[0].reading)

        assertEquals(1, parsedRl.size)
        assertTrue(parsedRl[0].reading)
        assertTrue(parsedRl[0].read)
        assertEquals(1, manifest.getJSONArray("offlinePages").length())
    }

    @Test(expected = IllegalStateException::class)
    fun copyStreamEnforcesMaxBytesLimit() {
        val payload = ByteArray(4096) { 1 }
        val out = ByteArrayOutputStream()
        SavedTransfer.copyStream(ByteArrayInputStream(payload), out, maxBytes = 1024L)
    }
}

package dev.vis.ark

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.vis.ark.browser.Downloads
import dev.vis.ark.data.reorderVisibleSubset
import dev.vis.ark.sync.LocalSyncMerge
import dev.vis.ark.ui.clampPinDragDelta
import dev.vis.ark.ui.findPinDropTargetIndex
import dev.vis.ark.ui.findPinSlotTargetIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamV120PortTest {

    @Test
    fun reorderVisibleSubsetMovesForwardAndPreservesHiddenPins() {
        val items = listOf("a:0", "b:1", "c:0", "d:1", "e:0")
        val moved = reorderVisibleSubset(
            all = items,
            isVisible = { it.endsWith(":0") },
            fromVisibleIndex = 0,
            toVisibleIndex = 2,
        )
        assertEquals(listOf("c:0", "b:1", "e:0", "d:1", "a:0"), moved)
    }

    @Test
    fun reorderVisibleSubsetMovesBackwardAndPreservesHiddenPins() {
        val items = listOf("a:0", "b:1", "c:0", "d:1", "e:0")
        val moved = reorderVisibleSubset(
            all = items,
            isVisible = { it.endsWith(":0") },
            fromVisibleIndex = 2,
            toVisibleIndex = 0,
        )
        assertEquals(listOf("e:0", "b:1", "a:0", "d:1", "c:0"), moved)
    }

    @Test
    fun reorderVisibleSubsetReturnsNullOnNoOpOrOutOfBounds() {
        val items = listOf("a:0", "b:1", "c:0")
        assertNull(reorderVisibleSubset(items, { it.endsWith(":0") }, 1, 1))
        assertNull(reorderVisibleSubset(items, { it.endsWith(":0") }, -1, 1))
        assertNull(reorderVisibleSubset(items, { it.endsWith(":0") }, 0, 2))
        assertNull(reorderVisibleSubset(items, { it.endsWith(":2") }, 0, 0))
    }

    @Test
    fun findPinDropTargetIndexMatchesBoundsAndFallsBackToCurrent() {
        val keys = listOf("p0", "p1", "p2")
        val bounds = mapOf(
            "p0" to Rect(0f, 0f, 100f, 100f),
            "p1" to Rect(110f, 0f, 210f, 100f),
            "p2" to Rect(220f, 0f, 320f, 100f),
        )
        assertEquals(1, findPinDropTargetIndex(keys, bounds, 150f, 50f, currentIndex = 0))
        assertEquals(2, findPinDropTargetIndex(keys, bounds, 260f, 25f, currentIndex = 0))
        assertEquals(0, findPinDropTargetIndex(keys, bounds, 500f, 500f, currentIndex = 0))
    }

    @Test
    fun findPinSlotTargetIndexUsesHysteresisToPreventOscillation() {
        val slots = listOf(
            Rect(0f, 0f, 100f, 100f),
            Rect(108f, 0f, 208f, 100f),
            Rect(216f, 0f, 316f, 100f),
        )
        // Barely across the border of slot 0 (right=100, hysteresis pad=14 => stays in slot 0 up to 114).
        assertEquals(0, findPinSlotTargetIndex(slots, 112f, 50f, currentSlot = 0))
        // Well inside slot 1 => swaps to slot 1.
        assertEquals(1, findPinSlotTargetIndex(slots, 158f, 50f, currentSlot = 0))
        // Hovering near slot 1's left edge after swapping => stays in slot 1 (no bounce back to 0).
        assertEquals(1, findPinSlotTargetIndex(slots, 98f, 50f, currentSlot = 1))
        // Far back inside slot 0 => swaps back intentionally.
        assertEquals(0, findPinSlotTargetIndex(slots, 50f, 50f, currentSlot = 1))
    }

    @Test
    fun clampPinDragDeltaKeepsDraggedPinInsideOccupiedSlots() {
        val singleSlot = listOf(Rect(0f, 0f, 136f, 84f))
        assertEquals(Offset.Zero, clampPinDragDelta(singleSlot, 0, Offset(200f, 40f), lockVertical = true))

        val twoSlots = listOf(
            Rect(0f, 0f, 136f, 84f),
            Rect(146f, 0f, 282f, 84f),
        )
        // Rightmost pin cannot be dragged further right into empty space.
        assertEquals(Offset(0f, 0f), clampPinDragDelta(twoSlots, 1, Offset(120f, 25f), lockVertical = true))
        // Rightmost pin can move left only as far as slot 0's left edge.
        assertEquals(Offset(-146f, 0f), clampPinDragDelta(twoSlots, 1, Offset(-300f, -10f), lockVertical = true))
        // Leftmost pin cannot move past slot 0's left edge, nor past slot 1's right edge.
        assertEquals(Offset(0f, 0f), clampPinDragDelta(twoSlots, 0, Offset(-80f, 0f), lockVertical = true))
        assertEquals(Offset(146f, 0f), clampPinDragDelta(twoSlots, 0, Offset(250f, 0f), lockVertical = true))
    }

    @Test
    fun resolveOpenMimeTypeFixesApkCharsetGenericAndFallback() {
        assertEquals(
            "application/vnd.android.package-archive",
            Downloads.resolveOpenMimeType("ark.apk", "application/octet-stream"),
        )
        assertEquals(
            "application/vnd.android.package-archive",
            Downloads.resolveOpenMimeType("ark.APK", "application/zip"),
        )
        assertEquals(
            "text/plain",
            Downloads.resolveOpenMimeType("notes.txt", "text/plain; charset=utf-8"),
        )
        assertEquals(
            "application/pdf",
            Downloads.resolveOpenMimeType("report.pdf", "application/octet-stream"),
        )
        assertEquals(
            "video/mp4",
            Downloads.resolveOpenMimeType("clip.mp4", ""),
        )
        assertEquals(
            "application/epub+zip",
            Downloads.resolveOpenMimeType("book.epub", "*/*"),
        )
        assertEquals(
            "image/jpeg",
            Downloads.resolveOpenMimeType("photo.jpg", "binary/octet-stream"),
        )
        assertEquals(
            "application/custom",
            Downloads.resolveOpenMimeType("data.bin", "application/custom"),
        )
        assertEquals(
            "*/*",
            Downloads.resolveOpenMimeType("unknownfile.xyz", ""),
        )
    }

    @Test
    fun canDownloadExternallyAcceptsOnlyValidHttpAndHttpsUrls() {
        assertTrue(Downloads.canDownloadExternally("https://example.com/file.zip"))
        assertTrue(Downloads.canDownloadExternally("http://example.org/a/b.apk?x=1"))
        assertTrue(Downloads.canDownloadExternally("HTTPS://cdn.example.com/v.mp4"))
        assertFalse(Downloads.canDownloadExternally("blob:https://example.com/123"))
        assertFalse(Downloads.canDownloadExternally("data:text/plain;base64,SGVsbG8="))
        assertFalse(Downloads.canDownloadExternally("content://media/external/downloads/1"))
        assertFalse(Downloads.canDownloadExternally("about:blank"))
        assertFalse(Downloads.canDownloadExternally("https://"))
        assertFalse(Downloads.canDownloadExternally(""))
    }

    @Test
    fun mergePinsWithOrderAppliesNewerOrderWhilePreservingUniquePinsAndTombstones() {
        val local = listOf(
            LocalSyncMerge.PinRecord("https://a.example/", "A", updatedAt = 10L),
            LocalSyncMerge.PinRecord("https://b.example/", "B", updatedAt = 10L),
            LocalSyncMerge.PinRecord("https://local-only.example/", "L", updatedAt = 10L),
        )
        val remote = listOf(
            LocalSyncMerge.PinRecord("https://b.example/", "B new", updatedAt = 20L),
            LocalSyncMerge.PinRecord("https://remote-only.example/", "R", updatedAt = 15L),
            LocalSyncMerge.PinRecord("https://a.example/", "A", updatedAt = 10L),
        )

        val remoteWins = LocalSyncMerge.mergePinsWithOrder(
            local = local,
            remote = remote,
            tombstones = emptyMap(),
            localOrderUpdatedAt = 100L,
            remoteOrderUpdatedAt = 250L,
        )
        assertEquals(250L, remoteWins.orderUpdatedAt)
        assertEquals(
            listOf(
                "https://b.example/",
                "https://remote-only.example/",
                "https://a.example/",
                "https://local-only.example/",
            ),
            remoteWins.pins.map { it.url },
        )
        assertEquals("B new", remoteWins.pins.first().title)

        val localWins = LocalSyncMerge.mergePinsWithOrder(
            local = local,
            remote = remote,
            tombstones = mapOf(LocalSyncMerge.pinKey("https://remote-only.example/") to 99L),
            localOrderUpdatedAt = 300L,
            remoteOrderUpdatedAt = 250L,
        )
        assertEquals(300L, localWins.orderUpdatedAt)
        assertEquals(
            listOf(
                "https://a.example/",
                "https://b.example/",
                "https://local-only.example/",
            ),
            localWins.pins.map { it.url },
        )
    }

    @Test
    fun externalDownloadPrefIsPortableAndTranslatedAcrossAllLanguages() {
        assertFalse("downloadExternalByDefault should sync with other user preferences", dev.vis.ark.data.Prefs.isNonPortableKey("downloadExternalByDefault"))
        val keys = listOf(
            "Download link with…",
            "Download with external app",
            "Send web downloads to another download manager automatically",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = org.json.JSONObject(java.io.File("src/main/assets/lang/$code.json").readText())
            for (k in keys) {
                if (translations.optString(k).isBlank()) missing += "$code – $k"
            }
        }
        assertTrue("Missing download manager translations: $missing", missing.isEmpty())
    }
}

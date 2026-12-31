package dev.vis.ark

import dev.vis.ark.ui.MenuLayout
import dev.vis.ark.ui.Sym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuLayoutPartitionTest {

    @Test
    fun localMediaScreenshotDuplicateAndPrivateDefaultToMoreGrid() {
        val moreDefaults = listOf("local_media", "screenshot", "reopen", "duplicate", "private")
        moreDefaults.forEach { id ->
            assertTrue("$id must be in ALL", id in MenuLayout.ALL)
            assertFalse("$id must not be in ROWS", id in MenuLayout.ROWS)
            assertTrue("$id must default to GRID (More)", id in MenuLayout.GRID)
            assertFalse("$id must not be in QUICK_TOOLS", id in MenuLayout.QUICK_TOOLS)
        }
        assertTrue("media" in MenuLayout.GRID)
        assertFalse("batch_playlist" in MenuLayout.GRID)
        assertEquals("Duplicate tab", MenuLayout.label("duplicate"))
        assertEquals(Sym.ContentCopy, MenuLayout.icon("duplicate"))
        assertEquals("Screenshot", MenuLayout.label("screenshot"))
        assertEquals("Local media", MenuLayout.label("local_media"))
        assertEquals("Private", MenuLayout.label("private"))
        assertEquals(Sym.CameraAlt, MenuLayout.icon("screenshot"))
        assertEquals(Sym.PlayArrow, MenuLayout.icon("local_media"))
        assertEquals(Sym.VisibilityOff, MenuLayout.icon("private"))

        val part = MenuLayout.partition(
            allowed = MenuLayout.ALL,
            quick = MenuLayout.QUICK_TOOLS,
            rows = MenuLayout.ROWS,
            grid = MenuLayout.GRID,
        )
        moreDefaults.forEach { id ->
            assertTrue("$id must appear in More grid by default", id in part.grid)
            assertFalse("$id must not appear in hidden by default", id in part.hidden)
        }
        assertTrue(part.hidden.isEmpty())
        MenuLayout.QUICK_TOOLS.forEach { id ->
            assertTrue("$id must be in quick", id in part.quick)
            assertFalse("$id must not appear in hidden", id in part.hidden)
            assertFalse("$id must not appear in rows", id in part.rows)
            assertFalse("$id must not appear in grid", id in part.grid)
        }
    }

    @Test
    fun partitionKeepsAllFourSectionsMutuallyExclusiveAndComplete() {
        val part = MenuLayout.partition(
            allowed = MenuLayout.ALL,
            quick = listOf("translate", "pin", "find", "share"),
            rows = listOf("translate", MenuLayout.ZOOM, "desktop", "site"),
            grid = listOf("desktop", "agent", "media", "duplicate", MenuLayout.ZOOM),
        )

        val allAssigned = part.quick + part.rows + part.grid + part.hidden
        assertEquals(allAssigned.size, allAssigned.distinct().size)
        assertEquals(MenuLayout.ALL.toSet(), allAssigned.toSet())
        assertFalse("translate" in part.rows)
        assertFalse("desktop" in part.grid)
        assertFalse(MenuLayout.ZOOM in part.grid)
        assertTrue("summarize" in part.hidden)
        assertTrue("duplicate" in part.grid)
    }
}

package dev.vis.ark

import dev.vis.ark.ui.MenuLayout
import dev.vis.ark.ui.Sym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuLayoutPartitionTest {

    @Test
    fun duplicateIsAvailableInAllAndDefaultsToHiddenWithoutTouchingArkDownloader() {
        assertTrue("duplicate" in MenuLayout.ALL)
        assertFalse("duplicate" in MenuLayout.ROWS)
        assertFalse("duplicate" in MenuLayout.GRID)
        assertFalse("duplicate" in MenuLayout.QUICK_TOOLS)
        assertTrue("media" in MenuLayout.GRID)
        assertEquals("Duplicate tab", MenuLayout.label("duplicate"))
        assertEquals(Sym.ContentCopy, MenuLayout.icon("duplicate"))

        val part = MenuLayout.partition(
            allowed = MenuLayout.ALL,
            quick = MenuLayout.QUICK_TOOLS,
            rows = MenuLayout.ROWS,
            grid = MenuLayout.GRID,
        )
        assertTrue("duplicate" in part.hidden)
        assertTrue("private" in part.hidden)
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

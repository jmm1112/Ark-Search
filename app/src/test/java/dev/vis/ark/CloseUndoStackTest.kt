package dev.vis.ark

import dev.vis.ark.browser.CloseUndoStack
import dev.vis.ark.browser.formatCloseUndoMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloseUndoStackTest {

    @Test
    fun restoresClosedTabsInContinuousLifoOrder() {
        val stack = CloseUndoStack<String>(maxSize = 5, timeoutMs = 10_000L)
        stack.push("tab1", nowMs = 1_000L)
        stack.push("tab2", nowMs = 2_000L)
        stack.push("tab3", nowMs = 3_000L)

        assertEquals(3, stack.size(3_500L))
        assertEquals("tab3", stack.peek(3_500L))
        assertEquals("Closed tab3 (+2)", formatCloseUndoMessage("Closed tab3", stack.size(3_500L) - 1))

        assertEquals("tab3", stack.pop(4_000L))
        assertEquals("tab2", stack.peek(4_000L))
        assertEquals("Closed tab2 (+1)", formatCloseUndoMessage("Closed tab2", stack.size(4_000L) - 1))

        assertEquals("tab2", stack.pop(10_000L))
        assertEquals("tab1", stack.peek(10_000L))
        assertEquals("Closed tab1", formatCloseUndoMessage("Closed tab1", stack.size(10_000L) - 1))

        assertEquals("tab1", stack.pop(15_000L))
        assertNull(stack.pop(15_000L))
        assertEquals(0, stack.size(15_000L))
    }

    @Test
    fun enforcesMaxSizeAndExpiresAfterInactivity() {
        val stack = CloseUndoStack<String>(maxSize = 3, timeoutMs = 5_000L)
        stack.push("a", 0L)
        stack.push("b", 100L)
        stack.push("c", 200L)
        stack.push("d", 300L)
        assertEquals(3, stack.size(400L))
        assertEquals("d", stack.pop(400L))
        assertEquals("c", stack.pop(400L))
        assertEquals("b", stack.pop(400L))
        assertNull(stack.pop(400L))

        stack.push("stale", 1_000L)
        assertNull(stack.peek(7_000L))
        assertEquals(0, stack.size(7_000L))
    }

    @Test
    fun clearDropsPendingUndoEntriesImmediately() {
        val stack = CloseUndoStack<String>()
        stack.push("x", 1_000L)
        stack.push("y", 1_100L)
        stack.clear()
        assertEquals(0, stack.size(1_200L))
        assertNull(stack.pop(1_200L))
    }
}

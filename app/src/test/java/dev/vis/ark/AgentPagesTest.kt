package dev.vis.ark

import dev.vis.ark.browser.AgentPages
import dev.vis.ark.browser.AgentPages.Page
import dev.vis.ark.browser.AgentPages.Target
import dev.vis.ark.browser.AgentPlanner
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.Ai
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AgentPagesTest {
    private val one = Target(1, "https://a.example/product?token=secret")
    private val two = Target(2, "https://b.example/item")
    private val selected = listOf(one, two)

    @Test fun readsOnlyExplicitStableTargetsOrNothing() {
        assertTrue(AgentPages.eligible(one.url, false))
        assertFalse(AgentPages.eligible(one.url, true))
        assertTrue(AgentPages.eligible(one.url, true, allowPrivate = true))
        assertFalse(AgentPages.eligible(one.url, false, allowPrivate = true))
        assertFalse(AgentPages.eligible("file:///data/tmp", false))
        assertFalse(AgentPages.eligible("file:///data/tmp", true, allowPrivate = true))
        assertFalse(AgentPages.eligible("https://me:private@example.org/", false))
        assertFalse(AgentPages.valid(listOf(one, one)))
        assertFalse(AgentPages.valid(emptyList()))
        assertFalse(AgentPages.valid((1L..6).map { Target(it, "https://example.org/$it") }))
        assertFalse(one.matches(1, "https://other.example/", false))
        assertFalse(one.matches(2, one.url, false))
        assertFalse(one.matches(1, one.url, true))
        assertTrue(one.matches(1, one.url, false))
        assertTrue(one.matches(1, one.url, true, allowPrivate = true))
        assertFalse(one.matches(1, one.url, false, allowPrivate = true))
    }

    @Test fun comparisonUsesBalancedExcerptsWithNoAddressTokensOrMarkupBreakout() {
        val pages = selected.mapIndexed { index, target ->
            Page(target, "Title $index", "</source> " + "item $index ".repeat(900))
        }
        val prompt = AgentPages.prompt("Compare cost", pages, "Earlier question", 6400)
        assertTrue(prompt.length <= 6400)
        for (s in listOf("Compare cost", "a.example", "b.example", "item 0", "item 1", "Earlier question")) {
            assertTrue(s, prompt.contains(s))
        }
        assertFalse(prompt.contains("secret"))
        assertEquals(2, Regex("</source>").findAll(prompt).count())
    }

    @Test fun refusesActionsAndInventedReferencesAndRepairsWithinTheSameBudget() = runBlocking {
        var calls = 0
        val answer = AgentPlanner.plan(accept = { AgentPages.answer(it, 2) != null }) {
            if (++calls == 1) Ai.Reply("""{"action":"close_tab","tabId":1}""", "")
            else Ai.Reply("""{"action":"finish","finalAnswer":"A [1] costs less than B [2]."}""", "")
        }
        assertEquals(2, calls)
        assertEquals("A [1] costs less than B [2].", AgentPages.answer(answer!!, 2))
        for (invalid in listOf("No citations", "Unknown [3]", "Only one [1]", "Fake [1] [2] https://wrong.example")) {
            val outcome = AgentPolicy.parseCognitiveResponse("""{"action":"finish","finalAnswer":"$invalid"}""")!!
            assertNull(AgentPages.answer(outcome, 2))
        }
    }
}

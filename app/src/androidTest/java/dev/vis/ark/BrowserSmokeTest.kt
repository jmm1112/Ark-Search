package dev.vis.ark

import android.content.Intent
import android.net.Uri
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.AgentRunner
import dev.vis.ark.browser.AgentPages
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.awaitCancellation

/**
 * The real app end to end: another app hands Ark a link, the page loads in a new tab, and the tab list on disk
 * (written off the main thread) holds it, ready to be restored on the next start.
 */
@RunWith(AndroidJUnit4::class)
class BrowserSmokeTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()

    private fun <T> onMain(block: () -> T): T {
        var r: Result<T>? = null
        inst.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, timeoutMs: Long = 45_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (onMain(cond)) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for $what")
    }

    private fun page(title: String) =
        "data:text/html;charset=utf-8," + Uri.encode("<!doctype html><title>$title</title><h1>$title</h1><a href='#x'>link</a>")

    private fun startAgentActivity() = ActivityScenario.launch<MainActivity>(
        Intent(inst.targetContext, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SKIP_AUTO_SEARCH, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )

    @Test fun agentDockShowsInlineCountAndSwipesAway() {
        startAgentActivity().use {
            waitFor("agent UI") { AgentRunner.onOpenScreen != null }
            var cancelled = false
            try {
                onMain {
                    assertTrue(AgentRunner.start("Test card", null, AgentPolicy.AgentMode.Auto) { _, _, _, _, _, _, _ ->
                        try { awaitCancellation() } finally { cancelled = true }
                    })
                    AgentRunner.taskPlan.addAll((1..3).map { AgentPolicy.TaskPlanItem(it, "Task $it") })
                }
                waitFor("Ark AI status") { AgentRunner.currentStatus.startsWith("Waiting for Ark AI") }
                val automation = inst.uiAutomation
                // Compose exposes virtual descendants. A framework text search can skip these.
                fun find(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
                    if (node == null) return null
                    if (node.text?.contains(text) == true || node.contentDescription == text) return node
                    for (i in 0 until node.childCount) find(node.getChild(i), text)?.let { return it }
                    return null
                }
                val end = SystemClock.uptimeMillis() + 20_000
                var root = automation.rootInActiveWindow
                while ((find(root, "0/3") == null || find(root, "Waiting for Ark AI") == null) &&
                    SystemClock.uptimeMillis() < end) {
                    Thread.sleep(250)
                    root = automation.rootInActiveWindow
                }
                val bounds = Rect()
                requireNotNull(find(root, "0/3")) { "Checklist missing from the accessibility tree" }.getBoundsInScreen(bounds)
                assertTrue("Checklist wrapped: $bounds", bounds.width() > bounds.height())
                assertTrue("Ark AI progress missing", find(root, "Waiting for Ark AI") != null)
                assertTrue("Unexpected Stop button", find(root, "Stop") == null)
                inst.sendStatus(2, android.os.Bundle().apply { putString("checklistBounds", bounds.toShortString()) })
                val density = inst.targetContext.resources.displayMetrics.density
                fun swipe(dp: Int) {
                    val start = SystemClock.uptimeMillis()
                    for (i in 0..12) {
                        val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                            bounds.exactCenterX(), bounds.exactCenterY() + dp * density * i / 12f, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { inst.sendPointerSync(event) } finally { event.recycle() }
                        Thread.sleep(18)
                    }
                }
                swipe(22)
                onMain { assertEquals(AgentRunner.State.Running, AgentRunner.state) }
                swipe(115)
                waitFor("dismiss and cancel", 5_000) { cancelled && AgentRunner.state == AgentRunner.State.Idle }
            } finally {
                onMain { AgentRunner.cancelAll(silent = true) }
            }
        }
    }

    @Test fun autopilotTimesOutAndResumesFromHome() {
        startAgentActivity().use {
            waitFor("agent UI") { AgentRunner.onOpenScreen != null }
            var calls = 0
            try {
                onMain {
                    assertTrue(AgentRunner.start("What is two plus two?", null, AgentPolicy.AgentMode.Auto) {
                        _, _, _, _, _, _, progress ->
                        if (++calls == 1) {
                            progress(Ai.AgentProgress.REASONING)
                            awaitCancellation()
                        }
                        Ai.Reply("""{"action":"finish","finalAnswer":"Four"}""", "fixture")
                    })
                }
                waitFor("provider progress") { AgentRunner.currentStatus.contains("is processing") }
                waitFor("silent provider deadline", 55_000) { AgentRunner.state != AgentRunner.State.Running }
                onMain {
                    assertEquals(AgentRunner.State.PausedForUser, AgentRunner.state)
                    assertTrue(AgentRunner.providerIssue)
                    assertTrue(AgentRunner.pauseReason.orEmpty().contains("35s"))
                    assertEquals(0, AgentRunner.stepNumber)
                    AgentRunner.resume()
                }
                waitFor("resumed answer") { AgentRunner.state != AgentRunner.State.Running }
                onMain {
                    assertEquals(AgentRunner.error, AgentRunner.State.Completed, AgentRunner.state)
                    assertEquals("Four", AgentRunner.finalAnswer)
                    assertEquals(2, calls)
                }
            } finally {
                onMain { AgentRunner.cancelAll(silent = true) }
            }
        }
    }

    @Test fun autopilotContinuesPastThirtyThenBlocksARepeatedClick() = withTaskFixture { tab, url ->
        var calls = 0
        onMain {
            assertTrue(AgentRunner.start("Inspect the local pages in sequence", tab, AgentPolicy.AgentMode.Auto) {
                system, prompt, _, _, _, _, _ ->
                assertFalse(system.contains("browse_for_me"))
                val expected = if (calls == 0) url else "$url?page=$calls"
                assertTrue(prompt.contains("URL: $expected\n"))
                val reply = if (++calls <= 32) """{"action":"navigate","url":"$url?page=$calls"}"""
                    else """{"action":"finish","finalAnswer":"Checked all pages"}"""
                Ai.Reply(reply, "fixture")
            })
        }
        waitFor("more than 30 actions", 300_000) { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertEquals("After $calls replies: " + (AgentRunner.error ?: AgentRunner.pauseReason), AgentRunner.State.Completed, AgentRunner.state)
            assertEquals(33, AgentRunner.stepNumber)
            assertEquals("$url?page=32", tab.url)
            calls = 0
            assertTrue(AgentRunner.start("Reveal the result once", tab, AgentPolicy.AgentMode.Auto) {
                _, prompt, _, _, _, _, _ ->
                if (++calls == 3) assertTrue(prompt.contains("ReflectionRequired:"))
                Ai.Reply("""{"action":"click","targetId":1,"summary":"Attempt $calls"}""", "fixture")
            })
        }
        waitFor("pause before duplicate click", 60_000) { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertEquals(AgentRunner.error, AgentRunner.State.PausedForUser, AgentRunner.state)
            assertEquals(1, AgentRunner.stepNumber)
            assertEquals(3, calls)
            assertTrue(AgentRunner.logs.count { it.ok } == 1)
        }
    }

    @Test fun autopilotRecoversWithoutRepeatingARealPageAction() = withTaskFixture { tab, url ->
        var calls = 0
        val prompts = mutableListOf<String>()
        onMain {
            assertTrue(AgentRunner.start("Reveal the result and report it", tab, AgentPolicy.AgentMode.Auto) {
                _, prompt, _, _, _, _, _ ->
                prompts += prompt
                val reply = when (++calls) {
                    1 -> "invalid response"
                    2 -> """{"action":{"name":"click","arguments":{"targetId":1}},"plan":["Reveal","Read"]}"""
                    3, 4 -> "no action"
                    5 -> """{"action":"ask_user","summary":"Which section should I report?"}"""
                    6 -> """{"action":"extract_page","doneSteps":[1]}"""
                    else -> """{"action":"finish","finalAnswer":"Local observation number 1","doneSteps":[1,2]}"""
                }
                Ai.Reply(reply, "fixture")
            })
        }
        waitFor("recoverable pause") { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertEquals(AgentRunner.error, AgentRunner.State.PausedForUser, AgentRunner.state)
            assertEquals(1, AgentRunner.stepNumber)
            assertEquals(2, AgentRunner.taskPlan.size)
            assertEquals(prompts[0], prompts[1])
            assertTrue(prompts[2].contains("Local observation number 1"))
            AgentRunner.resume()
        }
        waitFor("clarifying question") { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertTrue(AgentRunner.awaitingAnswer)
            AgentRunner.answerQuestion("Use the local observation")
        }
        waitFor("task completion") { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertEquals(AgentRunner.error, AgentRunner.State.Completed, AgentRunner.state)
            assertEquals(7, calls)
            assertTrue(prompts.last().contains("Use the local observation"))
            val evidence = prompts.last().substringAfter("<evidence>", "").substringBefore("</evidence>")
            assertTrue(evidence.contains("[1] Ark task fixture"))
            assertTrue(evidence.contains("Local observation number 1"))
            assertEquals("Local observation number 1", AgentRunner.finalAnswer)
            assertEquals(url, AgentRunner.resultLinks.first().url)
            assertTrue(AgentRunner.start("Find observation on this page", tab, AgentPolicy.AgentMode.Auto) {
                _, _, _, _, _, _, _ -> error("Local find must not call a provider")
            })
        }
        waitFor("local find") { AgentRunner.state != AgentRunner.State.Running }
        onMain {
            assertEquals(AgentRunner.error, AgentRunner.State.Completed, AgentRunner.state)
            assertEquals(1, AgentRunner.stepNumber)
        }
        val otherUrl = url + "?other"
        val other = onMain { Browser.newTab(otherUrl) }
        try {
            waitFor("second fixture page", 120_000) {
                other.port != null && other.title == "Ark task fixture" && !other.loading
            }
            var attempts = 0
            onMain {
                val pages = listOf(AgentPages.Target(tab.id, url), AgentPages.Target(other.id, otherUrl))
                assertTrue(AgentRunner.start("Compare these two pages", other, pages = pages) {
                    _, prompt, image, _, _, _, _ ->
                    assertTrue(image == null)
                    assertTrue(prompt.contains("Local observation number 1"))
                    assertTrue(prompt.contains("Result hidden"))
                    assertFalse(prompt.contains("?other"))
                    val reply = if (++attempts == 1) """{"action":"close_tab","scope":"current"}"""
                        else """{"action":"finish","finalAnswer":"Revealed [1] and hidden [2]."}"""
                    Ai.Reply(reply, "fixture")
                })
            }
            waitFor("comparison") { AgentRunner.state != AgentRunner.State.Running }
            onMain {
                assertEquals(AgentRunner.error, AgentRunner.State.Completed, AgentRunner.state)
                assertEquals(2, attempts)
                assertTrue(Browser.current === other && Browser.tabs.contains(tab))
                assertEquals(listOf(url, otherUrl), AgentRunner.resultLinks.filter { it.kind == "open" }.map { it.url })
            }
        } finally {
            onMain { Browser.close(other, undoable = false) }
        }
    }

    private fun withTaskFixture(runTest: (dev.vis.ark.browser.Tab, String) -> Unit) {
        val html = """
            <!doctype html><meta name="viewport" content="width=device-width"><title>Ark task fixture</title>
            <main><button onclick="document.querySelector('p').textContent='Local observation number '+(++window.clicks)">
            Reveal result</button><p>Result hidden</p></main><script>window.clicks=0</script>
        """.trimIndent().toByteArray()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val url = "http://127.0.0.1:" + server.localPort + "/task"
            val worker = thread(isDaemon = true, name = "ark-test-page") {
                while (!server.isClosed) {
                    try {
                        server.accept().use { client ->
                            client.soTimeout = 3000
                            val reader = client.getInputStream().bufferedReader()
                            while (!reader.readLine().isNullOrBlank()) { /* consume headers */ }
                            val out = client.getOutputStream()
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\n" +
                                "Content-Length: " + html.size + "\r\n\r\n").toByteArray())
                            out.write(html)
                            out.flush()
                        }
                    } catch (_: IOException) {
                        // Gecko can drop speculative connections before sending a request.
                    }
                }
            }
            try {
                startAgentActivity().use {
                    waitFor("browser helper") { Engine.helper != null && AgentRunner.onOpenScreen != null }
                    val tab = onMain { Browser.newTab(url) }
                    try {
                        // Cold Gecko and extension initialization have a separate budget from agent turns.
                        try {
                            waitFor("fixture page", 120_000) { tab.port != null && tab.title == "Ark task fixture" && !tab.loading }
                        } catch (e: AssertionError) {
                            val status = onMain {
                                "loading=" + tab.loading + ", progress=" + tab.progress + ", connected=" + (tab.port != null) +
                                    ", fixtureTitle=" + (tab.title == "Ark task fixture") + ", failed=" + (tab.failedUri != null)
                            }
                            throw AssertionError("Local fixture did not become ready. " + status, e)
                        }
                        runTest(tab, url)
                    } finally {
                        onMain { AgentRunner.cancelAll(silent = true); Browser.close(tab, undoable = false) }
                    }
                }
            } finally {
                server.close()
                worker.join(4000)
            }
        }
    }

    @Test fun linkFromAnotherAppLoadsAndIsSaved() {
        val title = "ArkSmoke${System.nanoTime()}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(page(title)))
            .setClassName(inst.targetContext, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            waitFor("the page to load") { Browser.tabs.any { t -> t.title == title && !t.loading && t.progress == 100 } }
            val tab = onMain { Browser.tabs.first { t -> t.title == title } }
            assertEquals(tab.id, onMain { Browser.currentId })

            // A second tab, then back: switching keeps both alive and the right one current.
            val second = "ArkSmoke2-${System.nanoTime()}"
            onMain { Browser.newTab(page(second)) }
            waitFor("the second tab") { Browser.tabs.any { t -> t.title == second && !t.loading } }
            onMain { Browser.select(tab) }
            assertEquals(tab.id, onMain { Browser.currentId })

            onMain { Browser.saveNow(sync = true) }
            val saved = File(inst.targetContext.filesDir, "session/tabs.json")
            assertTrue("session/tabs.json written", saved.exists())
            val o = JSONObject(saved.readText())
            val arr = o.getJSONArray("tabs")
            val titles = (0 until arr.length()).map { arr.getJSONObject(it).getString("title") }
            assertTrue(titles.toString(), title in titles && second in titles)
            assertEquals(tab.id, o.getLong("current"))

            // Closing both leaves no trace of them in the saved list.
            onMain { Browser.tabs.filter { t -> t.title == title || t.title == second }.forEach { t -> Browser.close(t, undoable = false) } }
            onMain { Browser.saveNow(sync = true) }
            assertTrue(!saved.readText().contains(title))
        }
    }

    @Test fun backgroundTabsUnloadAndComeBack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val made = onMain { (1..9).map { i -> Browser.newTab(page("Unload$i"), select = true) } }
            waitFor("pages and their saved state") { made.all { t -> !t.loading && t.progress == 100 && t.state != null } }
            onMain { Browser.select(made.last()); Browser.sleepCheck(2) } // as when Android reports low memory
            val live = onMain { made.count { t -> t.session != null } }
            assertTrue("live sessions: $live", live == 1) // only the tab in front stays awake
            val unloaded = onMain { made.first { t -> t.session == null } }
            onMain { Browser.select(unloaded) }
            waitFor("the unloaded tab to come back") { unloaded.session != null && !unloaded.loading && unloaded.title == "Unload1" }
            onMain { made.forEach { t -> Browser.close(t, undoable = false) } }
        }
    }

    @Test fun manyTabsOpenAndCloseWithoutCrashing() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val made = onMain { (1..12).map { i -> Browser.newTab(page("Stress$i"), select = i % 3 == 0) } }
            waitFor("all pages") { made.all { t -> !t.loading && t.progress == 100 } }
            onMain { made.shuffled().forEach { t -> Browser.close(t, undoable = false) } }
            assertTrue(onMain { made.none { t -> t in Browser.tabs } })
        }
    }
}

package dev.vis.ark

import dev.vis.ark.browser.AgentPlanner
import dev.vis.ark.browser.Ai
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class AgentTransportTest {
    // Only the destination is substituted. The requests, headers, sockets and parser are real.
    private fun withServer(vararg replies: String, test: suspend (Ai.Setup) -> Unit): List<JSONObject> {
        val requests = mutableListOf<JSONObject>()
        val release = CountDownLatch(1)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                for (response in replies) {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader()
                        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val size = headers.single { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt()
                        val body = CharArray(size)
                        // ASCII-only request fixture.
                        var pos = 0
                        while (pos < size) pos += input.read(body, pos, size - pos).also { check(it > 0) }
                        requests += JSONObject(String(body))
                        if (response == "stall") {
                            release.await(5, TimeUnit.SECONDS)
                        } else {
                            val status = if (response == "reject") "422 Unprocessable Entity" else "200 OK"
                            socket.getOutputStream().write(("HTTP/1.1 $status\r\nConnection: close\r\n" +
                                "Content-Type: text/event-stream\r\n\r\n" + response).toByteArray())
                        }
                    }
                }
            }
            try {
                runBlocking { test(Ai.Setup("custom", "", "http://127.0.0.1:" + server.localPort, "nvidia/nemotron-3-ultra")) }
            } finally {
                release.countDown()
                worker.join(1500)
            }
            assertEquals(replies.size, requests.size)
            return requests
        }
    }

    @Test fun streamedPlanSurvivesFormatRejectionWithoutReenablingThinking() {
        val events = mutableListOf<Ai.AgentProgress>()
        val stream = """
            data: {"choices":[{"delta":{"reasoning_content":"private"}}]}
            data: {"choices":[{"delta":{"content":"{\"action\":"}}]}
            data: {"choices":[{"delta":{"content":"\"back\"}"},"finish_reason":"stop"}]}
            data: [DONE]
        """.trimIndent()
        val sent = withServer("reject", stream) { setup ->
            val outcome = AgentPlanner.plan {
                Ai.agentStream(setup, "system", "user", 1100) { events += it }
            }
            assertEquals("BACK", outcome?.steps?.single()?.action?.name)
        }
        assertTrue(sent[0].has("response_format"))
        assertFalse(sent[1].has("response_format"))
        for (body in sent) {
            assertTrue(body.getBoolean("stream"))
            assertFalse(body.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
        }
        assertTrue(events.contains(Ai.AgentProgress.REASONING))
        assertTrue(events.contains(Ai.AgentProgress.RECEIVING))
    }

    @Test fun incompleteStreamCannotActEvenWhenFirstChunkLooksComplete() {
        val partial = """data: {"choices":[{"delta":{"content":"{\"action\":\"back\"}"}}]}"""
        val json = """{"choices":[{"message":{"content":"{\"action\":\"wait\"}"},"finish_reason":"stop"}]}"""
        withServer(partial, json) { setup ->
            val outcome = AgentPlanner.plan { Ai.agentStream(setup, "system", "user", 1100) {} }
            assertEquals("WAIT", outcome?.steps?.single()?.action?.name)
        }
    }

    @Test fun connectionCheckRequiresAnActualActionAndNeverExecutesIt() {
        val blank = """{"choices":[{"message":{"content":null,"reasoning_content":"private"},"finish_reason":"length"}]}"""
        val wrong = """{"choices":[{"message":{"content":"{\"action\":\"back\"}"},"finish_reason":"stop"}]}"""
        val valid = """{"choices":[{"message":{"content":"{\"action\":\"wait\"}"},"finish_reason":"stop"}]}"""
        withServer(blank, blank) { assertFalse(Ai.checkAgentResponse(it)) }
        withServer(wrong) { assertFalse(Ai.checkAgentResponse(it)) }
        withServer(valid) { assertTrue(Ai.checkAgentResponse(it)) }
    }

    @Test fun deadlineInterruptsARealSocketDuringRepair() {
        withServer("{}", "stall") { setup ->
            val started = System.nanoTime()
            try {
                AgentPlanner.plan(timeoutMs = 800) { Ai.agentStream(setup, "system", "user", 1100) {} }
                fail("A silent provider must time out")
            } catch (_: AgentPlanner.DeadlineExceeded) {
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3000)
            }
        }
    }
}

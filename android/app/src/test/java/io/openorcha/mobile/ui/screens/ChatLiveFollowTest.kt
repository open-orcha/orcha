package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import io.openorcha.mobile.data.ActiveRunDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ConversationDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The chat finds the run to follow on a small server: which run, and how often it asks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h700dp")
class ChatLiveFollowTest {
    @get:Rule val rule = createComposeRule()

    private val asks = Collections.synchronizedList(mutableListOf<String>())
    private val streams = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var runs = ""
    /** What a stream does after its line. */
    @Volatile private var after = Then.STAYS
    private enum class Then { STAYS, DROPS, ENDS }
    private val server = ServerSocket(0)
    private val ada = AgentDto(id = "a1", alias = "Ada", kind = "ai", status = "working")
    private val question = listOf(TurnDto(id = "t1", seq = 1, role = "human", authorAgentId = "me", content = "Question"))
    private val chat = ConversationDto(id = "c1")
    private var ui by mutableStateOf(
        OrchaUiState(selectedContainer = StoredContainer(id = "p", displayName = "P", baseUrl = "http://0.0.0.0:${server.localPort}", humanAgentId = "me"), selectedAgent = ada),
    )

    private val chatRun = """{"run_id":"chat","status":"running","conversation_id":"c1"}"""
    private val taskRun = """{"run_id":"task","status":"running","lane":"work"}"""

    /** Each run streams one message with its own words, if it was not read before. */
    private fun serve() = thread(isDaemon = true) {
        while (true) {
            val call = runCatching { server.accept() }.getOrNull() ?: break
            thread(isDaemon = true) {
                runCatching {
                    call.use {
                        val input = it.getInputStream().bufferedReader()
                        val path = input.readLine().split(" ")[1]
                        while (input.readLine().isNotEmpty()) Unit
                        val out = it.getOutputStream()
                        if ("/stream" in path) {
                            streams += path.substringAfterLast("/")
                            val run = path.split("/")[5]
                            val line = """{"type":"assistant","message":{"content":[{"type":"text","text":"First of $run\n\nLast of $run"}]}}"""
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                            if ("after_seq" !in path) out.write("data: {\"seq\":1,\"line\":${JsonPrimitive(line)}}\n\n".toByteArray())
                            if (after == Then.ENDS) out.write("data: {\"seq\":2,\"done\":true,\"status\":\"exited\"}\n\n".toByteArray())
                            if (after == Then.STAYS) repeat(120) { out.write(": hb\n\n".toByteArray()); out.flush(); Thread.sleep(250) }
                        } else {
                            asks += path.substringAfter("?")
                            val body = """{"runs":[$runs]}""".toByteArray()
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                        }
                    }
                }
            }
        }
    }

    @After fun close() = server.close()

    private fun show() {
        serve()
        rule.setContent {
            OrchaTheme { ConversationScreen(state = ui, onBack = {}, onRefresh = {}, onSend = {}, onEnd = {}, onOpenRun = {}, onOpenTask = {}) }
        }
    }

    private fun shows(words: String) = rule.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty()

    /** Runs the clock of the screen together with the real time of the sockets. */
    private fun settle(ms: Long, until: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !until()) { rule.mainClock.advanceTimeBy(200); rule.waitForIdle(); Thread.sleep(50) }
    }

    @Test fun theReplyShowsInFullWhenItsRunWasSeenBeforeTheChat() {
        runs = chatRun
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("chat")))
        show()
        settle(10_000) { shows("First of chat  Last of chat") } // one short step: not known yet that it answers this chat
        ui = ui.copy(conversation = chat, turns = question, conversationLoaded = true)
        settle(10_000) { shows("Last of chat") }
        rule.onNodeWithText("Last of chat").assertExists()
    }

    @Test fun withNoReplyDueTheChatAsksForNoRuns() {
        runs = taskRun
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("task")), conversation = chat, conversationLoaded = true)
        show()
        settle(10_000) { shows("First of task  Last of task") }
        rule.onNodeWithText("First of task  Last of task").assertExists()
        settle(1_500)
        assertEquals(emptyList(), asks.toList())
    }

    @Test fun whileAReplyIsDueOnlyTheFirstLookIsLongAndItsRunTakesThePlace() {
        runs = taskRun
        ui = ui.copy(conversation = chat, turns = question, conversationLoaded = true)
        show()
        settle(10_000) { asks.size >= 4 }
        assertEquals("limit=3", asks.first())
        assertTrue(asks.size >= 4 && asks.drop(1).all { it == "limit=1" }, asks.toString())
        rule.onNodeWithText("First of task  Last of task").assertExists()
        runs = chatRun
        settle(10_000) { shows("Last of chat") }
        rule.onNodeWithText("Last of chat").assertExists()
    }

    @Test fun aStreamThatDropsGoesOnAfterTheLastLine() {
        after = Then.DROPS
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("task")), conversation = chat, conversationLoaded = true)
        show()
        settle(10_000) { streams.size >= 3 }
        assertEquals(listOf("stream", "stream?after_seq=1", "stream?after_seq=1"), streams.take(3))
        rule.onNodeWithText("First of task  Last of task").assertExists()
    }

    @Test fun aChatThatLoadsAfterItsRunDoesNotReadTheRunAgain() {
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("task")))
        show()
        settle(10_000) { shows("First of task  Last of task") }
        ui = ui.copy(conversation = chat, conversationLoaded = true)
        settle(10_000) { streams.size >= 2 }
        assertEquals(listOf("stream", "stream?after_seq=1"), streams.toList())
        rule.onNodeWithText("First of task  Last of task").assertExists()
    }

    @Test fun aRunThatEndedIsNotFollowedAgainFromAnOldSnapshot() {
        after = Then.ENDS
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("task")), conversation = chat, conversationLoaded = true)
        show()
        settle(10_000) { streams.isNotEmpty() }
        settle(3_000) // 12 s on the clock of the screen
        assertEquals(listOf("stream"), streams.toList())
        ui = ui.copy(selectedAgent = ada.copy(activeRun = ActiveRunDto("next")))
        settle(10_000) { streams.size >= 2 }
        assertEquals(2, streams.size)
    }

    @Test fun afterThirtyLooksTheChatAsksLessOften() {
        serve()
        rule.setContent { rememberChatLiveReply(ui.selectedContainer!!.baseUrl, ada.id, chat.id, activeRun = null, active = true, replyDue = true) {} }
        fun seconds(n: Int, until: Int = Int.MAX_VALUE) = repeat(n) { if (asks.size < until) { rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle(); Thread.sleep(50) } }
        seconds(200, until = 31)
        assertEquals(31, asks.size)
        seconds(12)
        assertEquals(31, asks.size)
        seconds(20, until = 32)
        assertEquals(32, asks.size)
    }
}

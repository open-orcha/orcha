package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextRange
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ChatRunDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.ChatSendFlow
import io.openorcha.mobile.domain.RunFeedRow
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The chat while something happens: a failed send, a new message, the first load, live steps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h700dp")
class ChatLiveTest {
    @get:Rule val rule = createComposeRule()

    private val ada = AgentDto(id = "a1", alias = "Ada", kind = "ai")
    private var ui by mutableStateOf(OrchaUiState(selectedAgent = ada, conversationLoaded = true))
    private var held: String? = null
    private var pulls = 0

    private fun show() = rule.setContent {
        OrchaTheme {
            ConversationScreen(
                state = ui, onBack = {}, onRefresh = {}, onSend = {}, onEnd = {}, onOpenRun = {}, onOpenTask = {},
                onRetry = { held.also { held = null; ui = ui.copy(sendFlow = ChatSendFlow()) } }, onPull = { pulls++ },
            )
        }
    }

    private fun turns(n: Int, lastBy: String = "agent") =
        (1..n).map { TurnDto(id = "t$it", seq = it, role = if (it == n) lastBy else "agent", authorAgentId = "x", content = "Message $it") }

    private fun failed(reason: String) = ChatSendFlow().begin("Old words", 0, false).flow.postFailed(reason)

    // rows 314 and 417: a message that was not sent

    @Test fun aFailedMessageSaysWhyAndGoesBackInTheBox() {
        held = "Old words"
        ui = ui.copy(sendFlow = failed("Embodent did not answer in time."))
        show()
        rule.onNodeWithText("Not sent — tap to retry", substring = true).assertTextContains("Embodent did not answer in time.")
        rule.onNodeWithText("Old words").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains("Old words")
        rule.onNode(hasSetTextAction()).performTextInput(" and more")
        rule.onNode(hasSetTextAction()).assertTextContains("Old words and more")
    }

    @Test fun textTypedAfterTheFailureStays() {
        held = "Old words"
        ui = ui.copy(sendFlow = failed("No connection."))
        show()
        rule.onNode(hasSetTextAction()).performTextInput("New words")
        rule.onNodeWithText("Old words").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains("Old words\n\nNew words")
        rule.onNode(hasSetTextAction()).performTextInput(" and more")
        rule.onNode(hasSetTextAction()).assertTextContains("Old words\n\nNew words and more")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun typingGoesAfterAHintAndInTheMiddleWhereThePersonPutsTheCursor() {
        show()
        rule.onNodeWithText("Any blockers?").performClick()
        val box = rule.onNode(hasSetTextAction())
        box.performTextInput(" Or not?")
        box.assertTextContains("Any blockers? Or not?")
        box.performTextInputSelection(TextRange(3))
        box.performTextInput(" new")
        box.performTextInput(" big")
        box.assertTextContains("Any new big blockers? Or not?")
    }

    @Test fun nothingToTakeBackLeavesTheBox() {
        ui = ui.copy(sendFlow = failed("No connection."))
        show()
        rule.onNode(hasSetTextAction()).performTextInput("New words")
        rule.onNodeWithText("Old words").performClick()
        rule.onNode(hasSetTextAction()).assertTextContains("New words")
    }

    // row 317: the reader's place

    private fun readOlder() {
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        rule.waitForIdle()
    }

    @Test fun aNewMessageMovesTheChatOnlyAtTheBottom() {
        ui = ui.copy(turns = turns(30)); show()
        rule.onNodeWithText("Message 30").assertIsDisplayed()
        ui = ui.copy(turns = turns(31))
        rule.onNodeWithText("Message 31").assertIsDisplayed()
        rule.onNodeWithText("New messages").assertDoesNotExist()
    }

    @Test fun aNewMessageKeepsThePlaceOfAReaderFurtherUp() {
        ui = ui.copy(turns = turns(30)); show()
        readOlder()
        ui = ui.copy(turns = turns(31))
        rule.onNodeWithText("New messages").assertIsDisplayed()
        rule.onNodeWithText("Message 31").assertDoesNotExist()
        rule.onNodeWithText("New messages").performClick()
        rule.onNodeWithText("Message 31").assertIsDisplayed()
        rule.onNodeWithText("New messages").assertDoesNotExist()
    }

    /** The app scrolls to a new message and the person drags up at that moment: the person decides. */
    @Test fun aDragDuringTheMoveKeepsThePlace() {
        ui = ui.copy(turns = turns(30)); show()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        ui = ui.copy(turns = turns(30) + TurnDto(id = "t31", seq = 31, role = "agent", authorAgentId = "x", content = "Tall\n".repeat(40)))
        repeat(6) { rule.mainClock.advanceTimeByFrame() }
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(durationMillis = 100) }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        ui = ui.copy(turns = ui.turns + TurnDto(id = "t32", seq = 32, role = "agent", authorAgentId = "x", content = "Message 32"))
        rule.onNodeWithText("New messages").assertIsDisplayed()
    }

    @Test fun myOwnMessageAlwaysShows() {
        ui = ui.copy(turns = turns(30)); show()
        readOlder()
        ui = ui.copy(turns = turns(31, lastBy = "human"))
        rule.onNodeWithText("Message 31").assertIsDisplayed()
        rule.onNodeWithText("New messages").assertDoesNotExist()
    }

    @Test fun aReaderAtTheTopKeepsTheOldestMessage() {
        ui = ui.copy(turns = turns(30)); show()
        repeat(6) { readOlder() }
        rule.onNodeWithText("Message 21").assertIsDisplayed()
        val place = rule.onNodeWithText("Message 21").fetchSemanticsNode().positionInRoot
        ui = ui.copy(turns = turns(32))
        rule.onNodeWithText("New messages").assertIsDisplayed()
        assertEquals(place, rule.onNodeWithText("Message 21").fetchSemanticsNode().positionInRoot)
    }

    @Test @Config(sdk = [34], qualifiers = "w800dp-h1280dp") fun olderMessagesThatAllFitLeaveTheReaderAtTheEnd() {
        ui = ui.copy(turns = turns(11)); show()
        rule.onNodeWithText("Load earlier", substring = true).performClick()
        rule.onNodeWithText("Message 1").assertIsDisplayed()
        ui = ui.copy(turns = turns(12))
        rule.onNodeWithText("Message 12").assertIsDisplayed()
        rule.onNodeWithText("New messages").assertDoesNotExist()
    }

    @Test fun olderMessagesKeepThePlaceOfTheReader() {
        ui = ui.copy(turns = turns(30)); show()
        repeat(6) { readOlder() }
        rule.onNodeWithText("Load earlier", substring = true).performClick()
        ui = ui.copy(turns = turns(31))
        rule.onNodeWithText("New messages").assertIsDisplayed()
    }

    // rows 319 and 320

    @Test fun theFirstLoadShowsAWheelNotAnEmptyChat() {
        ui = ui.copy(conversationLoaded = false); show()
        rule.onNodeWithContentDescription("Loading conversation").assertExists()
        rule.onNodeWithText("No conversation yet").assertDoesNotExist()
        ui = ui.copy(conversationLoaded = true)
        rule.onNodeWithText("No conversation yet").assertExists()
        rule.onNodeWithContentDescription("Loading conversation").assertDoesNotExist()
    }

    @Test fun aLateReplyCanBePulledDown() {
        ui = ui.copy(turns = turns(2, lastBy = "human"), sendFlow = ChatSendFlow().begin("Hi", 0, true).flow.postSucceeded().replyOverdue())
        show()
        rule.onNodeWithText("No reply yet — Ada may still be starting up. Pull down to refresh.").assertExists()
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        rule.waitForIdle()
        assertEquals(1, pulls)
    }

    // row 316: live steps

    private fun line(vararg parts: String) = """{"type":"assistant","message":{"content":[${parts.joinToString(",")}]}}"""
    private fun tool(name: String) = """{"type":"tool_use","name":"$name","input":{}}"""
    private fun text(words: String) = """{"type":"text","text":"$words"}"""

    private fun live(answers: Boolean) = ChatLiveReplyState().apply {
        follow(ChatRunDto(runId = "r1", status = "running"), answers)
        line(1, line(tool("Read"))); line(2, line(tool("Grep"))); line(3, line(tool("Edit")))
        line(4, line(text("The hall is done."))); line(5, line(tool("Bash")))
    }

    @Test fun aRunForThisChatShowsItsReplyAndItsSteps() {
        val state = live(answers = true)
        rule.setContent { OrchaTheme { ChatLiveReplyBlock(state, "Ada", replyDue = true) } }
        rule.onNodeWithText("Using Bash").assertExists()
        rule.onNodeWithText("Using Edit", substring = true).assertExists()
        rule.onNodeWithText("The hall is done.").assertExists()
    }

    @Test fun anotherRunShowsStepsOnly() {
        val state = live(answers = false)
        state.end("exited")
        rule.setContent { OrchaTheme { ChatLiveReplyBlock(state, "Ada", replyDue = true) } }
        rule.onNodeWithText("The hall is done.", substring = true).assertDoesNotExist()
    }

    @Test fun fourStepsStayAndAReopenedStreamAddsNone() {
        val state = live(answers = true)
        assertEquals(listOf("Grep", "Edit", "The hall is done.", "Bash"), state.rows.map { it.text })
        state.line(5, line(tool("Bash")))
        assertEquals(4, state.rows.size)
        assertEquals("Bash", state.rows.last().text)
        assertEquals("Edit", state.rows[1].text)
    }

    @Test fun aRunForThisChatGoesFirst() {
        val task = ChatRunDto("task", "running", lane = "work")
        val chat = ChatRunDto("chat", "running", conversationId = "c1")
        val old = ChatRunDto("old", "exited", conversationId = "c1")
        assertEquals("chat", pickLiveRun(listOf(old, task, chat), "c1")?.runId)
        assertEquals("task", pickLiveRun(listOf(old, task), "c1")?.runId)
        assertNull(pickLiveRun(listOf(old), "c1"))
    }

    @Test fun theRunOnScreenStaysAfterADroppedStream() {
        val newer = ChatRunDto("task", "running", lane = "work")
        val chat = ChatRunDto("chat", "running", conversationId = "c1")
        val ended = chat.copy(status = "exited")
        assertEquals("chat", pickRun(listOf(newer, ended), "c1", held = "chat")?.runId)
        assertEquals("task", pickRun(listOf(newer, ended), "c1", held = null)?.runId)
        assertEquals("chat", pickRun(listOf(newer.copy(status = "exited"), chat), "c1", held = "task")?.runId) // this chat's run comes first
        assertEquals("task", pickRun(listOf(newer), "c1", held = "gone")?.runId)
    }

    @Test fun theEndedBlockCountsFromThePersonsMessage() {
        val state = ChatLiveReplyState()
        state.follow(ChatRunDto("chat", "running", startedAt = "2026-12-25T10:00:10Z", conversationId = "c1"), answers = true)
        val started = state.startedAtMs
        assertEquals(5L, state.seconds(started + 5_000, askedAtMs = started - 10_000)) // live: since the run started
        state.endStatus = "exited"
        state.endedAtMs = started + 39_000
        assertEquals(49L, state.seconds(0, askedAtMs = started - 10_000)) // the span of the line under the reply
        assertEquals(39L, state.seconds(0, askedAtMs = null))
        state.answersChat = false
        assertEquals(39L, state.seconds(0, askedAtMs = started - 10_000))
    }

    @Test fun stepWords() {
        assertEquals("Using Bash", stepText(RunFeedRow("tool", "tool", "Bash")))
        assertEquals("Thinking", stepText(RunFeedRow("think", "thinking", "(thinking)")))
        assertEquals("one two", stepText(RunFeedRow("narrate", "narration", "one\ntwo")))
    }
}

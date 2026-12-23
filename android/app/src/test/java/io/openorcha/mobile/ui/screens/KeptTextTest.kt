package io.openorcha.mobile.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Typed text stays when a send fails, and the system Back gesture asks before it drops a draft. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class KeptTextTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val offline = "Embodent couldn't be reached."
    private val box = StoredContainer("c", "Project", "http://127.0.0.1:9", humanAgentId = "me")
    private val agents = listOf(AgentDto(id = "me", alias = "Kedar", kind = "human"), AgentDto(id = "ada", alias = "Ada"))

    private fun snapshot(tasks: List<TaskDto> = emptyList(), requests: List<RequestDto> = emptyList()) =
        ContainerSnapshot(ContainerDto("c", "Project", status = "active"), agents = agents, tasks = tasks, requests = requests)

    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(label))
    private fun typed(text: String) = rule.onNode(hasSetTextAction() and hasText(text))
    private fun back() {
        rule.waitForIdle()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    /** A sheet is its own window: call the button's action, a touch does not reach it in this test host. */
    private fun tap(text: String, last: Boolean) {
        val found = rule.onAllNodes(hasText(text) and hasClickAction() and !hasSetTextAction())
        val count = found.fetchSemanticsNodes().size
        assertTrue(count > 0, "no button with the text '$text'")
        found[if (last) count - 1 else 0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }
    private fun tapLast(text: String) = tap(text, last = true)
    private fun tapFirst(text: String) = tap(text, last = false)

    // ---- Rows 208, 210, 211: the request sheets ----

    /** Every sheet send lands here with the values it carried and its answer callback. */
    private val sent = mutableListOf<Pair<List<String?>, (String?) -> Unit>>()

    private fun requestPage(request: RequestDto) {
        rule.setContent {
            OrchaTheme {
                RequestDetailScreen(
                    state = OrchaUiState(selectedContainer = box, selectedRequest = request, snapshot = snapshot(requests = listOf(request))),
                    onBack = {},
                    onRespond = { text, done -> sent += listOf(text) to done },
                    onClose = { reason, done -> sent += listOf(reason) to done },
                    onNudge = { note, done -> sent += listOf(note) to done },
                    onEscalate = {},
                    onAcceptTask = {},
                    onRejectTask = { reason, done -> sent += listOf(reason) to done },
                    onConvert = { title, dod, assignee, _, done -> sent += listOf(title, dod, assignee) to done },
                    onOpenTask = {},
                )
            }
        }
    }

    private fun answer(index: Int, reason: String?) {
        rule.runOnIdle { sent[index].second(reason) }
        rule.waitForIdle()
    }

    @Test fun aFailedAnswerKeepsTheTextAndShowsTheReasonThenASecondTrySendsIt() {
        requestPage(RequestDto(id = "r1", payload = "Which colour?", requesterId = "ada", targetId = "me"))
        tapLast("Respond")
        field("Your answer").performTextInput("Blue, as in the logo")
        tapLast("Respond")
        assertEquals(listOf<String?>("Blue, as in the logo"), sent.single().first)

        answer(0, offline)
        typed("Blue, as in the logo").assertExists()
        rule.onNodeWithText(offline).assertExists()

        tapLast("Respond")
        rule.waitForIdle()
        rule.onNodeWithText(offline).assertDoesNotExist()
        assertEquals(listOf<String?>("Blue, as in the logo"), sent[1].first)
        answer(1, null)
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun aFailedRejectionKeepsTheReason() {
        requestPage(RequestDto(id = "r2", type = "task", payload = "Build the shop", requesterId = "ada", targetId = "me"))
        tapLast("Reject…")
        field("Why not? (required)").performTextInput("Not this month")
        tapLast("Reject")
        answer(0, offline)
        typed("Not this month").assertExists()
        rule.onNodeWithText(offline).assertExists()
        answer(0, null)
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun aFailedConversionKeepsTheTitleTheDefinitionOfDoneAndTheAssignee() {
        requestPage(RequestDto(id = "r3", status = "answered", payload = "Which colour?", response = "Blue", requesterId = "me", targetId = "ada"))
        tapLast("Turn into a task")
        field("Task title").performTextInput("Paint it blue")
        field("Definition of done").performTextInput("The logo is blue")
        tapLast("Ada")
        tapLast("Create task")
        answer(0, offline)
        typed("Paint it blue").assertExists()
        typed("The logo is blue").assertExists()
        rule.onNodeWithText(offline).assertExists()
        tapLast("Create task")
        rule.waitForIdle()
        assertEquals(listOf("Paint it blue", "The logo is blue", "Ada"), sent[1].first)
        answer(1, null)
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    // ---- Row 159: send back and request changes ----

    private val finished = TaskDto(id = "9f8e7d6c-0000-4000-8000-000000000002", title = "Build it", status = "needs_verification", result = "Done")
    private val planned = TaskDto(
        id = "9f8e7d6c-0000-4000-8000-000000000003", title = "Plan it", status = "in_progress", autonomy = "off",
        planMessage = TaskMessageDto(body = "Plan: one step", authorAlias = "Ada"),
    )

    private fun taskPage(task: TaskDto, busy: () -> Boolean = { false }) = rule.setContent {
        OrchaTheme {
            TaskDetailScreen(
                state = OrchaUiState(selectedTask = task, selectedContainer = box, snapshot = snapshot(tasks = listOf(task)), actionInFlight = busy()),
                onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
                onVerify = { approve, text, done -> sent += listOf("verify $approve", text) to done },
                onDecidePlan = { approve, text, done -> sent += listOf("plan $approve", text) to done },
                onOpenRun = {},
            )
        }
    }

    @Test fun aFailedSendBackOnTheTaskPageKeepsTheText() {
        var busy by mutableStateOf(false)
        taskPage(finished) { busy }
        tapLast("Reject…")
        field("What's missing?").performTextInput("The dark picture")
        tapLast("Send back")
        assertEquals(listOf<String?>("verify false", "The dark picture"), sent.single().first)

        // While it is on its way, Back does not close the sheet and a second tap does nothing.
        busy = true
        rule.onNodeWithText("Send back").assertIsNotEnabled()
        busy = false
        answer(0, offline)
        typed("The dark picture").assertExists()
        rule.onNodeWithText("Send back").assertIsEnabled()
        assertEquals(1, rule.onAllNodes(hasText(offline)).fetchSemanticsNodes().size)
        answer(0, null)
        rule.onNodeWithText("Send back").assertDoesNotExist()
    }

    @Test fun aFailedPlanReplyOnTheTaskPageKeepsTheText() {
        taskPage(planned)
        tapLast("Review plan")
        tapLast("Request changes…")
        field("What should change?").performTextInput("Add a test step")
        tapLast("Send back with changes")
        answer(0, offline)
        typed("Add a test step").assertExists()
        rule.onNodeWithText(offline).assertExists()
        answer(0, null)
        rule.onNodeWithText("Send back with changes").assertDoesNotExist()
    }

    private fun home(task: TaskDto) = rule.setContent {
        OrchaTheme {
            WorkspaceScreen(
                state = OrchaUiState(selectedContainer = box, snapshot = snapshot(tasks = listOf(task)), selectedTab = WorkspaceTab.Home),
                onBack = {}, onRefresh = {}, onForget = {}, onSettings = {}, onTab = {}, onOpenTask = {}, onOpenRequest = {},
                onOpenAgent = {}, onCreateTask = {},
                onDecidePlanFor = { _, approve, text, done -> sent += listOf("plan $approve", text) to done },
                onVerifyFor = { _, approve, text, done -> sent += listOf("verify $approve", text) to done },
                onSetWakes = {},
            )
        }
    }

    @Test fun aFailedSendBackFromHomeKeepsTheText() {
        home(finished)
        tapFirst("Build it")
        tapLast("Reject…")
        field("What's missing?").performTextInput("The dark picture")
        tapLast("Send back")
        answer(0, offline)
        typed("The dark picture").assertExists()
        rule.onNodeWithText(offline).assertExists()
        answer(0, null)
        rule.onNodeWithText("Send back").assertDoesNotExist()
    }

    @Test fun aFailedPlanReplyFromHomeKeepsTheText() {
        home(planned)
        tapFirst("Plan it")
        tapLast("Request changes…")
        field("What should change?").performTextInput("Add a test step")
        tapLast("Send back with changes")
        answer(0, offline)
        typed("Add a test step").assertExists()
        rule.onNodeWithText(offline).assertExists()
        answer(0, null)
        rule.onNodeWithText("Send back with changes").assertDoesNotExist()
    }

    // ---- Row 147: Back on the new task form ----

    private var left = 0

    private fun newTask() = rule.setContent {
        OrchaTheme { CreateTaskScreen(OrchaUiState(selectedContainer = box, snapshot = snapshot()), onBack = { left++ }, onCreate = { _, _, _, _, _, _, _ -> }) }
    }

    @Test fun backAsksBeforeItDropsADraftAndKeepEditingKeepsIt() {
        newTask()
        field("Title").performTextInput("Order the paint")
        back()
        rule.waitForIdle()
        assertEquals(0, left)
        rule.onNodeWithText("Your task draft will be lost.").assertExists()
        tapLast("Keep editing")
        typed("Order the paint").assertExists()
        assertEquals(0, left)

        back()
        rule.waitForIdle()
        tapLast("Discard draft")
        rule.waitForIdle()
        assertEquals(1, left)
    }

    @Test fun backOnAnEmptyFormDoesNotAsk() {
        newTask()
        rule.waitForIdle()
        rule.runOnUiThread { assertEquals(false, rule.activity.onBackPressedDispatcher.hasEnabledCallbacks()) }
        rule.onNodeWithText("Your task draft will be lost.").assertDoesNotExist()
    }
}

package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Task, plan, new-task and chat controls for each role (parity rows 150, 151 and 312). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskRoleControlsTest {
    @get:Rule val rule = createComposeRule()

    private fun acting(role: String, vararg grants: String) = Access(ActingIdentityDto("me", "me", role, grants.toList()), trusted = true)
    private val owner = acting("owner")
    private val member = acting("member")
    private val viewer = acting("viewer", Grant.MANAGE_AGENTS, Grant.ASSIGN_REVIEWERS)
    private val nonMember = Access(trusted = true)
    private val viewerReason = "Your role in this project is viewer — it's read-only."
    private val nonMemberReason = "Your GitHub account isn't a member of this project — ask an owner for an invite."

    /** No server listens here: the page shows what it already has. */
    private val project = StoredContainer("c", "House", "http://127.0.0.1:9", humanAgentId = "me")
    private val open = TaskDto(id = "t1", title = "Order the paint", status = "in_progress", assignees = listOf("Ada"))
    private val finished = open.copy(status = "needs_verification", result = "The hallway is blue.")
    private val planned = open.copy(planMessage = TaskMessageDto(body = "Plan: sand the gate."))
    private val sent = mutableListOf<String>()

    private fun show(access: Access, content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalAccess provides access) { OrchaTheme { content() } }
    }

    private fun taskPage(access: Access, task: TaskDto = open) = show(access) {
        TaskDetailScreen(
            state = OrchaUiState(selectedTask = task, selectedContainer = project),
            onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
            onVerify = { ok, _, _ -> sent += "verify $ok" }, onDecidePlan = { ok, _, _ -> sent += "plan $ok" }, onOpenRun = {},
            onSendMessage = { sent += it },
        )
    }

    // row 150: accept, reject and the comment box

    @Test fun aViewerCannotAcceptOrRejectAndHasNoCommentBox() {
        taskPage(viewer, finished)
        rule.onNodeWithText("Accept").assertIsNotEnabled().performClick()
        rule.onNodeWithText("Reject…").assertIsNotEnabled()
        rule.onNodeWithText(viewerReason).assertExists()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aNonMemberReadsTheInviteReason() {
        taskPage(nonMember, finished)
        rule.onNodeWithText("Accept").assertIsNotEnabled()
        rule.onNodeWithText(nonMemberReason).assertExists()
    }

    @Test fun aMemberAcceptsAndComments() {
        taskPage(member, finished)
        rule.onNodeWithText("Accept").assertIsEnabled()
        rule.onNodeWithText("Reject…").assertIsEnabled()
        rule.onNode(hasSetTextAction()).assertExists()
        rule.onNodeWithText("read-only", substring = true).assertDoesNotExist()
    }

    @Test fun theReviewSheetIsOffForAViewerAndSaysWhy() {
        show(viewer) { VerifySheet(finished, busy = false, onDismiss = {}) { ok, _ -> sent += "$ok" } }
        rule.onNodeWithText(viewerReason).assertExists()
        rule.onNodeWithText("Accept").assertIsNotEnabled().performClick()
        rule.onNodeWithText("Reject…").assertIsNotEnabled()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun thePlanSheetIsOffForANonMemberAndSaysWhy() {
        show(nonMember) { PlanApprovalSheet(planned, busy = false, onDismiss = {}) { ok, _ -> sent += "$ok" } }
        rule.onNodeWithText(nonMemberReason).assertExists()
        rule.onNodeWithText("Approve plan").assertIsNotEnabled().performClick()
        rule.onNodeWithText("Request changes…").assertIsNotEnabled()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aMemberApprovesThePlan() {
        show(member) { PlanApprovalSheet(planned, busy = false, onDismiss = {}) { ok, _ -> sent += "$ok" } }
        rule.onNodeWithText("Approve plan").assertIsEnabled().performClick()
        assertEquals(listOf("true"), sent)
    }

    // row 150: a new task

    private fun newTask(access: Access) {
        show(access) { CreateTaskScreen(OrchaUiState(selectedContainer = project), onBack = {}) { title, _, _, _, _, _, _ -> sent += title } }
        rule.onNode(hasSetTextAction() and hasText("Title", substring = true)).performTextInput("Paint the door")
        rule.onNode(hasSetTextAction() and hasText("Definition of done", substring = true)).performTextInput("The door is blue")
        rule.onNodeWithText("Create").performClick()
    }

    @Test fun aViewerCannotCreateATaskAndReadsWhy() {
        newTask(viewer)
        rule.onNodeWithText(viewerReason).assertExists()
        rule.onNodeWithText("Create").assertIsNotEnabled()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aMemberCreatesATask() {
        newTask(member)
        assertEquals(listOf("Paint the door"), sent)
    }

    // row 151: the reviewer and Make recurring

    private fun menu(access: Access) {
        taskPage(access)
        rule.onNodeWithContentDescription("More actions").performClick()
    }

    @Test fun aMemberHasNoRecurringAndNoReviewerChoice() {
        menu(member)
        rule.onNodeWithText("Make recurring…").assertIsNotEnabled()
        rule.onNodeWithText("Reassign…").assertIsEnabled()
        rule.onNodeWithText("Anyone").assertHasNoClickAction()
    }

    @Test fun eachPermissionOpensItsOwnControl() {
        menu(acting("member", Grant.MANAGE_AGENTS))
        rule.onNodeWithText("Make recurring…").assertIsEnabled()
        rule.onNodeWithText("Anyone").assertHasNoClickAction()
    }

    @Test fun assignReviewersOpensTheReviewerOnly() {
        menu(acting("member", Grant.ASSIGN_REVIEWERS))
        rule.onNodeWithText("Make recurring…").assertIsNotEnabled()
        rule.onNodeWithText("Anyone").assertHasClickAction()
    }

    @Test fun anOwnerUsesBothAndAViewerNone() {
        menu(owner)
        rule.onNodeWithText("Make recurring…").assertIsEnabled()
        rule.onNodeWithText("Anyone").assertHasClickAction()
    }

    @Test fun aPermissionDoesNotOpenAnythingForAViewer() {
        menu(viewer)
        rule.onNodeWithText("Make recurring…").assertIsNotEnabled()
        rule.onNodeWithText("Reassign…").assertIsNotEnabled()
        rule.onNodeWithText("Anyone").assertHasNoClickAction()
    }

    // row 312: the chat

    private fun chat(access: Access) = show(access) {
        ConversationScreen(
            state = OrchaUiState(selectedContainer = project, selectedAgent = AgentDto(id = "a1", alias = "Ada", kind = "ai"), conversationLoaded = true),
            onBack = {}, onRefresh = {}, onSend = { sent += it }, onEnd = {}, onOpenRun = {}, onOpenTask = {},
        )
    }

    @Test fun aViewerReadsWhyThereIsNoMessageBox() {
        chat(viewer)
        rule.onNodeWithText(viewerReason).assertExists()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText("Any blockers?").assertDoesNotExist()
        // They cannot send, so the empty chat does not ask them to.
        rule.onNodeWithText("No conversation yet").assertExists()
        rule.onNodeWithText("Send a message to wake", substring = true).assertDoesNotExist()
    }

    @Test fun aNonMemberReadsTheInviteReasonInTheChat() {
        chat(nonMember)
        rule.onNodeWithText(nonMemberReason).assertExists()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun aMemberWritesInTheChat() {
        chat(member)
        rule.onNode(hasSetTextAction()).assertExists()
        rule.onNodeWithText("Any blockers?").assertExists()
    }

    @Test fun withoutSignInNothingNewIsLocked() {
        chat(Access(pairedRole = "viewer"))
        rule.onNode(hasSetTextAction()).assertExists()
    }

    // Limits a viewer had before, also without sign-in: attach a file, the task's switches, the reassign swipe

    /** With sign-in, and on a server without it. */
    private val viewers = listOf(viewer, Access(pairedRole = "viewer"))
    private var acting by mutableStateOf(member)

    private fun eachRole(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalAccess provides acting) { OrchaTheme { content() } }
    }
    private fun become(access: Access) {
        rule.runOnIdle { acting = access }
        rule.waitForIdle()
    }
    private fun page(task: TaskDto) = eachRole {
        TaskDetailScreen(
            state = OrchaUiState(selectedTask = task, selectedContainer = project),
            onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
            onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {}, taskAuthority = { switches -> switches() },
        )
    }

    @Test fun aViewerCannotAttachAFile() {
        page(open)
        // The section shows when the server, or the failed call, has answered.
        rule.waitUntil(15_000) { rule.onAllNodesWithContentDescription("Attach deliverable").fetchSemanticsNodes().isNotEmpty() }
        viewers.forEach {
            become(it)
            rule.onNodeWithText("Deliverables").assertExists()
            rule.onNodeWithContentDescription("Attach deliverable").assertDoesNotExist()
        }
        become(Access(pairedRole = "member"))
        rule.onNodeWithContentDescription("Attach deliverable").assertExists()
    }

    @Test fun onlyAnOwnerTurnsTheAutonomyOfATask() {
        page(open.copy(autonomy = "off"))
        (viewers + member + nonMember + Access(pairedRole = "member")).forEach {
            become(it)
            rule.onNodeWithContentDescription("Autonomy").assertIsNotEnabled()
        }
        listOf(owner, Access(pairedRole = "owner")).forEach {
            become(it)
            rule.onNodeWithContentDescription("Autonomy").assertIsEnabled()
        }
    }

    @Test fun aViewerHasNoReassignSwipe() {
        val swipe = SemanticsMatcher("has the Reassign action") { node ->
            node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Reassign" }
        }
        eachRole { TasksTab(listOf(open), emptyList(), onOpenTask = {}, container = project) }
        viewers.forEach {
            become(it)
            rule.onNodeWithText("Order the paint", substring = true).assertExists()
            rule.onNode(swipe).assertDoesNotExist()
        }
        listOf(member, Access(pairedRole = "member")).forEach {
            become(it)
            rule.onNode(swipe).assertExists()
        }
    }
}

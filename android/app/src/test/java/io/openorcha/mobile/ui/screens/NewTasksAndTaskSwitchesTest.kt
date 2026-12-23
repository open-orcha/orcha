package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.QaHoldDto
import io.openorcha.mobile.data.QaOnDone
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDefaultsChange
import io.openorcha.mobile.data.TaskDefaultsDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.WorkflowApiException
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.TaskDefaultsController
import io.openorcha.mobile.ui.TaskRunController
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The drawn "New tasks" section, the task's two switches and the In QA card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewTasksAndTaskSwitchesTest {
    @get:Rule val rule = createComposeRule()

    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val sent = mutableListOf<TaskDefaultsChange>()
    private val task = TaskDto(id = "9f8e7d6c-0000-4000-8000-000000000002", title = "Build it", status = "in_progress", autonomy = "off")

    private fun settings(saved: TaskDefaultsDto, actor: String? = "me") {
        val c = TaskDefaultsController(scope, actor, { saved }, { null }, { change ->
            sent += change
            if (change.qaAgentId == null && !change.createQaAgent && saved.qaAgentId == null) throw WorkflowApiException("no agent", 409, "qa_agent_required")
            TaskDefaultsDto(autonomy = "on", sendToQa = "on", qaAgentId = "q")
        })
        rule.setContent {
            OrchaTheme {
                val s by c.state.collectAsState()
                Column {
                    if (s.visible) NewTasksSection(s, c)
                    TaskDefaultsQuestions(s, c, listOf(AgentDto(id = "a1", alias = "Tester"), AgentDto(id = "h", alias = "Kedar", kind = "human")))
                }
            }
        }
        rule.runOnIdle { c.load() }
        rule.waitForIdle()
    }

    private fun switches(task: TaskDto, onDone: QaOnDone?, role: String? = "owner") {
        val c = TaskRunController(scope, { }, { throw WorkflowApiException("QA is off here", 409) })
        rule.setContent {
            OrchaTheme { Column { TaskRunSwitches(task, onDone, c, hasHuman = true, memberRole = role, onAutonomySaved = {}, onQaSaved = {}) } }
        }
    }

    @Test fun turningAutonomyOnAsksForAQaAgentThenShowsTheRounds() {
        settings(TaskDefaultsDto())
        rule.onNodeWithText("Failed QA rounds").assertDoesNotExist()
        rule.onNodeWithContentDescription("Autonomy").assertIsOff().performClick()
        rule.onNodeWithText("This project has no QA agent.").assertExists()
        rule.onNodeWithText("Kedar").assertDoesNotExist() // only agents test
        rule.onNodeWithText("Tester").performClick()
        rule.onNodeWithText("Use Tester for QA").performClick()
        assertEquals(TaskDefaultsChange(autonomy = true, sendToQa = true, qaAgentId = "a1"), sent.last())
        rule.onNodeWithContentDescription("Autonomy").assertIsOn()
        rule.onNodeWithContentDescription("Send to QA").assertIsOn().assertIsNotEnabled()
        rule.onNodeWithText("Autonomy needs Send to QA.", substring = true).assertExists()
        rule.onNodeWithContentDescription("More failed QA rounds").assertIsEnabled().performClick()
        assertEquals(TaskDefaultsChange(maxFailedQaRounds = 4), sent.last())
    }

    @Test fun turningAutonomyOffOffersTheOpenTasks() {
        settings(TaskDefaultsDto(autonomy = "on", sendToQa = "on", qaAgentId = "q", openAutonomousTasks = 3))
        rule.onNodeWithContentDescription("Autonomy").performClick()
        rule.onNodeWithText("New tasks only").assertExists()
        rule.onNodeWithText("Also 3 open tasks").performClick()
        assertEquals(TaskDefaultsChange(autonomy = false, alsoOpenTasks = true), sent.single())
    }

    @Test fun withoutPermissionTheRowsOnlyRead() {
        settings(TaskDefaultsDto(sendToQa = "on"), actor = null)
        rule.onNodeWithContentDescription("Autonomy").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Send to QA").assertIsOn().assertIsNotEnabled()
        rule.onNodeWithText("Only the project owner", substring = true).assertExists()
    }

    @Test fun aTaskSwitchGoesBackWithTheServersWords() {
        switches(task, QaOnDone(supported = true))
        rule.onNodeWithText("You approve the plan and the finished work").assertExists()
        rule.onNodeWithContentDescription("Send to QA when finished").assertIsOff().performClick()
        rule.onNodeWithContentDescription("Send to QA when finished").assertIsOff()
        rule.onNodeWithText("QA is off here").assertExists()
        rule.onNodeWithContentDescription("Autonomy").performClick()
        rule.onNodeWithContentDescription("Autonomy").assertIsOn().assertTouchHeightIsEqualTo(48.dp)
        rule.onNodeWithText("This task runs by itself").assertExists()
    }

    @Test fun theProjectsPairIsLockedOnTheTask() {
        switches(task.copy(autonomy = "on", autonomySource = "project"), QaOnDone(true, true))
        rule.onNodeWithContentDescription("Send to QA when finished").assertIsOn().assertIsNotEnabled()
        rule.onNodeWithText("Autonomy needs Send to QA. Turn off Autonomy first.").assertExists()
    }

    @Test fun finishedAndNonOwnerTasksCannotChange() {
        switches(task.copy(status = "completed"), QaOnDone(true, true))
        rule.onNodeWithContentDescription("Autonomy").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Send to QA when finished").assertIsNotEnabled()
    }

    @Test fun aMemberCanChooseQaButNotAutonomy() {
        switches(task, QaOnDone(true), role = "member")
        rule.onNodeWithContentDescription("Autonomy").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Send to QA when finished").assertIsEnabled()
        rule.onNodeWithText("Only the project owner can change Autonomy.").assertExists()
    }

    private fun page(task: TaskDto) = rule.setContent {
        OrchaTheme {
            TaskDetailScreen(
                state = OrchaUiState(selectedTask = task, selectedContainer = StoredContainer("c", "Project", "http://127.0.0.1:9", humanAgentId = "h")),
                onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
                onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
            )
        }
    }

    @Test fun aTaskInQaOffersNoVerifyButtons() {
        page(task.copy(status = "needs_verification", result = "Done", qaHold = QaHoldDto("waiting", failed = 1)))
        rule.onNodeWithText("QA tests this work. You have nothing to do now.").assertExists()
        rule.onNodeWithText("1 failed round so far").assertExists()
        rule.onNodeWithText("Accept").assertDoesNotExist()
        rule.onNodeWithText("Reject…").assertDoesNotExist()
        rule.onNodeWithText("Awaiting your verification").assertDoesNotExist()
    }

    @Test fun aStoppedTaskShowsTheReasonAndTheButtons() {
        page(task.copy(status = "needs_verification", result = "Done", qaHold = QaHoldDto("stopped", 3, "3 rounds failed")))
        rule.onNodeWithText("QA stopped. 3 rounds failed").assertExists()
        rule.onNodeWithText("Accept").assertExists()
    }
}

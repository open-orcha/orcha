package io.openorcha.mobile.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.TaskPagesController
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The view model keeps the "Load more" pages while a task is open, so a project switch must
 * drop them even when the other project's Tasks tab never shows (a switch lands on Home).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class TaskPagesProjectSwitchTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val a = StoredContainer("a", "Shop", "http://127.0.0.1:9", humanAgentId = "me")
    private val b = StoredContainer("b", "Blog", "http://127.0.0.1:9", humanAgentId = "me")

    private fun task(n: Int) = TaskDto(id = "t$n", title = "Task $n", status = "ready", priority = 50, createdAt = "2026-01-01T00:00:00")

    /** Project A: 3 rows in the snapshot of 4 tasks, so "Load more (1 more)" reads task 4. */
    private val snapA = ContainerSnapshot(
        ContainerDto("a", "Shop", status = "active"),
        tasks = (1..3).map { task(it) }, taskTotal = 4, taskStatusCounts = mapOf("ready" to 4),
    )
    private val snapB = ContainerSnapshot(ContainerDto("b", "Blog", status = "active"), tasks = listOf(task(9)), taskTotal = 1)

    private fun show(state: () -> OrchaUiState, pages: TaskPagesController? = null) = rule.setContent {
        OrchaTheme {
            WorkspaceScreen(
                state = state(),
                onBack = {}, onRefresh = {}, onForget = {}, onSettings = {}, onTab = {}, onOpenTask = {}, onOpenRequest = {},
                onOpenAgent = {}, onCreateTask = {},
                onDecidePlanFor = { _, _, _, _ -> }, onVerifyFor = { _, _, _, _ -> }, onSetWakes = {},
                taskPages = pages,
            )
        }
    }

    /** Row 490: Home counts the finished tasks of the whole project, not only of the loaded rows. */
    @Test fun homeCountsTheDoneTasksThatAreNotLoaded() {
        val snap = snapA.copy(taskTotal = 903, taskStatusCounts = mapOf("ready" to 3, "completed" to 900))
        show({ OrchaUiState(selectedContainer = a, snapshot = snap, selectedTab = WorkspaceTab.Home) })
        rule.onNodeWithText("900 done", substring = true).assertExists()
    }

    /** Row 500: Search finds a task that the Tasks tab read with "Load more". */
    @Test fun searchFindsATaskOfTheLoadedPages() {
        val pages = TaskPagesController(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { _, _ ->
            ContainerTaskPage(listOf(task(4)), total = 4, hasMore = false)
        }
        show({ OrchaUiState(selectedContainer = a, snapshot = snapA, selectedTab = WorkspaceTab.Search, searchQuery = "Task 4") }, pages)
        rule.onNodeWithText("Load more tasks (1 more)").performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Load more tasks", substring = true).assertCountEquals(0)
        assertEquals(listOf("t4"), pages.state.value.extra.map { it.id })
        rule.onNode(hasText("Task 4") and !hasSetTextAction()).assertExists()
    }

    @Test fun pagesOfOneProjectDoNotComeBackAfterAnotherProjectWasOpen() {
        val pages = TaskPagesController(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { _, _ ->
            ContainerTaskPage(listOf(task(4)), total = 4, hasMore = false)
        }
        var state by mutableStateOf(OrchaUiState(selectedContainer = a, snapshot = snapA, selectedTab = WorkspaceTab.Workflows))
        show({ state }, pages)
        rule.onNodeWithText("Load more (1 more)").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Task 4").assertExists()
        assertEquals(listOf("t4"), pages.state.value.extra.map { it.id })

        // Switch to project B: the switch lands on Home, B's Tasks tab never shows.
        state = OrchaUiState(selectedContainer = b, snapshot = snapB, selectedTab = WorkspaceTab.Home)
        rule.waitForIdle()
        assertEquals("b", pages.state.value.containerId)
        assertEquals(emptyList<TaskDto>(), pages.state.value.extra)

        // Back to A, Tasks (no workflows controller: the Workflows tab shows only its Tasks list): the old page is gone and the server row offers it again.
        state = OrchaUiState(selectedContainer = a, snapshot = snapA, selectedTab = WorkspaceTab.Workflows)
        rule.waitForIdle()
        rule.onNodeWithText("Task 4").assertDoesNotExist()
        rule.onNodeWithText("Load more (1 more)").assertExists()
    }
}

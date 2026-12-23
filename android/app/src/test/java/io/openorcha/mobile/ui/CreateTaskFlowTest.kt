package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private val project = StoredContainer("c", "Project", "http://127.0.0.1:9", humanAgentId = "me")

private fun loaded(vararg taskIds: String) = ContainerSnapshot(
    ContainerDto("c", "Project", status = "active"),
    tasks = taskIds.map { TaskDto(id = it, title = it) },
)

/** The real create, navigation and open-task code. The test answers each create and each refresh. */
private class CreateFlow(override val scope: CoroutineScope) :
    ContainerNavigationActions, AgentAndWorkspaceHumanActions, TaskAndAgentDetailActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(
        OrchaUiState(route = AppRoute.CreateTask, containers = listOf(project), selectedContainer = project, snapshot = loaded("old")),
    )
    val creates = mutableListOf<CompletableDeferred<String?>>()
    val refreshes = mutableListOf<CompletableDeferred<ContainerSnapshot>>()
    val state get() = _uiState.value

    fun create() = createTask("Title", null, "Done", null, 100, emptyList(), false)

    override suspend fun sendNewTask(
        container: StoredContainer, actor: String, title: String, description: String?, definitionOfDone: String,
        assigneeAlias: String?, priority: Int, dependsOn: List<String>, notReady: Boolean,
    ): String? = CompletableDeferred<String?>().also { creates += it }.await()

    override fun refreshSelected() {
        val answer = CompletableDeferred<ContainerSnapshot>().also { refreshes += it }
        scope.launch {
            runCatching { answer.await() }
                .onSuccess { snap -> _uiState.update { it.copy(snapshot = snap) } }
                .onFailure { err -> _uiState.update { it.copy(error = err.message) } }
        }
    }

    override fun refreshSelectedTask() = Unit
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun cancelRunStream() = Unit
    override fun friendlyConnectionError(err: Throwable?): String = err?.message ?: "failed"
    override val store: ContainerStore get() = error("unused")
    override val api: OrchaApiClient get() = error("unused")
    override val json: Json get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
}

/** After Create the form closes as soon as the server has the task, whatever the refresh does. */
@OptIn(ExperimentalCoroutinesApi::class)
class CreateTaskFlowTest {
    @Test fun theFormClosesAtOnceAndAQuickRefreshOpensTheTask() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        assertEquals(AppRoute.CreateTask, flow.state.route)

        flow.creates.single().complete("new"); runCurrent()
        assertEquals(AppRoute.Workspace, flow.state.route)
        assertEquals("Task created", flow.state.toast)
        assertEquals(false, flow.state.actionInFlight)

        advanceTimeBy(NEW_TASK_WAIT_MS - 1)
        flow.refreshes.single().complete(loaded("old", "new")); runCurrent()
        assertEquals(AppRoute.TaskDetail, flow.state.route)
        assertEquals("new", flow.state.selectedTask?.id)
    }

    /** After the short wait the person can have a sheet open with typed text, so nothing moves them. */
    @Test fun aSlowRefreshLeavesThePersonOnTheProject() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        flow.creates.single().complete("new"); runCurrent()
        assertEquals(AppRoute.Workspace, flow.state.route)

        advanceTimeBy(NEW_TASK_WAIT_MS + 1)
        flow.refreshes.single().complete(loaded("old", "new")); advanceUntilIdle()
        assertEquals(AppRoute.Workspace, flow.state.route)
        assertNull(flow.state.selectedTask)
        assertEquals("Task created", flow.state.toast)
    }

    @Test fun aPersonWhoLeftTheProjectIsNotMoved() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        flow.creates.single().complete("new"); runCurrent()
        flow._uiState.update { it.copy(route = AppRoute.Containers, selectedContainer = null) }; runCurrent()
        flow.refreshes.single().complete(loaded("old", "new")); advanceUntilIdle()
        assertEquals(AppRoute.Containers, flow.state.route)
        assertNull(flow.state.selectedTask)
    }

    @Test fun aFailedRefreshStillClosesTheFormAndReportsTheCreate() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        flow.creates.single().complete("new"); runCurrent()
        flow.refreshes.single().completeExceptionally(IOException("offline")); advanceUntilIdle()
        assertEquals(AppRoute.Workspace, flow.state.route)
        assertEquals("Task created", flow.state.toast)
        assertNull(flow.state.selectedTask)

        // The wait is over: a much later refresh does not move the person.
        flow._uiState.update { it.copy(snapshot = loaded("old", "new")) }; advanceUntilIdle()
        assertEquals(AppRoute.Workspace, flow.state.route)
    }

    @Test fun aFailedCreateKeepsTheFormAndSaysWhy() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        flow.creates.single().completeExceptionally(IOException("offline")); advanceUntilIdle()
        assertEquals(AppRoute.CreateTask, flow.state.route)
        assertEquals("offline", flow.state.error)
        assertNull(flow.state.toast)
        assertEquals(0, flow.refreshes.size)

        flow.create(); runCurrent()
        assertEquals(2, flow.creates.size)
        flow.creates[1].complete("new"); runCurrent()
        flow.refreshes.single().complete(loaded("old", "new")); advanceUntilIdle()
    }

    @Test fun aSecondTapSendsNothing() = runTest {
        val flow = CreateFlow(this)
        flow.create(); flow.create(); runCurrent()
        flow.create(); runCurrent()
        assertEquals(1, flow.creates.size)
        flow.creates.single().complete("new"); runCurrent()
        flow.refreshes.single().complete(loaded("old", "new")); advanceUntilIdle()
    }

    @Test fun aPersonWhoWentToAnotherTabIsNotMoved() = runTest {
        val flow = CreateFlow(this)
        flow.create(); runCurrent()
        flow.creates.single().complete("new"); runCurrent()
        flow._uiState.update { it.copy(selectedTab = WorkspaceTab.Agents) }; runCurrent()
        flow.refreshes.single().complete(loaded("old", "new")); advanceUntilIdle()
        assertEquals(AppRoute.Workspace, flow.state.route)
        assertNull(flow.state.selectedTask)
    }
}

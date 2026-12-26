package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private val shop = StoredContainer("c", "Shop", "http://127.0.0.1:9", humanAgentId = "me")
private fun task(n: Int) = TaskDto(id = "t$n", title = "Task $n", status = "ready")

/** The real open-task code, with the pages the Tasks tab read past the snapshot's 1000 rows. */
private class OpenFlow(override val scope: CoroutineScope, override val taskPages: TaskPagesController) :
    ContainerNavigationActions, TaskAndAgentDetailActions, QualityNavActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(
        OrchaUiState(
            route = AppRoute.Workspace, containers = listOf(shop), selectedContainer = shop,
            snapshot = ContainerSnapshot(ContainerDto("c", "Shop", status = "active"), tasks = (1..1000).map { task(it) }),
        ),
    )
    val state get() = _uiState.value

    var reads = 0
    override fun refreshSelected() { reads++ }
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

/** Code review probe: a task read with "Load more" opens like a task of the first 1000 rows. */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenTaskPastCapTest {
    @Test fun aTaskPastTheFirst1000RowsOpens() = runTest(UnconfinedTestDispatcher()) {
        val pages = TaskPagesController(backgroundScope) { _, _ -> ContainerTaskPage(listOf(task(1001)), total = 1001) }
        val flow = OpenFlow(backgroundScope, pages)
        flow.openTask("t1000")
        assertEquals(AppRoute.TaskDetail, flow.state.route)
        assertEquals("t1000", flow.state.selectedTask?.id)
        flow._uiState.value = flow.state.copy(route = AppRoute.Workspace, selectedTask = null)

        flow.openTask("t1001")
        assertEquals(AppRoute.Workspace, flow.state.route)
        pages.loadMore(shop, flow.state.snapshot!!.tasks)
        flow.openTask("t1001")
        assertEquals(AppRoute.TaskDetail, flow.state.route)
        assertEquals("t1001", flow.state.selectedTask?.id)
    }

    @Test fun pagesOfAnotherProjectDoNotOpen() = runTest(UnconfinedTestDispatcher()) {
        val pages = TaskPagesController(backgroundScope) { _, _ -> ContainerTaskPage(listOf(task(1001)), total = 1001) }
        val flow = OpenFlow(backgroundScope, pages)
        pages.loadMore(shop.copy(id = "other"), emptyList())
        flow.openTask("t1001")
        assertEquals(AppRoute.Workspace, flow.state.route)
        assertNull(flow.state.selectedTask)
    }

    /** Row 499: a task of "Depends on" that the phone did not load opens with the title and status of the server. */
    @Test fun aTaskOfDependsOnOpensWhenItIsNotLoaded() = runTest(UnconfinedTestDispatcher()) {
        val flow = OpenFlow(backgroundScope, TaskPagesController(backgroundScope) { _, _ -> ContainerTaskPage(emptyList(), total = 1001) })
        val need = io.openorcha.mobile.data.UpstreamTaskDto("t2000", "Order the pots", "completed", satisfied = true)
        flow._uiState.value = flow.state.copy(taskNeeds = TaskNeeds("t1", listOf(need, need.copy(taskId = "t2", title = "old"))))
        flow.openTask("t2000")
        assertEquals("Order the pots" to "completed", flow.state.selectedTask?.let { it.title to it.status })
        assertEquals(true, flow.state.selectedTask?.partial, "the page knows that the rest is missing")
        assertEquals(1, flow.reads, "the whole task is read")
        flow.openTask("t2")
        assertEquals("Task 2", flow.state.selectedTask?.title, "the loaded row is the better one")
        assertEquals(false, flow.state.selectedTask?.partial)
        assertEquals(1, flow.reads)
    }

    /** Row 256: "Open task" on a GitHub item, then Back, is the item again, as on the iPhone. */
    @Test fun backFromATaskReturnsToTheGitHubItemThatOpenedIt() = runTest(UnconfinedTestDispatcher()) {
        val flow = OpenFlow(backgroundScope, TaskPagesController(backgroundScope) { _, _ -> ContainerTaskPage(emptyList(), total = 0) })
        for (from in listOf(AppRoute.GitHubHub, AppRoute.GitHubIssueDetail, AppRoute.GitHubPullDetail)) {
            flow._uiState.value = flow.state.copy(route = from, githubReturnRoute = AppRoute.TaskDetail)
            flow.openTask("t1")
            assertNull(flow.state.githubReturnRoute, "that task page now has another task")
            flow.backFromDetail()
            assertEquals(from, flow.state.route)
            assertNull(flow.state.selectedTask)
        }
        flow._uiState.value = flow.state.copy(route = AppRoute.Workspace)
        flow.openTask("t1")
        flow.backFromDetail()
        assertEquals(AppRoute.Workspace, flow.state.route)
    }
}

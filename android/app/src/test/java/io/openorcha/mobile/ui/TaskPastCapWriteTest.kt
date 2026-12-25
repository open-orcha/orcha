package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.domain.TaskPaging
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val shop = StoredContainer("c1", "Shop", "http://0.0.0.0:9", humanAgentId = "me")
private val blog = StoredContainer("c2", "Blog", "http://0.0.0.0:9", humanAgentId = "me")

private fun task(n: Int, status: String = "ready") = TaskDto(id = "t$n", title = "Task $n", status = status)

/** A server with more than 1000 tasks: the snapshot has the first 1000, the paged route has all of them. */
private class TaskServer(count: Int) {
    val order = (1..count).map { task(it) }.toMutableList()
    val asked = mutableListOf<Int>()
    /** Runs before each page answer: a test waits or fails here. */
    var beforePage: suspend (Int) -> Unit = {}

    fun snapshot(id: String) =
        if (id == "c1") ContainerSnapshot(ContainerDto("c1", "Shop", status = "active"), tasks = order.take(1000), taskTotal = order.size)
        else ContainerSnapshot(ContainerDto(id, "Blog", status = "active"), tasks = listOf(task(9001)), taskTotal = 1)

    suspend fun page(offset: Int): ContainerTaskPage {
        asked += offset
        beforePage(offset)
        val rows = order.drop(offset).take(TaskPaging.SERVER_PAGE)
        return ContainerTaskPage(rows, total = order.size, hasMore = offset + rows.size < order.size)
    }

    fun set(id: String, status: String) {
        val i = order.indexOfFirst { it.id == id }
        order[i] = order[i].copy(status = status)
    }
}

/** Waits like a network call: a cancel does not end it, and a closed connection answers with an IO error. */
private suspend fun CompletableDeferred<Unit>.awaitLikeNetwork() = withContext(NonCancellable) { await() }

/** The real write, refresh, poll, open and project switch code on a [TaskServer]. */
private class PastCapFlow(override val scope: CoroutineScope, val server: TaskServer) :
    ContainerNavigationActions, TaskAndAgentDetailActions, OrchaViewModelSupport {
    override val taskPages = TaskPagesController(scope) { _, offset -> server.page(offset) }
    override val _uiState = MutableStateFlow(
        OrchaUiState(route = AppRoute.Workspace, containers = listOf(shop, blog), selectedContainer = shop, snapshot = server.snapshot("c1")),
    )
    val state get() = _uiState.value
    fun loadMore() = taskPages.loadMore(shop, state.snapshot!!.tasks)
    /** The rows of the Tasks tab. */
    val rows get() = TaskPaging.merge(state.snapshot!!.tasks, taskPages.state.value.extra)
    fun row(id: String) = rows.firstOrNull { it.id == id }

    /** The person changes something: the server answers, then the app reads again. */
    fun write(change: TaskServer.() -> Unit) = runHumanAction("Saved") { _, _ -> server.change(); refreshSelected() }

    override suspend fun fetchContainerSnapshot(baseUrl: String, containerId: String) = server.snapshot(containerId)
    override fun persistContainer(container: StoredContainer) = state.containers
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

/** A task past the snapshot's 1000 rows shows what the person changed, with no pull to refresh. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskPastCapWriteTest {
    private fun run(count: Int = 1057, block: suspend TestScope.(PastCapFlow) -> Unit) =
        runTest(UnconfinedTestDispatcher()) { block(PastCapFlow(backgroundScope, TaskServer(count))) }

    @Test fun theTaskPageAndTheTasksRowShowTheWrite() = run { f ->
        f.loadMore()
        f.openTask("t1050")
        f.write { set("t1050", "cancelled") }
        assertEquals("cancelled", f.state.selectedTask?.status)
        assertEquals("cancelled", f.row("t1050")?.status)
        f.showWorkspace()
        f.openTask("t1050")
        assertEquals("cancelled", f.state.selectedTask?.status)
        assertEquals(1057, f.rows.size)
    }

    /** A new task in progress sorts in front: the last kept task moves out of the rows read before. */
    @Test fun aRowThatMovedDownStillShowsTheWrite() = run(1100) { f ->
        f.loadMore()
        f.openTask("t1100")
        f.write { order.add(0, task(2000, "in_progress")); set("t1100", "cancelled") }
        assertEquals("cancelled", f.state.selectedTask?.status)
        assertEquals("cancelled", f.row("t1100")?.status)
        assertEquals(listOf(1000, 1000, 1100), f.server.asked)
        assertEquals(1101, f.rows.size)
    }

    /** The person opens another project while the read after the write is on its way, and that read then fails. */
    @Test fun aProjectSwitchDuringTheReadWritesNoOldRows() = run(1100) { f ->
        for (failAt in listOf(1000, 1100)) {
            f.openContainer("c1")
            f.loadMore()
            val reply = CompletableDeferred<Unit>()
            var waiting = false
            f.server.beforePage = { offset -> if (offset == failAt) { waiting = true; reply.awaitLikeNetwork(); throw IOException("closed") } }
            f.write { order.add(0, task(2000 + failAt, "in_progress")); set("t1100", "cancelled") }
            assertTrue(waiting, "the write reads the kept pages again (row $failAt)")
            f.openContainer("c2")
            f.taskPages.bind("c2") // the workspace screen does this for each open project
            reply.complete(Unit)
            assertEquals(listOf("t9001"), f.rows.map { it.id })
            assertEquals(emptyList<TaskDto>(), f.taskPages.state.value.extra)
            assertEquals(null, f.state.selectedTask)
            f.server.beforePage = {}
            f.server.order.removeAt(0)
        }
    }

    @Test fun aPullToRefreshDuringTheReadWritesNoOldRows() = run(1100) { f ->
        for (fails in listOf(false, true)) {
            f.loadMore()
            val reply = CompletableDeferred<Unit>()
            var waiting = false
            f.server.beforePage = { waiting = true; reply.awaitLikeNetwork(); if (fails) throw IOException("closed") }
            f.write { set("t1100", "cancelled") }
            assertTrue(waiting, "the write reads the kept pages again")
            f.taskPages.reset()
            f.server.beforePage = {}
            reply.complete(Unit)
            assertEquals(emptyList<TaskDto>(), f.taskPages.state.value.extra)
            assertEquals(1000, f.rows.size)
        }
    }

    /** The person accepts a task of the first 1000 rows: finished tasks sort last, so it leaves them. */
    @Test fun anOpenTaskThatTheWriteMovesPastTheFirst1000RowsShowsTheWrite() = run { f ->
        f.openTask("t5")
        f.write { val t = order.removeAt(4); order.add(t.copy(status = "completed")) }
        assertEquals("completed", f.state.selectedTask?.status)
        assertEquals(1000, f.rows.size, "the read for the open task adds no rows to the Tasks tab")
    }

    /** openorcha has 1139 tasks: the accepted task goes to the very end, more than one page past the read rows. */
    @Test fun anAcceptedTaskIsFoundNearTheEndOfALongList() {
        for ((count, pages) in listOf(1139 to 0, 1250 to 1, 1560 to 0)) run(count) { f ->
            repeat(pages) { f.loadMore() }
            f.openTask("t5")
            f.write { val t = order.removeAt(4); order.add(t.copy(status = "completed")) }
            assertEquals("completed", f.state.selectedTask?.status, "$count tasks, $pages pages read")
            assertEquals(List(pages) { 1000 } + (1000 until count step 100), f.server.asked)
        }
    }

    /** A poll puts the open task back in the first 1000 rows while the read is on its way: the poll is newer. */
    @Test fun aSnapshotRowNewerThanTheReadStays() = run { f ->
        f.openTask("t5")
        val reply = CompletableDeferred<Unit>()
        f.server.beforePage = { reply.await() }
        f.write { val t = order.removeAt(4); order.add(t.copy(status = "completed")) }
        val late = f.server.order.toList()
        f.server.order.removeAll { it.id == "t5" }
        f.server.order.add(0, task(5, "in_progress"))
        f.startPolling()
        advanceTimeBy(30_001)
        assertEquals("in_progress", f.state.selectedTask?.status)
        f.server.order.clear()
        f.server.order.addAll(late)
        reply.complete(Unit)
        assertEquals("in_progress", f.state.selectedTask?.status)
    }

    /** The first page of two is read, the second fails: the rows that were read show the change. */
    @Test fun aFailedSecondPageKeepsTheFirst() = run(1200) { f ->
        f.loadMore()
        f.loadMore()
        f.openTask("t1050")
        f.server.beforePage = { if (it == 1100) throw IOException("offline") }
        f.write { set("t1050", "cancelled"); set("t1150", "cancelled") }
        assertEquals("cancelled", f.state.selectedTask?.status)
        assertEquals("cancelled", f.row("t1050")?.status)
        assertEquals("ready", f.row("t1150")?.status)
        assertEquals(1200, f.rows.size)
    }

    /** "Load more" answers after the person opened another project: nothing of it is shown there. */
    @Test fun aLateLoadMoreAfterAProjectSwitchAddsNoRows() = run { f ->
        val reply = CompletableDeferred<Unit>()
        f.server.beforePage = { reply.awaitLikeNetwork() }
        f.loadMore()
        f.openContainer("c2")
        f.taskPages.bind("c2")
        reply.complete(Unit)
        assertEquals(listOf("t9001"), f.rows.map { it.id })
        assertEquals(emptyList<TaskDto>(), f.taskPages.state.value.extra)
    }

    @Test fun thePollReadsNoPage() = run { f ->
        f.loadMore()
        f.server.set("t3", "in_progress")
        f.startPolling()
        advanceTimeBy(30_001)
        assertEquals("in_progress", f.row("t3")?.status)
        assertEquals(listOf(1000), f.server.asked)
    }

    @Test fun aTaskOfTheFirst1000RowsNeedsNoPageRead() = run { f ->
        f.openTask("t5")
        f.write { set("t5", "cancelled") }
        assertEquals("cancelled", f.state.selectedTask?.status)
        assertEquals(emptyList<Int>(), f.server.asked)
    }

    @Test fun aFailedReadKeepsTheRows() = run { f ->
        f.loadMore()
        f.openTask("t1050")
        f.server.beforePage = { throw IOException("offline") }
        f.write { set("t1050", "cancelled") }
        assertEquals("t1050", f.state.selectedTask?.id, "the task page stays open")
        assertEquals(1057, f.rows.size)
        assertEquals("ready", f.row("t1050")?.status)
        f.server.beforePage = {}
        f.refreshSelected()
        assertEquals("cancelled", f.row("t1050")?.status)
    }

    /** The server no longer sends a kept task: it keeps its row, and the search for it ends. */
    @Test fun aKeptTaskThatTheServerNoLongerSendsKeepsItsRow() = run(1500) { f ->
        f.loadMore()
        f.write { order.removeAll { it.id == "t1050" } }
        assertEquals("ready", f.row("t1050")?.status)
        assertEquals(listOf(1000, 1000, 1100), f.server.asked)
    }

    /** "Load more" and the read after a write wait for each other, so no page is lost. */
    @Test fun loadMoreDuringTheReadAddsItsPageAfterIt() = run(1300) { f ->
        f.loadMore()
        val reply = CompletableDeferred<Unit>()
        f.server.beforePage = { reply.await() }
        f.write { set("t1050", "cancelled") }
        f.loadMore()
        assertTrue(f.taskPages.state.value.loading)
        f.server.beforePage = {}
        reply.complete(Unit)
        assertEquals(1200, f.rows.size)
        assertEquals("cancelled", f.row("t1050")?.status)
        assertEquals(listOf(1000, 1000, 1100), f.server.asked)
    }
}

package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.TaskPagesController
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CompletableDeferred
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
 * Tasks tab past the snapshot's 1000-row cap: the pills show task_status_counts, and
 * "Load more (N more)" reads the rest. "N tasks" = task_total, the root task included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class TasksPastCapTest {
    @get:Rule val rule = createComposeRule()

    private val project = StoredContainer("c", "Shop", "http://0.0.0.0:9", humanAgentId = "me")
    private val asked = mutableListOf<Int>()

    private fun task(n: Int, status: String = "ready") =
        TaskDto(id = "t$n", title = "Task $n", status = status, priority = 50, createdAt = "2026-01-01T00:00:00")

    /** A project of [total] tasks: the root plus [total] - 1 ready tasks (all Active); the snapshot holds 1000 rows. */
    private fun rows(total: Int): List<TaskDto> =
        (listOf(task(1, "in_progress").copy(isRoot = true)) + (2..total).map { task(it) }).take(1000)

    private fun counts(total: Int) = mapOf("ready" to total - 1)

    private fun show(
        tasks: List<TaskDto>,
        total: Int?,
        statusCounts: Map<String, Int>?,
        pages: TaskPagesController? = null,
    ) = rule.setContent {
        OrchaTheme {
            TasksTab(
                tasks, emptyList(), onOpenTask = {}, container = project,
                taskTotal = total, statusCounts = statusCounts, taskPages = pages,
            )
        }
    }

    private fun list() = rule.onNode(hasScrollToKeyAction())

    /** Taps the local "Load more · X of Y" row until every loaded row shows. */
    private fun revealLoadedRows(): Int {
        var taps = 0
        while (hasKey("tasks-load-more")) {
            rule.onNodeWithText("Load more ·", substring = true).performClick()
            rule.waitForIdle()
            taps++
        }
        return taps
    }

    /** Scrolls the list to [key]; false when the list has no such row (rows off screen are not drawn). */
    private fun hasKey(key: String): Boolean = try {
        list().performScrollToKey(key)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    @Test fun thousandTasksShowAll1000AndNoServerRow() {
        show(rows(1000), total = 1000, statusCounts = counts(1000))
        rule.onNodeWithText("All 1000").assertExists()
        rule.onNodeWithText("Active 1000").assertExists()
        rule.onNodeWithText("Done 0").assertExists()
        // 1000 rows at 30 a time: 33 taps of the local row, then no server row.
        assertEquals(33, revealLoadedRows())
        assertEquals(false, hasKey("tasks-server-more"))
    }

    @Test fun thousandAndOneTasksShowAll1001AndLoadTheLastTask() {
        val pages = TaskPagesController(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { _, offset ->
            asked += offset
            // The page holds a task the snapshot already has (rows moved by one) and task 1001.
            ContainerTaskPage(listOf(task(1000), task(1001)), total = 1001, hasMore = false)
        }
        show(rows(1001), total = 1001, statusCounts = counts(1001), pages = pages)
        rule.onNodeWithText("All 1001").assertExists()
        rule.onNodeWithText("Active 1001").assertExists()
        revealLoadedRows()
        list().performScrollToKey("tasks-server-more")
        rule.onNodeWithText("Load more (1 more)").performClick()
        rule.waitForIdle()
        assertEquals(listOf(1000), asked)
        list().performScrollToKey("t1001")
        rule.onNodeWithText("Task 1001").assertExists()
        // Task 1000 came twice (snapshot and page) but shows once: 1000 ready tasks, 2 to 1001.
        list().performScrollToKey("h-ready")
        rule.onNodeWithText("1000 tasks").assertExists()
        assertEquals(false, hasKey("tasks-server-more"))
        assertEquals(false, hasKey("tasks-load-more"))
        list().performScrollToKey("pills")
        rule.onNodeWithText("All 1001").assertExists()
    }

    @Test fun aFailedReadShowsRetryAndTheSpinnerWhileItLoads() {
        var fail = true
        val reply = CompletableDeferred<ContainerTaskPage>()
        val pages = TaskPagesController(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) { _, _ ->
            if (fail) throw IllegalStateException("offline") else reply.await()
        }
        show(rows(1001), total = 1001, statusCounts = counts(1001), pages = pages)
        revealLoadedRows()
        list().performScrollToKey("tasks-server-more")
        rule.onNodeWithText("Load more (1 more)").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Couldn't load more. Tap to retry.").assertExists()
        fail = false
        rule.onNodeWithText("Couldn't load more. Tap to retry.").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Loading more tasks").assertExists()
        reply.complete(ContainerTaskPage(listOf(task(1001)), total = 1001))
        rule.waitForIdle()
        list().performScrollToKey("t1001")
        rule.onNodeWithText("Task 1001").assertExists()
    }

    @Test fun anOlderServerCountsTheLoadedRows() {
        val five = listOf(task(1, "in_progress").copy(isRoot = true), task(2, "ready"), task(3, "pending"), task(4, "completed"), task(5, "completed"))
        show(five, total = 5, statusCounts = null)
        rule.onNodeWithText("All 5").assertExists()
        rule.onNodeWithText("Active 2").assertExists()
        rule.onNodeWithText("Backlog 1").assertExists()
        rule.onNodeWithText("Done 2").assertExists()
        assertEquals(false, hasKey("tasks-server-more"))
        assertEquals(false, hasKey("tasks-load-more"))
    }

    @Test fun aServerWithoutTheCountsStillOffersTheRestButCountsRows() {
        show(rows(1001), total = 1001, statusCounts = null)
        rule.onNodeWithText("All 1000").assertExists()
        revealLoadedRows()
        list().performScrollToKey("tasks-server-more")
        rule.onNode(hasText("Load more (1 more)")).assertExists()
    }
}

/** The pill counts on their own: true totals, the root row, and the row fallback. */
class TaskScopeCountsTest {
    private fun task(id: String, status: String, root: Boolean = false) = TaskDto(id = id, title = id, status = status, isRoot = root)

    @Test fun serverCountsPlusTheLoadedRoot() {
        val rows = listOf(task("r", "in_progress", root = true), task("a", "completed"))
        val c = taskScopeCounts(rows, mapOf("completed" to 1000, "ready" to 3, "pending" to 2))
        assertEquals(1006, c[TaskScope.All])
        assertEquals(4, c[TaskScope.Active])
        assertEquals(2, c[TaskScope.Backlog])
        assertEquals(1000, c[TaskScope.Done])
    }

    @Test fun missingFieldCountsTheRows() {
        val rows = listOf(task("r", "in_progress", root = true), task("a", "completed"), task("b", "backlog"))
        val c = taskScopeCounts(rows, null)
        assertEquals(3, c[TaskScope.All])
        assertEquals(1, c[TaskScope.Active])
        assertEquals(1, c[TaskScope.Backlog])
        assertEquals(1, c[TaskScope.Done])
    }
}

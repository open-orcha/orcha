package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.ContainerTaskPage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rows past the snapshot's 1000-task cap: merge by id, the remaining count, the row words. */
class TaskPagingTest {
    private fun task(n: Int, status: String = "ready") = TaskDto(id = "t$n", title = "Task $n", status = status)

    @Test fun theSnapshotRowWinsAndNoTaskShowsTwice() {
        val snapshot = listOf(task(1, "completed"), task(2))
        val extra = listOf(task(1, "in_progress"), task(3))
        val merged = TaskPaging.merge(snapshot, extra)
        assertEquals(listOf("t1", "t2", "t3"), merged.map { it.id })
        assertEquals("completed", merged.first().status)
    }

    @Test fun aNewPageReplacesTheOlderCopyOfTheSameTask() {
        val kept = listOf(task(5, "ready"), task(6))
        val next = TaskPaging.addPage(kept, listOf(task(5, "completed"), task(7), task(7)))
        assertEquals(listOf("t6", "t5", "t7"), next.map { it.id })
        assertEquals("completed", next.first { it.id == "t5" }.status)
    }

    @Test fun remainingIsTheTotalLessTheLoadedTasks() {
        assertEquals(0, TaskPaging.remaining(1000, 1000))
        assertEquals(1, TaskPaging.remaining(1001, 1000))
        assertEquals(0, TaskPaging.remaining(999, 1000))
        // An older server without task_total: no row, as before.
        assertEquals(0, TaskPaging.remaining(null, 1000))
        assertEquals("Load more (1 more)", TaskPaging.loadMoreLabel(1))
        assertEquals("Couldn't load more. Tap to retry.", TaskPaging.RETRY_LABEL)
    }

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun theSnapshotReadsTheCountsAndAnOlderServerLeavesThemNull() {
        val now = json.decodeFromString<ContainerSnapshot>(
            """{"container":{"id":"c","name":"P"},"task_total":1001,"task_status_counts":{"completed":900,"ready":100}}""",
        )
        assertEquals(mapOf("completed" to 900, "ready" to 100), now.taskStatusCounts)
        val older = json.decodeFromString<ContainerSnapshot>("""{"container":{"id":"c","name":"P"},"task_total":5}""")
        assertNull(older.taskStatusCounts)
    }

    @Test fun thePageReadsTheTasksAndTheTotal() {
        val page = json.decodeFromString<ContainerTaskPage>(
            """{"tasks":[{"id":"t1001","title":"Task 1001","status":"ready"}],"total":1001,"has_more":false}""",
        )
        assertEquals(listOf("t1001"), page.tasks.map { it.id })
        assertEquals(1001, page.total)
    }
}

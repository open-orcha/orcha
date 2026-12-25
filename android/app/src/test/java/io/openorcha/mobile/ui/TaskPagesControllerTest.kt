package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Load more (N more)": the offset it reads, one read at a time, retry, and what clears the pages. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskPagesControllerTest {
    private val shop = StoredContainer("c1", "Shop", "http://0.0.0.0:9")
    private val home = StoredContainer("c2", "Home", "http://0.0.0.0:9")
    private val asked = mutableListOf<Pair<String, Int>>()
    private var answer: suspend (Int) -> ContainerTaskPage = { off -> ContainerTaskPage(listOf(task(off + 1)), total = 1001) }

    private fun task(n: Int) = TaskDto(id = "t$n", title = "Task $n", status = "ready")
    private val first1000 = (1..1000).map { task(it) }

    private fun TestScope.controller() = TaskPagesController(backgroundScope) { c, off -> asked += c.id to off; answer(off) }

    private fun run(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

    @Test fun readsTheNextPageAtTheLoadedCount() = run {
        val c = controller()
        c.loadMore(shop, first1000)
        assertEquals(listOf("c1" to 1000), asked)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
        assertFalse(c.state.value.loading)
    }

    @Test fun oneReadAtATimeWithTheSpinnerState() = run {
        val reply = CompletableDeferred<ContainerTaskPage>()
        answer = { reply.await() }
        val c = controller()
        c.loadMore(shop, first1000)
        c.loadMore(shop, first1000)
        assertTrue(c.state.value.loading)
        assertEquals(1, asked.size)
        reply.complete(ContainerTaskPage(listOf(task(1001))))
        assertFalse(c.state.value.loading)
    }

    @Test fun aFailureKeepsThePagesAndTheRetryReadsAgain() = run {
        val c = controller()
        c.loadMore(shop, first1000)
        answer = { throw IllegalStateException("offline") }
        c.loadMore(shop, first1000)
        assertTrue(c.state.value.failed)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
        answer = { off -> ContainerTaskPage(listOf(task(off + 1))) }
        c.loadMore(shop, first1000)
        assertFalse(c.state.value.failed)
        assertEquals(listOf("t1001", "t1002"), c.state.value.extra.map { it.id })
    }

    @Test fun pullToRefreshAndAnotherProjectClearThePages() = run {
        val c = controller()
        c.bind("c1")
        c.loadMore(shop, first1000)
        c.bind("c1")
        assertEquals(1, c.state.value.extra.size)
        c.reset()
        assertTrue(c.state.value.extra.isEmpty())
        c.loadMore(shop, first1000)
        c.bind("c2")
        assertTrue(c.state.value.extra.isEmpty())
        assertEquals("c2", c.state.value.containerId)
    }

    @Test fun aLateAnswerForTheLastProjectIsDropped() = run {
        val reply = CompletableDeferred<ContainerTaskPage>()
        answer = { reply.await() }
        val c = controller()
        c.loadMore(shop, first1000)
        c.bind("c2")
        reply.complete(ContainerTaskPage(listOf(task(1001))))
        assertTrue(c.state.value.extra.isEmpty())
        assertFalse(c.state.value.loading)
        answer = { off -> ContainerTaskPage(listOf(task(off + 1))) }
        c.loadMore(home, first1000)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
    }

    @Test fun theNextReadStartsAfterTheKeptPages() = run {
        val c = controller()
        c.loadMore(shop, first1000)
        c.loadMore(shop, first1000)
        assertEquals(listOf("c1" to 1000, "c1" to 1001), asked)
        assertEquals(listOf("t1001", "t1002"), c.state.value.extra.map { it.id })
    }

    /**
     * Code review probe: task 51 leaves in progress and the server sorts it at row 1050, inside the page
     * already read. The poll's 1000 rows no longer hold it, and the next read brings only a known row.
     * The pages go and the read starts again after the snapshot rows, which finds task 51.
     */
    @Test fun aTaskThatMovesIntoAReadPageIsFoundOnTheNextTap() = run {
        val order = (1..1100).map { task(it) }.toMutableList()
        answer = { off -> ContainerTaskPage(order.drop(off).take(100), total = 1100) }
        val c = controller()
        c.loadMore(shop, order.take(1000))
        assertEquals(100, c.state.value.extra.size)
        val moved = order.removeAt(50)
        order.add(1050, moved)
        val polled = order.take(1000)
        assertEquals(1099, io.openorcha.mobile.domain.TaskPaging.merge(polled, c.state.value.extra).size)
        c.loadMore(shop, polled)
        assertEquals(listOf(1000, 1099, 1000), asked.map { it.second })
        val all = io.openorcha.mobile.domain.TaskPaging.merge(polled, c.state.value.extra)
        assertEquals(1100, all.size)
        assertTrue(all.any { it.id == "t51" })
        assertFalse(c.state.value.loading)
    }

    /** Code review probe: a read that runs out of its own time limit shows Retry, not a spinner for good. */
    @Test fun aReadThatTimesOutShowsRetry() = run {
        answer = { withTimeout(10) { delay(1_000); error("never") } }
        val c = controller()
        c.loadMore(shop, first1000)
        testScheduler.advanceTimeBy(2_000)
        testScheduler.runCurrent()
        assertFalse(c.state.value.loading)
        assertTrue(c.state.value.failed)
        answer = { off -> ContainerTaskPage(listOf(task(off + 1))) }
        c.loadMore(shop, first1000)
        assertFalse(c.state.value.failed)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
    }
}

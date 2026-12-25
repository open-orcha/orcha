package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerTaskPage
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    private fun TestScope.controller() = TaskPagesController(backgroundScope) { c, off -> asked += c.id to off; answer(off) }

    private fun run(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

    @Test fun readsTheNextPageAtTheLoadedCount() = run {
        val c = controller()
        c.loadMore(shop, 1000)
        assertEquals(listOf("c1" to 1000), asked)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
        assertFalse(c.state.value.loading)
    }

    @Test fun oneReadAtATimeWithTheSpinnerState() = run {
        val reply = CompletableDeferred<ContainerTaskPage>()
        answer = { reply.await() }
        val c = controller()
        c.loadMore(shop, 1000)
        c.loadMore(shop, 1000)
        assertTrue(c.state.value.loading)
        assertEquals(1, asked.size)
        reply.complete(ContainerTaskPage(listOf(task(1001))))
        assertFalse(c.state.value.loading)
    }

    @Test fun aFailureKeepsThePagesAndTheRetryReadsAgain() = run {
        val c = controller()
        c.loadMore(shop, 1000)
        answer = { throw IllegalStateException("offline") }
        c.loadMore(shop, 1001)
        assertTrue(c.state.value.failed)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
        answer = { off -> ContainerTaskPage(listOf(task(off + 1))) }
        c.loadMore(shop, 1001)
        assertFalse(c.state.value.failed)
        assertEquals(listOf("t1001", "t1002"), c.state.value.extra.map { it.id })
    }

    @Test fun pullToRefreshAndAnotherProjectClearThePages() = run {
        val c = controller()
        c.bind("c1")
        c.loadMore(shop, 1000)
        c.bind("c1")
        assertEquals(1, c.state.value.extra.size)
        c.reset()
        assertTrue(c.state.value.extra.isEmpty())
        c.loadMore(shop, 1000)
        c.bind("c2")
        assertTrue(c.state.value.extra.isEmpty())
        assertEquals("c2", c.state.value.containerId)
    }

    @Test fun aLateAnswerForTheLastProjectIsDropped() = run {
        val reply = CompletableDeferred<ContainerTaskPage>()
        answer = { reply.await() }
        val c = controller()
        c.loadMore(shop, 1000)
        c.bind("c2")
        reply.complete(ContainerTaskPage(listOf(task(1001))))
        assertTrue(c.state.value.extra.isEmpty())
        assertFalse(c.state.value.loading)
        answer = { off -> ContainerTaskPage(listOf(task(off + 1))) }
        c.loadMore(home, 1000)
        assertEquals(listOf("t1001"), c.state.value.extra.map { it.id })
    }
}

package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.data.InboxApi
import io.openorcha.mobile.data.RequestDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Row 213: a resolve inside its undo window is sent when the app goes to the background. */
@OptIn(ExperimentalCoroutinesApi::class)
class ResolveFlushTest {
    private val main: TestDispatcher = StandardTestDispatcher()
    private val closed = mutableListOf<String>()
    private var refreshed = 0

    @BeforeTest fun setUp() {
        Dispatchers.setMain(main)
        ResolveUndoStore.close = { _, id, _ -> closed += id }
    }

    @AfterTest fun tearDown() {
        ResolveUndoStore.reconcile(listOf("a", "b", "c").map { RequestDto(id = it, status = "closed") })
        ResolveUndoStore.clearFailure()
        ResolveUndoStore.close = InboxApi::closeRequest
        Dispatchers.resetMain()
    }

    private fun resolve(id: String) = ResolveUndoStore.schedule("http://box", id, "me") { refreshed++ }
    private fun run(ms: Long = 0) { main.scheduler.advanceTimeBy(ms); main.scheduler.runCurrent() }

    @Test fun goingToTheBackgroundSendsEveryWaitingResolveOnce() {
        resolve("a"); resolve("b")
        run(1_000)
        assertTrue(closed.isEmpty())

        ResolveUndoStore.flushAll()
        run()
        assertEquals(setOf("a", "b"), closed.toSet())
        assertEquals(2, refreshed)
        assertFalse(ResolveUndoStore.isPending("a"))
        assertTrue(ResolveUndoStore.isResolving("a"), "it still reads as resolved until the next refresh")

        run(RESOLVE_UNDO_MS * 2)
        assertEquals(2, closed.size, "the timer does not send it a second time")
    }

    @Test fun anUndoneResolveIsNotSentInTheBackground() {
        resolve("a")
        run(1_000)
        assertTrue(ResolveUndoStore.undo("a"))
        ResolveUndoStore.flushAll()
        run(RESOLVE_UNDO_MS * 2)
        assertTrue(closed.isEmpty())
    }

    @Test fun aFailedBackgroundResolveOpensTheRequestAgainWithTheReason() {
        ResolveUndoStore.close = { _, _, _ -> throw IOException("no network") }
        resolve("c")
        ResolveUndoStore.flushAll()
        run()
        assertFalse(ResolveUndoStore.isResolving("c"))
        assertEquals("c", ResolveUndoStore.failure?.first)
        assertEquals(0, refreshed)
    }

    @Test fun withoutABackgroundMoveItIsSentAfterTheUndoWindow() {
        resolve("a")
        run(RESOLVE_UNDO_MS - 1)
        assertTrue(closed.isEmpty())
        run(2)
        assertEquals(listOf("a"), closed)
        assertNull(ResolveUndoStore.failure)
    }
}

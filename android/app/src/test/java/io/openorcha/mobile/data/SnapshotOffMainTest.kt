package io.openorcha.mobile.data

import io.openorcha.mobile.SmallServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * Android lag fix: Ktor decodes a body on the caller's dispatcher, and the caller of a project
 * load is the main thread. A big project (about 9 MB) froze the screen at open and at each 30 s
 * refresh. These tests prove the read and the decode run on [OrchaApiClient.snapshotDispatcher].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SnapshotOffMainTest {
    private val server = SmallServer()

    @After fun tearDown() = server.close()

    /** Runs each block on Default and writes down that it was asked to. */
    private class Recording : CoroutineDispatcher() {
        val threads = CopyOnWriteArrayList<String>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            Dispatchers.Default.dispatch(context) {
                threads += Thread.currentThread().name
                block.run()
            }
        }
    }

    private val project = """{"container":{"id":"big","name":"Big","status":"active"},
        "agents":[{"id":"ke","alias":"Kedar","kind":"human"},{"id":"an","alias":"Andrew","kind":"ai"}],
        "tasks":[{"id":"t1","title":"First","status":"in_progress","priority":2,"assignees":["Andrew"]},
                 {"id":"t2","title":"Second","status":"needs_verification","definition_of_done":"1. done"}],
        "requests":[{"id":"r1","status":"open","target_id":"ke","payload":"for Kedar"}],
        "task_total":2,"request_total":1,"task_open_total":2,"request_open_total":1}"""

    @Test
    fun theProjectIsReadAndDecodedOnTheSnapshotDispatcherNotTheCaller() = runBlocking {
        server.answers["/api/containers/big"] = project
        val recording = Recording()
        val api = OrchaApiClient().apply { snapshotDispatcher = recording }
        val caller = Thread.currentThread().name

        val snapshot = api.getSnapshot(server.base, "big")

        assertEquals(listOf("t1", "t2"), snapshot.tasks.map { it.id })
        assertEquals("for Kedar", snapshot.requests.single().payload)
        assertTrue(recording.threads.isNotEmpty(), "the load never ran on the snapshot dispatcher")
        assertTrue(recording.threads.none { it == caller }, "the load ran on the caller's thread: ${recording.threads}")
    }

    @Test
    fun theSameProjectTwiceDecodesToEqualSnapshots() = runBlocking {
        // The refresh keeps the old object when the new one is equal, so every DTO in the tree
        // must compare by content. Two loads of the same answer must be equal and not the same object.
        server.answers["/api/containers/big"] = project
        val api = OrchaApiClient()

        val first = api.getSnapshot(server.base, "big")
        val second = api.getSnapshot(server.base, "big")

        assertNotSame(first, second)
        assertEquals(first, second)
    }

    @Test
    fun answersThatDifferOnlyInTheHeartbeatClockAreEqual() = runBlocking {
        // The real server sends heartbeat_age_secs, which grows on every call. If the app decoded
        // it, no refresh would ever be equal and the screens would redraw every 30 s anyway.
        val api = OrchaApiClient()
        server.answers["/api/containers/big"] = project.replace(
            """"alias":"Andrew","kind":"ai"}""", """"alias":"Andrew","kind":"ai","heartbeat_age_secs":3.5}""")
        val first = api.getSnapshot(server.base, "big")
        server.answers["/api/containers/big"] = project.replace(
            """"alias":"Andrew","kind":"ai"}""", """"alias":"Andrew","kind":"ai","heartbeat_age_secs":33.9}""")
        val second = api.getSnapshot(server.base, "big")

        assertEquals(first, second)
    }
}

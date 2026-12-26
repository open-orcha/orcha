package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.junit.After
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class TaskFlow(override val scope: CoroutineScope, url: String) : TaskAndAgentDetailActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(
        OrchaUiState(selectedContainer = StoredContainer("c", "Shop", url, humanAgentId = "me"), selectedTask = TaskDto("a", "Plant the ferns")),
    )
    val needs get() = _uiState.value.taskNeeds

    override val api = OrchaApiClient()
    override fun friendlyConnectionError(err: Throwable?): String = "No connection."
    override fun cancelRunStream() = Unit
    override val json: Json get() = error("unused")
    override val store: ContainerStore get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshSelected() = error("unused")
    override fun showWorkspace() = error("unused")
    override suspend fun connectWithToken(rawBaseUrl: String, accessToken: String?): Boolean = error("unused")
    override fun startPolling() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
}

/** Row 499: "Depends on" is read when a task page opens or refreshes, against a real socket. */
class TaskNeedsTest {
    private val server = ServerSocket(0)
    /** A path without an answer gets a 500. */
    private val answers = ConcurrentHashMap<String, () -> String>()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val flow = TaskFlow(scope, "http://0.0.0.0:${server.localPort}")

    init {
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        call.use {
                            val path = it.getInputStream().bufferedReader().readLine().split(" ")[1].substringBefore("?")
                            val body = answers[path]?.invoke()
                            val bytes = (body ?: "{}").toByteArray()
                            it.getOutputStream().write(
                                "HTTP/1.1 ${if (body == null) "500 Error" else "200 OK"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes,
                            )
                        }
                    }
                }
            }
        }
        answer("a", """{"task_id":"a","upstream_tasks":[{"task_id":"s","title":"Buy the soil","status":"completed","satisfied":true},{"task_id":"p","title":"Order the pots","status":"ready","satisfied":false}]}""")
    }

    @After fun close() { server.close(); scope.cancel() }

    private fun answer(task: String, body: String) { answers["/api/tasks/$task/close-implications"] = { body } }

    private fun settle(until: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!until() && System.nanoTime() < end) Thread.sleep(10)
    }

    @Test fun theOrderOfTheServerAndAFailedRefreshKeepsTheList() {
        flow.refreshSelectedTask()
        settle { flow.needs != null }
        assertEquals(listOf("Buy the soil", "Order the pots"), flow.needs?.tasks?.map { it.title })
        assertEquals("a", flow.needs?.taskId)
        val asked = CountDownLatch(1)
        answers["/api/tasks/a/close-implications"] = { asked.countDown(); "not json" }
        flow.refreshSelectedTask()
        assertTrue(asked.await(20, TimeUnit.SECONDS))
        Thread.sleep(300)
        assertEquals(2, flow.needs?.tasks?.size)
    }

    @Test fun anOlderServerWithoutTheFieldGivesNoTasks() {
        answer("a", """{"task_id":"a","summary":{"downstream_total":0}}""")
        flow.refreshSelectedTask()
        settle { flow.needs != null }
        assertEquals(emptyList(), flow.needs?.tasks)
    }

    @Test fun anAnswerForAnotherTaskIsDropped() {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        val late = answers["/api/tasks/a/close-implications"]!!
        answers["/api/tasks/a/close-implications"] = { asked.countDown(); go.await(20, TimeUnit.SECONDS); late() }
        flow.refreshSelectedTask()
        assertTrue(asked.await(20, TimeUnit.SECONDS))
        flow._uiState.value = flow._uiState.value.copy(selectedTask = TaskDto("b", "Water the ferns"))
        go.countDown()
        Thread.sleep(500)
        assertNull(flow.needs)
    }
}

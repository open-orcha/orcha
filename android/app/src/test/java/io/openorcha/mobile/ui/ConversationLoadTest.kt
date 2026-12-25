package io.openorcha.mobile.ui

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class ChatActions(override val scope: CoroutineScope, url: String) : RunAndConversationActions, ChatSendActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(
        OrchaUiState(
            selectedContainer = StoredContainer(id = "alpha", displayName = "Alpha", baseUrl = url, humanAgentId = "me"),
            snapshot = ContainerSnapshot(container = ContainerDto(id = "alpha", name = "Alpha"), agents = listOf("ada", "ben").map { AgentDto(id = it, alias = it, kind = "ai") }),
        ),
    )
    override val api = OrchaApiClient()
    override fun cancelRunStream() = Unit
    override fun cancelReplyWatch() { replyWatchJob?.cancel() }
    override fun friendlyConnectionError(err: Throwable?): String = "No connection."

    // unused OrchaViewModelAccess surface
    override val json: Json get() = error("unused")
    override val store: ContainerStore get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override suspend fun connectWithToken(rawBaseUrl: String, accessToken: String?): Boolean = error("unused")
    override fun showWorkspace() = error("unused")
    override fun startPolling() = error("unused")
    override fun refreshSelected() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun openTask(taskId: String) = error("unused")
}

/** The first load of a chat against a real socket: a late answer stays out of the chat of another agent. */
class ConversationLoadTest {
    private val adaAsked = CountDownLatch(1)
    private val adaAnswers = CountDownLatch(1)

    /** Ada's chat answers only when [adaAnswers] opens; a path without an answer gets a 500. */
    private fun onServer(answers: Map<String, String>, block: suspend CoroutineScope.(url: String) -> Unit) {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        call.use {
                            val path = it.getInputStream().bufferedReader().readLine().split(" ")[1].substringBefore("?")
                            if ("/ada/" in path) { adaAsked.countDown(); adaAnswers.await(20, TimeUnit.SECONDS) }
                            val body = answers[path]
                            val bytes = (body ?: "{}").toByteArray()
                            it.getOutputStream().write(
                                "HTTP/1.1 ${if (body == null) "500 Error" else "200 OK"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes,
                            )
                        }
                    }
                }
            }
        }
        try {
            runBlocking(Dispatchers.Default) { withTimeout(20_000) { block("http://0.0.0.0:${server.localPort}") } }
        } finally {
            server.close()
        }
    }

    private fun chat(agent: String, words: String) =
        "/api/agents/$agent/conversation" to """{"conversation":{"id":"c-$agent","agent_id":"$agent"},"turns":[{"id":"t1","seq":1,"role":"agent","author_agent_id":"$agent","content":"$words"}]}"""

    private suspend fun CoroutineScope.allLoadsEnd() = coroutineContext.job.children.forEach { it.join() }

    @Test fun theFirstLoadEndsWithTheMessages() = onServer(mapOf(chat("ben", "Hello from Ben"))) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ben")
        assertFalse(vm._uiState.value.conversationLoaded)
        val ui = vm._uiState.first { it.conversationLoaded }
        assertEquals(listOf("Hello from Ben"), ui.turns.map { it.content })
    }

    @Test fun aFailedFirstLoadEndsTheWheelWithTheReason() = onServer(emptyMap()) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ben")
        assertEquals("No connection.", vm._uiState.first { it.conversationLoaded }.error)
    }

    @Test fun aLateAnswerWithNoConversationKeepsTheFirstMessage() = onServer(mapOf("/agents/ada/conversation" to """{"conversation":null,"turns":[]}""")) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ada")
        assertTrue(adaAsked.await(10, TimeUnit.SECONDS))
        // The conversation starts while that load is on its way.
        val first = io.openorcha.mobile.data.TurnDto(id = "t1", seq = 1, role = "human", content = "First")
        vm._uiState.value = vm._uiState.value.copy(conversation = io.openorcha.mobile.data.ConversationDto(id = "new"), turns = listOf(first))
        adaAnswers.countDown()
        allLoadsEnd()
        assertEquals("new", vm._uiState.value.conversation?.id)
        assertEquals(listOf("First"), vm._uiState.value.turns.map { it.content })
        assertTrue(vm._uiState.value.conversationLoaded)
    }

    @Test fun tryAgainAfterAFailedLoadShowsTheLoadAgain() = onServer(emptyMap()) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ben")
        vm._uiState.first { it.conversationLoaded }
        vm.refreshConversation()
        vm._uiState.first { !it.conversationLoaded }
        assertEquals("No connection.", vm._uiState.first { it.conversationLoaded }.error)
    }

    @Test fun aLateAnswerStaysOutOfTheNextChat() = onServer(mapOf(chat("ada", "Hello from Ada"), chat("ben", "Hello from Ben"))) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ada")
        assertTrue(adaAsked.await(10, TimeUnit.SECONDS))
        vm.openConversation("ben")
        vm._uiState.first { it.conversationLoaded }
        adaAnswers.countDown()
        allLoadsEnd()
        assertEquals("c-ben", vm._uiState.value.conversation?.id)
        assertEquals(listOf("Hello from Ben"), vm._uiState.value.turns.map { it.content })
    }

    @Test fun aLateErrorStaysOutOfTheNextChat() = onServer(mapOf(chat("ben", "Hello from Ben"))) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ada")
        assertTrue(adaAsked.await(10, TimeUnit.SECONDS))
        vm.openConversation("ben")
        vm._uiState.first { it.conversationLoaded }
        adaAnswers.countDown()
        allLoadsEnd()
        assertNull(vm._uiState.value.error)
        assertTrue(vm._uiState.value.conversationLoaded)
    }

    @Test fun aPullEndsWithTheAnswer() = onServer(mapOf(chat("ben", "Hello from Ben"))) { url ->
        val vm = ChatActions(this, url)
        vm.openConversation("ben")
        vm._uiState.first { it.conversationLoaded }
        vm.pullConversation()
        assertTrue(vm._uiState.value.conversationRefreshing)
        vm._uiState.first { !it.conversationRefreshing }
        assertEquals("No connection.", vm._uiState.value.error) // the server of this test has no answer for new turns
    }
}

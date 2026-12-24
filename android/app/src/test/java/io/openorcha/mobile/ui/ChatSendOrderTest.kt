package io.openorcha.mobile.ui

import io.openorcha.mobile.domain.ChatSendFlow.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** A send against a real socket: its late answer changes only the message it belongs to. */
class ChatSendOrderTest {
    private val posts = Collections.synchronizedList(mutableListOf<String>())
    private val adaPosted = CountDownLatch(1)
    private val adaAnswers = CountDownLatch(1)
    /** Ada's chat on the server. Null: she has no conversation yet. */
    @Volatile private var adaTurns: List<String>? = null
    /** The next load of Ada's chat is read at once, but its answer waits for this. */
    @Volatile private var slowLoad: CountDownLatch? = null

    private fun turn(seq: Int, words: String) = """{"id":"t$seq","seq":$seq,"role":"human","author_agent_id":"me","content":"$words"}"""

    /** The first POST to [held] waits for [adaAnswers], and then gets a 500 when [fails]. */
    private fun chats(held: String, fails: Boolean, block: suspend (ChatActions) -> Unit) {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        call.use {
                            val input = it.getInputStream().bufferedReader()
                            val (method, path) = input.readLine().split(" ").let { l -> l[0] to l[1].substringBefore("?") }
                            val size = generateSequence { input.readLine().ifEmpty { null } }.toList()
                                .firstOrNull { h -> h.startsWith("content-length", ignoreCase = true) }?.substringAfter(":")?.trim()?.toInt() ?: 0
                            repeat(size) { input.read() }
                            var ok = true
                            if (method == "POST") {
                                posts += path
                                if (path == held && adaPosted.count > 0) {
                                    adaPosted.countDown(); adaAnswers.await(20, TimeUnit.SECONDS); ok = !fails
                                    if (ok) adaTurns = adaTurns?.plus(turn(2, "Second"))
                                } else if (path == "/api/conversations/c-ada/turns") Thread.sleep(3_000) // no refresh yet that hides a wrong chat
                            }
                            val agent = path.split("/")[3]
                            val body = when {
                                method == "POST" && path.startsWith("/api/agents/") -> """{"conversation":{"id":"c-$agent","agent_id":"$agent"},"turns":[]}"""
                                path == "/api/conversations/c-ada/turns" && method == "GET" -> """{"turns":[${adaTurns.orEmpty().drop(1).joinToString()}]}"""
                                path == "/api/agents/ada/conversation" && adaTurns != null ->
                                    """{"conversation":{"id":"c-ada","agent_id":"ada"},"turns":[${adaTurns.orEmpty().joinToString()}]}"""
                                method == "GET" -> """{"conversation":null,"turns":[]}"""
                                else -> """{"turn":{"id":"t1","seq":1,"role":"human","author_agent_id":"me","content":"x"}}"""
                            }.toByteArray()
                            if (path == "/api/agents/ada/conversation") slowLoad?.let { l -> slowLoad = null; l.await(20, TimeUnit.SECONDS) }
                            it.getOutputStream().write(
                                "HTTP/1.1 ${if (ok) "200 OK" else "500 Error"}\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body,
                            )
                        }
                    }
                }
            }
        }
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            runBlocking { withTimeout(20_000) { block(ChatActions(scope, "http://0.0.0.0:${server.localPort}")) } }
        } finally {
            scope.cancel()
            server.close()
        }
    }

    private suspend fun ChatActions.open(agent: String) { openConversation(agent); _uiState.first { it.conversationLoaded } }
    private suspend fun ChatActions.sent() = _uiState.first { it.sendFlow.phase is Phase.Sent }
    /** A message that waits for its own answer. */
    private fun ChatActions.sending(words: String) = _uiState.update { it.copy(sendFlow = it.sendFlow.begin(words, 0, true).flow) }
    private suspend fun lateAnswer() { adaAnswers.countDown(); delay(700) }

    @Test fun aLateFailureStaysOutOfTheNextChat() = chats("/api/conversations/c-ada/turns", fails = true) { vm ->
        vm.open("ada"); vm.sendConversationTurn("For Ada"); adaPosted.await(10, TimeUnit.SECONDS)
        vm.open("ben"); vm.sending("For Ben")
        lateAnswer()
        assertIs<Phase.Sending>(vm._uiState.value.sendFlow.phase)
    }

    @Test fun aLateFailureDoesNotTouchANewMessageInTheSameChat() = chats("/api/conversations/c-ada/turns", fails = true) { vm ->
        vm.open("ada"); vm.sendConversationTurn("First"); adaPosted.await(10, TimeUnit.SECONDS)
        vm.open("ben"); vm.open("ada")
        vm.sending("Second")
        lateAnswer()
        assertIs<Phase.Sending>(vm._uiState.value.sendFlow.phase)
    }

    @Test fun aLateNewConversationStaysOutOfTheNextChat() = chats("/api/agents/ada/conversations", fails = false) { vm ->
        vm.open("ada"); vm.sendConversationTurn("For Ada"); adaPosted.await(10, TimeUnit.SECONDS)
        vm.open("ben")
        lateAnswer()
        assertNull(vm._uiState.value.conversation)
        assertIs<Phase.Idle>(vm._uiState.value.sendFlow.phase)
        vm.sendConversationTurn("For Ben"); vm.sent()
        assertEquals(1, posts.count { it == "/api/conversations/c-ben/turns" })
        assertEquals(1, posts.count { it == "/api/conversations/c-ada/turns" })
        delay(2_500) // the message for Ada is accepted now: it changes nothing here
        assertEquals("For Ben", vm._uiState.value.sendFlow.content)
    }

    private suspend fun ChatActions.shows(vararg words: String) = _uiState.first { ui -> ui.turns.map { it.content } == words.toList() }

    @Test fun aMessageShowsWhenItsChatWasOpenedAgainBeforeTheAnswer() {
        adaTurns = listOf(turn(1, "First"))
        chats("/api/conversations/c-ada/turns", fails = false) { vm ->
            vm.open("ada"); vm.sendConversationTurn("Second"); adaPosted.await(10, TimeUnit.SECONDS)
            vm.open("ben"); vm.open("ada"); vm.shows("First")
            lateAnswer()
            vm.shows("First", "Second")
        }
    }

    @Test fun anOlderLoadDoesNotTakeTheMessageAway() {
        adaTurns = listOf(turn(1, "First"))
        chats("/api/conversations/c-ada/turns", fails = false) { vm ->
            vm.open("ada"); vm.sendConversationTurn("Second"); adaPosted.await(10, TimeUnit.SECONDS)
            val load = CountDownLatch(1)
            slowLoad = load
            vm.openConversation("ada")
            while (slowLoad != null) delay(20) // the server read the chat before it had the message
            adaAnswers.countDown()
            vm.shows("First", "Second")
            load.countDown(); delay(700)
            assertEquals(listOf("First", "Second"), vm._uiState.value.turns.map { it.content })
        }
    }

    @Test fun aFailureShowsInItsOwnChat() = chats("/api/conversations/c-ada/turns", fails = true) { vm ->
        vm.open("ada"); vm.sendConversationTurn("For Ada"); adaPosted.await(10, TimeUnit.SECONDS)
        lateAnswer()
        assertEquals("No connection.", vm._uiState.first { it.sendFlow.isFailed }.sendFlow.failureReason)
    }
}

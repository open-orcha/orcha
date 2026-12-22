package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ProjectMemberDto
import io.openorcha.mobile.data.ProjectMembersResponse
import io.openorcha.mobile.data.TaskDefaultsChange
import io.openorcha.mobile.data.TaskDefaultsDto
import io.openorcha.mobile.data.WorkflowApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What each tap sends, and that a refused change goes back to the saved value with the server's words. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskDefaultsControllerTest {
    private val sent = mutableListOf<TaskDefaultsChange>()
    private var saves = 0
    private var answer: suspend (TaskDefaultsChange) -> TaskDefaultsDto = { TaskDefaultsDto(autonomy = "on", sendToQa = "on") }

    private fun TestScope.controller(
        saved: TaskDefaultsDto = TaskDefaultsDto(),
        role: String = "owner",
        read: suspend () -> TaskDefaultsDto = { saved },
    ) = TaskDefaultsController(
        backgroundScope, "me", read,
        members = { ProjectMembersResponse(listOf(ProjectMemberDto("me", role))) },
        write = { sent += it; answer(it) },
        onSaved = { saves++ },
    ).also { it.load() }

    private fun run(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) { block() }

    @Test
    fun nothingIsShownOnAnOlderServer() = run {
        val c = controller(read = { throw WorkflowApiException("Not Found", 404) })
        assertFalse(c.state.value.visible)
        val down = controller(read = { throw WorkflowApiException("Could not reach", 0) })
        assertTrue(down.state.value.visible)
        assertEquals("Could not reach", down.state.value.loadError)
    }

    @Test
    fun aMemberWithoutTheGrantOnlyReads() = run {
        val c = controller(role = "member")
        assertTrue(c.state.value.visible)
        assertFalse(c.state.value.enabled)
        c.setAutonomy(true)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun autonomyOnSendsBothAndShowsBothAtOnce() = run {
        val reply = CompletableDeferred<TaskDefaultsDto>()
        answer = { reply.await() }
        val c = controller()
        c.setAutonomy(true)
        assertEquals(listOf(TaskDefaultsChange(autonomy = true, sendToQa = true)), sent)
        assertTrue(c.state.value.shown!!.autonomyOn && c.state.value.shown!!.sendToQaOn)
        assertFalse(c.state.value.enabled)
        reply.complete(TaskDefaultsDto(autonomy = "on", sendToQa = "on"))
        assertTrue(c.state.value.enabled)
        assertEquals(1, saves)
    }

    @Test
    fun aRefusedChangeGoesBackWithTheServersWords() = run {
        answer = { throw WorkflowApiException("this action requires the owner role", 403) }
        val c = controller()
        c.setSendToQa(true)
        assertFalse(c.state.value.shown!!.sendToQaOn)
        assertEquals("This action requires the owner role", c.state.value.error)
        assertEquals(0, saves)
    }

    @Test
    fun aMissingQaAgentAsksAndRepeatsTheChange() = run {
        answer = { if (it.createQaAgent || it.qaAgentId != null) TaskDefaultsDto(autonomy = "on", sendToQa = "on") else throw WorkflowApiException("needs one", 409, "qa_agent_required") }
        val c = controller()
        c.setAutonomy(true)
        assertEquals(TaskDefaultsQuestion.QaAgent(TaskDefaultsChange(autonomy = true, sendToQa = true)), c.state.value.question)
        assertNull(c.state.value.error)
        assertFalse(c.state.value.shown!!.autonomyOn)
        c.answerQaAgent(null)
        assertEquals(TaskDefaultsChange(autonomy = true, sendToQa = true, createQaAgent = true), sent.last())
        assertTrue(c.state.value.shown!!.autonomyOn)

        val other = controller()
        other.setSendToQa(true)
        other.answerQaAgent("a1")
        assertEquals(TaskDefaultsChange(sendToQa = true, qaAgentId = "a1"), sent.last())
    }

    @Test
    fun autonomyOffAsksAboutOpenTasksFirst() = run {
        val c = controller(TaskDefaultsDto(autonomy = "on", sendToQa = "on", openAutonomousTasks = 2))
        c.setSendToQa(false) // locked by the pair rule
        c.setAutonomy(false)
        assertTrue(sent.isEmpty())
        assertEquals(TaskDefaultsQuestion.OpenTasks(2), c.state.value.question)
        c.answerOpenTasks(true)
        assertEquals(TaskDefaultsChange(autonomy = false, alsoOpenTasks = true), sent.single())
        assertNull(c.state.value.question)

        controller(TaskDefaultsDto(autonomy = "on", sendToQa = "on")).setAutonomy(false)
        assertEquals(TaskDefaultsChange(autonomy = false), sent.last())
    }

    @Test
    fun roundsStayBetweenOneAndTen() = run {
        val c = controller()
        c.setRounds(0)
        c.setRounds(11)
        c.setRounds(10)
        assertEquals(listOf(TaskDefaultsChange(maxFailedQaRounds = 10)), sent)
    }

    @Test
    fun aTaskSwitchGoesBackWhenTheServerRefuses() = run {
        val c = TaskRunController(
            backgroundScope,
            writeAutonomy = { throw WorkflowApiException("Autonomy needs Send to QA.", 422, "autonomy_needs_qa") },
            writeSendToQa = {},
        )
        c.setAutonomy(true) { saves++ }
        assertEquals(TaskRunState(error = "Autonomy needs Send to QA."), c.state.value)
        assertEquals(0, saves)
        c.setSendToQa(true) { saves++ }
        // Saved: the choice stays on screen until the task's own data shows it.
        assertEquals(TaskRunState(sendToQa = true), c.state.value)
        assertEquals(1, saves)
        c.settleSendToQa()
        assertEquals(TaskRunState(), c.state.value)
    }
}

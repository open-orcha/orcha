package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private class Reported(override val scope: CoroutineScope, container: StoredContainer?) :
    ContainerNavigationActions, TaskAndRequestHumanActions, TaskAndAgentDetailActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(OrchaUiState(selectedContainer = container))
    val results = mutableListOf<String?>()
    val writes = mutableListOf<CompletableDeferred<Unit>>()
    val state get() = _uiState.value

    fun send() = runReportedHumanAction("Sent", { results += it }) { _, _ ->
        CompletableDeferred<Unit>().also { writes += it }.await()
    }

    override fun refreshSelected() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun cancelRunStream() = error("unused")
    override fun friendlyConnectionError(err: Throwable?): String = err?.message ?: "failed"
    override val store: ContainerStore get() = error("unused")
    override val api: OrchaApiClient get() = error("unused")
    override val json: Json get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
}

/** A sheet closes, or shows a reason, only from this result: each path must report once. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReportedHumanActionTest {
    private val paired = StoredContainer("c", "Project", "http://127.0.0.1:9", humanAgentId = "me")

    @Test fun successReportsOnceWithNoReason() = runTest {
        val flow = Reported(this, paired)
        flow.send(); runCurrent()
        assertEquals(true, flow.state.actionInFlight)
        assertEquals(emptyList(), flow.results)
        flow.writes.single().complete(Unit); advanceUntilIdle()
        assertEquals(listOf<String?>(null), flow.results)
        assertEquals("Sent", flow.state.toast)
        assertEquals(false, flow.state.actionInFlight)
    }

    @Test fun aFailureReportsTheReasonAndTheNextTapSendsAgain() = runTest {
        val flow = Reported(this, paired)
        flow.send(); runCurrent()
        flow.writes.single().completeExceptionally(IOException("offline")); advanceUntilIdle()
        assertEquals(listOf<String?>("offline"), flow.results)
        assertEquals(false, flow.state.actionInFlight)
        flow.send(); runCurrent()
        assertEquals(2, flow.writes.size)
        flow.writes[1].complete(Unit); advanceUntilIdle()
        assertEquals(listOf("offline", null), flow.results)
    }

    @Test fun aSecondTapSendsNothingAndTheFirstResultCounts() = runTest {
        val flow = Reported(this, paired)
        flow.send(); flow.send(); runCurrent()
        assertEquals(1, flow.writes.size)
        flow.writes.single().complete(Unit); advanceUntilIdle()
        assertEquals(listOf<String?>(null), flow.results)
    }

    @Test fun noProjectOrNoIdentityReportsAReason() = runTest {
        val noProject = Reported(this, null)
        noProject.send(); noProject.nudgeSelectedRequest(null) { noProject.results += it }
        assertEquals(listOf<String?>(NO_PROJECT, NO_PROJECT), noProject.results)

        val noIdentity = Reported(this, paired.copy(humanAgentId = null))
        noIdentity.send(); noIdentity.nudgeSelectedRequest(null) { noIdentity.results += it }
        assertEquals(2, noIdentity.results.size)
        noIdentity.results.forEach { assertNotNull(it) }
    }

    @Test fun aNudgeWithNoRequestOpenReportsAReason() = runTest {
        val flow = Reported(this, paired)
        flow.nudgeSelectedRequest(null) { flow.results += it }
        assertEquals(listOf<String?>(NO_REQUEST), flow.results)
        assertEquals(false, flow.state.actionInFlight)
    }
}

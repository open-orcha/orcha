package io.openorcha.mobile.ui

import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskMessageDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

private class PersonActions(
    override val scope: CoroutineScope,
    projects: List<StoredContainer>,
    private val answer: suspend (String) -> ContainerSnapshot,
) : ContainerNavigationActions {
    override val _uiState = MutableStateFlow(OrchaUiState(containers = projects))
    val saved = projects.associateBy { it.id }.toMutableMap()
    val open get() = _uiState.value.selectedContainer

    override val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Unconfined // stay on the test clock
    override suspend fun fetchContainerSnapshot(baseUrl: String, containerId: String) = answer(baseUrl)
    override fun persistContainer(container: StoredContainer): List<StoredContainer> {
        saved[container.id] = container
        return saved.values.toList()
    }
    override fun startPolling() = Unit
    override fun cancelRunStream() = Unit
    override fun friendlyConnectionError(err: Throwable?): String = err?.message ?: "failed"

    // unused OrchaViewModelAccess surface
    override val store: ContainerStore get() = error("unused")
    override val api: OrchaApiClient get() = error("unused")
    override val json: Json get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun openTask(taskId: String) = error("unused")
    override fun pairingBaseUrl(raw: String): String = error("unused")
    override fun pairingRemoteUrl(raw: String): String? = error("unused")
    override fun pairingContainerId(raw: String): String? = error("unused")
    override fun pairingHumanAgentId(raw: String): String? = error("unused")
    override fun messageKey(message: TaskMessageDto): Any = error("unused")
    override fun runHumanAction(success: String, block: suspend (StoredContainer, String) -> Unit) = error("unused")
}

/** The person an opened project acts as, through the real open and refresh path. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActingPersonTest {
    private val operator = AgentDto(id = "op", alias = "operator", kind = "human")
    private val kedar = AgentDto(id = "ke", alias = "Kedar", kind = "human")
    private val beta = ContainerSnapshot(ContainerDto(id = "beta", name = "Beta"), agents = listOf(operator, kedar))
    private val alphaStored = StoredContainer("alpha", "Alpha", "http://a", humanAgentId = "ke-alpha", humanAlias = "Kedar")
    private val betaStored = StoredContainer("beta", "Beta", "http://a")

    /** Fails on the app before this rule: it opened Beta as "operator", the first human. */
    @Test fun aProjectPairedWithAnotherOneOpensAsThePairedPerson() = runTest {
        val vm = PersonActions(this, listOf(alphaStored, betaStored)) { beta }
        vm.openContainer("beta")
        advanceUntilIdle()
        assertEquals("ke" to "Kedar", vm.open?.humanAgentId to vm.open?.humanAlias)
        assertEquals("ke", vm.saved["beta"]?.humanAgentId)
    }

    @Test fun severalPeopleAndNoMatchOpensWithNoPerson() = runTest {
        val vm = PersonActions(this, listOf(betaStored)) { beta }
        vm.openContainer("beta")
        advanceUntilIdle()
        assertEquals("Beta", vm._uiState.value.snapshot?.container?.name)
        assertEquals(null, vm.open?.humanAgentId)
    }

    @Test fun theOnlyHumanIsUsedWithNoName() = runTest {
        val vm = PersonActions(this, listOf(betaStored)) { beta.copy(agents = listOf(operator)) }
        vm.openContainer("beta")
        advanceUntilIdle()
        assertEquals("op", vm.open?.humanAgentId)
    }

    @Test fun theSecondAddressFindsThePersonToo() = runTest {
        val vm = PersonActions(this, listOf(alphaStored, betaStored.copy(remoteBaseUrl = "http://b"))) { url ->
            if (url == "http://a") throw IOException("down") else beta
        }
        vm.openContainer("beta")
        advanceUntilIdle()
        assertEquals("http://b", vm.open?.baseUrl)
        assertEquals("ke", vm.open?.humanAgentId)
    }
}

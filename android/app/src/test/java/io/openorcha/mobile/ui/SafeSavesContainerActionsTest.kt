package io.openorcha.mobile.ui

import io.openorcha.mobile.data.BearerTokens
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class FakeNavActions(
    override val scope: CoroutineScope,
    initial: OrchaUiState,
) : ContainerNavigationActions, AgentAndWorkspaceHumanActions {
    override val _uiState = MutableStateFlow(initial)
    val stored = initial.containers.toMutableList()
    val persistedIds = mutableListOf<String>()
    var runStreamCancelled = false
    var pollingStarted = false
    val accessAskedFor = mutableListOf<String?>()

    val snapshotGates = mutableListOf<Pair<String, CompletableDeferred<ContainerSnapshot>>>()

    override val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Unconfined // stay on the test clock
    override suspend fun fetchContainerSnapshot(baseUrl: String, containerId: String): ContainerSnapshot {
        val gate = CompletableDeferred<ContainerSnapshot>()
        snapshotGates += "$baseUrl#$containerId" to gate
        return gate.await()
    }

    override fun persistContainer(container: StoredContainer): List<StoredContainer> {
        persistedIds += "${container.id}@${container.baseUrl}"
        stored.removeAll { it.id == container.id }
        stored.add(0, container)
        return stored.toList()
    }

    override fun removeContainerConnection(id: String): List<StoredContainer> {
        val next = ContainerStore.removeConnectionFrom(stored, id)
        stored.clear()
        stored.addAll(next)
        return next
    }

    override fun cancelRunStream() { runStreamCancelled = true }
    override fun startPolling() { pollingStarted = true }
    override fun refreshAccess() { accessAskedFor += _uiState.value.selectedContainer?.baseUrl }
    override fun friendlyConnectionError(err: Throwable?): String = err?.message ?: "connection failed"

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

@OptIn(ExperimentalCoroutinesApi::class)
class SafeSavesContainerActionsTest {

    @AfterTest
    fun tearDown() {
        BearerTokens.clear()
    }

    private fun stored(id: String, baseUrl: String, remote: String? = null, token: String? = null) =
        StoredContainer(id = id, displayName = id, baseUrl = baseUrl, remoteBaseUrl = remote, accessToken = token)

    private fun snap(id: String, name: String) = ContainerSnapshot(
        container = ContainerDto(id = id, name = name, status = "active"),
    )

    // ---- Row 25: Disconnect removes every project on the same address ----

    @Test
    fun forgetContainerRemovesEveryProjectSharingBaseUrlAndClearsItsToken() = runTest {
        val alpha = stored("alpha", "http://10.0.2.2:18491", token = "tok-1")
        val beta = stored("beta", "http://10.0.2.2:18491", token = "tok-1")
        val other = stored("gamma", "http://10.0.2.2:19000", token = "tok-2")
        BearerTokens.seed(listOf(alpha, beta, other))

        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Containers,
                containers = listOf(alpha, beta, other),
            ),
        )

        vm.forgetContainer("beta")

        assertEquals(listOf("gamma"), vm._uiState.value.containers.map { it.id })
        assertNull(BearerTokens.token("http://10.0.2.2:18491"))
        assertEquals("tok-2", BearerTokens.token("http://10.0.2.2:19000"))
    }

    /** One project went to the remote address, the others did not: it is still one server. */
    @Test
    fun forgetContainerRemovesTheServersProjectsOnBothAddresses() = runTest {
        val alpha = stored("alpha", "http://ts:8001", remote = "http://lan:8001")
        val beta = stored("beta", "http://lan:8001")
        val delta = stored("delta", "http://ts:8001")
        val other = stored("gamma", "http://other:8001", remote = " ")
        val blank = stored("epsilon", "http://third:8001", remote = " ")
        for (id in listOf("alpha", "beta", "delta")) {
            val vm = FakeNavActions(
                this,
                OrchaUiState(route = AppRoute.Settings, containers = listOf(beta, alpha, delta, other, blank), selectedContainer = delta),
            )
            vm.forgetContainer(id)
            assertEquals(listOf("gamma", "epsilon"), vm._uiState.value.containers.map { it.id }, "disconnected $id")
            assertNull(vm._uiState.value.selectedContainer)
        }
    }

    @Test
    fun forgetSelectedContainerFromWorkspaceClearsSelectionStopsPollingAndReturnsHome() = runTest {
        val alpha = stored("alpha", "http://10.0.2.2:18491")
        val beta = stored("beta", "http://10.0.2.2:18491")
        val poll = Job()
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace,
                containers = listOf(alpha, beta),
                selectedContainer = alpha,
                snapshot = snap("alpha", "Alpha"),
            ),
        )
        vm.pollingJob = poll

        vm.forgetSelectedContainer()

        assertTrue(vm._uiState.value.containers.isEmpty())
        assertNull(vm._uiState.value.selectedContainer)
        assertNull(vm._uiState.value.snapshot)
        assertEquals(AppRoute.Containers, vm._uiState.value.route)
        assertTrue(poll.isCancelled)
        assertTrue(vm.runStreamCancelled)
    }

    @Test
    fun forgetDifferentServerInSettingsKeepsActiveProjectSelected() = runTest {
        val alpha = stored("alpha", "http://10.0.2.2:18491")
        val other = stored("gamma", "http://10.0.2.2:19000")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Settings,
                containers = listOf(alpha, other),
                selectedContainer = alpha,
                snapshot = snap("alpha", "Alpha"),
            ),
        )

        vm.forgetContainer("gamma")

        assertEquals(listOf("alpha"), vm._uiState.value.containers.map { it.id })
        assertEquals("alpha", vm._uiState.value.selectedContainer?.id)
        assertEquals("Alpha", vm._uiState.value.snapshot?.container?.name)
        assertEquals(AppRoute.Settings, vm._uiState.value.route)
    }

    // ---- Row 32: Late answer from the old project after a switch ----

    @Test
    fun latePrimarySnapshotFromOldProjectIsDiscardedAfterSwitch() = runTest {
        val alpha = stored("alpha", "http://alpha.local")
        val beta = stored("beta", "http://beta.local")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace,
                containers = listOf(alpha, beta),
                selectedContainer = alpha,
                snapshot = snap("alpha", "Alpha"),
            ),
        )

        vm.refreshSelected()
        runCurrent()
        val alphaGate = vm.snapshotGates.single { it.first == "http://alpha.local#alpha" }.second

        vm.openContainer("beta")
        runCurrent()
        assertNull(vm._uiState.value.snapshot, "switching projects clears old snapshot immediately")
        val betaGate = vm.snapshotGates.single { it.first == "http://beta.local#beta" }.second

        betaGate.complete(snap("beta", "Beta"))
        runCurrent()
        assertEquals("Beta", vm._uiState.value.snapshot?.container?.name)
        assertEquals(listOf<String?>("http://beta.local"), vm.accessAskedFor, "each project load asks who is acting")

        // Late response for Alpha arrives AFTER Beta is already loaded
        alphaGate.complete(snap("alpha", "Alpha stale"))
        advanceUntilIdle()

        assertEquals("beta", vm._uiState.value.selectedContainer?.id)
        assertEquals("Beta", vm._uiState.value.snapshot?.container?.name)
        assertEquals(1, vm.accessAskedFor.size)
        assertFalse(vm._uiState.value.loading)
    }

    @Test
    fun aLateAnswerAfterLeavingToTheListIsDroppedAndOpeningAgainLoadsFresh() = runTest {
        val alpha = stored("alpha", "http://alpha.local")
        val vm = FakeNavActions(
            this,
            OrchaUiState(route = AppRoute.Workspace, containers = listOf(alpha), selectedContainer = alpha, snapshot = snap("alpha", "Alpha")),
        )
        vm.refreshSelected()
        runCurrent()
        assertTrue(vm._uiState.value.loading)

        vm.showContainers()
        runCurrent()
        assertFalse(vm._uiState.value.loading, "the list does not wait for the project the person left")
        vm.snapshotGates.first().second.complete(snap("alpha", "Alpha stale"))
        runCurrent()
        assertEquals(AppRoute.Containers, vm._uiState.value.route)
        assertEquals("Alpha", vm._uiState.value.snapshot?.container?.name)

        vm.openContainer("alpha")
        runCurrent()
        assertTrue(vm._uiState.value.loading)
        vm.snapshotGates.forEach { it.second.complete(snap("alpha", "Alpha fresh")) }
        advanceUntilIdle()
        assertEquals("Alpha fresh", vm._uiState.value.snapshot?.container?.name)
        assertFalse(vm._uiState.value.loading)
    }

    @Test
    fun lateFailoverFromOldProjectDoesNotSwitchSelectionBackOrOverwriteSnapshot() = runTest {
        val alpha = stored("alpha", "http://alpha-lan.local", remote = "http://alpha-ts.local")
        val beta = stored("beta", "http://beta.local")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace,
                containers = listOf(alpha, beta),
                selectedContainer = alpha,
            ),
        )

        vm.refreshSelected()
        runCurrent()
        val alphaLanGate = vm.snapshotGates.single { it.first == "http://alpha-lan.local#alpha" }.second
        // Primary LAN fails -> remote failover call starts for Alpha
        alphaLanGate.completeExceptionally(IOException("LAN down"))
        runCurrent()
        val alphaRemoteGate = vm.snapshotGates.single { it.first == "http://alpha-ts.local#alpha" }.second

        // User switches to Beta while Alpha's remote failover is still in flight
        vm.openContainer("beta")
        runCurrent()
        val betaGate = vm.snapshotGates.single { it.first == "http://beta.local#beta" }.second
        betaGate.complete(snap("beta", "Beta"))
        runCurrent()

        // Alpha's remote failover now succeeds late
        alphaRemoteGate.complete(snap("alpha", "Alpha remote"))
        advanceUntilIdle()

        assertEquals("beta", vm._uiState.value.selectedContainer?.id)
        assertEquals("Beta", vm._uiState.value.snapshot?.container?.name)
        assertNull(vm._uiState.value.toast)
        assertFalse(vm.persistedIds.any { it.startsWith("alpha@http://alpha-ts.local") })
    }

    @Test
    fun lateFailureFromOldProjectDoesNotSetErrorOnNewProject() = runTest {
        val alpha = stored("alpha", "http://alpha.local")
        val beta = stored("beta", "http://beta.local")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace,
                containers = listOf(alpha, beta),
                selectedContainer = alpha,
            ),
        )

        vm.refreshSelected()
        runCurrent()
        val alphaGate = vm.snapshotGates.single { it.first == "http://alpha.local#alpha" }.second

        vm.openContainer("beta")
        runCurrent()
        val betaGate = vm.snapshotGates.single { it.first == "http://beta.local#beta" }.second
        betaGate.complete(snap("beta", "Beta"))
        runCurrent()

        alphaGate.completeExceptionally(IOException("Alpha timed out"))
        advanceUntilIdle()

        assertEquals("beta", vm._uiState.value.selectedContainer?.id)
        assertNull(vm._uiState.value.error)
    }

    // ---- Android lag fix: a 30 s refresh with no change keeps the same objects (no redraw) ----

    private fun withTask(name: String, title: String) = ContainerSnapshot(
        container = ContainerDto(id = "alpha", name = name, status = "active"),
        tasks = listOf(TaskDto(id = "t1", title = title)),
    )

    @Test
    fun aRefreshThatBringsTheSameProjectKeepsTheOldObjectsSoNoScreenRedraws() = runTest {
        val alpha = stored("alpha", "http://alpha.local")
        val shown = withTask("Alpha", "First")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace, containers = listOf(alpha), selectedContainer = alpha,
                snapshot = shown, selectedTask = shown.tasks.single(),
            ),
        )

        vm.refreshSelected()
        runCurrent()
        val same = withTask("Alpha", "First")
        assertNotSame(shown, same)
        vm.snapshotGates.single().second.complete(same)
        advanceUntilIdle()

        assertSame(shown, vm._uiState.value.snapshot, "an equal answer must not replace the shown snapshot")
        assertSame(shown.tasks.single(), vm._uiState.value.selectedTask)
        assertFalse(vm._uiState.value.loading)
        assertEquals(listOf<String?>("http://alpha.local"), vm.accessAskedFor, "the refresh still asks who is acting")
    }

    @Test
    fun aRefreshThatBringsAChangeShowsTheNewProject() = runTest {
        val alpha = stored("alpha", "http://alpha.local")
        val shown = withTask("Alpha", "First")
        val vm = FakeNavActions(
            this,
            OrchaUiState(
                route = AppRoute.Workspace, containers = listOf(alpha), selectedContainer = alpha,
                snapshot = shown, selectedTask = shown.tasks.single(),
            ),
        )

        vm.refreshSelected()
        runCurrent()
        val changed = withTask("Alpha", "First, renamed")
        vm.snapshotGates.single().second.complete(changed)
        advanceUntilIdle()

        assertSame(changed, vm._uiState.value.snapshot)
        assertEquals("First, renamed", vm._uiState.value.selectedTask?.title)
        assertFalse(vm._uiState.value.loading)
    }
}

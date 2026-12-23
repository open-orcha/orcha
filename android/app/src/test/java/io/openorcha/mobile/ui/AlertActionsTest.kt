package io.openorcha.mobile.ui

import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

internal class FakeAlertActions(initial: OrchaUiState) : AlertActions {
    override val _uiState = MutableStateFlow(initial)
    var refreshes = 0

    override fun refreshSelected() { refreshes++ }
    override fun refreshSelectedTask() = Unit
    override fun persistContainer(container: StoredContainer) = _uiState.value.containers
    override fun startPolling() = Unit
    override fun cancelRunStream() = Unit

    /** The project's next answer, as the view model reports it. */
    fun arrive(snapshot: ContainerSnapshot) {
        _uiState.update { it.copy(snapshot = snapshot) }
        settleAlert()
    }

    override val scope: CoroutineScope get() = error("unused")
    override val store: ContainerStore get() = error("unused")
    override val api: OrchaApiClient get() = error("unused")
    override val json: Json get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun pairingBaseUrl(raw: String): String = error("unused")
    override fun pairingRemoteUrl(raw: String): String? = error("unused")
    override fun pairingContainerId(raw: String): String? = error("unused")
    override fun pairingHumanAgentId(raw: String): String? = error("unused")
    override fun friendlyConnectionError(err: Throwable?): String = error("unused")
    override fun messageKey(message: TaskMessageDto): Any = error("unused")
    override fun runHumanAction(success: String, block: suspend (StoredContainer, String) -> Unit) = error("unused")
}

/** A tapped needs-you alert opens its own project and its own item. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlertActionsTest {
    private val a = StoredContainer("a", "Alpha", "http://a", humanAgentId = "me")
    private val b = StoredContainer("b", "Beta", "http://b", humanAgentId = "me")
    private val task = AlertTarget("b", AlertTarget.Kind.Task, "t")
    private val request = AlertTarget("a", AlertTarget.Kind.Request, "r")

    private fun snap(id: String, tasks: List<String> = emptyList(), requests: List<String> = emptyList()) = ContainerSnapshot(
        ContainerDto(id, id), tasks = tasks.map { TaskDto(id = it, title = it) }, requests = requests.map { RequestDto(id = it) },
    )

    private fun app(route: AppRoute = AppRoute.Workspace, snapshot: ContainerSnapshot? = snap("a")) = FakeAlertActions(
        OrchaUiState(route = route, containers = listOf(a, b), selectedContainer = a, snapshot = snapshot, selectedTab = WorkspaceTab.Agents),
    )

    @Test fun anItemOfAnotherProjectOpensWhenThatProjectAnswers() {
        val vm = app()
        vm.openFromAlert(task)
        assertEquals("b", vm._uiState.value.selectedContainer?.id)
        assertEquals(AppRoute.Workspace, vm._uiState.value.route)
        vm.arrive(snap("b", tasks = listOf("t")))
        assertEquals(AppRoute.TaskDetail, vm._uiState.value.route)
        assertEquals("t", vm._uiState.value.selectedTask?.id)
        assertNull(vm._uiState.value.pendingAlert)
        assertEquals(WorkspaceTab.Home, vm._uiState.value.selectedTab)
    }

    @Test fun anItemAlreadyOnThePhoneOpensAtOnce() {
        val vm = app(route = AppRoute.Settings, snapshot = snap("a", requests = listOf("r")))
        vm.openFromAlert(request)
        assertEquals(AppRoute.RequestDetail, vm._uiState.value.route)
        assertEquals("r", vm._uiState.value.selectedRequest?.id)
        assertEquals(1, vm.refreshes)
    }

    @Test fun aNewerItemWaitsForTheNextAnswerOfTheOpenProject() {
        val vm = app()
        vm.openFromAlert(request)
        vm.settleAlert() // the app came to the front: the data is still the old one
        assertNotNull(vm._uiState.value.pendingAlert)
        vm.arrive(snap("a", requests = listOf("r")))
        assertEquals(AppRoute.RequestDetail, vm._uiState.value.route)
    }

    @Test fun anItemThatIsGoneSaysSo() {
        val vm = app()
        vm.openFromAlert(request)
        vm.arrive(snap("a", requests = listOf("other")))
        assertEquals(AppRoute.Workspace, vm._uiState.value.route)
        assertEquals("That item is no longer in this project.", vm._uiState.value.toast)
        assertNull(vm._uiState.value.pendingAlert)
    }

    @Test fun aPersonWhoMovedOnIsNotPulledBack() {
        val vm = app()
        vm.openFromAlert(request)
        vm.selectTab(WorkspaceTab.Requests)
        vm.arrive(snap("a", requests = listOf("r")))
        assertEquals(AppRoute.Workspace, vm._uiState.value.route)
        assertNull(vm._uiState.value.pendingAlert)
    }

    @Test fun aProjectThatIsNotPairedDoesNothing() {
        val vm = app()
        val before = vm._uiState.value
        vm.openFromAlert(AlertTarget("gone", AlertTarget.Kind.Task, "t"))
        assertEquals(before, vm._uiState.value)
    }
}

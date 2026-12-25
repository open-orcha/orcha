package io.openorcha.mobile.ui

import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskMessageDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.yield
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Android lag fix (PR #529, from Code Reviewer's probe): the alert code tells a new answer by object
 * identity (AlertActions `===`), so a refresh must store each new answer even when it equals the old one.
 * These run the REAL refreshSelected; each fetch gives a new decoded object after a short wait, as Ktor does.
 */
internal class EqualRefreshAlertActions(initial: OrchaUiState, val answer: () -> ContainerSnapshot) : AlertActions {
    override val _uiState = MutableStateFlow(initial)
    lateinit var testScope: CoroutineScope
    override val scope: CoroutineScope get() = testScope
    override suspend fun fetchContainerSnapshot(baseUrl: String, containerId: String) = AppScreen.ask { delay(10); answer() } // a real answer takes time
    override fun refreshSelectedTask() = Unit
    override fun persistContainer(container: StoredContainer) = _uiState.value.containers
    override fun startPolling() = Unit
    override fun cancelRunStream() = Unit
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
    override fun friendlyConnectionError(err: Throwable?): String = "offline"
    override fun messageKey(message: TaskMessageDto): Any = error("unused")
    override fun runHumanAction(success: String, block: suspend (StoredContainer, String) -> Unit) = error("unused")
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EqualRefreshAlertsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val a = StoredContainer("a", "Alpha", "http://a", humanAgentId = "me")
    private val store = ContainerStore(app).apply { save(listOf(a)); saveAlertsEnabled(true) }
    private var serverIds = listOf("1")
    /** Each call decodes a new object, like a real answer. */
    private fun server() = ContainerSnapshot(ContainerDto("a", "a"), requests = serverIds.map { RequestDto(id = it, targetId = "me", payload = it) })
    private val alerts = NeedsYouAlerts(app, store) { _, _ -> server() }
    private val vm = EqualRefreshAlertActions(
        OrchaUiState(route = AppRoute.Workspace, containers = listOf(a), selectedContainer = a, selectedTab = WorkspaceTab.Home),
    ) { server() }

    private fun shown() = manager.activeNotifications.mapNotNull { it.tag }.map { it.substringAfterLast("|") }.toSet()
    private fun openApp() { AppScreen.shown(); AppScreen.ready() }
    private suspend fun TestScope.settle() { yield(); advanceUntilIdle(); yield() }

    private fun following(test: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        vm.testScope = this
        backgroundScope.launch { vm.followAlerts(alerts) }
        test()
    }

    @After fun tearDown() = AppScreen.left()

    /** ui/AlertActions.kt:79-81: a fresh answer during the visit clears the alerts of finished items. */
    @Test fun aRefreshWithNoChangeWhileTheAppIsOpenClearsAFinishedItemsAlert() = following {
        serverIds = listOf("1", "9")
        alerts.check() // the app is closed: alerts for 1 and 9
        settle()
        assertEquals(setOf("1", "9"), shown())
        serverIds = listOf("1") // 9 is finished on the web
        vm.refreshSelected() // the 30 s refresh still runs after the person left: not seen
        settle()
        openApp() // the person comes back from the app icon
        settle()
        vm.refreshSelected() // next 30 s refresh, on screen, the project did not change since
        settle()
        assertEquals(emptySet(), shown(), "the alert of the finished item 9 stays while the app shows the project")
    }

    /** ui/AlertActions.kt:60: a tapped alert for an item that is gone says so at the project's next answer. */
    @Test fun aTappedAlertForAGoneItemSaysSoWhenTheProjectDidNotChange() = following {
        openApp()
        settle()
        vm.refreshSelected() // on screen: project has request 1 only
        settle()
        vm.openFromAlert(AlertTarget("a", AlertTarget.Kind.Request, "9")) // 9 is gone
        settle()
        vm.refreshSelected() // the project's next answer, no change
        settle()
        assertNull(vm._uiState.value.pendingAlert, "the tapped alert still waits")
        assertEquals("That item is no longer in this project.", vm._uiState.value.toast)
    }
}

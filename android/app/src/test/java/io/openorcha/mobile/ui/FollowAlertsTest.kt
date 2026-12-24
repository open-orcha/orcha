package io.openorcha.mobile.ui

import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What the open app shows and does decides which alerts stay. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FollowAlertsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val a = StoredContainer("a", "Alpha", "http://a", humanAgentId = "me")
    private val store = ContainerStore(app).apply { save(listOf(a)); saveAlertsEnabled(true) }
    private var server = snap("1")
    private val alerts = NeedsYouAlerts(app, store) { _, _ -> server }
    private val vm = FakeAlertActions(OrchaUiState(route = AppRoute.Workspace, containers = listOf(a), selectedContainer = a))

    private fun snap(vararg ids: String) =
        ContainerSnapshot(ContainerDto("a", "a"), requests = ids.map { RequestDto(id = it, targetId = "me", payload = it) })

    private fun shown() = manager.activeNotifications.mapNotNull { it.tag }.map { it.substringAfterLast("|") }.toSet()
    private fun show(snapshot: ContainerSnapshot) = vm._uiState.update { it.copy(snapshot = snapshot) }

    private fun openApp() {
        AppScreen.shown()
        AppScreen.ready()
    }

    private fun following(test: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        backgroundScope.launch { vm.followAlerts(alerts) }
        test()
    }

    @After fun tearDown() = AppScreen.left()

    @Test fun openingTheAppWithOldDataKeepsTheNewAlert() = following {
        openApp()
        show(AppScreen.ask { server })
        AppScreen.left()
        server = snap("1", "9")
        alerts.check()
        assertEquals(setOf("9"), shown())

        openApp() // from the app icon: the data is from before item 9
        assertEquals(setOf("9"), shown())
        AppScreen.left()
        manager.cancelAll()
        alerts.check()
        assertEquals(emptySet(), shown())
    }

    @Test fun anAnswerAskedForBeforeTheAppOpenedIsOldData() = following {
        val late = CompletableDeferred<ContainerSnapshot>()
        openApp()
        backgroundScope.launch { show(AppScreen.ask { late.await() }) }
        AppScreen.left()
        server = snap("1", "9")
        alerts.check()
        openApp()
        late.complete(snap("1"))
        assertEquals(setOf("9"), shown())
    }

    @Test fun anAnswerWhileTheAppIsOpenClearsFinishedItems() = following {
        server = snap("1", "9")
        alerts.check()
        openApp()
        show(AppScreen.ask { snap("1") })
        assertEquals(emptySet(), shown())
        assertEquals(setOf("a|request|1"), store.loadSeenAlerts())
    }

    @Test fun dataThatArrivesInTheBackgroundIsNotSeen() = following {
        show(AppScreen.ask { server })
        assertEquals(emptySet(), store.loadSeenAlerts())
        alerts.check()
        assertEquals(setOf("1"), shown())
    }

    @Test fun aPersonWhoMovedOnAndCameBackIsNotPulledIntoTheItem() = following {
        show(snap("1"))
        vm.openFromAlert(AlertTarget("a", AlertTarget.Kind.Request, "9"))
        assertNotNull(vm._uiState.value.pendingAlert)
        vm.selectTab(WorkspaceTab.Agents)
        vm.selectTab(WorkspaceTab.Home)
        assertNull(vm._uiState.value.pendingAlert)
        show(snap("1", "9"))
        assertEquals(AppRoute.Workspace, vm._uiState.value.route)
    }

    @Test fun aPersonWhoLeftTheAppIsNotPulledIntoTheItemLater() = following {
        openApp()
        show(snap("1"))
        vm.openFromAlert(AlertTarget("a", AlertTarget.Kind.Request, "9"))
        assertNotNull(vm._uiState.value.pendingAlert)
        AppScreen.left()
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + ALERT_WAIT_MS + 1)
        openApp() // hours later, from the app icon
        assertNull(vm._uiState.value.pendingAlert)
        show(AppScreen.ask { snap("1", "9") })
        assertEquals(AppRoute.Workspace, vm._uiState.value.route)
    }

    @Test fun anUnlockThatStopsTheAppOnceStillOpensTheItem() = following {
        openApp()
        show(snap("1"))
        vm.openFromAlert(AlertTarget("a", AlertTarget.Kind.Request, "9"))
        AppScreen.left() // the phone unlocks after a tap on the lock screen
        openApp()
        show(AppScreen.ask { snap("1", "9") })
        assertEquals("9", vm._uiState.value.selectedRequest?.id)
    }

    /** The opened project moves to the start of the list; no project is gone. */
    @Test fun theTestAlertStaysWhenAnotherProjectOpensAndGoesWithItsOwn() = following {
        val b = StoredContainer("b", "Beta", "http://b", humanAgentId = "me")
        store.save(listOf(a, b))
        vm._uiState.update { it.copy(containers = listOf(a, b)) }
        alerts.sendTest(snap("1"), a)
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        vm._uiState.update { it.copy(containers = listOf(b, a), selectedContainer = b, snapshot = null) }
        assertEquals(setOf("test"), shown())
        vm._uiState.update { it.copy(containers = listOf(b)) }
        assertEquals(emptySet(), shown())
    }

    /** A test alert that names no project does not go when a project goes. */
    @Test fun aTestAlertWithoutAProjectStays() {
        alerts.sendTest(null, null)
        shadowOf(Looper.getMainLooper()).idleFor(3, TimeUnit.SECONDS)
        alerts.forgetAllExcept(listOf(StoredContainer("b", "Beta", "http://b")))
        assertEquals(setOf("test"), shown())
        alerts.forgetAllExcept(emptyList())
        assertEquals(setOf("test"), shown())
    }

    @Test fun aPersonWhoWaitsOnHomeGetsTheItem() = following {
        show(snap("1"))
        vm.openFromAlert(AlertTarget("a", AlertTarget.Kind.Request, "9"))
        show(snap("1", "9"))
        assertEquals("9", vm._uiState.value.selectedRequest?.id)
    }
}

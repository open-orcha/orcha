package io.openorcha.mobile

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.openorcha.mobile.alerts.AlertItem
import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ContainersResponse
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.OrchaViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The real activity and view model against a small server: what counts as "the app is on the screen". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityAlertsTest {
    /** Without it, the app's own Compose clock runs on after this test and stops the later UI tests. */
    @get:Rule val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val store = ContainerStore(app)

    /** The open requests of the project; the server answers with the list of projects or with the project. */
    @Volatile private var requests = listOf("1")

    /** The open requests of a second project, Beta. Only the tests that pair Beta use it. */
    @Volatile private var betaRequests = emptyList<String>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    private val address = "http://localhost.:${server.localPort}"

    init {
        forgetTheFirstApplication()
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { call ->
                    val lines = call.getInputStream().bufferedReader()
                    val path = lines.readLine().split(" ")[1].substringBefore("?")
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    val alpha = ContainerDto("a", "Alpha")
                    val body = if (path == "/api/containers") {
                        Json.encodeToString(ContainersResponse(listOf(alpha)))
                    } else {
                        val (project, open) = if (path == "/api/containers/b") ContainerDto("b", "Beta") to betaRequests else alpha to requests
                        Json.encodeToString(ContainerSnapshot(project, listOf(AgentDto("me", "Kedar", kind = "human")), requests = open.map { RequestDto(id = it, targetId = "me", payload = it) }))
                    }.toByteArray()
                    call.getOutputStream().run {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }
        // With the dot: the app refuses "localhost" and "127.0.0.1".
        store.save(listOf(StoredContainer("a", "Alpha", address, humanAgentId = "me")))
        store.saveAlertsEnabled(true)
    }

    /** The screen of a test with two projects; it closes also when the test fails. */
    private var driven: ActivityScenario<MainActivity>? = null

    @After fun tearDown() {
        driven?.close()
        server.close()
        AppScreen.left()
        forgetTheFirstApplication()
    }

    private fun shown() = manager.activeNotifications.mapNotNull { it.tag }.toSet()

    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(50)
        }
        throw AssertionError("not reached: $what")
    }

    @Test fun onlyTheAppOnTheScreenMarksItemsAsSeen() {
        val screen = ActivityScenario.launch(MainActivity::class.java)
        waitFor("item 1 is seen") { store.loadSeenAlerts() == setOf("a|request|1") }
        val visit = assertNotNull(AppScreen.visit.value)
        screen.recreate()
        assertSame(visit, AppScreen.visit.value, "a rotation is the same visit")

        screen.moveToState(Lifecycle.State.CREATED) // the person leaves the app
        assertEquals(false, AppScreen.open)
        requests = listOf("1", "9")
        runBlocking { NeedsYouAlerts(app, store).check() }
        assertEquals(setOf("a|request|9"), shown())

        // Back from the app icon: the app still has the data from before item 9.
        screen.moveToState(Lifecycle.State.RESUMED)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(AppScreen.open)
        assertEquals(setOf("a|request|9"), shown())

        // The tap asks for new data; now the app shows item 9.
        val item = AlertItem("a|request|9", AlertTarget("a", AlertTarget.Kind.Request, "9"), "", "")
        screen.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, NeedsYouAlerts.openIntent(app, item))
        }
        waitFor("item 9 is seen") { shown().isEmpty() }
        assertEquals(setOf("a|request|1", "a|request|9"), store.loadSeenAlerts())

        // The person scans the project's code again: the answer is new data, so finished items lose their alerts.
        screen.moveToState(Lifecycle.State.CREATED)
        alertFor("1", "9", "10")
        screen.moveToState(Lifecycle.State.RESUMED)
        requests = listOf("1", "9")
        screen.onActivity { ViewModelProvider(it)[OrchaViewModel::class.java].connectManual(address) }
        waitFor("the alert of item 10 is gone") { shown().isEmpty() }
        assertEquals(setOf("a|request|1", "a|request|9"), store.loadSeenAlerts())
        screen.close()

        // A tapped alert starts the app: its first answer is new data too.
        AppScreen.left()
        alertFor("1", "9", "11", "12")
        requests = listOf("1", "9", "11")
        val tapped = AlertItem("a|request|11", AlertTarget("a", AlertTarget.Kind.Request, "11"), "", "")
        val started = ActivityScenario.launch<MainActivity>(
            NeedsYouAlerts.openIntent(app, tapped).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        waitFor("the alerts of items 11 and 12 are gone") { shown().isEmpty() }
        assertEquals(setOf("a|request|1", "a|request|9", "a|request|11"), store.loadSeenAlerts())
        started.close()
    }

    private fun tapOn(project: String, id: String) = NeedsYouAlerts.openIntent(
        app, AlertItem("$project|request|$id", AlertTarget(project, AlertTarget.Kind.Request, id), "", ""),
    )

    /**
     * Alpha is open and the person left the app. Then Alpha and Beta each get an alert, and the app's
     * last refresh in the background also loads the new Alpha item.
     */
    private fun leftWithOneAlertOfEachProject(): ActivityScenario<MainActivity> {
        val alpha = StoredContainer("a", "Alpha", address, humanAgentId = "me", lastOpenedAt = 2)
        store.save(listOf(alpha, StoredContainer("b", "Beta", address, humanAgentId = "me", lastOpenedAt = 1)))
        val screen = ActivityScenario.launch(MainActivity::class.java).also { driven = it }
        val vm = screen.viewModel()
        waitFor("item 1 is seen") { store.loadSeenAlerts() == setOf("a|request|1") }
        screen.moveToState(Lifecycle.State.CREATED)
        requests = listOf("1", "9")
        betaRequests = listOf("5")
        runBlocking { NeedsYouAlerts(app, store).check() }
        assertEquals(setOf("a|request|9", "b|request|5"), shown())
        vm.refreshSelected()
        waitFor("the app has item 9") { vm.uiState.value.snapshot?.requests?.size == 2 }
        assertEquals(setOf("a|request|9", "b|request|5"), shown())
        return screen
    }

    private fun ActivityScenario<MainActivity>.viewModel(): OrchaViewModel {
        lateinit var vm: OrchaViewModel
        onActivity { vm = ViewModelProvider(it)[OrchaViewModel::class.java] }
        return vm
    }

    /** Android starts a stopped screen first, then gives it the tapped alert or the link, then resumes it. */
    private fun ActivityScenario<MainActivity>.comeBackWith(intent: Intent) {
        val steps = mutableListOf<String>()
        val afterStart = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPostStarted(activity: Activity) {
                steps += "started"
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, intent)
                steps += "intent"
            }
            override fun onActivityResumed(activity: Activity) { steps += "resumed" }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(afterStart)
        moveToState(Lifecycle.State.RESUMED)
        app.unregisterActivityLifecycleCallbacks(afterStart)
        assertEquals(listOf("started", "intent", "resumed"), steps)
    }

    @Test fun aTapOnAnAlertKeepsTheAlertsOfTheProjectThatWasOpen() {
        val screen = leftWithOneAlertOfEachProject()
        val vm = screen.viewModel()
        screen.comeBackWith(tapOn("b", "5"))
        waitFor("item 5 of Beta is open") { vm.uiState.value.selectedRequest?.id == "5" }
        waitFor("the alert of Beta is gone") { "b|request|5" !in shown() }
        assertEquals(setOf("a|request|9"), shown())

        // The alert that stayed still opens its item.
        screen.moveToState(Lifecycle.State.CREATED)
        screen.comeBackWith(tapOn("a", "9"))
        waitFor("item 9 of Alpha is open") { vm.uiState.value.selectedRequest?.id == "9" }
        waitFor("no alert is left") { shown().isEmpty() }
    }

    @Test fun aQualityLinkKeepsTheAlertsOfTheProjectThatWasOpen() {
        val screen = leftWithOneAlertOfEachProject()
        val vm = screen.viewModel()
        screen.comeBackWith(Intent(Intent.ACTION_VIEW, Uri.parse("orcha://qa/b?view=runs")))
        waitFor("Beta is open and seen") { vm.uiState.value.selectedContainer?.id == "b" && "b|request|5" !in shown() }
        assertEquals(setOf("a|request|9"), shown())
        vm.openContainer("a")
        waitFor("Alpha is open and seen") { shown().isEmpty() }
    }

    @Test fun aReturnWithoutATapClearsOnlyTheAlertsOfTheOpenProject() {
        val screen = leftWithOneAlertOfEachProject()
        screen.moveToState(Lifecycle.State.RESUMED)
        waitFor("item 9 is seen") { "a|request|9" !in shown() }
        assertEquals(setOf("b|request|5"), shown())
    }

    /** The background check finds these open requests; the new ones alert. */
    private fun alertFor(vararg ids: String) {
        val new = ids.map { "a|request|$it" }.toSet() - store.loadSeenAlerts()
        requests = ids.toList()
        runBlocking { NeedsYouAlerts(app, store).check() }
        assertEquals(new, shown())
    }
}

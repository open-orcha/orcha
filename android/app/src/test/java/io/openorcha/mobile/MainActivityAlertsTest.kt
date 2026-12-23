package io.openorcha.mobile

import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.openorcha.mobile.alerts.AlertItem
import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.StoredContainer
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

    /** The open requests of the project; every address of the server answers with the project. */
    @Volatile private var requests = listOf("1")
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { call ->
                    val lines = call.getInputStream().bufferedReader()
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    val body = Json.encodeToString(
                        ContainerSnapshot(ContainerDto("a", "Alpha"), requests = requests.map { RequestDto(id = it, targetId = "me", payload = it) }),
                    ).toByteArray()
                    call.getOutputStream().run {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }
        // With the dot: the app refuses "localhost" and "127.0.0.1".
        store.save(listOf(StoredContainer("a", "Alpha", "http://localhost.:${server.localPort}", humanAgentId = "me")))
        store.saveAlertsEnabled(true)
    }

    @After fun tearDown() {
        server.close()
        AppScreen.left()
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
        screen.close()
    }
}

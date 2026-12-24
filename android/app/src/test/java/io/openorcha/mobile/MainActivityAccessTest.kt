package io.openorcha.mobile

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ContainersResponse
import io.openorcha.mobile.data.MeDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.ui.AgentSliceStore
import io.openorcha.mobile.ui.OrchaViewModel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.UUID

/** The real activity against a small server with sign-in: the person's role is asked, and it reaches the controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class MainActivityAccessTest {
    @get:Rule val rule = createEmptyComposeRule()

    private val store = ContainerStore(ApplicationProvider.getApplicationContext<Application>())
    /** The role answers stay in memory between tests, so each test has its own project. */
    private val id = UUID.randomUUID().toString()
    private val server = SmallServer()
    private val project = ContainerDto(id, "House", status = "active", wakesEnabled = true)

    /**
     * AndroidX keeps the first test's Application for every later view model, so that view model would
     * read the saved projects of an earlier test. Emptied before and after each test.
     */
    private fun forgetTheFirstApplication() =
        ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").run { isAccessible = true; set(null, null) }

    init {
        forgetTheFirstApplication()
        server.answers["/api/containers"] = Json.encodeToString(ContainersResponse(listOf(project)))
        server.answers["/api/containers/$id"] = Json.encodeToString(ContainerSnapshot(project, listOf(AgentDto("me", "Vic", kind = "human"))))
        server.answers["/api/me"] = Json.encodeToString(MeDto(ActingIdentityDto("me", "Vic", "viewer", listOf(Grant.MANAGE_AUTONOMY)), trusted = true))
    }

    @After fun tearDown() {
        server.close()
        AppScreen.left()
        forgetTheFirstApplication()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(50)
        }
        throw AssertionError("not reached: $what")
    }

    private fun roleIsKnown() = AgentSliceStore.me.value[id]?.identity?.memberRole == "viewer"

    @Test fun aViewerCannotPauseTheWakesAndReadsWhy() {
        store.save(listOf(StoredContainer(id, "House", server.base, humanAgentId = "me")))
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the role") { roleIsKnown() }
            waitFor("the project page") { rule.onAllNodesWithContentDescription("Execution controls").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("Execution controls").performClick()
            rule.onNodeWithText("Your role in this project is viewer — it's read-only.").assertExists()
            rule.onNodeWithText("Paused").assertIsNotEnabled()
        }
    }

    @Test fun pairingAsksForTheRole() {
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            screen.onActivity { ViewModelProvider(it)[OrchaViewModel::class.java].connectManual(server.base) }
            waitFor("the role") { roleIsKnown() }
        }
    }

    @Test fun theSecondAddressAsksForTheRole() {
        val closed = ServerSocket(0).use { it.localPort }
        store.save(listOf(StoredContainer(id, "House", server.base.replaceAfterLast(":", "$closed"), humanAgentId = "me", remoteBaseUrl = server.base)))
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the role") { roleIsKnown() }
        }
    }
}

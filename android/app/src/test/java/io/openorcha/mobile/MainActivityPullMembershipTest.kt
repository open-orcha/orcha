package io.openorcha.mobile

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.OrchaViewModel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A local server that answers each call on its own thread; a path in [gates] waits for its latch,
 * and a path in [fails] answers 500.
 */
private class GatedServer : AutoCloseable {
    val answers = ConcurrentHashMap<String, String>()
    val gates = ConcurrentHashMap<String, CountDownLatch>()
    val fails: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("::1"))

    /** The app refuses "localhost" and "127.0.0.1" (on a phone they are the phone), so this is the long form. */
    val base = "http://[0:0:0:0:0:0:0:1]:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { call.use(::answer) } }
            }
        }
    }

    private fun answer(call: java.net.Socket) {
        val reader = call.getInputStream().bufferedReader()
        val path = reader.readLine()?.split(" ")?.getOrNull(1)?.substringBefore("?").orEmpty()
        generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        gates.entries.firstOrNull { path.endsWith(it.key) }?.value?.await(20, TimeUnit.SECONDS)
        val failed = fails.any { path.endsWith(it) }
        val body = if (failed) null else answers.entries.firstOrNull { path.endsWith(it.key) }?.value
        val bytes = (body ?: "{}").toByteArray()
        val status = when { failed -> "500 Internal Server Error"; body == null -> "403 Forbidden"; else -> "200 OK" }
        val head = "HTTP/1.1 $status\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        call.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    override fun close() = socket.close()
}

/**
 * Parity 6 row 152 (review round 3): a pull on a task that is in no workflow keeps the known
 * answer while the workflow is read again, as on iPhone. The Verify card stays, no "Checking"
 * line shows, and the spinner waits for that read too. Review round 4: a FAILED read keeps the
 * known answer too (iPhone `WorkflowsModel` catch), for a task in no workflow and for a member.
 * Real MainActivity wiring.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class MainActivityPullMembershipTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val store = ContainerStore(ApplicationProvider.getApplicationContext<Application>())
    private val id = UUID.randomUUID().toString()
    private val tid = "9f8e7d6c-0000-4000-8000-000000000152"
    private val server = GatedServer()
    private val project = ContainerDto(id, "House", status = "active", wakesEnabled = true)
    private val task = TaskDto(id = tid, title = "Plant the ferns", status = "needs_verification")

    init {
        forgetTheFirstApplication()
        server.answers["/api/containers"] = Json.encodeToString(ContainersResponse(listOf(project)))
        server.answers["/api/containers/$id"] = Json.encodeToString(ContainerSnapshot(project, listOf(AgentDto("me", "Vic", kind = "human")), tasks = listOf(task)))
        server.answers["/api/me"] = Json.encodeToString(MeDto(ActingIdentityDto("me", "Vic", "owner", emptyList()), trusted = true))
        server.answers["/workflows/capability"] = """{"workflow_read":true,"workflow_human_write":true}"""
        server.answers["/api/containers/$id/workflows"] = """{"workflows":[]}"""
        server.answers["/workflow-task-search"] = """{"results":[],"selected":[{"id":"$tid","workflow_id":null}]}"""
        server.answers["/api/tasks/$tid/messages"] = """{"task_id":"$tid","messages":[]}"""
        server.answers["/api/tasks/$tid/runs"] = """{"task_id":"$tid","runs":[]}"""
    }

    @After fun tearDown() {
        server.gates.values.forEach { it.countDown() }
        server.close(); AppScreen.left(); forgetTheFirstApplication()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(300) { idle(); if (done()) return; Thread.sleep(25) }
        throw AssertionError("not reached: $what")
    }
    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun verifyCard() = count("Awaiting your verification")
    private fun checking() = count("Checking whether this task is in a workflow")
    private fun couldnt() = count("Couldn't check whether this task is in a workflow")
    private fun pull() = rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 600) }

    /** Pulls while [failing] answer 500, then checks for 3 s that [kept] stays and no error banner shows. */
    private fun pullWhileFailing(vararg failing: String, kept: () -> Boolean) {
        server.fails.addAll(failing)
        pull()
        repeat(120) {
            idle(); Thread.sleep(25)
            assertTrue("the known workflow answer stays after a failed pull", kept())
            assertEquals("no workflow error banner after a failed pull", 0, couldnt())
        }
        server.fails.clear()
    }
    private fun spinners() = rule.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    @Test fun aPullKeepsTheVerifyCardAndWaitsForTheWorkflowRead() {
        store.save(listOf(StoredContainer(id, "House", server.base, humanAgentId = "me")))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            waitFor("the project") { count("Plant the ferns") > 0 }
            screen.onActivity { ViewModelProvider(it)[OrchaViewModel::class.java].openTask(tid) }
            waitFor("the Verify card after the first workflow answer") { verifyCard() > 0 && checking() == 0 }
            val baseSpinners = spinners()

            // The workflow read of the pull waits; every other load answers at once.
            val gate = CountDownLatch(1)
            server.gates["/workflow-task-search"] = gate
            pull()
            repeat(40) {
                idle(); Thread.sleep(25)
                assertTrue("the Verify card stays during the pull", verifyCard() > 0)
                assertEquals("no Checking line during the pull", 0, checking())
            }
            assertTrue("the spinner waits for the workflow read", spinners() > baseSpinners)

            gate.countDown()
            waitFor("the spinner ends after the workflow read") { spinners() <= baseSpinners }
            assertTrue(verifyCard() > 0)
            assertEquals(0, checking())
        }
    }

    @Test fun aFailedPullKeepsTheVerifyCardOfATaskInNoWorkflow() {
        store.save(listOf(StoredContainer(id, "House", server.base, humanAgentId = "me")))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            waitFor("the project") { count("Plant the ferns") > 0 }
            screen.onActivity { ViewModelProvider(it)[OrchaViewModel::class.java].openTask(tid) }
            waitFor("the Verify card after the first workflow answer") { verifyCard() > 0 && checking() == 0 }
            pullWhileFailing("/workflow-task-search") { verifyCard() > 0 }
        }
    }

    @Test fun aFailedPullKeepsTheWorkflowOfAMember() {
        val wid = "1a2b3c4d-0000-4000-8000-000000000152"
        server.answers["/workflow-task-search"] = """{"results":[],"selected":[{"id":"$tid","workflow_id":"$wid"}]}"""
        server.answers["/api/workflows/$wid"] =
            """{"id":"$wid","container_id":"$id","title":"Garden plan","tasks":[{"id":"$tid","title":"Plant the ferns","status":"in_progress"}]}"""
        store.save(listOf(StoredContainer(id, "House", server.base, humanAgentId = "me")))
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            waitFor("the project") { count("Plant the ferns") > 0 }
            screen.onActivity { ViewModelProvider(it)[OrchaViewModel::class.java].openTask(tid) }
            waitFor("the workflow line after the first workflow answer") { count("Back to Garden plan") > 0 && checking() == 0 }
            pullWhileFailing("/workflow-task-search", "/api/workflows/$wid") { count("Back to Garden plan") > 0 }
        }
    }
}

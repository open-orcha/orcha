package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.domain.WorkflowLogic
import io.openorcha.mobile.ui.WorkflowsController
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.test.assertEquals

/** The real sheets on a small server: what they check, and the exact body that they send. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class WorkflowSheetsTest {
    @get:Rule val rule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val server = ServerSocket(0)
    private val snapshot: ContainerSnapshot = json.decodeFromString("""{"container":{"id":"p","name":"P","status":"active"},"agents":[{"id":"bea","alias":"Bea","kind":"human"}]}""")
    /** The answer per path, made from the query. */
    private val answers = ConcurrentHashMap<String, (String) -> String>()
    private val sent = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    private val controller = WorkflowsController(CoroutineScope(Dispatchers.Main.immediate), OrchaApiClient())

    /** What the sheet host asked for: one null for each sheet that closed. */
    private val closed = mutableListOf<WorkflowSheet?>()

    init {
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { call.use(::answer) } }
            }
        }
        answers["/api/containers/p/workflows/capability"] = { """{"workflow_human_write":true}""" }
        answers["/api/containers/p/workflows"] = { """{"workflows":[]}""" }
    }

    private fun answer(call: java.net.Socket) {
        val input = call.getInputStream().bufferedReader()
        val (method, target) = input.readLine().split(" ")
        val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        val size = headers.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(":")?.trim()?.toInt() ?: 0
        val body = CharArray(size).also { var n = 0; while (n < size) n += input.read(it, n, size - n) }.concatToString()
        val path = target.substringBefore("?")
        if (method != "GET") sent += path to body
        val out = if (path in broken) null else answers[path]?.invoke(URLDecoder.decode(target.substringAfter("?", ""), "UTF-8"))
        val status = if (path in broken) "500 Error" else if (out == null) "404 Not Found" else "200 OK"
        val bytes = (out ?: """{"detail":"no answer for $path"}""").toByteArray()
        call.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }

    /** These paths answer with a 500: the phone cannot know if the change was saved. */
    private val broken: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @After fun close() = server.close()

    private fun open(detail: String, sheet: WorkflowSheet) {
        val d: WorkflowDetailDto = json.decodeFromString(detail)
        answers["/api/workflows/w"] = { detail }
        rule.runOnUiThread {
            controller.bind(StoredContainer(id = "p", displayName = "P", baseUrl = "http://0.0.0.0:${server.localPort}", humanAgentId = "me"))
        }
        rule.setContent {
            OrchaTheme { WorkflowSheetHost(sheet, controller, controller.state.value.detail ?: d, snapshot, onOpenTask = {}, onSheet = { closed += it }) }
        }
        settle { true }
    }

    private fun settle(until: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        do { rule.waitForIdle(); rule.mainClock.advanceTimeBy(40); Thread.sleep(40) } while (System.currentTimeMillis() < end && !until())
        rule.waitForIdle()
    }
    /** A press by its action: Robolectric gives a bottom sheet no touches while it slides in. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.press() = performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) = rule.onNodeWithText(text).press()
    private fun body(path: String) = json.parseToJsonElement(sent.last { it.first == path }.second).jsonObject

    // ---- Review start ----

    private fun start(tasks: String): String =
        """{"id":"w","title":"W","revision":7,"owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true},"available_actions":[{"action":"start","enabled":true}],"tasks":[$tasks]"""

    /** The start check as the server makes it: no ids = every prepared task that has its start hold. */
    private fun startServer(detail: String, all: List<String>, row: (String, Boolean) -> String) {
        answers["/api/workflows/w/start-check"] = { query ->
            val asked = query.split("&").filter { it.startsWith("task_ids=") }.map { it.substringAfter("=") }.ifEmpty { all }
            detail + ""","impact":{"kind":"start","revision":7,"task_revisions":{${all.joinToString { "\"$it\":1" }}},"tasks":[${all.joinToString { row(it, it in asked) }}]}}"""
        }
        answers["/api/workflows/w/start"] = { "$detail}" }
    }

    private fun prepared(id: String, more: String = "") = """{"id":"$id","title":"$id","status":"not_ready","preparation_state":"prepared","start_hold":true$more}"""
    private val menu = WorkflowSheet.Menu(WorkflowLogic.MenuAction.Start)

    private fun ids() = body("/api/workflows/w/start")["task_ids"]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun aWorkflowWhoseOnlyReadyStepIsAPersonStepStarts() {
        val detail = start(prepared("Sign it", ""","step":{"kind":"person"}"""))
        startServer(detail, listOf("Sign it")) { id, on ->
            """{"task_id":"$id","title":"$id","selected":$on,"resulting_status":"blocked","can_start":false,"blockers":[{"code":"no_worker_step","message":"A person does this step."}]}"""
        }
        open("$detail}", menu)
        tap("Check")
        settle { shows("Tasks to release") && !shows("Checking…") }
        rule.onAllNodesWithText("Review start")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.any { it.first.endsWith("/start") } }
        assertEquals(listOf("Sign it"), ids())
    }

    @Test fun aTwoStepChainSendsBothTasksAndATaskCanBeTickedAgain() {
        val detail = start(prepared("Build") + "," + prepared("Test", ""","depends_on":["Build"]"""))
        startServer(detail, listOf("Build", "Test")) { id, on ->
            if (id == "Test") """{"task_id":"Test","title":"Test","selected":$on,"resulting_status":"${if (on) "waiting_for_prerequisites" else "blocked"}","can_start":false,"blockers":[{"code":"${if (on) "prerequisites" else "start_hold"}","message":"m"}]}"""
            else """{"task_id":"Build","title":"Build","selected":$on,"resulting_status":"ready","can_start":true}"""
        }
        open("$detail}", menu)
        tap("Check")
        settle { shows("Tasks to release") && !shows("Checking…") }
        rule.onNodeWithText("Starts after its prerequisites.").assertExists()
        // Out, checked, and in again (row 414).
        rule.onAllNodesWithText("Test")[0].press()
        tap("Check")
        settle { rule.onAllNodesWithText("Test").fetchSemanticsNodes().size == 1 } // the card lists only the ticked task (row 418)
        assertEquals(1, rule.onAllNodesWithText("Test").fetchSemanticsNodes().size)
        rule.onAllNodesWithText("Test")[0].press()
        rule.onAllNodesWithText("Review start")[1].performScrollTo().assertIsNotEnabled()
        tap("Check")
        settle { shows("Starts after its prerequisites.") }
        rule.onAllNodesWithText("Review start")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.any { it.first.endsWith("/start") } }
        assertEquals(setOf("Build", "Test"), ids().toSet())
    }

    @Test fun aTaskOnAHumanHoldIsNotTickedAtFirst() {
        val detail = start(prepared("Build") + "," + prepared("Held", ""","human_hold_by":"me""""))
        startServer(detail, listOf("Build", "Held")) { id, on ->
            """{"task_id":"$id","title":"$id","selected":$on,"resulting_status":"${if (id == "Held") "blocked" else "ready"}","blockers":[${if (id == "Held") """{"code":"human_hold","message":"This task is on hold."}""" else ""}]}"""
        }
        open("$detail}", menu)
        tap("Check")
        settle { shows("Tasks to release") && !shows("Checking…") }
        rule.onNodeWithText("This task is on hold.").assertExists()
        rule.onAllNodesWithText("Review start")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.any { it.first.endsWith("/start") } }
        assertEquals(listOf("Build"), ids())
    }

    // ---- Add existing tasks, Move (row 472) ----

    private fun open(action: String, sheet: WorkflowLogic.MenuAction, tasks: String = "") = open(
        """{"id":"w","title":"W","revision":7,"owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true},"available_actions":[{"action":"$action","enabled":true}],"tasks":[$tasks]}""",
        WorkflowSheet.Menu(sheet),
    )

    @Test fun noTasksMatchIsSaidOnlyAfterAnAnswer() {
        val search = "/api/containers/p/workflow-task-search"
        open("import", WorkflowLogic.MenuAction.Import)
        val field = rule.onNode(hasSetTextAction() and hasText("Find an existing task"))
        field.performTextInput("door") // the server has no answer: 404
        settle { shows("no answer for $search") || shows("No tasks match this search.") }
        rule.onNodeWithText("no answer for $search").assertExists()
        rule.onNodeWithText("No tasks match this search.").assertDoesNotExist()
        answers[search] = { """{"results":[],"selected":[]}""" }
        field.performTextInput("s")
        settle { shows("No tasks match this search.") }
        rule.onNodeWithText("No tasks match this search.").assertExists()
        rule.onNodeWithText("no answer for $search").assertDoesNotExist()
    }

    @Test fun moveOffersActiveWorkflowsAndReadsTheDestinationAgain() {
        fun other(id: String, status: String, revision: Int) =
            """{"id":"$id","title":"$id","status":"$status","revision":$revision,"capability":{"workflow_human_write":true},"available_actions":[{"action":"import","enabled":true}]}"""
        answers["/api/containers/p/workflows"] = { """{"workflows":[${other("Open", "active", 3)},${other("Resting", "paused", 3)}]}""" }
        open("move", WorkflowLogic.MenuAction.Move, """{"id":"t","title":"Ship","status":"ready"}""")
        settle { shows("Open") }
        rule.onNodeWithText("Resting").assertDoesNotExist()
        tap("Ship")
        tap("Open")
        rule.onNode(hasSetTextAction() and hasText("Reason")).performScrollTo().performTextInput("Tidy")
        answers["/api/workflows/Open"] = { other("Open", "paused", 4) } // paused after the list was read
        tap("Check")
        val gone = "The destination is no longer available for these tasks. Choose another active workflow."
        settle { shows(gone) }
        rule.onNodeWithText(gone).assertExists()
        rule.onAllNodesWithText("Move or remove tasks")[1].performScrollTo().assertIsNotEnabled()
        answers["/api/workflows/Open"] = { other("Open", "active", 5) }
        answers["/api/workflows/w/move"] = { """{"id":"w","title":"W"}""" }
        tap("Check")
        settle { !shows(gone) && !shows("Checking…") }
        rule.onAllNodesWithText("Move or remove tasks")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.any { it.first.endsWith("/move") } }
        val b = body("/api/workflows/w/move")
        assertEquals("Open", b["destination_workflow_id"]!!.jsonPrimitive.content)
        assertEquals("5", b["destination_revision"]!!.jsonPrimitive.content, "the revision that the check read")
    }

    // ---- row 478: a change is never lost without a question ----

    private val question = "Discard your changes?"
    /** Close, Back, and a swipe down (its accessibility action, which asks the same rule as the finger). */
    private val waysOut: List<Pair<String, () -> Unit>> = listOf(
        "Close" to { tap("Close") },
        "Back" to { rule.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getShownDialogs().last { it.isShowing } as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } },
        "swipe" to {
            rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.Dismiss))[0]
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.Dismiss)
        },
    )

    @Test fun eachWayOutAsksWhenSomethingChanged() {
        open("pause", WorkflowLogic.MenuAction.Pause)
        rule.onNode(hasSetTextAction()).performTextInput("Paint is wet")
        waysOut.forEach { (name, leave) ->
            leave()
            settle { shows(question) }
            assertEquals(true, shows(question), name)
            tap("Keep editing")
            settle { !shows(question) }
            assertEquals(true, shows("Paint is wet"), "$name keeps the text")
            assertEquals(emptyList<WorkflowSheet?>(), closed, "$name keeps the sheet")
        }
        tap("Close")
        settle { shows(question) }
        tap("Discard")
        settle { closed.isNotEmpty() }
        assertEquals(listOf<WorkflowSheet?>(null), closed)
        assertEquals(emptyList(), sent.toList())
    }

    @Test fun closeWithNoChangeDoesNotAsk() = leavesAtOnce(0)
    @Test fun backWithNoChangeDoesNotAsk() = leavesAtOnce(1)
    @Test fun aSwipeWithNoChangeDoesNotAsk() = leavesAtOnce(2)

    private fun leavesAtOnce(way: Int) {
        open("pause", WorkflowLogic.MenuAction.Pause)
        waysOut[way].second()
        settle { closed.isNotEmpty() || shows(question) }
        assertEquals(false, shows(question))
        assertEquals(listOf<WorkflowSheet?>(null), closed)
    }

    @Test fun editObjectiveGoesBackToTheSettingsAndKeepsThem() {
        val w = """{"id":"w","title":"W","goal":"G","revision":7,"owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true},"available_actions":[{"action":"patch","enabled":true}],"objectives":[{"id":"o","title":"Blue door","criteria":"Dry","available_actions":[{"action":"edit_objective","enabled":true}]}]}"""
        open(w, WorkflowSheet.Menu(WorkflowLogic.MenuAction.Settings))
        rule.onNode(hasSetTextAction() and hasText("Goal")).performTextInput("New ")
        rule.onNodeWithText("Edit objective: Blue door").performScrollTo().press()
        settle { shows("Edit objective") }
        rule.onNode(hasSetTextAction() and hasText("Reason for changing objective")).performTextInput("Rain")
        tap("Close")
        settle { shows(question) }
        tap("Discard")
        settle { shows("Workflow settings") }
        assertEquals(emptyList<WorkflowSheet?>(), closed, "only the objective closed")
        rule.onNode(hasSetTextAction() and hasText("New G")).assertExists()
    }

    /** The server takes three: a fourth that another person added keeps the button off, and the sheet says why. */
    @Test fun aPrerequisiteOfAnotherPersonOverTheLimitKeepsTheButtonOff() {
        fun w(saved: String) = """{"id":"w","title":"W","revision":7,"owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true},"tasks":[{"id":"a","title":"A"},{"id":"b","title":"B"},{"id":"c","title":"C"},{"id":"e","title":"E"},{"id":"t","title":"T","status":"not_ready","depends_on":[$saved],"available_actions":[{"action":"dependencies","enabled":true}]}]}"""
        open(w(""""a","b""""), WorkflowSheet.TaskAction("t", WorkflowLogic.TaskAction.Dependencies))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { controller.state.value.detail != null }
        tap("C")
        settle { shows("3 of 3 prerequisites") }
        answers["/api/workflows/w"] = { w(""""a","b","e"""") }
        tap("Check")
        settle { shows("4 of 3 prerequisites") }
        val full = "At most 3 prerequisites. Untick one first."
        settle { shows(full) }
        rule.onNodeWithText(full).assertExists()
        rule.onAllNodesWithText("Edit prerequisites")[1].assertIsNotEnabled()
        tap("A")
        settle { !shows(full) }
        assertEquals(0, sent.size)
    }

    // ---- the answer of a person ----

    private fun waiting(step: String) =
        """{"id":"w","title":"W","revision":7,"owner_human_id":"me","semantics_version":2,"repeat_groups":[{"id":"g","review_task":"t","member_tasks":["b","t"]}],"tasks":[{"id":"b","title":"Build it","status":"completed"},{"id":"t","title":"Release","status":"ready","definition_of_done":"Signed",$step}]}"""

    @Test fun aGateShowsItsProofAndSendsItsDigestWithGo() {
        answers["/api/workflows/w/proof"] = { """{"digest":"d1","warnings":["iOS has no QA step in this release."]}""" }
        val detail = waiting(""""step":{"kind":"gate"}""")
        answers["/api/workflows/w/steps/t/decide"] = { detail }
        open(detail, WorkflowSheet.StepAnswer("t"))
        settle { shows("d1") }
        rule.onNodeWithText("iOS has no QA step in this release.").assertExists()
        rule.onAllNodesWithText("Go")[0].press()
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.isNotEmpty() }
        assertEquals("""{"choice":"go","proof_digest":"d1"}""", sent.last().second)
    }

    @Test fun aGateNeverKeepsTheProofOfAnOlderRound() {
        fun gate(revision: Int, round: Int) = waiting(""""work_revision":$round,"step":{"kind":"gate"}""").replace(""""revision":7""", """"revision":$revision""")
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        fun change(to: String) { answers["/api/workflows/w"] = { to }; rule.runOnUiThread { controller.refreshDetail() } }
        open(gate(7, 1), WorkflowSheet.StepAnswer("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { shows("d1") && controller.state.value.detail != null }
        rule.onAllNodesWithText("Go")[0].press()
        // Another step changed: the proof is read again, and the chosen Go was for the old one.
        answers["/api/workflows/w/proof"] = { """{"digest":"d2"}""" }
        change(gate(8, 1))
        settle { shows("d2") }
        rule.onNodeWithText("d1").assertDoesNotExist()
        rule.onNodeWithText("Another step of this workflow moved on. The proof here is the same. Choose again.").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onAllNodesWithText("Go")[0].press()
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsEnabled()
        // A new round whose proof cannot be read: the old proof goes, and there is no Go.
        answers.remove("/api/workflows/w/proof")
        change(gate(9, 2))
        settle { shows("Retry") }
        rule.onNodeWithText("d2").assertDoesNotExist()
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Read the proof before you say Go.").assertExists()
    }

    /** The gate sheet with proof "d1" on screen and Go picked. Then the server gets [newer] data that the phone did not read. */
    private fun goAfter(newer: (gate: (revision: Int, more: String) -> String) -> Unit) {
        fun gate(revision: Int, more: String) = waiting(""""step":{"kind":"gate"}$more""").replace(""""revision":7""", """"revision":$revision""")
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        answers["/api/workflows/w/steps/t/decide"] = { gate(9, "") }
        open(gate(7, ""), WorkflowSheet.StepAnswer("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { shows("d1") && controller.state.value.detail != null }
        rule.onAllNodesWithText("Go")[0].press()
        newer(::gate)
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsEnabled().press()
    }
    private val changed = "The proof changed after you opened it. Read it again, then choose."

    @Test fun goIsSentWhenTheWorkflowChangedButTheProofIsTheSame() {
        goAfter { gate -> answers["/api/workflows/w"] = { gate(8, "") } }
        settle { sent.isNotEmpty() }
        assertEquals("""{"choice":"go","proof_digest":"d1"}""", sent.single().second)
    }

    @Test fun goIsNotSentWithAProofThatChanged() {
        goAfter { gate ->
            answers["/api/workflows/w"] = { gate(8, ""","work_revision":2""") }
            answers["/api/workflows/w/proof"] = { """{"digest":"d2","warnings":["No evidence."]}""" }
        }
        settle { shows(changed) && shows("d2") }
        rule.onNodeWithText("d1").assertDoesNotExist()
        assertEquals(0, sent.size)
        // No answer is chosen any more, so a second tap sends nothing.
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNodeWithText("Choose an answer.").assertExists()
        // The text stands directly above the new proof.
        assertTrue(rule.onNodeWithText(changed).fetchSemanticsNode().boundsInRoot.top < rule.onNodeWithText("Proof").fetchSemanticsNode().boundsInRoot.top)
        // The person looked at the new proof and chooses again: this Go is for it.
        rule.onNodeWithText("Go").press()
        settle { rule.onAllNodesWithText("Go").fetchSemanticsNodes().size == 2 }
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.isNotEmpty() }
        assertEquals("""{"choice":"go","proof_digest":"d2"}""", sent.single().second)
    }

    /** The code of the proof covers steps that the sheet does not show: the person must not look for a change. */
    @Test fun goSaysThatAnotherStepMovedOnWhenTheShownProofIsTheSame() {
        goAfter { gate ->
            answers["/api/workflows/w"] = { gate(8, "") }
            answers["/api/workflows/w/proof"] = { """{"digest":"d2"}""" }
        }
        settle { shows("Another step of this workflow moved on. The proof here is the same. Choose again.") }
        rule.onNodeWithText(changed).assertDoesNotExist()
        rule.onNodeWithText("Choose an answer.").assertExists()
        assertEquals(0, sent.size)
    }

    @Test fun closeWhileGoReadsTheProofStopsTheGo() {
        val slow = java.util.concurrent.CountDownLatch(1)
        goAfter { gate -> answers["/api/workflows/w"] = { slow.await(); gate(8, "") } }
        settle { shows("Reading the proof again…") }
        rule.onNodeWithText("Close").performScrollTo().assertIsEnabled().press()
        slow.countDown()
        settle { shows("Discard your changes?") }
        repeat(10) { settle { true } }
        assertEquals(0, sent.size)
        rule.onNodeWithText("Discard").press()
        settle { closed.isNotEmpty() }
        assertEquals(0, sent.size)
    }

    /** No-go needs its own tap: the read that Go started sends nothing. */
    @Test fun anotherAnswerWhileGoReadsTheProofStopsTheGo() {
        val slow = java.util.concurrent.CountDownLatch(1)
        goAfter { gate -> answers["/api/workflows/w"] = { slow.await(); gate(8, "") } }
        settle { shows("Reading the proof again…") }
        rule.onNodeWithText("No-go").performScrollTo().press()
        slow.countDown()
        settle { !shows("Reading the proof again…") }
        repeat(10) { settle { true } }
        assertEquals(0, sent.size)
        rule.onNodeWithText("Say No-go").assertExists()
        rule.onNodeWithText(changed).assertDoesNotExist()
    }

    /** An alert can open another project while Go reads: this Go is not for that project or its person. */
    @Test fun anotherProjectWhileGoReadsTheProofStopsTheGo() {
        val slow = java.util.concurrent.CountDownLatch(1)
        goAfter { gate -> answers["/api/workflows/w"] = { slow.await(); gate(8, "") } }
        settle { shows("Reading the proof again…") }
        rule.runOnUiThread {
            controller.bind(StoredContainer(id = "q", displayName = "Q", baseUrl = "http://0.0.0.0:${server.localPort}", humanAgentId = "other"))
        }
        slow.countDown()
        repeat(20) { settle { true } }
        assertEquals(0, sent.size)
        assertEquals(null, controller.state.value.detail)
    }

    /** The work changed and the read of the Go fails one time. Then the sheet reads the new proof by itself. */
    @Test fun aFailedReadDoesNotHideAChangedProof() {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        goAfter { gate ->
            answers["/api/workflows/w"] = { gate(8, "") }
            answers["/api/workflows/w/proof"] = { if (reads.incrementAndGet() == 1) error("no reply") else """{"digest":"d2","warnings":["Payment fails on iOS."]}""" }
        }
        settle { shows("d2") && shows(changed) }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(0, sent.size)
    }

    /** The same with "Retry", also when the person chose another answer and Go again before it. */
    @Test fun retryAfterAFailedReadComparesTheProofToo() {
        goAfter { answers.remove("/api/workflows/w/proof") }
        settle { shows("Retry") }
        rule.onNodeWithText("No-go").performScrollTo().press()
        rule.onAllNodesWithText("Go")[0].performScrollTo().press()
        answers["/api/workflows/w/proof"] = { """{"digest":"d2","warnings":["Payment fails on iOS."]}""" }
        tap("Retry")
        settle { shows("d2") && shows(changed) }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(0, sent.size)
    }

    /** Close stops the Go. The person keeps editing, and the next read brings another proof. */
    @Test fun keepEditingAfterCloseComparesTheProofToo() {
        val slow = java.util.concurrent.CountDownLatch(1)
        lateinit var newer: String
        goAfter { gate ->
            newer = gate(8, "")
            answers["/api/workflows/w"] = { slow.await(); newer }
        }
        settle { shows("Reading the proof again…") }
        rule.onNodeWithText("Close").performScrollTo().press()
        slow.countDown()
        settle { shows("Discard your changes?") }
        rule.onNodeWithText("Keep editing").press()
        answers["/api/workflows/w/proof"] = { """{"digest":"d2","warnings":["Payment fails on iOS."]}""" }
        answers["/api/workflows/w"] = { newer }
        rule.runOnUiThread { controller.refreshDetail() }
        settle { shows("d2") && shows(changed) }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(0, sent.size)
    }

    /** The server refuses the Go, then the page brings a newer workflow with another proof. */
    @Test fun aRefusedGoIsNotKeptForAnotherProof() {
        lateinit var newer: String
        goAfter { gate ->
            newer = gate(8, "")
            answers["/api/workflows/w"] = { gate(7, "") }
            answers.remove("/api/workflows/w/steps/t/decide")
        }
        settle { shows("no answer for /api/workflows/w/steps/t/decide") }
        answers["/api/workflows/w/proof"] = { """{"digest":"d2","warnings":["Payment fails on iOS."]}""" }
        answers["/api/workflows/w"] = { newer }
        rule.runOnUiThread { controller.refreshDetail() }
        settle { shows("d2") && shows(changed) }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
    }

    /** The sheet of the task covers the page, so a refused "Check now" must show on the sheet. */
    @Test fun aRefusedCheckNowSaysSoOnTheSheetAndReadsTheStepAgain() {
        fun watch(status: String) = waiting(""""step":{"kind":"watch"},"watch":{"target":"play"}""").replace(""""status":"ready"""", """"status":"$status"""")
        open(watch("ready"), WorkflowSheet.Task("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { controller.state.value.detail != null && shows("Check now") }
        answers["/api/workflows/w"] = { watch("completed") }
        rule.onNodeWithText("Check now").performScrollTo().press()
        settle { shows("no answer for /api/workflows/w/steps/t/check-now") && !shows("Check now") }
        rule.onNodeWithText("no answer for /api/workflows/w/steps/t/check-now").assertExists()
        rule.onNodeWithText("Check now").assertDoesNotExist()
    }

    @Test fun goIsNotSentWhenTheProofCannotBeReadAgain() {
        goAfter { answers.remove("/api/workflows/w/proof") }
        settle { shows("Retry") }
        rule.onNodeWithText("Read the proof before you say Go.").assertExists()
        rule.onNodeWithText(changed).assertDoesNotExist()
        assertEquals(0, sent.size)
        assertEquals(0, closed.size)
    }

    @Test fun goIsNotSentWhenTheWorkflowCannotBeReadAgain() {
        goAfter { answers.remove("/api/workflows/w") }
        settle { shows("Retry") }
        assertEquals(0, sent.size)
        assertEquals(0, closed.size)
    }

    @Test fun goClosesTheSheetWhenAnotherPersonAnsweredTheGate() {
        goAfter { gate -> answers["/api/workflows/w"] = { gate(8, "").replace(""""status":"ready"""", """"status":"completed"""") } }
        settle { closed.isNotEmpty() }
        assertEquals(listOf<WorkflowSheet?>(null), closed.distinct())
        assertEquals(0, sent.size)
        assertEquals("This step was already answered. Your Go was not sent.", controller.state.value.notice)
    }

    /** Row 491: the person who tapped Go reads who was first, and with which answer. */
    @Test fun aGoThatCameTooLateNamesTheFirstAnswer() {
        goAfter { gate -> answers["/api/workflows/w"] = { gate(8, ""","reported_outcome":{"outcome":"no_go","reporter_id":"bea"}""").replace(""""status":"ready"""", """"status":"completed"""") } }
        settle { closed.isNotEmpty() }
        assertEquals("Bea already answered No-go. Your Go was not sent.", controller.state.value.notice)
        assertEquals(0, sent.size)
    }

    /** The person answered on the web first, so the phone does not tell them their own name. */
    @Test fun aGoAfterTheirOwnAnswerSaysYou() {
        goAfter { gate -> answers["/api/workflows/w"] = { gate(8, ""","reported_outcome":{"outcome":"no_go","reporter_id":"me"}""").replace(""""status":"ready"""", """"status":"completed"""") } }
        settle { closed.isNotEmpty() }
        assertEquals("You already answered No-go. Your Go was not sent.", controller.state.value.notice)
        assertEquals(0, sent.size)
    }

    /** A Go gets no reply, the retry is refused, and the next Go finds the answer of another person. */
    @Test fun aGoAfterALostReplyAndARefusedRetryNamesTheFirstAnswer() {
        val decide = "/api/workflows/w/steps/t/decide"
        lateinit var first: String
        goAfter { gate ->
            first = gate(8, ""","reported_outcome":{"outcome":"no_go","reporter_id":"bea"}""").replace(""""status":"ready"""", """"status":"completed"""")
            broken += decide
        }
        settle { shows("Retry same request") }
        answers.remove(decide)
        broken -= decide
        tap("Retry same request")
        settle { shows("no answer for $decide") }
        assertEquals(0, closed.size)
        answers["/api/workflows/w"] = { first }
        rule.onAllNodesWithText("Go")[1].performScrollTo().assertIsEnabled().press()
        settle { closed.isNotEmpty() }
        assertEquals("Bea already answered No-go. Your Go was not sent.", controller.state.value.notice)
        assertEquals(2, sent.size)
    }

    /** A gate that is open for a No-go with its reason typed; the server has no answer for it, so it refuses. */
    private fun readyToSayNoGo() {
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        open(waiting(""""step":{"kind":"gate"}"""), WorkflowSheet.StepAnswer("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { shows("d1") && controller.state.value.detail != null }
        tap("No-go")
        rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("Not ready")
    }
    private fun answeredBy(reporter: String, outcome: String, step: String = """"step":{"kind":"gate"}""") =
        waiting("""$step,"reported_outcome":{"outcome":"$outcome","reporter_id":"$reporter"}""").replace(""""revision":7""", """"revision":8""").replace(""""status":"ready"""", """"status":"completed"""")

    /** Only a Go reads the workflow first. A late No-go is refused by the server, and then the sheet says who was first. */
    @Test fun aRefusedNoGoNamesTheFirstAnswer() {
        readyToSayNoGo()
        answers["/api/workflows/w"] = { answeredBy("bea", "go") }
        tap("Say No-go")
        settle { closed.isNotEmpty() }
        assertEquals(listOf<WorkflowSheet?>(null), closed.distinct())
        assertEquals("Bea already answered Go.", controller.state.value.notice)
        assertEquals(1, sent.size)
    }

    @Test fun aRefusedRetryOfANoGoNamesTheFirstAnswer() {
        val decide = "/api/workflows/w/steps/t/decide"
        readyToSayNoGo()
        broken += decide
        tap("Say No-go")
        settle { shows("Retry same request") }
        broken -= decide
        answers["/api/workflows/w"] = { answeredBy("bea", "go") }
        tap("Retry same request")
        settle { closed.isNotEmpty() }
        assertEquals("Bea already answered Go.", controller.state.value.notice)
        assertEquals(2, sent.size)
    }

    @Test fun aRefusedAnswerOfAPersonStepNamesTheFirstAnswer() {
        val step = """"step":{"kind":"person"},"outcomes":[{"name":"done"}]"""
        open(waiting(step), WorkflowSheet.StepAnswer("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { controller.state.value.detail != null }
        answers["/api/workflows/w"] = { answeredBy("bea", "done", step) }
        rule.onAllNodesWithText("Done")[1].performScrollTo().assertIsEnabled().press()
        settle { closed.isNotEmpty() }
        assertEquals("Bea already answered Done.", controller.state.value.notice)
    }

    /** Refused for another reason: the step still asks, so the sheet keeps the answer, its reason and the refusal. */
    @Test fun aRefusedNoGoStaysWhileTheStepAsks() {
        readyToSayNoGo()
        answers["/api/workflows/w"] = { waiting(""""step":{"kind":"gate"}""").replace(""""revision":7""", """"revision":8""") }
        tap("Say No-go")
        settle { controller.state.value.detail?.revision == 8 && shows("no answer for /api/workflows/w/steps/t/decide") }
        assertEquals(8, controller.state.value.detail?.revision)
        assertEquals(0, closed.size)
        rule.onNodeWithText("Not ready").assertExists()
        rule.onNodeWithText("no answer for /api/workflows/w/steps/t/decide").assertExists()
        rule.onNodeWithText("Say No-go").performScrollTo().assertIsEnabled()
    }

    // ---- the lines of a task that is held ----

    private fun held(status: String) =
        """{"id":"w","title":"W","revision":7,"tasks":[{"id":"t","title":"Release","status":"$status","blockers":[{"code":"dependency","message":"Waits for Build it."}]}]}"""

    /** Row 498: a finished task is held by nothing. */
    @Test fun anOpenTaskSaysWhatHoldsIt() {
        open(held("not_ready"), WorkflowSheet.Task("t"))
        rule.onNodeWithText("• Waits for Build it.").assertExists()
    }
    @Test fun aFinishedTaskSaysNothingHoldsIt() {
        open(held("completed"), WorkflowSheet.Task("t"))
        rule.onNodeWithText("Release").assertExists()
        rule.onNodeWithText("• Waits for Build it.").assertDoesNotExist()
    }

    @Test fun aGoThatIsSentShowsNoSuchNotice() {
        goAfter { gate -> answers["/api/workflows/w/steps/t/decide"] = { gate(9, "").replace(""""status":"ready"""", """"status":"completed"""") } }
        settle { closed.isNotEmpty() }
        assertEquals(1, sent.size)
        assertEquals(true, controller.state.value.notice.orEmpty().startsWith("Go. "), controller.state.value.notice)
    }

    /** The person chose Go while the first read of a newer proof was still on its way: that proof is compared too. */
    @Test fun aGoChosenWhileANewerProofIsOnItsWayIsCompared() {
        fun gate(revision: Int) = waiting(""""step":{"kind":"gate"}""").replace(""""revision":7""", """"revision":$revision""")
        val slow = java.util.concurrent.CountDownLatch(1)
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        open(gate(7), WorkflowSheet.StepAnswer("t"))
        rule.runOnUiThread { controller.openWorkflow("w") }
        settle { shows("d1") && controller.state.value.detail != null }
        answers["/api/workflows/w/proof"] = { slow.await(); """{"digest":"d2","warnings":["iOS has no QA step in this release."]}""" }
        answers["/api/workflows/w"] = { gate(8) }
        rule.runOnUiThread { controller.refreshDetail() }
        settle { controller.state.value.detail?.revision == 8 }
        rule.onAllNodesWithText("Go")[0].press()
        slow.countDown()
        settle { shows(changed) }
        rule.onNodeWithText(changed).assertExists()
        rule.onNodeWithText("Save").performScrollTo().assertIsNotEnabled()
    }

    @Test fun noGoIsSentWithoutANewRead() {
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        val detail = waiting(""""step":{"kind":"gate"}""")
        answers["/api/workflows/w/steps/t/decide"] = { detail }
        open(detail, WorkflowSheet.StepAnswer("t"))
        settle { shows("d1") }
        tap("No-go")
        rule.onNode(hasSetTextAction() and hasText("Why? (required)")).performScrollTo().performTextInput("Not ready")
        answers.remove("/api/workflows/w/proof")
        answers.remove("/api/workflows/w")
        tap("Say No-go")
        settle { sent.isNotEmpty() }
        assertEquals("""{"choice":"no_go","reason":"Not ready","proof_digest":"d1"}""", sent.single().second)
    }

    @Test fun theProofShowsScreenshotsAndCoverageWhenItHasThem() {
        val detail = waiting(""""step":{"kind":"gate"}""")
        answers["/api/workflows/w/proof"] = { """{"digest":"d1","platforms":[{"platform":"ios","word":"iOS","checked":true,"totals":{"passed":2},"coverage":{"validated":4,"threshold":10,"warn":true},"steps":[{"scope":"full","status":"completed","outcome":"pass","frames":[{"id":"f1","caption":"Login"},{"id":"f2","caption":"Home"}]}]}]}""" }
        open(detail, WorkflowSheet.StepAnswer("t"))
        settle { shows("Screenshots") }
        rule.onNodeWithText("Coverage: 4 validated of 10 wanted").assertExists()
        rule.onNodeWithText("Passed").assertExists()
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("2 of 2", substring = true)).fetchSemanticsNodes().let { assertEquals(1, it.size) }
    }

    @Test fun aGateWithoutProofShowsNoPictures() {
        answers["/api/workflows/w/proof"] = { """{"digest":"d1","platforms":[]}""" }
        open(waiting(""""step":{"kind":"gate"}"""), WorkflowSheet.StepAnswer("t"))
        settle { shows("d1") }
        rule.onNodeWithText("No QA proof for this step.").assertExists()
        rule.onNodeWithText("Screenshots").assertDoesNotExist()
        rule.onAllNodesWithText("Coverage", substring = true).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test fun sendBackNeedsAReasonAndNamesTheStep() {
        answers["/api/workflows/w/proof"] = { """{"digest":"d1"}""" }
        val detail = waiting(""""step":{"kind":"gate"}""")
        answers["/api/workflows/w/steps/t/decide"] = { detail }
        open(detail, WorkflowSheet.StepAnswer("t"))
        settle { shows("d1") }
        rule.onNodeWithText("Save").assertIsNotEnabled() // no answer yet
        tap("Send back")
        rule.onNodeWithText("Build it").assertExists()
        rule.onAllNodesWithText("Send back")[1].performScrollTo().assertIsNotEnabled()
        rule.onNode(hasSetTextAction() and hasText("Why? (required)")).performScrollTo().performTextInput("Login fails")
        rule.onAllNodesWithText("Send back")[1].performScrollTo().assertIsEnabled().press()
        settle { sent.isNotEmpty() }
        assertEquals("""{"choice":"send_back","reason":"Login fails","send_back_to":"b","proof_digest":"d1"}""", sent.last().second)
    }

    @Test fun aPersonStepSendsItsOutcomeAndAWatchItsState() {
        val detail = waiting(""""step":{"kind":"person"},"outcomes":[{"name":"done"}]""")
        answers["/api/workflows/w/steps/t/decide"] = { detail }
        open(detail, WorkflowSheet.StepAnswer("t"))
        rule.onAllNodesWithText("Done")[1].performScrollTo().assertIsEnabled().press() // the only answer is ticked
        settle { sent.isNotEmpty() }
        assertEquals("/api/workflows/w/steps/t/decide" to """{"outcome":"done"}""", sent.last())
    }

    // ---- result review ----

    @Test fun aResultIsNotAcceptedBeforeItsOutcome() {
        val task = """{"id":"t","title":"Review","status":"needs_verification","current_evidence_set_id":"e","outcomes":[{"name":"Passed"}],"available_actions":[{"action":"accept","enabled":true},{"action":"reject","enabled":true}]}"""
        answers["/api/workflows/w/tasks/t/evidence"] = {
            """{"task_id":"t","workflow_id":"w","current_evidence_set_id":"e","sets":[{"evidence_set_id":"e","state":"saved","purpose":"acceptance","items":[]}]}"""
        }
        open("""{"id":"w","title":"W","owner_human_id":"me","semantics_version":2,"capability":{"workflow_human_write":true},"tasks":[$task]}""", WorkflowSheet.ResultReview("t"))
        settle { shows("Use current saved evidence") }
        rule.onNodeWithText("Waiting for the assigned reviewer to report an outcome.").assertDoesNotExist()
        rule.onNodeWithText("Passed").assertExists()
        tap("Accept result — the result counts toward the workflow.")
        tap("Use current saved evidence")
        tap("Review decision")
        settle { shows("Choose this step’s outcome before accepting. Its rule decides what happens next.") }
        rule.onNodeWithText("Accept result").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Choose this step’s outcome before accepting. Its rule decides what happens next.").assertExists()
    }
}

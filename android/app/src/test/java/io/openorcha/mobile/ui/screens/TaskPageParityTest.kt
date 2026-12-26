package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.LinkAnnotation
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The task list and task page wiring of parity step 6, PR 1 (rows 142, 152, 154, 160, 442). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskPageParityTest {
    @get:Rule val rule = createComposeRule()

    /** No server listens here: the page shows what it already has. */
    private val project = StoredContainer("c", "Shop", "http://127.0.0.1:9", humanAgentId = "me")
    private val linked = TaskDto(id = "1a2b3c4d-0000-4000-8000-000000000001", title = "Order the pots", status = "in_progress")
    private val open = TaskDto(id = "9f8e7d6c-0000-4000-8000-000000000002", title = "Plant the ferns", status = "in_progress")
    private val finished = open.copy(id = "9f8e7d6c-0000-4000-8000-000000000003", title = "Price the ferns", status = "needs_verification")
    private val planned = open.copy(id = "9f8e7d6c-0000-4000-8000-000000000004", title = "Water the ferns", planMessage = TaskMessageDto(body = "First 1a2b3c4d, then water."))
    private val opened = mutableListOf<String>()

    private fun snapshot(vararg tasks: TaskDto) = ContainerSnapshot(ContainerDto(id = "c", name = "Shop"), tasks = tasks.toList())

    private fun page(
        task: TaskDto,
        loading: () -> Boolean = { false },
        onRefresh: () -> Unit = {},
        onLoadPage: (() -> List<kotlinx.coroutines.Job>)? = null,
        needs: io.openorcha.mobile.ui.TaskNeeds? = null,
        membership: io.openorcha.mobile.ui.TaskMembership? = null,
    ) = page({ task }, loading, onRefresh, onLoadPage, needs, membership)

    private fun page(
        task: () -> TaskDto,
        loading: () -> Boolean = { false },
        onRefresh: () -> Unit = {},
        onLoadPage: (() -> List<kotlinx.coroutines.Job>)? = null,
        needs: io.openorcha.mobile.ui.TaskNeeds? = null,
        membership: io.openorcha.mobile.ui.TaskMembership? = null,
    ) = rule.setContent {
        OrchaTheme {
            TaskDetailScreen(
                state = OrchaUiState(selectedTask = task(), selectedContainer = project, snapshot = snapshot(task(), linked), loading = loading(), taskNeeds = needs),
                onBack = {}, onRefresh = onRefresh, onOpenThread = {}, onOpenTask = { opened += it }, onPrepareClose = {}, onCancelTask = {},
                onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
                onLoadPage = onLoadPage, membership = membership, taskAuthority = { switches -> switches() },
            )
        }
    }

    /** Taps the task link in the text that holds [substring], as a person would. */
    private fun tapTaskLinkIn(substring: String) {
        val text = rule.onAllNodes(hasText(substring, substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .first { it.text.contains(substring) && it.getLinkAnnotations(0, it.length).isNotEmpty() }
        val link = text.getLinkAnnotations(0, text.length).map { it.item }
            .filterIsInstance<LinkAnnotation.Clickable>().single { it.tag.startsWith("task-") }
        rule.runOnIdle { link.linkInteractionListener!!.onClick(link) }
        rule.waitForIdle()
    }

    private fun spinners() = rule.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    // row 499: "Depends on" comes from the server's close check

    private fun need(id: String, title: String, status: String) = io.openorcha.mobile.data.UpstreamTaskDto(id, title, status)

    @Test fun dependsOnShowsEachTaskAlsoOneThatIsNotLoaded() {
        page(open, needs = io.openorcha.mobile.ui.TaskNeeds(open.id, listOf(need("task-77aa88bb", "Buy the soil", "completed"), need(linked.id, "an old title", "ready"))))
        rule.onNodeWithText("Depends on").assertExists()
        rule.onNodeWithText("Order the pots").assertExists() // the loaded row is newer than the answer
        rule.onNodeWithText("an old title").assertDoesNotExist()
        rule.onNodeWithText("Buy the soil").performClick()
        assertEquals(listOf("task-77aa88bb"), opened)
    }

    /** Before the whole task is read, or when that fails, the page does not say "Unassigned" or "Anyone". */
    @Test fun aTaskThatIsNotReadYetSaysSo() {
        val state = androidx.compose.runtime.mutableStateOf(TaskDto(id = "task-77aa88bb", title = "Buy the soil", status = "completed", partial = true))
        page({ state.value })
        rule.onNodeWithText("Other details not read yet").assertExists()
        listOf("Unassigned", "Anyone", "Properties", "Done when").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        state.value = state.value.copy(partial = false, assignees = listOf("Ada"))
        rule.waitForIdle()
        rule.onNodeWithText("Other details not read yet").assertDoesNotExist()
        rule.onNodeWithText("Properties").assertExists()
    }

    /** A routine copies the task and a new assignee replaces the old one, so both wait for the whole task. */
    @Test fun aTaskThatIsNotReadYetIsNotCopiedOrReassigned() {
        val state = mutableStateOf(open.copy(partial = true))
        page({ state.value })
        rule.onNodeWithContentDescription("More actions").performClick()
        rule.onNodeWithText("Make recurring…").assertIsNotEnabled()
        rule.onNodeWithText("Reassign…").assertIsNotEnabled()
        rule.onNodeWithText("Close task…").assertIsEnabled()
        rule.runOnIdle { state.value = open }
        rule.waitForIdle()
        rule.onNodeWithText("Make recurring…").assertIsEnabled()
        rule.onNodeWithText("Reassign…").assertIsEnabled()
    }

    /** Nobody accepts work before the phone knows its result and its "Done when". */
    @Test fun aTaskThatIsNotReadYetIsNotAccepted() {
        val state = mutableStateOf(finished.copy(partial = true))
        page({ state.value })
        rule.onNodeWithText("Accept").assertDoesNotExist()
        rule.onNodeWithText("No definition of done", substring = true).assertDoesNotExist()
        rule.runOnIdle { state.value = finished }
        rule.waitForIdle()
        rule.onNodeWithText("Accept").assertExists()
    }

    /** The run switches show what the task says, so they wait for the whole task too. */
    @Test fun aTaskThatIsNotReadYetHasNoRunSwitches() {
        val state = mutableStateOf(open.copy(autonomy = "on", partial = true))
        page({ state.value })
        rule.onNodeWithText("Autonomy").assertDoesNotExist()
        rule.runOnIdle { state.value = open.copy(autonomy = "on") }
        rule.waitForIdle()
        rule.onNodeWithText("Autonomy").assertExists()
    }

    // row 498: a finished task of a workflow is held by nothing

    private fun memberPage(status: String) = page(
        open.copy(status = status),
        membership = io.openorcha.mobile.ui.TaskMembership.Member(
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(
                """{"id":"w","title":"Release","tasks":[{"id":"${open.id}","title":"Plant the ferns","status":"$status","blockers":[{"code":"dependency","message":"Waits for the soil."}]}]}""",
            ),
        ),
    )
    @Test fun aHeldTaskOfAWorkflowSaysWhatHoldsIt() {
        memberPage("not_ready")
        rule.onNodeWithText("• Waits for the soil.").assertExists()
    }
    @Test fun aFinishedTaskOfAWorkflowSaysNothingHoldsIt() {
        memberPage("completed")
        rule.onNodeWithText("Not accepted yet").assertExists()
        rule.onNodeWithText("• Waits for the soil.").assertDoesNotExist()
    }

    @Test fun noDependencyAndAnAnswerForAnotherTaskShowNoSection() {
        page(open, needs = io.openorcha.mobile.ui.TaskNeeds(finished.id, listOf(need(linked.id, "Order the pots", "ready"))))
        rule.onNodeWithText("Depends on").assertDoesNotExist()
    }

    // row 142: the trailing swipe, also as a TalkBack action

    private fun rowAction(title: String, label: String) = rule.onNode(
        SemanticsMatcher("has the custom action $label") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true
        } and hasAnyDescendant(hasText(title)),
    ).fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }

    @Test fun aTaskToVerifyHasVerifyAndAWaitingPlanHasReviewPlan() {
        rule.setContent {
            OrchaTheme {
                TasksTab(
                    tasks = listOf(finished, planned), agents = emptyList(), onOpenTask = {}, container = project,
                    onPlanSheet = { opened += "plan ${it.id}" }, onVerifySheet = { opened += "verify ${it.id}" },
                )
            }
        }
        val verify = rowAction(finished.title, "Verify")
        rule.runOnIdle { verify.action() }
        val plan = rowAction(planned.title, "Review plan")
        rule.runOnIdle { plan.action() }
        assertEquals(listOf("verify ${finished.id}", "plan ${planned.id}"), opened)
    }

    // row 154: a task id in the description opens that task

    @Test fun aTaskIdInTheDescriptionIsALink() {
        page(open.copy(description = "Wait for 1a2b3c4d first."))
        tapTaskLinkIn("Wait for")
        assertEquals(listOf(linked.id), opened)
    }

    // row 442: the Result preview shows no raw Markdown marks

    @Test fun theResultPreviewHasNoPipesAndNoHeadingMarks() {
        page(finished.copy(result = "## Ferns priced\n| Plant | Price |\n|-|-|\n| Fern | 4 |"))
        val shown = rule.onAllNodes(hasText("Ferns priced", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        assertTrue(shown.toString(), shown.isNotEmpty())
        shown.forEach {
            assertTrue(it, it.contains("Plant · Price") && it.contains("Fern · 4"))
            assertFalse(it, it.contains("|") || it.contains("##"))
        }
    }

    // row 160: a task id in the plan closes the sheet, then opens the task

    @Test fun aPlanLinkClosesTheSheetThenOpensTheTask() {
        page(planned)
        rule.onNodeWithText("Review plan").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Plan approval").assertExists()
        tapTaskLinkIn("then water")
        rule.onNodeWithText("Plan approval").assertDoesNotExist()
        assertEquals(listOf(linked.id), opened)
    }

    // the task page keeps its place when the activity is rebuilt (rotation, theme, text size)

    @Config(qualifiers = "w400dp-h800dp")
    @Test fun thePageKeepsItsPlaceWhenRebuilt() {
        val long = open.copy(description = (1..80).joinToString("\n\n") { "Paragraph $it of a long description." })
        val tester = StateRestorationTester(rule)
        tester.setContent {
            OrchaTheme {
                TaskDetailScreen(
                    state = OrchaUiState(selectedTask = long, selectedContainer = project),
                    onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
                    onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
                )
            }
        }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
        rule.waitForIdle()
        fun firstParagraphY() = rule.onNodeWithText("Paragraph 1 of a long description.").fetchSemanticsNode().positionInRoot.y
        val before = firstParagraphY()
        assertTrue("scrolled: $before", before < 0f)
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        val after = firstParagraphY()
        // The page stays far down (an unsaved list goes back to the top, about +168 px here).
        // The place can move by a line or so (about 114 px here, also on main).
        assertTrue("before=$before after=$after", after < before / 2)
    }

    // row 152: the pull spinner shows only for a pull

    @Test fun aLoadWithoutAPullShowsNoSpinner() {
        page(open, loading = { true })
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0, spinners())
    }

    @Test fun aPullShowsTheSpinnerUntilTheLoadEnds() {
        var loading by mutableStateOf(false)
        var pulls = 0
        page(open, loading = { loading }, onRefresh = { pulls++; loading = true })
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 600) }
        rule.waitForIdle()
        assertEquals(1, pulls)
        assertEquals(1, spinners())
        loading = false
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0, spinners())
    }

    @Test fun aPullShowsTheSpinnerUntilTheLastLoadEnds() {
        // The project load is slow, the thread load is fast; the spinner waits for both (iPhone).
        val project = kotlinx.coroutines.CompletableDeferred<Unit>()
        val thread = kotlinx.coroutines.CompletableDeferred<Unit>()
        var pulls = 0
        page(open, onLoadPage = { pulls++; listOf(project, thread) })
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 600) }
        rule.waitForIdle()
        assertEquals(1, pulls)
        assertEquals(1, spinners())
        thread.complete(Unit)
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("the project load still runs", 1, spinners())
        project.complete(Unit)
        rule.waitUntil(5_000) { spinners() == 0 }
    }
}

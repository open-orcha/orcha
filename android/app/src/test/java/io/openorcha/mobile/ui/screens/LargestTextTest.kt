package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.UpstreamTaskDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.TaskNeeds
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LRow
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Row 486: at the largest text size (2.0) the texts of these places wrap and are not cut. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LargestTextTest {
    @get:Rule val rule = createComposeRule()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun show(scale: Float, content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { OrchaTheme { Column { content() } } }
    }

    /** The texts on screen that are cut. */
    private fun cut(): List<String> =
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().filter { node ->
            val found = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(found)
            found.any { r -> (0 until r.lineCount).any(r::isLineEllipsized) }
        }.map { it.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString() }

    private fun texts(): String = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        .fetchSemanticsNodes().joinToString("|") { it.config[SemanticsProperties.Text].joinToString() }

    private val rows: @Composable () -> Unit = {
        LCard {
            LRow("Auto-wake", subtitle = "Clock-driven wakes while idle", onClick = {}, trailing = { LTag("Every 30 minutes") })
            LRow("Wake daemon", subtitle = "Managed from the laptop", trailing = { LTag("On", dot = true) })
            LRow("Can I use the blue paint for the front door of the shop?", subtitle = "Rosa → you", onClick = {}, trailing = { LTag("Request", dot = true) })
        }
        UpdateHeader("Release Engineer", "Count the stock of the shop and order the pots", "12 min ago")
    }

    @Test fun rowsWrap() {
        show(2f, rows)
        assertEquals(emptyList<String>(), cut())
    }

    @Test fun theProjectNameIsWhole() {
        show(2f) {
            WorkspaceTopBar(
                "The paint shop of Rosa", emptyList(), "p", "polling", showExecution = true, running = true, showCreate = true,
                onBack = {}, onSwitchProject = null, onAllProjects = {}, onControls = {}, onCreateTask = {}, onSettings = {}, onDisconnect = {},
            )
        }
        assertTrue(texts(), "The paint shop of Rosa" in texts())
        assertEquals(emptyList<String>(), cut())
    }

    private fun card(): WorkflowDetailDto = json.decodeFromString(
        """{"id":"w","title":"Release","goal":"Ship it","status":"active","completion":{"blockers":[{"code":"x","message":"Every required task must be accepted before the workflow can finish."}]},"progress":{"accepted":1,"total":3}}""",
    )

    @Test fun theWarningOfAWorkflowCardIsWhole() {
        show(2f) { WorkflowCard(card(), "Rosa") {} }
        assertTrue(texts(), "Every required task must be accepted" in texts())
        assertEquals(emptyList<String>(), cut())
    }

    /** Below the large text size too: the tag does not scroll, so a cut warning cannot be read at all. */
    private fun warningsAreWhole(vararg scales: Float) {
        val warnings = listOf("Every required task must have its current work accepted.", "Decide what happens next for the waiting loop or outcome.")
        var scale by mutableStateOf(1f)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                OrchaTheme {
                    Column {
                        warnings.forEach { w ->
                            WorkflowCard(json.decodeFromString("""{"id":"w","title":"Release","status":"active","completion":{"blockers":[{"code":"x","message":"$w"}]}}"""), "Rosa") {}
                        }
                    }
                }
            }
        }
        for (s in scales) {
            rule.runOnIdle { scale = s }
            rule.waitForIdle()
            warnings.forEach { assertTrue(texts(), it in texts()) }
            assertEquals("text size $s", emptyList<String>(), cut())
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w360dp-h800dp") fun theWarningIsWholeOnASmallPhone() = warningsAreWhole(1f, 1.15f, 1.3f)
    @Test fun theWarningIsWholeBelowTheLargeTextSize() = warningsAreWhole(1f, 1.15f, 1.3f)

    private fun agentPage(scale: Float, agent: AgentDto) {
        show(scale) {
            AgentDetailScreen(
                state = OrchaUiState(selectedContainer = StoredContainer("p", "Shop", "http://127.0.0.1:1"), selectedAgent = agent),
                onBack = {}, onRefresh = {}, onConversation = {}, onModel = {}, onAutoWake = {}, onRetire = {}, onRename = {},
                onOpenTask = {}, onOpenRun = {}, onOpenRequests = {},
            )
        }
    }

    private val ada = AgentDto("a1", "Ada the painter of the front door", role = "Paints", model = "claude-opus-5-5", lastActive = "2026-01-02T03:04:05+00:00")
    private fun inHead(text: String) = rule.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("agent-head")), useUnmergedTree = true)
    private fun head() = rule.onNodeWithTag("agent-head").getBoundsInRoot()

    /** Row 501: name, role, status, model and last active time are in one card. */
    @Test fun theHeadOfAnAgentIsOneCard() {
        agentPage(1f, ada)
        listOf("Ada the painter", "Paints", "Active ").forEach { assertEquals(it, 1, inHead(it).fetchSemanticsNodes().size) }
        assertEquals(1, rule.onAllNodesWithTag("agent-head").fetchSemanticsNodes().size)
        val gap = inHead("Active ")[0].getBoundsInRoot().top - inHead("Paints")[0].getBoundsInRoot().bottom
        assertTrue("$gap", gap.value in 14f..32f)
    }

    /** No model and no time: only the first part, with no space under it. */
    @Test fun aPersonHasOnlyTheFirstPart() {
        agentPage(1f, AgentDto("h1", "Rosa", role = "Owner", kind = "human"))
        assertEquals(0, inHead("Active ").fetchSemanticsNodes().size)
        val first = maxOf(44f, (inHead("Owner")[0].getBoundsInRoot().bottom - inHead("Rosa")[0].getBoundsInRoot().top).value)
        assertEquals(first + 32f, (head().bottom - head().top).value, 2f)
    }

    @Test fun theHeadOfAnAgentIsWholeAtTheLargestSize() {
        agentPage(2f, ada)
        val inside = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and hasAnyAncestor(hasTestTag("agent-head")), useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString() }
        assertTrue("$inside", inside.any { it.startsWith("Active ") })
        assertEquals(emptyList<String>(), cut().filter { it in inside })
    }

    private val need = UpstreamTaskDto("task-77aa88bb", "Order forty clay pots, ten bags of soil and the blue paint for the front door of the shop", "completed")

    private fun taskPage(scale: Float) = show(scale) {
        TaskDetailScreen(
            state = OrchaUiState(selectedTask = TaskDto("t", "Plant", status = "in_progress"), selectedContainer = StoredContainer("p", "Shop", "http://127.0.0.1:1"), taskNeeds = TaskNeeds("t", listOf(need))),
            onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
            onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
        )
    }
    private fun title() = rule.onNodeWithText(need.title, useUnmergedTree = true).getBoundsInRoot()
    private fun shortId() = rule.onNodeWithText("77aa88", useUnmergedTree = true).getBoundsInRoot()

    /** Row 499: the title of a "Depends on" task wraps and the id goes under it. */
    @Test fun aLongTitleOfDependsOnIsWhole() {
        taskPage(2f)
        assertEquals(emptyList<String>(), cut().filter { it == need.title })
        assertTrue("${shortId()} ${title()}", shortId().top >= title().bottom && shortId().left == title().left)
    }

    @Test fun atTheUsualSizeTheIdOfDependsOnStaysBesideTheTitle() {
        taskPage(1f)
        assertEquals(listOf(need.title), cut().filter { it == need.title })
        assertTrue("${shortId()} ${title()}", shortId().left >= title().right)
    }

    /** Row 496: with an error on the page the log keeps its space, and the tags of the run are whole. */
    @Test @Config(sdk = [34], qualifiers = "w411dp-h800dp") fun theLogOfARunKeepsItsSpace() {
        show(2f) {
            RunDetailScreen(
                OrchaUiState(
                    selectedRun = RunDto("run123", agentAlias = "Ada", status = "exited", wakeKind = "ephemeral", runtime = "claude"), loading = true,
                    error = "The server did not answer. Check that the laptop is on and on the same network, then try again.",
                ),
                onBack = {}, onRefresh = {}, onStop = {},
            )
        }
        assertEquals(emptyList<String>(), cut().filter { it == "ephemeral" })
        val log = rule.onNodeWithTag("run-log").getBoundsInRoot()
        assertTrue("${log.bottom - log.top}", (log.bottom - log.top).value > 300f)
        rule.onNodeWithText("The server did not answer", substring = true).assertIsDisplayed()
    }
}

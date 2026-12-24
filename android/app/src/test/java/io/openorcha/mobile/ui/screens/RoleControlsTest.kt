package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.AgentBudgetDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.InboxApi
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.ui.AgentSliceStore
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Settings and agent controls for an owner, a member, a member with a permission, a viewer and a non-member. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class RoleControlsTest {
    /** This dispatcher keeps a server answer for the test thread; the default one would change the page on the network thread. */
    @get:Rule val rule = createComposeRule(StandardTestDispatcher())

    private val owner = acting("owner")
    private val member = acting("member")
    private val agentsMember = acting("member", Grant.MANAGE_AGENTS)
    private val autonomyMember = acting("member", Grant.MANAGE_AUTONOMY)
    private val viewer = acting("viewer", Grant.MANAGE_AGENTS, Grant.MANAGE_AUTONOMY)
    private val nonMember = Access(trusted = true)
    private val viewerReason = "Your role in this project is viewer — it's read-only."
    private val memberReason = "Your GitHub account isn't a member of this project — ask an owner for an invite."

    private fun acting(role: String, vararg grants: String) = Access(ActingIdentityDto("me", "me", role, grants.toList()), trusted = true)

    /** A small local server: an answer per path end, else 403. */
    private val answers = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("::1")).also { socket ->
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { socket.accept() }.getOrNull() ?: break
                call.use {
                    val reader = it.getInputStream().bufferedReader()
                    val path = reader.readLine()?.split(" ")?.getOrNull(1)?.substringBefore("?").orEmpty()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    val body = answers.entries.firstOrNull { a -> path.endsWith(a.key) }?.value
                    val bytes = (body ?: "{}").toByteArray()
                    val head = "HTTP/1.1 ${if (body == null) "403 Forbidden" else "200 OK"}\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
                }
            }
        }
    }
    /** The app refuses "localhost" and "127.0.0.1" (on a phone they are the phone), so this is the long form. */
    private val base = "http://[0:0:0:0:0:0:0:1]:${server.localPort}"
    private val project = StoredContainer("c", "House", base, humanAgentId = "me")
    /** The first call builds the client, which is slow: do it before the test clock runs. */
    @Before fun warmUp() = runBlocking {
        runCatching { InboxApi.routines(base, "warm") }
        runCatching { ProjectApi.limits(base, "warm") }
        Unit
    }
    @After fun tearDown() = server.close()

    private fun show(access: Access, content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalAccess provides access) { OrchaTheme { content() } }
    }
    /** The load has a time limit on the test clock, so that clock goes slower than the real one here. */
    private fun waitFor(text: String) {
        val end = System.nanoTime() + 15_000_000_000
        while (rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()) {
            check(System.nanoTime() < end) { "Not on the screen: $text" }
            Thread.sleep(40)
            rule.mainClock.advanceTimeByFrame()
        }
    }

    // rows 43 and 79: the agent wakes switch

    private var wakes: Boolean? = null
    private fun wakesSheet(access: Access) = show(access) {
        ContainerControlsSheet(
            wakesEnabled = true, containerActive = true, canAct = true, busy = false,
            denial = LocalAccess.current.manageDenialReason(Grant.MANAGE_AUTONOMY, "Changing agent wakes"),
            onDismiss = {}, onSetWakes = { wakes = it },
        )
    }

    @Test fun aMemberCannotPauseTheWakesAndReadsWhy() {
        wakesSheet(member)
        rule.onNodeWithText("Changing agent wakes needs the owner role or the 'manage autonomy' permission.").assertExists()
        rule.onNodeWithText("Paused").assertIsNotEnabled().performClick()
        rule.onNodeWithText("Pause all agent wakes?").assertDoesNotExist()
        assertEquals(null, wakes)
    }

    @Test fun aMemberWithThePermissionPausesTheWakes() {
        wakesSheet(autonomyMember)
        rule.onNodeWithText("Changing agent wakes needs", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Paused").assertIsEnabled().performClick()
        rule.onNodeWithText("Pause all wakes").performClick()
        assertEquals(false, wakes)
    }

    @Test fun aViewerReadsTheViewerReasonOnTheWakes() {
        wakesSheet(viewer)
        rule.onNodeWithText(viewerReason).assertExists()
        rule.onNodeWithText("Paused").assertIsNotEnabled()
    }

    // row 275: model, auto-wake, rename, retire · row 287: the budget override

    private fun agentPage(access: Access) {
        val paused = AgentBudgetDto(paused = true, blockedBy = "agent", state = "exceeded", period = "2026-12")
        AgentSliceStore.put("a1", paused)
        show(access) {
            AgentDetailScreen(
                state = OrchaUiState(selectedContainer = project, selectedAgent = AgentDto(id = "a1", alias = "Ada", kind = "ai", model = "claude-opus-5-5")),
                onBack = {}, onRefresh = {}, onConversation = {}, onModel = {}, onAutoWake = {}, onRetire = {}, onRename = {},
                onOpenTask = {}, onOpenRun = {}, onOpenRequests = {},
            )
        }
    }
    private fun menu(rename: Boolean) {
        rule.onNodeWithContentDescription("More actions").performClick()
        rule.onNodeWithText("Refresh").assertExists()
        assertEquals(if (rename) 1 else 0, rule.onAllNodesWithText("Rename").fetchSemanticsNodes().size)
        assertEquals(if (rename) 1 else 0, rule.onAllNodesWithText("Retire agent…").fetchSemanticsNodes().size)
    }

    @Test fun aMemberReadsTheAgentControlsAndCannotUseThem() {
        agentPage(member)
        rule.onNodeWithText("Needs the 'manage agents' permission").assertHasNoClickAction()
        rule.onNodeWithText("Needs the 'manage autonomy' permission").assertHasNoClickAction()
        rule.onNodeWithText("Paused for new runs", substring = true).assertExists()
        rule.onNodeWithText("Grant override").assertDoesNotExist()
        rule.onNodeWithText("Set budget").assertDoesNotExist()
        menu(rename = false)
    }

    @Test @Config(qualifiers = "w320dp-h2400dp")
    fun theReasonOfALockedRowIsNeverCutOff() {
        agentPage(member)
        listOf("Needs the 'manage agents' permission", "Needs the 'manage autonomy' permission").forEach { reason ->
            val lines = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(reason).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
            assertFalse(reason, lines.single().hasVisualOverflow)
        }
        rule.onNodeWithText("Show more").assertDoesNotExist()
    }

    @Test fun manageAgentsOpensModelRenameAndRetireOnly() {
        agentPage(agentsMember)
        rule.onNodeWithText("Applies at the next wake").assertHasClickAction()
        rule.onNodeWithText("Needs the 'manage autonomy' permission").assertHasNoClickAction()
        rule.onNodeWithText("Grant override").assertDoesNotExist()
        menu(rename = true)
    }

    @Test fun manageAutonomyOpensAutoWakeAndTheOverrideOnly() {
        agentPage(autonomyMember)
        rule.onNodeWithText("Needs the 'manage agents' permission").assertHasNoClickAction()
        rule.onNodeWithText("Clock-driven wakes while idle").assertHasClickAction()
        rule.onNodeWithText("Grant override").assertExists()
        menu(rename = false)
    }

    @Test fun anOwnerUsesEveryAgentControl() {
        agentPage(owner)
        rule.onNodeWithText("Applies at the next wake").assertHasClickAction()
        rule.onNodeWithText("Clock-driven wakes while idle").assertHasClickAction()
        rule.onNodeWithText("Grant override").assertExists()
        menu(rename = true)
    }

    @Test fun withoutSignInAViewerStillCannotGrantTheOverride() {
        agentPage(Access(pairedRole = "viewer"))
        rule.onNodeWithText("Applies at the next wake").assertHasClickAction()
        rule.onNodeWithText("Grant override").assertDoesNotExist()
    }

    // row 233: routines

    private val routine = """{"routines":[{"id":"r1","title":"Water the plants","schedule_text":"Every day at 08:00"}],"scheduler":{"last_tick_at":null}}"""
    private fun routines(access: Access, body: String = routine) {
        answers["/routines"] = body
        show(access) { InboxRoutinesScreen(project, onBack = {}) }
    }

    @Test fun withoutThePermissionThereIsNoNewRoutineAndNoEdit() {
        routines(autonomyMember)
        waitFor("Water the plants")
        rule.onNodeWithText("New routine").assertDoesNotExist()
        rule.onNodeWithText("Water the plants").performClick()
        rule.onNodeWithText("Run now").assertExists()
        rule.onNodeWithText("Edit").assertDoesNotExist()
    }

    @Test fun manageAgentsCreatesAndEditsRoutines() {
        routines(agentsMember)
        waitFor("Water the plants")
        rule.onNodeWithText("New routine").assertExists()
        rule.onNodeWithText("Water the plants").performClick()
        rule.onNodeWithText("Edit").assertExists()
    }

    @Test fun anEmptyRoutineListOffersNothingToAViewer() {
        routines(viewer, """{"routines":[],"scheduler":{"last_tick_at":null}}""")
        waitFor("No routines yet")
        rule.onNodeWithText("New routine").assertDoesNotExist()
    }

    // row 138: the agent limit has its own permission

    private fun budgets(access: Access) {
        answers["/limits"] = """{"max_auto_agents":12,"auto_agents_in_use":3}"""
        answers["/budgets"] = """{"period":"2026-12"}"""
        show(access) { ProjectBudgetsScreen(project, worktrees = false, onBack = {}) }
        waitFor("3 of 12 AI agents in use")
        waitFor("This month")
        rule.onNodeWithText("Agent limit").assertExists() // once, also when the budget answer comes later
    }
    private val limitReason = "Changing the agent limit needs the owner role or the 'manage agents' permission."
    private val budgetReason = "Changing the project budget needs the owner role or the 'manage autonomy' permission."

    @Test fun manageAgentsChangesTheLimitButNotTheBudget() {
        budgets(agentsMember)
        rule.onNodeWithText("Save limit").assertExists()
        rule.onNodeWithText(limitReason).assertDoesNotExist()
        rule.onNodeWithText("Save budget").assertDoesNotExist()
        rule.onNodeWithText(budgetReason).assertExists()
    }

    @Test fun manageAutonomyChangesTheBudgetButNotTheLimit() {
        budgets(autonomyMember)
        rule.onNodeWithText("Save budget").assertExists()
        rule.onNodeWithText("Save limit").assertDoesNotExist()
        rule.onNodeWithText(limitReason).assertExists()
    }

    @Test fun aNonMemberChangesNeitherAndReadsWhy() {
        budgets(nonMember)
        rule.onNodeWithText("Save limit").assertDoesNotExist()
        rule.onNodeWithText("Save budget").assertDoesNotExist()
        assertEquals(2, rule.onAllNodesWithText(memberReason).fetchSemanticsNodes().size)
    }
}

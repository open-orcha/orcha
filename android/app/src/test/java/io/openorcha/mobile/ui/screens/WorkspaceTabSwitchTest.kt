package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tap on a bottom tab shows that tab's content, and only that, whichever tab was open before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkspaceTabSwitchTest {
    @get:Rule val rule = createComposeRule()

    /** A text that only the content of this tab shows (the bar, with its labels, shows on every tab). */
    private val contentOf = mapOf(
        WorkspaceTab.Home to "Active work",
        WorkspaceTab.Workflows to "Search tasks",
        WorkspaceTab.Requests to "No requests yet",
        WorkspaceTab.Agents to "Roster",
        WorkspaceTab.Search to "Search this workspace",
    )

    private fun project(id: String, tab: WorkspaceTab, agent: String = "Sample agent") = OrchaUiState(
        selectedContainer = StoredContainer(id, "Sample project", "https://example.invalid"),
        snapshot = ContainerSnapshot(
            ContainerDto(id, "Sample project", status = "active"),
            agents = listOf(AgentDto("$id-agent", agent)),
        ),
        selectedTab = tab,
    )

    private var state by mutableStateOf(project("sample-project", WorkspaceTab.Home))

    private fun showWorkspace() = rule.setContent {
        OrchaTheme {
            WorkspaceScreen(state, {}, {}, {}, {}, { state = state.copy(selectedTab = it) },
                {}, {}, {}, {}, { _, _, _, _ -> }, { _, _, _, _ -> }, {})
        }
    }

    private fun shownTabs() = contentOf.filterValues { rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }.keys.toList()

    @Test fun everyTabOpensFromEveryOtherTab() {
        showWorkspace()
        val wrong = mutableListOf<String>()
        fun tap(tab: WorkspaceTab, from: WorkspaceTab) {
            rule.onNodeWithText(tab.name).performClick()
            rule.waitForIdle()
            assertEquals("the tap reaches the bar", tab, state.selectedTab)
            if (shownTabs() != listOf(tab)) wrong += "$from to $tab shows ${shownTabs()}"
        }
        assertEquals(listOf(WorkspaceTab.Home), shownTabs())
        for (from in WorkspaceTab.entries) for (to in WorkspaceTab.entries) if (from != to) {
            if (state.selectedTab != from) tap(from, state.selectedTab)
            tap(to, from)
        }
        assertEquals("taps that did not open their tab", emptyList<String>(), wrong)
    }

    @Test fun anotherProjectShowsItsOwnContentOnTheOpenTab() {
        state = project("first-project", WorkspaceTab.Agents, agent = "First agent")
        showWorkspace()
        rule.onNodeWithContentDescription("First agent", substring = true).assertExists()
        rule.runOnIdle { state = project("second-project", WorkspaceTab.Agents, agent = "Second agent") }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Second agent", substring = true).assertExists()
        rule.onNodeWithContentDescription("First agent", substring = true).assertDoesNotExist()
    }
}

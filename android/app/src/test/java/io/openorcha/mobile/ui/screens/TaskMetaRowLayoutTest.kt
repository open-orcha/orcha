package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Row 449: the task page line "status · priority · assignee" never cuts an item (iPhone ViewThatFits). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaskMetaRowLayoutTest {
    @get:Rule val rule = createComposeRule()

    private val project = StoredContainer("c", "Shop", "http://127.0.0.1:9", humanAgentId = "me")
    private val longName = "Alexandra-Montgomery"

    private fun page(assignee: String, fontScale: Float) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            OrchaTheme {
                TaskDetailScreen(
                    state = OrchaUiState(
                        selectedTask = TaskDto(id = "t1", title = "Write the shipping email", status = "needs_verification", assignees = listOf(assignee)),
                        selectedContainer = project,
                    ),
                    onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
                    onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
                )
            }
        }
    }

    // The header comes first in the page, before the Properties rows that repeat these words.
    private fun bounds(text: String) = rule.onAllNodesWithText(text).onFirst().fetchSemanticsNode().boundsInRoot

    @Test fun atNormalTextTheItemsShareOneLine() {
        page("Ada", 1f)
        val status = bounds("Needs verification")
        val priority = bounds("No priority")
        val person = bounds("Ada")
        assertTrue("priority on the status line", priority.top < status.bottom)
        assertTrue("assignee on the status line", person.top < status.bottom && person.left > priority.right)
    }

    @Test fun atLargeTextEachItemTakesItsOwnLineAndKeepsItsWords() {
        page(longName, 2f)
        val status = bounds("Needs verification")
        val priority = bounds("No priority")
        val person = bounds(longName)
        assertTrue("priority under the status", priority.top >= status.bottom)
        assertTrue("assignee under the priority", person.top >= priority.bottom)
        // Before the fix the priority was cut to "No" and the name had no room at all.
        val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue("name keeps its room", person.width > width / 3)
        assertTrue("priority keeps its words", priority.width > status.width / 3)
    }
}

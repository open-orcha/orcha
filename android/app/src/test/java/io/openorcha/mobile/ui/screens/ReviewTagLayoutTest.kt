package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Row 158: the "Review: name" tag on the verification card, at normal and at large text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewTagLayoutTest {
    @get:Rule val rule = createComposeRule()

    private val member = Access(ActingIdentityDto("me", "me", "member", emptyList()), trusted = true)
    private val project = StoredContainer("c", "Shop", "http://127.0.0.1:9", humanAgentId = "me")
    private val snapshot = ContainerSnapshot(
        container = ContainerDto(id = "c", name = "Shop"),
        agents = listOf(AgentDto(id = "me", alias = "Kedar", kind = "human"), AgentDto(id = "dana", alias = "Dana", kind = "human")),
    )
    private val task = TaskDto(
        id = "t1", title = "Write the shipping email", status = "needs_verification",
        result = "The email is ready.", reviewerAgentId = "dana",
    )

    private fun page(fontScale: Float) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalAccess provides member) {
            OrchaTheme {
                TaskDetailScreen(
                    state = OrchaUiState(selectedTask = task, selectedContainer = project, snapshot = snapshot),
                    onBack = {}, onRefresh = {}, onOpenThread = {}, onOpenTask = {}, onPrepareClose = {}, onCancelTask = {},
                    onVerify = { _, _, _ -> }, onDecidePlan = { _, _, _ -> }, onOpenRun = {},
                )
            }
        }
    }

    private fun bounds(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    @Test fun theTagSitsOnTheTitleLineAtNormalText() {
        page(1f)
        val title = bounds("Awaiting your verification")
        val tag = bounds("Review: Dana")
        assertTrue("tag on the title line", tag.top < title.bottom && tag.left > title.right)
        assertTrue("title on one line", title.height < tag.height * 3)
    }

    @Test fun atLargeTextTheTagMovesBelowAndTheTitleKeepsItsWords() {
        page(2f)
        val title = bounds("Awaiting your verification")
        val tag = bounds("Review: Dana")
        assertTrue("tag below the title", tag.top >= title.bottom)
        // Before the fix the title was squeezed to one or two letters a line (7 lines); now its words stay whole.
        assertTrue("title keeps its width", title.width > rule.onRoot().fetchSemanticsNode().boundsInRoot.width / 2)
    }
}

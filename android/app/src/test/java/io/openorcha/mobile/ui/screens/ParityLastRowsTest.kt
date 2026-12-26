package io.openorcha.mobile.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import io.openorcha.mobile.SmallServer
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.RunChangedFileDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.getRunChangeRaw
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rows that the final comparison of the parity table found: 412, 456 and 262 (256 is in GitHubHubRaceTest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ParityLastRowsTest {
    // Page work runs on the main thread, as on a phone. The default rule lets a decoded image write its state from another thread.
    @get:Rule val rule = createComposeRule(StandardTestDispatcher())

    // row 412: the buttons of the plan sheet

    /** The sheet is its own window and reads the text size of the phone, not the one of the page. */
    private fun planSheet(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        rule.setContent {
            OrchaTheme {
                PlanApprovalSheet(TaskDto(id = "t1", title = "Paint the door"), busy = false, onDismiss = {}) { _, _ -> }
            }
        }
    }

    private fun bounds(button: String): DpRect = rule.onNodeWithText(button).getUnclippedBoundsInRoot()

    /** Every line of the label ends at a space or at its end, and nothing is cut. */
    private fun assertWholeWords(button: String) {
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(button, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        val layout = out.single()
        assertEquals(RuntimeEnvironment.getFontScale(), layout.layoutInput.density.fontScale)
        for (line in 0 until layout.lineCount) {
            assertTrue(!layout.isLineEllipsized(line), "$button is cut")
            val end = layout.getLineEnd(line)
            assertTrue(end == button.length || button[end - 1] == ' ', "$button breaks inside a word at $end")
        }
    }

    @Test fun atTheLargestTextThePlanButtonsAreWholeAndUnderEachOther() {
        planSheet(2f)
        listOf("Request changes…", "Approve plan").forEach(::assertWholeWords)
        assertTrue(bounds("Approve plan").top >= bounds("Request changes…").bottom)
        rule.onNodeWithText("Request changes…").performScrollTo().performClick()
        listOf("Cancel", "Send back with changes").forEach(::assertWholeWords)
        assertTrue(bounds("Send back with changes").top >= bounds("Cancel").bottom)
    }

    @Test fun atTheUsualTextThePlanButtonsStayInOneRow() {
        planSheet(1f)
        assertEquals(bounds("Request changes…").top, bounds("Approve plan").top)
        rule.onNodeWithText("Request changes…").performClick()
        assertEquals(bounds("Cancel").top, bounds("Send back with changes").top)
    }

    /** A larger display size makes a usual phone this narrow. The buttons then do not fit beside each other long before text size 2.0. */
    @Test @Config(qualifiers = "w320dp-h640dp") fun onANarrowScreenThePlanButtonsAreWholeToo() {
        planSheet(1.3f)
        listOf("Request changes…", "Approve plan").forEach(::assertWholeWords)
        rule.onNodeWithText("Request changes…").performScrollTo().performClick()
        listOf("Cancel", "Send back with changes").forEach(::assertWholeWords)
    }

    // row 456: a changed image of a live run

    private fun picture(width: Int, height: Int) = ByteArrayOutputStream().also {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun loadings() = rule.onAllNodesWithText("Loading preview…").fetchSemanticsNodes().size
    private fun shown(description: String) = rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().size == 1

    @Test fun theOldImageStaysUntilTheNewVersionIsRead() {
        val second = CompletableDeferred<ByteArray>()
        var version by mutableStateOf("1")
        rule.setContent {
            OrchaTheme { Column { ImageSides("run-1", RunChangedFileDto(path = "a.png", status = "M"), version) { if (version == "1") picture(8, 2) else second.await() } } }
        }
        val sides = listOf("a.png before the run", "a.png after the run")
        rule.waitUntil(5_000) { sides.all(::shown) }
        fun heights() = sides.map { rule.onNodeWithContentDescription(it).getUnclippedBoundsInRoot().height }
        val first = heights()
        version = "2"
        rule.waitForIdle()
        assertEquals(0, loadings())
        assertEquals(first, heights())
        second.complete(picture(8, 4))
        rule.waitUntil(5_000) { heights().zip(first).all { (now, before) -> now > before } }
        assertEquals(0, loadings())
    }

    /** The run deleted or renamed the open image: the server answers 404 to the next version. */
    @Test fun aDeletedImageDoesNotStayOnThePage() = SmallServer().use { server ->
        server.refusal = "404 Not Found"
        var version by mutableStateOf("1")
        rule.setContent {
            OrchaTheme {
                Column {
                    ImageSides("run-1", RunChangedFileDto(path = "a.png", status = "M"), version) { side ->
                        if (version == "1" || side == "old") picture(8, 2)
                        else OrchaApiClient().getRunChangeRaw(server.base, "a1", "run-1", "a.png", side)
                    }
                }
            }
        }
        rule.waitUntil(5_000) { shown("a.png after the run") && shown("a.png before the run") }
        version = "2"
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Couldn't load this version of the image.").fetchSemanticsNodes().size == 1 }
        assertTrue(shown("a.png before the run"))
    }

    @Test fun anotherFileOrAnotherRunNeverShowsTheOldImage() {
        val never = CompletableDeferred<ByteArray>()
        var run by mutableStateOf("run-1")
        var path by mutableStateOf("a.png")
        rule.setContent {
            OrchaTheme { Column { ImageSides(run, RunChangedFileDto(path = path, status = "M"), "1") { if (run == "run-1" && path == "a.png") picture(8, 2) else never.await() } } }
        }
        rule.waitUntil(5_000) { shown("a.png after the run") && shown("a.png before the run") }
        path = "b.png"
        rule.waitForIdle()
        assertEquals(2, loadings())
        path = "a.png"
        rule.waitUntil(5_000) { shown("a.png after the run") && shown("a.png before the run") }
        run = "run-2"
        rule.waitForIdle()
        assertEquals(2, loadings())
    }

    // row 262: the spend line of the agent list

    @Test fun aPullOnTheAgentsTabReadsTheBudgetsAgain() = SmallServer().use { server ->
        server.answers["/budgets"] = """{"agents":[]}"""
        fun reads() = server.calls.count { it.first.endsWith("/budgets") }
        var pulls = 0
        var state by mutableStateOf(
            OrchaUiState(
                selectedContainer = StoredContainer("p1", "Sample project", server.base),
                snapshot = ContainerSnapshot(ContainerDto("p1", "Sample project", status = "active"), agents = listOf(AgentDto("a1", "Ada"))),
                selectedTab = WorkspaceTab.Agents,
            ),
        )
        rule.setContent {
            OrchaTheme {
                WorkspaceScreen(state, {}, { pulls++ }, {}, {}, { state = state.copy(selectedTab = it) },
                    {}, {}, {}, {}, { _, _, _, _ -> }, { _, _, _, _ -> }, {})
            }
        }
        rule.waitUntil(5_000) { reads() == 1 }
        rule.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = top + 10f, endY = bottom, durationMillis = 600) }
        rule.waitUntil(5_000) { reads() == 2 }
        assertEquals(1, pulls)
        // No second read for the same pull.
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals(2, reads())
    }
}

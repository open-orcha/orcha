package io.openorcha.mobile.ui.components

import android.widget.Magnifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import kotlin.test.assertEquals

/** The magnifier of a selection needs a real screen; without one it stops the test. */
@Implements(Magnifier::class)
class NoMagnifier {
    @Implementation fun show(x: Float, y: Float) = Unit
    @Implementation fun show(x: Float, y: Float, magnifierX: Float, magnifierY: Float) = Unit
    @Implementation fun update() = Unit
    @Implementation fun dismiss() = Unit
}

/** Text in a code block can be selected and copied, also while a live reply changes it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp", shadows = [NoMagnifier::class])
class CodeSelectionTest {
    @get:Rule val rule = createComposeRule()

    /** The copy action of the selection menu; null while the menu is closed. */
    private var copy: (() -> Unit)? = null
    private val menu = object : TextToolbar {
        override val status get() = if (copy == null) TextToolbarStatus.Hidden else TextToolbarStatus.Shown
        override fun hide() { copy = null }
        override fun showMenu(rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) {
            copy = onCopyRequested
        }
    }

    @Test
    fun holdAWordInACodeBlockToCopyIt() {
        var clip: AnnotatedString? = null
        val clipboard = object : ClipboardManager {
            override fun getText() = clip
            override fun setText(annotatedString: AnnotatedString) { clip = annotatedString }
        }
        rule.setContent {
            CompositionLocalProvider(LocalTextToolbar provides menu, LocalClipboardManager provides clipboard) {
                OrchaTheme { MarkdownText("Plain words\n```\ncolour\n```") }
            }
        }
        rule.onNodeWithText("Plain words").performTouchInput { longClick(Offset(10f, centerY)) }
        rule.waitForIdle()
        assertEquals(null, copy)
        rule.onNodeWithText("colour").performTouchInput { longClick(Offset(12f, centerY)) }
        rule.waitForIdle()
        rule.runOnUiThread { copy!!() }
        assertEquals("colour", clip?.text)
    }

    /** The next message of a live reply can hold less code than the person selects at that moment. */
    @Test
    fun codeCanChangeWhileAPersonDragsTheSelection() {
        var reply by mutableStateOf("```\nfirst line of code\nsecond line of code\nthird line of code\n```")
        textChangesUnderASelection("first line", { MarkdownText(reply) }) { reply = "```\nok\n```" }
    }

    /** A request gets its shorter title when the rest of its data arrives. */
    @Test
    fun aRequestTextCanChangeWhileAPersonDragsTheSelection() {
        var title by mutableStateOf("first line of the question\nsecond line of the question\nthird line of the question")
        textChangesUnderASelection("first line", { LinkifiedText(title, emptyList(), {}, selectable = true) }) { title = "ok" }
    }

    /** The text stays the same, but the label of its link follows the loaded tasks. */
    @Test
    fun aLinkLabelCanChangeWhileAPersonDragsTheSelection() {
        val id = "1636b559-afe6-483a-a1f7-41f8e7201cd1"
        var tasks by mutableStateOf(listOf(TaskDto(id = id, title = "Paint the long wall of the shop in blue, then the door")))
        textChangesUnderASelection("Paint the long wall", { LinkifiedText("Look at the task here: /tasks?task=$id", tasks, {}, selectable = true) }, says = "Look at", at = 0.5f) {
            tasks = listOf(TaskDto(id = id, title = "ok"))
        }
    }

    private fun textChangesUnderASelection(first: String, content: @Composable () -> Unit, says: String = "ok", at: Float = 0.8f, change: () -> Unit) {
        rule.setContent { CompositionLocalProvider(LocalTextToolbar provides menu) { OrchaTheme { content() } } }
        rule.onNodeWithText(first, substring = true).performTouchInput { longClick(Offset(12f, height * at)) }
        rule.waitForIdle()
        val handles = rule.onAllNodes(SemanticsMatcher("selection handle") { n -> n.config.any { it.key.name == "SelectionHandleInfo" } })
        handles.assertCountEquals(2)
        handles[1].performTouchInput {
            down(center)
            repeat(3) { moveBy(Offset(-10f, 0f)) }
        }
        // The finger stays on the handle and moves in each frame while the text changes.
        rule.mainClock.autoAdvance = false
        change()
        repeat(5) {
            if (handles.fetchSemanticsNodes().size == 2) handles[1].performTouchInput { moveBy(Offset(-10f, 0f)) }
            rule.mainClock.advanceTimeByFrame()
        }
        rule.mainClock.autoAdvance = true
        rule.onNodeWithText(says, substring = true).assertIsDisplayed()
        handles.assertCountEquals(0)
    }
}

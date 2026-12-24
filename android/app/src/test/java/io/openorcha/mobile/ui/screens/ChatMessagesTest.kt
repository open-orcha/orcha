package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.ui.components.LinkifiedText
import io.openorcha.mobile.ui.components.LocalPortalLinkHandler
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.PORTAL_CHIP_PREFIX
import io.openorcha.mobile.ui.components.PortalLinkHandler
import io.openorcha.mobile.ui.theme.MonoFontFamily
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Chat messages: links in system messages, an empty reply, and formatted agent text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class ChatMessagesTest {
    @get:Rule val rule = createComposeRule()

    private val task = TaskDto(id = "872fcdc4-4769-4a73-a68c-939b3f01564b", title = "Order the paint", status = "ready")
    private val openedTasks = mutableListOf<String>()
    private val openedRuns = mutableListOf<RunDto>()
    private val openedPages = mutableListOf<String>()

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        val pages = object : UriHandler { override fun openUri(uri: String) { openedPages += uri } }
        CompositionLocalProvider(
            LocalUriHandler provides pages,
            LocalPortalLinkHandler provides PortalLinkHandler("http://house.local:8001", onTask = { openedTasks += it }),
        ) { OrchaTheme { content() } }
    }

    /** Does what a tap on the first link in this text does. */
    private fun SemanticsNodeInteraction.openFirstLink() {
        val text = fetchSemanticsNode().config[SemanticsProperties.Text].single()
        rule.runOnUiThread {
            when (val link = text.getLinkAnnotations(0, text.length).first().item) {
                is LinkAnnotation.Clickable -> link.linkInteractionListener!!.onClick(link)
                is LinkAnnotation.Url -> openedPages += link.url
            }
        }
    }

    private fun turn(role: String, text: String, run: String? = null) = show {
        TurnBubble(TurnDto(seq = 1, role = role, authorAgentId = "ada", content = text, runId = run), "me", "Ada", { openedRuns += it }, "ada", listOf(task), { openedTasks += it })
    }

    @Test
    fun aSystemMessageOpensTheTaskItNames() {
        turn("system", "Ada started 872fcdc4")
        rule.onNodeWithText("Ada started 872fcdc4").openFirstLink()
        assertEquals(listOf(task.id), openedTasks)
    }

    @Test
    fun aSystemMessageShowsAPortalLinkAsAChip() {
        turn("system", "See /tasks?task=872fcdc4")
        rule.onNodeWithText("See ${PORTAL_CHIP_PREFIX}Open task · Order the paint").openFirstLink()
        assertEquals(listOf(task.id), openedTasks)
    }

    @Test
    fun anEmptyReplySaysSoAndKeepsTheWorkLog() {
        turn("agent", " \n ", run = "run-1")
        rule.onNodeWithText("No reply captured — Ada's session may have restarted.").assertIsDisplayed()
        rule.onNodeWithText("Work log ›").performClick()
        assertEquals("run-1", openedRuns.single().runId)
    }

    @Test
    fun anEmptyReplyWithoutARunHasNoWorkLog() {
        turn("agent", "")
        rule.onNodeWithText("No reply captured — Ada's session may have restarted.").assertIsDisplayed()
        rule.onAllNodesWithText("Work log ›").assertCountEquals(0)
    }

    @Test
    fun aNormalReplyHasNoNotice() {
        turn("agent", "Done.", run = "run-1")
        rule.onNodeWithText("Done.").assertIsDisplayed()
        rule.onAllNodesWithText("No reply captured", substring = true).assertCountEquals(0)
    }

    @Test
    fun aNamedWebLinkOpensItsPage() {
        show { MarkdownText("Read [the guide](https://example.com/guide).", tasks = listOf(task), onOpenTask = { openedTasks += it }) }
        rule.onNodeWithText("Read the guide.").openFirstLink()
        assertEquals(listOf("https://example.com/guide"), openedPages)
    }

    /** The words of a link can hold a task number: the link still opens its own address. */
    @Test
    fun aNamedLinkKeepsItsAddress() {
        show { MarkdownText("[Notes on 872fcdc4](https://example.com/notes)", tasks = listOf(task), onOpenTask = { openedTasks += it }) }
        val text = rule.onNodeWithText("Notes on 872fcdc4").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(1, text.getLinkAnnotations(0, text.length).size)
        rule.onNodeWithText("Notes on 872fcdc4").openFirstLink()
        assertEquals(listOf("https://example.com/notes"), openedPages)
        assertEquals(emptyList(), openedTasks)
    }

    @Test
    fun aNamedPortalLinkStaysInTheApp() {
        show { MarkdownText("[the paint](/tasks?task=872fcdc4) and [no page](/nowhere)", tasks = listOf(task), onOpenTask = { openedTasks += it }) }
        val node = rule.onNodeWithText("the paint and no page")
        val text = node.fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(1, text.getLinkAnnotations(0, text.length).size)
        node.openFirstLink()
        assertEquals(listOf(task.id), openedTasks)
        assertEquals(emptyList(), openedPages)
    }

    /** A "Done when" line: a portal path shows its words; it is no web address. */
    @Test
    fun aPortalPathInTaskTextIsNoWebLink() {
        show { Text(inlineMarkdown("Done: [the paint](/tasks?task=872fcdc4), [web](https://example.com)")) }
        val text = rule.onNodeWithText("Done: the paint, web").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(listOf("https://example.com"), text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Url).url })
    }

    @Test
    fun theWordsOfAnUnknownPathKeepTheirStyle() {
        show { MarkdownText("[`README.md`](/docs/README.md)") }
        val text = rule.onNodeWithText("README.md").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals(MonoFontFamily, text.spanStyles.single().item.fontFamily)
    }

    /** Each link in the text with this start, and whether it has a line under it. */
    private fun underlined(start: String): List<Boolean> {
        val text = rule.onNodeWithText(start, substring = true).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        return text.getLinkAnnotations(0, text.length).map { it.item.styles?.style?.textDecoration == TextDecoration.Underline }
    }

    /** Colour is not the only sign of a link: web, portal and task links have a line under them. */
    @Test
    fun linksInAReplyAreUnderlined() {
        show { MarkdownText("Links: [web](https://example.com), [the paint](/tasks?task=872fcdc4), 872fcdc4", tasks = listOf(task), onOpenTask = { openedTasks += it }) }
        assertEquals(listOf(true, true, true), underlined("Links:"))
    }

    @Test
    fun linksInYourMessagesAndInTaskTextAreUnderlined() {
        show {
            Column {
                LinkifiedText("Mine: 872fcdc4", listOf(task), onOpenTask = { openedTasks += it })
                Text(inlineMarkdown("Task: [web](https://example.com)"))
            }
        }
        assertEquals(listOf(true), underlined("Mine:"))
        assertEquals(listOf(true), underlined("Task:"))
    }

    @Test
    fun nestedItemsMoveToTheRight() {
        show { MarkdownText("- one\n  - two\n            - deep\n#### Small") }
        fun left(text: String) = rule.onNodeWithText(text).getBoundsInRoot().left
        assertEquals(14.dp.value, (left("two") - left("one")).value, 0.6f)
        assertEquals(56.dp.value, (left("deep") - left("one")).value, 0.6f)
        assertTrue(rule.onNode(hasText("Small")).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading) != null)
    }
}

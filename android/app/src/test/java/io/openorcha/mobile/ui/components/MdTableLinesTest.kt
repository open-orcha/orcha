package io.openorcha.mobile.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Row 461: a short word such as "Thyme" stays on one line in its cell, at normal and at 200% text.
 * Row 451: like iPhone, a Markdown table draws a line under the header and between rows (none after
 * the last row), and the header text is SemiBold.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MdTableLinesTest {
    @get:Rule val rule = createComposeRule()

    private fun table(vararg rows: String, fontScale: Float = 1f) = rule.setContent {
        val base = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
            OrchaTheme { MarkdownText((listOf("| Plant | Count |", "|---|---|") + rows).joinToString("\n")) }
        }
    }

    private fun lines() = rule.onAllNodesWithTag(MdTableLayout.LINE_TAG, useUnmergedTree = true)

    @Test
    fun aLineUnderTheHeaderAndBetweenRowsButNotAfterTheLast() {
        table("| Fern | 3 |", "| Thyme | 12 |", "| Basil | 1 |")
        lines().assertCountEquals(3)
        // Each line sits between the row above it and the row below it: Plant < 1 < Fern < 2 < Thyme < 3 < Basil.
        val ys = lineTops()
        assertBetween(ys[0], "Plant", "Fern")
        assertBetween(ys[1], "Fern", "Thyme")
        assertBetween(ys[2], "Thyme", "Basil")
    }

    @Test
    fun aOneRowTableHasOnlyTheLineUnderTheHeader() {
        table("| Fern | 3 |")
        lines().assertCountEquals(1)
        assertBetween(lineTops()[0], "Plant", "Fern")
    }

    @Test
    fun eachLineSpansTheWholeTable() {
        table("| Fern | 3 |", "| Thyme | 12 |")
        val density = rule.density.density
        // Plant (5 letters) = 60 dp, Count (5) = 60 dp at normal text size.
        val expected = (MdTableLayout.columnWidthDp(5, 1f) * 2) * density
        lines().assertCountEquals(2)
        lines().fetchSemanticsNodes().forEach { node ->
            assertEquals(expected, node.size.width.toFloat(), 1.5f)
            assertEquals(true, node.size.height >= 1)
        }
    }

    @Test
    fun theHeaderIsSemiBoldAndTheCellsAreNot() {
        table("| Fern | 3 |")
        assertEquals(FontWeight.SemiBold, weightOf("Plant"))
        assertEquals(FontWeight.SemiBold, weightOf("Count"))
        assertEquals(true, weightOf("Fern") != FontWeight.SemiBold)
    }

    @Test
    fun thymeStaysOnOneLineAtNormalText() {
        table("| Thyme | 30 |")
        assertEquals(1, layoutOf("Thyme").lineCount)
        assertEquals(1, layoutOf("Plant").lineCount)
    }

    @Test
    fun thymeStaysOnOneLineAtDoubleText() {
        table("| Thyme | 30 |", fontScale = 2f)
        assertEquals(1, layoutOf("Thyme").lineCount)
        assertEquals(1, layoutOf("Plant").lineCount)
    }

    private fun lineTops(): List<Float> = lines().fetchSemanticsNodes().map { it.boundsInRoot.top }.sorted()

    private fun topOf(text: String): Float =
        rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

    private fun assertBetween(y: Float, above: String, below: String) {
        assertTrue("line at $y is not below \"$above\" (${topOf(above)})", y > topOf(above))
        assertTrue("line at $y is not above \"$below\" (${topOf(below)})", y < topOf(below))
    }

    private fun weightOf(text: String): FontWeight? = layoutOf(text).layoutInput.style.fontWeight

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }
}

package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals

/** Parity rows 441 and 442: the card previews show no raw block Markdown marks. */
class PreviewTextTest {
    @Test
    fun headingMarksAreDropped() {
        assertEquals("The shop page is ready\nAll **tests** pass", PreviewText.clean("## The shop page is ready\nAll **tests** pass"))
        assertEquals("Plan", PreviewText.clean("   ### Plan"))
    }

    @Test
    fun onlyAHeadingMarkIsDropped() {
        assertEquals("#42 is fixed\n#tag\n####### seven", PreviewText.clean("#42 is fixed\n#tag\n####### seven"))
        assertEquals("Six", PreviewText.clean("###### Six"))
    }

    @Test
    fun tableLinesShowCellTextWithoutPipes() {
        val body = "| Plant | Price | Stock |\n|---|:---:|---:|\n| Fern | 4 | 12 |\nDone."
        assertEquals("Plant · Price · Stock\nFern · 4 · 12\nDone.", PreviewText.clean(body))
    }

    @Test
    fun proseWithAPipeInsideIsKept() {
        assertEquals("Use a | b in the shell", PreviewText.clean("Use a | b in the shell"))
        assertEquals("", PreviewText.clean(""))
    }

    @Test
    fun tablesAreFoundWithTheSheetRule() {
        // One dash per cell is a rule line for the sheet, so it is one here too.
        assertEquals("a · b\n1 · 2", PreviewText.clean("| a | b |\n|-|-|\n| 1 | 2 |"))
        // A table without the outer pipes.
        assertEquals("a · b\n1 · 2", PreviewText.clean("a | b\n--- | ---\n1 | 2"))
        // Lines with a pipe but no rule line are not a table for the sheet: they stay as text.
        assertEquals("| a | b |\n| 1 | 2 |", PreviewText.clean("| a | b |\n| 1 | 2 |"))
    }
}

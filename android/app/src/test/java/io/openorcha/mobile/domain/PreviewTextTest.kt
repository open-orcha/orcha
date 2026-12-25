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
    fun tableLinesShowCellTextWithoutPipes() {
        val body = "| Plant | Price | Stock |\n|---|:---:|---:|\n| Fern | 4 | 12 |\nDone."
        assertEquals("Plant · Price · Stock\nFern · 4 · 12\nDone.", PreviewText.clean(body))
    }

    @Test
    fun proseWithAPipeInsideIsKept() {
        assertEquals("Use a | b in the shell", PreviewText.clean("Use a | b in the shell"))
        assertEquals("", PreviewText.clean(""))
    }
}

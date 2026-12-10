package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals

class PillScrollTest {
    @Test
    fun `a pill in view keeps the offset`() {
        assertEquals(0, PillScroll.target(start = 0, end = 80, scroll = 0, viewport = 300, maxScroll = 200))
        assertEquals(120, PillScroll.target(start = 150, end = 260, scroll = 120, viewport = 300, maxScroll = 200))
    }

    @Test
    fun `a pill cut at the end comes into view`() {
        // The last pill ends at 500; the window shows 0..300.
        assertEquals(200, PillScroll.target(start = 400, end = 500, scroll = 0, viewport = 300, maxScroll = 200))
    }

    @Test
    fun `a pill cut at the start comes into view`() {
        assertEquals(40, PillScroll.target(start = 40, end = 140, scroll = 200, viewport = 300, maxScroll = 200))
    }

    @Test
    fun `a pill wider than the window shows from its start`() {
        assertEquals(100, PillScroll.target(start = 100, end = 520, scroll = 0, viewport = 300, maxScroll = 400))
    }

    @Test
    fun `the offset stays inside the row`() {
        assertEquals(200, PillScroll.target(start = 400, end = 620, scroll = 0, viewport = 300, maxScroll = 200))
        assertEquals(0, PillScroll.target(start = -20, end = 60, scroll = 30, viewport = 300, maxScroll = 200))
        // No size yet: nothing moves.
        assertEquals(30, PillScroll.target(start = 400, end = 500, scroll = 30, viewport = 0, maxScroll = 200))
    }
}

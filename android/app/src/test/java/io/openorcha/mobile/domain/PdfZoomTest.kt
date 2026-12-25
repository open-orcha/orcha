package io.openorcha.mobile.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfZoomTest {
    @Test fun zoomKeepsThePointUnderTheFingers() {
        // the content point 300 px down (scroll 100 + fingers at 200) is at 600 after 2x: scroll 400 keeps it at 200
        assertEquals(400f, PdfZoom.keepPoint(100f, 200f, 2f), 0.001f)
        // zooming back out returns to the old scroll
        assertEquals(100f, PdfZoom.keepPoint(400f, 200f, 0.5f), 0.001f)
        // no change, no move
        assertEquals(100f, PdfZoom.keepPoint(100f, 200f, 1f), 0.001f)
    }

    @Test fun zoomRangeIsFitWidthToFourTimes() {
        assertEquals(1f, PdfZoom.MIN)
        assertEquals(4f, PdfZoom.MAX)
    }
}

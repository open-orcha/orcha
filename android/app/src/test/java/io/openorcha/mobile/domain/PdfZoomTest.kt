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

    @Test fun zoomRangeIsFitWidthToTwoTimes() {
        assertEquals(1f, PdfZoom.MIN)
        assertEquals(2f, PdfZoom.MAX)
    }

    @Test fun doubleTapZoomsInThenFitsTheWidthAgain() {
        assertEquals(2f, PdfZoom.afterDoubleTap(1f), 0f)
        assertEquals(1f, PdfZoom.afterDoubleTap(2f), 0f)
        // part way in (after a pinch): back to fit-width, as on iPhone
        assertEquals(1f, PdfZoom.afterDoubleTap(1.3f), 0f)
    }

    @Test fun pagesAreDrawnAtScreenPixelsSoTheTopZoomIsSharp() {
        // a 1070 px frame: one bitmap pixel per screen pixel at fit-width
        assertEquals(1070, PdfZoom.renderWidth(1070, zoomedIn = false))
        // zoomed in: drawn for the top zoom, so 2x shows 2140 bitmap pixels on 2140 screen pixels (no upscaling)
        assertEquals(2140, PdfZoom.renderWidth(1070, zoomedIn = true))
        assertEquals(PdfZoom.MAX, PdfZoom.renderWidth(1070, zoomedIn = true) / 1070f, 0.001f)
        // very wide frames stop at the memory cap
        assertEquals(PdfZoom.MAX_RENDER_WIDTH, PdfZoom.renderWidth(1600, zoomedIn = true))
        assertEquals(1, PdfZoom.renderWidth(0, zoomedIn = false))
    }
}

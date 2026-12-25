package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Parity row 180, review round 1: a zoom keeps the point under the tap or the fingers in place
 * sideways too. The horizontal scroll can only move once the wider pages are laid out, so a jump
 * made before that layout was cut back to the old end (0 at fit width).
 * The PDF file does not exist, so each page is a blank box of the right size (no PdfRenderer needed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfPagesZoomTest {
    @get:Rule val rule = createComposeRule()

    private val doc = PdfDoc(File("/no/such/file.pdf"), listOf(0.75f, 0.75f, 0.75f))
    private val hScroll = ScrollState(0)

    private fun show() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                OrchaTheme {
                    Box(Modifier.width(320.dp)) { PdfPages(doc, "report.pdf", 320.dp, hScroll) }
                }
            }
        }
        rule.waitForIdle()
    }

    private val pages get() = rule.onNodeWithContentDescription("PDF preview of report.pdf, 3 pages")

    @Test
    fun doubleTapZoomsInAtTheTapAndOutToFitWidth() {
        show()
        pages.performTouchInput { doubleClick(Offset(240f, 100f)) }
        rule.waitForIdle()
        assertEquals(320, hScroll.maxValue) // pages are now twice the 320 px frame
        assertEquals(240, hScroll.value) // the point at x = 240 is still under the tap: (0 + 240) * 2 - 240

        pages.performTouchInput { doubleClick(Offset(100f, 100f)) }
        rule.waitForIdle()
        assertEquals(0, hScroll.maxValue)
        assertEquals(0, hScroll.value)
    }

    @Test
    fun pinchKeepsThePointBetweenTheFingers() {
        show()
        // Fingers spread from 40 px to 80 px apart around x = 240: zoom 1 -> 2.
        pages.performTouchInput {
            pinch(Offset(220f, 100f), Offset(200f, 100f), Offset(260f, 100f), Offset(280f, 100f), durationMillis = 400)
        }
        rule.waitForIdle()
        assertEquals(320, hScroll.maxValue)
        assertTrue("scroll ${hScroll.value}, expected 240 (whole-pixel steps used to drift to 225)", hScroll.value in 239..241)
    }
}

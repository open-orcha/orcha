package io.openorcha.mobile.ui.components

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

/** Rows 445 + 461: 8 dp a letter, and table columns grow with the system text size, so a short word stays on one line. */
class MdTableLayoutTest {
    @Test
    fun normalTextUsesEightDpALetter() {
        assertEquals(60f, MdTableLayout.columnWidthDp(5, 1f), absoluteTolerance = 0.01f) // "Plant"
        assertEquals(36f, MdTableLayout.columnWidthDp(1, 1f), absoluteTolerance = 0.01f) // the minimum
        assertEquals(220f, MdTableLayout.columnWidthDp(100, 1f), absoluteTolerance = 0.01f) // the cap
    }

    @Test
    fun doubleTextDoublesTheLetterWidthAndTheCap() {
        // At 200% the letters are twice as wide: "Plant" needs about 2 x 40 dp.
        assertEquals(100f, MdTableLayout.columnWidthDp(5, 2f), absoluteTolerance = 0.01f)
        assertTrue(MdTableLayout.columnWidthDp(5, 2f) > MdTableLayout.columnWidthDp(5, 1f) * 1.5f)
        assertEquals(440f, MdTableLayout.columnWidthDp(100, 2f), absoluteTolerance = 0.01f)
    }

    @Test
    fun smallTextShrinksLettersButNeverTheCap() {
        assertEquals(54f, MdTableLayout.columnWidthDp(5, 0.85f), absoluteTolerance = 0.01f)
        assertEquals(220f, MdTableLayout.columnWidthDp(100, 0.85f), absoluteTolerance = 0.01f)
    }

    @Test
    fun aBadScaleCountsAsNormal() {
        assertEquals(60f, MdTableLayout.columnWidthDp(5, Float.NaN), absoluteTolerance = 0.01f)
        assertEquals(60f, MdTableLayout.columnWidthDp(5, 0f), absoluteTolerance = 0.01f)
    }
}

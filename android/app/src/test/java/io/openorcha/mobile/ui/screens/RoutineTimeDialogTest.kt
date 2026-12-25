package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Row 172: the Make recurring "At" time dialog (Material layout, Dana's design check). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class RoutineTimeDialogTest {
    @get:Rule val rule = createComposeRule()

    private var done: Pair<Int, Int>? = null
    private var dismissed = false

    private fun dialog(is24Hour: Boolean) = rule.setContent {
        OrchaTheme {
            RoutineTimeDialog(
                hour = 9, minute = 30, is24Hour = is24Hour,
                onDone = { h, m -> done = h to m }, onDismiss = { dismissed = true },
            )
        }
    }

    @Test fun theDialogIsTitledSelectTimeAndDoneKeepsTheTime() {
        dialog(is24Hour = true)
        rule.onNodeWithText("Select time").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithContentDescription("Switch to clock").fetchSemanticsNodes().size)
        rule.onNodeWithText("Done").performClick()
        assertEquals(9 to 30, done)
    }

    @Test fun theKeyboardButtonSwitchesToTypingAndBack() {
        dialog(is24Hour = false)
        rule.onNodeWithContentDescription("Switch to typing the time").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Switch to clock").assertIsDisplayed()
        rule.onNodeWithContentDescription("Switch to clock").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Switch to typing the time").assertIsDisplayed()
        rule.onNodeWithText("Done").performClick()
        assertEquals(9 to 30, done)
    }

    @Test fun cancelClosesWithoutAChange() {
        dialog(is24Hour = true)
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(dismissed)
        assertEquals(null, done)
    }

    @Test fun the24HourDialOpensInTypingModeAtLargeTextOnly() {
        assertTrue(io.openorcha.mobile.domain.TaskInsightsUx.timeStartsTyping(is24Hour = true, fontScale = 2f))
        assertTrue(io.openorcha.mobile.domain.TaskInsightsUx.timeStartsTyping(is24Hour = true, fontScale = 1.5f))
        assertTrue(!io.openorcha.mobile.domain.TaskInsightsUx.timeStartsTyping(is24Hour = true, fontScale = 1.3f))
        // the 12-hour dial fits at 200%: it keeps the clock
        assertTrue(!io.openorcha.mobile.domain.TaskInsightsUx.timeStartsTyping(is24Hour = false, fontScale = 2f))
    }

    @Test fun at200PercentThe24HourDialogOpensTypingAndCanSwitchToTheClock() {
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, 2f),
            ) {
                // The panel itself: the dialog window takes its text size from the system, not from this override.
                OrchaTheme { RoutineTimePanel(hour = 9, minute = 30, is24Hour = true, onDone = { h, m -> done = h to m }, onDismiss = {}) }
            }
        }
        rule.onNodeWithContentDescription("Switch to clock").assertIsDisplayed()
        rule.onNodeWithContentDescription("Switch to clock").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Switch to typing the time").assertIsDisplayed()
    }
}

/**
 * Row 172, Code Reviewer round 1: in phone landscape the side-by-side picker is taller than the
 * screen. Only the title and picker scroll; the Cancel / Done row stays pinned and in full view.
 * 800 x 320 dp = a 360 dp-wide phone sideways after the status and navigation bars.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h320dp-land-xxhdpi")
class RoutineTimeDialogLandscapeTest {
    @get:Rule val rule = createComposeRule()

    private var done: Pair<Int, Int>? = null

    @Test fun inShortLandscapeCancelAndDoneStayOnScreen() {
        rule.setContent {
            OrchaTheme {
                RoutineTimeDialog(hour = 9, minute = 30, is24Hour = false, onDone = { h, m -> done = h to m }, onDismiss = {})
            }
        }
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("Done").performClick()
        assertEquals(9 to 30, done)
    }
}

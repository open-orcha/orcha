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
}

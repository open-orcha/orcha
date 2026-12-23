package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ObjectiveAndRoutinePriorityTest {
    @get:Rule val rule = createComposeRule()

    // ---- Row 99: Objective 4,000-char limit and characters left ----

    @Test
    fun objectiveCounterAppearsAt400LeftAndCapsAt4000() {
        assertEquals(4000, OBJECTIVE_MAX)
        assertNull(objectiveCharsLeftLabel(0))
        assertNull(objectiveCharsLeftLabel(2500))
        assertNull(objectiveCharsLeftLabel(3599))
        assertEquals("400 characters left", objectiveCharsLeftLabel(3600))
        assertEquals("1 characters left", objectiveCharsLeftLabel(3999))
        assertEquals("0 characters left", objectiveCharsLeftLabel(4000))
        assertEquals("0 characters left", objectiveCharsLeftLabel(4500))
    }

    // ---- Row 235: Routine editor preserves custom priority ----

    @Test
    fun customRoutinePriorityDetectsNonPresetValues() {
        assertEquals(1, customRoutinePriority(1))
        assertEquals(50, customRoutinePriority(50))
        assertEquals(200, customRoutinePriority(200))
        assertNull(customRoutinePriority(20))
        assertNull(customRoutinePriority(100))
        assertNull(customRoutinePriority(300))
        assertEquals("Custom · P1", routinePrioritySummary(1))
        assertEquals("Custom · P200", routinePrioritySummary(200))
    }

    @Test
    fun routinePrioritySelectorShowsAndPreservesCustomValue() {
        var selected by mutableStateOf(1)
        rule.setContent {
            OrchaTheme {
                RoutinePrioritySelector(
                    priority = selected,
                    customPriority = 1,
                    onChange = { selected = it },
                )
            }
        }
        rule.onNodeWithText("Custom · P1").assertIsDisplayed()
        rule.onNodeWithText("Custom (1)").assertIsDisplayed().assertIsSelected()
        // Switching to Normal and back to Custom (1) keeps exact value 1
        rule.onNodeWithText("Normal").performClick()
        assertEquals(100, selected)
        rule.onNodeWithText("Custom (1)").performClick()
        assertEquals(1, selected)
    }
}

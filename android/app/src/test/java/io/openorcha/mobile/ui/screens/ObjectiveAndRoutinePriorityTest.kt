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
        // Row 236: the web/iPhone buckets Urgent 1, High 10, Normal 100, Low 200.
        assertEquals(listOf(1 to "Urgent", 10 to "High", 100 to "Normal", 200 to "Low"), ROUTINE_PRIORITY_PRESETS)
        assertNull(customRoutinePriority(1))
        assertEquals(50, customRoutinePriority(50))
        assertNull(customRoutinePriority(200))
        assertEquals(20, customRoutinePriority(20))
        assertNull(customRoutinePriority(100))
        assertEquals(300, customRoutinePriority(300))
        assertEquals("Urgent · P1", routinePrioritySummary(1))
        assertEquals("Low · P200", routinePrioritySummary(200))
        assertEquals("Custom · P50", routinePrioritySummary(50))
    }

    @Test
    fun routineZonesListEveryZoneAndKeepTheSavedOne() {
        assertEquals(listOf("UTC", "Europe/Berlin"), routineZones("UTC", listOf("Europe/Berlin")))
        assertEquals(listOf("Mars/Base", "UTC", "Asia/Kolkata"), routineZones("Mars/Base", listOf("UTC", "Asia/Kolkata")))
        assert(routineZones("UTC").size > 300)
    }

    @Test
    fun routinePrioritySelectorShowsAndPreservesCustomValue() {
        var selected by mutableStateOf(50)
        rule.setContent {
            OrchaTheme {
                RoutinePrioritySelector(
                    priority = selected,
                    customPriority = 50,
                    onChange = { selected = it },
                )
            }
        }
        rule.onNodeWithText("Custom · P50").assertIsDisplayed()
        rule.onNodeWithText("Custom (50)").assertIsDisplayed().assertIsSelected()
        // Switching to Normal and back to Custom (50) keeps exact value 50
        rule.onNodeWithText("Normal").performClick()
        assertEquals(100, selected)
        rule.onNodeWithText("Custom (50)").performClick()
        assertEquals(50, selected)
    }
}

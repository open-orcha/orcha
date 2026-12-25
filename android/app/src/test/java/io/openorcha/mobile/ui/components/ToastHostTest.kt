package io.openorcha.mobile.ui.components

import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToastHostTest {
    @get:Rule val rule = createComposeRule()

    /** The clock is stopped, so the write has to reach the screen by itself. */
    private fun say(write: () -> Unit) {
        rule.runOnUiThread { Snapshot.withMutableSnapshot(write) }
        rule.waitForIdle()
    }

    @Test fun aMessageStaysAfterItIsTakenAndTheNextOneReplacesIt() {
        var toast by mutableStateOf<String?>(null)
        rule.mainClock.autoAdvance = false
        rule.setContent { SnackbarHost(rememberToastHost(toast) { toast = null }) }
        say { toast = "Answer sent" }
        rule.mainClock.advanceTimeBy(1_500)
        assertNull(toast, "taken once")
        rule.onNodeWithText("Answer sent").assertExists()
        say { toast = "Task verified" }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNodeWithText("Task verified").assertExists()
        rule.onNodeWithText("Answer sent").assertDoesNotExist()
        rule.mainClock.advanceTimeBy(10_000)
        rule.onNodeWithText("Task verified").assertDoesNotExist()
    }
}

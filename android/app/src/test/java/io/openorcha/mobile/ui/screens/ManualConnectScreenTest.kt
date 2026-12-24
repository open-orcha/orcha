package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.ui.ConnectFailure
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** Add a server: the can't-reach checklist after a connect that got no answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ManualConnectScreenTest {
    @get:Rule val rule = createComposeRule()

    private val title = "Can't reach this Embodent"
    private var state by mutableStateOf(OrchaUiState())
    private var retries = 0

    private fun show() = rule.setContent {
        OrchaTheme {
            ManualConnectScreen(
                state, onBack = {}, onScan = {}, onConnect = {},
                onRetry = { retries++ },
                onDismissFailure = { state = state.copy(connectFailure = null) },
            )
        }
    }
    private fun address() = rule.onAllNodes(hasSetTextAction()).onFirst()

    @Test fun theChecklistNamesTheAddressAndStaysWhileTheAppTriesAgain() {
        show()
        address().performTextReplacement("10.0.0.7:8001")
        state = state.copy(connectFailure = ConnectFailure("10.0.0.7:8001", "10.0.0.7:8001", null), error = "Could not reach Embodent.")
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText("10.0.0.7:8001 didn't answer. Your work is safe — the phone just can't see it right now.").assertExists()
        rule.onNodeWithText("Could not reach Embodent.").assertDoesNotExist()
        rule.onNodeWithText("Try again").assertIsEnabled().performClick()
        assertEquals(1, retries)

        state = state.copy(connecting = true, error = null)
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText("Connecting…").assertIsNotEnabled()

        state = state.copy(connecting = false, error = "Could not reach Embodent.")
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText(title).assertDoesNotExist()
        address().assertTextContains("10.0.0.7:8001")
    }

    @Test fun backAfterAFailedScanPutsTheCodeInTheField() {
        state = state.copy(connectFailure = ConnectFailure("http://10.0.0.7:8001", """{"baseUrl":"http://10.0.0.7:8001"}""", null))
        show()
        rule.onNodeWithText("http://10.0.0.7:8001 didn't answer.", substring = true).assertExists()
        rule.onNodeWithText("Back").performClick()
        address().assertTextContains("""{"baseUrl":"http://10.0.0.7:8001"}""")
    }

    /** The open project's 30-second refresh also writes [OrchaUiState.error] while this screen is open. */
    @Test fun anErrorOfAnotherCallIsNoChecklist() {
        state = state.copy(error = "Could not reach Embodent at this address.")
        show()
        rule.onNodeWithText(title).assertDoesNotExist()
        rule.onNodeWithText("Could not reach Embodent at this address.").assertExists()
    }

    /** At the largest text the checklist is taller than a phone: it scrolls, and the buttons keep their size. */
    @Config(sdk = [34], qualifiers = "w400dp-h800dp")
    @Test fun theChecklistScrollsAtLargeText() {
        state = state.copy(connectFailure = ConnectFailure("10.0.0.7:8001", "10.0.0.7:8001", null))
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                OrchaTheme { ManualConnectScreen(state, onBack = {}, onScan = {}, onConnect = {}, onRetry = { retries++ }) }
            }
        }
        rule.onNodeWithText("Try again").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(40.dp).performClick()
        assertEquals(1, retries)
        rule.onNodeWithText("Back").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(40.dp)
    }
}

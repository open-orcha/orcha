package io.openorcha.mobile.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.input.ImeAction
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
        state = state.copy(connectFailure = ConnectFailure("10.0.0.7:8001", "10.0.0.7:8001", null), connectError = "Could not reach Embodent.")
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText("10.0.0.7:8001 didn't answer. Your work is safe — the phone just can't see it right now.").assertExists()
        rule.onNodeWithText("Could not reach Embodent.").assertDoesNotExist()
        rule.onNodeWithText("Try again").assertIsEnabled().performClick()
        assertEquals(1, retries)

        state = state.copy(connecting = true, connectError = null)
        rule.onNodeWithText(title).assertExists()
        rule.onNodeWithText("Connecting…").assertIsNotEnabled()

        state = state.copy(connecting = false, connectError = "Could not reach Embodent.")
        rule.onNodeWithText("Back").performClick()
        rule.onNodeWithText(title).assertDoesNotExist()
        address().assertTextContains("10.0.0.7:8001")
    }

    @Test fun aKnownReasonReplacesTheGeneralChecklist() {
        state = state.copy(connectFailure = ConnectFailure("10.0.0.7:9004", "10.0.0.7:9004", null, "ABCD-2345", "The computer at 10.0.0.7:9004 refused the connection.", listOf("Is the port right?")))
        show()
        rule.onNodeWithText("The computer at 10.0.0.7:9004 refused the connection.", substring = true).assertExists()
        rule.onNodeWithText("Is the port right?", substring = true).assertExists()
        rule.onNodeWithText("Is the deployment up", substring = true).assertDoesNotExist()
        rule.onNodeWithText("didn't answer", substring = true).assertDoesNotExist()
    }

    @Test fun backAfterAFailedScanShowsTheScannedAddress() {
        val draft = """{"baseUrl":"http://10.0.0.7:8001"}"""
        state = state.copy(connectDraft = draft, connectFailure = ConnectFailure("http://10.0.0.7:8001", draft, null))
        show()
        rule.onNodeWithText("http://10.0.0.7:8001 didn't answer.", substring = true).assertExists()
        rule.onNodeWithText("Back").performClick()
        address().assertTextContains("http://10.0.0.7:8001")
    }

    /** The open project's 30-second refresh writes [OrchaUiState.error] while this screen is open. */
    @Test fun anErrorOfAnotherCallDoesNotShow() {
        state = state.copy(error = "Could not reach Embodent at this address.", connectError = "The code is not right.")
        show()
        rule.onNodeWithText(title).assertDoesNotExist()
        rule.onNodeWithText("Could not reach Embodent at this address.").assertDoesNotExist()
        rule.onNodeWithText("The code is not right.").assertExists()
    }

    private val connects = mutableListOf<List<String>>()
    private fun showForm() = rule.setContent {
        OrchaTheme {
            ManualConnectScreen(state, {}, {}, { connects += listOf(it) }, onConnectWithToken = { a, t -> connects += listOf("token", a, t) }, onPair = { a, c -> connects += listOf(a, c) })
        }
    }
    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(label))

    /** The message is under Connect. On a small screen it is out of sight, so the form scrolls to it, each time. */
    @Config(sdk = [34], qualifiers = "w400dp-h500dp")
    @Test fun theFormScrollsToTheMessage() {
        showForm()
        for (attempt in 1..2) {
            rule.onNodeWithText("Scan the QR").performScrollTo()
            state = state.copy(connectError = "The code is not right.", connectAttempt = attempt)
            rule.onNodeWithText("The code is not right.").assertIsDisplayed()
        }
    }

    @Test fun aFailedScanFillsBothFieldsAndStaysAScan() {
        val fp = "A".repeat(43)
        val scan = """{"v":2,"kind":"orcha-pair","baseUrl":"https://10.0.0.2:9004","code":"ABCD2345","fp":"$fp","containerId":"11111111-1111-4111-8111-111111111111"}"""
        state = state.copy(connectDraft = scan, connectError = "This code has ended.")
        showForm()
        field("Address or QR payload").assertTextContains("10.0.0.2:9004").assertIsNotFocused()
        field("Pairing code").assertTextContains("ABCD-2345").assertIsNotFocused()
        rule.onNodeWithText("Connect").performScrollTo().performClick()
        field("Pairing code").performTextReplacement("WXYZ-2345")
        field("Pairing code").performImeAction()
        assertEquals(listOf(listOf(scan), listOf("10.0.0.2:9004", "WXYZ-2345")), connects)
    }

    @Test fun theKeyboardGoesFromTheAddressToTheCodeAndConnects() {
        showForm()
        field("Address or QR payload").performTextReplacement("10.0.0.2:9004")
        field("Address or QR payload").assert(hasImeAction(ImeAction.Next)).performImeAction()
        field("Pairing code").assertIsFocused().assert(hasImeAction(ImeAction.Go))
        field("Access token (if required)").assertExists()
        field("Pairing code").performTextReplacement("ABCD-2345")
        field("Access token (if required)").assertDoesNotExist()
        field("Pairing code").performImeAction()
        field("Pairing code").assertIsFocused()
        assertEquals(listOf(listOf("10.0.0.2:9004", "ABCD-2345")), connects)
        state = state.copy(connecting = true)
        field("Pairing code").performImeAction()
        assertEquals(1, connects.size, "one connect at a time")
    }

    @Test fun aKnownComputerStartsInTheCodeField() {
        state = state.copy(connectDraft = "10.0.0.2:9004")
        showForm()
        field("Pairing code").assertIsFocused()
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

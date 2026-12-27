package io.openorcha.mobile.ui.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.openorcha.mobile.data.PairedWith
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A project that does not answer: the way on fits how the project was added. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnreachableProjectTest {
    @get:Rule val rule = createComposeRule()
    private val asked = mutableListOf<Pair<String, Boolean>>()

    private fun show(project: StoredContainer) = rule.setContent {
        OrchaTheme {
            WorkspaceScreen(OrchaUiState(selectedContainer = project), {}, {}, {}, {}, {}, {}, {}, {}, {},
                { _, _, _, _ -> }, { _, _, _, _ -> }, {}, onPairWithCode = { id, scan -> asked += id to scan })
        }
    }

    @Test fun aProjectSavedWithoutACodeOffersToPair() {
        show(StoredContainer("desk", "Desk", "http://192.168.1.20:8004"))
        rule.onNodeWithText("Was Embodent updated on the computer?", substring = true).assertExists()
        rule.onNodeWithText("Scan the pairing code").performScrollTo().performClick()
        rule.onNodeWithText("Type the address and code").performScrollTo().performClick()
        assertEquals(listOf("desk" to true, "desk" to false), asked)
    }

    @Test fun aPairedProjectNeedsNoNewCode() {
        show(StoredContainer("desk", "Desk", "https://desk.invalid:9004", pairing = PairedWith("f".repeat(64), "phone")))
        rule.onNodeWithText("This phone stays paired: no new code needed.", substring = true).assertExists()
        rule.onNodeWithText("Scan the pairing code").assertDoesNotExist()
    }

    @Test fun aCloudProjectShowsNoCode() {
        show(StoredContainer("cloud", "Cloud", "https://team.invalid"))
        rule.onNodeWithText("Access token rotated?", substring = true).assertExists()
        rule.onNodeWithText("Type the address and code").assertDoesNotExist()
    }
}

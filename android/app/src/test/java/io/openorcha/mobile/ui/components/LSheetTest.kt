package io.openorcha.mobile.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.view.WindowCompat
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.ui.theme.OrchaTheme
import io.openorcha.mobile.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Row 489: the clock and the icons over an open sheet follow light and dark. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LSheetTest {
    @get:Rule val rule = createComposeRule()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun theIconsOfAnOpenSheetFollowLightAndDark() {
        var mode by mutableStateOf(ThemeMode.Light)
        rule.setContent {
            OrchaTheme(mode) {
                LSheet({}, rememberModalBottomSheetState(skipPartiallyExpanded = true), Orcha.palette.bg) { Text("Typed text") }
            }
        }
        fun darkIcons() = ShadowDialog.getLatestDialog().window!!.let { WindowCompat.getInsetsController(it, it.decorView).isAppearanceLightStatusBars }
        for ((next, dark) in listOf(ThemeMode.Light to true, ThemeMode.Dark to false, ThemeMode.Light to true)) {
            mode = next
            rule.waitForIdle()
            assertEquals("$next", dark, darkIcons())
            rule.onNodeWithText("Typed text").assertExists()
        }
    }
}

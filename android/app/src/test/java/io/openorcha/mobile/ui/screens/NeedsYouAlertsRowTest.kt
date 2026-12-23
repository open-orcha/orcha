package io.openorcha.mobile.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.alerts.TestAlertResult
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.theme.OrchaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** The "Needs-you alerts" switch: on only when Android lets the app alert. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34])
class NeedsYouAlertsRowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var enabled by mutableStateOf(false)
    private val calls = mutableListOf<Boolean>()

    private fun show(allowed: Boolean) {
        val app = shadowOf(rule.activity.application)
        if (allowed) app.grantPermissions(Manifest.permission.POST_NOTIFICATIONS) else app.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(rule.activity.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(allowed)
        rule.setContent { OrchaTheme { NeedsYouAlertsRow(enabled) { calls += it; enabled = it } } }
    }

    private fun flip() {
        rule.onNodeWithContentDescription("Needs-you alerts").performClick()
        rule.waitForIdle()
    }

    @Test fun allowedTurnsOnAndOff() {
        show(allowed = true)
        flip()
        rule.onNodeWithContentDescription("Needs-you alerts").assertIsOn()
        rule.onNodeWithText(ALERTS_BLOCKED).assertDoesNotExist()
        flip()
        assertEquals(listOf(true, false), calls)
    }

    @Test fun theTestButtonSaysWhatHappenedAndMarksAnError() {
        var next: TestAlertResult = TestAlertResult.Sent
        rule.setContent { OrchaTheme { TestAlertRow { next } } }
        rule.onNodeWithText("Arrives in about 3 seconds").assertExists()
        rule.onNodeWithText("Send test alert").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText(TestAlertResult.Sent.text)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        rule.onNodeWithContentDescription("Error").assertDoesNotExist()

        next = TestAlertResult.Blocked
        rule.onNodeWithText("Send test alert").performClick()
        rule.onNodeWithText(TestAlertResult.Blocked.text).assertExists()
        rule.onNodeWithContentDescription("Error").assertExists()
    }

    @Test fun theTestButtonShowsOnlyWhileAlertsAreOn() {
        rule.setContent {
            OrchaTheme {
                SettingsScreen(
                    OrchaUiState(alertsEnabled = enabled), {}, {}, {}, {}, {}, {}, onTestAlert = { TestAlertResult.Sent },
                )
            }
        }
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("System notification settings"))
        rule.onNodeWithText("Send test alert").assertDoesNotExist()
        enabled = true
        rule.waitForIdle()
        list.performScrollToNode(hasText("Send test alert"))
        rule.onNodeWithText("Send test alert").assertExists()
    }

    @Test fun theResultStaysWhenThePhoneTurns() {
        val turn = StateRestorationTester(rule)
        turn.setContent { OrchaTheme { TestAlertRow { TestAlertResult.Blocked } } }
        rule.onNodeWithText("Send test alert").performClick()
        turn.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(TestAlertResult.Blocked.text).assertExists()
        rule.onNodeWithContentDescription("Error").assertExists()
    }

    @Test fun blockedStaysOffAndSaysWhy() {
        show(allowed = false)
        flip()
        if (Build.VERSION.SDK_INT >= 33) {
            // Android 13+ asks; the person says no.
            val asked = shadowOf(rule.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked.requestedPermissions.toList())
            rule.runOnUiThread {
                rule.activity.onRequestPermissionsResult(
                    asked.requestCode, asked.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED),
                )
            }
        }
        rule.onNodeWithContentDescription("Needs-you alerts").assertIsOff()
        // A screen reader reads the message when it appears.
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and (hasText(ALERTS_BLOCKED) or hasAnyDescendant(hasText(ALERTS_BLOCKED))))
            .assertExists()
        rule.onNodeWithText("Settings").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        val opened = shadowOf(rule.activity.application).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, opened.action)
        assertEquals(rule.activity.packageName, opened.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }
}

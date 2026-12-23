package io.openorcha.mobile.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.alerts.TestAlertResult
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

internal const val ALERTS_BLOCKED =
    "Notifications are blocked for Embodent — enable them in Android Settings, then flip this back on."

/** Android's page for this app's notifications. */
internal fun openAppNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Settings, Notifications: the "Needs-you alerts" switch. On asks for the notification permission
 * (Android 13+) and stays off, with the reason, when Android blocks alerts.
 */
@Composable
internal fun NeedsYouAlertsRow(enabled: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val alerts = remember(context) { NeedsYouAlerts(context.applicationContext) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    fun turnOnIfAllowed() {
        val blocked = alerts.blocked()
        error = if (blocked) ALERTS_BLOCKED else null
        onChange(!blocked)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turnOnIfAllowed() }
    Column(Modifier.padding(LSpace.m)) {
        Row(horizontalArrangement = Arrangement.spacedBy(LSpace.m)) {
            Box(Modifier.padding(top = 3.dp)) { RowIcon(OrchaIcons.Bell) }
            SwitchRow(
                title = "Needs-you alerts",
                subtitle = "Background checks post an alert when a plan, verification, or request starts waiting on you — " +
                    "tapping opens that exact screen. Android times the checks: expect 15 minutes to an hour, not instant. " +
                    "Battery Saver can make it longer.",
                checked = enabled,
                enabled = true,
                onChange = { on ->
                    error = null
                    when {
                        !on -> onChange(false)
                        // Android answers at once, without a question, when the person already decided.
                        Build.VERSION.SDK_INT >= 33 -> ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else -> turnOnIfAllowed()
                    }
                },
            )
        }
        if (error != null) {
            Column(Modifier.padding(top = LSpace.m)) { SheetError(error, "Settings") { openAppNotificationSettings(context) } }
        }
    }
}

/** "Send test alert" and what happened: a silent failure looks the same as broken alerts. */
@Composable
internal fun TestAlertRow(onTest: () -> TestAlertResult) {
    val p = Orcha.palette
    var result by rememberSaveable { mutableStateOf<TestAlertResult?>(null) }
    Column(Modifier.fillMaxWidth().padding(start = LSpace.m + ROW_TEXT_INSET, end = LSpace.m, top = LSpace.xs, bottom = LSpace.m)) {
        LButton("Send test alert", { result = onTest() }, icon = OrchaIcons.Bell)
        Row(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(LSpace.xs),
        ) {
            if (result?.error == true) {
                val mark = with(LocalDensity.current) { 14.sp.toDp() } // grows with the words
                Icon(OrchaIcons.WarningAmber, "Error", tint = p.danger, modifier = Modifier.padding(top = 2.dp).size(mark))
            }
            Text(result?.text ?: "Arrives in about 3 seconds", style = ltype(LType.Meta), color = p.muted)
        }
    }
}

/** From the start of a Settings row to its text: the row icon and the gap after it. */
private val ROW_TEXT_INSET = 26.dp + LSpace.m

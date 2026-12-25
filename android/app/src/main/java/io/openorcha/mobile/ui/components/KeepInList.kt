package io.openorcha.mobile.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.openorcha.mobile.ui.theme.Orcha

/**
 * Put this beside an open sheet or dialog. A list drops the rows that leave the screen, and with a row
 * goes the sheet that it opened: a turn of the phone or a larger text size then closed the sheet and lost
 * the typed text (row 462). While this is on screen the list keeps the row. Outside a list it does nothing.
 */
@Composable
internal fun KeepInList() {
    val row = LocalPinnableContainer.current
    DisposableEffect(row) {
        val hold = row?.pin()
        onDispose { hold?.release() }
    }
}

/**
 * For a page in a full-screen dialog. The system greys what is behind a dialog, and that shows as grey
 * system bars; without the grey the clock and icons need the colours of the page.
 */
@Composable
internal fun FullScreenPageBars() {
    val view = LocalView.current
    val dark = Orcha.palette.isDark
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        // With the flag still set, the system keeps white icons for a grey that is not there.
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

package io.openorcha.mobile.ui.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/**
 * Shows each [toast] once at the bottom of the screen. [onTaken] clears the toast, which ends the effect
 * below, so the message itself runs in the scope of the screen: in the effect it would vanish at once.
 */
@Composable
fun rememberToastHost(toast: String?, onTaken: () -> Unit): SnackbarHostState {
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(toast) {
        if (toast == null) return@LaunchedEffect
        onTaken()
        host.currentSnackbarData?.dismiss() // the newest message does not wait for the one before it
        scope.launch { host.showSnackbar(toast) }
    }
    return host
}

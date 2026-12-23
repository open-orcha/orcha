package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind

/* A sheet with typed text stays open until the server accepts the write. The opener closes it
   on success; on a failure the text stays and the reason shows in the sheet. */

/** Sheet state that cannot be swiped away while the write is on its way: a failure would lose the text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSubmitSheetState(busy: Boolean): SheetState {
    val sending by rememberUpdatedState(busy)
    return rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !sending },
    )
}

/** The reason the last send failed, scrolled into view and read out when it appears. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SheetError(error: String?, action: String? = null, onAction: (() -> Unit)? = null) {
    if (error == null) return
    val intoView = remember { BringIntoViewRequester() }
    LaunchedEffect(error) { intoView.bringIntoView() }
    Banner(
        BannerKind.Danger,
        error,
        Modifier.bringIntoViewRequester(intoView).semantics { liveRegion = LiveRegionMode.Polite },
        action, onAction,
    )
}

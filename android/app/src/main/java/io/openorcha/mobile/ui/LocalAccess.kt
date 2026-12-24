package io.openorcha.mobile.ui

import androidx.compose.runtime.compositionLocalOf
import io.openorcha.mobile.domain.Access

/** What the acting person may do in the open project. Without a provider nothing is locked. */
val LocalAccess = compositionLocalOf { Access() }

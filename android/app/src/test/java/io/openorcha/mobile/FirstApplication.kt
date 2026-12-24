package io.openorcha.mobile

import androidx.lifecycle.ViewModelProvider

/**
 * AndroidX keeps the first test's Application for every later view model, so that view model would
 * read the saved projects of an earlier test. A test with the real activity empties it before and after.
 */
internal fun forgetTheFirstApplication() =
    ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").run { isAccessible = true; set(null, null) }

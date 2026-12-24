package io.openorcha.mobile.alerts

import io.openorcha.mobile.data.ContainerSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** One stay of the app on the screen. [answer] = the newest project data that was asked for in this stay. */
internal class ScreenVisit {
    @Volatile var answer: ContainerSnapshot? = null
}

/** Is the app on the screen, and is the data that it shows from now or from before. Set by the one activity. */
internal object AppScreen {
    /** Null while the app is in the background. */
    val visit = MutableStateFlow<ScreenVisit?>(null)
    val open: Boolean get() = visit.value != null

    /**
     * The visit, from the moment the person can use the screen. Android starts the screen first and
     * hands over a tapped alert or link after that: until then the app still has the project from before the tap.
     */
    val inUse = MutableStateFlow<ScreenVisit?>(null)

    /** A rotation starts the activity again in the same visit. */
    fun shown() = visit.update { it ?: ScreenVisit() }

    fun ready() { inUse.value = visit.value }

    fun left() {
        inUse.value = null
        visit.value = null
    }

    /** Loads project data for the screen. An answer to a question from before this visit can be old, so it does not count. */
    suspend fun ask(fetch: suspend () -> ContainerSnapshot): ContainerSnapshot {
        val asked = visit.value
        return fetch().also { asked?.answer = it }
    }
}

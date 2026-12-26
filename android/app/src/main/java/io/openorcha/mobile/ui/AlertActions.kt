package io.openorcha.mobile.ui

import android.os.SystemClock
import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.alerts.ScreenRead
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.domain.AwayRule
import io.openorcha.mobile.widget.Widgets
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A tapped alert whose item is not on the phone yet. [tappedOn] = the project data at the tap, [tappedAt] = the time of the tap. */
data class PendingAlert(
    val target: AlertTarget,
    val tappedOn: ContainerSnapshot?,
    val tappedAt: Long = SystemClock.elapsedRealtime(),
)

/** How long a tapped alert waits for its item, in milliseconds. */
internal const val ALERT_WAIT_MS = 60_000L

/** Opens the task or request of a tapped needs-you alert (iPhone: `openFromNotification`). */
internal interface AlertActions : ContainerNavigationActions, TaskAndAgentDetailActions {

/**
 * Shows the alert's project, then the item. An alert is often newer than the data on the phone:
 * the item opens as soon as the project's next answer has it.
 */
fun openFromAlert(target: AlertTarget) {
    if (_uiState.value.containers.none { it.id == target.containerId }) return
    openContainer(target.containerId)
    showWorkspace()
    _uiState.update { it.copy(pendingAlert = PendingAlert(target, it.snapshot)) }
    settleAlert()
}

/** Runs when the project data or the screen changes. Does nothing while no tapped alert waits. */
fun settleAlert() {
    val state = _uiState.value
    val pending = state.pendingAlert ?: return
    val target = pending.target
    // By age, not by leaving the screen: an unlock with a PIN can stop and start the app once after the tap.
    val expired = SystemClock.elapsedRealtime() - pending.tappedAt > ALERT_WAIT_MS
    val stillHome = state.selectedContainer?.id == target.containerId &&
        state.route == AppRoute.Workspace && state.selectedTab == WorkspaceTab.Home
    if (expired || !stillHome) {
        // The person went somewhere else, or came back much later: do not pull them back.
        _uiState.update { it.copy(pendingAlert = null) }
        return
    }
    val snapshot = state.snapshot ?: return
    val known = when (target.kind) {
        AlertTarget.Kind.Task -> snapshot.tasks.any { it.id == target.id }
        AlertTarget.Kind.Request -> snapshot.requests.any { it.id == target.id }
    }
    if (!known && snapshot === pending.tappedOn) return // the new answer is on its way
    _uiState.update { it.copy(pendingAlert = null, toast = if (known) it.toast else "That item is no longer in this project.") }
    if (!known) return
    when (target.kind) {
        AlertTarget.Kind.Task -> openTask(target.id)
        AlertTarget.Kind.Request -> openRequest(target.id)
    }
}

/**
 * Keeps the alerts in step with the app, until the app ends. Project data counts as seen only while
 * the app is on the screen: the 30-second refresh can also run for a while after the person left,
 * and those items must still alert. It also waits for [AppScreen.inUse]: a tapped alert of another
 * project must not clear the alerts of the project that was open.
 */
suspend fun followAlerts(alerts: NeedsYouAlerts): Unit = coroutineScope {
    launch {
        combine(_uiState.map { it.snapshot }.distinctUntilChanged { a, b -> a === b }, AppScreen.inUse, ::Pair)
            .collect { (snapshot, visit) ->
                val selected = _uiState.value.selectedContainer
                if (visit != null && snapshot != null && snapshot.container.id == selected?.id) {
                    alerts.markSeen(snapshot, selected, current = visit.answer === snapshot)
                }
                settleAlert()
            }
    }
    // A person who opens another tab or screen ends the wait of a tapped alert, also when they come back.
    launch {
        _uiState.map { Triple(it.route, it.selectedTab, it.selectedContainer?.id) }.distinctUntilChanged().collect { settleAlert() }
    }
    launch {
        _uiState.map { it.containers.map { c -> c.id } }.distinctUntilChanged().drop(1)
            .collect { alerts.forgetAllExcept(_uiState.value.containers) }
    }
}

/** Saves each answer of the open project for the Home Screen widgets, and draws them when the list of projects changes. */
suspend fun followWidgets(widgets: Widgets): Unit = coroutineScope {
    launch {
        _uiState.map { it.containers.map { c -> c.id to c.displayName } }.distinctUntilChanged().collect { widgets.projectsChanged() }
    }
    launch {
        _uiState.map { it.snapshot }.distinctUntilChanged { a, b -> a === b }.collect { snapshot ->
            val selected = _uiState.value.selectedContainer
            if (snapshot != null && snapshot.container.id == selected?.id) widgets.publish(snapshot, selected)
        }
    }
}

/** Notes what the person sees of the open project, and shows what changed when they were away (iPhone `noteSeen`). */
suspend fun followLooks(seen: io.openorcha.mobile.data.SeenStore, assist: PhoneAssist, widgets: Widgets): Unit = coroutineScope {
    launch {
        _uiState.map { it.containers.map { c -> c.id }.toSet() }.distinctUntilChanged().collect(seen::forgetAllExcept)
    }
    launch {
        // The last project whose headline was asked for, and when: a question that failed waits as long as one that worked.
        var asked = "" to 0L
        var looked: ScreenRead? = null
        // Each answer is a look, also one without a change: the time on a quiet project is not time away.
        combine(AppScreen.read, _uiState.map { it.selectedContainer?.id }.distinctUntilChanged(), ::Pair).collect { (read, id) ->
            if (read == null || read === looked || read.snapshot.container.id != id) return@collect
            looked = read
            val digest = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { io.openorcha.mobile.domain.WorkspaceDigest.make(read.snapshot) }
            val now = System.currentTimeMillis()
            seen.look(id, digest, now)?.let { away ->
                _uiState.update { if (it.selectedContainer?.id == id) it.copy(catchUp = AwayRule.together(it.catchUp, away, now)) else it }
            }
            if ((asked.first != id || now - asked.second > 30 * 60_000L) && assist.ready && widgets.wantsHeadline(id)) {
                asked = id to now
                launch { assist.workspace(id, digest) }
            }
        }
    }
}

fun dismissCatchUp() = _uiState.update { it.copy(catchUp = null) }

}

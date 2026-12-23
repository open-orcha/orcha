package io.openorcha.mobile.ui

import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.alerts.ScreenVisit
import io.openorcha.mobile.data.ContainerSnapshot
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A tapped alert whose item is not on the phone yet. [tappedOn] = the project data at the tap, [visit] = the stay of the tap. */
data class PendingAlert(val target: AlertTarget, val tappedOn: ContainerSnapshot?, val visit: ScreenVisit?)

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
    _uiState.update { it.copy(pendingAlert = PendingAlert(target, it.snapshot, AppScreen.visit.value)) }
    settleAlert()
}

/** Runs when the project data or the screen changes. Does nothing while no tapped alert waits. */
fun settleAlert() {
    val state = _uiState.value
    val pending = state.pendingAlert ?: return
    val target = pending.target
    val stillHome = AppScreen.visit.value === pending.visit && state.selectedContainer?.id == target.containerId &&
        state.route == AppRoute.Workspace && state.selectedTab == WorkspaceTab.Home
    if (!stillHome) {
        // The person went somewhere else, or left the app, while the project loaded: do not pull them back.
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
 * and those items must still alert.
 */
suspend fun followAlerts(alerts: NeedsYouAlerts): Unit = coroutineScope {
    launch {
        combine(_uiState.map { it.snapshot }.distinctUntilChanged { a, b -> a === b }, AppScreen.visit, ::Pair)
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

}

package io.openorcha.mobile.ui

import io.openorcha.mobile.alerts.AlertTarget
import io.openorcha.mobile.data.ContainerSnapshot
import kotlinx.coroutines.flow.update

/** A tapped alert whose item is not on the phone yet. [tappedOn] = the project data at the tap. */
data class PendingAlert(val target: AlertTarget, val tappedOn: ContainerSnapshot?)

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

/** Call when the project data changes. Does nothing while no tapped alert waits. */
fun settleAlert() {
    val state = _uiState.value
    val pending = state.pendingAlert ?: return
    val target = pending.target
    val stillHome = state.selectedContainer?.id == target.containerId &&
        state.route == AppRoute.Workspace && state.selectedTab == WorkspaceTab.Home
    if (!stillHome) {
        // The person went somewhere else while the project loaded: do not pull them back.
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

}

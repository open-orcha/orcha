package io.openorcha.mobile.ui

import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.PairedAddress
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.isAuthRequired
import io.openorcha.mobile.domain.PairedPerson
import kotlinx.coroutines.flow.update

/**
 * LAN↔remote failover (iOS `AppModel.swift` `refresh()` + Settings §6 "Add remote…"
 * parity): a container may carry a second base URL (typically a Tailscale name/IP)
 * that `refreshSelected()` tries when the primary address doesn't answer, swapping
 * it to primary on success — symmetric, so it also swaps back to LAN once that's
 * the reachable one again.
 */
internal interface ContainerFailoverActions : OrchaViewModelAccess {

/** Seam for fetching a container snapshot so stale-response race tests can gate arrival order. */
suspend fun fetchContainerSnapshot(baseUrl: String, containerId: String): ContainerSnapshot =
    AppScreen.ask { api.getSnapshot(baseUrl, containerId) }

/** Seam for persisting a container update so unit tests do not require SharedPreferences. */
fun persistContainer(container: StoredContainer): List<StoredContainer> = store.upsert(container)

/** Settings "Add remote…" (iOS §6 parity): set (or clear, null) a container's failover address. */
fun setRemoteUrl(id: String, url: String?) {
    val containers = store.setRemoteUrl(id, url)
    _uiState.update { st ->
        st.copy(
            containers = containers,
            selectedContainer = st.selectedContainer?.let { sel ->
                if (sel.id == id) containers.firstOrNull { it.id == id } ?: sel else sel
            },
        )
    }
}

/**
 * iOS `AppModel.refresh()` failover parity: the active address didn't answer — if a
 * second address is configured, try it and SWAP it to primary on success. Symmetric:
 * this also swaps back to LAN once the remote path is the one that's dead, since the
 * failing address always ends up in `remoteBaseUrl` after a swap.
 *
 * Stale-response guard (row 32): if the user switched projects or left to the projects
 * list while the request was in flight, drop the late answer so it never overwrites the
 * new project's data or switches `selectedContainer` back to the old project.
 */
suspend fun attemptRemoteFailover(selected: StoredContainer, primaryError: Throwable) {
    fun isStillSelected(st: OrchaUiState = _uiState.value): Boolean =
        st.selectedContainer?.id == selected.id && st.route != AppRoute.Containers

    if (isAuthRequired(primaryError)) signedOut(selected.id)
    if (!isStillSelected()) return
    val remote = selected.remoteBaseUrl
    if (remote.isNullOrBlank()) {
        _uiState.update { st ->
            if (!isStillSelected(st)) st
            else st.copy(loading = false, error = friendlyConnectionError(primaryError))
        }
        return
    }
    runCatching { fetchContainerSnapshot(remote, selected.id) }
        .onSuccess { snapshot ->
            if (!isStillSelected()) return@onSuccess
            // The person can be confirmed while the answer is out: start from the project as it is now.
            val current = _uiState.value.selectedContainer ?: return@onSuccess
            val swapped = PairedPerson.withPerson(
                current.copy(baseUrl = remote, remoteBaseUrl = selected.baseUrl), snapshot, _uiState.value.containers,
            )
            val containers = persistContainer(swapped)
            _uiState.update { st ->
                if (!isStillSelected(st)) st
                else st.copy(
                    containers = containers,
                    selectedContainer = swapped,
                    snapshot = snapshot,
                    loading = false,
                    error = null,
                    toast = "Connected via ${PairedAddress.shown(remote)}",
                )
            }
            refreshAccess()
        }
        .onFailure { remoteError ->
            if (isAuthRequired(remoteError)) signedOut(selected.id)
            _uiState.update { st ->
                if (!isStillSelected(st)) st
                else st.copy(loading = false, error = friendlyConnectionError(primaryError))
            }
        }
}

}

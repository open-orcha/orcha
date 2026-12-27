package io.openorcha.mobile.ui

import io.openorcha.mobile.domain.needsPlanDecision
import io.openorcha.mobile.domain.needsVerify
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.BearerTokens
import io.openorcha.mobile.data.ContainerDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ConversationDto
import io.openorcha.mobile.data.ModelDto
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.OrchaServerAddress
import io.openorcha.mobile.data.PairAgainException
import io.openorcha.mobile.data.PairedAddress
import io.openorcha.mobile.data.PairingOffer
import io.openorcha.mobile.data.isAuthRequired
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.RunStream
import io.openorcha.mobile.data.RunStreamEvent
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.ConnectionErrorCopy
import io.openorcha.mobile.domain.PairedPerson
import io.openorcha.mobile.domain.Paging
import io.openorcha.mobile.domain.RunFeed
import io.openorcha.mobile.domain.RunFeedRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val NEEDS_A_CODE = "This project is paired with a code. On the computer, choose Pair a phone and use the new code."

/** Owns saved-container navigation, probing, connection, and snapshot refresh. */
internal interface ContainerNavigationActions : OrchaViewModelAccess, ContainerFailoverActions, PhonePairingActions {
fun showContainers() {
    pollingJob?.cancel()
    cancelRunStream()
    _uiState.update { it.copy(route = AppRoute.Containers, loading = false, error = null, connectError = null, selectedTask = null, selectedRequest = null, selectedAgent = null, qaStack = emptyList(), qaReturnTaskId = null) }
    probeContainers()
}

fun showSettings() {
    _uiState.update { it.copy(route = AppRoute.Settings, settingsFrom = it.route, error = null, connectError = null) }
}

/** Leaves Settings back to where it was opened: the open workspace, else the projects list. */
fun closeSettings() {
    val s = _uiState.value
    if (s.settingsFrom == AppRoute.Workspace && s.selectedContainer != null) showWorkspace() else showContainers()
}

fun setThemeMode(mode: io.openorcha.mobile.ui.theme.ThemeMode) {
    store.saveThemeMode(mode.name.lowercase())
    _uiState.update { it.copy(themeMode = mode) }
}

/** Design/skin setting (Settings → Appearance §3): Classic/Swiss/Minimalist, applied instantly. */
fun setSkinMode(skin: io.openorcha.mobile.ui.theme.SkinMode) {
    store.saveSkinMode(skin.storageValue)
    _uiState.update { it.copy(skinMode = skin) }
}

fun renameContainer(id: String, name: String) {
    if (name.isBlank()) return
    val containers = store.rename(id, name.trim())
    _uiState.update { st ->
        st.copy(
            containers = containers,
            selectedContainer = st.selectedContainer?.let { sel ->
                containers.firstOrNull { it.id == sel.id } ?: sel
            },
        )
    }
}

/**
 * The projects list opened or was refreshed: reads each server's project list again (projects made
 * after the pairing appear here), then the per-card health. iOS `probeContainers` parity.
 */
fun probeContainers() {
    discoverProjects()
    _uiState.value.containers.forEach(::probeHealth)
}

/**
 * One `GET /api/containers` for each address in use. A project that the phone does not have is saved
 * with the address and sign-in of its server. Nothing is removed here: a server that does not answer,
 * or a project that is no longer in the answer, stays until the person disconnects it.
 */
private fun discoverProjects() {
    // A project that was paired with a code has a key for itself only: its computer names no other project.
    _uiState.value.containers.filter { it.pairing == null }.map { it.baseUrl }.distinct().forEach { address ->
        scope.launch {
            val listed = runCatching { api.listContainers(address).containers }.getOrNull() ?: return@launch
            // The person can disconnect this server, or connect it again, while the answer is out.
            val paired = _uiState.value.containers
            val server = paired.filter { address in it.addresses }
            // The project at the address that answered: its sibling on the other address may not answer.
            val sibling = server.firstOrNull { it.baseUrl == address } ?: server.firstOrNull() ?: return@launch
            val added = listed.filter { dto -> paired.none { it.id == dto.id } }.map { dto ->
                StoredContainer(
                    id = dto.id,
                    displayName = dto.name,
                    baseUrl = sibling.baseUrl,
                    lastOpenedAt = 0, // below the projects in use, and never the one the app starts in
                    remoteBaseUrl = sibling.remoteBaseUrl,
                    accessToken = server.firstNotNullOfOrNull { it.accessToken },
                )
            }
            if (added.isEmpty()) return@launch
            // A save puts its project above the others that were never opened: the last one goes first.
            val containers = added.asReversed().map(::persistContainer).last()
            _uiState.update { it.copy(containers = containers) }
            added.forEach(::probeHealth)
        }
    }
}

/** Flow 04: one card's reachability probe + glance counts. */
private fun probeHealth(stored: StoredContainer) {
    scope.launch {
        _uiState.update { it.copy(containerHealth = it.containerHealth + (stored.id to (it.containerHealth[stored.id]?.copy(state = "probing") ?: ContainerHealth("probing")))) }
        // issue 4: the home cards need counts only — fetch a slim snapshot window
        // (server orders needs-attention rows first, so needsYou stays accurate)
        // and read totals from task_total/request_total instead of row counts.
        val health = runCatching { api.getSnapshot(stored.baseUrl, stored.id, taskLimit = PROBE_LIMIT, requestLimit = PROBE_LIMIT) }
            .map { snap ->
                // iOS probeHealth parity: needs-you = undecided plans + tasks
                // awaiting verification + open requests routed to THIS human (or
                // unrouted) — not every open request on the box; tasks = the
                // server's open (non-terminal) total, never the capped row count.
                val plans = snap.tasks.count { it.needsPlanDecision }
                val verifs = snap.tasks.count { it.needsVerify }
                // A project that was never opened has no saved person yet: find them here too.
                val me = PairedPerson.withPerson(stored, snap, _uiState.value.containers).humanAgentId
                val reqs = snap.requests.count { it.status == "open" && (it.targetId == me || it.targetId == null) }
                ContainerHealth(
                    "polling", snap.agents.size, snap.taskOpenTotal,
                    needsYou = plans + verifs + reqs,
                    githubRepo = snap.container.githubRepo,
                    icon = snap.container.projectIcon,
                )
            }
            .getOrElse { err ->
                // An auth bounce is not "unreachable" — the box answered; the phone's
                // token is missing/stale. Rendered as its own chip + card copy.
                ContainerHealth(
                    if (err is PairAgainException) "pair" else if (isAuthRequired(err)) "signin" else "unreachable",
                    icon = _uiState.value.containerHealth[stored.id]?.icon, // keep the last known icon
                )
            }
        _uiState.update { it.copy(containerHealth = it.containerHealth + (stored.id to health)) }
    }
}

fun openThread() {
    if (_uiState.value.selectedTask == null) return
    _uiState.update { it.copy(route = AppRoute.TaskThread, error = null) }
}

fun backToTaskDetail() {
    cancelRunStream()
    _uiState.update { it.copy(route = AppRoute.TaskDetail, error = null) }
}

fun showAddContainer() {
    _uiState.update { it.copy(route = AppRoute.AddContainer, connectDraft = draftToKeep(it), error = null, connectError = null, connectFailure = null) }
}

fun showScanner() {
    stopWaitingForConnect()
    _uiState.update { it.copy(route = AppRoute.Scanner, connectDraft = draftToKeep(it), error = null, connectError = null, connectFailure = null) }
}

/** Between the scanner and the form the address stays. From another screen the person starts a new one. */
private fun draftToKeep(state: OrchaUiState): String? =
    state.connectDraft.takeIf { state.route == AppRoute.Scanner || state.route == AppRoute.AddContainer }

/**
 * Flow 03: a scanned QR payload runs through the same parse+probe as manual entry.
 * Device-token auth: a probe that bounces off the perimeter (401) sets
 * `connectNeedsToken` the same way manual entry does, and the form renders the
 * sign-in state instead of the failure panel. The scanner stays, with "Pairing…", until there
 * is an answer ([connectEnded]).
 */
fun connectScanned(payload: String) {
    _uiState.update { it.copy(route = AppRoute.Scanner, connectDraft = payload) }
    connectManual(payload)
}

override fun showWorkspace() {
    cancelRunStream()
    _uiState.update {
        it.copy(
            route = AppRoute.Workspace,
            selectedTask = null,
            selectedRequest = null,
            selectedAgent = null,
            selectedRun = null,
            qaStack = emptyList(), qaReturnTaskId = null,
            taskMessages = emptyList(),
            threadHasMore = false,
            threadNextBefore = null,
            threadNextBeforeId = null,
            taskRuns = emptyList(),
            agentRuns = emptyList(),
            runFeed = emptyList(),
            runStreamNote = null,
            conversation = null,
            turns = emptyList(),
            error = null,
        )
    }
}

fun showCreateTask() {
    _uiState.update { it.copy(route = AppRoute.CreateTask, error = null) }
}

fun selectTab(tab: WorkspaceTab) {
    _uiState.update { it.copy(selectedTab = tab) }
}

/** Search tab (iOS `SearchTabView` parity): the live query, over the selected workspace. */
fun setSearchQuery(query: String) {
    _uiState.update { it.copy(searchQuery = query) }
}

/**
 * Flow 03/04 manual entry. Device-token auth: `accessToken` is the credential a
 * caller already has in hand (a pasted team/device token) -- omit it for a plain
 * probe, which a protected deployment bounces with a 401 that
 * [connectWithToken] turns into `connectNeedsToken`. With a one-time [code], or a scanned
 * code that has one, the phone is paired instead and nothing here applies.
 */
fun connectManual(rawBaseUrl: String, accessToken: String? = null, code: String? = null) {
    val offer = try {
        PairingOffer.read(rawBaseUrl, code)
    } catch (err: IllegalArgumentException) {
        connectEnded { it.copy(connectAttempt = it.connectAttempt + 1, connectError = err.message, connectNeedsToken = false, connectFailure = null) }
        return
    }
    if (offer != null) pairPhone(offer, rawBaseUrl, code) else scope.launch { connectWithToken(rawBaseUrl, accessToken) }
}

/** "Try again" on the can't-reach checklist. */
fun retryConnect() {
    val failure = _uiState.value.connectFailure ?: return
    connectManual(failure.draft, failure.accessToken, failure.code)
}

/** "Back" on the can't-reach checklist: the form again. */
fun dismissConnectFailure() {
    _uiState.update { it.copy(connectFailure = null) }
}

/**
 * Device-token auth (cloud unification): probe+pair [rawBaseUrl] with an explicit
 * bearer token (or none). One pairing stores EVERY project the token is good for
 * on that box the same way `connectManual` always has -- this container's
 * `accessToken` rides [BearerTokens] for every later request via the Ktor request
 * seam in `OrchaHttpClient.kt`. iOS parity: `AppModel.connect(_:accessToken:)`.
 */
override suspend fun connectWithToken(rawBaseUrl: String, accessToken: String?): Boolean {
    val trimmedToken = accessToken?.trim()?.takeIf { it.isNotEmpty() }
    val baseUrl = try {
        OrchaServerAddress.normalize(pairingBaseUrl(rawBaseUrl))
    } catch (err: IllegalArgumentException) {
        connectEnded { it.copy(connectAttempt = it.connectAttempt + 1, connectError = err.message ?: friendlyConnectionError(), connectNeedsToken = false, connectFailure = null) }
        return false
    }
    // LAN↔remote failover pairing: an `orcha-pair` QR may carry a second address
    // (e.g. Tailscale) — tolerant, absent for plain address/manual entry.
    val remoteUrl = pairingRemoteUrl(rawBaseUrl)
    val pairedContainerId = pairingContainerId(rawBaseUrl)
    val pairedHumanId = pairingHumanAgentId(rawBaseUrl)
    // A project that was paired with a code never goes back to another way in.
    val paired = _uiState.value.containers.filter { it.pairing != null }
    val here = baseUrl.substringAfter("://")
    if (paired.any { it.id == pairedContainerId || it.addresses.any { url -> PairedAddress.shown(url).removePrefix("https://") == here } }) {
        connectEnded { it.copy(connectAttempt = it.connectAttempt + 1, connectError = NEEDS_A_CODE, connectNeedsToken = false, connectFailure = null) }
        return false
    }
    // The checklist stays while "Try again" runs for the SAME code or address; any other connect
    // closes it. A connect that ends after a newer one started does not change the screen (below),
    // so a late answer can never show the old address over a new pairing, in either order.
    var attempt = 0
    _uiState.update {
        attempt = it.connectAttempt + 1
        it.copy(
            connectAttempt = attempt,
            connecting = true,
            connectError = null,
            connectNeedsToken = false,
            connectFailure = it.connectFailure?.takeIf { failure -> failure.draft == rawBaseUrl },
        )
    }
    val outcome = runCatching {
        val listed = if (trimmedToken != null) {
            api.listContainersWithBearer(baseUrl, trimmedToken).containers
        } else {
            api.listContainers(baseUrl).containers
        }
        require(listed.isNotEmpty()) { "No Embodent container was found at this address." }
        val free = listed.filter { dto -> paired.none { it.id == dto.id } }
        require(free.isNotEmpty()) { NEEDS_A_CODE }
        // The QR is a capability for ONE project (iOS `payload.containerId` parity):
        // select it as primary; manual entry has no id and takes the first. Taking
        // `first()` unconditionally made scanning a second project on the same box
        // a silent no-op — same host, same first container, upsert deduped it away.
        val primary = free.firstOrNull { it.id == pairedContainerId } ?: free.first()
        val snapshot = AppScreen.ask {
            if (trimmedToken != null) {
                api.getSnapshotWithBearer(baseUrl, primary.id, trimmedToken)
            } else {
                api.getSnapshot(baseUrl, primary.id)
            }
        }
        Triple(free, primary, snapshot)
    }
    return outcome.fold(
        onSuccess = { (listed, primary, snapshot) ->
            // A newer connect is on its way: this pairing is saved, but the newer one's end sets the
            // screen, and this project is not marked as opened, so a restart does not open it either.
            val newest = _uiState.value.connectAttempt == attempt
            // A token-less connect (scan/manual re-pair of an already-authed host)
            // means "no NEW credential", never "clear": set(null) DELETES the host's
            // registry entry, which silently de-authed the app on every re-scan —
            // the next probe went headerless into the perimeter and the container
            // showed "unreachable".
            trimmedToken?.let { token ->
                BearerTokens.set(baseUrl, token)
                remoteUrl?.let { BearerTokens.set(it, token) }
            }
            // The operator named in the QR, verified against the snapshot. Without one (manual
            // entry) the project's saved person stays, else the PairedPerson rule finds them.
            val humans = snapshot.agents.filter { it.kind == "human" }
            val scanned = humans.firstOrNull { it.id == pairedHumanId }
            // One pairing stores EVERY project the portal lists (iOS `for dto in listed`
            // parity — a cloud Embodent brings in all its projects),
            // preserving local edits (rename, remote, resolved human) on re-pair.
            // Primary is opened now (if this is the newest connect), so it sorts to the top of the list.
            val existingById = _uiState.value.containers.associateBy { it.id }
            val serverToken = _uiState.value.containers.filter { baseUrl in it.addresses }.firstNotNullOfOrNull { it.accessToken }
            var containers = _uiState.value.containers
            fun project(dto: ContainerDto): StoredContainer {
                val prev = existingById[dto.id]
                val isPrimary = dto.id == primary.id
                return StoredContainer(
                    id = dto.id,
                    displayName = prev?.displayName ?: dto.name,
                    baseUrl = baseUrl,
                    humanAgentId = prev?.humanAgentId,
                    humanAlias = prev?.humanAlias,
                    lastOpenedAt = if (isPrimary && newest) System.currentTimeMillis() else prev?.lastOpenedAt ?: 0,
                    remoteBaseUrl = remoteUrl ?: prev?.remoteBaseUrl,
                    // A new project of a server that has a sign-in gets that sign-in, also on a re-pair without one.
                    accessToken = trimmedToken ?: prev?.accessToken ?: serverToken,
                    personSource = prev?.personSource,
                )
            }
            val primaryStored = project(primary).let { saved ->
                val current = if (humans.any { it.id == saved.humanAgentId }) saved else saved.copy(humanAgentId = null)
                if (scanned != null) PairedPerson.acting(current, scanned, PersonSource.Confirmed) else PairedPerson.withPerson(current, snapshot, containers)
            }
            val others = listed.filterNot { it.id == primary.id }.map(::project)
            val corrected = PairedPerson.corrected(others, existingById[primary.id], primaryStored).associateBy { it.id }
            // The same person uses the whole server: a project with no name yet gets it, and the
            // first open finds the person by it (iOS `storeProject` parity). A name that is there stays.
            val name = primaryStored.humanAlias.takeIf {
                primaryStored.personSource == PersonSource.Confirmed || primaryStored.personSource == PersonSource.NameMatch
            }
            for (stored in others.asReversed()) {
                containers = persistContainer(
                    corrected[stored.id]
                        ?: if (stored.humanAgentId == null && stored.humanAlias == null) stored.copy(humanAlias = name) else stored,
                )
            }
            containers = persistContainer(primaryStored)
            if (!newest) {
                // `true` keeps "Signed in" for a GitHub sign-in whose token is saved (DeviceAuthActions).
                _uiState.update { it.copy(containers = containers) }
                return true
            }
            _uiState.update {
                it.copy(
                    containers = containers,
                    selectedContainer = primaryStored,
                    snapshot = snapshot,
                    catchUp = null,
                    route = AppRoute.Workspace,
                    connecting = false,
                    connectNeedsToken = false,
                    connectDraft = null,
                    connectFailure = null,
                    selectedTab = WorkspaceTab.Home,
                )
            }
            startPolling()
            refreshAccess()
            true
        },
        onFailure = { err ->
            // A newer connect is on its way: its own end sets the screen.
            if (_uiState.value.connectAttempt != attempt) return false
            if (isAuthRequired(err)) {
                // Item-1 UX: scan/enter -> token prompt only when the perimeter asks.
                connectEnded {
                    it.copy(
                        connectNeedsToken = true,
                        connectDraft = rawBaseUrl,
                        connectFailure = null,
                        connectError = if (trimmedToken == null) {
                            "This Embodent is protected — sign in with GitHub or enter its access token to connect."
                        } else {
                            "That access token wasn't accepted. Check it and try again."
                        },
                    )
                }
            } else {
                android.util.Log.w("OrchaApp", "connect failed", err)
                val reason = ConnectionErrorCopy.knownReason(err)
                connectEnded {
                    it.copy(
                        connectError = reason ?: friendlyConnectionError(),
                        connectFailure = if (reason != null) null
                            else ConnectFailure(pairingBaseUrl(rawBaseUrl), rawBaseUrl, trimmedToken),
                    )
                }
            }
            false
        },
    )
}

override fun openContainer(id: String) {
    val selected = _uiState.value.containers.firstOrNull { it.id == id } ?: return
    val switching = _uiState.value.selectedContainer?.id != id
    val touched = selected.copy(lastOpenedAt = System.currentTimeMillis())
    val containers = persistContainer(touched)
    if (switching) cancelRunStream()
    _uiState.update {
        it.copy(
            containers = containers,
            selectedContainer = touched,
            snapshot = if (switching) null else it.snapshot,
            catchUp = if (switching) null else it.catchUp,
            selectedTask = if (switching) null else it.selectedTask,
            selectedRequest = if (switching) null else it.selectedRequest,
            selectedAgent = if (switching) null else it.selectedAgent,
            selectedRun = if (switching) null else it.selectedRun,
            taskMessages = if (switching) emptyList() else it.taskMessages,
            taskRuns = if (switching) emptyList() else it.taskRuns,
            agentRuns = if (switching) emptyList() else it.agentRuns,
            conversation = if (switching) null else it.conversation,
            turns = if (switching) emptyList() else it.turns,
            route = AppRoute.Workspace,
            selectedTab = WorkspaceTab.Home,
            error = null,
            qaStack = emptyList(), qaReturnTaskId = null,
        )
    }
    refreshSelected()
    startPolling()
}

/** A tap on a Home Screen widget: Home of its project, with nothing open over it. An unknown project changes nothing. */
fun openHome(id: String) {
    if (_uiState.value.containers.none { it.id == id }) return
    openContainer(id)
    showWorkspace()
    _uiState.update { it.copy(homeOpened = it.homeOpened + 1) }
}

/** "Is that you?" answered: the open project acts as [person] from now on, and the question goes away. */
fun confirmPerson(person: AgentDto) {
    val selected = _uiState.value.selectedContainer ?: return
    val known = PairedPerson.acting(selected, person, PersonSource.Confirmed)
    PairedPerson.corrected(PairedPerson.onSameServer(selected, _uiState.value.containers), selected, known).forEach(::persistContainer)
    val containers = persistContainer(known)
    _uiState.update { it.copy(containers = containers, selectedContainer = known) }
    refreshSelected() // their requests are on the screen from now on, so they are seen
}

override fun refreshSelected() { loadSelected() }

override fun pollSelected() { loadSelected(rereadPages = false) }

/**
 * [refreshSelected] that hands back its load, so a pull can wait for it (iPhone `.refreshable`).
 *
 * [rereadPages] also reads the "Load more" pages again, so a task past the snapshot's 1000 rows shows what
 * the person just changed. The 30-second poll passes false: it reads the snapshot only.
 */
fun loadSelected(rereadPages: Boolean = true): Job? {
    val selected = _uiState.value.selectedContainer ?: return null
    fun isStillSelected(st: OrchaUiState = _uiState.value): Boolean =
        st.selectedContainer?.id == selected.id && st.route != AppRoute.Containers

    return scope.launch {
        _uiState.update { st -> if (isStillSelected(st)) st.copy(loading = true, error = null) else st }
        runCatching {
            fetchContainerSnapshot(selected.baseUrl, selected.id)
        }.onSuccess { snapshot ->
            if (!isStillSelected()) return@onSuccess
            val current = _uiState.value.selectedContainer ?: return@onSuccess
            val upgraded = PairedPerson.withPerson(current, snapshot, _uiState.value.containers)
            val updatedContainers = if (upgraded != current) persistContainer(upgraded) else null
            _uiState.update { state ->
                if (!isStillSelected(state)) return@update state
                state.copy(
                    containers = updatedContainers ?: state.containers,
                    selectedContainer = if (upgraded != current) upgraded else state.selectedContainer,
                    snapshot = snapshot,
                    selectedTask = state.selectedTask?.let { task -> snapshot.tasks.firstOrNull { it.id == task.id } ?: task },
                    selectedRequest = state.selectedRequest?.let { request -> snapshot.requests.firstOrNull { it.id == request.id } ?: request },
                    selectedAgent = state.selectedAgent?.let { agent -> snapshot.agents.firstOrNull { it.id == agent.id } ?: agent },
                    loading = false,
                )
            }
            refreshAccess()
            if (rereadPages) rereadTaskPages(snapshot)
        }.onFailure { err ->
            if (!isStillSelected()) return@onFailure
            attemptRemoteFailover(selected, err)
        }
    }
}

/** Reads the tasks past [snapshot] again, for the Tasks tab rows and for the open task page. */
private suspend fun rereadTaskPages(snapshot: ContainerSnapshot) {
    val pages = taskPages ?: return
    val open = _uiState.value.selectedContainer ?: return
    val rows = pages.reread(open, snapshot.tasks, _uiState.value.selectedTask?.id)
    _uiState.update { st ->
        val task = st.selectedTask
        // The snapshot row is the newer one for a task that is in it.
        if (task == null || st.selectedContainer?.id != open.id || st.snapshot?.tasks.orEmpty().any { it.id == task.id }) st
        else st.copy(selectedTask = rows.firstOrNull { it.id == task.id } ?: task)
    }
}

}

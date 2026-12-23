package io.openorcha.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ContainerSnapshot
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.ConversationDto
import io.openorcha.mobile.data.ModelDto
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.OrchaServerAddress
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.RunStream
import io.openorcha.mobile.data.RunStreamEvent
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.data.TurnDto
import io.openorcha.mobile.domain.Paging
import io.openorcha.mobile.domain.RunFeed
import io.openorcha.mobile.domain.RunFeedRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Coordinates Android UI state through focused action modules. */
internal class OrchaViewModel(application: Application) : AndroidViewModel(application),
    ContainerNavigationActions,
    TaskAndAgentDetailActions,
    RunAndConversationActions,
    TaskAndRequestHumanActions,
    AgentAndWorkspaceHumanActions,
    ChatSendActions,
    GitHubHubActions,
    QualityNavActions,
    DeviceAuthActions,
    AlertActions,
    OrchaViewModelSupport {
    override val store = ContainerStore(application)
    override val api = OrchaApiClient()
    override val json = Json { ignoreUnknownKeys = true }
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession = DeviceAuthSession()

    /** Workflows tab state (design #373): list, open detail and unresolved operation outlive tab switches. */
    val workflows by lazy { WorkflowsController(viewModelScope, api, application) }

    /** Quality read state: per project, in memory while the app is open. A screen on view starts each load. */
    val quality by lazy {
        QualityController(io.openorcha.mobile.data.QaApiReads(api) { _uiState.value.selectedContainer?.baseUrl.orEmpty() })
    }

    override val _uiState = MutableStateFlow(
        OrchaUiState(
            containers = store.load(),
            themeMode = runCatching {
                io.openorcha.mobile.ui.theme.ThemeMode.valueOf(
                    store.loadThemeMode().replaceFirstChar { it.uppercase() },
                )
            }.getOrDefault(io.openorcha.mobile.ui.theme.ThemeMode.Auto),
            skinMode = io.openorcha.mobile.ui.theme.SkinMode.fromStorageValue(store.loadSkinMode()),
            alertsEnabled = store.loadAlertsEnabled(),
        ),
    )
    val uiState: StateFlow<OrchaUiState> = _uiState

    private val alerts = NeedsYouAlerts(application, store)

    /** The Settings switch. The caller has the permission when [on] is true. */
    fun setAlertsEnabled(on: Boolean) {
        alerts.setEnabled(on)
        _uiState.update { it.copy(alertsEnabled = on) }
    }

    init {
        // Device-token auth: re-seed the in-memory bearer registry every stored
        // container's token rides on -- the Ktor request seam in
        // `OrchaHttpClient.kt` has nothing else to consult after a process restart.
        io.openorcha.mobile.data.BearerTokens.seed(_uiState.value.containers)
        val first = _uiState.value.containers.firstOrNull()
        if (first != null) openContainer(first.id) else probeContainers()
        followAlerts()
    }

    /**
     * Project data counts as seen only while the app is on screen: the 30-second refresh can also
     * run for a while after the person left the app, and those items must still alert.
     */
    private fun followAlerts() {
        scope.launch {
            combine(_uiState.map { it.snapshot }.distinctUntilChanged { a, b -> a === b }, NeedsYouAlerts.appOpen, ::Pair)
                .collect { (snapshot, open) ->
                    val selected = _uiState.value.selectedContainer
                    if (open && snapshot != null && snapshot.container.id == selected?.id) alerts.markSeen(snapshot, selected)
                    settleAlert()
                }
        }
        scope.launch {
            _uiState.map { it.containers.map { c -> c.id } }.distinctUntilChanged().drop(1)
                .collect { alerts.forgetAllExcept(_uiState.value.containers) }
        }
    }

    override val scope get() = viewModelScope
}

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
import io.openorcha.mobile.domain.WorkspaceDigest
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    /** Tasks read past the snapshot's 1000 rows: kept while a task or another screen is open, cleared by pull to refresh. */
    override val taskPages by lazy { TaskPagesController(viewModelScope) }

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

    override fun refreshAccess() {
        val open = _uiState.value.selectedContainer ?: return
        scope.launch { AgentSliceStore.refreshMe(api, open.baseUrl, open.id) }
    }

    private val widgets = io.openorcha.mobile.widget.Widgets(application, store)
    private val seen = io.openorcha.mobile.data.SeenStore(application)

    /** Summaries that the phone makes itself (Gemini Nano). No text for them goes to a server. */
    val assist = PhoneAssist(
        io.openorcha.mobile.data.GeminiNano(), viewModelScope,
        onHeadline = { id, headline, digest ->
            // The model needs seconds: a plan can be approved in that time, and then the headline is already old.
            viewModelScope.launch {
                val now = _uiState.value.snapshot?.takeIf { it.container.id == id } ?: return@launch
                val same = withContext(Dispatchers.Default) { WorkspaceDigest.waiting(WorkspaceDigest.make(now)) == WorkspaceDigest.waiting(digest) }
                if (same) widgets.headline(id, headline)
            }
        },
        offerHidden = seen.offerHidden(), saveOfferHidden = seen::hideOffer,
    )
    private val alerts = NeedsYouAlerts(application, store, widgets)

    override fun signedOut(projectId: String) = widgets.signedOut(projectId)

    /** The Settings switch. The caller has the permission when [on] is true. */
    fun setAlertsEnabled(on: Boolean) {
        alerts.setEnabled(on)
        _uiState.update { it.copy(alertsEnabled = on) }
    }

    /** Settings, "Send test alert". */
    fun sendTestAlert() = alerts.sendTest(_uiState.value.snapshot, _uiState.value.selectedContainer)

    init {
        // Device-token auth: re-seed the in-memory bearer registry every stored
        // container's token rides on -- the Ktor request seam in
        // `OrchaHttpClient.kt` has nothing else to consult after a process restart.
        io.openorcha.mobile.data.BearerTokens.seed(_uiState.value.containers)
        val first = _uiState.value.containers.firstOrNull()
        if (first != null) openContainer(first.id) else probeContainers()
        scope.launch {
            io.openorcha.mobile.data.PairedLinks.problems.collect { problems ->
                problems.keys.forEach(::signedOut)
                _uiState.update { it.copy(pairProblems = problems) }
            }
        }
        scope.launch { followAlerts(alerts) }
        scope.launch { followWidgets(widgets) }
        scope.launch { followLooks(seen, assist, widgets) }
    }

    override val scope get() = viewModelScope
}

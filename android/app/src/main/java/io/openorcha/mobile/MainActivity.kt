package io.openorcha.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.openorcha.mobile.ui.components.rememberToastHost
import io.openorcha.mobile.ui.components.LocalPortalLinkHandler
import io.openorcha.mobile.ui.components.PortalLinkHandler
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.domain.GitHubHubKind
import io.openorcha.mobile.domain.GitHubIssueDetailPhase
import io.openorcha.mobile.domain.GitHubPullDetailPhase
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import io.openorcha.mobile.alerts.AppScreen
import io.openorcha.mobile.alerts.NeedsYouAlerts
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.ui.AgentSliceStore
import io.openorcha.mobile.ui.AppRoute
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.LocalPhoneAssist
import io.openorcha.mobile.ui.OrchaViewModel
import io.openorcha.mobile.ui.screens.AgentDetailScreen
import io.openorcha.mobile.ui.screens.ContainersHomeScreen
import io.openorcha.mobile.ui.screens.ConversationScreen
import io.openorcha.mobile.ui.screens.CreateTaskScreen
import io.openorcha.mobile.ui.screens.GitHubHubScreen
import io.openorcha.mobile.ui.screens.GitHubIssueDetailScreen
import io.openorcha.mobile.ui.screens.GitHubPullDetailScreen
import io.openorcha.mobile.ui.screens.ManualConnectScreen
import io.openorcha.mobile.ui.screens.RequestDetailScreen
import io.openorcha.mobile.ui.screens.RunDetailScreen
import io.openorcha.mobile.ui.screens.ScannerScreen
import io.openorcha.mobile.ui.screens.SettingsScreen
import io.openorcha.mobile.ui.screens.TaskDetailScreen
import io.openorcha.mobile.ui.screens.TaskThreadScreen
import io.openorcha.mobile.ui.screens.WorkspaceScreen
import io.openorcha.mobile.ui.theme.OrchaTheme

/** The screens that belong to no open project. */
private val OUTSIDE_A_PROJECT = setOf(AppRoute.Containers, AppRoute.Scanner, AppRoute.AddContainer, AppRoute.Settings)

class MainActivity : ComponentActivity() {
    private val viewModel: OrchaViewModel by viewModels()

    /**
     * The manifest lists the changes that Compose follows by itself (light or dark, text size, rotation), so the
     * activity stays, and with it each open sheet and the text typed in it. Only the system bars need a new look.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppScreen.shown() // before onStart: a tapped alert asks for the project from here
        routeAuthCallback(intent)
        // A Quality link that started the app applies one time: not again when the system
        // re-creates the activity (rotation, theme change) with the same intent.
        if (savedInstanceState == null) {
            routeQualityLink(intent)
            // Reopened from the recents list, Android sends the first intent again: not a new tap.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                routeAlert(intent)
                routeWidget(intent)
            }
        }
        // The phone can get or lose its model while the app is away.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.assist.refresh() } }
        enableEdgeToEdge()
        setContent {
            val state by viewModel.uiState.collectAsState()
            OrchaTheme(mode = state.themeMode, skin = state.skinMode) {
                // Snackbar feedback for every VM toast ("Task verified", "Answer sent", …)
                val snackbarHost = rememberToastHost(state.toast, viewModel::clearToast)
                // A GitHub Start (hub list, or either detail screen) hands back the
                // created/already-tracked task; navigate to it once, mirroring iOS's
                // `navigationDestination(item: $startedTaskId)`.
                LaunchedEffect(state.githubStarted) {
                    val started = state.githubStarted
                    if (started != null) {
                        viewModel.clearGithubStarted()
                        viewModel.openTask(started.taskId)
                    }
                }
                // Predictive/system back navigates the internal route stack (IA doc §3):
                // detail → tab root → containers home → (system default exits).
                // A project that needs a new pairing: that screen stands in for all of its pages.
                val pairAgain = state.selectedContainer?.takeIf { state.route !in OUTSIDE_A_PROJECT }?.let { open -> state.pairProblems[open.id]?.let { open to it } }
                BackHandler(enabled = state.route != AppRoute.Containers) {
                    if (pairAgain != null) viewModel.showContainers() else when (state.route) {
                        AppRoute.TaskThread -> viewModel.backToTaskDetail()
                        AppRoute.RunDetail -> if (!viewModel.backFromRun()) {
                            state.selectedAgent?.let { viewModel.openAgent(it.id) } ?: viewModel.showWorkspace()
                        }
                        AppRoute.Conversation ->
                            state.selectedAgent?.let { viewModel.openAgent(it.id) } ?: viewModel.showWorkspace()
                        AppRoute.GitHubIssueDetail, AppRoute.GitHubPullDetail -> viewModel.backFromGithubItem()
                        AppRoute.TaskDetail, AppRoute.RequestDetail -> viewModel.backFromDetail()
                        AppRoute.AgentDetail, AppRoute.CreateTask, AppRoute.GitHubHub -> viewModel.showWorkspace()
                        AppRoute.Quality, AppRoute.QaRun, AppRoute.QaFinding, AppRoute.QaDraft, AppRoute.QaRequest,
                        AppRoute.QaUnavailable -> viewModel.qaBack()
                        AppRoute.Settings -> viewModel.closeSettings()
                        AppRoute.Workspace, AppRoute.AddContainer, AppRoute.Scanner ->
                            viewModel.showContainers()
                        AppRoute.Containers -> Unit
                    }
                }
                val workspaceState = rememberSaveableStateHolder()
                val workflowsState by viewModel.workflows.state.collectAsState()
                val workflowTitles = remember(workflowsState.loaded, workflowsState.support) {
                    if (workflowsState.support == io.openorcha.mobile.ui.WorkflowSupport.Unsupported) null
                    else workflowsState.loaded.associate { it.id to it.title }
                }
                // Portal-link chips anywhere (threads, chat, requests) open in-app screens.
                val portalLinks = PortalLinkHandler(
                    baseUrl = state.selectedContainer?.shownAddress,
                    onTask = viewModel::openTask,
                    onRequest = viewModel::openRequest,
                    onAgent = { ref -> state.snapshot?.agents?.firstOrNull { it.id == ref || it.alias == ref }?.let { viewModel.openAgent(it.id) } },
                    onQuality = { target -> openQualityChip(viewModel, target) },
                    onGitHubPull = { n -> viewModel.openGithubItemFromLink(n, pull = true) },
                    onGitHubIssue = { n -> viewModel.openGithubItemFromLink(n, pull = false) },
                    onWorkflows = { place -> openWorkflowChip(viewModel, place) },
                    workflows = workflowTitles,
                    onComputerOnly = viewModel::pageIsOnTheComputer.takeIf { state.selectedContainer?.pairing != null },
                )
                val meByProject by AgentSliceStore.me.collectAsState()
                val access = Access.of(
                    me = state.selectedContainer?.let { meByProject[it.id] },
                    pairedRole = state.snapshot?.agents?.firstOrNull { it.id == state.selectedContainer?.humanAgentId }?.memberRole,
                )
                CompositionLocalProvider(LocalPortalLinkHandler provides portalLinks, LocalAccess provides access, LocalPhoneAssist provides viewModel.assist) {
                Box(Modifier.fillMaxSize().paletteChromeBackground()) {
                state.computerChange?.let { io.openorcha.mobile.ui.screens.ComputerChangeDialog(it.projectName, viewModel::answerComputerChange) }
                state.removeOnComputer.firstOrNull()?.let { io.openorcha.mobile.ui.screens.RemoveOnComputerDialog(it, viewModel::removeOnComputerSeen) }
                if (pairAgain != null) io.openorcha.mobile.ui.screens.PairAgainScreen(
                    problem = pairAgain.second,
                    projectName = pairAgain.first.displayName,
                    onBack = viewModel::showContainers,
                    onScan = { viewModel.pairAgain(pairAgain.first.id, scan = true) },
                    onEnterCode = { viewModel.pairAgain(pairAgain.first.id, scan = false) },
                    onTryAgain = { viewModel.tryPairedAgain(pairAgain.first.id) },
                ) else when (state.route) {
                    AppRoute.Containers -> ContainersHomeScreen(
                        state = state,
                        onAdd = viewModel::showAddContainer,
                        onScan = viewModel::showScanner,
                        onOpen = viewModel::openContainer,
                        onForget = viewModel::forgetContainer,
                        onRename = viewModel::renameContainer,
                        onRefresh = viewModel::probeContainers,
                        onSettings = viewModel::showSettings,
                    )

                    AppRoute.Scanner -> ScannerScreen(
                        onBack = viewModel::showContainers,
                        onPayload = viewModel::connectScanned,
                        onManualEntry = viewModel::showAddContainer,
                    )

                    AppRoute.AddContainer -> ManualConnectScreen(
                        state = state,
                        onBack = {
                            viewModel.resetDeviceAuth()
                            viewModel.showContainers()
                        },
                        onScan = viewModel::showScanner,
                        onConnect = { viewModel.connectManual(it) },
                        onSignIn = { viewModel.signInWithGitHub(this@MainActivity) },
                        onConnectWithToken = { rawBaseUrl, token -> viewModel.connectWithAccessToken(rawBaseUrl, token) },
                        onPair = { address, code -> viewModel.connectManual(address, code = code) },
                        onRetry = viewModel::retryConnect,
                        onDismissFailure = viewModel::dismissConnectFailure,
                    )

                    AppRoute.Settings -> SettingsScreen(
                        state = state,
                        onBack = viewModel::closeSettings,
                        onTheme = viewModel::setThemeMode,
                        onSkin = viewModel::setSkinMode,
                        onOpen = viewModel::openContainer,
                        onForget = viewModel::forgetContainer,
                        onAdd = viewModel::showAddContainer,
                        onSetRemoteUrl = viewModel::setRemoteUrl,
                        onSetAccessToken = viewModel::setContainerAccessToken,
                        onSignInAgain = { id ->
                            viewModel.beginSignInAgain(id)
                            viewModel.signInWithGitHub(this@MainActivity)
                        },
                        onPairAgain = { viewModel.pairAgain(it, scan = true) },
                        onSetWakes = viewModel::setWakes,
                        onOpenTask = viewModel::openTask,
                        onRepoChanged = { viewModel.refreshSelected() },
                        onIconChanged = { viewModel.refreshSelected(); viewModel.probeContainers() },
                        onTaskDefaultsChanged = viewModel::refreshSelected,
                        onAlerts = viewModel::setAlertsEnabled,
                        onTestAlert = viewModel::sendTestAlert,
                    )

                    // Keep the workspace's saved UI state (tab filters, request lens, scroll) while a
                    // detail screen is open, so back returns to the same view — per project.
                    AppRoute.Workspace -> workspaceState.SaveableStateProvider("workspace-${state.selectedContainer?.id}") {
                        // Synced prefs (iOS parity): pull the server's theme/skin when a workspace opens.
                        LaunchedEffect(state.selectedContainer?.baseUrl) {
                            val base = state.selectedContainer?.baseUrl ?: return@LaunchedEffect
                            io.openorcha.mobile.ui.screens.InboxPrefsSync.pull(
                                base, state.themeMode, state.skinMode, viewModel::setThemeMode, viewModel::setSkinMode,
                            )
                        }
                        // A tapped widget shows Home: a page or sheet that was open over it closes.
                        androidx.compose.runtime.key(state.homeOpened) { WorkspaceScreen(
                            state = state,
                            onBack = viewModel::showContainers,
                            onRefresh = viewModel::refreshSelected,
                            onForget = viewModel::forgetSelectedContainer,
                            onSettings = viewModel::showSettings,
                            onTab = viewModel::selectTab,
                            onOpenTask = viewModel::openTask,
                            onOpenRequest = viewModel::openRequest,
                            onOpenAgent = viewModel::openAgent,
                            onCreateTask = viewModel::showCreateTask,
                            onDecidePlanFor = viewModel::decidePlanById,
                            onVerifyFor = viewModel::verifyTaskById,
                            onSetWakes = viewModel::setWakes,
                            onOpenGithubHub = viewModel::showGithubHub,
                            onSearchQueryChange = viewModel::setSearchQuery,
                            onSwitchProject = viewModel::openContainer,
                            onConfirmPerson = viewModel::confirmPerson,
                            workflows = viewModel.workflows,
                            quality = viewModel.quality,
                            taskPages = viewModel.taskPages,
                            onOpenQuality = { open -> openQuality(viewModel, state.selectedContainer?.id, open, returnTaskId = null) },
                            onDismissCatchUp = viewModel::dismissCatchUp,
                            onPairWithCode = viewModel::pairAgain,
                        ) }
                    }

                    AppRoute.Quality, AppRoute.QaRun, AppRoute.QaFinding, AppRoute.QaDraft, AppRoute.QaRequest,
                    AppRoute.QaUnavailable -> {
                        val cid = state.selectedContainer?.id
                        val screen = state.qaStack.lastOrNull()
                        if (cid == null || screen == null) {
                            LaunchedEffect(Unit) { viewModel.showWorkspace() }
                        } else {
                            io.openorcha.mobile.ui.screens.QualityHost(
                                screen = screen,
                                controller = viewModel.quality,
                                containerId = cid,
                                onOpen = viewModel::qaOpen,
                                onOpenTask = viewModel::openTask,
                                onBack = viewModel::qaBack,
                                waitingAsk = { agentId ->
                                    io.openorcha.mobile.domain.QaRules.waitingAsk(
                                        state.snapshot?.requests.orEmpty(),
                                        agentId,
                                        state.selectedContainer?.humanAgentId,
                                    )
                                },
                                onOpenAsk = viewModel::openRequest,
                                landing = io.openorcha.mobile.ui.screens.QaLandingActions(
                                    projectName = state.selectedContainer?.displayName,
                                    onOpenQuality = { viewModel.qaShow(listOf(io.openorcha.mobile.domain.QaScreen.Quality), state.qaReturnTaskId) },
                                    onSignIn = {
                                        viewModel.beginSignInAgain(cid)
                                        viewModel.signInWithGitHub(this@MainActivity)
                                    },
                                ),
                            )
                        }
                    }

                    AppRoute.TaskDetail -> TaskDetailScreen(
                        state = state,
                        onBack = viewModel::backFromDetail,
                        onRefresh = viewModel::refreshSelectedTask,
                        onOpenThread = viewModel::openThread,
                        onOpenTask = viewModel::openTask,
                        onPrepareClose = viewModel::fetchCloseImplications,
                        onCancelTask = viewModel::cancelSelectedTask,
                        onVerify = viewModel::verifySelectedTask,
                        onDecidePlan = viewModel::decideSelectedPlan,
                        onOpenRun = viewModel::openRun,
                        onSendMessage = viewModel::sendTaskMessage,
                        onTaskChanged = viewModel::refreshSelected,
                        onLoadPage = { listOfNotNull(viewModel.loadSelected(), viewModel.loadSelectedTask()) },
                        quality = viewModel.quality,
                        onOpenQuality = { open -> openQuality(viewModel, state.selectedContainer?.id, open, returnTaskId = state.selectedTask?.id) },
                        membership = run {
                            val ws = viewModel.workflows.state.collectAsState().value
                            val tid = state.selectedTask?.id
                            LaunchedEffect(tid) { tid?.let { viewModel.workflows.resolveMembership(it) } }
                            tid?.let { ws.let { _ -> viewModel.workflows.membership(it) } }
                        },
                        onRefreshMembership = {
                            state.selectedTask?.id?.let { tid ->
                                // One read per pull: the forced check reads the member's workflow too; only a
                                // task in a loaded workflow (no check started) needs the workflow refresh.
                                listOfNotNull(
                                    viewModel.workflows.resolveMembership(tid, force = true)
                                        ?: viewModel.workflows.membershipOf(tid)?.let { w -> viewModel.workflows.refreshMembershipWorkflow(w.id, tid) },
                                )
                            } ?: emptyList()
                        },
                        workflowStale = viewModel.workflows.state.collectAsState().value.listStale,
                        workflowMembershipSheet = state.selectedTask?.id?.let { tid ->
                            { dismiss ->
                                io.openorcha.mobile.ui.screens.WorkflowMembershipMenuSheet(
                                    controller = viewModel.workflows,
                                    onAdd = { wid ->
                                        viewModel.workflows.openImportWith(wid, tid)
                                        viewModel.showWorkspace()
                                        viewModel.selectTab(io.openorcha.mobile.ui.WorkspaceTab.Workflows)
                                    },
                                    onDismiss = dismiss,
                                )
                            }
                        },
                        onOpenTaskControls = state.selectedTask?.id?.let { tid ->
                            viewModel.workflows.membershipOf(tid)?.let { w ->
                                {
                                    viewModel.workflows.openTaskControls(w.id, tid)
                                    viewModel.showWorkspace()
                                    viewModel.selectTab(io.openorcha.mobile.ui.WorkspaceTab.Workflows)
                                }
                            }
                        },
                        taskAuthority = state.selectedTask?.let { t ->
                            { switches ->
                                io.openorcha.mobile.ui.screens.TaskAuthoritySection(
                                    controller = viewModel.workflows,
                                    taskId = t.id,
                                    workflowTask = viewModel.workflows.membershipOf(t.id)?.tasks?.firstOrNull { it.id == t.id },
                                    isRoot = t.isRoot,
                                    finished = t.status in setOf("completed", "cancelled"),
                                    switches = switches,
                                )
                            }
                        },
                    )

                    AppRoute.TaskThread -> TaskThreadScreen(
                        state = state,
                        onBack = viewModel::backToTaskDetail,
                        onRefresh = viewModel::refreshSelectedTask,
                        onSendMessage = viewModel::sendTaskMessage,
                        onLoadEarlier = viewModel::loadEarlierMessages,
                        onOpenTask = viewModel::openTask,
                    )

                    AppRoute.RequestDetail -> RequestDetailScreen(
                        state = state,
                        onBack = viewModel::backFromDetail,
                        onRespond = viewModel::respondSelectedRequest,
                        onClose = viewModel::closeSelectedRequest,
                        onNudge = viewModel::nudgeSelectedRequest,
                        onEscalate = viewModel::escalateSelectedRequest,
                        onAcceptTask = viewModel::acceptSelectedTaskRequest,
                        onRejectTask = viewModel::rejectSelectedTaskRequest,
                        onConvert = viewModel::convertSelectedRequest,
                        onOpenTask = viewModel::openTask,
                        onOpenRequest = viewModel::openRequest,
                        onOpenAgent = { ref -> state.snapshot?.agents?.firstOrNull { it.id == ref || it.alias == ref }?.let { viewModel.openAgent(it.id) } },
                        onResolved = viewModel::refreshSelected,
                        onRefresh = viewModel::loadSelected,
                    )

                    AppRoute.AgentDetail -> AgentDetailScreen(
                        state = state,
                        onBack = viewModel::showWorkspace,
                        onRefresh = viewModel::refreshAgentDetail,
                        onConversation = viewModel::openConversation,
                        onModel = viewModel::changeSelectedAgentModel,
                        onAutoWake = viewModel::changeSelectedAgentAutoWake,
                        onRetire = viewModel::retireSelectedAgent,
                        onRename = viewModel::renameSelectedAgent,
                        onOpenTask = viewModel::openTask,
                        onOpenRun = viewModel::openRun,
                        onOpenRequests = {
                            viewModel.selectTab(io.openorcha.mobile.ui.WorkspaceTab.Requests)
                            viewModel.showWorkspace()
                        },
                        onOpenAgent = viewModel::openAgent,
                    )

                    AppRoute.RunDetail -> RunDetailScreen(
                        state = state,
                        onBack = {
                            if (!viewModel.backFromRun()) {
                                if (state.selectedAgent != null) viewModel.openAgent(state.selectedAgent!!.id) else viewModel.showWorkspace()
                            }
                        },
                        onRefresh = viewModel::refreshRunLog,
                        onStop = viewModel::stopSelectedRun,
                        membership = run {
                            val ws = viewModel.workflows.state.collectAsState().value
                            val tid = state.selectedRun?.taskId
                            LaunchedEffect(tid) { tid?.let { viewModel.workflows.resolveMembership(it) } }
                            tid?.let { if (ws.containerId != null) viewModel.workflows.membership(it) else null }
                        },
                    )

                    AppRoute.Conversation -> ConversationScreen(
                        state = state,
                        onBack = {
                            if (state.selectedAgent != null) viewModel.openAgent(state.selectedAgent!!.id) else viewModel.showWorkspace()
                        },
                        onRefresh = viewModel::refreshConversation,
                        onSend = viewModel::sendConversationTurn,
                        onEnd = viewModel::endConversation,
                        onOpenRun = viewModel::openRun,
                        onOpenTask = viewModel::openTask,
                        onRetry = viewModel::takeFailedSendContent,
                        onPull = viewModel::pullConversation,
                    )

                    AppRoute.CreateTask -> CreateTaskScreen(
                        state = state,
                        onBack = viewModel::showWorkspace,
                        onCreate = viewModel::createTask,
                    )

                    AppRoute.GitHubHub -> GitHubHubScreen(
                        state = state,
                        onBack = viewModel::showWorkspace,
                        onSelectKind = viewModel::selectGithubHubKind,
                        onSelectFilter = viewModel::selectGithubHubFilter,
                        onRefresh = {
                            viewModel.loadGithubIssues()
                            viewModel.loadGithubPulls()
                        },
                        onOpenIssue = viewModel::openGithubIssue,
                        onOpenPull = viewModel::openGithubPull,
                        onStartIssue = { issue, agentId ->
                            viewModel.startGithubItem(
                                kind = GitHubHubKind.Issues, number = issue.number,
                                title = issue.title, bodyExcerpt = issue.bodyExcerpt, htmlUrl = issue.htmlUrl,
                                assigneeAgentId = agentId,
                            )
                        },
                        onStartPull = { pull, agentId ->
                            viewModel.startGithubItem(
                                kind = GitHubHubKind.Pulls, number = pull.number,
                                title = pull.title, bodyExcerpt = null, htmlUrl = pull.htmlUrl,
                                assigneeAgentId = agentId,
                            )
                        },
                        onPullsAuthorChange = viewModel::setGithubPullsAuthor,
                        onPullsQueryChange = viewModel::setGithubPullsQuery,
                        onSelectPullsInvolvement = viewModel::selectGithubPullsInvolvement,
                        onLoadMorePulls = viewModel::loadMoreGithubPulls,
                    )

                    AppRoute.GitHubIssueDetail -> GitHubIssueDetailScreen(
                        state = state,
                        onBack = viewModel::backFromGithubItem,
                        onOpenTask = viewModel::openTask,
                        onRefresh = viewModel::loadGithubIssueDetail,
                        onStart = { agentId ->
                            val issue = (state.githubIssueDetailPhase as? GitHubIssueDetailPhase.Loaded)?.issue
                            if (issue != null) {
                                viewModel.startGithubItem(
                                    kind = GitHubHubKind.Issues, number = issue.number,
                                    title = issue.title, bodyExcerpt = issue.bodyMarkdown.take(200), htmlUrl = issue.htmlUrl,
                                    assigneeAgentId = agentId,
                                )
                            }
                        },
                    )

                    AppRoute.GitHubPullDetail -> GitHubPullDetailScreen(
                        state = state,
                        onBack = viewModel::backFromGithubItem,
                        onOpenTask = viewModel::openTask,
                        onRefresh = viewModel::loadGithubPullDetail,
                        onStart = { agentId ->
                            val pull = (state.githubPullDetailPhase as? GitHubPullDetailPhase.Loaded)?.pull
                            if (pull != null) {
                                viewModel.startGithubItem(
                                    kind = GitHubHubKind.Pulls, number = pull.number,
                                    title = pull.title, bodyExcerpt = null, htmlUrl = pull.htmlUrl,
                                    assigneeAgentId = agentId,
                                )
                            }
                        },
                    )
                }
                SnackbarHost(
                    hostState = snackbarHost,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 90.dp),
                )
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppScreen.shown()
    }

    /** Always after onCreate and onNewIntent, so a tapped alert or link has already opened its project. */
    override fun onResume() {
        super.onResume()
        AppScreen.ready()
    }

    /**
     * The app goes to the background: resolves still inside their undo window go out now, so
     * closing the app cannot lose them. A rotation or theme change is not a background move.
     */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            AppScreen.left()
            io.openorcha.mobile.ui.screens.ResolveUndoStore.flushAll()
        }
    }

    /**
     * Device-token auth: `singleTask` (manifest) keeps one MainActivity instance,
     * so the GitHub sign-in Custom Tab's `orcha://auth/callback` redirect arrives
     * here rather than starting a second Activity on top of the in-flight flow.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        AppScreen.shown()
        routeAuthCallback(intent)
        routeQualityLink(intent)
        routeAlert(intent)
        routeWidget(intent)
    }

    /** A tap on a needs-you alert opens its task or request. */
    private fun routeAlert(intent: Intent?) {
        NeedsYouAlerts.targetOf(intent)?.let(viewModel::openFromAlert)
    }

    /** A tap on a Home Screen widget (`orcha://needs/<project id>`) opens Home of its project. */
    private fun routeWidget(intent: Intent?) {
        io.openorcha.mobile.widget.Widgets.projectOf(intent)?.let(viewModel::openHome)
    }

    /**
     * `orcha://qa/<cid>?view=…` (PRD 7.2): opens the Quality item in its project. Each
     * delivered intent applies one time. Any other link is left alone.
     */
    private fun routeQualityLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val link = io.openorcha.mobile.domain.QaLinks.parseOsLink(intent.dataString ?: return) ?: return
        openQualityOsLink(viewModel, link)
    }

    /**
     * `orcha://auth/...` belongs to the device-token flow -- hand it to the shared
     * [DeviceAuthSession] rather than routing it as a normal deep link. A stray
     * delivery (e.g. a relaunch from the recents tray after the session already
     * finished) is simply a no-op: [DeviceAuthSession.onCallback] only resumes a
     * suspend call that's actually waiting.
     */
    private fun routeAuthCallback(intent: Intent?) {
        val uri = intent?.data ?: return
        if (io.openorcha.mobile.ui.DeviceAuthSession.isAuthCallbackIntent(intent)) {
            viewModel.deviceAuthSession.onCallback(uri)
        }
    }
}

/**
 * Classic-skin radial background chrome (iOS `PaletteEnvironment` parity): two faint
 * brand radial gradients from `bgGrad1`/`bgGrad2` behind the whole app, honoring the
 * palette's `flatChrome` flag — Swiss/Minimal stay flat (the portal's `--bg-grad-*:
 * transparent`), Classic keeps the portal's glow. Painted on the root `Box`; each
 * screen's own `Scaffold(containerColor = Orcha.palette.bg)` currently paints an
 * opaque background over it, so this radial is architecturally in place but not
 * yet visible behind screen content — making it show through means moving every
 * screen's Scaffold to a transparent container color, out of this wave's scope
 * (root composable only).
 */
@Composable
private fun Modifier.paletteChromeBackground(): Modifier {
    val p = Orcha.palette
    val flat = p.flatChrome
    val bg = p.bg
    val grad1 = p.bgGrad1
    val grad2 = p.bgGrad2
    return this.background(bg).then(
        if (flat) {
            Modifier
        } else {
            Modifier.drawWithCache {
                // iOS PaletteEnvironment parity: fractional centers (0.15, 0.0) and
                // (1.0, 0.1) of the canvas, radii 500/450dp — resolved against the
                // actual draw size (radialGradient's `center` is pixel-absolute).
                val radius1 = 500.dp.toPx()
                val radius2 = 450.dp.toPx()
                val brush1 = Brush.radialGradient(
                    colors = listOf(grad1, Color.Transparent),
                    center = Offset(size.width * 0.15f, 0f),
                    radius = radius1,
                )
                val brush2 = Brush.radialGradient(
                    colors = listOf(grad2, Color.Transparent),
                    center = Offset(size.width * 1f, size.height * 0.1f),
                    radius = radius2,
                )
                onDrawBehind {
                    drawRect(brush1)
                    drawRect(brush2)
                }
            }
        },
    )
}

/**
 * A tap on the Home card, a QA row of Needs you or the task page's Quality section: sets the
 * filters the tap names, then shows the Quality screen it lands on. [returnTaskId] is the
 * task page the tap came from (Back from the last Quality screen returns to it); null = Home.
 */
private fun openQuality(
    viewModel: io.openorcha.mobile.ui.OrchaViewModel,
    containerId: String?,
    open: io.openorcha.mobile.ui.screens.QualityHomeOpen,
    returnTaskId: String?,
) {
    val screen = when (open) {
        is io.openorcha.mobile.ui.screens.QualityHomeOpen.Quality -> {
            if (containerId != null && open.filters != null) viewModel.quality.setFilters(containerId, open.filters)
            io.openorcha.mobile.domain.QaScreen.Quality
        }
        is io.openorcha.mobile.ui.screens.QualityHomeOpen.Request -> io.openorcha.mobile.domain.QaScreen.Request(open.id)
        is io.openorcha.mobile.ui.screens.QualityHomeOpen.Run -> io.openorcha.mobile.domain.QaScreen.Run(open.id)
    }
    viewModel.qaShow(listOf(screen), returnTaskId)
}

/**
 * A tap on a Quality link chip in message text (`/qa?view=…`). A section link selects that
 * section (and the Platform chip, when the link names one) and shows the Quality screen. An
 * item link opens the item; Back returns to the task page the chip was on, else Home.
 */
private fun openQualityChip(viewModel: io.openorcha.mobile.ui.OrchaViewModel, target: io.openorcha.mobile.domain.QaLinkTarget) {
    val state = viewModel.uiState.value
    val cid = state.selectedContainer?.id ?: return
    val onQuality = io.openorcha.mobile.ui.qaRoute(state.qaStack.lastOrNull()) == state.route && state.qaStack.isNotEmpty()
    val returnTaskId = when {
        onQuality -> state.qaReturnTaskId
        state.route == AppRoute.TaskDetail || state.route == AppRoute.TaskThread -> state.selectedTask?.id
        else -> null
    }
    // Only a section link changes the section: an item link opens just the item (as iOS).
    if (target is io.openorcha.mobile.domain.QaLinkTarget.Section) {
        viewModel.quality.setFilters(cid) { io.openorcha.mobile.domain.QaNav.filtersForLink(target, it) }
    }
    viewModel.qaShow(io.openorcha.mobile.domain.QaNav.forChip(target, state.qaStack, onQuality), returnTaskId)
}

/**
 * An OS link `orcha://qa/<cid>?…`: opens the project it names when this phone has paired it,
 * sets the section the link selects, then shows the item on top of Quality, so Back goes
 * Finding, Run, Quality, Home. A project this phone has not paired: the open project stays
 * and the screen says "This item is no longer available".
 */
private fun openQualityOsLink(viewModel: io.openorcha.mobile.ui.OrchaViewModel, link: io.openorcha.mobile.domain.QaOsLink) {
    val state = viewModel.uiState.value
    val entry = io.openorcha.mobile.domain.QaNav.forOsLink(link, state.selectedContainer?.id, state.containers.map { it.id }) ?: return
    if (entry.switchProject) viewModel.openContainer(entry.containerId)
    viewModel.quality.setFilters(entry.containerId) { io.openorcha.mobile.domain.QaNav.filtersForLink(entry.target, it) }
    viewModel.qaShow(io.openorcha.mobile.domain.QaNav.forLink(entry.target))
}

/** A workflow link in a message: the Workflows tab, one workflow on its part, or one of its tasks (row 388). */
private fun openWorkflowChip(viewModel: io.openorcha.mobile.ui.OrchaViewModel, place: io.openorcha.mobile.domain.PortalTarget.Workflows) {
    val workflows = viewModel.workflows
    val id = place.id
    val task = place.task
    when {
        id == null -> { workflows.closeWorkflow(); workflows.selectSegment(io.openorcha.mobile.ui.WorkflowsSegment.Workflows) }
        task != null -> workflows.openTaskControls(id, task)
        else -> {
            workflows.selectSegment(io.openorcha.mobile.ui.WorkflowsSegment.Workflows)
            workflows.openWorkflow(id, io.openorcha.mobile.ui.WorkflowDetailSegment.ofWebTab(place.tab))
        }
    }
    viewModel.showWorkspace()
    viewModel.selectTab(io.openorcha.mobile.ui.WorkspaceTab.Workflows)
}

package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.OrchaSelectors
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.WorkspaceTab
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.OrchaCard
import io.openorcha.mobile.ui.components.StateLayout
import io.openorcha.mobile.ui.components.NeutralButton
import io.openorcha.mobile.ui.components.ConnChip
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

/* Container workspace scaffold: top bar, bottom nav, tab routing, connection-state
   banners, and the plan-approval / verify / container-controls sheets it can open.
   Tab bodies live in WorkspaceHomeTab.kt / WorkspaceTasksTab.kt / WorkspaceRequestsTab.kt
   / WorkspaceAgentsTab.kt; nav-item and skeleton pieces live in WorkspaceScaffoldParts.kt. */

/** A saved computer that has no code yet: after an update it answers only to a paired phone. */
internal fun canNeedCode(project: StoredContainer): Boolean = project.pairing == null && project.baseUrl.startsWith("http://")

/** What to check when the project does not answer; same words as the iPhone app. */
internal fun unreachableChecks(project: StoredContainer?): List<String> = when {
    project?.pairing != null -> listOf(
        "1  Is the computer on and awake, with Embodent running?",
        "2  Is phone access on there? See Settings → Devices and pairing on the computer.",
        "3  Are the phone and the computer on the same network? This phone stays paired: no new code needed.",
    )
    project != null && canNeedCode(project) -> listOf(
        "1  Is the computer on and awake, with Embodent running?",
        "2  Are the phone and the computer on the same network?",
        "3  Was Embodent updated on the computer? Then this phone needs a pairing code. On the computer, open Settings → Devices and pairing, turn on phone access and choose Pair a phone.",
    )
    else -> listOf(
        "1  Are you online? The portal needs an internet connection.",
        "2  Is the deployment up — or, self-hosting, is the computer awake with Embodent running?",
        "3  Access token rotated? Update it in Settings → Devices and pairing.",
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: OrchaUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onForget: () -> Unit,
    onSettings: () -> Unit,
    onTab: (WorkspaceTab) -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenRequest: (String) -> Unit,
    onOpenAgent: (String) -> Unit,
    onCreateTask: () -> Unit,
    /** Both report how they ended: null = accepted (the sheet closes), or the reason (the sheet stays with its text). */
    onDecidePlanFor: (String, Boolean, String?, (String?) -> Unit) -> Unit,
    onVerifyFor: (String, Boolean, String?, (String?) -> Unit) -> Unit,
    onSetWakes: (Boolean) -> Unit,
    onOpenGithubHub: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    /** Project switcher target; null hides the per-project list (only "All projects"). */
    onSwitchProject: ((String) -> Unit)? = null,
    /** Answer to "Is that you?" (a person an older app may have guessed): the chosen human. */
    onConfirmPerson: (AgentDto) -> Unit = {},
    /** Workflows tab state (design #373); null keeps the tab on its Tasks segment only. */
    workflows: io.openorcha.mobile.ui.WorkflowsController? = null,
    /** Quality read state for the Home card; null in previews and tests that do not show it. */
    quality: io.openorcha.mobile.ui.QualityController? = null,
    /** Tasks read past the snapshot cap; the view model owns it, so the pages outlive a task opened from the list. */
    taskPages: io.openorcha.mobile.ui.TaskPagesController? = null,
    onOpenQuality: (QualityHomeOpen) -> Unit = {},
    onDismissCatchUp: () -> Unit = {},
    /** Pairs a project that was saved without a code: its id, and true for the scanner. */
    onPairWithCode: (String, Boolean) -> Unit = { _, _ -> },
) {
    val snapshot = state.snapshot
    val selected = state.selectedContainer
    val humanId = selected?.humanAgentId
    val needsYou = OrchaSelectors.needsYou(snapshot, humanId)
    // Home has its own list: a chip of the Workflows tab takes no row away.
    val workflowDecisions = workflows?.state?.collectAsState()?.value?.forHome.orEmpty()
    // One row list behind the Home tab badge and the Needs you count, so the two always match.
    // QA rows come from the Quality data Home loaded last (kept per project while the app is open).
    val qualityHome = quality?.projects?.collectAsState()?.value?.get(state.selectedContainer?.id)?.home?.value
    val needsRows = io.openorcha.mobile.domain.NeedsYouRows.build(needsYou, qualityHome, workflowDecisions, state.selectedContainer?.humanAgentId)
    val requestGroups = MobileUx.requestGroups(snapshot?.requests.orEmpty(), humanId)
    // GH #148: two orthogonal states. `containerPaused` is the laptop-level lifecycle
    // (/orcha-pause) — a separate, higher tier than the in-container notifier switch.
    val containerPaused = snapshot != null && snapshot.container.status != "active"
    val wakesEnabled = snapshot?.container?.wakesEnabled ?: true
    val notifierPaused = snapshot != null && !wakesEnabled

    var planSheetTask by remember { mutableStateOf<TaskDto?>(null) }

    var approvalError by remember { mutableStateOf<String?>(null) }
    var verifySheetTask by remember { mutableStateOf<TaskDto?>(null) }
    var controlsSheetOpen by remember { mutableStateOf(false) }
    var metricsOpen by remember { mutableStateOf(false) }
    // Tasks read past the snapshot cap ("Load more (N more)"): kept across polls and tabs, cleared by pull to refresh.
    val ownPages = io.openorcha.mobile.ui.rememberTaskPages()
    val pages = taskPages ?: ownPages
    // Every project open lands here (Home first), so a switch drops the last project's pages even before its Tasks tab shows.
    androidx.compose.runtime.LaunchedEffect(pages, state.selectedContainer?.id) { pages.bind(state.selectedContainer?.id) }

    val dotState = workspaceDotState(snapshot != null, state.loading, containerPaused)
    val running = !containerPaused && wakesEnabled
    Scaffold(
        containerColor = Orcha.palette.bg,
        topBar = {
            WorkspaceTopBar(
                projectName = selected?.displayName ?: "Embodent",
                containers = state.containers,
                selectedId = selected?.id,
                icons = state.containerHealth.mapValues { it.value.icon } +
                    listOfNotNull(snapshot?.let { it.container.id to it.container.projectIcon }),
                dotState = dotState,
                showExecution = snapshot != null,
                running = running,
                // The Workflows tab has its own per-segment FAB (New workflow / New task, design §2).
                showCreate = snapshot != null && state.selectedTab == WorkspaceTab.Home,
                onBack = onBack,
                onSwitchProject = onSwitchProject,
                onAllProjects = onBack,
                onControls = { controlsSheetOpen = true },
                onCreateTask = onCreateTask,
                onSettings = onSettings,
                onDisconnect = onForget,
                onOpenMetrics = { metricsOpen = true },
            )
        },
        bottomBar = {
            WorkspaceBottomBar(
                selected = state.selectedTab,
                dests = listOf(
                    WorkspaceNavDest(WorkspaceTab.Home, "Home", OrchaIcons.Home, needsRows.size),
                    WorkspaceNavDest(WorkspaceTab.Workflows, "Workflows", OrchaIcons.Workflow, 0),
                    WorkspaceNavDest(WorkspaceTab.Requests, "Requests", OrchaIcons.Inbox, requestGroups.badgeCount),
                    WorkspaceNavDest(WorkspaceTab.Agents, "Agents", OrchaIcons.SmartToy, 0),
                    WorkspaceNavDest(WorkspaceTab.Search, "Search", OrchaIcons.Search, 0),
                ),
                onTab = onTab,
            )
        },
    ) { padding ->
        when {
            snapshot == null && state.loading -> WorkspaceSkeleton(Modifier.padding(padding))
            snapshot == null -> StateLayout(
                title = "Can't reach this Embodent",
                sub = "${selected?.shownAddress ?: "The container"} didn't answer. Your work is safe — the phone just can't see it right now.",
                // Large text makes this taller than the screen.
                modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()),
                danger = true,
                glyph = { Icon(OrchaIcons.WifiOff, null, tint = Orcha.palette.danger) },
            ) {
                io.openorcha.mobile.ui.components.LCard {
                    // 8 dp between the checks, as the iPhone card: without it the 3 checks read as one paragraph.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (check in unreachableChecks(selected)) Text(check, style = MaterialTheme.typography.bodyMedium, color = Orcha.palette.text2)
                    }
                }
                io.openorcha.mobile.ui.components.LButton("Try again", onRefresh)
                if (selected != null && canNeedCode(selected)) {
                    io.openorcha.mobile.ui.components.LButton("Scan the pairing code", { onPairWithCode(selected.id, true) })
                    io.openorcha.mobile.ui.components.LButton("Type the address and code", { onPairWithCode(selected.id, false) })
                }
            }
            else -> Column(Modifier.padding(padding)) {
                // connection-model banners (flow 04 H8/H10): polling is the honest v1
                // state (SSE is a listed follow-up). GH #148: laptop-level container-pause
                // is a separate, higher tier than the in-container notifier switch — never
                // conflate the two banners.
                // No steady-state banner: polling is the normal connection model and
                // pull-to-refresh already covers manual refresh — only genuinely
                // abnormal states (paused) warrant a banner.
                if (containerPaused) {
                    Banner(
                        BannerKind.Info,
                        "This project is paused or stopped on the laptop — resume it there to continue.",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                } else if (notifierPaused) {
                    Banner(
                        BannerKind.Warn,
                        "Notifier paused — agents won't wake.",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        action = "Resume",
                        onAction = { controlsSheetOpen = true },
                    )
                }
                if (selected != null) PersonCheckCard(selected, snapshot, state.containers, onConfirmPerson)
                // The Quality load of a Home pull to refresh lives only while the Home tab of this project
                // shows: another tab or another project stops it. One scope, stopped by an effect: a key()
                // around the scope left the old tab's content on screen when the key changed.
                val refreshScope = rememberQaScope()
                androidx.compose.runtime.DisposableEffect(
                    refreshScope, state.selectedTab == WorkspaceTab.Home, state.selectedContainer?.id,
                ) { onDispose { refreshScope.coroutineContext.cancelChildren() } }
                val refreshAll = {
                    onRefresh()
                    // Pull to refresh drops the task pages read past the snapshot cap (back to the first 1000 rows).
                    pages.reset()
                    // Pull to refresh on Home also re-loads the Quality card (it is not part of the main poll).
                    val qualityCid = state.selectedContainer?.id
                    if (state.selectedTab == WorkspaceTab.Home && quality != null && qualityCid != null) {
                        refreshScope.launch { quality.loadHome(qualityCid) }
                    }
                    // Home reads its workflows again too: a loop that stopped, or a decision made on the web.
                    if (state.selectedTab == WorkspaceTab.Home) workflows?.refreshForHome()
                    // The spend lines of the Agents tab are not part of the main poll either (row 262).
                    if (state.selectedTab == WorkspaceTab.Agents && selected != null) {
                        refreshScope.launch { io.openorcha.mobile.ui.AgentSliceStore.refreshContainer(selected.baseUrl, selected.id) }
                    }
                    // Pull-to-refresh on the Workflows segment resets the list cursor (W01) or re-reads the open detail.
                    if (state.selectedTab == WorkspaceTab.Workflows) workflows?.let { w ->
                        if (w.state.value.openWorkflowId != null) w.refreshDetail() else w.refreshList()
                    }
                }
                // W17: Home lists workflows waiting on an owner decision; binding reads the list once per container.
                androidx.compose.runtime.LaunchedEffect(state.selectedContainer?.id, state.selectedContainer?.humanAgentId) {
                    workflows?.bind(state.selectedContainer)
                }
                PullToRefreshBox(isRefreshing = state.loading, onRefresh = refreshAll, modifier = Modifier.weight(1f)) {
                when (state.selectedTab) {
                    WorkspaceTab.Home -> HomeTab(
                        state, needsYou.planApprovals, needsYou.verifications, needsYou.requests,
                        onOpenTask, onOpenRequest, onOpenAgent, onTab,
                        onPlanSheet = { planSheetTask = it }, onVerifySheet = { verifySheetTask = it },
                        onOpenGithubHub = onOpenGithubHub,
                        onOpenMetrics = { metricsOpen = true },
                        ownerDecisions = workflowDecisions,
                        needsRows = needsRows,
                        quality = quality,
                        onOpenQuality = onOpenQuality,
                        onDismissCatchUp = onDismissCatchUp,
                        onOpenWorkflow = { id ->
                            workflows?.selectSegment(io.openorcha.mobile.ui.WorkflowsSegment.Workflows)
                            workflows?.openWorkflow(id)
                            onTab(WorkspaceTab.Workflows)
                        },
                        loadNewestComment = { tid -> workflows?.taskMessages(tid)?.lastOrNull() },
                    )
                    WorkspaceTab.Workflows -> WorkflowsTab(
                        onChooseActingHuman = onSettings,
                        controller = workflows,
                        snapshot = snapshot,
                        container = state.selectedContainer,
                        onOpenTask = onOpenTask,
                        onCreateTask = onCreateTask,
                        onTaskChanged = onRefresh,
                        onPlanSheet = { approvalError = null; planSheetTask = it },
                        onVerifySheet = { approvalError = null; verifySheetTask = it },
                        taskPages = pages,
                    )
                    WorkspaceTab.Requests -> RequestsTab(snapshot.requests, snapshot.agents, humanId, onOpenRequest)
                    WorkspaceTab.Agents -> AgentsTab(snapshot.agents, onOpenAgent, baseUrl = selected?.baseUrl, containerId = selected?.id)
                    WorkspaceTab.Search -> SearchTab(
                        snapshot = snapshot,
                        humanId = humanId,
                        query = state.searchQuery,
                        onQueryChange = onSearchQueryChange,
                        onOpenTask = onOpenTask,
                        onOpenRequest = onOpenRequest,
                        onOpenAgent = onOpenAgent,
                        container = state.selectedContainer,
                        taskPages = pages,
                    )
                }
                }
            }
        }
    }

    selected?.takeIf { metricsOpen }?.let { sel ->
        KeepInList()
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { metricsOpen = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            io.openorcha.mobile.ui.components.FullScreenPageBars()
            ProjectMetricsScreen(sel, onBack = { metricsOpen = false })
        }
    }
    planSheetTask?.let { task ->
        PlanApprovalSheet(
            task = task,
            busy = state.actionInFlight,
            onDismiss = { planSheetTask = null; approvalError = null },
            error = approvalError,
            tasks = snapshot?.tasks.orEmpty(),
            onOpenTask = onOpenTask,
            onDecide = { approve, reason ->
                approvalError = null
                onDecidePlanFor(task.id, approve, reason) { failure -> if (failure == null) planSheetTask = null else approvalError = failure }
            },
        )
    }
    verifySheetTask?.let { task ->
        // W17 / §8: a workflow member's verification goes through the W09 result review; the
        // legacy verify sheet is for non-members only, and unknown membership is never "non-member".
        val ws = workflows?.state?.collectAsState()?.value
        androidx.compose.runtime.LaunchedEffect(task.id) { workflows?.resolveMembership(task.id) }
        val membership = if (workflows == null || ws == null) io.openorcha.mobile.ui.TaskMembership.None else workflows.membership(task.id)
        when (membership) {
            is io.openorcha.mobile.ui.TaskMembership.Member -> androidx.compose.runtime.LaunchedEffect(membership.workflow.id) {
                verifySheetTask = null
                workflows?.openResultReview(membership.workflow.id, task.id)
                onTab(WorkspaceTab.Workflows)
            }
            io.openorcha.mobile.ui.TaskMembership.None -> VerifySheet(
                task = task,
                busy = state.actionInFlight,
                onDismiss = { verifySheetTask = null; approvalError = null },
                error = approvalError,
                reviewTag = reviewTagFor(task, state.snapshot?.agents.orEmpty(), LocalAccess.current.identity),
                onVerify = { approve, feedback ->
                    approvalError = null
                    onVerifyFor(task.id, approve, feedback) { failure -> if (failure == null) verifySheetTask = null else approvalError = failure }
                },
            )
            else -> WorkflowMembershipSheet(
                membership,
                onRetry = { workflows?.resolveMembership(task.id, force = true) },
                onDismiss = { verifySheetTask = null },
            )
        }
    }
    if (controlsSheetOpen) {
        ContainerControlsSheet(
            wakesEnabled = wakesEnabled,
            containerActive = !containerPaused,
            canAct = humanId != null,
            busy = state.actionInFlight,
            denial = LocalAccess.current.manageDenialReason(Grant.MANAGE_AUTONOMY, "Changing agent wakes"),
            error = state.error,
            onDismiss = { controlsSheetOpen = false },
            onSetWakes = onSetWakes,
        )
    }
}

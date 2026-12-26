package io.openorcha.mobile.ui.screens

/** Owns task detail presentation and its approval and close entry points. */

import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalDensity
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.domain.QaHoldUx
import io.openorcha.mobile.domain.inQa
import io.openorcha.mobile.domain.needsVerify
import io.openorcha.mobile.domain.PreviewText
import io.openorcha.mobile.domain.qaStoppedReason
import io.openorcha.mobile.domain.shownStatus
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.ui.components.isLargeText
import io.openorcha.mobile.ui.components.wrapLines
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import io.openorcha.mobile.domain.TaskInsightsUx
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.rememberTaskInsights
import io.openorcha.mobile.ui.rememberTaskDeliverables
import io.openorcha.mobile.domain.DeliverablesUx
import io.openorcha.mobile.data.DeliverableDto
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.ActingIdentityDto
import io.openorcha.mobile.data.RunDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.TaskMessageDto
import io.openorcha.mobile.domain.MarkdownLite
import io.openorcha.mobile.domain.ActivityCopy
import io.openorcha.mobile.domain.CommentAttachments
import io.openorcha.mobile.domain.CommentExpansion
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.components.DictationMicButton
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.ExpandableCommentText
import io.openorcha.mobile.ui.components.commentRevealTarget
import io.openorcha.mobile.ui.components.rememberCommentReveal
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LPriorityGlyph
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.MessageField
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.linkedInlineMarkdown
import io.openorcha.mobile.ui.components.lPrimaryFill
import io.openorcha.mobile.ui.components.lPrimaryText
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.components.priorityLabel
import io.openorcha.mobile.ui.components.textLinkStyles
import io.openorcha.mobile.ui.components.ExpandableText
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/* =============================================================================
   Flow 05 — Task detail, Linear style (mirrors iOS TaskScreens.swift): breadcrumb,
   display title, one-line meta row, verification / plan cards, done-when, properties,
   dependencies, Activity / Runs panes, and a bottom comment composer.
   ============================================================================= */

internal enum class DetailPane { Activity, Runs }

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailScreen(
    state: OrchaUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenThread: () -> Unit,
    onOpenTask: (String) -> Unit,
    onPrepareClose: () -> Unit,
    onCancelTask: (String?) -> Unit,
    /** Both report how they ended: null = accepted (the sheet closes), or the reason (the sheet stays with its text). */
    onVerify: (Boolean, String?, (String?) -> Unit) -> Unit,
    onDecidePlan: (Boolean, String?, (String?) -> Unit) -> Unit,
    onOpenRun: (RunDto) -> Unit,
    /** Posts to the task thread from the bottom composer. When null, the composer opens the thread. */
    onSendMessage: ((String) -> Unit)? = null,
    /** Reloads the workspace snapshot after a reassign / reviewer change (wire `viewModel::refreshSelected`). */
    onTaskChanged: (() -> Unit)? = null,
    /** Quality: reads the task's QA for the Quality section (design board `task-qa`). Null = no section. */
    quality: io.openorcha.mobile.ui.QualityController? = null,
    /** A tap on a row of the Quality section. */
    onOpenQuality: (QualityHomeOpen) -> Unit = {},
    /** W16: whether this task is a workflow member; null when Workflows are not available (legacy task page). */
    membership: io.openorcha.mobile.ui.TaskMembership? = null,
    /** W16: re-reads membership (and the member's workflow); hands back the reads it started,
     *  so the pull spinner waits for them too. */
    onRefreshMembership: () -> List<kotlinx.coroutines.Job> = { emptyList() },
    /** W16: "(last loaded)" — the workflow list or detail failed to refresh after it was shown. */
    workflowStale: Boolean = false,
    /** W16 "Workflow membership…" sheet for non-members (given its dismiss); null hides the menu item. */
    workflowMembershipSheet: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
    /** W16 "Open task controls" → the workflow task sheet (W06). */
    onOpenTaskControls: (() -> Unit)? = null,
    /** W16 "Task authority" section (autonomy switch, approval history); null hides it. */
    taskAuthority: (@Composable (switches: @Composable () -> Unit) -> Unit)? = null,
    /** Starts the project load and this task's thread load and hands back both, so the pull
     *  spinner stays until the last one ends (iPhone `.refreshable` awaits the whole refresh).
     *  Wire `viewModel::loadSelected` and `viewModel::loadSelectedTask`. Null = [onTaskChanged]
     *  and [onRefresh], and the spinner follows `state.loading`. */
    onLoadPage: (() -> List<kotlinx.coroutines.Job>)? = null,
) {
    val p = Orcha.palette
    val task = state.selectedTask
    val agents = state.snapshot?.agents.orEmpty()
    var menuOpen by remember { mutableStateOf(false) }
    var membershipMenu by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var closeReason by remember { mutableStateOf("") }
    var showVerify by remember { mutableStateOf(false) }
    var verifyRejecting by remember { mutableStateOf(false) }
    var showPlan by remember { mutableStateOf(false) }
    var approvalError by remember { mutableStateOf<String?>(null) }
    var paneName by rememberSaveable { mutableStateOf(DetailPane.Activity.name) }
    val pane = DetailPane.valueOf(paneName)
    // W16: workflow members use the workflow's controls; legacy Close, Verify and Reassign are hidden
    // for members AND while membership is unknown (checking or failed).
    val workflow = (membership as? io.openorcha.mobile.ui.TaskMembership.Member)?.workflow
    val member = membership != null && membership !is io.openorcha.mobile.ui.TaskMembership.None
    val closable = !member && task != null && !task.isRoot && task.status !in setOf("completed", "cancelled")
    // Parity features (evidence, goal chain, routines, reassign, reviewer): own state, see TaskInsightsController.
    val insights = rememberTaskInsights()
    val ins by insights.state.collectAsState()
    val container = state.selectedContainer
    var sheet by remember { mutableStateOf<InsightSheetKind?>(null) }
    LaunchedEffect(task?.id, task?.status, container?.baseUrl) {
        if (task != null && container != null) insights.load(container, task.id)
    }
    LaunchedEffect(ins.notice) {
        if (ins.notice != null) { delay(4_000); insights.clearNotice() }
    }
    // The goal chain loads after the page. A new first row would sit above the top that the
    // list keeps, so the chain was hidden until a scroll up (row 173: iPhone shows it at once).
    // Saved, so a rotation, a theme or text-size change keeps the place on the page.
    val listState = androidx.compose.runtime.saveable.rememberSaveable(
        task?.id, saver = androidx.compose.foundation.lazy.LazyListState.Saver,
    ) { androidx.compose.foundation.lazy.LazyListState() }
    val hasGoalChain = TaskInsightsUx.hasAncestry(ins.goalChain)
    LaunchedEffect(hasGoalChain, task?.id) {
        if (hasGoalChain && listState.firstVisibleItemIndex <= 1 && listState.firstVisibleItemScrollOffset == 0) {
            listState.scrollToItem(0)
        }
    }
    // Deliverables (web P2): own state too, see TaskDeliverablesController.
    val deliverables = rememberTaskDeliverables()
    // Quality section: it loads only while this task page is open and the app is in front.
    val qaCid = state.selectedContainer?.id
    val qaTid = state.selectedTask?.id
    val qaRes = quality?.projects?.collectAsState()?.value?.get(qaCid)?.taskQa?.get(qaTid) ?: io.openorcha.mobile.domain.QaResource()
    val qaSection = if (quality == null) io.openorcha.mobile.domain.QaTaskSection.Hidden else io.openorcha.mobile.domain.QaTaskRules.section(qaRes)
    val qaOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val qaScope = rememberQaScope()
    LaunchedEffect(quality, qaCid, qaTid, qaOwner) {
        if (quality != null && qaCid != null && qaTid != null) {
            qaOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { quality.loadTaskQa(qaCid, qaTid) }
        }
    }
    val taskRun = rememberTaskRun(container, task, qaRes.value?.onDone)
    val dlv by deliverables.state.collectAsState()
    var openDeliverable by remember { mutableStateOf<DeliverableDto?>(null) }
    LaunchedEffect(task?.id, task?.status, container?.baseUrl) {
        if (task != null && container != null) deliverables.load(container, task.id)
    }
    LaunchedEffect(dlv.notice) {
        if (dlv.notice != null) { delay(4_000); deliverables.clearNotice() }
    }
    val attachDeliverables = rememberDeliverablePickers { files ->
        if (task != null && container != null) deliverables.upload(container, task.id, files)
    }
    val afterChange: () -> Unit = { sheet = null; onTaskChanged?.invoke() ?: onRefresh() }
    val access = LocalAccess.current
    val hasHuman = container?.humanAgentId != null
    val canAssignReviewer = hasHuman && !access.readsOnly && access.canManage(Grant.ASSIGN_REVIEWERS)
    // One refresh for the menu item and the pull (iOS parity row 152): the project, this task's
    // thread and runs, its files and its workflow membership.
    // Hands back the loads it started (empty without [onLoadPage]).
    val refreshPage: () -> List<kotlinx.coroutines.Job> = {
        val jobs = onLoadPage?.invoke()?.toMutableList() ?: run {
            onTaskChanged?.invoke()
            onRefresh()
            mutableListOf()
        }
        if (task != null && container != null) {
            jobs += deliverables.load(container, task.id)
            // The Recurring line, the evidence and the goal chain (iPhone pull re-reads the routine).
            jobs += insights.load(container, task.id)
        }
        jobs += onRefreshMembership()
        jobs
    }
    // The pull spinner shows only for a pull, as on iPhone. Opens, the 30-second poll and sends
    // also set state.loading; they show no spinner here.
    var pulling by remember(task?.id) { mutableStateOf(false) }
    var pullJobs by remember(task?.id) { mutableStateOf<List<kotlinx.coroutines.Job>>(emptyList()) }
    val loadingNow by androidx.compose.runtime.rememberUpdatedState(state.loading)
    LaunchedEffect(pulling) {
        if (pulling) {
            if (onLoadPage != null) {
                // Until the last load ends: the project values change only while the spinner shows.
                pullJobs.joinAll()
            } else {
                kotlinx.coroutines.withTimeoutOrNull(1_000) {
                    androidx.compose.runtime.snapshotFlow { loadingNow }.first { it }
                }
                androidx.compose.runtime.snapshotFlow { loadingNow }.first { !it }
            }
            pullJobs = emptyList()
            pulling = false
        }
    }

    Scaffold(
        containerColor = p.bg,
        topBar = {
            LTopBar(
                title = task?.shortId ?: "Task",
                monoTitle = task != null,
                onBack = onBack,
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) { Icon(OrchaIcons.MoreVert, "More actions", tint = p.text2) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = p.raised) {
                        DropdownMenuItem(
                            text = { Text("Refresh", style = ltype(LType.Body), color = p.text) },
                            onClick = { menuOpen = false; refreshPage() },
                        )
                        if (task != null && closable) {
                            // Same rule as iOS and the server: no reassign while it awaits review.
                            val canReassign = access.canWrite && !task.partial && TaskInsightsUx.canReassign(task.isRoot, task.status)
                            DropdownMenuItem(
                                enabled = canReassign,
                                text = { Text("Reassign…", style = ltype(LType.Body), color = if (canReassign) p.text else p.faint) },
                                onClick = { menuOpen = false; insights.clearError(); sheet = InsightSheetKind.Reassign },
                            )
                        }
                        if (task != null && !task.isRoot) {
                            // A routine needs "manage agents", as on the Routines screen (iOS: off, not hidden).
                            // It copies the task, so the phone must have read the whole task.
                            val canRepeat = access.canManage(Grant.MANAGE_AGENTS) && !task.partial
                            DropdownMenuItem(
                                enabled = canRepeat,
                                text = { Text("Make recurring…", style = ltype(LType.Body), color = if (canRepeat) p.text else p.faint) },
                                onClick = { menuOpen = false; insights.clearError(); sheet = InsightSheetKind.Recurring },
                            )
                        }
                        if (task != null && !task.isRoot && membership is io.openorcha.mobile.ui.TaskMembership.None && workflowMembershipSheet != null) {
                            DropdownMenuItem(
                                text = { Text("Workflow membership…", style = ltype(LType.Body), color = p.text) },
                                onClick = { menuOpen = false; membershipMenu = true },
                            )
                        }
                        if (!member) DropdownMenuItem(
                            text = { Text("Close task…", style = ltype(LType.Body), color = if (closable) p.danger else p.faint) },
                            enabled = closable,
                            onClick = { menuOpen = false; onPrepareClose(); closing = true },
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (task != null) {
                // Draft survives rotation, and a failed send puts the text back instead of losing it.
                var draft by rememberSaveable(task.id) { mutableStateOf("") }
                var pending by rememberSaveable(task.id) { mutableStateOf<String?>(null) }
                var sawInFlight by remember { mutableStateOf(false) }
                LaunchedEffect(state.actionInFlight, state.error) {
                    val sent = pending ?: return@LaunchedEffect
                    when {
                        state.actionInFlight -> sawInFlight = true
                        state.error != null -> {
                            if (draft.isEmpty()) draft = sent
                            pending = null; sawInFlight = false
                        }
                        sawInFlight -> { pending = null; sawInFlight = false }
                    }
                }
                TaskCommentComposer(
                    assignee = task.assignees.firstOrNull() ?: task.ownerAlias,
                    busy = state.actionInFlight,
                    onSend = onSendMessage?.let { send -> { text: String -> pending = text; send(text) } },
                    onOpenThread = onOpenThread,
                    draftState = draft to { draft = it },
                )
            }
        },
    ) { padding ->
        if (task == null) {
            LEmptyState(
                icon = OrchaIcons.Checklist,
                title = "Task not found",
                message = "Refresh the workspace to load it again.",
                modifier = Modifier.padding(padding).padding(LSpace.l),
                actionTitle = "Refresh",
                onAction = onRefresh,
            )
            return@Scaffold
        }
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { pullJobs = refreshPage(); pulling = true },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.m),
            verticalArrangement = Arrangement.spacedBy(LSpace.xl),
        ) {
            ins.notice?.let { item(key = "notice") { Banner(BannerKind.Info, it) } }
            dlv.notice?.let { item(key = "dlv-notice") { Banner(BannerKind.Info, it) } }
            if (hasGoalChain) {
                item(key = "goal") { GoalChainBreadcrumb(ins.goalChain, onOpenTask) }
            }
            workflow?.let { w ->
                item(key = "workflow-crumb") {
                    Text(
                        "Back to ${w.title}", style = ltype(LType.Meta), color = p.accent,
                        modifier = Modifier.clickable { onOpenTaskControls?.invoke() },
                    )
                }
            }
            item(key = "header") { TaskDetailHeader(task, state.snapshot?.container?.name ?: state.selectedContainer?.displayName, agents) }
            if (membership is io.openorcha.mobile.ui.TaskMembership.Checking || membership is io.openorcha.mobile.ui.TaskMembership.Failed) {
                item(key = "workflow-membership") {
                    Column(Modifier.padding(horizontal = 16.dp)) { WorkflowMembershipLine(membership) { onRefreshMembership() } }
                }
            }
            workflow?.let { w ->
                item(key = "workflow") {
                    val wt = w.tasks.firstOrNull { it.id == task.id }
                    LSection("Workflow") {
                        Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    w.title, style = ltype(LType.BodyEmph), color = p.accent,
                                    modifier = Modifier.weight(1f).clickable { onOpenTaskControls?.invoke() },
                                )
                                IconButton(onClick = { onRefreshMembership() }) { Icon(OrchaIcons.Refresh, "Refresh workflow", tint = p.text2) }
                            }
                            if (workflowStale) Banner(BannerKind.Warn, "Showing the last loaded workflow. Refresh before making changes.")
                            wt?.let { t ->
                                Text(
                                    t.displayState.label + if (workflowStale) " (last loaded)" else "",
                                    style = ltype(LType.Meta), color = p.text2,
                                )
                                io.openorcha.mobile.domain.WorkflowLogic.heldBy(t).forEach { b -> Text("• ${b.message}", style = ltype(LType.Meta), color = p.text2) }
                                t.displayState.warning?.let { b -> Text(b, style = ltype(LType.Meta), color = p.warn) }
                                t.displayState.releaseAvailableAt?.let { at ->
                                    val local = runCatching {
                                        java.time.OffsetDateTime.parse(at).atZoneSameInstant(java.time.ZoneId.systemDefault())
                                            .format(java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm"))
                                    }.getOrDefault(at)
                                    Text("Can be released from $local", style = ltype(LType.Meta), color = p.text2)
                                }
                                Text(
                                    t.acceptance?.let { a ->
                                        if (a.workRevision == t.workRevision) "Accepted by ${a.actorAlias.ifBlank { "the owner" }}" else "Accepted an earlier revision; this revision needs review"
                                    } ?: "Not accepted yet",
                                    style = ltype(LType.Meta), color = p.text2,
                                )
                            }
                            Text(
                                "Workflow tasks are reviewed, accepted and stopped from the workflow's task controls.",
                                style = ltype(LType.Meta), color = p.muted,
                            )
                            onOpenTaskControls?.let { LButton("Open task controls", onClick = it, kind = LButtonKind.Primary) }
                        }
                    }
                }
            }
            taskAuthority?.let { section -> item(key = "authority") {
                section {
                    if (container != null && !task.partial) {
                        TaskRunSwitches(
                            task = task,
                            onDone = qaRes.value?.onDone,
                            controller = taskRun,
                            hasHuman = container.humanAgentId != null,
                            memberRole = access.actingRole,
                            onAutonomySaved = {
                                onTaskChanged?.invoke() ?: onRefresh()
                                // Autonomy changes Send to QA on the server: read it again.
                                if (quality != null && qaCid != null && qaTid != null) qaScope.launch { quality.loadTaskQa(qaCid, qaTid) }
                            },
                            onQaSaved = { if (quality != null && qaCid != null && qaTid != null) qaScope.launch { quality.loadTaskQa(qaCid, qaTid) } },
                            // A loaded workflow draws its own Autonomy switch in this section.
                            showAutonomy = workflow == null,
                        )
                    }
                }
            } }
            // Nobody accepts a task whose "Done when" and result the phone has not read.
            if ((task.needsVerify || task.inQa) && !member && !task.partial) {
                item(key = if (task.inQa) "in-qa" else "verify") {
                    VerificationCard(
                        task = task,
                        tasks = state.snapshot?.tasks.orEmpty(),
                        onOpenTask = onOpenTask,
                        busy = state.actionInFlight,
                        onReview = { verifyRejecting = false; showVerify = true },
                        onReject = { verifyRejecting = true; showVerify = true },
                        onAccept = { onVerify(true, null) {} },
                        inQa = task.inQa,
                        reviewTag = reviewTagFor(task, agents, LocalAccess.current.identity),
                        review = { ManagerReviewNote(task, reviewerName(task, agents)) },
                        proof = {
                            EvidenceProofBlock(
                                insights = ins,
                                onRetry = { container?.let { insights.load(it, task.id) } },
                            )
                        },
                    )
                }
            }
            // The manager's words stay on the page after the decision; before it (also In QA) they are in the card above (iPhone).
            if (!task.needsVerify && !task.inQa && TaskInsightsUx.managerReviewLine(task.managerReview) != null) {
                item(key = "mgr") { LCard(padding = LSpace.l) { ManagerReviewNote(task, reviewerName(task, agents)) } }
            }
            if (isPlanWaiting(task)) {
                item(key = "plan") { PlanWaitingCard(task) { showPlan = true } }
            }
            task.description?.takeIf { it.isNotBlank() }?.let {
                // iOS parity (row 154): task ids in the description open that task.
                item(key = "desc") { MarkdownText(it, tasks = state.snapshot?.tasks.orEmpty(), onOpenTask = onOpenTask) }
            }
            // Finished work (also In QA) shows Done when in its card above (iPhone).
            if (!task.needsVerify && !task.inQa && !task.partial) {
                item(key = "dod") { DoneWhenBlock(task.definitionOfDone) }
            }
            if (!task.partial) item(key = "props") {
                TaskPropertiesSection(
                    task, agents,
                    routineText = ins.routines.firstOrNull()?.let { r ->
                        (if (r.enabled) "Recurring" else "Recurring · paused") + r.scheduleText.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    },
                    onPickReviewer = if (canAssignReviewer) ({ insights.clearError(); sheet = InsightSheetKind.Reviewer }) else null,
                )
            }
            state.taskNeeds?.takeIf { it.taskId == task.id && it.tasks.isNotEmpty() }?.let { needs ->
                item(key = "deps") { DependenciesSection(needs.tasks, state.snapshot?.tasks.orEmpty(), onOpenTask) }
            }
            if (dlv.available && !task.isRoot) {
                item(key = "deliverables") {
                    TaskDeliverablesSection(
                        state = dlv,
                        canAttach = DeliverablesUx.canAttach(task, hasHuman && !access.readsOnly),
                        pickers = attachDeliverables,
                        onRetry = { if (container != null) deliverables.load(container, task.id) },
                        onOpen = { openDeliverable = it },
                    )
                }
            }
            if (qaSection != io.openorcha.mobile.domain.QaTaskSection.Hidden) {
                item(key = "quality") {
                    TaskQualitySection(
                        section = qaSection,
                        res = qaRes,
                        onReload = { if (quality != null && qaCid != null && qaTid != null) qaScope.launch { quality.loadTaskQa(qaCid, qaTid) } },
                        onOpen = onOpenQuality,
                    )
                }
            }
            item(key = "panes") {
                TaskDetailPanes(
                    task = task,
                    messages = state.taskMessages,
                    loadAttachment = rememberAttachmentLoader(container?.baseUrl),
                    runs = state.taskRuns,
                    agents = agents,
                    tasks = state.snapshot?.tasks.orEmpty(),
                    pane = pane,
                    onSelectPane = { paneName = it.name },
                    onOpenThread = onOpenThread,
                    onOpenTask = onOpenTask,
                    onOpenRun = onOpenRun,
                )
            }
            state.error?.let { item(key = "error") { Banner(BannerKind.Danger, it) } }
        }
        }
    }

    TaskCloseDialog(
        task = task?.takeIf { closing },
        implications = state.closeImplications,
        reason = closeReason,
        onReasonChange = { closeReason = it },
        onDismiss = { closing = false },
        onClose = { closing = false; onCancelTask(closeReason.ifBlank { null }) },
    )
    if (showVerify && task != null && task.needsVerify) {
        VerifySheet(
            task, state.actionInFlight,
            onDismiss = { showVerify = false; approvalError = null },
            startRejecting = verifyRejecting,
            error = approvalError,
            reviewTag = reviewTagFor(task, agents, LocalAccess.current.identity),
        ) { approve, feedback ->
            approvalError = null
            onVerify(approve, feedback) { reason -> if (reason == null) showVerify = false else approvalError = reason }
        }
    }
    if (task != null && container != null) {
        when (sheet) {
            InsightSheetKind.Reassign -> ReassignSheet(task, agents, ins.busy, ins.actionError, onDismiss = { sheet = null }) { agent ->
                insights.reassign(container, task.id, agent.id, agent.alias, afterChange)
            }
            InsightSheetKind.Reviewer -> ReviewerPickerSheet(task, agents, ins.busy, ins.actionError, onDismiss = { sheet = null }) { id ->
                insights.setReviewer(container, task.id, id, afterChange)
            }
            InsightSheetKind.Recurring -> MakeRecurringSheet(
                task, agents, ins.busy, ins.actionError,
                onDismiss = { sheet = null },
                onPreview = { cron, tz -> insights.preview(container, cron, tz) },
                onCreate = { build -> insights.createRoutine(container, build) { sheet = null } },
            )
            null -> Unit
        }
    }
    val opened = openDeliverable
    if (opened != null && task != null && container != null) {
        DeliverableSheet(
            controller = deliverables,
            container = container,
            taskId = task.id,
            deliverable = opened,
            tasks = state.snapshot?.tasks.orEmpty(),
            onOpenTask = { openDeliverable = null; onOpenTask(it) },
            onDismiss = { openDeliverable = null },
        )
    }
    if (membershipMenu) workflowMembershipSheet?.invoke { membershipMenu = false }
    if (showPlan && task != null) {
        PlanApprovalSheet(
            task, state.actionInFlight,
            onDismiss = { showPlan = false; approvalError = null },
            tasks = state.snapshot?.tasks.orEmpty(),
            onOpenTask = onOpenTask,
            error = approvalError,
        ) { approve, reason ->
            approvalError = null
            onDecidePlan(approve, reason) { failure -> if (failure == null) showPlan = false else approvalError = failure }
        }
    }
}

/* ---------- shared Linear top bar for the task / run / create screens ---------- */

/** Small centred title over the window colour with a hairline divider (no Material header). */
@Composable
internal fun LTopBar(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    monoTitle: Boolean = false,
    backIsClose: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = Orcha.palette
    Column(modifier.fillMaxWidth().background(p.bg).statusBarsPadding()) {
        Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = LSpace.xs)) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) {
                    Icon(if (backIsClose) OrchaIcons.Close else OrchaIcons.ArrowBack, if (backIsClose) "Close" else "Back", tint = p.text2)
                }
            }
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 56.dp).semantics(mergeDescendants = true) { heading() },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    title,
                    style = if (monoTitle) ltype(LType.Mono).copy(fontWeight = FontWeight.SemiBold) else ltype(LType.Headline),
                    color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = ltype(LType.Micro), color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        LDivider()
    }
}

/* ---------- header ---------- */

@Composable
private fun TaskDetailHeader(task: TaskDto, projectName: String?, agents: List<AgentDto>) {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = "${projectName ?: "Project"}, task ${task.shortId}"
            },
        ) {
            Text(projectName ?: "Project", style = ltype(LType.Meta), color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(OrchaIcons.ChevronRight, null, tint = p.faint, modifier = Modifier.size(12.dp))
            Text(task.shortId, style = ltype(LType.Mono), color = p.faint)
            if (task.isRoot) LTag("Root")
        }
        Text(task.title, style = ltype(LType.Display), color = p.text, modifier = Modifier.semantics { heading() })
        TaskMetaRow(task, agents)
    }
}

/**
 * status · priority · assignee · age, as on iPhone (`ViewThatFits`, row 449): the full line when it fits,
 * else the line without the age, else each item on its own line (with the age), so nothing is cut.
 */
@Composable
private fun TaskMetaRow(task: TaskDto, agents: List<AgentDto>) {
    val p = Orcha.palette
    val assignee = task.assignees.firstOrNull() ?: task.ownerAlias
    val ago = MobileUx.agoLabel(task.completedAt ?: task.startedAt ?: task.createdAt)
    val meta = ltype(LType.Meta)
    if (task.partial) {
        // No "Unassigned" and no usual priority here: the phone does not know them yet.
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LStatusGlyph(task.shownStatus, size = 15.dp)
                Text(MobileUx.statusCopy(task.shownStatus).capitalizedFirst(), style = meta, color = p.text2)
            }
            Text("Other details not read yet", style = meta, color = p.faint)
        }
        return
    }
    val dot: @Composable () -> Unit = { Text("·", style = meta, color = p.faint, modifier = Modifier.semantics { contentDescription = "" }) }
    Layout(
        content = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimatedContent(
                    task.shownStatus,
                    transitionSpec = { (scaleIn(initialScale = 0.3f) + fadeIn()) togetherWith fadeOut() },
                    label = "status-glyph",
                ) { LStatusGlyph(it, size = 15.dp) }
                Text(MobileUx.statusCopy(task.shownStatus).capitalizedFirst(), style = meta, color = p.text2, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LPriorityGlyph(task.priority, size = 13.dp)
                Text(priorityLabel(task.priority), style = meta, color = p.text2, maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (assignee != null) {
                    LAvatar(assignee, isAI = isAiAlias(assignee, agents), size = 18.dp)
                    Text(assignee, style = meta, color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text("Unassigned", style = meta, color = p.faint, maxLines = 1)
                }
            }
            if (ago != null) Text(ago, style = meta, color = p.faint, maxLines = 1)
            dot(); dot(); dot()
        },
    ) { measurables, constraints ->
        val items = measurables.dropLast(3)
        val dots = measurables.takeLast(3)
        val gap = LSpace.s.roundToPx()
        val widths = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val dotWidth = dots[0].maxIntrinsicWidth(Constraints.Infinity)
        fun lineWidth(n: Int) = widths.take(n).sum() + (n - 1) * (dotWidth + 2 * gap)
        val max = constraints.maxWidth
        val inLine = when {
            items.size == 4 && lineWidth(4) <= max -> 4
            lineWidth(3) <= max -> 3
            else -> 0
        }
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        if (inLine > 0) {
            val placed = items.take(inLine).map { it.measure(loose) }
            val dotsPlaced = dots.take(inLine - 1).map { it.measure(loose) }
            val height = (placed + dotsPlaced).maxOf { it.height }
            val width = placed.sumOf { it.width } + dotsPlaced.sumOf { it.width + 2 * gap }
            layout(width.coerceAtMost(max), height) {
                var x = 0
                placed.forEachIndexed { i, item ->
                    if (i > 0) {
                        val d = dotsPlaced[i - 1]
                        x += gap; d.placeRelative(x, (height - d.height) / 2); x += d.width + gap
                    }
                    item.placeRelative(x, (height - item.height) / 2); x += item.width
                }
            }
        } else {
            // One item a line, like the iPhone's stacked fallback (no dots).
            val lineGap = 6.dp.roundToPx()
            val placed = items.map { it.measure(loose) }
            val height = placed.sumOf { it.height } + lineGap * (placed.size - 1)
            layout(placed.maxOf { it.width }, height) {
                var y = 0
                placed.forEach { item -> item.placeRelative(0, y); y += item.height + lineGap }
            }
        }
    }
}

/* ---------- verification + plan cards ---------- */

/**
 * The finished-work card. Awaiting your verification: result, proof, Done when and the buttons.
 * In QA ([inQa], row 156): the same card as on iPhone, with what QA does now and no buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VerificationCard(
    task: TaskDto,
    tasks: List<TaskDto>,
    onOpenTask: (String) -> Unit,
    busy: Boolean,
    onReview: () -> Unit,
    onReject: () -> Unit,
    onAccept: () -> Unit,
    inQa: Boolean = false,
    reviewTag: String? = null,
    review: @Composable () -> Unit = {},
    proof: @Composable () -> Unit = {},
) {
    val p = Orcha.palette
    val canWrite = LocalAccess.current.canWrite
    LCard(padding = LSpace.l) {
        Column(verticalArrangement = Arrangement.spacedBy(LSpace.m)) {
            // The tag sits at the end of the title line; when the two do not fit (large text) it moves to the next line.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                    LStatusGlyph(if (inQa) task.shownStatus else "needs_verification", Modifier.clearAndSetSemantics {}, size = 14.dp)
                    Text(
                        if (inQa) "In QA" else "Awaiting your verification", style = ltype(LType.Headline), color = p.text,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                if (!inQa) reviewTag?.let { LTag("Review: $it", tint = p.accent, modifier = Modifier.align(Alignment.CenterVertically)) }
            }
            if (inQa) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(QaHoldUx.line(task.qaHold), style = ltype(LType.Body), color = p.text2)
                    QaHoldUx.failedRounds(task.qaHold)?.let { Text(it, style = ltype(LType.Meta), color = p.muted) }
                }
            } else {
                task.qaStoppedReason?.let { Banner(BannerKind.Warn, "QA stopped. $it") }
            }
            (task.result ?: task.messageSummary?.last?.body)?.let(ActivityCopy::humanize)?.takeIf { it.isNotBlank() }?.let { result ->
                val reveal = rememberCommentReveal()
                Column(Modifier.commentRevealTarget(reveal), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Result", style = ltype(LType.Micro), color = p.faint)
                    var resultExpanded by rememberSaveable(task.id) { mutableStateOf(false) }
                    // Row 442: the preview drops heading marks and table pipes, like the plan card.
                    ExpandableCommentText(linkedInlineMarkdown(PreviewText.clean(result), tasks, onOpenTask), expanded = resultExpanded, onExpandedChange = { resultExpanded = it }, reveal = reveal)
                }
            }
            proof()
            review()
            DoneWhenBlock(task.definitionOfDone, compact = true)
            // In QA there is nothing for the person to press (iPhone).
            if (!inQa) {
                Text(
                    "See full review",
                    style = ltype(LType.Meta),
                    color = p.accent,
                    modifier = Modifier.clickable(onClick = onReview).heightIn(min = 48.dp).padding(vertical = 14.dp),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LSpace.s, Alignment.End)) {
                    LButton("Reject…", onReject, kind = LButtonKind.Secondary, enabled = canWrite && !busy)
                    LButton("Accept", onAccept, icon = OrchaIcons.Check, kind = LButtonKind.Primary, enabled = canWrite && !busy)
                }
            }
        }
    }
}

@Composable
private fun PlanWaitingCard(task: TaskDto, onReview: () -> Unit) {
    val p = Orcha.palette
    LCard(padding = LSpace.l) {
        Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                Icon(OrchaIcons.Checklist, null, tint = p.violet, modifier = Modifier.size(16.dp))
                Text("Plan waiting for approval", style = ltype(LType.Headline), color = p.text, modifier = Modifier.weight(1f).semantics { heading() })
                task.planMessage?.authorAlias?.let { LAvatar(it, isAI = true, size = 20.dp) }
            }
            ExpandableText(
                // Preview: drop markdown heading markers ("## Plan") and table pipes so the card reads as prose.
                inlineMarkdown(PreviewText.clean(task.planMessage?.body.orEmpty())),
                style = ltype(LType.Body), color = p.text2, collapsedLines = 4,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                LButton("Review plan", onReview, kind = LButtonKind.Primary, size = LSize.Small)
            }
        }
    }
}

/** "Done when" — the definition of done as green-check lines. */
@Composable
private fun DoneWhenBlock(definitionOfDone: String?, compact: Boolean = false) {
    val p = Orcha.palette
    val lines = (definitionOfDone ?: "").split("\n").map { it.trim().removePrefix("- ") }.filter { it.isNotBlank() }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Done when",
            style = ltype(if (compact) LType.Micro else LType.Meta),
            color = p.faint,
            modifier = Modifier.semantics { heading() },
        )
        if (lines.isEmpty()) Text("No definition of done was provided.", style = ltype(LType.Body), color = p.faint)
        lines.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                Box(Modifier.padding(top = 3.dp)) { LStatusGlyph("needs_verification", size = 14.dp) }
                Text(inlineMarkdown(line), style = ltype(LType.Body), color = p.text)
            }
        }
    }
}

/** Renders the portal's inline-markdown subset (code, bold, italic, links) as one string. */
@Composable
internal fun inlineMarkdown(text: String): AnnotatedString {
    val p = Orcha.palette
    val spans = remember(text) { MarkdownLite.inline(text) }
    return buildAnnotatedString {
        spans.forEach { s ->
            when {
                s.link != null && !s.link.startsWith("/") -> withLink(
                    LinkAnnotation.Url(s.link, textLinkStyles(p.accent)),
                ) { append(s.text) }
                s.code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = p.text, background = p.surface2)) { append(s.text) }
                else -> withStyle(
                    SpanStyle(
                        fontWeight = if (s.bold) FontWeight.SemiBold else null,
                        fontStyle = if (s.italic) FontStyle.Italic else null,
                    ),
                ) { append(s.text) }
            }
        }
    }
}

/* ---------- properties + dependencies ---------- */

@Composable
private fun TaskPropertiesSection(
    task: TaskDto,
    agents: List<AgentDto>,
    routineText: String? = null,
    onPickReviewer: (() -> Unit)? = null,
) {
    val p = Orcha.palette
    LSection("Properties") {
        LCard(padding = 0.dp) {
            PropertyRow("Status") {
                LStatusGlyph(task.shownStatus, size = 13.dp)
                Text(MobileUx.statusCopy(task.shownStatus), style = ltype(LType.Meta), color = p.text)
            }
            LDivider()
            PropertyRow("Priority") {
                LPriorityGlyph(task.priority, size = 13.dp)
                Text("${priorityLabel(task.priority)} · P${task.priority ?: 100}", style = ltype(LType.Meta), color = p.text)
            }
            LDivider()
            PropertyRow("Assignee") {
                val a = task.assignees.firstOrNull() ?: task.ownerAlias
                if (a != null) {
                    LAvatar(a, isAI = isAiAlias(a, agents), size = 18.dp)
                    Text(a, style = ltype(LType.Meta), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text("Unassigned", style = ltype(LType.Meta), color = p.faint)
                }
            }
            LDivider()
            ReviewerPropertyRow(task, agents, onPickReviewer)
            routineText?.let {
                LDivider()
                PropertyRow("Routine") {
                    Icon(OrchaIcons.Schedule, null, tint = p.faint, modifier = Modifier.size(14.dp))
                    Text(it, style = ltype(LType.Meta), color = p.text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            MobileUx.agoLabel(task.createdAt)?.let { created ->
                LDivider()
                PropertyRow("Created") { Text(created, style = ltype(LType.Meta), color = p.text2) }
            }
        }
    }
}

private enum class InsightSheetKind { Reassign, Reviewer, Recurring }

/** "Review: name" when the review belongs to someone else (row 158, iOS MobileUx.reviewTag). */
internal fun reviewTagFor(task: TaskDto, agents: List<AgentDto>, identity: ActingIdentityDto?): String? =
    TaskInsightsUx.reviewTag(task.reviewerAgentId, reviewerMemberName(task, agents), identity)

/** The snapshot member for `reviewer_agent_id`: GitHub login, else alias (iOS `task.reviewer`). */
private fun reviewerMemberName(task: TaskDto, agents: List<AgentDto>): String? =
    task.reviewerAgentId?.let { id -> agents.firstOrNull { it.id == id }?.let { it.githubLogin ?: it.alias } }

/** The reviewer's display name: the snapshot member for `reviewer_agent_id`, else the routed alias. */
private fun reviewerName(task: TaskDto, agents: List<AgentDto>): String? =
    reviewerMemberName(task, agents) ?: task.reviewRouting?.reviewerAlias

/** iOS parity: "Reviewer" property; tappable (picker) for owners / members who may assign reviewers. */
@Composable
private fun ReviewerPropertyRow(task: TaskDto, agents: List<AgentDto>, onPick: (() -> Unit)?) {
    val p = Orcha.palette
    val name = task.reviewerAgentId?.let { reviewerMemberName(task, agents) ?: "Member" }
    PropertyRow(
        "Reviewer",
        modifier = if (onPick != null) {
            Modifier.clickable(role = Role.Button, onClickLabel = if (name == null) "Assign a reviewer" else "Change the reviewer", onClick = onPick)
        } else Modifier,
    ) {
        if (name != null) {
            LAvatar(name, isAI = false, size = 18.dp)
            Text(name, style = ltype(LType.Meta), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        } else {
            Text("Anyone", style = ltype(LType.Meta), color = p.faint)
        }
        if (onPick != null) Icon(OrchaIcons.ExpandMore, null, tint = p.faint, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun PropertyRow(label: String, modifier: Modifier = Modifier, value: @Composable RowScope.() -> Unit) {
    val p = Orcha.palette
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = LSpace.m, vertical = 6.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.s),
    ) {
        Text(label, style = ltype(LType.Meta), color = p.faint, modifier = Modifier.widthIn(min = 96.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = value)
    }
}

@Composable
private fun DependenciesSection(dependsOn: List<io.openorcha.mobile.data.UpstreamTaskDto>, tasks: List<TaskDto>, onOpenTask: (String) -> Unit) {
    val p = Orcha.palette
    LSection("Depends on", count = dependsOn.size) {
        LCard(padding = 0.dp) {
            dependsOn.forEachIndexed { index, need ->
                val dep = tasks.firstOrNull { it.id == need.taskId }
                if (index > 0) LDivider()
                val large = isLargeText()
                val id: @Composable () -> Unit = { Text(need.taskId.removePrefix("task-").take(6), style = ltype(LType.Mono), color = p.faint) }
                Row(
                    Modifier.fillMaxWidth().clickable { onOpenTask(need.taskId) }.heightIn(min = 48.dp).padding(horizontal = LSpace.m, vertical = 8.dp),
                    verticalAlignment = if (large) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // At a large text size the symbol stays in the middle of the first line of the title.
                    val line = with(LocalDensity.current) { ltype(LType.Body).lineHeight.toDp() }
                    Box(if (large) Modifier.height(line) else Modifier, contentAlignment = Alignment.Center) {
                        LStatusGlyph(dep?.shownStatus ?: need.status, size = 14.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(dep?.title ?: need.title, style = ltype(LType.Body), color = p.text, maxLines = wrapLines(1, 8), overflow = TextOverflow.Ellipsis)
                        if (large) id()
                    }
                    if (!large) id()
                }
            }
        }
    }
}

/* ---------- activity + runs ---------- */

private data class ActivityEntry(
    val id: String,
    val sortKey: String,
    val time: String?,
    val actor: String?,
    val isAI: Boolean,
    val glyph: String?,
    val text: String,
    val isMessage: Boolean,
    /** GH #423: files and images posted with the comment, shown under its text. */
    val attachments: List<CommentAttachments.Attachment> = emptyList(),
)

/** Rows the Activity pane lists (lifecycle + the latest [ACTIVITY_MESSAGE_LIMIT] messages); the tab count uses the same list. */
private const val ACTIVITY_MESSAGE_LIMIT = 8

private fun activityEntries(task: TaskDto, messages: List<TaskMessageDto>): List<ActivityEntry> = buildList {
    task.createdAt?.let { add(ActivityEntry("created", it, MobileUx.agoLabel(it), null, false, "pending", "Task created", false)) }
    task.startedAt?.let { add(ActivityEntry("started", it, MobileUx.agoLabel(it), null, false, "in_progress", "Work started", false)) }
    task.completedAt?.let {
        val cancelled = task.status == "cancelled"
        add(ActivityEntry("completed", it, MobileUx.agoLabel(it), null, false, if (cancelled) "cancelled" else "completed", if (cancelled) "Closed" else "Completed", false))
    }
    messages.takeLast(ACTIVITY_MESSAGE_LIMIT).forEachIndexed { i, m ->
        val author = m.authorAlias ?: if (m.isHuman) "you" else "system"
        add(
            ActivityEntry(
                m.messageId ?: "m$i", m.createdAt ?: "", MobileUx.agoLabel(m.createdAt), author,
                !m.isHuman && m.authorId != null, null, ActivityCopy.humanize(m.body), true,
                attachments = CommentAttachments.parse(m.attachments),
            ),
        )
    }
}.sortedBy { it.sortKey }

/**
 * The Activity / Runs switch. GH #378: which comments are open (by id) is kept here, above the switch,
 * so a trip to Runs and back keeps them open for as long as the task page lives (and across rotation).
 */
@Composable
internal fun TaskDetailPanes(
    task: TaskDto,
    messages: List<TaskMessageDto>,
    loadAttachment: AttachmentLoader = NoAttachmentLoader,
    runs: List<RunDto>,
    agents: List<AgentDto>,
    tasks: List<TaskDto>,
    pane: DetailPane,
    onSelectPane: (DetailPane) -> Unit,
    onOpenThread: () -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenRun: (RunDto) -> Unit,
) {
    var expandedIds by rememberSaveable(task.id) { mutableStateOf(emptyList<String>()) }
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.m)) {
        LSegmented(
            options = listOf(
                DetailPane.Activity to "Activity ${activityEntries(task, messages).size}",
                DetailPane.Runs to "Runs ${runs.size}",
            ),
            selection = pane,
            onSelect = onSelectPane,
        )
        AnimatedContent(pane, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "pane") { current ->
            when (current) {
                DetailPane.Activity -> ActivityTimeline(
                    task, messages, agents, tasks, loadAttachment,
                    expandedIds = expandedIds,
                    onToggle = { id -> expandedIds = CommentExpansion.toggled(expandedIds.toSet(), id).toList() },
                    onOpenThread = onOpenThread,
                    onOpenTask = onOpenTask,
                )
                DetailPane.Runs -> RunsTimeline(runs, onOpenRun)
            }
        }
    }
}

@Composable
private fun ActivityTimeline(
    task: TaskDto,
    messages: List<TaskMessageDto>,
    agents: List<AgentDto>,
    tasks: List<TaskDto>,
    loadAttachment: AttachmentLoader,
    expandedIds: List<String>,
    onToggle: (String) -> Unit,
    onOpenThread: () -> Unit,
    onOpenTask: (String) -> Unit,
) {
    val p = Orcha.palette
    val entries = remember(task, messages) { activityEntries(task, messages) }
    Column {
        if (messages.isNotEmpty()) {
            Text(
                if (messages.size > ACTIVITY_MESSAGE_LIMIT) "Show all ${messages.size} messages" else "Open thread",
                style = ltype(LType.Meta), color = p.accent,
                modifier = Modifier.clickable(onClick = onOpenThread).heightIn(min = 48.dp).padding(vertical = 14.dp),
            )
        }
        entries.forEach { e ->
            val reveal = rememberCommentReveal()
            Row(
                Modifier.fillMaxWidth().commentRevealTarget(reveal).padding(vertical = LSpace.s).semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    if (e.glyph != null) LStatusGlyph(e.glyph, size = 12.dp)
                    else LAvatar(e.actor ?: "?", isAI = e.isAI, size = 18.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (e.actor != null) Text(e.actor, style = ltype(LType.BodyEmph), color = p.text, modifier = Modifier.weight(1f))
                        else Text(e.text, style = ltype(LType.Meta), color = p.text2, modifier = Modifier.weight(1f))
                        Text(e.time ?: "", style = ltype(LType.Micro), color = p.faint)
                    }
                    if (e.isMessage) {
                        ExpandableCommentText(
                            linkedInlineMarkdown(e.text, tasks, onOpenTask),
                            expanded = e.id in expandedIds,
                            onExpandedChange = { onToggle(e.id) },
                            reveal = reveal,
                        )
                        // GH #423 / #378 design: outside the collapse, so a collapsed comment still shows them.
                        CommentAttachmentList(e.attachments, loadAttachment, Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        if (messages.isEmpty()) {
            Text("No comments yet. Say hi below.", style = ltype(LType.Meta), color = p.faint, modifier = Modifier.padding(top = LSpace.s))
        }
    }
}

@Composable
private fun RunsTimeline(runs: List<RunDto>, onOpenRun: (RunDto) -> Unit) {
    val p = Orcha.palette
    var showAll by remember { mutableStateOf(false) }
    Column {
        if (runs.isEmpty()) {
            Text("No runs yet. One appears when a worker wakes for this task.", style = ltype(LType.Meta), color = p.faint, modifier = Modifier.padding(top = LSpace.s))
        }
        (if (showAll) runs else runs.take(5)).forEach { run ->
            RunRow(run, onOpenRun)
            LDivider()
        }
        if (!showAll && runs.size > 5) {
            Text(
                "All runs (${runs.size})",
                style = ltype(LType.Meta), color = p.accent,
                modifier = Modifier.clickable { showAll = true }.heightIn(min = 48.dp).padding(vertical = 14.dp),
            )
        }
    }
}

/* ---------- bottom comment composer ---------- */

/** Linear composer: surface2 field + round accent send. Without a send handler it opens the thread. */
@Composable
internal fun TaskCommentComposer(
    assignee: String?,
    busy: Boolean,
    onSend: ((String) -> Unit)?,
    onOpenThread: () -> Unit,
    placeholder: String = "Leave a comment…",
    draftState: Pair<String, (String) -> Unit>? = null,
) {
    val p = Orcha.palette
    var localDraft by rememberSaveable { mutableStateOf("") }
    val draft = draftState?.first ?: localDraft
    val setDraft: (String) -> Unit = draftState?.second ?: { localDraft = it }
    val canSend = draft.isNotBlank() && !busy && onSend != null
    Column(Modifier.fillMaxWidth().background(p.surface).windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        LDivider()
        val denial = LocalAccess.current.writeDenialReason
        if (denial != null) {
            // A viewer or a non-member reads why there is no comment box (iOS composer).
            Text(denial, style = ltype(LType.Meta), color = p.muted, modifier = Modifier.fillMaxWidth().padding(LSpace.m))
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = LSpace.m, vertical = LSpace.xs),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(LSpace.s),
        ) {
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .weight(1f)
                    .padding(vertical = 4.dp)
                    .background(p.surface2, shape)
                    .border(1.dp, p.border, shape)
                    .then(if (onSend == null) Modifier.clickable(role = Role.Button, onClickLabel = "Open thread", onClick = onOpenThread) else Modifier)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = LSpace.m, vertical = 9.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (onSend == null) {
                    Text(placeholder, style = ltype(LType.Body), color = p.faint)
                } else {
                    if (draft.isEmpty()) Text(placeholder, style = ltype(LType.Body), color = p.faint)
                    MessageField(draft, setDraft, label = "Comment to ${assignee ?: "the thread"}")
                }
            }
            if (onSend != null) DictationMicButton(draft, setDraft)
            IconButton(
                onClick = {
                    if (onSend == null) onOpenThread() else {
                        val text = draft.trim()
                        if (text.isNotEmpty()) { setDraft(""); onSend(text) }
                    }
                },
                enabled = canSend || onSend == null,
            ) {
                Box(
                    Modifier.size(36.dp).background(if (canSend) p.lPrimaryFill else p.surface2, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OrchaIcons.Send, "Send comment", tint = if (canSend) p.lPrimaryText else p.faint, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

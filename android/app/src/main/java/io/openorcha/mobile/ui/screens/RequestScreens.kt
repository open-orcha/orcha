package io.openorcha.mobile.ui.screens

/** Owns request-detail navigation, action-sheet routing, and owner-close confirmation. */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import io.openorcha.mobile.ui.components.LocalPortalLinkHandler
import io.openorcha.mobile.ui.components.PortalLinkHandler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.RequestsView
import io.openorcha.mobile.ui.OrchaUiState
import io.openorcha.mobile.ui.components.Avatar
import io.openorcha.mobile.ui.components.AvatarSize
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.DangerTonalButton
import io.openorcha.mobile.ui.components.LinkifiedText
import io.openorcha.mobile.ui.components.MetaTag
import io.openorcha.mobile.ui.components.NeutralButton
import io.openorcha.mobile.ui.components.OrchaCard
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.PrimaryButton
import io.openorcha.mobile.ui.components.RequestStatusPill
import io.openorcha.mobile.ui.components.SectionH
import io.openorcha.mobile.ui.components.TonalButton
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.MonoSmStyle
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype

/* =============================================================================
   Flow 07 — Request detail: flow header, chain context, payload, response quote,
   timeline, and the state×role action matrix. Actions run through bottom sheets.
   ============================================================================= */

internal enum class RequestSheet { None, Respond, Reject, Convert, Nudge, CloseWithReason }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RequestDetailScreen(
    state: OrchaUiState,
    onBack: () -> Unit,
    // Sheet actions report how they ended: null = accepted (the sheet closes), or the reason
    // (the sheet stays open with the typed text).
    onRespond: (String, (String?) -> Unit) -> Unit,
    onClose: (String?, (String?) -> Unit) -> Unit,
    onNudge: (String?, (String?) -> Unit) -> Unit,
    onEscalate: (String?) -> Unit,
    onAcceptTask: (String?) -> Unit,
    onRejectTask: (String, (String?) -> Unit) -> Unit,
    onConvert: (String, String, String?, Int, (String?) -> Unit) -> Unit,
    onOpenTask: (String) -> Unit,
    // Portal link chips + post-resolve refresh (optional; MainActivity may wire them).
    onOpenRequest: ((String) -> Unit)? = null,
    onOpenAgent: ((String) -> Unit)? = null,
    onResolved: () -> Unit = {},
    // Pull to refresh (iPhone .refreshable): reloads the workspace data behind the request.
    onRefresh: () -> kotlinx.coroutines.Job? = { null },
) {
    val p = Orcha.palette
    val req = state.selectedRequest
    val baseUrl = state.selectedContainer?.baseUrl
    val portalHandler = LocalPortalLinkHandler.current ?: PortalLinkHandler(baseUrl, onOpenTask, onOpenRequest, onOpenAgent)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // A refreshed snapshot that shows the close lets the optimistic "resolved" go.
    LaunchedEffect(state.snapshot) { ResolveUndoStore.reconcile(state.snapshot?.requests.orEmpty()) }
    val resolve: () -> Unit = resolve@{
        val r = req ?: return@resolve
        val actor = humanIdOf(state) ?: return@resolve
        val base = baseUrl ?: return@resolve
        ResolveUndoStore.schedule(base, r.id, actor, onDone = onResolved)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val shown = launch {
                val result = snackbar.showSnackbar("Resolved", actionLabel = "Undo", duration = SnackbarDuration.Indefinite)
                if (result == SnackbarResult.ActionPerformed && ResolveUndoStore.undo(r.id)) {
                    snackbar.showSnackbar("Kept open", duration = SnackbarDuration.Short)
                }
            }
            // Ends early when the resolve is sent early (the app went to the background) or undone.
            withTimeoutOrNull(RESOLVE_UNDO_MS) { snapshotFlow { ResolveUndoStore.isPending(r.id) }.first { !it } }
            if (snackbar.currentSnackbarData?.visuals?.message == "Resolved") snackbar.currentSnackbarData?.dismiss()
            shown.join()
        }
    }
    val humanId = state.selectedContainer?.humanAgentId
    // server rows never carry aliases — resolve from snapshot.agents (web data.js:118-119)
    val agents = state.snapshot?.agents.orEmpty()
    val fromAlias = RequestsView.aliasFor(agents, req?.requesterId) ?: req?.requesterAlias
    val toAlias = RequestsView.aliasFor(agents, req?.targetId) ?: req?.targetAlias
    var sheet by remember { mutableStateOf(RequestSheet.None) }
    var sheetError by remember { mutableStateOf<String?>(null) }
    val closeSheet = { sheet = RequestSheet.None; sheetError = null }
    val sheetResult: (String?) -> Unit = { reason -> if (reason == null) closeSheet() else sheetError = reason }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmOwnerClose by remember { mutableStateOf(false) }
    // Who closed it and why, plus the detail (code-thread link): the project's request list row (iPhone loadExtras).
    var extras by remember(req?.id) { mutableStateOf<io.openorcha.mobile.data.InboxRequestExtrasDto?>(null) }
    var pulling by remember { mutableStateOf(false) }
    var extrasTick by remember { mutableStateOf(0) }
    val cid = state.selectedContainer?.id
    LaunchedEffect(req?.id, req?.status, extrasTick) {
        val r = req ?: return@LaunchedEffect
        val base = baseUrl ?: return@LaunchedEffect
        val c = cid ?: return@LaunchedEffect
        // Extras only enrich the screen; the snapshot row still renders when this fails.
        runCatching { io.openorcha.mobile.data.InboxApi.requestExtras(base, c, r.status) }
            .getOrNull()?.requests?.firstOrNull { it.id == r.id }?.let { extras = it }
    }

    CompositionLocalProvider(LocalPortalLinkHandler provides portalHandler) {
    Scaffold(
        containerColor = p.bg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = p.bg, titleContentColor = p.text),
                    title = { Text("Request", style = ltype(LType.Headline)) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(OrchaIcons.ArrowBack, "Back", tint = p.text2) } },
                    actions = {
                        if (req != null) {
                            // Escalate is the only overflow action left — Nudge + Close live in the
                            // universal operator tier (flow 07a).
                            val isRequester = req.requesterId == humanId
                            if (req.status in setOf("open", "answered") && isRequester) {
                                IconButton(onClick = { menuOpen = true }) { Icon(OrchaIcons.MoreVert, "More actions", tint = p.text2) }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(text = { Text("Escalate to a human") }, onClick = { menuOpen = false; onEscalate(null) })
                                }
                            }
                        }
                    },
                )
                LDivider()
            }
        },
    ) { padding ->
        if (req == null) {
            LEmptyState(
                icon = OrchaIcons.Inbox,
                title = "Request not found",
                message = "Refresh the workspace.",
                modifier = Modifier.padding(padding).padding(16.dp),
            )
            return@Scaffold
        }
        val isRequester = req.requesterId == humanId
        val isTarget = req.targetId == humanId || req.targetId == null

        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = {
                pulling = true
                extrasTick++
                // The pull ends when the workspace load ends (iPhone awaits model.refresh()).
                scope.launch { withTimeoutOrNull(15_000) { onRefresh()?.join() }; pulling = false }
            },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.l),
            verticalArrangement = Arrangement.spacedBy(LSpace.l),
        ) {
            RequestDetailContent(
                state = state, req = req, agents = agents, humanId = humanId,
                palette = p,
                fromAlias = fromAlias, toAlias = toAlias,
                isRequester = isRequester, isTarget = isTarget,
                onSheet = { sheetError = null; sheet = it },
                onConfirmOwnerClose = { confirmOwnerClose = true },
                onResolve = resolve,
                onUndoResolve = { ResolveUndoStore.undo(req.id); snackbar.currentSnackbarData?.dismiss() },
                onAcceptTask = onAcceptTask, onOpenTask = onOpenTask,
                extras = extras,
            )
        }
        }

        when (sheet) {
            RequestSheet.Respond -> TextSheet(
                kicker = "RESPOND", title = req.payload, label = "Your answer", required = true,
                confirm = "Respond", busy = state.actionInFlight,
                error = sheetError, onDismiss = closeSheet,
            ) { sheetError = null; onRespond(it, sheetResult) }
            RequestSheet.Reject -> TextSheet(
                kicker = "REJECT TASK REQUEST", title = req.payload, label = "Why not? (required)", required = true,
                confirm = "Reject", busy = state.actionInFlight, destructive = true,
                error = sheetError, onDismiss = closeSheet,
            ) { sheetError = null; onRejectTask(it, sheetResult) }
            RequestSheet.Nudge -> {
                val who = (if (req.status == "open") toAlias else fromAlias) ?: "the other agent"
                val routed = if (req.status == "open") {
                    "Wakes $who — they still owe an answer."
                } else {
                    "Wakes $who — they must act on the answer or close it."
                }
                TextSheet(
                    kicker = "NUDGE", title = routed, label = "Note (optional)", required = false,
                    confirm = "Nudge", busy = state.actionInFlight,
                    error = sheetError, onDismiss = closeSheet,
                ) { sheetError = null; onNudge(it.ifBlank { null }, sheetResult) }
            }
            RequestSheet.CloseWithReason -> TextSheet(
                kicker = "CLOSE REQUEST", title = "Closing someone else's request needs a reason.",
                label = "Reason — sent to ${fromAlias ?: "the owner"}", required = true,
                confirm = "Close", busy = state.actionInFlight, destructive = true,
                error = sheetError, onDismiss = closeSheet,
            ) { sheetError = null; onClose(it, sheetResult) }
            RequestSheet.Convert -> ConvertSheet(
                busy = state.actionInFlight,
                agents = state.snapshot?.agents.orEmpty().filter { it.kind == "ai" && it.terminatedAt == null }.map { it.alias },
                error = sheetError, onDismiss = closeSheet,
            ) { title, dod, assignee -> sheetError = null; onConvert(title, dod, assignee, 100, sheetResult) }
            RequestSheet.None -> Unit
        }

        // Owner close (your own request) — a quick confirm, no reason needed (flow 07a §5).
        if (confirmOwnerClose) {
            KeepInList()
            AlertDialog(
                onDismissRequest = { confirmOwnerClose = false },
                title = { Text(if (req.status == "answered") "Resolve this request?" else "Close this request?") },
                // The server sends the answering side a "closed" notice (request_close_routes.py).
                text = { Text("${toAlias ?: "The other party"} gets a notice that it was closed.") },
                confirmButton = {
                    TextButton(onClick = { confirmOwnerClose = false; onClose(null) {} }) {
                        Text(if (req.status == "answered") "Resolve" else "Close", color = p.accent)
                    }
                },
                dismissButton = { TextButton(onClick = { confirmOwnerClose = false }) { Text("Cancel", color = p.muted) } },
                containerColor = p.raised,
            )
        }
    }
}
}

@Composable
internal fun TimelineDot(label: String, at: String?, reached: Boolean) {
    val p = Orcha.palette
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.m),
        modifier = Modifier.padding(vertical = 6.dp),
    ) {
        Box(Modifier.size(7.dp).background(if (reached) p.muted else p.border2, CircleShape))
        Text(label, style = ltype(LType.Body), color = if (reached) p.text2 else p.faint, modifier = Modifier.weight(1f))
        Text(MobileUx.agoLabel(at) ?: "", style = ltype(LType.Meta), color = p.faint)
    }
}

/** Shared one-field bottom sheet (respond / reject / nudge / close-with-reason). */

/** The paired human acting on requests (the requester for a Resolve). */
internal fun humanIdOf(state: OrchaUiState): String? = state.selectedContainer?.humanAgentId

package io.openorcha.mobile.ui.screens

/* Settings › Execution › Budgets & limits and Agent worktrees (web Settings › Execution).
   Owners and manage_autonomy holders edit (worktree settings and "Clean up now" too — the
   backend's SETTINGS_GRANT); everyone else reads. "Clean up now" files a request the host
   notifier carries out, then polls it every 2 s for up to 30 s (iOS AgentWorktreesScreen). */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.openorcha.mobile.data.AgentWorktreesResponse
import io.openorcha.mobile.data.BudgetStatusDto
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.ProjectBudgetsResponse
import io.openorcha.mobile.data.ProjectLimitsResponse
import io.openorcha.mobile.data.ProjectMembersResponse
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.data.WorktreeActionsApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import io.openorcha.mobile.domain.Access
import io.openorcha.mobile.domain.BudgetLimitInput
import io.openorcha.mobile.domain.Grant
import io.openorcha.mobile.domain.MetricsFormat
import io.openorcha.mobile.domain.ParsedBudgetLimit
import io.openorcha.mobile.domain.ProjectAuthority
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.launch

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ProjectBudgetsScreen(container: StoredContainer, worktrees: Boolean, onBack: () -> Unit) {
    val p = Orcha.palette
    val base = container.baseUrl
    val actor = container.humanAgentId
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var members by remember { mutableStateOf<ProjectMembersResponse?>(null) }
    var limits by remember { mutableStateOf<ProjectLimitsResponse?>(null) }
    var budgets by remember { mutableStateOf<ProjectBudgetsResponse?>(null) }
    var wt by remember { mutableStateOf<AgentWorktreesResponse?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var usd by remember { mutableStateOf("") }
    var tokens by remember { mutableStateOf("") }
    var maxAgents by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)

    var refreshing by remember { mutableStateOf(false) }
    var budgetError by remember { mutableStateOf<String?>(null) }
    var limitsError by remember { mutableStateOf<String?>(null) }
    suspend fun load() {
        members = runCatching { ProjectApi.members(base, container.id) }.getOrNull()
        if (worktrees) {
            runCatching { ProjectApi.agentWorktrees(base, container.id) }
                .onSuccess { wt = it; loadError = null }.onFailure { loadError = routineErrorText(it) }
        } else {
            runCatching { ProjectApi.limits(base, container.id) }
                .onSuccess { limits = it; limitsError = null; maxAgents = it.maxAutoAgents.toString() }
                .onFailure { limitsError = routineErrorText(it) }
            runCatching { ProjectApi.budgets(base, container.id) }
                .onSuccess {
                    budgetError = null
                    budgets = it
                    usd = it.project.limits.usd?.let { v -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString() }.orEmpty()
                    tokens = it.project.limits.tokens?.toString().orEmpty()
                }
                .onFailure { budgetError = routineErrorText(it) }
        }
    }
    LaunchedEffect(container.id, worktrees) { load() }

    val access = LocalAccess.current
    // One permission per control: budgets and worktrees need 'manage autonomy', the agent limit 'manage agents'.
    val canEdit = ProjectAuthority.can(access, members, actor, Grant.MANAGE_AUTONOMY)
    val canLimit = ProjectAuthority.can(access, members, actor, Grant.MANAGE_AGENTS)
    var confirmCleanup by remember { mutableStateOf(false) }
    val cleanCount = wt?.inventory?.let { inv -> if (inv.items.isNotEmpty()) inv.items.count { it.state == "clean" } else inv.counts["clean"] ?: 0 } ?: 0

    fun save(what: String, block: suspend () -> Unit) {
        busy = true
        scope.launch {
            runCatching { block() }
                .onSuccess { snackbar.showSnackbar("$what saved."); load() }
                .onFailure { snackbar.showSnackbar("Couldn't save — " + routineErrorText(it) + ".") }
            busy = false
        }
    }

    fun cleanUp() {
        busy = true
        scope.launch {
            runCatching { WorktreeActionsApi.cleanUpAndWait(base, container.id, actor) }
                .onSuccess { a ->
                    snackbar.showSnackbar(
                        when {
                            a.pending -> "Waiting for the notifier — it runs this as soon as it's back."
                            a.status == "failed" -> "Not done — " + (a.error ?: "the notifier couldn't do it") + "."
                            else -> "Clean-up done."
                        },
                    )
                    load()
                }
                .onFailure { if (it !is kotlinx.coroutines.CancellationException) snackbar.showSnackbar("Couldn't send that — " + routineErrorText(it) + ".") }
            busy = false
        }
    }

    if (confirmCleanup) {
        KeepInList()
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            containerColor = p.surface,
            title = { Text("Clean up clean worktrees?", style = ltype(LType.Headline), color = p.text) },
            text = {
                Text(
                    "Only Embodent scaffolding is in them. The worktrees and their branches are removed. Worktrees with output or unmerged commits are left alone.",
                    style = ltype(LType.Body), color = p.text2,
                )
            },
            confirmButton = { TextButton(onClick = { confirmCleanup = false; cleanUp() }) { Text("Clean up $cleanCount", color = p.danger) } },
            dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("Cancel", color = p.text2) } },
        )
    }

    Scaffold(
        containerColor = p.bg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { LTopBar(title = if (worktrees) "Agent worktrees" else "Budgets & limits", onBack = onBack) },
    ) { padding ->
        androidx.compose.material3.pulltorefresh.PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { refreshing = true; scope.launch { load(); refreshing = false } },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(LSpace.l),
            verticalArrangement = Arrangement.spacedBy(LSpace.xl),
        ) {
            if (worktrees) {
                item(key = "wt-intro") { Text(io.openorcha.mobile.domain.WorktreeUx.INTRO, style = ltype(LType.Meta), color = p.text2) }
                // Row 297 (iPhone): spinner, then a Try again page when the first read fails.
                if (wt == null) {
                    val err = loadError
                    item(key = "wt-state") {
                        if (err != null) {
                            io.openorcha.mobile.ui.components.LEmptyState(
                                icon = io.openorcha.mobile.ui.icons.OrchaIcons.WarningAmber,
                                title = "Couldn't load agent worktrees",
                                message = err.replaceFirstChar { it.uppercase() } + ".",
                                actionTitle = "Try again",
                                onAction = { loadError = null; scope.launch { load() } },
                            )
                        } else {
                            Box(Modifier.fillMaxWidth().padding(top = LSpace.xl), contentAlignment = Alignment.Center) {
                                androidx.compose.material3.CircularProgressIndicator(color = p.accent)
                            }
                        }
                    }
                }
            }
            loadError?.takeIf { !worktrees || wt != null }?.let { item { Text("Couldn't load — $it.", style = ltype(LType.Body), color = p.danger) } }
            if (worktrees && !canEdit) {
                ProjectAuthority.denial(
                    access, Grant.MANAGE_AUTONOMY, "Changing worktree clean-up",
                    withoutSignIn = "Only the project owner or someone allowed to manage autonomy can change worktree clean-up.",
                )?.let { item { Text(it, style = ltype(LType.Meta), color = p.muted) } }
            }
            if (worktrees) {
                wt?.let { w -> item { WorktreeSection(
                    w, canEdit && !busy,
                    onCleanUp = if (canEdit && cleanCount > 0) ({ confirmCleanup = true }) else null,
                    cleaning = busy,
                ) { auto, days ->
                    save("Worktree cleanup") { ProjectApi.setWorktreeSettings(base, container.id, actor, auto, days) }
                } } }
            } else {
                if (budgets == null) {
                    item(key = "budget-state") {
                        LSection("Project budget") {
                            val err = budgetError
                            if (err != null) {
                                io.openorcha.mobile.ui.components.Banner(
                                    io.openorcha.mobile.ui.components.BannerKind.Warn,
                                    "Budget is temporarily unavailable — $err",
                                    action = "Retry",
                                    onAction = { budgetError = null; scope.launch { load() } },
                                )
                            } else {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator(color = p.accent) }
                            }
                        }
                    }
                }
                budgets?.let { b ->
                    item(key = "budget") {
                        LSection("Project budget") {
                            // Row 135 (iPhone budgetCard): period and reset, runs, not-metered runs, override note.
                            Text(io.openorcha.mobile.domain.ProjectBudgetUx.caption(b), style = ltype(LType.Micro), color = p.muted)
                            LCard {
                                Column(Modifier.padding(bottom = LSpace.m), verticalArrangement = Arrangement.spacedBy(LSpace.xs)) {
                                    UsageLine(b.project, "This month")
                                    if (b.project.paused) {
                                        Text(b.project.reason ?: "New runs are paused for every agent — the project budget is reached.", style = ltype(LType.Meta), color = p.danger)
                                    }
                                    Text(io.openorcha.mobile.domain.ProjectBudgetUx.runsLine(b.project), style = ltype(LType.Meta), color = p.text2)
                                    io.openorcha.mobile.domain.ProjectBudgetUx.unmeteredLine(b.project)?.let { Text(it, style = ltype(LType.Micro), color = p.muted) }
                                    io.openorcha.mobile.domain.ProjectBudgetUx.overrideLine(b)?.let { Text(it, style = ltype(LType.Micro), color = p.warn) }
                                }
                                if (canEdit) {
                                    val parsedUsd = BudgetLimitInput.parseUsd(usd)
                                    val parsedTokens = BudgetLimitInput.parseTokens(tokens)
                                    val budgetInvalid = BudgetLimitInput.validationError(usd, tokens)
                                    OrchaField(
                                        usd, { usd = it },
                                        label = "Monthly limit (USD)", placeholder = "No limit", maxLines = 1,
                                        isError = parsedUsd is ParsedBudgetLimit.Invalid,
                                    )
                                    OrchaField(
                                        tokens, { tokens = it },
                                        label = "Monthly limit (tokens)", placeholder = "No limit", maxLines = 1,
                                        isError = parsedTokens is ParsedBudgetLimit.Invalid,
                                        supporting = "Leave blank for no limit. Agents stop starting new runs once a limit is reached.",
                                    )
                                    budgetInvalid?.let { msg ->
                                        // 16dp: the same left edge as the helper line in the field above.
                                        Text(msg, Modifier.padding(start = 16.dp), style = ltype(LType.Meta), color = p.danger)
                                    }
                                    LButton("Save budget", {
                                        if (parsedUsd !is ParsedBudgetLimit.Invalid && parsedTokens !is ParsedBudgetLimit.Invalid) {
                                            val usdValue = (parsedUsd as? ParsedBudgetLimit.Value)?.amount
                                            val tokensValue = (parsedTokens as? ParsedBudgetLimit.Value)?.amount
                                            save("Budget") { ProjectApi.setProjectBudget(base, container.id, actor, usdValue, tokensValue) }
                                        }
                                    }, kind = LButtonKind.Primary, size = LSize.Small, enabled = !busy && budgetInvalid == null)
                                    // Row 134 (iPhone): let agents run again this month without a new limit, or end that.
                                    if (b.project.state == "exceeded" && !b.project.override.active) {
                                        LButton("Override this month", {
                                            save("Override") { ProjectApi.setProjectOverride(base, container.id, actor, grant = true) }
                                        }, kind = LButtonKind.Ghost, size = LSize.Small, enabled = !busy)
                                    } else if (b.project.override.active) {
                                        LButton("Revoke override", {
                                            save("Override") { ProjectApi.setProjectOverride(base, container.id, actor, grant = false) }
                                        }, kind = LButtonKind.Ghost, size = LSize.Small, enabled = !busy)
                                    }
                                } else {
                                    Text(
                                        "Limit: " + listOfNotNull(b.project.limits.usd?.let(MetricsFormat::usd), b.project.limits.tokens?.let { MetricsFormat.tokens(it) + " tokens" })
                                            .ifEmpty { listOf("No limit") }.joinToString(" · "),
                                        style = ltype(LType.Body), color = p.text2,
                                    )
                                    LockedReason(access, Grant.MANAGE_AUTONOMY, "Changing the project budget")
                                }
                            }
                        }
                    }
                    if (b.agents.isNotEmpty()) {
                        item(key = "agents") {
                            LSection("Agents", count = b.agents.size) {
                                LCard {
                                    b.agents.forEachIndexed { i, a ->
                                        if (i > 0) LDivider(Modifier.padding(vertical = LSpace.xs))
                                        UsageLine(a, a.alias ?: "Agent")
                                    }
                                }
                                Text("Set an agent's own limit from its page.", style = ltype(LType.Meta), color = p.muted)
                            }
                        }
                    }
                }
                if (limits == null) {
                    item(key = "limit-state") {
                        LSection("Agent limit") {
                            val err = limitsError
                            if (err != null) Text("Couldn't load the agent limit — $err", style = ltype(LType.Meta), color = p.danger)
                            else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator(color = p.accent) }
                        }
                    }
                }
                limits?.let { l ->
                    item(key = "limit") {
                        LSection("Agent limit") {
                            LCard {
                                Text(io.openorcha.mobile.domain.ProjectBudgetUx.agentLimitDesc(l.autoAgentsInUse), Modifier.padding(bottom = LSpace.s), style = ltype(LType.Body), color = p.text)
                                if (canLimit) {
                                    OrchaField(maxAgents, { maxAgents = it.filter(Char::isDigit).take(2) }, label = "Agent limit", maxLines = 1,
                                        supporting = "Between ${l.minMaxAutoAgents} and ${l.maxMaxAutoAgents}.")
                                    val n = maxAgents.toIntOrNull()
                                    LButton("Save limit", {
                                        if (n != null) save("Agent limit") { ProjectApi.setLimits(base, container.id, actor!!, n) }
                                    }, kind = LButtonKind.Primary, size = LSize.Small,
                                        enabled = !busy && actor != null && n != null && n in l.minMaxAutoAgents..l.maxMaxAutoAgents)
                                } else {
                                    Text("Limit: ${l.maxAutoAgents}", style = ltype(LType.Body), color = p.text)
                                    LockedReason(access, Grant.MANAGE_AGENTS, "Changing the agent limit")
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/** Why a control of this screen is locked, under the value it shows (iOS `manageDenialReason`). */
@Composable
private fun LockedReason(access: Access, grant: String, action: String) {
    ProjectAuthority.denial(access, grant, action, withoutSignIn = Access.needs(grant, action))
        ?.let { Text(it, style = ltype(LType.Meta), color = Orcha.palette.muted) }
}

@Composable
private fun UsageLine(s: BudgetStatusDto, label: String) {
    val p = Orcha.palette
    // Row 413 (iPhone UsageBudgetRow): name and spend on their own lines, so a long spend never hides the name.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = ltype(LType.BodyEmph), color = p.text)
        val spend = MetricsFormat.usd(s.usage.spendUsd) + (s.limits.usd?.let { " of " + MetricsFormat.usd(it) } ?: "")
        val tok = MetricsFormat.tokens(s.usage.tokens) + " tokens" + (s.limits.tokens?.let { " of " + MetricsFormat.tokens(it) } ?: "")
        Text("$spend · $tok", style = ltype(LType.Meta), color = if (s.paused) p.danger else p.text2)
    }
}

@Composable
private fun WorktreeSection(
    w: AgentWorktreesResponse,
    canEdit: Boolean,
    onCleanUp: (() -> Unit)? = null,
    cleaning: Boolean = false,
    onSave: (Boolean, Int) -> Unit,
) {
    val p = Orcha.palette
    val ux = io.openorcha.mobile.domain.WorktreeUx
    var auto by remember(w) { mutableStateOf(w.settings.autoCleanup) }
    var days by remember(w) { mutableStateOf(w.settings.graceDays) }
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.l)) {
        LSection("Cleanup") {
            LCard {
                // Row 298: the server removes clean worktrees (not "merged" ones) — iPhone words.
                ProjectCheckRow(ux.AUTO_TITLE, auto, enabled = canEdit) { auto = it }
                Text(ux.AUTO_HELP, style = ltype(LType.Micro), color = p.muted)
                LDivider(Modifier.padding(vertical = LSpace.s))
                // Row 296: any whole number of days the server accepts (0-90), as on iPhone.
                Row(
                    Modifier.padding(bottom = LSpace.s),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(ux.graceLabel(days), style = ltype(LType.BodyEmph), color = p.text)
                        Text(ux.GRACE_HELP, style = ltype(LType.Micro), color = p.muted)
                    }
                    LButton("−", { days = ux.clampGrace(days - 1) }, kind = LButtonKind.Secondary, size = LSize.Small,
                        enabled = canEdit && days > ux.graceRange.first,
                        modifier = Modifier.semantics { contentDescription = "One day fewer" })
                    LButton("+", { days = ux.clampGrace(days + 1) }, kind = LButtonKind.Secondary, size = LSize.Small,
                        enabled = canEdit && days < ux.graceRange.last,
                        modifier = Modifier.semantics { contentDescription = "One day more" })
                }
                if (canEdit) {
                    LButton("Save", { onSave(auto, days) }, kind = LButtonKind.Primary, size = LSize.Small,
                        enabled = auto != w.settings.autoCleanup || days != w.settings.graceDays)
                }
            }
        }
        // Row 295: each worktree with agent, task, size, age and state (iPhone listSection).
        val inv = w.inventory
        val items = ux.sorted(inv?.items.orEmpty())
        LSection("Worktrees", count = if (inv == null) null else items.size) {
            Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                when {
                    inv == null -> Text(ux.NOT_REPORTED, style = ltype(LType.Meta), color = p.muted)
                    items.isEmpty() -> Text(ux.NONE, style = ltype(LType.Meta), color = p.muted)
                    else -> {
                        if (inv.totalBytes > 0) {
                            Text(
                                "${MetricsFormat.bytes(inv.totalBytes)} in total · ${MetricsFormat.bytes(inv.reclaimableBytes)} reclaimable",
                                style = ltype(LType.Micro), color = p.muted,
                            )
                        }
                        LCard(padding = 0.dp) {
                            items.forEachIndexed { i, item ->
                                if (i > 0) LDivider()
                                WorktreeRow(item)
                            }
                        }
                    }
                }
                if (onCleanUp != null) {
                    LButton(if (cleaning) "Cleaning up…" else "Clean up now (${cleanCountOf(items, inv)})", onCleanUp, size = LSize.Small, enabled = !cleaning)
                }
            }
        }
    }
}

private fun cleanCountOf(items: List<io.openorcha.mobile.data.WorktreeItemDto>, inv: io.openorcha.mobile.data.WorktreeInventoryDto?): Int =
    if (items.isNotEmpty()) items.count { it.state == "clean" } else inv?.counts?.get("clean") ?: 0

@Composable
private fun WorktreeRow(item: io.openorcha.mobile.data.WorktreeItemDto) {
    val p = Orcha.palette
    val ux = io.openorcha.mobile.domain.WorktreeUx
    val tint = when (item.state) {
        "clean" -> p.ok
        "unmerged" -> p.warn
        "in-use", "has-output" -> p.accent
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(LSpace.m).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The whole name: a tag that does not fit beside it (large text) goes under it.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(item.name.ifEmpty { item.path.substringAfterLast('/') }, style = ltype(LType.BodyEmph), color = p.text, modifier = Modifier.padding(end = LSpace.s))
            LTag(ux.stateLabel(item.state), tint = tint)
        }
        Text(ux.subtitle(item), style = ltype(LType.Micro), color = p.muted)
    }
}


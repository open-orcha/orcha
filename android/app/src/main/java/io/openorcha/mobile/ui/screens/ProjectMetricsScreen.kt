package io.openorcha.mobile.ui.screens

/* Metrics & usage (web cloud/metrics/MetricsPage): range pills (7 / 30 days) over the one
   aggregate GET /metrics?days=, summary tiles, runs per UTC day, cost & activity by agent
   (tap → spend drilldown sheet), agent performance (verified throughput, first pass,
   rework — GET /metrics/performance?range=), token usage (5h / 7d / all, quota, token mix,
   latest wake) and budget meters. Pull to refresh. Open from the workspace ⋯. */

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.PerfRowDto
import io.openorcha.mobile.data.PerformanceResponse
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.mutableIntStateOf
import io.openorcha.mobile.data.MetricsSummaryResponse
import io.openorcha.mobile.data.MxAgentDto
import io.openorcha.mobile.data.ProjectBudgetsResponse
import io.openorcha.mobile.data.TokenUsageResponse
import io.openorcha.mobile.data.UsageApi
import io.openorcha.mobile.domain.UsageFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectMetricsScreen(container: StoredContainer, onBack: () -> Unit) {
    val p = Orcha.palette
    var days by remember { mutableIntStateOf(7) }
    var range by remember { mutableStateOf("7d") }
    var tokenWindow by remember { mutableStateOf("7d") }
    var summary by remember { mutableStateOf<MetricsSummaryResponse?>(null) }
    var summaryError by remember { mutableStateOf<String?>(null) }
    var perf by remember { mutableStateOf<PerformanceResponse?>(null) }
    var perfError by remember { mutableStateOf<String?>(null) }
    var usage by remember { mutableStateOf<TokenUsageResponse?>(null) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var insights by remember { mutableStateOf<List<io.openorcha.mobile.data.SpendInsightDto>?>(null) }
    var insightsError by remember { mutableStateOf<String?>(null) }
    var budgets by remember { mutableStateOf<ProjectBudgetsResponse?>(null) }
    var catalog by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var reload by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var drill by remember { mutableStateOf<SpendDrill?>(null) }
    var perfAgent by remember { mutableStateOf<PerfRowDto?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(container.id, days, reload) {
        summaryError = null
        runCatching { UsageApi.summary(container.baseUrl, container.id, days) }
            .onSuccess { summary = it }
            .onFailure { summaryError = routineErrorText(it) }
        refreshing = false
    }
    // Row 117 (iPhone MetricsScreen): project-wide suggestions, 7 days or all time with the 30-day pill.
    LaunchedEffect(container.id, days, reload) {
        insightsError = null
        runCatching { UsageApi.insights(container.baseUrl, container.id, if (days == 30) "all" else "7d").insights }
            .onSuccess { insights = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; insightsError = routineErrorText(it).replaceFirstChar { c -> c.uppercase() } + "." }
    }
    LaunchedEffect(container.id, range, reload) {
        perfError = null
        runCatching { ProjectApi.performance(container.baseUrl, container.id, range) }
            .onSuccess { perf = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; perfError = routineErrorText(it).replaceFirstChar { c -> c.uppercase() } + "." }
    }
    LaunchedEffect(container.id, reload) {
        usageError = null
        runCatching { UsageApi.tokenUsage(container.baseUrl, container.id) }
            .onSuccess { usage = it }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; if (usage == null) usageError = routineErrorText(it).replaceFirstChar { c -> c.uppercase() } + "." }
        runCatching { ProjectApi.budgets(container.baseUrl, container.id) }.onSuccess { budgets = it }
    }
    LaunchedEffect(container.baseUrl) {
        runCatching { UsageApi.models(container.baseUrl) }
            .onSuccess { r -> catalog = r.models.mapNotNull { m -> m.name?.let { m.id to it } }.toMap() }
    }

    // Row 116 (iPhone): one agent's figures; Back returns to the same place in the list.
    perfAgent?.let { a ->
        AgentPerformanceScreen(container, a.agentId.orEmpty(), a.alias ?: "Agent", range) { perfAgent = null }
        return
    }

    Scaffold(containerColor = p.bg, topBar = { LTopBar(title = "Metrics", onBack = onBack) }) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { refreshing = true; reload++ },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(LSpace.l),
                verticalArrangement = Arrangement.spacedBy(LSpace.xl),
            ) {
                item {
                    // Row 110 (iPhone): the window pills, a "How cost is estimated" button and the scope line.
                    var costHelp by remember { mutableStateOf(false) }
                    val scope = UsageFormat.scopeLine(container.displayName, summary?.days ?: days)
                    Column(verticalArrangement = Arrangement.spacedBy(LSpace.xs)) {
                        androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                LSegmented(options = UsageFormat.SUMMARY_WINDOWS, selection = days, onSelect = { days = it; summary = null })
                            }
                            androidx.compose.material3.IconButton(onClick = { costHelp = true }) {
                                androidx.compose.material3.Icon(OrchaIcons.Info, "How cost is estimated", tint = p.muted)
                            }
                        }
                        Text(scope, style = ltype(LType.Micro), color = p.faint)
                    }
                    if (costHelp) {
                        KeepInList()
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { costHelp = false },
                            containerColor = p.surface,
                            title = { Text("How cost is estimated", style = ltype(LType.Headline), color = p.text) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                                    Text(scope, style = ltype(LType.Micro), color = p.muted)
                                    Text(UsageFormat.COST_EXPLAINER, style = ltype(LType.Meta), color = p.text2)
                                }
                            },
                            confirmButton = { androidx.compose.material3.TextButton(onClick = { costHelp = false }) { Text("Done", color = p.accent) } },
                        )
                    }
                }
                val s = summary
                when {
                    s == null && summaryError != null -> item {
                        LEmptyState(
                            OrchaIcons.WarningAmber, "Metrics are temporarily unavailable",
                            "Couldn't reach the metrics service. Your data is unaffected.\n" +
                                summaryError!!.replaceFirstChar { it.uppercase() } + ".",
                            actionTitle = "Retry", onAction = { reload++ },
                        )
                    }
                    s == null -> item { UsageSkeleton() }
                    s.totals.runs == 0 -> item {
                        LEmptyState(OrchaIcons.Schedule, "No agent runs in the last ${s.days} days", "Figures appear once agents wake and record usage.")
                    }
                    else -> {
                        item { UsageSummaryCard(s) }
                        item { AgentCostSection(s, catalog) { a -> drill = SpendDrill(a.agentId, a.alias, a.model, if (days == 30) "30d" else "7d") } }
                    }
                }
                item {
                    PerformanceSection(range, { range = it; perf = null }, perf, perfError, { reload++ }) { perfAgent = it }
                }
                budgets?.let { b -> item(key = "budgets") { UsageBudgetBars(b) } }
                item(key = "insights") { UsageInsightsList(insights, insightsError, "No insights yet.") { reload++ } }
                item {
                    val u = usage
                    TokenUsageSection(
                        tokenWindow, { tokenWindow = it }, u?.windows?.get(tokenWindow), u?.lastWake,
                        loaded = u != null, error = usageError, onRetry = { reload++ },
                        agents = u?.perAgent.orEmpty(),
                        onAgent = { a -> drill = SpendDrill(a.agentId, a.alias, summary?.perAgent?.firstOrNull { it.agentId == a.agentId }?.model, "all") },
                    )
                }
            }
        }
    }

    drill?.let { a ->
        UsageAgentSpendSheet(
            container = container,
            agentId = a.agentId,
            alias = a.alias,
            initialWindow = a.window,
            model = a.model,
            catalog = catalog,
            budgets = budgets,
            onDismiss = { drill = null },
        )
    }
}

/** The agent whose spend sheet is open, and the window it starts with. */
private data class SpendDrill(val agentId: String, val alias: String?, val model: String?, val window: String)

@Composable
private fun AgentCostSection(s: MetricsSummaryResponse, catalog: Map<String, String>, onSelect: (MxAgentDto) -> Unit) {
    val unreported = UsageFormat.costUnreported(s.totals)
    val complete = UsageFormat.costComplete(s.totals)
    val rows = UsageFormat.sortAgents(s.perAgent, byTokens = unreported)
    val maxCost = rows.maxOfOrNull { it.estCostUsd } ?: 0.0
    LSection("Cost & activity by agent", count = rows.size) {
        LCard(padding = 10.dp) {
            rows.forEachIndexed { i, a ->
                if (i > 0) LDivider(Modifier.padding(vertical = 4.dp))
                UsageAgentRow(
                    a = a,
                    modelName = UsageFormat.modelName(a.model, catalog),
                    costText = UsageFormat.usdOrNotReported(a.estCostUsd, complete),
                    barFraction = UsageFormat.costBarFraction(a.estCostUsd, maxCost, complete),
                    onClick = { onSelect(a) },
                )
            }
        }
    }
}

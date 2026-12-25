package io.openorcha.mobile.ui.screens

/* Agent performance (iPhone MetricsScreen performanceSection + AgentMetricsScreen): the figure cards with
   the sample under each one, the verified and rework chart, the agents and "What these mean". A tap on an
   agent opens all its figures (GET .../metrics/performance/agents/{aid}). */

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.PerfBucketDto
import io.openorcha.mobile.data.PerfMetricsDto
import io.openorcha.mobile.data.PerfRowDto
import io.openorcha.mobile.data.PerformanceResponse
import io.openorcha.mobile.data.ProjectApi
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.PerfUx
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LRow
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ModelProviderMark
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.CancellationException

@Composable
internal fun PerformanceSection(
    range: String,
    onRange: (String) -> Unit,
    d: PerformanceResponse?,
    error: String?,
    onRetry: () -> Unit,
    onAgent: (PerfRowDto) -> Unit,
) {
    val p = Orcha.palette
    val agents = PerfUx.listed(d?.agents.orEmpty())
    LSection("Agent performance", count = if (d == null) null else agents.size) {
        LSegmented(options = PerfUx.RANGES, selection = range, onSelect = onRange)
        when {
            d == null && error != null -> LCard { UsageInlineError("Couldn't load performance. $error", onRetry) }
            d == null -> LCard { UsageSkeleton() }
            else -> {
                PerfFigures(d.project.metrics)
                if (d.project.series.isNotEmpty()) LCard {
                    Text("Verified and rework", style = ltype(LType.Meta).copy(fontWeight = FontWeight.Medium), color = p.text2)
                    Spacer(Modifier.height(LSpace.s))
                    PerfBars(d.project.series)
                }
                LCard(padding = 0.dp) {
                    LRow(
                        "All agents", Modifier.semantics(mergeDescendants = true) {},
                        subtitle = PerfUx.rowLine(d.project.metrics), fullSubtitle = true,
                        leading = { Icon(OrchaIcons.Users, null, tint = p.muted, modifier = Modifier.size(24.dp)) },
                    )
                    agents.forEach { a ->
                        LDivider(inset = LSpace.m)
                        LRow(
                            (a.alias ?: "Agent") + if (a.retired) " (retired)" else "",
                            subtitle = PerfUx.rowLine(a.metrics), fullSubtitle = true,
                            onClick = a.agentId?.let { { onAgent(a) } },
                            leading = { LAvatar(a.alias ?: "?", isAI = true, size = 24.dp) },
                            trailing = a.agentId?.let { { Icon(OrchaIcons.ChevronRight, null, tint = p.faint, modifier = Modifier.size(16.dp)) } },
                        )
                    }
                }
                Definitions(d.minSample)
            }
        }
    }
}

/** The figure cards, two in each row; one in each row at the largest text sizes. */
@Composable
internal fun PerfFigures(m: PerfMetricsDto) {
    val p = Orcha.palette
    val tone = when (PerfUx.firstPassTone(m)) {
        PerfUx.Tone.Good -> p.ok
        PerfUx.Tone.Warn -> p.warn
        PerfUx.Tone.Bad -> p.danger
        null -> p.text
    }
    val cards = listOf(
        Triple("Verified", PerfUx.Figure("${m.tasksVerified}", true, "tasks"), p.text),
        Triple("First pass", PerfUx.firstPass(m), tone),
        Triple("Rework", PerfUx.Figure("${m.rework.total}", true, PerfUx.rework(m)), p.text),
        Triple("Time to verified", PerfUx.median(m), p.text),
        Triple("Cost / verified", PerfUx.costPerVerified(m), p.text),
        Triple("Plan approval", PerfUx.planApproval(m), p.text),
        Triple("Escalations", PerfUx.Figure("${m.escalations}", true, "asks sent to a human"), p.text),
    )
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
        cards.chunked(columns).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                row.forEach { (title, f, tint) -> FigureCard(title, f, tint, Modifier.weight(1f).fillMaxHeight()) }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FigureCard(title: String, f: PerfUx.Figure, tint: Color, modifier: Modifier) {
    val p = Orcha.palette
    LCard(modifier.semantics(mergeDescendants = true) {}) {
        Text(title, style = ltype(LType.Micro), color = p.muted)
        Text(
            f.text, style = ltype(if (f.known) LType.Title else LType.Meta),
            color = if (f.known) tint else p.muted, modifier = Modifier.padding(vertical = 4.dp),
        )
        Text(f.sub, style = ltype(LType.Micro), color = p.muted)
    }
}

/** Verified with rework on top for each period, the first and last day, and the key. */
@Composable
internal fun PerfBars(series: List<PerfBucketDto>) {
    val p = Orcha.palette
    val verified = p.accent
    val rework = p.warn
    val tick = p.border2
    val max = series.maxOf { it.verified + it.rework }
    Column(
        Modifier.clearAndSetSemantics { contentDescription = PerfUx.chartSummary(series) },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("peak $max", style = ltype(LType.Micro), color = p.muted)
        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
            val gap = (if (series.size > 14) 2.dp else 4.dp).toPx()
            val w = ((size.width - gap * (series.size - 1)) / series.size).coerceAtLeast(1f)
            val r = CornerRadius(2.dp.toPx())
            series.forEachIndexed { i, b ->
                val x = i * (w + gap)
                if (max == 0 || b.verified + b.rework == 0) {
                    drawRect(tick, Offset(x, size.height - 1.dp.toPx()), Size(w, 1.dp.toPx()))
                } else {
                    val vh = size.height * b.verified / max
                    val rh = size.height * b.rework / max
                    if (vh > 0) drawRoundRect(verified, Offset(x, size.height - vh), Size(w, vh), r)
                    if (rh > 0) drawRoundRect(rework, Offset(x, size.height - vh - rh), Size(w, rh), r)
                }
            }
        }
        Row {
            Text(PerfUx.bucketDay(series.first()), style = ltype(LType.Micro), color = p.muted, modifier = Modifier.weight(1f))
            if (series.size > 1) Text(PerfUx.bucketDay(series.last()), style = ltype(LType.Micro), color = p.muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(LSpace.m)) {
            Key("Verified", verified)
            Key("Rework", rework)
        }
    }
}

@Composable
private fun Key(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(label, style = ltype(LType.Micro), color = Orcha.palette.text2)
    }
}

/** "What these mean": the terms, closed at first. */
@Composable
private fun Definitions(minSample: Int) {
    val p = Orcha.palette
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = if (open) "Close" else "Open") { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("What these mean", style = ltype(LType.Meta), color = p.muted, modifier = Modifier.weight(1f))
            Icon(OrchaIcons.ExpandMore, null, tint = p.muted, modifier = Modifier.size(18.dp).rotate(if (open) 180f else 0f))
        }
        if (open) Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            PerfUx.DEFINITIONS.forEach { (term, meaning) ->
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("$term — ") }
                        append(meaning)
                    },
                    style = ltype(LType.Meta), color = p.text2,
                )
            }
            Text("Rates need at least $minSample decisions before they show.", style = ltype(LType.Meta), color = p.text2)
        }
    }
}

/** One agent's performance: its own range pills, role, all the figures and the chart. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentPerformanceScreen(container: StoredContainer, agentId: String, alias: String, startRange: String, onBack: () -> Unit) {
    val p = Orcha.palette
    var range by rememberSaveable(agentId) { mutableStateOf(startRange) }
    var data by remember(agentId) { mutableStateOf<PerfRowDto?>(null) }
    var error by remember(agentId) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    LaunchedEffect(container.id, agentId, range, reload) {
        error = null
        runCatching { ProjectApi.agentPerformance(container.baseUrl, container.id, agentId, range).agent }
            .onSuccess { data = it }
            .onFailure {
                if (it is CancellationException) throw it
                data = null
                error = routineErrorText(it).replaceFirstChar { c -> c.uppercase() } + "."
            }
        refreshing = false
    }
    Scaffold(containerColor = p.bg, topBar = { LTopBar(title = alias, onBack = onBack) }) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { refreshing = true; reload++ },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(LSpace.l),
                verticalArrangement = Arrangement.spacedBy(LSpace.l),
            ) {
                item { LSegmented(options = PerfUx.RANGES, selection = range, onSelect = { range = it; data = null }) }
                val a = data
                when {
                    a == null && error != null -> item {
                        LEmptyState(OrchaIcons.WarningAmber, "Couldn't load metrics", error, actionTitle = "Try again", onAction = { reload++ })
                    }
                    a == null -> item { UsageSkeleton() }
                    else -> {
                        (a.role?.takeIf { it.isNotBlank() } ?: a.model)?.let { role ->
                            item {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    ModelProviderMark(a.model, size = 12.dp, decorative = true)
                                    Text(role, style = ltype(LType.Meta), color = p.muted)
                                }
                            }
                        }
                        item { PerfFigures(a.metrics) }
                        if (a.series.isNotEmpty()) item {
                            LSection("Verified and rework") { LCard { PerfBars(a.series) } }
                        }
                    }
                }
            }
        }
    }
}

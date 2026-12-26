package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.domain.needsPlanDecision
import io.openorcha.mobile.domain.needsVerify
import io.openorcha.mobile.domain.inQa
import io.openorcha.mobile.domain.shownStatus
import io.openorcha.mobile.domain.waitTag
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.AgentDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.TaskInsightsUx
import io.openorcha.mobile.domain.TaskPaging
import io.openorcha.mobile.ui.TaskPagesController
import io.openorcha.mobile.ui.rememberTaskPages
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.rememberTaskInsights
import androidx.compose.runtime.collectAsState
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LPriorityGlyph
import io.openorcha.mobile.ui.components.LSearchField
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/* Tasks tab (flow 05 T1), Linear style — mirrors iOS TasksTabView: search + assignee
   lens, All / Active / Backlog / Done pills with counts, collapsible status groups
   (terminal groups start collapsed), and dense rows with priority bars, status glyph,
   title, mono short id + tags, assignee avatar and age. */

/** Web page size (issue 4): render cap + "Load more". */
private const val TASKS_PAGE = 30

/** The four top-level pills, mirroring the web Tasks page and iOS. */
internal enum class TaskScope(val label: String) {
    All("All"), Active("Active"), Backlog("Backlog"), Done("Done");

    companion object {
        fun of(status: String): TaskScope = when (status) {
            "pending", "not_ready", "backlog" -> Backlog
            "completed", "cancelled", "failed" -> Done
            else -> Active
        }
    }
}

/** Short, mono-friendly id like the web list ("a1b2c3"). */
internal val TaskDto.shortId: String get() = id.removePrefix("task-").take(6)

/**
 * Pill counts. With [serverCounts] (the snapshot's `task_status_counts`, every task past the
 * 1000-row cap, root excluded) the pills show the true totals; a loaded root task row adds
 * one, so "All" and the list agree. Without them (an older server, a lens or a search) the
 * pills count [rows], as before.
 */
internal fun taskScopeCounts(rows: List<TaskDto>, serverCounts: Map<String, Int>?): Map<TaskScope, Int> {
    val counts = mutableMapOf<TaskScope, Int>()
    if (serverCounts == null) {
        rows.forEach { counts.merge(TaskScope.of(it.status), 1, Int::plus) }
    } else {
        serverCounts.forEach { (status, n) -> counts.merge(TaskScope.of(status), n, Int::plus) }
        rows.forEach { if (it.isRoot) counts.merge(TaskScope.of(it.status), 1, Int::plus) }
    }
    counts[TaskScope.All] = counts.values.sum()
    return counts
}

internal fun isPlanWaiting(task: TaskDto): Boolean = task.needsPlanDecision

/** An alias is AI unless the roster says it's a human. */
internal fun isAiAlias(alias: String, agents: List<AgentDto>): Boolean =
    agents.firstOrNull { it.alias == alias }?.kind != "human"

internal fun String.capitalizedFirst(): String = replaceFirstChar { it.uppercase() }

@Composable
internal fun TasksTab(
    tasks: List<TaskDto>,
    agents: List<AgentDto>,
    onOpenTask: (String) -> Unit,
    /** Enables the leading-swipe "Reassign" (iOS parity) when the pairing has a human identity. */
    container: StoredContainer? = null,
    /** Reloads the snapshot after a reassign (wire `viewModel::refreshSelected`). */
    onTaskChanged: () -> Unit = {},
    /** Trailing swipe "Review plan" (iOS parity row 142): opens the workspace plan sheet. */
    onPlanSheet: ((TaskDto) -> Unit)? = null,
    /** Trailing swipe "Verify" (iOS parity row 142): opens the workspace verify sheet. */
    onVerifySheet: ((TaskDto) -> Unit)? = null,
    /** The snapshot's `task_total` (root included): rows past it load with "Load more (N more)". */
    taskTotal: Int? = null,
    /** The snapshot's `task_status_counts`; null on an older server. */
    statusCounts: Map<String, Int>? = null,
    /** Pages past the snapshot cap; the workspace owns it so pull to refresh can clear it. */
    taskPages: TaskPagesController? = null,
) {
    val p = Orcha.palette
    val pages = taskPages ?: rememberTaskPages()
    LaunchedEffect(pages, container?.id) { pages.bind(container?.id) }
    val pageState by pages.state.collectAsState()
    val extra = if (pageState.containerId == container?.id) pageState.extra else emptyList()
    val allTasks = remember(tasks, extra) { TaskPaging.merge(tasks, extra) }
    val remaining = TaskPaging.remaining(taskTotal, allTasks.size)
    val insights = rememberTaskInsights()
    val ins by insights.state.collectAsState()
    var reassigning by remember { mutableStateOf<TaskDto?>(null) }
    val canWrite = container?.humanAgentId != null && !LocalAccess.current.readsOnly
    LaunchedEffect(ins.notice) {
        if (ins.notice != null) { kotlinx.coroutines.delay(4_000); insights.clearNotice() }
    }
    var filter by rememberSaveable { mutableStateOf("All") }
    var scopeName by rememberSaveable { mutableStateOf(TaskScope.All.name) }
    val scope = TaskScope.valueOf(scopeName)
    var query by rememberSaveable { mutableStateOf("") }
    var collapsed by rememberSaveable { mutableStateOf(listOf("completed", "cancelled")) }
    var shown by rememberSaveable { mutableStateOf(TASKS_PAGE) }
    var lensOpen by rememberSaveable { mutableStateOf(false) }
    val aiAgents = agents.filter { it.kind == "ai" }
    // Reset paging only when the filters really change, not on the first run after a rotation.
    var pagedFor by rememberSaveable { mutableStateOf("$filter|$query|$scopeName") }
    LaunchedEffect(filter, query, scopeName) {
        val key = "$filter|$query|$scopeName"
        if (key != pagedFor) { pagedFor = key; shown = TASKS_PAGE }
    }
    // The Done pill would otherwise open on two collapsed headers and look empty.
    LaunchedEffect(scopeName) {
        if (scope == TaskScope.Done) collapsed = collapsed - setOf("completed", "cancelled")
    }

    // Filtering, counting and sorting run only when their inputs change, not on every recomposition.
    val derived = remember(allTasks, statusCounts, filter, query, scope, shown) {
        val lensScoped = when (filter) {
            "All" -> allTasks
            "Needs me" -> MobileUx.needsMe(allTasks)
            else -> allTasks.filter { it.assignees.contains(filter) || it.ownerAlias == filter }
        }
        val lensed = if (query.isBlank()) lensScoped else lensScoped.filter {
            it.title.contains(query, ignoreCase = true) ||
                (it.description ?: "").contains(query, ignoreCase = true) ||
                it.id.contains(query, ignoreCase = true)
        }
        // True totals only for the whole project: a lens or a search counts the loaded rows.
        val counts = taskScopeCounts(lensed, statusCounts.takeIf { filter == "All" && query.isBlank() })
        val filtered = if (scope == TaskScope.All) lensed else lensed.filter { TaskScope.of(it.status) == scope }
        // issue 4: cap the flat status/priority-ordered list, then group that slice (web mechanism)
        val ordered = filtered.sortedWith(
            compareBy<TaskDto> { MobileUx.taskGroupRank(it.shownStatus) }
                .thenBy { it.priority ?: 100 }
                .thenByDescending { it.createdAt ?: "" },
        )
        val visible = ordered.take(shown)
        val groups = visible.groupBy { it.shownStatus }.toList().sortedBy { MobileUx.taskGroupRank(it.first) }
        val options = TaskScope.entries.map { s ->
            s to "${s.label} ${counts[s] ?: 0}"
        }
        TasksDerived(lensed.size, filtered.isEmpty(), visible.size, ordered.size, groups, options)
    }
    val (lensedCount, filteredEmpty, visibleCount, orderedCount, groups, options) = derived

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(p.bg),
        contentPadding = PaddingValues(vertical = LSpace.s),
    ) {
        item(key = "search") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LSpace.l, vertical = LSpace.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LSpace.xs),
            ) {
                LSearchField(query, { query = it }, placeholder = "Search tasks", modifier = Modifier.weight(1f))
                Box {
                    IconButton(onClick = { lensOpen = true }) {
                        Icon(
                            OrchaIcons.Checklist,
                            contentDescription = "Filter by assignee: ${if (filter == "All") "Everyone" else filter}",
                            tint = if (filter == "All") p.muted else p.accent,
                        )
                    }
                    DropdownMenu(expanded = lensOpen, onDismissRequest = { lensOpen = false }, containerColor = p.raised) {
                        val lensOptions = listOf("All" to "Everyone", "Needs me" to "Needs me · ${MobileUx.needsMe(allTasks).size}") +
                            aiAgents.map { it.alias to it.alias }
                        lensOptions.forEach { (value, label) ->
                            DropdownMenuItem(
                                text = { Text(label, style = ltype(LType.Body), color = if (value == filter) p.accent else p.text) },
                                onClick = { filter = value; lensOpen = false },
                            )
                        }
                    }
                }
            }
        }
        ins.notice?.let { n ->
            item(key = "reassign-notice") {
                Banner(BannerKind.Info, n, Modifier.padding(horizontal = LSpace.l, vertical = LSpace.xs))
            }
        }
        item(key = "pills") {
            LSegmented(
                options = options,
                selection = scope,
                onSelect = { scopeName = it.name },
                modifier = Modifier.padding(horizontal = LSpace.l, vertical = LSpace.xs),
            )
        }
        if (filter != "All") {
            item(key = "lens") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LSpace.l),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (filter == "Needs me") "Showing tasks that need you" else "Showing $filter's tasks",
                        style = ltype(LType.Meta), color = p.text2, modifier = Modifier.weight(1f),
                    )
                    LButton("Clear", { filter = "All" }, kind = LButtonKind.Ghost, size = LSize.Small)
                }
            }
        }
        groups.forEach { (status, rows) ->
            val isCollapsed = status in collapsed
            item(key = "h-$status") {
                TaskGroupHeader(status, rows.size, isCollapsed) {
                    collapsed = if (isCollapsed) collapsed - status else collapsed + status
                }
            }
            if (!isCollapsed) {
                items(rows, key = { it.id }) { task ->
                    Column(Modifier.animateItem()) {
                        val start = if (canWrite && TaskInsightsUx.canReassign(task.isRoot, task.status)) {
                            TaskSwipeAction("Reassign", OrchaIcons.SmartToy, p.violet) { insights.clearError(); reassigning = task }
                        } else null
                        val end = when (trailingTaskAction(task.needsVerify, isPlanWaiting(task), canWrite)) {
                            "Verify" -> onVerifySheet?.let { open -> TaskSwipeAction("Verify", OrchaIcons.Check, p.ok) { open(task) } }
                            "Review plan" -> onPlanSheet?.let { open -> TaskSwipeAction("Review plan", OrchaIcons.Checklist, p.accent) { open(task) } }
                            else -> null
                        }
                        if (start != null || end != null) {
                            TaskSwipeRow(start, end) {
                                Box(Modifier.background(p.bg)) { TaskRow(task, onOpenTask, agents) }
                            }
                        } else {
                            TaskRow(task, onOpenTask, agents)
                        }
                        LDivider(Modifier.padding(start = 56.dp, end = LSpace.l))
                    }
                }
            }
        }
        if (orderedCount > visibleCount) {
            item(key = "tasks-load-more") {
                Text(
                    "Load more · $visibleCount of $orderedCount",
                    style = ltype(LType.BodyEmph),
                    color = p.accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { shown += TASKS_PAGE }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 14.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        // Past the snapshot cap: after the loaded rows all show, read the next page from the server.
        val pagedContainer = container
        val serverMore = orderedCount == visibleCount && remaining > 0 && pagedContainer != null
        if (serverMore && pagedContainer != null) {
            item(key = "tasks-server-more") {
                ServerLoadMoreRow(remaining, pageState.loading, pageState.failed) {
                    // Show the whole new page at once, not 30 of it.
                    shown = maxOf(shown, orderedCount + TaskPaging.SERVER_PAGE)
                    pages.loadMore(pagedContainer, tasks)
                }
            }
        }
        if (filteredEmpty && !serverMore) {
            item(key = "empty") {
                LEmptyState(
                    icon = OrchaIcons.Checklist,
                    title = if (query.isBlank()) "No tasks here" else "No matches",
                    message = if (query.isBlank()) "Nothing in this view yet. Create a task with the plus button to get an agent moving."
                    else "Nothing matches “$query”.",
                    modifier = Modifier.padding(LSpace.l),
                )
            }
        }
        item { Spacer(Modifier.height(72.dp)) }
    }
    val target = reassigning
    if (target != null && container != null) {
        ReassignSheet(target, agents, ins.busy, ins.actionError, onDismiss = { reassigning = null }) { agent ->
            insights.reassign(container, target.id, agent.id, agent.alias) { reassigning = null; onTaskChanged() }
        }
    }
}

/** "Load more (N more)" past the snapshot cap: a spinner while it loads, the retry words after a failure. */
@Composable
internal fun ServerLoadMoreRow(remaining: Int, loading: Boolean, failed: Boolean, named: Boolean = false, onLoad: () -> Unit) {
    val p = Orcha.palette
    Box(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !loading, onClick = onLoad)
            .heightIn(min = 48.dp)
            .padding(vertical = 14.dp)
            .semantics(mergeDescendants = true) { if (loading) contentDescription = TaskPaging.LOADING_LABEL },
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(20.dp), color = p.accent, strokeWidth = 2.dp)
        } else {
            Text(
                if (failed) TaskPaging.RETRY_LABEL else TaskPaging.loadMoreLabel(remaining, named),
                style = ltype(LType.BodyEmph),
                color = if (failed) p.danger else p.accent,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/** Muted caption group header: chevron, status glyph, label, count. Tapping collapses. */
@Composable
private fun TaskGroupHeader(status: String, count: Int, collapsed: Boolean, onToggle: () -> Unit) {
    val p = Orcha.palette
    val rotation by animateFloatAsState(if (collapsed) 0f else 90f, label = "chevron")
    val label = MobileUx.statusCopy(status).capitalizedFirst()
    Row(
        Modifier
            .fillMaxWidth()
            .background(p.bg)
            .clickable(onClick = onToggle)
            .heightIn(min = 48.dp)
            .padding(horizontal = LSpace.l)
            .padding(top = LSpace.m)
            .semantics(mergeDescendants = true) {
                heading()
                contentDescription = "$label, ${taskCountLabel(count)}"
                stateDescription = if (collapsed) "Collapsed" else "Expanded"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.s),
    ) {
        Icon(OrchaIcons.ChevronRight, null, tint = p.faint, modifier = Modifier.size(14.dp).rotate(rotation))
        LStatusGlyph(status, size = 13.dp)
        Text(label, style = ltype(LType.Meta), color = p.text2)
        Text(taskCountLabel(count), style = ltype(LType.Meta), color = p.faint)
    }
}

/** "1 task" / "3 tasks". */
internal fun taskCountLabel(count: Int): String = if (count == 1) "1 task" else "$count tasks"

/** Linear list row: priority · status glyph · title / id + tags … avatar · age. */
@Composable
fun TaskRow(task: TaskDto, onOpenTask: (String) -> Unit, agents: List<AgentDto> = emptyList()) {
    val p = Orcha.palette
    val assignee = task.assignees.firstOrNull() ?: task.ownerAlias
    val ago = MobileUx.agoLabel(task.startedAt ?: task.createdAt)
    val a11y = buildList {
        add(task.title); add(MobileUx.statusCopy(task.shownStatus))
        add("priority ${io.openorcha.mobile.ui.components.priorityLabel(task.priority)}")
        if (isPlanWaiting(task)) add("plan waiting")
        add(assignee?.let { "assigned to $it" } ?: "unassigned")
        ago?.let { add("updated $it") }
    }.joinToString(", ")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onOpenTask(task.id) }
            .heightIn(min = 52.dp)
            .padding(horizontal = LSpace.l, vertical = 10.dp)
            .animateContentSize()
            .semantics(mergeDescendants = true) { contentDescription = a11y },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LPriorityGlyph(task.priority, size = 14.dp)
        LStatusGlyph(task.shownStatus, size = 15.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(task.title, style = ltype(LType.Body), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(task.shortId, style = ltype(LType.Mono), color = p.faint, maxLines = 1)
                val wait = task.waitTag
                if (wait != null) LTag(wait, tint = p.danger, dot = true) else if (isPlanWaiting(task)) LTag("Plan waiting", tint = p.violet, dot = true)
                if (task.needsVerify) LTag("Review", tint = p.ok, dot = true)
                if (task.inQa) LTag("In QA", tint = p.accent, dot = true)
                if (task.dependsOn.isNotEmpty()) LTag("Waits on ${task.dependsOn.size}", tint = p.warn)
                if (task.isRoot) LTag("Root")
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (assignee != null) {
                LAvatar(assignee, isAI = isAiAlias(assignee, agents), size = 20.dp)
            } else {
                Box(Modifier.width(20.dp))
            }
            Text(ago?.removeSuffix(" ago") ?: "", style = ltype(LType.Micro), color = p.faint, maxLines = 1)
        }
    }
}

/** Memoized slice of the Tasks tab: everything the list renders, computed once per input change. */
private data class TasksDerived(
    val lensedCount: Int,
    val filteredEmpty: Boolean,
    val visibleCount: Int,
    val orderedCount: Int,
    val groups: List<Pair<String, List<TaskDto>>>,
    val options: List<Pair<TaskScope, String>>,
)

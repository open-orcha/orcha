package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.LazyListState
import io.openorcha.mobile.domain.QaScroll
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.domain.QaChrome
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaListState
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaLandingWords
import io.openorcha.mobile.domain.QaPaging
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRules
import io.openorcha.mobile.domain.QaRunsPoll
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.domain.QaSection
import io.openorcha.mobile.domain.QaStatus
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSegmented
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.Skeleton
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import io.openorcha.mobile.domain.QaFilters
import io.openorcha.mobile.domain.QaGlyph
import io.openorcha.mobile.domain.QaRequestChip
import io.openorcha.mobile.domain.QaRows
import io.openorcha.mobile.ui.QaProjectState
import io.openorcha.mobile.ui.components.LChip
import io.openorcha.mobile.ui.components.LEmptyState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Runs list asks for the running runs again this often while a row is Running. */
private const val RUNS_POLL_MS = 8_000L

/** Draws the Quality screen on top of the stack. Each screen loads its own data while it shows. */
@Composable
fun QualityHost(
    screen: QaScreen,
    controller: QualityController,
    containerId: String,
    onOpen: (QaScreen) -> Unit,
    onOpenTask: (String) -> Unit,
    onBack: () -> Unit,
    /** The open Orcha request of an agent that waits on the person, from the data the app already holds. */
    waitingAsk: (agentId: String?) -> io.openorcha.mobile.data.RequestDto? = { null },
    onOpenAsk: (String) -> Unit = {},
    /** What the landings can do: "Open Quality" for an item that is gone, "Sign in" after the sign-in ended. */
    landing: QaLandingActions = QaLandingActions(),
) = androidx.compose.runtime.CompositionLocalProvider(LocalQaLandingActions provides landing) {
    when (screen) {
        QaScreen.Quality -> QualityScreen(controller, containerId, onOpen, onBack)
        is QaScreen.Request -> QaRequestDetailScreen(controller, containerId, screen.requestId, onOpen, onOpenTask, onBack)
        is QaScreen.Draft -> QaDraftDetailScreen(controller, containerId, screen.scenarioId, onOpen, onBack, fromList = screen.fromList)
        is QaScreen.Run -> QaRunDetailScreen(controller, containerId, screen, waitingAsk, onOpen, onOpenAsk, onBack)
        is QaScreen.Finding -> QaFindingDetailScreen(controller, containerId, screen, onOpen, onBack)
        // A link that names no real item. The Quality screen is under this one, so the action is Back.
        QaScreen.Unavailable -> QaFrame("Quality", onBack) {
            LEmptyState(
                OrchaIcons.Checklist,
                QaLandingWords.GONE_TITLE,
                QaLandingWords.GONE_MESSAGE,
                modifier = Modifier.padding(LSpace.l),
                actionTitle = QaLandingWords.OPEN_QUALITY,
                onAction = onBack,
            )
        }
    }
}

/** A pushed Quality screen: title, Back arrow, divider, content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QaFrame(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val p = Orcha.palette
    Scaffold(
        containerColor = p.bg,
        topBar = {
            Column {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = p.bg),
                    title = { Text(title, style = ltype(LType.Headline), color = p.text) },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(OrchaIcons.ArrowBack, "Back", tint = p.text2) } },
                )
                LDivider()
            }
        },
    ) { padding -> Box(Modifier.padding(padding).fillMaxSize()) { content() } }
}

@Composable
internal fun QaNotice(text: String, modifier: Modifier = Modifier) {
    Text(text, style = ltype(LType.Meta), color = Orcha.palette.muted, modifier = modifier.fillMaxWidth().padding(LSpace.l))
}

/**
 * The Quality screen (boards `runs`, `findings`, `drafts`, `requests`): the pill row
 * Runs / Findings / Drafts / Requests over one list. The section and its filters live in
 * [QualityController] per project, so they are still there after the person leaves the screen.
 * A section loads when it comes on screen, when a chip changes what the server is asked,
 * and again when the app returns to the front.
 */
@Composable
fun QualityScreen(controller: QualityController, containerId: String, onOpen: (QaScreen) -> Unit, onBack: () -> Unit) {
    val projects by controller.projects.collectAsState()
    val s = projects[containerId] ?: QaProjectState()
    val f = s.filters
    val section = f.section
    val scope = rememberQaScope()
    val owner = LocalLifecycleOwner.current
    // The chips the server filters by. Findings and Requests chips filter on the phone.
    val query = f.serverQuery(section)
    val runs = s.runs
    val drafts = s.drafts
    LaunchedEffect(containerId, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.loadPlatforms(containerId) }
    }
    LaunchedEffect(containerId, section, query, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.loadSection(section, containerId) }
    }
    // Runs only: every 8 s while a row of the list is Running and the screen is in front.
    LaunchedEffect(containerId, section, owner) {
        if (section != QaSection.Runs) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(RUNS_POLL_MS)
                if (QaRunsPoll.needed(controller.state(containerId).runs.value.orEmpty())) controller.pollRunningRuns(containerId)
            }
        }
    }
    // Older Orcha on the laptop: the section answers 404. Ask the readiness route one time
    // whether Quality itself is missing; any other answer or failure keeps the pill row.
    val sectionNotFound = when (section) {
        QaSection.Runs -> runs.error
        QaSection.Findings -> s.findings.error
        QaSection.Drafts -> drafts.error
        QaSection.Requests -> s.requests.error
    } == QaLoadError.NotFound
    var qualityMissing by remember(containerId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(containerId, sectionNotFound) {
        qualityMissing = if (!sectionNotFound) {
            null
        } else {
            try {
                controller.olderLaptop(containerId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                false
            }
        }
    }
    val chrome = QaChrome.of(sectionNotFound, qualityMissing)
    val set: ((QaFilters) -> QaFilters) -> Unit = { change -> controller.setFilters(containerId, change) }
    val reload: () -> Unit = { scope.launch { controller.loadSection(section, containerId) } }
    // The place in each list outlives this screen (a detail screen replaces it): Back returns to the same rows.
    val listKey = f.listKey(section)
    val place = QaListPlace(listKey, controller.scroll(containerId, listKey)) { controller.saveScroll(containerId, listKey, it) }
    QaFrame("Quality", onBack) {
        Column(Modifier.fillMaxSize()) {
            if (chrome.pills) {
                LSegmented(
                    options = QaSection.entries.map { it to pillTitle(it, s) },
                    selection = section,
                    onSelect = { picked -> set { it.copy(section = picked) } },
                    modifier = Modifier.padding(horizontal = LSpace.l),
                )
            }
            if (chrome.chips) QaChips(s, set)
            if (chrome.pills) LDivider()
            when (section) {
                QaSection.Runs -> QaSectionFrame(runs, place, "runs", QaSection.Runs, "Couldn't load runs", "Retry", reload) { rows ->
                    if (rows.isEmpty()) {
                        if (f.runsPlatform != null || f.runsStatus != null || f.runsKind != null) {
                            qaEmpty("Nothing here", "No run matches this filter.", "Clear filters") { set(::clearFilters) }
                        } else {
                            qaEmpty("No runs yet", "Every check, exploration and drafting run shows here.")
                        }
                    } else {
                        items(rows, key = { it.id }) { run -> QaRunRow(run) { onOpen(QaScreen.Run(run.id)) } }
                        item("paging") {
                            QaPagingFooter(rows.size, s.runsLimit, runs.isOffline, runs.loading, "Older runs load when the laptop is back") {
                                scope.launch { controller.loadMoreRuns(containerId) }
                            }
                        }
                    }
                }
                QaSection.Findings -> QaSectionFrame(s.findings, place, "findings", QaSection.Findings, "Couldn't load findings", "Retry", reload) { triage ->
                    val groups = QaRows.findingGroups(triage, f)
                    if (groups.isEmpty()) {
                        if (QaRows.triageTotal(triage) > 0) {
                            qaEmpty("Nothing here", "No finding matches this filter.", "Clear filters") { set(::clearFilters) }
                        } else {
                            qaEmpty("No findings yet", "When a QA run finds a problem, it shows here with its screenshots.")
                        }
                    }
                    groups.forEach { group ->
                        item("group-${group.title}") {
                            QaGroupHeader(if (group.decided) group.title else "${group.title} · ${group.rows.size}")
                        }
                        items(group.rows, key = { "${group.title}-${it.id}" }) { x ->
                            val sid = x.sessionId
                            val tag = QaRows.findingTag(x, group.decided)
                            val line = QaRows.findingLine(x, group.decided)
                            QaListRow(
                                title = QaRows.findingTitle(x),
                                lines = listOf(line),
                                spoken = listOf(QaRows.findingTitle(x), tag.word, line).filter { it.isNotBlank() }.joinToString(", "),
                                onClick = sid?.let { { onOpen(QaScreen.Finding(it, findingId = x.id)) } },
                                leadTags = listOf(tag),
                                clickLabel = "Open finding",
                            )
                        }
                    }
                }
                QaSection.Drafts -> QaSectionFrame(drafts, place, "drafts", QaSection.Drafts, "Couldn't load scenarios", "Try again", reload) { rows ->
                    if (rows.isEmpty()) {
                        if (f.draftsStatus != "draft" || f.draftsPlatform != null) {
                            qaEmpty("Nothing here", "No scenario matches this filter.", "Clear filters") { set(::clearFilters) }
                        } else {
                            qaEmpty("No drafts to review", "When a QA agent drafts scenarios, they show here for you to validate.")
                        }
                    } else {
                        if (f.draftsStatus == "draft") {
                            item("count") { QaGroupHeader(QaStatus.count(rows.size, "draft to review", "drafts to review")) }
                        }
                        items(rows, key = { it.id }) { sc ->
                            val tags = QaRows.scenarioTags(sc)
                            val line = QaRows.scenarioLine(sc)
                            QaListRow(
                                title = QaRows.scenarioTitle(sc),
                                lines = listOf(line),
                                spoken = (listOf(QaRows.scenarioTitle(sc)) + tags.map { it.word } + line).joinToString(", "),
                                onClick = { onOpen(QaScreen.Draft(sc.id, fromList = true)) },
                                glyph = QaGlyph.scenario(sc.status),
                                leadTags = tags,
                                clickLabel = "Open scenario",
                            )
                        }
                    }
                }
                QaSection.Requests -> QaSectionFrame(s.requests, place, "requests", QaSection.Requests, "Couldn't load the requests", "Retry", reload) { all ->
                    val rows = all.filter(f.requests::matches)
                    if (rows.isEmpty()) {
                        if (all.isNotEmpty() || f.requests != QaRequestChip.All) {
                            qaEmpty("Nothing here", "No request matches this filter.")
                        } else {
                            qaEmpty("No requests yet", "When an agent or a person sends a task to QA, the request and its result show up here.")
                        }
                    } else {
                        items(rows, key = { it.id }) { r ->
                            val tag = QaStatus.request(r.status, r.kind)
                            val lines = QaRows.requestLines(r)
                            QaListRow(
                                title = QaRules.requestTitle(r),
                                lines = lines,
                                spoken = (listOf(QaRules.requestTitle(r)) + lines + tag.word).joinToString(", "),
                                onClick = { onOpen(QaScreen.Request(r.id)) },
                                glyph = QaGlyph.request(r.status),
                                tag = tag,
                                clickLabel = "Open request",
                            )
                        }
                    }
                    item("paging") {
                        QaPagingFooter(all.size, s.requestsLimit, s.requests.isOffline, s.requests.loading, "Older requests load when the laptop is back") {
                            scope.launch { controller.loadMoreRequests(containerId) }
                        }
                    }
                }
            }
        }
    }
}

/** The chips of the section back at "All" (Drafts: back at Draft). */
private fun clearFilters(f: QaFilters): QaFilters = when (f.section) {
    QaSection.Runs -> f.copy(runsPlatform = null, runsStatus = null, runsKind = null)
    QaSection.Findings -> f.copy(findingsPlatform = null, findingsStatus = null, findingsSeverity = null)
    QaSection.Drafts -> f.copy(draftsPlatform = null, draftsStatus = "draft")
    QaSection.Requests -> f.copy(requests = QaRequestChip.All)
}

/**
 * "Runs 5": the rows the section shows under its chips, only after the section loaded and
 * only while the held list is whole (the designer's ruling: a pill number is a true count).
 */
private fun pillTitle(section: QaSection, s: QaProjectState): String {
    val n: Int? = when (section) {
        QaSection.Runs -> s.runs.value?.let { QaRules.pillCount(it.size, it.size, s.runsLimit) }
        QaSection.Findings -> s.findings.value?.let { t ->
            if (QaRows.triageIsWhole(t)) QaRows.findingGroups(t, s.filters).sumOf { it.rows.size } else null
        }
        QaSection.Drafts -> s.drafts.value?.size
        QaSection.Requests -> s.requests.value?.let { all -> QaRules.pillCount(all.count(s.filters.requests::matches), all.size, s.requestsLimit) }
    }
    return if (n != null) "${section.name} $n" else section.name
}

@Composable
private fun QaChips(s: QaProjectState, set: ((QaFilters) -> QaFilters) -> Unit) {
    val f = s.filters
    val all: List<Pair<String?, String>> = listOf(null to "All")
    val platforms = all + s.platforms.map { it to QaStatus.platform(it) }
    QaChipRow {
        when (f.section) {
            QaSection.Runs -> {
                QaFilterMenu("Platform", platforms, f.runsPlatform) { v -> set { it.copy(runsPlatform = v) } }
                QaFilterMenu(
                    "Status",
                    all + listOf("running", "done", "failed", "cancelled", "abandoned").map { it to QaStatus.session(it).word },
                    f.runsStatus,
                ) { v -> set { it.copy(runsStatus = v) } }
                QaFilterMenu(
                    "Kind",
                    all + listOf("map", "explore", "draft", "check").map { it to QaStatus.sessionKind(it) },
                    f.runsKind,
                ) { v -> set { it.copy(runsKind = v) } }
            }
            QaSection.Findings -> {
                QaFilterMenu(
                    "Status",
                    all + listOf("open", "filed", "dismissed").map { it to QaStatus.finding(it).word },
                    f.findingsStatus,
                ) { v -> set { it.copy(findingsStatus = v) } }
                QaFilterMenu("Platform", platforms, f.findingsPlatform) { v -> set { it.copy(findingsPlatform = v) } }
                QaFilterMenu(
                    "Severity",
                    all + QaStatus.SEVERITY_ORDER.map { it to QaStatus.severity(it).word },
                    f.findingsSeverity,
                ) { v -> set { it.copy(findingsSeverity = v) } }
            }
            QaSection.Drafts -> {
                QaFilterMenu("Platform", platforms, f.draftsPlatform) { v -> set { it.copy(draftsPlatform = v) } }
                QaFilterMenu(
                    "Status",
                    listOf("draft", "validated", "paused", "retired").map { (it as String?) to QaStatus.scenario(it).word },
                    f.draftsStatus,
                ) { v -> set { it.copy(draftsStatus = v ?: "draft") } }
            }
            QaSection.Requests -> QaRequestChip.entries.forEach { chip ->
                LChip(chip.label, Modifier.widthIn(min = 48.dp), selected = f.requests == chip) { set { it.copy(requests = chip) } }
            }
        }
    }
}

@Composable
private fun QaGroupHeader(text: String) {
    Text(
        text,
        style = ltype(LType.Meta),
        color = Orcha.palette.text2,
        modifier = Modifier.fillMaxWidth().padding(start = LSpace.l, end = LSpace.l, top = LSpace.m, bottom = LSpace.xs),
    )
}

private fun LazyListScope.qaEmpty(title: String, message: String, actionTitle: String? = null, onAction: (() -> Unit)? = null) {
    item("empty") { LEmptyState(OrchaIcons.Checklist, title, message, actionTitle = actionTitle, onAction = onAction) }
}

/** The list a section frame draws: its name, where it stood last time, and how to save where it stands. */
private class QaListPlace(val key: String, val saved: QaScroll, val save: (QaScroll) -> Unit)

/**
 * One Quality list with its states: skeleton before the first answer, the error with its
 * retry word, and the content. When the laptop cannot be reached the last loaded rows stay
 * at full contrast under the warn banner with their age line.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> QaSectionFrame(
    resource: QaResource<T>,
    place: QaListPlace,
    what: String,
    section: QaSection,
    errorTitle: String,
    retryWord: String,
    onReload: () -> Unit,
    content: LazyListScope.(T) -> Unit,
) {
    val value = resource.value
    val actions = LocalQaLandingActions.current
    // One list state per list (section + chips). It starts at the saved place and saves its
    // place when it leaves, so the list is at the same rows after a detail screen and Back.
    val listState = remember(place.key) { LazyListState(place.saved.index, place.saved.offset) }
    DisposableEffect(place.key) {
        onDispose { place.save(QaScroll(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)) }
    }
    PullToRefreshBox(isRefreshing = false, onRefresh = onReload, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = LSpace.l)) {
            // The banner and the age line stand only over held rows.
            if (QaListState.showsOfflineBanner(resource)) {
                item("offline") {
                    Banner(BannerKind.Warn, QaFreshness.offlineBanner(what), Modifier.padding(LSpace.l), action = "Try again", onAction = onReload)
                }
                QaFreshness.updatedLine(resource.loadedAtMs, offline = true)?.let { age -> item("age") { QaNotice(age) } }
            }
            when (QaListState.of(resource)) {
                QaListState.Rows -> value?.let { content(it) }
                QaListState.UpdateOrcha -> qaEmpty(QaLandingWords.UPDATE_TITLE, QaLandingWords.UPDATE_MESSAGE)
                // The words and the button of the item screens: "Sign in" when this screen can start it.
                QaListState.SignIn -> qaEmpty(
                    QaLandingWords.SIGN_IN_TITLE, QaLandingWords.signInMessage(actions.projectName),
                    QaLandingWords.signInAction(actions.onSignIn != null), actions.onSignIn ?: onReload,
                )
                // No row is held for this list: the landing state of the item screens, no banner.
                QaListState.OfflineEmpty -> item("empty") {
                    LEmptyState(
                        OrchaIcons.WifiOff, QaLandingWords.OFFLINE_TITLE, QaLandingWords.sectionOfflineMessage(section),
                        actionTitle = QaLandingWords.TRY_AGAIN, onAction = onReload,
                    )
                }
                QaListState.Error -> qaEmpty(errorTitle, QaFreshness.LOAD_ERROR_HELP, retryWord, onReload)
                QaListState.Skeleton -> items(5) { Skeleton(56.dp, Modifier.padding(horizontal = LSpace.l, vertical = LSpace.s)) }
            }
        }
    }
}

/**
 * The end of a paged list (Runs, Requests): "Loading more" asks for the next larger page when
 * it comes on screen and the last answer was full; at the server maximum, the muted
 * "Showing the newest 200.".
 */
@Composable
private fun QaPagingFooter(count: Int, limit: Int, offline: Boolean, loading: Boolean, offlineWords: String, onMore: () -> Unit) {
    if (QaPaging.nextLimit(limit, count) != null) {
        LaunchedEffect(count, limit, offline) { if (!offline && !loading) onMore() }
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(if (offline) offlineWords else "Loading more", style = ltype(LType.Meta), color = Orcha.palette.muted)
        }
    } else if (QaPaging.atMaximum(limit, count)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text("Showing the newest $limit.", style = ltype(LType.Meta), color = Orcha.palette.muted)
        }
    }
}

/** One run row: glyph, title, the meta line, the result line and the status tag. One TalkBack element. */
@Composable
internal fun QaRunRow(run: QaSessionDto, onClick: (() -> Unit)?) {
    val tag = QaStatus.session(run.status)
    val title = QaRules.sessionTitle(run)
    val result = QaRules.sessionResultLine(run)
    QaListRow(
        title = title,
        lines = listOfNotNull(QaRules.sessionMeta(run), result),
        spoken = listOfNotNull(title, QaStatus.sessionKind(run.kind), QaStatus.platform(run.platform), tag.word, result).joinToString(", "),
        onClick = onClick,
        glyph = QaGlyph.session(run.status),
        tag = tag,
        clickLabel = "Open run",
    )
}

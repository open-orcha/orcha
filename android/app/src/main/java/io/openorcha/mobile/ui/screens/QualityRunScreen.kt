package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.domain.QaCheckRun
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaGlyph
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRows
import io.openorcha.mobile.domain.QaRules
import io.openorcha.mobile.domain.QaScenarioResult
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.domain.QaStatus
import io.openorcha.mobile.domain.QaTag
import io.openorcha.mobile.domain.QaTally
import io.openorcha.mobile.domain.QaTone
import io.openorcha.mobile.ui.QaProjectState
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Run detail for an exploration run and a check run (boards `run`, `check`), read only: the
 * header, the facts or the scenario verdicts, the findings by severity and the QA request the
 * run came from. No Stop, Continue or Run again here: those belong to the later actions task.
 *
 * One read per refresh: the run itself, or `/run` (which carries the scenarios) for a check
 * run and for a link that names the check run. It asks again every 8 s only while the run is
 * Running and the screen is in front.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaRunDetailScreen(
    controller: QualityController,
    containerId: String,
    screen: QaScreen.Run,
    waitingAsk: (agentId: String?) -> RequestDto?,
    onOpen: (QaScreen) -> Unit,
    onOpenAsk: (String) -> Unit,
    onBack: () -> Unit,
) {
    val sid = screen.sessionId
    val projects by controller.projects.collectAsState()
    val state = projects[containerId] ?: QaProjectState()
    val detail = state.sessions[sid] ?: QaResource()
    val run = state.sessionRuns[sid] ?: QaResource()
    val usesRun = usesRunRead(screen, detail.value, run.value)
    val session = run.value?.session ?: detail.value
    val findings = run.value?.findings ?: detail.value?.findings.orEmpty()
    val lastError = if (usesRun) run.error else detail.error
    val offline = lastError == QaLoadError.Offline
    val loadedAt = listOfNotNull(detail.loadedAtMs, run.loadedAtMs).maxOrNull()

    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    suspend fun load() = loadRun(controller, containerId, screen)
    val reload: () -> Unit = { scope.launch { load() } }
    LaunchedEffect(containerId, sid, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            load()
            while (runStatus(controller.state(containerId), sid) == "running") {
                delay(QA_DETAIL_POLL_MS)
                load()
            }
        }
    }

    val results = remember(run.value) { run.value?.let(QaCheckRun::scenarioResults).orEmpty() }
    val showsCheck = session?.kind == "check" || run.value?.scenarios?.isNotEmpty() == true
    val shown = session != null && (lastError == null || offline)
    val listState = rememberLazyListState()
    // A link's part applies once, when the run is on screen; Back keeps the reader's place.
    var scrolled by rememberSaveable(sid, screen.part, screen.checkRun) { mutableStateOf(false) }
    val target = QaRules.runScrollTarget(screen.part, screen.checkRun)
    val keys = buildList {
        if (offline && shown) add("offline")
        if (shown) {
            add("head")
            add(if (showsCheck) "scenarios" else "overview")
            add("findings")
        }
    }
    LaunchedEffect(shown, target) {
        if (shown && !scrolled) {
            scrolled = true
            val at = keys.indexOf(target)
            if (at > 0) listState.animateScrollToItem(at)
        }
    }

    QaFrame("Run", onBack) {
        PullToRefreshBox(isRefreshing = false, onRefresh = reload, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.m),
                verticalArrangement = Arrangement.spacedBy(LSpace.l),
            ) {
                if (session != null && shown) {
                    if (offline) {
                        item("offline") { Banner(BannerKind.Warn, QaFreshness.offlineBanner("run"), action = "Try again", onAction = reload) }
                    }
                    item("head") {
                        Column(verticalArrangement = Arrangement.spacedBy(LSpace.m)) {
                            RunHead(session, run.value?.scenarios?.size, QaFreshness.updatedLine(loadedAt, offline = true).takeIf { offline })
                            waitingAsk(session.agentId)?.let { ask -> RunWaitingCard(session, ask) { onOpenAsk(ask.id) } }
                        }
                    }
                    if (showsCheck) {
                        item("scenarios") { CheckBody(session, run.value, results) }
                    } else {
                        item("overview") {
                            QaFactsCard(
                                listOfNotNull(
                                    "Result" to QaRules.runResultWords(session, findings.size),
                                    session.goal?.takeIf { it.isNotBlank() }?.let { "Goal" to it },
                                    QaRules.timeUsed(session)?.let { "Time used" to it },
                                    session.deviceName?.takeIf { it.isNotBlank() }?.let { "Device" to it },
                                ),
                            )
                        }
                    }
                    item("findings") {
                        RunFindings(session, findings) { f ->
                            onOpen(QaScreen.Finding(sid, findingId = f.id, number = findings.indexOf(f).takeIf { it >= 0 }?.plus(1)))
                        }
                    }
                    session.requestId?.let { rid ->
                        item("came-from") { RunCameFrom(session, state, rid) { onOpen(QaScreen.Request(rid)) } }
                    }
                } else {
                    item("landing") {
                        // A 404 on the run: the landing asks whether Quality itself is missing (an older Orcha) or only the run.
                        QaLanding(lastError, "Couldn't load this run", reload, controller, containerId, "This run")
                    }
                }
            }
        }
    }
}

/** A check run, or a link that names the check run, reads `/run`: that answer carries the scenarios. */
private fun usesRunRead(screen: QaScreen.Run, detail: QaSessionDto?, run: QaRunDto?): Boolean =
    screen.checkRun || detail?.kind == "check" || run != null

private fun runStatus(state: QaProjectState, sid: String): String? =
    (state.sessionRuns[sid]?.value?.session ?: state.sessions[sid]?.value)?.status

/** One read per refresh; a run that turns out to be a check run then reads `/run` once. */
internal suspend fun loadRun(controller: QualityController, cid: String, screen: QaScreen.Run) {
    val sid = screen.sessionId
    val s = controller.state(cid)
    if (usesRunRead(screen, s.sessions[sid]?.value, s.sessionRuns[sid]?.value)) {
        controller.loadSessionRun(cid, sid)
    } else {
        controller.loadSession(cid, sid)
        if (controller.state(cid).sessions[sid]?.value?.kind == "check") controller.loadSessionRun(cid, sid)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RunHead(s: QaSessionDto, scenarioCount: Int?, staleLine: String?) {
    val p = Orcha.palette
    val status = QaStatus.session(s.status)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The tags wrap at large text.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QaTagView(QaTag(QaStatus.sessionKind(s.kind), QaTone.Muted))
            QaTagView(QaTag(QaStatus.platform(s.platform), QaTone.Muted))
            QaTagView(status)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LStatusGlyph(QaGlyph.session(s.status), Modifier.padding(top = 5.dp).clearAndSetSemantics {}, size = 16.dp)
            Text(QaRules.sessionTitle(s), style = ltype(LType.Title), color = p.text, modifier = Modifier.semantics { heading() })
        }
        val line = QaRules.runHeaderLine(s, scenarioCount)
        if (line.isNotBlank()) Text(line, style = ltype(LType.Meta), color = p.text2)
        if (staleLine != null) Text(staleLine, style = ltype(LType.Meta), color = p.muted)
    }
}

/** "<agent> is waiting for an answer: ..." as the app's warn banner, with the way to that request. */
@Composable
private fun RunWaitingCard(s: QaSessionDto, ask: RequestDto, onOpenAsk: () -> Unit) {
    val who = s.agentAlias?.takeIf { it.isNotBlank() } ?: "The agent"
    val asked = ask.payload.trim().let { if (it.length > 200) it.take(200).trimEnd() + "…" else it }
    Banner(BannerKind.Warn, "$who is waiting for an answer: $asked", action = "Open the request", onAction = onOpenAsk)
}

@Composable
private fun CheckBody(s: QaSessionDto, run: QaRunDto?, results: List<QaScenarioResult>) {
    val p = Orcha.palette
    // A scenario with a failed criterion opens expanded; the person's own choice wins after a tap.
    var choice by rememberSaveable(s.id) { mutableStateOf(mapOf<String, Boolean>()) }
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.l)) {
        if (run?.verdicts.isNullOrEmpty()) {
            LCard {
                Text(
                    if (s.status == "running") "No verdicts yet. The check is starting." else "No verdicts.",
                    style = ltype(LType.Meta),
                    color = p.text2,
                )
            }
        } else {
            val tally = QaRules.tally(results.map { it.worst })
            LCard(Modifier.clearAndSetSemantics { contentDescription = "${tally.pass} pass, ${tally.fail} fail, ${tally.blocked} blocked" }) {
                TallyLine(tally)
            }
        }
        if (results.isNotEmpty()) {
            LSection("Scenarios", count = results.size) {
                LCard(padding = 0.dp) {
                    results.forEachIndexed { i, r ->
                        if (i > 0) LDivider()
                        val open = choice[r.scenario.id] ?: (r.worst == "fail")
                        ScenarioResultRow(r, open) { choice = choice + (r.scenario.id to !open) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TallyLine(t: QaTally) {
    val p = Orcha.palette
    FlowRow(horizontalArrangement = Arrangement.spacedBy(LSpace.m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Triple("passed", t.pass, "pass"), Triple("failed", t.fail, "fail"), Triple("blocked", t.blocked, "blocked")).forEach { (glyph, n, word) ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                LStatusGlyph(glyph, size = 14.dp)
                Text("$n", style = ltype(LType.BodyEmph), color = p.text)
                Text(word, style = ltype(LType.Body), color = p.text2)
            }
        }
    }
}

/** A scenario with the verdict of each criterion. A tap shows or hides the criteria. */
@Composable
private fun ScenarioResultRow(r: QaScenarioResult, open: Boolean, onToggle: () -> Unit) {
    val p = Orcha.palette
    val name = QaRows.scenarioTitle(r.scenario)
    val passLine = "${r.passCount} of ${r.criteria.size} criteria pass"
    val worst = QaStatus.verdict(r.worst)
    val spokenCriteria = if (open) {
        r.criteria.mapIndexed { i, c -> "Criterion ${i + 1}, ${c.first}, ${QaStatus.verdict(c.second ?: "inconclusive").word}" }
    } else {
        emptyList()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = if (open) "Hide the criteria" else "Show the criteria", onClick = onToggle)
            .heightIn(min = 56.dp)
            .padding(horizontal = LSpace.m, vertical = LSpace.s + 2.dp)
            .clearAndSetSemantics {
                contentDescription = (listOf(name, worst.word, passLine) + spokenCriteria).joinToString(", ")
                stateDescription = if (open) "Expanded" else "Collapsed"
                role = Role.Button
                onClick(label = if (open) "Hide the criteria" else "Show the criteria") { onToggle(); true }
            },
        horizontalArrangement = Arrangement.spacedBy(LSpace.m),
    ) {
        LStatusGlyph(QaGlyph.verdict(r.worst), Modifier.padding(top = 3.dp), size = 15.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = ltype(LType.BodyEmph), color = p.text)
            Text(passLine, style = ltype(LType.Meta), color = p.muted)
            if (open) {
                r.criteria.forEachIndexed { i, c ->
                    val v = QaStatus.verdict(c.second ?: "inconclusive")
                    // The verdict word is text on the page: Muted uses the secondary text colour to keep 4.5:1.
                    val ink = if (v.tone == QaTone.Muted || v.tone == QaTone.Info) p.text2 else p.qaTone(v.tone)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${i + 1}. ${c.first}", style = ltype(LType.Meta), color = p.text2)
                        Text(v.word, style = ltype(LType.Meta).copy(fontWeight = FontWeight.Bold), color = ink)
                    }
                }
            }
        }
        Icon(OrchaIcons.ExpandMore, null, tint = p.muted, modifier = Modifier.padding(top = 3.dp).size(16.dp).rotate(if (open) 180f else 0f))
    }
}

@Composable
private fun RunFindings(s: QaSessionDto, findings: List<QaFindingDto>, onOpen: (QaFindingDto) -> Unit) {
    val p = Orcha.palette
    LSection("Findings", count = findings.size.takeIf { it > 0 }) {
        if (findings.isEmpty()) {
            LCard {
                Text(
                    if (s.status == "running") "None yet. They appear here as the agent reports them." else "No findings.",
                    style = ltype(LType.Meta),
                    color = p.text2,
                )
            }
        } else {
            QaRules.bySeverity(findings).forEach { (severity, rows) ->
                Text(
                    "${QaStatus.severity(severity).word} · ${rows.size}",
                    style = ltype(LType.Meta).copy(fontWeight = FontWeight.SemiBold),
                    color = p.text2,
                    modifier = Modifier.semantics { heading() },
                )
                LCard(padding = 0.dp) { rows.forEach { f -> QaRunFindingRow(f) { onOpen(f) } } }
            }
        }
    }
}

/** A finding inside a run: its severity tag, then its status and its age. */
@Composable
internal fun QaRunFindingRow(f: QaFindingDto, onClick: (() -> Unit)?) {
    val sev = QaStatus.severity(f.severity)
    val title = QaRows.findingTitle(f)
    val line = QaRows.runFindingLine(f)
    QaListRow(
        title = title,
        lines = listOf(line),
        spoken = listOf(title, sev.word, line).filter { it.isNotBlank() }.joinToString(", "),
        onClick = onClick,
        leadTags = listOf(sev),
        clickLabel = "Open finding",
    )
}

/** "Came from": the QA request this run answers. */
@Composable
private fun RunCameFrom(s: QaSessionDto, state: QaProjectState, requestId: String, onOpen: () -> Unit) {
    val known = state.requestDetails[requestId]?.value ?: state.requests.value?.firstOrNull { it.id == requestId }
    val title = known?.let(QaRules::requestTitle) ?: s.taskTitle?.takeIf { it.isNotBlank() }?.let(QaRows::shortTaskTitle) ?: "QA request"
    val line = listOfNotNull(
        "QA request",
        known?.let { QaStatus.requestKind(it.kind) } ?: QaStatus.sessionKind(s.kind),
        QaStatus.platform(s.platform),
        known?.let { QaStatus.round(it.round, it.maxRounds) },
    ).joinToString(" · ")
    LSection("Came from") {
        LCard(padding = 0.dp) {
            QaListRow(title = title, lines = listOf(line), spoken = "Came from, $title, $line", onClick = onOpen, clickLabel = "Open QA request")
        }
    }
}

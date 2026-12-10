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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaGlyph
import io.openorcha.mobile.domain.QaLandingWords
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaNotFoundLanding
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRows
import io.openorcha.mobile.domain.QaRules
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.domain.QaStatus
import io.openorcha.mobile.domain.QaTag
import io.openorcha.mobile.domain.QaTone
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LEmptyState
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.Skeleton
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A detail screen asks again this often while its run or request is Running. */
internal const val QA_DETAIL_POLL_MS = 8_000L

/**
 * QA request detail, read only (board `request`, read state): status, what came back, what
 * was asked, the rounds and the runs. No Approve time limit and no Cancel request here: those
 * belong to the later actions task.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaRequestDetailScreen(
    controller: QualityController,
    containerId: String,
    requestId: String,
    onOpen: (QaScreen) -> Unit,
    onOpenTask: (String) -> Unit,
    onBack: () -> Unit,
) {
    val projects by controller.projects.collectAsState()
    val res = projects[containerId]?.requestDetails?.get(requestId) ?: QaResource()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val reload: () -> Unit = { scope.launch { controller.loadRequest(containerId, requestId) } }
    LaunchedEffect(containerId, requestId, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            controller.loadRequest(containerId, requestId)
            // Every 8 s only while the request is Running and the screen is in front.
            while (controller.state(containerId).requestDetails[requestId]?.value?.status == "running") {
                delay(QA_DETAIL_POLL_MS)
                controller.loadRequest(containerId, requestId)
            }
        }
    }
    QaFrame("QA request", onBack) {
        PullToRefreshBox(isRefreshing = false, onRefresh = reload, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.m),
                verticalArrangement = Arrangement.spacedBy(LSpace.l),
            ) {
                val r = res.value
                if (res.isOffline && r != null) {
                    item("offline") { Banner(BannerKind.Warn, QaFreshness.offlineBanner("request"), action = "Try again", onAction = reload) }
                }
                if (r != null && (res.error == null || res.isOffline)) {
                    item("head") { RequestHead(r, QaFreshness.updatedLine(res.loadedAtMs, offline = true).takeIf { res.isOffline }) }
                    item("result") {
                        LSection("Result") {
                            LCard {
                                val text = r.resultSummary?.takeIf { it.isNotBlank() } ?: QaRules.linesTally(r)
                                if (text != null) {
                                    Text(text, style = ltype(LType.Body), color = Orcha.palette.text)
                                } else {
                                    Text("Nothing back yet. QA is still on it.", style = ltype(LType.Meta), color = Orcha.palette.text2)
                                }
                            }
                        }
                    }
                    item("asked") { RequestAsked(r, onOpenTask) }
                    val rounds = r.rounds.orEmpty()
                    if (rounds.size > 1) {
                        item("rounds") {
                            LSection("Rounds") {
                                LCard(padding = 0.dp) {
                                    rounds.forEachIndexed { i, round ->
                                        val st = QaStatus.request(round.status, r.kind)
                                        val line = listOfNotNull(st.word, round.summary?.takeIf { it.isNotBlank() }).joinToString(" · ")
                                        val title = "Round ${round.round ?: (i + 1)}"
                                        QaListRow(
                                            title = title,
                                            lines = listOf(line),
                                            spoken = "$title, $line",
                                            onClick = if (round.id != requestId) ({ onOpen(QaScreen.Request(round.id)) }) else null,
                                            glyph = QaGlyph.request(round.status),
                                            clickLabel = "Open round",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item("runs") {
                        LSection("Runs") {
                            val sessions = r.sessions.orEmpty()
                            if (sessions.isEmpty()) {
                                LCard {
                                    Text(
                                        if (QaRules.waitsOnPerson(r)) "No run yet. The run starts when you approve the time limit." else "No run yet.",
                                        style = ltype(LType.Meta),
                                        color = Orcha.palette.text2,
                                    )
                                }
                            } else {
                                LCard(padding = 0.dp) { sessions.forEach { s -> QaRunRow(s) { onOpen(QaScreen.Run(s.id)) } } }
                            }
                        }
                    }
                } else {
                    item("landing") { QaLanding(res.error, "Couldn't load this request", reload, controller, containerId, "This request") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestHead(r: QaRequestDto, staleLine: String?) {
    val p = Orcha.palette
    val tags = listOfNotNull(
        QaStatus.request(r.status, r.kind),
        QaTag(QaStatus.requestKind(r.kind), QaTone.Muted),
        QaTag(QaStatus.platform(r.platform), QaTone.Muted),
        QaStatus.round(r.round, r.maxRounds)?.let { QaTag(it, QaTone.Muted) },
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tags.forEach { QaTagView(it) }
        }
        Text(QaRules.requestTitle(r), style = ltype(LType.Title), color = p.text, modifier = Modifier.semantics { heading() })
        val meta = listOfNotNull(r.requestedByAlias?.takeIf { it.isNotBlank() }?.let { "Asked by $it" }, MobileUx.agoLabel(r.createdAt)).joinToString(" · ")
        if (meta.isNotBlank()) Text(meta, style = ltype(LType.Meta), color = p.text2)
        if (staleLine != null) Text(staleLine, style = ltype(LType.Meta), color = p.muted)
    }
}

/** "What was asked": Came from (opens the task), Kind, Platform, Time limit, If it fails, Plan approved by, Focus. */
@Composable
private fun RequestAsked(r: QaRequestDto, onOpenTask: (String) -> Unit) {
    LSection("What was asked") {
        val tid = r.sourceTaskId
        if (tid != null) {
            val title = r.sourceTaskTitle?.takeIf { it.isNotBlank() } ?: "The task"
            LCard(padding = 0.dp) { QaCameFromRow(title) { onOpenTask(tid) } }
        }
        QaFactsCard(
            listOfNotNull(
                "Kind" to QaStatus.requestKind(r.kind),
                "Platform" to QaStatus.platform(r.platform),
                "Time limit" to QaRules.timeLimitWords(r),
                r.onFail?.let { "If it fails" to if (it == "reopen") "Send the task back" else "Report back" },
                r.approvedByAlias?.takeIf { it.isNotBlank() }?.let { "Plan approved by" to it },
                r.focus?.takeIf { it.isNotBlank() }?.let { "Focus" to it },
            ),
        )
        if (r.acceptance.isNotEmpty()) {
            LCard {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    r.acceptance.forEachIndexed { i, line -> Text("${i + 1}. $line", style = ltype(LType.Meta), color = Orcha.palette.text) }
                }
            }
        }
    }
}

/**
 * "What was asked", Came from: the label first, then the name of the task, as the board's
 * label and value row. One button that opens the task. At large text the label sits above
 * the name, as in [QaFactsCard]. TalkBack: "Came from, <task name>".
 */
@Composable
private fun QaCameFromRow(taskTitle: String, onOpen: () -> Unit) {
    val p = Orcha.palette
    val largeText = LocalDensity.current.fontScale >= QA_LARGE_TEXT
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Open task", onClick = onOpen)
            .heightIn(min = 56.dp)
            .padding(horizontal = LSpace.l, vertical = LSpace.s)
            .clearAndSetSemantics {
                contentDescription = "Came from, $taskTitle"
                role = Role.Button
                onClick(label = "Open task") { onOpen(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.m),
    ) {
        if (largeText) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Came from", style = ltype(LType.Meta), color = p.text2)
                Text(taskTitle, style = ltype(LType.BodyEmph), color = p.text)
            }
        } else {
            // The label and the name share a baseline; the pair sits in the middle of the row.
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(LSpace.m)) {
                Text("Came from", style = ltype(LType.Meta), color = p.text2, modifier = Modifier.width(92.dp).alignByBaseline())
                Text(taskTitle, style = ltype(LType.BodyEmph), color = p.text, modifier = Modifier.weight(1f).alignByBaseline())
            }
        }
        Icon(OrchaIcons.ChevronRight, null, tint = p.muted, modifier = Modifier.size(16.dp))
    }
}

/** Label and value rows in one card; the value moves under its label at large text. One TalkBack element per row. */
@Composable
internal fun QaFactsCard(rows: List<Pair<String, String>>) {
    if (rows.isEmpty()) return
    val p = Orcha.palette
    val largeText = LocalDensity.current.fontScale >= QA_LARGE_TEXT
    LCard {
        Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            rows.forEach { (label, value) ->
                if (largeText) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(label, style = ltype(LType.Meta), color = p.text2)
                        Text(value, style = ltype(LType.Body), color = p.text)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(LSpace.m)) {
                        Text(label, style = ltype(LType.Meta), color = p.text2, modifier = Modifier.weight(0.4f))
                        Text(value, style = ltype(LType.Body), color = p.text, modifier = Modifier.weight(0.6f))
                    }
                }
            }
        }
    }
}

/** What the landings of a Quality item screen can do. [QualityHost] gives them to every screen under it. */
data class QaLandingActions(
    /** The open project's name, for "Your sign-in for <project> ended." */
    val projectName: String? = null,
    /** "Open Quality" on the landing of an item that is gone. */
    val onOpenQuality: (() -> Unit)? = null,
    /** "Sign in" on the landing after the sign-in ended: the app's own sign-in for this project. */
    val onSignIn: (() -> Unit)? = null,
)

internal val LocalQaLandingActions = androidx.compose.runtime.staticCompositionLocalOf { QaLandingActions() }

/**
 * What a detail screen shows with nothing to draw: "Opening" with a skeleton, or why the item
 * did not load. On an item 404 it asks the readiness route one time whether Quality itself is
 * missing (README section 4) before it says the item was removed; [checksQuality] = false
 * skips that question (another Quality read already answered). [itemName]: "This run".
 */
@Composable
internal fun QaLanding(
    error: QaLoadError?,
    errorTitle: String,
    onRetry: () -> Unit,
    controller: QualityController,
    containerId: String,
    itemName: String? = null,
    checksQuality: Boolean = true,
) {
    val actions = LocalQaLandingActions.current
    var readinessMissing by remember(containerId) { mutableStateOf<Boolean?>(null) }
    if (error == QaLoadError.NotFound && checksQuality && readinessMissing == null) {
        LaunchedEffect(containerId) {
            readinessMissing = try {
                controller.olderLaptop(containerId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                false
            }
        }
    }
    when (error) {
        null -> QaOpening()
        QaLoadError.NotFound -> when (QaLandingWords.notFound(checksQuality, readinessMissing)) {
            QaNotFoundLanding.UpdateOrcha -> LEmptyState(OrchaIcons.Checklist, QaLandingWords.UPDATE_TITLE, QaLandingWords.UPDATE_MESSAGE)
            QaNotFoundLanding.Checking -> QaOpening()
            QaNotFoundLanding.Removed -> LEmptyState(
                OrchaIcons.Checklist, QaLandingWords.GONE_TITLE, QaLandingWords.GONE_MESSAGE,
                actionTitle = actions.onOpenQuality?.let { QaLandingWords.OPEN_QUALITY }, onAction = actions.onOpenQuality,
            )
        }
        QaLoadError.SignIn -> LEmptyState(
            OrchaIcons.Checklist, QaLandingWords.SIGN_IN_TITLE, QaLandingWords.signInMessage(actions.projectName),
            actionTitle = if (actions.onSignIn != null) QaLandingWords.SIGN_IN else QaLandingWords.TRY_AGAIN,
            onAction = actions.onSignIn ?: onRetry,
        )
        QaLoadError.Offline -> LEmptyState(
            OrchaIcons.WifiOff, QaLandingWords.OFFLINE_TITLE, QaLandingWords.offlineMessage(itemName),
            actionTitle = QaLandingWords.TRY_AGAIN, onAction = onRetry,
        )
        else -> LEmptyState(OrchaIcons.Checklist, errorTitle, QaFreshness.LOAD_ERROR_HELP, actionTitle = QaLandingWords.TRY_AGAIN, onAction = onRetry)
    }
}

/** The item is on its way: the word "Opening" over a skeleton. */
@Composable
private fun QaOpening() {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
        Text(QaLandingWords.OPENING, style = ltype(LType.Meta), color = p.text2)
        repeat(3) { Skeleton(56.dp) }
    }
}

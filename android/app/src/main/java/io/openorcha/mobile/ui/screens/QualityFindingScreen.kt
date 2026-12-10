package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.QaFindingDto
import io.openorcha.mobile.data.QaRunDto
import io.openorcha.mobile.data.QaSessionDto
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaGlyph
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaPictures
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRows
import io.openorcha.mobile.domain.QaRules
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.domain.QaStatus
import io.openorcha.mobile.domain.QaTag
import io.openorcha.mobile.domain.QaTone
import io.openorcha.mobile.domain.QaViewerFrame
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.launch

/**
 * Finding detail (board `finding`), read only: severity, status, platform, title, the
 * screenshots, Expected / Actual, the steps to reproduce and the run it was found in. No File
 * as task, Dismiss or More here: those belong to the later actions task.
 *
 * It reads the run's `/run` answer: its findings list is the numbering a `finding=<n>` link
 * uses, and its steps give the steps to reproduce.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaFindingDetailScreen(
    controller: QualityController,
    containerId: String,
    screen: QaScreen.Finding,
    onOpen: (QaScreen) -> Unit,
    onBack: () -> Unit,
) {
    val sid = screen.sessionId
    val projects by controller.projects.collectAsState()
    val res = projects[containerId]?.sessionRuns?.get(sid) ?: QaResource()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val reload: () -> Unit = { scope.launch { controller.loadSessionRun(containerId, sid) } }
    LaunchedEffect(containerId, sid, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.loadSessionRun(containerId, sid) }
    }
    // Only offline keeps the last data on screen; a removed run or an ended sign-in wins over it.
    val doc = res.value.takeIf { res.error == null || res.isOffline }
    val position = doc?.let { QaPictures.findingPosition(it.findings, screen.findingId, screen.number) }
    val finding = position?.let { doc.findings[it] }
    // The picture the viewer shows; null while it is closed. It survives a turn of the phone.
    var viewerAt by rememberSaveable(sid, screen.findingId, screen.number) { mutableStateOf<Int?>(null) }

    QaFrame(QaPictures.findingScreenTitle(position, doc?.findings?.size), onBack) {
        PullToRefreshBox(isRefreshing = false, onRefresh = reload, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.m),
                verticalArrangement = Arrangement.spacedBy(LSpace.l),
            ) {
                when {
                    doc != null && finding != null -> {
                        if (res.isOffline) {
                            item("offline") { Banner(BannerKind.Warn, QaFreshness.offlineBanner("finding"), action = "Try again", onAction = reload) }
                        }
                        item("head") { FindingHead(finding, doc.session, QaFreshness.updatedLine(res.loadedAtMs, offline = true).takeIf { res.isOffline }) }
                        item("pictures") {
                            LSection("Screenshots", count = finding.frameIds.size.takeIf { it > 0 }) {
                                QaThumbnailStrip(controller, finding.frameIds, "No screenshot for this finding") { viewerAt = it }
                            }
                        }
                        item("expected") { ExpectedActual(finding) }
                        val steps = QaRules.reproSteps(finding, doc.steps)
                        if (steps.isNotEmpty()) {
                            item("steps") {
                                LSection("Steps to reproduce") {
                                    LCard {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            steps.forEachIndexed { i, line -> Text("${i + 1}. $line", style = ltype(LType.Body), color = Orcha.palette.text) }
                                        }
                                    }
                                }
                            }
                        }
                        doc.session?.let { s -> item("found-in") { FoundIn(s) { onOpen(QaScreen.Run(sid)) } } }
                    }
                    // The run loaded but holds no such finding.
                    doc != null -> item("gone") { QaLanding(QaLoadError.NotFound, "Couldn't load this finding", reload, controller, containerId, "This finding", checksQuality = false) }
                    else -> item("landing") { QaLanding(res.error, "Couldn't load this finding", reload, controller, containerId, "This finding") }
                }
            }
        }
    }

    val at = viewerAt
    if (doc != null && finding != null && at != null) {
        QaScreenshotViewer(
            controller = controller,
            frames = finding.frameIds.map { QaViewerFrame(it, QaPictures.stepCaption(it, doc.steps)) },
            start = at,
            onClose = { viewerAt = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingHead(f: QaFindingDto, session: QaSessionDto?, staleLine: String?) {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The tags wrap at large text.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QaTagView(QaStatus.severity(f.severity))
            QaTagView(QaStatus.finding(f.status))
            QaTagView(QaTag(QaStatus.platform(f.platform ?: session?.platform), QaTone.Muted))
        }
        Text(QaRows.findingTitle(f), style = ltype(LType.Title), color = p.text, modifier = Modifier.semantics { heading() })
        val line = listOfNotNull(session?.let(QaRules::sessionTitle), MobileUx.agoLabel(f.createdAt)?.let { "found $it" }).joinToString(" · ")
        if (line.isNotBlank()) Text(line, style = ltype(LType.Meta), color = p.text2)
        if (staleLine != null) Text(staleLine, style = ltype(LType.Meta), color = p.muted)
    }
}

/** Expected and Actual in one card; a side the agent did not record says "Not recorded". */
@Composable
private fun ExpectedActual(f: QaFindingDto) {
    val p = Orcha.palette
    LCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Expected" to f.expected, "Actual" to f.actual).forEachIndexed { i, (label, text) ->
                Column(
                    Modifier.padding(top = if (i > 0) 4.dp else 0.dp).semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(label, style = ltype(LType.Meta), color = p.text2)
                    val recorded = text?.trim()?.takeIf { it.isNotEmpty() }
                    Text(recorded ?: "Not recorded", style = ltype(LType.Body), color = if (recorded != null) p.text else p.text2)
                }
            }
        }
    }
}

/** "Found in": the run of the finding. */
@Composable
private fun FoundIn(s: QaSessionDto, onOpen: () -> Unit) {
    val title = QaRules.sessionTitle(s)
    val line = listOf(QaStatus.sessionKind(s.kind), QaStatus.platform(s.platform), QaStatus.session(s.status).word).joinToString(" · ")
    LSection("Found in") {
        LCard(padding = 0.dp) {
            QaListRow(title = title, lines = listOf(line), spoken = "Found in, $title, $line", onClick = onOpen, glyph = QaGlyph.session(s.status), clickLabel = "Open run")
        }
    }
}

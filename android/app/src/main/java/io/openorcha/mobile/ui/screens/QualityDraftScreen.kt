package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.openorcha.mobile.domain.QaViewerFrame
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.data.QaScenarioDto
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaRows
import io.openorcha.mobile.domain.QaScreen
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Draft review, read only (board `draft`, read state): the state card of a retired or paused
 * scenario, the tags, the name, the acceptance criteria with their evidence words, and the
 * evidence pictures. No Validate and no Retire here: those belong to the later actions task.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QaDraftDetailScreen(
    controller: QualityController,
    containerId: String,
    scenarioId: String,
    onOpen: (QaScreen) -> Unit,
    onBack: () -> Unit,
    /** Opened from a Drafts list row: the title is "Draft 2 of 6". A link opens the draft as "Scenario". */
    fromList: Boolean = false,
) {
    val projects by controller.projects.collectAsState()
    val res = projects[containerId]?.scenarios?.get(scenarioId) ?: QaResource()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val reload: () -> Unit = { scope.launch { controller.loadScenario(containerId, scenarioId) } }
    LaunchedEffect(containerId, scenarioId, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.loadScenario(containerId, scenarioId) }
    }
    // The picture the viewer shows; null while it is closed.
    var viewerAt by rememberSaveable(scenarioId) { mutableStateOf<Int?>(null) }
    val title = QaRows.draftScreenTitle(res.value.takeIf { res.error == null || res.isOffline }, projects[containerId]?.drafts?.value, fromList)
    QaFrame(title, onBack) {
        PullToRefreshBox(isRefreshing = false, onRefresh = reload, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = LSpace.l, vertical = LSpace.m),
                verticalArrangement = Arrangement.spacedBy(LSpace.l),
            ) {
                val sc = res.value
                if (res.isOffline && sc != null) {
                    item("offline") { Banner(BannerKind.Warn, QaFreshness.offlineBanner("draft"), action = "Try again", onAction = reload) }
                }
                if (sc != null && (res.error == null || res.isOffline)) {
                    QaRows.scenarioStateLine(sc)?.let { line -> item("state") { ScenarioStateCard(sc, line) } }
                    item("head") { ScenarioHead(sc, QaFreshness.updatedLine(res.loadedAtMs, offline = true).takeIf { res.isOffline }) }
                    item("criteria") {
                        LSection("Acceptance criteria", count = sc.criteria.size) {
                            LCard(padding = 0.dp) {
                                sc.criteria.forEachIndexed { i, text ->
                                    if (i > 0) LDivider()
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = LSpace.m, vertical = LSpace.s)
                                            .semantics(mergeDescendants = true) {},
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("${i + 1}. $text", style = ltype(LType.Body), color = Orcha.palette.text)
                                        QaRows.criterionEvidence(sc, i)?.let { QaTagView(it) }
                                    }
                                }
                            }
                        }
                    }
                    val summary = QaRows.evidenceSummary(sc)
                    val frames = QaRows.evidenceFrames(sc)
                    if (summary != null) {
                        item("evidence") {
                            LSection("Evidence · $summary") {
                                if (frames.isNotEmpty()) QaThumbnailStrip(controller, frames, "No screenshot") { viewerAt = it }
                            }
                        }
                    }
                } else {
                    item("landing") { QaLanding(res.error, "Couldn't load this scenario", reload, controller, containerId, "This scenario") }
                }
            }
        }
    }

    val shownDraft = res.value.takeIf { res.error == null || res.isOffline }
    val at = viewerAt
    if (shownDraft != null && at != null) {
        QaScreenshotViewer(
            controller = controller,
            frames = QaRows.evidenceFrames(shownDraft).map { QaViewerFrame(it, QaRows.evidenceCaption(shownDraft, it)) },
            start = at,
            onClose = { viewerAt = null },
        )
    }
}

@Composable
private fun ScenarioStateCard(sc: QaScenarioDto, line: String) {
    val p = Orcha.palette
    LCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(line, style = ltype(LType.BodyEmph), color = p.text)
            sc.statusReason?.takeIf { it.isNotBlank() }?.let { Text("Reason: $it", style = ltype(LType.Meta), color = p.text2) }
            if (sc.status == "paused") {
                val until = sc.statusUntil?.let { iso ->
                    runCatching { Instant.parse(if (iso.endsWith("Z") || iso.contains("+")) iso else iso + "Z") }.getOrNull()
                }
                if (until != null) {
                    val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(until.atZone(ZoneId.systemDefault()).toLocalDate())
                    Text("Until $day", style = ltype(LType.Meta), color = p.text2)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScenarioHead(sc: QaScenarioDto, staleLine: String?) {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            QaRows.scenarioHeaderTags(sc).forEach { QaTagView(it) }
        }
        Text(QaRows.scenarioTitle(sc), style = ltype(LType.Title), color = p.text, modifier = Modifier.semantics { heading() })
        sc.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = ltype(LType.Body), color = p.text2) }
        if (staleLine != null) Text(staleLine, style = ltype(LType.Meta), color = p.muted)
    }
}

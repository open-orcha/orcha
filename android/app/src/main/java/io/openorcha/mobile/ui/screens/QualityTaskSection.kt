package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.QaTaskDto
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaGlyph
import io.openorcha.mobile.domain.QaResource
import io.openorcha.mobile.domain.QaStatus
import io.openorcha.mobile.domain.QaTaskRules
import io.openorcha.mobile.domain.QaTaskSection
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LSection
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.Skeleton
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.theme.Orcha

/**
 * The task page's Quality section (board `task-qa`), after Deliverables: the latest QA
 * request (kind, platform, round, status, findings and the pass / fail tally), else the
 * latest run, and "N drafted scenarios, To review" when drafts wait. A task without QA has
 * no section ([QaTaskSection.Hidden] is not drawn by the caller). The task page loads it
 * only while the page is open.
 */
@Composable
internal fun TaskQualitySection(section: QaTaskSection, res: QaResource<QaTaskDto>, onReload: () -> Unit, onOpen: (QualityHomeOpen) -> Unit) {
    val p = Orcha.palette
    when (section) {
        QaTaskSection.Hidden -> Unit
        QaTaskSection.Skeleton -> LSection("Quality") {
            LCard {
                Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                    Skeleton(16.dp)
                    Skeleton(12.dp)
                }
            }
        }
        QaTaskSection.Failed -> LSection("Quality") {
            LCard {
                // The words and the button share one line; at large text the button moves under the words.
                if (LocalDensity.current.fontScale >= QA_LARGE_TEXT) {
                    Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
                        Text(QaTaskRules.LOAD_ERROR, style = ltype(LType.Body), color = p.text2)
                        LButton("Try again", onClick = onReload, size = LSize.Small)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                        Text(QaTaskRules.LOAD_ERROR, style = ltype(LType.Body), color = p.text2, modifier = Modifier.weight(1f))
                        LButton("Try again", onClick = onReload, size = LSize.Small)
                    }
                }
            }
        }
        is QaTaskSection.Rows -> LSection("Quality") {
            if (section.offline) {
                Banner(BannerKind.Warn, QaFreshness.offlineBanner("task"), action = "Try again", onAction = onReload)
                QaFreshness.updatedLine(res.loadedAtMs, offline = true)?.let { Text(it, style = ltype(LType.Meta), color = p.text2) }
            }
            LCard(padding = 0.dp) {
                val request = section.request
                val run = section.run
                if (request != null) {
                    val status = QaStatus.request(request.status, request.kind)
                    val title = QaTaskRules.requestLine(request)
                    val meta = QaTaskRules.resultLine(request, res.value)
                    QaListRow(
                        title = title,
                        lines = listOf(meta).filter { it.isNotEmpty() },
                        spoken = (listOf("Quality", title) + listOf(meta, status.word).filter { it.isNotEmpty() }).joinToString(", "),
                        onClick = { onOpen(QualityHomeOpen.Request(request.id)) },
                        glyph = QaGlyph.request(request.status),
                        tag = status,
                        clickLabel = "Open QA request",
                    )
                } else if (run != null) {
                    QaRunRow(run) { onOpen(QualityHomeOpen.Run(run.id)) }
                }
                if (section.draftCount > 0) {
                    val title = QaTaskRules.draftsTitle(section.draftCount)
                    QaListRow(
                        title = title,
                        lines = listOf("To review"),
                        spoken = "$title, To review",
                        onClick = { onOpen(QualityHomeOpen.Quality { it.draftsToReview() }) },
                        glyph = "draft",
                        clickLabel = "Open drafts",
                    )
                }
            }
        }
    }
}

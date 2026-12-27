package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import io.openorcha.mobile.domain.QaFilters
import io.openorcha.mobile.domain.QaFreshness
import io.openorcha.mobile.domain.QaHomeCardView
import io.openorcha.mobile.domain.QaHomeData
import io.openorcha.mobile.domain.QaWaitingTarget
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.Skeleton
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.launch

/** Where a tap on the Home card lands: the Quality screen (with a filter change) or one QA request. */
sealed interface QualityHomeOpen {
    /** Opens Quality; [filters] sets the section and its chips first (null = as the person left it). */
    data class Quality(val filters: ((QaFilters) -> QaFilters)? = null) : QualityHomeOpen
    data class Request(val id: String) : QualityHomeOpen

    /** One run (the task page's Quality section, for a task with a run and no QA request). */
    data class Run(val id: String) : QualityHomeOpen
}

/**
 * Home: the Quality card (board `home`). It sits after the plan usage card, directly above
 * Needs you. It loads only while Home is on screen and the app is in front (it re-loads on
 * each return to the front); it never joins the main poll. One exception: its last load found no
 * computer or no sign-in, and the project answers again. Then it loads once more. Hidden when the laptop's Orcha
 * has no Quality (a 404, with or without numbers from an earlier load); what each load state
 * draws is [QaHomeCardView].
 */
@Composable
internal fun QualityHomeCard(
    controller: QualityController,
    containerId: String,
    onOpen: (QualityHomeOpen) -> Unit,
    modifier: Modifier = Modifier,
    /** The last refresh of the project ended well. False while one runs. */
    projectAnswers: Boolean = false,
) {
    val projects by controller.projects.collectAsState()
    val home = projects[containerId]?.home ?: io.openorcha.mobile.domain.QaResource()
    val scope = rememberQaScope()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(containerId, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.loadHome(containerId) }
    }
    // After the load above: on the first draw that one already runs, and this one then does nothing.
    LaunchedEffect(containerId, owner, projectAnswers) {
        if (projectAnswers) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (controller.state(containerId).home.waitsForConnection) controller.loadHome(containerId)
        }
    }
    val reload: () -> Unit = { scope.launch { controller.loadHome(containerId) } }

    when (val view = QaHomeCardView.of(home)) {
        QaHomeCardView.Hidden -> Unit
        is QaHomeCardView.Numbers -> Column(modifier, verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            if (view.offlineBanner) Banner(BannerKind.Warn, QaFreshness.HOME_OFFLINE_BANNER, action = "Try again", onAction = reload)
            if (view.data.available) QualityCounts(view.data, view.updatedLine, onOpen) else QualityNotSetUp()
        }
        QaHomeCardView.Error -> QualityErrorCard(reload, modifier)
        QaHomeCardView.Loading -> QualityLoadingCard(modifier)
    }
}

@Composable
private fun QualityHeader(glyph: String, title: String, chevron: Boolean, modifier: Modifier = Modifier) {
    val p = Orcha.palette
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
        // The word next to the glyph carries the meaning; the glyph's own label would read twice.
        LStatusGlyph(glyph, Modifier.clearAndSetSemantics {}, size = 15.dp)
        Text(title, style = ltype(LType.Headline), color = p.text, modifier = Modifier.weight(1f))
        if (chevron) Icon(OrchaIcons.ChevronRight, contentDescription = null, tint = p.muted)
    }
}

@Composable
private fun QualityLoadingCard(modifier: Modifier = Modifier) {
    LCard(modifier.clearAndSetSemantics { contentDescription = "Quality, loading" }) {
        Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            QualityHeader("draft", "Quality", chevron = false)
            Skeleton(14.dp)
            Skeleton(14.dp, Modifier.padding(end = 60.dp))
            Skeleton(14.dp, Modifier.padding(end = 110.dp))
        }
    }
}

@Composable
private fun QualityErrorCard(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val p = Orcha.palette
    LCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(LSpace.s)) {
            QualityHeader("failed", "Quality", chevron = false)
            // The words and the button share one line; at large text the button moves under the words.
            if (LocalDensity.current.fontScale >= 1.5f) {
                Text("Couldn't load Quality.", style = ltype(LType.Body), color = p.text2)
                LButton("Try again", onClick = onRetry, size = LSize.Small)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                    Text("Couldn't load Quality.", style = ltype(LType.Body), color = p.text2, modifier = Modifier.weight(1f))
                    LButton("Try again", onClick = onRetry, size = LSize.Small)
                }
            }
        }
    }
}

/** Readiness says Quality is not set up on the laptop: no counts and no button. */
@Composable
private fun QualityNotSetUp(modifier: Modifier = Modifier) {
    val p = Orcha.palette
    LCard(modifier.semantics(mergeDescendants = true) {}) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            QualityHeader("draft", "Set up Quality on the web", chevron = false)
            Text(
                "Quality needs tools on your laptop. Open Embodent on your computer to set it up.",
                style = ltype(LType.Meta), color = p.text2,
            )
        }
    }
}

@Composable
private fun QualityCounts(d: QaHomeData, updatedLine: String?, onOpen: (QualityHomeOpen) -> Unit, modifier: Modifier = Modifier) {
    val p = Orcha.palette
    val openQuality = { onOpen(QualityHomeOpen.Quality()) }
    LCard(modifier, padding = 0.dp) {
        QualityHeader(
            "completed", "Quality", chevron = true,
            modifier = Modifier
                .clickable(role = Role.Button, onClickLabel = "Open Quality", onClick = openQuality)
                .heightIn(min = 48.dp)
                .padding(horizontal = LSpace.m)
                .clearAndSetSemantics {
                    contentDescription = "Quality"
                    heading()
                    role = Role.Button
                    onClick(label = "Open Quality") { openQuality(); true }
                },
        )
        LDivider()
        if (d.isQuiet) {
            QualityCountRow("All clear. No runs going and nothing to review.", null, null, openQuality)
        } else {
            QualityCountRow("Waiting on you", d.waitingCount, p.warn) {
                onOpen(
                    when (val target = d.waitingTarget) {
                        is QaWaitingTarget.Request -> QualityHomeOpen.Request(target.id)
                        QaWaitingTarget.OpenRequests -> QualityHomeOpen.Quality { it.openRequests() }
                        QaWaitingTarget.Drafts -> QualityHomeOpen.Quality { it.draftsToReview() }
                        QaWaitingTarget.Quality -> QualityHomeOpen.Quality()
                    },
                )
            }
            LDivider(inset = LSpace.m)
            QualityCountRow("Runs going", d.runningCount, p.info) { onOpen(QualityHomeOpen.Quality { it.runsGoing() }) }
            LDivider(inset = LSpace.m)
            QualityCountRow("Drafts to review", d.draftCount, null) { onOpen(QualityHomeOpen.Quality { it.draftsToReview() }) }
            LDivider(inset = LSpace.m)
            QualityCountRow("Open findings", d.openFindingCount, null) { onOpen(QualityHomeOpen.Quality { it.openFindings() }) }
        }
        if (updatedLine != null) {
            Text(
                updatedLine, style = ltype(LType.Meta), color = p.muted,
                modifier = Modifier.padding(horizontal = LSpace.m, vertical = LSpace.s),
            )
        }
    }
}

/**
 * One count row: a 48 dp button that TalkBack reads as one element ("Waiting on you, 3").
 * At large text the number moves under its label so nothing is cut off.
 */
@Composable
private fun QualityCountRow(label: String, count: Int?, dot: Color?, onClick: () -> Unit) {
    val p = Orcha.palette
    val large = LocalDensity.current.fontScale >= 1.5f
    val spoken = if (count == null) label else "$label, $count"
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = LSpace.m, vertical = 6.dp)
            .clearAndSetSemantics {
                contentDescription = spoken
                role = Role.Button
                onClick { onClick(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LSpace.s),
    ) {
        val labelPart: @Composable (Modifier) -> Unit = { m ->
            Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (dot != null) Box(Modifier.size(7.dp).background(dot, CircleShape))
                Text(label, style = ltype(LType.Body), color = if (count == null) p.text2 else p.text)
            }
        }
        val number: @Composable () -> Unit = {
            if (count != null) Text("$count", style = ltype(LType.BodyEmph), color = p.text, maxLines = 1)
        }
        if (large) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                labelPart(Modifier)
                number()
            }
        } else {
            labelPart(Modifier.weight(1f))
            number()
        }
        Icon(OrchaIcons.ChevronRight, contentDescription = null, tint = p.muted)
    }
}

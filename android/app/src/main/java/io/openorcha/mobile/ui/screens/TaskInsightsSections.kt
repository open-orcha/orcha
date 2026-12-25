package io.openorcha.mobile.ui.screens

/**
 * Task-detail parity sections (web PR #270): goal ancestry breadcrumb, the proof-of-work
 * evidence pack inside the verification card, and the AI manager's pre-review note.
 * All read-only.
 */

import androidx.compose.ui.platform.LocalDensity
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.EvidencePackDto
import io.openorcha.mobile.data.EvidenceRiskFlag
import io.openorcha.mobile.data.GoalChainDto
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.data.GoalNodeDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.domain.MobileUx
import io.openorcha.mobile.domain.TaskInsightsUx
import io.openorcha.mobile.domain.TaskInsightsUx.Tone
import io.openorcha.mobile.ui.TaskInsightsState
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LDivider
import io.openorcha.mobile.ui.components.LSize
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.components.ExpandableText
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

@Composable
internal fun toneColor(tone: Tone): Color {
    val p = Orcha.palette
    return when (tone) {
        Tone.Ok -> p.ok
        Tone.Warn -> p.warn
        Tone.Bad -> p.danger
        Tone.Muted -> p.faint
        Tone.Plain -> p.text2
    }
}

@Composable
private fun ToneGlyph(tone: Tone, label: String, size: Int = 14) {
    val icon = when (tone) {
        Tone.Ok -> OrchaIcons.Check
        Tone.Bad -> OrchaIcons.Close
        Tone.Warn -> OrchaIcons.WarningAmber
        else -> OrchaIcons.RemoveRedEye
    }
    Icon(icon, label, tint = toneColor(tone), modifier = Modifier.size(size.dp))
}

/** One risk flag, as on iPhone: what it is, why it matters, and the files it is about. */
@Composable
private fun RiskFlagRow(flag: EvidenceRiskFlag) {
    val p = Orcha.palette
    val tone = if (flag.severity == "danger") Tone.Bad else Tone.Warn
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = TaskInsightsUx.riskFlagSpoken(flag) },
        ) {
            // Centre the glyph on the label's first line at every text size (iPhone aligns it to the label).
            val labelStyle = ltype(LType.BodyEmph)
            val glyphTop = if (!labelStyle.lineHeight.isSp) 2.dp
                else with(LocalDensity.current) { ((labelStyle.lineHeight.toDp() - 16.dp) / 2).coerceAtLeast(0.dp) }
            Icon(OrchaIcons.WarningAmber, null, tint = toneColor(tone), modifier = Modifier.padding(top = glyphTop).size(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(flag.label, style = labelStyle, color = p.text)
                if (flag.detail.isNotBlank()) Text(flag.detail, style = ltype(LType.Meta), color = p.text2)
            }
        }
        TaskInsightsUx.riskFlagFiles(flag)?.let { files ->
            // Its own element: a long list opens with Show more.
            ExpandableText(
                files, style = ltype(LType.Meta), color = p.muted, collapsedLines = 3,
                modifier = Modifier.padding(start = 22.dp).semantics { contentDescription = "Files: $files" },
            )
        }
    }
}

private fun openExternal(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/* ---------- goal ancestry ---------- */

/**
 * "Objective › … › parent › This task" above the title (iOS `TaskGoalChainBar`, row 173). Far
 * parents fold into "…", a loop or missing ancestors get a note, each parent shows its status.
 * Parents open via [onOpenTask]. Nothing when there's no ancestry.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GoalChainBreadcrumb(chain: GoalChainDto?, onOpenTask: (String) -> Unit) {
    if (!TaskInsightsUx.hasAncestry(chain)) return
    val p = Orcha.palette
    val crumbs = TaskInsightsUx.goalChainCrumbs(chain)
    FlowRow(
        verticalArrangement = Arrangement.Center,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.semantics(mergeDescendants = false) { contentDescription = TaskInsightsUx.goalChainSpoken(crumbs) },
    ) {
        crumbs.forEachIndexed { i, crumb ->
            if (i > 0) Icon(OrchaIcons.ChevronRight, null, tint = p.faint, modifier = Modifier.size(12.dp).align(Alignment.CenterVertically))
            when (crumb) {
                is TaskInsightsUx.GoalCrumb.Parent -> {
                    val label = TaskInsightsUx.clip(crumb.title, TaskInsightsUx.GOAL_PARENT_MAX_CHARS)
                    Row(
                        Modifier
                            .clickable(role = Role.Button, onClickLabel = "Open parent task") { onOpenTask(crumb.id) }
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Parent task: ${crumb.title}" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        crumb.status?.let { LStatusGlyph(it, size = 12.dp) }
                        Text(label, style = ltype(LType.Meta), color = p.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                is TaskInsightsUx.GoalCrumb.Gap -> Text(
                    crumb.label, style = ltype(LType.Meta), color = p.faint,
                    modifier = Modifier.align(Alignment.CenterVertically).semantics { contentDescription = crumb.hint },
                )
                TaskInsightsUx.GoalCrumb.This -> Text(
                    "This task", style = ltype(LType.Meta), color = p.faint,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                is TaskInsightsUx.GoalCrumb.Objective -> ObjectiveCrumb(crumb.node, Modifier.align(Alignment.CenterVertically))
            }
        }
    }
}

/** GH #378: the objective opens in full on tap whenever it is cut off: shortened to 60 characters,
 *  or wider than the screen at the reader's text size (the row wraps to fit it). */
@Composable
private fun ObjectiveCrumb(node: GoalNodeDto, modifier: Modifier) {
    val p = Orcha.palette
    val label = TaskInsightsUx.goalCrumbLabel(node)
    val hasText = !node.text.isNullOrBlank()
    val full = TaskInsightsUx.goalCrumbFull(node) ?: label
    var open by rememberSaveable(full) { mutableStateOf(false) }
    var overflowing by remember(full) { mutableStateOf(false) }
    val expandable = hasText && (open || full != label || overflowing)
    val color = if (hasText) p.text2 else p.faint
    // iPhone objectiveLabel: a flag, 4 dp, then the text, both in the crumb colour; the flag is not read out.
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = modifier) {
        Icon(OrchaIcons.Flag, null, tint = color, modifier = Modifier.size(12.dp))
        Text(
            if (open) full else label,
            style = ltype(LType.Meta), color = color,
            maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) overflowing = it.hasVisualOverflow },
            modifier = Modifier
                .weight(1f, fill = false)
                .then(
                    if (expandable) {
                        Modifier
                            .clickable(role = Role.Button, onClickLabel = if (open) "Shorten objective" else "Show full objective") { open = !open }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 14.dp)
                    } else Modifier,
                )
                .semantics {
                    contentDescription = if (hasText) "Project objective: $full" else "No objective set"
                    if (expandable) stateDescription = if (open) "Expanded" else "Collapsed"
                },
        )
    }
}

/* ---------- AI manager pre-review ---------- */

/** "Atlas (manager) recommends approval: …" + "Reviewer: maya · via Atlas’s manager". Advisory only. */
@Composable
internal fun ManagerReviewNote(task: TaskDto, reviewerName: String?) {
    val p = Orcha.palette
    val mr = TaskInsightsUx.managerReviewLine(task.managerReview)
    val via = TaskInsightsUx.reviewVia(task.reviewRouting)
    if (mr == null && via == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Review", style = ltype(LType.Micro), color = p.faint, modifier = Modifier.semantics { heading() })
        if (via != null) {
            val name = if (task.reviewRouting?.routedVia == "fallback") null else reviewerName ?: task.reviewRouting?.reviewerAlias
            Text("Reviewer: ${name ?: "anyone"} · $via", style = ltype(LType.Meta), color = p.text2)
        }
        if (mr != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(LSpace.s), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Box(Modifier.padding(top = 2.dp)) { ToneGlyph(mr.second, "") }
                Column {
                    Text(mr.first, style = ltype(LType.Body), color = p.text)
                    (task.managerReview?.decidedAt ?: task.managerReview?.requestedAt)?.let(MobileUx::agoLabel)?.let {
                        Text(it, style = ltype(LType.Micro), color = p.faint)
                    }
                }
            }
        }
    }
}

/* ---------- evidence pack ---------- */

/** Compact "Proof" line in the verification card; "Details" expands the full pack in place. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EvidenceProofBlock(
    insights: TaskInsightsState,
    onRetry: () -> Unit,
) {
    val p = Orcha.palette
    val pack = insights.evidence
    var open by rememberSaveable(insights.taskId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Proof", style = ltype(LType.Micro), color = p.faint, modifier = Modifier.semantics { heading() })
        when {
            pack == null && insights.evidenceError != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(insights.evidenceError, style = ltype(LType.Meta), color = p.faint, modifier = Modifier.weight(1f))
                LButton("Retry", onRetry, kind = LButtonKind.Ghost, size = LSize.Small)
            }
            pack == null -> Text(
                if (insights.evidenceLoading) "Gathering evidence…" else "No evidence yet.",
                style = ltype(LType.Meta), color = p.faint,
            )
            else -> {
                val parts = TaskInsightsUx.summaryParts(pack.summary, short = !open)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlowRow(
                        Modifier.weight(1f).semantics(mergeDescendants = true) {
                            contentDescription = "Proof of work: " + parts.joinToString(", ") { it.text }
                        },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (parts.isEmpty()) Text("Nothing recorded yet", style = ltype(LType.Meta), color = p.faint)
                        parts.forEachIndexed { i, part ->
                            if (i > 0) Text("·", style = ltype(LType.Meta), color = p.faint)
                            Text(part.text, style = ltype(LType.Meta), color = toneColor(part.tone))
                        }
                    }
                    Text(
                        if (open) "Hide" else "Details",
                        style = ltype(LType.Meta), color = p.accent,
                        modifier = Modifier
                            .clickable(role = Role.Button) { open = !open }
                            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                            .heightIn(min = 48.dp)
                            .padding(start = LSpace.m, top = 14.dp, bottom = 14.dp),
                    )
                }
                if (open) {
                    EvidenceDetails(pack)
                }
            }
        }
    }
}

@Composable
private fun EvidenceHeading(text: String) {
    Text(text, style = ltype(LType.Meta), color = Orcha.palette.faint, modifier = Modifier.padding(top = LSpace.s).semantics { heading() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvidenceDetails(pack: EvidencePackDto) {
    val p = Orcha.palette
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LDivider()
        // Definition of done, line by line
        EvidenceHeading("Definition of done")
        if (pack.dod.items.isEmpty()) Text("No definition of done on this task.", style = ltype(LType.Meta), color = p.faint)
        pack.dod.items.forEach { item ->
            val tone = TaskInsightsUx.dodTone(item.status)
            val label = TaskInsightsUx.dodStatusLabel(item.status)
            Row(
                horizontalArrangement = Arrangement.spacedBy(LSpace.s),
                modifier = Modifier.semantics(mergeDescendants = true) { stateDescription = label },
            ) {
                Box(Modifier.padding(top = 3.dp)) { ToneGlyph(tone, label) }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(inlineMarkdown(item.text), style = ltype(LType.Body), color = p.text)
                    Text(item.evidence ?: "$label — no machine evidence", style = ltype(LType.Meta), color = p.text2)
                    item.claim?.takeIf { it.isNotBlank() }?.let {
                        Text("Agent says: “$it”", style = ltype(LType.Meta), color = p.faint)
                    }
                }
            }
        }

        // Tests the runs actually ran
        EvidenceHeading("Tests")
        if (pack.tests.status == "none") {
            val n = pack.runs.size
            Text(
                if (n > 0) "No test command found in this task's $n run${if (n == 1) "" else "s"}." else "No test command found in any run (none recorded).",
                style = ltype(LType.Meta), color = p.faint,
            )
        }
        pack.tests.latest.forEach { inv ->
            val (text, tone) = TaskInsightsUx.invocationText(inv)
            Row(horizontalArrangement = Arrangement.spacedBy(LSpace.s), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Box(Modifier.padding(top = 3.dp)) { ToneGlyph(tone, "") }
                Column {
                    Text("${inv.framework} · $text", style = ltype(LType.Body), color = toneColor(tone).takeIf { tone != Tone.Plain } ?: p.text)
                    ExpandableText(inv.command, style = ltype(LType.Mono), color = p.faint, collapsedLines = 2)
                }
            }
        }
        if (pack.tests.earlier > 0) {
            val e = pack.tests.earlier
            Text("$e earlier run${if (e == 1) "" else "s"} of the same command${if (e == 1) "" else "s"} superseded.", style = ltype(LType.Meta), color = p.faint)
        }

        // Changes: summary, branch, risk flags, PR links
        EvidenceHeading("Changes")
        pack.changes.summary.takeIf { it.isNotBlank() }?.let { Text(it, style = ltype(LType.Body), color = p.text) }
        pack.branch?.let {
            Text("Branch $it", style = ltype(LType.Meta).copy(fontFamily = FontFamily.Monospace), color = p.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (pack.flags.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                pack.flags.forEach { RiskFlagRow(it) }
            }
        }
        // Only links a phone can open: PRs (the web's Live changes / Runs links are portal pages)
        pack.links.filter { it.href.startsWith("http") }.forEach { link ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clickable(role = Role.Button) { openExternal(context, link.href) }
                    .heightIn(min = 48.dp),
            ) {
                Icon(OrchaIcons.OpenInNew, null, tint = p.accent, modifier = Modifier.size(14.dp))
                Text(link.label, style = ltype(LType.Meta), color = p.accent)
            }
        }

        val n = pack.runs.size
        Text(
            buildString {
                append("Built ")
                append(MobileUx.agoLabel(pack.builtAt) ?: "just now")
                append(" from $n run${if (n == 1) "" else "s"}")
                if (pack.roundStartedAt != null) append(" since the last rejection")
            },
            style = ltype(LType.Micro), color = p.faint, modifier = Modifier.padding(top = LSpace.xs),
        )
    }
}


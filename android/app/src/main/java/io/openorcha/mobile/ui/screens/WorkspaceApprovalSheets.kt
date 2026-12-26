package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.ui.components.KeepInList
import io.openorcha.mobile.domain.qaStoppedReason
import io.openorcha.mobile.ui.LocalAccess
import io.openorcha.mobile.domain.TaskInsightsUx
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.ui.components.LAvatar
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LCard
import io.openorcha.mobile.ui.components.LSheet
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LStatusGlyph
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.OrchaField
import io.openorcha.mobile.ui.components.isLargeText
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha

/* Flow 08 — the approval sheets, shared by WorkspaceScreen and TaskScreens. Linear
   sheets: surface background, a small caption + headline, content in hairline cards,
   compact buttons with exactly one primary. Plan text / DoD render in full (never
   truncated); Request-changes / Send-back expand a REQUIRED feedback field. */

@Composable
private fun SheetHeader(caption: String, title: String, glyph: @Composable () -> Unit) {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            glyph()
            Text(caption, style = ltype(LType.Micro), color = p.faint)
        }
        Text(title, style = ltype(LType.Title), color = p.text, modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun SheetCaption(text: String) {
    Text(text, style = ltype(LType.Meta), color = Orcha.palette.faint, modifier = Modifier.semantics { heading() })
}

/** Why a viewer or a non-member cannot decide or create here; nothing for everyone else (iOS info banner). */
@Composable
internal fun WriteDenialNote() {
    LocalAccess.current.writeDenialReason?.let { Banner(BannerKind.Info, it) }
}

/** The buttons at the end of a sheet: one row, and at a large text size one button per line, so no word breaks (row 412). */
@Composable
private fun SheetButtons(buttons: @Composable () -> Unit) {
    if (isLargeText()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LSpace.s), horizontalAlignment = Alignment.End) { buttons() }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LSpace.s, Alignment.End)) { buttons() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanApprovalSheet(
    task: TaskDto,
    busy: Boolean,
    onDismiss: () -> Unit,
    /** Why the last send failed; the sheet stays open with the typed text. */
    error: String? = null,
    /** iOS parity (row 160): task ids in the plan open that task. The sheet closes first. */
    tasks: List<TaskDto> = emptyList(),
    onOpenTask: ((String) -> Unit)? = null,
    onDecide: (Boolean, String?) -> Unit,
) {
    val p = Orcha.palette
    var rejecting by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    val canWrite = LocalAccess.current.canWrite
    KeepInList()
    LSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberSubmitSheetState(busy),
        containerColor = p.surface,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = LSpace.l).padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(LSpace.m),
        ) {
            SheetHeader("Plan approval", task.title) {
                androidx.compose.material3.Icon(OrchaIcons.Checklist, null, tint = p.violet, modifier = Modifier.size(14.dp))
            }
            task.planMessage?.let { pm ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                    LAvatar(pm.authorAlias ?: "?", isAI = true, size = 20.dp)
                    Text("${pm.authorAlias ?: "The agent"} proposes a plan", style = ltype(LType.Meta), color = p.text2)
                }
            }
            task.planMessage?.body?.let { io.openorcha.mobile.ui.components.PlanBriefCard(it) }
            SheetCaption("Proposed plan")
            LCard {
                MarkdownText(
                    task.planMessage?.body ?: "No plan text found on the thread.",
                    tasks = tasks,
                    onOpenTask = onOpenTask?.let { open -> { id: String -> if (!busy) { onDismiss(); open(id) } } },
                )
            }
            WriteDenialNote()
            if (rejecting) {
                OrchaField(
                    reason, { reason = it }, label = "What should change?", minLines = 3,
                    supporting = "${task.planMessage?.authorAlias ?: "The agent"} sees this on the next wake — required.",
                )
                SheetButtons {
                    LButton("Cancel", { rejecting = false }, kind = LButtonKind.Ghost, enabled = !busy)
                    LButton("Send back with changes", { onDecide(false, reason.trim()) }, kind = LButtonKind.Danger, enabled = canWrite && reason.isNotBlank() && !busy)
                }
            } else {
                SheetButtons {
                    LButton("Request changes…", { rejecting = true }, kind = LButtonKind.Secondary, enabled = canWrite && !busy)
                    LButton("Approve plan", { onDecide(true, null) }, icon = OrchaIcons.Check, kind = LButtonKind.Primary, enabled = canWrite && !busy)
                }
            }
            SheetError(error)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifySheet(
    task: TaskDto,
    busy: Boolean,
    onDismiss: () -> Unit,
    startRejecting: Boolean = false,
    /** Why the last send failed; the sheet stays open with the typed text. */
    error: String? = null,
    /** Who this review belongs to when it is not you ([reviewTagFor]); an info note, never a lock. */
    reviewTag: String? = null,
    onVerify: (Boolean, String?) -> Unit,
) {
    val p = Orcha.palette
    var rejecting by remember { mutableStateOf(startRejecting) }
    var feedback by remember { mutableStateOf("") }
    val canWrite = LocalAccess.current.canWrite
    KeepInList()
    LSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = rememberSubmitSheetState(busy),
        containerColor = p.surface,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = LSpace.l).padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(LSpace.m),
        ) {
            SheetHeader("Verify task", task.title) { LStatusGlyph("needs_verification", size = 13.dp) }
            task.qaStoppedReason?.let { Banner(BannerKind.Warn, "QA stopped. $it") }
            SheetCaption("Done when")
            LCard {
                val lines = (task.definitionOfDone ?: "").split("\n").map { it.trim().removePrefix("- ") }.filter { it.isNotBlank() }
                if (lines.isEmpty()) Text("No definition of done was provided.", style = ltype(LType.Body), color = p.faint)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
                            LStatusGlyph("needs_verification", size = 14.dp, modifier = Modifier.padding(top = 3.dp))
                            Text(inlineMarkdown(line), style = ltype(LType.Body), color = p.text)
                        }
                    }
                }
            }
            (task.result ?: task.messageSummary?.last?.body)?.takeIf { it.isNotBlank() }?.let {
                SheetCaption("Claimed result")
                LCard { MarkdownText(it) }
            }
            // Informational, never a lock: the server lets any member verify (iOS Collab v1 banner).
            reviewTag?.let { Banner(BannerKind.Info, TaskInsightsUx.reviewAssignedNote(it)) }
            WriteDenialNote()
            if (rejecting) {
                OrchaField(feedback, { feedback = it }, label = "What's missing?", minLines = 3, supporting = "Returns the task to in progress — required.")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LSpace.s, Alignment.End)) {
                    LButton("Cancel", { rejecting = false }, kind = LButtonKind.Ghost, enabled = !busy)
                    LButton("Send back", { onVerify(false, feedback.trim()) }, kind = LButtonKind.Danger, enabled = canWrite && feedback.isNotBlank() && !busy)
                }
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(LSpace.s, Alignment.End)) {
                    LButton("Reject…", { rejecting = true }, kind = LButtonKind.Secondary, enabled = canWrite && !busy)
                    LButton("Accept", { onVerify(true, null) }, icon = OrchaIcons.Check, kind = LButtonKind.Primary, enabled = canWrite && !busy)
                }
            }
            SheetError(error)
        }
    }
}

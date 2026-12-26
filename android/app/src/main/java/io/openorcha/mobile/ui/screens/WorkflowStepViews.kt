package io.openorcha.mobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowProofDto
import io.openorcha.mobile.data.WorkflowStepKind
import io.openorcha.mobile.data.WorkflowTaskDto
import io.openorcha.mobile.data.WorkflowWatchDto
import io.openorcha.mobile.data.WorkflowWrites
import io.openorcha.mobile.domain.QaViewerFrame
import io.openorcha.mobile.domain.WorkflowStepUx
import io.openorcha.mobile.ui.CHECK_NOW
import io.openorcha.mobile.ui.QaFrameStore
import io.openorcha.mobile.ui.WorkflowOperation
import io.openorcha.mobile.ui.WorkflowsController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LButton
import io.openorcha.mobile.ui.components.LButtonKind
import io.openorcha.mobile.ui.components.LChip
import io.openorcha.mobile.ui.components.LTag
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import io.openorcha.mobile.domain.cutTo

/* The step types of Workflows 2.0 (PR #486): what a step is, on its row and its sheet; the answer
   of a person (Go, No-go, Send back, an outcome); and the type of a step that a person writes. */

/** The kind of a step: a picture and one word. */
@Composable
internal fun StepKindTag(kind: WorkflowStepKind) {
    val p = Orcha.palette
    val word = WorkflowStepUx.word(kind)
    Row(
        Modifier.background(p.surface2, RoundedCornerShape(p.radiusTag.dp)).border(1.dp, p.border, RoundedCornerShape(p.radiusTag.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clearAndSetSemantics { contentDescription = "$word step" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val icon = when (kind) {
            WorkflowStepKind.Agent -> OrchaIcons.SmartToy
            WorkflowStepKind.Qa -> OrchaIcons.ScanCheck
            WorkflowStepKind.Watch -> OrchaIcons.Radio
            WorkflowStepKind.Person -> OrchaIcons.User
            WorkflowStepKind.Gate -> OrchaIcons.ShieldCheck
        }
        Icon(icon, null, tint = p.text2, modifier = Modifier.size(12.dp))
        Text(word, style = ltype(LType.Micro), color = p.text2)
    }
}

/** On the sheet of the task: the QA work, the readings of a watch, where it goes, and the answer it waits for. */
@Composable
internal fun ColumnScope.StepPart(
    controller: WorkflowsController,
    w: WorkflowDetailDto,
    t: WorkflowTaskDto,
    answerer: String?,
    frozen: Boolean,
    onAnswer: () -> Unit,
) {
    val p = Orcha.palette
    val outward = WorkflowStepUx.outwardLine(t)
    val answer = WorkflowStepUx.answerLines(t)
    // A gate or a person step that nobody asks about now has nothing to show before its answer.
    if (t.qa != null || t.watch != null || WorkflowStepUx.asks(t) || outward != null || answer.isNotEmpty()) StepSection("${WorkflowStepUx.word(t.kind)} step") {
        val mine = WorkflowStepUx.mayAnswer(t, w, controller.actorId)
        outward?.let { Text("$it. It can't be undone.", style = ltype(LType.Body), color = p.warn) }
        t.qa?.let { Text(WorkflowStepUx.qaLine(it), style = ltype(LType.Body), color = p.text) }
        t.watch?.let { WatchReadings(it, waiting = t.status == "ready") }
        answer.forEachIndexed { i, line -> Text(line, style = ltype(LType.Body), color = if (i == 0) p.text else p.text2) }
        if (WorkflowStepUx.asks(t)) {
            t.watch?.needsOwner?.let { Text(it, style = ltype(LType.Body), color = p.warn) }
            if (mine) LButton(if (t.kind == WorkflowStepKind.Gate) "Go or No-go…" else "Answer…", onAnswer, Modifier.fillMaxWidth(), kind = LButtonKind.Primary, enabled = !frozen)
            else Text("Only ${answerer ?: "the workflow owner"} can answer this.", style = ltype(LType.Meta), color = p.text2)
        }
        if (t.kind == WorkflowStepKind.Watch && t.status == "ready" && mine) {
            LButton(CHECK_NOW, { controller.checkWatch(w, t) }, kind = LButtonKind.Secondary, enabled = !frozen)
        }
        // This sheet covers the notice of the page.
        if (t.kind == WorkflowStepKind.Watch) {
            val s by controller.state.collectAsState()
            s.operation?.takeIf { it.label == CHECK_NOW }?.let { OperationNotice(it, controller) }
        }
    }
    val history = t.history.orEmpty()
    if (WorkflowStepUx.showsRounds(t)) StepSection("Rounds") {
        history.forEachIndexed { i, r ->
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text((r.round?.let { "Round $it" } ?: "Report ${i + 1}") + ": " + WorkflowStepUx.sentence(r.outcome), style = ltype(LType.Body), color = p.text)
                r.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = ltype(LType.Meta), color = p.text2) }
                r.findings.forEach { Text("• $it", style = ltype(LType.Meta), color = p.text2) }
            }
        }
    }
}

@Composable
private fun StepSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = ltype(LType.BodyEmph), color = Orcha.palette.text)
        content()
    }
}

@Composable
private fun WatchReadings(watch: WorkflowWatchDto, waiting: Boolean) {
    val p = Orcha.palette
    val line = WorkflowStepUx.readings(watch, is24Hour())
    Text(line, style = ltype(LType.Body), color = p.text, modifier = Modifier.semantics { contentDescription = "Status readings: " + line.replace("→", "then") })
    watch.latest?.takeIf { it.state != "error" }?.summary?.takeIf { it.isNotBlank() }?.let { Text(it, style = ltype(LType.Meta), color = p.text2) }
    WorkflowStepUx.watchProblem(watch)?.let { Banner(BannerKind.Warn, it) }
    if (waiting && watch.needsOwner == null) watch.nextCheckAt?.let {
        Text("Next check at ${WorkflowStepUx.clock(it, is24Hour())}", style = ltype(LType.Meta), color = p.text2)
    }
}

@Composable
private fun is24Hour() = android.text.format.DateFormat.is24HourFormat(androidx.compose.ui.platform.LocalContext.current)

/** A person answers a step that waits for them. The gate shows the proof of the newest work first. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun WorkflowStepAnswerSheet(controller: WorkflowsController, detail: WorkflowDetailDto, taskId: String, nameOf: (String?) -> String?, onClose: () -> Unit) {
    val p = Orcha.palette
    val s by controller.state.collectAsState()
    val d = s.detail ?: detail
    val t = d.tasks.firstOrNull { it.id == taskId }
    /** An answer of this sheet is on its way, saved, or it got no reply. A refused one does not count. */
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(s.operation) { if (s.operation is WorkflowOperation.Refused) sent = false }
    var left by remember { mutableStateOf(false) }
    /** Another person was first: the sheet closes, and the person reads that their answer did not count (row 491). */
    fun over(now: WorkflowTaskDto?, goUnsent: Boolean) {
        if (left) return
        left = true
        if (!sent) controller.notify(WorkflowStepUx.closedLine(now, goUnsent, controller.actorId, nameOf))
        onClose()
    }
    if (t == null || !WorkflowStepUx.asks(t)) {
        LaunchedEffect(Unit) { over(t, goUnsent = false) }
        return
    }
    val repo = controller.repository ?: return
    val gate = t.kind == WorkflowStepKind.Gate
    val choices = WorkflowStepUx.choices(t, d)
    var choice by rememberSaveable { mutableStateOf(choices.singleOrNull()?.id) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var reason by rememberSaveable { mutableStateOf("") }
    // The proof of an older round is never shown: a new round starts with no proof.
    var proof by remember(t.workRevision) { mutableStateOf<WorkflowProofDto?>(null) }
    var proofError by remember(t.workRevision) { mutableStateOf<String?>(null) }
    var proofOf by remember(t.workRevision) { mutableStateOf<Int?>(null) }
    var reads by remember { mutableIntStateOf(0) }
    /** Why the Go is not chosen any more: the proof is not the one that the person said Go to. */
    var goStopped by remember { mutableStateOf<String?>(null) }
    /** The last proof on the screen when the person chose an answer. */
    var goFor by remember { mutableStateOf<WorkflowProofDto?>(null) }
    /** Each read of the proof comes here, so a changed proof never stands next to a Go for the old one (row 481). */
    fun arrived(now: WorkflowProofDto) {
        if (choice != "go") return
        val why = goFor?.let { WorkflowStepUx.goStopped(it, now) }
        if (why == null) goFor = now else { goStopped = why; choice = null }
    }
    // Another step can add a finding, so each change of the workflow reads the proof again, and Go waits for it.
    if (gate) LaunchedEffect(t.workRevision, d.revision, reads) {
        proofError = null
        proofError = checkRead({ repo.proof(d.id, t.id) }) { proof = it; proofOf = d.revision; arrived(it) }
        // An older proof never stays next to a Go that it does not belong to.
        if (proofError != null) { proof = null; proofOf = null }
    }
    val proofNow = proof?.takeIf { proofOf == d.revision }
    /**
     * The page does not follow the work by itself, and a Go can release to a store. So a Go reads the workflow
     * and the proof again first, and it is sent only when the proof is still the one on the screen (row 481).
     */
    suspend fun goIsForThisProof(): Boolean {
        if (proofNow == null) return false
        goStopped = null
        var fresh: WorkflowDetailDto? = null
        var again: WorkflowProofDto? = null
        var error = checkRead({ repo.detail(d.id) }) { fresh = it }
        val answered = fresh?.let { w -> w.tasks.firstOrNull { it.id == taskId }?.let(WorkflowStepUx::asks) != true } == true
        if (!answered && error == null) error = checkRead({ repo.proof(d.id, taskId) }) { again = it }
        // An alert can open another project during the read: this Go is not for that one.
        if (controller.repository !== repo) return false
        fresh?.let(controller::applyDetail)
        if (answered) { over(fresh?.tasks?.firstOrNull { it.id == taskId }, goUnsent = true); return false }
        proof = again
        proofOf = again?.let { (controller.state.value.detail ?: d).revision }
        proofError = error
        // The person chose another answer in the meantime: that one needs its own tap.
        // After a failed read the next proof is compared too, in [arrived].
        if (error != null || choice != "go") return false
        again?.let(::arrived)
        return choice == "go"
    }
    val back = WorkflowStepUx.backTo(t, d)
    val sendTo = back.firstOrNull { it.id == target } ?: back.firstOrNull()
    val problem = WorkflowStepUx.answerProblem(t, d, controller.actorId, choice, reason, proofNow, proofError != null)

    WorkflowActionSheet(
        controller = controller,
        title = WorkflowStepUx.answerTitle(t, d),
        description = WorkflowStepUx.answerAbout(t, gate && (d.dryRun || proof?.dryRun == true)),
        confirmLabel = WorkflowStepUx.confirmLabel(t, d, choice),
        onClose = onClose,
        confirmIsRed = gate && choice == "no_go",
        confirmEnabled = problem == null,
        disabledHint = problem,
        successNotice = WorkflowStepUx.answerNotice(t, d, choice, sendTo),
        dirty = reason.isNotBlank() || target != null || choice != choices.singleOrNull()?.id,
        beforeSend = if (gate && choice == "go") ::goIsForThisProof else null,
        beforeSendHint = "Reading the proof again…",
        // Refused = perhaps another person was first: the new read closes the sheet and says who (row 491).
        onRefused = controller::refreshDetail,
        write = { key ->
            val picked = choice
            sent = picked != null
            when {
                picked == null -> null
                gate -> WorkflowWrites.decideGate(d, t, key, picked, reason, sendTo?.id?.takeIf { picked == "send_back" }, proofNow?.digest)
                t.kind == WorkflowStepKind.Watch -> WorkflowStepUx.stateFor(t, picked)?.let { WorkflowWrites.resolveWatch(d, t, key, it) }
                else -> WorkflowWrites.decidePerson(d, t, key, picked, reason)
            }
        },
    ) {
        goStopped?.let { why ->
            val view = remember { BringIntoViewRequester() }
            Box(Modifier.bringIntoViewRequester(view).semantics { liveRegion = LiveRegionMode.Assertive }) { Banner(BannerKind.Warn, why) }
            LaunchedEffect(Unit) { view.bringIntoView() }
        }
        if (gate) {
            val shown = proof
            val error = proofError
            when {
                shown != null -> ProofCard(shown, controller.frames)
                error != null -> Banner(BannerKind.Warn, "Couldn't read the proof: $error", action = "Retry", onAction = { reads++ })
                else -> Text("Assembling the proof…", style = ltype(LType.Body), color = p.muted)
            }
        }
        t.watch?.let { Text(WorkflowStepUx.readings(it, is24Hour()), style = ltype(LType.Body), color = p.text) }
        choices.forEach { c ->
            val goes = WorkflowStepUx.destination(t, d)?.takeIf { c.id == "go" }
            AnswerRow(c.title, goes?.let { "Go sends this to $it" }, choice == c.id, danger = c.id == "no_go") { choice = c.id; goFor = proof ?: goFor }
        }
        if (choice == "send_back" && gate) {
            Text("Send back to", style = ltype(LType.BodyEmph), color = p.text)
            back.forEach { step -> AnswerRow(step.title, null, sendTo?.id == step.id) { target = step.id } }
        }
        if (t.kind != WorkflowStepKind.Watch) {
            OutlinedTextField(
                reason, { reason = it.cutTo(4000) }, Modifier.fillMaxWidth(), minLines = 2,
                label = { Text(if (WorkflowStepUx.needsReason(t, choice)) "Why? (required)" else "A note (optional)") },
            )
        }
    }
}

@Composable
private fun AnswerRow(title: String, note: String?, on: Boolean, danger: Boolean = false, onPick: () -> Unit) {
    val p = Orcha.palette
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable(onClick = onPick)) {
        RadioButton(on, onPick)
        Column {
            Text(title, style = ltype(LType.Body), color = if (danger) p.danger else p.text)
            note?.let { Text(it, style = ltype(LType.Meta), color = p.text2) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProofCard(proof: WorkflowProofDto, store: QaFrameStore?) {
    val p = Orcha.palette
    val platforms = WorkflowStepUx.platforms(proof)
    val frames = WorkflowStepUx.frames(proof)
    var viewerAt by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(
        Modifier.fillMaxWidth().background(p.surface, RoundedCornerShape(p.radiusCard.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Proof", style = ltype(LType.BodyEmph), color = p.text, modifier = Modifier.semantics { heading() })
            if (proof.digest.isNotEmpty()) Text(
                proof.digest, style = ltype(LType.Meta).copy(fontFamily = FontFamily.Monospace), color = p.muted,
                modifier = Modifier.semantics { contentDescription = "Proof code ${proof.digest}" },
            )
        }
        proof.warnings.forEach { Text(it, style = ltype(LType.Body), color = p.warn) }
        if (platforms.isEmpty()) Text("No QA proof for this step.", style = ltype(LType.Body), color = p.text2)
        platforms.forEach { platform ->
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val verdict = WorkflowStepUx.verdict(platform)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(platform.word, style = ltype(LType.BodyEmph), color = p.text)
                    LTag(
                        verdict.word, Modifier.align(Alignment.CenterVertically),
                        tint = when (verdict) {
                            WorkflowStepUx.ProofVerdict.Passed -> p.ok
                            WorkflowStepUx.ProofVerdict.Failed -> p.danger
                            WorkflowStepUx.ProofVerdict.Blocked -> p.warn
                            WorkflowStepUx.ProofVerdict.Waiting -> p.muted
                        },
                    )
                }
                val n = platform.totals
                Text(
                    "${n.passed} passed · ${n.failed} failed · ${n.blocked} blocked · ${n.skipped} skipped",
                    style = ltype(LType.Meta), color = if (n.failed > 0) p.danger else p.text2,
                )
                WorkflowStepUx.buildLine(platform)?.let { Text(it, style = ltype(LType.Meta), color = p.text2) }
                WorkflowStepUx.coverageLine(platform)?.let {
                    Text(it, style = ltype(LType.Meta), color = if (platform.coverage?.warn == true) p.warn else p.text2)
                }
                platform.steps.flatMap { it.failures }.forEach { f ->
                    Text("• ${f.title}" + f.reason?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty(), style = ltype(LType.Meta), color = p.text2)
                }
            }
        }
        if (frames.isNotEmpty() && store != null) {
            Text("Screenshots", style = ltype(LType.BodyEmph), color = p.text)
            QaThumbnailStrip(store, frames.map { it.id }, "", frames.map { it.caption }) { viewerAt = it }
        }
        if (proof.findings.items.isNotEmpty()) {
            Text("Findings", style = ltype(LType.BodyEmph), color = p.text)
            proof.findings.items.forEach { f ->
                val about = listOfNotNull(f.severity, f.state).filter { it.isNotBlank() }.joinToString(", ")
                Text("• ${f.title}" + if (about.isEmpty()) "" else " ($about)", style = ltype(LType.Meta), color = p.text2)
            }
        }
        val unitOnly = proof.unitOnly.mapNotNull { it.title }
        if (unitOnly.isNotEmpty()) Text("Unit tests only: " + unitOnly.joinToString(", "), style = ltype(LType.Meta), color = p.text2)
    }
    viewerAt?.takeIf { store != null }?.let { at ->
        QaScreenshotViewer(store!!, frames.map { QaViewerFrame(it.id, it.caption.takeIf(String::isNotBlank)) }, at) { viewerAt = null }
    }
}

/** The web's "Add a step": the kinds, and for QA what it tests. [onType] keeps the outcomes; [onKind] starts them again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StepTypePicker(type: WorkflowStepUx.StepType, onType: (WorkflowStepUx.StepType) -> Unit, onKind: (WorkflowStepKind, String) -> Unit) {
    val p = Orcha.palette
    val row: @Composable (String, @Composable () -> Unit) -> Unit = { label, chips ->
        Text(label, style = ltype(LType.BodyEmph), color = p.text)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        row("Step type") {
            WorkflowStepKind.entries.forEach { k -> LChip(WorkflowStepUx.word(k), selected = type.kind == k, onClick = { onKind(k, "check") }) }
        }
        Text(WorkflowStepUx.about(type.kind), style = ltype(LType.Meta), color = p.muted)
        if (type.kind == WorkflowStepKind.Qa) {
            row("QA work") {
                WorkflowStepUx.QA_WORK.forEach { q -> LChip(WorkflowStepUx.sentence(q), selected = type.qaWork == q, onClick = { onKind(WorkflowStepKind.Qa, q) }) }
            }
            row("Platform") {
                WorkflowStepUx.PLATFORMS.forEach { f -> LChip(WorkflowStepUx.platformWord(f), selected = type.platform == f, onClick = { onType(type.copy(platform = f)) }) }
            }
        }
    }
}

/** Where a watch step looks, and what ends it. */
@Composable
internal fun WatchFields(type: WorkflowStepUx.StepType, onType: (WorkflowStepUx.StepType) -> Unit) {
    val p = Orcha.palette
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(type.source, { onType(type.copy(source = it.cutTo(2000))) }, Modifier.fillMaxWidth(), label = { Text("Status command or web address") })
        Text(
            "It answers with JSON like {\"state\": \"waiting\"}. A command runs on the computer that runs Embodent, from the project folder, and only a project owner can start it.",
            style = ltype(LType.Meta), color = p.muted,
        )
        OutlinedTextField(type.doneStates, { onType(type.copy(doneStates = it.cutTo(1000))) }, Modifier.fillMaxWidth(), label = { Text("States that finish the step") })
        Text("Separate them with commas. Any other state keeps watching.", style = ltype(LType.Meta), color = p.muted)
    }
}

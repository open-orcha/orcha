package io.openorcha.mobile.domain

import io.openorcha.mobile.data.RepeatGroupViewDto
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowGateDto
import io.openorcha.mobile.data.WorkflowNewQaBody
import io.openorcha.mobile.data.WorkflowNewStepBody
import io.openorcha.mobile.data.WorkflowProofDto
import io.openorcha.mobile.data.WorkflowQaStepDto
import io.openorcha.mobile.data.WorkflowStepKind
import io.openorcha.mobile.data.WorkflowTaskDto
import io.openorcha.mobile.data.WorkflowWatchDto
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Words and rules for the step types of Workflows 2.0, the same as the iPhone's `WorkflowUx+Step.swift`. */
object WorkflowStepUx {
    fun word(kind: WorkflowStepKind): String = when (kind) {
        WorkflowStepKind.Agent -> "Agent"
        WorkflowStepKind.Qa -> "QA"
        WorkflowStepKind.Watch -> "Watch"
        WorkflowStepKind.Person -> "Person"
        WorkflowStepKind.Gate -> "Gate"
    }

    /** What a step of this kind does, in "New workflow". */
    fun about(kind: WorkflowStepKind): String = when (kind) {
        WorkflowStepKind.Agent -> "An agent does a piece of work and posts its proof."
        WorkflowStepKind.Qa -> "Quality checks scenarios on a device or the web."
        WorkflowStepKind.Watch -> "Waits on an outside status: a store review, a build."
        WorkflowStepKind.Person -> "Someone does it or decides, and says so here."
        WorkflowStepKind.Gate -> "You see the proof and say Go or No-go."
    }

    val QA_WORK = listOf("map", "explore", "draft", "check", "triage")
    val PLATFORMS = listOf(null, "ios", "android", "web")
    fun platformWord(key: String?): String = when (key) {
        null -> "Any"
        "ios" -> "iOS"
        "android" -> "Android"
        "web" -> "Web"
        else -> key
    }

    /** Where a step goes that leaves Orcha and cannot be undone, or null. */
    fun outwardLine(t: WorkflowTaskDto): String? =
        t.step?.takeIf { it.irreversible }?.let { s -> s.outward?.let { "Leaves Embodent: $it" } ?: "Leaves Embodent" }

    /** Who answers a person step or a gate, or tells what a watch step waits for. */
    fun answererId(t: WorkflowTaskDto, w: WorkflowDetailDto): String =
        t.step?.personId?.takeIf { t.awaitingLoopDecision == null } ?: w.ownerHumanId

    fun mayAnswer(t: WorkflowTaskDto, w: WorkflowDetailDto, person: String?): Boolean =
        person != null && (person == w.ownerHumanId || person == answererId(t, w))

    /** The step waits for a person now. */
    fun asks(t: WorkflowTaskDto): Boolean {
        if (t.status != "ready" || t.withdrawnAt != null || t.routeState == "not_selected" || t.awaitingLoopDecision != null) return false
        return when (t.kind) {
            WorkflowStepKind.Person, WorkflowStepKind.Gate -> true
            WorkflowStepKind.Watch -> t.watch?.needsOwner != null
            else -> false
        }
    }

    /** The kind that a task shows. In a workflow with only agents' steps the tag would say nothing. */
    fun kindTag(t: WorkflowTaskDto, w: WorkflowDetailDto): WorkflowStepKind? =
        t.kind.takeIf { w.tasks.any { it.kind != WorkflowStepKind.Agent } }

    /** The steps that wait for this person, gates first; when none does, the first one that waits for somebody else. */
    fun asking(w: WorkflowDetailDto, person: String?): List<WorkflowTaskDto> {
        val waiting = w.tasks.filter(::asks)
        val mine = waiting.filter { mayAnswer(it, w, person) }
        return if (mine.isEmpty()) waiting.take(1) else mine.sortedBy { it.kind != WorkflowStepKind.Gate }
    }

    fun askLine(t: WorkflowTaskDto): String =
        if (t.kind == WorkflowStepKind.Gate) "${t.title}: the proof is ready for your decision." else "${t.title} needs you."

    /** An outcome or a state as words. The server's code for a No-go is "no_go". */
    fun sentence(code: String): String =
        if (code == "no_go") "No-go" else code.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /** A step that ran more than one time, or that is not selected now, shows each report under "Rounds". */
    fun showsRounds(t: WorkflowTaskDto): Boolean {
        val n = t.history.orEmpty().size
        return n > 1 || n == 1 && t.routeState == "not_selected"
    }

    /** What a person answered on a gate or a person step that is over: "Go", and the note. */
    fun answerLines(t: WorkflowTaskDto): List<String> {
        if (t.kind != WorkflowStepKind.Gate && t.kind != WorkflowStepKind.Person || asks(t) || showsRounds(t)) return emptyList()
        val last = t.history.orEmpty().lastOrNull()?.takeIf { it.outcome.isNotBlank() } ?: return emptyList()
        return listOfNotNull("Answer: ${sentence(last.outcome)}", last.note?.takeIf { it.isNotBlank() })
    }

    /**
     * Why the sheet of an answer closed by itself (row 491). [t]: the step now, or null when the workflow has it no more.
     * [me]: the person on this phone, who can answer on the web first.
     */
    fun closedLine(t: WorkflowTaskDto?, goUnsent: Boolean, me: String?, nameOf: (String?) -> String?): String {
        val end = if (goUnsent) " Your Go was not sent." else ""
        val answer = t?.reportedOutcome
        if (t?.status != "completed" && answer == null) return "This step does not wait for an answer any more.$end"
        val name = answer?.takeIf { it.outcome.isNotBlank() }?.reporterId?.let { if (it == me) "You" else nameOf(it) } ?: return "This step was already answered.$end"
        return "$name already answered ${sentence(answer.outcome)}.$end"
    }

    fun outcomeWord(name: String): String = when (name) {
        "resubmit" -> "Fix and resubmit"
        "live" -> "It's live"
        "approved" -> "It was approved"
        "rejected" -> "It was rejected"
        "halted" -> "It was halted"
        "released" -> "I released it"
        "valid" -> "It's valid"
        "invalid" -> "It's invalid"
        else -> sentence(name)
    }

    /** 14:05 or 2:05 PM, as the phone is set. */
    fun clock(iso: String, is24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault()): String = runCatching {
        OffsetDateTime.parse(iso).atZoneSameInstant(zone).format(DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a", java.util.Locale.US))
    }.getOrDefault("")

    /** "Waiting 14:02 → In review 14:05": each state one time, in order. */
    fun readings(watch: WorkflowWatchDto, is24Hour: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
        val runs = watch.observations.filterIndexed { i, r -> i == 0 || watch.observations[i - 1].state != r.state }
        if (runs.isEmpty()) return "No reading yet."
        return runs.joinToString(" → ") { r ->
            (if (r.state.isEmpty()) "Not read yet" else sentence(r.state)) + r.at?.let { " " + clock(it, is24Hour, zone) }.orEmpty().trimEnd()
        }
    }

    fun watchProblem(watch: WorkflowWatchDto): String? {
        if (watch.latest?.state != "error") return null
        // The error of a command ends with a line break, and often with a full stop.
        val error = watch.error.orEmpty().trim { it.isWhitespace() || it == '.' }
        return "Couldn't read the status" + (if (error.isEmpty()) "" else ": $error") +
            ". This is the status command failing, not the store; it tries again."
    }

    // ---- the proof that a gate shows ----

    enum class ProofVerdict(val word: String) { Passed("Passed"), Failed("Failed"), Blocked("Blocked"), Waiting("Waiting") }

    /** The step that speaks for a platform: the full regression, or else the first one. */
    private fun lead(p: WorkflowProofDto.Platform): WorkflowProofDto.Step? = p.steps.firstOrNull { it.scope == "full" } ?: p.steps.firstOrNull()

    /** How QA ended on one platform (the web's `platformVerdict`). */
    fun verdict(p: WorkflowProofDto.Platform): ProofVerdict = when {
        !p.checked || p.steps.any { it.status != "completed" } -> ProofVerdict.Waiting
        lead(p)?.outcome in setOf("fail", "fix") || p.totals.failed > 0 -> ProofVerdict.Failed
        p.totals.blocked > 0 -> ProofVerdict.Blocked
        else -> ProofVerdict.Passed
    }

    /** The platforms of a proof. "API" has a place only after a check of it. */
    fun platforms(proof: WorkflowProofDto): List<WorkflowProofDto.Platform> = proof.platforms.filter { it.platform != "api" || it.checked }

    /** "Build QA tested: v2.8 (3) · a1b2c3d4": a Go is for this build. */
    fun buildLine(p: WorkflowProofDto.Platform): String? {
        val step = lead(p) ?: return null
        val b = step.build ?: return null
        val version = listOfNotNull(b.version?.let { "v$it" }, b.build?.let { "($it)" }).joinToString(" ")
        val parts = listOfNotNull(b.type, version, b.commit?.take(8), b.env).filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        return (if (step.buildTested) "Build QA tested: " else "Planned build (QA has not named the one it tested): ") + parts.joinToString(" · ")
    }

    /** "Coverage: 4 validated of 10 wanted (1 shared) · 2 drafts", as the web says it. */
    fun coverageLine(p: WorkflowProofDto.Platform): String? = p.coverage?.let { c ->
        "Coverage: ${c.validated} validated" + (if (c.threshold > 0) " of ${c.threshold} wanted" else "") +
            (if (c.shared > 0) " (${c.shared} shared)" else "") +
            (if (c.draft > 0) " · ${c.draft} ${if (c.draft == 1) "draft" else "drafts"}" else "")
    }

    /** The screenshots of the checks: at most 16, as on the web. */
    fun frames(proof: WorkflowProofDto): List<WorkflowProofDto.Frame> =
        platforms(proof).flatMap { p -> p.steps.flatMap { it.frames } }.filter { it.id.isNotEmpty() }.take(16)

    fun qaLine(qa: WorkflowQaStepDto): String =
        listOfNotNull("QA ${qa.kind}", qa.platform?.let(::platformWord), qa.device, qa.focus).filter { it.isNotBlank() }.joinToString(" · ")

    /** The steps that a Go lets run: down the line until the next gate, which asks again. */
    fun released(gate: WorkflowTaskDto, all: List<WorkflowTaskDto>): List<WorkflowTaskDto> {
        val seen = mutableSetOf(gate.id)
        var edge = setOf(gate.id)
        val out = mutableListOf<WorkflowTaskDto>()
        while (edge.isNotEmpty()) {
            val next = all.filter { it.id !in seen && it.dependsOn.any(edge::contains) }
            seen += next.map { it.id }
            val ahead = next.filter { it.kind != WorkflowStepKind.Gate }
            out += ahead.filter { it.routeState != "not_selected" }
            edge = ahead.map { it.id }.toSet()
        }
        return out
    }

    // ---- the answer of a person ----

    data class Choice(val id: String, val title: String)

    /** The steps of the gate's loop, which it can send the work back to. */
    fun backTo(t: WorkflowTaskDto, w: WorkflowDetailDto): List<WorkflowTaskDto> {
        val loop: RepeatGroupViewDto = w.repeatGroups.firstOrNull { it.reviewTask == t.id } ?: return emptyList()
        return loop.memberTasks.filter { it != t.id }.mapNotNull { id -> w.tasks.firstOrNull { it.id == id } }
    }

    fun choices(t: WorkflowTaskDto, w: WorkflowDetailDto): List<Choice> = when (t.kind) {
        WorkflowStepKind.Gate -> {
            val allowed = (t.step?.gate ?: WorkflowGateDto()).choices
            listOf(Choice("go", "Go"), Choice("no_go", "No-go"), Choice("send_back", "Send back"))
                .filter { it.id in allowed && (it.id != "send_back" || backTo(t, w).isNotEmpty()) }
        }
        WorkflowStepKind.Watch -> t.watch?.outcomes.orEmpty().filter { stateFor(t, it) != null }.map { Choice(it, outcomeWord(it)) }
        else -> if (t.outcomes.isEmpty()) listOf(Choice("", "Done")) else t.outcomes.map { Choice(it.name, sentence(it.name)) }
    }

    /** A state of the outside world that leads to this outcome. */
    fun stateFor(t: WorkflowTaskDto, outcome: String): String? =
        t.step?.watch?.stateMap.orEmpty().filterValues { it == outcome }.keys.minOrNull()

    fun needsReason(t: WorkflowTaskDto, choice: String?): Boolean =
        t.kind == WorkflowStepKind.Gate && choice != null && choice in (t.step?.gate ?: WorkflowGateDto()).requireReason

    private fun ships(t: WorkflowTaskDto, w: WorkflowDetailDto) = released(t, w.tasks).filter { it.step?.irreversible == true }

    /** "App Store, Google Play": where the work goes after Go, or null. */
    fun destination(t: WorkflowTaskDto, w: WorkflowDetailDto): String? =
        ships(t, w).mapNotNull { it.step?.outward }.distinct().joinToString(", ").ifEmpty { null }

    fun answerTitle(t: WorkflowTaskDto, w: WorkflowDetailDto): String = when (t.kind) {
        WorkflowStepKind.Gate -> "${t.title}: " + if (choices(t, w).any { it.id == "send_back" }) "Go, No-go or Send back" else "Go or No-go"
        WorkflowStepKind.Watch -> "${t.title}: only you can confirm this"
        else -> t.title
    }

    /** Why a Go was not sent: [now] is not the proof [seen] any more. The code also covers steps that the sheet does not show. */
    fun goStopped(seen: WorkflowProofDto, now: WorkflowProofDto): String? = when {
        seen.digest == now.digest -> null
        seen.copy(digest = "") == now.copy(digest = "") -> "Another step of this workflow moved on. The proof here is the same. Choose again."
        else -> "The proof changed after you opened it. Read it again, then choose."
    }

    fun answerAbout(t: WorkflowTaskDto, dryRun: Boolean = false): String = when (t.kind) {
        WorkflowStepKind.Gate -> (if (dryRun) "Dry run: the QA counts are canned; coverage is this project's real Quality data. " else "") + "Nothing reaches a store or production before you say Go here."
        WorkflowStepKind.Watch -> t.watch?.needsOwner.orEmpty()
        else -> t.definitionOfDone
    }

    fun confirmLabel(t: WorkflowTaskDto, w: WorkflowDetailDto, choice: String?): String = when {
        t.kind != WorkflowStepKind.Gate -> choices(t, w).firstOrNull { it.id == choice }?.title ?: "Save"
        choice == "no_go" -> "Say No-go"
        choice == "send_back" -> "Send back"
        choice == "go" -> "Go"
        else -> "Save"
    }

    /** Why the answer is not complete, or null. */
    fun answerProblem(t: WorkflowTaskDto, w: WorkflowDetailDto, person: String?, choice: String?, reason: String, proof: WorkflowProofDto?, proofFailed: Boolean): String? = when {
        !mayAnswer(t, w, person) -> "This step belongs to someone else."
        choices(t, w).none { it.id == choice } -> "Choose an answer."
        needsReason(t, choice) && reason.isBlank() -> "Say why, so the team knows what to change."
        t.kind == WorkflowStepKind.Gate && choice == "go" && proof == null ->
            if (proofFailed) "Read the proof before you say Go." else "Assembling the proof…"
        else -> null
    }

    fun answerNotice(t: WorkflowTaskDto, w: WorkflowDetailDto, choice: String?, target: WorkflowTaskDto?): String = when {
        t.kind != WorkflowStepKind.Gate -> "${t.title}: ${confirmLabel(t, w, choice)}."
        choice == "go" -> ships(t, w).let { s -> "Go. ${s.joinToString(", ") { it.title }.ifEmpty { "The next steps" }} ${if (s.size == 1) "runs" else "run"} now." }
        choice == "no_go" -> "No-go. The release stops here; nothing reaches a store."
        else -> "Sent back to ${target?.title ?: "the earlier step"}."
    }

    // ---- the type of a step that a person writes: "New workflow" and "Add new tasks" ----

    data class StepType(
        val kind: WorkflowStepKind = WorkflowStepKind.Agent,
        val qaWork: String = "check",
        /** A QA step: "ios", "android" or "web"; null: any. */
        val platform: String? = null,
        /** A watch step: a command or a web address that answers with the status. */
        val source: String = "",
        /** The states that end a watch step, with commas. */
        val doneStates: String = "done, live",
    ) {
        val states: List<String> get() = doneStates.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        /** A watch step says where to look, and what ends it. */
        val isComplete: Boolean get() = kind != WorkflowStepKind.Watch || source.isNotBlank() && states.isNotEmpty()

        /** The outcomes, and where each one leads at first (the web's "Add a step"). An agent's step has none. */
        val outcomes: List<Outcome>
            get() = when {
                kind == WorkflowStepKind.Agent -> emptyList()
                kind == WorkflowStepKind.Gate -> listOf(Outcome("go", "success", "next"), Outcome("no_go", "failure", "stop"))
                kind != WorkflowStepKind.Qa -> listOf(Outcome("done", "success", "next"))
                // The server's own outcomes of a triage.
                qaWork == "triage" -> listOf(Outcome("fix", null, "ask_owner"), Outcome("clear", null, "next"), Outcome("needs_person", null, "ask_owner"))
                else -> listOf(Outcome("pass", "success", "next"), Outcome("fail", "failure", "ask_owner"))
            }

        /** "Done when" of a step that the person left empty. */
        val doneWhen: String?
            get() = when (kind) {
                WorkflowStepKind.Agent -> null
                WorkflowStepKind.Gate -> "You chose Go or No-go."
                WorkflowStepKind.Person -> "You did it and said so."
                WorkflowStepKind.Watch -> "The status says done."
                WorkflowStepKind.Qa -> "Its proof is posted."
            }

        fun spec(): WorkflowNewStepBody? = when (kind) {
            WorkflowStepKind.Agent -> null
            WorkflowStepKind.Person, WorkflowStepKind.Qa -> WorkflowNewStepBody(kind.key)
            WorkflowStepKind.Gate -> WorkflowNewStepBody(kind.key, gate = WorkflowNewStepBody.Gate())
            WorkflowStepKind.Watch -> {
                val where = source.trim()
                val address = where.startsWith("http://", ignoreCase = true) || where.startsWith("https://", ignoreCase = true)
                WorkflowNewStepBody(
                    kind.key,
                    watch = WorkflowNewStepBody.Watch(
                        WorkflowNewStepBody.Adapter(command = where.takeIf { !address }, http = where.takeIf { address }),
                        states.associateWith { "done" },
                    ),
                )
            }
        }

        fun qa(focus: String): WorkflowNewQaBody? =
            if (kind == WorkflowStepKind.Qa) WorkflowNewQaBody(qaWork, platform, focus) else null
    }

    data class Outcome(val name: String, val kind: String?, val to: String)
}

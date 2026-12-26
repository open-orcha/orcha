package io.openorcha.mobile.domain

import io.openorcha.mobile.data.EvidenceBasisDto
import io.openorcha.mobile.data.ImportTaskImpactDto
import io.openorcha.mobile.data.RepeatGroupViewDto
import io.openorcha.mobile.data.StepRouteDto
import io.openorcha.mobile.data.WorkflowAvailableActionDto
import io.openorcha.mobile.data.WorkflowBlockerDto
import io.openorcha.mobile.data.WorkflowCapabilityDto
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowImportAcceptanceBody
import io.openorcha.mobile.data.WorkflowPreviewDto
import io.openorcha.mobile.data.WorkflowTaskDto

/**
 * Pure Workflows rules for the phone (design #373), ported from the web's
 * `workflowApi.ts` / `WorkflowListView.tsx` / `WorkflowHeader.tsx` / `WorkflowLoopDecision.tsx`
 * so both surfaces word things the same way. Status words come from the server
 * (`display_state.label`, this `workflowLabel`); reasons from `available_actions[].reason`.
 */
object WorkflowLogic {

    /** The strip of the steps that wait for this person. */
    fun inputTitle(count: Int): String = if (count == 1) "1 needs your input" else "$count need your input"

    /** W01 filter chips. The server receives status=active|paused|completed|cancelled; the finer chips filter loaded pages. */
    enum class Filter(val key: String, val label: String) {
        Open("open", "Open"),
        Preparing("preparing", "Preparing"),
        Active("active", "Active"),
        Paused("paused", "Paused"),
        Ready("ready", "Ready to finish"),
        Completed("completed", "Completed"),
        Cancelled("cancelled", "Cancelled"),
        All("all", "All");

        val serverStatus: String?
            get() = when (this) {
                Preparing, Active, Ready -> "active"
                Paused -> "paused"
                Completed -> "completed"
                Cancelled -> "cancelled"
                Open, All -> null
            }

        fun matches(w: WorkflowDetailDto): Boolean = when {
            w.hidden -> false
            this == Open -> w.status == "active" || w.status == "paused"
            this == Preparing -> w.status == "active" && !w.launchEnabled
            this == Ready -> w.status == "active" && w.completion.canFinish
            this == Active -> w.status == "active" && w.launchEnabled
            this == All -> true
            else -> w.status == key
        }
    }

    fun counts(loaded: List<WorkflowDetailDto>): Map<Filter, Int> =
        Filter.entries.associateWith { f -> loaded.count { f.matches(it) } }

    /** Search + owner filter over loaded pages (web parity: title and goal, case-insensitive). */
    fun visible(loaded: List<WorkflowDetailDto>, filter: Filter, query: String, ownerId: String?): List<WorkflowDetailDto> {
        val q = query.trim().lowercase()
        return loaded.filter { w ->
            filter.matches(w) &&
                (ownerId == null || w.ownerHumanId == ownerId) &&
                (q.isEmpty() || w.title.lowercase().contains(q) || w.goal.lowercase().contains(q))
        }
    }

    fun workflowLabel(w: WorkflowDetailDto): String = when {
        w.status == "active" && !w.launchEnabled -> "Preparing"
        w.status == "active" && w.completion.canFinish -> "Ready to finish"
        else -> when (w.status) {
            "active" -> "Active"
            "paused" -> "Paused"
            "completed" -> "Completed"
            "cancelled" -> "Cancelled"
            else -> w.status.replaceFirstChar { it.uppercase() }
        }
    }

    /** Glyph status for the shared `LStatusGlyph` (the web `workflowStatusIcon`). */
    fun glyphStatus(w: WorkflowDetailDto): String = when (workflowLabel(w)) {
        "Preparing" -> "pending"
        "Ready to finish" -> "needs_verification"
        "Active" -> "in_progress"
        else -> w.status
    }

    /** Group order for the All filter's sticky headers. */
    val GROUP_ORDER = listOf("Preparing", "Active", "Ready to finish", "Paused", "Completed", "Cancelled")

    fun grouped(list: List<WorkflowDetailDto>): List<Pair<String, List<WorkflowDetailDto>>> =
        list.groupBy { workflowLabel(it) }
            .toList()
            .sortedBy { (label, _) -> GROUP_ORDER.indexOf(label).let { if (it < 0) GROUP_ORDER.size else it } }

    fun modeLabel(mode: String): String = if (mode == "parallel") "Parallel" else "Serial"

    /** The running repeat group's "Round N of M", or null. */
    fun runningRound(w: WorkflowDetailDto): String? =
        w.repeatGroups.firstOrNull { it.state == "running" && it.currentRound > 0 }
            ?.let { "Round ${it.currentRound} of ${it.maxRounds}" }

    /** The owner-decision chip for a card (W01): the first waiting task's case in words. */
    fun decisionChip(w: WorkflowDetailDto): String? = when (w.tasks.firstNotNullOfOrNull { decisionWait(w, it) }) {
        "limit_reached" -> "Limit reached"
        "stalled" -> "Stalled"
        null -> null
        else -> "Needs your decision"
    }

    fun needsDecision(w: WorkflowDetailDto): Boolean = w.tasks.any { decisionWait(w, it) != null }

    /**
     * What the task waits for from the owner, or null. A completed or cancelled workflow takes no
     * decision any more, but the server keeps the wait of its tasks (row 428).
     */
    fun decisionWait(w: WorkflowDetailDto, t: WorkflowTaskDto): String? =
        t.awaitingLoopDecision.takeIf { w.status !in setOf("completed", "cancelled") }

    // ---- capability and action reasons (web `workflowWriteReason` / `availableActionReason`) ----

    fun writeReason(capability: WorkflowCapabilityDto?, hasHuman: Boolean): String? {
        if (capability == null) return "Checking access to workflow changes…"
        if (!capability.workflowHumanWrite) {
            return when (capability.reason) {
                "integration_required" -> "Workflow changes are not available on this server yet. You can continue reading."
                "local_workflow_writes_unavailable" -> "Workflow changes are unavailable on this older server. Update Embodent and try again."
                "verified_sign_in_required" -> "Sign in as a current human member of this project to change workflows on this hosted server."
                "human_required" -> "Choose a current human member of this project to change workflows."
                "workflow_owner_required" -> "Only this workflow’s owner can make these changes."
                else -> "You do not have permission to change workflows on this connection."
            }
        }
        return if (hasHuman) null else "Choose a current human member of this project to change workflows."
    }

    val ACTION_MESSAGES: Map<String, String> = mapOf(
        "integration_required" to "This action is not available on this server yet.",
        "approval_integration_required" to "Task approval is not available on this server yet.",
        "human_required" to "Choose a current human member of this project for this action.",
        "verified_sign_in_required" to "Sign in as a current human member of this project for this hosted action.",
        "verified_member_required" to "A current non-viewer project membership is required.",
        "workflow_owner_required" to "Only this workflow’s owner can make this change.",
        "human_reviewer_required" to "A current human reviewer is required.",
        "workflow_participation_required" to "Only this workflow’s owner or a participating agent can do this.",
        "completion_not_authorized" to "You do not have permission to accept this task result.",
        "workflow_not_active" to "The workflow must be active before this action is available.",
        "project_not_active" to "The project is not active.",
        "workflow_completed" to "Completed workflows are read-only.",
        "workflow_terminal" to "This workflow has ended. Only permitted recovery actions remain available.",
        "workflow_not_started" to "Start the workflow before adding work as a participant.",
        "prepared_selection_required" to "Prepare at least one task first: open a draft task and choose Prepare, then Start can release it.",
        "already_started" to "This workflow has already started.",
        "workflow_not_paused" to "The workflow is not paused.",
        "reservation_live" to "The current worker or review turn must end first.",
        "task_not_prepared" to "Prepare this task before releasing it.",
        "no_hold" to "This task has no hold you can release.",
        "hold_owner_required" to "Only the person who set this hold or the workflow owner may release it.",
        "hold_exists" to "This task is already held by another person.",
        "task_already_started" to "This task has already started.",
        "task_terminal" to "This task has ended.",
        "task_not_waiting" to "This task is not waiting. Stop its worker or wait for the current attempt.",
        "task_withdrawn" to "This task was withdrawn from scope.",
        "task_has_dependents" to "Resolve this task’s remaining dependents first.",
        "last_required_task" to "The last required task cannot be withdrawn.",
        "task_history_present" to "A task with work or review history cannot be moved.",
        "no_running_worker" to "There is no running worker to stop.",
        "stop_already_requested" to "A stop has already been requested. Use Send stop again if needed.",
        "stop_not_pending" to "There is no pending stop request.",
        "already_released" to "This worker has already been released.",
        "release_not_yet_available" to "Wait until the server confirms that lost-worker release is available.",
        "owner_decision_required" to "This task is waiting for its owner’s decision.",
        "owner_evidence_pending" to "Review or withdraw the pending outside result first.",
        "evidence_not_pending" to "There is no pending outside result to withdraw.",
        "outside_result_not_allowed" to "An outside result cannot be submitted in this task’s current state.",
        "missing_evidence_required" to "Only missing evidence can be replaced here.",
        "worker_live" to "Wait for the worker to finish before replacing evidence.",
        "not_awaiting_review" to "This task is not awaiting acceptance.",
        "evidence_version_stale" to "The saved evidence changed. Refresh and review it again.",
        "evidence_not_saved" to "Wait for evidence to finish saving before accepting.",
        "evidence_missing" to "Add or restore the missing evidence before accepting.",
        "review_loop_unavailable" to "There are no open review findings to resolve.",
        "withdrawal_not_allowed" to "This task cannot be withdrawn in its current state.",
        "task_limit" to "The workflow’s task limit has been reached.",
    )

    const val GENERIC_UNAVAILABLE = "This action is not available in the current state. Refresh to check for changes."

    /** Per-action decisions are authoritative; null = enabled. */
    fun availableActionReason(
        capability: WorkflowCapabilityDto,
        actions: List<WorkflowAvailableActionDto>,
        action: String,
        hasHuman: Boolean,
    ): String? {
        if (!hasHuman) return "Choose a current human member of this project to make this change."
        if (capability.reason == "integration_required" || capability.reason == "local_workflow_writes_unavailable") {
            return writeReason(capability, hasHuman)
        }
        val available = actions.firstOrNull { it.action == action }
        if (available?.enabled == true) return null
        return ACTION_MESSAGES[available?.reason.orEmpty()] ?: GENERIC_UNAVAILABLE
    }

    fun actionReason(w: WorkflowDetailDto, action: String, hasHuman: Boolean): String? {
        if (w.hidden && action != "restore") return "Restore this hidden workflow before making changes."
        return availableActionReason(w.capability, w.availableActions, action, hasHuman)
    }

    fun taskActionReason(w: WorkflowDetailDto, t: WorkflowTaskDto, action: String, hasHuman: Boolean): String? {
        if (w.hidden) return "Restore this hidden workflow before making changes."
        return availableActionReason(w.capability, t.availableActions, action, hasHuman)
    }

    fun objectiveActionReason(w: WorkflowDetailDto, objectiveId: String, action: String, hasHuman: Boolean): String? {
        if (w.hidden) return "Restore this hidden workflow before making changes."
        return availableActionReason(w.capability, w.objectives.firstOrNull { it.id == objectiveId }?.availableActions.orEmpty(), action, hasHuman)
    }

    /** W22 mode change rule (web WorkflowSettings): a started workflow changes how work runs only while paused. */
    fun modeChangeReason(latest: WorkflowDetailDto, mode: String): String? =
        if (latest.launchEnabled && latest.status != "paused" && latest.executionMode != mode) {
            "Pause the workflow and wait for current turns before changing how work runs."
        } else null

    /** Move: the destination, read again by the check, must still take tasks. */
    fun destinationReason(to: WorkflowDetailDto?, asked: String, hasHuman: Boolean): String? =
        if (to?.id == asked && to.status == "active" && actionReason(to, "import", hasHuman) == null) null
        else "The destination is no longer available for these tasks. Choose another active workflow."

    /** W22 field rule (web WorkflowSettings); turn allowance only on loop-capable (semantics v2) workflows. */
    fun settingsInvalid(w: WorkflowDetailDto, title: String, goal: String, reason: String, limits: List<String>, turns: String): String? {
        val loops = w.semanticsVersion == 2
        return when {
            title.isBlank() || goal.isBlank() || reason.isBlank() -> "Give the workflow a name, goal and reason for the change."
            !(limits + if (loops) listOf(turns) else emptyList()).all { it.toIntOrNull()?.let { n -> n > 0 } == true } ->
                "Enter positive whole-number limits."
            loops && (turns.toIntOrNull() ?: 0) > 1000 -> "The agent-turn allowance can be at most 1000."
            else -> null
        }
    }

    // ---- W03 header: primary action + overflow in the web's fixed order ----

    enum class MenuAction(val key: String, val label: String, val danger: Boolean = false) {
        Start("start", "Review start"),
        Pause("pause", "Pause workflow"),
        Resume("resume", "Resume workflow"),
        AddTasks("add_tasks", "Add new tasks…"),
        Import("import", "Add existing tasks…"),
        Move("move", "Move or remove tasks…"),
        ReviewRound("review_round", "Record review outcome…"),
        Settings("settings", "Workflow settings…"),
        TransferOwner("transfer_owner", "Transfer ownership…"),
        Hide("hide", "Hide workflow…"),
        Cancel("cancel", "Cancel workflow…", danger = true),
        Finish("finish", "Finish checklist"),
    }

    /** null entries are separators. */
    val MENU_ORDER: List<MenuAction?> = listOf(
        MenuAction.Start, MenuAction.Pause, MenuAction.Resume, null,
        MenuAction.AddTasks, MenuAction.Import, MenuAction.Move, MenuAction.ReviewRound, null,
        MenuAction.Settings, MenuAction.TransferOwner, null,
        MenuAction.Hide, MenuAction.Cancel,
    )

    fun menuReason(w: WorkflowDetailDto, action: MenuAction, hasHuman: Boolean): String? = when (action) {
        // The sheet has the settings and the objectives: a right for one of them opens it. The new owner has its own sheet.
        MenuAction.Settings ->
            if (w.objectives.any { objectiveActionReason(w, it.id, "edit_objective", hasHuman) == null }) null
            else actionReason(w, "patch", hasHuman)
        MenuAction.Finish -> null
        MenuAction.Hide -> {
            val key = if (w.hidden) "restore" else "hide"
            if (w.availableActions.any { it.action == key }) actionReason(w, key, hasHuman)
            else "Hiding workflows is not available on this server."
        }
        else -> actionReason(w, action.key, hasHuman)
    }

    /** The single primary button: the first enabled of start → resume → finish, else finish. */
    fun primaryAction(w: WorkflowDetailDto, hasHuman: Boolean): MenuAction =
        listOf(MenuAction.Start, MenuAction.Resume).firstOrNull { actionReason(w, it.key, hasHuman) == null }
            ?: MenuAction.Finish

    /** Overflow = every menu action except the one shown as the primary button. */
    fun overflow(w: WorkflowDetailDto, hasHuman: Boolean): List<MenuAction?> {
        val primary = primaryAction(w, hasHuman)
        return MENU_ORDER.filter { it != primary }.let { trimSeparators(it) }
    }

    private fun trimSeparators(items: List<MenuAction?>): List<MenuAction?> {
        val out = mutableListOf<MenuAction?>()
        for (item in items) if (item != null || (out.isNotEmpty() && out.last() != null)) out += item
        while (out.isNotEmpty() && out.last() == null) out.removeAt(out.lastIndex)
        return out
    }

    // ---- W06 task actions ----

    enum class TaskAction(val key: String, val label: String, val route: String, val group: Int) {
        Prepare("prepare", "Prepare task", "prepare", PRIMARY),
        Retry("retry", "Retry task", "retry", PRIMARY),
        Release("release", "Release holds", "release", PRIMARY),
        Hold("hold", "Put on hold", "hold", MORE),
        Stop("stop", "Stop this task", "stop", DANGER),
        ReissueStop("reissue_stop", "Send stop again", "reissue-stop", MORE),
        ReleaseLostWorker("release_lost_worker", "Release lost worker", "release-lost-worker", DANGER),
        Withdraw("withdraw", "Withdraw from scope", "withdraw-from-scope", DANGER),
        Dependencies("dependencies", "Edit prerequisites", "dependencies", MORE),
        SubmitOutsideResult("submit_outside_result", "Submit outside result", "external-result", MORE),
        WithdrawEvidence("withdraw_evidence", "Withdraw outside result", "external-result/withdraw", DANGER),
        AddEvidence("add_evidence", "Replace missing evidence", "evidence", MORE);

        companion object {
            fun of(key: String): TaskAction? = entries.firstOrNull { it.key == key }
        }
    }

    const val PRIMARY = 0
    const val DANGER = 1
    const val MORE = 2

    /** "Retry task" reads "Let worker start" after an outside result was withdrawn (web parity). */
    fun taskActionLabel(t: WorkflowTaskDto, a: TaskAction): String =
        if (a == TaskAction.Retry && t.awaitingOwnerDecision == "evidence_withdrawn") "Let worker start" else a.label

    /** Enabled and disabled task actions, each with its reason (W06 "Not available now"). */
    data class TaskActionRow(val action: TaskAction, val reason: String?)

    fun taskActions(w: WorkflowDetailDto, t: WorkflowTaskDto, hasHuman: Boolean): List<TaskActionRow> =
        t.availableActions.mapNotNull { a -> TaskAction.of(a.action) }
            .distinct()
            .map { TaskActionRow(it, taskActionReason(w, t, it.key, hasHuman)) }

    /** The server refuses an outcome in a workflow of the older version, also when a step has some. */
    fun usesOutcomes(w: WorkflowDetailDto, t: WorkflowTaskDto): Boolean = w.semanticsVersion >= 2 && t.outcomes.isNotEmpty()

    /**
     * A person can report the outcome of finished work that waits for a review (row 419). The server has no
     * action for this in its list; `reject` has the same conditions. An outcome whose next step started
     * stays: the server refuses another one.
     */
    fun canReport(w: WorkflowDetailDto, t: WorkflowTaskDto): Boolean = usesOutcomes(w, t) && t.reportedOutcome?.applied != true &&
        t.availableActions.any { it.enabled && it.action in setOf("report_outcome", "reject") }

    /** While the person can report an outcome and none is reported, the result cannot be accepted (row 427, same rule as the web). */
    fun acceptNeedsOutcome(w: WorkflowDetailDto, t: WorkflowTaskDto): Boolean = canReport(w, t) && t.reportedOutcome == null

    /** Who reported which outcome; the second sentence is for a person who can report another one. */
    fun reportedLine(r: io.openorcha.mobile.data.ReportedOutcomeDto, canChange: Boolean): String =
        (if (r.reporterKind == "human") "A person" else "The step") + " reported “${WorkflowStepUx.sentence(r.outcome)}”." +
            if (canChange) " Change it here if the result says otherwise." else ""

    /** "Resolve findings" on the card of a round: null = not offered; else the reason why it is off, or empty (row 420). */
    fun resolveFindings(w: WorkflowDetailDto, r: io.openorcha.mobile.data.ReviewHistoryDto, hasHuman: Boolean): String? {
        if (r.outcome != "changes_requested" || r.resolvedByOwner != null) return null
        val review = w.tasks.firstOrNull { it.id == r.reviewTaskId } ?: return null
        if (review.availableActions.none { it.action == "resolve_loop" }) return null
        return taskActionReason(w, review, "resolve_loop", hasHuman).orEmpty()
    }

    /**
     * Result review (W09) is offered only when the server lists an enabled review action for this
     * viewer (design L100: enabled available_actions only); never the legacy verify.
     */
    fun canReviewResult(t: WorkflowTaskDto): Boolean =
        t.availableActions.any { it.enabled && it.action in REVIEW_ACTIONS }

    private val REVIEW_ACTIONS = setOf("accept", "reject", "report_outcome")

    // ---- W04 repeat-group bracket ----

    sealed interface TaskRowGroup {
        data class Single(val task: WorkflowTaskDto) : TaskRowGroup
        data class Loop(val group: RepeatGroupViewDto, val tasks: List<WorkflowTaskDto>) : TaskRowGroup
    }

    /**
     * Wraps CONSECUTIVE member rows of one repeat group in a bracket. A "Not selected" row
     * (route_state) sits outside the bracket even when it belongs to the group.
     */
    fun groupRows(tasks: List<WorkflowTaskDto>, groups: List<RepeatGroupViewDto>): List<TaskRowGroup> {
        val groupOf = mutableMapOf<String, RepeatGroupViewDto>()
        for (g in groups) for (id in g.memberTasks + g.reviewTask) groupOf.putIfAbsent(id, g)
        val out = mutableListOf<TaskRowGroup>()
        for (t in tasks) {
            val g = (t.repeatGroupId?.let { id -> groups.firstOrNull { it.id == id } } ?: groupOf[t.id])
                ?.takeIf { t.routeState != "not_selected" }
            val last = out.lastOrNull()
            if (g == null) {
                out += TaskRowGroup.Single(t)
            } else if (last is TaskRowGroup.Loop && last.group.id == g.id) {
                out[out.lastIndex] = last.copy(tasks = last.tasks + t)
            } else {
                out += TaskRowGroup.Loop(g, listOf(t))
            }
        }
        return out
    }

    /** "Round 2 of 5 · exits when Review reports Passed · then asks Kedar" (design §1 principle 3). */
    fun loopSentence(g: RepeatGroupViewDto, reviewTitle: String?, escalationName: String?): String = buildList {
        add(if (g.currentRound > 0) "Round ${g.currentRound} of ${g.maxRounds}" else "Up to ${g.maxRounds} rounds")
        add("exits when ${reviewTitle ?: "the review"} reports ${WorkflowStepUx.sentence(g.exitOutcome)}")
        add("then asks ${escalationName ?: "the owner"}")
    }.joinToString(" · ")

    /** Round dots: done, current, remaining. */
    enum class Dot { Done, Current, Remaining }

    fun roundDots(g: RepeatGroupViewDto): List<Dot> = (1..g.maxRounds.coerceIn(1, 20)).map {
        when {
            it < g.currentRound -> Dot.Done
            it == g.currentRound -> Dot.Current
            else -> Dot.Remaining
        }
    }

    // ---- W05 route sentences ----

    fun routeSentence(r: StepRouteDto, titleOf: (String?) -> String?): String {
        val outcome = WorkflowStepUx.sentence(r.outcome)
        return when (r.destination) {
            "next" -> "$outcome → next step"
            "step" -> "$outcome → ${titleOf(r.destinationTask) ?: "a step"}"
            "return" -> "$outcome ↺ ${titleOf(r.destinationTask) ?: "an earlier step"} (round)"
            "ask_owner" -> "$outcome → ask the owner"
            "exit_group" -> "$outcome → leave the repeat group"
            "stop" -> "$outcome → end of route"
            else -> "$outcome → ${r.destination}"
        }
    }

    /** What holds the task, as on the web: a finished task has nothing, and two codes are only notes (row 498). */
    fun heldBy(t: WorkflowTaskDto): List<WorkflowBlockerDto> =
        if (t.status == "completed" || t.status == "cancelled") emptyList()
        else t.blockers.filter { it.code != "task_not_waiting" && it.code != "reservation_live" }

    /** The first blocker that says more than the state label, as on the web (row 485). */
    fun rowBlocker(t: WorkflowTaskDto): String? {
        fun bare(s: String) = s.trim().removeSuffix(".")
        return heldBy(t).map { bare(it.message) }
            .firstOrNull { it.isNotEmpty() && !it.equals(bare(t.displayState.label), ignoreCase = true) }
    }

    fun dependsLine(t: WorkflowTaskDto, all: List<WorkflowTaskDto>): String {
        val title = { id: String -> all.firstOrNull { it.id == id }?.title ?: "an earlier task" }
        val needs = t.dependsOn.map(title)
        val neededBy = all.filter { t.id in it.dependsOn }.map { it.title }
        return listOfNotNull(
            needs.takeIf { it.isNotEmpty() }?.let { "Depends on ${it.joinToString(", ")}" },
            neededBy.takeIf { it.isNotEmpty() }?.let { "Needed by ${it.joinToString(", ")}" },
        ).joinToString(" · ").ifEmpty { "No prerequisites" }
    }

    // ---- W12 prerequisite picker ----

    const val MAX_PREREQUISITES = 3

    /** Why [candidate] cannot be a prerequisite of [task], or null. */
    fun dependencyReason(task: WorkflowTaskDto, candidate: WorkflowTaskDto, all: List<WorkflowTaskDto>, chosen: List<String>): String? = when {
        candidate.id == task.id -> "A task cannot depend on itself."
        candidate.withdrawnAt != null -> "Withdrawn tasks cannot be prerequisites."
        dependsTransitively(candidate.id, task.id, all, chosen.toSet() - candidate.id, task.id) -> "This would create a cycle."
        candidate.id !in chosen && chosen.size >= MAX_PREREQUISITES -> "At most $MAX_PREREQUISITES prerequisites."
        else -> null
    }

    /** True when [from] already (transitively) depends on [target], using [overrideFor]'s pending choice. */
    private fun dependsTransitively(
        from: String,
        target: String,
        all: List<WorkflowTaskDto>,
        pending: Set<String>,
        overrideFor: String,
    ): Boolean {
        val deps = { id: String -> if (id == overrideFor) pending.toList() else all.firstOrNull { it.id == id }?.dependsOn.orEmpty() }
        val seen = mutableSetOf<String>()
        val stack = ArrayDeque(listOf(from))
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (id == target) return true
            if (seen.add(id)) deps(id).forEach { stack.addLast(it) }
        }
        return false
    }

    // ---- W20 owner decisions (web `WorkflowLoopDecision`) ----

    val DECISION_OPTIONS: Map<String, List<String>> = mapOf(
        "limit_reached" to listOf("raise_limit", "reassign_continue", "accept_override", "stop"),
        "stalled" to listOf("resume_stalled", "reassign_continue", "accept_override", "stop"),
        "missing_outcome" to listOf("pick_outcome", "stop"),
        "ask_owner" to listOf("pick_outcome", "stop"),
    )

    val DECISION_HEADINGS: Map<String, String> = mapOf(
        "limit_reached" to "The loop reached its round limit",
        "stalled" to "The loop stalled: the same findings came back on unchanged work",
        "missing_outcome" to "This step was accepted without an outcome",
        "ask_owner" to "This step's rule asks you what happens next",
    )

    val DECISION_TITLES: Map<String, String> = mapOf(
        "limit_reached" to "The loop reached its limit. What should happen?",
        "stalled" to "The loop stopped making progress. What should happen?",
        "missing_outcome" to "This step finished without an outcome. What should happen?",
        "ask_owner" to "This step asks you what happens next",
    )

    fun plural(n: Int, one: String, many: String = "${one}s") = "$n ${if (n == 1) one else many}"

    /** The owner bar text (W03), or null when nothing waits on the owner. */
    fun ownerBar(w: WorkflowDetailDto): Pair<WorkflowTaskDto, String>? {
        val task = w.tasks.firstOrNull { decisionWait(w, it) != null } ?: return null
        val group = w.repeatGroups.firstOrNull { it.id == task.repeatGroupId }
        val reported = task.reportedOutcome?.outcome
        val text = when (task.awaitingLoopDecision) {
            "limit_reached" -> group?.let {
                "“${it.name}” used all ${it.maxRounds} rounds" +
                    (reported?.let { r -> " and the last review reported “$r”" } ?: "") +
                    ". No round ${it.maxRounds + 1} was started. Nothing is lost: every round’s work and review is kept."
            } ?: (DECISION_HEADINGS.getValue("limit_reached") + ".")
            "stalled" -> group?.let {
                "“${it.name}” is paused: round ${it.currentRound} brought back the same findings on unchanged work, so another round would likely repeat them."
            } ?: (DECISION_HEADINGS.getValue("stalled") + ".")
            "missing_outcome" -> "${task.title} was accepted without an outcome, so Embodent did not guess what comes next."
            else -> "${task.title} reported${reported?.let { " “$it”" } ?: " an outcome"}, and its rule asks you what happens next."
        }
        return task to text
    }

    /** Outcomes a decision may pick: the server refuses any whose own rule asks the owner again. */
    fun pickableOutcomes(t: WorkflowTaskDto): List<String> = t.outcomes.map { it.name }.filter { name ->
        t.routes.firstOrNull { it.outcome.equals(name, ignoreCase = true) }?.destination != "ask_owner"
    }

    /** The most rounds of a loop (`new_max_rounds` of the server). */
    const val MOST_ROUNDS = 20

    /** Why the server cannot take this choice, or null: another round is more than a loop can have (row 430). */
    fun decisionOff(kind: String?, group: RepeatGroupViewDto?): String? =
        if (kind in setOf("raise_limit", "reassign_continue", "resume_stalled") && (group?.currentRound ?: 0) >= MOST_ROUNDS) {
            "This loop used all $MOST_ROUNDS rounds that a loop can have."
        } else null

    /** Client-side check before the decision confirm enables (server re-checks). */
    fun decisionInvalid(kind: String?, group: RepeatGroupViewDto?, extra: Int, assignee: String?, outcome: String?, note: String): String? {
        val used = group?.currentRound ?: 0
        return when {
            kind == null -> "Choose what happens next."
            decisionOff(kind, group) != null -> decisionOff(kind, group)
            kind == "raise_limit" && (group == null || extra < 1 || used + extra > MOST_ROUNDS) ->
                "Allow between 1 and ${MOST_ROUNDS - used} more rounds (at most $MOST_ROUNDS in all)."
            kind == "reassign_continue" && assignee.isNullOrBlank() -> "Choose who takes the step."
            kind == "pick_outcome" && outcome.isNullOrBlank() -> "Choose an outcome."
            kind == "resume_stalled" && note.isBlank() -> "Write the guidance the next round should follow."
            else -> null
        }
    }

    // ---- Home card (§2) ----

    data class HomeCounts(val active: Int, val paused: Int, val ready: Int, val needDecision: Int)

    fun homeCounts(loaded: List<WorkflowDetailDto>): HomeCounts = HomeCounts(
        active = loaded.count { Filter.Active.matches(it) },
        paused = loaded.count { Filter.Paused.matches(it) },
        ready = loaded.count { Filter.Ready.matches(it) },
        needDecision = loaded.count { !it.hidden && needsDecision(it) },
    )

    // ---- W11b add existing tasks (web WorkflowImport.tsx / WorkflowImportReview.tsx) ----

    private val RESULT_DIGEST = Regex("^[a-f0-9]{64}$")

    /** A human's review of one finished task's saved result; `source` pins exactly what they read. */
    data class ImportReview(val source: String, val narrative: String = "", val accepted: Boolean = false)

    fun importSource(t: ImportTaskImpactDto): String =
        listOf(t.resultDigest, t.resultText, t.definitionOfDone, t.description, t.completedAt, t.resultByAgentId).joinToString("\u0000")

    fun importResultUnavailable(t: ImportTaskImpactDto): Boolean =
        !t.eligible || t.resultText == null || !RESULT_DIGEST.matches(t.resultDigest.orEmpty())

    fun importAcceptances(preview: WorkflowPreviewDto?, reviews: Map<String, ImportReview>): Map<String, WorkflowImportAcceptanceBody> =
        preview?.taskImpacts.orEmpty().mapNotNull { t ->
            val r = reviews[t.id]
            if (!t.requiresAcceptance || t.resultText == null || !RESULT_DIGEST.matches(t.resultDigest.orEmpty())) return@mapNotNull null
            if (r == null || !r.accepted || r.source != importSource(t) || r.narrative.isBlank()) return@mapNotNull null
            t.id to WorkflowImportAcceptanceBody(t.resultDigest!!, EvidenceBasisDto(r.narrative.trim(), emptyMap(), emptyList()))
        }.toMap()

    fun missingImportReview(preview: WorkflowPreviewDto, reviews: Map<String, ImportReview>): Boolean {
        val accepted = importAcceptances(preview, reviews)
        return preview.taskImpacts.any { it.requiresAcceptance && it.id !in accepted }
    }

    /** Why a search result cannot be picked; null = pickable. */
    fun importChoiceReason(status: String, isRoot: Boolean, workflowId: String?, id: String, members: List<String>): String? = when {
        id in members -> "Already in this workflow"
        workflowId != null -> "Already in another workflow"
        isRoot -> "Project objectives cannot join a workflow"
        status in setOf("in_progress", "needs_verification") -> "Wait for the current work and review to end"
        status == "cancelled" -> "Retry this task before adding it"
        else -> null
    }

    fun importChoiceNote(status: String, isRoot: Boolean, workflowId: String?, id: String, members: List<String>): String = when {
        status == "unknown" -> "Details unavailable; this selection is kept"
        else -> importChoiceReason(status, isRoot, workflowId, id, members)
            ?: if (status == "completed") "Review its saved result before adding" else "Will stay held until explicitly released"
    }

    /** Release choices that no longer hold for the reviewed preview. */
    fun invalidReleaseIds(releaseIds: List<String>, preview: WorkflowPreviewDto?, selected: List<String>, canRelease: Boolean): List<String> =
        releaseIds.filter { id ->
            !canRelease || id !in selected || preview?.taskImpacts.orEmpty().none { it.id == id && it.eligible && it.releasable }
        }

    /** Null when the reviewed preview can be confirmed; otherwise the first reason it cannot. */
    fun importBlocked(
        preview: WorkflowPreviewDto?,
        selected: List<String>,
        reviews: Map<String, ImportReview>,
        invalidRelease: List<String>,
    ): String? = when {
        preview == null -> "Review the selected tasks first."
        preview.blockers.isNotEmpty() -> preview.blockers.joinToString("\n") { it.message }
        preview.requiredTaskIds.any { it !in selected } -> "Include the whole connected group, then review again."
        preview.taskImpacts.any { !it.eligible } -> "Some selected tasks cannot be added."
        missingImportReview(preview, reviews) -> "Review and accept each finished result before adding it."
        invalidRelease.isNotEmpty() -> "Remove the start choices that are no longer available."
        else -> null
    }

    // ---- W11 add new tasks (web WorkflowAddTasks.tsx + workflowDraft.draftProblems task rules) ----

    data class NewTaskDraft(
        val key: String,
        val title: String = "",
        val done: String = "",
        val description: String = "",
        val assigneeId: String? = null,
        val dependsOn: List<String> = emptyList(),
        val type: WorkflowStepUx.StepType = WorkflowStepUx.StepType(),
    )

    /** True when [from] already waits (directly or not) on [target] through the new-task drafts. */
    fun draftWaitsOn(drafts: List<NewTaskDraft>, from: String, target: String, seen: Set<String> = emptySet()): Boolean {
        if (from == target) return true
        if (from in seen) return false
        val next = drafts.firstOrNull { it.key == from }?.dependsOn.orEmpty()
        return next.any { draftWaitsOn(drafts, it, target, seen + from) }
    }

    /** Why [task] cannot add [candidate] as a prerequisite; null = allowed. Existing tasks never wait on new ones, so only drafts can cycle. */
    fun addTaskDependencyReason(drafts: List<NewTaskDraft>, task: NewTaskDraft, candidate: String): String? = when {
        candidate in task.dependsOn -> null
        candidate == task.key -> "A task cannot wait for itself"
        task.dependsOn.size >= 3 -> "At most 3 prerequisites"
        draftWaitsOn(drafts, candidate, task.key) -> "Would create a cycle"
        else -> null
    }

    fun addTasksProblem(drafts: List<NewTaskDraft>, existingIds: List<String>): String? {
        if (drafts.isEmpty()) return "Add at least one task summary."
        drafts.forEachIndexed { i, t ->
            val name = t.title.trim().ifEmpty { "Task ${i + 1}" }
            if (t.title.isBlank()) return "Name task ${i + 1}."
            if (!t.type.isComplete) return "$name: say where to look, and which states finish the step."
            if (t.dependsOn.size > 3 || t.dependsOn.toSet().size != t.dependsOn.size) return "$name needs no more than three different dependencies."
            t.dependsOn.forEach { dep ->
                if (drafts.none { it.key == dep } && dep !in existingIds) return "$name refers to a task that is no longer in this draft."
                if (drafts.any { it.key == dep } && draftWaitsOn(drafts, dep, t.key)) return "$name: Would create a cycle"
            }
        }
        return null
    }
}

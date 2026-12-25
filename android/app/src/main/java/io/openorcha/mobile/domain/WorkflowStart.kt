package io.openorcha.mobile.domain

import io.openorcha.mobile.data.ImpactTaskDto
import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowTaskDto

/**
 * The ticks of Review start, with the rule of the web (`WorkflowActions.tsx` startEligible): every
 * prepared task that still has its start hold can be released, also one that waits for a prerequisite
 * and a step that no worker takes (a person, a gate, a watch). The server's `can_start` says only
 * whether a worker takes it now, so it never blocks a tick.
 */
object WorkflowStart {
    const val NOTHING_TICKED = "Tick at least one task to start."
    const val NOTHING_READY = "No task can be released. Prepare a task first."
    const val AFTER_PREREQUISITES = "Starts after its prerequisites."

    fun canTick(t: WorkflowTaskDto): Boolean =
        t.preparationState == "prepared" && t.startHold && t.withdrawnAt == null && t.status !in setOf("completed", "cancelled")

    fun canTick(w: WorkflowDetailDto, row: ImpactTaskDto): Boolean =
        row.refusal == null && w.tasks.firstOrNull { it.id == row.taskId }?.let(::canTick) == true

    /** Ticked when the sheet opens: all of them but a task that a person holds. The person can still tick that one. */
    fun firstTicks(w: WorkflowDetailDto): Set<String> =
        w.tasks.filter { canTick(it) && it.humanHoldBy == null }.map { it.id }.toSet()

    /**
     * What a ticked task becomes. The server calls an open step of a person "blocked" because no
     * worker takes it; here it is ready, or it waits for its prerequisites.
     */
    fun status(row: ImpactTaskDto): String {
        val codes = row.blockers.map { it.code }
        val noWorkerOnly = "no_worker_step" in codes && codes.all { it in setOf("no_worker_step", "prerequisites", "workflow_turn") }
        return when {
            row.resultingStatus != "blocked" || !noWorkerOnly -> row.resultingStatus
            "prerequisites" in codes -> WAITING
            else -> "ready"
        }
    }

    /** The line under a tick row, or null. */
    fun note(w: WorkflowDetailDto, row: ImpactTaskDto): String? = when {
        !canTick(w, row) -> row.refusal?.message ?: row.blockers.firstOrNull { it.code !in STARTS }?.message ?: "Cannot start right now."
        row.selected && status(row) == WAITING -> AFTER_PREREQUISITES
        else -> row.blockers.firstOrNull { it.code == "human_hold" }?.message
    }

    private const val WAITING = "waiting_for_prerequisites"
    private val STARTS = setOf("start_hold", "workflow_not_started")
}

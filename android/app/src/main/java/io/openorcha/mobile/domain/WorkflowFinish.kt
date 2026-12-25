package io.openorcha.mobile.domain

import io.openorcha.mobile.data.WorkflowDetailDto
import io.openorcha.mobile.data.WorkflowTaskDto

/** The Finish checklist (W13): what is accepted, as the server's completion check counts it (iPhone `WorkflowUx+Finish.swift`). */
object WorkflowFinish {
    private fun asks(w: WorkflowDetailDto, code: String) = w.completion.blockers.any { it.code == code }

    /** An acceptance does not count any more when a loop made new work: the server then asks for the goal again. */
    fun goalAccepted(w: WorkflowDetailDto): Boolean = w.goalAcceptedRevision == w.goalRevision && !asks(w, "goal_unaccepted")

    /** Not a withdrawn task, and not a step that no outcome selected. */
    fun requiredTasks(w: WorkflowDetailDto): List<WorkflowTaskDto> =
        w.tasks.filter { it.withdrawnAt == null && it.routeState != "not_selected" }

    /**
     * The objectives that a person must accept. The server says that one is missing, but not which: it is
     * one with a task that did new work, was withdrawn or is gone. If none is found, all of them.
     */
    fun openObjectives(w: WorkflowDetailDto): Set<String> {
        val asked = asks(w, "objectives_unaccepted")
        val open = w.objectives.filter { o ->
            o.acceptedRevision != o.revision || asked && o.evidence?.taskRevisions.orEmpty().any { (id, work) ->
                w.tasks.firstOrNull { it.id == id }?.let { it.workRevision != work || it.withdrawnAt != null } ?: true
            }
        }
        return (if (asked && open.isEmpty()) w.objectives else open).map { it.id }.toSet()
    }
}

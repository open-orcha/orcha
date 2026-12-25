package io.openorcha.mobile.domain

import io.openorcha.mobile.data.QaRequestDto
import io.openorcha.mobile.data.RequestDto
import io.openorcha.mobile.data.TaskDto
import io.openorcha.mobile.data.WorkflowDetailDto

/**
 * One "Needs you" row. The app builds the rows in one place; the size of that one list is
 * both the Home tab badge and the count next to "Needs you", so the two always match
 * (the designer's ruling for Quality). QA rows come from the Quality data Home loaded last.
 */
sealed interface NeedsYouRow {
    /** Stable key of the row in the list. */
    val key: String

    /** A QA request whose time limit waits for a person: "Approve time limit". */
    data class QaTimeLimit(val request: QaRequestDto) : NeedsYouRow {
        override val key get() = "qa-request:${request.id}"
    }

    /** One row for every draft scenario that waits: "Review N draft scenarios". Counts as one. */
    data class QaDrafts(val count: Int, val platforms: List<String>) : NeedsYouRow {
        override val key get() = "qa-drafts"
    }

    data class Plan(val task: TaskDto) : NeedsYouRow {
        override val key get() = "plan:${task.id}"
    }

    data class Verify(val task: TaskDto) : NeedsYouRow {
        override val key get() = "verify:${task.id}"
    }

    data class Request(val request: RequestDto) : NeedsYouRow {
        override val key get() = "request:${request.id}"
    }

    /** A workflow that waits on an owner decision; [title] is the owner bar text. */
    data class WorkflowDecision(val workflow: WorkflowDetailDto, val title: String) : NeedsYouRow {
        override val key get() = "workflow:${workflow.id}"
    }
}

object NeedsYouRows {
    /**
     * The one list. Order: QA rows first (time limits oldest first, then the one drafts row),
     * plan approvals, verifications, requests, and the workflow decision rows last. Until the
     * server gives one needs-you list (gap G1), QA adds its rows from the last Home load;
     * with no Quality data, or Quality not set up, it adds none.
     */
    fun build(needs: NeedsYou, qa: QaHomeData?, workflows: List<WorkflowDetailDto> = emptyList(), person: String? = null): List<NeedsYouRow> = buildList {
        if (qa != null && qa.available) {
            qa.waitingRequests.forEach { add(NeedsYouRow.QaTimeLimit(it)) }
            if (qa.draftCount > 0) add(NeedsYouRow.QaDrafts(qa.draftCount, qa.draftPlatforms))
        }
        needs.planApprovals.forEach { add(NeedsYouRow.Plan(it)) }
        needs.verifications.forEach { add(NeedsYouRow.Verify(it)) }
        needs.requests.forEach { add(NeedsYouRow.Request(it)) }
        workflows.forEach { w -> workflowLine(w, person)?.let { add(NeedsYouRow.WorkflowDecision(w, it)) } }
    }

    /** What waits for this person: an owner decision, or a person step, a gate or a watch that asks them. */
    fun workflowLine(w: WorkflowDetailDto, person: String?): String? = when {
        w.hidden || person == null -> null
        else -> WorkflowLogic.ownerBar(w)?.second?.takeIf { w.ownerHumanId == person }
            ?: w.tasks.firstOrNull { WorkflowStepUx.asks(it) && WorkflowStepUx.mayAnswer(it, w, person) }?.let(WorkflowStepUx::askLine)
    }
}

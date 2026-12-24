import Foundation

// The Finish checklist, what a person accepts from it, and the outcome of a review (Android:
// `WorkflowMenuSheet.kt`, `WorkflowAcceptanceSheet.kt`, `WorkflowReviewRoundSheet.kt` and
// `WorkflowSmallSheets.kt`), word for word.
extension WorkflowUx {
    // MARK: finish

    struct CheckLine: Equatable, Sendable {
        let text: String
        let done: Bool

        init(_ title: String, done: Bool, open: String) {
            text = (done ? "✓ " : "• ") + title + " — " + (done ? "accepted" : open)
            self.done = done
        }

        init(_ text: String, done: Bool) {
            self.text = (done ? "✓ " : "• ") + text
            self.done = done
        }
    }

    /// The tasks that must be accepted: not one that was withdrawn, or that no outcome selected.
    static func requiredTasks(_ w: WorkflowDto) -> [CheckLine] {
        w.tasks.filter { $0.withdrawnAt == nil && $0.routeState != "not_selected" }
            .map { CheckLine($0.title, done: $0.acceptance?.workRevision == $0.workRevision, open: "not accepted yet") }
    }

    static func objectiveLine(_ o: WorkflowObjectiveDto, in w: WorkflowDto) -> CheckLine {
        CheckLine(o.title, done: !openObjectives(w).contains(o.id), open: "needs acceptance")
    }

    /// The objectives that a person must accept. An acceptance does not count any more when a task
    /// behind it did new work. The server then says that one is missing, but not which one.
    private static func openObjectives(_ w: WorkflowDto) -> Set<String> {
        let asked = serverAsks(w, "objectives_unaccepted")
        let open = w.objectives.filter { o in
            o.acceptedRevision != o.revision || asked && o.evidenceWork.contains { id, work in
                w.tasks.first { $0.id == id }.map { $0.workRevision != work || $0.withdrawnAt != nil } ?? true
            }
        }
        return Set((asked && open.isEmpty ? w.objectives : open).map(\.id))
    }

    static func goalLine(_ w: WorkflowDto) -> CheckLine {
        goalAccepted(w) ? CheckLine("Goal accepted", done: true) : CheckLine("Goal needs acceptance", done: false)
    }

    /// Under the checklist: what the last check said.
    static func completionLines(_ completion: WorkflowCompletionDto?) -> [String] {
        guard let completion else { return ["Check to confirm the workflow can finish."] }
        return completion.canFinish ? ["Every required task and the goal are accepted."] : completion.blockers.map { "• \($0.message)" }
    }

    // MARK: accept an objective or the goal

    /// Why this person cannot accept the objective, or the goal when it is nil.
    static func acceptReason(_ w: WorkflowDto, objective: String?, hasHuman: Bool) -> String? {
        guard let objective else { return actionReason(w, "accept_goal", hasHuman: hasHuman) }
        if w.hidden { return restoreFirst }
        return reason(for: "accept_objective", in: w.objectives.first { $0.id == objective }?.availableActions ?? [],
                      capability: w.capability, hasHuman: hasHuman)
    }

    /// The tasks whose saved evidence an acceptance can name.
    static func evidenceTasks(_ w: WorkflowDto) -> [WorkflowTaskDto] {
        w.tasks.filter { $0.withdrawnAt == nil && $0.currentEvidenceSetId != nil }
    }

    /// The current evidence of the task, when an acceptance can name it: saved, for this work, and
    /// each file can be read.
    static func usableEvidence(_ page: WorkflowEvidencePageDto, of task: WorkflowTaskDto) -> WorkflowEvidencePageDto.EvidenceSet? {
        page.sets.first { set in
            set.id == page.currentSetId && set.id == task.currentEvidenceSetId && set.workRevision == task.workRevision
                && set.state == "saved" && set.purpose == "acceptance"
                && !set.items.isEmpty && set.items.allSatisfy { $0.storageState == "readable" }
        }
    }

    // MARK: review outcome

    /// A review sequence of the workflow, with its newest round.
    struct ReviewSequence: Equatable, Identifiable, Sendable {
        let id: String
        let round: Int
        let review: String
    }

    static func reviewSequences(_ w: WorkflowDto) -> [ReviewSequence] {
        var out: [ReviewSequence] = []
        for round in w.reviewRounds.sorted(by: { $0.roundNumber < $1.roundNumber }) {
            let newest = ReviewSequence(id: round.loopKey, round: round.roundNumber, review: round.reviewTaskId)
            if let i = out.firstIndex(where: { $0.id == newest.id }) { out[i] = newest } else { out.append(newest) }
        }
        return out
    }

    enum ReviewOutcome: String, CaseIterable, Sendable {
        case changes = "changes_requested"
        case accepted, inconclusive

        var label: String {
            switch self {
            case .changes: "Changes requested"
            case .accepted: "Accepted"
            case .inconclusive: "Inconclusive"
            }
        }
    }

    // MARK: resolve findings

    enum Resolve: Equatable { case absent, off, on }

    /// The button on the card of a round. The server lists the action on the review task.
    static func resolve(_ round: WorkflowReviewRoundDto, in w: WorkflowDto, hasHuman: Bool) -> Resolve {
        guard round.outcome == ReviewOutcome.changes.rawValue, round.resolvedByOwner == nil,
              let review = w.tasks.first(where: { $0.id == round.reviewTaskId }),
              review.availableActions.contains(where: { $0.action == "resolve_loop" }) else { return .absent }
        return taskReason(w, review, "resolve_loop", hasHuman: hasHuman) == nil ? .on : .off
    }
}

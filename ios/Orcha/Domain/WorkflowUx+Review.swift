import Foundation

// What waits for a person in a workflow, and the review of finished work (Android:
// `WorkflowInputStrip.kt` and `WorkflowResultReviewSheet.kt`), word for word.
extension WorkflowUx {
    // MARK: "need your input"

    enum InputKind: Sendable {
        case decision, finished, plan

        var label: String {
            switch self {
            case .decision: "Owner decision"
            case .finished: "Finished work"
            case .plan: "Plan approval"
            }
        }
    }

    struct InputItem: Equatable, Identifiable, Sendable {
        let kind: InputKind
        let taskId: String
        let title: String
        /// "from Ethan · 12m", or empty.
        let from: String

        var id: String { "\(kind):\(taskId)" }
    }

    /// Owner decisions, finished work, then plans, each in the order of the workflow. Who did the work, and if a plan
    /// waits, is in the task of the project (`tasks`).
    static func inputItems(_ w: WorkflowDto, tasks: [TaskDto], now: Date = Date()) -> [InputItem] {
        func item(_ kind: InputKind, _ task: WorkflowTaskDto, since: (TaskDto) -> String?) -> InputItem {
            let known = tasks.first { $0.id == task.id }
            let from = [known?.assignees.first.map { "from \($0)" } ?? "", age(known.flatMap(since), now: now)]
            return InputItem(kind: kind, taskId: task.id, title: task.title, from: from.filter { !$0.isEmpty }.joined(separator: " · "))
        }
        let decisions = w.tasks.filter { w.decisionWait(of: $0) != nil }
            .map { InputItem(kind: .decision, taskId: $0.id, title: $0.title, from: "") }
        let finished = w.tasks.filter { $0.status == "needs_verification" && $0.withdrawnAt == nil }
        let plans = w.tasks.filter { task in task.autonomy == "off" && tasks.contains { $0.id == task.id && $0.waitsForPlanApproval } }
        return decisions + finished.map { item(.finished, $0) { $0.completedAt ?? $0.startedAt } } + plans.map { item(.plan, $0, since: \.startedAt) }
    }

    static func inputTitle(_ count: Int) -> String { "\(count) \(count == 1 ? "needs" : "need") your input" }
    static let inputNote = "Workflow questions are not available on this server. Questions stay in the Requests tab."

    // MARK: review of finished work

    /// The server lets this person accept the result, send it back, or report the outcome of the step.
    static func canReviewResult(_ task: WorkflowTaskDto) -> Bool { ["accept", "reject", "report_outcome"].contains { allows($0, task) } }

    /// The server refuses an outcome in a workflow of the older version, also when a step has some.
    static func usesOutcomes(_ w: WorkflowDto, _ task: WorkflowTaskDto) -> Bool { w.semanticsVersion >= 2 && !task.outcomes.isEmpty }

    /// The server takes the outcome of a step from a person for finished work that waits for a review.
    /// It has no action for this in its list; `reject` has the same conditions. An outcome whose next step
    /// started, as after a review loop, stays: the server refuses another one.
    static func canReport(_ w: WorkflowDto, _ task: WorkflowTaskDto) -> Bool {
        usesOutcomes(w, task) && task.reportedOutcome?.applied != true
            && (allows("report_outcome", task) || allows("reject", task))
    }

    static func allows(_ action: String, _ task: WorkflowTaskDto) -> Bool {
        task.availableActions.contains { $0.action == action && $0.enabled }
    }

    /// Who reported which outcome (web: `WorkflowTaskDecision.tsx`). The second sentence is for a person
    /// who can report another one.
    static func reportedLine(_ reported: WorkflowTaskDto.Reported, canChange: Bool) -> String {
        "\(reported.reporterKind == "human" ? "A person" : "The step") reported “\(sentence(reported.outcome))”."
            + (canChange ? " Change it here if the result says otherwise." : "")
    }

    /// "Changes needed ↺ Build the comments API (round)", or only the name for an outcome with no route.
    static func outcomeSentence(_ name: String, of task: WorkflowTaskDto, titleOf: (String?) -> String?) -> String {
        guard var route = task.routes.first(where: { $0.outcome.caseInsensitiveCompare(name) == .orderedSame }) else { return sentence(name) }
        route.outcome = name
        return routeSentence(route, titleOf: titleOf)
    }

    /// The lines under the message of a preview; `warn` is for the ones in the warn colour.
    static func previewLines(_ preview: WorkflowRoutingPreviewDto, titleOf: (String?) -> String?) -> [(text: String, warn: Bool)] {
        func titles(_ ids: [String]) -> String { ids.compactMap(titleOf).joined(separator: ", ") }
        var lines: [(text: String, warn: Bool)] = []
        if !preview.repeats.isEmpty { lines.append(("Repeats: \(titles(preview.repeats))", false)) }
        if !preview.stale.isEmpty {
            lines.append(("Becomes stale: \(titles(preview.stale)). A late result cannot satisfy the new round.", true))
        }
        if let rounds = preview.roundsRemaining { lines.append(("Rounds remaining: \(rounds)", false)) }
        if preview.blockedBy == "limit" { lines.append(("The round limit blocks another round; the owner decides.", true)) }
        return lines
    }
}

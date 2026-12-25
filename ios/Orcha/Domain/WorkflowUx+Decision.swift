import Foundation

extension WorkflowDto {
    /// What the task waits for from the owner, or nil. A completed or cancelled workflow takes no
    /// decision any more, but the server keeps the wait of its tasks.
    func decisionWait(of task: WorkflowTaskDto) -> String? {
        ["completed", "cancelled"].contains(status) ? nil : task.awaitingLoopDecision
    }
}

/// What waits for the owner: a loop at its limit, a stalled loop, a step that was accepted without an
/// outcome, or a rule that asks the owner (Android: `WorkflowDecisionSheet.kt` and `WorkflowLogic.kt`),
/// word for word.
struct WorkflowDecisionCase: Equatable, Sendable {
    /// The choices of the server (`LoopDecision.kind`).
    enum Choice: String, Sendable {
        case raiseLimit = "raise_limit"
        case reassign = "reassign_continue"
        case accept = "accept_override"
        case resume = "resume_stalled"
        case pick = "pick_outcome"
        case stop
    }

    let task: WorkflowTaskDto
    /// limit_reached, stalled, missing_outcome or ask_owner.
    let wait: String
    let group: WorkflowRepeatGroupDto?
    /// The step that the loop goes back to.
    private let worker: String

    /// nil when the task waits for no decision.
    init?(_ task: WorkflowTaskDto, in w: WorkflowDto) {
        guard let wait = w.decisionWait(of: task) else { return nil }
        self.task = task
        self.wait = wait
        group = w.repeatGroups.first { $0.reviewTask == task.id } ?? w.repeatGroups.first { $0.id == task.repeatGroupId }
        let back = task.routes.first { $0.destination == "return" }?.destinationTask
        worker = w.tasks.first { $0.id == back }?.title ?? "the step it returns to"
    }

    /// The first task of the workflow that waits.
    init?(_ w: WorkflowDto) {
        guard let task = w.tasks.first(where: { w.decisionWait(of: $0) != nil }) else { return nil }
        self.init(task, in: w)
    }

    /// The most rounds of a loop (`new_max_rounds` of the server).
    static let mostRounds = 20

    var used: Int { group?.currentRound ?? 0 }
    var reported: String? { task.reportedOutcome?.outcome }
    var findings: [WorkflowFindingDto] { task.reportedOutcome?.findings ?? [] }

    var choices: [Choice] {
        switch wait {
        case "limit_reached": [.raiseLimit, .reassign, .accept, .stop]
        case "stalled": [.resume, .reassign, .accept, .stop]
        case "missing_outcome", "ask_owner": [.pick, .stop]
        default: []
        }
    }

    /// Why the server cannot take this choice, or nil: another round is more than a loop can have.
    func offReason(_ choice: Choice) -> String? {
        [.raiseLimit, .reassign, .resume].contains(choice) && used >= Self.mostRounds
            ? "This loop used all \(Self.mostRounds) rounds that a loop can have." : nil
    }

    // MARK: words

    var title: String {
        switch wait {
        case "limit_reached": "The loop reached its limit. What should happen?"
        case "stalled": "The loop stopped making progress. What should happen?"
        case "missing_outcome": "This step finished without an outcome. What should happen?"
        case "ask_owner": "This step asks you what happens next"
        default: "Decide what happens next"
        }
    }

    static func heading(_ wait: String) -> String? {
        switch wait {
        case "limit_reached": "The loop reached its round limit"
        case "stalled": "The loop stalled: the same findings came back on unchanged work"
        case "missing_outcome": "This step was accepted without an outcome"
        case "ask_owner": "This step's rule asks you what happens next"
        default: nil
        }
    }

    var about: String {
        guard let group else { return task.title + (reported.map { " · reported \($0)" } ?? "") }
        return "\(group.name) · \(used) of \(group.maxRounds) rounds used"
            + (reported.map { " · last outcome: \($0) (round \(used))" } ?? "")
            + (findings.isEmpty ? "" : " · \(Self.plural(findings.count, "unresolved finding"))")
    }

    /// The line on the page of the workflow and on Home.
    var bar: String {
        switch wait {
        case "limit_reached":
            guard let group else { break }
            return "“\(group.name)” used all \(group.maxRounds) rounds" + (reported.map { " and the last review reported “\($0)”" } ?? "")
                + ". No round \(group.maxRounds + 1) was started. Nothing is lost: every round’s work and review is kept."
        case "stalled":
            guard let group else { break }
            return "“\(group.name)” is paused: round \(group.currentRound) brought back the same findings on unchanged work, "
                + "so another round would likely repeat them."
        case "missing_outcome":
            return "\(task.title) was accepted without an outcome, so Embodent did not guess what comes next."
        default:
            return "\(task.title) reported\(reported.map { " “\($0)”" } ?? " an outcome"), and its rule asks you what happens next."
        }
        return (Self.heading(wait) ?? "") + "."
    }

    func label(_ choice: Choice, extra: Int) -> String {
        switch choice {
        case .raiseLimit where offReason(choice) != nil: "Allow more rounds"
        case .raiseLimit: "Allow \(Self.plural(extra, "more round")) (new maximum \(used + extra), \(used) used)"
        case .reassign: wait == "stalled" ? "Reassign \(worker) and resume" : "Reassign \(worker), then allow 1 more round"
        case .accept: "Accept the work as it is and move on"
        case .resume: "Resume with guidance for the worker"
        case .pick: "Choose the outcome"
        case .stop: "Stop the loop"
        }
    }

    func consequence(_ choice: Choice) -> String {
        let next = used + 1
        if let off = offReason(choice) { return off }
        switch choice {
        case .raiseLimit:
            return "Round \(next) starts with the last review" + (findings.isEmpty ? "" : " and \(Self.plural(findings.count, "open finding"))")
                + ". Rounds already used stay counted; this never makes the loop unlimited."
        case .reassign:
            return "Pick who does \(worker) in round \(next). The review step stays the same."
        case .accept:
            return "Records that you overrode the round-\(used) review."
                + (reported.map { " The original “\($0)” stays in history beside your decision." } ?? "")
        case .resume:
            return "Round \(next) starts with the same findings and your note."
                + (group.map { " Rounds remaining: \(max($0.maxRounds - used, 0))." } ?? "")
        case .pick:
            return "Your choice takes that outcome's rule, as if the step had reported it."
        case .stop:
            return "Keeps " + (used > 0 ? "all \(Self.plural(used, "round"))" : "the finished work")
                + ". Later steps that depend on the loop are not needed."
        }
    }

    /// The confirm button.
    func action(_ choice: Choice?, extra: Int) -> String {
        switch choice {
        case .raiseLimit: "Allow \(Self.plural(extra, "more round"))"
        case .reassign: "Reassign and continue"
        case .accept: "Accept as it is"
        case .resume: "Resume round \(used + 1)"
        case .pick: "Use this outcome"
        case .stop: "Stop the loop"
        case nil: "Decide"
        }
    }

    var workerPicker: String { "Assign \(worker) to" }

    /// What came back, in one or two cards. `previous` is what the last round started with, nil until
    /// it is read.
    func cards(previous: WorkflowRoundContextDto.Group?) -> [(title: String, lines: [String])] {
        if wait == "stalled", group != nil {
            return [("Round \(used - 1)" + (previous?.outcome.map { " · \($0)" } ?? ""), previous?.findings ?? ["Reading the round…"]),
                    ("Round \(used)" + (reported.map { " · \($0)" } ?? ""),
                     ["The work it reviewed did not change since round \(used - 1)."] + findings.map(\.text))]
        }
        if wait == "limit_reached", !findings.isEmpty {
            return [("Still open after round \(used)", findings.enumerated().map { "\($1.id ?? "F\($0 + 1)")  \($1.text)" })]
        }
        return []
    }

    var cardsTitle: String? { wait == "stalled" && group != nil ? "Why Embodent paused: rounds \(used - 1) and \(used) side by side" : nil }

    /// Why the step waits, with the note of its reviewer.
    var stepLine: String? {
        guard ["missing_outcome", "ask_owner"].contains(wait), let heading = Self.heading(wait) else { return nil }
        let note = task.reportedOutcome?.note.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return heading + "." + (note.isEmpty ? "" : " Note: \(note)")
    }

    // MARK: rules

    /// The server refuses an outcome whose own rule asks the owner again.
    var outcomes: [String] {
        task.outcomes.map(\.name).filter { name in
            task.routes.first { $0.outcome.caseInsensitiveCompare(name) == .orderedSame }?.destination != "ask_owner"
        }
    }

    func mayAllow(_ extra: Int) -> Bool { group != nil && extra >= 1 && used + extra <= Self.mostRounds }

    /// Why the choice is not complete, or nil.
    func problem(_ choice: Choice?, extra: Int, assignee: String?, outcome: String?, note: Bool) -> String? {
        switch choice {
        case nil: "Choose what happens next."
        case let choice? where offReason(choice) != nil: offReason(choice)
        case .raiseLimit where !mayAllow(extra):
            "Allow between 1 and \(Self.mostRounds - used) more rounds (at most \(Self.mostRounds) in all)."
        case .reassign where assignee == nil: "Choose who takes the step."
        case .pick where outcome.map(outcomes.contains) != true: "Choose an outcome."
        case .resume where !note: "Write the guidance the next round should follow."
        default: nil
        }
    }

    private static func plural(_ count: Int, _ one: String) -> String { "\(count) \(one)\(count == 1 ? "" : "s")" }
}

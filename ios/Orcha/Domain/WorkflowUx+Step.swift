import Foundation

// Words and rules for the step types of Workflows 2.0 (the web's `flowApi.ts` and `Run.tsx`).
extension WorkflowUx {
    static func word(_ kind: WorkflowStepKind) -> String {
        switch kind {
        case .agent: "Agent"
        case .qa: "QA"
        case .watch: "Watch"
        case .person: "Person"
        case .gate: "Gate"
        }
    }

    /// What a step of this kind does, in "New workflow".
    static func about(_ kind: WorkflowStepKind) -> String {
        switch kind {
        case .agent: "An agent does a piece of work and posts its proof."
        case .qa: "Quality checks scenarios on a device or the web."
        case .watch: "Waits on an outside status: a store review, a build."
        case .person: "Someone does it or decides, and says so here."
        case .gate: "You see the proof and say Go or No-go."
        }
    }

    static func symbol(_ kind: WorkflowStepKind) -> String {
        switch kind {
        case .agent: "cpu"
        case .qa: "viewfinder"
        case .watch: "dot.radiowaves.left.and.right"
        case .person: "person"
        case .gate: "checkmark.shield"
        }
    }

    /// Where a step goes that leaves Orcha and cannot be undone, or nil.
    static func outwardLine(_ t: WorkflowTaskDto) -> String? {
        guard let step = t.step, step.irreversible else { return nil }
        return step.outward.map { "Leaves Embodent: \($0)" } ?? "Leaves Embodent"
    }

    /// Who answers a person step or a gate, or tells what a watch step waits for.
    static func answerer(_ t: WorkflowTaskDto, in w: WorkflowDto) -> String { t.awaitingLoopDecision == nil ? t.step?.personId ?? w.ownerHumanId : w.ownerHumanId }

    static func mayAnswer(_ t: WorkflowTaskDto, in w: WorkflowDto, _ person: String?) -> Bool {
        guard let person else { return false }
        return person == w.ownerHumanId || person == answerer(t, in: w)
    }

    /// The step waits for a person now.
    static func asks(_ t: WorkflowTaskDto) -> Bool {
        guard t.status == "ready", t.withdrawnAt == nil, t.routeState != "not_selected", t.awaitingLoopDecision == nil else { return false }
        return switch t.kind {
        case .person, .gate: true
        case .watch: t.watch?.needsOwner != nil
        case .agent, .qa: false
        }
    }

    static func askLine(_ t: WorkflowTaskDto) -> String {
        t.kind == .gate ? "\(t.title): the proof is ready for your decision." : "\(t.title) needs you."
    }

    static func watchWord(_ state: String) -> String {
        state.isEmpty ? "Not read yet" : sentence(state)
    }

    static func outcomeWord(_ name: String) -> String {
        ["resubmit": "Fix and resubmit", "live": "It's live", "approved": "It was approved", "rejected": "It was rejected",
         "halted": "It was halted", "released": "I released it", "valid": "It's valid", "invalid": "It's invalid"][name] ?? sentence(name)
    }

    static func sentence(_ code: String) -> String {
        let text = code.replacingOccurrences(of: "_", with: " ")
        return text.prefix(1).uppercased() + text.dropFirst()
    }

    /// "Waiting → In review 14:05": each state one time, in order.
    static func readings(_ watch: WorkflowWatchDto, timeZone: TimeZone = .current) -> String {
        var runs: [WorkflowWatchDto.Reading] = []
        for reading in watch.observations where runs.last?.state != reading.state { runs.append(reading) }
        if runs.isEmpty { return "No reading yet." }
        return runs.map { watchWord($0.state) + ($0.at.map { " " + clock($0, timeZone: timeZone) } ?? "") }.joined(separator: " → ")
    }

    static func watchProblem(_ watch: WorkflowWatchDto) -> String? {
        guard watch.latest?.state == "error" else { return nil }
        return "Couldn't read the status" + (watch.error.map { ": \($0)" } ?? "") + ". This is the status command failing, not the store; it tries again."
    }

    static func qaLine(_ qa: WorkflowQaStepDto) -> String {
        let platform = qa.platform.map { ["ios": "iOS", "android": "Android", "web": "Web"][$0] ?? $0 }
        return (["QA \(qa.kind)", platform, qa.device, qa.focus] as [String?]).compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// The steps that a Go lets run: down the line until the next gate, which asks again.
    static func released(by gate: WorkflowTaskDto, in all: [WorkflowTaskDto]) -> [WorkflowTaskDto] {
        var seen: Set<String> = [gate.id], edge: Set<String> = [gate.id], out: [WorkflowTaskDto] = []
        while !edge.isEmpty {
            let next = all.filter { !seen.contains($0.id) && !edge.isDisjoint(with: $0.dependsOn) }
            seen.formUnion(next.map(\.id))
            let ahead = next.filter { $0.kind != .gate }
            out += ahead.filter { $0.routeState != "not_selected" }
            edge = Set(ahead.map(\.id))
        }
        return out
    }
}

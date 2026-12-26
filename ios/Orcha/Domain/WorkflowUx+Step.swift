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

    /// The type of a step that a person writes: "New workflow" and "Add new tasks".
    struct StepType: Equatable, Sendable {
        private(set) var kind = WorkflowStepKind.agent
        private(set) var qaWork = "check"
        /// A QA step: "ios", "android" or "web"; nil: any.
        var platform: String?
        /// A watch step: a command or a web address that answers with the status.
        var source = "" { didSet { if let short = WorkflowActionModel.cut(source, 2000) { source = short } } }
        /// The states that end a watch step, with commas.
        var doneStates = "done, live"

        /// False: it was this type already.
        mutating func choose(_ kind: WorkflowStepKind, qa: String = "check") -> Bool {
            guard self.kind != kind || qaWork != qa else { return false }
            self.kind = kind
            qaWork = qa
            return true
        }

        var states: [String] {
            doneStates.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                .reduce(into: []) { if !$0.contains($1) { $0.append($1) } }
        }

        /// A watch step says where to look, and what ends it.
        var isComplete: Bool { kind != .watch || !WorkflowUx.isBlank(source) && !states.isEmpty }

        /// The outcomes, and where each one leads at first (the web's "Add a step"). An agent's step has none.
        var outcomes: [(name: String, kind: String?, to: String)] {
            switch kind {
            case .agent: []
            case .person, .watch: [("done", "success", "next")]
            case .gate: [("go", "success", "next"), ("no_go", "failure", "stop")]
            // The server's own outcomes of a triage.
            case .qa where qaWork == "triage": [("fix", nil, "ask_owner"), ("clear", nil, "next"), ("needs_person", nil, "ask_owner")]
            case .qa: [("pass", "success", "next"), ("fail", "failure", "ask_owner")]
            }
        }

        /// "Done when" of a step that the person left empty.
        var doneWhen: String? {
            switch kind {
            case .agent: nil
            case .gate: "You chose Go or No-go."
            case .person: "You did it and said so."
            case .watch: "The status says done."
            case .qa: "Its proof is posted."
            }
        }

        var spec: WorkflowDraftBody.Kind? {
            switch kind {
            case .agent: return nil
            case .person, .qa: return .init(kind: kind.rawValue)
            case .gate: return .init(kind: kind.rawValue, gate: .init())
            case .watch:
                let source = source.trimmingCharacters(in: .whitespacesAndNewlines)
                let isAddress = source.lowercased().hasPrefix("http://") || source.lowercased().hasPrefix("https://")
                return .init(kind: kind.rawValue, watch: .init(adapter: isAddress ? .init(http: source) : .init(command: source),
                                                               state_map: Dictionary(uniqueKeysWithValues: states.map { ($0, "done") })))
            }
        }

        func qa(focus: String) -> WorkflowDraftBody.Qa? { kind == .qa ? .init(kind: qaWork, platform: platform, focus: focus) : nil }
    }

    /// The kind that a task shows. In a workflow with only agents' steps the tag would say nothing.
    static func kindTag(_ task: WorkflowTaskDto, in workflow: WorkflowDto) -> WorkflowStepKind? {
        workflow.tasks.contains { $0.kind != .agent } ? task.kind : nil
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

    /// The steps that wait for this person, gates first; when none does, the first one that waits for somebody else.
    static func asking(in w: WorkflowDto, _ person: String?) -> [WorkflowTaskDto] {
        let waiting = w.tasks.filter(asks), mine = waiting.filter { mayAnswer($0, in: w, person) }
        return mine.isEmpty ? Array(waiting.prefix(1)) : mine.filter { $0.kind == .gate } + mine.filter { $0.kind != .gate }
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

    /// A step that ran more than one time, or that is not selected now, shows each report under "Rounds".
    static func showsRounds(_ t: WorkflowTaskDto) -> Bool {
        t.history.count > 1 || (t.history.count == 1 && t.routeState == "not_selected")
    }

    /// What a person answered on a gate or a person step that is over: "Go", and the note.
    static func answerLines(_ t: WorkflowTaskDto) -> [String] {
        guard [.gate, .person].contains(t.kind), !asks(t), !showsRounds(t), let last = t.history.last, !last.outcome.isEmpty else { return [] }
        return ["Answer: \(sentence(last.outcome))"] + (last.note.isEmpty ? [] : [last.note])
    }

    /// Why the sheet of an answer closed by itself. `task`: the step now, or nil when the workflow has it no more.
    /// `me`: the person on this phone, who can be first on the web.
    static func closedLine(_ task: WorkflowTaskDto?, unsent: String?, me: String? = nil, nameOf: (String) -> String?) -> String {
        let end = unsent.map { " Your \($0) was not sent." } ?? ""
        guard let task, task.status == "completed" || task.reportedOutcome != nil else {
            return "This step does not wait for an answer any more." + end
        }
        if let answer = task.reportedOutcome, !answer.outcome.isEmpty, let name = answer.reporterId.flatMap({ $0 == me ? "You" : nameOf($0) }) {
            return "\(name) already answered \(sentence(answer.outcome))." + end
        }
        return "This step was already answered." + end
    }

    /// An outcome or a state as words. The server's code for a No-go is "no_go".
    static func sentence(_ code: String) -> String {
        if code == "no_go" { return "No-go" }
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
        // The error of a command ends with a line break, and often with a full stop.
        let error = (watch.error ?? "").trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: ".")))
        return "Couldn't read the status" + (error.isEmpty ? "" : ": \(error)") + ". This is the status command failing, not the store; it tries again."
    }

    /// How QA ended on one platform (the web's `platformVerdict`).
    enum ProofVerdict: String { case passed = "Passed", failed = "Failed", blocked = "Blocked", waiting = "Waiting" }

    /// The step that speaks for a platform: the full regression, or else the first one.
    private static func lead(_ p: WorkflowProofDto.Platform) -> WorkflowProofDto.Step? { p.steps.first { $0.scope == "full" } ?? p.steps.first }

    static func verdict(_ p: WorkflowProofDto.Platform) -> ProofVerdict {
        if !p.checked || p.steps.contains(where: { $0.status != "completed" }) { return .waiting }
        if ["fail", "fix"].contains(lead(p)?.outcome) || p.totals.failed > 0 { return .failed }
        return p.totals.blocked > 0 ? .blocked : .passed
    }

    /// The platforms of a proof. "API" has a place only after a check of it.
    static func platforms(_ proof: WorkflowProofDto) -> [WorkflowProofDto.Platform] { proof.platforms.filter { $0.platform != "api" || $0.checked } }

    /// "Build QA tested: v2.8 (3) · a1b2c3d4": a Go is for this build.
    static func buildLine(_ p: WorkflowProofDto.Platform) -> String? {
        guard let step = lead(p), let b = step.build else { return nil }
        let version = [b.version.map { "v\($0)" }, b.build.map { "(\($0))" }].compactMap { $0 }.joined(separator: " ")
        let parts = [b.type, version, b.commit.map { String($0.prefix(8)) }, b.env].compactMap { $0 }.filter { !$0.isEmpty }
        guard !parts.isEmpty else { return nil }
        return (step.buildTested ? "Build QA tested: " : "Planned build (QA has not named the one it tested): ") + parts.joined(separator: " · ")
    }

    /// "Coverage: 3 validated of 5 wanted (1 shared) · 2 drafts" (web `ProofPack`).
    static func coverageLine(_ c: WorkflowProofDto.Coverage) -> String {
        "Coverage: \(c.validated) validated" + (c.threshold > 0 ? " of \(c.threshold) wanted" : "")
            + (c.shared > 0 ? " (\(c.shared) shared)" : "") + (c.draft > 0 ? " · \(c.draft) \(c.draft == 1 ? "draft" : "drafts")" : "")
    }

    /// The first 16 screenshots of the proof, each one time: two scenarios can share a picture.
    static func pictures(_ proof: WorkflowProofDto) -> [WorkflowProofDto.Frame] {
        var seen: Set<String> = []
        let all = platforms(proof).flatMap(\.steps).flatMap(\.frames).filter { !$0.id.isEmpty && seen.insert($0.id).inserted }
        return Array(all.prefix(16))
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

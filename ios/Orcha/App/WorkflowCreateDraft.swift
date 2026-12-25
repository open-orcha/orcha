import Foundation
import Observation

/// The draft of "New workflow" (Android: `WorkflowCreateDraft`). It lives in the app's memory for one
/// project and one person, also when the screen is closed. Nothing is on the server before the save.
@MainActor
@Observable
final class WorkflowCreateDraft {
    struct Objective: Identifiable, Equatable {
        let id: Int
        var title = "" { didSet { title.cut(200) } }
        var doneWhen = "" { didSet { doneWhen.cut(4000) } }
    }

    struct Route: Equatable {
        let outcome: String
        var destination = "next"
        /// The step of "Go to: …".
        var step: String?
    }

    struct Step: Identifiable, Equatable {
        /// The name of the step in the request.
        let id: String
        var title = "" { didSet { title.cut(200) } }
        var doneWhen = "" { didSet { doneWhen.cut(4000) } }
        var instructions = "" { didSet { instructions.cut(4000) } }
        var assignee: String?
        var dependsOn: [String] = []
        var outcomes: [String] = []
        var routes: [Route] = []
        /// Change it with `choose(_:for:)`: each kind has its own outcomes.
        fileprivate(set) var kind = WorkflowStepKind.agent
        fileprivate(set) var qaWork = "check"
        /// A QA step: "ios", "android" or "web"; nil: any.
        var platform: String?
        /// A watch step: a command or a web address that answers with the status.
        var source = "" { didSet { source.cut(2000) } }
        /// The states that end a watch step, with commas.
        var doneStates = "done, live"

        var states: [String] {
            doneStates.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                .reduce(into: []) { if !$0.contains($1) { $0.append($1) } }
        }

        var name: String { WorkflowUx.isBlank(title) ? "Untitled step" : title }
    }

    struct Group: Equatable {
        var name = "Review loop" { didSet { name.cut(80) } }
        var members: [String] = []
        var review: String?
        var exit = ""
        var maxRounds = 5
        /// nil: the owner of the workflow.
        var escalation: String?
        var stopsEarly = true
    }

    enum Page: Int, CaseIterable {
        case goal, steps, review
        var label: String { ["1. Goal", "2. Steps", "3. Review"][rawValue] }
    }

    static let mostObjectives = 50, mostSteps = 200, mostOutcomes = 8, mostMembers = 10
    static let suggestions = ["Pass", "Changes requested", "Blocked"]
    /// What can come after an outcome; "step" stands for each other step.
    static let destinations = [("next", "Next step"), ("step", "A step…"), ("return", "Back to the step under review"),
                               ("ask_owner", "Ask the owner"), ("exit_group", "Exit the repeat group"), ("stop", "End of route")]

    /// The project and the person that the draft belongs to.
    let project: String
    let person: String?
    /// One key for the draft: a second save of it cannot make a second workflow.
    let key = WorkflowWrite.newKey()

    var page = Page.goal
    // The check first: a set in `didSet` of an observed class runs `didSet` again.
    var title = "" { didSet { if title.count > 200 { title.cut(200) } } }
    var goal = "" { didSet { if goal.count > 4000 { goal.cut(4000) } } }
    var mode = "serial"
    var objectives: [Objective] = []
    var steps = [Step(id: "s1")]
    var group: Group?

    private(set) var reviewing = false
    /// Why the server refused the draft.
    private(set) var problem: String?
    private var answer: (preview: WorkflowPreviewDto, of: WorkflowDraftBody)?
    private var nextStep = 2
    private var nextObjective = 1

    init(project: String, person: String?) {
        self.project = project
        self.person = person
    }

    // MARK: the pages

    var goalReady: Bool { !WorkflowUx.isBlank(title) && !WorkflowUx.isBlank(goal) }
    var stepsReady: Bool {
        !steps.isEmpty && steps.allSatisfy { !WorkflowUx.isBlank($0.title) && ($0.kind != .watch || !WorkflowUx.isBlank($0.source) && !$0.states.isEmpty) }
    }

    /// The answer of the server for the draft as it is now. A change after the review makes it void.
    var preview: WorkflowPreviewDto? { answer.flatMap { $0.of == body ? $0.preview : nil } }
    var reviewed: Bool { preview?.blockers.isEmpty == true }

    // MARK: objectives and steps

    func addObjective() {
        guard objectives.count < Self.mostObjectives else { return }
        objectives.append(Objective(id: nextObjective))
        nextObjective += 1
    }

    func addStep() {
        guard steps.count < Self.mostSteps else { return }
        steps.append(Step(id: "s\(nextStep)"))
        nextStep += 1
    }

    func step(_ id: String?) -> Step? { steps.first { $0.id == id } }

    func hasDependents(_ step: Step) -> Bool { steps.contains { $0.dependsOn.contains(step.id) } }

    func remove(_ step: Step) {
        guard !hasDependents(step), steps.count > 1 else { return }
        steps.removeAll { $0.id == step.id }
        leaveGroup(step.id)
    }

    /// Why `step` cannot wait for `other`, or nil.
    func reason(_ step: Step, _ other: String) -> String? {
        if step.dependsOn.contains(other) { return nil }
        if step.dependsOn.count >= WorkflowUx.mostPrerequisites { return "At most 3 prerequisites" }
        let waits = WorkflowUx.reaches(step.id, from: other) { id in self.step(id)?.dependsOn ?? [] }
        return waits ? "Would create a cycle" : nil
    }

    private func change(_ id: String, _ edit: (inout Step) -> Void) {
        if let i = steps.firstIndex(where: { $0.id == id }) { edit(&steps[i]) }
    }

    func toggle(_ other: String, for step: Step) {
        guard reason(step, other) == nil else { return }
        change(step.id) { s in
            if s.dependsOn.contains(other) { s.dependsOn.removeAll { $0 == other } } else { s.dependsOn.append(other) }
        }
    }

    // MARK: step types

    /// The outcomes of a kind, and where each one leads at first (the web's "Add a step").
    private static func outcomes(of kind: WorkflowStepKind, qa: String) -> [(name: String, kind: String?, to: String)] {
        switch kind {
        case .agent: []
        case .person, .watch: [("done", "success", "next")]
        case .gate: [("go", "success", "next"), ("no_go", "failure", "stop")]
        // The server's own outcomes of a triage.
        case .qa where qa == "triage": [("fix", nil, "ask_owner"), ("clear", nil, "next"), ("needs_person", nil, "ask_owner")]
        case .qa: [("pass", "success", "next"), ("fail", "failure", "ask_owner")]
        }
    }

    /// "Done when" of a step that the person left empty.
    static func doneWhen(_ kind: WorkflowStepKind) -> String? {
        switch kind {
        case .agent: nil
        case .gate: "You chose Go or No-go."
        case .person: "You did it and said so."
        case .watch: "The status says done."
        case .qa: "Its proof is posted."
        }
    }

    /// Another kind has other outcomes, so the ones of the step go away.
    func choose(_ kind: WorkflowStepKind, for step: Step, qa: String = "check") {
        guard step.kind != kind || step.qaWork != qa else { return }
        change(step.id) { s in
            s.kind = kind
            s.qaWork = qa
            if kind.hasNoAgent { s.assignee = nil }
            let outcomes = Self.outcomes(of: kind, qa: qa)
            s.outcomes = outcomes.map(\.name)
            s.routes = outcomes.map { Route(outcome: $0.name, destination: $0.to) }
        }
        if group?.review == step.id { group?.exit = Self.outcomes(of: kind, qa: qa).first?.name ?? "" }
    }

    // MARK: outcomes

    func toggle(outcome: String, of step: Step) {
        change(step.id) { s in
            if s.outcomes.contains(outcome) {
                s.outcomes.removeAll { $0 == outcome }
                s.routes.removeAll { $0.outcome == outcome }
            } else if s.outcomes.count < Self.mostOutcomes {
                s.outcomes.append(outcome)
                s.routes.append(Route(outcome: outcome))
            }
        }
    }

    func add(outcome text: String, to step: Step) {
        let outcome = String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(40))
        guard !outcome.isEmpty, !step.outcomes.contains(outcome) else { return }
        toggle(outcome: outcome, of: step)
    }

    func route(_ outcome: String, of step: Step, to destination: String, step target: String? = nil) {
        change(step.id) { s in
            guard let i = s.routes.firstIndex(where: { $0.outcome == outcome }) else { return }
            s.routes[i].destination = destination
            s.routes[i].step = target
        }
    }

    func label(_ route: Route) -> String {
        let name = Self.destinations.first { $0.0 == route.destination }?.1 ?? ""
        guard route.destination == "step", let id = route.step else { return name }
        return "\(name): \(step(id)?.title ?? "?")"
    }

    // MARK: the repeat group

    func toggleMember(_ id: String) {
        guard let members = group?.members else { return }
        if members.contains(id) { leaveGroup(id) } else if members.count < Self.mostMembers { group?.members.append(id) }
    }

    private func leaveGroup(_ id: String) {
        group?.members.removeAll { $0 == id }
        if group?.review == id { group?.review = nil }
    }

    /// The first outcome of the review step ends the loop until the person takes another one.
    func choose(review: Step) {
        group?.review = review.id
        group?.exit = review.outcomes.first ?? ""
    }

    func rounds(_ change: Int) {
        if let rounds = group?.maxRounds { group?.maxRounds = min(20, max(1, rounds + change)) }
    }

    // MARK: the server

    var body: WorkflowDraftBody {
        func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
        let goals = objectives.filter { !WorkflowUx.isBlank($0.title) }
            .map { WorkflowDraftBody.Objective(title: trimmed($0.title), criteria: trimmed($0.doneWhen)) }
        let tasks = steps.map { s in
            let kinds = Self.outcomes(of: s.kind, qa: s.qaWork)
            return WorkflowDraftBody.Step(
                client_key: s.id, title: trimmed(s.title), description: WorkflowWrite.clean(s.instructions),
                definition_of_done: WorkflowWrite.clean(s.doneWhen) ?? Self.doneWhen(s.kind), assignee_id: s.assignee,
                depends_on: s.dependsOn.isEmpty ? nil : s.dependsOn,
                outcomes: s.outcomes.isEmpty ? nil : s.outcomes.map { name in .init(name: name, kind: kinds.first { $0.name == name }?.kind) },
                routes: s.routes.isEmpty ? nil : s.routes.map {
                    .init(outcome: $0.outcome, destination: $0.destination, destination_task: $0.destination == "step" ? $0.step : nil)
                }, step: Self.spec(s), qa: s.kind == .qa ? .init(kind: s.qaWork, platform: s.platform, focus: trimmed(s.title)) : nil)
        }
        let groups = group.flatMap { g in
            g.review.map { review in
                [WorkflowDraftBody.Group(name: trimmed(g.name), member_tasks: g.members, review_task: review, exit_outcome: g.exit,
                                         max_rounds: g.maxRounds, escalation_owner_id: g.escalation,
                                         stall_rule: g.stopsEarly ? "findings_and_artifact" : "off")]
            }
        }
        return WorkflowDraftBody(title: trimmed(title), goal: trimmed(goal), execution_mode: mode, objectives: goals.isEmpty ? nil : goals,
                                 tasks: tasks, repeat_groups: groups)
    }

    private static func spec(_ s: Step) -> WorkflowDraftBody.Kind? {
        switch s.kind {
        case .agent: return nil
        case .person, .qa: return .init(kind: s.kind.rawValue)
        case .gate: return .init(kind: s.kind.rawValue, gate: .init())
        case .watch:
            let source = s.source.trimmingCharacters(in: .whitespacesAndNewlines)
            let isAddress = source.lowercased().hasPrefix("http://") || source.lowercased().hasPrefix("https://")
            return .init(kind: s.kind.rawValue, watch: .init(adapter: isAddress ? .init(http: source) : .init(command: source),
                                                             state_map: Dictionary(uniqueKeysWithValues: s.states.map { ($0, "done") })))
        }
    }

    /// "Review draft": the server checks the draft. It saves nothing.
    func review(_ ask: (WorkflowDraftBody) async throws -> WorkflowPreviewDto) async {
        guard !reviewing, goalReady, stepsReady else { return }
        let sent = body
        reviewing = true
        do {
            answer = (try await ask(sent), sent)
            problem = nil
        } catch {
            problem = WorkflowPageModel.message(error)
        }
        reviewing = false
    }

    var write: WorkflowWrite { .create(project, body, digest: preview?.previewDigest, key: key) }
}

private extension String {
    /// A field takes this many characters; more are left out.
    mutating func cut(_ most: Int) { if count > most { self = String(prefix(most)) } }
}

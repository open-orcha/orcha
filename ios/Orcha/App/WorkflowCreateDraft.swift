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
        /// The step of "Go to: …" and of "Send back to …".
        var step: String?
    }

    /// One place that an outcome can lead to.
    struct Choice: Identifiable, Equatable {
        let destination: String
        var step: String?
        let text: String
        var id: String { destination + ":" + (step ?? "") }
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
        /// Change its kind with `choose(_:for:)`: each kind has its own outcomes.
        var type = WorkflowUx.StepType()
        var kind: WorkflowStepKind { type.kind }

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
    /// The words of a route that lost its place.
    static let lostRoute = "Choose where this goes…"

    /// The project and the person that the draft belongs to.
    let project: String
    let person: String?
    /// One key for the draft: a second save of it cannot make a second workflow.
    let key = WorkflowWrite.newKey()

    var page = Page.goal
    // The check first: a set in `didSet` of an observed class runs `didSet` again.
    var title = "" { didSet { if title.unicodeScalars.count > 200 { title.cut(200) } } }
    var goal = "" { didSet { if goal.unicodeScalars.count > 4000 { goal.cut(4000) } } }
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

    var goalReady: Bool { !WorkflowUx.isBlank(title) && !WorkflowUx.isBlank(goal) && objectives.allSatisfy { missing($0) == nil } }
    /// What an objective still needs. The server takes one only with both texts; one with neither is not sent.
    func missing(_ objective: Objective) -> String? {
        switch (WorkflowUx.isBlank(objective.title), WorkflowUx.isBlank(objective.doneWhen)) {
        case (true, false): "Give this objective a title."
        case (false, true): "Say when this objective is done."
        default: nil
        }
    }
    var stepsReady: Bool {
        !steps.isEmpty && steps.allSatisfy { !WorkflowUx.isBlank($0.title) && $0.type.isComplete } && missingInGroup.isEmpty && !hasLostRoute
    }

    /// The parts of the repeat group that the server needs.
    enum GroupPart { case name, members, review, exit }
    /// What the repeat group still needs, at its place on the card: the server refuses a group without it (row 468).
    var missingInGroup: [GroupPart: String] {
        guard let group else { return [:] }
        var lines: [GroupPart: String] = [:]
        if WorkflowUx.isBlank(group.name) { lines[.name] = "Name the repeat group." }
        if group.members.count == 1 { lines[.members] = "Tick at least 2 steps." }
        if let review = step(group.review) {
            if review.outcomes.isEmpty { lines[.exit] = "Give the review step an outcome first." }
            else if !review.outcomes.contains(group.exit) { lines[.exit] = "Choose the outcome that ends the group." }
        } else {
            lines[.review] = group.members.isEmpty ? "Tick the steps in the group first." : "Choose the review step."
        }
        return lines
    }
    /// The outcome that ended the group is gone from its review step.
    var lostExit: Bool { group?.exit.isEmpty == false && missingInGroup[.exit] != nil }
    private var hasLostRoute: Bool { steps.contains { step in step.routes.contains { isLost($0, of: step) } } }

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

    /// Another kind has other outcomes, so the ones of the step go away.
    func choose(_ kind: WorkflowStepKind, for step: Step, qa: String = "check") {
        var type = step.type
        guard type.choose(kind, qa: qa) else { return }
        change(step.id) { s in
            s.type = type
            if kind.hasNoAgent { s.assignee = nil }
            s.outcomes = type.outcomes.map(\.name)
            s.routes = type.outcomes.map { Route(outcome: $0.name, destination: $0.to) }
        }
        if group?.review == step.id { group?.exit = type.outcomes.first?.name ?? "" }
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
        var outcome = text.trimmingCharacters(in: .whitespacesAndNewlines)
        outcome.cut(40)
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

    /// The routes that the server takes. "Go to" leads only to a step that waits for this one (row 470). Only the review
    /// step of the repeat group can send work back, to another step of the group, or end the group (row 469).
    private func canLead(_ step: Step, to destination: String, _ target: String?) -> Bool {
        let loop = group.flatMap { $0.review == step.id ? $0.members : nil }
        switch destination {
        case "step": return self.step(target)?.dependsOn.contains(step.id) == true
        case "return": return target != step.id && target.map { loop?.contains($0) == true } == true
        case "exit_group": return loop != nil
        default: return true
        }
    }

    private func text(_ destination: String, _ target: String?) -> String {
        switch destination {
        case "step": "Go to: \(step(target)?.name ?? "")"
        case "return": "Send back to \(step(target)?.name ?? "")"
        case "ask_owner": "Ask the owner"
        case "exit_group": "Exit the repeat group"
        case "stop": "End of route"
        default: "Next step"
        }
    }

    /// Where an outcome of `step` can lead.
    func choices(for step: Step) -> [Choice] {
        let all: [(String, String?)] = [("next", nil)] + steps.map { ("step", $0.id) } + steps.map { ("return", $0.id) }
            + [("ask_owner", nil), ("exit_group", nil), ("stop", nil)]
        return all.filter { canLead(step, to: $0.0, $0.1) }.map { Choice(destination: $0.0, step: $0.1, text: text($0.0, $0.1)) }
    }

    /// The group, its review step, the target or what it waits for changed, and the server would refuse the route now. It never
    /// becomes "Next step" by itself: the person chooses again.
    func isLost(_ route: Route, of step: Step) -> Bool { !canLead(step, to: route.destination, route.step) }

    func label(_ route: Route, of step: Step) -> String {
        if isLost(route, of: step) { return Self.lostRoute }
        return route.destination == "step" ? "A step…: \(self.step(route.step)?.name ?? "")" : text(route.destination, route.step)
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
            let kinds = s.type.outcomes
            return WorkflowDraftBody.Step(
                client_key: s.id, title: trimmed(s.title), description: WorkflowWrite.clean(s.instructions),
                definition_of_done: WorkflowWrite.clean(s.doneWhen) ?? s.type.doneWhen, assignee_id: s.assignee,
                depends_on: s.dependsOn.isEmpty ? nil : s.dependsOn,
                outcomes: s.outcomes.isEmpty ? nil : s.outcomes.map { name in .init(name: name, kind: kinds.first { $0.name == name }?.kind) },
                routes: s.routes.isEmpty ? nil : s.routes.map {
                    .init(outcome: $0.outcome, destination: $0.destination, destination_task: $0.step)
                }, step: s.type.spec, qa: s.type.qa(focus: trimmed(s.title)))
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
    /// A field takes this many code points, as the server counts them; more are left out.
    mutating func cut(_ most: Int) { if unicodeScalars.count > most { self = String(unicodeScalars.prefix(most)) } }
}

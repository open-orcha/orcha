import Foundation
import Observation

/// A person answers a step that waits for them: Go, No-go or Send back on a gate, the outcome of a
/// person step, or what happened on a watch that only a person can settle.
@MainActor
@Observable
final class WorkflowStepAnswerModel: WorkflowActionModel {
    struct Choice: Hashable {
        let id: String
        let title: String
    }

    private let opened: WorkflowTaskDto
    /// The step in the newest workflow.
    var task: WorkflowTaskDto { page.detail?.tasks.first { $0.id == opened.id } ?? opened }

    var choice: String?
    /// The step that a gate sends the work back to; nil: the first one.
    var target: String?
    private(set) var proof: WorkflowProofDto?
    private(set) var proofError: String?

    init(_ task: WorkflowTaskDto, page: WorkflowPageModel) {
        opened = task
        super.init(page: page)
        if choices.count == 1 { choice = choices.first?.id }
    }

    private var isGate: Bool { opened.kind == .gate }

    /// The steps of the gate's loop.
    var backTo: [WorkflowTaskDto] {
        let loop = page.detail?.repeatGroups.first { $0.reviewTask == opened.id }?.memberTasks.filter { $0 != opened.id } ?? []
        return loop.compactMap { id in page.detail?.tasks.first { $0.id == id } }
    }

    private var sendsTo: WorkflowTaskDto? { backTo.first { $0.id == target } ?? backTo.first }

    var choices: [Choice] {
        switch opened.kind {
        case .gate:
            let allowed = task.step?.gate?.choices ?? WorkflowStepDto.Gate().choices
            return [("go", "Go"), ("no_go", "No-go"), ("send_back", "Send back…")]
                .filter { allowed.contains($0.0) && ($0.0 != "send_back" || !backTo.isEmpty) }.map { Choice(id: $0.0, title: $0.1) }
        case .watch:
            return (task.watch?.outcomes ?? []).filter { state(for: $0) != nil }.map { Choice(id: $0, title: WorkflowUx.outcomeWord($0)) }
        case .person, .agent, .qa:
            return task.outcomes.isEmpty ? [Choice(id: "", title: "Done")] : task.outcomes.map { Choice(id: $0.name, title: WorkflowUx.sentence($0.name)) }
        }
    }

    /// A state of the outside world that leads to this outcome.
    private func state(for outcome: String) -> String? {
        (task.step?.watch?.stateMap ?? [:]).filter { $0.value == outcome }.keys.min()
    }

    private var ships: [WorkflowTaskDto] {
        WorkflowUx.released(by: task, in: page.detail?.tasks ?? []).filter { $0.step?.irreversible == true }
    }
    /// "App Store, Google Play": where the work goes after Go.
    var destination: String? {
        let places = ships.compactMap { $0.step?.outward }
        return places.isEmpty ? nil : places.reduce(into: [String]()) { if !$0.contains($1) { $0.append($1) } }.joined(separator: ", ")
    }

    /// The gate shows the proof of the newest work.
    var proofKey: Int? { isGate ? task.workRevision : nil }

    func readProof() async {
        guard isGate else { return }
        let asked = proofKey
        proofError = nil
        do {
            let fresh = try await page.readProof(gate: opened.id)
            if asked == proofKey { proof = fresh }
        } catch is CancellationError {
        } catch {
            if asked == proofKey { proofError = WorkflowPageModel.message(error) }
        }
    }

    // MARK: what the sheet says

    override var title: String {
        switch opened.kind {
        case .gate: "\(task.title): " + (choices.contains { $0.id == "send_back" } ? "Go, No-go or Send back" : "Go or No-go")
        case .watch: "\(task.title): only you can confirm this"
        case .person, .agent, .qa: task.title
        }
    }
    override var titleInBar: Bool { false }
    override var taskId: String? { opened.id }
    override var about: String {
        switch opened.kind {
        case .gate: "Nothing reaches a store or production before you say Go here."
        case .watch: task.watch?.needsOwner ?? ""
        case .person, .agent, .qa: task.definitionOfDone
        }
    }
    override var checks: Bool { false }
    override var danger: Bool { false }
    override var confirmLabel: String {
        switch (isGate, choice) {
        case (true, "no_go"): "Say No-go"
        case (true, "send_back"): "Send back"
        case (true, _): "Go"
        case (false, let id): choices.first { $0.id == id }?.title ?? "Save"
        }
    }
    private var needsReason: Bool {
        isGate && choice.map { (task.step?.gate?.requireReason ?? WorkflowStepDto.Gate().requireReason).contains($0) } == true
    }
    override var reasonLabel: String? {
        if opened.kind == .watch { return nil }
        return needsReason ? "Why? (required)" : "A note (optional)"
    }

    override var serverReason: String? {
        guard let w = page.detail, !WorkflowUx.mayAnswer(task, in: w, page.project?.humanAgentId) else { return nil }
        return "This step belongs to someone else."
    }
    override var fieldsHint: String? {
        guard let choice, choices.contains(where: { $0.id == choice }) else { return "Choose an answer." }
        if needsReason, !hasReason { return "Say why, so the team knows what to change." }
        if isGate, choice == "go", proof == nil { return proofError == nil ? "Assembling the proof…" : "Read the proof before you say Go." }
        return nil
    }

    override var notice: WorkflowSaves.Message? {
        switch (isGate, choice) {
        case (true, "go"):
            let next = ships.map(\.title).joined(separator: ", ")
            return .init("Go. \(next.isEmpty ? "The next steps" : next) \(ships.count == 1 ? "runs" : "run") now.")
        case (true, "no_go"): return .init("No-go. The release stops here; nothing reaches a store.")
        case (true, _): return .init("Sent back to \(sendsTo?.title ?? "the earlier step").")
        case (false, _): return .init("\(task.title): \(confirmLabel).")
        }
    }

    override func isOver(in fresh: WorkflowDto) -> Bool { fresh.tasks.first { $0.id == opened.id }.map { !WorkflowUx.asks($0) } ?? true }

    override func refused(_ error: WorkflowApiError) { Task { await page.refresh() } }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        guard let choice else { return nil }
        switch opened.kind {
        case .gate:
            return .decide(page.id, step: opened.id, choice: choice, reason: reason, backTo: choice == "send_back" ? sendsTo?.id : nil,
                           proof: proof?.digest, key: key)
        case .watch: return state(for: choice).map { .resolve(page.id, step: opened.id, state: $0, key: key) }
        case .person, .agent, .qa: return .decide(page.id, step: opened.id, outcome: choice.isEmpty ? nil : choice, reason: reason, key: key)
        }
    }
}

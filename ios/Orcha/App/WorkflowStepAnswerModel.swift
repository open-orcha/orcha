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
    /// The last proof that the server gave, and the state of the workflow that it is for.
    private var read: (proof: WorkflowProofDto, of: ProofKey)?
    private(set) var proofError: String?
    /// The proof of the work that the gate asks about now. The proof of an older round is never shown.
    var proof: WorkflowProofDto? { read.flatMap { $0.of.round == proofKey?.round ? $0.proof : nil } }
    /// Another step can add a finding: Go waits until the proof is read again.
    private var proofIsNew: Bool { read.map { $0.of == proofKey } ?? false }
    /// How many times a Go did not go because the proof was not the one that the person saw. It goes back
    /// to 0 when an answer goes out.
    private(set) var stops = 0
    var proofChanged: Bool { stops > 0 }
    /// The code of a proof also covers steps that this sheet does not show, so a person can look for a
    /// change that is not there. Then the line says what happened.
    private(set) var stopLine = ""
    static let changedLine = "The proof changed after you opened it. Read it again, then choose."
    static let movedOnLine = "Another step of this workflow moved on. The proof here is the same. Choose again."
    /// The proof that the person said Go to. The next proof that arrives is compared with it, also when the
    /// Go did not go out: the read failed, the person closed the sheet and came back, or the server refused.
    private var goSeen: WorkflowProofDto?
    /// Go reads the proof one more time. Nothing is on its way to the server yet, so the sheet can close.
    private var reading: Task<Void, Never>?
    var readsAgain: Bool { reading != nil }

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
            return [("go", "Go"), ("no_go", "No-go"), ("send_back", "Send back")]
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

    struct ProofKey: Hashable { let round: Int, revision: Int }
    /// The gate shows the proof of the newest work, and reads it again after each change of the workflow.
    var proofKey: ProofKey? { isGate ? ProofKey(round: task.workRevision, revision: page.detail?.revision ?? 0) : nil }

    func readProof() async {
        guard let asked = proofKey else { return }
        proofError = nil
        do {
            let fresh = try await page.readProof(gate: opened.id)
            guard asked == proofKey else { return }
            read = (fresh, asked)
            // Two reads can overlap: an error of the other one does not belong to this proof.
            proofError = nil
            // A Go that still reads compares by itself, after its own read.
            if !readsAgain { stopsGo() }
        } catch is CancellationError {
        } catch {
            guard asked == proofKey else { return }
            // An older proof never stays next to a Go that it does not belong to.
            read = nil
            proofError = WorkflowPageModel.message(error)
        }
    }

    /// The page does not follow the work by itself, and a Go can release to a store. So Go reads the
    /// workflow and the proof again first, and it goes only when the proof is the one that the person saw.
    override func confirm(leave: @escaping @MainActor () -> Void = {}) {
        guard isGate, choice == "go" else { return send(leave) }
        guard canConfirm, let proof else { return }
        goSeen = proof
        // No save is open now. An answer from before was refused, also when "Retry same request" sent it.
        sent = false
        let session = page.saves.session
        reading = Task {
            do {
                _ = try await page.readForCheck()
                await readProof()
            } catch is CancellationError {
                if !Task.isCancelled { reading = nil }
                return
            } catch {
                guard !Task.isCancelled else { return }
                read = nil
                proofError = WorkflowPageModel.message(error)
            }
            // The person closed the sheet, or wants to.
            guard !Task.isCancelled else { return }
            reading = nil
            // Another person answered the gate, or the sheet is closed.
            // An alert can open another project during the read: this Go is not for that one.
            guard isOpen, page.saves.session == session, proofError == nil, page.detail.map({ !isOver(in: $0) }) == true else { return }
            // The person chose another answer in the meantime: that one needs its own tap.
            if !stopsGo(), choice == "go" { send(leave) }
        }
    }

    /// True when the newest proof is not the one that the person said Go to. Then the sheet says so, and a
    /// second tap cannot send a Go for a proof that nobody read.
    @discardableResult private func stopsGo() -> Bool {
        // The same proof does not end the compare: the Go can still be on its way, and the server can refuse it.
        guard let seen = goSeen, proofIsNew, let proof, proof.digest != seen.digest else { return false }
        goSeen = nil
        var same = seen
        same.digest = proof.digest
        stopLine = same == proof ? Self.movedOnLine : Self.changedLine
        choice = nil
        stops += 1
        return true
    }

    /// An answer of this sheet is on its way, saved, or it got no reply.
    private var sent = false

    private func send(_ leave: @escaping @MainActor () -> Void) {
        guard canConfirm else { return }
        sent = true
        stops = 0
        goSeen = choice == "go" ? proof : nil
        super.confirm(leave: leave)
    }

    /// Close stops a Go that did not go out yet.
    override func willLeave() {
        guard let reading else { return }
        reading.cancel()
        self.reading = nil
        stopsGo()
    }

    /// The counts in the proof are not real.
    private var isDryRun: Bool { isGate && (page.detail?.dryRun == true || proof?.dryRun == true) }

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
        case .gate: (isDryRun ? "Dry run: the QA counts are canned; coverage is this project's real Quality data. " : "") + "Nothing reaches a store or production before you say Go here."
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
        case (true, "go"): "Go"
        case (true, _): "Save"
        case (false, let id): choices.first { $0.id == id }?.title ?? "Save"
        }
    }
    override var confirmIsRed: Bool { isGate && choice == "no_go" }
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
        if readsAgain { return "Reading the proof again…" }
        if needsReason, !hasReason { return "Say why, so the team knows what to change." }
        if isGate, choice == "go", !proofIsNew { return proofError == nil ? "Assembling the proof…" : "Read the proof before you say Go." }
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

    /// Another person was first: the sheet closes, and the person hears that their answer did not count.
    override func closedNotice(in fresh: WorkflowDto) -> WorkflowSaves.Message? {
        guard !sent else { return nil }
        let unsent = isGate && choice == "go" && readsAgain ? "Go" : nil
        return .init(WorkflowUx.closedLine(fresh.tasks.first { $0.id == opened.id }, unsent: unsent, me: page.project?.humanAgentId, nameOf: page.nameOf))
    }

    override func refused(_ error: WorkflowApiError) {
        sent = false
        Task { await page.refresh() }
    }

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

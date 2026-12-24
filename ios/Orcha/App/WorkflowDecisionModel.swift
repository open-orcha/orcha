import Foundation
import Observation

/// The owner decides what happens to a loop or a step that stopped (Android: `WorkflowDecisionSheet`).
/// It has no check: the sheet always shows the newest workflow of the page, and the change names it.
@MainActor
@Observable
final class WorkflowDecisionModel: WorkflowActionModel {
    typealias Choice = WorkflowDecisionCase.Choice

    private let opened: WorkflowDecisionCase
    /// The case in the newest workflow.
    var decision: WorkflowDecisionCase { page.detail.flatMap { w in w.tasks.first { $0.id == opened.task.id }.flatMap { WorkflowDecisionCase($0, in: w) } } ?? opened }

    private var chosen: Choice?
    /// A choice that the case does not have any more goes back to the first one. When the first one is
    /// off, the person chooses.
    var choice: Choice? {
        get {
            let choice = chosen.flatMap { decision.choices.contains($0) ? $0 : nil } ?? decision.choices.first
            return choice.flatMap { decision.offReason($0) == nil ? $0 : nil }
        }
        set { chosen = newValue }
    }
    private(set) var extra: Int
    var assignee: String?
    var outcome: String?
    /// What the last round started with.
    private(set) var previous: WorkflowRoundContextDto.Group?

    init?(_ task: WorkflowTaskDto, page: WorkflowPageModel) {
        guard let w = page.detail, let decision = WorkflowDecisionCase(task, in: w) else { return nil }
        opened = decision
        extra = decision.mayAllow(2) ? 2 : 1
        super.init(page: page)
    }

    func more(_ step: Int) { if decision.mayAllow(extra + step) { extra += step } }

    /// Another result of the step has another round.
    struct RoundKey: Equatable { let work: Int; let wait: String; let address: String?; let human: String? }
    var roundKey: RoundKey {
        RoundKey(work: decision.task.workRevision, wait: decision.wait, address: page.project?.baseUrl, human: page.project?.humanAgentId)
    }

    func readRound() async {
        let asked = roundKey
        guard decision.cardsTitle != nil, let round = try? await page.readRound(of: decision.task.id), asked == roundKey else { return }
        previous = round
    }

    // MARK: what the sheet says

    override var title: String { decision.title }
    override var titleInBar: Bool { false }
    override var about: String { decision.about }
    override var checks: Bool { false }
    override var danger: Bool { choice == .stop }
    override var confirmLabel: String { decision.action(choice, extra: extra) }
    override var reasonLabel: String? { choice == .resume ? "Note to the worker" : "Reason (shown in Activity)" }
    override var notice: WorkflowSaves.Message? { .init("Decision recorded") }

    override var serverReason: String? {
        page.project?.humanAgentId == page.detail?.ownerHumanId ? nil : "The workflow owner decides what happens next."
    }
    override var fieldsHint: String? {
        decision.problem(choice, extra: extra, assignee: assignee, outcome: outcome, note: hasReason)
    }

    override func isOver(in fresh: WorkflowDto) -> Bool {
        fresh.tasks.first { $0.id == opened.task.id }.flatMap(fresh.decisionWait) == nil
    }

    /// The next try is for the newest workflow.
    override func refused(_ error: WorkflowApiError) { Task { await page.refresh() } }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        choice.map {
            .decision(page.id, $0, task: opened.task.id, maxRounds: $0 == .raiseLimit ? decision.used + extra : nil,
                      assignee: $0 == .reassign ? assignee : nil, outcome: $0 == .pick ? outcome : nil,
                      note: reason, revision: revision, key: key)
        }
    }
}

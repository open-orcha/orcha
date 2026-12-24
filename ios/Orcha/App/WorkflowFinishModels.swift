import Foundation
import Observation

/// "Accept objective" and "Accept goal" (Android: `WorkflowAcceptanceSheet`): the person says why, and
/// ticks the tasks whose saved evidence shows it. It does not finish the workflow.
@MainActor
@Observable
final class WorkflowAcceptanceModel: WorkflowActionModel {
    /// nil: the goal.
    private let objectiveId: String?
    private let checklist: WorkflowMenuActionModel

    /// The ticked evidence, by task.
    private(set) var picks: [String: WorkflowEvidencePageDto.EvidenceSet] = [:]
    private(set) var pickError: String?
    /// The ticks whose evidence is on its way. A second tap takes one back.
    private var reading: [String: Int] = [:]
    @ObservationIgnored private var reads = 0
    func isReading(_ task: WorkflowTaskDto) -> Bool { reading[task.id] != nil }

    init(objective: String?, from checklist: WorkflowMenuActionModel) {
        objectiveId = objective
        self.checklist = checklist
        super.init(page: checklist.page)
    }

    var objective: WorkflowObjectiveDto? { page.detail?.objectives.first { $0.id == objectiveId } }
    var tasks: [WorkflowTaskDto] { page.detail.map(WorkflowUx.evidenceTasks) ?? [] }
    var hasEvidence: Bool { page.detail?.hasEvidence == true }
    private var picked: [(task: WorkflowTaskDto, set: WorkflowEvidencePageDto.EvidenceSet)] {
        page.detail?.tasks.compactMap { task in picks[task.id].map { (task, $0) } } ?? []
    }

    /// The tick waits for the evidence of the task: it stands for the exact files.
    func toggle(_ task: WorkflowTaskDto) async {
        pickError = nil
        if picks.removeValue(forKey: task.id) != nil || reading.removeValue(forKey: task.id) != nil { return }
        reads += 1
        let mine = reads
        reading[task.id] = mine
        let answer = await Task { () -> Result<WorkflowEvidencePageDto, Error> in
            do { return .success(try await page.readEvidence(of: task.id)) } catch { return .failure(error) }
        }.value
        guard reading[task.id] == mine else { return }
        reading[task.id] = nil
        switch answer {
        case let .success(evidence):
            let now = page.detail?.tasks.first { $0.id == task.id }
            if let set = now.flatMap({ WorkflowUx.usableEvidence(evidence, of: $0) }) {
                picks[task.id] = set
            } else {
                pickError = "Evidence missing or changed for \(task.title) — refresh the task or add evidence before accepting."
            }
        case let .failure(error):
            pickError = WorkflowPageModel.message(error)
        }
    }

    // MARK: what the sheet says

    override var back: WorkflowActionModel? { checklist }
    override var title: String { objectiveId == nil ? "Accept goal" : "Accept objective" }
    override var about: String {
        "This records acceptance against the selected task revisions and exact saved file versions. It does not finish the workflow."
    }
    override var reasonLabel: String? { "Why this is accepted" }
    override var inputs: Set<String>? { Set(picks.values.map(\.id)).union(["why:" + reason]) }
    override func isOver(in fresh: WorkflowDto) -> Bool { objectiveId.map { id in !fresh.objectives.contains { $0.id == id } } ?? false }

    override var serverReason: String? {
        page.detail.flatMap { WorkflowUx.acceptReason($0, objective: objectiveId, hasHuman: page.hasHuman) }
    }
    override var fieldsHint: String? {
        if !hasEvidence { return "Saved evidence must be available before acceptance." }
        // Without this, the acceptance would go out without the last tick.
        if !reading.isEmpty { return "Loading saved evidence…" }
        return hasReason && !picks.isEmpty ? nil : "Explain the decision and select the current saved evidence before reviewing."
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        let changed = picks.contains { id, set in
            fresh.tasks.first { $0.id == id }.map { $0.workRevision != set.workRevision || $0.currentEvidenceSetId != set.id } ?? true
        }
        return (serverReason ?? (changed ? "The selected evidence changed. Read the current saved evidence and select it again." : nil), fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        .accept(page.id, objective: objectiveId, why: reason, evidence: picked, revision: revision, key: key)
    }

    /// The checklist says it: the sheet covers the page.
    override var notice: WorkflowSaves.Message? { nil }
    override func saved() {
        page.sheet = .action(WorkflowMenuActionModel(.finish, page: page, accepted: objectiveId == nil ? "Goal accepted." : "Objective accepted."))
    }
}

/// "Resolve findings by owner decision" (Android: `WorkflowResolveSheet`): closes the open findings of
/// a review without another round.
@MainActor
@Observable
final class WorkflowResolveModel: WorkflowActionModel {
    private let review: String

    init(review: String, page: WorkflowPageModel) {
        self.review = review
        super.init(page: page)
    }

    override var title: String { "Resolve findings by owner decision" }
    override var titleInBar: Bool { false }
    override var taskId: String? { review }
    override var about: String {
        "Records that you closed the open review findings without another round. The findings stay in Review history beside your reason."
    }
    override var confirmLabel: String { "Resolve findings" }
    override var reasonLabel: String? { "Reason (shown in Activity)" }
    override var fieldsHint: String? { hasReason ? nil : "Write the reason first." }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        let task = fresh.tasks.first { $0.id == review }
        return (task.flatMap { WorkflowUx.taskReason(fresh, $0, "resolve_loop", hasHuman: page.hasHuman) }, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        .resolve(page.id, review: review, revision: revision, key: key, reason: reason)
    }
}

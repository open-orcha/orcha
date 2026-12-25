import Foundation
import Observation

/// "Review result" (Android: `WorkflowResultReviewSheet`): the person accepts the finished work of a
/// task, sends it back, or reports the outcome of a step with its findings.
@MainActor
@Observable
final class WorkflowResultReviewModel: WorkflowActionModel {
    enum Decision { case accept, reject, outcome }

    struct Finding: Identifiable {
        let id: Int
        var text: String { didSet { if let short = WorkflowActionModel.cut(text) { text = short } } }
    }

    /// The task in the newest workflow, and its saved evidence.
    let reader: WorkflowTaskModel
    var task: WorkflowTaskDto { reader.task ?? opened }
    private let opened: WorkflowTaskDto

    private(set) var decision: Decision
    private(set) var outcome: String?
    var findings: [Finding] = []
    @ObservationIgnored private var findingIds = 0
    /// The texts that came from the report of the step. A new report replaces that one, so they are in it.
    @ObservationIgnored private var reportedFindings: [String] = []
    /// Where the chosen outcome leads, from the last check.
    private(set) var preview: WorkflowRoutingPreviewDto?
    /// The evidence that the person ticked. Another set needs another tick.
    private var ticked: String?
    /// The result whose next step the server already applied: its outcome cannot change any more.
    private var appliedWork: Int?
    /// The task that the last check was for: the change names its work revision.
    private var checkedTask: WorkflowTaskDto?

    init(_ task: WorkflowTaskDto, page: WorkflowPageModel) {
        opened = task
        reader = page.task(task.id)
        // The step reported its outcome itself: the person only accepts or sends back.
        decision = task.reportedOutcome == nil && page.detail.map { WorkflowUx.canReport($0, task) } == true ? .outcome : .accept
        super.init(page: page)
        takeFindings(of: task)
    }

    // MARK: the saved evidence

    var current: WorkflowEvidencePageDto.EvidenceSet? {
        reader.evidence.flatMap { page in page.sets.first { $0.id == page.currentSetId ?? task.currentEvidenceSetId } }
    }
    /// The evidence that an acceptance can name.
    var saved: WorkflowEvidencePageDto.EvidenceSet? { current?.state == "saved" ? current : nil }
    var usesEvidence: Bool { saved != nil && saved?.id == ticked }
    func toggleEvidence() { ticked = usesEvidence ? nil : saved?.id }

    var evidenceWarning: String? {
        guard reader.evidence != nil else { return nil }
        return switch current?.state {
        case nil: "No saved evidence for the current result yet."
        case "pending": "Evidence is still saving. Wait before accepting."
        case "missing": "The current result's evidence is missing. Replace it before accepting."
        default: nil
        }
    }

    // MARK: the decision

    /// The sheet has a part for the outcome.
    var showsOutcomes: Bool {
        appliedWork != task.workRevision && page.detail.map { WorkflowUx.usesOutcomes($0, task) } == true
    }
    var canReport: Bool { showsOutcomes && page.detail.map { WorkflowUx.canReport($0, task) } == true }

    /// Another choice needs a new preview.
    func choose(_ next: Decision, outcome name: String? = nil) {
        decision = next
        if let name { outcome = name }
        preview = nil
    }

    func addFinding(_ text: String = "") {
        findingIds += 1
        findings.append(Finding(id: findingIds, text: text))
    }

    /// The findings start with the reported ones. A newer report replaces them, but not what the person wrote.
    private func takeFindings(of task: WorkflowTaskDto) {
        let texts = task.reportedOutcome?.findings.map(\.text) ?? []
        guard texts != reportedFindings, findings.map(\.text) == reportedFindings else { return }
        reportedFindings = texts
        findings = []
        texts.forEach { addFinding($0) }
    }

    override var title: String { "Review result: \(task.title)" }
    override var titleInBar: Bool { false }
    override var about: String {
        "This decision is about the finished result, separate from its plan approval. Accepting a result never finishes the workflow."
    }
    override var taskId: String? { opened.id }
    override var danger: Bool { decision == .reject }
    override var reasonLabel: String? { decision == .reject ? "What needs to change" : "Note (optional)" }
    override var checkLabel: String { "Review decision" }
    override var checkedNote: String? { nil }

    override var confirmLabel: String {
        switch decision {
        case .accept: "Accept result"
        case .reject: "Request changes"
        case .outcome: "Report \(outcome.map(WorkflowUx.sentence) ?? "outcome")"
        }
    }

    /// The findings of the report are no text of the person.
    override var isDirty: Bool {
        func written(_ texts: [String]) -> [String] { texts.filter { !WorkflowUx.isBlank($0) } }
        return super.isDirty || written(findings.map(\.text)) != written(reportedFindings)
    }

    override var fieldsHint: String? {
        switch decision {
        case .accept:
            if saved == nil { return "Wait for evidence to finish saving before accepting." }
            // Without an outcome the next step does not start: the workflow stops for its owner.
            if canReport, task.reportedOutcome == nil {
                return "Choose this step’s outcome before accepting. Its rule decides what happens next."
            }
            return usesEvidence ? reason(against: "accept") : "Tick “Use current saved evidence” to accept."
        case .reject:
            return hasReason ? reason(against: "reject") : "Write what needs to change."
        case .outcome:
            // The outcomes left the screen after this choice: another check does not bring them back.
            guard canReport else {
                if task.reportedOutcome?.applied == true { return "This result's next step was already applied." }
                return reason(against: "reject") ?? "Choose a decision."
            }
            guard let outcome else { return "Choose an outcome." }
            return preview?.outcome == outcome ? nil : "Review the decision first."
        }
    }

    private func reason(against action: String) -> String? {
        page.detail.flatMap { WorkflowUx.taskReason($0, task, action, hasHuman: page.hasHuman) }
    }

    override var notice: WorkflowSaves.Message? {
        switch decision {
        case .accept: .init("Result accepted")
        case .reject: .init("Changes requested")
        case .outcome: .init("Outcome reported")
        }
    }

    /// Reads the workflow and the evidence again, and for an outcome also where it leads.
    override func ask() async throws -> (problem: String?, revision: Int) {
        let picked = decision == .outcome ? outcome : nil
        let fresh = try await page.readForCheck()
        let asked = fresh.tasks.first { $0.id == opened.id } ?? opened
        async let evidence: Void = reader.readEvidence()
        if let picked {
            let answer = try await page.previewOutcome(picked, of: asked)
            if decision == .outcome, outcome == picked { preview = answer }
        }
        await evidence
        checkedTask = asked
        takeFindings(of: asked)
        return (nil, fresh.revision)
    }

    /// The next step of this result is already on its way: only the decision about the result is left.
    override func refused(_ error: WorkflowApiError) {
        guard error.code == "route_applied" else { return }
        appliedWork = checkedTask?.workRevision
        choose(.accept)
        Task { await page.refresh() }
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        guard let checkedTask else { return nil }
        let id = checkedTask.id, work = checkedTask.workRevision
        switch decision {
        case .accept:
            return saved.map { .accept(id, evidence: $0, work: work, revision: revision, key: key, reason: reason) }
        case .reject:
            return .reject(id, work: work, revision: revision, key: key, reason: reason)
        case .outcome:
            // The new report replaces the one of the step: without another note its note stays.
            let note = hasReason ? reason : checkedTask.reportedOutcome?.note ?? ""
            return outcome.map {
                .outcome(id, $0, findings: findings.map(\.text), note: note, work: work, revision: revision, key: key)
            }
        }
    }
}

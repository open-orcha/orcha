import Foundation
import Observation

/// "Record review outcome" (Android: `WorkflowReviewRoundSheet`): what a review found, on which saved
/// evidence, and maybe a fresh correction with the review of it.
@MainActor
@Observable
final class WorkflowReviewRoundModel: WorkflowActionModel {
    /// A task that the outcome adds.
    struct NewTask {
        /// The server knows the new task by this name when the request is sent again.
        let key = UUID().uuidString.lowercased()
        /// One line of 200 characters at most. The field wraps it, so a line break becomes a space.
        var title = "" {
            didSet {
                let line = title.components(separatedBy: .newlines).joined(separator: " ")
                let short = String(line.unicodeScalars.prefix(200))
                if short != title { title = short }
            }
        }
        var doneWhen = "" { didSet { if let short = WorkflowActionModel.cut(doneWhen) { doneWhen = short } } }
        var assignee: String?

        var isWritten: Bool { !WorkflowUx.isBlank(title) || !WorkflowUx.isBlank(doneWhen) }

        /// nil when something is missing.
        var body: WorkflowWrite.NewTask? {
            let title = title.trimmingCharacters(in: .whitespacesAndNewlines), doneWhen = doneWhen.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty, !doneWhen.isEmpty, let assignee else { return nil }
            return .init(client_key: key, title: title, definition_of_done: doneWhen, assignee_id: assignee)
        }
    }

    /// The name of a new sequence, the same for each try.
    private let newLoop = UUID().uuidString.lowercased()
    /// The revision that the person has seen.
    private var seen: Int?

    private(set) var sequence: WorkflowUx.ReviewSequence?
    private var chosenReview: String?
    /// The task that was reviewed, with its saved evidence.
    private(set) var reviewed: WorkflowTaskModel?
    var evidenceId: String?
    var outcome = WorkflowUx.ReviewOutcome.changes
    var pair = false
    var correction = NewTask()
    var next = NewTask()

    override init(page: WorkflowPageModel) {
        seen = page.detail?.revision
        super.init(page: page)
    }

    // MARK: the choices

    /// nil: a new sequence.
    func choose(_ next: WorkflowUx.ReviewSequence?) {
        sequence = next
        if let next { chosenReview = next.review }
        evidenceId = nil
    }

    var review: WorkflowTaskDto? { page.detail?.tasks.first { $0.id == chosenReview } }
    func chooseReview(_ task: String) { chosenReview = task }

    func chooseReviewed(_ task: String) {
        guard reviewed?.id != task else { return }
        reviewed = page.task(task)
        evidenceId = nil
    }

    /// The sets that can be reviewed, or nil until they are read.
    var sets: [WorkflowEvidencePageDto.EvidenceSet]? { reviewed?.evidence?.sets.filter { $0.state == "saved" } }
    private var evidence: WorkflowEvidencePageDto.EvidenceSet? { sets?.first { $0.id == evidenceId } }
    /// The outcome also adds two tasks.
    var addsPair: Bool { pair && outcome == .changes }

    // MARK: what the sheet says

    override var title: String { WorkflowUx.MenuAction.reviewRound.label }
    override var about: String { WorkflowUx.MenuAction.reviewRound.about }
    override var checkedNote: String? {
        guard checked else { return nil }
        return (addsPair ? "Two fresh tasks will be requested as one change, subject to workflow limits. Existing reviews are not reopened."
            : "Record the outcome without adding tasks.") + " Goal acceptance will need review again. This does not finish the workflow."
    }
    override var serverReason: String? {
        page.detail.flatMap { WorkflowUx.menuReason($0, .reviewRound, hasHuman: page.hasHuman) }
    }
    override var isDirty: Bool { super.isDirty || correction.isWritten || next.isWritten }
    override var fieldsHint: String? {
        if review == nil || reviewed?.task == nil || evidence == nil {
            return "Choose the review task, the task it reviewed and its current saved evidence."
        }
        return addsPair && (correction.body == nil || next.body == nil) ? "Give both new tasks a title, completion criteria and assignee." : nil
    }

    /// A workflow that changed is said one time. The page shows the change, so the next check counts.
    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        let changed = seen != nil && seen != fresh.revision
        seen = fresh.revision
        return (serverReason ?? (changed ? "The workflow changed. Refresh before confirming the review outcome." : nil), fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        guard let review, let reviewed, let evidence else { return nil }
        let pair = addsPair ? correction.body.flatMap { fix in next.body.map { (correction: fix, next: $0) } } : nil
        return .reviewRound(page.id, loop: sequence?.id ?? newLoop, review: review.id, reviewed: reviewed.id, evidence: evidence,
                            outcome: outcome.rawValue, pair: pair, revision: revision, key: key)
    }
}

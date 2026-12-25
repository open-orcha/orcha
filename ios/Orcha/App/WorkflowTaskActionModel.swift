import Foundation
import Observation

/// An action of one task (Android: `WorkflowTaskActionSheet`): Prepare, Retry, Put on hold, Release
/// holds, Stop, Send stop again and Release lost worker.
@MainActor
@Observable
final class WorkflowTaskActionModel: WorkflowActionModel {
    let action: WorkflowUx.TaskAction
    /// The task in the newest workflow, or as it was when the sheet opened.
    var task: WorkflowTaskDto { page.detail?.tasks.first { $0.id == opened.id } ?? opened }
    private let opened: WorkflowTaskDto

    /// Prepare: what done means. It is the text of the task until the person changes it, also when
    /// another person saves a newer text while the sheet is open.
    var doneWhen: String {
        get { typed ?? task.definitionOfDone }
        set { typed = Self.change(newValue, from: task.definitionOfDone) }
    }
    private var typed: String?
    /// Prepare and Retry: who does the task. It follows the task like the text. For a retry nil keeps
    /// the assignment.
    var assignee: String? {
        get { chosen ?? task.assigneeIds.first }
        set { chosen = newValue == task.assigneeIds.first ? nil : .some(newValue) }
    }
    private var chosen: String??
    /// Release holds: the ticked holds, and what the last check said about them. A ticked hold that
    /// the person cannot release any more has no row, so it does not count.
    var holds: Set<String> { ticked.intersection(releasable) }
    private var ticked: Set<String>
    private(set) var impact: WorkflowImpactDto?
    private var checkedHolds: Set<String>?
    /// Edit prerequisites: the ones of the newest task, with the ticks of this person on them. One that
    /// another person added stays until this person unticks it.
    var prerequisites: [String] {
        task.dependsOn.filter { !unticked.contains($0) } + added.filter { !task.dependsOn.contains($0) }
    }
    private var added: [String] = []
    private var unticked: Set<String> = []
    private var checkedPrerequisites: [String]?
    /// Submit outside result and Replace missing evidence. The two texts of a result go out as one.
    var result = "" { didSet { if result.unicodeScalars.count > 1900 { result = String(result.unicodeScalars.prefix(1900)) } } }
    var evidence = "" {
        didSet {
            let most = action == .addEvidence ? 4000 : 1900
            if evidence.unicodeScalars.count > most { evidence = String(evidence.unicodeScalars.prefix(most)) }
        }
    }
    var producedBy = "" { didSet { if producedBy.unicodeScalars.count > 200 { producedBy = String(producedBy.unicodeScalars.prefix(200)) } } }
    /// Release lost worker: the person knows that the worker can still run.
    var riskAccepted = false
    /// The task that the last check was for: the change names its work revision.
    private var checkedTask: WorkflowTaskDto?

    init(_ action: WorkflowUx.TaskAction, of task: WorkflowTaskDto, page: WorkflowPageModel) {
        self.action = action
        opened = task
        ticked = Set(WorkflowUx.releasableHolds(task))
        super.init(page: page)
    }

    override var title: String { WorkflowUx.label(action, of: task) }
    override var about: String { "\(task.title). \(action.about)" }
    override var danger: Bool { action.danger }

    override var reasonLabel: String? {
        switch action {
        case .prepare, .dependencies, .submitOutsideResult, .addEvidence: nil
        case .release: "Reason (optional)"
        case .retry, .hold, .stop, .reissueStop, .releaseLostWorker, .withdraw, .withdrawEvidence: "Reason"
        }
    }

    override var serverReason: String? {
        page.detail.flatMap { WorkflowUx.taskReason($0, task, action, hasHuman: page.hasHuman) }
    }

    override var fieldsHint: String? {
        if tooMany { return "At most \(WorkflowUx.mostPrerequisites) prerequisites. Untick one first." }
        return complete ? nil : Self.fillIn
    }
    /// Another person can add a prerequisite while this person ticks up to the limit.
    private var tooMany: Bool { action == .dependencies && prerequisites.count > WorkflowUx.mostPrerequisites }

    override var isDirty: Bool {
        super.isDirty || typed != nil || chosen != nil || !added.isEmpty || !unticked.isEmpty
            || [result, evidence, producedBy].contains { !WorkflowUx.isBlank($0) }
    }

    private var complete: Bool {
        switch action {
        case .prepare: !doneWhen.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && (assignee != nil || task.kind.hasNoAgent)
        case .retry, .hold, .stop, .reissueStop, .withdraw: hasReason
        case .withdrawEvidence: hasReason && task.outsideResultId != nil
        // Another tick after the check needs a new check.
        case .dependencies: prerequisites == checkedPrerequisites && prerequisites != task.dependsOn
        case .submitOutsideResult:
            !WorkflowUx.isBlank(result) && !WorkflowUx.isBlank(evidence) && result.unicodeScalars.count + evidence.unicodeScalars.count <= 3950
        case .addEvidence: !WorkflowUx.isBlank(evidence) && task.evidenceState == "missing"
        case .releaseLostWorker: hasReason && riskAccepted && task.displayState.releaseAvailable
        case .release:
            // Another tick after the check needs a new check, and so does a refused release.
            !holds.isEmpty && holds == checkedHolds
                && impact?.tasks.contains { $0.selected && ($0.resultingStatus == "refused" || $0.refusal != nil) } == false
        }
    }

    /// The holds in the order of the server.
    var releasable: [String] { WorkflowUx.releasableHolds(task) }
    func toggle(_ hold: String) { ticked.formSymmetricDifference([hold]) }

    func isPrerequisite(_ other: WorkflowTaskDto) -> Bool { prerequisites.contains(other.id) }
    func prerequisiteReason(_ other: WorkflowTaskDto) -> String? {
        isPrerequisite(other) ? nil : WorkflowUx.prerequisiteReason(task, other, all: page.detail?.tasks ?? [], chosen: prerequisites)
    }
    func togglePrerequisite(_ other: WorkflowTaskDto) {
        checkedPrerequisites = nil
        let saved = task.dependsOn.contains(other.id)
        if isPrerequisite(other) {
            added.removeAll { $0 == other.id }
            if saved { unticked.insert(other.id) }
        } else {
            unticked.remove(other.id)
            if !saved { added.append(other.id) }
        }
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        guard action == .release else {
            let asked = (added, unticked)
            let fresh = try await page.readForCheck()
            checkedTask = task
            if serverReason == nil, asked == (added, unticked) { checkedPrerequisites = prerequisites }
            return (serverReason, fresh.revision)
        }
        let asked = holds
        let answer = try await page.readImpact("release-check", tasks: [opened.id], holds: asked.sorted())
        impact = answer.impact
        checkedHolds = asked
        checkedTask = task
        return (nil, answer.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        guard let checkedTask else { return nil }
        let id = checkedTask.id, work = checkedTask.workRevision
        // Only what the person changed: the other fields stay as the newest task has them. Someone who
        // already has the task is not a new assignee.
        let other = (chosen ?? nil).flatMap { checkedTask.assigneeIds.contains($0) ? nil : $0 }
        switch action {
        case .release:
            return .release(page.id, task: id, work: impact?.taskRevisions[id] ?? work, holds: holds.sorted(),
                            revision: revision, key: key, reason: reason)
        case .prepare:
            let text = typed?.trimmingCharacters(in: .whitespacesAndNewlines)
            return .task(id, action, work: work, revision: revision, key: key, reason: "",
                         doneWhen: text == checkedTask.definitionOfDone ? nil : text, assignee: other)
        case .retry:
            return .task(id, action, work: work, revision: revision, key: key, reason: reason, assignee: other)
        case .dependencies:
            return .prerequisites(id, prerequisites, work: work, revision: revision, key: key)
        case .submitOutsideResult:
            return .outsideResult(id, result: result, evidence: evidence, producedBy: producedBy, work: work, revision: revision, key: key)
        case .withdrawEvidence:
            return checkedTask.outsideResultId.map { .withdrawOutsideResult(id, $0, work: work, revision: revision, key: key, reason: reason) }
        case .addEvidence:
            return .evidence(page.id, task: id, evidence, work: work, revision: revision, key: key)
        case .withdraw:
            return .withdraw(id, work: work, revision: revision, key: key, reason: reason)
        case .hold, .stop, .reissueStop, .releaseLostWorker:
            return .task(id, action, work: work, revision: revision, key: key, reason: reason)
        }
    }
}

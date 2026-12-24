import Foundation
import Observation

/// An action of one task (Android: `WorkflowTaskActionSheet`): Prepare, Retry, Put on hold, Release
/// holds, Stop, Send stop again and Release lost worker.
@MainActor
@Observable
final class WorkflowTaskActionModel: WorkflowActionModel, Identifiable {
    let action: WorkflowUx.TaskAction
    /// The task in the newest workflow, or as it was when the sheet opened.
    var task: WorkflowTaskDto { page.detail?.tasks.first { $0.id == opened.id } ?? opened }
    private let opened: WorkflowTaskDto

    /// Prepare: what done means. It is the text of the task until the person changes it, also when
    /// another person saves a newer text while the sheet is open.
    var doneWhen: String {
        get { typed ?? task.definitionOfDone }
        set { typed = newValue == task.definitionOfDone ? nil : newValue }
    }
    private var typed: String? { didSet { if let typed, let short = Self.cut(typed) { self.typed = short } } }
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
        case .prepare: nil
        case .release: "Reason (optional)"
        case .retry, .hold, .stop, .reissueStop, .releaseLostWorker: "Reason"
        }
    }

    override var serverReason: String? {
        page.detail.flatMap { WorkflowUx.taskReason($0, task, action, hasHuman: page.hasHuman) }
    }

    override var fieldsHint: String? { complete ? nil : Self.fillIn }

    private var complete: Bool {
        switch action {
        case .prepare: !doneWhen.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && assignee != nil
        case .retry, .hold, .stop, .reissueStop: hasReason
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

    override func ask() async throws -> (problem: String?, revision: Int) {
        guard action == .release else {
            let fresh = try await page.readForCheck()
            checkedTask = task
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
        case .hold, .stop, .reissueStop, .releaseLostWorker:
            return .task(id, action, work: work, revision: revision, key: key, reason: reason)
        }
    }

    override func close() { page.taskAction = nil }
}

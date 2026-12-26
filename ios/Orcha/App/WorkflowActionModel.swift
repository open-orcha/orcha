import Foundation
import Observation

/// One open action sheet (Android: `WorkflowActionSheet`). The person checks the action against the
/// newest workflow, then confirms it. Every try of one sheet has the same key, so the server saves
/// the change only one time. Each kind of action says what it checks and what it sends.
@MainActor
@Observable
class WorkflowActionModel: Identifiable {
    let page: WorkflowPageModel

    var reason = "" { didSet { if let short = Self.cut(reason) { reason = short } } }
    private(set) var checking = false
    private(set) var checkError: String?
    /// What the last check passed for. The change names its revision, so the server refuses the change
    /// when the workflow is newer than what the person checked. Then a new check is needed.
    private var passed: (revision: Int, inputs: Set<String>?, outdated: Int)?

    @ObservationIgnored private let key = WorkflowWrite.newKey()

    /// The text without the part that is too long for the server, or nil when it fits. The server
    /// counts code points: one flag or family emoji is more than one.
    nonisolated static func cut(_ text: String, _ limit: Int = 4000) -> String? {
        let scalars = text.unicodeScalars
        return scalars.count > limit ? String(scalars.prefix(limit)) : nil
    }

    /// What the person typed over the text of the server, or nil when it is the same text. A character
    /// that does not fit in a full text is no change.
    nonisolated static func change(_ text: String, from now: String, _ limit: Int = 4000) -> String? {
        let short = cut(text, limit) ?? text
        return short == now ? nil : short
    }

    init(page: WorkflowPageModel) { self.page = page }

    // MARK: what each action says

    var title: String { "" }
    /// A title that is too long for the bar is the heading in the sheet.
    var titleInBar: Bool { true }
    /// The task that the sheet is about: the sheet closes when the task leaves the workflow.
    var taskId: String? { nil }
    /// The newest workflow has nothing left that the sheet is about.
    func isOver(in fresh: WorkflowDto) -> Bool { taskId.map { id in !fresh.tasks.contains { $0.id == id } } ?? false }
    var about: String { "" }
    /// The text over the page when the sheet closes because of `fresh`, or nil.
    func closedNotice(in fresh: WorkflowDto) -> WorkflowSaves.Message? { nil }
    /// The action that this one was opened from: Close goes back to it.
    var back: WorkflowActionModel? { nil }
    /// It asks a second time before it sends the change.
    var danger: Bool { false }
    /// The confirm button is red.
    var confirmIsRed: Bool { danger }
    /// The button that sends the change, and the one that checks it.
    var confirmLabel: String { title }
    var checkLabel: String { "Check" }
    /// A sheet with no check: the change names the newest workflow of the page.
    var checks: Bool { true }
    /// The name of the reason field, or nil when the action has none.
    var reasonLabel: String? { nil }
    /// What the check depends on: another choice needs a new check.
    var inputs: Set<String>? { nil }
    /// Why the server does not allow the action now, or nil.
    var serverReason: String? { nil }
    /// Why the fields are not complete, or nil.
    var fieldsHint: String? { nil }
    /// The check: why the action is not possible, and the revision that the answer is for.
    func ask() async throws -> (problem: String?, revision: Int) { (nil, 0) }
    func write(revision: Int, key: String) -> WorkflowWrite? { nil }
    /// The server did not save the change; the sheet stays open with the reason.
    func refused(_ error: WorkflowApiError) {}
    /// The text over the page after the save, or nil when the next sheet says it.
    var notice: WorkflowSaves.Message? { .init("\(title) saved") }
    /// The server saved the change.
    func saved() { close() }
    /// The page closes too after the save.
    var closesPage: Bool { false }

    /// The person typed or ticked something: the sheet asks before it throws that away.
    var isDirty: Bool { hasReason }

    static let fillIn = "Fill in the fields above, then check again."

    // MARK: check, then confirm

    var hasReason: Bool { !reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private var saves: WorkflowSaves { page.saves }

    /// The sheet stays open while its save is on its way or unclear.
    var locked: Bool { saves.busy }
    var canCheck: Bool { !checking && !locked }
    var canConfirm: Bool { hint == nil && !locked }

    /// Why the confirm button is off, or nil.
    var hint: String? {
        if page.stale { return "Refresh the workflow before making changes." }
        if checks, !checked { return "Run the check first." }
        return serverReason ?? fieldsHint
    }

    var checked: Bool { passed.map { $0.inputs == inputs && $0.outdated == saves.outdated } ?? false }
    var checkedNote: String? { checked ? passed.map { "Checked against revision \($0.revision)." } : nil }

    func check() async {
        guard canCheck else { return }
        checking = true
        checkError = nil
        passed = nil
        let asked = inputs
        await Task {
            do {
                let answer = try await ask()
                checkError = answer.problem
                if answer.problem == nil { passed = (answer.revision, asked, saves.outdated) }
            } catch {
                checkError = WorkflowPageModel.message(error)
            }
        }.value
        checking = false
    }

    /// `leave` closes the page, for an action that takes the workflow out of the list.
    func confirm(leave: @escaping @MainActor () -> Void = {}) {
        guard canConfirm, let revision = checks ? passed?.revision : page.detail?.revision,
              let write = write(revision: revision, key: key) else { return }
        saves.send(write, label: title, notice: notice, refused: { [self] in refused($0) }) { [self] in
            saved()
            if closesPage { leave() }
        }
    }

    /// The person closes the sheet; it can still ask about a typed text.
    func willLeave() {}

    /// False after a swipe down too.
    var isOpen: Bool { page.isOpen(self) }

    func close() { page.close(self) }
}

/// An action of the workflow (Android: `WorkflowMenuSheet`).
@MainActor
@Observable
final class WorkflowMenuActionModel: WorkflowActionModel {
    let action: WorkflowUx.MenuAction
    /// Review start and Cancel workflow: what the last check said that the action will do.
    private(set) var impact: WorkflowImpactDto?
    /// Hide and Restore: what the last check said.
    private(set) var visibility: WorkflowVisibilityDto?
    /// Finish checklist: what the last check said.
    private(set) var completion: WorkflowCompletionDto?
    /// Finish checklist: what the person accepted just now.
    let accepted: String?
    /// Review start: the tasks that the person ticked, or nil for the ticks of the last check.
    private var picked: Set<String>?
    private var firstTicks: Set<String> = []

    init(_ action: WorkflowUx.MenuAction, page: WorkflowPageModel, accepted: String? = nil) {
        self.action = action
        self.accepted = accepted
        super.init(page: page)
    }

    override var title: String { action.label }
    override var about: String { action.about }
    override var danger: Bool { action.danger }
    override var closesPage: Bool { action == .hide }
    override var inputs: Set<String>? { picked }

    override var reasonLabel: String? {
        switch action {
        case .start, .pause, .resume: "Reason (optional)"
        case .cancel: "Reason"
        default: nil
        }
    }

    override var serverReason: String? {
        page.detail.flatMap {
            // Everybody can read the checklist, and the check is the same for everybody.
            action == .finish ? WorkflowUx.actionReason($0, "finish", hasHuman: page.hasHuman)
                : WorkflowUx.menuReason($0, action, hasHuman: page.hasHuman)
        }
    }

    override var fieldsHint: String? {
        switch action {
        case .start:
            if !unavailable.isEmpty { return "Remove unavailable selections first." }
            return released.isEmpty ? Self.fillIn : nil
        case .cancel: return hasReason ? nil : Self.fillIn
        // Finish: the check passes only when the server says that the workflow can finish.
        default: return nil
        }
    }

    override var notice: WorkflowSaves.Message? {
        switch action {
        case .hide: .init("Workflow hidden", restore: page.id)
        case .restore: .init("Workflow restored.")
        default: super.notice
        }
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        switch action {
        // The other actions have their own models (`WorkflowPageModel.choose`).
        case .pause, .resume, .reviewRound, .addTasks, .importTasks, .move, .settings, .transferOwner:
            let fresh = try await page.readForCheck()
            return (serverReason, fresh.revision)
        case .finish:
            completion = nil
            let fresh = try await page.readForCheck()
            let answer = try await page.readCompletion()
            completion = answer
            let blockers = answer.blockers.map(\.message).joined(separator: "\n")
            return (answer.canFinish ? nil : blockers.isEmpty ? "This workflow cannot finish yet." : blockers, fresh.revision)
        case .start:
            var answer = try await page.readImpact("start-check", tasks: picked?.sorted() ?? [])
            let tasks = page.detail?.tasks ?? []
            firstTicks = page.detail.map { WorkflowUx.firstTicks($0) } ?? []
            if selection.isEmpty {
                impact = answer.impact
                return (tasks.contains { WorkflowUx.canTick($0) } ? WorkflowUx.nothingTicked : WorkflowUx.nothingToRelease, answer.revision)
            }
            // With no tasks named, the server takes each prepared task, also one that a person holds.
            if selection != Set(answer.impact.tasks.filter(\.selected).map(\.id)) {
                answer = try await page.readImpact("start-check", tasks: selection.sorted())
            }
            impact = answer.impact
            return (nil, answer.revision)
        case .cancel:
            let answer = try await page.readImpact("cancellation-check")
            impact = answer.impact
            return (nil, answer.revision)
        case .hide, .restore:
            let answer = try await page.readVisibility()
            visibility = answer
            if action == .hide ? answer.canHide : answer.canRestore { return (nil, answer.revision) }
            let blockers = answer.blockers.map(\.message).joined(separator: "\n")
            return (blockers.isEmpty ? "Not available right now." : blockers, answer.revision)
        }
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        guard action == .start else {
            return .workflow(page.id, action.rawValue, revision: revision, key: key, reason: reason)
        }
        let tasks = Set(released.map(\.id))
        return .start(page.id, tasks: impact?.taskRevisions.filter { tasks.contains($0.key) } ?? [:],
                      revision: revision, key: key, reason: reason)
    }

    // MARK: the tick rows of Review start

    private var selection: Set<String> { picked ?? firstTicks }

    /// The ticked tasks: the confirm button is on only when Start can release each of them.
    private var released: [WorkflowImpactTaskDto] { (impact?.tasks ?? []).filter { isPicked($0) } }
    /// The ticked tasks that Start cannot release.
    var unavailable: [WorkflowImpactTaskDto] { released.filter { !canTick($0) } }

    func canTick(_ task: WorkflowImpactTaskDto) -> Bool { WorkflowUx.canTick(task, in: page.detail) }
    func isPicked(_ task: WorkflowImpactTaskDto) -> Bool { selection.contains(task.id) }
    func toggle(_ task: WorkflowImpactTaskDto) { picked = selection.symmetricDifference([task.id]) }
    func removeUnavailable() { picked = selection.subtracting(unavailable.map(\.id)) }
}

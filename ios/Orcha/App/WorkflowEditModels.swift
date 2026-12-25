import Foundation
import Observation

/// "Workflow settings" (Android: `WorkflowMenuSheet`): title, goal, how tasks run and the limits.
/// A field follows the newest workflow until the person changes it, also when another person saves
/// while the sheet is open (the rule of Prepare).
@MainActor
@Observable
final class WorkflowSettingsModel: WorkflowActionModel {
    private enum Field: String { case title, goal, mode, tasks, rounds, turns }
    /// What the person changed.
    private var typed: [Field: String] = [:]
    private let opened: WorkflowDto

    private func now(_ field: Field) -> String {
        let w = page.detail ?? opened
        switch field {
        case .title: return w.title
        case .goal: return w.goal
        case .mode: return w.executionMode
        case .tasks: return String(w.taskLimit)
        case .rounds: return String(w.roundLimit)
        case .turns: return String(w.turnAllowance)
        }
    }
    private subscript(_ field: Field) -> String {
        get { typed[field] ?? now(field) }
        set { typed[field] = newValue == now(field) ? nil : newValue }
    }

    var name: String { get { self[.title] } set { self[.title] = Self.cut(newValue, 200) ?? newValue } }
    var goal: String { get { self[.goal] } set { self[.goal] = Self.cut(newValue) ?? newValue } }
    var mode: String { get { self[.mode] } set { self[.mode] = newValue } }
    var taskLimit: String { get { self[.tasks] } set { self[.tasks] = Self.digits(newValue) } }
    var roundLimit: String { get { self[.rounds] } set { self[.rounds] = Self.digits(newValue) } }
    var turns: String { get { self[.turns] } set { self[.turns] = Self.digits(newValue) } }

    private static func digits(_ text: String) -> String { String(text.filter { $0.isASCII && $0.isNumber }.prefix(4)) }

    override init(page: WorkflowPageModel) {
        opened = page.detail ?? WorkflowDto()
        super.init(page: page)
    }

    /// The workflow counts agent turns.
    var countsTurns: Bool { page.detail?.semanticsVersion == 2 }

    override var title: String { WorkflowUx.MenuAction.settings.label }
    override var about: String { WorkflowUx.MenuAction.settings.about }
    override var reasonLabel: String? { "Reason" }
    override var inputs: Set<String>? { Set(typed.map { $0.key.rawValue + ":" + $0.value }) }
    override var isDirty: Bool { super.isDirty || !typed.isEmpty }
    override var serverReason: String? { page.detail.flatMap { WorkflowUx.menuReason($0, .settings, hasHuman: page.hasHuman) } }
    override var fieldsHint: String? {
        page.detail.flatMap {
            WorkflowUx.settingsProblem($0, title: name, goal: goal, reason: reason, limits: [taskLimit, roundLimit], turns: turns)
        }
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        return (serverReason ?? WorkflowUx.actionReason(fresh, "patch", hasHuman: page.hasHuman) ?? WorkflowUx.modeReason(fresh, mode: mode), fresh.revision)
    }

    /// Only what the person changed.
    override func write(revision: Int, key: String) -> WorkflowWrite? {
        // A text that is the same without its spaces is no change.
        func text(_ field: Field) -> String? { typed[field].flatMap { WorkflowWrite.clean($0) }.flatMap { $0 == now(field) ? nil : $0 } }
        func number(_ field: Field) -> Int? { text(field).flatMap { Int($0) }.flatMap { String($0) == now(field) ? nil : $0 } }
        return .settings(page.id, .init(title: text(.title), goal: text(.goal), execution_mode: text(.mode), task_limit: number(.tasks),
                                        round_limit: number(.rounds), turn_allowance: countsTurns ? number(.turns) : nil),
                         revision: revision, key: key, reason: reason)
    }

    func edit(_ objective: WorkflowObjectiveDto) { page.sheet = .action(WorkflowObjectiveModel(objective, from: self)) }
}

/// "Edit objective", from the link in Workflow settings.
@MainActor
@Observable
final class WorkflowObjectiveModel: WorkflowActionModel {
    private let settings: WorkflowSettingsModel
    private let opened: WorkflowObjectiveDto
    private var id: String { opened.id }
    /// The objective in the newest workflow. A field follows it until the person changes it.
    private var now: WorkflowObjectiveDto { page.detail?.objectives.first { $0.id == id } ?? opened }
    private var typedName: String?
    private var typedCriteria: String?
    var name: String {
        get { typedName ?? now.title }
        set { typedName = newValue == now.title ? nil : Self.cut(newValue, 200) ?? newValue }
    }
    var criteria: String {
        get { typedCriteria ?? now.criteria }
        set { typedCriteria = newValue == now.criteria ? nil : Self.cut(newValue) ?? newValue }
    }

    init(_ objective: WorkflowObjectiveDto, from settings: WorkflowSettingsModel) {
        self.settings = settings
        opened = objective
        super.init(page: settings.page)
    }

    /// The criteria that the server has now.
    var current: String { now.criteria }

    override var isDirty: Bool { super.isDirty || typedName != nil || typedCriteria != nil }
    override var back: WorkflowActionModel? { settings }
    override var title: String { "Edit objective" }
    override var confirmLabel: String { "Save objective" }
    override var about: String {
        "Changing this objective requires its acceptance and the goal acceptance to be reviewed again. Existing evidence stays in the history."
    }
    override var reasonLabel: String? { "Reason for changing objective" }
    override func isOver(in fresh: WorkflowDto) -> Bool { !fresh.objectives.contains { $0.id == id } }
    override var serverReason: String? {
        page.detail.flatMap { WorkflowUx.objectiveReason($0, id, "edit_objective", hasHuman: page.hasHuman) }
    }
    override var fieldsHint: String? {
        WorkflowUx.isBlank(name) || WorkflowUx.isBlank(criteria) || !hasReason
            ? "Give the objective a title, completion criteria and reason for changing it." : nil
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        return (serverReason, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        .objective(page.id, id, title: name, criteria: criteria, revision: revision, key: key, reason: reason)
    }
}

/// "Transfer ownership": another person of the project makes the owner decisions.
@MainActor
@Observable
final class WorkflowTransferModel: WorkflowActionModel {
    var owner: String?

    override var title: String { WorkflowUx.MenuAction.transferOwner.label }
    override var about: String { WorkflowUx.MenuAction.transferOwner.about }
    override var reasonLabel: String? { "Reason (optional)" }
    override var inputs: Set<String>? { owner.map { [$0] } }
    override var isDirty: Bool { super.isDirty || owner != nil }
    override var serverReason: String? { page.detail.flatMap { WorkflowUx.menuReason($0, .transferOwner, hasHuman: page.hasHuman) } }
    override var fieldsHint: String? { owner == nil ? Self.fillIn : nil }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        return (serverReason, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        owner.map { .transfer(page.id, to: $0, revision: revision, key: key, reason: reason) }
    }
}

/// "Move or remove tasks": to another open workflow, or to no workflow.
@MainActor
@Observable
final class WorkflowMoveModel: WorkflowActionModel {
    private(set) var picked: Set<String> = []
    /// nil: the tasks are in no workflow after it.
    var destination: String?

    /// The destination as the last check read it: the change names its revision too.
    private var checkedDestination: WorkflowDto?

    /// The server takes tasks only into an active workflow.
    var destinations: [WorkflowDto] { page.openWorkflows.filter { $0.id != page.id && $0.status == "active" } }
    func toggle(_ task: String) { picked.formSymmetricDifference([task]) }

    override var title: String { WorkflowUx.MenuAction.move.label }
    override var about: String { WorkflowUx.MenuAction.move.about }
    override var reasonLabel: String? { "Reason" }
    override var inputs: Set<String>? { picked.union(["to:" + (destination ?? "")]) }
    override var serverReason: String? { page.detail.flatMap { WorkflowUx.menuReason($0, .move, hasHuman: page.hasHuman) } }
    override var fieldsHint: String? { tasks.isEmpty || !hasReason ? Self.fillIn : nil }
    override var isDirty: Bool { super.isDirty || !picked.isEmpty || destination != nil }

    /// The ticked tasks that the workflow still has, in its order.
    private var tasks: [String] { (page.detail?.tasks ?? []).map(\.id).filter(picked.contains) }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let chosen = destination
        checkedDestination = nil
        let fresh = try await page.readForCheck()
        if let serverReason { return (serverReason, fresh.revision) }
        if let chosen {
            let to = try await page.readDestination(chosen)
            guard to.id == chosen, to.status == "active", WorkflowUx.actionReason(to, "import", hasHuman: page.hasHuman) == nil else {
                return ("The destination is no longer available for these tasks. Choose another active workflow.", fresh.revision)
            }
            checkedDestination = to
        }
        return (nil, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        // Without the checked destination the tasks must not become standalone tasks by accident.
        guard destination == checkedDestination?.id else { return nil }
        return .move(page.id, tasks: tasks, to: checkedDestination, revision: revision, key: key, reason: reason)
    }
}

/// "Add new tasks" (Android: `WorkflowAddTasksSheet`): more than one draft in one save.
@MainActor
@Observable
final class WorkflowAddTasksModel: WorkflowActionModel {
    var drafts = [WorkflowUx.NewTaskDraft(id: "n1")] {
        didSet {
            for i in drafts.indices {
                let draft = drafts[i]
                if draft.title.unicodeScalars.count > 200 { drafts[i].title = String(draft.title.unicodeScalars.prefix(200)) }
                if let short = Self.cut(draft.doneWhen) { drafts[i].doneWhen = short }
                if let short = Self.cut(draft.instructions) { drafts[i].instructions = short }
            }
        }
    }
    @ObservationIgnored private var next = 2
    static let most = 200

    /// The tasks of the workflow that a new one can wait for.
    var existing: [WorkflowTaskDto] { (page.detail?.tasks ?? []).filter { $0.withdrawnAt == nil } }

    func add() {
        guard drafts.count < Self.most else { return }
        drafts.append(.init(id: "n\(next)"))
        next += 1
    }

    /// Another draft waits for this one.
    func hasDependents(_ draft: WorkflowUx.NewTaskDraft) -> Bool { drafts.contains { $0.dependsOn.contains(draft.id) } }
    func remove(_ draft: WorkflowUx.NewTaskDraft) { if !hasDependents(draft) { drafts.removeAll { $0.id == draft.id } } }

    /// The tasks that this draft can wait for.
    func choices(for draft: WorkflowUx.NewTaskDraft) -> [(id: String, title: String)] {
        existing.map { ($0.id, $0.title) } + drafts.filter { $0.id != draft.id }.map { ($0.id, $0.name) }
    }

    func toggle(_ other: String, for id: String) {
        guard let i = drafts.firstIndex(where: { $0.id == id }) else { return }
        if let at = drafts[i].dependsOn.firstIndex(of: other) { drafts[i].dependsOn.remove(at: at) } else { drafts[i].dependsOn.append(other) }
    }

    /// Outcomes, and so the step types, need a workflow of version 2.
    var hasStepTypes: Bool { (page.detail?.semanticsVersion ?? 1) >= 2 }

    func choose(_ kind: WorkflowStepKind, qa: String, for id: String) {
        guard let i = drafts.firstIndex(where: { $0.id == id }), drafts[i].type.choose(kind, qa: qa) else { return }
        if kind.hasNoAgent { drafts[i].assignee = nil }
    }

    func summary(_ draft: WorkflowUx.NewTaskDraft, nameOf: (String?) -> String?) -> String {
        let titles = draft.dependsOn.map { id in
            drafts.first { $0.id == id && !WorkflowUx.isBlank($0.title) }?.title ?? existing.first { $0.id == id }?.title ?? "unavailable prerequisite"
        }
        let after = titles.isEmpty ? "No prerequisites." : "Starts after \(titles.joined(separator: ", ")) is accepted."
        let kind = draft.type.kind
        let who = kind == .agent ? "Autonomy OFF · Start hold · \(nameOf(draft.assignee) ?? "Choose assignee later")"
            : kind == .qa ? "QA step · Start hold · \(nameOf(draft.assignee) ?? "Your QA agent")" : "\(WorkflowUx.word(kind)) step · Start hold"
        return "• \(draft.name) — Draft · \(who). \(after)"
    }

    override var title: String { WorkflowUx.MenuAction.addTasks.label }
    override var confirmLabel: String { "Confirm task addition" }
    override var about: String {
        WorkflowUx.MenuAction.addTasks.about + " " + (page.detail?.launchEnabled == true
            ? "This Workflow has already started, so preparing a new task after saving also releases its start hold and it can begin once it is eligible."
            : "Prepare and release them explicitly after saving.")
    }
    override var serverReason: String? { page.detail.flatMap { WorkflowUx.menuReason($0, .addTasks, hasHuman: page.hasHuman) } }
    override var fieldsHint: String? { WorkflowUx.newTasksProblem(drafts, existing: existing.map(\.id)) }
    override var isDirty: Bool { drafts != [WorkflowUx.NewTaskDraft(id: "n1")] }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let fresh = try await page.readForCheck()
        return (serverReason ?? fieldsHint, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        func text(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
        return .add(page.id, drafts.map { draft in
            let type = draft.type, title = text(draft.title), doneWhen = text(draft.doneWhen), outcomes = type.outcomes
            return .init(client_key: draft.id, title: title, definition_of_done: doneWhen.isEmpty ? type.doneWhen ?? "" : doneWhen,
                         assignee_id: draft.assignee, description: text(draft.instructions), priority: 100, depends_on: draft.dependsOn,
                         outcomes: outcomes.isEmpty ? nil : outcomes.map { .init(name: $0.name, kind: $0.kind) },
                         routes: outcomes.isEmpty ? nil : outcomes.map { .init(outcome: $0.name, destination: $0.to, destination_task: nil) },
                         step: type.spec, qa: type.qa(focus: title))
        }, revision: revision, key: key)
    }
}

/// "Add existing tasks": a search, the check of the whole connected group, and the acceptance of
/// each finished result.
@MainActor
@Observable
final class WorkflowImportModel: WorkflowActionModel {
    typealias Choice = WorkflowTaskSearchDto.Choice

    var search = "" {
        didSet {
            guard search != oldValue else { return }
            found = []
            searched = nil
            searchError = nil
        }
    }
    private(set) var found: [Choice] = []
    /// The text and the picked tasks that the last answer is for.
    private var searched: [String]?
    /// Why the last search has no answer.
    private(set) var searchError: String?
    private var known: [String: Choice] = [:]
    private(set) var picked: [String]
    private let opened: [String]
    private(set) var release: [String] = []
    private var reviews: [String: WorkflowUx.ImportReview] = [:]
    private var answer: (tasks: [String], preview: WorkflowPreviewDto)?

    init(page: WorkflowPageModel, picked: [String] = []) {
        self.picked = picked
        opened = picked
        super.init(page: page)
    }

    // MARK: search

    /// What a new search is needed for.
    var searchKey: [String] { [search, page.project?.baseUrl ?? ""] + picked }

    func find() async {
        let text = search.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty || !picked.isEmpty else { return }
        let asked = searchKey
        do {
            let answer = try await page.searchTasks(text, selected: picked)
            guard asked == searchKey else { return }
            found = answer.results
            searched = asked
            searchError = nil
            for task in answer.results + answer.selected { known[task.id] = task }
        } catch {
            if !Task.isCancelled, asked == searchKey { searchError = WorkflowPageModel.message(error) }
        }
    }

    private var members: [String] { (page.detail?.tasks ?? []).map(\.id) }
    var selection: [Choice] {
        picked.enumerated().map { index, id in known[id] ?? Choice(id: id, title: "Selected task \(index + 1)", status: "unknown") }
    }
    var others: [Choice] { found.filter { !picked.contains($0.id) } }
    /// Only an answer says that there is no match. The server leaves the picked tasks out of its matches.
    var noMatch: String? {
        guard searched == searchKey, found.isEmpty, !WorkflowUx.isBlank(search) else { return nil }
        return picked.isEmpty ? "No tasks match this search." : "No other tasks match this search."
    }
    func note(_ task: Choice) -> String { WorkflowUx.importNote(task, members: members) }
    func canPick(_ task: Choice) -> Bool { WorkflowUx.importReason(task, members: members) == nil }

    func toggle(_ task: String) {
        if picked.contains(task) {
            picked.removeAll { $0 == task }
            release.removeAll { $0 == task }
        } else {
            picked.append(task)
        }
    }

    // MARK: the check

    /// The answer of the last check, for the tasks that are picked now.
    var preview: WorkflowPreviewDto? { answer.flatMap { $0.tasks == picked ? $0.preview : nil } }
    var canRelease: Bool { page.detail?.status == "active" && page.detail?.launchEnabled == true }
    var deadReleases: [String] { WorkflowUx.deadReleases(release, preview, picked: picked, canRelease: canRelease) }
    /// The tasks of the group that are not picked.
    var missing: [String] { (preview?.requiredTaskIds ?? []).filter { !picked.contains($0) } }
    func includeGroup() { picked += missing }
    func toggleRelease(_ task: String) {
        if let at = release.firstIndex(of: task) { release.remove(at: at) } else { release.append(task) }
    }
    func removeDeadReleases() { let dead = deadReleases; release.removeAll { dead.contains($0) } }

    // MARK: finished results

    func review(_ task: WorkflowPreviewDto.ImportTask) -> WorkflowUx.ImportReview? { reviews[task.id] }
    /// Another text is another reason: the tick goes away.
    func explain(_ task: WorkflowPreviewDto.ImportTask, _ why: String) {
        reviews[task.id] = .init(source: WorkflowUx.importSource(task), why: Self.cut(why) ?? why)
    }
    func isAccepted(_ task: WorkflowPreviewDto.ImportTask) -> Bool {
        reviews[task.id].map { $0.accepted && $0.source == WorkflowUx.importSource(task) } ?? false
    }
    func toggleAccepted(_ task: WorkflowPreviewDto.ImportTask) {
        reviews[task.id] = .init(source: WorkflowUx.importSource(task), why: reviews[task.id]?.why ?? "", accepted: !isAccepted(task))
    }

    // MARK: the sheet

    override var title: String { WorkflowUx.MenuAction.importTasks.label }
    override var about: String { WorkflowUx.MenuAction.importTasks.about }
    override var inputs: Set<String>? { Set(picked) }
    override var isDirty: Bool { picked != opened || !release.isEmpty || !reviews.isEmpty }
    override var serverReason: String? { page.detail.flatMap { WorkflowUx.menuReason($0, .importTasks, hasHuman: page.hasHuman) } }
    override var fieldsHint: String? {
        picked.isEmpty ? Self.fillIn : WorkflowUx.importProblem(preview, picked: picked, reviews: reviews, dead: deadReleases)
    }

    override func ask() async throws -> (problem: String?, revision: Int) {
        let asked = picked
        answer = nil
        let fresh = try await page.readForCheck()
        if let serverReason { return (serverReason, fresh.revision) }
        let preview = try await page.previewImport(asked)
        answer = (asked, preview)
        let blockers = preview.blockers.map(\.message).joined(separator: "\n")
        return (blockers.isEmpty ? nil : blockers, fresh.revision)
    }

    override func write(revision: Int, key: String) -> WorkflowWrite? {
        preview.map {
            .importTasks(page.id, picked, digest: $0.previewDigest, accepted: WorkflowUx.importAccepted($0, reviews), release: release,
                         revision: revision, key: key)
        }
    }
}

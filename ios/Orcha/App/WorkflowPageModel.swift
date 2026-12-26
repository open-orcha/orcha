import Foundation
import Observation

/// One open workflow page (Android: the detail part of `WorkflowsController`). Each page has its
/// own model, so a workflow that opens from a link in another tab keeps its own state.
@MainActor
@Observable
final class WorkflowPageModel {
    let id: String
    @ObservationIgnored private let api: OrchaApiClient
    @ObservationIgnored private let flows: WorkflowsModel

    /// The list's copy at once, then the newest read.
    private(set) var detail: WorkflowDto?
    /// The first read failed and there is nothing to show.
    private(set) var error: String?
    /// A later read failed: the page stays, under the Retry banner.
    private(set) var stale = false
    private(set) var part: WorkflowPagePart = .tasks

    private(set) var activity: [WorkflowActivityDto] = []
    private(set) var activityNext: (at: String, id: String?)?
    private(set) var activityLoading = false
    private(set) var activityError: String?
    @ObservationIgnored private var activityLoaded = false

    /// The task that a tap, a link or "Open task controls" asked for.
    var openTask: String? { didSet { if openTask != oldValue { taskAction = nil } } }
    /// An action of that task, in a sheet over the sheet of the task.
    var taskAction: WorkflowActionModel?
    /// The finished work that a tap on Verify asked for, until the page has the task.
    @ObservationIgnored private var reviewed: String?
    /// A task of no workflow that "Workflow membership" asked to add, until the page has its workflow.
    @ObservationIgnored private var adding: String?
    /// Its sheet is over the page when the workflow that is on the page has the task.
    var showsTask: Bool { detail?.tasks.contains { $0.id == openTask } == true }

    /// The list of what needs the person's input is in the place of the four parts.
    var showsInput = false

    private(set) var project: StoredContainer?
    @ObservationIgnored private var opened = false
    /// Goes up with each read; an answer of an older read is dropped.
    @ObservationIgnored private var reads = 0
    @ObservationIgnored private var checks = 0
    @ObservationIgnored private var reading = false
    @ObservationIgnored private var activityReads = 0

    init(_ place: WorkflowPlace, api: OrchaApiClient, flows: WorkflowsModel) {
        id = place.id
        self.api = api
        self.flows = flows
        project = flows.container
        detail = flows.known.first { $0.id == place.id }
        openTask = place.reviews ? nil : place.task
        reviewed = place.reviews ? place.task : nil
        adding = place.adds
        part = place.part ?? .tasks
        flows.watch(self)
        openReview()
        openImport()
    }

    /// The sheet over the page: the list of actions, then the action that the person takes from it.
    enum Sheet {
        case actions
        case action(WorkflowActionModel)
    }

    var sheet: Sheet?

    var saves: WorkflowSaves { flows.saves }
    func nameOf(_ id: String) -> String? { flows.nameOf(id) }
    /// The loaded workflows that take tasks.
    var openWorkflows: [WorkflowDto] { flows.openWorkflows }
    var hasHuman: Bool { project?.humanAgentId != nil }
    /// Nothing can change while a save is open or the data is old.
    var frozen: Bool { stale || saves.busy }

    func choose(_ action: WorkflowUx.MenuAction) {
        let model: WorkflowActionModel = switch action {
        case .reviewRound: WorkflowReviewRoundModel(page: self)
        case .settings: WorkflowSettingsModel(page: self)
        case .transferOwner: WorkflowTransferModel(page: self)
        case .move: WorkflowMoveModel(page: self)
        case .addTasks: WorkflowAddTasksModel(page: self)
        case .importTasks: WorkflowImportModel(page: self)
        case .start, .pause, .resume, .hide, .restore, .cancel, .finish: WorkflowMenuActionModel(action, page: self)
        }
        sheet = .action(model)
    }

    /// Accepts an objective, or the goal when `objective` is nil. It opens from the Finish checklist.
    func accept(objective: String?, from checklist: WorkflowMenuActionModel) {
        sheet = .action(WorkflowAcceptanceModel(objective: objective, from: checklist))
    }

    /// Closes the open findings of a review by a decision of the owner.
    func resolve(_ review: String) { sheet = .action(WorkflowResolveModel(review: review, page: self)) }

    /// The review of the finished work of a task, over the page.
    func review(_ task: String) {
        guard let task = detail?.tasks.first(where: { $0.id == task }) else { return }
        sheet = .action(WorkflowResultReviewModel(task, page: self))
    }

    /// What waits for the owner at this task.
    private func decision(on task: String) -> WorkflowDecisionModel? {
        detail?.tasks.first { $0.id == task }.flatMap { WorkflowDecisionModel($0, page: self) }
    }
    func decide(_ task: String) { decision(on: task).map { sheet = .action($0) } }
    /// The same, over the sheet of the task.
    func decideInTask(_ task: String) { taskAction = decision(on: task) }

    /// The answer of a person to a step that waits for them, over the page or over the sheet of the task.
    func answer(_ task: WorkflowTaskDto) { sheet = .action(WorkflowStepAnswerModel(task, page: self)) }
    func answerInTask(_ task: WorkflowTaskDto) { taskAction = WorkflowStepAnswerModel(task, page: self) }

    /// Reads the outside status of a watch step now; the notice says what it read.
    func checkNow(_ task: WorkflowTaskDto) {
        saves.send(.checkNow(id, step: task.id, key: WorkflowWrite.newKey()), label: "Check now", notice: nil, made: { [saves] fresh in
            let state = fresh.tasks.first { $0.id == task.id }?.watch?.latest?.state ?? ""
            saves.say(.init("Status: \(WorkflowUx.watchWord(state))"))
        })
    }

    private func openReview() {
        guard let task = reviewed, detail?.tasks.contains(where: { $0.id == task }) == true else { return }
        reviewed = nil
        review(task)
    }

    private func openImport() {
        guard let task = adding, detail != nil else { return }
        adding = nil
        sheet = .action(WorkflowImportModel(page: self, picked: [task]))
    }

    /// Closes this sheet. Another one that opened in the meantime stays.
    func isOpen(_ action: WorkflowActionModel) -> Bool {
        if taskAction === action { return true }
        if case let .action(open)? = sheet { return open === action }
        return false
    }

    func close(_ action: WorkflowActionModel) {
        if taskAction === action { taskAction = nil }
        if case let .action(open)? = sheet, open === action { sheet = action.back.map { .action($0) } }
    }

    /// The state of one task's sheet.
    func task(_ id: String) -> WorkflowTaskModel { WorkflowTaskModel(id: id, page: self, api: api) }

    /// The person can change the workflow only when this is nil.
    func readOnlyReason(hasHuman: Bool) -> String? {
        detail.flatMap { WorkflowUx.readOnlyReason(project: flows.capability, workflow: $0.capability, hasHuman: hasHuman) }
    }

    /// Reads the workflow when the page opens, and again when the person changes: the server's
    /// answer says what this person can do. When the app goes over to the project's other address,
    /// a read that failed on the old one, or still waits for it, runs again.
    func open(in selected: StoredContainer?) async {
        guard let selected else { return }
        let first = !opened
        let moved = !first && project?.baseUrl != selected.baseUrl
        let otherPerson = !first && project?.humanAgentId != selected.humanAgentId
        project = selected
        opened = true
        let broken = reading || stale || error != nil || activityLoading || activityError != nil
        if first || otherPerson || (moved && broken) { await refresh() }
    }

    /// Pull to refresh and Retry. In the Activity part it also reads the newest activity.
    /// It runs in its own task: a page that goes away never leaves the data half loaded.
    func refresh() async {
        await Task {
            if await readDetail(), part == .activity { await readActivity(from: nil) }
        }.value
    }

    func choose(_ next: WorkflowPagePart) {
        part = next
        if next == .activity, !activityLoaded, !activityLoading { Task { await readActivity(from: nil) } }
    }

    func loadEarlierActivity() async {
        guard let next = activityNext, !activityLoading else { return }
        await Task { await readActivity(from: next) }.value
    }

    private func readDetail() async -> Bool {
        guard let project else { return false }
        do {
            return try await read(in: project) { (try await flows.read(id, $0), ()) } != nil
        } catch {
            if detail == nil {
                self.error = Self.message(error)
            } else {
                stale = true
                flows.readFailed(id)
            }
            return false
        }
    }

    // The checks of the action sheets. When the server does not answer, the page stays as it is and
    // the sheet shows the error.

    func readForCheck() async throws -> WorkflowDto {
        try await readForCheck { (try await self.flows.read(self.id, $0), ()) }.workflow
    }

    /// What Review start, Cancel workflow or Release holds would do. The answer also holds the newest workflow.
    func readImpact(_ check: String, tasks: [String] = [], holds: [String] = []) async throws -> (impact: WorkflowImpactDto, revision: Int) {
        try await readForCheck { try await self.flows.readImpact(self.id, check, tasks: tasks, holds: holds, $0) }.more
    }

    func readVisibility() async throws -> WorkflowVisibilityDto {
        try await answer { try await self.api.workflowVisibility($0.baseUrl, self.id, actor: $0.humanAgentId) }
    }

    /// The workflow that tasks move to, as it is now.
    func readDestination(_ other: String) async throws -> WorkflowDto {
        try await answer { try await self.api.workflow($0.baseUrl, other, actor: $0.humanAgentId) }
    }

    /// Can the workflow finish now.
    func readCompletion() async throws -> WorkflowCompletionDto {
        try await answer { try await self.api.workflowCompletion($0.baseUrl, self.id, actor: $0.humanAgentId) }
    }

    /// The saved evidence of a task now.
    func readEvidence(of task: String) async throws -> WorkflowEvidencePageDto {
        try await answer { try await self.api.workflowEvidence($0.baseUrl, self.id, task, actor: $0.humanAgentId) }
    }

    /// The proof that a gate shows.
    func readProof(gate: String) async throws -> WorkflowProofDto {
        try await answer { try await self.api.workflowProof($0.baseUrl, self.id, gate: gate, actor: $0.humanAgentId) }
    }

    /// The round of the loop that a task runs in, or nil.
    func readRound(of task: String) async throws -> WorkflowRoundContextDto.Group? {
        try await answer { try await self.api.workflowRoundContext($0.baseUrl, task, actor: $0.humanAgentId) }.group
    }

    func searchTasks(_ text: String, selected: [String]) async throws -> WorkflowTaskSearchDto {
        try await answer { try await self.api.workflowTaskSearch($0.baseUrl, $0.id, text, selected: selected, actor: $0.humanAgentId) }
    }

    /// What adding these tasks would do.
    func previewImport(_ tasks: [String]) async throws -> WorkflowPreviewDto {
        try await answer { try await self.api.workflowImportPreview($0.baseUrl, self.id, tasks, actor: $0.humanAgentId) }
    }

    /// Where an outcome of a task would lead.
    func previewOutcome(_ outcome: String, of task: WorkflowTaskDto) async throws -> WorkflowRoutingPreviewDto {
        try await answer {
            try await self.api.workflowOutcomePreview($0.baseUrl, task.id, outcome, work: task.workRevision, actor: $0.humanAgentId)
        }
    }

    /// Asks again when the page went over to another address or person in the meantime.
    private func answer<T>(_ ask: (StoredContainer) async throws -> T) async throws -> T {
        while let project {
            do {
                let answer = try await ask(project)
                if isOpen(project) { return answer }
            } catch where !isOpen(project) {}
        }
        throw CancellationError()
    }

    private func isOpen(_ asked: StoredContainer) -> Bool {
        project?.baseUrl == asked.baseUrl && project?.humanAgentId == asked.humanAgentId
    }

    private func readForCheck<T>(_ ask: (StoredContainer) async throws -> (WorkflowDto, T)) async throws -> (workflow: WorkflowDto, more: T) {
        // A read that starts after this one is newer: the check takes its place again, with the
        // address and the person that the page has then. Only the newest check asks again: the check of
        // a sheet that was closed would push out the check of the next sheet, and the other way round.
        checks += 1
        let mine = checks
        while mine == checks, let project {
            if let answer = try await read(in: project, ask) { return answer }
        }
        throw CancellationError()
    }

    /// nil when another read started after this one: that one counts.
    private func read<T>(in project: StoredContainer,
                         _ ask: (StoredContainer) async throws -> (WorkflowDto, T)) async throws -> (workflow: WorkflowDto, more: T)? {
        reads += 1
        let mine = reads
        reading = true
        do {
            let (fresh, more) = try await ask(project)
            guard mine == reads else { return nil }
            reading = false
            show(fresh)
            flows.replace(fresh)
            return (fresh, more)
        } catch {
            guard mine == reads else { return nil }
            reading = false
            throw error
        }
    }

    /// A newer copy of the workflow, from a read or from a change.
    func show(_ fresh: WorkflowDto) {
        detail = fresh
        error = nil
        stale = false
        if !showsTask { openTask = nil }
        if case let .action(open)? = sheet, open.isOver(in: fresh) { over(open, in: fresh) }
        if let open = taskAction, open.isOver(in: fresh) { over(open, in: fresh) }
        openReview()
        reviewed = nil
        openImport()
    }

    private func over(_ action: WorkflowActionModel, in fresh: WorkflowDto) {
        let notice = action.closedNotice(in: fresh)
        close(action)
        if let notice { saves.say(notice) }
    }

    private func readActivity(from next: (at: String, id: String?)?) async {
        guard let project else { return }
        activityReads += 1
        let mine = activityReads
        activityLoading = true
        do {
            let page = try await api.workflowActivity(project.baseUrl, id, actor: project.humanAgentId, before: next)
            guard mine == activityReads else { return }
            let known = Set(next == nil ? [] : activity.map(\.id))
            activity = (next == nil ? [] : activity) + page.activity.filter { !known.contains($0.id) }
            activityNext = page.nextBeforeAt.map { ($0, page.nextBeforeId) }
            activityError = nil
            activityLoaded = true
        } catch {
            guard mine == activityReads else { return }
            activityError = Self.message(error)
        }
        activityLoading = false
    }

    static func message(_ error: Error) -> String {
        (error as? WorkflowApiError)?.message ?? WorkflowApiError.connection
    }
}

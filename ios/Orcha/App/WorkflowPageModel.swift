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
    var openTask: String?
    /// Its sheet is over the page when the workflow that is on the page has the task.
    var showsTask: Bool { detail?.tasks.contains { $0.id == openTask } == true }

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
        detail = flows.loaded.first { $0.id == place.id }
        openTask = place.task
        part = place.part ?? .tasks
        flows.watch(self)
    }

    /// The sheet over the page: the list of actions, then the action that the person takes from it.
    enum Sheet {
        case actions
        case action(WorkflowActionModel)
    }

    var sheet: Sheet?

    var saves: WorkflowSaves { flows.saves }
    var hasHuman: Bool { project?.humanAgentId != nil }
    /// Nothing can change while a save is open or the data is old.
    var frozen: Bool { stale || saves.busy }

    func choose(_ action: WorkflowUx.MenuAction) { sheet = .action(WorkflowActionModel(action, page: self)) }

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
            guard let fresh = try await read(in: project) else { return false }
            flows.replace(fresh)
            return true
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

    /// The newest workflow for the check of an action. When it cannot be read, the page stays as it
    /// is and the sheet shows the error.
    func readForCheck() async throws {
        // A read that starts after this one is newer: the check takes its place again, with the
        // address and the person that the page has then. Only the newest check asks again: the check of
        // a sheet that was closed would push out the check of the next sheet, and the other way round.
        checks += 1
        let mine = checks
        while mine == checks, let project {
            if let fresh = try await read(in: project) { return flows.replace(fresh) }
        }
        throw CancellationError()
    }

    /// nil when another read started after this one: that one counts.
    private func read(in project: StoredContainer) async throws -> WorkflowDto? {
        reads += 1
        let mine = reads
        reading = true
        do {
            let fresh = try await flows.read(id, project)
            guard mine == reads else { return nil }
            reading = false
            show(fresh)
            return fresh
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

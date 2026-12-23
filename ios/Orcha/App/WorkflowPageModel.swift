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

    @ObservationIgnored private var project: StoredContainer?
    /// Goes up with each read; an answer of an older read is dropped.
    @ObservationIgnored private var reads = 0
    @ObservationIgnored private var reading = false
    @ObservationIgnored private var activityReads = 0

    init(id: String, api: OrchaApiClient, flows: WorkflowsModel) {
        self.id = id
        self.api = api
        self.flows = flows
        detail = flows.loaded.first { $0.id == id }
    }

    /// The person can change the workflow only when this is nil.
    func readOnlyReason(hasHuman: Bool) -> String? {
        detail.flatMap { WorkflowUx.readOnlyReason(project: flows.capability, workflow: $0.capability, hasHuman: hasHuman) }
    }

    /// Reads the workflow when the page opens, and again when the person changes: the server's
    /// answer says what this person can do. When the app goes over to the project's other address,
    /// a read that failed on the old one, or still waits for it, runs again.
    func open(in selected: StoredContainer?) async {
        guard let selected else { return }
        let first = project == nil
        let moved = !first && project?.baseUrl != selected.baseUrl
        let otherPerson = !first && project?.humanAgentId != selected.humanAgentId
        project = selected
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
        reads += 1
        let mine = reads
        reading = true
        do {
            let fresh = try await api.workflow(project.baseUrl, id, actor: project.humanAgentId)
            guard mine == reads else { return false }
            reading = false
            detail = fresh
            error = nil
            stale = false
            flows.replace(fresh)
            return true
        } catch {
            guard mine == reads else { return false }
            reading = false
            if detail == nil {
                self.error = Self.message(error)
            } else {
                stale = true
            }
            return false
        }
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

    private static func message(_ error: Error) -> String {
        (error as? WorkflowApiError)?.message ?? WorkflowApiError.connection
    }
}

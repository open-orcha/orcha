import Foundation
import Observation

/// The Workflows tab's state for the open project (Android: `WorkflowsController`). It lives in
/// `AppModel`, so the list, its chip and its search stay when the person goes to another tab.
@MainActor
@Observable
final class WorkflowsModel {
    @ObservationIgnored private let api: OrchaApiClient
    @ObservationIgnored private let store: ContainerStore
    /// The changes that the person makes to workflows.
    @ObservationIgnored private(set) lazy var saves = WorkflowSaves(api: api) { [weak self] in self?.show(saved: $0) }
    /// The open workflow pages. A page that is gone leaves the table by itself.
    @ObservationIgnored private let pages = NSHashTable<WorkflowPageModel>.weakObjects()

    private(set) var container: StoredContainer?
    private(set) var part: WorkflowsPart = .workflows

    private(set) var support: WorkflowSupport = .checking
    private(set) var capability: WorkflowCapabilityDto?

    private(set) var loaded: [WorkflowDto] = []
    /// The workflows that the chip of the list took out of `loaded`.
    private var others: [WorkflowDto] = []
    private(set) var nextCursor: String?
    private(set) var loading = false
    private(set) var loadingMore = false
    /// A refresh failed after rows were shown: the rows stay, under the Retry banner.
    private(set) var stale = false
    private(set) var filter: WorkflowUx.Filter = .open
    /// "Hidden workflows": what the server said when the screen opened.
    private(set) var hidden: [WorkflowDto] = []
    private(set) var hiddenLoading = false
    /// Restore reads the workflow before it sends the change.
    private(set) var restoring = false
    var query = ""
    var ownerId: String?

    /// Workflows that could not be read again after they were shown.
    private var staleIds: Set<String> = []
    /// The answers of the server for tasks that are in no loaded workflow.
    private var memberships: [String: WorkflowMembership] = [:]
    /// The number of the newest check of each task; an older answer is dropped.
    @ObservationIgnored private var checks: [String: Int] = [:]

    @ObservationIgnored private var hiddenReads = 0
    /// Goes up with each new first-page load. An answer asked for before that is dropped, so a slow
    /// answer of another project or another chip never shows.
    @ObservationIgnored private var generation = 0

    /// The name of a person or an agent of the open project.
    @ObservationIgnored var nameOf: @MainActor (String) -> String? = { _ in nil }

    init(api: OrchaApiClient, store: ContainerStore) {
        self.api = api
        self.store = store
    }

    var shown: [WorkflowDto] {
        WorkflowUx.visible(loaded, filter: filter, query: query, ownerId: ownerId)
    }

    /// Home has the workflows of every status: the chip is only for the list.
    var known: [WorkflowDto] { loaded + rest(of: others) }
    /// The loaded workflows that can take a task (Android: active and paused, not hidden).
    var openWorkflows: [WorkflowDto] { known.filter { !$0.hidden && ["active", "paused"].contains($0.status) } }

    private func rest(of rows: [WorkflowDto]) -> [WorkflowDto] {
        let listed = Set(loaded.map(\.id))
        return rows.filter { !listed.contains($0.id) }
    }

    /// The part the person chose; the app remembers it for this project.
    func choose(_ next: WorkflowsPart) {
        part = next
        if let id = container?.id { store.saveWorkflowsPart(next, for: id) }
    }

    /// Every load runs in its own task: a view that goes away, or a pull to refresh that SwiftUI
    /// cancels, never leaves the list half loaded.
    private func load(_ work: @escaping @MainActor () async -> Void) async {
        await Task { await work() }.value
    }

    /// Follows the open project and its paired person. The same project and person keep their data.
    /// The app can go over to the project's other address (`AppModel.refresh`): the next calls use it,
    /// and a load that failed on the old address, or still waits for it, runs again.
    func bind(_ selected: StoredContainer?) async { await follow(selected)?.value }

    /// The new project is in place when this returns; the load it needs runs in the task.
    @discardableResult
    private func follow(_ selected: StoredContainer?) -> Task<Void, Never>? {
        guard let selected else { return nil }
        let same = container?.id == selected.id && container?.humanAgentId == selected.humanAgentId
        let moved = same && container?.baseUrl != selected.baseUrl
        container = selected
        saves.open(selected)
        guard !same else {
            guard moved, loading || stale || support != .supported else { return nil }
            // The old address had no workflows. That says nothing about the tasks on this one.
            if support == .unsupported {
                support = .checking
                memberships = [:]
            }
            return Task { await refresh() }
        }
        part = store.workflowsPart(for: selected.id)
        capability = nil
        loaded = []
        others = []
        nextCursor = nil
        filter = .open
        hidden = []
        hiddenLoading = false
        hiddenReads += 1
        restoring = false
        query = ""
        ownerId = nil
        staleIds = []
        memberships = [:]
        support = .checking
        generation += 1
        return Task { await readSupport() }
    }

    /// First the server says if it has workflows, then the first page loads.
    private func readSupport() async {
        guard let sel = container else { return }
        generation += 1
        let mine = generation
        support = .checking
        loading = false
        loadingMore = false
        stale = false
        do {
            let answer = try await api.workflowCapability(sel.baseUrl, sel.id, actor: sel.humanAgentId)
            guard mine == generation else { return }
            capability = answer
            support = .supported
            await loadFirstPage()
        } catch {
            guard mine == generation else { return }
            support = Self.support(after: error)
            // A server without workflows opens on Tasks. This is not the person's choice: not saved.
            if support == .unsupported { part = .tasks }
        }
    }

    /// Pull to refresh, Retry and Try again.
    func refresh() async {
        await load(support == .supported ? loadFirstPage : readSupport)
    }

    /// Pull to refresh on Home: its rows about workflows follow the server, also the rows that the chip
    /// leaves out. A server without workflows is not asked again.
    func refreshForHome() async {
        guard support != .unsupported else { return }
        await refresh()
        if support == .supported, filter.serverStatus != nil { await load(loadOthers) }
    }

    private func loadOthers() async {
        guard let sel = container else { return }
        let mine = generation, asked = saves.count
        let page = try? await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId, status: nil, cursor: nil)
        guard mine == generation, let page else { return }
        let rows = page.workflows.map { saves.newest($0, asked: asked) }
        rows.forEach(replace)
        others = rest(of: rows.filter { !$0.hidden })
    }

    func select(_ next: WorkflowUx.Filter) async {
        let ask = next.serverStatus != filter.serverStatus
        filter = next
        if ask { await refresh() }
    }

    func loadMore() async { await load(loadNextPage) }

    /// Not while a first page loads: the cursor belongs to the rows that this load replaces.
    var canLoadMore: Bool { nextCursor != nil && !loadingMore && !loading }

    /// The workflow page read a newer copy: the card of the list and the task page show it too.
    /// A hidden workflow has no card.
    func replace(_ fresh: WorkflowDto) {
        staleIds.remove(fresh.id)
        if fresh.hidden {
            loaded.removeAll { $0.id == fresh.id }
            others.removeAll { $0.id == fresh.id }
        } else {
            hidden.removeAll { $0.id == fresh.id }
            if let i = loaded.firstIndex(where: { $0.id == fresh.id }) { loaded[i] = fresh }
            if let i = others.firstIndex(where: { $0.id == fresh.id }) { others[i] = fresh }
        }
        renewMemberships(from: [fresh])
    }

    /// The page shows each change to its workflow, also when another page sent it.
    func watch(_ page: WorkflowPageModel) { pages.add(page) }

    /// The workflow after a change, on its pages and in the list. The list also gets a workflow that
    /// it had not loaded (as on Android).
    private func show(saved fresh: WorkflowDto) {
        for page in pages.allObjects where page.id == fresh.id { page.show(fresh) }
        replace(fresh)
        if !fresh.hidden, !loaded.contains(where: { $0.id == fresh.id }) {
            loaded.insert(fresh, at: 0)
            // A first page that was asked before the change does not have it: ask again.
            if loading { Task { await refresh() } }
        }
    }

    // MARK: a new workflow

    @ObservationIgnored private var draft: WorkflowCreateDraft?

    /// The draft of "New workflow" of this project and person: the one that was kept, or a new one.
    func openDraft(in selected: StoredContainer?) -> WorkflowCreateDraft? {
        guard let selected else { return nil }
        if let draft, draft.project == selected.id, draft.person == selected.humanAgentId { return draft }
        let new = WorkflowCreateDraft(project: selected.id, person: selected.humanAgentId)
        draft = new
        return new
    }

    func discard(_ old: WorkflowCreateDraft) { if draft === old { draft = nil } }

    func review(_ draft: WorkflowCreateDraft) async {
        guard let sel = container, sel.id == draft.project else { return }
        await load { [api] in
            await draft.review { try await api.workflowDraftPreview(sel.baseUrl, sel.id, $0, actor: sel.humanAgentId) }
        }
    }

    /// Saves the draft that the server reviewed. `opened` gets the new workflow.
    func save(_ draft: WorkflowCreateDraft, opened: @escaping @MainActor (WorkflowDto) -> Void) {
        guard draft.reviewed else { return }
        saves.send(draft.write, label: "Save workflow", notice: .init("Workflow saved"), made: { [weak self] in
            self?.discard(draft)
            opened($0)
        })
    }

    // MARK: hidden workflows

    /// Each time the screen opens. When it cannot be read, the rows of before stay.
    func loadHidden(in selected: StoredContainer?) async {
        follow(selected)
        await load { [self] in
            guard let sel = container else { return }
            hiddenReads += 1
            let mine = hiddenReads, asked = saves.count
            hiddenLoading = true
            let page = try? await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId,
                                                status: nil, cursor: nil, visibility: "hidden")
            guard mine == hiddenReads else { return }
            hiddenLoading = false
            if let page { hidden = page.workflows.map { saves.newest($0, asked: asked) }.filter(\.hidden) }
        }
    }

    /// Restore on a hidden card and in the notice after a hide: at once, with no sheet. When the
    /// workflow cannot be read, nothing changes (as on Android).
    func restore(_ id: String) async {
        await load { [self] in
            guard let sel = container, !restoring, !saves.busy else { return }
            restoring = true
            let fresh = try? await read(id, sel)
            guard isOpen(sel) else { return }
            restoring = false
            guard let fresh else { return }
            saves.send(.workflow(id, "restore", revision: fresh.revision, key: WorkflowWrite.newKey(), reason: ""),
                       label: "Restore workflow", notice: .init("Workflow restored")) { [self] in
                Task { await refresh() }
            }
        }
    }

    /// The known tasks of these workflows get the newer copy. For a task that is not in its workflow
    /// any more, the server is asked where it is now.
    private func renewMemberships(from rows: [WorkflowDto]) {
        for (task, known) in memberships {
            guard let fresh = rows.first(where: { $0.id == known.workflow?.id }) else { continue }
            if fresh.tasks.contains(where: { $0.id == task }) {
                memberships[task] = .member(fresh)
            } else if let sel = container {
                memberships[task] = nil
                Task { await readMembership(of: task, sel) }
            }
        }
    }

    /// The workflow page could not read its workflow again.
    func readFailed(_ id: String) { staleIds.insert(id) }

    // MARK: the workflow of a task

    /// A loaded workflow that has the task comes first, then what the server said about the task.
    func membership(of task: String) -> WorkflowMembership {
        if support == .unsupported { return .none }
        if let known = listed(task) { return .member(known) }
        return memberships[task] ?? .checking
    }

    func isStale(_ workflow: WorkflowDto) -> Bool { staleIds.contains(workflow.id) }

    /// The links of this project's messages can open workflows; nil on a server without workflows.
    var links: WorkflowLinks? {
        guard support != .unsupported, support != .checking else { return nil }
        let known = loaded + memberships.values.compactMap(\.workflow)
        return WorkflowLinks(titles: Dictionary(known.map { ($0.id, $0.title) }, uniquingKeysWith: { first, _ in first }))
    }

    private func listed(_ task: String) -> WorkflowDto? {
        loaded.first { w in w.tasks.contains { $0.id == task } }
    }

    /// Asks the server for the workflow of a task each time its page opens. What is known stays on
    /// the screen: when the server cannot be read, a known workflow is marked "last loaded".
    func check(_ task: String, in selected: StoredContainer?) async {
        follow(selected)
        guard let sel = container, support != .unsupported else { return }
        await load { await self.readMembership(of: task, sel) }
    }

    private func readMembership(of task: String, _ sel: StoredContainer) async {
        let mine = (checks[task] ?? 0) + 1
        checks[task] = mine
        func isNewest() -> Bool { mine == checks[task] && isOpen(sel) }
        if case .failed? = memberships[task] { memberships[task] = nil }
        do {
            if let known = listed(task) {
                let fresh = try await read(known.id, sel)
                guard isNewest() else { return }
                if fresh.tasks.contains(where: { $0.id == task }) {
                    keep(fresh, for: task)
                    return
                }
                memberships[task] = nil
                replace(fresh)
            }
            let id = try await workflowId(of: task, sel)
            guard isNewest() else { return }
            guard let id else {
                memberships[task] = WorkflowMembership.none
                return
            }
            let fresh = try await read(id, sel)
            guard isNewest() else { return }
            keep(fresh, for: task)
        } catch {
            guard isNewest() else { return }
            switch membership(of: task) {
            case let .member(known):
                staleIds.insert(known.id)
                memberships[task] = .member(known)
            case .none: break
            case .checking, .failed: memberships[task] = .failed(WorkflowPageModel.message(error))
            }
        }
    }

    /// Reads one workflow. A change that came back while the read was on its way is newer.
    func read(_ id: String, _ sel: StoredContainer) async throws -> WorkflowDto {
        let asked = saves.count
        return saves.newest(try await api.workflow(sel.baseUrl, id, actor: sel.humanAgentId), asked: asked)
    }

    /// The answer of a check: the workflow, and what the action would do. The revision is the one of
    /// this answer, also when a save that came back later gives a newer workflow.
    func readImpact(_ id: String, _ check: String, tasks: [String], holds: [String],
                    _ sel: StoredContainer) async throws -> (WorkflowDto, (WorkflowImpactDto, Int)) {
        let asked = saves.count
        let answer = try await api.workflowImpact(sel.baseUrl, id, check, tasks: tasks, holds: holds, actor: sel.humanAgentId)
        return (saves.newest(answer.workflow, asked: asked), (answer.impact, answer.workflow.revision))
    }

    /// The answer stays when the list loads other rows, for example for another chip.
    private func keep(_ fresh: WorkflowDto, for task: String) {
        memberships[task] = nil
        replace(fresh)
        memberships[task] = .member(fresh)
    }

    /// nil also on an older server, which does not have the route.
    private func workflowId(of task: String, _ sel: StoredContainer) async throws -> String? {
        do {
            return try await api.workflowId(sel.baseUrl, sel.id, ofTask: task, actor: sel.humanAgentId)
        } catch let error as WorkflowApiError where error.status == 404 {
            return nil
        }
    }

    private func isOpen(_ sel: StoredContainer) -> Bool {
        container?.id == sel.id && container?.humanAgentId == sel.humanAgentId
    }

    private func loadNextPage() async {
        guard let sel = container, let cursor = nextCursor, canLoadMore else { return }
        let mine = generation, asked = saves.count
        loadingMore = true
        do {
            let page = try await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId,
                                               status: filter.serverStatus, cursor: cursor)
            guard mine == generation else { return }
            let known = Set(loaded.map(\.id))
            // A workflow that was hidden while this page was on its way is not in the list any more.
            let rows = page.workflows.map { saves.newest($0, asked: asked) }.filter { !$0.hidden }
            loaded += rows.filter { !known.contains($0.id) }
            renewMemberships(from: rows)
            nextCursor = page.nextCursor
            capability = page.capability
            stale = false
        } catch {
            guard mine == generation else { return }
            stale = true
        }
        loadingMore = false
    }

    private func loadFirstPage() async {
        guard let sel = container else { return }
        generation += 1
        let mine = generation, asked = saves.count
        loading = true
        loadingMore = false
        do {
            let page = try await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId,
                                               status: filter.serverStatus, cursor: nil)
            guard mine == generation else { return }
            let before = known
            loaded = page.workflows.map { saves.newest($0, asked: asked) }.filter { !$0.hidden }
            others = filter.serverStatus == nil ? [] : rest(of: before)
            renewMemberships(from: loaded)
            nextCursor = page.nextCursor
            capability = page.capability
            stale = false
            staleIds.subtract(loaded.map(\.id))
        } catch {
            guard mine == generation else { return }
            if loaded.isEmpty {
                support = Self.support(after: error)
            } else {
                stale = true
                staleIds.formUnion(loaded.map(\.id))
            }
        }
        loading = false
    }

    private static func support(after error: Error) -> WorkflowSupport {
        .failed(error as? WorkflowApiError ?? WorkflowApiError(message: WorkflowApiError.connection))
    }
}

import Foundation
import Observation

/// The Workflows tab's state for the open project (Android: `WorkflowsController`). It lives in
/// `AppModel`, so the list, its chip and its search stay when the person goes to another tab.
@MainActor
@Observable
final class WorkflowsModel {
    @ObservationIgnored private let api: OrchaApiClient
    @ObservationIgnored private let store: ContainerStore

    private(set) var container: StoredContainer?
    private(set) var part: WorkflowsPart = .workflows

    private(set) var support: WorkflowSupport = .checking
    private(set) var capability: WorkflowCapabilityDto?

    private(set) var loaded: [WorkflowDto] = []
    private(set) var nextCursor: String?
    private(set) var loading = false
    private(set) var loadingMore = false
    /// A refresh failed after rows were shown: the rows stay, under the Retry banner.
    private(set) var stale = false
    private(set) var filter: WorkflowUx.Filter = .open
    var query = ""
    var ownerId: String?

    /// Goes up with each new first-page load. An answer asked for before that is dropped, so a slow
    /// answer of another project or another chip never shows.
    @ObservationIgnored private var generation = 0

    init(api: OrchaApiClient, store: ContainerStore) {
        self.api = api
        self.store = store
    }

    var shown: [WorkflowDto] {
        WorkflowUx.visible(loaded, filter: filter, query: query, ownerId: ownerId)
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
    func bind(_ selected: StoredContainer?) async {
        guard let selected else { return }
        let same = container?.id == selected.id && container?.humanAgentId == selected.humanAgentId
        let moved = same && container?.baseUrl != selected.baseUrl
        container = selected
        guard !same else {
            if moved, loading || stale || support != .supported { await refresh() }
            return
        }
        part = store.workflowsPart(for: selected.id)
        capability = nil
        loaded = []
        nextCursor = nil
        filter = .open
        query = ""
        ownerId = nil
        await load(readSupport)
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

    func select(_ next: WorkflowUx.Filter) async {
        let ask = next.serverStatus != filter.serverStatus
        filter = next
        if ask { await refresh() }
    }

    func loadMore() async { await load(loadNextPage) }

    /// Not while a first page loads: the cursor belongs to the rows that this load replaces.
    var canLoadMore: Bool { nextCursor != nil && !loadingMore && !loading }

    /// The workflow page read a newer copy: the card of the list shows it too.
    func replace(_ fresh: WorkflowDto) {
        guard let i = loaded.firstIndex(where: { $0.id == fresh.id }) else { return }
        loaded[i] = fresh
    }

    private func loadNextPage() async {
        guard let sel = container, let cursor = nextCursor, canLoadMore else { return }
        let mine = generation
        loadingMore = true
        do {
            let page = try await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId,
                                               status: filter.serverStatus, cursor: cursor)
            guard mine == generation else { return }
            let known = Set(loaded.map(\.id))
            loaded += page.workflows.filter { !known.contains($0.id) }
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
        let mine = generation
        loading = true
        loadingMore = false
        do {
            let page = try await api.workflows(sel.baseUrl, sel.id, actor: sel.humanAgentId,
                                               status: filter.serverStatus, cursor: nil)
            guard mine == generation else { return }
            loaded = page.workflows
            nextCursor = page.nextCursor
            capability = page.capability
            stale = false
        } catch {
            guard mine == generation else { return }
            if loaded.isEmpty {
                support = Self.support(after: error)
            } else {
                stale = true
            }
        }
        loading = false
    }

    private static func support(after error: Error) -> WorkflowSupport {
        .failed(error as? WorkflowApiError ?? WorkflowApiError(message: WorkflowApiError.connection))
    }
}

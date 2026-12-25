import Foundation

/// The pages the Tasks tab reads past the snapshot's 1000 rows, for one project (Android
/// `TaskPagesController`). The pages stay across the 30-second polls and while a task or another
/// screen is open, until the project changes (`bind`) or the person pulls to refresh (`reset`).
@MainActor
@Observable
final class TaskPages {
    /// The project the pages belong to.
    private(set) var containerId: String?
    /// Rows read with "Load more (N more)".
    private(set) var extra: [TaskDto] = []
    /// `extra` in the Tasks tab order, sorted once per page.
    private(set) var extraOrdered: [TaskDto] = []
    private(set) var loading = false
    /// The last page read failed: the row shows `TaskPaging.retryLabel`.
    private(set) var failed = false

    typealias Fetch = (StoredContainer, Int) async throws -> ContainerTaskPage
    /// Reads one page; the model sets it (tests pass their own).
    @ObservationIgnored var fetch: Fetch?
    @ObservationIgnored private var job: Task<Void, Never>?
    /// Runs after `extra` changes (the model rebuilds the Tasks tab rows).
    @ObservationIgnored var onChange: (() -> Void)?

    init(fetch: Fetch? = nil) {
        self.fetch = fetch
    }

    /// Another project drops the pages of the last one.
    func bind(_ containerId: String?) {
        guard self.containerId != containerId else { return }
        clear()
        self.containerId = containerId
    }

    /// Pull to refresh: back to the snapshot rows only.
    func reset() { clear() }

    /// Reads the next page after the loaded rows (`snapshot` first, then the kept pages). One read at a time.
    ///
    /// A task can move from the snapshot rows into a page already read (it left in progress, and the server
    /// sorts it later). The 30-second poll reads only the snapshot rows, so that task is in neither list, and
    /// the next page would read the same rows again. So when a page brings no new task, the kept pages go and
    /// the read starts again right after the snapshot rows.
    func loadMore(_ container: StoredContainer, snapshot: [TaskDto]) {
        bind(container.id)
        guard !loading else { return }
        loading = true
        failed = false
        let kept0 = extra
        job = Task { [weak self] in
            guard let self else { return }
            var kept = kept0
            var page = await self.read(container, offset: TaskPaging.merge(snapshot, kept).count)
            if let read = page, !kept.isEmpty, !Self.bringsNewTask(read.tasks, snapshot: snapshot, kept: kept) {
                kept = []
                page = await self.read(container, offset: snapshot.count)
            }
            // `bind` or `reset` cancelled this read and cleared the state already.
            guard !Task.isCancelled, self.containerId == container.id else { return }
            if let page { self.setExtra(TaskPaging.addPage(kept, page.tasks)) } else { self.failed = true }
            self.loading = false
            self.job = nil
        }
    }

    /// Waits for the page read in flight (tests).
    func settle() async { await job?.value }

    static func bringsNewTask(_ page: [TaskDto], snapshot: [TaskDto], kept: [TaskDto]) -> Bool {
        var known = Set(snapshot.map(\.id))
        known.formUnion(kept.map(\.id))
        return page.contains { !known.contains($0.id) }
    }

    /// One page, or nil when the read fails. A read that runs out of time is a failure too (the row shows Retry).
    private func read(_ container: StoredContainer, offset: Int) async -> ContainerTaskPage? {
        guard let fetch else { return nil }
        return try? await fetch(container, offset)
    }

    private func clear() {
        job?.cancel()
        job = nil
        loading = false
        failed = false
        setExtra([])
    }

    private func setExtra(_ rows: [TaskDto]) {
        if rows.isEmpty, extra.isEmpty { return }
        extra = rows
        extraOrdered = rows.sorted(by: WorkspaceParts.tasksTabOrder)
        onChange?()
    }
}

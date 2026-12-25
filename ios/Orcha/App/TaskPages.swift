import Foundation

/// One open task page. The page holds it, so it goes when the page closes.
final class OpenTask {
    var id = ""
}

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
    /// The last read (a "Load more" or a reread). Each read waits for the one before it, so two
    /// reads never change `extra` at the same time.
    @ObservationIgnored private var job: Task<Void, Never>?
    /// `bind` and `reset` add one: a read that started before them changes nothing when it ends.
    @ObservationIgnored private var generation = 0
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
        let gen = generation
        let before = job
        job = Task { [weak self] in
            await before?.value
            guard let self, self.generation == gen else { return }
            var kept = self.extra
            var page = await self.read(container, offset: TaskPaging.merge(snapshot, kept).count)
            if let read = page, !kept.isEmpty, !Self.bringsNewTask(read.tasks, snapshot: snapshot, kept: kept) {
                kept = []
                page = await self.read(container, offset: snapshot.count)
            }
            // `bind` or `reset` stopped this read and cleared the state already.
            guard self.generation == gen else { return }
            if let page { self.setExtra(TaskPaging.addPage(kept, page.tasks)) } else { self.failed = true }
            self.loading = false
        }
    }

    /// Reads the kept pages again, after the person changed something (a refresh that follows a write).
    ///
    /// The 30-second poll reads only the snapshot rows, so a kept row is the copy from the moment its page
    /// was read: after the person turns Autonomy on or closes a task past the 1000 rows, the row would keep
    /// the old values. This reads the same number of rows again, right after the snapshot rows, and replaces
    /// the kept pages. A read that fails there keeps the old copy; "Load more" then stays as it was.
    ///
    /// A new task that sorts in front (a new in-progress task) moves every later row down, so the same number
    /// of rows can end before the last kept task. The read then goes on, page by page, until each kept task
    /// is back (at most as many more pages as the kept range has). A read that fails there ends the reading.
    /// A kept task still not found (it moved far, is gone, or the read failed) keeps its old copy, so its open
    /// task page does not turn into "Task not found".
    ///
    /// After `bind` or `reset` (another project, or a pull to refresh) the reread writes nothing: they cancel
    /// the read in flight, so it fails, and its rows are the last project's or the pages the person dropped.
    ///
    /// `open`: the tasks on the open task pages. One that is not in the snapshot rows is looked for to the last
    /// page (finished tasks sort last, so a task that the person just accepted can be there). With no page read
    /// before, that search adds no rows to the Tasks tab.
    ///
    /// Returns the rows that the server sent now, never an old copy (Android `TaskPagesController.reread`).
    @discardableResult
    func reread(_ container: StoredContainer, snapshot: [TaskDto], open: Set<String> = []) async -> [TaskDto] {
        let sought = open.subtracting(snapshot.map(\.id))
        guard containerId == container.id, !extra.isEmpty || !sought.isEmpty else { return [] }
        var answer: [TaskDto] = []
        let gen = generation
        let before = job
        let run = Task { [weak self] in
            await before?.value
            guard let self, self.generation == gen, !self.extra.isEmpty || !sought.isEmpty else { return }
            let old = self.extra
            let inSnapshot = Set(snapshot.map(\.id))
            let want = TaskPaging.merge(snapshot, old).count - snapshot.count
            let end = snapshot.count + want
            var rows: [TaskDto] = []
            var offset = snapshot.count
            var more = true
            while offset < end {
                guard let page = await self.read(container, offset: offset), self.generation == gen else { return }
                if page.tasks.isEmpty { more = false; break }
                rows = TaskPaging.addPage(rows, page.tasks)
                offset += page.tasks.count
                more = page.hasMore ?? true
            }
            var pagesLeft = max(1, (want + TaskPaging.serverPage - 1) / TaskPaging.serverPage)
            while more {
                let seeks = !sought.isSubset(of: rows.map(\.id))
                guard seeks || (pagesLeft > 0 && !Self.lost(old, inSnapshot: inSnapshot, rows: rows).isEmpty) else { break }
                pagesLeft -= 1
                let before = rows.count
                let page = await self.read(container, offset: offset)
                guard self.generation == gen else { return }
                guard let page, !page.tasks.isEmpty else { break }
                rows = TaskPaging.addPage(rows, page.tasks)
                offset += page.tasks.count
                // A page without a new task: the server does not page any further.
                more = (page.hasMore ?? true) && rows.count > before
            }
            answer = rows
            guard !old.isEmpty else { return }
            rows += Self.lost(old, inSnapshot: inSnapshot, rows: rows)
            // No write after `bind` or `reset`.
            guard self.generation == gen, rows != self.extra else { return }
            self.setExtra(rows)
        }
        job = run
        await run.value
        return generation == gen ? answer : []
    }

    /// Kept rows that are neither in the snapshot nor in the rows read again.
    static func lost(_ old: [TaskDto], inSnapshot: Set<String>, rows: [TaskDto]) -> [TaskDto] {
        let read = Set(rows.map(\.id))
        return old.filter { !inSnapshot.contains($0.id) && !read.contains($0.id) }
    }

    /// Changes one kept row in place (the model calls it next to the same change on a snapshot row).
    func patch(_ id: String, _ change: (inout TaskDto) -> Void) {
        guard let i = extra.firstIndex(where: { $0.id == id }) else { return }
        var rows = extra
        change(&rows[i])
        guard rows != extra else { return }
        setExtra(rows)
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
        generation += 1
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

import Foundation
import Testing
@testable import Orcha

/// Task 79f2ecf0: true task counts from `task_status_counts` and "Load more (N more)" past the
/// snapshot's 1000 rows. Same rules and words as Android (TaskPagingTest, TaskPagesControllerTest,
/// TasksPastCapTest).
@MainActor
struct TaskPagingTests {
    private struct ReadFailed: Error {}

    private static func task(_ n: Int, _ status: String = "completed", root: Bool = false, title: String? = nil) -> TaskDto {
        var t = TaskDto(id: "t\(n)", title: title ?? "Task \(n)")
        t.status = status
        t.isRoot = root
        // A distinct time per task, so the tab order has no ties.
        t.createdAt = String(format: "2026-12-01T10:%02ld:%02ldZ", (n / 60) % 60, n % 60)
        return t
    }

    /// The root task plus `count - 1` finished tasks: the first `count` rows of a project.
    private static func rows(_ count: Int) -> [TaskDto] {
        [task(0, "in_progress", root: true)] + (1..<count).map { task($0) }
    }

    private static let project = StoredContainer(id: "p1", displayName: "P", baseUrl: "http://x", humanAgentId: "h1",
                                                 humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)

    private static func snapshotJSON(taskTotal: Int?, counts: String?) -> String {
        let total = taskTotal.map { #","task_total":\#($0)"# } ?? ""
        let byStatus = counts.map { #","task_status_counts":\#($0)"# } ?? ""
        return #"{"container":{"id":"p1","name":"P","status":"active"},"agents":[],"requests":[],"tasks":[]\#(total)\#(byStatus)}"#
    }

    /// Records each offset it is asked for and answers from `answer`.
    private final class Server {
        var offsets: [Int] = []
        var answer: (Int) throws -> [TaskDto]
        /// Every task in the project; `has_more` follows it, as on the server.
        var total = 1001
        init(_ answer: @escaping (Int) throws -> [TaskDto]) { self.answer = answer }
        func fetch(_ c: StoredContainer, _ offset: Int) throws -> ContainerTaskPage {
            offsets.append(offset)
            let tasks = try answer(offset)
            return ContainerTaskPage(tasks: tasks, total: total, hasMore: offset + tasks.count < total)
        }
    }

    private static func pages(_ server: Server) -> TaskPages {
        TaskPages(fetch: { c, offset in try server.fetch(c, offset) })
    }

    // MARK: the snapshot fields

    @Test func theSnapshotReadsTheTrueTotalAndCounts() throws {
        let snap = try JSONDecoder().decode(ContainerSnapshot.self, from: Data(
            Self.snapshotJSON(taskTotal: 1001, counts: #"{"completed":990,"in_progress":10}"#).utf8))
        #expect(snap.taskTotal == 1001)
        #expect(snap.taskStatusCounts == ["completed": 990, "in_progress": 10])
    }

    @Test func anOlderServerWithoutTheFieldsKeepsTheOldTab() throws {
        let snap = try JSONDecoder().decode(ContainerSnapshot.self, from: Data(Self.snapshotJSON(taskTotal: nil, counts: nil).utf8))
        #expect(snap.taskTotal == nil)
        #expect(snap.taskStatusCounts == nil)
        // No server row, and the pills count the loaded rows as before.
        let rows = Self.rows(1000)
        #expect(TaskPaging.remaining(taskTotal: snap.taskTotal, loaded: rows.count) == 0)
        let counts = TaskPaging.scopeCounts(rows, serverCounts: snap.taskStatusCounts)
        #expect(counts[.all] == 1000)
        #expect(counts[.done] == 999)
        #expect(counts[.active] == 1)
    }

    // MARK: 1000 and 1001 tasks

    @Test func exactly1000TasksShowAll1000AndNoServerRow() {
        let rows = Self.rows(1000)
        // task_status_counts leaves out the root; the loaded root row adds it back.
        let counts = TaskPaging.scopeCounts(rows, serverCounts: ["completed": 999])
        #expect(counts[.all] == 1000)
        #expect(TaskPaging.remaining(taskTotal: 1000, loaded: rows.count) == 0)
    }

    /// Row 500: the Search tab reads the same kept pages. Before the page is read, it says that not all tasks are loaded.
    @Test func searchFindsTask1001AfterThePageIsRead() async {
        let rows = Self.rows(1000)
        func words(_ loaded: [TaskDto], _ total: Int?) -> String {
            SearchTabView.nothing("balcony", more: TaskPaging.remaining(taskTotal: total, loaded: loaded.count) > 0)
        }
        let late = Self.task(1000, title: "Water the balcony")
        #expect(SearchTabView.matches(rows, "balcony").isEmpty)
        #expect(words(rows, 1001) == "Nothing matches in the loaded tasks. Load more to search the rest.")
        for total in [1000, nil] { #expect(words(rows, total) == "Nothing matches “balcony”. Try a title, an agent, or a status.") }

        let server = Server { _ in [Self.task(999), late] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        let all = TaskPaging.merge(rows, pages.extra)
        #expect(SearchTabView.matches(all, "BALCONY").map(\.id) == ["t1000"])
        #expect(words(all, 1001) == words(rows, 1000))
    }

    @Test func task1001ShowsAll1001AndLoadMoreOneMore() async {
        let rows = Self.rows(1000)
        let counts = TaskPaging.scopeCounts(rows, serverCounts: ["completed": 1000])
        #expect(counts[.all] == 1001)
        #expect(counts[.done] == 1000)
        #expect(counts[.active] == 1)
        let remaining = TaskPaging.remaining(taskTotal: 1001, loaded: rows.count)
        #expect(remaining == 1)
        #expect(TaskPaging.loadMoreLabel(remaining) == "Load more (1 more)")

        // The tap reads the next page at offset = loaded tasks; the server sends task 1001 and a
        // task the snapshot holds already (it moved): no duplicate row.
        let server = Server { _ in [Self.task(999), Self.task(1000)] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        #expect(pages.loading)
        await pages.settle()
        #expect(server.offsets == [1000])
        #expect(!pages.loading && !pages.failed)
        let all = TaskPaging.merge(rows, pages.extra)
        #expect(all.count == 1001)
        #expect(all.last?.id == "t1000")
        #expect(Set(all.map(\.id)).count == 1001)
        #expect(TaskPaging.remaining(taskTotal: 1001, loaded: all.count) == 0)
    }

    // MARK: merge rules

    @Test func theSnapshotRowWinsAndANewerPageRowReplacesAnOlderOne() {
        let polled = Self.task(5, "in_progress", title: "From the poll")
        let paged = Self.task(5, title: "From a page")
        #expect(TaskPaging.merge([polled], [paged]).map(\.title) == ["From the poll"])

        let newer = Self.task(7, "cancelled", title: "Newer")
        let kept = TaskPaging.addPage([Self.task(7), Self.task(8)], [newer])
        #expect(kept.map(\.id) == ["t8", "t7"])
        #expect(kept.last?.title == "Newer")
    }

    @Test func theTabRowsKeepTheTabOrder() {
        let snapshot = [Self.task(1, "in_progress"), Self.task(2, "completed")].sorted(by: WorkspaceParts.tasksTabOrder)
        let extra = [Self.task(3, "ready"), Self.task(1, "completed")].sorted(by: WorkspaceParts.tasksTabOrder)
        let rows = TaskPaging.tabRows(snapshot, extra)
        let expected = TaskPaging.merge(snapshot, extra).sorted(by: WorkspaceParts.tasksTabOrder)
        #expect(rows.map(\.id) == expected.map(\.id))
        #expect(rows.count == 3)
    }

    @Test func aLensOrSearchCountsTheLoadedRows() {
        // The tab passes no server counts for a lens or a search.
        let rows = [Self.task(1, "in_progress"), Self.task(2)]
        let counts = TaskPaging.scopeCounts(rows, serverCounts: nil)
        #expect(counts[.all] == 2)
        #expect(counts[.active] == 1)
        #expect(counts[.backlog] == nil)
    }

    // MARK: the page reads

    @Test func aFailedReadShowsRetryAndATapTriesAgain() async {
        var fail = true
        let server = Server { _ in
            if fail { throw ReadFailed() }
            return [Self.task(1000)]
        }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        #expect(pages.failed)
        #expect(!pages.loading)
        #expect(pages.extra.isEmpty)
        #expect(TaskPaging.retryLabel == "Couldn't load more. Tap to retry.")

        fail = false
        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        #expect(!pages.failed)
        #expect(pages.extra.map(\.id) == ["t1000"])
        #expect(server.offsets == [1000, 1000])
    }

    @Test func aPageWithNoNewTaskReadsAgainAfterTheSnapshotRows() async {
        let rows = Self.rows(1000)
        let server = Server { offset in offset == 1000 ? [Self.task(1000)] : [] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        // A task left the snapshot rows into the page already read: the next page brings nothing new.
        server.answer = { offset in offset == 1001 ? [Self.task(1000)] : [Self.task(1000), Self.task(1001)] }
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        #expect(server.offsets == [1000, 1001, 1000])
        #expect(pages.extra.map(\.id) == ["t1000", "t1001"])
    }

    @Test func anotherProjectOrAPullToRefreshDropsThePages() async {
        let server = Server { _ in [Self.task(1000)] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        #expect(pages.extra.count == 1)
        pages.bind("p1")
        #expect(pages.extra.count == 1)
        pages.bind("p2")
        #expect(pages.extra.isEmpty)
        #expect(pages.containerId == "p2")

        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        #expect(pages.containerId == "p1")
        #expect(pages.extra.count == 1)
        pages.reset()
        #expect(pages.extra.isEmpty && pages.extraOrdered.isEmpty)
    }

    @Test func theSpinnerHasItsVoiceOverWords() {
        #expect(TaskPaging.loadingLabel == "Loading more tasks")
        #expect(TaskPaging.loadMoreLabel(58) == "Load more (58 more)")
        #expect(TaskPaging.searchLoadMoreLabel(58) == "Load more tasks (58 more)")
    }

    // MARK: kept pages after the person's own write (Code Reviewer round 1)

    @Test func aRereadReplacesTheKeptRowsWithTheServersNewCopy() async {
        let rows = Self.rows(1000)
        let server = Server { offset in offset == 1000 ? [Self.task(1000)] : [] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        server.answer = { offset in offset == 1000 ? [Self.task(1000, "cancelled")] : [] }
        await pages.reread(Self.project, snapshot: rows)
        #expect(server.offsets == [1000, 1000])
        #expect(pages.extra.map(\.status) == ["cancelled"])
        // The same number of rows stays loaded: "Load more" offers the same next page.
        #expect(TaskPaging.merge(rows, pages.extra).count == 1001)
    }

    @Test func aRereadCoversEveryKeptPage() async {
        let rows = Self.rows(1000)
        let server = Server { offset in (offset..<min(offset + 100, 1150)).map { Self.task($0) } }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        #expect(pages.extra.count == 150)
        await pages.reread(Self.project, snapshot: rows)
        #expect(server.offsets == [1000, 1100, 1000, 1100])
        #expect(pages.extra.count == 150)
    }

    @Test func aFailedRereadKeepsTheOldCopy() async {
        let rows = Self.rows(1000)
        let server = Server { _ in [Self.task(1000)] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: rows)
        await pages.settle()
        server.answer = { _ in throw ReadFailed() }
        await pages.reread(Self.project, snapshot: rows)
        #expect(pages.extra.map(\.id) == ["t1000"])
        #expect(!pages.failed)
    }

    @Test func noPagesMeansNoReread() async {
        let server = Server { _ in [Self.task(1000)] }
        let pages = Self.pages(server)
        pages.bind("p1")
        await pages.reread(Self.project, snapshot: Self.rows(1000))
        #expect(server.offsets.isEmpty)
    }

    /// Rows `offset..<offset + 100` of `all`, as the paged route answers them.
    private static func slice(_ all: [TaskDto], _ offset: Int) -> [TaskDto] {
        offset >= all.count ? [] : Array(all[offset..<min(offset + 100, all.count)])
    }

    @Test func aNewTaskInFrontMovesTheKeptRowsDownAndTheRereadStillFindsThem() async {
        let first = Self.rows(1200)
        let server = Server { offset in Self.slice(first, offset) }
        server.total = 1200
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: Array(first[0..<1000]))
        await pages.settle()
        #expect(pages.extra.map(\.id).last == "t1099")
        // Someone adds an in-progress task that sorts in front, and the person closes t1099.
        var now = first
        now.insert(Self.task(5000, "in_progress"), at: 1)
        now[now.firstIndex(where: { $0.id == "t1099" })!].status = "cancelled"
        let shifted = now
        server.answer = { offset in Self.slice(shifted, offset) }
        server.total = 1201
        await pages.reread(Self.project, snapshot: Array(shifted[0..<1000]))
        // The same 100 rows end at t1098, so one more page brings t1099 back.
        #expect(server.offsets == [1000, 1000, 1100])
        #expect(pages.extra.first { $0.id == "t1099" }?.status == "cancelled")
        #expect(pages.extra.contains { $0.id == "t999" })
    }

    @Test func aKeptTaskTheRereadCannotFindKeepsItsOldCopy() async {
        let server = Server { offset in offset == 1000 ? [Self.task(1000)] : [] }
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        // The task is no longer past the snapshot rows: the page is empty.
        server.answer = { _ in [] }
        server.total = 1000
        await pages.reread(Self.project, snapshot: Self.rows(1000))
        #expect(server.offsets == [1000, 1000])
        #expect(pages.extra.map(\.id) == ["t1000"])
    }

    @Test func theRereadStopsAfterAsManyMorePagesAsItKept() async {
        let first = Self.rows(1500)
        let server = Server { offset in Self.slice(first, offset) }
        server.total = 1500
        let pages = Self.pages(server)
        pages.loadMore(Self.project, snapshot: Array(first[0..<1000]))
        await pages.settle()
        #expect(pages.extra.count == 100)
        // 300 new tasks sort in front: the kept rows are now three pages down.
        let shifted = Array(first[0..<1]) + (5000..<5300).map { Self.task($0, "in_progress") } + Array(first[1...])
        server.answer = { offset in Self.slice(shifted, offset) }
        server.total = shifted.count
        await pages.reread(Self.project, snapshot: Array(shifted[0..<1000]))
        // The kept range is one page, so one more page at most; the rest keep their old copy.
        #expect(server.offsets == [1000, 1000, 1100])
        #expect(pages.extra.contains { $0.id == "t1099" })
        #expect(Set(pages.extra.map(\.id)).isSuperset(of: (1000..<1100).map { "t\($0)" }))
    }

    // MARK: a project switch or a pull to refresh during the reread (Code Reviewer round 3)

    /// Project "p1", 1200 tasks, one kept page (t1000...t1099); then a task in front moves every row down
    /// one, so the reread reads on at offset 1100. `readOn` runs inside that read, which then fails (a
    /// cancelled `URLSession` read throws).
    private static func rereadThatReadsOn(readOn: @escaping () -> Void)
        -> (fetch: TaskPages.Fetch, shift: () -> [TaskDto]) {
        var all = Self.rows(1200)
        let fetch: TaskPages.Fetch = { _, offset in
            if offset == 1100, all.count == 1201 {
                readOn()
                throw ReadFailed()
            }
            let tasks = Self.slice(all, offset)
            return ContainerTaskPage(tasks: tasks, total: all.count, hasMore: offset + tasks.count < all.count)
        }
        let shift = {
            all.insert(Self.task(5000, "in_progress"), at: 1)
            return Array(all[0..<1000])
        }
        return (fetch, shift)
    }

    @Test func anotherProjectDuringTheReadOnKeepsTheOldRowsOut() async {
        let pages = TaskPages()
        var readOn = false
        let laptop = Self.rereadThatReadsOn { readOn = true; pages.bind("p2") }
        pages.fetch = laptop.fetch
        pages.loadMore(Self.project, snapshot: Array(Self.rows(1200)[0..<1000]))
        await pages.settle()
        #expect(pages.extra.count == 100)
        await pages.reread(Self.project, snapshot: laptop.shift())
        #expect(readOn)
        #expect(pages.containerId == "p2")
        #expect(pages.extra.isEmpty && pages.extraOrdered.isEmpty)
    }

    @Test func aPullToRefreshDuringTheReadOnKeepsThePagesDropped() async {
        let pages = TaskPages()
        var readOn = false
        let laptop = Self.rereadThatReadsOn { readOn = true; pages.reset() }
        pages.fetch = laptop.fetch
        pages.loadMore(Self.project, snapshot: Array(Self.rows(1200)[0..<1000]))
        await pages.settle()
        await pages.reread(Self.project, snapshot: laptop.shift())
        #expect(readOn)
        #expect(pages.containerId == "p1")
        #expect(pages.extra.isEmpty)
        #expect(!pages.loading && !pages.failed)
    }

    /// Through the model: the person switches to another project while the reread reads on. That project's
    /// Tasks tab and task lookup show none of the last project's tasks.
    @Test func theModelShowsNoneOfTheLastProjectsTasksAfterASwitch() async {
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "task-pages-r3-\(UUID().uuidString)")!))
        let other = StoredContainer(id: "p2", displayName: "Q", baseUrl: "http://y", humanAgentId: "h1",
                                    humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        var readOn = false
        let laptop = Self.rereadThatReadsOn { readOn = true; model.selectedContainer = other }
        model.taskPages.fetch = laptop.fetch
        model.selectedContainer = Self.project
        model.taskPages.loadMore(Self.project, snapshot: Array(Self.rows(1200)[0..<1000]))
        await model.taskPages.settle()
        #expect(model.task("t1050") != nil)
        await model.taskPages.reread(Self.project, snapshot: laptop.shift())
        #expect(readOn)
        #expect(model.taskPages.containerId == "p2")
        #expect(model.taskPages.extra.isEmpty)
        #expect(model.tasksTabRows.isEmpty)
        #expect(model.task("t1050") == nil)
    }

    @Test func aPatchChangesTheKeptRow() async {
        let server = Server { _ in [Self.task(1000)] }
        let pages = Self.pages(server)
        var changes = 0
        pages.onChange = { changes += 1 }
        pages.loadMore(Self.project, snapshot: Self.rows(1000))
        await pages.settle()
        pages.patch("t1000") { $0.autonomy = "on" }
        pages.patch("t9999") { $0.autonomy = "on" }
        #expect(pages.extra.first?.autonomyOn == true)
        #expect(pages.extraOrdered.first?.autonomyOn == true)
        #expect(changes == 2)
    }
}

/// The model with a real `OrchaApiClient` on a `StubServer`: a task read with "Load more" shows what the
/// person changed, and the 30-second poll does not read the pages (Code Reviewer round 1 on PR #540).
@MainActor
struct TaskPagesAfterWriteTests {
    /// The server's state for task t1000 (past the 1000 rows) and the requests it saw.
    private final class Laptop: @unchecked Sendable {
        private let lock = NSLock()
        private var _autonomy = "off"
        private var _status = "completed"
        var autonomy: String { get { lock.withLock { _autonomy } } set { lock.withLock { _autonomy = newValue } } }
        var status: String { get { lock.withLock { _status } } set { lock.withLock { _status = newValue } } }

        func answer(_ r: StubServer.Request, staticPage: Bool) -> StubServer.Response {
            if r.path.hasPrefix("/api/containers/A/tasks?") {
                let a = staticPage ? "off" : autonomy, s = staticPage ? "completed" : status
                let rev = a == "on" ? 2 : 1
                return .init(json: #"{"tasks":[{"id":"t1000","title":"Past the cap","status":"\#(s)","autonomy":"\#(a)","autonomy_revision":\#(rev)}],"total":1001,"has_more":false}"#)
            }
            if r.method == "PUT", r.path == "/api/tasks/t1000/autonomy" {
                autonomy = "on"
                return .init(json: #"{"autonomy":"on","autonomy_revision":2}"#)
            }
            if r.method == "POST", r.path == "/api/tasks/t1000/cancel" {
                status = "cancelled"
                return .init(json: "{}")
            }
            if r.path == "/api/containers/A" {
                return .init(json: #"{"container":{"id":"A","name":"A","status":"active"},"agents":[],"requests":[],"tasks":[],"task_total":1001,"task_status_counts":{"completed":1001}}"#)
            }
            return .init(status: 404, json: #"{"detail":"Not Found"}"#)
        }
    }

    private static func model(_ base: String) -> AppModel {
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "task-pages-\(UUID().uuidString)")!))
        model.selectedContainer = StoredContainer(id: "A", displayName: "A", baseUrl: base, humanAgentId: "h1",
                                                  humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        return model
    }

    private static func pageReads(_ server: StubServer) -> Int {
        server.requests.filter { $0.path.hasPrefix("/api/containers/A/tasks?") }.count
    }

    @Test func autonomyOnAPagedTaskShowsTheNewValue() async throws {
        let laptop = Laptop()
        let server = try await StubServer { laptop.answer($0, staticPage: false) }
        let model = Self.model(server.base)
        model.loadMoreTasks()
        await model.taskPages.settle()
        #expect(model.task("t1000")?.autonomyOn == false)
        try await model.setTaskAutonomy("t1000", on: true)
        #expect(model.task("t1000")?.autonomyOn == true)
        #expect(model.task("t1000")?.autonomyRevision == 2)
    }

    /// The server's answer to the write lands on the kept copy even when the page read after it is old.
    @Test func autonomyLandsFromTheWriteAnswer() async throws {
        let laptop = Laptop()
        let server = try await StubServer { r in
            // No snapshot: the refresh after the write fails, so no reread.
            if r.path == "/api/containers/A" { return .init(status: 503, json: #"{"detail":"down"}"#) }
            return laptop.answer(r, staticPage: true)
        }
        let model = Self.model(server.base)
        model.loadMoreTasks()
        await model.taskPages.settle()
        try await model.setTaskAutonomy("t1000", on: true)
        #expect(model.task("t1000")?.autonomyOn == true)
    }

    @Test func closingAPagedTaskShowsItClosed() async throws {
        let laptop = Laptop()
        let server = try await StubServer { laptop.answer($0, staticPage: false) }
        let model = Self.model(server.base)
        model.loadMoreTasks()
        await model.taskPages.settle()
        #expect(model.task("t1000")?.status == "completed")
        #expect(await model.cancelTask("t1000", reason: nil))
        #expect(model.task("t1000")?.status == "cancelled")
        #expect(model.tasksTabRows.first { $0.id == "t1000" }?.status == "cancelled")
    }

    @Test func thePollDoesNotReadThePages() async throws {
        let laptop = Laptop()
        let server = try await StubServer { laptop.answer($0, staticPage: false) }
        let model = Self.model(server.base)
        model.loadMoreTasks()
        await model.taskPages.settle()
        #expect(Self.pageReads(server) == 1)
        await model.refresh(rereadPages: false)
        #expect(Self.pageReads(server) == 1)
        await model.refresh()
        #expect(Self.pageReads(server) == 2)
        #expect(model.task("t1000") != nil)
    }
}

/// Request of CodeCleanupAgent on PR #546: a person accepts or closes a task on its open page. Finished tasks
/// sort last, so in a project with more than 1000 tasks the task leaves the snapshot rows. No page was read.
@MainActor
struct OpenTaskPastTheCapTests {
    /// 1250 tasks: 1000 snapshot rows, the rest on pages. `t5` is the last task after it is finished.
    private final class Laptop: @unchecked Sendable {
        private let lock = NSLock()
        private var _status = "needs_verification", _pagesDown = false
        var status: String { get { lock.withLock { _status } } set { lock.withLock { _status = newValue } } }
        var pagesDown: Bool { get { lock.withLock { _pagesDown } } set { lock.withLock { _pagesDown = newValue } } }

        private var order: [Int] {
            let others = (0..<1250).filter { $0 != 5 }
            return status == "needs_verification" ? [5] + others : others + [5]
        }
        private func rows(_ ids: ArraySlice<Int>) -> String {
            ids.map { #"{"id":"t\#($0)","title":"Task \#($0)","status":"\#($0 == 5 ? status : "completed")"}"# }.joined(separator: ",")
        }

        func answer(_ r: StubServer.Request) -> StubServer.Response {
            if r.path.hasPrefix("/api/containers/A/tasks?") {
                if pagesDown { return .init(status: 503, json: #"{"detail":"down"}"#) }
                let offset = URLComponents(string: r.path)?.queryItems?.first { $0.name == "offset" }?.value.flatMap(Int.init) ?? 0
                let end = min(offset + 100, 1250)
                return .init(json: #"{"tasks":[\#(rows(order[min(offset, end)..<end]))],"total":1250,"has_more":\#(end < 1250)}"#)
            }
            if r.method == "POST", r.path == "/api/tasks/t5/verify" { status = "completed"; return .init(json: "{}") }
            if r.method == "POST", r.path == "/api/tasks/t5/cancel" { status = "cancelled"; return .init(json: "{}") }
            if r.path == "/api/containers/A" {
                return .init(json: #"{"container":{"id":"A","name":"A","status":"active"},"agents":[],"requests":[],"tasks":[\#(rows(order[..<1000]))],"task_total":1250}"#)
            }
            return .init(status: 404, json: #"{"detail":"Not Found"}"#)
        }
    }

    private static func open(_ laptop: Laptop) async throws -> (model: AppModel, server: StubServer, page: OpenTask) {
        let server = try await StubServer { laptop.answer($0) }
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "open-task-\(UUID().uuidString)")!))
        model.selectedContainer = StoredContainer(id: "A", displayName: "A", baseUrl: server.base, humanAgentId: "h1",
                                                  humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        await model.refresh()
        let page = OpenTask()
        page.id = "t5"
        model.opened(page)
        #expect(model.task("t5")?.status == "needs_verification")
        return (model, server, page)
    }

    private static func pageReads(_ server: StubServer) -> Int {
        server.requests.filter { $0.path.hasPrefix("/api/containers/A/tasks?") }.count
    }

    @Test func anAcceptedTaskShowsItsNewRow() async throws {
        let (model, server, page) = try await Self.open(Laptop())
        #expect(await model.verifyTask("t5", approve: true, feedback: nil))
        #expect(model.snapshot?.tasks.contains { $0.id == "t5" } == false)
        #expect(model.task("t5")?.status == "completed")
        // It was looked for up to the last page, and the Tasks tab keeps its 1000 rows.
        #expect(Self.pageReads(server) == 3)
        #expect(model.taskPages.extra.isEmpty && model.tasksTabRows.count == 1000)
        withExtendedLifetime(page) {}
    }

    @Test func aFailedPageReadKeepsTheOldCopy() async throws {
        let laptop = Laptop()
        let (model, server, page) = try await Self.open(laptop)
        laptop.pagesDown = true
        #expect(await model.cancelTask("t5", reason: nil))
        #expect(model.task("t5")?.status == "needs_verification")
        // The next refresh finds it, and a pull does not lose it.
        laptop.pagesDown = false
        await model.pullToRefresh()
        #expect(model.task("t5")?.status == "cancelled")
        withExtendedLifetime((page, server)) {}
    }

    /// Someone else finished it: the 30-second poll reads no pages, and the open page keeps its task.
    @Test func thePollKeepsTheOpenTask() async throws {
        let laptop = Laptop()
        let (model, server, page) = try await Self.open(laptop)
        laptop.status = "completed"
        await model.refresh(rereadPages: false)
        #expect(model.task("t5")?.title == "Task 5")
        #expect(Self.pageReads(server) == 0)
        withExtendedLifetime(page) {}
    }

    @Test func aClosedPageIsNotLookedFor() async throws {
        let laptop = Laptop()
        var (model, server, page): (AppModel, StubServer, OpenTask?) = try await Self.open(laptop)
        page = nil
        _ = page
        #expect(await model.verifyTask("t5", approve: true, feedback: nil))
        #expect(Self.pageReads(server) == 0)
        _ = (model, server)
    }
}

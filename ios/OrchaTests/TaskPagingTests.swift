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
        init(_ answer: @escaping (Int) throws -> [TaskDto]) { self.answer = answer }
        func fetch(_ c: StoredContainer, _ offset: Int) throws -> ContainerTaskPage {
            offsets.append(offset)
            return ContainerTaskPage(tasks: try answer(offset), total: 1001, hasMore: false)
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
    }
}

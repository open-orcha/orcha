import Foundation
import Testing
@testable import Orcha

/// The Workflows tab: reading the server's answers, the filters and words of the list (the same as
/// Android's `WorkflowLogic`), and the list model against a real HTTP answer.
@Suite struct WorkflowListRulesTests {

    static func json(_ id: String, status: String = "active", started: Bool = true, canFinish: Bool = false,
                     hidden: Bool = false, owner: String = "h1", title: String? = nil, extra: String = "") -> String {
        """
        {"id":"\(id)","title":"\(title ?? id)","goal":"Goal of \(id)","owner_human_id":"\(owner)","status":"\(status)",
         "launch_enabled":\(started),"hidden":\(hidden),"completion":{"can_finish":\(canFinish),"blockers":[]}\(extra)}
        """
    }

    static func page(_ rows: [String], next: String? = nil) -> String {
        """
        {"workflows":[\(rows.joined(separator: ","))],"next_cursor":\(next.map { "\"\($0)\"" } ?? "null"),
         "capability":{"workflow_read":true,"workflow_human_write":true,"reason":null}}
        """
    }

    private func flow(_ json: String) throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(json.utf8))
    }

    private func sample() throws -> [WorkflowDto] {
        try [
            flow(Self.json("prep", started: false)),
            flow(Self.json("run", owner: "h2", title: "Ship comments")),
            flow(Self.json("fin", canFinish: true)),
            flow(Self.json("pause", status: "paused")),
            flow(Self.json("done", status: "completed")),
            flow(Self.json("cancel", status: "cancelled")),
            flow(Self.json("hid", status: "completed", hidden: true)),
        ]
    }

    @Test func aCardReadsTheServerFieldsAndAnOlderServerMayLeaveSomeOut() throws {
        let w = try flow("""
        {"id":"w1","title":"Ship comments on tasks","goal":"People can comment.","owner_human_id":"h1",
         "status":"active","execution_mode":"parallel","launch_enabled":true,"created_at":"2026-12-23T07:00:00+00:00",
         "progress":{"accepted":1,"total":4},
         "completion":{"can_finish":false,"blockers":[{"code":"required_tasks","message":"Every required task must have its current work accepted.","task_id":null}]},
         "tasks":[{"id":"t1","title":"A","awaiting_loop_decision":null},{"id":"t2","title":"B","awaiting_loop_decision":"limit_reached"}],
         "repeat_groups":[{"id":"g1","name":"Review","max_rounds":5,"current_round":2,"state":"open"}]}
        """)
        #expect(WorkflowUx.label(w) == "Active")
        #expect(WorkflowUx.tags(w).map(\.text) == [
            "Parallel", "Every required task must have its current work accepted.", "Round 2 of 5", "Limit reached",
        ])
        #expect(WorkflowUx.spoken(w, ownerName: "Kedar").contains("1 of 4 tasks accepted, Owner Kedar"))
        let now = try #require(MobileUx.parseInstant("2026-12-23T10:10:00Z"))
        #expect(WorkflowUx.age(w.createdAt, now: now) == "3h")

        let bare = try flow(#"{"id":"w2"}"#)
        #expect(bare.status == "active" && bare.progress.total == 0 && bare.tasks.isEmpty)
        #expect(WorkflowUx.tags(bare).map(\.text) == ["Serial"])
        #expect(WorkflowUx.spoken(bare, ownerName: nil) == "Preparing, Serial, No tasks yet")
    }

    @Test func theDecisionTagHasThreeTexts() throws {
        func tag(_ reason: String) throws -> String? {
            try WorkflowUx.decisionTag(flow(#"{"id":"w","tasks":[{"id":"t","awaiting_loop_decision":"\#(reason)"}]}"#))
        }
        #expect(try tag("limit_reached") == "Limit reached")
        #expect(try tag("stalled") == "Stalled")
        #expect(try tag("missing_outcome") == "Needs your decision")
        #expect(try tag("ask_owner") == "Needs your decision")
    }

    @Test func eachChipShowsAndCountsItsRowsAndAHiddenWorkflowIsInNone() throws {
        let rows = try sample()
        func ids(_ filter: WorkflowUx.Filter) -> [String] {
            WorkflowUx.visible(rows, filter: filter, query: "", ownerId: nil).map(\.id)
        }
        #expect(ids(.open) == ["prep", "run", "fin", "pause"])
        #expect(ids(.preparing) == ["prep"])
        #expect(ids(.active) == ["run", "fin"])
        #expect(ids(.paused) == ["pause"])
        #expect(ids(.ready) == ["fin"])
        #expect(ids(.completed) == ["done"])
        #expect(ids(.cancelled) == ["cancel"])
        #expect(ids(.all).count == 6 && WorkflowUx.count(.all, in: rows) == 6)
        #expect(WorkflowUx.Filter.allCases.map(\.label) == [
            "Open", "Preparing", "Active", "Paused", "Ready to finish", "Completed", "Cancelled", "All",
        ])
    }

    @Test func searchReadsTitleAndGoalAndTheOwnerFilterNarrowsMore() throws {
        let rows = try sample()
        #expect(WorkflowUx.visible(rows, filter: .open, query: " COMMENTS ", ownerId: nil).map(\.id) == ["run"])
        #expect(WorkflowUx.visible(rows, filter: .open, query: "goal of fin", ownerId: nil).map(\.id) == ["fin"])
        #expect(WorkflowUx.visible(rows, filter: .open, query: "comments", ownerId: "h1").isEmpty)
        #expect(WorkflowUx.owners(rows) == ["h1", "h2"])
        #expect(WorkflowUx.countLine(shown: 1, loaded: 9, more: false) == "1 of 9 loaded")
        #expect(WorkflowUx.countLine(shown: 5, loaded: 9, more: true) == "5 of 9 loaded · more available")
    }

    @Test func allGroupsTheRowsInTheFixedOrder() throws {
        let groups = WorkflowUx.grouped(try sample().filter { !$0.hidden })
        #expect(groups.map(\.label) == ["Preparing", "Active", "Ready to finish", "Paused", "Completed", "Cancelled"])
        #expect(groups.map(\.rows.count) == [1, 1, 1, 1, 1, 1])
    }

    @Test func theServersOwnSentenceIsTheErrorText() {
        func error(_ status: Int, _ body: String, write: Bool = false) -> WorkflowApiError {
            .from(status: status, body: Data(body.utf8), mutation: write)
        }
        #expect(error(403, #"{"detail":{"code":"not_a_member","message":"You are not a member."}}"#).message == "You are not a member.")
        #expect(error(409, #"{"detail":"Plain words."}"#).message == "Plain words.")
        #expect(error(422, #"{"detail":[{"loc":["title"]}]}"#).message == "Check the highlighted fields and review again. Nothing was saved.")
        #expect(error(500, "oops").message == "Embodent could not complete this request.")
        // Only a write with no clear answer is uncertain.
        #expect(error(500, "", write: true).uncertain && error(408, "", write: true).uncertain)
        #expect(!error(500, "").uncertain && !error(409, "", write: true).uncertain)
    }
}

@MainActor @Suite struct WorkflowsModelTests {
    typealias Rules = WorkflowListRulesTests

    private func model() -> WorkflowsModel {
        let defaults = UserDefaults(suiteName: "workflows-\(UUID().uuidString)")!
        return WorkflowsModel(api: OrchaApiClient(), store: ContainerStore(defaults: defaults))
    }

    private func project(_ base: String, id: String = "p1", human: String? = "h1") -> StoredContainer {
        StoredContainer(id: id, displayName: "P", baseUrl: base, humanAgentId: human, humanAlias: nil,
                        pairingToken: nil, remoteBaseUrl: nil)
    }

    private nonisolated static func answer(_ request: StubServer.Request, _ list: (String) -> StubServer.Response) -> StubServer.Response {
        request.path.hasSuffix("/capability")
            ? .init(json: #"{"workflow_read":true,"workflow_human_write":true}"#) : list(request.path)
    }

    @Test func theListLoadsAfterTheSupportCheckAndEveryCallNamesThePerson() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([Rules.json("a")])) }
        }
        let flows = model()
        #expect(flows.support == .checking)
        await flows.bind(project(server.base))
        #expect(flows.support == .supported)
        #expect(flows.shown.map(\.id) == ["a"])
        #expect(server.requests.map(\.path) == [
            "/api/containers/p1/workflows/capability", "/api/containers/p1/workflows?limit=50",
        ])
        #expect(server.requests.allSatisfy { $0.header("X-Orcha-Local-Actor") == "h1" })
        // The same project and person: no new call when the tab opens again.
        await flows.bind(project(server.base))
        #expect(server.requests.count == 2)
    }

    @Test func aChipAsksTheServerOnlyWhenItsStatusChanges() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([Rules.json("a")])) }
        }
        let flows = model()
        await flows.bind(project(server.base))
        await flows.select(.all)  // Open and All: every status
        #expect(server.requests.count == 2)
        await flows.select(.preparing)
        await flows.select(.ready)  // the same status, active
        await flows.select(.completed)
        #expect(server.requests.dropFirst(2).map(\.path) == [
            "/api/containers/p1/workflows?limit=50&status=active", "/api/containers/p1/workflows?limit=50&status=completed",
        ])
    }

    @Test func loadMoreAddsThePageAndDropsARowItAlreadyHas() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { path in
                path.contains("cursor=c2") ? .init(json: Rules.page([Rules.json("b"), Rules.json("c")]))
                    : .init(json: Rules.page([Rules.json("a"), Rules.json("b")], next: "c2"))
            }
        }
        let flows = model()
        await flows.bind(project(server.base))
        #expect(flows.nextCursor == "c2")
        await flows.loadMore()
        #expect(flows.loaded.map(\.id) == ["a", "b", "c"])
        #expect(flows.nextCursor == nil && !flows.loadingMore)
    }

    @Test func aRefreshThatFailsKeepsTheRowsAndARetryClearsTheBanner() async throws {
        let broken = Flag()
        let server = try await StubServer { request in
            Self.answer(request) { _ in
                broken.isOn ? .init(status: 500) : .init(json: Rules.page([Rules.json("a")]))
            }
        }
        let flows = model()
        await flows.bind(project(server.base))
        broken.isOn = true
        await flows.refresh()
        #expect(flows.stale && flows.loaded.map(\.id) == ["a"] && flows.support == .supported)
        broken.isOn = false
        await flows.refresh()
        #expect(!flows.stale)
    }

    @Test func eachFailedSupportCheckHasItsOwnState() async throws {
        let status = Flag()
        let server = try await StubServer { _ in
            .init(status: status.value, json: status.value == 403 ? #"{"detail":{"message":"Not a member."}}"# : "{}")
        }
        let flows = model()
        status.value = 404
        await flows.bind(project(server.base))
        #expect(flows.support == .unsupported)
        // The app opens the Tasks part, and does not save it as the person's choice.
        #expect(flows.part == .tasks)
        // A pull on Home does not ask it again.
        let asked = server.requests.count
        await flows.refreshForHome()
        #expect(server.requests.count == asked)
        status.value = 403
        await flows.bind(project(server.base, id: "p2"))
        #expect(flows.support == .forbidden("Not a member.") && flows.part == .workflows)
        status.value = 500
        await flows.refresh()
        #expect(flows.support == .unreachable("Embodent could not complete this request."))
        await flows.bind(project("http://127.0.0.1:1", id: "p3"))
        #expect(flows.support == .unreachable("Could not reach Embodent. Check your connection and try again."))
        status.value = 404
        await flows.bind(project(server.base))
        #expect(flows.support == .unsupported)
    }

    @Test func theOtherAddressOfTheProjectIsUsedAndRepairsAFailedLoad() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([Rules.json("a")])) }
        }
        let flows = model()
        await flows.bind(project("http://127.0.0.1:1"))
        #expect(flows.support == .unreachable(WorkflowApiError.connection))
        await flows.bind(project(server.base))
        #expect(flows.support == .supported && flows.loaded.map(\.id) == ["a"])
        // Good data stays as it is; the next call goes to the new address.
        await flows.bind(project("http://127.0.0.1:1"))
        #expect(!flows.stale && server.requests.count == 2)
        await flows.refresh()
        #expect(flows.stale && server.requests.count == 2)
        await flows.bind(project(server.base))
        #expect(!flows.stale && server.requests.count == 3)
    }

    @Test func anEmptyFirstPageThatFailsIsAnErrorStateNotAnEmptyList() async throws {
        let server = try await StubServer { request in Self.answer(request) { _ in .init(status: 500) } }
        let flows = model()
        await flows.bind(project(server.base))
        #expect(flows.support == .unreachable("Embodent could not complete this request.") && !flows.loading)
    }

    @Test func theChosenPartIsKeptForEachProject() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([])) }
        }
        let flows = model()
        await flows.bind(project(server.base))
        #expect(flows.part == .workflows)
        flows.choose(.tasks)
        await flows.bind(project(server.base, id: "p2"))
        #expect(flows.part == .workflows)
        await flows.bind(project(server.base))
        #expect(flows.part == .tasks)
    }

    @Test func aSlowAnswerOfAnotherProjectNeverShows() async throws {
        let slow = try await StubServer { request in
            Thread.sleep(forTimeInterval: 0.4)
            return Self.answer(request) { _ in .init(json: Rules.page([Rules.json("old")])) }
        }
        let fast = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([Rules.json("new")])) }
        }
        let flows = model()
        async let first: Void = flows.bind(project(slow.base))
        try await Task.sleep(for: .milliseconds(100))
        await flows.bind(project(fast.base, id: "p2"))
        await first
        #expect(flows.loaded.map(\.id) == ["new"] && flows.support == .supported)
    }

    /// Chip change: the cursor of the old rows never goes to the server with the new status.
    @Test func loadMoreWaitsForTheFirstPageOfAnotherChip() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { path in
                guard path.contains("status=completed") else {
                    return .init(json: Rules.page([Rules.json("a1"), Rules.json("k1")], next: "k1"))
                }
                Thread.sleep(forTimeInterval: 0.3)
                return .init(json: Rules.page([Rules.json("a2"), Rules.json("a3")], next: "a3"))
            }
        }
        let flows = model()
        await flows.bind(project(server.base))
        async let chip: Void = flows.select(.completed)
        try await Task.sleep(for: .milliseconds(100))
        #expect(flows.loading && !flows.canLoadMore)
        await flows.loadMore()
        await chip
        #expect(flows.loaded.map(\.id) == ["a2", "a3"] && flows.nextCursor == "a3" && flows.canLoadMore)
        #expect(!server.requests.contains { $0.path.contains("cursor=") })
    }

    @Test func loadMoreWaitsForARefresh() async throws {
        let slow = Flag()
        let server = try await StubServer { request in
            Self.answer(request) { path in
                if path.contains("cursor=b") { return .init(json: Rules.page([Rules.json("c")], next: "c")) }
                if slow.isOn { Thread.sleep(forTimeInterval: 0.3) }
                return .init(json: Rules.page([Rules.json("a"), Rules.json("b")], next: "b"))
            }
        }
        let flows = model()
        await flows.bind(project(server.base))
        slow.isOn = true
        async let refresh: Void = flows.refresh()
        try await Task.sleep(for: .milliseconds(100))
        await flows.loadMore()
        await refresh
        #expect(flows.loaded.map(\.id) == ["a", "b"] && flows.nextCursor == "b")
        await flows.loadMore()
        #expect(flows.loaded.map(\.id) == ["a", "b", "c"] && flows.nextCursor == "c")
    }

    @Test func aSlowAnswerOfAnotherChipNeverShows() async throws {
        let server = try await StubServer { request in
            Self.answer(request) { path in
                if path.contains("status=completed") {
                    Thread.sleep(forTimeInterval: 0.4)
                    return .init(json: Rules.page([Rules.json("old", status: "completed")]))
                }
                return .init(json: Rules.page([Rules.json("new")]))
            }
        }
        let flows = model()
        await flows.bind(project(server.base))
        async let slow: Void = flows.select(.completed)
        try await Task.sleep(for: .milliseconds(100))
        await flows.select(.open)
        await slow
        #expect(flows.filter == .open && flows.loaded.map(\.id) == ["new"] && !flows.loading)
    }

    /// The project goes to its other address while a load still waits for the old one.
    @Test func aLoadThatStillWaitsForTheOldAddressRunsAgainOnTheNewOne() async throws {
        let away = Flag()
        let old = try await StubServer { request in
            Self.answer(request) { _ in
                guard away.isOn else { return .init(json: Rules.page([Rules.json("a")])) }
                Thread.sleep(forTimeInterval: 0.4)
                return .init(status: 500)
            }
        }
        let new = try await StubServer { request in
            Self.answer(request) { _ in .init(json: Rules.page([Rules.json("b")])) }
        }
        let flows = model()
        await flows.bind(project(old.base))
        away.isOn = true
        async let chip: Void = flows.select(.completed)
        try await Task.sleep(for: .milliseconds(100))
        await flows.bind(project(new.base))
        await chip
        #expect(!flows.stale && flows.loaded.map(\.id) == ["b"])
        #expect(new.requests.map(\.path) == ["/api/containers/p1/workflows?limit=50&status=completed"])
    }

    @Test func aViewThatGoesAwayDoesNotStopTheLoad() async throws {
        let server = try await StubServer { request in
            Thread.sleep(forTimeInterval: 0.2)
            return Self.answer(request) { _ in .init(json: Rules.page([Rules.json("a")])) }
        }
        let flows = model()
        let view = Task { await flows.bind(project(server.base)) }
        try await Task.sleep(for: .milliseconds(50))
        view.cancel()
        await view.value
        #expect(flows.support == .supported && flows.loaded.map(\.id) == ["a"])
    }
}

/// A value a test changes while the stub server reads it on its own queue.
private final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var stored = 0
    var value: Int {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }
    var isOn: Bool {
        get { value != 0 }
        set { value = newValue ? 1 : 0 }
    }
}

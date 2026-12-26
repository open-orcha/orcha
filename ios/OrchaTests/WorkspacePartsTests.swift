import Foundation
import Observation
import SwiftUI
import Testing
import UIKit
@testable import Orcha

/// Lag fix (task 724bff25): the tab bodies read parts of the snapshot that are built once per
/// change, off the main thread. These tests hold the parts to the lists the tabs made before,
/// and prove that a refresh replaces only what changed.

private enum Fixture {
    static func task(_ id: String, _ status: String, priority: Int? = nil, created: String, message: String? = nil) -> String {
        let p = priority.map { #","priority":\#($0)"# } ?? ""
        let m = message.map { #","message_summary":{"count":1,"last":{"body":"note","created_at":"\#($0)"}}"# } ?? ""
        return #"{"id":"\#(id)","title":"Task \#(id)","status":"\#(status)","created_at":"\#(created)"\#(p)\#(m)}"#
    }

    static func request(_ id: String, status: String = "open", target: String? = "h1", created: String = "2026-12-20T10:00:00Z") -> String {
        let t = target.map { #","target_id":"\#($0)""# } ?? ""
        return #"{"id":"\#(id)","type":"info","status":"\#(status)","payload":"Q \#(id)","created_at":"\#(created)"\#(t)}"#
    }

    static let tasks = [
        task("t1", "completed", priority: 50, created: "2026-12-01T10:00:00Z", message: "2026-12-02T10:00:00Z"),
        task("t2", "in_progress", priority: 10, created: "2026-12-03T10:00:00Z", message: "2026-12-05T10:00:00Z"),
        task("t3", "blocked", created: "2026-12-04T10:00:00Z"),
        task("t4", "needs_verification", priority: 5, created: "2026-12-02T10:00:00Z", message: "2026-12-06T10:00:00Z"),
        task("t5", "ready", priority: 10, created: "2026-12-05T10:00:00Z"),
        task("t6", "in_progress", priority: 10, created: "2026-12-06T10:00:00Z"),
        task("t7", "cancelled", created: "2026-12-07T10:00:00Z", message: "2026-12-08T10:00:00Z"),
        task("t8", "pending", priority: 1, created: "2026-12-08T10:00:00Z"),
    ]

    static let requests = [
        request("r1"),
        request("r2", status: "answered", target: "a1"),
        request("r3", status: "closed"),
        request("r4", target: nil, created: "2026-12-21T10:00:00Z"),
    ]

    static func json(agentStatus: String = "idle", tasks: [String] = tasks, requests: [String] = requests) -> String {
        #"""
        {"container":{"id":"p1","name":"P","status":"active"},
         "agents":[{"id":"h1","alias":"Kedar","kind":"human"},{"id":"a1","alias":"Ann","kind":"ai","status":"\#(agentStatus)"}],
         "tasks":[\#(tasks.joined(separator: ","))],
         "requests":[\#(requests.joined(separator: ","))]}
        """#
    }

    static func snapshot(_ json: String = json()) throws -> ContainerSnapshot {
        try JSONDecoder().decode(ContainerSnapshot.self, from: Data(json.utf8))
    }
}

@Suite struct WorkspacePartsListTests {
    /// The comparator `TasksTabView.content` used inline before the fix.
    private func oldTabOrder(_ tasks: [TaskDto]) -> [TaskDto] {
        tasks.sorted { a, b in
            let ra = MobileUx.taskGroupRank(a.displayStatus), rb = MobileUx.taskGroupRank(b.displayStatus)
            if ra != rb { return ra < rb }
            let pa = a.priority ?? 100, pb = b.priority ?? 100
            if pa != pb { return pa < pb }
            return (a.createdAt ?? "") > (b.createdAt ?? "")
        }
    }

    @Test func theTasksTabShowsTheSameOrderForEveryFilter() throws {
        let snap = try Fixture.snapshot()
        let parts = WorkspaceParts.build(snap, humanId: "h1", old: .empty)
        #expect(parts.tasksOrdered.map(\.id) == oldTabOrder(snap.tasks).map(\.id))
        // The tab now filters the sorted list; before, it filtered and then sorted.
        for scope in TaskScope.allCases {
            let now = parts.tasksOrdered.filter { scope == .all || TaskScope.of($0.status) == scope }
            let before = oldTabOrder(snap.tasks.filter { scope == .all || TaskScope.of($0.status) == scope })
            #expect(now.map(\.id) == before.map(\.id), "scope \(scope)")
        }
        #expect(MobileUx.needsMe(parts.tasksOrdered).map(\.id) == oldTabOrder(MobileUx.needsMe(snap.tasks)).map(\.id))
    }

    @Test func homeShowsTheSameListsAndCounts() throws {
        let snap = try Fixture.snapshot()
        let parts = WorkspaceParts.build(snap, humanId: "h1", old: .empty)
        let active = snap.tasks
            .filter { ["in_progress", "blocked", "ready"].contains($0.status) }
            .sorted { lhs, rhs in
                let l = MobileUx.taskGroupRank(lhs.status), r = MobileUx.taskGroupRank(rhs.status)
                return l != r ? l < r : (lhs.priority ?? 100) < (rhs.priority ?? 100)
            }
            .prefix(8)
        #expect(parts.homeActive.map(\.id) == active.map(\.id))
        let activity = snap.tasks
            .compactMap { task in task.messageSummary?.last.map { (task, $0) } }
            .sorted { ($0.1.createdAt ?? "") > ($1.1.createdAt ?? "") }
            .prefix(8)
        #expect(parts.homeActivity.map(\.task.id) == activity.map(\.0.id))
        #expect(parts.homeActivity.map(\.message.createdAt) == activity.map(\.1.createdAt))
        #expect(parts.homeTally == "2 in progress · 1 to verify · 1 blocked · 2 done")
        // Row 490: the server also counts the done tasks that are not loaded; the other numbers stay.
        let counts = ["in_progress": 2, "completed": 749, "cancelled": 134]
        #expect(WorkspaceParts.homeTally(parts.tasks, serverCounts: counts) == "2 in progress · 1 to verify · 1 blocked · 883 done")
        #expect(TaskPaging.scopeCounts(parts.tasks, serverCounts: counts)[.done] == 883)
        #expect(parts.digest == WorkspaceDigest.make(snap))
    }

    @Test func requestsAndNeedsYouKeepTheirItems() throws {
        let snap = try Fixture.snapshot()
        let parts = WorkspaceParts.build(snap, humanId: "h1", old: .empty)
        #expect(parts.requestGroups == MobileUx.requestGroups(snap.requests, humanId: "h1"))
        #expect(parts.requestGroups.badgeCount == MobileUx.requestGroups(snap.requests, humanId: "h1").badgeCount)
        let now = NeedsYou.items(tasks: parts.needsTasks, requests: parts.needsRequests, humanId: "h1", qa: nil).map(\.id)
        let before = NeedsYou.items(tasks: snap.tasks, requests: snap.requests, humanId: "h1", qa: nil).map(\.id)
        #expect(now == before)
        #expect(now == ["verify:t4", "request:r1", "request:r4"])
    }

    @Test func aPartThatDidNotChangeKeepsItsValue() throws {
        let first = WorkspaceParts.build(try Fixture.snapshot(), humanId: "h1", old: .empty)
        let again = WorkspaceParts.build(try Fixture.snapshot(), humanId: "h1", old: first)
        #expect(again == first)
        let moved = WorkspaceParts.build(try Fixture.snapshot(Fixture.json(agentStatus: "working")), humanId: "h1", old: first)
        #expect(moved.agents != first.agents)
        #expect(moved.tasksOrdered == first.tasksOrdered && moved.requestGroups == first.requestGroups)
    }
}

/// The model against a real local server: what a refresh replaces.
@MainActor @Suite(.serialized) struct WorkspaceRefreshTests {
    private final class Laptop: @unchecked Sendable {
        private let lock = NSLock()
        private var answer = Fixture.json()
        private var status = 200
        var server: StubServer!

        func set(_ json: String? = nil, status: Int = 200) {
            lock.withLock {
                if let json { answer = json }
                self.status = status
            }
        }

        func respond(_ request: StubServer.Request) -> StubServer.Response {
            guard request.path.hasPrefix("/api/containers/p1") else { return .init(status: 404, json: "{}") }
            return lock.withLock { .init(status: status, json: status == 200 ? answer : #"{"detail":"down"}"#) }
        }
    }

    private final class Fired: @unchecked Sendable { var names: Set<String> = [] }

    /// Records which of the named reads would redraw their view at the next change.
    private func watch(_ model: AppModel) -> Fired {
        let fired = Fired()
        let reads: [(String, () -> Void)] = [
            ("snapshot", { _ = model.snapshot }),
            ("agents", { _ = model.wsAgents }),
            ("tasks", { _ = model.wsTasks }),
            ("tasksOrdered", { _ = model.tasksOrdered }),
            ("homeActive", { _ = model.homeActive }),
            ("requestGroups", { _ = model.requestGroups }),
            ("needs", { _ = model.needsYouItems }),
            ("digest", { _ = model.wsDigest }),
            ("container", { _ = model.wsContainer }),
            ("error", { _ = model.error }),
        ]
        for (name, read) in reads {
            withObservationTracking(read) { fired.names.insert(name) }
        }
        return fired
    }

    private func open() async throws -> (Laptop, AppModel, ContainerStore) {
        let laptop = Laptop()
        laptop.server = try await StubServer { [laptop] in laptop.respond($0) }
        let store = ContainerStore(defaults: UserDefaults(suiteName: "workspace-parts-\(UUID().uuidString)")!)
        let model = AppModel(store: store)
        model.selectedContainer = StoredContainer(id: "p1", displayName: "P", baseUrl: laptop.server.base, humanAgentId: "h1",
                                                  humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        await model.refresh()
        return (laptop, model, store)
    }

    @Test func theFirstAnswerFillsEveryPart() async throws {
        let (_, model, _) = try await open()
        #expect(model.wsContainer?.id == "p1" && !model.partsPending)
        #expect(model.tasksOrdered.first?.id == "t3" && model.wsTasks.count == 8 && model.wsAgents.count == 2)
        #expect(model.needsYouItems.map(\.id) == ["verify:t4", "request:r1", "request:r4"])
        #expect(model.requestGroups == MobileUx.requestGroups(try #require(model.snapshot).requests, humanId: "h1"))
        #expect(model.homeTally == "2 in progress · 1 to verify · 1 blocked · 2 done")
    }

    @Test func theSameAnswerRedrawsNothingButStillCountsAsSeen() async throws {
        let (_, model, store) = try await open()
        let seenBefore = try #require(store.lastSeen(for: "p1"))
        try await Task.sleep(for: .milliseconds(20))
        let fired = watch(model)
        await model.refresh()
        #expect(fired.names.isEmpty, "redrawn: \(fired.names.sorted())")
        // Last-seen stays fresh while the person looks: no false catch-up card 30 minutes later.
        let seenAfter = try #require(store.lastSeen(for: "p1"))
        #expect(seenAfter.at > seenBefore.at && seenAfter.digest == seenBefore.digest)
        #expect(model.catchUp == nil && model.error == nil)
    }

    @Test func anAgentChangeRedrawsOnlyWhatShowsAgents() async throws {
        let (laptop, model, _) = try await open()
        laptop.set(Fixture.json(agentStatus: "working"))
        let fired = watch(model)
        await model.refresh()
        #expect(model.wsAgents.first { $0.id == "a1" }?.status == "working")
        #expect(fired.names.isSuperset(of: ["snapshot", "agents", "digest"]))
        #expect(fired.names.isDisjoint(with: ["tasks", "tasksOrdered", "homeActive", "requestGroups", "needs", "container"]),
                "redrawn: \(fired.names.sorted())")
    }

    @Test func aNewRequestShowsCountsAndIsMarkedSeen() async throws {
        let (laptop, model, _) = try await open()
        let badge = model.requestGroups.badgeCount
        laptop.set(Fixture.json(requests: Fixture.requests + [Fixture.request("r9", created: "2026-12-22T10:00:00Z")]))
        let fired = watch(model)
        await model.refresh()
        #expect(fired.names.isSuperset(of: ["requestGroups", "needs"]) && !fired.names.contains("tasksOrdered"))
        #expect(model.requestGroups.badgeCount == badge + 1)
        #expect(model.needsYouItems.map(\.id).contains("request:r9"))
        // The open app saw it: no background alert for it later.
        #expect((UserDefaults.standard.stringArray(forKey: "orcha_notified_ids") ?? []).contains("p1|request|r9"))
    }

    @Test func aTaskChangeReordersTheTasksTab() async throws {
        let (laptop, model, _) = try await open()
        var tasks = Fixture.tasks
        tasks[4] = Fixture.task("t5", "blocked", priority: 10, created: "2026-12-05T10:00:00Z")
        laptop.set(Fixture.json(tasks: tasks))
        await model.refresh()
        #expect(model.tasksOrdered.prefix(2).map(\.id) == ["t5", "t3"])
        #expect(model.homeTally == "2 in progress · 1 to verify · 2 blocked · 2 done")
    }

    @Test func offlineKeepsTheDataAndClosingClearsItAtOnce() async throws {
        let (laptop, model, _) = try await open()
        laptop.set(status: 500)
        await model.refresh()
        #expect(model.error != nil)
        #expect(model.snapshot != nil && model.wsContainer?.id == "p1" && model.tasksOrdered.count == 8)
        laptop.set(status: 200)
        await model.refresh()
        #expect(model.error == nil)
        model.closeWorkspace()
        #expect(model.snapshot == nil && model.wsContainer == nil && model.tasksOrdered.isEmpty)
        #expect(model.wsAgents.isEmpty && model.requestGroups == .empty && model.needsYouItems.isEmpty)
    }
}

@MainActor @Suite struct ChatTypingTests {
    @Test func theDraftGatesSend() {
        let draft = ChatDraft()
        #expect(!draft.canSend)
        draft.text = "  \n "
        #expect(!draft.canSend)
        draft.text = "Any blockers?"
        #expect(draft.canSend)
    }

    private func turn(_ seq: Int, _ role: String, _ at: String) -> TurnDto {
        TurnDto(id: "u\(seq)", seq: seq, role: role, authorAgentId: role == "human" ? "h1" : "a1", content: "m\(seq)", createdAt: at)
    }

    @Test func messageRowsAreMadeOncePerChange() {
        let cache = ConversationScreen.ChatRowsCache()
        var made = 0
        let make: () -> [ConversationScreen.ChatRow] = { made += 1; return [.day("Today")] }
        let turns = [turn(1, "human", "2026-12-24T10:00:00Z"), turn(2, "agent", "2026-12-24T10:00:30Z")]
        let now = Date()
        _ = cache.rows(turns: turns, revealed: 10, humanId: "h1", now: now, make: make)
        _ = cache.rows(turns: turns, revealed: 10, humanId: "h1", now: now, make: make)
        #expect(made == 1)
        _ = cache.rows(turns: turns + [turn(3, "human", "2026-12-24T10:01:00Z")], revealed: 10, humanId: "h1", now: now, make: make)
        #expect(made == 2)
        var edited = turns
        edited[1].content = "streamed more"
        _ = cache.rows(turns: edited, revealed: 10, humanId: "h1", now: now, make: make)
        #expect(made == 3)
        _ = cache.rows(turns: edited, revealed: 30, humanId: "h1", now: now, make: make)
        #expect(made == 4)
        // "Today" becomes "Yesterday" after midnight.
        _ = cache.rows(turns: edited, revealed: 30, humanId: "h1", now: now.addingTimeInterval(86_400), make: make)
        #expect(made == 5)
    }
}

/// Code Reviewer round 1 of PR #531: the same-answer skip must not stop the seen list, the
/// widget and the time words. Unique project ids, so the shared seen list and widget store
/// of the test host never hold an earlier test's entry.
@MainActor @Suite struct SameAnswerSideEffectsTests {
    nonisolated private static func json(_ cid: String) -> String {
        #"""
        {"container":{"id":"\#(cid)","name":"P","status":"active"},
         "agents":[{"id":"h1","alias":"Kedar","kind":"human"},{"id":"a1","alias":"Ann","kind":"ai","status":"idle"}],
         "tasks":[{"id":"t4","title":"Task t4","status":"needs_verification","created_at":"2026-12-02T10:00:00Z"}],
         "requests":[{"id":"r1","type":"info","status":"open","payload":"Q r1","created_at":"2026-12-20T10:00:00Z","target_id":"h1"}]}
        """#
    }

    private func seen(_ cid: String) -> Set<String> {
        Set((UserDefaults.standard.stringArray(forKey: "orcha_notified_ids") ?? []).filter { $0.hasPrefix(cid) })
    }

    private func widget(_ cid: String) -> WidgetWorkspace? { WidgetStore.load().first { $0.id == cid } }

    @Test func pairingThenTheSameAnswerMarksSeenAndFeedsTheWidget() async throws {
        let cid = "pair-\(UUID().uuidString)"
        let server = try await StubServer { request in
            if request.path == "/api/containers" { return .init(json: #"{"containers":[{"id":"\#(cid)","name":"P","status":"active"}]}"#) }
            return .init(json: Self.json(cid))
        }
        let name = "same-answer-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = AppModel(store: ContainerStore(defaults: defaults))
        defer { model.closeWorkspace() }
        // The address form of the pairing code, as the app reads it from a camera.
        let base = server.base.replacingOccurrences(of: "127.0.0.1", with: "0.0.0.0")
        #expect(await model.connect(#"{"kind":"orcha-pair","v":1,"baseUrl":"\#(base)","containerId":"\#(cid)","humanAgentId":"h1"}"#))
        await model.refresh()
        #expect(seen(cid) == ["\(cid)|task|t4|verify", "\(cid)|request|r1"])
        let entry = try #require(widget(cid))
        #expect(entry.verify == 1 && entry.escalations == 1)
    }

    @Test func theAddressSwapThenTheSameAnswerMarksSeenAndFeedsTheWidget() async throws {
        let cid = "swap-\(UUID().uuidString)"
        let lan = try await StubServer { _ in .init(status: 500, json: #"{"detail":"down"}"#) }
        let remote = try await StubServer { _ in .init(json: Self.json(cid)) }
        let store = ContainerStore(defaults: try #require(UserDefaults(suiteName: "same-answer-\(UUID().uuidString)")))
        let model = AppModel(store: store)
        defer { model.closeWorkspace() }
        model.selectedContainer = StoredContainer(id: cid, displayName: "P", baseUrl: lan.base, humanAgentId: "h1",
                                                  humanAlias: nil, pairingToken: nil, remoteBaseUrl: remote.base)
        await model.refresh()
        #expect(model.selectedContainer?.baseUrl == remote.base && model.snapshot != nil)
        await model.refresh()
        #expect(seen(cid) == ["\(cid)|task|t4|verify", "\(cid)|request|r1"])
        #expect(widget(cid)?.escalations == 1)
    }

    @Test func aRenameReachesTheWidgetAtTheNextSameAnswer() async throws {
        let cid = "rename-\(UUID().uuidString)"
        let server = try await StubServer { _ in .init(json: Self.json(cid)) }
        let store = ContainerStore(defaults: try #require(UserDefaults(suiteName: "same-answer-\(UUID().uuidString)")))
        let model = AppModel(store: store)
        defer { model.closeWorkspace() }
        let stored = StoredContainer(id: cid, displayName: "P", baseUrl: server.base, humanAgentId: "h1",
                                     humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        model.containers = store.upsert(stored)
        model.selectedContainer = stored
        await model.refresh()
        #expect(widget(cid)?.name == "P")
        var renamed = stored
        renamed.displayName = "Garden"
        model.containers = store.upsert(renamed)
        model.selectedContainer = renamed
        await model.refresh()
        #expect(widget(cid)?.name == "Garden")
    }

    private final class Count { var n = 0 }

    /// "5m ago" and "expires in 4m" redraw on the clock alone: no data change, no refresh.
    @Test func timeWordsRedrawWithoutAnyDataChange() async throws {
        let count = Count()
        let view = ClockTicking(every: 0.1) { () -> Text in
            count.n += 1
            return Text(MobileUx.agoLabel("2026-12-20T10:00:00Z") ?? "")
        }
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 320, height: 100))
        window.rootViewController = UIHostingController(rootView: view)
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        try await Task.sleep(for: .milliseconds(100))
        let first = count.n
        #expect(first >= 1)
        try await Task.sleep(for: .milliseconds(700))
        #expect(count.n >= first + 3, "redraws: \(count.n - first)")
    }
}

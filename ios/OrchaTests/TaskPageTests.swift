import Foundation
import Testing
@testable import Orcha

/// The task list and the task page, the same as on Android: Done opens its groups, the row says its
/// priority, work in QA, the switches' reason, the routine, the approval history and the risk files.

private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
    try JSONDecoder().decode(T.self, from: Data(json.utf8))
}

private func task(_ extra: String = "", status: String = "in_progress") throws -> TaskDto {
    try decode(TaskDto.self, #"{"id":"t1","title":"Build the shelf","status":"\#(status)"\#(extra.isEmpty ? "" : "," + extra)}"#)
}

private let approval = """
{"id":"a1","phase":"plan","work_revision":2,"requirements_sha256":"0123456789abcdef","submission_sha256":"fedcba9876543210",
 "actor_id":"h","actor_kind":"human","actor_alias":"Kedar","autonomy_at_approval":"off","autonomy_revision":1,
 "permission_source":"human_plan_decision","approved_at":"2026-12-24T23:24:31.057392Z"}
"""

@Suite struct TaskListRuleTests {
    @Test func doneOpensItsGroups() {
        let folded: Set<String> = ["completed", "cancelled", "ready"]
        #expect(TaskScope.done.collapsed(folded) == ["ready"])
        for scope in [TaskScope.all, .active, .backlog] { #expect(scope.collapsed(folded) == folded) }
    }

    @Test func aRowSaysItsPriority() throws {
        let high = try task(#""priority":10,"assignees":["Rosa"]"#)
        #expect(TaskListRow.spoken(high) == "Build the shelf, in progress, priority High, assigned to Rosa")
        let none = try task(#""owner_alias":null"#)
        #expect(TaskListRow.spoken(none) == "Build the shelf, in progress, priority Normal, unassigned")
    }
}

@Suite struct TaskPageWordTests {
    @Test func workInQaSaysWhatHappensNow() throws {
        let waiting = QaHoldDto(state: "waiting", failed: 0), retry = QaHoldDto(state: "retry", failed: 2)
        #expect(QaHoldUx.line(waiting) == "QA tests this work. You have nothing to do now.")
        #expect(QaHoldUx.line(retry) == "QA gave no result, so it tests this work again. You have nothing to do now.")
        #expect(QaHoldUx.failedRounds(waiting) == nil && QaHoldUx.failedRounds(nil) == nil)
        #expect(QaHoldUx.failedRounds(QaHoldDto(state: "waiting", failed: 1)) == "1 failed round so far")
        #expect(QaHoldUx.failedRounds(retry) == "2 failed rounds so far")
    }

    @Test func theSwitchesSayWhyTheyAreOff() throws {
        let open = try task(#""autonomy":"off""#)
        #expect(TaskAutonomyUx.why(open, showsAutonomy: true, isOwner: true) == nil)
        #expect(TaskAutonomyUx.why(open, showsAutonomy: true, isOwner: false) == "Only the project owner can change Autonomy.")
        // Without the Autonomy switch there is nothing that only the owner can change.
        #expect(TaskAutonomyUx.why(open, showsAutonomy: false, isOwner: false) == nil)
        for status in ["completed", "cancelled"] {
            let done = try task(#""autonomy":"off""#, status: status)
            #expect(TaskAutonomyUx.why(done, showsAutonomy: true, isOwner: false) == "This task is finished, so these settings no longer change.")
        }
    }

    @Test func theRoutineOfATaskIsOneLine() throws {
        func line(_ json: String) throws -> String? { TaskRoutineLinkUx.line(try decode(RoutineDto.self, json)) }
        #expect(try line(#"{"id":"r","enabled":true,"schedule_text":"Every day at 09:00"}"#) == "Recurring · Every day at 09:00")
        #expect(try line(#"{"id":"r","enabled":false,"schedule_text":"Every day at 09:00"}"#) == "Recurring · paused · Every day at 09:00")
        #expect(try line(#"{"id":"r","enabled":true}"#) == "Recurring")
        #expect(TaskRoutineLinkUx.line(nil) == nil)
    }

    /// Row 499: the loaded list has the newest words of a task; a task past the loaded rows has the words of the read.
    @Test func aTaskItWaitsForSaysItsNewestState() throws {
        let read = UpstreamTaskDto(id: "98d8ce11-7a", title: "Buy wood", status: "ready")
        let past = DependencyRow(read, loaded: nil)
        #expect(past.title == "Buy wood" && past.status == "ready" && past.id == read.id)
        let inQa = try task(#""qa_hold":{"state":"waiting","failed":0}"#, status: "needs_verification")
        let row = DependencyRow(read, loaded: inQa)
        #expect(row.title == "Build the shelf" && row.status == "in_qa" && row.id == read.id)
    }

    @Test func aRiskFlagListsItsFiles() throws {
        func files(_ json: String) throws -> String? { RiskFlagUx.files(try decode(RiskFlagDto.self, json)) }
        #expect(try files(#"{"kind":"m","label":"M","files":["a.sql","b.sql"],"count":7}"#) == "a.sql, b.sql +5 more")
        #expect(try files(#"{"kind":"m","label":"M","files":["a.sql"],"count":1}"#) == "a.sql")
        // An older server sends no count.
        #expect(try files(#"{"kind":"m","label":"M","files":["a.sql","b.sql"]}"#) == "a.sql, b.sql")
        #expect(try files(#"{"kind":"m","label":"M"}"#) == nil)
    }

    @Test func anApprovalSaysWhatWhoAndWhen() throws {
        let a = try decode(TaskApprovalDto.self, approval)
        let berlin = try #require(TimeZone(identifier: "Europe/Berlin"))
        #expect(TaskApprovalUx.title(a, timeZone: berlin) == "Plan approved · Kedar · Dec 25, 00:24")
        #expect(TaskApprovalUx.detail(a) == "Autonomy OFF · human plan decision · work revision 2")
        #expect(TaskApprovalUx.fingerprints(a) == "Requirements 0123456789ab · submission fedcba987654")
        var other = a
        other.phase = "completion"; other.actorAlias = ""
        #expect(TaskApprovalUx.title(other, timeZone: berlin).hasPrefix("Finished work approved · human · "))
        other.phase = "scope"; other.approvedAt = "soon"
        #expect(TaskApprovalUx.title(other, timeZone: berlin) == "Approved (scope) · human · soon")
    }

    @Test func theTaskKeepsTheManagersReviewAndTheRouting() throws {
        let t = try task("""
        "manager_review":{"status":"approved","manager_alias":"atlas","reasons":"covers the DoD","requested_at":"x"},
        "review_routing":{"routed_via":"reports_to","assignee_alias":"Rosa","manager_depth":1}
        """, status: "completed")
        #expect(ManagerReviewUx.line(t.managerReview)?.text == "atlas (manager) recommends approval: covers the DoD")
        #expect(ManagerReviewUx.via(t.reviewRouting) == "via Rosa’s manager")
        let odd = try task(#""manager_review":7,"review_routing":"x""#)
        #expect(odd.managerReview == nil && odd.reviewRouting == nil && odd.id == "t1")
    }

    @Test func aRunSaysWhatRanIt() throws {
        #expect(try decode(RunDto.self, #"{"run_id":"r","status":"exited","runtime":"codex"}"#).runtime == "codex")
        #expect(try decode(RunDto.self, #"{"run_id":"r","status":"exited","runtime":null}"#).runtime == nil)
    }
}

/// The reads of the page against a real answer from "the laptop".
@MainActor @Suite struct TaskPageReadTests {
    private func routines(_ text: String) -> String { #"{"routines":[{"id":"r","enabled":true,"schedule_text":"\#(text)"}]}"# }

    @Test func theHistoryIsReadAndAFailureSaysWhy() async throws {
        let counter = Counter()
        let server = try await StubServer { _ in
            counter.next() == 1 ? .init(status: 403, json: #"{"detail":"not a member"}"#) : .init(json: #"{"approvals":[\#(approval)]}"#)
        }
        let page = TaskPageModel()
        #expect(page.approvals == nil)
        await page.readApprovals(OrchaApiClient(), base: server.base, taskId: "t1")
        #expect(page.approvals == nil && page.approvalsFailure == "Not a member" && !page.approvalsReading)
        await page.readApprovals(OrchaApiClient(), base: server.base, taskId: "t1")
        #expect(page.approvals?.map(\.id) == ["a1"] && page.approvalsFailure == nil && !page.approvalsReading)
        #expect(server.requests.last?.path == "/api/tasks/t1/approvals")
    }

    @Test func aFailedReadKeepsTheRoutine() async throws {
        let counter = Counter()
        let first = routines("Every day at 09:00")
        let server = try await StubServer { _ in counter.next() == 1 ? .init(json: first) : .init(status: 500) }
        let page = TaskPageModel()
        await page.readRoutine(OrchaApiClient(), base: server.base, cid: "c1", taskId: "t1")
        #expect(server.requests.last?.path == "/api/containers/c1/routines?origin_task_id=t1")
        await page.readRoutine(OrchaApiClient(), base: server.base, cid: "c1", taskId: "t1")
        #expect(page.routine?.scheduleText == "Every day at 09:00")
    }

    /// Row 499: the tasks that this task waits for, in the order of the server.
    @Test func theTasksItWaitsForAreReadAndAFailureKeepsThem() async throws {
        let counter = Counter()
        let two = #"{"task_id":"t1","upstream_tasks":[{"task_id":"b","title":"Buy wood","status":"completed","satisfied":true},{"task_id":"a","title":"Draw it","status":"ready","satisfied":false}],"summary":{}}"#
        let server = try await StubServer { _ in
            switch counter.next() {
            case 1: .init(json: two)
            case 2: .init(status: 500)
            default: .init(json: #"{"task_id":"t1","summary":{}}"#)
            }
        }
        let page = TaskPageModel(), api = OrchaApiClient()
        #expect(page.dependsOn.isEmpty)
        await page.readDependsOn(api, base: server.base, taskId: "t1")
        #expect(server.requests.last?.path == "/api/tasks/t1/close-implications")
        let read = [UpstreamTaskDto(id: "b", title: "Buy wood", status: "completed"), .init(id: "a", title: "Draw it", status: "ready")]
        #expect(page.dependsOn == read)
        await page.readDependsOn(api, base: server.base, taskId: "t1")
        #expect(server.requests.count == 2 && page.dependsOn == read)
        // An older server does not send them.
        await page.readDependsOn(api, base: server.base, taskId: "t1")
        #expect(page.dependsOn.isEmpty)
    }

    @Test func theTasksOfAnotherTaskAreDropped() async throws {
        let server = try await StubServer { request in
            if request.path.contains("old") { Thread.sleep(forTimeInterval: 0.6) }
            return .init(json: #"{"upstream_tasks":[{"task_id":"b","title":"\#(request.path.contains("old") ? "Old" : "New")","status":"ready"}]}"#)
        }
        let page = TaskPageModel(), api = OrchaApiClient()
        page.open(as: ["old", server.base, "kedar"])
        async let slow: Void = page.readDependsOn(api, base: server.base, taskId: "old")
        while server.requests.isEmpty { try await Task.sleep(for: .milliseconds(20)) }
        page.open(as: ["new", server.base, "kedar"])
        await page.readDependsOn(api, base: server.base, taskId: "new")
        await slow
        #expect(page.dependsOn.map(\.title) == ["New"])
        page.open(as: ["third", server.base, "kedar"])
        #expect(page.dependsOn.isEmpty)
    }

    @Test func aLateAnswerNeverWins() async throws {
        let counter = Counter()
        let old = routines("old"), new = routines("new")
        let server = try await StubServer { request in
            let first = counter.next() == 1
            if first { Thread.sleep(forTimeInterval: 0.6) }
            return .init(json: request.path.contains("approvals") ? (first ? #"{"approvals":[]}"# : #"{"approvals":[\#(approval)]}"#) : (first ? old : new))
        }
        let page = TaskPageModel(), api = OrchaApiClient()
        async let slow: Void = page.readRoutine(api, base: server.base, cid: "c1", taskId: "t1")
        while server.requests.isEmpty { try await Task.sleep(for: .milliseconds(20)) }
        await page.readRoutine(api, base: server.base, cid: "c1", taskId: "t1")
        await slow
        #expect(page.routine?.scheduleText == "new")

        counter.reset()
        let before = server.requests.count
        async let slowHistory: Void = page.readApprovals(api, base: server.base, taskId: "t1")
        while server.requests.count == before { try await Task.sleep(for: .milliseconds(20)) }
        await page.readApprovals(api, base: server.base, taskId: "t1")
        await slowHistory
        #expect(page.approvals?.count == 1 && !page.approvalsReading)
    }

    @Test func anotherPersonStartsAgain() async throws {
        let server = try await StubServer { request in
            if request.path.contains("approvals") { return .init(json: #"{"approvals":[\#(approval)]}"#) }
            return .init(json: #"{"routines":[{"id":"r","enabled":true,"schedule_text":"x"}]}"#)
        }
        let page = TaskPageModel(), api = OrchaApiClient()
        page.open(as: [server.base, "kedar"])
        await page.readApprovals(api, base: server.base, taskId: "t1")
        await page.readRoutine(api, base: server.base, cid: "c1", taskId: "t1")
        page.open(as: [server.base, "kedar"])
        #expect(page.approvals != nil && page.routine != nil)
        page.open(as: [server.base, "maya"])
        #expect(page.approvals == nil && page.routine == nil)
    }

    @Test func anAnswerForTheOldPersonIsDropped() async throws {
        let server = try await StubServer { request in
            Thread.sleep(forTimeInterval: 0.5)
            if request.path.contains("missing") { return .init(status: 500) }
            if request.path.contains("approvals") { return .init(json: #"{"approvals":[\#(approval)]}"#) }
            return .init(json: #"{"routines":[{"id":"r","enabled":true,"schedule_text":"x"}]}"#)
        }
        let page = TaskPageModel(), api = OrchaApiClient()
        page.open(as: [server.base, "kedar"])
        async let routine: Void = page.readRoutine(api, base: server.base, cid: "c1", taskId: "t1")
        async let history: Void = page.readApprovals(api, base: server.base, taskId: "t1")
        async let failed: Void = page.readApprovals(api, base: server.base, taskId: "missing")
        while server.requests.count < 3 { try await Task.sleep(for: .milliseconds(20)) }
        page.open(as: [server.base, "maya"])
        _ = await (routine, history, failed)
        #expect(page.routine == nil && page.approvals == nil && page.approvalsFailure == nil && !page.approvalsReading)
    }
}

private final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var n = 0
    func next() -> Int { lock.withLock { n += 1; return n } }
    func reset() { lock.withLock { n = 0 } }
}

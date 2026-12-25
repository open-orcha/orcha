import Foundation
import Testing
@testable import Orcha

/// The words of Review start, Cancel, Hide and Restore (the same as on Android).
@Suite struct WorkflowStartHideRulesTests {
    private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try JSONDecoder().decode(type, from: Data(json.utf8))
    }

    /// Seen on the real server: the first step is for a person, so nothing "can start", but Start opens it.
    @Test func aStepWithoutAWorkerCanBeStarted() throws {
        func task(_ blockers: String, refusal: String = "null") throws -> WorkflowImpactTaskDto {
            try JSONDecoder().decode(WorkflowImpactTaskDto.self, from: Data(#"""
            {"task_id":"t","title":"Sign","selected":true,"resulting_status":"blocked","can_start":false,"refusal":\#(refusal),"blockers":[\#(blockers)]}
            """#.utf8))
        }
        let own = #"{"code":"no_worker_step","message":"A person does this step."}"#
        let open = try task(own)
        #expect(WorkflowUx.canTick(open) && WorkflowUx.startNote(open) == nil && WorkflowUx.resultingStatus(open) == "ready")
        let held = try task(own + #",{"code":"start_hold","message":"Not released."}"#)
        #expect(WorkflowUx.canTick(held) && WorkflowUx.resultingStatus(held) == "blocked")
        let waiting = try task(#"{"code":"prerequisites","message":"Waiting for Build."},"# + own)
        #expect(!WorkflowUx.canTick(waiting) && WorkflowUx.startNote(waiting) == "Waiting for Build." && WorkflowUx.resultingStatus(waiting) == "blocked")
        #expect(!WorkflowUx.canTick(try task(own, refusal: #"{"code":"held","message":"On hold."}"#)))
    }

    @Test func theMainButtonIsStartThenResumeAndEndedWorkOffersHide() throws {
        func workflow(_ on: [String], hidden: Bool = false) throws -> WorkflowDto {
            let actions = ["start", "pause", "resume", "cancel", hidden ? "restore" : "hide"]
                .map { #"{"action":"\#($0)","enabled":\#(on.contains($0)),"reason":"workflow_terminal"}"# }.joined(separator: ",")
            return try decode(WorkflowDto.self, #"{"id":"w1","hidden":\#(hidden),"capability":{"workflow_human_write":true},"available_actions":[\#(actions)]}"#)
        }
        let draft = try workflow(["start", "cancel"]), hidden = try workflow(["restore"], hidden: true)
        #expect(WorkflowUx.mainAction(draft, hasHuman: true) == .start)
        #expect(WorkflowUx.listedActions(draft, hasHuman: true) == [[.pause, .resume], [.addTasks, .importTasks, .move, .reviewRound], [.settings, .transferOwner], [.hide, .cancel]])
        #expect(WorkflowUx.listedActions(hidden, hasHuman: true) == [[.start, .pause, .resume], [.addTasks, .importTasks, .move, .reviewRound], [.settings, .transferOwner], [.restore, .cancel]])
        #expect(WorkflowUx.menuReason(hidden, .restore, hasHuman: true) == nil)
        #expect(WorkflowUx.menuReason(hidden, .cancel, hasHuman: true) == "Restore this hidden workflow before making changes.")
        #expect(WorkflowUx.menuReason(try workflow(["hide"]), .hide, hasHuman: true) == nil)
        // A server that does not know Hide.
        let old = try decode(WorkflowDto.self, #"{"id":"w1","capability":{"workflow_human_write":true}}"#)
        #expect(WorkflowUx.menuReason(old, .hide, hasHuman: true) == "Hiding workflows is not available on this server.")
        #expect(WorkflowUx.MenuAction.allCases.map(\.listLabel)
            == ["Review start", "Pause workflow", "Resume workflow", "Add new tasks…", "Add existing tasks…", "Move or remove tasks…",
                "Record review outcome…", "Workflow settings…", "Transfer ownership…", "Hide workflow…", "Restore workflow…", "Cancel workflow…",
                "Finish checklist"])
        #expect(WorkflowUx.MenuAction.allCases.filter(\.danger) == [.cancel])
    }

    @Test func theCheckAnswerReadsAsWords() throws {
        let answer = try decode(WorkflowImpactAnswerDto.self, """
        {"id":"w1","revision":7,"impact":{"counts_by_state":{"in_progress":2,"completed":1},"accepted_retained":["t1"],
         "workers_to_stop":[{"name":"Milo"},{}],"tasks":[
          {"task_id":"t1","title":"Build","selected":true,"can_start":true,"resulting_status":"takes_turn_alone"},
          {"task_id":"t2","can_start":false,"resulting_status":"refused","refusal":{"code":"held","message":"On hold."},"blockers":[{"code":"b","message":"Later."}]},
          {"task_id":"t3","blockers":[{"code":"b","message":"Waiting for Build."}]},{"task_id":"t4"},
          {"task_id":"t5","blockers":[{"code":"start_hold","message":"The owner has not released this task."}]},
          {"task_id":"t6","blockers":[{"code":"start_hold","message":"The owner has not released this task."},{"code":"human_hold","message":"This task is on hold."}]},
          {"task_id":"t7","refusal":{"code":"reservation_live","message":"Wait."},"blockers":[{"code":"start_hold","message":"The owner has not released this task."}]}]}}
        """)
        #expect(answer.workflow.revision == 7 && answer.impact.workersToStop.map(\.name) == ["Milo", nil])
        #expect(WorkflowUx.countsLine(answer.impact.countsByState) == "1 completed · 2 in progress")
        #expect(answer.impact.tasks.map { WorkflowUx.startNote($0) } == [nil, "On hold.", "Waiting for Build.", "Cannot start right now.", nil, "This task is on hold.", "Wait."])
        // The hold of the start alone does not count: the start takes it away.
        #expect(answer.impact.tasks.map { WorkflowUx.canTick($0) } == [true, false, false, false, true, false, false])
        #expect(["ready", "takes_turn_alone", "refused", "blocked", "waiting"].map { WorkflowUx.impactTone($0) } == [.good, .good, .bad, .bad, nil])
        #expect(WorkflowUx.words("takes_turn_alone") == "takes turn alone")
    }

    @Test func aHiddenCardSaysWhoHidIt() throws {
        let when = ISO8601DateFormatter().string(from: .now.addingTimeInterval(-3 * 3600))
        var w = try decode(WorkflowDto.self, #"{"id":"w1","hidden":true,"hidden_at":"\#(when)","hidden_by_alias":"Kedar"}"#)
        #expect(WorkflowUx.hiddenLine(w, name: "Another name") == "Hidden by Kedar · 3h")
        w.hiddenByAlias = nil
        #expect(WorkflowUx.hiddenLine(w, name: "Ana") == "Hidden by Ana · 3h" && WorkflowUx.hiddenLine(w, name: nil) == "Hidden by someone · 3h")
    }

    @Test func aStartNamesItsTasksAndTheirRevisions() {
        let write = WorkflowWrite.start("w1", tasks: ["t2": 5, "t1": 3], revision: 12, key: "ios-1", reason: "")
        #expect(write.path == "/api/workflows/w1/start" && write.operation == "start")
        #expect(String(decoding: write.body, as: UTF8.self)
            == #"{"expected_revision":12,"idempotency_key":"ios-1","task_ids":["t1","t2"],"task_revisions":{"t1":3,"t2":5}}"#)
    }
}

/// Review start, Cancel, Hide, Restore and the hidden list against a real HTTP answer.
extension WorkflowSaveTests {
    private func sheet(_ page: WorkflowPageModel, _ action: WorkflowUx.MenuAction) throws -> WorkflowMenuActionModel {
        page.choose(action)
        guard case let .action(sheet)? = page.sheet else { throw CancellationError() }
        return try #require(sheet as? WorkflowMenuActionModel)
    }

    @Test func aStartReleasesOnlyTheTasksThatThePersonCheckedAndThatCanStart() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "draft")
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .start)
        #expect(sheet.impact == nil && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/start-check")
        // The server selects each prepared task. One of them cannot start.
        let tasks = try #require(sheet.impact?.tasks)
        #expect(tasks.map { sheet.isPicked($0) } == [true, true] && sheet.unavailable.map(\.id) == ["t2"])
        #expect(sheet.checkError == nil && sheet.hint == "Remove unavailable selections first." && !sheet.canConfirm)
        sheet.removeUnavailable()
        #expect(sheet.unavailable.isEmpty && !sheet.checked && sheet.checkedNote == nil && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/start-check?task_ids=t1" && sheet.canConfirm)
        // Another choice needs another check.
        sheet.toggle(tasks[0])
        #expect(!sheet.canConfirm && !sheet.isPicked(tasks[0]))
        sheet.toggle(tasks[0])
        #expect(sheet.canConfirm)
        sheet.confirm()
        try await wait { page.sheet == nil }
        let post = try #require(laptop.calls("POST").first)
        #expect(post.path == "/api/workflows/w1/start" && post.body.contains(#""task_ids":["t1"],"task_revisions":{"t1":3}"#))
        #expect(page.detail?.status == "active" && flows.saves.notice?.text == "Review start saved")
    }

    @Test func aTaskThatThePersonLeftOutCanBeTickedAgain() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "draft")
        laptop.held = false
        let (_, page) = await open(laptop)
        let sheet = try sheet(page, .start)
        await sheet.check()
        sheet.toggle(try #require(sheet.impact?.tasks.last))
        await sheet.check()
        // The server says that t2 is not released, but the start releases it: its row stays on.
        let left = try #require(sheet.impact?.tasks.last)
        #expect(!left.canStart && !left.selected && WorkflowUx.canTick(left) && WorkflowUx.startNote(left) == nil && sheet.canConfirm)
        sheet.toggle(left)
        #expect(sheet.unavailable.isEmpty && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(sheet.canConfirm)
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").first?.body.contains(#""task_ids":["t1","t2"]"#) == true)
    }

    @Test func aStartWithoutATaskThatCanStartIsNotPossible() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "draft")
        let (_, page) = await open(laptop)
        let sheet = try sheet(page, .start)
        await sheet.check()
        let tasks = try #require(sheet.impact?.tasks)
        sheet.toggle(tasks[0])
        await sheet.check()
        #expect(sheet.checkError == "No selected task can start right now." && !sheet.canConfirm)
        // With no tick the server looks at all tasks, but nothing is released.
        sheet.toggle(tasks[1])
        await sheet.check()
        #expect(sheet.checkError == nil && sheet.hint == "Fill in the fields above, then check again." && !sheet.canConfirm)
    }

    @Test func theCheckOfACancelRenewsThePageAndAReasonIsNeeded() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        laptop.set(status: "paused")
        let sheet = try sheet(page, .cancel)
        #expect(sheet.danger && sheet.reasonLabel == "Reason")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/cancellation-check")
        #expect(page.detail?.status == "paused" && flows.loaded.map(\.status) == ["paused"] && sheet.checkedNote == "Checked against revision 13.")
        #expect(sheet.hint == "Fill in the fields above, then check again.")
        sheet.reason = " \n"
        #expect(!sheet.canConfirm)
        // The check does not depend on the reason.
        sheet.reason = "The plan changed"
        #expect(sheet.canConfirm)
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").first?.body.contains(#""reason":"The plan changed""#) == true)
        #expect(page.detail?.status == "cancelled" && flows.saves.notice?.text == "Cancel workflow saved")
    }

    @Test func aCheckThatIsOlderThanASaveShowsTheSaveAndNamesItsOwnRevision() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .cancel)
        laptop.hold("GET /api/workflows/w1/cancellation-check")
        async let check: Void = sheet.check()
        try await wait { laptop.calls("GET").last?.path.hasSuffix("/cancellation-check") == true }
        // The same workflow is open in another tab, and the person pauses it there.
        let other = WorkflowPageModel(WorkflowPlace(id: "w1"), api: OrchaApiClient(), flows: flows)
        await other.open(in: flows.container)
        try await checked(other).confirm()
        try await wait { page.detail?.status == "paused" }
        laptop.open("GET /api/workflows/w1/cancellation-check")
        await check
        #expect(page.detail?.status == "paused" && page.detail?.revision == 13)
        // The server refuses a change that names this revision, so the person checks again.
        #expect(sheet.checkedNote == "Checked against revision 12.")
    }

    @Test func aHiddenWorkflowLeavesTheListAndTheNoticeBringsItBack() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed", workers: 1)
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .hide)
        await sheet.check()
        #expect(sheet.checkError == "A worker is still running." && !sheet.canConfirm && sheet.visibility?.liveTurns == 1)
        laptop.set(status: "completed")
        await sheet.check()
        #expect(sheet.checkedNote == "Checked against revision 14." && sheet.canConfirm)
        var left = 0
        sheet.confirm { left += 1 }
        try await wait { page.sheet == nil }
        #expect(left == 1 && flows.loaded.isEmpty && laptop.calls("POST").first?.path == "/api/workflows/w1/hide")
        let notice = try #require(flows.saves.notice)
        #expect(notice.message == .init("Workflow hidden", restore: "w1"))

        await flows.loadHidden(in: flows.container)
        #expect(flows.hidden.map(\.id) == ["w1"] && !flows.hiddenLoading)
        await flows.restore("w1")
        try await wait { !flows.saves.busy }
        let post = try #require(laptop.calls("POST").last)
        #expect(post.path == "/api/workflows/w1/restore" && post.body.contains(#""expected_revision":15"#))
        #expect(flows.hidden.isEmpty && flows.loaded.map(\.id) == ["w1"] && flows.saves.notice?.text == "Workflow restored")
        #expect(page.detail?.hidden == false && !flows.restoring)
    }

    @Test func theCheckOfAHideGoesOverToTheOtherAddress() async throws {
        let lost = try await Laptop(), other = try await Laptop()
        lost.set(status: "completed")
        other.set(status: "completed", workers: 1)
        let (_, page) = await open(lost)
        let sheet = try sheet(page, .hide)
        // The old address fails, then it answers late: both answers do not count.
        for fails in [true, false] {
            lost.lost = fails
            lost.hold("GET /api/workflows/w1/visibility-check")
            let before = lost.calls("GET").count
            async let check: Void = sheet.check()
            try await wait { lost.calls("GET").count == before + 1 }
            await page.open(in: project(other.server.base))
            lost.open("GET /api/workflows/w1/visibility-check")
            await check
            #expect(sheet.checkError == "A worker is still running." && lost.calls("GET").count == before + 1)
            lost.lost = false
            await page.open(in: project(lost.server.base))
        }
    }

    @Test func theSheetOfAHiddenWorkflowRestoresItAndKeepsThePage() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed", hidden: true)
        let (flows, page) = await open(laptop)
        #expect(flows.loaded.isEmpty)
        let sheet = try sheet(page, .restore)
        await sheet.check()
        // As on Android: the line of the server shows, and the action is possible.
        #expect(sheet.visibility?.blockers.map(\.message) == ["This workflow is already hidden."] && sheet.canConfirm)
        var left = 0
        sheet.confirm { left += 1 }
        try await wait { page.sheet == nil }
        #expect(left == 0 && flows.saves.notice?.text == "Workflow restored." && flows.loaded.map(\.id) == ["w1"])
    }

    @Test func aReadThatStartedBeforeAHideDoesNotBringTheCardBack() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed")
        laptop.listed = false
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .hide)
        await sheet.check()
        // The next page of the list has the workflow and is on its way while the person hides it.
        laptop.hold("GET /api/containers/p1/workflows")
        let before = laptop.calls("GET").count
        async let next: Void = flows.loadMore()
        try await wait { laptop.calls("GET").count == before + 1 }
        sheet.confirm()
        try await wait { page.sheet == nil }
        laptop.open("GET /api/containers/p1/workflows")
        await next
        #expect(flows.loaded.isEmpty)
        // The same for the hidden list and a restore.
        laptop.listed = true
        laptop.hold("GET /api/containers/p1/workflows")
        async let hidden: Void = flows.loadHidden(in: flows.container)
        try await wait { flows.hiddenLoading }
        try await wait { laptop.calls("GET").last?.path.contains("visibility=hidden") == true }
        await flows.restore("w1")
        try await wait { page.detail?.hidden == false }
        laptop.open("GET /api/containers/p1/workflows")
        await hidden
        #expect(flows.hidden.isEmpty && !flows.hiddenLoading)
    }

    @Test func aFirstPageThatStartedBeforeAHideDoesNotBringTheCardBack() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed")
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .hide)
        await sheet.check()
        laptop.hold("GET /api/containers/p1/workflows")
        let before = laptop.calls("GET").count
        async let refresh: Void = flows.refresh()
        try await wait { laptop.calls("GET").count == before + 1 }
        sheet.confirm()
        try await wait { page.sheet == nil }
        laptop.open("GET /api/containers/p1/workflows")
        await refresh
        #expect(flows.loaded.isEmpty)
    }

    @Test func aFirstPageThatStartedBeforeARestoreDoesNotTakeTheCardAway() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed", hidden: true)
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .restore)
        await sheet.check()
        laptop.hold("GET /api/containers/p1/workflows")
        let before = laptop.calls("GET").count
        async let refresh: Void = flows.refresh()
        try await wait { laptop.calls("GET").count == before + 1 }
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.loaded.map(\.id) == ["w1"])
        laptop.open("GET /api/containers/p1/workflows")
        await refresh
        try await wait { !flows.loading }
        #expect(flows.loaded.map(\.id) == ["w1"])
    }

    @Test func theHiddenListKeepsItsRowsWhenItCannotBeReadAndGoesWithTheProject() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed", hidden: true)
        let (flows, _) = await open(laptop)
        await flows.loadHidden(in: flows.container)
        #expect(flows.hidden.map(\.id) == ["w1"])
        await flows.loadHidden(in: project("http://127.0.0.1:1"))
        #expect(flows.hidden.map(\.id) == ["w1"] && !flows.hiddenLoading)
        // The list of the project before comes after the person opened another one.
        laptop.hold("GET /api/containers/p1/workflows")
        async let old: Void = flows.loadHidden(in: project(laptop.server.base))
        try await wait { flows.hiddenLoading }
        await flows.bind(project(laptop.server.base, id: "p2"))
        #expect(flows.hidden.isEmpty && !flows.hiddenLoading)
        laptop.open("GET /api/containers/p1/workflows")
        await old
        #expect(flows.hidden.isEmpty)
    }

    @Test func aRestoreOfTheProjectBeforeIsNotSent() async throws {
        let laptop = try await Laptop()
        laptop.set(status: "completed", hidden: true)
        let (flows, _) = await open(laptop)
        laptop.hold("GET /api/workflows/w1")
        async let restore: Void = flows.restore("w1")
        try await wait { flows.restoring }
        // A second tap does nothing.
        await flows.restore("w1")
        await flows.bind(project(laptop.server.base, id: "p2"))
        #expect(!flows.restoring)
        laptop.open("GET /api/workflows/w1")
        await restore
        #expect(laptop.calls("POST").isEmpty && !flows.saves.busy)
    }

    @Test func aHideClosesOnlyThePageOfThatWorkflow() {
        let model = AppModel()
        model.workflowsPath = [.hiddenWorkflows, .workflow(WorkflowPlace(id: "w1")), .task("t1")]
        model.leaveWorkflow("w2")
        #expect(model.workflowsPath.count == 3)
        model.leaveWorkflow("w1")
        #expect(model.workflowsPath == [.hiddenWorkflows])
    }
}

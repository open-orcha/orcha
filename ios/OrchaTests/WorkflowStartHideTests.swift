import Foundation
import Testing
@testable import Orcha

/// The words of Review start, Cancel, Hide and Restore (the same as on Android).
@Suite struct WorkflowStartHideRulesTests {
    private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try JSONDecoder().decode(type, from: Data(json.utf8))
    }

    private func row(_ blockers: [String] = [], _ status: String = "blocked", id: String = "t", selected: Bool = true, refusal: String? = nil) -> WorkflowImpactTaskDto {
        let codes = blockers.map { #"{"code":"\#($0)","message":"Says \#($0)."}"# }.joined(separator: ",")
        return try! decode(WorkflowImpactTaskDto.self, #"""
        {"task_id":"\#(id)","selected":\#(selected),"resulting_status":"\#(status)","can_start":false,
         "refusal":\#(refusal.map { #"{"code":"held","message":"\#($0)"}"# } ?? "null"),"blockers":[\#(codes)]}
        """#)
    }

    /// The rule of the web: `can_start` never blocks a tick.
    @Test func startReleasesEachPreparedTaskThatItDidNotReleaseBefore() throws {
        let ready = #""preparation_state":"prepared","start_hold":true"#
        let w = try decode(WorkflowDto.self, #"""
        {"id":"w1","tasks":[{"id":"t",\#(ready)},{"id":"held",\#(ready),"human_hold_by":"h2"},{"id":"draft","preparation_state":"draft","start_hold":true},
         {"id":"out",\#(ready),"withdrawn_at":"2026-12-25T10:00:00Z"},{"id":"done",\#(ready),"status":"completed"},{"id":"ended",\#(ready),"status":"cancelled"},
         {"id":"released","preparation_state":"prepared","start_hold":false}]}
        """#)
        #expect(w.tasks.filter { WorkflowUx.canTick($0) }.map(\.id) == ["t", "held"] && WorkflowUx.firstTicks(w) == ["t"])
        #expect(WorkflowUx.canTick(row(["prerequisites"]), in: w) && WorkflowUx.canTick(row(["no_worker_step"]), in: w))
        #expect(!WorkflowUx.canTick(row(refusal: "On hold."), in: w) && !WorkflowUx.canTick(row(id: "draft"), in: w))
        #expect(!WorkflowUx.canTick(row(id: "unknown"), in: w) && !WorkflowUx.canTick(row(), in: nil))
        // The line under the row.
        #expect(WorkflowUx.startNote(row(["prerequisites"], "waiting_for_prerequisites"), in: w) == "Starts after its prerequisites.")
        #expect(WorkflowUx.startNote(row(["prerequisites", "no_worker_step"]), in: w) == "Starts after its prerequisites.")
        #expect(WorkflowUx.startNote(row([], "ready"), in: w) == nil && WorkflowUx.startNote(row(["start_hold"], selected: false), in: w) == nil)
        #expect(WorkflowUx.startNote(row(["start_hold", "human_hold"], id: "held", selected: false), in: w) == "Says human_hold.")
        #expect(WorkflowUx.startNote(row(["workflow_not_started", "task_draft", "start_hold"], id: "draft"), in: w) == "Says task_draft.")
        #expect(WorkflowUx.startNote(row(["start_hold"], refusal: "On hold."), in: w) == "On hold." && WorkflowUx.startNote(row(id: "draft"), in: w) == "Cannot start right now.")
    }

    /// Seen on the real server: it calls the first step "blocked" when the step is for a person, but Start opens it.
    @Test func aStepWithoutAWorkerIsReadyOrWaits() {
        #expect(WorkflowUx.resultingStatus(row(["no_worker_step"])) == "ready" && WorkflowUx.resultingStatus(row(["no_worker_step", "workflow_turn"])) == "ready")
        #expect(WorkflowUx.resultingStatus(row(["prerequisites", "no_worker_step"])) == "waiting_for_prerequisites")
        for other in [["no_worker_step", "human_hold"], ["start_hold", "no_worker_step"], ["worker_unavailable"], []] {
            #expect(WorkflowUx.resultingStatus(row(other)) == "blocked")
        }
        #expect(WorkflowUx.resultingStatus(row(["no_worker_step"], "refused")) == "refused")
        #expect(WorkflowUx.words("waiting_for_prerequisites") == "waiting for prerequisites" && WorkflowUx.impactTone("waiting_for_prerequisites") == nil)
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
          {"task_id":"t3"}]}}
        """)
        #expect(answer.workflow.revision == 7 && answer.impact.workersToStop.map(\.name) == ["Milo", nil])
        #expect(WorkflowUx.countsLine(answer.impact.countsByState) == "1 completed · 2 in progress")
        #expect(answer.impact.tasks.map(\.resultingStatus) == ["takes_turn_alone", "refused", ""] && answer.impact.tasks[1].refusal?.message == "On hold.")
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

    private func startSheet(_ laptop: Laptop) async throws -> (flows: WorkflowsModel, page: WorkflowPageModel, sheet: WorkflowMenuActionModel, tasks: [WorkflowImpactTaskDto]) {
        laptop.set(status: "draft")
        let (flows, page) = await open(laptop)
        let sheet = try sheet(page, .start)
        #expect(sheet.impact == nil && sheet.hint == "Run the check first.")
        await sheet.check()
        return (flows, page, sheet, try #require(sheet.impact?.tasks))
    }

    @Test func aStartReleasesTheNextStepTooAndNotOnlyTheFirst() async throws {
        let laptop = try await Laptop()
        laptop.held = false
        laptop.chain = true
        let (flows, page, sheet, tasks) = try await startSheet(laptop)
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/start-check")
        #expect(tasks.map(\.canStart) == [true, false] && tasks.map { sheet.isPicked($0) } == [true, true] && sheet.unavailable.isEmpty)
        #expect(WorkflowUx.startNote(tasks[1], in: page.detail) == "Starts after its prerequisites." && sheet.canConfirm)
        sheet.confirm()
        try await wait { page.sheet == nil }
        let post = try #require(laptop.calls("POST").first)
        #expect(post.path == "/api/workflows/w1/start" && post.body.contains(#""task_ids":["t1","t2"],"task_revisions":{"t1":3,"t2":5}"#))
        #expect(page.detail?.status == "active" && flows.saves.notice?.text == "Review start saved")
    }

    @Test func aTaskOnHoldIsNotTickedAtFirstButThePersonCanTickIt() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet, tasks) = try await startSheet(laptop)
        // The server takes each prepared task when no task is named, so the app asks again with its own ticks.
        #expect(laptop.calls("GET").suffix(2).map(\.path) == ["/api/workflows/w1/start-check", "/api/workflows/w1/start-check?task_ids=t1"])
        #expect(tasks.map { sheet.isPicked($0) } == [true, false] && tasks.map(\.selected) == [true, false] && sheet.canConfirm)
        #expect(sheet.canTick(tasks[1]) && WorkflowUx.startNote(tasks[1], in: page.detail) == "This task is on hold.")
        // Another choice needs another check.
        sheet.toggle(tasks[1])
        #expect(sheet.unavailable.isEmpty && !sheet.canConfirm && sheet.checkedNote == nil && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(sheet.canConfirm)
        sheet.toggle(tasks[1])
        await sheet.check()
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").first?.body.contains(#""task_ids":["t1"],"task_revisions":{"t1":3}"#) == true)
    }

    @Test func aRefusedTaskLeavesTheChoiceAndAnEmptyChoiceDoesNotStart() async throws {
        let laptop = try await Laptop()
        laptop.held = false
        laptop.refusesRelease = true
        let (_, _, sheet, tasks) = try await startSheet(laptop)
        #expect(sheet.unavailable.map(\.id) == ["t1"] && !sheet.canTick(tasks[0]) && sheet.hint == "Remove unavailable selections first." && !sheet.canConfirm)
        sheet.removeUnavailable()
        #expect(sheet.unavailable.isEmpty && !sheet.checked && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/start-check?task_ids=t2" && sheet.canConfirm)
        sheet.toggle(tasks[1])
        await sheet.check()
        #expect(sheet.checkError == "Tick at least one task to start." && !sheet.canConfirm)
    }

    @Test func aWorkflowWithNoPreparedTaskSaysSo() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        let sheet = try sheet(page, .start)
        await sheet.check()
        #expect(sheet.checkError == "No task can be released. Prepare a task first." && !sheet.canConfirm)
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

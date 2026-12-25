import Foundation
import Testing
@testable import Orcha

/// The words and rules of the task actions (the same as on Android).
@Suite struct WorkflowTaskActionRulesTests {
    private func workflow(_ actions: String = "", task: String = "", more: String = "") throws -> (WorkflowDto, WorkflowTaskDto) {
        let w = try JSONDecoder().decode(WorkflowDto.self, from: Data("""
        {"id":"w1","capability":{"workflow_human_write":true}\(more),"tasks":[{"id":"t1","title":"Build","available_actions":[\(actions)]\(task)}]}
        """.utf8))
        return (w, w.tasks[0])
    }

    @Test func theServersOrderStaysAndEachActionThatIsOffHasItsReason() throws {
        let (w, t) = try workflow("""
        {"action":"prepare","enabled":true},{"action":"hold","enabled":false,"reason":"reservation_live"},
        {"action":"dependencies","enabled":true},{"action":"not_known","enabled":true},{"action":"stop","enabled":true},{"action":"stop","enabled":false}
        """)
        #expect(WorkflowUx.taskActions(w, t, hasHuman: true) == [
            .init(action: .prepare, reason: nil), .init(action: .hold, reason: "The current worker or review turn must end first."),
            .init(action: .dependencies, reason: nil), .init(action: .stop, reason: nil)])
        #expect(Set(WorkflowUx.taskActions(w, t, hasHuman: false).map(\.reason)) == ["Choose a current human member of this project to make this change."])
        let (hidden, task) = try workflow(#"{"action":"retry","enabled":true}"#, more: #","hidden":true"#)
        #expect(WorkflowUx.taskActions(hidden, task, hasHuman: true).map(\.reason) == ["Restore this hidden workflow before making changes."])
    }

    @Test func theWordsAreTheOnesOfAndroid() throws {
        #expect(WorkflowUx.TaskAction.allCases.map(\.label) == ["Prepare task", "Retry task", "Release holds", "Put on hold",
            "Stop this task", "Send stop again", "Release lost worker", "Withdraw from scope", "Edit prerequisites",
            "Submit outside result", "Withdraw outside result", "Replace missing evidence"])
        #expect(WorkflowUx.TaskAction.allCases.filter(\.danger) == [.stop, .releaseLostWorker, .withdraw, .withdrawEvidence])
        #expect(WorkflowUx.TaskAction.allCases.filter(\.underMore) == [.hold, .reissueStop, .dependencies, .submitOutsideResult, .addEvidence])
        let (_, withdrawn) = try workflow(task: #","awaiting_owner_decision":"evidence_withdrawn""#)
        #expect(WorkflowUx.label(.retry, of: withdrawn) == "Let worker start" && WorkflowUx.label(.stop, of: withdrawn) == "Stop this task")
        let (_, stopped) = try workflow(task: #","awaiting_owner_decision":"stopped""#)
        #expect(WorkflowUx.label(.retry, of: stopped) == "Retry task")
    }

    @Test func aHoldAndTheWaitForALostWorkerReadAsWords() throws {
        let (_, held) = try workflow(#"{"action":"release","enabled":true,"holds":["start","human"]}"#, task: #","human_hold_reason":"Legal review""#)
        #expect(WorkflowUx.releasableHolds(held).map { WorkflowUx.holdLabel($0, of: held) } == ["Start hold", "Human hold: Legal review"])
        let (_, off) = try workflow(#"{"action":"release","enabled":false,"holds":["start"]}"#)
        #expect(WorkflowUx.releasableHolds(off).isEmpty && WorkflowUx.holdLabel("human", of: off) == "Human hold")
        func wait(_ state: String) throws -> String? {
            WorkflowUx.releaseWait(try workflow(task: #","display_state":{\#(state)}"#).1, timeZone: TimeZone(identifier: "UTC")!)
        }
        #expect(try wait(#""release_available":true,"release_available_at":"2026-12-24T14:05:00Z""#) == nil)
        #expect(try wait(#""release_available_at":"2026-12-24T14:05:00Z""#) == "Release becomes available at 14:05.")
        #expect(try wait("") == "Wait until the server confirms that lost-worker release is available.")
    }

    @Test func thePeopleOfTheListAreTheAgentsAndThePersonWhoUsesTheApp() {
        let agents = [AgentDto(id: "a1", alias: "Ada", kind: "ai"), AgentDto(id: "h1", alias: "Kedar", kind: "human"),
                      AgentDto(id: "h2", alias: "Ana", kind: "human")]
        #expect(WorkflowUx.assignees(agents, me: "h1").map(\.id) == ["a1", "h1"])
    }

    @Test func aTaskWriteHasItsRouteItsOperationAndBothRevisions() {
        let again = WorkflowWrite.task("t1", .reissueStop, work: 3, revision: 12, key: "ios-1", reason: " No answer ")
        #expect(again.path == "/api/tasks/t1/reissue-stop" && again.operation == "reissue_stop")
        #expect(String(decoding: again.body, as: UTF8.self)
            == #"{"expected_revision":12,"expected_work_revision":3,"idempotency_key":"ios-1","reason":"No answer"}"#)
        #expect(WorkflowWrite.task("t1", .releaseLostWorker, work: 3, revision: 12, key: "k", reason: "").path == "/api/tasks/t1/release-lost-worker")
        let release = WorkflowWrite.release("w1", task: "t1", work: 3, holds: ["human", "start"], revision: 12, key: "ios-1", reason: "")
        #expect(release.path == "/api/workflows/w1/release" && release.operation == "release")
        #expect(String(decoding: release.body, as: UTF8.self)
            == #"{"expected_revision":12,"holds":["human","start"],"idempotency_key":"ios-1","task_ids":["t1"],"task_revisions":{"t1":3}}"#)
    }
}

/// The task actions against a real HTTP answer.
extension WorkflowSaveTests {
    private func fields(_ actions: String, _ more: String = "") -> String {
        #""assignee_ids":["a1"],"work_revision":3,"definition_of_done":"It builds","available_actions":[\#(actions)]\#(more)"#
    }

    /// The open sheet of an action of t1.
    private func sheet(_ laptop: Laptop, _ action: WorkflowUx.TaskAction, _ more: String = "",
                       allowed: String = "") async throws -> (WorkflowsModel, WorkflowPageModel, WorkflowTaskActionModel) {
        laptop.task = fields(#"{"action":"\#(action.rawValue)","enabled":true\#(allowed)}"#, more)
        let (flows, page) = await open(laptop)
        page.openTask = "t1"
        let task = try #require(page.detail?.tasks.first)
        let sheet = WorkflowTaskActionModel(action, of: task, page: page)
        page.taskAction = sheet
        return (flows, page, sheet)
    }

    private func body(_ laptop: Laptop) -> String { laptop.calls("POST").last?.body ?? "" }

    @Test func aHoldNeedsAReasonAndLeavesTheTaskSheetOpen() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await sheet(laptop, .hold)
        #expect(sheet.about.hasPrefix("Build. The task will not start") && sheet.hint == "Run the check first.")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1" && sheet.checkedNote == "Checked against revision 13.")
        #expect(sheet.hint == "Fill in the fields above, then check again." && !sheet.canConfirm)
        sheet.reason = "Legal review"
        #expect(sheet.canConfirm)
        sheet.confirm()
        #expect(sheet.locked && page.frozen)
        try await wait { page.taskAction == nil }
        #expect(page.openTask == "t1" && page.showsTask && flows.saves.notice?.text == "Put on hold saved")
        #expect(laptop.calls("POST").last?.path == "/api/tasks/t1/hold")
        #expect(body(laptop).contains(#""expected_revision":13,"expected_work_revision":3"#) && body(laptop).contains(#""reason":"Legal review""#))
    }

    @Test func aPreparationSendsOnlyWhatThePersonChanged() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .prepare)
        #expect(sheet.doneWhen == "It builds" && sheet.assignee == "a1" && sheet.reasonLabel == nil)
        await sheet.check()
        #expect(sheet.canConfirm)
        sheet.doneWhen = String(repeating: "👨‍👩‍👧‍👦", count: 1000)
        #expect(sheet.doneWhen.unicodeScalars.count == 4000)
        sheet.doneWhen = " \n"
        #expect(sheet.hint == "Fill in the fields above, then check again.")
        sheet.doneWhen = "It builds "
        sheet.assignee = nil
        #expect(!sheet.canConfirm)
        sheet.assignee = "a1"
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(laptop.calls("POST").last?.path == "/api/tasks/t1/prepare")
        #expect(!body(laptop).contains("definition_of_done") && !body(laptop).contains("assignee_id"))

        let next = WorkflowTaskActionModel(.prepare, of: try #require(page.detail?.tasks.first), page: page)
        next.doneWhen = "It builds and ships"
        next.assignee = "a2"
        await next.check()
        next.confirm()
        try await wait { !page.saves.busy }
        #expect(body(laptop).contains(#""assignee_id":"a2","definition_of_done":"It builds and ships""#))
    }

    /// Every order of two people at one task: what this person changes, what the other person changes,
    /// and if this person types before or after the check that reads the newer task.
    @Test func aPreparationDoesNotTakeBackWhatAnotherPersonChanged() async throws {
        for order in 0..<32 {
            let (myText, myAgent, newText, newAgent, early) = (order & 1 > 0, order & 2 > 0, order & 4 > 0, order & 8 > 0, order & 16 > 0)
            let laptop = try await Laptop()
            let (_, page, sheet) = try await sheet(laptop, .prepare)
            func change() {
                if myText { sheet.doneWhen = "Mine" }
                if myAgent { sheet.assignee = "a2" }
            }
            if early {
                // A text that goes back to the one of the task is no change.
                sheet.doneWhen = "Mine"
                sheet.doneWhen = "It builds"
                change()
            }
            laptop.task = laptop.task.replacingOccurrences(of: "It builds", with: newText ? "It builds and ships" : "It builds")
                .replacingOccurrences(of: #"["a1"]"#, with: newAgent ? #"["a3"]"# : #"["a1"]"#)
            await sheet.check()
            #expect(early && myText || sheet.doneWhen == (newText ? "It builds and ships" : "It builds"), "order \(order)")
            #expect(early && myAgent || sheet.assignee == (newAgent ? "a3" : "a1"), "order \(order)")
            if !early { change() }
            sheet.confirm()
            try await wait { page.taskAction == nil }
            #expect(body(laptop).contains(#""definition_of_done":"Mine""#) == myText && body(laptop).contains("definition_of_done") == myText, "order \(order)")
            #expect(body(laptop).contains(#""assignee_id":"a2""#) == myAgent && body(laptop).contains("assignee_id") == myAgent, "order \(order)")
        }
    }

    /// Another person adds one while this person ticks up to the limit: one tick must go first.
    @Test func fourPrerequisitesCannotBeSaved() async throws {
        func other(_ id: String) throws -> WorkflowTaskDto { try JSONDecoder().decode(WorkflowTaskDto.self, from: Data(#"{"id":"\#(id)","title":"\#(id)"}"#.utf8)) }
        let laptop = try await Laptop()
        let (_, _, sheet) = try await sheet(laptop, .dependencies, #","depends_on":["x1"]"#)
        sheet.togglePrerequisite(try other("x3"))
        sheet.togglePrerequisite(try other("x4"))
        laptop.task = laptop.task.replacingOccurrences(of: #"["x1"]"#, with: #"["x1","x2"]"#)
        await sheet.check()
        #expect(sheet.prerequisites == ["x1", "x2", "x3", "x4"] && !sheet.canConfirm)
        #expect(sheet.hint == "At most 3 prerequisites. Untick one first.")
        sheet.togglePrerequisite(try other("x4"))
        await sheet.check()
        #expect(sheet.prerequisites == ["x1", "x2", "x3"] && sheet.canConfirm && sheet.hint == nil)
    }

    /// What this person ticks and unticks goes on the prerequisites that the check read.
    @Test func thePrerequisitesKeepTheOneThatAnotherPersonAdded() async throws {
        func other(_ id: String) throws -> WorkflowTaskDto { try JSONDecoder().decode(WorkflowTaskDto.self, from: Data(#"{"id":"\#(id)","title":"\#(id)"}"#.utf8)) }
        for early in [true, false] {
            for (tick, untick) in [(false, false), (true, false), (false, true), (true, true)] {
                let laptop = try await Laptop()
                let (_, page, sheet) = try await sheet(laptop, .dependencies, #","depends_on":["x1"]"#)
                #expect(sheet.prerequisites == ["x1"] && !sheet.isDirty)
                func change() throws {
                    // On and off again is no change.
                    for _ in 0..<2 { sheet.togglePrerequisite(try other("x3")); sheet.togglePrerequisite(try other("x1")) }
                    if tick { sheet.togglePrerequisite(try other("x3")) }
                    if untick { sheet.togglePrerequisite(try other("x1")) }
                }
                if early { try change() }
                laptop.task = laptop.task.replacingOccurrences(of: #"["x1"]"#, with: #"["x1","x2"]"#)
                await sheet.check()
                if !early {
                    #expect(sheet.prerequisites == ["x1", "x2"])
                    try change()
                    await sheet.check()
                }
                #expect(sheet.canConfirm == (tick || untick) && sheet.isDirty == (tick || untick))
                guard tick || untick else { continue }
                sheet.confirm()
                try await wait { page.taskAction == nil }
                let sent = try #require(laptop.calls("PUT").last).body
                #expect(sent.contains(#""depends_on":[\#(untick ? "" : #""x1","#)"x2"\#(tick ? #","x3""# : "")]"#), "\(sent)")
            }
        }
    }

    @Test func aRetryDoesNotTakeBackTheAgentThatAnotherPersonChose() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .retry)
        sheet.reason = "Try again"
        // The person looks at another agent and goes back: that is no change.
        sheet.assignee = "a2"
        sheet.assignee = "a1"
        laptop.task = laptop.task.replacingOccurrences(of: #"["a1"]"#, with: #"["a3"]"#)
        await sheet.check()
        #expect(sheet.assignee == "a3")
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(!body(laptop).contains("assignee_id"))
    }

    @Test func aRetryKeepsTheAssignmentOrNamesAnotherAgent() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await sheet(laptop, .retry, #","awaiting_owner_decision":"evidence_withdrawn""#)
        #expect(sheet.title == "Let worker start" && sheet.assignee == "a1")
        sheet.reason = "Try again"
        await sheet.check()
        // Another agent does not need another check.
        sheet.assignee = "a2"
        #expect(sheet.canConfirm)
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(body(laptop).contains(#""assignee_id":"a2""#) && flows.saves.notice?.text == "Let worker start saved")
        let again = WorkflowTaskActionModel(.retry, of: try #require(page.detail?.tasks.first), page: page)
        again.assignee = nil
        again.reason = "Try again"
        await again.check()
        again.confirm()
        try await wait { !page.saves.busy }
        #expect(laptop.calls("POST").count == 2 && !body(laptop).contains("assignee_id"))
    }

    @Test func aReleaseIsCheckedForTheTickedHolds() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .release, allowed: #","holds":["start","human"]"#)
        #expect(sheet.holds == ["start", "human"] && sheet.releasable == ["start", "human"] && sheet.impact == nil)
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/release-check?task_ids=t1&holds=human&holds=start")
        #expect(sheet.canConfirm && sheet.impact?.taskRevisions["t1"] == 3)
        // Another tick: the note of the check stays, but the action needs a new check.
        sheet.toggle("start")
        #expect(sheet.hint == "Fill in the fields above, then check again." && sheet.checkedNote == "Checked against revision 13.")
        sheet.toggle("human")
        await sheet.check()
        #expect(sheet.holds.isEmpty && !sheet.canConfirm)
        sheet.toggle("human")
        await sheet.check()
        #expect(sheet.canConfirm)
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(laptop.calls("POST").last?.path == "/api/workflows/w1/release")
        #expect(body(laptop).contains(#""holds":["human"]"#) && body(laptop).contains(#""task_ids":["t1"],"task_revisions":{"t1":3}"#))
    }

    @Test func aReleaseThatTheCheckRefusesOrThatIsNotAllowedAnyMoreIsOff() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await sheet(laptop, .release, allowed: #","holds":["human"]"#)
        laptop.refusesRelease = true
        await sheet.check()
        // Only the card says why, as on Android.
        #expect(sheet.checkError == nil && sheet.impact?.tasks.first?.refusal != nil && sheet.hint == "Fill in the fields above, then check again.")
        laptop.refusesRelease = false
        await sheet.check()
        #expect(sheet.canConfirm)
        // The person who set the hold took it away.
        laptop.task = fields(#"{"action":"release","enabled":true,"holds":["start"]}"#)
        await sheet.check()
        #expect(sheet.releasable == ["start"] && sheet.holds.isEmpty && !sheet.canConfirm)
        laptop.task = fields(#"{"action":"release","enabled":false,"reason":"no_hold"}"#)
        await sheet.check()
        #expect(sheet.hint == "This task has no hold you can release." && !sheet.canConfirm)
    }

    @Test func aTickedHoldThatIsGoneDoesNotBlockTheOtherOne() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .release, allowed: #","holds":["start","human"]"#)
        // Somebody else releases the human hold while the sheet is open. The check brings the news.
        laptop.task = fields(#"{"action":"release","enabled":true,"holds":["start"]}"#)
        await sheet.check()
        #expect(sheet.holds == ["start"] && sheet.hint == "Fill in the fields above, then check again.")
        await sheet.check()
        #expect(laptop.calls("GET").last?.path == "/api/workflows/w1/release-check?task_ids=t1&holds=start" && sheet.canConfirm)
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(body(laptop).contains(#""holds":["start"]"#))
    }

    @Test func aLostWorkerNeedsAReasonATickAndTheServersWord() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .releaseLostWorker)
        #expect(sheet.danger)
        sheet.reason = "The laptop was restarted"
        sheet.riskAccepted = true
        await sheet.check()
        #expect(sheet.checked && !sheet.canConfirm)
        laptop.task = fields(#"{"action":"release_lost_worker","enabled":true}"#, #","display_state":{"release_available":true}"#)
        await sheet.check()
        #expect(sheet.canConfirm)
        sheet.riskAccepted = false
        #expect(!sheet.canConfirm)
        sheet.riskAccepted = true
        sheet.reason = " "
        #expect(!sheet.canConfirm)
        sheet.reason = "The laptop was restarted"
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(laptop.calls("POST").last?.path == "/api/tasks/t1/release-lost-worker")
    }

    @Test func aStopThatIsNotAllowedAnyMoreSaysWhyInTheCheck() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await sheet(laptop, .stop)
        sheet.reason = "The plan changed"
        laptop.task = fields(#"{"action":"stop","enabled":false,"reason":"no_running_worker"}"#)
        await sheet.check()
        #expect(sheet.checkError == "There is no running worker to stop." && sheet.hint == "Run the check first." && !sheet.canConfirm)
    }

    @Test func aTaskChangeNamesTheWorkThatThePersonChecked() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await sheet(laptop, .stop)
        sheet.reason = "The plan changed"
        await sheet.check()
        // The page reads newer work of the task after the check.
        laptop.task = fields(#"{"action":"stop","enabled":true}"#).replacingOccurrences(of: #""work_revision":3"#, with: #""work_revision":4"#)
        await page.refresh()
        #expect(sheet.task.workRevision == 4 && sheet.canConfirm)
        laptop.reply = .outdatedTask
        sheet.confirm()
        try await wait { !flows.saves.busy }
        #expect(body(laptop).contains(#""expected_revision":13,"expected_work_revision":3"#))
        #expect(flows.saves.operation == .refused("The task changed. Refresh and try again."))
        // The check was for older work: it does not count any more.
        #expect(!sheet.checked && sheet.hint == "Run the check first." && page.taskAction === sheet)
        await sheet.check()
        laptop.reply = .normal
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(body(laptop).contains(#""expected_work_revision":4"#))
    }

    @Test func anActionGoesAwayWithTheSheetOfItsTask() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await sheet(laptop, .stop)
        page.openTask = "t1"
        #expect(page.taskAction === sheet)
        page.openTask = nil
        #expect(page.taskAction == nil)
        page.openTask = "t1"
        page.taskAction = sheet
        page.openTask = "t2"
        #expect(page.taskAction == nil)
    }
}

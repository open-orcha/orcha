import Foundation
import Testing
@testable import Orcha

/// The Finish checklist, acceptance and the outcome of a review, in words (the same as on Android).
@Suite struct WorkflowFinishRulesTests {
    private func workflow(_ more: String) throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","capability":{"workflow_human_write":true}\#(more)}"#.utf8))
    }

    @Test func theChecklistSaysWhatIsAccepted() throws {
        let w = try workflow("""
        ,"goal_revision":2,"goal_accepted_revision":1,"tasks":[
          {"id":"t1","title":"Plan","work_revision":3,"acceptance":{"work_revision":3}},
          {"id":"t2","title":"Build","work_revision":4,"acceptance":{"work_revision":3}},{"id":"t3","title":"Notes"},
          {"id":"t4","title":"Not needed","withdrawn_at":"2026-12-24T10:00:00Z"},{"id":"t5","title":"Other way","route_state":"not_selected"}],
         "objectives":[{"id":"o1","title":"Phone","revision":2,"accepted_revision":2},{"id":"o2","title":"Web","revision":2,"accepted_revision":1},{"id":"o3","title":"Mac"}]
        """)
        #expect(WorkflowUx.requiredTasks(w).map(\.text) == ["✓ Plan — accepted", "• Build — not accepted yet", "• Notes — not accepted yet"])
        #expect(WorkflowUx.requiredTasks(w).map(\.done) == [true, false, false])
        // An acceptance of an older text of the objective or the goal does not count.
        #expect(w.objectives.map { WorkflowUx.objectiveLine($0, in: w).text } == ["✓ Phone — accepted", "• Web — needs acceptance", "• Mac — needs acceptance"])
        #expect(WorkflowUx.goalLine(w) == .init("Goal needs acceptance", done: false) && WorkflowUx.goalLine(w).text == "• Goal needs acceptance")
        #expect(WorkflowUx.goalLine(try workflow(#","goal_revision":2,"goal_accepted_revision":2"#)).text == "✓ Goal accepted")
    }

    /// The review sent the step "Build" back after a person accepted the goal and the objectives.
    @Test func anAcceptanceOfOlderWorkIsAskedAgain() throws {
        func open(_ asked: String..., build: String = #""work_revision":4"#, web: Int? = 1) throws -> [String] {
            let w = try workflow("""
            ,"goal_revision":1,"goal_accepted_revision":1,"tasks":[{"id":"t1","work_revision":3},{"id":"t2",\(build)}],
             "completion":{"can_finish":false,"blockers":[\(asked.map { #"{"code":"\#($0)","message":"Accept it."}"# }.joined(separator: ","))]},
             "objectives":[{"id":"o1","title":"Phone","revision":1,"accepted_revision":1,"evidence":{"narrative":"ok","task_revisions":{"t1":3}}},
              {"id":"o2","title":"Web","revision":1,"accepted_revision":\(web.map(String.init) ?? "null"),"evidence":{"narrative":"ok","task_revisions":{"t1":3,"t2":3}}}]
            """)
            #expect(WorkflowUx.goalLine(w).done == WorkflowUx.goalAccepted(w))
            return (WorkflowUx.goalAccepted(w) ? [] : ["goal"]) + w.objectives.filter { !WorkflowUx.objectiveLine($0, in: w).done }.map(\.title)
        }
        #expect(try open("goal_unaccepted") == ["goal"])
        #expect(try open("objectives_unaccepted") == ["Web"])
        #expect(try open("objectives_unaccepted", build: #""work_revision":3,"withdrawn_at":"2026-12-24T10:00:00Z""#) == ["Web"])
        // The work is the same, so the files are gone: the server does not say of which one.
        #expect(try open("objectives_unaccepted", build: #""work_revision":3"#) == ["Phone", "Web"])
        #expect(try open("objectives_unaccepted", build: #""work_revision":3"#, web: nil) == ["Web"])
        // The server asks for nothing of this.
        #expect(try open("tasks_unaccepted") == [])
    }

    @Test func theCheckSaysWhatIsMissing() throws {
        func check(_ json: String) throws -> WorkflowCompletionDto { try JSONDecoder().decode(WorkflowCompletionDto.self, from: Data(json.utf8)) }
        #expect(WorkflowUx.completionLines(nil) == ["Check to confirm the workflow can finish."])
        #expect(WorkflowUx.completionLines(try check(#"{"can_finish":true}"#)) == ["Every required task and the goal are accepted."])
        #expect(WorkflowUx.completionLines(try check(#"{"can_finish":false,"blockers":[{"code":"a","message":"Accept the goal."},{"code":"b","message":"Build is open."}]}"#))
            == ["• Accept the goal.", "• Build is open."])
    }

    @Test func theServerSaysWhoAccepts() throws {
        let w = try workflow("""
        ,"available_actions":[{"action":"accept_goal","enabled":false,"reason":"workflow_owner_required"}],
         "objectives":[{"id":"o1","available_actions":[{"action":"accept_objective","enabled":true}]},{"id":"o2"}]
        """)
        #expect(WorkflowUx.acceptReason(w, objective: nil, hasHuman: true) == "Only this workflow’s owner can make this change.")
        #expect(WorkflowUx.acceptReason(w, objective: "o1", hasHuman: true) == nil)
        #expect(WorkflowUx.acceptReason(w, objective: "o1", hasHuman: false) == "Choose a current human member of this project to make this change.")
        #expect(WorkflowUx.acceptReason(w, objective: "o2", hasHuman: true) == WorkflowUx.unavailable)
        var hidden = w
        hidden.hidden = true
        #expect(WorkflowUx.acceptReason(hidden, objective: "o1", hasHuman: true) == WorkflowUx.restoreFirst)
        #expect(WorkflowUx.acceptReason(hidden, objective: nil, hasHuman: true) == WorkflowUx.restoreFirst)
        // Everybody can read the checklist.
        #expect(WorkflowUx.menuReason(hidden, .finish, hasHuman: false) == nil)
    }

    @Test func onlyCurrentReadableEvidenceCounts() throws {
        func usable(_ change: (String, String)? = nil, current: String = "e1", taskSet: String = "e1", work: Int = 3) throws -> Bool {
            var set = #"{"evidence_set_id":"e1","state":"saved","purpose":"acceptance","work_revision":3,"items":[{"item_id":"i","storage_state":"readable"}]}"#
            if let change { set = set.replacingOccurrences(of: change.0, with: change.1) }
            let page = try JSONDecoder().decode(WorkflowEvidencePageDto.self, from: Data(#"{"current_evidence_set_id":"\#(current)","sets":[\#(set)]}"#.utf8))
            let task = try JSONDecoder().decode(WorkflowTaskDto.self, from: Data(#"{"id":"t1","work_revision":\#(work),"current_evidence_set_id":"\#(taskSet)"}"#.utf8))
            return WorkflowUx.usableEvidence(page, of: task) != nil
        }
        #expect(try usable())
        #expect(try !usable(("saved", "pending")) && !usable(("acceptance", "attempt_record")) && !usable(("readable", "missing")))
        #expect(try !usable((#"{"item_id":"i","storage_state":"readable"}"#, "")) && !usable(work: 4))
        #expect(try !usable(current: "e2") && !usable(taskSet: "e2"))
        let w = try workflow(#","tasks":[{"id":"t1","current_evidence_set_id":"e1"},{"id":"t2"},{"id":"t3","current_evidence_set_id":"e3","withdrawn_at":"2026-12-24T10:00:00Z"}]"#)
        #expect(WorkflowUx.evidenceTasks(w).map(\.id) == ["t1"])
    }

    @Test func aSequenceIsItsNewestRound() throws {
        let w = try workflow("""
        ,"review_rounds":[{"id":"r3","loop_key":"b","round_number":2,"review_task_id":"t5"},{"id":"r1","loop_key":"a","round_number":1,"review_task_id":"t1"},
          {"id":"r2","loop_key":"b","round_number":1,"review_task_id":"t2"}]
        """)
        #expect(WorkflowUx.reviewSequences(w) == [.init(id: "a", round: 1, review: "t1"), .init(id: "b", round: 2, review: "t5")])
        #expect(WorkflowUx.ReviewOutcome.allCases.map(\.label) == ["Changes requested", "Accepted", "Inconclusive"])
    }

    @Test func openFindingsHaveAButtonThatTheReviewTaskAllows() throws {
        func resolve(_ round: String = "", task: String = #"{"action":"resolve_loop","enabled":true}"#, workflow more: String = "") throws -> WorkflowUx.Resolve {
            let w = try workflow("""
            ,"tasks":[{"id":"t1","available_actions":[\(task)]}],
             "review_rounds":[{"id":"r1","review_task_id":"t1"\(round.isEmpty ? #","outcome":"changes_requested""# : round)}]\(more)
            """)
            return WorkflowUx.resolve(w.reviewRounds[0], in: w, hasHuman: true)
        }
        #expect(try resolve() == .on)
        #expect(try resolve(task: #"{"action":"resolve_loop","enabled":false,"reason":"workflow_owner_required"}"#) == .off)
        #expect(try resolve(workflow: #","hidden":true"#) == .off)
        // The server lists the action on the review task: only on the workflow it does not count.
        #expect(try resolve(task: "", workflow: #","available_actions":[{"action":"resolve_loop","enabled":true}]"#) == .absent)
        #expect(try resolve(#","outcome":"accepted""#) == .absent && resolve(#","outcome":null"#) == .absent)
        #expect(try resolve(#","outcome":"changes_requested","resolved_by_owner":"h1""#) == .absent)
    }
}

/// The sheets against a real HTTP answer.
extension WorkflowSaveTests {
    private static let story = """
    ,"goal":"Ship it","goal_revision":1,"goal_accepted_revision":null,"evidence_capability":{"available":true},
     "objectives":[{"id":"o1","title":"Phone","criteria":"It opens","revision":1,"accepted_revision":null,"available_actions":[{"action":"accept_objective","enabled":true}]}]
    """

    private func files(_ id: String = "e1", work: Int = 3) -> String {
        """
        {"current_evidence_set_id":"\(id)","sets":[{"evidence_set_id":"\(id)","state":"saved","purpose":"acceptance","work_revision":\(work),"result_revision":1,
         "items":[{"item_id":"i-\(id)","deliverable_id":"d1","deliverable_version":2,"sha256":"ab","storage_state":"readable"}]}]}
        """
    }

    private func finishing(_ laptop: Laptop) {
        laptop.more = Self.story
        laptop.allowed = ["accept_goal", "review_round"]
        laptop.task = #""work_revision":3,"current_evidence_set_id":"e1""#
        laptop.evidence = files()
    }

    private func sheet<T: WorkflowActionModel>(_ page: WorkflowPageModel, _ type: T.Type = T.self) throws -> T {
        guard case let .action(open)? = page.sheet, let open = open as? T else { throw CancellationError() }
        return open
    }

    private func last(_ laptop: Laptop) -> (path: String, body: String) { laptop.calls("POST").last.map { ($0.path, $0.body) } ?? ("", "") }

    @Test func aWorkflowFinishesOnlyAfterACheckThatSaysSo() async throws {
        let laptop = try await Laptop()
        laptop.completion = #"{"can_finish":false,"blockers":[{"code":"a","message":"Accept the current goal."},{"code":"b","message":"Build is not accepted."}]}"#
        let (flows, page) = await open(laptop)
        page.choose(.finish)
        let finish = try sheet(page, WorkflowMenuActionModel.self)
        #expect(finish.title == "Finish checklist" && finish.reasonLabel == nil && !finish.danger && finish.hint == "Run the check first.")
        await finish.check()
        #expect(finish.checkError == "Accept the current goal.\nBuild is not accepted." && finish.completion?.blockers.count == 2 && !finish.canConfirm)
        laptop.completion = #"{"can_finish":false}"#
        await finish.check()
        #expect(finish.checkError == "This workflow cannot finish yet.")
        // A check that cannot be read takes the answer before it away.
        await page.open(in: project("http://127.0.0.1:1"))
        await finish.check()
        #expect(finish.completion == nil && finish.checkError == "Could not reach Embodent. Check your connection and try again.")
        await page.open(in: project(laptop.server.base))
        laptop.completion = #"{"can_finish":true}"#
        laptop.set(paused: false)
        await finish.check()
        // The check also reads the workflow: the change names the revision that it is for.
        #expect(finish.canConfirm && finish.checkedNote == "Checked against revision 13." && page.detail?.revision == 13)
        finish.confirm()
        try await wait { page.sheet == nil }
        #expect(last(laptop).path == "/api/workflows/w1/finish" && last(laptop).body.contains(#""expected_revision":13"#))
        #expect(flows.saves.notice?.text == "Finish checklist saved" && page.detail?.status == "completed")
    }

    /// The check gives everybody the same answer, but only the owner can finish.
    @Test func anotherPersonReadsTheChecklistButDoesNotFinish() async throws {
        let laptop = try await Laptop()
        laptop.completion = #"{"can_finish":true}"#
        let (_, page) = await open(laptop, human: "h2")
        page.choose(.finish)
        let finish = try sheet(page, WorkflowMenuActionModel.self)
        #expect(finish.canCheck && finish.hint == "Run the check first.")
        await finish.check()
        #expect(finish.completion?.canFinish == true && finish.checkError == nil && finish.checked)
        #expect(!finish.canConfirm && finish.hint == "Only this workflow’s owner can make this change.")
        finish.confirm()
        #expect(laptop.calls("POST").isEmpty)
    }

    @Test func anObjectiveIsAcceptedWithAReasonAndTheExactFiles() async throws {
        let laptop = try await Laptop()
        finishing(laptop)
        let (flows, page) = await open(laptop)
        page.choose(.finish)
        page.accept(objective: "o1", from: try sheet(page))
        let accept = try sheet(page, WorkflowAcceptanceModel.self)
        #expect(accept.title == "Accept objective" && accept.objective?.criteria == "It opens" && accept.tasks.map(\.id) == ["t1"])
        await accept.check()
        let missing = "Explain the decision and select the current saved evidence before reviewing."
        #expect(accept.checked && accept.hint == missing)
        await accept.toggle(accept.tasks[0])
        accept.reason = "I read the files"
        // The tick and the text are part of what is checked.
        #expect(accept.picks.count == 1 && accept.hint == "Run the check first.")
        await accept.check()
        #expect(accept.canConfirm)
        accept.reason = " "
        await accept.check()
        #expect(accept.hint == missing)
        accept.reason = "I read the files"
        await accept.check()
        accept.confirm()
        try await wait { (page.sheet.flatMap { if case let .action(open) = $0 { open } else { nil } } as? WorkflowMenuActionModel)?.accepted == "Objective accepted." }
        #expect(last(laptop).path == "/api/workflows/w1/objectives/o1/accept")
        #expect(last(laptop).body.contains(#""evidence":{"evidence_sets":[{"evidence_set_id":"e1","items":[{"deliverable_id":"d1","deliverable_version":2,"item_id":"i-e1","sha256":"ab"}]}],"narrative":"I read the files","task_revisions":{"t1":3}}"#))
        // The checklist says it, not a notice; and it needs a new check.
        let checklist = try sheet(page, WorkflowMenuActionModel.self)
        #expect(flows.saves.notice == nil && checklist.hint == "Run the check first." && page.detail.map { WorkflowUx.objectiveLine($0.objectives[0], in: $0).done } == true)
        page.accept(objective: nil, from: checklist)
        let goal = try sheet(page, WorkflowAcceptanceModel.self)
        #expect(goal.title == "Accept goal" && goal.objective == nil)
        await goal.toggle(goal.tasks[0])
        goal.reason = "All done"
        await goal.check()
        goal.confirm()
        try await wait { page.detail.map(WorkflowUx.goalAccepted) == true }
        let after = try sheet(page, WorkflowMenuActionModel.self)
        #expect(last(laptop).path == "/api/workflows/w1/goal/accept" && after.accepted == "Goal accepted.")
    }

    @Test func closeOfAnAcceptanceGoesBackToTheChecklist() async throws {
        let laptop = try await Laptop()
        finishing(laptop)
        let (_, page) = await open(laptop)
        page.choose(.finish)
        let checklist = try sheet(page, WorkflowMenuActionModel.self)
        page.accept(objective: "o1", from: checklist)
        try sheet(page, WorkflowAcceptanceModel.self).close()
        #expect(try sheet(page, WorkflowMenuActionModel.self) === checklist)
        // The objective is not in the workflow any more.
        page.accept(objective: "o1", from: checklist)
        laptop.more = Self.story.replacingOccurrences(of: #""id":"o1""#, with: #""id":"o2""#)
        await page.refresh()
        #expect(try sheet(page, WorkflowMenuActionModel.self) === checklist)
        checklist.close()
        #expect(page.sheet == nil)
    }

    @Test func evidenceThatChangedIsNotAccepted() async throws {
        let laptop = try await Laptop()
        finishing(laptop)
        let (_, page) = await open(laptop)
        page.choose(.finish)
        page.accept(objective: nil, from: try sheet(page))
        let accept = try sheet(page, WorkflowAcceptanceModel.self)
        accept.reason = "All done"
        // The files on the laptop are for another result than the task that the phone knows.
        laptop.evidence = files("e2")
        await accept.toggle(accept.tasks[0])
        #expect(accept.picks.isEmpty && accept.pickError == "Evidence missing or changed for Build — refresh the task or add evidence before accepting.")
        laptop.evidence = files()
        await accept.toggle(accept.tasks[0])
        #expect(accept.picks.count == 1 && accept.pickError == nil)
        for task in [#""work_revision":3,"current_evidence_set_id":"e2""#, #""work_revision":4,"current_evidence_set_id":"e1""#] {
            laptop.task = task
            await accept.check()
            #expect(accept.checkError == "The selected evidence changed. Read the current saved evidence and select it again." && !accept.canConfirm)
        }
        await accept.toggle(accept.tasks[0])
        #expect(accept.picks.isEmpty)
        // The right went away after the sheet opened.
        laptop.allowed = []
        await accept.check()
        #expect(accept.checkError == "Only this workflow’s owner can make this change.")
        laptop.more = Self.story.replacingOccurrences(of: #""available":true"#, with: #""available":false"#)
        laptop.allowed = ["accept_goal"]
        await accept.check()
        #expect(accept.hint == "Saved evidence must be available before acceptance.")
        laptop.lost = true
        await accept.toggle(accept.tasks[0])
        #expect(accept.picks.isEmpty && accept.pickError != nil)
    }

    @Test func aSecondTapTakesATickBackWhileItsFilesAreRead() async throws {
        let laptop = try await Laptop()
        finishing(laptop)
        let (_, page) = await open(laptop)
        page.choose(.finish)
        page.accept(objective: nil, from: try sheet(page))
        let accept = try sheet(page, WorkflowAcceptanceModel.self)
        let read = "GET /api/workflows/w1/tasks/t1/evidence"
        laptop.hold(read)
        let first = Task { await accept.toggle(accept.tasks[0]) }
        try await wait { laptop.calls("GET").contains { $0.path.hasSuffix("/evidence") } }
        #expect(accept.isReading(accept.tasks[0]) && accept.picks.isEmpty)
        await accept.toggle(accept.tasks[0])
        #expect(!accept.isReading(accept.tasks[0]))
        laptop.open(read)
        await first.value
        #expect(accept.picks.isEmpty && accept.pickError == nil)
        await accept.toggle(accept.tasks[0])
        #expect(accept.picks.count == 1 && !accept.isReading(accept.tasks[0]))
    }

    @Test func anAcceptanceWaitsForTheTickThatIsRead() async throws {
        let laptop = try await Laptop()
        finishing(laptop)
        // Two tasks with saved evidence.
        laptop.task += #"},{"id":"t2","title":"Check","work_revision":3,"current_evidence_set_id":"e2""#
        let (_, page) = await open(laptop)
        page.choose(.finish)
        page.accept(objective: nil, from: try sheet(page))
        let accept = try sheet(page, WorkflowAcceptanceModel.self)
        accept.reason = "It opens"
        await accept.toggle(accept.tasks[0])
        await accept.check()
        #expect(accept.canConfirm)
        let read = "GET /api/workflows/w1/tasks/t2/evidence"
        laptop.evidence = files("e2")
        laptop.hold(read)
        let second = Task { await accept.toggle(accept.tasks[1]) }
        try await wait { accept.isReading(accept.tasks[1]) }
        #expect(accept.hint == "Loading saved evidence…" && !accept.canConfirm)
        laptop.open(read)
        await second.value
        // The check was for one tick only.
        #expect(accept.picks.count == 2 && accept.hint == "Run the check first.")
        await accept.check()
        #expect(accept.canConfirm)
    }

    @Test func findingsAreResolvedWithAReason() async throws {
        let laptop = try await Laptop()
        laptop.task = #""work_revision":3,"available_actions":[{"action":"resolve_loop","enabled":true}]"#
        let (flows, page) = await open(laptop)
        page.resolve("t1")
        let resolve = try sheet(page, WorkflowResolveModel.self)
        #expect(!resolve.titleInBar && resolve.confirmLabel == "Resolve findings" && resolve.reasonLabel == "Reason (shown in Activity)")
        await resolve.check()
        #expect(resolve.hint == "Write the reason first.")
        resolve.reason = "Accepting the remaining notes"
        #expect(resolve.canConfirm)
        laptop.task = #""work_revision":3,"available_actions":[{"action":"resolve_loop","enabled":false,"reason":"review_loop_unavailable"}]"#
        await resolve.check()
        #expect(resolve.checkError == "There are no open review findings to resolve." && !resolve.canConfirm)
        laptop.task = #""work_revision":3,"available_actions":[{"action":"resolve_loop","enabled":true}]"#
        await resolve.check()
        resolve.confirm()
        try await wait { page.sheet == nil }
        #expect(last(laptop).path == "/api/workflows/w1/review-loops/t1/resolve" && last(laptop).body.contains(#""reason":"Accepting the remaining notes""#))
        #expect(flows.saves.notice?.text == "Resolve findings by owner decision saved")
    }

    // MARK: record review outcome

    private static let rounds = #","review_rounds":[{"id":"r1","loop_key":"loop-1","round_number":2,"review_task_id":"t1"}]"#

    private func recording(_ laptop: Laptop) async throws -> (WorkflowsModel, WorkflowPageModel, WorkflowReviewRoundModel) {
        finishing(laptop)
        laptop.more = Self.story + Self.rounds
        let (flows, page) = await open(laptop)
        page.choose(.reviewRound)
        return (flows, page, try sheet(page))
    }

    @Test func aReviewOutcomeNamesTheReviewAndTheExactFiles() async throws {
        let laptop = try await Laptop()
        let (flows, page, round) = try await recording(laptop)
        let choose = "Choose the review task, the task it reviewed and its current saved evidence."
        await round.check()
        #expect(round.hint == choose && round.checkedNote == "Record the outcome without adding tasks. Goal acceptance will need review again. This does not finish the workflow.")
        round.chooseReview("t1")
        round.chooseReviewed("t1")
        #expect(round.sets == nil && round.hint == choose)
        await round.reviewed?.readEvidence()
        #expect(round.sets?.map(\.id) == ["e1"] && round.hint == choose)
        round.evidenceId = "e1"
        #expect(round.canConfirm)
        // Another sequence is another review: the files are chosen again.
        round.choose(WorkflowUx.ReviewSequence(id: "loop-1", round: 2, review: "t1"))
        #expect(round.evidenceId == nil && round.review?.id == "t1")
        round.evidenceId = "e1"
        round.outcome = .accepted
        round.pair = true
        #expect(!round.addsPair && round.canConfirm)
        round.confirm()
        try await wait { page.sheet == nil }
        #expect(last(laptop).path == "/api/workflows/w1/review-rounds" && flows.saves.notice?.text == "Record review outcome saved")
        let body = last(laptop).body
        #expect(body.contains(#""loop_key":"loop-1""#) && body.contains(#""outcome":"accepted""#) && body.contains(#""review_task_id":"t1""#) && body.contains(#""reviewed_task_id":"t1""#))
        #expect(body.contains(#""reviewed_artifact":{"evidence_set_id":"e1","items":[{"deliverable_id":"d1","deliverable_version":2,"item_id":"i-e1","sha256":"ab"}]}"#))
        #expect(!body.contains("correction") && !body.contains("next_review"))
    }

    @Test func aCorrectionAndItsReviewGoTogether() async throws {
        let laptop = try await Laptop()
        let (_, page, round) = try await recording(laptop)
        round.chooseReview("t1")
        round.chooseReviewed("t1")
        await round.reviewed?.readEvidence()
        round.evidenceId = "e1"
        round.pair = true
        await round.check()
        let incomplete = "Give both new tasks a title, completion criteria and assignee."
        #expect(round.hint == incomplete && round.checkedNote?.hasPrefix("Two fresh tasks will be requested as one change") == true)
        // A swipe asks before it throws the text of one of the two tasks away.
        #expect(!round.isDirty)
        round.next.doneWhen = "A verdict"
        #expect(round.isDirty)
        round.next.doneWhen = " "
        #expect(!round.isDirty)
        round.correction.title = " Fix the check "
        #expect(round.isDirty)
        round.correction.doneWhen = "A test proves it"
        round.correction.assignee = "a1"
        #expect(round.hint == incomplete)
        round.next.title = String(repeating: "a", count: 300)
        round.next.doneWhen = "A verdict"
        #expect(round.next.title.count == 200 && round.hint == incomplete)
        round.next.assignee = "a2"
        #expect(round.canConfirm)
        // Return does not make a second line in a title.
        round.next.title = "Review\nthe fix\n"
        #expect(round.next.title == "Review the fix ")
        round.confirm()
        try await wait { page.sheet == nil }
        let body = last(laptop).body
        #expect(body.contains(#""correction":{"assignee_id":"a1","client_key":"\#(round.correction.key)","definition_of_done":"A test proves it","title":"Fix the check"}"#))
        #expect(body.contains(#""next_review":{"assignee_id":"a2","client_key":"\#(round.next.key)","definition_of_done":"A verdict","title":"Review the fix"}"#))
        #expect(round.correction.key != round.next.key && body.contains(#""outcome":"changes_requested""#) && !body.contains(#""loop_key":"loop-1""#))
    }

    @Test func aWorkflowThatChangedIsSaidOneTime() async throws {
        let laptop = try await Laptop()
        let (_, page, round) = try await recording(laptop)
        laptop.set(paused: false)
        await round.check()
        #expect(round.checkError == "The workflow changed. Refresh before confirming the review outcome." && !round.checked)
        await round.check()
        #expect(round.checkError == nil && round.checked)
        laptop.allowed = []
        await round.check()
        #expect(round.checkError == "Only this workflow’s owner can make this change.")
        // Files that are gone from the newest answer are not sent.
        round.chooseReview("t1")
        round.chooseReviewed("t1")
        await round.reviewed?.readEvidence()
        round.evidenceId = "e1"
        laptop.evidence = files("e2")
        await round.reviewed?.readEvidence()
        #expect(round.fieldsHint == "Choose the review task, the task it reviewed and its current saved evidence." && page.sheet != nil)
    }
}

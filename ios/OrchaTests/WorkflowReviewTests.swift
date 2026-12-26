import Foundation
import Testing
@testable import Orcha

/// What needs the person's input, and the words and bytes of a review (the same as on Android).
@Suite struct WorkflowReviewRulesTests {
    private func workflow(_ tasks: String) throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","semantics_version":2,"tasks":[\#(tasks)]}"#.utf8))
    }

    private func task(_ id: String, _ status: String, by agent: String? = nil, started: String? = nil, completed: String? = nil,
                      plan: Bool = false) -> TaskDto {
        var task = TaskDto(id: id, title: id)
        task.status = status
        task.assignees = agent.map { [$0] } ?? []
        task.startedAt = started
        task.completedAt = completed
        if plan { task.planMessage = try? JSONDecoder().decode(TaskMessageDto.self, from: Data(#"{"body":"1. Build it"}"#.utf8)) }
        return task
    }

    @Test func finishedWorkComesBeforePlansAndSaysWhoAndHowLongAgo() throws {
        let w = try workflow("""
        {"id":"plan","title":"Plan the page","status":"in_progress","autonomy":"off"},
        {"id":"done","title":"Take the photos","status":"needs_verification"},
        {"id":"gone","title":"Old","status":"needs_verification","withdrawn_at":"2026-12-24T10:00:00Z"},
        {"id":"alone","title":"Goes on alone","status":"in_progress","autonomy":"on"},
        {"id":"unknown","title":"Not on the phone","status":"needs_verification"},
        {"id":"busy","title":"Works","status":"in_progress","autonomy":"off"}
        """)
        let tasks = [task("plan", "in_progress", by: "Rosa", started: "2026-12-24T11:00:00Z", plan: true),
                     task("done", "needs_verification", by: "Milo", started: "2026-12-24T09:00:00Z", completed: "2026-12-24T11:48:00Z"),
                     task("alone", "in_progress", by: "Rosa", plan: true), task("busy", "in_progress", by: "Rosa")]
        let items = WorkflowUx.inputItems(w, tasks: tasks, now: try #require(MobileUx.parseInstant("2026-12-24T12:00:00Z")))
        #expect(items.map(\.taskId) == ["done", "unknown", "plan"])
        #expect(items.map(\.from) == ["from Milo · 12m", "", "from Rosa · 1h"])
        #expect(items.map(\.kind.label) == ["Finished work", "Finished work", "Plan approval"])
        #expect(WorkflowUx.inputTitle(1) == "1 needs your input" && WorkflowUx.inputTitle(2) == "2 need your input")
    }

    @Test func aStepHasItsOutcomesWithWhereTheyLead() throws {
        let w = try workflow("""
        {"id":"check","title":"Check","outcomes":[{"name":"Approved"},{"name":"Changes needed"}],"reported_outcome":{"outcome":"Approved"},
         "routes":[{"outcome":"changes needed","destination":"return","destination_task":"build"}]},{"id":"build","title":"Build"}
        """)
        func title(_ id: String?) -> String? { w.tasks.first { $0.id == id }?.title }
        #expect(WorkflowUx.outcomeSentence("Changes needed", of: w.tasks[0], titleOf: title) == "Changes needed ↺ Build (round)")
        #expect(WorkflowUx.outcomeSentence("Approved", of: w.tasks[0], titleOf: title) == "Approved")
        #expect(w.tasks.map(\.reportedOutcome?.outcome) == ["Approved", nil])
        let preview = try JSONDecoder().decode(WorkflowRoutingPreviewDto.self, from: Data("""
        {"outcome":"Changes needed","message":"Back to Build.","repeats":["build","check"],"stale":["build","gone"],"rounds_remaining":0,"blocked_by":"limit"}
        """.utf8))
        let lines = WorkflowUx.previewLines(preview, titleOf: title)
        #expect(lines.map(\.text) == ["Repeats: Build, Check", "Becomes stale: Build. A late result cannot satisfy the new round.",
                                      "Rounds remaining: 0", "The round limit blocks another round; the owner decides."])
        #expect(lines.map(\.warn) == [false, true, false, true])
    }

    @Test func thePersonCanReviewWhatTheServerAllows() throws {
        func step(_ list: String, outcomes: String = #"{"name":"Approved"}"#) throws -> WorkflowDto {
            try workflow(#"{"id":"t","outcomes":[\#(outcomes)],"available_actions":[\#(list)]}"#)
        }
        func reviews(_ w: WorkflowDto) -> Bool { WorkflowUx.canReviewResult(w.tasks[0]) }
        func reports(_ w: WorkflowDto) -> Bool { WorkflowUx.canReport(w, w.tasks[0]) }
        let none = try step(#"{"action":"accept","enabled":false},{"action":"stop","enabled":true}"#)
        #expect(!reviews(none) && !reports(none))
        let accept = try step(#"{"action":"accept","enabled":true},{"action":"reject","enabled":false}"#)
        #expect(reviews(accept) && !reports(accept))
        // The server has no action for a report in its list: `reject` says the same.
        var reject = try step(#"{"action":"reject","enabled":true}"#)
        #expect(reviews(reject) && reports(reject))
        let named = try step(#"{"action":"report_outcome","enabled":true}"#)
        #expect(reviews(named) && reports(named))
        let plain = try step(#"{"action":"reject","enabled":true}"#, outcomes: "")
        #expect(reviews(plain) && !reports(plain))
        // The server refuses an outcome in a workflow of the older version.
        reject.semanticsVersion = 1
        #expect(reviews(reject) && !reports(reject))
    }

    @Test func eachChangeHasItsRouteAndItsFields() throws {
        let set = try JSONDecoder().decode(WorkflowEvidencePageDto.EvidenceSet.self, from: Data("""
        {"evidence_set_id":"e1","state":"saved","items":[{"item_id":"i1","deliverable_id":"d1","deliverable_version":2,"sha256":"ab"}]}
        """.utf8))
        func text(_ write: WorkflowWrite) -> String { String(decoding: write.body, as: UTF8.self) }
        let accept = WorkflowWrite.accept("t1", evidence: set, work: 3, revision: 12, key: "k", reason: " ")
        #expect(accept.path == "/api/tasks/t1/accept" && accept.operation == "accept")
        #expect(text(accept) == #"{"evidence":{"evidence_set_id":"e1","items":[{"deliverable_id":"d1","deliverable_version":2,"item_id":"i1","sha256":"ab"}]},"#
            + #""expected_revision":12,"expected_work_revision":3,"idempotency_key":"k"}"#)
        let reject = WorkflowWrite.reject("t1", work: 3, revision: 12, key: "k", reason: "Too dark")
        #expect(reject.path == "/api/tasks/t1/reject" && reject.operation == "reject")
        #expect(text(reject) == #"{"expected_revision":12,"expected_work_revision":3,"idempotency_key":"k","reason":"Too dark"}"#)
        let report = WorkflowWrite.outcome("t1", "Changes needed", findings: [" Two prices ", "", " \n"], note: "See the card", work: 3, revision: 12, key: "k")
        #expect(report.path == "/api/tasks/t1/outcome" && report.operation == "report_outcome")
        #expect(text(report) == #"{"expected_revision":12,"expected_work_revision":3,"findings":[{"text":"Two prices"}],"idempotency_key":"k","#
            + #""note":"See the card","outcome":"Changes needed"}"#)
        let human = try JSONDecoder().decode(WorkflowTaskDto.Reported.self, from: Data(#"{"outcome":"Approved","reporter_kind":"human"}"#.utf8))
        #expect(WorkflowUx.reportedLine(human, canChange: false) == "A person reported “Approved”.")
        #expect(!text(.outcome("t1", "Approved", findings: [""], note: "", work: 3, revision: 12, key: "k")).contains("findings"))
    }
}

/// The review sheet against a real HTTP answer.
extension WorkflowSaveTests {
    private static let review = #"{"action":"accept","enabled":true},{"action":"reject","enabled":true}"#
    private static let steps = #","outcomes":[{"name":"Approved"},{"name":"Changes needed"}]"#

    private func evidence(_ state: String, _ id: String = "e1", current: String? = nil) -> String {
        """
        {"current_evidence_set_id":"\(current ?? id)","sets":[{"evidence_set_id":"\(id)","state":"\(state)","work_revision":3,"result_revision":1,
         "items":[{"item_id":"i-\(id)","deliverable_id":"d1","deliverable_version":2,"sha256":"ab"}]}]}
        """
    }

    /// The open review of t1, over the page.
    private func review(_ laptop: Laptop, _ actions: String = review, _ more: String = "") async throws -> (WorkflowsModel, WorkflowPageModel, WorkflowResultReviewModel) {
        laptop.task = #""status":"needs_verification","work_revision":3,"definition_of_done":"It builds","available_actions":[\#(actions)]\#(more)"#
        let (flows, page) = await open(laptop)
        page.review("t1")
        guard case let .action(sheet)? = page.sheet, let sheet = sheet as? WorkflowResultReviewModel else { throw CancellationError() }
        await sheet.reader.readEvidence()
        return (flows, page, sheet)
    }

    private func body(_ laptop: Laptop) -> String { laptop.calls("POST").last?.body ?? "" }

    @Test func anAcceptanceNeedsTheCheckAndTheTickAndNamesTheExactFiles() async throws {
        let laptop = try await Laptop()
        laptop.evidence = evidence("saved")
        let (flows, page, sheet) = try await review(laptop)
        #expect(sheet.title == "Review result: Build" && !sheet.titleInBar && sheet.confirmLabel == "Accept result" && sheet.checkLabel == "Review decision")
        #expect(sheet.hint == "Run the check first." && sheet.evidenceWarning == nil && !sheet.danger)
        await sheet.check()
        #expect(sheet.hint == "Tick “Use current saved evidence” to accept." && sheet.checkedNote == nil)
        sheet.toggleEvidence()
        #expect(sheet.canConfirm)
        sheet.toggleEvidence()
        #expect(!sheet.canConfirm)
        sheet.toggleEvidence()
        sheet.reason = "Good photos"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.saves.notice?.text == "Result accepted" && laptop.calls("POST").last?.path == "/api/tasks/t1/accept")
        #expect(body(laptop).contains(#""evidence":{"evidence_set_id":"e1","items":[{"deliverable_id":"d1","deliverable_version":2,"item_id":"i-e1","sha256":"ab"}]}"#))
        #expect(body(laptop).contains(#""expected_work_revision":3"#) && body(laptop).contains(#""reason":"Good photos""#))
    }

    @Test func aTickIsForOneSetOfEvidence() async throws {
        let laptop = try await Laptop()
        laptop.evidence = evidence("saved")
        let (_, _, sheet) = try await review(laptop)
        sheet.toggleEvidence()
        await sheet.check()
        #expect(sheet.canConfirm)
        // The agent saved another result: the person has not seen it.
        laptop.evidence = evidence("saved", "e2")
        await sheet.check()
        #expect(!sheet.usesEvidence && sheet.saved?.id == "e2" && sheet.hint == "Tick “Use current saved evidence” to accept.")
        sheet.toggleEvidence()
        #expect(sheet.canConfirm)
    }

    @Test func workWithoutSavedEvidenceCannotBeAccepted() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await review(laptop)
        #expect(sheet.evidenceWarning == "No saved evidence for the current result yet.")
        for (state, warning) in [("pending", "Evidence is still saving. Wait before accepting."),
                                 ("missing", "The current result's evidence is missing. Replace it before accepting.")] {
            laptop.evidence = evidence(state)
            await sheet.check()
            sheet.toggleEvidence()
            #expect(sheet.evidenceWarning == warning && sheet.hint == "Wait for evidence to finish saving before accepting.")
        }
        // An earlier set does not count, also when it is saved.
        laptop.evidence = evidence("saved", "e1", current: "e2")
        await sheet.check()
        #expect(sheet.saved == nil && sheet.current == nil && !sheet.canConfirm)
        // The next check reads the evidence that is saved now.
        laptop.evidence = evidence("saved")
        await sheet.check()
        sheet.toggleEvidence()
        #expect(sheet.evidenceWarning == nil && sheet.canConfirm)
    }

    @Test func theServersReasonShowsWhenThePersonMayNotAccept() async throws {
        let laptop = try await Laptop()
        laptop.evidence = evidence("saved")
        let (_, _, sheet) = try await review(laptop, #"{"action":"accept","enabled":false,"reason":"completion_not_authorized"},{"action":"reject","enabled":false,"reason":"human_reviewer_required"}"#)
        sheet.toggleEvidence()
        await sheet.check()
        #expect(sheet.hint == "You do not have permission to accept this task result.")
        sheet.choose(.reject)
        sheet.reason = "Too dark"
        #expect(sheet.hint == "A current human reviewer is required." && !sheet.canConfirm)
    }

    @Test func aRequestForChangesNeedsANoteAndASecondYes() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await review(laptop)
        #expect(sheet.reasonLabel == "Note (optional)")
        sheet.choose(.reject)
        await sheet.check()
        #expect(sheet.danger && sheet.confirmLabel == "Request changes" && sheet.reasonLabel == "What needs to change")
        #expect(sheet.hint == "Write what needs to change.")
        sheet.reason = "Two photos are too dark"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.saves.notice?.text == "Changes requested" && laptop.calls("POST").last?.path == "/api/tasks/t1/reject")
        #expect(body(laptop).contains(#""reason":"Two photos are too dark""#) && !body(laptop).contains("evidence"))
    }

    @Test func anOutcomeIsPreviewedThenReportedWithItsFindings() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await review(laptop, Self.review, Self.steps)
        #expect(sheet.decision == .outcome && sheet.confirmLabel == "Report outcome")
        await sheet.check()
        #expect(sheet.hint == "Choose an outcome." && laptop.calls("POST").isEmpty)
        sheet.choose(.outcome, outcome: "Changes needed")
        #expect(sheet.hint == "Review the decision first." && sheet.confirmLabel == "Report Changes needed")
        await sheet.check()
        #expect(sheet.preview?.message == "Leads on from Changes needed." && sheet.canConfirm)
        #expect(body(laptop) == #"{"expected_work_revision":3,"outcome":"Changes needed"}"# || body(laptop) == #"{"outcome":"Changes needed","expected_work_revision":3}"#)
        // Another choice needs another preview.
        sheet.choose(.outcome, outcome: "Approved")
        #expect(sheet.preview == nil && !sheet.canConfirm)
        sheet.choose(.outcome, outcome: "Changes needed")
        await sheet.check()
        for text in ["Two prices are missing", "Remove me", ""] {
            sheet.addFinding()
            sheet.findings[sheet.findings.count - 1].text = text
        }
        sheet.findings.remove(at: 1)
        #expect(Set(sheet.findings.map(\.id)).count == 2)
        sheet.findings[1].text = String(repeating: "a", count: 4100)
        #expect(sheet.findings[1].text.count == 4000)
        sheet.findings[1].text = " "
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.saves.notice?.text == "Outcome reported" && laptop.calls("POST").last?.path == "/api/tasks/t1/outcome")
        #expect(body(laptop).contains(#""findings":[{"text":"Two prices are missing"}]"#) && body(laptop).contains(#""outcome":"Changes needed""#))
    }

    @Test func aPreviewThatComesLateIsNotForTheNextChoice() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps)
        sheet.choose(.outcome, outcome: "Changes needed")
        laptop.hold("POST /api/tasks/t1/outcome/preview")
        let check = Task { await sheet.check() }
        try await wait { laptop.calls("POST").count == 1 }
        sheet.choose(.outcome, outcome: "Approved")
        laptop.open("POST /api/tasks/t1/outcome/preview")
        await check.value
        #expect(sheet.preview == nil && sheet.hint == "Review the decision first.")
    }

    @Test func aStepThatReportedItsOutcomeStartsOnAccept() async throws {
        let laptop = try await Laptop()
        let (_, _, reported) = try await review(laptop, Self.review, Self.steps + #","reported_outcome":{"outcome":"Approved"}"#)
        #expect(reported.decision == .accept && reported.canReport)
        #expect(reported.findings.isEmpty)
        let other = try await Laptop()
        let (_, _, sheet) = try await review(other, #"{"action":"accept","enabled":true}"#, Self.steps)
        #expect(sheet.decision == .accept && !sheet.canReport && sheet.showsOutcomes)
    }

    private static let report = #","reported_outcome":{"outcome":"Changes needed","findings":[{"id":"F1","text":"Two prices are missing"},{"text":"No allergens"}],"note":"See the card","reporter_kind":"ai"}"#

    @Test func aNewReportKeepsTheFindingsAndTheNoteOfTheStep() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await review(laptop, Self.review, Self.steps + Self.report)
        let reported = try #require(sheet.task.reportedOutcome)
        #expect(WorkflowUx.reportedLine(reported, canChange: true) == "The step reported “Changes needed”. Change it here if the result says otherwise.")
        #expect(sheet.findings.map(\.text) == ["Two prices are missing", "No allergens"] && Set(sheet.findings.map(\.id)).count == 2)
        // The findings of the step are no text of the person, and an empty one is not either.
        sheet.addFinding()
        #expect(!sheet.isDirty)
        sheet.findings.removeLast()
        sheet.choose(.outcome, outcome: "Approved")
        sheet.findings.remove(at: 0)
        #expect(sheet.isDirty)
        await sheet.check()
        // The check does not bring back what the person took out.
        #expect(sheet.findings.map(\.text) == ["No allergens"])
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(body(laptop).contains(#""findings":[{"text":"No allergens"}]"#) && body(laptop).contains(#""note":"See the card""#))
    }

    @Test func theNoteOfThePersonIsInTheNewReport() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await review(laptop, Self.review, Self.steps + Self.report)
        sheet.choose(.outcome, outcome: "Approved")
        await sheet.check()
        sheet.reason = "The prices are on the page"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(body(laptop).contains(#""note":"The prices are on the page""#) && !body(laptop).contains("See the card"))
    }

    @Test func aNewerReportReplacesTheFindingsThatThePersonDidNotChange() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps)
        #expect(sheet.findings.isEmpty)
        laptop.task += Self.report
        await sheet.check()
        #expect(!sheet.isDirty)
        #expect(sheet.findings.map(\.text) == ["Two prices are missing", "No allergens"])
        sheet.findings[1].text = "No allergens for the soup"
        laptop.task = laptop.task.replacingOccurrences(of: "Two prices", with: "Three prices")
        await sheet.check()
        #expect(sheet.task.reportedOutcome?.findings.first?.text == "Three prices are missing")
        #expect(sheet.findings.map(\.text) == ["Two prices are missing", "No allergens for the soup"])
    }

    @Test func aWorkflowOfTheOlderVersionHasNoOutcomes() async throws {
        let laptop = try await Laptop()
        laptop.version = 1
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps)
        #expect(sheet.decision == .accept && !sheet.showsOutcomes && !sheet.canReport)
    }

    @Test func anOutcomeWhoseNextStepIsAppliedIsNotOfferedAgain() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await review(laptop, Self.review, Self.steps)
        sheet.choose(.outcome, outcome: "Approved")
        await sheet.check()
        let reads = laptop.calls("GET").filter { $0.path == "/api/workflows/w1" }.count
        laptop.reply = .routeApplied
        sheet.confirm()
        try await wait { flows.saves.operation == .refused("This result's next step was already applied.") }
        #expect(page.sheet != nil && sheet.decision == .accept && !sheet.showsOutcomes && !sheet.canReport && sheet.preview == nil)
        try await wait { laptop.calls("GET").filter { $0.path == "/api/workflows/w1" }.count > reads }
        // Another result of the step can have its own outcome.
        laptop.task = laptop.task.replacingOccurrences(of: #""work_revision":3"#, with: #""work_revision":4"#)
        await page.refresh()
        #expect(sheet.canReport)
        // Any other refusal leaves the choice as it is.
        sheet.choose(.outcome, outcome: "Approved")
        laptop.reply = .normal
        await sheet.check()
        laptop.reply = .refuse
        sheet.confirm()
        try await wait { flows.saves.operation == .refused("The workflow changed.") }
        #expect(sheet.decision == .outcome && sheet.showsOutcomes)
    }

    /// Without an outcome the next step does not start, so the web asks first (row 427).
    @Test func aResultIsNotAcceptedBeforeItsStepHasAnOutcome() async throws {
        let laptop = try await Laptop()
        laptop.evidence = evidence("saved")
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps)
        let choose = "Choose this step’s outcome before accepting. Its rule decides what happens next."
        sheet.choose(.accept)
        await sheet.check()
        #expect(sheet.hint == choose)
        sheet.toggleEvidence()
        #expect(sheet.hint == choose && !sheet.canConfirm)
        // Work can still go back, and an outcome can be reported.
        sheet.choose(.reject)
        sheet.reason = "Too dark"
        #expect(sheet.canConfirm)
        // The step reported its outcome: its result can be accepted.
        laptop.task += #","reported_outcome":{"outcome":"Approved","reporter_kind":"ai"}"#
        sheet.choose(.accept)
        await sheet.check()
        #expect(sheet.canConfirm)
    }

    /// After a review loop the server starts the next step at once, and the result still waits for the person.
    @Test func anAppliedOutcomeIsSaidButNotOffered() async throws {
        let laptop = try await Laptop()
        let applied = #","reported_outcome":{"outcome":"Approved","reporter_kind":"ai","applied":true}"#
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps + applied)
        #expect(sheet.decision == .accept && sheet.showsOutcomes && !sheet.canReport)
        let reported = try #require(sheet.task.reportedOutcome)
        #expect(WorkflowUx.reportedLine(reported, canChange: sheet.canReport) == "The step reported “Approved”.")
        // Not applied yet: the person can report another one.
        laptop.task = laptop.task.replacingOccurrences(of: #""applied":true"#, with: #""applied":false"#)
        await sheet.check()
        #expect(sheet.canReport)
        // The next step starts while the person chooses: the sheet says why the choice is gone.
        sheet.choose(.outcome, outcome: "Changes needed")
        laptop.task = laptop.task.replacingOccurrences(of: #""applied":false"#, with: #""applied":true"#)
        await sheet.check()
        #expect(sheet.hint == "This result's next step was already applied." && !sheet.canReport && !sheet.canConfirm)
    }

    @Test func theSheetSaysWhyTheOutcomesAreGone() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await review(laptop, Self.review, Self.steps)
        let open = laptop.task
        // Another person decided before this one chose an outcome, or after it.
        for chosen in [nil, "Approved"] as [String?] {
            laptop.task = open
            await sheet.check()
            sheet.choose(.outcome, outcome: chosen)
            laptop.task = open.replacingOccurrences(of: "needs_verification", with: "completed")
                .replacingOccurrences(of: #""enabled":true"#, with: #""enabled":false,"reason":"not_awaiting_review""#)
            await sheet.check()
            #expect(sheet.hint == "This task is not awaiting acceptance." && !sheet.canReport && !sheet.canConfirm)
        }
        // The step has no outcomes any more.
        laptop.task = open.replacingOccurrences(of: Self.steps, with: "")
        await sheet.check()
        #expect(sheet.hint == "Choose a decision." && !sheet.canConfirm)
    }

    @Test func aChangeIsForTheWorkOfItsCheck() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await review(laptop)
        sheet.choose(.reject)
        sheet.reason = "Too dark"
        await sheet.check()
        // The agent finished newer work in the meantime: the server must see that the person saw the old one.
        laptop.task = laptop.task.replacingOccurrences(of: #""work_revision":3"#, with: #""work_revision":4"#)
        await page.refresh()
        #expect(sheet.task.workRevision == 4)
        laptop.reply = .outdatedTask
        sheet.confirm()
        try await wait { flows.saves.operation == .refused("The task changed. Refresh and try again.") }
        #expect(body(laptop).contains(#""expected_work_revision":3"#) && sheet.hint == "Run the check first.")
    }

    @Test func aReviewFromTheTaskSheetGoesBackToIt() async throws {
        let laptop = try await Laptop()
        laptop.evidence = evidence("saved")
        let (_, page, _) = try await review(laptop)
        page.sheet = nil
        page.openTask = "t1"
        let sheet = WorkflowResultReviewModel(try #require(page.detail?.tasks.first), page: page)
        page.taskAction = sheet
        await sheet.check()
        sheet.toggleEvidence()
        sheet.confirm()
        try await wait { page.taskAction == nil }
        #expect(page.showsTask && page.sheet == nil)
    }

    @Test func theReviewClosesWhenTheTaskLeavesTheWorkflow() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await review(laptop)
        page.show(try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","revision":20,"tasks":[{"id":"t2"}]}"#.utf8)))
        #expect(page.sheet == nil)
        // A sheet that is about the workflow stays, and a sheet closes only itself.
        page.choose(.pause)
        page.show(try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","revision":21,"tasks":[]}"#.utf8)))
        sheet.close()
        #expect(page.sheet != nil)
        page.review("t1")
        guard case let .action(open)? = page.sheet else { Issue.record("no sheet"); return }
        #expect(open is WorkflowMenuActionModel)
    }

    @Test func verifyOpensTheReviewOnThePageOfTheWorkflow() async throws {
        let laptop = try await Laptop()
        laptop.listed = false
        let (flows, _) = await open(laptop)
        func opened(_ task: String) async -> WorkflowPageModel {
            let page = WorkflowPageModel(WorkflowPlace(id: "w1", task: task, reviews: true), api: OrchaApiClient(), flows: flows)
            #expect(page.sheet == nil && page.openTask == nil)
            await page.open(in: project(laptop.server.base))
            return page
        }
        let page = await opened("t1")
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        #expect(sheet.taskId == "t1" && !page.showsTask)
        // Only one time: the next read does not open it again.
        page.sheet = nil
        await page.refresh()
        #expect(page.sheet == nil)
        #expect(await opened("gone").sheet == nil)
    }
}

/// Verify in a list, and the answer to a plan, in the whole app.
@MainActor @Suite struct WorkflowVerifyTests {
    private func model(_ laptop: Laptop, human: String? = "h1") async -> AppModel {
        let defaults = UserDefaults(suiteName: "workflow-verify-\(UUID().uuidString)")!
        let model = AppModel(store: ContainerStore(defaults: defaults))
        model.selectedContainer = WorkflowSaveTests().project(laptop.server.base, human: human)
        await model.workflows.bind(model.selectedContainer)
        return model
    }

    @Test func onlyATaskOfAWorkflowGoesToItsWorkflow() async throws {
        let laptop = try await Laptop()
        let model = await model(laptop)
        #expect(!model.reviewInWorkflow(TaskDto(id: "lone", title: "Alone")) && model.workflowsPath.isEmpty)
        #expect(model.reviewInWorkflow(TaskDto(id: "t1", title: "Build")))
        guard case let .workflow(place)? = model.workflowsPath.last else { Issue.record("no page"); return }
        #expect(place.id == "w1" && place.task == "t1" && place.reviews && model.selectedTab == .workflows)
    }

    @Test func aPlanSheetSaysWhyItsAnswerWasNotSaved() async throws {
        let laptop = try await Laptop()
        let model = await model(laptop)
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: model.api, flows: model.workflows)
        await page.open(in: model.selectedContainer)
        let plan = TaskDto(id: "t1", title: "Build")
        laptop.reply = .refuse
        for page in [nil, page] {
            let answer = PlanAnswerModel()
            #expect(await !answer.send(plan, approve: true, reason: nil, on: page, in: model))
            #expect(answer.error?.isEmpty == false && !answer.sending && model.error == nil && model.workflows.saves.operation == nil)
        }
        laptop.reply = .normal
        #expect(await PlanAnswerModel().send(plan, approve: true, reason: nil, on: nil, in: model))
    }

    @Test func theScreenUnderAClosedPlanSheetSaysWhyItsAnswerWasNotSaved() async throws {
        let laptop = try await Laptop()
        let model = await model(laptop)
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: model.api, flows: model.workflows)
        await page.open(in: model.selectedContainer)
        let plan = TaskDto(id: "t1", title: "Build"), answer = PlanAnswerModel()
        answer.closed = true
        laptop.reply = .refuse
        // Home and the page of the task show the error of the app, the list of tasks has its own line.
        #expect(await !answer.send(plan, approve: true, reason: nil, on: nil, in: model))
        let reason = try #require(answer.error)
        #expect(model.error == reason && model.workflows.saves.operation == nil)
        var said: String?
        #expect(await !answer.send(plan, approve: true, reason: nil, on: nil, in: model, late: { said = $0 }))
        #expect(said == reason && model.error == nil)
        #expect(await !answer.send(plan, approve: true, reason: nil, on: page, in: model))
        #expect(model.workflows.saves.operation == .refused(reason) && model.error == nil)
        // Nothing to say after an answer that was saved.
        model.workflows.saves.dismiss()
        laptop.reply = .normal
        #expect(await answer.send(plan, approve: true, reason: nil, on: page, in: model) && model.workflows.saves.operation == nil)
    }

    @Test func theAnswerToAPlanIsSaidOnThePageOfTheWorkflow() async throws {
        let laptop = try await Laptop()
        let model = await model(laptop)
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: model.api, flows: model.workflows)
        await page.open(in: model.selectedContainer)
        let reads = laptop.calls("GET").filter { $0.path == "/api/workflows/w1" }.count
        #expect(await model.decidePlan(TaskDto(id: "t1", title: "Build"), approve: false, reason: "Add a test", on: page) == nil)
        #expect(model.workflows.saves.notice?.text == "Plan sent back" && model.toast == nil)
        let post = try #require(laptop.calls("POST").last)
        #expect(post.path == "/api/decisions" && post.body.contains("Add a test"))
        for _ in 0..<300 where laptop.calls("GET").filter({ $0.path == "/api/workflows/w1" }).count == reads { try await Task.sleep(for: .milliseconds(10)) }
        #expect(laptop.calls("GET").filter { $0.path == "/api/workflows/w1" }.count > reads)
        laptop.reply = .refuse
        #expect(await model.decidePlan(TaskDto(id: "t1", title: "Build"), approve: true, reason: nil, on: page) != nil)
        model.selectedContainer = WorkflowSaveTests().project(laptop.server.base, human: nil)
        #expect(await model.decidePlan(TaskDto(id: "t1", title: "Build"), approve: true, reason: nil, on: page)
            == "Choose a current human member of this project to change workflows.")
    }
}

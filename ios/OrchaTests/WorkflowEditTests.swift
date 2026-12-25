import Foundation
import Testing
@testable import Orcha

/// The sheets that change a workflow and its tasks (iPhone parity rows 376 to 384 and 387).
@Suite struct WorkflowEditRulesTests {
    private func workflow(_ json: String) throws -> WorkflowDto { try JSONDecoder().decode(WorkflowDto.self, from: Data(json.utf8)) }
    private func text(_ write: WorkflowWrite) -> String { String(decoding: write.body, as: UTF8.self) }

    @Test func eachChangeHasItsRouteItsMethodAndItsFields() {
        let settings = WorkflowWrite.settings("w1", .init(title: "New", task_limit: 9), revision: 4, key: "k", reason: " Why ")
        #expect(settings.path == "/api/workflows/w1" && settings.method == "PATCH" && settings.operation == "patch")
        #expect(text(settings) == #"{"expected_revision":4,"idempotency_key":"k","reason":"Why","task_limit":9,"title":"New"}"#)
        let objective = WorkflowWrite.objective("w1", "o1", title: " A ", criteria: " B ", revision: 4, key: "k", reason: "Why")
        #expect(objective.path == "/api/workflows/w1/objectives/o1" && objective.method == "PATCH" && objective.operation == "edit_objective")
        #expect(text(objective) == #"{"criteria":"B","expected_revision":4,"idempotency_key":"k","reason":"Why","title":"A"}"#)
        let transfer = WorkflowWrite.transfer("w1", to: "h2", revision: 4, key: "k", reason: " ")
        #expect(transfer.path == "/api/workflows/w1/transfer-owner" && transfer.method == "POST" && transfer.operation == "transfer_owner")
        #expect(text(transfer) == #"{"expected_revision":4,"idempotency_key":"k","new_owner_id":"h2"}"#)
        let move = WorkflowWrite.move("w1", tasks: ["t1"], to: nil, revision: 4, key: "k", reason: "Why")
        #expect(move.path == "/api/workflows/w1/move" && text(move) == #"{"expected_revision":4,"idempotency_key":"k","reason":"Why","task_ids":["t1"]}"#)
        let depends = WorkflowWrite.prerequisites("t1", ["t2"], work: 3, revision: 4, key: "k")
        #expect(depends.path == "/api/tasks/t1/dependencies" && depends.method == "PUT")
        #expect(text(depends) == #"{"depends_on":["t2"],"expected_revision":4,"expected_work_revision":3,"idempotency_key":"k"}"#)
        let withdraw = WorkflowWrite.withdraw("t1", work: 3, revision: 4, key: "k", reason: "Why")
        #expect(withdraw.path == "/api/tasks/t1/withdraw-from-scope" && withdraw.operation == "withdraw")
        #expect(text(withdraw) == #"{"expected_revision":4,"expected_work_revision":3,"idempotency_key":"k","reason":"Why"}"#)
        let outside = WorkflowWrite.outsideResult("t1", result: " Done ", evidence: "Link", producedBy: "Ann", work: 3, revision: 4, key: "k")
        #expect(outside.path == "/api/tasks/t1/external-result" && outside.operation == "external_result")
        #expect(text(outside) == #"{"evidence":{"evidence_sets":[],"narrative":"Result:\nDone\n\nEvidence:\nLink","task_revisions":{}},"#
            + #""expected_revision":4,"expected_work_revision":3,"idempotency_key":"k","produced_by":"Ann"}"#)
        let back = WorkflowWrite.withdrawOutsideResult("t1", "e1", work: 3, revision: 4, key: "k", reason: "Why")
        #expect(back.path == "/api/tasks/t1/external-result/e1/withdraw" && back.operation == "withdraw_evidence")
        let evidence = WorkflowWrite.evidence("w1", task: "t1", "Link", work: 3, revision: 4, key: "k")
        #expect(evidence.path == "/api/workflows/w1/tasks/t1/evidence" && evidence.operation == "add_evidence" && !text(evidence).contains("produced_by"))
        let add = WorkflowWrite.add("w1", [.init(client_key: "n1", title: "A", definition_of_done: "", assignee_id: nil, description: "", priority: 100, depends_on: ["t1"])], revision: 4, key: "k")
        #expect(add.path == "/api/workflows/w1/tasks" && add.operation == "add_tasks")
        #expect(text(add).contains(#""tasks":[{"client_key":"n1","definition_of_done":"","depends_on":["t1"],"description":"","priority":100,"title":"A"}]"#))
        let join = WorkflowWrite.importTasks("w1", ["t9"], digest: "d", accepted: ["t9": ("abc", "Good")], release: [], revision: 4, key: "k")
        #expect(join.path == "/api/workflows/w1/import" && join.operation == "import")
        #expect(text(join) == #"{"acceptances":{"t9":{"evidence":{"evidence_sets":[],"narrative":"Good","task_revisions":{}},"reviewed_result_digest":"abc"}},"#
            + #""expected_revision":4,"idempotency_key":"k","preview_digest":"d","task_ids":["t9"]}"#)
    }

    @Test func theSettingsSayWhatIsWrong() throws {
        let two = try workflow(#"{"id":"w","semantics_version":2,"launch_enabled":true,"status":"active","execution_mode":"serial"}"#)
        let one = try workflow(#"{"id":"w","semantics_version":1}"#)
        func problem(_ w: WorkflowDto, title: String = "T", reason: String = "R", limits: [String] = ["1", "2"], turns: String = "40") -> String? {
            WorkflowUx.settingsProblem(w, title: title, goal: "G", reason: reason, limits: limits, turns: turns)
        }
        #expect(problem(two) == nil)
        #expect(problem(two, title: " ") == "Give the workflow a name, goal and reason for the change.")
        #expect(problem(two, reason: "") == "Give the workflow a name, goal and reason for the change.")
        #expect(problem(two, limits: ["0", "2"]) == "Enter positive whole-number limits.")
        #expect(problem(two, turns: "") == "Enter positive whole-number limits." && problem(one, turns: "") == nil)
        #expect(problem(two, turns: "1001") == "The agent-turn allowance can be at most 1000.")
        #expect(WorkflowUx.modeReason(two, mode: "parallel") != nil && WorkflowUx.modeReason(two, mode: "serial") == nil)
        #expect(WorkflowUx.modeReason(one, mode: "parallel") == nil)
    }

    @Test func aPrerequisiteCannotMakeALoop() throws {
        let w = try workflow(#"{"id":"w","tasks":[{"id":"a"},{"id":"b","depends_on":["a"]},{"id":"c","depends_on":["b"]},{"id":"d"},{"id":"e"},{"id":"f"},{"id":"g","withdrawn_at":"2026-01-01"}]}"#)
        func reason(_ task: String, _ other: String, _ chosen: [String] = []) -> String? {
            WorkflowUx.prerequisiteReason(w.tasks.first { $0.id == task }!, w.tasks.first { $0.id == other }!, all: w.tasks, chosen: chosen)
        }
        #expect(reason("a", "c") == "This would create a cycle." && reason("a", "b") == "This would create a cycle.")
        #expect(reason("a", "d") == nil && reason("c", "a", ["b"]) == nil)
        #expect(reason("a", "g") == "Withdrawn tasks cannot be prerequisites.")
        #expect(reason("a", "d", ["e", "f", "x"]) == "At most 3 prerequisites.")
        #expect(reason("a", "d", ["d", "e", "f"]) == nil)
    }

    @Test func newTasksAreCheckedTogether() {
        var a = WorkflowUx.NewTaskDraft(id: "n1", title: "A"), b = WorkflowUx.NewTaskDraft(id: "n2", title: "B")
        #expect(WorkflowUx.newTasksProblem([], existing: []) == "Add at least one task summary.")
        #expect(WorkflowUx.newTasksProblem([a, .init(id: "n3")], existing: []) == "Name task 2.")
        a.dependsOn = ["n2"]
        #expect(WorkflowUx.newTaskReason([a, b], b, "n1") == "Would create a cycle" && WorkflowUx.newTaskReason([a, b], b, "t1") == nil)
        #expect(WorkflowUx.newTasksProblem([a, b], existing: []) == nil)
        b.dependsOn = ["n1"]
        #expect(WorkflowUx.newTasksProblem([a, b], existing: []) == "A: Would create a cycle")
        b.dependsOn = ["t1"]
        #expect(WorkflowUx.newTasksProblem([a, b], existing: []) == "B refers to a task that is no longer in this draft.")
        #expect(WorkflowUx.newTasksProblem([a, b], existing: ["t1"]) == nil)
        b.dependsOn = ["t1", "t2", "t3"]
        #expect(WorkflowUx.newTaskReason([a, b], b, "t4") == "At most 3 prerequisites" && WorkflowUx.newTaskReason([a, b], b, "t1") == nil)
    }

    @Test func aFinishedResultIsAcceptedOnlyAsItWasRead() throws {
        let digest = String(repeating: "a", count: 64)
        func preview(_ result: String = "Built", _ more: String = "") throws -> WorkflowPreviewDto {
            try JSONDecoder().decode(WorkflowPreviewDto.self, from: Data("""
            {"preview_digest":"d","selected_task_ids":["t9"],"required_task_ids":["t9"],"task_impacts":[{"id":"t9","title":"Old","eligible":true,
             "requires_acceptance":true,"result_digest":"\(digest)","result_text":"\(result)"}]\(more)}
            """.utf8))
        }
        let first = try preview(), task = first.taskImpacts[0]
        var review = WorkflowUx.ImportReview(source: WorkflowUx.importSource(task), why: " Good ", accepted: true)
        func problem(_ p: WorkflowPreviewDto?, _ picked: [String] = ["t9"], dead: [String] = []) -> String? {
            WorkflowUx.importProblem(p, picked: picked, reviews: ["t9": review], dead: dead)
        }
        #expect(problem(first) == nil && WorkflowUx.importAccepted(first, ["t9": review])["t9"]?.why == "Good")
        #expect(problem(nil) == "Review the selected tasks first." && problem(first, []) == "Include the whole connected group, then review again.")
        #expect(problem(first, dead: ["t9"]) == "Remove the start choices that are no longer available.")
        #expect(problem(try preview("Changed")) == "Review and accept each finished result before adding it.")
        review.accepted = false
        #expect(problem(first) == "Review and accept each finished result before adding it.")
        #expect(problem(try preview("Built", #","blockers":[{"message":"No room."}]"#)) == "No room.")
        #expect(WorkflowUx.deadReleases(["t9"], first, picked: ["t9"], canRelease: true) == ["t9"])
        typealias Choice = WorkflowTaskSearchDto.Choice
        #expect(WorkflowUx.importNote(Choice(id: "t1", title: ""), members: ["t1"]) == "Already in this workflow")
        #expect(WorkflowUx.importNote(Choice(id: "t2", title: "", workflowId: "w2"), members: []) == "Already in another workflow")
        #expect(WorkflowUx.importNote(Choice(id: "t2", title: "", status: "completed"), members: []) == "Review its saved result before adding")
        #expect(WorkflowUx.importReason(Choice(id: "t2", title: "", status: "ready"), members: []) == nil)
    }
}

/// The edit sheets, against a real HTTP answer: what each one sends, and what it does not send.
@MainActor @Suite struct WorkflowEditSheetTests {
    private let kit = WorkflowSaveTests()

    private func open<Sheet: WorkflowActionModel>(_ action: WorkflowUx.MenuAction, _ laptop: Laptop, as type: Sheet.Type) async throws -> (WorkflowPageModel, Sheet) {
        laptop.allowed = ["patch", "transfer_owner", "move", "add_tasks", "import"]
        let (_, page) = await kit.open(laptop)
        page.choose(action)
        guard case let .action(sheet as Sheet)? = page.sheet else { throw CancellationError() }
        return (page, sheet)
    }

    private func send(_ sheet: WorkflowActionModel, _ page: WorkflowPageModel, _ laptop: Laptop, _ method: String = "POST") async throws -> StubServer.Request {
        await sheet.check()
        #expect(sheet.checkError == nil && sheet.canConfirm, "\(sheet.checkError ?? "") \(sheet.hint ?? "")")
        sheet.confirm()
        try await kit.wait { !page.saves.busy }
        return try #require(laptop.calls(method).last)
    }

    @Test func theSettingsSendOnlyWhatChanged() async throws {
        let laptop = try await Laptop()
        laptop.more = #","goal":"Out","execution_mode":"serial","task_limit":20,"round_limit":5,"turn_allowance":40"#
        let (page, sheet) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
        #expect(sheet.name == "Ship" && sheet.goal == "Out" && sheet.taskLimit == "20" && sheet.countsTurns)
        sheet.name = " Ship it "
        sheet.taskLimit = "3x0"
        sheet.reason = "More work"
        let sent = try await send(sheet, page, laptop, "PATCH")
        #expect(sent.path == "/api/workflows/w1" && sent.header("X-Orcha-Local-Actor") == "h1")
        #expect(sent.body.contains(#""title":"Ship it""#) && sent.body.contains(#""task_limit":30"#) && sent.body.contains(#""reason":"More work""#))
        #expect(!["goal", "execution_mode", "round_limit", "turn_allowance"].contains { sent.body.contains("\"\($0)\"") })
        #expect(page.sheet == nil)
    }

    /// Every order of two people at the settings: what this person changes (title, limit), what the other person
    /// changes (title, goal, limit), and if this person types before or after the check that reads it.
    @Test func theSettingsDoNotTakeBackWhatAnotherPersonChanged() async throws {
        for order in 0..<64 {
            func bit(_ n: Int) -> Bool { order & (1 << n) > 0 }
            let (myTitle, myLimit, newTitle, newGoal, newLimit, early) = (bit(0), bit(1), bit(2), bit(3), bit(4), bit(5))
            let laptop = try await Laptop()
            laptop.title = "Old"
            laptop.more = #","goal":"Out","execution_mode":"serial","task_limit":20,"round_limit":5,"turn_allowance":40"#
            let (page, sheet) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
            sheet.reason = "Why"
            func change() {
                // A text that goes back to the one of the workflow is no change.
                let old = sheet.goal
                sheet.goal = "Mine"
                sheet.goal = old
                if myTitle { sheet.name = "Mine" }
                if myLimit { sheet.taskLimit = "30" }
            }
            if early { change() }
            laptop.title = newTitle ? "New" : "Old"
            laptop.more = #","goal":"\#(newGoal ? "In" : "Out")","execution_mode":"serial","task_limit":\#(newLimit ? 50 : 20),"round_limit":5,"turn_allowance":40"#
            await sheet.check()
            #expect(sheet.goal == (newGoal ? "In" : "Out"), "order \(order)")
            #expect(early && myTitle || sheet.name == (newTitle ? "New" : "Old"), "order \(order)")
            if !early {
                change()
                await sheet.check()
            }
            #expect(sheet.canConfirm, "order \(order)")
            sheet.confirm()
            try await kit.wait { !page.saves.busy }
            let body = try #require(laptop.calls("PATCH").last).body
            #expect(body.contains(#""title":"Mine""#) == myTitle && body.contains(#""title""#) == myTitle, "order \(order)")
            #expect(body.contains(#""task_limit":30"#) == myLimit && body.contains(#""task_limit""#) == myLimit && !body.contains(#""goal""#), "order \(order)")
        }
    }

    @Test func aRunningWorkflowDoesNotChangeHowTasksRun() async throws {
        let laptop = try await Laptop()
        laptop.more = #","goal":"Out","execution_mode":"serial","task_limit":20,"round_limit":5,"turn_allowance":40"#
        let (_, sheet) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
        sheet.reason = "Faster"
        await sheet.check()
        #expect(sheet.canConfirm)
        // Another choice needs a new check, and that check fails.
        sheet.mode = "parallel"
        #expect(!sheet.canConfirm)
        await sheet.check()
        #expect(sheet.checkError == "Pause the workflow and wait for current turns before changing how work runs." && !sheet.canConfirm)
        sheet.confirm()
        #expect(laptop.calls("PATCH").isEmpty)
    }

    @Test func anObjectiveGoesBackToTheSettingsWithTheirText() async throws {
        let laptop = try await Laptop()
        laptop.more = #","goal":"Out","objectives":[{"id":"o1","title":"Fast","criteria":"2 s","available_actions":[{"action":"edit_objective","enabled":true}]}]"#
        let (page, settings) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
        settings.reason = "Kept"
        settings.edit(try #require(page.detail?.objectives.first))
        guard case let .action(sheet as WorkflowObjectiveModel)? = page.sheet else { throw CancellationError() }
        #expect(sheet.current == "2 s" && sheet.fieldsHint == "Give the objective a title, completion criteria and reason for changing it.")
        sheet.criteria = "1 s"
        sheet.reason = "Users wait"
        let sent = try await send(sheet, page, laptop, "PATCH")
        #expect(sent.path == "/api/workflows/w1/objectives/o1" && sent.body.contains(#""criteria":"1 s""#) && sent.body.contains(#""title":"Fast""#))
        guard case let .action(back)? = page.sheet else { Issue.record("no settings"); return }
        #expect(back === settings && settings.reason == "Kept")
    }

    @Test func anObjectiveKeepsTheTitleThatAnotherPersonChanged() async throws {
        let laptop = try await Laptop()
        func objective(_ title: String) -> String {
            #","goal":"Out","objectives":[{"id":"o1","title":"\#(title)","criteria":"2 s","available_actions":[{"action":"edit_objective","enabled":true}]}]"#
        }
        laptop.more = objective("Fast")
        let (page, settings) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
        settings.edit(try #require(page.detail?.objectives.first))
        guard case let .action(sheet as WorkflowObjectiveModel)? = page.sheet else { throw CancellationError() }
        #expect(!sheet.isDirty)
        sheet.criteria = "1 s"
        sheet.reason = "Users wait"
        #expect(sheet.isDirty)
        laptop.more = objective("Very fast")
        let sent = try await send(sheet, page, laptop, "PATCH")
        #expect(sent.body.contains(#""title":"Very fast""#) && sent.body.contains(#""criteria":"1 s""#))
    }

    /// One more character in a full title is cut off again: that is no change, so the title of another
    /// person stays.
    @Test func aCharacterThatDoesNotFitIsNoChange() async throws {
        let laptop = try await Laptop()
        let full = String(repeating: "a", count: 200)
        func objective(_ title: String) -> String {
            #","goal":"Out","objectives":[{"id":"o1","title":"\#(title)","criteria":"2 s","available_actions":[{"action":"edit_objective","enabled":true}]}]"#
        }
        laptop.more = objective(full)
        let (page, settings) = try await open(.settings, laptop, as: WorkflowSettingsModel.self)
        settings.edit(try #require(page.detail?.objectives.first))
        guard case let .action(sheet as WorkflowObjectiveModel)? = page.sheet else { throw CancellationError() }
        sheet.name = full + "b"
        #expect(sheet.name == full && !sheet.isDirty)
        sheet.criteria = "1 s"
        sheet.reason = "Users wait"
        laptop.more = objective("Title of Ann")
        let sent = try await send(sheet, page, laptop, "PATCH")
        #expect(sent.body.contains(#""title":"Title of Ann""#) && sent.body.contains(#""criteria":"1 s""#))
        let long = String(repeating: "é", count: 4000)
        #expect(WorkflowActionModel.change(long + "!", from: long) == nil && WorkflowActionModel.change("b" + long, from: long)?.count == 4000)
    }

    @Test func theOwnerIsAPersonThatWasChecked() async throws {
        let laptop = try await Laptop()
        let (page, sheet) = try await open(.transferOwner, laptop, as: WorkflowTransferModel.self)
        await sheet.check()
        #expect(!sheet.canConfirm && sheet.hint == WorkflowActionModel.fillIn)
        sheet.owner = "h2"
        #expect(sheet.hint == "Run the check first.")
        let sent = try await send(sheet, page, laptop)
        #expect(sent.path == "/api/workflows/w1/transfer-owner" && sent.body.contains(#""new_owner_id":"h2""#) && !sent.body.contains("reason"))
    }

    @Test func movedTasksNeverBecomeStandaloneByAccident() async throws {
        let laptop = try await Laptop()
        laptop.hasAnother = true
        let (page, sheet) = try await open(.move, laptop, as: WorkflowMoveModel.self)
        #expect(sheet.destinations.map(\.id) == ["w2"])
        sheet.toggle("t1")
        sheet.reason = "Later"
        // The chosen workflow left the list: nothing is sent.
        sheet.destination = "gone"
        await sheet.check()
        sheet.confirm()
        #expect(laptop.calls("POST").isEmpty && !page.saves.busy)
        sheet.destination = "w2"
        let sent = try await send(sheet, page, laptop)
        #expect(sent.path == "/api/workflows/w1/move" && sent.body.contains(#""task_ids":["t1"]"#))
        #expect(sent.body.contains(#""destination_workflow_id":"w2""#) && sent.body.contains(#""destination_revision":5"#))
    }

    /// The list on the phone is older than the workflow that the tasks go to.
    @Test func aMoveNamesTheDestinationAsItIsNow() async throws {
        let laptop = try await Laptop()
        laptop.hasAnother = true
        let (page, sheet) = try await open(.move, laptop, as: WorkflowMoveModel.self)
        sheet.toggle("t1")
        sheet.reason = "Later"
        sheet.destination = "w2"
        laptop.next = ("paused", 8)
        await sheet.check()
        #expect(sheet.checkError == "The destination is no longer available for these tasks. Choose another active workflow." && !sheet.canConfirm)
        laptop.next = ("active", 9)
        let sent = try await send(sheet, page, laptop)
        #expect(sent.body.contains(#""destination_workflow_id":"w2""#) && sent.body.contains(#""destination_revision":9"#))
    }

    @Test func aSearchSaysNoMatchOnlyAfterAnAnswer() async throws {
        let laptop = try await Laptop()
        let (_, sheet) = try await open(.importTasks, laptop, as: WorkflowImportModel.self)
        #expect(sheet.noMatch == nil)
        sheet.search = "nothing"
        #expect(sheet.noMatch == nil && !sheet.isDirty)
        laptop.searchDown = true
        await sheet.find()
        #expect(sheet.noMatch == nil && sheet.searchError == "Task search failed.")
        laptop.searchDown = false
        await sheet.find()
        #expect(sheet.noMatch == "No tasks match this search." && sheet.searchError == nil)
        sheet.toggle("t9")
        #expect(sheet.noMatch == nil && sheet.isDirty)
        await sheet.find()
        #expect(sheet.noMatch == "No other tasks match this search.")
    }

    /// The new owner has its own sheet, so that right alone does not open the settings.
    @Test func theSettingsNeedTheRightForThemOrForAnObjective() throws {
        func reason(_ patch: Bool, objective: Bool) throws -> String? {
            let w = try JSONDecoder().decode(WorkflowDto.self, from: Data("""
            {"id":"w","capability":{"workflow_read":true,"workflow_human_write":true},"available_actions":[{"action":"transfer_owner","enabled":true},
             {"action":"patch","enabled":\(patch),"reason":"workflow_owner_required"}],
             "objectives":[{"id":"o","title":"O","criteria":"C","available_actions":[{"action":"edit_objective","enabled":\(objective)}]}]}
            """.utf8))
            return WorkflowUx.menuReason(w, .settings, hasHuman: true)
        }
        #expect(try reason(false, objective: false) == "Only this workflow’s owner can make this change.")
        #expect(try reason(true, objective: false) == nil && reason(false, objective: true) == nil)
    }

    @Test func newTasksOfEachTypeAreOneSave() async throws {
        let laptop = try await Laptop()
        let (page, sheet) = try await open(.addTasks, laptop, as: WorkflowAddTasksModel.self)
        #expect(sheet.hasStepTypes && sheet.hint == "Run the check first.")
        sheet.drafts[0].title = " Write "
        sheet.drafts[0].assignee = "a1"
        sheet.toggle("t1", for: "n1")
        sheet.add()
        sheet.drafts[1].title = "Ship?"
        sheet.drafts[1].assignee = "a1"
        sheet.toggle("n1", for: "n2")
        sheet.choose(.gate, qa: "check", for: "n2")
        #expect(sheet.drafts[1].assignee == nil && sheet.hasDependents(sheet.drafts[0]))
        #expect(sheet.summary(sheet.drafts[1]) { _ in nil } == "• Ship? — Draft · Gate step · Start hold. Starts after  Write  is accepted.")
        sheet.add()
        sheet.drafts[2].title = "Store"
        sheet.choose(.watch, qa: "check", for: "n3")
        #expect(sheet.fieldsHint == "Store needs a status command or web address, and a state that finishes it.")
        sheet.drafts[2].type.source = "https://x.test/s"
        let sent = try await send(sheet, page, laptop)
        #expect(sent.path == "/api/workflows/w1/tasks")
        let body = try #require(try JSONSerialization.jsonObject(with: Data(sent.body.utf8)) as? [String: Any])
        let tasks = try #require(body["tasks"] as? [[String: Any]])
        #expect(tasks.map { $0["title"] as? String } == ["Write", "Ship?", "Store"])
        #expect(tasks[0]["step"] == nil && tasks[0]["outcomes"] == nil && tasks[0]["assignee_id"] as? String == "a1")
        #expect((tasks[1]["step"] as? [String: Any])?["kind"] as? String == "gate" && tasks[1]["definition_of_done"] as? String == "You chose Go or No-go.")
        #expect((tasks[1]["outcomes"] as? [[String: Any]])?.map { $0["name"] as? String } == ["go", "no_go"])
        #expect((tasks[1]["routes"] as? [[String: Any]])?.map { $0["destination"] as? String } == ["next", "stop"])
        #expect((tasks[2]["step"] as? [String: Any])?["watch"] != nil && tasks[2]["depends_on"] as? [String] == [])
    }

    @Test func anOlderWorkflowHasNoStepTypes() async throws {
        let laptop = try await Laptop()
        laptop.version = 1
        let (_, sheet) = try await open(.addTasks, laptop, as: WorkflowAddTasksModel.self)
        #expect(!sheet.hasStepTypes)
    }

    @Test func existingTasksJoinOnlyAsTheyWereReviewed() async throws {
        let laptop = try await Laptop()
        let digest = String(repeating: "a", count: 64)
        laptop.preview = """
        {"preview_digest":"d7","selected_task_ids":["t9"],"required_task_ids":["t8","t9"],"task_impacts":[
         {"id":"t8","title":"Docs","eligible":true,"releasable":true},
         {"id":"t9","title":"Old","eligible":true,"requires_acceptance":true,"result_digest":"\(digest)","result_text":"Built"}]}
        """
        let (page, sheet) = try await open(.importTasks, laptop, as: WorkflowImportModel.self)
        sheet.search = "o"
        await sheet.find()
        #expect(sheet.others.map(\.id) == ["t8", "t9"])
        sheet.toggle("t9")
        await sheet.check()
        #expect(sheet.missing == ["t8"] && sheet.hint == "Include the whole connected group, then review again.")
        // The bigger group needs its own check.
        sheet.includeGroup()
        #expect(sheet.preview == nil && !sheet.canConfirm)
        await sheet.check()
        let old = try #require(sheet.preview?.taskImpacts.last)
        #expect(sheet.hint == "Review and accept each finished result before adding it.")
        sheet.explain(old, "It works")
        sheet.toggleAccepted(old)
        sheet.toggleRelease("t8")
        #expect(sheet.isAccepted(old) && sheet.canConfirm)
        sheet.confirm()
        try await kit.wait { !page.saves.busy }
        let sent = try #require(laptop.calls("POST").last { $0.path.hasSuffix("/import") })
        #expect(sent.body.contains(#""preview_digest":"d7""#) && sent.body.contains(#""release_task_ids":["t8"]"#) && sent.body.contains(#""narrative":"It works""#))
        #expect(sent.body.contains(#""task_ids":["t9","t8"]"#) && sent.body.contains(digest))
    }

    @Test func aTaskInNoWorkflowOpensTheSheetWithItPicked() async throws {
        let laptop = try await Laptop()
        laptop.allowed = ["import"]
        let api = OrchaApiClient()
        let (flows, _) = await kit.open(laptop)
        let page = WorkflowPageModel(WorkflowPlace(id: "w1", adds: "t9"), api: api, flows: flows)
        await page.open(in: kit.project(laptop.server.base))
        guard case let .action(sheet as WorkflowImportModel)? = page.sheet else { Issue.record("no sheet"); return }
        #expect(sheet.picked == ["t9"])
        await sheet.find()
        #expect(sheet.selection.map(\.id) == ["t9"] && sheet.others.map(\.id) == ["t8"])
    }
}

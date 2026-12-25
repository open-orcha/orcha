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

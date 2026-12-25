import Foundation
import Testing
@testable import Orcha

/// The step types of Workflows 2.0 (PR #486): what a step says, who answers it, and what the server gets.
@Suite struct WorkflowStepRulesTests {
    private func workflow(_ tasks: String, groups: String = "[]", owner: String = "h1") throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","title":"Release","owner_human_id":"\#(owner)","revision":3,"semantics_version":2,"tasks":[\#(tasks)],"repeat_groups":\#(groups)}"#.utf8))
    }

    private let gate = #"{"id":"g","title":"Go-ahead","status":"ready","step":{"kind":"gate","person_id":"h2"},"outcomes":[{"name":"go"},{"name":"no_go"}]}"#

    @Test func eachKindIsReadAndAnOldServerHasAgents() throws {
        let w = try workflow(#"{"id":"a"},{"id":"q","qa":{"kind":"check","platform":"ios","focus":"Login"}},{"id":"p","step":{"kind":"person"}},"#
            + #"{"id":"w","step":{"kind":"watch"}},\#(gate),{"id":"n","step":{"kind":"new_kind"}},{"id":"x","step":null,"watch":null,"history":null}"#)
        #expect(w.tasks.map(\.kind) == [.agent, .qa, .person, .watch, .gate, .agent, .agent])
        #expect(WorkflowUx.qaLine(try #require(w.tasks[1].qa)) == "QA check · iOS · Login")
        // Autonomy says nothing about a step that no agent works on.
        #expect(WorkflowUx.taskTags(w.tasks[0]).map(\.text) == ["Autonomy OFF"] && WorkflowUx.taskTags(w.tasks[4]).isEmpty)
        #expect(!WorkflowUx.authorityLine(w.tasks[2]).contains("Autonomy"))
    }

    @Test func aStepAsksItsPersonOrTheOwner() throws {
        let w = try workflow(gate)
        #expect(WorkflowUx.asks(w.tasks[0]) && WorkflowUx.answerer(w.tasks[0], in: w) == "h2")
        #expect(WorkflowUx.mayAnswer(w.tasks[0], in: w, "h2") && WorkflowUx.mayAnswer(w.tasks[0], in: w, "h1"))
        #expect(!WorkflowUx.mayAnswer(w.tasks[0], in: w, "h3") && !WorkflowUx.mayAnswer(w.tasks[0], in: w, nil))
        for state in [#""status":"pending""#, #""status":"ready","route_state":"not_selected""#, #""status":"ready","awaiting_loop_decision":"ask_owner""#,
                      #""status":"completed""#] {
            #expect(!WorkflowUx.asks(try workflow(#"{"id":"g","step":{"kind":"gate"},\#(state)}"#).tasks[0]))
        }
        // A watch asks only when its readings stopped; an agent's step never does.
        #expect(!WorkflowUx.asks(try workflow(#"{"id":"w","status":"ready","step":{"kind":"watch"},"watch":{"observations":[]}}"#).tasks[0]))
        #expect(WorkflowUx.asks(try workflow(#"{"id":"w","status":"ready","step":{"kind":"watch"},"watch":{"needs_owner":"Look in Play."}}"#).tasks[0]))
        #expect(!WorkflowUx.asks(try workflow(#"{"id":"a","status":"ready"}"#).tasks[0]))
    }

    @Test func homeShowsAStepThatWaitsForThisPerson() throws {
        let w = try workflow(gate)
        func lines(_ person: String) -> [String] {
            NeedsYou.items(tasks: [], requests: [], humanId: person, qa: nil, workflows: [w]).map { if case let .decision(_, line) = $0 { line } else { "" } }
        }
        #expect(lines("h1") == ["Go-ahead: the proof is ready for your decision."] && lines("h2") == lines("h1") && lines("h3").isEmpty)
    }

    @Test func theReadingsOfAWatchAreOneLine() throws {
        let json = #"{"id":"w","step":{"kind":"watch"},"watch":{"observations":[{"state":"waiting","observed_at":"2026-12-25T10:00:00Z"},"#
            + #"{"state":"waiting","observed_at":"2026-12-25T10:05:00Z"},{"state":"in_review","created_at":"2026-12-25T10:10:00Z"}],"#
            + #""latest":{"state":"error"},"error":"no such file"}}"#
        let watch = try #require(try workflow(json).tasks[0].watch)
        #expect(WorkflowUx.readings(watch, timeZone: .gmt) == "Waiting 10:00 → In review 10:10")
        #expect(WorkflowUx.watchProblem(watch) == "Couldn't read the status: no such file. This is the status command failing, not the store; it tries again.")
    }

    @Test func aGoReleasesTheStepsUpToTheNextGate() throws {
        let w = try workflow(gate + #",{"id":"s","depends_on":["g"],"step":{"kind":"agent","irreversible":true,"outward":"App Store"}},"#
            + #"{"id":"t","depends_on":["s"]},{"id":"g2","depends_on":["t"],"step":{"kind":"gate"}},{"id":"u","depends_on":["g2"]},{"id":"v","depends_on":["g"],"route_state":"not_selected"}"#)
        #expect(WorkflowUx.released(by: w.tasks[0], in: w.tasks).map(\.id) == ["s", "t"])
        #expect(WorkflowUx.outwardLine(w.tasks[1]) == "Leaves Embodent: App Store" && WorkflowUx.outwardLine(w.tasks[2]) == nil)
    }

    @Test func theAnswersGoToTheirRoutes() {
        func text(_ write: WorkflowWrite) -> String { String(decoding: write.body, as: UTF8.self) }
        let back = WorkflowWrite.decide("w1", step: "g", choice: "send_back", reason: " Crash ", backTo: "b", proof: "d", key: "k")
        #expect(back.path == "/api/workflows/w1/steps/g/decide" && back.method == "POST")
        #expect(text(back) == #"{"choice":"send_back","proof_digest":"d","reason":"Crash","send_back_to":"b"}"#)
        #expect(text(.decide("w1", step: "p", outcome: "done", reason: "", key: "k")) == #"{"outcome":"done"}"#)
        let state = WorkflowWrite.resolve("w1", step: "w", state: "live", key: "k")
        #expect(state.path == "/api/workflows/w1/steps/w/resolve" && text(state) == #"{"state":"live"}"#)
        let now = WorkflowWrite.checkNow("w1", step: "w", key: "k")
        #expect(now.path == "/api/workflows/w1/steps/w/check-now" && text(now) == "{}")
    }

    @Test func theProofIsRead() throws {
        let proof = try JSONDecoder().decode(WorkflowProofDto.self, from: Data(#"""
        {"digest":"ab12","warnings":["Draft scenarios"],"platforms":[{"word":"iOS","headline":"2 checks","checked":true,
         "totals":{"passed":4,"failed":1},"steps":[{"failures":[{"title":"Login","reason":"Crash"}]},{}]}],
         "findings":{"items":[{"title":"Login","severity":"major","state":"open"}],"tally":{}},"unit_only":[{"task_id":"t","title":"API"}]}
        """#.utf8))
        #expect(proof.digest == "ab12" && proof.platforms[0].totals.passed == 4 && proof.platforms[0].totals.blocked == 0)
        #expect(proof.platforms[0].failures.map(\.title) == ["Login"] && proof.findings.count == 1 && proof.unitOnly == ["API"])
    }
}

@MainActor @Suite struct WorkflowStepDraftTests {
    private func draft(_ kind: WorkflowStepKind, qa: String = "check") -> WorkflowCreateDraft {
        let d = WorkflowCreateDraft(project: "p1", person: "h1")
        d.title = "Release"
        d.goal = "G"
        d.steps[0].title = "Step"
        d.steps[0].assignee = "a1"
        d.choose(kind, for: d.steps[0], qa: qa)
        return d
    }

    @Test func anAgentStepIsSentAsBefore() {
        let step = draft(.agent).body.tasks[0]
        #expect(step.step == nil && step.qa == nil && step.outcomes == nil && step.assignee_id == "a1" && step.definition_of_done == nil)
    }

    @Test func aGateHasGoAndNoGoAndNoAgent() {
        let step = draft(.gate).body.tasks[0]
        #expect(step.assignee_id == nil && step.step == .init(kind: "gate", gate: .init()))
        #expect(step.outcomes == [.init(name: "go", kind: "success"), .init(name: "no_go", kind: "failure")])
        #expect(step.routes?.map(\.destination) == ["next", "stop"] && step.definition_of_done == "You chose Go or No-go.")
    }

    @Test func aPersonStepAndAQaStep() {
        let person = draft(.person).body.tasks[0]
        #expect(person.step == .init(kind: "person") && person.outcomes == [.init(name: "done", kind: "success")] && person.assignee_id == nil)
        let qa = draft(.qa).body.tasks[0]
        #expect(qa.step == .init(kind: "qa") && qa.qa == .init(kind: "check", focus: "Step") && qa.assignee_id == "a1")
        #expect(qa.outcomes?.map(\.name) == ["pass", "fail"] && qa.routes?.map(\.destination) == ["next", "ask_owner"])
        #expect(draft(.qa, qa: "triage").body.tasks[0].outcomes?.map(\.name) == ["fix", "clear", "needs_person"])
    }

    @Test func aWatchNeedsASourceAndAState() {
        let d = draft(.watch)
        #expect(!d.stepsReady)
        d.steps[0].source = " https://x.test/s "
        #expect(d.stepsReady && d.body.tasks[0].step?.watch == .init(adapter: .init(http: "https://x.test/s"), state_map: ["done": "done", "live": "done"]))
        d.steps[0].source = "python3 status.py"
        #expect(d.body.tasks[0].step?.watch?.adapter == .init(command: "python3 status.py"))
        d.steps[0].doneStates = " , "
        #expect(!d.stepsReady)
        // Back to an agent: the outcomes of the watch are gone.
        d.choose(.agent, for: d.steps[0])
        #expect(d.stepsReady && d.steps[0].outcomes.isEmpty)
    }
}

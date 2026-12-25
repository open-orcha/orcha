import Foundation
import Testing
@testable import Orcha

/// The step types of Workflows 2.0 (PR #486): what a step says, who answers it, and what the server gets.
@Suite struct WorkflowStepRulesTests {
    private func workflow(_ tasks: String, groups: String = "[]", owner: String = "h1") throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","title":"Release","owner_human_id":"\#(owner)","revision":3,"semantics_version":2,"tasks":[\#(tasks)],"repeat_groups":\#(groups)}"#.utf8))
    }

    private let gate = #"{"id":"g","title":"Go-ahead","status":"ready","step":{"kind":"gate","person_id":"h2"},"outcomes":[{"name":"go"},{"name":"no_go"}]}"#

    @Test func aMixedWorkflowNamesTheKindOfEachStep() throws {
        let mixed = try workflow(#"{"id":"a"},{"id":"p","step":{"kind":"person"}}"#), plain = try workflow(#"{"id":"a"},{"id":"b"}"#)
        #expect(mixed.tasks.map { WorkflowUx.kindTag($0, in: mixed) } == [.agent, .person])
        #expect(plain.tasks.allSatisfy { WorkflowUx.kindTag($0, in: plain) == nil })
    }

    @Test func theErrorOfAStatusCommandStaysInItsSentence() throws {
        func problem(_ error: String) throws -> String? {
            let w = try workflow(#"{"id":"w","step":{"kind":"watch"},"watch":{"error":\#(error),"latest":{"state":"error"}}}"#)
            return WorkflowUx.watchProblem(try #require(w.tasks.first?.watch))
        }
        #expect(try problem(#""No such file.\n""#) == "Couldn't read the status: No such file. This is the status command failing, not the store; it tries again.")
        #expect(try problem("null") == "Couldn't read the status. This is the status command failing, not the store; it tries again.")
    }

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

    /// Seen on the real server: the sheet of a finished gate had only its heading, and a route said "no_go".
    @Test func aFinishedGateShowsItsAnswer() throws {
        func gate(_ more: String, kind: String = "gate") throws -> WorkflowTaskDto {
            try workflow(#"{"id":"g","step":{"kind":"\#(kind)"},\#(more)}"#).tasks[0]
        }
        let no = #"{"outcome":"no_go","note":"The price is wrong."}"#
        #expect(WorkflowUx.answerLines(try gate(#""status":"completed","history":[\#(no)]"#)) == ["Answer: No-go", "The price is wrong."])
        #expect(WorkflowUx.answerLines(try gate(#""status":"completed","history":[{"outcome":"done"}]"#, kind: "person")) == ["Answer: Done"])
        // It asks again, it did not run, a watch has its readings, and two rounds have their own part.
        for (more, kind) in [(#""status":"ready","history":[\#(no)]"#, "gate"), (#""status":"pending""#, "gate"), (#""status":"completed","history":[\#(no)]"#, "watch"),
                             (#""status":"completed","history":[\#(no),{"outcome":"go"}]"#, "gate")] {
            #expect(WorkflowUx.answerLines(try gate(more, kind: kind)).isEmpty)
        }
        let task = try gate(#""status":"ready","routes":[{"outcome":"no_go","destination":"stop"},{"outcome":"needs_person","destination":"ask_owner"}]"#)
        #expect(task.routes.map { WorkflowUx.routeSentence($0) { _ in nil } } == ["No-go → end of route", "Needs person → ask the owner"])
        #expect(WorkflowUx.outcomeSentence("no_go", of: try gate(#""status":"ready""#)) { _ in nil } == "No-go")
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
        d.steps[0].type.source = " https://x.test/s "
        #expect(d.stepsReady && d.body.tasks[0].step?.watch == .init(adapter: .init(http: "https://x.test/s"), state_map: ["done": "done", "live": "done"]))
        d.steps[0].type.source = "python3 status.py"
        #expect(d.body.tasks[0].step?.watch?.adapter == .init(command: "python3 status.py"))
        d.steps[0].type.doneStates = " , "
        #expect(!d.stepsReady)
        // Back to an agent: the outcomes of the watch are gone.
        d.choose(.agent, for: d.steps[0])
        #expect(d.stepsReady && d.steps[0].outcomes.isEmpty)
    }
}

/// A person answers a step, against a real HTTP answer.
@MainActor @Suite struct WorkflowStepAnswerTests {
    private func open(_ laptop: Laptop, person: String = "h1") async throws -> (WorkflowPageModel, WorkflowStepAnswerModel) {
        let (_, page) = await WorkflowSaveTests().open(laptop, human: person)
        let task = try #require(page.detail?.tasks.first)
        page.answer(task)
        guard case let .action(sheet as WorkflowStepAnswerModel)? = page.sheet else { throw CancellationError() }
        return (page, sheet)
    }

    private let gate = #""status":"ready","step":{"kind":"gate","person_id":"h2"},"outcomes":[{"name":"go"},{"name":"no_go"}]"#

    @Test func goNeedsTheProofAndNoGoNeedsAReason() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        // No loop: the gate has nowhere to send the work back to.
        #expect(sheet.choices.map(\.id) == ["go", "no_go"] && sheet.title == "Build: Go or No-go" && !sheet.canConfirm)
        sheet.choice = "go"
        #expect(sheet.hint == "Assembling the proof…")
        await sheet.readProof()
        #expect(sheet.proof?.digest == "ab12" && sheet.canConfirm && sheet.reasonLabel == "A note (optional)")
        sheet.choice = "no_go"
        #expect(sheet.hint == "Say why, so the team knows what to change." && sheet.reasonLabel == "Why? (required)")
        sheet.reason = "It crashes"
        #expect(sheet.canConfirm && sheet.confirmLabel == "Say No-go")
        sheet.confirm()
        try await WorkflowSaveTests().wait { !page.saves.busy }
        let sent = try #require(laptop.calls("POST").last)
        #expect(sent.path == "/api/workflows/w1/steps/t1/decide" && sent.header("X-Orcha-Local-Actor") == "h1")
        #expect(sent.body == #"{"choice":"no_go","proof_digest":"ab12","reason":"It crashes"}"#)
        #expect(page.saves.notice?.text == "No-go. The release stops here; nothing reaches a store." && page.sheet == nil)
    }

    @Test func aGateWithALoopCanSendTheWorkBack() async throws {
        let laptop = try await Laptop()
        laptop.groups = #"[{"id":"r","member_tasks":["t0","t1"],"review_task":"t1"}]"#
        laptop.task = gate + #"},{"id":"t0","title":"Fix""#
        let (_, sheet) = try await open(laptop)
        #expect(sheet.choices.map(\.id) == ["go", "no_go", "send_back"] && sheet.title == "Build: Go, No-go or Send back")
        sheet.choice = "send_back"
        sheet.reason = "Again"
        let write = try #require(sheet.write(revision: 1, key: "k"))
        #expect(String(decoding: write.body, as: UTF8.self) == #"{"choice":"send_back","reason":"Again","send_back_to":"t0"}"#)
        #expect(sheet.notice?.text == "Sent back to Fix.")
    }

    @Test func anotherPersonCannotAnswer() async throws {
        let laptop = try await Laptop()
        laptop.task = #""status":"ready","step":{"kind":"person"},"outcomes":[{"name":"done"}]"#
        let (_, sheet) = try await open(laptop, person: "h3")
        // One answer is chosen at once.
        #expect(sheet.choice == "done" && !sheet.canConfirm && sheet.hint == "This step belongs to someone else.")
    }

    @Test func aWatchTakesTheStateBehindTheAnswerAndCanBeReadNow() async throws {
        let laptop = try await Laptop()
        laptop.task = #""status":"ready","step":{"kind":"watch","watch":{"state_map":{"live":"done","released":"done","rejected":"no"}}},"#
            + #""watch":{"needs_owner":"Look in Play.","outcomes":["done","no","other"],"latest":{"state":"unknown"}}"#
        let (page, sheet) = try await open(laptop)
        #expect(sheet.choices.map(\.id) == ["done", "no"] && sheet.about == "Look in Play." && sheet.reasonLabel == nil)
        sheet.choice = "done"
        #expect(sheet.write(revision: 1, key: "k").map { String(decoding: $0.body, as: UTF8.self) } == #"{"state":"live"}"#)
        page.sheet = nil
        page.checkNow(sheet.task)
        try await WorkflowSaveTests().wait { page.saves.notice != nil }
        #expect(page.saves.operation == nil && page.saves.notice?.text == "Status: Unknown")
        #expect(laptop.calls("POST").last?.path == "/api/workflows/w1/steps/t1/check-now")
    }
}

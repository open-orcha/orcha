import Foundation
import os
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

    /// The page shows each step that this person may answer, not only the first one that waits.
    @Test func thePageShowsMyStepsBeforeTheOnesOfOthers() throws {
        func step(_ id: String, _ kind: String, _ person: String, _ status: String = "ready") -> String {
            #"{"id":"\#(id)","status":"\#(status)","step":{"kind":"\#(kind)","person_id":"\#(person)"}}"#
        }
        let w = try workflow([step("a", "person", "h2"), step("b", "person", "h3"), step("c", "gate", "h3"), step("d", "gate", "h2", "pending")].joined(separator: ","))
        func ids(_ person: String?) -> [String] { WorkflowUx.asking(in: w, person).map(\.id) }
        #expect(ids("h3") == ["c", "b"] && ids("h2") == ["a"])
        // The owner may answer each one. A person who may answer none sees who the first one waits for.
        #expect(ids("h1") == ["c", "a", "b"] && ids("h9") == ["a"] && ids(nil) == ["a"])
        #expect(WorkflowUx.asking(in: try workflow(#"{"id":"x","status":"ready"}"#), "h1").isEmpty)
    }

    @Test func aWatchThatNeedsAPersonSaysWhyInItsRow() throws {
        func line(_ watch: String, status: String = "ready") throws -> String {
            let w = try workflow(#"{"id":"w","status":"\#(status)","display_state":{"label":"Watching an outside status"},"step":{"kind":"watch"},"watch":\#(watch)}"#)
            return WorkflowUx.statusLine(w.tasks[0]) { _ in nil }
        }
        #expect(try line(#"{"needs_owner":"Look in Play."}"#) == "Watching an outside status · Look in Play.")
        #expect(try line("{}") == "Watching an outside status")
        #expect(try line(#"{"needs_owner":"Look in Play."}"#, status: "completed") == "Watching an outside status")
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
        {"digest":"ab12","dry_run":true,"warnings":["Draft scenarios"],"platforms":[{"platform":"ios","word":"iOS","headline":"running","checked":true,
         "totals":{"passed":4,"failed":1},"steps":[{"failures":[{"title":"Login","reason":"Crash"}]},{}]}],
         "findings":{"items":[{"title":"Login","severity":"major","state":"open"}],"tally":{}},"unit_only":[{"task_id":"t","title":"API"}]}
        """#.utf8))
        #expect(proof.digest == "ab12" && proof.platforms[0].totals.passed == 4 && proof.platforms[0].totals.blocked == 0)
        #expect(proof.platforms[0].failures.map(\.title) == ["Login"] && proof.findings.count == 1 && proof.unitOnly == ["API"] && proof.dryRun)
    }

    /// The words of the web's `platformVerdict`, and the build that the counts are for.
    @Test func eachPlatformSaysItsVerdictAndTheBuild() throws {
        func platform(_ json: String) throws -> WorkflowProofDto.Platform { try JSONDecoder().decode(WorkflowProofDto.Platform.self, from: Data(json.utf8)) }
        func verdict(_ steps: String, _ totals: String = "{}", checked: Bool = true) throws -> WorkflowUx.ProofVerdict {
            WorkflowUx.verdict(try platform(#"{"checked":\#(checked),"totals":\#(totals),"steps":[\#(steps)]}"#))
        }
        let done = #"{"status":"completed","outcome":"pass"}"#
        #expect(try verdict(done, #"{"passed":4}"#) == .passed && verdict(done, #"{"blocked":1}"#) == .blocked && verdict(done, #"{"failed":1,"blocked":1}"#) == .failed)
        #expect(try verdict(done, checked: false) == .waiting && verdict(done + #",{"status":"in_progress"}"#) == .waiting)
        // The full regression speaks for the platform.
        #expect(try verdict(done + #",{"status":"completed","outcome":"fail","scope":"full"}"#) == .failed)
        #expect(try verdict(#"{"status":"completed","outcome":"fail"},{"status":"completed","outcome":"pass","scope":"full"}"#) == .passed)

        func build(_ step: String) throws -> String? { WorkflowUx.buildLine(try platform(#"{"steps":[\#(step)]}"#)) }
        #expect(try build(#"{"build":{"version":"2.8","build":"3","commit":"a1b2c3d4e5f6"},"build_tested":true}"#) == "Build QA tested: v2.8 (3) · a1b2c3d4")
        #expect(try build(#"{"build":{"version":"2.8","type":"TestFlight"}}"#) == "Planned build (QA has not named the one it tested): TestFlight · v2.8")
        #expect(try build(#"{"build":null}"#) == nil && build(#"{"build":{}}"#) == nil && build("") == nil)

        let proof = try JSONDecoder().decode(WorkflowProofDto.self, from: Data(#"{"platforms":[{"platform":"api","word":"API"},{"platform":"ios","word":"iOS"}]}"#.utf8))
        #expect(WorkflowUx.platforms(proof).map(\.word) == ["iOS"])
    }

    @Test func theProofShowsTheScreenshotsAndTheCoverage() throws {
        func proof(_ platforms: String) throws -> WorkflowProofDto { try JSONDecoder().decode(WorkflowProofDto.self, from: Data(#"{"platforms":[\#(platforms)]}"#.utf8)) }
        func frames(_ ids: [String]) -> String { "[" + ids.map { #"{"id":"\#($0)","caption":"Login \#($0)"}"# }.joined(separator: ",") + "]" }
        // Two scenarios can share a picture. A check of the API that did not run has no place.
        let one = try proof(#"{"platform":"ios","steps":[{"frames":\#(frames(["a", "b"]))},{"frames":\#(frames(["b", "c"]))}]},{"platform":"api","steps":[{"frames":\#(frames(["x"]))}]}"#)
        #expect(WorkflowUx.pictures(one).map(\.id) == ["a", "b", "c"] && WorkflowUx.pictures(one).first?.caption == "Login a")
        let many = try proof(#"{"platform":"web","steps":[{"frames":\#(frames((1...20).map(String.init)))}]}"#)
        #expect(WorkflowUx.pictures(many).map(\.id) == (1...16).map(String.init))
        let none = try proof(#"{"platform":"ios","steps":[{}]}"#)
        #expect(WorkflowUx.pictures(none).isEmpty && none.platforms[0].coverage == nil)

        func coverage(_ json: String) throws -> WorkflowProofDto.Coverage { try JSONDecoder().decode(WorkflowProofDto.Coverage.self, from: Data(json.utf8)) }
        let low = try coverage(#"{"platform":"ios","validated":3,"shared":1,"draft":2,"paused":0,"threshold":5,"warn":true}"#)
        #expect(WorkflowUx.coverageLine(low) == "Coverage: 3 validated of 5 wanted (1 shared) · 2 drafts" && low.warn)
        #expect(try WorkflowUx.coverageLine(coverage(#"{"validated":7,"shared":0,"draft":1,"threshold":0,"warn":false}"#)) == "Coverage: 7 validated · 1 draft")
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
        #expect(sheet.confirmLabel == "Save" && !sheet.confirmIsRed)
        sheet.choice = "go"
        #expect(sheet.hint == "Assembling the proof…")
        await sheet.readProof()
        #expect(sheet.proof?.digest == "ab12" && sheet.canConfirm && sheet.reasonLabel == "A note (optional)")
        sheet.choice = "no_go"
        #expect(sheet.hint == "Say why, so the team knows what to change." && sheet.reasonLabel == "Why? (required)")
        sheet.reason = "It crashes"
        #expect(sheet.canConfirm && sheet.confirmLabel == "Say No-go" && sheet.confirmIsRed && !sheet.danger)
        sheet.confirm()
        try await WorkflowSaveTests().wait { !page.saves.busy }
        let sent = try #require(laptop.calls("POST").last)
        #expect(sent.path == "/api/workflows/w1/steps/t1/decide" && sent.header("X-Orcha-Local-Actor") == "h1")
        #expect(sent.body == #"{"choice":"no_go","proof_digest":"ab12","reason":"It crashes"}"#)
        #expect(page.saves.notice?.text == "No-go. The release stops here; nothing reaches a store." && page.sheet == nil)
    }

    /// A Go can release to a store: it never stands next to the proof of an older round.
    @Test func goWaitsForTheProofOfTheNewestRound() async throws {
        let laptop = try await Laptop()
        laptop.task = gate + #","work_revision":3"#
        let (page, sheet) = try await open(laptop)
        sheet.choice = "go"
        await sheet.readProof()
        #expect(sheet.canConfirm)
        // Another step changed the workflow: the proof stays on the screen, and Go waits for the new read.
        laptop.title = "Release 2"
        await page.refresh()
        #expect(sheet.proof != nil && !sheet.canConfirm && sheet.hint == "Assembling the proof…")
        await sheet.readProof()
        #expect(sheet.canConfirm)
        // A new round: the old proof goes at once, also when the new one cannot be read.
        laptop.task = gate + #","work_revision":7"#
        laptop.proofDown = true
        await page.refresh()
        #expect(sheet.proof == nil && !sheet.canConfirm)
        await sheet.readProof()
        #expect(sheet.proof == nil && sheet.proofError != nil && !sheet.canConfirm && sheet.hint == "Read the proof before you say Go.")
        laptop.proofDown = false
        await sheet.readProof()
        #expect(sheet.proof != nil && sheet.proofError == nil && sheet.canConfirm)
    }

    @Test func aFailedReadTakesTheOldProofAway() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        sheet.choice = "go"
        await sheet.readProof()
        laptop.proofDown = true
        laptop.title = "Release 2"
        await page.refresh()
        await sheet.readProof()
        #expect(sheet.proof == nil && sheet.proofError != nil && !sheet.canConfirm)
    }

    /// The page does not follow the work by itself: Go reads the proof again before it goes.
    @Test func goStopsWhenTheProofChangedAfterItWasRead() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        // A QA run ended while the sheet was open: a newer workflow, which this phone did not read yet.
        let known = page.detail?.revision
        laptop.title = "Release 1"
        laptop.proof = #"cd34","unit_only":[{"title":"Sign in"}],"next":""#
        #expect(page.detail?.revision == known)
        sheet.confirm()
        // Nothing is on its way to the server yet: Close stays on.
        #expect(!sheet.locked && !sheet.canConfirm && sheet.hint == "Reading the proof again…")
        try await wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").isEmpty && sheet.stops == 1 && sheet.proofChanged && sheet.proof?.digest == "cd34")
        #expect(sheet.stopLine == WorkflowStepAnswerModel.changedLine)
        // A second tap cannot send a Go for a proof that nobody read.
        #expect(sheet.choice == nil && sheet.confirmLabel == "Save" && !sheet.canConfirm && sheet.hint == "Choose an answer.")
        // The proof changes one more time: the person hears it again.
        sheet.choice = "go"
        laptop.title = "Release 2"
        laptop.proof = #"ef56","unit_only":[{"title":"Sign in"}],"next":""#
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        // Only a step that the sheet does not show moved on: it does not send the person to look for a change.
        #expect(sheet.stopLine == WorkflowStepAnswerModel.movedOnLine)
        #expect(laptop.calls("POST").isEmpty && sheet.stops == 2 && sheet.choice == nil && sheet.proof?.digest == "ef56")
        // The line stays until an answer goes out.
        sheet.choice = "no_go"
        #expect(sheet.proofChanged)
        sheet.choice = "go"
        // The person saw the new proof. Another step changed the workflow, but the proof is the same.
        laptop.title = "Release 3"
        sheet.confirm()
        #expect(sheet.proofChanged)
        try await wait { page.sheet == nil }
        #expect(!sheet.proofChanged)
        #expect(laptop.calls("POST").map(\.body) == [#"{"choice":"go","proof_digest":"ef56"}"#])
    }

    /// A Go that did not go out never stands next to a proof that nobody read: the read failed, the person
    /// closed the sheet and came back, or the server refused, also when the sheet read the same proof while the
    /// Go was on its way.
    @Test(arguments: ["read fails", "keep editing", "refused", "refused after a read"]) func aGoThatDidNotGoIsComparedWithTheNextProof(way: String) async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        /// Go does not go out, and the workflow is newer after it.
        func go(_ proof: String?) async throws {
            sheet.choice = "go"
            await sheet.readProof()
            #expect(sheet.canConfirm)
            let sent = laptop.calls("POST").count
            switch way {
            case "read fails":
                laptop.title += "+"
                laptop.proofDown = true
                sheet.confirm()
                try await wait { !sheet.readsAgain }
                #expect(sheet.proofError != nil && laptop.calls("POST").count == sent)
                laptop.proofDown = false
            case "keep editing":
                laptop.title += "+"
                laptop.hold("GET /api/workflows/w1/proof")
                sheet.confirm()
                try await wait { page.detail?.title == laptop.title }
                sheet.willLeave()
                laptop.open("GET /api/workflows/w1/proof")
                #expect(!sheet.readsAgain && laptop.calls("POST").count == sent)
            default:
                let decide = "POST /api/workflows/w1/steps/t1/decide"
                let late = way == "refused after a read"
                laptop.reply = .refuse
                if late {
                    laptop.title += "+"
                    laptop.hold(decide)
                }
                sheet.confirm()
                try await wait { laptop.calls("POST").count == sent + 1 }
                if late {
                    await sheet.readProof()
                    #expect(page.saves.busy && sheet.choice == "go" && !sheet.proofChanged)
                    laptop.open(decide)
                }
                try await wait { !page.saves.busy }
                laptop.reply = .normal
                laptop.title += "+"
                await page.refresh()
            }
            #expect(sheet.isOpen && sheet.choice == "go")
            if let proof { laptop.proof = proof }
            await sheet.readProof()
        }
        // The next proof is the same: the Go of the person still counts.
        try await go(nil)
        #expect(sheet.choice == "go" && sheet.canConfirm && !sheet.proofChanged)
        try await go(#"cd34","unit_only":[{"title":"Sign in"}],"next":""#)
        #expect(sheet.proof?.digest == "cd34" && sheet.stops == 1 && sheet.stopLine == WorkflowStepAnswerModel.changedLine)
        #expect(sheet.choice == nil && !sheet.canConfirm)
        let sent = laptop.calls("POST").count
        sheet.confirm()
        #expect(!sheet.readsAgain && laptop.calls("POST").count == sent)
        // The person read the new proof: that Go goes.
        sheet.choice = "go"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").last?.body == #"{"choice":"go","proof_digest":"cd34"}"#)
    }

    /// The sheet reads the new proof while Go still reads it: Close, then "Keep editing", must not leave the Go on.
    @Test func closeDuringAGoComparesTheProofThatIsThere() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        sheet.choice = "go"
        await sheet.readProof()
        laptop.title += "+"
        laptop.proof = #"cd34","unit_only":[{"title":"Sign in"}],"next":""#
        laptop.hold("GET /api/workflows/w1/proof")
        let reads = laptop.calls("GET").filter { $0.path.contains("/proof") }.count
        sheet.confirm()
        try await WorkflowSaveTests().wait { laptop.calls("GET").filter { $0.path.contains("/proof") }.count == reads + 1 }
        await sheet.readProof()
        #expect(sheet.readsAgain && sheet.proof?.digest == "cd34" && !sheet.proofChanged)
        sheet.willLeave()
        laptop.open("GET /api/workflows/w1/proof")
        #expect(sheet.proofChanged && sheet.choice == nil && !sheet.canConfirm && page.sheet != nil && laptop.calls("POST").isEmpty)
    }

    /// Close, a swipe down and another answer each stop a Go that still reads the proof.
    @Test func aGoThatStillReadsCanBeStopped() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let wait = WorkflowSaveTests().wait
        func reads() async throws -> (WorkflowPageModel, WorkflowStepAnswerModel) {
            let (page, sheet) = try await open(laptop)
            sheet.choice = "go"
            await sheet.readProof()
            sheet.confirm()
            #expect(sheet.readsAgain && !sheet.locked)
            return (page, sheet)
        }
        // Close, with a typed text: the sheet asks first, and the Go must not go out behind the question.
        let (page, closed) = try await reads()
        closed.reason = "Looks good"
        closed.willLeave()
        #expect(!closed.readsAgain && closed.isOpen)
        await page.refresh()
        await closed.readProof()
        #expect(laptop.calls("POST").isEmpty && closed.isOpen && closed.canConfirm && !closed.proofChanged && closed.proofError == nil)
        // A swipe down.
        let (other, swiped) = try await reads()
        other.sheet = nil
        try await wait { !swiped.readsAgain }
        #expect(laptop.calls("POST").isEmpty && !swiped.isOpen)
        // Another answer: it needs its own tap.
        let (_, changed) = try await reads()
        changed.choice = "no_go"
        changed.reason = "It crashes"
        try await wait { !changed.readsAgain }
        #expect(laptop.calls("POST").isEmpty && changed.isOpen && changed.canConfirm && !changed.proofChanged)
    }

    /// The Go was for the project that was open when the person said it.
    @Test func goStopsWhenAnotherProjectOpensDuringTheRead() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let saves = WorkflowSaveTests()
        let (flows, page) = await saves.open(laptop)
        page.answer(try #require(page.detail?.tasks.first))
        guard case let .action(sheet as WorkflowStepAnswerModel)? = page.sheet else { throw CancellationError() }
        sheet.choice = "go"
        await sheet.readProof()
        let session = page.saves.session
        sheet.confirm()
        await flows.bind(saves.project(laptop.server.base, id: "p2", human: "h9"))
        try await saves.wait { !sheet.readsAgain }
        #expect(page.saves.session != session && page.saves.operation == nil && laptop.calls("POST").isEmpty)
    }

    @Test func goDoesNotGoWhenTheWorkflowCannotBeReadAgain() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (_, sheet) = try await open(laptop)
        sheet.choice = "go"
        await sheet.readProof()
        laptop.lost = true
        sheet.confirm()
        try await WorkflowSaveTests().wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").isEmpty && sheet.proof == nil && sheet.proofError != nil && !sheet.canConfirm)
    }

    /// Go and the page can read the proof at the same time. The last answer counts, also after a failed one.
    @Test func anErrorOfAnotherReadGoesWhenTheProofIsThere() async throws {
        let reads = OSAllocatedUnfairLock(initialState: 0)
        let server = try await StubServer { [gate] request in
            let path = request.path.components(separatedBy: "?")[0]
            if path.hasSuffix("/capability") { return .init(json: #"{"workflow_read":true,"workflow_human_write":true}"#) }
            if path.hasSuffix("/proof") {
                let mine = reads.withLock { $0 += 1; return $0 }
                if mine == 1 { Thread.sleep(forTimeInterval: 0.5) }
                return mine == 2 ? .init(status: 503, json: "{}") : .init(json: #"{"digest":"ab12","platforms":[],"warnings":[]}"#)
            }
            if path.hasSuffix("/workflows") { return .init(json: #"{"workflows":[],"next_cursor":null}"#) }
            return .init(json: #"{"id":"w1","title":"Ship","owner_human_id":"h1","status":"active","revision":12,"semantics_version":2,"capability":{"workflow_read":true,"workflow_human_write":true},"tasks":[{"id":"t1","title":"Build",\#(gate)}],"repeat_groups":[]}"#)
        }
        let api = OrchaApiClient()
        let flows = WorkflowsModel(api: api, store: ContainerStore(defaults: UserDefaults(suiteName: "two-reads-\(UUID().uuidString)")!))
        let project = WorkflowSaveTests().project(server.base)
        await flows.bind(project)
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: api, flows: flows)
        await page.open(in: project)
        page.answer(try #require(page.detail?.tasks.first))
        guard case let .action(sheet as WorkflowStepAnswerModel)? = page.sheet else { throw CancellationError() }
        sheet.choice = "go"
        let slow = Task { await sheet.readProof() }
        try await WorkflowSaveTests().wait { reads.withLock { $0 } == 1 }
        await sheet.readProof()
        #expect(sheet.proof == nil && sheet.proofError != nil)
        await slow.value
        #expect(sheet.proof?.digest == "ab12" && sheet.proofError == nil && sheet.canConfirm)
    }

    @Test func goDoesNotGoWhenTheProofCannotBeReadAgain() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (_, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        laptop.proofDown = true
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").isEmpty && sheet.proof == nil && sheet.proofError != nil && !sheet.proofChanged && !sheet.canConfirm)
    }

    @Test func goDoesNotGoWhenAnotherPersonAnsweredTheGate() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        laptop.task = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").isEmpty && page.sheet == nil && !sheet.proofChanged)
        #expect(page.saves.notice?.text == "This step was already answered. Your Go was not sent.")
    }

    /// Row 491: the person hears who was first, and that their Go did not go. A Go that went shows its own words.
    @Test func theSheetSaysWhoAnsweredFirst() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        let over = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
        laptop.task = over + #","reported_outcome":{"outcome":"no_go","reporter_id":"h2","reporter_kind":"human"}"#
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        // The page knows no names here.
        #expect(page.saves.notice?.text == "This step was already answered. Your Go was not sent.")

        let task = try #require(page.detail?.tasks.first)
        let names = { (id: String) -> String? in ["h2": "Sam"][id] }
        #expect(WorkflowUx.closedLine(task, unsent: "Go", nameOf: names) == "Sam already answered No-go. Your Go was not sent.")
        #expect(WorkflowUx.closedLine(task, unsent: nil, nameOf: names) == "Sam already answered No-go.")
        #expect(WorkflowUx.closedLine(task, unsent: "Go", me: "h1", nameOf: names) == "Sam already answered No-go. Your Go was not sent.")
        #expect(WorkflowUx.closedLine(nil, unsent: "Go", nameOf: names) == "This step does not wait for an answer any more. Your Go was not sent.")
    }

    /// The same person answered on the web, and this phone still shows the step.
    @Test func theSheetSaysYouWhenThePersonAnsweredOnTheWeb() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        laptop.task = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
            + #","reported_outcome":{"outcome":"no_go","reporter_id":"h1","reporter_kind":"human"}"#
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").isEmpty && page.saves.notice?.text == "You already answered No-go. Your Go was not sent.")
    }

    /// Another person was first, and the server refuses this answer: it did not go.
    @Test func aRefusedAnswerSaysWhoWasFirst() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        sheet.choice = "no_go"
        sheet.reason = "The price is wrong."
        laptop.task = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
            + #","reported_outcome":{"outcome":"go","reporter_id":"h1","reporter_kind":"human"}"#
        laptop.reply = .outdated
        sheet.confirm()
        try await WorkflowSaveTests().wait { page.sheet == nil }
        #expect(laptop.calls("POST").count == 1 && page.saves.notice?.text == "You already answered Go.")
    }

    /// The Go got no reply, and the server refuses the retry because another person was first. The next Go is a new one.
    @Test func aGoAfterARefusedRetrySaysWhoWasFirst() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let wait = WorkflowSaveTests().wait
        sheet.choice = "go"
        await sheet.readProof()
        laptop.reply = .fault
        sheet.confirm()
        try await wait { if case .unclear? = page.saves.operation { true } else { false } }
        laptop.task = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
            + #","reported_outcome":{"outcome":"no_go","reporter_id":"h2","reporter_kind":"human"}"#
        laptop.reply = .outdated
        page.saves.retrySame()
        try await wait { if case .refused? = page.saves.operation { true } else { false } }
        #expect(page.sheet != nil && sheet.canConfirm && page.saves.notice == nil)
        let posts = laptop.calls("POST").count
        sheet.confirm()
        try await wait { !sheet.readsAgain }
        #expect(laptop.calls("POST").count == posts && page.sheet == nil)
        #expect(page.saves.notice?.text == "This step was already answered. Your Go was not sent.")
    }

    @Test func anAnswerThatWentShowsNoOtherNotice() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        sheet.choice = "no_go"
        sheet.reason = "The price is wrong."
        laptop.task = gate.replacingOccurrences(of: #""status":"ready""#, with: #""status":"completed""#)
            + #","reported_outcome":{"outcome":"no_go","reporter_id":"h1"}"#
        sheet.confirm()
        try await WorkflowSaveTests().wait { page.sheet == nil && page.saves.operation == nil }
        #expect(page.saves.notice?.text == "No-go. The release stops here; nothing reaches a store.")
    }

    @Test func aDryRunSaysSoAtItsGate() async throws {
        let laptop = try await Laptop()
        laptop.task = gate
        let (page, sheet) = try await open(laptop)
        let real = "Nothing reaches a store or production before you say Go here."
        #expect(page.detail?.dryRun == false && sheet.about == real)
        laptop.more = #","dry_run":true"#
        await page.refresh()
        #expect(page.detail?.dryRun == true && sheet.about == "Dry run: the QA counts are canned; coverage is this project's real Quality data. " + real)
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

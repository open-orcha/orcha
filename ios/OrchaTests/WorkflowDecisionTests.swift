import Foundation
import Testing
@testable import Orcha

/// What waits for the owner of a workflow, in words (the same as on Android).
@Suite struct WorkflowDecisionRulesTests {
    /// Build, then Check in the loop "Build and check" with `rounds` rounds.
    private func workflow(_ wait: String, round: Int = 5, of rounds: Int = 5, reported: String? = "Changes needed",
                          findings: String = #"{"id":"P1","text":"No author check"},{"text":"No test"}"#, note: String = "", group: Bool = true) throws -> WorkflowDto {
        let report = reported.map { #""reported_outcome":{"outcome":"\#($0)","findings":[\#(findings)],"note":"\#(note)"},"# } ?? ""
        let loop = #"{"id":"g","name":"Build and check","member_tasks":["build","check"],"review_task":"check","max_rounds":\#(rounds),"current_round":\#(round)}"#
        return try JSONDecoder().decode(WorkflowDto.self, from: Data("""
        {"id":"w1","title":"Ship","owner_human_id":"h1","semantics_version":2,"repeat_groups":[\(group ? loop : "")],"tasks":[{"id":"build","title":"Build"},
         {"id":"check","title":"Check",\(report)"awaiting_loop_decision":"\(wait)","outcomes":[{"name":"Approved"},{"name":"Changes needed"},{"name":"Unclear"}],
          "routes":[{"outcome":"changes needed","destination":"return","destination_task":"build"},{"outcome":"Unclear","destination":"ask_owner"}]}]}
        """.utf8))
    }

    private func decision(_ w: WorkflowDto) throws -> WorkflowDecisionCase { try #require(WorkflowDecisionCase(w)) }

    @Test func aLoopAtItsLimit() throws {
        let d = try decision(workflow("limit_reached"))
        #expect(d.title == "The loop reached its limit. What should happen?")
        #expect(d.about == "Build and check · 5 of 5 rounds used · last outcome: Changes needed (round 5) · 2 unresolved findings")
        #expect(d.bar == "“Build and check” used all 5 rounds and the last review reported “Changes needed”. No round 6 was started. "
            + "Nothing is lost: every round’s work and review is kept.")
        #expect(d.choices == [.raiseLimit, .reassign, .accept, .stop])
        #expect(d.choices.map { d.label($0, extra: 1) } == ["Allow 1 more round (new maximum 6, 5 used)", "Reassign Build, then allow 1 more round",
                                                           "Accept the work as it is and move on", "Stop the loop"])
        #expect(d.choices.map(d.consequence) == [
            "Round 6 starts with the last review and 2 open findings. Rounds already used stay counted; this never makes the loop unlimited.",
            "Pick who does Build in round 6. The review step stays the same.",
            "Records that you overrode the round-5 review. The original “Changes needed” stays in history beside your decision.",
            "Keeps all 5 rounds. Later steps that depend on the loop are not needed."])
        #expect(d.choices.map { d.action($0, extra: 2) } == ["Allow 2 more rounds", "Reassign and continue", "Accept as it is", "Stop the loop"])
        #expect(d.workerPicker == "Assign Build to" && d.cardsTitle == nil && d.stepLine == nil)
        #expect(d.cards(previous: nil).map(\.title) == ["Still open after round 5"])
        #expect(d.cards(previous: nil).first?.lines == ["P1  No author check", "F2  No test"])
        let bare = try decision(workflow("limit_reached", reported: nil))
        #expect(bare.about == "Build and check · 5 of 5 rounds used" && bare.cards(previous: nil).isEmpty)
        #expect(bare.consequence(.raiseLimit).hasPrefix("Round 6 starts with the last review. "))
        #expect(bare.bar.hasPrefix("“Build and check” used all 5 rounds. No round 6"))
        #expect(try decision(workflow("limit_reached", group: false)).bar == "The loop reached its round limit.")
    }

    @Test func aStalledLoopShowsTheTwoRounds() throws {
        let d = try decision(workflow("stalled", round: 3))
        #expect(d.title == "The loop stopped making progress. What should happen?" && d.choices == [.resume, .reassign, .accept, .stop])
        #expect(d.bar == "“Build and check” is paused: round 3 brought back the same findings on unchanged work, so another round would likely repeat them.")
        #expect(d.label(.reassign, extra: 2) == "Reassign Build and resume" && d.action(.resume, extra: 2) == "Resume round 4")
        #expect(d.consequence(.resume) == "Round 4 starts with the same findings and your note. Rounds remaining: 2.")
        #expect(d.cardsTitle == "Why Embodent paused: rounds 2 and 3 side by side")
        #expect(d.cards(previous: nil).map(\.title) == ["Round 2", "Round 3 · Changes needed"])
        #expect(d.cards(previous: nil).map(\.lines) == [["Reading the round…"], ["The work it reviewed did not change since round 2.", "No author check", "No test"]])
        let round = try JSONDecoder().decode(WorkflowRoundContextDto.self, from: Data("""
        {"group":{"name":"g","round":3,"max_rounds":5,"exit_outcome":"Approved","this_round":{"outcome":"Changes needed","findings":[{"text":"No author check"}]}}}
        """.utf8))
        #expect(d.cards(previous: round.group)[0].title == "Round 2 · Changes needed" && d.cards(previous: round.group)[0].lines == ["No author check"])
    }

    @Test func aStepWithoutAClearNextStep() throws {
        let missing = try decision(workflow("missing_outcome", round: 0, reported: nil, group: false))
        #expect(missing.title == "This step finished without an outcome. What should happen?" && missing.about == "Check")
        #expect(missing.stepLine == "This step was accepted without an outcome." && missing.choices == [.pick, .stop])
        #expect(missing.bar == "Check was accepted without an outcome, so Embodent did not guess what comes next.")
        #expect(missing.consequence(.stop) == "Keeps the finished work. Later steps that depend on the loop are not needed.")
        // The server refuses an outcome whose own rule asks the owner again.
        #expect(missing.outcomes == ["Approved", "Changes needed"])
        let asks = try decision(workflow("ask_owner", reported: "Unclear", note: " A date is not final. ", group: false))
        #expect(asks.title == "This step asks you what happens next" && asks.about == "Check · reported Unclear")
        #expect(asks.stepLine == "This step's rule asks you what happens next. Note: A date is not final.")
        #expect(asks.bar == "Check reported “Unclear”, and its rule asks you what happens next." && asks.cards(previous: nil).isEmpty)
        let other = try decision(workflow("something_new"))
        #expect(other.title == "Decide what happens next" && other.choices.isEmpty && other.action(nil, extra: 2) == "Decide")
        #expect(other.problem(nil, extra: 2, assignee: nil, outcome: nil, note: true) == "Choose what happens next.")
    }

    @Test func eachChoiceSaysWhatIsMissing() throws {
        let d = try decision(workflow("limit_reached", round: 18, of: 18))
        func problem(_ choice: WorkflowDecisionCase.Choice, extra: Int = 2, assignee: String? = nil, outcome: String? = nil, note: Bool = false) -> String? {
            d.problem(choice, extra: extra, assignee: assignee, outcome: outcome, note: note)
        }
        #expect(d.mayAllow(1) && d.mayAllow(2) && !d.mayAllow(3) && !d.mayAllow(0))
        #expect(problem(.raiseLimit) == nil && problem(.raiseLimit, extra: 3) == "Allow between 1 and 2 more rounds (at most 20 in all).")
        #expect(problem(.reassign) == "Choose who takes the step." && problem(.reassign, assignee: "a1") == nil)
        #expect(problem(.pick) == "Choose an outcome." && problem(.pick, outcome: "Approved") == nil && problem(.pick, outcome: "Unclear") != nil)
        #expect(problem(.resume) == "Write the guidance the next round should follow." && problem(.resume, note: true) == nil)
        #expect(problem(.accept) == nil && problem(.stop) == nil)
    }

    /// The server cannot start round 21.
    @Test func aLoopThatUsedAllItsRoundsCanOnlyMoveOnOrStop() throws {
        let d = try decision(workflow("limit_reached", round: 20, of: 20))
        let why = "This loop used all 20 rounds that a loop can have."
        #expect(d.choices.map(d.offReason) == [why, why, nil, nil])
        #expect(d.label(.raiseLimit, extra: 2) == "Allow more rounds" && d.consequence(.raiseLimit) == why && d.consequence(.reassign) == why)
        #expect(d.problem(.raiseLimit, extra: 1, assignee: nil, outcome: nil, note: false) == why)
        #expect(d.problem(.reassign, extra: 1, assignee: "a1", outcome: nil, note: false) == why)
        #expect(d.problem(.accept, extra: 1, assignee: nil, outcome: nil, note: false) == nil)
        let before = try decision(workflow("limit_reached", round: 19, of: 19))
        #expect(before.choices.allSatisfy { before.offReason($0) == nil } && before.mayAllow(1))
    }

    /// The server keeps the wait of the task when the workflow is over, and refuses each decision.
    @Test func aWorkflowThatIsOverAsksForNoDecision() throws {
        for (status, asks) in [("active", true), ("paused", true), ("completed", false), ("cancelled", false)] {
            var w = try workflow("limit_reached")
            w.status = status
            #expect((WorkflowDecisionCase(w) != nil) == asks && (WorkflowDecisionCase(w.tasks[1], in: w) != nil) == asks)
            #expect(NeedsYou.items(tasks: [], requests: [], humanId: "h1", qa: nil, workflows: [w]).isEmpty != asks)
            #expect(WorkflowUx.inputItems(w, tasks: []).isEmpty != asks)
            #expect((WorkflowUx.decisionTag(w) != nil) == asks)
            #expect((WorkflowUx.decisionLine(w.tasks[1], in: w, isOwner: true) != nil) == asks)
        }
    }

    @Test func theChangeHasOnlyTheFieldsOfItsChoice() {
        func body(_ choice: WorkflowDecisionCase.Choice, rounds: Int? = nil, assignee: String? = nil, outcome: String? = nil, note: String = " ") -> String {
            let write = WorkflowWrite.decision("w1", choice, task: "check", maxRounds: rounds, assignee: assignee, outcome: outcome, note: note, revision: 12, key: "k")
            #expect(write.path == "/api/workflows/w1/decisions" && write.operation == "loop_decision")
            return String(decoding: write.body, as: UTF8.self)
        }
        #expect(body(.raiseLimit, rounds: 7) == #"{"expected_revision":12,"idempotency_key":"k","kind":"raise_limit","new_max_rounds":7,"task_id":"check"}"#)
        #expect(body(.resume, note: " Fix both ") == #"{"expected_revision":12,"idempotency_key":"k","kind":"resume_stalled","note":"Fix both","reason":"Fix both","task_id":"check"}"#)
        #expect(body(.reassign, assignee: "a1").contains(#""assignee_id":"a1""#) && body(.pick, outcome: "Approved").contains(#""outcome":"Approved""#))
    }

    @Test func onlyTheOwnerHasItOnHomeAndItIsTheLastRow() throws {
        var w = try workflow("limit_reached")
        var plan = TaskDto(id: "p", title: "Plan")
        plan.status = "needs_verification"
        func items(_ list: [WorkflowDto], human: String? = "h1") -> [NeedsYouItem] {
            NeedsYou.items(tasks: [plan], requests: [], humanId: human, qa: nil, workflows: list)
        }
        #expect(items([w]).map(\.id) == ["verify:p", "workflow:w1"])
        guard case let .decision(found, line)? = items([w]).last else { Issue.record("no row"); return }
        #expect(found.title == "Ship" && line == WorkflowDecisionCase(w)?.bar)
        #expect(items([w], human: "h2").count == 1 && items([w], human: nil).count == 1)
        w.hidden = true
        #expect(items([w]).count == 1)
        w = try workflow("limit_reached")
        w.tasks[1].awaitingLoopDecision = nil
        #expect(items([w]).count == 1)
        // The list in the workflow has it first.
        let input = WorkflowUx.inputItems(try workflow("stalled"), tasks: [])
        #expect(input.map(\.kind) == [.decision] && input[0].kind.label == "Owner decision" && input[0].title == "Check" && input[0].from.isEmpty)
    }
}

/// The decision sheet against a real HTTP answer.
extension WorkflowSaveTests {
    private static let loop = #""outcomes":[{"name":"Approved"}],"reported_outcome":{"outcome":"Changes needed","findings":[{"text":"No test"}]}"#

    private func group(_ round: Int, of rounds: Int = 5) -> String {
        #"[{"id":"g","name":"Loop","review_task":"t1","max_rounds":\#(rounds),"current_round":\#(round)}]"#
    }

    /// The open decision about t1, over the page.
    private func decide(_ laptop: Laptop, _ wait: String, round: Int = 5, human: String = "h1") async throws -> (WorkflowsModel, WorkflowPageModel, WorkflowDecisionModel) {
        laptop.task = #""work_revision":3,"awaiting_loop_decision":"\#(wait)",\#(Self.loop)"#
        laptop.groups = group(round)
        let (flows, page) = await open(laptop, human: human)
        page.decide("t1")
        guard case let .action(sheet)? = page.sheet, let sheet = sheet as? WorkflowDecisionModel else { throw CancellationError() }
        return (flows, page, sheet)
    }

    private func sent(_ laptop: Laptop) -> String { laptop.calls("POST").last?.body ?? "" }

    @Test func theOwnerAllowsMoreRoundsWithoutACheck() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await decide(laptop, "limit_reached")
        #expect(!sheet.checks && !sheet.titleInBar && !sheet.danger && sheet.canConfirm && sheet.choice == .raiseLimit && sheet.extra == 2)
        sheet.more(-1)
        sheet.more(-1)
        #expect(sheet.extra == 1 && sheet.confirmLabel == "Allow 1 more round")
        for _ in 0..<20 { sheet.more(1) }
        #expect(sheet.extra == 15)
        sheet.reason = "Close to done"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.saves.notice?.text == "Decision recorded" && laptop.calls("POST").last?.path == "/api/workflows/w1/decisions")
        #expect(sent(laptop).contains(#""new_max_rounds":20"#) && sent(laptop).contains(#""reason":"Close to done""#) && sent(laptop).contains(#""task_id":"t1""#))
        #expect(page.detail.flatMap(WorkflowDecisionCase.init) == nil)
    }

    @Test func onlyTheOwnerDecides() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await decide(laptop, "limit_reached", human: "h2")
        #expect(sheet.hint == "The workflow owner decides what happens next.")
        sheet.confirm()
        #expect(laptop.calls("POST").isEmpty)
    }

    @Test func eachChoiceSendsWhatItNeeds() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await decide(laptop, "stalled", round: 3)
        #expect(sheet.choice == .resume && sheet.reasonLabel == "Note to the worker" && !sheet.canConfirm)
        // What a person gave for another choice is not sent.
        sheet.assignee = "a2"
        sheet.reason = "Write the test first"
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(sent(laptop).contains(#""note":"Write the test first""#) && !sent(laptop).contains("assignee_id") && !sent(laptop).contains("new_max_rounds"))
        let other = try await Laptop()
        let (_, second, reassign) = try await decide(other, "stalled", round: 3)
        reassign.choice = .reassign
        #expect(reassign.hint == "Choose who takes the step." && reassign.reasonLabel == "Reason (shown in Activity)")
        reassign.assignee = "a2"
        reassign.confirm()
        try await wait { second.sheet == nil }
        #expect(sent(other).contains(#""assignee_id":"a2""#) && sent(other).contains(#""kind":"reassign_continue""#) && !sent(other).contains("note"))
    }

    @Test func stopAsksASecondTime() async throws {
        let laptop = try await Laptop()
        let (_, _, sheet) = try await decide(laptop, "ask_owner")
        #expect(sheet.choice == .pick && sheet.hint == "Choose an outcome.")
        sheet.outcome = "Approved"
        #expect(sheet.canConfirm && !sheet.danger)
        sheet.choice = .stop
        #expect(sheet.canConfirm && sheet.danger && sheet.confirmLabel == "Stop the loop")
    }

    @Test func aRefusedDecisionKeepsTheSheetAndReadsTheWorkflow() async throws {
        let laptop = try await Laptop()
        let (flows, page, sheet) = try await decide(laptop, "limit_reached")
        sheet.reason = "Close to done"
        sheet.more(1)
        // Another person changed something else: the phone still has the old revision.
        laptop.groups = group(5, of: 6)
        laptop.reply = .outdated
        sheet.confirm()
        try await wait { page.detail?.repeatGroups.first?.maxRounds == 6 }
        #expect(flows.saves.operation == .refused("The workflow changed. Refresh and try again.") && page.sheet != nil)
        #expect(sheet.reason == "Close to done" && sheet.extra == 3 && sheet.canConfirm)
        let revision = try #require(page.detail?.revision)
        laptop.reply = .normal
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(sent(laptop).contains(#""expected_revision":\#(revision)"#))
    }

    @Test func aDecisionThatAnotherPersonMadeClosesTheSheet() async throws {
        let laptop = try await Laptop()
        let (_, page, _) = try await decide(laptop, "limit_reached")
        page.openTask = "t1"
        page.decideInTask("t1")
        #expect(page.taskAction is WorkflowDecisionModel)
        laptop.task = #""work_revision":3"#
        await page.refresh()
        #expect(page.sheet == nil && page.taskAction == nil && page.showsTask)
        page.decide("t1")
        #expect(page.sheet == nil)
    }

    /// The server refuses each decision in a cancelled workflow, but still names the wait of the task.
    @Test func aCancelledWorkflowClosesTheSheet() async throws {
        let laptop = try await Laptop()
        let (_, page, _) = try await decide(laptop, "limit_reached")
        laptop.set(status: "cancelled")
        await page.refresh()
        #expect(page.detail?.status == "cancelled" && page.detail?.tasks.first?.awaitingLoopDecision == "limit_reached" && page.sheet == nil)
        page.decide("t1")
        #expect(page.sheet == nil)
    }

    @Test func aLoopWithNoRoundLeftHasNoChoiceYet() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await decide(laptop, "limit_reached", round: 19)
        // One round is left: the sheet starts with a number that the loop can have.
        #expect(sheet.choice == .raiseLimit && sheet.extra == 1 && sheet.canConfirm)
        sheet.assignee = "a2"
        sheet.choice = .reassign
        #expect(sheet.canConfirm)
        laptop.groups = group(20, of: 20)
        await page.refresh()
        #expect(sheet.choice == nil && !sheet.canConfirm && sheet.hint == "Choose what happens next." && sheet.confirmLabel == "Decide")
        sheet.choice = .accept
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(sent(laptop).contains(#""kind":"accept_override""#))
    }

    /// The rows of Home about workflows.
    private func home(_ flows: WorkflowsModel) -> Int {
        NeedsYou.items(tasks: [], requests: [], humanId: "h1", qa: nil, workflows: flows.known).count
    }

    @Test(arguments: WorkflowUx.Filter.allCases) func aPullOnHomeReadsTheWorkflows(_ chip: WorkflowUx.Filter) async throws {
        let laptop = try await Laptop()
        let (flows, _) = await open(laptop)
        await flows.select(chip)
        #expect(home(flows) == 0)
        laptop.task = #""awaiting_loop_decision":"limit_reached""#
        await flows.refreshForHome()
        #expect(home(flows) == 1)
        laptop.set(status: "paused")
        await flows.refreshForHome()
        #expect(home(flows) == 1 && flows.known.map(\.status) == ["paused"])
        laptop.set(status: "cancelled")
        await flows.refreshForHome()
        #expect(home(flows) == 0)
    }

    @Test func theChipOfTheListTakesNoDecisionFromHome() async throws {
        let laptop = try await Laptop()
        laptop.task = #""awaiting_loop_decision":"limit_reached""#
        let (flows, page) = await open(laptop)
        for chip in WorkflowUx.Filter.allCases {
            await flows.select(chip)
            #expect(home(flows) == 1, "\(chip)")
            #expect(flows.shown.count == ([.open, .active, .all].contains(chip) ? 1 : 0), "\(chip)")
        }
        // The row opens its page at once, and a newer copy of the page counts on Home too.
        await flows.select(.completed)
        #expect(flows.loaded.isEmpty && WorkflowPageModel(.init(id: "w1"), api: OrchaApiClient(), flows: flows).detail?.title == "Ship")
        laptop.task = #""work_revision":3"#
        await page.refresh()
        #expect(home(flows) == 0)
    }

    @Test func theAppHasTheRowAlsoWithAChip() async throws {
        let laptop = try await Laptop()
        laptop.task = #""awaiting_loop_decision":"limit_reached""#
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "workflow-home-\(UUID().uuidString)")!))
        model.selectedContainer = project(laptop.server.base)
        await model.workflows.bind(model.selectedContainer)
        await model.workflows.select(.completed)
        #expect(model.needsYouItems.map(\.id) == ["workflow:w1"])
    }

    @Test(arguments: [WorkflowUx.Filter.open, .completed]) func aHiddenWorkflowLeavesHome(_ chip: WorkflowUx.Filter) async throws {
        for pull in [true, false] {
            let laptop = try await Laptop()
            laptop.task = #""awaiting_loop_decision":"limit_reached""#
            let (flows, page) = await open(laptop)
            await flows.select(chip)
            #expect(home(flows) == 1 && flows.known.count == 1)
            laptop.set(status: "active", hidden: true)
            if pull { await flows.refreshForHome() } else { await page.refresh() }
            #expect(flows.known.isEmpty)
        }
    }

    @Test func anotherProjectStartsWithNoRowsOfTheOldOne() async throws {
        let laptop = try await Laptop()
        laptop.task = #""awaiting_loop_decision":"limit_reached""#
        let (flows, _) = await open(laptop)
        await flows.select(.completed)
        #expect(home(flows) == 1)
        await flows.bind(project("http://127.0.0.1:1", id: "p2"))
        #expect(flows.known.isEmpty)
    }

    @Test func aLateAnswerForHomeIsDropped() async throws {
        let laptop = try await Laptop()
        laptop.task = #""awaiting_loop_decision":"limit_reached""#
        let (flows, _) = await open(laptop)
        await flows.select(.completed)
        func lists() -> Int { laptop.calls("GET").filter { $0.path.contains("/workflows?") }.count }
        let before = lists(), gate = laptop.hold("GET /api/containers/p1/workflows", calls: 2)
        let pull = Task { await flows.refreshForHome() }
        gate.signal()
        try await wait { lists() == before + 2 }
        laptop.set(status: "cancelled")
        await flows.select(.all)
        #expect(home(flows) == 0)
        gate.signal()
        await pull.value
        #expect(home(flows) == 0 && flows.known.map(\.status) == ["cancelled"])
    }

    @Test func aChoiceThatIsNotThereAnyMoreIsNotSent() async throws {
        let laptop = try await Laptop()
        let (_, page, sheet) = try await decide(laptop, "limit_reached")
        sheet.choice = .raiseLimit
        laptop.task = laptop.task.replacingOccurrences(of: "limit_reached", with: "stalled")
        await page.refresh()
        #expect(sheet.choice == .resume && sheet.title == "The loop stopped making progress. What should happen?")
    }

    @Test func theRoundBeforeIsReadForAStalledLoop() async throws {
        let laptop = try await Laptop()
        laptop.round = #"{"group":{"name":"Loop","round":3,"max_rounds":5,"exit_outcome":"Approved","this_round":{"outcome":"Changes needed","findings":[{"text":"No test"}]}}}"#
        let (_, page, sheet) = try await decide(laptop, "stalled", round: 3)
        func reads() -> Int { laptop.calls("GET").filter { $0.path == "/api/tasks/t1/round-context" }.count }
        // An answer for older work does not show.
        laptop.hold("GET /api/tasks/t1/round-context")
        let old = Task { await sheet.readRound() }
        try await wait { reads() == 1 }
        laptop.task = laptop.task.replacingOccurrences(of: #""work_revision":3"#, with: #""work_revision":4"#)
        await page.refresh()
        laptop.open("GET /api/tasks/t1/round-context")
        await old.value
        #expect(sheet.previous == nil)
        await sheet.readRound()
        #expect(sheet.previous?.findings == ["No test"] && sheet.previous?.outcome == "Changes needed")
        let limit = try await Laptop()
        let (_, _, plain) = try await decide(limit, "limit_reached")
        await plain.readRound()
        #expect(plain.previous == nil && !limit.calls("GET").contains { $0.path.hasSuffix("/round-context") })
    }
}

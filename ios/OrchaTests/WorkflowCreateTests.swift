import Foundation
import Testing
@testable import Orcha

/// "New workflow" (iPhone parity rows 350 to 354): the draft, what the server gets, the review and the save.
@MainActor @Suite struct WorkflowCreateTests {
    private func draft() -> WorkflowCreateDraft {
        let d = WorkflowCreateDraft(project: "p1", person: "h1")
        d.title = " Ship it "
        d.goal = "iPhone workflows"
        d.steps[0].title = "Build"
        d.steps[0].doneWhen = "Compiles"
        d.steps[0].assignee = "a1"
        d.addStep()
        d.steps[1].title = "Review"
        d.toggle("s1", for: d.steps[1])
        d.toggle(outcome: "Pass", of: d.steps[1])
        d.toggle(outcome: "Changes requested", of: d.steps[1])
        d.route("Pass", of: d.steps[1], to: "exit_group")
        d.route("Changes requested", of: d.steps[1], to: "step", step: "s1")
        return d
    }

    private func text(_ write: WorkflowWrite) -> String { String(decoding: write.body, as: UTF8.self) }

    @Test func theServerGetsTheDraftInItsOwnWords() {
        let d = draft()
        let write = WorkflowWrite.create("p1", d.body, digest: "d1", key: "k")
        #expect(write.path == "/api/containers/p1/workflows" && write.operation == "create" && write.method == "POST" && write.key == "k")
        #expect(text(write) == #"{"execution_mode":"serial","goal":"iPhone workflows","idempotency_key":"k","preview_digest":"d1","semantics_version":2,"#
            + #""tasks":[{"assignee_id":"a1","client_key":"s1","definition_of_done":"Compiles","title":"Build"},"#
            + #"{"client_key":"s2","depends_on":["s1"],"outcomes":[{"name":"Pass"},{"name":"Changes requested"}],"#
            + #""routes":[{"destination":"exit_group","outcome":"Pass"},{"destination":"step","destination_task":"s1","outcome":"Changes requested"}],"title":"Review"}],"#
            + #""title":"Ship it"}"#)
        // An outcome that is off again takes its route with it.
        d.toggle(outcome: "Pass", of: d.steps[1])
        #expect(d.body.tasks[1].routes?.map(\.outcome) == ["Changes requested"])
        // An objective without a title is not sent (as on Android).
        d.addObjective()
        d.addObjective()
        d.objectives[1].title = " Fast "
        #expect(d.body.objectives == [.init(title: "Fast", criteria: "")])
    }

    @Test func aRepeatGroupNeedsAReviewStep() {
        let d = draft()
        d.group = .init()
        d.toggleMember("s1")
        d.toggleMember("s2")
        // Row 468: without its review step the group cannot be saved, so the page does not go on.
        #expect(d.groupNeedsReview && !d.stepsReady)
        d.choose(review: d.steps[1])
        #expect(!d.groupNeedsReview && d.stepsReady)
        #expect(d.body.repeat_groups == [.init(name: "Review loop", member_tasks: ["s1", "s2"], review_task: "s2", exit_outcome: "Pass", max_rounds: 5,
                                               escalation_owner_id: nil, stall_rule: "findings_and_artifact")])
        d.rounds(-9)
        #expect(d.group?.maxRounds == 1)
        d.rounds(40)
        #expect(d.group?.maxRounds == 20)
        d.group?.stopsEarly = false
        #expect(d.body.repeat_groups?.first?.stall_rule == "off")
        // A removed step leaves the group; as the review step it leaves that place empty.
        d.remove(d.steps[1])
        #expect(d.group?.members == ["s1"] && d.group?.review == nil)
        #expect(d.groupNeedsReview && !d.stepsReady)
        d.group = nil
        #expect(d.stepsReady)
    }

    @Test func aStepSaysWhyItCannotWaitForAnother() {
        let d = draft()
        #expect(d.hasDependents(d.steps[0]) && d.reason(d.steps[0], "s2") == "Would create a cycle")
        d.remove(d.steps[0])
        #expect(d.steps.count == 2)
        for _ in 0..<4 { d.addStep() }
        #expect(d.steps.map(\.id) == ["s1", "s2", "s3", "s4", "s5", "s6"])
        for other in ["s3", "s4", "s5"] { d.toggle(other, for: d.steps[1]) }
        #expect(d.steps[1].dependsOn == ["s1", "s3", "s4"] && d.reason(d.steps[1], "s5") == "At most 3 prerequisites")
        #expect(d.reason(d.steps[1], "s1") == nil)
        #expect(d.steps[4].name == "Untitled step")
    }

    @Test func outcomesHaveALimitAndNoDoubles() {
        let d = draft()
        d.add(outcome: "  Pass ", to: d.steps[1])
        d.add(outcome: "  ", to: d.steps[1])
        #expect(d.steps[1].outcomes == ["Pass", "Changes requested"])
        for n in 1...9 { d.add(outcome: "Own \(n)", to: d.steps[1]) }
        #expect(d.steps[1].outcomes.count == 8 && d.steps[1].routes.count == 8)
        #expect(d.label(d.steps[1].routes[1]) == "A step…: Build" && d.label(d.steps[1].routes[2]) == "Next step")
        #expect(d.label(.init(outcome: "x", destination: "step", step: "gone")) == "A step…: ?")
    }

    @Test func aPageGoesOnOnlyWhenItIsFilledIn() {
        let d = WorkflowCreateDraft(project: "p1", person: "h1")
        #expect(!d.goalReady && !d.stepsReady)
        d.title = "A"
        d.goal = " \n"
        #expect(!d.goalReady)
        d.goal = String(repeating: "g", count: 5000)
        #expect(d.goalReady && d.goal.count == 4000)
        d.steps[0].title = String(repeating: "t", count: 300)
        #expect(d.stepsReady && d.steps[0].title.count == 200)
        d.addStep()
        #expect(!d.stepsReady)
    }

    // MARK: with a laptop

    private func open(_ laptop: Laptop) async -> WorkflowsModel {
        let flows = WorkflowsModel(api: OrchaApiClient(), store: ContainerStore(defaults: UserDefaults(suiteName: "create-\(UUID().uuidString)")!))
        await flows.bind(project(laptop))
        return flows
    }

    private func project(_ laptop: Laptop, human: String? = "h1", id: String = "p1") -> StoredContainer {
        StoredContainer(id: id, displayName: "P", baseUrl: laptop.server.base, humanAgentId: human, humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
    }

    private func wait(_ done: () -> Bool) async throws {
        for _ in 0..<300 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(done())
    }

    private func filled(_ flows: WorkflowsModel) throws -> WorkflowCreateDraft {
        let d = try #require(flows.openDraft(in: flows.container))
        d.title = "Ship"
        d.goal = "G"
        d.steps[0].title = "Build"
        return d
    }

    @Test func theDraftIsKeptForItsProjectAndPersonOnly() async throws {
        let laptop = try await Laptop(), flows = await open(laptop)
        let d = try filled(flows)
        #expect(flows.openDraft(in: flows.container) === d)
        #expect(flows.openDraft(in: nil) == nil)
        let other = flows.openDraft(in: project(laptop, human: "h2"))
        #expect(other !== d && other?.title.isEmpty == true)
        flows.discard(try #require(other))
        #expect(flows.openDraft(in: project(laptop, human: "h2")) !== other)
    }

    @Test func aRefusedReviewSaysWhyAndNothingCanBeSaved() async throws {
        let laptop = try await Laptop(), flows = await open(laptop)
        let d = try filled(flows)
        laptop.draftFault = "A step needs an outcome that sends work back."
        await flows.review(d)
        #expect(d.problem == "A step needs an outcome that sends work back." && !d.reviewed && !d.reviewing)
        flows.save(d) { _ in Issue.record("saved") }
        #expect(!flows.saves.busy && !laptop.calls("POST").contains { $0.path.hasSuffix("/workflows") })
        laptop.draftFault = nil
        await flows.review(d)
        #expect(d.problem == nil && d.reviewed && d.preview?.previewDigest == "d1")
        // A change makes the review void; the same draft again is the reviewed one.
        d.goal = "H"
        #expect(!d.reviewed)
        d.goal = "G"
        #expect(d.reviewed)
    }

    @Test func theSaveSendsTheReviewedDraftAndOpensTheWorkflow() async throws {
        let laptop = try await Laptop(), flows = await open(laptop)
        let d = try filled(flows)
        await flows.review(d)
        var opened: String?
        flows.save(d) { opened = $0.id }
        #expect(flows.saves.operation == .sending("Save workflow"))
        try await wait { opened != nil }
        let posts = laptop.calls("POST")
        #expect(posts.map(\.path) == ["/api/containers/p1/workflows/preview", "/api/containers/p1/workflows"])
        #expect(posts[1].body.contains(#""preview_digest":"d1""#) && posts[1].body.contains(#""idempotency_key":"\#(d.key)""#))
        #expect(!posts[0].body.contains("idempotency_key") && posts[1].header("X-Orcha-Local-Actor") == "h1")
        #expect(opened == "w1" && flows.saves.notice?.text == "Workflow saved")
        #expect(flows.openDraft(in: flows.container) !== d)
    }

    @Test func aRefusedSaveKeepsTheDraft() async throws {
        let laptop = try await Laptop(), flows = await open(laptop)
        let d = try filled(flows)
        await flows.review(d)
        laptop.reply = .refuse
        flows.save(d) { _ in Issue.record("saved") }
        try await wait { !flows.saves.busy }
        #expect(flows.saves.operation == .refused("The workflow changed.") && flows.openDraft(in: flows.container) === d && d.reviewed)
    }
}

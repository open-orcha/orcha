import CoreGraphics
import Foundation
import Testing
@testable import Orcha

/// The workflow page: the words of its four parts (the same as Android's `WorkflowLogic`), the
/// places in the graph, and the page model against a real HTTP answer.
@Suite struct WorkflowPageRulesTests {
    /// "Build" and "Review" repeat; "Notes" comes after them; "Old" was not selected.
    static let json = """
    {"id":"w1","title":"Ship comments","goal":"People can comment.","owner_human_id":"h1","status":"active",
     "launch_enabled":true,"semantics_version":2,"turns_used":12,"turn_allowance":40,"round_limit":5,"limit_reached":false,
     "goal_revision":2,"goal_accepted_revision":1,
     "capability":{"workflow_read":true,"workflow_human_write":false,"reason":"workflow_owner_required"},
     "progress":{"accepted":1,"total":4,"objectives_accepted":1,"objectives_total":2},
     "tasks":[
      {"id":"plan","title":"Plan","status":"completed","autonomy":"off","display_state":{"label":"Accepted"},"assignee_ids":["a1"]},
      {"id":"build","title":"Build","status":"in_progress","autonomy":"on","display_state":{"label":"Running"},"depends_on":["plan"],"round":2,"repeat_group_id":"g1"},
      {"id":"review","title":"Review","status":"not_ready","display_state":{"label":"Waiting for Build"},"depends_on":["build"],
       "blockers":[{"code":"prerequisite","message":"Waiting for Build.","task_id":"build"}],
       "routes":[{"outcome":"Passed","destination":"next"},{"outcome":"Changes needed","destination":"return","destination_task":"build"},
                 {"outcome":"Unclear","destination":"ask_owner"}]},
      {"id":"notes","title":"Notes","status":"not_ready","display_state":{"label":"Waiting for Review"},"depends_on":["review"]},
      {"id":"old","title":"Old","status":"ready","display_state":{"label":"Not selected"},"route_state":"not_selected","repeat_group_id":"g1"}],
     "repeat_groups":[{"id":"g1","name":"Build and review","member_tasks":["build"],"review_task":"review","exit_outcome":"Passed",
       "max_rounds":5,"current_round":2,"state":"open","escalation_owner_id":null}],
     "review_rounds":[
      {"id":"r1","round_number":1,"outcome":"changes_requested","review_task_id":"review","review_work_revision":1,"reviewed_task_id":"build",
       "reviewed_work_revision":1,"reviewed_artifact":{"evidence_set_id":"e1","items":[
         {"item_id":"i1","deliverable_id":"d1","deliverable_version":2,"sha256":"9f3a1c0b77"},{"item_id":"i2","deliverable_id":"d2","deliverable_version":1,"sha256":"51c0de77aa"}]},
       "correction_task_id":"build","resolved_by_owner":"h1","resolved_reason":"Good enough."}]}
    """

    static func workflow(_ text: String = json) throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data(text.utf8))
    }

    private func titles(_ w: WorkflowDto) -> (String?) -> String? { { id in w.tasks.first { $0.id == id }?.title } }

    @Test func theHeaderSaysWhatIsAcceptedAndIfTheGoalIs() throws {
        var w = try Self.workflow()
        #expect(WorkflowUx.progressText(w.progress) == "1/4 tasks · 1/2 objectives")
        #expect(!WorkflowUx.goalAccepted(w))
        w.goalAcceptedRevision = 2
        #expect(WorkflowUx.goalAccepted(w))
        #expect(WorkflowPagePart.allCases.map { $0.label(w) } == ["Tasks 5", "Route", "Review 1/5", "Activity"])
        let bare = try Self.workflow(#"{"id":"w2"}"#)
        #expect(bare.semanticsVersion == 1 && bare.reviewRounds.isEmpty && bare.capability.reason == nil)
    }

    @Test func theReadOnlyReasonIsTheProjectsFirstThenTheWorkflows() throws {
        let w = try Self.workflow()
        var project = WorkflowCapabilityDto()
        project.workflowHumanWrite = true
        func reason(_ project: WorkflowCapabilityDto?, human: Bool = true) -> String? {
            WorkflowUx.readOnlyReason(project: project, workflow: w.capability, hasHuman: human)
        }
        #expect(reason(project) == "Only this workflow’s owner can make these changes.")
        #expect(reason(nil) == "Only this workflow’s owner can make these changes.")
        #expect(reason(project, human: false) == "Choose a current human member of this project to change workflows.")
        project.workflowHumanWrite = false
        project.reason = "verified_sign_in_required"
        #expect(reason(project)?.hasPrefix("Sign in as a current human member") == true)
        #expect(reason(project, human: false) == reason(project))
        project.reason = "something_new"
        #expect(reason(project) == "You do not have permission to change workflows on this connection.")
        var own = WorkflowCapabilityDto()
        own.workflowHumanWrite = true
        #expect(WorkflowUx.readOnlyReason(project: own, workflow: own, hasHuman: true) == nil)
    }

    @Test func tasksOfARepeatGroupShareABracketAndANotSelectedTaskStaysOutside() throws {
        let w = try Self.workflow()
        #expect(WorkflowUx.grouped(w.tasks, groups: w.repeatGroups).map(\.id) == ["t:plan", "g:g1:build", "t:notes", "t:old"])
        guard case let .loop(group, members) = WorkflowUx.grouped(w.tasks, groups: w.repeatGroups)[1] else {
            Issue.record("no bracket")
            return
        }
        #expect(members.map(\.id) == ["build", "review"])
        #expect(WorkflowUx.loopSentence(group, reviewTitle: "Review", ownerName: "Kedar")
            == "Round 2 of 5 · exits when Review reports Passed · then asks Kedar")
        #expect(WorkflowUx.roundDots(group) == [.done, .current, .remaining, .remaining, .remaining])
        var first = group
        first.currentRound = 0
        #expect(WorkflowUx.loopSentence(first, reviewTitle: nil, ownerName: nil)
            == "Up to 5 rounds · exits when the review reports Passed · then asks the owner")
        #expect(WorkflowUx.roundDots(first).allSatisfy { $0 == .remaining })
    }

    @Test func theStatusLineIsTheServersWordsInOrder() throws {
        let w = try Self.workflow()
        let name: (String?) -> String? = { $0 == "h1" ? "Kedar" : nil }
        #expect(WorkflowUx.statusLine(w.tasks[1], nameOf: name) == "Running · Round 2")
        #expect(WorkflowUx.statusLine(w.tasks[2], nameOf: name) == "Waiting for Build")
        // The first blocker that says more than the state; none on a task that is over or has its turn.
        var held = w.tasks[2]
        held.blockers.append(.init(code: "human_hold", message: "Kedar holds this task. "))
        #expect(WorkflowUx.statusLine(held, nameOf: name) == "Waiting for Build · Kedar holds this task")
        held.status = "completed"
        #expect(WorkflowUx.statusLine(held, nameOf: name) == "Waiting for Build")
        held.status = "ready"
        held.blockers = [.init(code: "task_not_waiting", message: "The task does not wait."), .init(code: "reservation_live", message: "A worker has it."), .init()]
        #expect(WorkflowUx.statusLine(held, nameOf: name) == "Waiting for Build")
        // Row 498: the task sheet and the task page list the same blockers.
        #expect(WorkflowUx.heldBy(held).map(\.code) == [""])
        held.blockers += [.init(code: "human_hold", message: "Kedar holds this task.")]
        #expect(WorkflowUx.heldBy(held).map(\.code) == ["", "human_hold"])
        for status in ["completed", "cancelled"] {
            held.status = status
            #expect(WorkflowUx.heldBy(held).isEmpty)
        }
        var t = w.tasks[1]
        t.displayState.releaseAvailableAt = "2026-12-23T14:05:09.123456+00:00"
        t.withdrawnAt = "2026-12-23T14:05:09+00:00"
        t.withdrawnBy = "h1"
        let paris = try #require(TimeZone(identifier: "Europe/Paris"))
        #expect(WorkflowUx.statusLine(t, timeZone: paris, nameOf: name)
            == "Running · Round 2 · Release lost worker becomes available at 15:05 · Withdrawn by Kedar")
        #expect(WorkflowUx.clock("soon") == "soon")
        #expect(WorkflowUx.taskTags(w.tasks[1]).map(\.text) == ["Autonomy ON"])
        #expect(WorkflowUx.taskTags(w.tasks[4]).map(\.text) == ["Autonomy OFF", "Not selected"])
        t.displayState.listWarning = true
        #expect(WorkflowUx.taskTags(t).map(\.text) == ["Autonomy ON", "Check this task"])
    }

    @Test func theRouteSaysWhatATaskNeedsWhatNeedsItAndWhereEachOutcomeGoes() throws {
        let w = try Self.workflow()
        #expect(w.tasks.map { WorkflowUx.dependsLine($0, all: w.tasks) } == [
            "Needed by Build", "Depends on Plan · Needed by Review", "Depends on Build · Needed by Notes",
            "Depends on Review", "No prerequisites",
        ])
        let lines = w.tasks[2].routes.map { WorkflowUx.routeSentence($0, titleOf: titles(w)) }
        #expect(lines == ["Passed → next step", "Changes needed ↺ Build (round)", "Unclear → ask the owner"])
        #expect(WorkflowUx.spokenRoute(lines[1]) == "Changes needed returns to Build (round)")
        func say(_ destination: String, _ task: String? = nil) -> String {
            WorkflowUx.routeSentence(WorkflowRouteDto(outcome: "X", destination: destination, destinationTask: task), titleOf: titles(w))
        }
        #expect([say("step", "notes"), say("step", "gone"), say("return"), say("exit_group"), say("stop"), say("later")] == [
            "X → Notes", "X → a step", "X ↺ an earlier step (round)", "X → leave the repeat group", "X → end of route", "X → later",
        ])
    }

    @Test func aRoundCardNamesTheTasksTheFilesAndTheOwnersDecision() throws {
        let w = try Self.workflow()
        #expect(WorkflowUx.roundLines(w.reviewRounds[0], titleOf: titles(w)).map(\.text) == [
            "Review: Review · revision 1", "Reviewed: Build · revision 1", "Files: v2 · 9f3a1c0b, v1 · 51c0de77",
            "Correction: Build", "Resolved by owner decision: Good enough.",
        ])
        let bare = try JSONDecoder().decode(WorkflowReviewRoundDto.self, from: Data(#"{"id":"r","round_number":3,"review_task_id":"gone"}"#.utf8))
        #expect(WorkflowUx.roundLines(bare, titleOf: titles(w)).map(\.text) == ["Review: a task"])
    }

    @Test func anActivityEntryReadsAsWhoWhatWhichTaskAndWhy() throws {
        let w = try Self.workflow()
        func entry(_ detail: String) throws -> WorkflowActivityDto {
            try JSONDecoder().decode(WorkflowActivityDto.self, from: Data("""
            {"id":"a","task_id":"build","actor_alias":"Ethan","actor_kind":"ai","event":"review_round.recorded","detail":\(detail),"created_at":"2026-12-23T10:00:00Z"}
            """.utf8))
        }
        let full = try entry(#"{"note":"Second look","reason":"Not done","warning":null,"supplier":" ","revision":3,"tasks":["x"]}"#)
        #expect(WorkflowUx.activityLine(full, titleOf: titles(w)) == "Ethan · Review round recorded · Build")
        #expect(full.detail?.lines == ["Not done", "Second look"])
        #expect(try entry("{}").detail?.lines == [])
        #expect(try entry("null").detail == nil)

        // VoiceOver: "agent" for the mark on the picture, and the age in words.
        let now = try #require(MobileUx.parseInstant("2026-12-23T10:12:30Z"))
        func spoken(_ a: WorkflowActivityDto) -> String { WorkflowUx.spokenActivity(a, line: "Ethan · Task started", now: now) }
        #expect(spoken(full) == "agent Ethan · Task started, Not done · Second look, 12 minutes ago")
        var human = try entry("{}")
        human.actorKind = "human"
        #expect(spoken(human) == "Ethan · Task started, 12 minutes ago")
        let ages = ["2026-12-23T10:12:00Z", "2026-12-23T10:11:00Z", "2026-12-23T09:10:00Z", "2026-12-23T07:00:00Z", "2026-12-21T07:00:00Z", "soon"]
        #expect(ages.map { WorkflowUx.spokenAge($0, now: now) } == ["just now", "1 minute ago", "1 hour ago", "3 hours ago", "2 days ago", ""])
    }

    @Test func theGraphPutsATaskOneColumnAfterTheLastTaskItNeeds() throws {
        let w = try Self.workflow()
        let nodes = WorkflowGraphLayout.nodes(w.tasks)
        #expect(nodes.map(\.column) == [0, 1, 2, 3, 0])
        #expect(nodes.map(\.row) == [0, 0, 0, 0, 1])
        #expect(WorkflowGraphLayout.frame(nodes[1]) == CGRect(x: 226, y: 16, width: 150, height: 52))
        #expect(WorkflowGraphLayout.linked(to: "build", in: w.tasks) == ["plan", "review"])
        // A circle, which the server does not allow, does not hang the app.
        var circle = w.tasks
        circle[0].dependsOn = ["notes"]
        #expect(WorkflowGraphLayout.nodes(circle).count == 5)
        #expect(WorkflowGraphLayout.nodes([]).isEmpty)
    }

    @Test func theGraphZoomsAroundTheFingersAndIsNeverLost() {
        // One long row, and one more box under its first box.
        let boxes = [CGRect(x: 16, y: 16, width: 150, height: 52), CGRect(x: 226, y: 16, width: 150, height: 52),
                     CGRect(x: 16, y: 92, width: 150, height: 52)]
        let panel = CGSize(width: 360, height: 360)
        var camera = WorkflowGraphCamera()
        let finger = CGPoint(x: 100, y: 50)
        camera.zoom(by: 2, around: finger, boxes: boxes, panel: panel)
        #expect(camera.scale == 2 && camera.drawingPoint(finger) == finger)
        camera.zoom(by: 10, around: finger, boxes: boxes, panel: panel)
        #expect(camera.scale == 3)
        camera.zoom(by: 0.01, around: finger, boxes: boxes, panel: panel)
        #expect(camera.scale == 0.4)

        // However far a finger goes, 44 pt of a box stays in the panel, also where the drawing has a gap.
        let inSight = CGRect(x: 43, y: 43, width: 274, height: 274)
        for far in [CGPoint(x: -9000, y: 9000), CGPoint(x: 9000, y: -9000), CGPoint(x: -300, y: -120), CGPoint(x: 0, y: -9000)] {
            var moved = camera
            moved.pan(by: far, boxes: boxes, panel: panel)
            #expect(boxes.contains { moved.placed($0).intersects(inSight) }, "\(far)")
        }
        // A small drag is not changed, and no box is no problem.
        var moved = WorkflowGraphCamera()
        moved.pan(by: CGPoint(x: -20, y: 30), boxes: boxes, panel: panel)
        #expect(moved.offset == CGPoint(x: -20, y: 30))
        moved.pan(by: CGPoint(x: 5, y: 5), boxes: [], panel: panel)
        #expect(moved.offset == CGPoint(x: -15, y: 35))
    }
}

@MainActor @Suite struct WorkflowPageModelTests {
    private func parts() -> (OrchaApiClient, WorkflowsModel) {
        let api = OrchaApiClient()
        let defaults = UserDefaults(suiteName: "workflow-page-\(UUID().uuidString)")!
        return (api, WorkflowsModel(api: api, store: ContainerStore(defaults: defaults)))
    }

    private func page() -> WorkflowPageModel {
        let (api, flows) = parts()
        return WorkflowPageModel(WorkflowPlace(id: "w1"), api: api, flows: flows)
    }

    private func project(_ base: String) -> StoredContainer {
        StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: "h1", humanAlias: nil,
                        pairingToken: nil, remoteBaseUrl: nil)
    }

    private nonisolated static func entries(_ ids: [String], next: Bool) -> String {
        let rows = ids.map { #"{"id":"\#($0)","event":"task.started","actor_alias":"A"}"# }.joined(separator: ",")
        return #"{"activity":[\#(rows)],"next_before_at":\#(next ? "\"2026-12-23T10:00:00+00:00\"" : "null"),"next_before_id":\#(next ? "\"b\"" : "null")}"#
    }

    @Test func aPageFromTheListShowsTheCardsDataAtOnceAndGivesTheListItsNewerCopy() async throws {
        let server = try await StubServer { request in
            if request.path.hasSuffix("/capability") { return .init(json: #"{"workflow_read":true,"workflow_human_write":true}"#) }
            if request.path == "/api/workflows/w1" { return .init(json: WorkflowPageRulesTests.json) }
            return .init(json: WorkflowListRulesTests.page([#"{"id":"w1","title":"Old title"}"#]))
        }
        let (api, flows) = parts()
        await flows.bind(project(server.base))
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: api, flows: flows)
        #expect(page.detail?.title == "Old title")
        await page.open(in: project(server.base))
        #expect(page.detail?.title == "Ship comments" && !page.stale && page.error == nil)
        #expect(flows.loaded.map(\.title) == ["Ship comments"])
        #expect(page.readOnlyReason(hasHuman: true) == "Only this workflow’s owner can make these changes.")
        #expect(server.requests.last?.header("X-Orcha-Local-Actor") == "h1")
        // Coming back to the page does not read again.
        let count = server.requests.count
        await page.open(in: project(server.base))
        #expect(server.requests.count == count)
    }

    @Test func aFirstReadThatFailsIsAnErrorAndALaterOneKeepsThePage() async throws {
        let broken = PageFlag(true)
        let server = try await StubServer { _ in
            broken.isOn ? .init(status: 404, json: #"{"detail":"Workflow not found."}"#) : .init(json: WorkflowPageRulesTests.json)
        }
        let page = page()
        await page.open(in: project(server.base))
        #expect(page.detail == nil && page.error == "Workflow not found." && !page.stale)
        broken.isOn = false
        await page.refresh()
        #expect(page.detail?.id == "w1" && page.error == nil)
        broken.isOn = true
        await page.refresh()
        #expect(page.detail?.id == "w1" && page.stale)
        broken.isOn = false
        await page.refresh()
        #expect(!page.stale)
    }

    @Test func theOtherAddressOfTheProjectRepairsAFailedRead() async throws {
        let server = try await StubServer { _ in .init(json: WorkflowPageRulesTests.json) }
        let page = page()
        await page.open(in: project("http://127.0.0.1:1"))
        #expect(page.error == "Could not reach Embodent. Check your connection and try again.")
        await page.open(in: project(server.base))
        #expect(page.detail?.id == "w1" && page.error == nil)
    }

    @Test func aReadThatStillWaitsForTheOldAddressRunsAgainOnTheNewOne() async throws {
        let old = try await StubServer { _ in
            Thread.sleep(forTimeInterval: 0.4)
            return .init(status: 500)
        }
        let new = try await StubServer { _ in .init(json: WorkflowPageRulesTests.json) }
        let page = page()
        async let first: Void = page.open(in: project(old.base))
        try await Task.sleep(for: .milliseconds(100))
        await page.open(in: project(new.base))
        await first
        #expect(page.detail?.id == "w1" && page.error == nil && !page.stale)
        #expect(new.requests.count == 1)
    }

    /// The project page can open before the first project data names the person.
    @Test func theOwnerIsNotToldThatOnlyTheOwnerCanChangeIt() async throws {
        let server = try await StubServer { request in
            let known = request.header("X-Orcha-Local-Actor") == "h1"
            return .init(json: #"{"id":"w1","capability":{"workflow_read":true,"workflow_human_write":\#(known),"reason":\#(known ? "null" : "\"workflow_owner_required\"")}}"#)
        }
        let page = page()
        var project = project(server.base)
        project.humanAgentId = nil
        await page.open(in: project)
        #expect(page.readOnlyReason(hasHuman: false) == "Choose a current human member of this project to change workflows.")
        project.humanAgentId = "h1"
        await page.open(in: project)
        #expect(page.readOnlyReason(hasHuman: true) == nil)
        #expect(server.requests.count == 2)
    }

    @Test func pairingAnotherProjectClosesTheOpenPage() async throws {
        let server = try await StubServer { request in
            if request.path == "/api/containers" { return .init(json: #"{"containers":[{"id":"b","name":"B","status":"active"}]}"#) }
            return .init(json: #"{"container":{"id":"b","name":"B","status":"active"},"agents":[{"id":"h1","alias":"Kedar","kind":"human"}],"tasks":[],"requests":[]}"#)
        }
        let name = "workflow-page-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = AppModel(store: ContainerStore(defaults: defaults))
        defer { model.closeWorkspace() }
        model.workflowsPath = [.workflow(WorkflowPlace(id: "w1"))]
        // The address form of the pairing code, as the app reads it from a camera.
        let base = server.base.replacingOccurrences(of: "127.0.0.1", with: "0.0.0.0")
        #expect(await model.connect(#"{"kind":"orcha-pair","v":1,"baseUrl":"\#(base)","containerId":"b","humanAgentId":"h1"}"#))
        #expect(model.selectedContainer?.id == "b" && model.workflowsPath.isEmpty)
    }

    @Test func aLateActivityAnswerOfTheOldAddressIsDropped() async throws {
        let old = try await StubServer { request in
            guard request.path.contains("/activity") else { return .init(json: WorkflowPageRulesTests.json) }
            Thread.sleep(forTimeInterval: 0.4)
            return .init(json: Self.entries(["old"], next: false))
        }
        let new = try await StubServer { request in
            .init(json: request.path.contains("/activity") ? Self.entries(["new"], next: false) : WorkflowPageRulesTests.json)
        }
        let page = page()
        await page.open(in: project(old.base))
        page.choose(.activity)
        try await Task.sleep(for: .milliseconds(100))
        await page.open(in: project(new.base))
        try await Task.sleep(for: .milliseconds(500))
        #expect(page.activity.map(\.id) == ["new"] && !page.activityLoading && page.activityError == nil)
    }

    @Test func activityLoadsWhenItsPartOpensAndPagesBack() async throws {
        let broken = PageFlag(false)
        let server = try await StubServer { request in
            guard request.path.contains("/activity") else { return .init(json: WorkflowPageRulesTests.json) }
            if broken.isOn { return .init(status: 500) }
            return .init(json: request.path.contains("before_at") ? Self.entries(["b", "c"], next: false) : Self.entries(["a", "b"], next: true))
        }
        let page = page()
        await page.open(in: project(server.base))
        #expect(server.requests.count == 1)
        page.choose(.activity)
        while page.activity.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        #expect(page.activity.map(\.id) == ["a", "b"] && page.activityNext != nil)

        broken.isOn = true
        await page.loadEarlierActivity()
        #expect(page.activity.count == 2 && page.activityError == "Embodent could not complete this request." && !page.activityLoading)
        broken.isOn = false
        await page.loadEarlierActivity()
        #expect(page.activity.map(\.id) == ["a", "b", "c"] && page.activityNext == nil && page.activityError == nil)
        // The time of the earlier page keeps its "+" in the address.
        #expect(server.requests.last?.path
            == "/api/workflows/w1/activity?before_at=2026-12-23T10%3A00%3A00%2B00%3A00&before_id=b&limit=50")

        // Other parts keep the entries; a refresh of this part starts from the newest page.
        page.choose(.tasks)
        page.choose(.activity)
        await page.refresh()
        #expect(page.activity.map(\.id) == ["a", "b"])
    }
}

/// A value a test changes while the stub server reads it on its own queue.
private final class PageFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Bool
    init(_ value: Bool) { stored = value }
    var isOn: Bool {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }
}

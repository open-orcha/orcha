import SwiftUI
import Testing
@testable import Orcha

/// One task of a workflow: the texts of its sheet and of the Workflow section of the task page
/// (the same as Android's), the links to workflows in messages, and the models against real HTTP.
@Suite struct WorkflowTaskRulesTests {
    private func task(_ json: String) throws -> WorkflowTaskDto {
        try JSONDecoder().decode(WorkflowTaskDto.self, from: Data(json.utf8))
    }

    private static let accepted = """
    {"id":"build","title":"Build","status":"completed","autonomy":"on","work_revision":3,"display_state":{"label":"Accepted"},
     "acceptance":{"id":"x","work_revision":3,"actor_id":"h1","actor_kind":"human","actor_alias":"Kedar","autonomy_at_acceptance":"off",
      "autonomy_revision":1,"acceptance_source":"human_review","evidence_set_id":"e1","accepted_at":"2026-12-23T10:00:00+00:00",
      "evidence_items":[{"item_id":"i","deliverable_id":"d","deliverable_version":2,"sha256":"9f3a1c0b77","storage_state":"missing_after_restore",
        "captured_by_alias":"Code Reviewer"},{"item_id":"i2","deliverable_id":"d2","deliverable_version":1,"sha256":"51c0de77aa"}]}}
    """

    @Test func theAcceptanceRecordSaysWhoWhatAndWhen() throws {
        let t = try task(Self.accepted)
        let a = try #require(t.acceptance)
        let at = try #require(MobileUx.parseInstant("2026-12-23T12:00:05+00:00"))
        #expect(WorkflowUx.acceptedLine(a, now: at) == "Accepted by Kedar (human) · revision 3 · 2h ago")
        #expect(WorkflowUx.acceptedLine(a, now: at.addingTimeInterval(-7200)) == "Accepted by Kedar (human) · revision 3 · just now")
        #expect(WorkflowUx.acceptedAutonomyLine(a) == "Autonomy at acceptance: OFF · human review")
        #expect(a.evidenceItems.map(WorkflowUx.acceptedFileLine)
            == ["v2 · 9f3a1c0b · missing after restore · by Code Reviewer", "v1 · 51c0de77"])
        #expect(WorkflowUx.authorityLine(t).hasPrefix("Task authority: Autonomy ON — the agent acts"))
    }

    @Test func theTaskPageSaysIfThisRevisionIsAccepted() throws {
        var t = try task(Self.accepted)
        #expect(WorkflowUx.acceptanceStatus(t) == "Accepted by Kedar")
        t.acceptance?.actorAlias = ""
        #expect(WorkflowUx.acceptanceStatus(t) == "Accepted by the owner")
        t.workRevision = 4
        #expect(WorkflowUx.acceptanceStatus(t) == "Accepted an earlier revision; this revision needs review")
        t.acceptance = nil
        #expect(WorkflowUx.acceptanceStatus(t) == "Not accepted yet")
    }

    @Test func holdAndReleaseLinesUseThisPhonesClock() throws {
        let t = try task("""
        {"id":"a","display_state":{"label":"Worker ended, stop not confirmed","release_available_at":"2026-12-23T14:05:09.12+00:00"},
         "human_hold_by":"h1","human_hold_reason":"Waiting for the legal review"}
        """)
        let paris = try #require(TimeZone(identifier: "Europe/Paris"))
        #expect(WorkflowUx.releaseLine(t, timeZone: paris) == "Release lost worker becomes available at 15:05.")
        #expect(WorkflowUx.releaseFrom(t, timeZone: paris) == "Can be released from Dec 23, 15:05")
        #expect(WorkflowUx.holdLine(t) { $0 == "h1" ? "Kedar" : nil } == "On hold: Waiting for the legal review (Kedar)")
        #expect(WorkflowUx.holdLine(t) { _ in nil } == "On hold: Waiting for the legal review")
        let plain = try task(#"{"id":"a"}"#)
        #expect(WorkflowUx.releaseLine(plain) == nil && WorkflowUx.releaseFrom(plain) == nil)
        #expect(WorkflowUx.holdLine(plain) { _ in nil } == nil && WorkflowUx.decisionLine(plain, in: WorkflowDto(), isOwner: true) == nil)
    }

    @Test func aWaitingDecisionNamesTheOwnerOnlyForOtherPeople() throws {
        let t = try task(#"{"id":"a","awaiting_loop_decision":"limit_reached"}"#)
        #expect(WorkflowUx.decisionLine(t, in: WorkflowDto(), isOwner: true) == "The loop reached its round limit.")
        #expect(WorkflowUx.decisionLine(t, in: WorkflowDto(), isOwner: false)
            == "The loop reached its round limit. The workflow owner decides what happens next.")
        let other = try task(#"{"id":"a","awaiting_loop_decision":"something_new"}"#)
        #expect(WorkflowUx.decisionLine(other, in: WorkflowDto(), isOwner: true) == "Waiting for the owner.")
    }

    @Test func theRoundSaysWhyItRunsAndWhatCameBack() throws {
        let context = try JSONDecoder().decode(WorkflowRoundContextDto.self, from: Data("""
        {"task_id":"build","group":{"name":"Build and review","round":2,"max_rounds":5,"state":"open","review_step":"Review","review_task_id":"r",
         "is_review_step":false,"exit_outcome":"Passed","this_round":{"trigger":"Review reported Changes needed in round 1.",
         "findings":[{"text":"No test.","severity":"major"}],"owner_note":"Fix the test first."},"earlier_rounds":[]}}
        """.utf8))
        let g = try #require(context.group)
        #expect(WorkflowUx.roundTitle(g) == "Round 2 of 5 · Build and review")
        #expect(WorkflowUx.exitLine(g) == "Exits when Review reports Passed.")
        #expect(g.trigger == "Review reported Changes needed in round 1." && g.findings == ["No test."] && g.ownerNote == "Fix the test first.")
        let alone = try JSONDecoder().decode(WorkflowRoundContextDto.self, from: Data(#"{"task_id":"a","group":null}"#.utf8))
        #expect(alone.group == nil)
    }

    @Test func anEvidenceFileSaysWhatItIsAndWhereItCameFrom() throws {
        let page = try JSONDecoder().decode(WorkflowEvidencePageDto.self, from: Data(WorkflowTaskModelTests.evidence(["e2", "e1"], next: nil).utf8))
        #expect(page.currentSetId == "e2")
        #expect(WorkflowUx.evidenceTitle(page.sets[0]) == "Work revision 3 · result 2")
        #expect(page.sets[0].items.map(WorkflowUx.evidenceFileLine)
            == ["log excerpt · v1 · 5d20b7aa · worker terminal · Ethan · incomplete", "file · v2 · 0a9d5e11"])
    }

    // MARK: links

    private static let id = "7c1d09ae-1111-4222-8333-444455556666"
    private let base = "http://100.64.0.2:8001"

    private func link(_ text: String) -> PortalLink? {
        PortalLinks.matches(in: text, baseURL: base, workflows: WorkflowLinks()).first?.link
    }

    @Test func aLinkToAWorkflowKnowsItsPartAndItsTask() {
        #expect(link("See /workflows/\(Self.id).")?.target == .workflows(WorkflowPlace(id: Self.id)))
        #expect(link("See \(base)/workflows/\(Self.id)?cid=c1&tab=review now")?.target
            == .workflows(WorkflowPlace(id: Self.id, part: .review)))
        #expect(link("/workflows/\(Self.id)?tab=dependencies")?.target == .workflows(WorkflowPlace(id: Self.id, part: .route)))
        #expect(link("/workflows/\(Self.id)?tab=activity")?.target == .workflows(WorkflowPlace(id: Self.id, part: .activity)))
        #expect(link("(\(base)/workflows/\(Self.id)?cid=c1#workflow-task-t-9)")?.target
            == .workflows(WorkflowPlace(id: Self.id, task: "t-9")))
        #expect(link("/workflows/\(Self.id)#workflow-task-t-9, then")?.target == .workflows(WorkflowPlace(id: Self.id, task: "t-9")))
        #expect(link("Open /workflows")?.target == .workflows(nil))
        #expect(link("Open \(base)/workflows?cid=c1")?.target == .workflows(nil))
        #expect(link("**\(base)/workflows/\(Self.id)**")?.target == .workflows(WorkflowPlace(id: Self.id)))
        // Only the laptop makes a new workflow; a longer path is not a workflow.
        #expect(link("/workflows/new") == nil && link("/workflows/a/b") == nil && link("/workflowsx") == nil)
        #expect(link("http://example.com/workflows/\(Self.id)") == nil)
    }

    @Test func theChipNamesTheWorkflowWhenItIsLoaded() throws {
        let known = WorkflowLinks(titles: [Self.id: "Ship comments on tasks"])
        #expect(link("/workflows/\(Self.id)")?.label(workflows: known) == "Open workflow · Ship comments on tasks")
        #expect(link("/workflows/\(Self.id)")?.label(workflows: WorkflowLinks()) == "Open workflow 7c1d09ae")
        #expect(link("/workflows")?.label(workflows: known) == "Open Workflows")
        let message = "Round 1 needs changes. See \(base)/workflows/\(Self.id)?cid=c1"
        let text = PortalLinks.rewrite(message, baseURL: base, tasks: [], workflows: known, base: AttributedString(message))
        #expect(String(text.characters) == "Round 1 needs changes. See ↗ Open workflow · Ship comments on tasks")
        let url = try #require(text.runs.compactMap(\.link).first)
        #expect(PortalLinks.link(fromURL: url)?.target == .workflows(WorkflowPlace(id: Self.id)))
        let chat = ChatMarkdown.inline(message, tasks: [], portalBase: base, workflows: known)
        #expect(String(chat.characters) == String(text.characters))
    }

    @Test func aServerWithoutWorkflowsKeepsTheAddressAsItIs() {
        let message = "See \(base)/workflows/\(Self.id) and /tasks?task=abc12345"
        #expect(PortalLinks.matches(in: message, baseURL: base).map(\.link.section) == ["tasks"])
        let chat = ChatMarkdown.inline(message, tasks: [], portalBase: base)
        #expect(String(chat.characters).contains("\(base)/workflows/\(Self.id)"))
    }

    @Test func aWorkflowLinkGoesToTheWorkflowsTab() throws {
        let place = WorkflowPlace(id: Self.id, part: .review)
        let link = try #require(PortalLinks.parse("/workflows/\(Self.id)?tab=review"))
        #expect(PortalLinkRouting.resolve(link, tasks: [], requestIds: [], agents: [], portalBase: base) == .workflows(place))
    }
}

@MainActor @Suite struct WorkflowTaskModelTests {
    private func parts() -> (OrchaApiClient, WorkflowsModel) {
        let api = OrchaApiClient()
        let defaults = UserDefaults(suiteName: "workflow-task-\(UUID().uuidString)")!
        return (api, WorkflowsModel(api: api, store: ContainerStore(defaults: defaults)))
    }

    private func project(_ base: String, human: String? = "h1") -> StoredContainer {
        StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: human, humanAlias: nil,
                        pairingToken: nil, remoteBaseUrl: nil)
    }

    nonisolated static func evidence(_ ids: [String], next: Int?) -> String {
        let sets = ids.map { """
        {"evidence_set_id":"\($0)","work_revision":3,"result_revision":2,"state":"saved","items":[
          {"deliverable_version":1,"sha256":"5d20b7aa99","kind":"log_excerpt","source":"worker","snapshot_phase":"terminal","complete":false,"captured_by_alias":"Ethan"},
          {"deliverable_version":2,"sha256":"0a9d5e1177"}]}
        """ }.joined(separator: ",")
        return #"{"task_id":"build","workflow_id":"w1","current_evidence_set_id":"\#(ids[0])","sets":[\#(sets)],"next_before_revision":\#(next.map(String.init) ?? "null")}"#
    }

    /// A project with one workflow, `w1`, that holds the tasks of `WorkflowPageRulesTests.json`.
    /// `answer` can take over a call; nil gives the normal one.
    private func laptop(listed: Bool = true, _ answer: @escaping @Sendable (StubServer.Request) -> StubServer.Response? = { _ in nil }) async throws -> StubServer {
        try await StubServer { request in
            if let own = answer(request) { return own }
            let path = request.path
            if path.hasSuffix("/capability") { return .init(json: #"{"workflow_read":true,"workflow_human_write":true}"#) }
            if path.contains("/workflow-task-search") {
                let member = path.contains("selected=build")
                return .init(json: #"{"results":[],"selected":[{"id":"\#(member ? "build" : "lone")","workflow_id":\#(member ? "\"w1\"" : "null")}]}"#)
            }
            if path.contains("/round-context") { return .init(json: #"{"group":{"name":"Loop","round":2,"max_rounds":5}}"#) }
            if path.contains("/evidence") {
                return .init(json: path.contains("before_revision=3") ? Self.evidence(["e2", "e1"], next: nil) : Self.evidence(["e3", "e2"], next: 3))
            }
            if path.contains("/messages") { return .init(json: #"{"messages":[{"message_id":"m1","author_alias":"Ethan","body":"Done."}],"has_more":false}"#) }
            if path == "/api/workflows/w1" { return .init(json: WorkflowPageRulesTests.json) }
            return .init(json: WorkflowListRulesTests.page(listed ? [WorkflowPageRulesTests.json] : []))
        }
    }

    // MARK: which workflow a task is in

    @Test func aTaskOfAListedWorkflowIsKnownAtOnceAndIsReadAgain() async throws {
        let server = try await laptop()
        let (_, flows) = parts()
        #expect(flows.membership(of: "build") == .checking)
        await flows.bind(project(server.base))
        #expect(flows.membership(of: "build").workflow?.id == "w1")
        #expect(flows.links?.titles == ["w1": "Ship comments"])
        await flows.check("build", in: project(server.base))
        #expect(!server.requests.contains { $0.path.contains("workflow-task-search") })
        #expect(server.requests.last?.path == "/api/workflows/w1")
    }

    @Test func theServerSaysIfATaskIsInAWorkflow() async throws {
        let server = try await laptop(listed: false)
        let (_, flows) = parts()
        await flows.bind(project(server.base))
        #expect(flows.membership(of: "build") == .checking)
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build").workflow?.title == "Ship comments")
        #expect(server.requests.contains { $0.path == "/api/containers/p1/workflow-task-search?limit=5&query=&selected=build" })
        #expect(server.requests.last?.header("X-Orcha-Local-Actor") == "h1")
        await flows.check("lone", in: project(server.base))
        #expect(flows.membership(of: "lone") == .none)
    }

    @Test func aFailedCheckOffersNoControlsAndALaterOneKeepsWhatIsKnown() async throws {
        let broken = TaskFlag(true)
        let server = try await laptop(listed: false) { request in
            broken.isOn && !request.path.hasSuffix("/workflows/capability") && !request.path.contains("/workflows?") ? .init(status: 503) : nil
        }
        let (_, flows) = parts()
        await flows.bind(project(server.base))
        for task in ["build", "lone"] {
            await flows.check(task, in: project(server.base))
            #expect(flows.membership(of: task) == .failed("Embodent could not complete this request."))
        }
        broken.isOn = false
        for task in ["build", "lone"] { await flows.check(task, in: project(server.base)) }
        let known = try #require(flows.membership(of: "build").workflow)
        #expect(!flows.isStale(known) && flows.membership(of: "lone") == .none)
        broken.isOn = true
        for task in ["build", "lone"] { await flows.check(task, in: project(server.base)) }
        #expect(flows.membership(of: "build").workflow != nil && flows.isStale(known))
        #expect(flows.membership(of: "lone") == .none)
        broken.isOn = false
        await flows.check("build", in: project(server.base))
        #expect(!flows.isStale(known))
    }

    @Test func aTaskThatLeftItsWorkflowGetsItsOwnControlsBack() async throws {
        let left = TaskFlag(false)
        let server = try await laptop { request in
            guard left.isOn else { return nil }
            if request.path == "/api/workflows/w1" { return .init(json: #"{"id":"w1","title":"Ship comments","tasks":[]}"#) }
            return request.path.contains("/workflow-task-search") ? .init(json: #"{"results":[],"selected":[{"id":"build","workflow_id":null}]}"#) : nil
        }
        let (_, flows) = parts()
        await flows.bind(project(server.base))
        #expect(flows.membership(of: "build").workflow != nil)
        left.isOn = true
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build") == .none)
    }

    /// The task is not in its workflow any more, and the server cannot say where it is now.
    @Test func aTaskThatLeftItsWorkflowSaysWhenItsNewPlaceCannotBeRead() async throws {
        let left = TaskFlag(false)
        let server = try await laptop { request in
            guard left.isOn else { return nil }
            if request.path == "/api/workflows/w1" { return .init(json: #"{"id":"w1","title":"Ship comments","tasks":[]}"#) }
            return request.path.contains("/workflow-task-search") ? .init(status: 503) : nil
        }
        let (_, flows) = parts()
        await flows.bind(project(server.base))
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build").workflow != nil)
        left.isOn = true
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build") == .failed("Embodent could not complete this request."))
    }

    /// The first address answers 404, then the app goes over to the other address of the project. The
    /// tab and the task page both tell the model, in any order.
    @Test(arguments: [true, false]) func aTaskIsCheckedOnTheOtherAddressAfterOneWithoutWorkflows(tabFirst: Bool) async throws {
        let old = try await StubServer { _ in .init(status: 404, json: #"{"detail":"Not Found"}"#) }
        let new = try await laptop(listed: false)
        let (_, flows) = parts()
        await flows.check("build", in: project(old.base))
        await flows.bind(project(old.base))
        await flows.refresh()
        for task in ["build", "lone"] {
            await flows.check(task, in: project(old.base))
            #expect(flows.membership(of: task) == .none)
        }
        if tabFirst {
            async let tab: Void = flows.bind(project(new.base))
            for task in ["build", "lone"] { await flows.check(task, in: project(new.base)) }
            await tab
        } else {
            for task in ["build", "lone"] { await flows.check(task, in: project(new.base)) }
            await flows.bind(project(new.base))
        }
        #expect(flows.membership(of: "build").workflow?.id == "w1")
        #expect(flows.membership(of: "lone") == .none)
        for _ in 0..<100 where flows.support != .supported { try await Task.sleep(for: .milliseconds(20)) }
        #expect(flows.support == .supported)
    }

    /// Another chip loads other rows: an open task page does not lose its workflow.
    @Test func aCheckedTaskKeepsItsWorkflowWhenTheListShowsOtherRows() async throws {
        let broken = TaskFlag(false)
        let server = try await laptop { request in
            if request.path.contains("status=completed") { return .init(json: WorkflowListRulesTests.page([])) }
            return broken.isOn && request.path == "/api/workflows/w1" ? .init(status: 503) : nil
        }
        for fails in [false, true] {
            let (_, flows) = parts()
            await flows.bind(project(server.base))
            broken.isOn = fails
            await flows.check("build", in: project(server.base))
            broken.isOn = false
            await flows.select(.completed)
            #expect(flows.loaded.isEmpty)
            let known = try #require(flows.membership(of: "build").workflow)
            #expect(known.id == "w1" && flows.isStale(known) == fails)
        }
    }

    /// The page or the list reads the workflow again and the task is not in it: the server is asked.
    @Test func aTaskThatIsNotInTheNewerWorkflowIsCheckedAgain() async throws {
        let left = TaskFlag(false)
        let server = try await laptop(listed: false) { request in
            left.isOn && request.path.contains("/workflow-task-search")
                ? .init(json: #"{"results":[],"selected":[{"id":"build","workflow_id":null}]}"#) : nil
        }
        let (_, flows) = parts()
        await flows.bind(project(server.base))
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build").workflow != nil)
        left.isOn = true
        flows.replace(try JSONDecoder().decode(WorkflowDto.self, from: Data(#"{"id":"w1","title":"Ship comments","tasks":[]}"#.utf8)))
        #expect(flows.membership(of: "build") == .checking)
        for _ in 0..<100 where flows.membership(of: "build") == .checking { try await Task.sleep(for: .milliseconds(20)) }
        #expect(flows.membership(of: "build") == .none)
    }

    /// The first check waits for the old address while a newer one is done on the new address.
    @Test func aLateAnswerAboutATaskIsDropped() async throws {
        let slow = try await laptop(listed: false) { request in
            if request.path.contains("/workflow-task-search") { Thread.sleep(forTimeInterval: 0.4) }
            return nil
        }
        let fast = try await laptop(listed: false) { request in
            request.path.contains("/workflow-task-search") ? .init(json: #"{"results":[],"selected":[{"id":"build","workflow_id":null}]}"#) : nil
        }
        let (_, flows) = parts()
        await flows.bind(project(slow.base))
        async let first: Void = flows.check("build", in: project(slow.base))
        try await Task.sleep(for: .milliseconds(100))
        await flows.check("build", in: project(fast.base))
        #expect(flows.membership(of: "build") == .none)
        await first
        #expect(flows.membership(of: "build") == .none)
    }

    @Test func anOlderServerHasNoMembersAndNoWorkflowLinks() async throws {
        let server = try await StubServer { _ in .init(status: 404, json: #"{"detail":"Not Found"}"#) }
        let (_, flows) = parts()
        // The task page can ask before the capability is known.
        await flows.check("build", in: project(server.base))
        #expect(flows.membership(of: "build") == .none)
        await flows.refresh()
        #expect(flows.support == .unsupported && flows.links == nil)
        let count = server.requests.count
        await flows.check("other", in: project(server.base))
        #expect(flows.membership(of: "other") == .none && server.requests.count == count)
    }

    @Test func anotherProjectForgetsTheTasksOfTheOneBefore() async throws {
        let server = try await laptop(listed: false)
        let (_, flows) = parts()
        await flows.check("lone", in: project(server.base))
        #expect(flows.membership(of: "lone") == .none)
        await flows.bind(project(server.base, human: "h2"))
        #expect(flows.membership(of: "lone") == .checking)
    }

    // MARK: the sheet

    private func page(_ base: String, task: String? = nil, human: String? = "h1") async -> WorkflowPageModel {
        let (api, flows) = parts()
        let page = WorkflowPageModel(WorkflowPlace(id: "w1", task: task), api: api, flows: flows)
        await page.open(in: project(base, human: human))
        return page
    }

    @Test func theSheetWaitsForTheWorkflowAndClosesWithItsTask() async throws {
        let gone = TaskFlag(false)
        let server = try await laptop { request in
            gone.isOn && request.path == "/api/workflows/w1" ? .init(json: #"{"id":"w1","tasks":[]}"#) : nil
        }
        let (api, flows) = parts()
        let page = WorkflowPageModel(WorkflowPlace(id: "w1", part: .review, task: "build"), api: api, flows: flows)
        #expect(!page.showsTask && page.part == .review)
        await page.open(in: project(server.base))
        #expect(page.showsTask)
        gone.isOn = true
        await page.refresh()
        #expect(!page.showsTask && page.openTask == nil)
        let other = await self.page(server.base, task: "not-here")
        #expect(!other.showsTask && other.openTask == nil)
    }

    @Test func evidenceIsReadPagedAndKeptWhenAReadFails() async throws {
        let broken = TaskFlag(false)
        let server = try await laptop { broken.isOn && $0.path.contains("/evidence") ? .init(status: 503) : nil }
        let sheet = await page(server.base).task("build")
        await sheet.readEvidence()
        #expect(sheet.round?.round == 2 && sheet.evidence?.sets.map(\.id) == ["e3", "e2"] && sheet.evidenceError == nil)
        await sheet.loadEarlierEvidence()
        #expect(sheet.evidence?.sets.map(\.id) == ["e3", "e2", "e1"] && sheet.evidence?.nextBeforeRevision == nil)
        #expect(server.requests.last?.path == "/api/workflows/w1/tasks/build/evidence?before_revision=3")
        broken.isOn = true
        await sheet.readEvidence()
        #expect(sheet.evidence?.sets.count == 3 && sheet.evidenceError == "Embodent could not complete this request.")
        broken.isOn = false
        await sheet.refresh()
        #expect(sheet.evidence?.sets.map(\.id) == ["e3", "e2"] && sheet.evidenceError == nil)

        // A task alone has no round to read.
        let count = server.requests.count
        let alone = await page(server.base).task("notes")
        await alone.readEvidence()
        #expect(alone.round == nil && !server.requests.dropFirst(count).contains { $0.path.contains("round-context") })
    }

    /// The sheet reads again on the project's other address while the old one still answers.
    @Test func lateEvidenceAndALateThreadAreDropped() async throws {
        let slow = try await laptop { request in
            guard request.path.contains("/evidence") || request.path.contains("/messages") else { return nil }
            Thread.sleep(forTimeInterval: 0.4)
            return .init(json: request.path.contains("/evidence") ? Self.evidence(["old"], next: nil)
                : #"{"messages":[{"message_id":"m0","author_alias":"Ethan","body":"Old."}],"has_more":false}"#)
        }
        let fast = try await laptop()
        let page = await page(slow.base)
        let sheet = page.task("build")
        async let evidence: Void = sheet.readEvidence()
        async let thread: Void = sheet.readThread()
        try await Task.sleep(for: .milliseconds(100))
        await page.open(in: project(fast.base))
        await sheet.readEvidence()
        await sheet.readThread()
        await evidence
        await thread
        #expect(sheet.evidence?.sets.map(\.id) == ["e3", "e2"] && sheet.evidenceError == nil)
        #expect(sheet.messages?.map(\.body) == ["Done."])
    }

    /// A new set comes in while the earlier page loads: the earlier page starts at the wrong set.
    @Test func anEarlierPageOfAnOlderFirstPageIsDropped() async throws {
        let more = TaskFlag(false)
        let server = try await laptop { request in
            guard more.isOn, request.path.hasSuffix("/evidence") else { return nil }
            Thread.sleep(forTimeInterval: 0.3)
            return .init(json: Self.evidence(["e5", "e4"], next: 4))
        }
        let sheet = await page(server.base).task("build")
        await sheet.readEvidence()
        more.isOn = true
        async let refresh: Void = sheet.readEvidence()
        try await Task.sleep(for: .milliseconds(100))
        await sheet.loadEarlierEvidence()
        await refresh
        #expect(server.requests.contains { $0.path.contains("before_revision=3") })
        #expect(sheet.evidence?.sets.map(\.id) == ["e5", "e4"] && sheet.evidence?.nextBeforeRevision == 4)
    }

    @Test func aThreadThatCouldNotBeReadIsReadWithRefresh() async throws {
        let broken = TaskFlag(true)
        let server = try await laptop { broken.isOn && $0.path.contains("/messages") ? .init(status: 503) : nil }
        let sheet = await page(server.base).task("build")
        await sheet.readThread()
        #expect(sheet.messages == nil)
        broken.isOn = false
        await sheet.refresh()
        #expect(sheet.messages?.map(\.body) == ["Done."])
    }

    @Test func aMessageIsSentAsThePersonAndAFailedOneStaysInTheField() async throws {
        let broken = TaskFlag(true)
        let server = try await laptop { request in
            guard request.method == "POST" else { return nil }
            return broken.isOn ? .init(status: 500) : .init(json: "{}")
        }
        let sheet = await page(server.base).task("build")
        #expect(sheet.messages == nil && !sheet.canSend)
        await sheet.readThread()
        #expect(sheet.messages?.map(\.body) == ["Done."])
        sheet.draft = "   "
        #expect(!sheet.canSend)
        sheet.draft = " Check the edit route. "
        await sheet.send()
        #expect(sheet.sendFailed && sheet.draft == " Check the edit route. " && sheet.canSend)
        broken.isOn = false
        await sheet.send()
        #expect(!sheet.sendFailed && sheet.draft.isEmpty)
        #expect(server.requests.filter { $0.method == "POST" }.map(\.path) == Array(repeating: "/api/tasks/build/messages", count: 2))
        #expect(server.requests.last?.method == "GET")
        sheet.draft = String(repeating: "a", count: 4100)
        #expect(sheet.draft.count == 4000)

        let nobody = await page(server.base, human: nil).task("build")
        nobody.draft = "Hello"
        let count = server.requests.count
        await nobody.send()
        #expect(server.requests.count == count && nobody.draft == "Hello")
    }

    // MARK: open

    private func show(_ view: some View, _ model: AppModel) throws -> UIWindow {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view.environment(model))
        window.makeKeyAndVisible()
        return window
    }

    private func wait(until done: () -> Bool) async throws {
        for _ in 0..<250 where !done() { try await Task.sleep(for: .milliseconds(20)) }
    }

    /// A notification can open the task page before the app knows who the person is in the project.
    @Test func theTaskPageAsksAgainWhenThePersonBecomesKnown() async throws {
        let server = try await laptop(listed: false)
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "workflow-task-\(UUID().uuidString)")!))
        model.selectedContainer = project(server.base, human: nil)
        let window = try show(NavigationStack { TaskDetailScreen(taskId: "lone") }, model)
        defer { window.isHidden = true }
        func people() -> [String] {
            server.requests.filter { $0.path.contains("workflow-task-search") }.map { $0.header("X-Orcha-Local-Actor") ?? "nobody" }
        }
        try await wait { model.workflows.membership(of: "lone") == .none }
        #expect(people() == ["nobody"])
        model.selectedContainer = project(server.base)
        try await wait { people().count == 2 && model.workflows.membership(of: "lone") == .none }
        #expect(people() == ["nobody", "h1"] && model.workflows.membership(of: "lone") == .none)
    }

    /// The Verify and Plan sheets can show a task page; a workflow opens under them.
    @Test(arguments: [true, false]) func aReviewSheetClosesWhenAWorkflowOpens(verify: Bool) async throws {
        struct Host: View {
            let task: TaskDto
            let verify: Bool
            @State private var shown = true

            var body: some View {
                Color.clear.sheet(isPresented: $shown) {
                    if verify { VerifySheet(task: task) } else { PlanApprovalSheet(task: task) }
                }
            }
        }
        let task = try JSONDecoder().decode(TaskDto.self, from: Data(#"{"id":"lone","title":"Lone","status":"needs_verification"}"#.utf8))
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "workflow-task-\(UUID().uuidString)")!))
        let old = model.selectedTab
        defer { model.selectedTab = old }
        let window = try show(Host(task: task, verify: verify), model)
        defer { window.isHidden = true }
        try await wait { window.rootViewController?.presentedViewController != nil }
        try #require(window.rootViewController?.presentedViewController != nil)
        model.openWorkflows(at: nil)
        try await wait { window.rootViewController?.presentedViewController == nil }
        #expect(window.rootViewController?.presentedViewController == nil)
    }

    @Test func openTaskControlsShowsTheWorkflowsTabEachTime() {
        let model = AppModel()
        let old = model.selectedTab
        defer { model.selectedTab = old }
        model.openWorkflows(at: WorkflowPlace(id: "w1", task: "build"))
        #expect(model.selectedTab == .workflows && model.workflows.part == .workflows)
        let first = model.workflowsPath
        guard case let .workflow(place)? = first.first else { return #expect(Bool(false)) }
        #expect(first.count == 1 && place.id == "w1" && place.task == "build")
        // The same place again is a new page, so its sheet opens again.
        model.openWorkflows(at: WorkflowPlace(id: "w1", task: "build"))
        #expect(model.workflowsPath.count == 1 && model.workflowsPath != first)
        model.openWorkflows(at: nil)
        #expect(model.workflowsPath.isEmpty && model.selectedTab == .workflows)
    }
}

/// A value a test changes while the stub server reads it on its own queue.
private final class TaskFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Bool
    init(_ value: Bool) { stored = value }
    var isOn: Bool {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }
}

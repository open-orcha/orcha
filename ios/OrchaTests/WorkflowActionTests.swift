import Foundation
import Testing
@testable import Orcha

/// What a person can do with a workflow: the reasons (the same as Android's `WorkflowLogic`), and the
/// way of one change through check, confirm, a lost reply and a refusal, against a real HTTP answer.
@Suite struct WorkflowActionRulesTests {
    private func workflow(_ actions: String = "", more: String = "") throws -> WorkflowDto {
        try JSONDecoder().decode(WorkflowDto.self, from: Data("""
        {"id":"w1","title":"Ship","revision":12,"capability":{"workflow_read":true,"workflow_human_write":true},
         "available_actions":[\(actions)]\(more)}
        """.utf8))
    }

    private let active = #"{"action":"pause","enabled":true},{"action":"resume","enabled":false,"reason":"workflow_not_paused"}"#
    private let paused = #"{"action":"pause","enabled":false,"reason":"workflow_not_active"},{"action":"resume","enabled":true}"#

    @Test func theServersAnswerDecidesAndItsReasonIsASentence() throws {
        let w = try workflow(active)
        #expect(WorkflowUx.menuReason(w, .pause, hasHuman: true) == nil)
        #expect(WorkflowUx.menuReason(w, .resume, hasHuman: true) == "The workflow is not paused.")
        #expect(WorkflowUx.menuReason(w, .pause, hasHuman: false) == "Choose a current human member of this project to make this change.")
        // A code that the app does not know, and an action that the server does not list.
        let odd = try workflow(#"{"action":"pause","enabled":false,"reason":"new_code"}"#)
        #expect(WorkflowUx.menuReason(odd, .pause, hasHuman: true) == WorkflowUx.unavailable)
        #expect(WorkflowUx.menuReason(odd, .resume, hasHuman: true) == WorkflowUx.unavailable)
    }

    @Test func aHiddenWorkflowAndAnOlderServerHaveTheirOwnReason() throws {
        #expect(WorkflowUx.menuReason(try workflow(active, more: #","hidden":true"#), .pause, hasHuman: true)
            == "Restore this hidden workflow before making changes.")
        var old = try workflow(active)
        old.capability.workflowHumanWrite = false
        old.capability.reason = "local_workflow_writes_unavailable"
        #expect(WorkflowUx.menuReason(old, .pause, hasHuman: true)
            == "Workflow changes are unavailable on this older server. Update Embodent and try again.")
        old.capability.reason = "workflow_owner_required"
        #expect(WorkflowUx.menuReason(old, .pause, hasHuman: true) == nil)
    }

    @Test func theMainButtonIsNotInTheListToo() throws {
        let running = try workflow(active), stopped = try workflow(paused)
        #expect(WorkflowUx.mainAction(running, hasHuman: true) == .finish)
        #expect(WorkflowUx.listedActions(running, hasHuman: true) == [[.start, .pause, .resume], [.addTasks, .importTasks, .move, .reviewRound], [.settings, .transferOwner], [.hide, .cancel]])
        #expect(WorkflowUx.mainAction(stopped, hasHuman: true) == .resume)
        #expect(WorkflowUx.listedActions(stopped, hasHuman: true) == [[.start, .pause], [.addTasks, .importTasks, .move, .reviewRound], [.settings, .transferOwner], [.hide, .cancel]])
        #expect(WorkflowUx.mainAction(stopped, hasHuman: false) == .finish)
    }

    @Test func aWriteNamesTheRevisionAndTheKeyAndLeavesOutAnEmptyReason() throws {
        let w = try workflow(active)
        let write = WorkflowWrite.workflow(w.id, "pause", revision: w.revision, key: "ios-1", reason: "  Release is frozen \n")
        #expect(write.path == "/api/workflows/w1/pause" && write.operation == "pause" && write.key == "ios-1")
        #expect(String(decoding: write.body, as: UTF8.self)
            == #"{"expected_revision":12,"idempotency_key":"ios-1","reason":"Release is frozen"}"#)
        #expect(String(decoding: WorkflowWrite.workflow("w1", "resume", revision: 12, key: "ios-1", reason: " \n").body, as: UTF8.self)
            == #"{"expected_revision":12,"idempotency_key":"ios-1"}"#)
        #expect(WorkflowWrite.newKey().hasPrefix("ios-") && WorkflowWrite.newKey() != WorkflowWrite.newKey())
    }
}

/// A laptop with one workflow, "Ship". It has the tasks t1 and t2; both are prepared, t2 has a hold.
final class Laptop: @unchecked Sendable {
    enum Reply { case normal, refuse, outdated, outdatedTask, routeApplied, fault, faultButSaved }

    private let lock = NSLock()
    private var state = (status: "active", hidden: false, workers: 0, revision: 12, reply: Reply.normal, receipt: String?.none, listed: true,
                         task: #""assignee_ids":["a1"],"work_revision":3"#, refusesRelease: false, lost: false, held: true, chain: false, evidence: #"{"sets":[]}"#, version: 2,
                         groups: "[]", round: "{}", more: "", allowed: [String](), completion: #"{"can_finish":false}"#, draftFault: String?.none, another: false, next: (status: "active", revision: 5), searchDown: false, proofDown: false, proof: "ab12", title: "Ship",
                         preview: #"{"preview_digest":"d1","blockers":[],"task_impacts":[]}"#)
    private var gates: [String: (gate: DispatchSemaphore, calls: Int)] = [:]
    private(set) var server: StubServer!

    init() async throws {
        server = try await StubServer { [weak self] in self?.answer($0) ?? .init(status: 503) }
    }

    var reply: Reply {
        get { lock.withLock { state.reply } }
        set { lock.withLock { state.reply = newValue } }
    }

    /// The first page of the list has the workflow.
    var listed: Bool {
        get { lock.withLock { state.listed } }
        set { lock.withLock { state.listed = newValue } }
    }

    /// The laptop cannot be reached on this address any more.
    var lost: Bool {
        get { lock.withLock { state.lost } }
        set { lock.withLock { state.lost = newValue } }
    }

    /// Task t2 is on hold.
    var held: Bool {
        get { lock.withLock { state.held } }
        set { lock.withLock { state.held = newValue } }
    }

    /// Task t2 waits for the task t1.
    var chain: Bool {
        get { lock.withLock { state.chain } }
        set { lock.withLock { state.chain = newValue } }
    }

    /// The fields of the task t1.
    var task: String {
        get { lock.withLock { state.task } }
        set { lock.withLock { state.task = newValue; state.revision += 1 } }
    }

    /// The answer to a read of the saved evidence.
    var evidence: String {
        get { lock.withLock { state.evidence } }
        set { lock.withLock { state.evidence = newValue } }
    }

    /// The semantics version of the workflow: 1 has no outcomes.
    var version: Int {
        get { lock.withLock { state.version } }
        set { lock.withLock { state.version = newValue; state.revision += 1 } }
    }

    /// The repeat groups of the workflow.
    var groups: String {
        get { lock.withLock { state.groups } }
        set { lock.withLock { state.groups = newValue; state.revision += 1 } }
    }

    /// The answer to a read of the round that a task runs in.
    var round: String {
        get { lock.withLock { state.round } }
        set { lock.withLock { state.round = newValue } }
    }

    /// More fields of the workflow, each one after a comma.
    var more: String {
        get { lock.withLock { state.more } }
        set { lock.withLock { state.more = newValue; state.revision += 1 } }
    }

    var title: String {
        get { lock.withLock { state.title } }
        set { lock.withLock { state.title = newValue; state.revision += 1 } }
    }

    /// More actions that the server allows.
    var allowed: [String] {
        get { lock.withLock { state.allowed } }
        set { lock.withLock { state.allowed = newValue; state.revision += 1 } }
    }

    /// The answer to the check of the Finish checklist.
    var completion: String {
        get { lock.withLock { state.completion } }
        set { lock.withLock { state.completion = newValue } }
    }

    /// Why the review of a new workflow refuses the draft.
    var draftFault: String? {
        get { lock.withLock { state.draftFault } }
        set { lock.withLock { state.draftFault = newValue } }
    }

    /// The list also has the open workflow "Next" (w2).
    var hasAnother: Bool {
        get { lock.withLock { state.another } }
        set { lock.withLock { state.another = newValue } }
    }

    /// The workflow "Next" now; the list keeps what it had.
    var next: (status: String, revision: Int) {
        get { lock.withLock { state.next } }
        set { lock.withLock { state.next = newValue } }
    }

    /// The proof of a gate does not answer.
    var proofDown: Bool {
        get { lock.withLock { state.proofDown } }
        set { lock.withLock { state.proofDown = newValue } }
    }

    /// The digest of the proof: another one is another proof.
    var proof: String {
        get { lock.withLock { state.proof } }
        set { lock.withLock { state.proof = newValue } }
    }

    /// The search of tasks does not answer.
    var searchDown: Bool {
        get { lock.withLock { state.searchDown } }
        set { lock.withLock { state.searchDown = newValue } }
    }

    /// The answer to the check of tasks that join the workflow.
    var preview: String {
        get { lock.withLock { state.preview } }
        set { lock.withLock { state.preview = newValue } }
    }

    /// The check of a release says that t1 cannot be released.
    var refusesRelease: Bool {
        get { lock.withLock { state.refusesRelease } }
        set { lock.withLock { state.refusesRelease = newValue } }
    }

    /// Another person made this change.
    func set(paused: Bool) { set(status: paused ? "paused" : "active") }
    func set(status: String, hidden: Bool = false, workers: Int = 0) {
        lock.withLock { state.status = status; state.hidden = hidden; state.workers = workers; state.revision += 1 }
    }

    /// The next `calls` answers for this method and path are made now, but go out only after `open`.
    @discardableResult
    func hold(_ call: String, calls: Int = 1) -> DispatchSemaphore {
        let gate = DispatchSemaphore(value: 0)
        lock.withLock { gates[call] = (gate, calls) }
        return gate
    }
    func open(_ call: String, calls: Int = 1) {
        let gate = lock.withLock { gates.removeValue(forKey: call) }?.gate
        for _ in 0..<calls { gate?.signal() }
    }

    func calls(_ method: String) -> [StubServer.Request] { server.requests.filter { $0.method == method } }

    private var workflow: String {
        """
        {"id":"w1","title":"\(state.title)","owner_human_id":"h1","status":"\(state.status)","launch_enabled":\(state.status != "draft"),
         "revision":\(state.revision),"semantics_version":\(state.version),"hidden":\(state.hidden),"hidden_by_alias":\(state.hidden ? "\"Kedar\"" : "null"),
         "capability":{"workflow_read":true,"workflow_human_write":true},"tasks":[\(tasks)],"repeat_groups":\(state.groups),
         "available_actions":[\(actions)]\(impact)\(state.more)}
        """
    }

    /// A draft has two prepared tasks, and Start did not release them yet.
    private var tasks: String {
        let first = #""id":"t1","title":"Build",\#(state.task)"#, ready = #","preparation_state":"prepared","start_hold":true"#
        guard state.status == "draft" else { return "{\(first)}" }
        return "{\(first)\(ready)}," + #"{"id":"t2","title":"Ship it"\#(ready)\#(state.held ? #","human_hold_by":"h2""# : "")}"#
    }

    private var ended: Bool { ["completed", "cancelled"].contains(state.status) }

    private var actions: String {
        [("start", state.status == "draft", "already_started"), ("pause", state.status == "active", "workflow_not_active"),
         ("resume", state.status == "paused", "workflow_not_paused"), ("cancel", !ended, "workflow_terminal"),
         state.hidden ? ("restore", true, "") : ("hide", ended, "workflow_not_finished"),
         ("accept_goal", state.allowed.contains("accept_goal"), "workflow_owner_required"),
         ("review_round", state.allowed.contains("review_round"), "workflow_owner_required"),
         ("finish", asker == "h1" && state.completion.contains(":true"), asker == "h1" ? "workflow_incomplete" : "workflow_owner_required")]
            .map { #"{"action":"\#($0)","enabled":\#($1),"reason":"\#($2)"}"# }
            .joined(separator: ",") + state.allowed.filter { !["accept_goal", "review_round"].contains($0) }.map { #",{"action":"\#($0)","enabled":true}"# }.joined()
    }

    /// The tasks that the check in work asked for, or nil for each other call.
    private var asked: [String]?
    private var impact: String {
        guard let asked else { return "" }
        let tasks = ["t1", "t2"].map { id in
            // As the server: a task that is not in the check keeps the hold of the start.
            let mine = asked.isEmpty || asked.contains(id)
            let blockers = [mine ? nil : #"{"code":"start_hold","message":"The owner has not released this task."}"#,
                            id == "t2" && state.held ? #"{"code":"human_hold","message":"This task is on hold."}"# : nil,
                            id == "t2" && state.chain ? #"{"code":"prerequisites","message":"Waiting for Build."}"# : nil].compactMap { $0 }
            let waits = mine && !state.held && id == "t2" && state.chain
            let refused = id == "t1" && state.refusesRelease
            let refusal = refused ? #"{"code":"held","message":"Kedar put this task on hold."}"# : "null"
            let ready = blockers.isEmpty && !refused
            return #"{"task_id":"\#(id)","title":"Task \#(id)","selected":\#(mine),"can_start":\#(ready),"#
                + #""resulting_status":"\#(refused ? "refused" : ready ? "ready" : waits ? "waiting_for_prerequisites" : "blocked")","refusal":\#(refusal),"blockers":[\#(blockers.joined(separator: ","))]}"#
        }
        return #","impact":{"task_revisions":{"t1":3,"t2":5},"tasks":[\#(tasks.joined(separator: ","))]}"#
    }

    private var visibility: String {
        let lines = [ended ? nil : "Finish or cancel the workflow first.", state.workers > 0 ? "A worker is still running." : nil,
                     state.hidden ? "This workflow is already hidden." : nil]
        let blockers = lines.compactMap { $0.map { #"{"code":"x","message":"\#($0)"}"# } }
        return """
        {"workflow_id":"w1","revision":\(state.revision),"task_count":2,"live_turns":\(state.workers),"can_hide":\(blockers.isEmpty),
         "can_restore":\(state.hidden),"blockers":[\(blockers.joined(separator: ","))]}
        """
    }

    private func answer(_ request: StubServer.Request) -> StubServer.Response {
        let path = request.path.components(separatedBy: "?")[0]
        let (made, gate) = lock.withLock { () -> (StubServer.Response, DispatchSemaphore?) in
            let call = "\(request.method) \(path)"
            let held = gates[call].flatMap { $0.calls > 0 ? $0.gate : nil }
            gates[call]?.calls -= 1
            return (make(request, path), held)
        }
        _ = gate?.wait(timeout: .now() + 10)
        return made
    }

    /// Who the call in work is from. The owner of the workflow is h1.
    private var asker: String?

    private func make(_ request: StubServer.Request, _ path: String) -> StubServer.Response {
        asker = request.header("X-Orcha-Local-Actor")
        if state.lost { return .init(status: 503) }
        if path.hasSuffix("/capability") { return .init(json: #"{"workflow_read":true,"workflow_human_write":true}"#) }
        if path.contains("/workflow-operations/") {
            return .init(json: state.receipt.map { #"{"status":"saved","result":\#($0)}"# } ?? #"{"status":"not_found"}"#)
        }
        if path.hasSuffix("/workflows/preview") {
            if let fault = state.draftFault { return .init(status: 422, json: #"{"detail":{"code":"route_invalid","message":"\#(fault)"}}"#) }
            return .init(json: #"{"preview_digest":"d1","blockers":[],"task_impacts":[]}"#)
        }
        if path.hasSuffix("/import-preview") { return .init(json: state.preview) }
        if path.hasSuffix("/workflow-task-search") {
            if state.searchDown { return .init(status: 503, json: #"{"detail":{"message":"Task search failed."}}"#) }
            if request.path.contains("nothing") { return .init(json: #"{"results":[],"selected":[]}"#) }
            return .init(json: #"{"results":[{"id":"t8","title":"Docs","status":"pending"},{"id":"t9","title":"Old","status":"completed"}],"selected":[]}"#)
        }
        if path.hasSuffix("/workflows"), request.method == "GET" {
            let row = state.hidden == request.path.contains("visibility=hidden") && (state.listed || request.path.contains("cursor="))
                && (!request.path.contains("status=") || request.path.contains("status=\(state.status)"))
            let more = state.listed || request.path.contains("cursor=") ? "null" : #""next""#
            let rows = [row ? workflow : nil, state.another ? #"{"id":"w2","title":"Next","status":"active","revision":5}"# : nil].compactMap { $0 }
            return .init(json: #"{"workflows":[\#(rows.joined(separator: ","))],"next_cursor":\#(more)}"#)
        }
        if path.hasSuffix("/visibility-check") { return .init(json: visibility) }
        if path.hasSuffix("/completion-check") { return .init(json: state.completion) }
        if path.hasSuffix("-check") {
            asked = request.path.components(separatedBy: "task_ids=").dropFirst().map { String($0.prefix(2)) }
            defer { asked = nil }
            return .init(json: workflow)
        }
        if path.hasSuffix("/proof") {
            if state.proofDown { return .init(status: 503, json: "{}") }
            return .init(json: #"{"digest":"\#(state.proof)","platforms":[],"warnings":[]}"#)
        }
        if path.hasSuffix("/check-now") { return .init(json: #"{"reading":{"state":"live"},"outcome":null,"workflow":\#(workflow)}"#) }
        if path.hasSuffix("/round-context") { return .init(json: state.round) }
        if path.hasSuffix("/evidence") { return .init(json: state.evidence) }
        if path.hasSuffix("/outcome/preview") {
            let outcome = request.body.contains("Changes needed") ? "Changes needed" : "Approved"
            return .init(json: #"{"outcome":"\#(outcome)","message":"Leads on from \#(outcome)."}"#)
        }
        if path.hasSuffix("/workflows/w2") {
            return .init(json: #"{"id":"w2","title":"Next","status":"\#(state.next.status)","revision":\#(state.next.revision),"#
                + #""capability":{"workflow_read":true,"workflow_human_write":true},"available_actions":[{"action":"import","enabled":true}]}"#)
        }
        if path.hasSuffix("/workflows/gone") { return .init(status: 404, json: #"{"detail":{"code":"not_found","message":"Workflow not found."}}"#) }
        guard request.method == "POST" else { return .init(json: workflow) }
        if state.reply == .refuse { return .init(status: 409, json: #"{"detail":{"code":"stale","message":"The workflow changed."}}"#) }
        if state.reply == .outdated {
            return .init(status: 409, json: #"{"detail":{"code":"revision_changed","message":"The workflow changed. Refresh and try again."}}"#)
        }
        if state.reply == .outdatedTask {
            return .init(status: 409, json: #"{"detail":{"code":"work_revision_changed","message":"The task changed. Refresh and try again."}}"#)
        }
        if state.reply == .routeApplied {
            return .init(status: 409, json: #"{"detail":{"code":"route_applied","message":"This result's next step was already applied."}}"#)
        }
        if state.reply == .fault { return .init(status: 503) }
        switch path.components(separatedBy: "/").last {
        case "pause": state.status = "paused"
        case "finish": state.status = "completed"
        case "accept" where path.contains("/workflows/"):
            let field = path.contains("/goal/") ? "goal_accepted_revision" : "accepted_revision"
            state.more = state.more.replacingOccurrences(of: #""\#(field)":null"#, with: #""\#(field)":1"#)
        case "cancel": state.status = "cancelled"
        case "hide": state.hidden = true
        case "restore": state.hidden = false
        case "decisions": state.task = state.task.replacingOccurrences(of: "awaiting_loop_decision", with: "decided")
        default: state.status = "active"
        }
        state.revision += 1
        state.receipt = workflow
        return state.reply == .faultButSaved ? .init(status: 500) : .init(json: workflow)
    }
}

@MainActor @Suite struct WorkflowSaveTests {
    func project(_ base: String, id: String = "p1", human: String? = "h1") -> StoredContainer {
        StoredContainer(id: id, displayName: "P", baseUrl: base, humanAgentId: human, humanAlias: nil,
                        pairingToken: nil, remoteBaseUrl: nil)
    }

    func open(_ laptop: Laptop, human: String? = "h1") async -> (WorkflowsModel, WorkflowPageModel) {
        let api = OrchaApiClient()
        let defaults = UserDefaults(suiteName: "workflow-saves-\(UUID().uuidString)")!
        let flows = WorkflowsModel(api: api, store: ContainerStore(defaults: defaults))
        await flows.bind(project(laptop.server.base, human: human))
        let page = WorkflowPageModel(WorkflowPlace(id: "w1"), api: api, flows: flows)
        await page.open(in: project(laptop.server.base, human: human))
        return (flows, page)
    }

    /// The open action sheet after a check that passed.
    func checked(_ page: WorkflowPageModel, _ action: WorkflowUx.MenuAction = .pause) async throws -> WorkflowActionModel {
        page.choose(action)
        guard case let .action(sheet)? = page.sheet else { throw CancellationError() }
        await sheet.check()
        #expect(sheet.checked && sheet.canConfirm)
        return sheet
    }

    func wait(_ done: () -> Bool) async throws {
        for _ in 0..<300 where !done() { try await Task.sleep(for: .milliseconds(10)) }
        #expect(done())
    }

    @Test func aChangeIsCheckedThenConfirmedAndTheNewStateIsEverywhere() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let other = WorkflowPageModel(WorkflowPlace(id: "w1"), api: OrchaApiClient(), flows: flows)
        await flows.check("t1", in: flows.container)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        #expect(sheet.hint == "Run the check first." && !sheet.canConfirm && sheet.checkedNote == nil)
        sheet.confirm()
        #expect(laptop.calls("POST").isEmpty)
        sheet.reason = "Release is frozen"
        await sheet.check()
        #expect(sheet.checkedNote == "Checked against revision 12." && sheet.hint == nil)
        sheet.confirm()
        #expect(flows.saves.operation == .sending("Pause workflow") && sheet.locked && !sheet.canConfirm && !sheet.canCheck && page.frozen)
        try await wait { !flows.saves.busy }
        #expect(flows.saves.operation == nil && flows.saves.notice?.text == "Pause workflow saved")
        #expect(page.sheet == nil && page.detail?.status == "paused" && other.detail?.status == "paused")
        #expect(flows.loaded.map(\.status) == ["paused"] && flows.membership(of: "t1").workflow?.status == "paused")
        let post = try #require(laptop.calls("POST").first)
        #expect(post.path == "/api/workflows/w1/pause" && post.header("X-Orcha-Local-Actor") == "h1")
        #expect(post.body.contains(#""expected_revision":12"#) && post.body.contains(#""reason":"Release is frozen""#))
    }

    @Test func aCheckThatFailsSaysWhyAndKeepsThePage() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        let sheet = try await checked(page)
        // Another person paused it first.
        laptop.set(paused: true)
        await sheet.check()
        #expect(sheet.checkError == "The workflow must be active before this action is available.")
        #expect(!sheet.checked && sheet.hint == "Run the check first." && page.detail?.status == "paused")
        // The laptop does not answer.
        await page.open(in: project("http://127.0.0.1:1"))
        await sheet.check()
        #expect(sheet.checkError == "Could not reach Embodent. Check your connection and try again." && !page.stale && !sheet.checking)
    }

    @Test func aCheckThatPassesMakesOldDataNew() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        let sheet = try await checked(page)
        await page.open(in: project("http://127.0.0.1:1"))
        await page.refresh()
        #expect(page.stale && page.frozen && sheet.hint == "Refresh the workflow before making changes." && !sheet.canConfirm)
        await page.open(in: project(laptop.server.base))
        await sheet.check()
        #expect(!page.stale && sheet.canConfirm)
    }

    @Test func aChangedWorkflowThatWasNotInTheListJoinsIt() async throws {
        let laptop = try await Laptop()
        laptop.listed = false
        let (flows, page) = await open(laptop)
        #expect(flows.loaded.isEmpty)
        let sheet = try await checked(page)
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(flows.loaded.map(\.id) == ["w1"] && flows.loaded.first?.status == "paused")
    }

    @Test func aChangeNamesTheRevisionThatThePersonChecked() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        let sheet = try await checked(page)
        // Another change comes after the check, and the page reads it.
        laptop.set(paused: false)
        await page.refresh()
        #expect(page.detail?.revision == 13 && sheet.canConfirm)
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").first?.body.contains(#""expected_revision":12"#) == true)
    }

    @Test func aRefusedChangeStaysInTheSheetUntilItIsSentAgain() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.reply = .refuse
        sheet.confirm()
        try await wait { !flows.saves.busy }
        #expect(flows.saves.operation == .refused("The workflow changed.") && page.sheet != nil && sheet.canConfirm && !page.frozen)
        #expect(flows.saves.notice == nil && page.detail?.status == "active")
        flows.saves.dismiss()
        #expect(flows.saves.operation == nil)
        laptop.reply = .normal
        sheet.confirm()
        try await wait { page.sheet == nil }
        // One sheet, one key.
        let posts = laptop.calls("POST")
        #expect(posts.count == 2 && posts[0].body == posts[1].body && page.detail?.status == "paused")
        #expect(laptop.calls("GET").allSatisfy { !$0.path.contains("/workflow-operations/") })
    }

    @Test func aChangeThatIsOlderThanTheWorkflowNeedsANewCheck() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        sheet.reason = "Release is frozen"
        let refused = WorkflowSaves.Operation.refused("The workflow changed. Refresh and try again.")
        laptop.reply = .outdated
        sheet.confirm()
        try await wait { flows.saves.operation == refused }
        func needsACheck() -> Bool { !sheet.canConfirm && sheet.hint == "Run the check first." && sheet.checkedNote == nil && sheet.canCheck }
        #expect(needsACheck() && sheet.reason == "Release is frozen")
        flows.saves.dismiss()
        #expect(needsACheck())
        // No reply first, then the same refusal for the same request.
        await sheet.check()
        #expect(sheet.canConfirm)
        laptop.reply = .fault
        sheet.confirm()
        try await wait { if case .unclear? = flows.saves.operation { true } else { false } }
        #expect(sheet.checked)
        laptop.reply = .outdated
        flows.saves.retrySame()
        try await wait { flows.saves.operation == refused }
        #expect(needsACheck())
        // A new check names the new revision.
        laptop.set(paused: false)
        await sheet.check()
        #expect(sheet.canConfirm && sheet.checkedNote == "Checked against revision 13.")
        laptop.reply = .normal
        sheet.confirm()
        try await wait { page.sheet == nil }
        #expect(laptop.calls("POST").last?.body.contains(#""expected_revision":13"#) == true && page.detail?.status == "paused")
    }

    @Test func aLostReplyIsLookedUpBeforeThePersonIsAsked() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.reply = .faultButSaved
        sheet.confirm()
        try await wait { !flows.saves.busy }
        #expect(flows.saves.notice?.text == "Pause workflow saved" && page.sheet == nil && page.detail?.status == "paused")
        let lookup = try #require(laptop.calls("GET").last)
        #expect(lookup.path.hasPrefix("/api/containers/p1/workflow-operations/ios-") && lookup.path.hasSuffix("?operation=pause"))
        #expect(lookup.header("X-Orcha-Local-Actor") == "h1")
    }

    @Test func anUnclearChangeHoldsBackTheOthersUntilItIsKnown() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.reply = .fault
        sheet.confirm()
        func unclear(_ text: String) -> Bool {
            if case let .unclear(label, message, _)? = flows.saves.operation { label == "Pause workflow" && message == text } else { false }
        }
        try await wait { unclear(WorkflowSaves.noReply) }
        #expect(flows.saves.busy && sheet.locked && page.frozen && page.sheet != nil)
        // Nothing else goes out, and only a refusal can be dismissed.
        flows.saves.send(.workflow("w1", "resume", revision: 12, key: "other", reason: ""), label: "Resume", notice: .init(""))
        flows.saves.dismiss()
        #expect(laptop.calls("POST").count == 1 && unclear(WorkflowSaves.noReply))

        flows.saves.checkSaved()
        #expect(flows.saves.operation == .sending("Pause workflow"))
        try await wait { unclear(WorkflowSaves.nothingSaved) }

        laptop.reply = .normal
        flows.saves.retrySame()
        try await wait { !flows.saves.busy }
        // As on Android, the sheet stays open after the unclear save is saved.
        #expect(flows.saves.notice?.text == "Saved" && page.sheet != nil && !sheet.locked && page.detail?.status == "paused")
        let posts = laptop.calls("POST")
        #expect(posts.count == 2 && posts[0].body == posts[1].body)
    }

    @Test func theSavedResultIsFoundOnTheOtherAddress() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        await flows.bind(project("http://127.0.0.1:1"))
        sheet.confirm()
        try await wait { if case .unclear? = flows.saves.operation { true } else { false } }
        // The same project on its other address keeps the unclear save. The laptop had saved it.
        laptop.reply = .faultButSaved
        flows.saves.open(project(laptop.server.base))
        flows.saves.retrySame()
        try await wait { !flows.saves.busy }
        #expect(page.detail?.status == "paused")
    }

    @Test func aReadThatStartedBeforeTheChangeDoesNotBringTheOldStateBack() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.hold("GET /api/workflows/w1", calls: 2)
        laptop.hold("GET /api/containers/p1/workflows")
        let before = laptop.calls("GET").count
        async let pageRead: Void = page.refresh()
        async let listRead: Void = flows.refresh()
        async let taskRead: Void = flows.check("t1", in: flows.container)
        try await wait { laptop.calls("GET").count == before + 3 }
        sheet.confirm()
        try await wait { page.detail?.status == "paused" }
        laptop.open("GET /api/workflows/w1", calls: 2)
        laptop.open("GET /api/containers/p1/workflows")
        await pageRead; await listRead; await taskRead
        #expect(page.detail?.status == "paused" && flows.loaded.map(\.status) == ["paused"])
        #expect(flows.membership(of: "t1").workflow?.status == "paused")
        // A read that starts now is newer than the change.
        laptop.set(paused: false)
        await page.refresh()
        #expect(page.detail?.status == "active")
    }

    @Test func aReadWithALaterRevisionIsNewerThanTheChange() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.hold("POST /api/workflows/w1/pause")
        sheet.confirm()
        try await wait { laptop.calls("POST").count == 1 }
        // The laptop saved the change. Then another person resumes the workflow, and the reads that
        // started before the reply came back already know that.
        laptop.set(paused: false)
        laptop.hold("GET /api/workflows/w1")
        laptop.hold("GET /api/containers/p1/workflows")
        let before = laptop.calls("GET").count
        async let pageRead: Void = page.refresh()
        async let listRead: Void = flows.refresh()
        try await wait { laptop.calls("GET").count == before + 2 }
        laptop.open("POST /api/workflows/w1/pause")
        try await wait { page.detail?.status == "paused" }
        laptop.open("GET /api/workflows/w1")
        laptop.open("GET /api/containers/p1/workflows")
        await pageRead; await listRead
        #expect(page.detail?.revision == 14 && page.detail?.status == "active")
        #expect(flows.loaded.map(\.revision) == [14])
    }

    @Test func aRefreshThatIsOnItsWayDoesNotReplaceTheCheck() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        laptop.hold("GET /api/workflows/w1")
        let before = laptop.calls("GET").count
        async let old: Void = page.refresh()
        try await wait { laptop.calls("GET").count == before + 1 }
        laptop.set(paused: true)
        await sheet.check()
        #expect(page.detail?.status == "paused")
        laptop.open("GET /api/workflows/w1")
        await old
        #expect(page.detail?.status == "paused" && sheet.checkError != nil && !sheet.checked)
    }

    @Test func aCheckAsksAgainWhenANewerReadTakesItsPlace() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        let before = laptop.calls("GET").count
        let old = laptop.hold("GET /api/workflows/w1")
        async let check: Void = sheet.check()
        try await wait { laptop.calls("GET").count == before + 1 }
        laptop.set(paused: true)
        let newer = laptop.hold("GET /api/workflows/w1")
        async let refresh: Void = page.refresh()
        try await wait { laptop.calls("GET").count == before + 2 }
        // The answer of the check is not the newest any more: it does not count, and the check asks again.
        old.signal()
        await check
        #expect(sheet.checkError == "The workflow must be active before this action is available." && !sheet.checked)
        newer.signal()
        await refresh
    }

    @Test func aCheckGoesOverToTheOtherAddress() async throws {
        let lost = try await Laptop(), other = try await Laptop()
        other.set(paused: false)
        let (_, page) = await open(lost)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        lost.lost = true
        lost.hold("GET /api/workflows/w1")
        other.hold("GET /api/workflows/w1")
        let before = lost.calls("GET").count
        async let check: Void = sheet.check()
        try await wait { lost.calls("GET").count == before + 1 }
        async let moved: Void = page.open(in: project(other.server.base))
        try await wait { other.calls("GET").count == 1 }
        // The old address fails: the check asks again on the new one.
        lost.open("GET /api/workflows/w1")
        await check
        #expect(sheet.checkedNote == "Checked against revision 13." && lost.calls("GET").count == before + 1)
        other.open("GET /api/workflows/w1")
        await moved
        #expect(page.detail?.revision == 13 && !page.stale)
    }

    @Test func aCheckGoesOverToTheOtherPerson() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        let before = laptop.calls("GET").count
        let first = laptop.hold("GET /api/workflows/w1")
        async let check: Void = sheet.check()
        try await wait { laptop.calls("GET").count == before + 1 }
        let second = laptop.hold("GET /api/workflows/w1")
        async let changed: Void = page.open(in: project(laptop.server.base, human: "h2"))
        try await wait { laptop.calls("GET").count == before + 2 }
        first.signal()
        await check
        second.signal()
        await changed
        #expect(sheet.checked)
        #expect(laptop.calls("GET").dropFirst(before).map { $0.header("X-Orcha-Local-Actor") } == ["h1", "h2", "h2"])
    }

    @Test func theCheckOfAClosedSheetDoesNotPushOutTheNextOne() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        func sheet() throws -> WorkflowActionModel {
            page.choose(.pause)
            guard case let .action(sheet)? = page.sheet else { throw CancellationError() }
            return sheet
        }
        let before = laptop.calls("GET").count
        let closed = try sheet()
        let first = laptop.hold("GET /api/workflows/w1")
        async let old: Void = closed.check()
        try await wait { laptop.calls("GET").count == before + 1 }
        closed.close()
        let next = try sheet()
        let second = laptop.hold("GET /api/workflows/w1")
        async let new: Void = next.check()
        try await wait { laptop.calls("GET").count == before + 2 }
        // The first answer is old now: the check of the closed sheet ends and does not ask again.
        first.signal()
        await old
        #expect(!closed.checked)
        second.signal()
        await new
        #expect(next.checkedNote == "Checked against revision 12." && next.canConfirm)
        #expect(laptop.calls("GET").count == before + 2)
    }

    @Test func aReasonHasTheLengthThatTheServerCounts() async throws {
        let laptop = try await Laptop()
        let (_, page) = await open(laptop)
        let sheet = try await checked(page)
        sheet.reason = String(repeating: "👨‍👩‍👧‍👦", count: 1000)
        #expect(sheet.reason.unicodeScalars.count == 4000)
    }

    @Test func anotherProjectOrPersonStartsWithoutTheSaveOfTheOneBefore() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop)
        let sheet = try await checked(page)
        laptop.hold("POST /api/workflows/w1/pause")
        sheet.confirm()
        try await wait { laptop.calls("POST").count == 1 }
        await flows.bind(project(laptop.server.base, id: "p2"))
        #expect(flows.saves.operation == nil && !flows.saves.busy)
        laptop.open("POST /api/workflows/w1/pause")
        try await Task.sleep(for: .milliseconds(300))
        #expect(flows.saves.operation == nil && flows.saves.notice == nil && flows.saves.count == 0)
    }

    @Test func withoutAPersonNothingIsSent() async throws {
        let laptop = try await Laptop()
        let (flows, page) = await open(laptop, human: nil)
        flows.saves.send(.workflow("w1", "pause", revision: 12, key: "k", reason: ""), label: "Pause", notice: .init(""))
        #expect(flows.saves.operation == .refused(WorkflowSaves.noHuman) && laptop.calls("POST").isEmpty)
        page.choose(.pause)
        guard case let .action(sheet)? = page.sheet else { Issue.record("no sheet"); return }
        await sheet.check()
        #expect(sheet.checkError == "Choose a current human member of this project to make this change." && !sheet.canConfirm)
    }

    @Test func aNoticeGoesAwayButNotTheNextOne() async throws {
        let laptop = try await Laptop()
        let (flows, _) = await open(laptop)
        flows.saves.say(WorkflowSaves.stillSaving)
        let first = try #require(flows.saves.notice)
        flows.saves.say(WorkflowSaves.stillSaving)
        flows.saves.clear(first)
        #expect(flows.saves.notice?.text == "Still saving — keep this sheet open.")
        flows.saves.clear(try #require(flows.saves.notice))
        #expect(flows.saves.notice == nil)
    }
}

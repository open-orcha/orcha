import Foundation
import Testing
@testable import Orcha

/// Autonomy and Send to QA: decoding with and without the new fields, the pair rule, the
/// questions a change leads to, and the needs-you rule for a task held for QA.

private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
    try JSONDecoder().decode(T.self, from: Data(json.utf8))
}

private func task(_ extra: String = "", status: String = "needs_verification") throws -> TaskDto {
    try decode(TaskDto.self, #"{"id":"t1","title":"T","status":"\#(status)"\#(extra.isEmpty ? "" : "," + extra)}"#)
}

@Suite struct TaskAutonomyDecodingTests {

    @Test func taskDecodesTheNewFields() throws {
        let t = try task("""
        "autonomy":"on","autonomy_revision":4,"autonomy_source":"project","workflow_id":"w1",
        "qa_hold":{"state":"stopped","failed":3,"tries":1,"reason":"3 failed rounds","at":"x"},
        "helper_parent_task_id":"p1","helper_level":1
        """)
        #expect(t.autonomyOn && t.autonomyRevision == 4 && t.autonomySource == "project")
        #expect(t.qaHold == QaHoldDto(state: "stopped", failed: 3, reason: "3 failed rounds"))
        #expect(t.workflowId == "w1" && t.helperParentTaskId == "p1" && t.helperLevel == 1)
    }

    @Test func taskFromAnOlderServerDecodes() throws {
        let t = try task()
        #expect(t.autonomy == nil && t.autonomySource == nil && t.qaHold == nil && t.workflowId == nil)
        #expect(!t.isInQa && t.waitsForVerification)
        #expect(!TaskAutonomyUx.showsAutonomy(t))
        let nulls = try task(#""autonomy":"off","autonomy_source":null,"qa_hold":null,"workflow_id":null"#)
        #expect(nulls.qaHold == nil && TaskAutonomyUx.showsAutonomy(nulls))
    }

    @Test func anOddValueKeepsTheTask() throws {
        let t = try task(#""autonomy":7,"qa_hold":"odd","helper_level":"x""#)
        #expect(t.id == "t1" && t.autonomy == nil && t.qaHold == nil)
    }

    @Test func projectSettingsDecode() throws {
        let d = try decode(TaskDefaultsDto.self, """
        {"container_id":"c","autonomy":"on","send_to_qa":"on","max_failed_qa_rounds":5,"revision":2,"updated_at":null,
         "updated_by_agent_id":null,"updated_by_alias":null,"qa_agent_id":"q","qa_agent_alias":"QA","open_autonomous_tasks":2,"tasks_turned_off":[]}
        """)
        #expect(d.autonomyOn && d.sendToQaOn && d.maxFailedQaRounds == 5 && d.qaAgentAlias == "QA" && d.openAutonomousTasks == 2)
        #expect(try decode(TaskDefaultsDto.self, "{}") == TaskDefaultsDto())
    }

    @Test func taskQaDecodesTheOwnChoice() throws {
        let on = try decode(QaTaskDto.self, #"{"on_done":{"enabled":true,"platform":null,"kind":null}}"#)
        #expect(on.hasOnDone && on.onDone?.enabled == true && on.isEmpty)
        let none = try decode(QaTaskDto.self, #"{"on_done":null}"#)
        #expect(none.hasOnDone && none.onDone == nil)
        #expect(try decode(QaTaskDto.self, #"{"requests":[]}"#).hasOnDone == false)
    }

    @Test func serverMessagesInBothShapesAreShown() {
        let coded = OrchaApiError(status: 422, body: #"{"detail":{"code":"autonomy_needs_qa","message":"Autonomy needs Send to QA."}}"#)
        #expect(InboxErrorText.describe(coded) == "Autonomy needs Send to QA.")
        #expect(InboxErrorText.describe(OrchaApiError(status: 403, body: #"{"detail":"this action requires the owner role"}"#))
                == "This action requires the owner role")
        #expect(InboxErrorText.describe(OrchaApiError(status: 403, body: "")) == OrchaApiError(status: 403, body: "").errorDescription)
    }
}

@Suite struct TaskAutonomyPairRuleTests {

    @Test func autonomyOnTakesSendToQaWithIt() {
        let both = TaskAutonomyUx.autonomyChange(true, now: TaskDefaultsDto())
        #expect(both == TaskDefaultsChange(autonomy: true, sendToQa: true))
        let body = both.json(actor: "h1").compactMapValues { $0 }
        #expect(Set(body.keys) == ["autonomy", "send_to_qa", "actor_agent_id"])
        #expect(body["autonomy"] as? String == "on" && body["send_to_qa"] as? String == "on")
        #expect(TaskAutonomyUx.autonomyChange(true, now: TaskDefaultsDto(sendToQa: "on")) == TaskDefaultsChange(autonomy: true))
        // Off leaves Send to QA as it is.
        #expect(TaskAutonomyUx.autonomyChange(false, now: TaskDefaultsDto(autonomy: "on", sendToQa: "on")) == TaskDefaultsChange(autonomy: false))
    }

    @Test func aTaskThatWaitsForAPersonIsBlocked() throws {
        let asks = try task(#""autonomy":"on","waits_for_person":{"reason":"question","text":"Comma or semicolon?","since":null,"message_id":null}"#, status: "in_progress")
        #expect(asks.displayStatus == "blocked" && asks.waitTag == "Answer question")
        let stopped = try task(#""qa_hold":{"state":"stopped"},"waits_for_person":{"reason":"qa_stopped"}"#, status: "needs_verification")
        #expect(stopped.displayStatus == "blocked" && stopped.waitTag == "QA stopped")
        let free = try task(#""waits_for_person":null"#, status: "in_progress")
        #expect(free.displayStatus == "in_progress" && free.waitTag == nil)
    }

    @Test func oneTasksQaIsLockedByTheAutonomyThatBroughtIt() throws {
        let project = try task(#""autonomy":"on","autonomy_source":"project""#, status: "in_progress")
        #expect(TaskAutonomyUx.qaLocked(project, sendToQa: true))
        #expect(!TaskAutonomyUx.qaLocked(project, sendToQa: false))
        let person = try task(#""autonomy":"on","autonomy_source":"person""#, status: "in_progress")
        #expect(TaskAutonomyUx.qaLocked(person, sendToQa: true))
        // Switched on by hand before Autonomy brought Send to QA with it.
        let byHand = try task(#""autonomy":"on""#, status: "in_progress")
        let off = try task(#""autonomy":"off","autonomy_source":"project""#, status: "in_progress")
        #expect(!TaskAutonomyUx.qaLocked(byHand, sendToQa: true) && !TaskAutonomyUx.qaLocked(off, sendToQa: true))
    }

    @Test func rootAndWorkflowTasksHideTheSwitches() throws {
        let known = try decode(QaTaskDto.self, #"{"on_done":null}"#)
        let plain = try task(#""autonomy":"off""#)
        #expect(TaskAutonomyUx.showsAutonomy(plain) && TaskAutonomyUx.showsSendToQa(plain, qa: known))
        #expect(!TaskAutonomyUx.showsSendToQa(plain, qa: nil) && !TaskAutonomyUx.showsSendToQa(plain, qa: QaTaskDto()))
        let root = try task(#""autonomy":"off","is_root":true"#)
        #expect(!TaskAutonomyUx.showsAutonomy(root) && !TaskAutonomyUx.showsSendToQa(root, qa: known))
        let step = try task(#""autonomy":"off","workflow_id":"w1""#)
        #expect(TaskAutonomyUx.showsAutonomy(step) && !TaskAutonomyUx.showsSendToQa(step, qa: known))
    }

    @Test func finishedTasksAreDisabled() throws {
        let states = try ["completed", "cancelled", "needs_verification"].map { try task(status: $0) }
        #expect(states.map(TaskAutonomyUx.isFinished) == [true, true, false])
    }
}

@MainActor
@Suite struct NewTasksModelTests {
    private let bothOn = TaskDefaultsDto(autonomy: "on", sendToQa: "on")

    private func loaded(_ value: TaskDefaultsDto) async -> NewTasksModel {
        let m = NewTasksModel()
        await m.load { value }
        return m
    }

    @Test func anOlderServerShowsNothing() async {
        let m = NewTasksModel()
        await m.load { throw OrchaApiError(status: 404, body: "") }
        #expect(m.hidden && m.loadError == nil)
        await m.load { throw OrchaApiError(status: 500, body: "") }
        #expect(!m.hidden && m.loadError != nil)
    }

    @Test func aFailedChangeGoesBackAndShowsTheServersMessage() async throws {
        let m = await loaded(TaskDefaultsDto())
        let change = try #require(m.askAutonomy(true))
        let ok = await m.save(change) { _ in
            #expect(m.autonomyOn && m.sendToQaOn && m.busy)
            throw OrchaApiError(status: 403, body: #"{"detail":"not allowed here"}"#)
        }
        #expect(!ok && !m.autonomyOn && !m.sendToQaOn && !m.busy)
        #expect(m.actionError == "Not allowed here")
    }

    @Test func aMissingQaAgentAsksAndTheAnswerRepeatsTheChange() async throws {
        let m = await loaded(TaskDefaultsDto())
        let refuse: (TaskDefaultsChange) async throws -> TaskDefaultsDto = { _ in
            throw OrchaApiError(status: 409, body: #"{"detail":{"code":"qa_agent_required","message":"Send to QA needs a QA agent."}}"#)
        }
        await m.save(try #require(m.askAutonomy(true)), put: refuse)
        var change = try #require(m.qaAgentQuestion).change
        #expect(change == TaskDefaultsChange(autonomy: true, sendToQa: true))
        #expect(m.autonomyOn && m.actionError == nil)
        m.cancelQuestion()
        #expect(m.qaAgentQuestion == nil && !m.autonomyOn && !m.sendToQaOn)

        change.createQaAgent = true
        let ok = await m.save(change) { sent in
            #expect(sent.createQaAgent == true && sent.autonomy == true && sent.sendToQa == true)
            return bothOn
        }
        #expect(ok && m.autonomyOn && m.sendToQaOn && m.pending == nil)
    }

    @Test func autonomyOffAsksAboutOpenTasksOnlyWhenThereAreSome() async {
        var value = bothOn
        let none = await loaded(value)
        #expect(none.askAutonomy(false) == TaskDefaultsChange(autonomy: false) && none.openTasksQuestion == nil)
        value.openAutonomousTasks = 3
        let m = await loaded(value)
        #expect(m.askAutonomy(false) == nil && m.openTasksQuestion == 3 && !m.autonomyOn)
        m.cancelQuestion()
        #expect(m.openTasksQuestion == nil && m.autonomyOn)
        #expect(TaskAutonomyUx.openTasksLabel(1) == "Also 1 open task" && TaskAutonomyUx.openTasksLabel(3) == "Also 3 open tasks")
    }
}

@Suite struct InQaNeedsYouTests {

    private func held(_ state: String, reason: String? = nil) throws -> TaskDto {
        try task(#""qa_hold":{"state":"\#(state)","failed":1,"reason":\#(reason.map { "\"\($0)\"" } ?? "null")}"#)
    }

    private func needs(_ t: TaskDto) -> [String] {
        NeedsYou.items(tasks: [t], requests: [], humanId: "h1", qa: nil).map(\.id)
    }

    @Test func aTaskHeldForQaNeedsNobody() throws {
        for state in ["waiting", "retry"] {
            let t = try held(state)
            #expect(t.isInQa && !t.waitsForVerification && t.qaStoppedText == nil)
            #expect(needs(t).isEmpty && MobileUx.needsMe([t]).isEmpty)
            #expect(MobileUx.statusCopy(t.displayStatus) == "in QA" && LStatusGlyph.label(for: t.displayStatus) == "In QA")
        }
    }

    @Test func aStoppedTaskNeedsYouAndSaysWhy() throws {
        let t = try held("stopped", reason: "3 failed QA rounds")
        #expect(needs(t) == ["verify:t1"] && MobileUx.needsMe([t]).count == 1)
        #expect(t.qaStoppedText == "QA stopped: 3 failed QA rounds" && t.displayStatus == "needs_verification")
        #expect(try held("stopped").qaStoppedText == "QA stopped. This task needs you.")
    }

    @Test func aHoldOnOtherStatusesChangesNothing() throws {
        let t = try task(#""qa_hold":{"state":"waiting"}"#, status: "in_progress")
        #expect(!t.isInQa && t.displayStatus == "in_progress")
        #expect(try held("fixing").waitsForVerification)
    }

    @MainActor @Test func notificationsLeaveOutTasksInQa() throws {
        func snap(_ state: String) throws -> ContainerSnapshot {
            try decode(ContainerSnapshot.self, #"{"container":{"id":"c","name":"P","status":"active"},"agents":[],"requests":[],"tasks":[{"id":"t1","title":"T","status":"needs_verification","qa_hold":{"state":"\#(state)"}}]}"#)
        }
        let c = StoredContainer(id: "c", displayName: "P", baseUrl: "http://x", humanAgentId: "h1", humanAlias: "h",
                                pairingToken: nil, accessToken: nil, remoteBaseUrl: nil)
        #expect(NotificationCoordinator.needsYou(try snap("waiting"), container: c).isEmpty)
        #expect(NotificationCoordinator.needsYou(try snap("stopped"), container: c).count == 1)
    }

    @Test func aPlanNeedsApprovalOnlyWithAutonomyOff() throws {
        let plan = #""plan_message":{"body":"plan"},"autonomy":"#
        #expect(needs(try task(plan + #""off""#, status: "in_progress")) == ["plan:t1"])
        #expect(needs(try task(plan + #""on""#, status: "in_progress")).isEmpty)
    }
}

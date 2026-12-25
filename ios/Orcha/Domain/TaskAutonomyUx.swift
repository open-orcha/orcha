import Foundation

/// Rules and texts for Autonomy and Send to QA. The server enforces the same rules.
enum TaskAutonomyUx {
    static let pairNote = "Autonomy needs Send to QA."
    static let taskPairNote = "Autonomy needs Send to QA. Turn off Autonomy first."
    static let ownerOnly = "Only the project owner can change Autonomy."
    static let finishedNote = "This task is finished, so these settings no longer change."
    static let missingHuman = "Pairing is missing the human identity. Reconnect this Embodent first."
    static let roundsRange = 1...10

    // MARK: project settings

    /// Autonomy ON takes Send to QA with it, in one change.
    static func autonomyChange(_ on: Bool, now: TaskDefaultsDto) -> TaskDefaultsChange {
        TaskDefaultsChange(autonomy: on, sendToQa: on && !now.sendToQaOn ? true : nil)
    }

    /// The server needs to know which agent tests (409 `qa_agent_required`).
    static func needsQaAgent(_ error: Error) -> Bool {
        guard let api = error as? OrchaApiError, api.status == 409 else { return false }
        return InboxErrorText.detail(api.body)?.code == "qa_agent_required"
    }

    static func openTasksLabel(_ n: Int) -> String { "Also \(n) open \(n == 1 ? "task" : "tasks")" }

    // MARK: one task

    static func isFinished(_ task: TaskDto) -> Bool { task.status == "completed" || task.status == "cancelled" }

    /// Hidden for the root task, and on a server that does not send the value.
    static func showsAutonomy(_ task: TaskDto) -> Bool { !task.isRoot && task.autonomy != nil }

    /// Hidden for the root task, a workflow's task, and a server without the choice.
    static func showsSendToQa(_ task: TaskDto, qa: QaTaskDto?) -> Bool {
        !task.isRoot && task.workflowId == nil && qa?.hasOnDone == true
    }

    /// Why the switches are off, in one line under them; nil when they can change.
    static func why(_ task: TaskDto, showsAutonomy: Bool, isOwner: Bool) -> String? {
        if isFinished(task) { return finishedNote }
        return showsAutonomy && !isOwner ? ownerOnly : nil
    }

    /// Autonomy brings Send to QA with it (from the project, a person's switch or the task it helps),
    /// so QA cannot go off before Autonomy.
    static func qaLocked(_ task: TaskDto, sendToQa: Bool) -> Bool {
        sendToQa && task.autonomyOn && task.autonomySource != nil && !isFinished(task)
    }
}

extension TaskDto {
    var autonomyOn: Bool { autonomy == "on" }

    /// Finished work that QA is testing: no person is asked for anything.
    var isInQa: Bool {
        status == "needs_verification" && (qaHold?.state == "waiting" || qaHold?.state == "retry")
    }

    /// Finished work that waits for a person.
    var waitsForVerification: Bool { status == "needs_verification" && !isInQa }

    /// An undecided plan that waits for a person. With Autonomy on, the agent goes on by itself.
    var waitsForPlanApproval: Bool {
        status == "in_progress" && planMessage != nil && planDecision == nil && !autonomyOn
    }

    /// Why QA stopped and a person has to look; nil when QA did not stop.
    var qaStoppedText: String? {
        guard status == "needs_verification", qaHold?.state == "stopped" else { return nil }
        let reason = (qaHold?.reason ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return reason.isEmpty ? "QA stopped. This task needs you." : "QA stopped: \(reason)"
    }

    /// The status to show and group by: "blocked" while a person has to act, "in_qa" for a task held for QA.
    var displayStatus: String { waitsForPerson != nil ? "blocked" : isInQa ? "in_qa" : status }

    /// What a blocked task waits for, in two words.
    var waitTag: String? {
        switch waitsForPerson?.reason {
        case "plan": "Approve plan"
        case "question": "Answer question"
        case "qa_stopped": "QA stopped"
        default: nil
        }
    }
}

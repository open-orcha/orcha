import Foundation

// What a person can do with one task of a workflow (Android: `WorkflowLogic.kt` and the descriptions
// of `WorkflowTaskActionSheet.kt`), word for word.
extension WorkflowUx {
    enum TaskAction: String, CaseIterable, Sendable {
        case prepare, retry, release, hold, stop
        case reissueStop = "reissue_stop"
        case releaseLostWorker = "release_lost_worker"
        case withdraw, dependencies
        case submitOutsideResult = "submit_outside_result"
        case withdrawEvidence = "withdraw_evidence"
        case addEvidence = "add_evidence"

        var label: String {
            switch self {
            case .prepare: "Prepare task"
            case .retry: "Retry task"
            case .release: "Release holds"
            case .hold: "Put on hold"
            case .stop: "Stop this task"
            case .reissueStop: "Send stop again"
            case .releaseLostWorker: "Release lost worker"
            case .withdraw: "Withdraw from scope"
            case .dependencies: "Edit prerequisites"
            case .submitOutsideResult: "Submit outside result"
            case .withdrawEvidence: "Withdraw outside result"
            case .addEvidence: "Replace missing evidence"
            }
        }

        /// It is red and asks a second time before it sends the change.
        var danger: Bool { [.stop, .releaseLostWorker, .withdraw, .withdrawEvidence].contains(self) }
        /// It shows only after a tap on More.
        var underMore: Bool { [.hold, .reissueStop, .dependencies, .submitOutsideResult, .addEvidence].contains(self) }

        var about: String {
            switch self {
            case .prepare: "Set what done means and who does it. Preparing does not start the task; Review start releases prepared tasks."
            case .retry: "This begins a new attempt through the scheduler. Dependencies, holds and task autonomy still apply."
            case .release: "Only the selected holds are removed. All other holds, owner decisions and prerequisites remain; releasing a hold does not promise the task will run."
            case .hold: "The task will not start while this hold remains. Existing prerequisites and start holds stay in place."
            case .stop: "This sends a stop request. The task remains Stopping until Embodent confirms shutdown; requesting a stop is not confirmation that the worker is gone."
            case .reissueStop: "Send the existing stop instruction again. This does not restart the waiting period or confirm shutdown."
            case .releaseLostWorker: "This worker may still be running outside Embodent. Embodent will refuse anything it sends from now on. Releasing it does not accept the task or confirm shutdown."
            case .withdraw: "The task leaves required scope without being accepted. This cannot be undone; remaining dependents must be resolved first. Goal acceptance will need review again."
            case .dependencies: "Saving may make this task eligible. It does not accept or withdraw an old prerequisite. Goal acceptance will need review again."
            case .submitOutsideResult: "Saving a real outside result does not accept it. It waits for review under the same holds, dependencies and turn rules. No worker starts from this submission."
            case .withdrawEvidence: "This withdraws the proposed outside result, not the required task. The task waits for an explicit owner decision; it will not restart automatically. Other holds stay in place."
            case .addEvidence: "This saves a new evidence set for the missing current result. Earlier files and acceptance records remain unchanged. Review the newly saved evidence separately before accepting."
            }
        }
    }

    /// "Retry task" reads "Let worker start" after an outside result was withdrawn.
    static func label(_ action: TaskAction, of task: WorkflowTaskDto) -> String {
        action == .retry && task.awaitingOwnerDecision == "evidence_withdrawn" ? "Let worker start" : action.label
    }

    struct TaskActionRow: Equatable, Sendable {
        let action: TaskAction
        /// Why it is off, or nil.
        let reason: String?
    }

    /// The actions in the server's order, each with the reason when it is off.
    static func taskActions(_ w: WorkflowDto, _ task: WorkflowTaskDto, hasHuman: Bool) -> [TaskActionRow] {
        var rows: [TaskActionRow] = []
        for action in task.availableActions.compactMap({ TaskAction(rawValue: $0.action) }) where !rows.contains(where: { $0.action == action }) {
            rows.append(TaskActionRow(action: action, reason: taskReason(w, task, action, hasHuman: hasHuman)))
        }
        return rows
    }

    static func taskReason(_ w: WorkflowDto, _ task: WorkflowTaskDto, _ action: TaskAction, hasHuman: Bool) -> String? {
        taskReason(w, task, action.rawValue, hasHuman: hasHuman)
    }

    static func taskReason(_ w: WorkflowDto, _ task: WorkflowTaskDto, _ action: String, hasHuman: Bool) -> String? {
        if w.hidden { return restoreFirst }
        return reason(for: action, in: task.availableActions, capability: w.capability, hasHuman: hasHuman)
    }

    /// The holds that this person can release now.
    static func releasableHolds(_ task: WorkflowTaskDto) -> [String] {
        task.availableActions.first { $0.action == TaskAction.release.rawValue && $0.enabled }?.holds ?? []
    }

    static func holdLabel(_ hold: String, of task: WorkflowTaskDto) -> String {
        hold == "start" ? "Start hold" : "Human hold" + (task.humanHoldReason.map { ": \($0)" } ?? "")
    }

    /// Release lost worker: why the server does not allow it yet, or nil.
    static func releaseWait(_ task: WorkflowTaskDto, timeZone: TimeZone = .current) -> String? {
        guard !task.displayState.releaseAvailable else { return nil }
        return task.displayState.releaseAvailableAt.map { "Release becomes available at \(clock($0, timeZone: timeZone))." }
            ?? "Wait until the server confirms that lost-worker release is available."
    }

    /// Who can do a task: every agent, and of the people only the one who uses the app.
    static func assignees(_ agents: [AgentDto], me: String?) -> [AgentDto] {
        agents.filter { $0.kind != "human" || $0.id == me }
    }
}

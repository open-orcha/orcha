import Foundation

// What a person can do with a workflow, and the reason when an action is off (Android:
// `WorkflowLogic.kt` and the descriptions of `WorkflowMenuSheet.kt`), word for word.
extension WorkflowUx {
    /// The actions of the workflow page that the iPhone has, in Android's order. The others
    /// (tasks, settings, review and finish) come with their own screens.
    enum MenuAction: String, CaseIterable, Sendable {
        case pause, resume

        var label: String {
            switch self {
            case .pause: "Pause new starts"
            case .resume: "Resume workflow"
            }
        }

        var about: String {
            switch self {
            case .pause: "No new tasks start while paused. Running work continues and is not stopped."
            case .resume: "New starts are allowed again. Holds, dependencies and owner decisions stay in place."
            }
        }

        /// The rows that stand together in the list of actions.
        static let groups: [[MenuAction]] = [[.pause, .resume]]
    }

    /// The big button of the page: the first of these that the server allows now, or nil.
    /// (Android shows Finish checklist when there is none.)
    static func mainAction(_ w: WorkflowDto, hasHuman: Bool) -> MenuAction? {
        [MenuAction.resume].first { menuReason(w, $0, hasHuman: hasHuman) == nil }
    }

    /// The list of actions: all but the one that is the big button.
    static func listedActions(_ w: WorkflowDto, hasHuman: Bool) -> [[MenuAction]] {
        let main = mainAction(w, hasHuman: hasHuman)
        return MenuAction.groups.map { $0.filter { $0 != main } }.filter { !$0.isEmpty }
    }

    /// Why the action is off, or nil when this person can do it now.
    static func menuReason(_ w: WorkflowDto, _ action: MenuAction, hasHuman: Bool) -> String? {
        actionReason(w, action.rawValue, hasHuman: hasHuman)
    }

    static func actionReason(_ w: WorkflowDto, _ action: String, hasHuman: Bool) -> String? {
        if w.hidden, action != "restore" { return "Restore this hidden workflow before making changes." }
        return reason(for: action, in: w.availableActions, capability: w.capability, hasHuman: hasHuman)
    }

    /// The server's answer for one action decides.
    private static func reason(for action: String, in actions: [WorkflowAvailableActionDto],
                               capability: WorkflowCapabilityDto, hasHuman: Bool) -> String? {
        guard hasHuman else { return "Choose a current human member of this project to make this change." }
        if ["integration_required", "local_workflow_writes_unavailable"].contains(capability.reason),
           let reason = readOnlyReason(project: nil, workflow: capability, hasHuman: true) {
            return reason
        }
        let answer = actions.first { $0.action == action }
        if answer?.enabled == true { return nil }
        return actionMessages[answer?.reason ?? ""] ?? unavailable
    }

    static let frozenReason = "Wait for the current save to finish."
    static let unavailable = "This action is not available in the current state. Refresh to check for changes."

    static let actionMessages: [String: String] = [
        "integration_required": "This action is not available on this server yet.",
        "approval_integration_required": "Task approval is not available on this server yet.",
        "human_required": "Choose a current human member of this project for this action.",
        "verified_sign_in_required": "Sign in as a current human member of this project for this hosted action.",
        "verified_member_required": "A current non-viewer project membership is required.",
        "workflow_owner_required": "Only this workflow’s owner can make this change.",
        "human_reviewer_required": "A current human reviewer is required.",
        "workflow_participation_required": "Only this workflow’s owner or a participating agent can do this.",
        "completion_not_authorized": "You do not have permission to accept this task result.",
        "workflow_not_active": "The workflow must be active before this action is available.",
        "project_not_active": "The project is not active.",
        "workflow_completed": "Completed workflows are read-only.",
        "workflow_terminal": "This workflow has ended. Only permitted recovery actions remain available.",
        "workflow_not_started": "Start the workflow before adding work as a participant.",
        "prepared_selection_required": "Prepare at least one task first: open a draft task and choose Prepare, then Start can release it.",
        "already_started": "This workflow has already started.",
        "workflow_not_paused": "The workflow is not paused.",
        "reservation_live": "The current worker or review turn must end first.",
        "task_not_prepared": "Prepare this task before releasing it.",
        "no_hold": "This task has no hold you can release.",
        "hold_owner_required": "Only the person who set this hold or the workflow owner may release it.",
        "hold_exists": "This task is already held by another person.",
        "task_already_started": "This task has already started.",
        "task_terminal": "This task has ended.",
        "task_not_waiting": "This task is not waiting. Stop its worker or wait for the current attempt.",
        "task_withdrawn": "This task was withdrawn from scope.",
        "task_has_dependents": "Resolve this task’s remaining dependents first.",
        "last_required_task": "The last required task cannot be withdrawn.",
        "task_history_present": "A task with work or review history cannot be moved.",
        "no_running_worker": "There is no running worker to stop.",
        "stop_already_requested": "A stop has already been requested. Use Send stop again if needed.",
        "stop_not_pending": "There is no pending stop request.",
        "already_released": "This worker has already been released.",
        "release_not_yet_available": "Wait until the server confirms that lost-worker release is available.",
        "owner_decision_required": "This task is waiting for its owner’s decision.",
        "owner_evidence_pending": "Review or withdraw the pending outside result first.",
        "evidence_not_pending": "There is no pending outside result to withdraw.",
        "outside_result_not_allowed": "An outside result cannot be submitted in this task’s current state.",
        "missing_evidence_required": "Only missing evidence can be replaced here.",
        "worker_live": "Wait for the worker to finish before replacing evidence.",
        "not_awaiting_review": "This task is not awaiting acceptance.",
        "evidence_version_stale": "The saved evidence changed. Refresh and review it again.",
        "evidence_not_saved": "Wait for evidence to finish saving before accepting.",
        "evidence_missing": "Add or restore the missing evidence before accepting.",
        "review_loop_unavailable": "There are no open review findings to resolve.",
        "withdrawal_not_allowed": "This task cannot be withdrawn in its current state.",
        "task_limit": "The workflow’s task limit has been reached.",
    ]
}

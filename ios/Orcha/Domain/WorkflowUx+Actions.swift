import Foundation

// What a person can do with a workflow, and the reason when an action is off (Android:
// `WorkflowLogic.kt` and the descriptions of `WorkflowMenuSheet.kt`), word for word.
extension WorkflowUx {
    /// The actions of the workflow page, in Android's order.
    enum MenuAction: String, CaseIterable, Sendable {
        case start, pause, resume
        case addTasks = "add_tasks"
        case importTasks = "import"
        case move
        case reviewRound = "review_round"
        case settings
        case transferOwner = "transfer_owner"
        case hide, restore, cancel, finish

        var label: String {
            switch self {
            case .start: "Review start"
            case .pause: "Pause workflow"
            case .resume: "Resume workflow"
            case .hide: "Hide workflow"
            case .restore: "Restore workflow"
            case .cancel: "Cancel workflow"
            case .reviewRound: "Record review outcome"
            case .finish: "Finish checklist"
            case .addTasks: "Add new tasks"
            case .importTasks: "Add existing tasks"
            case .move: "Move or remove tasks"
            case .settings: "Workflow settings"
            case .transferOwner: "Transfer ownership"
            }
        }

        /// The row in the list of actions.
        var listLabel: String {
            switch self {
            case .hide, .restore, .cancel, .reviewRound, .addTasks, .importTasks, .move, .settings, .transferOwner: label + "…"
            case .start, .pause, .resume, .finish: label
            }
        }

        /// It asks a second time before it sends the change.
        var danger: Bool { self == .cancel }

        var about: String {
            switch self {
            case .start: "Review start releases the prepared tasks below. Dependencies, holds and task autonomy still apply; nothing else starts."
            case .pause: "Every task in this workflow is paused. A running task is asked to stop and save its work, and no task starts or continues until you resume."
            case .resume: "Tasks paused with this workflow go on. A task that someone paused on its own stays paused. Holds, dependencies and owner decisions stay in place."
            case .hide: "Hidden workflows leave the main list. Nothing is deleted; you can restore it from Hidden workflows."
            case .restore: "Restore puts this workflow back in the main list."
            case .cancel: "Cancelling stops new starts and asks running workers to stop. Accepted results are kept. This cannot be undone."
            case .reviewRound: "The review outcome records findings. Acceptance of the delivered report is a separate action. Corrections and follow-up reviews use fresh tasks."
            case .finish: "Finishing closes the workflow once every required task and the goal are accepted."
            case .settings: "Changes apply to future starts. Running work is not changed."
            case .transferOwner: "The new owner makes the owner decisions from now on. You keep read access."
            case .move: "Moved tasks leave this workflow. Tasks moved nowhere become standalone tasks; their history stays."
            case .importTasks: "Existing tasks join this workflow with their history. Completed results need acceptance before they count."
            // The sheet says more: what a new task does depends on the workflow (`WorkflowAddTasksModel`).
            case .addTasks: "New tasks start with autonomy OFF. They are saved as drafts, with start holds."
            }
        }
    }

    /// The big button of the page: the first of these that the server allows now, else the checklist.
    static func mainAction(_ w: WorkflowDto, hasHuman: Bool) -> MenuAction {
        [.start, .resume].first { menuReason(w, $0, hasHuman: hasHuman) == nil } ?? .finish
    }

    /// The list of actions, in groups: all but the one that is the big button.
    static func listedActions(_ w: WorkflowDto, hasHuman: Bool) -> [[MenuAction]] {
        let main = mainAction(w, hasHuman: hasHuman)
        return [[MenuAction.start, .pause, .resume], [.addTasks, .importTasks, .move, .reviewRound], [.settings, .transferOwner], [w.hidden ? .restore : .hide, .cancel]].map { $0.filter { $0 != main } }.filter { !$0.isEmpty }
    }

    /// Why the action is off, or nil when this person can do it now.
    static func menuReason(_ w: WorkflowDto, _ action: MenuAction, hasHuman: Bool) -> String? {
        // Everybody can read the checklist: the check says what is missing.
        if action == .finish { return nil }
        // The sheet has the settings and the objectives: a right for one of them opens it. The new owner has its own sheet.
        if action == .settings, w.objectives.contains(where: { objectiveReason(w, $0.id, "edit_objective", hasHuman: hasHuman) == nil }) {
            return nil
        }
        if action == .settings { return actionReason(w, "patch", hasHuman: hasHuman) }
        if action == .hide || action == .restore, !w.availableActions.contains(where: { $0.action == action.rawValue }) {
            return "Hiding workflows is not available on this server."
        }
        return actionReason(w, action.rawValue, hasHuman: hasHuman)
    }

    static func actionReason(_ w: WorkflowDto, _ action: String, hasHuman: Bool) -> String? {
        if w.hidden, action != "restore" { return restoreFirst }
        return reason(for: action, in: w.availableActions, capability: w.capability, hasHuman: hasHuman)
    }

    /// The server's answer for one action decides.
    static func reason(for action: String, in actions: [WorkflowAvailableActionDto],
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

    // MARK: what an action will do

    /// "1 completed · 2 in progress".
    static func countsLine(_ counts: [String: Int]) -> String {
        counts.sorted { $0.key < $1.key }.map { "\($0.value) \(words($0.key))" }.joined(separator: " · ")
    }

    /// The server's "takes_turn_alone" as words.
    static func words(_ code: String) -> String { code.replacingOccurrences(of: "_", with: " ") }

    enum ImpactTone: Sendable { case good, bad }

    static func impactTone(_ status: String) -> ImpactTone? {
        switch status {
        case "refused", "blocked": .bad
        case "ready", "takes_turn_alone": .good
        default: nil
        }
    }

    // MARK: the ticks of Review start (the rule of the web: `startEligible` of WorkflowActions.tsx)

    static let nothingTicked = "Tick at least one task to start."
    static let nothingToRelease = "No task can be released. Prepare a task first."

    /// Start can release the task: also a task that waits for a prerequisite, and a step that no worker
    /// takes (a person, a gate, a watch). The server's `can_start` says only that a worker takes it now.
    static func canTick(_ t: WorkflowTaskDto) -> Bool {
        t.preparationState == "prepared" && t.startHold && t.withdrawnAt == nil && !["completed", "cancelled"].contains(t.status)
    }

    static func canTick(_ row: WorkflowImpactTaskDto, in w: WorkflowDto?) -> Bool {
        row.refusal == nil && w?.tasks.first { $0.id == row.id }.map { canTick($0) } == true
    }

    /// Ticked at first: each task that Start can release, but not a task that a person holds. The person can still tick that one.
    static func firstTicks(_ w: WorkflowDto) -> Set<String> {
        Set(w.tasks.filter { canTick($0) && $0.humanHoldBy == nil }.map(\.id))
    }

    /// What a task becomes. The server calls an open step of a person "blocked", because no worker takes
    /// it. Here it is ready, or it waits for its prerequisites.
    static func resultingStatus(_ row: WorkflowImpactTaskDto) -> String {
        let codes = Set(row.blockers.map(\.code))
        guard row.resultingStatus == "blocked", codes.contains("no_worker_step"),
              codes.isSubset(of: ["no_worker_step", "prerequisites", "workflow_turn"]) else { return row.resultingStatus }
        return codes.contains("prerequisites") ? waitsForPrerequisites : "ready"
    }

    /// The line under a tick row, or nil.
    static func startNote(_ row: WorkflowImpactTaskDto, in w: WorkflowDto?) -> String? {
        guard canTick(row, in: w) else {
            return row.refusal?.message ?? row.blockers.first { !["start_hold", "workflow_not_started"].contains($0.code) }?.message
                ?? "Cannot start right now."
        }
        if row.selected, resultingStatus(row) == waitsForPrerequisites { return "Starts after its prerequisites." }
        return row.blockers.first { $0.code == "human_hold" }?.message
    }

    private static let waitsForPrerequisites = "waiting_for_prerequisites"

    static func hiddenLine(_ w: WorkflowDto, name: String?) -> String {
        "Hidden by \(w.hiddenByAlias ?? name ?? "someone") · \(age(w.hiddenAt))"
    }

    static let restoreFirst = "Restore this hidden workflow before making changes."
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

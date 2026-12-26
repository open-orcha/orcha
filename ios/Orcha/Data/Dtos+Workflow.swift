import Foundation

// Workflow reads (`GET /api/containers/{cid}/workflows…`, `GET /api/workflows/{wid}`).
// Every field has a default, so an older server that leaves one out still decodes.

extension KeyedDecodingContainer {
    /// The value, or `fallback` when the key is missing or null.
    func value<T: Decodable>(_ key: Key, or fallback: T) throws -> T {
        try decodeIfPresent(T.self, forKey: key) ?? fallback
    }
}

/// What this person may do with workflows on this server, and why not.
struct WorkflowCapabilityDto: Decodable, Equatable, Sendable {
    var workflowRead = false
    var workflowHumanWrite = false
    var reason: String?

    enum CodingKeys: String, CodingKey {
        case reason
        case workflowRead = "workflow_read"
        case workflowHumanWrite = "workflow_human_write"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workflowRead = try c.value(.workflowRead, or: false)
        workflowHumanWrite = try c.value(.workflowHumanWrite, or: false)
        reason = try c.decodeIfPresent(String.self, forKey: .reason)
    }
}

/// One thing that blocks a task or the end of a workflow, in the server's words.
struct WorkflowBlockerDto: Decodable, Equatable, Sendable {
    var code = ""
    var message = ""
    var taskId: String?

    enum CodingKeys: String, CodingKey {
        case code, message
        case taskId = "task_id"
    }

    init(code: String = "", message: String = "", taskId: String? = nil) {
        self.code = code
        self.message = message
        self.taskId = taskId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        code = try c.value(.code, or: "")
        message = try c.value(.message, or: "")
        taskId = try c.decodeIfPresent(String.self, forKey: .taskId)
    }
}

/// One action of a workflow or a task: allowed for this person now, or why not.
struct WorkflowAvailableActionDto: Decodable, Equatable, Sendable {
    var action = ""
    var enabled = false
    /// A code of the server; the app has a sentence for it (`WorkflowUx.actionMessages`).
    var reason: String?
    /// Release holds: the holds ("start", "human") that this person can release.
    var holds: [String] = []

    enum CodingKeys: String, CodingKey { case action, enabled, reason, holds }

    init(action: String = "", enabled: Bool = false, reason: String? = nil, holds: [String] = []) {
        self.action = action
        self.enabled = enabled
        self.reason = reason
        self.holds = holds
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        action = try c.value(.action, or: "")
        enabled = try c.value(.enabled, or: false)
        reason = try c.decodeIfPresent(String.self, forKey: .reason)
        holds = try c.value(.holds, or: [])
    }
}

struct WorkflowCompletionDto: Decodable, Equatable, Sendable {
    var canFinish = false
    var blockers: [WorkflowBlockerDto] = []

    enum CodingKeys: String, CodingKey {
        case blockers
        case canFinish = "can_finish"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        canFinish = try c.value(.canFinish, or: false)
        blockers = try c.value(.blockers, or: [])
    }
}

struct WorkflowProgressDto: Decodable, Equatable, Sendable {
    var accepted = 0
    var total = 0
    var objectivesAccepted = 0
    var objectivesTotal = 0

    enum CodingKeys: String, CodingKey {
        case accepted, total
        case objectivesAccepted = "objectives_accepted"
        case objectivesTotal = "objectives_total"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        accepted = try c.value(.accepted, or: 0)
        total = try c.value(.total, or: 0)
        objectivesAccepted = try c.value(.objectivesAccepted, or: 0)
        objectivesTotal = try c.value(.objectivesTotal, or: 0)
    }
}

/// A repeat group: tasks that run again until the review reports the exit outcome.
struct WorkflowRepeatGroupDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var name = ""
    var memberTasks: [String] = []
    var reviewTask = ""
    var exitOutcome = ""
    var escalationOwnerId: String?
    var maxRounds = 5
    var currentRound = 0
    var state = ""

    enum CodingKeys: String, CodingKey {
        case id, name, state
        case memberTasks = "member_tasks"
        case reviewTask = "review_task"
        case exitOutcome = "exit_outcome"
        case escalationOwnerId = "escalation_owner_id"
        case maxRounds = "max_rounds"
        case currentRound = "current_round"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        name = try c.value(.name, or: "")
        memberTasks = try c.value(.memberTasks, or: [])
        reviewTask = try c.value(.reviewTask, or: "")
        exitOutcome = try c.value(.exitOutcome, or: "")
        escalationOwnerId = try c.decodeIfPresent(String.self, forKey: .escalationOwnerId)
        maxRounds = try c.value(.maxRounds, or: 5)
        currentRound = try c.value(.currentRound, or: 0)
        state = try c.value(.state, or: "")
    }
}

/// The state of a task in the server's words.
struct WorkflowDisplayStateDto: Decodable, Equatable, Sendable {
    var label = ""
    /// When "Release lost worker" becomes possible, and if it is possible now.
    var releaseAvailableAt: String?
    var releaseAvailable = false
    var warning: String?
    /// The warning is one for the task row too, not only for the task sheet.
    var listWarning = false

    enum CodingKeys: String, CodingKey {
        case label, warning
        case releaseAvailableAt = "release_available_at"
        case releaseAvailable = "release_available"
        case listWarning = "list_warning"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        label = try c.value(.label, or: "")
        releaseAvailableAt = try c.decodeIfPresent(String.self, forKey: .releaseAvailableAt)
        releaseAvailable = try c.value(.releaseAvailable, or: false)
        warning = try c.decodeIfPresent(String.self, forKey: .warning)
        listWarning = try c.value(.listWarning, or: false)
    }
}

/// Where one outcome of a step goes: next, step, return, ask_owner, exit_group or stop.
struct WorkflowRouteDto: Decodable, Equatable, Sendable {
    var outcome = ""
    var destination = ""
    var destinationTask: String?

    enum CodingKeys: String, CodingKey {
        case outcome, destination
        case destinationTask = "destination_task"
    }

    init(outcome: String = "", destination: String = "", destinationTask: String? = nil) {
        self.outcome = outcome
        self.destination = destination
        self.destinationTask = destinationTask
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        outcome = try c.value(.outcome, or: "")
        destination = try c.value(.destination, or: "")
        destinationTask = try c.decodeIfPresent(String.self, forKey: .destinationTask)
    }
}

/// Something that a review found.
struct WorkflowFindingDto: Decodable, Equatable, Sendable {
    var id: String?
    var text = ""

    enum CodingKeys: String, CodingKey { case id, text }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id)
        text = try c.value(.text, or: "")
    }
}

struct WorkflowTaskDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var title = ""
    var status = ""
    var autonomy = "off"
    var displayState = WorkflowDisplayStateDto()
    var blockers: [WorkflowBlockerDto] = []
    var assigneeIds: [String] = []
    var dependsOn: [String] = []
    var routes: [WorkflowRouteDto] = []
    /// "not_selected" when an outcome sent the work another way.
    var routeState: String?
    var repeatGroupId: String?
    var round: Int?
    var withdrawnAt: String?
    var withdrawnBy: String?
    /// The owner decision this task waits for: limit_reached, stalled, missing_outcome or ask_owner.
    var awaitingLoopDecision: String?
    var workRevision = 1
    /// "draft" or "prepared".
    var preparationState = ""
    /// The owner did not release the task yet.
    var startHold = false
    var humanHoldBy: String?
    var humanHoldReason: String?
    var currentEvidenceSetId: String?
    /// "missing" when the files of the current result are gone.
    var evidenceState: String?
    /// A result from outside Orcha that waits for its review.
    var outsideResultId: String?
    var acceptance: WorkflowAcceptanceDto?
    /// The step reports one of these outcomes when it ends.
    var outcomes: [Outcome] = []
    var definitionOfDone = ""
    /// Why the owner decides about the next attempt, for example "evidence_withdrawn".
    var awaitingOwnerDecision: String?
    /// Every action of the task that the server knows, allowed for this person or not.
    var availableActions: [WorkflowAvailableActionDto] = []

    /// The outcome that the step already reported for this result, or nil.
    var reportedOutcome: Reported?

    /// What the step is; nil on an older server and for a classic step.
    var step: WorkflowStepDto?
    var qa: WorkflowQaStepDto?
    var watch: WorkflowWatchDto?
    /// Every outcome that the step reported, the oldest first.
    var history: [WorkflowStepReportDto] = []

    struct Outcome: Decodable, Equatable, Sendable { var name = "" }

    struct Reported: Decodable, Equatable, Sendable {
        var outcome = ""
        var findings: [WorkflowFindingDto] = []
        var note = ""
        /// "human" when a person reported it, not the step itself.
        var reporterKind: String?
        var reporterId: String?
        /// The next step already started from this outcome: the server takes no other one for this result.
        var applied = false

        enum CodingKeys: String, CodingKey {
            case outcome, findings, note, applied
            case reporterKind = "reporter_kind"
            case reporterId = "reporter_id"
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            reporterId = try c.decodeIfPresent(String.self, forKey: .reporterId)
            outcome = try c.value(.outcome, or: "")
            findings = try c.value(.findings, or: [])
            note = try c.value(.note, or: "")
            reporterKind = try c.decodeIfPresent(String.self, forKey: .reporterKind)
            applied = try c.value(.applied, or: false)
        }
    }

    enum CodingKeys: String, CodingKey {
        case id, title, status, autonomy, blockers, routes, round, acceptance, outcomes, step, qa, watch, history
        case workRevision = "work_revision"
        case preparationState = "preparation_state"
        case startHold = "start_hold"
        case humanHoldBy = "human_hold_by"
        case humanHoldReason = "human_hold_reason"
        case currentEvidenceSetId = "current_evidence_set_id"
        case evidenceState = "evidence_state"
        case outsideResultId = "outside_result_id"
        case displayState = "display_state"
        case assigneeIds = "assignee_ids"
        case dependsOn = "depends_on"
        case routeState = "route_state"
        case repeatGroupId = "repeat_group_id"
        case withdrawnAt = "withdrawn_at"
        case withdrawnBy = "withdrawn_by"
        case awaitingLoopDecision = "awaiting_loop_decision"
        case definitionOfDone = "definition_of_done"
        case awaitingOwnerDecision = "awaiting_owner_decision"
        case availableActions = "available_actions"
        case reportedOutcome = "reported_outcome"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        title = try c.value(.title, or: "")
        status = try c.value(.status, or: "")
        step = try c.decodeIfPresent(WorkflowStepDto.self, forKey: .step)
        qa = try c.decodeIfPresent(WorkflowQaStepDto.self, forKey: .qa)
        watch = try c.decodeIfPresent(WorkflowWatchDto.self, forKey: .watch)
        history = try c.value(.history, or: [])
        autonomy = try c.value(.autonomy, or: "off")
        displayState = try c.value(.displayState, or: WorkflowDisplayStateDto())
        blockers = try c.value(.blockers, or: [])
        assigneeIds = try c.value(.assigneeIds, or: [])
        dependsOn = try c.value(.dependsOn, or: [])
        routes = try c.value(.routes, or: [])
        routeState = try c.decodeIfPresent(String.self, forKey: .routeState)
        repeatGroupId = try c.decodeIfPresent(String.self, forKey: .repeatGroupId)
        round = try c.decodeIfPresent(Int.self, forKey: .round)
        withdrawnAt = try c.decodeIfPresent(String.self, forKey: .withdrawnAt)
        withdrawnBy = try c.decodeIfPresent(String.self, forKey: .withdrawnBy)
        awaitingLoopDecision = try c.decodeIfPresent(String.self, forKey: .awaitingLoopDecision)
        workRevision = try c.value(.workRevision, or: 1)
        preparationState = try c.value(.preparationState, or: "")
        startHold = try c.value(.startHold, or: false)
        humanHoldBy = try c.decodeIfPresent(String.self, forKey: .humanHoldBy)
        humanHoldReason = try c.decodeIfPresent(String.self, forKey: .humanHoldReason)
        currentEvidenceSetId = try c.decodeIfPresent(String.self, forKey: .currentEvidenceSetId)
        evidenceState = try c.decodeIfPresent(String.self, forKey: .evidenceState)
        outsideResultId = try c.decodeIfPresent(String.self, forKey: .outsideResultId)
        acceptance = try c.decodeIfPresent(WorkflowAcceptanceDto.self, forKey: .acceptance)
        outcomes = try c.value(.outcomes, or: [])
        definitionOfDone = try c.value(.definitionOfDone, or: "")
        awaitingOwnerDecision = try c.decodeIfPresent(String.self, forKey: .awaitingOwnerDecision)
        reportedOutcome = try c.decodeIfPresent(Reported.self, forKey: .reportedOutcome)
        availableActions = try c.value(.availableActions, or: [])
    }
}

/// A part of the goal with its own acceptance.
struct WorkflowObjectiveDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var title = ""
    /// What done means.
    var criteria = ""
    var revision = 1
    var acceptedRevision: Int?
    /// The work revision of each task that the acceptance was for.
    var evidenceWork: [String: Int] = [:]
    var availableActions: [WorkflowAvailableActionDto] = []

    private struct Evidence: Decodable {
        var task_revisions: [String: Int]?
    }

    enum CodingKeys: String, CodingKey {
        case id, title, criteria, revision, evidence
        case acceptedRevision = "accepted_revision"
        case availableActions = "available_actions"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        title = try c.value(.title, or: "")
        criteria = try c.value(.criteria, or: "")
        revision = try c.value(.revision, or: 1)
        acceptedRevision = try c.decodeIfPresent(Int.self, forKey: .acceptedRevision)
        evidenceWork = try c.decodeIfPresent(Evidence.self, forKey: .evidence)?.task_revisions ?? [:]
        availableActions = try c.value(.availableActions, or: [])
    }
}

/// One review round and what came out of it.
struct WorkflowReviewRoundDto: Decodable, Equatable, Identifiable, Sendable {
    struct Artifact: Decodable, Equatable, Sendable {
        struct Item: Decodable, Equatable, Sendable {
            var deliverableVersion = 1
            var sha256 = ""

            enum CodingKeys: String, CodingKey {
                case sha256
                case deliverableVersion = "deliverable_version"
            }

            init(from decoder: Decoder) throws {
                let c = try decoder.container(keyedBy: CodingKeys.self)
                deliverableVersion = try c.value(.deliverableVersion, or: 1)
                sha256 = try c.value(.sha256, or: "")
            }
        }

        var items: [Item] = []

        enum CodingKeys: String, CodingKey { case items }

        init(from decoder: Decoder) throws {
            items = try decoder.container(keyedBy: CodingKeys.self).value(.items, or: [])
        }
    }

    var id = ""
    /// The review sequence that the round belongs to.
    var loopKey = ""
    var roundNumber = 0
    var outcome: String?
    var reviewTaskId = ""
    var reviewWorkRevision: Int?
    var reviewedTaskId: String?
    var reviewedWorkRevision: Int?
    var reviewedArtifact: Artifact?
    var correctionTaskId: String?
    var resolvedByOwner: String?
    var resolvedReason: String?

    enum CodingKeys: String, CodingKey {
        case id, outcome
        case loopKey = "loop_key"
        case roundNumber = "round_number"
        case reviewTaskId = "review_task_id"
        case reviewWorkRevision = "review_work_revision"
        case reviewedTaskId = "reviewed_task_id"
        case reviewedWorkRevision = "reviewed_work_revision"
        case reviewedArtifact = "reviewed_artifact"
        case correctionTaskId = "correction_task_id"
        case resolvedByOwner = "resolved_by_owner"
        case resolvedReason = "resolved_reason"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        loopKey = try c.value(.loopKey, or: "")
        roundNumber = try c.value(.roundNumber, or: 0)
        outcome = try c.decodeIfPresent(String.self, forKey: .outcome)
        reviewTaskId = try c.value(.reviewTaskId, or: "")
        reviewWorkRevision = try c.decodeIfPresent(Int.self, forKey: .reviewWorkRevision)
        reviewedTaskId = try c.decodeIfPresent(String.self, forKey: .reviewedTaskId)
        reviewedWorkRevision = try c.decodeIfPresent(Int.self, forKey: .reviewedWorkRevision)
        reviewedArtifact = try c.decodeIfPresent(Artifact.self, forKey: .reviewedArtifact)
        correctionTaskId = try c.decodeIfPresent(String.self, forKey: .correctionTaskId)
        resolvedByOwner = try c.decodeIfPresent(String.self, forKey: .resolvedByOwner)
        resolvedReason = try c.decodeIfPresent(String.self, forKey: .resolvedReason)
    }
}

/// One entry of the activity of a workflow.
struct WorkflowActivityDto: Decodable, Equatable, Identifiable, Sendable {
    /// The parts of the free-form `detail` that a person reads.
    struct Detail: Decodable, Equatable, Sendable {
        /// The reason, warning, supplier, note and message, in this order; an empty one is left out.
        var lines: [String] = []

        enum CodingKeys: String, CodingKey, CaseIterable { case reason, warning, supplier, note, message }

        init(from decoder: Decoder) throws {
            guard let c = try? decoder.container(keyedBy: CodingKeys.self) else { return }
            lines = CodingKeys.allCases.compactMap { key in
                if let text = try? c.decode(String.self, forKey: key) {
                    return text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : text
                }
                return (try? c.decode(Int.self, forKey: key)).map(String.init)
            }
        }
    }

    var id = ""
    var taskId: String?
    var actorAlias = ""
    var actorKind = ""
    var event = ""
    var detail: Detail?
    var createdAt = ""

    enum CodingKeys: String, CodingKey {
        case id, event, detail
        case taskId = "task_id"
        case actorAlias = "actor_alias"
        case actorKind = "actor_kind"
        case createdAt = "created_at"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        taskId = try c.decodeIfPresent(String.self, forKey: .taskId)
        actorAlias = try c.value(.actorAlias, or: "")
        actorKind = try c.value(.actorKind, or: "")
        event = try c.value(.event, or: "")
        detail = try c.decodeIfPresent(Detail.self, forKey: .detail)
        createdAt = try c.value(.createdAt, or: "")
    }
}

struct WorkflowActivityPageDto: Decodable, Equatable, Sendable {
    var activity: [WorkflowActivityDto] = []
    /// Where the earlier page starts; nil when there is none.
    var nextBeforeAt: String?
    var nextBeforeId: String?

    enum CodingKeys: String, CodingKey {
        case activity
        case nextBeforeAt = "next_before_at"
        case nextBeforeId = "next_before_id"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        activity = try c.value(.activity, or: [])
        nextBeforeAt = try c.decodeIfPresent(String.self, forKey: .nextBeforeAt)
        nextBeforeId = try c.decodeIfPresent(String.self, forKey: .nextBeforeId)
    }
}

/// `WorkflowDetail`: the list sends the same shape as the detail route.
struct WorkflowDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var title = ""
    var goal = ""
    var createdAt: String?
    var ownerHumanId = ""
    var status = "active"
    var executionMode = "serial"
    var launchEnabled = false
    var hidden = false
    var hiddenAt: String?
    var hiddenByHumanId: String?
    var hiddenByAlias: String?
    var capability = WorkflowCapabilityDto()
    var availableActions: [WorkflowAvailableActionDto] = []
    /// Goes up with each change. A write names the revision that the person saw.
    var revision = 0
    var goalRevision = 0
    var goalAcceptedRevision: Int?
    var taskLimit = 0
    var roundLimit = 0
    var limitReached = false
    /// 2: the workflow has routes, repeat groups and a count of agent turns.
    var semanticsVersion = 1
    /// A rehearsal: no agent works, and the QA counts are not real.
    var dryRun = false
    var turnAllowance = 40
    var turnsUsed = 0
    var progress = WorkflowProgressDto()
    var completion = WorkflowCompletionDto()
    var tasks: [WorkflowTaskDto] = []
    var repeatGroups: [WorkflowRepeatGroupDto] = []
    var reviewRounds: [WorkflowReviewRoundDto] = []
    var objectives: [WorkflowObjectiveDto] = []
    /// The server can give and check saved evidence; without it nothing can be accepted.
    var hasEvidence = false

    private struct Evidence: Decodable { let available: Bool? }

    enum CodingKeys: String, CodingKey {
        case id, title, goal, status, hidden, capability, revision, progress, completion, tasks, objectives
        case hasEvidence = "evidence_capability"
        case hiddenAt = "hidden_at"
        case hiddenByHumanId = "hidden_by_human_id"
        case hiddenByAlias = "hidden_by_alias"
        case availableActions = "available_actions"
        case goalRevision = "goal_revision"
        case goalAcceptedRevision = "goal_accepted_revision"
        case taskLimit = "task_limit"
        case roundLimit = "round_limit"
        case limitReached = "limit_reached"
        case semanticsVersion = "semantics_version"
        case dryRun = "dry_run"
        case turnAllowance = "turn_allowance"
        case turnsUsed = "turns_used"
        case reviewRounds = "review_rounds"
        case createdAt = "created_at"
        case ownerHumanId = "owner_human_id"
        case executionMode = "execution_mode"
        case launchEnabled = "launch_enabled"
        case repeatGroups = "repeat_groups"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        title = try c.value(.title, or: "")
        goal = try c.value(.goal, or: "")
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt)
        ownerHumanId = try c.value(.ownerHumanId, or: "")
        status = try c.value(.status, or: "active")
        executionMode = try c.value(.executionMode, or: "serial")
        launchEnabled = try c.value(.launchEnabled, or: false)
        hidden = try c.value(.hidden, or: false)
        hiddenAt = try c.decodeIfPresent(String.self, forKey: .hiddenAt)
        hiddenByHumanId = try c.decodeIfPresent(String.self, forKey: .hiddenByHumanId)
        hiddenByAlias = try c.decodeIfPresent(String.self, forKey: .hiddenByAlias)
        capability = try c.value(.capability, or: WorkflowCapabilityDto())
        availableActions = try c.value(.availableActions, or: [])
        revision = try c.value(.revision, or: 0)
        goalRevision = try c.value(.goalRevision, or: 0)
        goalAcceptedRevision = try c.decodeIfPresent(Int.self, forKey: .goalAcceptedRevision)
        taskLimit = try c.value(.taskLimit, or: 0)
        roundLimit = try c.value(.roundLimit, or: 0)
        limitReached = try c.value(.limitReached, or: false)
        semanticsVersion = try c.value(.semanticsVersion, or: 1)
        dryRun = try c.value(.dryRun, or: false)
        turnAllowance = try c.value(.turnAllowance, or: 40)
        turnsUsed = try c.value(.turnsUsed, or: 0)
        progress = try c.value(.progress, or: WorkflowProgressDto())
        completion = try c.value(.completion, or: WorkflowCompletionDto())
        tasks = try c.value(.tasks, or: [])
        repeatGroups = try c.value(.repeatGroups, or: [])
        reviewRounds = try c.value(.reviewRounds, or: [])
        objectives = try c.value(.objectives, or: [])
        hasEvidence = try c.decodeIfPresent(Evidence.self, forKey: .hasEvidence)?.available ?? false
    }
}

struct WorkflowListDto: Decodable, Equatable, Sendable {
    var workflows: [WorkflowDto] = []
    var capability = WorkflowCapabilityDto()
    var nextCursor: String?

    enum CodingKeys: String, CodingKey {
        case workflows, capability
        case nextCursor = "next_cursor"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workflows = try c.value(.workflows, or: [])
        capability = try c.value(.capability, or: WorkflowCapabilityDto())
        nextCursor = try c.decodeIfPresent(String.self, forKey: .nextCursor)
    }
}

/// What the server saved for one write, found by its idempotency key.
struct WorkflowReceiptDto: Decodable, Sendable {
    /// "saved" or "not_found".
    var status = ""
    var result: WorkflowDto?

    enum CodingKeys: String, CodingKey { case status, result }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = try c.value(.status, or: "")
        result = try c.decodeIfPresent(WorkflowDto.self, forKey: .result)
    }
}

import Foundation

// One task of a workflow, for the task sheet and the task page: what was accepted, the saved
// evidence, the round it runs in, and which workflow a task belongs to.

/// A saved file of a task's work (`AcceptedEvidenceItem` and `SavedEvidenceItem` have one shape).
struct WorkflowEvidenceItemDto: Decodable, Equatable, Sendable {
    var itemId = ""
    var deliverableId = ""
    var deliverableVersion = 1
    var sha256 = ""
    var kind: String?
    var source: String?
    var snapshotPhase: String?
    var complete: Bool?
    var storageState: String?
    var capturedByAlias: String?

    enum CodingKeys: String, CodingKey {
        case sha256, kind, source, complete
        case itemId = "item_id"
        case deliverableId = "deliverable_id"
        case deliverableVersion = "deliverable_version"
        case snapshotPhase = "snapshot_phase"
        case storageState = "storage_state"
        case capturedByAlias = "captured_by_alias"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        itemId = try c.value(.itemId, or: "")
        deliverableId = try c.value(.deliverableId, or: "")
        deliverableVersion = try c.value(.deliverableVersion, or: 1)
        sha256 = try c.value(.sha256, or: "")
        kind = try c.decodeIfPresent(String.self, forKey: .kind)
        source = try c.decodeIfPresent(String.self, forKey: .source)
        snapshotPhase = try c.decodeIfPresent(String.self, forKey: .snapshotPhase)
        complete = try c.decodeIfPresent(Bool.self, forKey: .complete)
        storageState = try c.decodeIfPresent(String.self, forKey: .storageState)
        capturedByAlias = try c.decodeIfPresent(String.self, forKey: .capturedByAlias)
    }
}

/// Who accepted which revision of a task, and the files that were accepted.
struct WorkflowAcceptanceDto: Decodable, Equatable, Sendable {
    var workRevision = 1
    var actorKind = "human"
    var actorAlias = ""
    var autonomyAtAcceptance = "off"
    var acceptanceSource = ""
    var evidenceItems: [WorkflowEvidenceItemDto] = []
    var acceptedAt = ""

    enum CodingKeys: String, CodingKey {
        case workRevision = "work_revision"
        case actorKind = "actor_kind"
        case actorAlias = "actor_alias"
        case autonomyAtAcceptance = "autonomy_at_acceptance"
        case acceptanceSource = "acceptance_source"
        case evidenceItems = "evidence_items"
        case acceptedAt = "accepted_at"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workRevision = try c.value(.workRevision, or: 1)
        actorKind = try c.value(.actorKind, or: "human")
        actorAlias = try c.value(.actorAlias, or: "")
        autonomyAtAcceptance = try c.value(.autonomyAtAcceptance, or: "off")
        acceptanceSource = try c.value(.acceptanceSource, or: "")
        evidenceItems = try c.value(.evidenceItems, or: [])
        acceptedAt = try c.value(.acceptedAt, or: "")
    }
}

/// `GET /api/workflows/{wid}/tasks/{tid}/evidence`: the saved sets, the newest first.
struct WorkflowEvidencePageDto: Decodable, Equatable, Sendable {
    struct EvidenceSet: Decodable, Equatable, Identifiable, Sendable {
        var id = ""
        var workRevision = 1
        var resultRevision = 0
        /// pending, saved, missing or superseded.
        var state = ""
        /// "acceptance", or "attempt_record" for a set that nobody can accept.
        var purpose = ""
        var missingReason: String?
        var items: [WorkflowEvidenceItemDto] = []

        enum CodingKeys: String, CodingKey {
            case state, purpose, items
            case id = "evidence_set_id"
            case workRevision = "work_revision"
            case resultRevision = "result_revision"
            case missingReason = "missing_reason"
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.value(.id, or: "")
            workRevision = try c.value(.workRevision, or: 1)
            resultRevision = try c.value(.resultRevision, or: 0)
            state = try c.value(.state, or: "")
            purpose = try c.value(.purpose, or: "")
            missingReason = try c.decodeIfPresent(String.self, forKey: .missingReason)
            items = try c.value(.items, or: [])
        }
    }

    var currentSetId: String?
    var sets: [EvidenceSet] = []
    /// Where the earlier page starts; nil when there is none.
    var nextBeforeRevision: Int?

    enum CodingKeys: String, CodingKey {
        case sets
        case currentSetId = "current_evidence_set_id"
        case nextBeforeRevision = "next_before_revision"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        currentSetId = try c.decodeIfPresent(String.self, forKey: .currentSetId)
        sets = try c.value(.sets, or: [])
        nextBeforeRevision = try c.decodeIfPresent(Int.self, forKey: .nextBeforeRevision)
    }
}

/// `GET /api/tasks/{tid}/round-context`: the round that a task of a repeat group runs in.
struct WorkflowRoundContextDto: Decodable, Equatable, Sendable {
    struct Group: Decodable, Equatable, Sendable {
        var name = ""
        var round = 0
        var maxRounds = 0
        var reviewStep: String?
        var exitOutcome = ""
        var trigger: String?
        /// What the last round reported, and what it found.
        var outcome: String?
        var findings: [String] = []
        var ownerNote: String?

        enum CodingKeys: String, CodingKey {
            case name, round
            case maxRounds = "max_rounds"
            case reviewStep = "review_step"
            case exitOutcome = "exit_outcome"
            case thisRound = "this_round"
        }

        private struct ThisRound: Decodable {
            struct Finding: Decodable { var text: String? }
            var trigger: String?
            var outcome: String?
            var findings: [Finding]?
            var ownerNote: String?

            enum CodingKeys: String, CodingKey {
                case trigger, outcome, findings
                case ownerNote = "owner_note"
            }
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            name = try c.value(.name, or: "")
            round = try c.value(.round, or: 0)
            maxRounds = try c.value(.maxRounds, or: 0)
            reviewStep = try c.decodeIfPresent(String.self, forKey: .reviewStep)
            exitOutcome = try c.value(.exitOutcome, or: "")
            let now = try c.decodeIfPresent(ThisRound.self, forKey: .thisRound)
            trigger = now?.trigger
            outcome = now?.outcome
            findings = now?.findings?.compactMap(\.text) ?? []
            ownerNote = now?.ownerNote
        }
    }

    var group: Group?
}

/// `GET /api/containers/{cid}/workflow-task-search`: `selected` repeats the asked tasks, each one
/// with the workflow it belongs to.
struct WorkflowTaskSearchDto: Decodable, Equatable, Sendable {
    struct Choice: Decodable, Equatable, Identifiable, Sendable {
        var id = ""
        var title = ""
        var status = ""
        var isRoot = false
        var workflowId: String?

        enum CodingKeys: String, CodingKey {
            case id, title, status
            case isRoot = "is_root"
            case workflowId = "workflow_id"
        }

        init(id: String, title: String, status: String = "", isRoot: Bool = false, workflowId: String? = nil) {
            self.id = id
            self.title = title
            self.status = status
            self.isRoot = isRoot
            self.workflowId = workflowId
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.value(.id, or: "")
            title = try c.value(.title, or: "")
            status = try c.value(.status, or: "")
            isRoot = try c.value(.isRoot, or: false)
            workflowId = try c.decodeIfPresent(String.self, forKey: .workflowId)
        }
    }

    /// The tasks that match the search, and the ones that the app asked for by id.
    var results: [Choice] = []
    var selected: [Choice] = []

    enum CodingKeys: String, CodingKey { case results, selected }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        results = try c.value(.results, or: [])
        selected = try c.value(.selected, or: [])
    }
}

/// `POST …/import-preview` and `POST …/workflows/preview`: what a save would do.
struct WorkflowPreviewDto: Decodable, Equatable, Sendable {
    /// The save names this digest, so it saves only what the person saw.
    var previewDigest = ""
    var selectedTaskIds: [String] = []
    /// The rest of the connected group.
    var requiredTaskIds: [String] = []
    var blockers: [WorkflowBlockerDto] = []
    var taskImpacts: [ImportTask] = []

    /// What adding one existing task does.
    struct ImportTask: Decodable, Equatable, Identifiable, Sendable {
        var id = ""
        var title = ""
        var eligible = false
        /// A finished task: a person must accept its saved result.
        var requiresAcceptance = false
        var resultDigest: String?
        var resultText: String?
        var resultByAgentId: String?
        var completedAt: String?
        var description: String?
        var definitionOfDone = ""
        var preparationState = "draft"
        var startHold = false
        var releasable = false
        var humanHoldReason: String?

        enum CodingKeys: String, CodingKey {
            case id, title, eligible, description, releasable
            case requiresAcceptance = "requires_acceptance"
            case resultDigest = "result_digest"
            case resultText = "result_text"
            case resultByAgentId = "result_by_agent_id"
            case completedAt = "completed_at"
            case definitionOfDone = "definition_of_done"
            case preparationState = "preparation_state"
            case startHold = "start_hold"
            case humanHoldReason = "human_hold_reason"
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.value(.id, or: "")
            title = try c.value(.title, or: "")
            eligible = try c.value(.eligible, or: false)
            requiresAcceptance = try c.value(.requiresAcceptance, or: false)
            resultDigest = try c.decodeIfPresent(String.self, forKey: .resultDigest)
            resultText = try c.decodeIfPresent(String.self, forKey: .resultText)
            resultByAgentId = try c.decodeIfPresent(String.self, forKey: .resultByAgentId)
            completedAt = try c.decodeIfPresent(String.self, forKey: .completedAt)
            description = try c.decodeIfPresent(String.self, forKey: .description)
            definitionOfDone = try c.value(.definitionOfDone, or: "")
            preparationState = try c.value(.preparationState, or: "draft")
            startHold = try c.value(.startHold, or: false)
            releasable = try c.value(.releasable, or: false)
            humanHoldReason = try c.decodeIfPresent(String.self, forKey: .humanHoldReason)
        }
    }

    enum CodingKeys: String, CodingKey {
        case blockers
        case previewDigest = "preview_digest"
        case selectedTaskIds = "selected_task_ids"
        case requiredTaskIds = "required_task_ids"
        case taskImpacts = "task_impacts"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        previewDigest = try c.value(.previewDigest, or: "")
        selectedTaskIds = try c.value(.selectedTaskIds, or: [])
        requiredTaskIds = try c.value(.requiredTaskIds, or: [])
        blockers = try c.value(.blockers, or: [])
        taskImpacts = try c.value(.taskImpacts, or: [])
    }
}

import Foundation

// What the server says before a change (`GET /api/workflows/{wid}/start-check`,
// `/cancellation-check`, `/visibility-check`).

/// The answer of start-check and cancellation-check: the workflow now, and what the action would do.
struct WorkflowImpactAnswerDto: Decodable, Sendable {
    let workflow: WorkflowDto
    let impact: WorkflowImpactDto

    private enum CodingKeys: String, CodingKey { case impact }

    init(from decoder: Decoder) throws {
        workflow = try WorkflowDto(from: decoder)
        impact = try decoder.container(keyedBy: CodingKeys.self).decode(WorkflowImpactDto.self, forKey: .impact)
    }
}

struct WorkflowImpactDto: Decodable, Equatable, Sendable {
    /// The work revision of each task; a start names the ones of the tasks that it releases.
    var taskRevisions: [String: Int] = [:]
    var tasks: [WorkflowImpactTaskDto] = []
    /// How many tasks have each status. Only for a cancellation.
    var countsByState: [String: Int] = [:]
    var acceptedRetained: [String] = []
    var workersToStop: [WorkflowWorkerToStopDto] = []

    enum CodingKeys: String, CodingKey {
        case tasks
        case taskRevisions = "task_revisions"
        case countsByState = "counts_by_state"
        case acceptedRetained = "accepted_retained"
        case workersToStop = "workers_to_stop"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        taskRevisions = try c.value(.taskRevisions, or: [:])
        tasks = try c.value(.tasks, or: [])
        countsByState = try c.value(.countsByState, or: [:])
        acceptedRetained = try c.value(.acceptedRetained, or: [])
        workersToStop = try c.value(.workersToStop, or: [])
    }
}

struct WorkflowImpactTaskDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var title = ""
    /// The server's choice: every prepared task, or the tasks that the check asked for.
    var selected = false
    var resultingStatus = ""
    var canStart = false
    var refusal: WorkflowBlockerDto?
    var blockers: [WorkflowBlockerDto] = []

    enum CodingKeys: String, CodingKey {
        case title, selected, refusal, blockers
        case id = "task_id"
        case resultingStatus = "resulting_status"
        case canStart = "can_start"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        title = try c.value(.title, or: "")
        selected = try c.value(.selected, or: false)
        resultingStatus = try c.value(.resultingStatus, or: "")
        canStart = try c.value(.canStart, or: false)
        refusal = try c.decodeIfPresent(WorkflowBlockerDto.self, forKey: .refusal)
        blockers = try c.value(.blockers, or: [])
    }
}

struct WorkflowWorkerToStopDto: Decodable, Equatable, Sendable {
    var name: String?
}

/// `POST /api/tasks/{tid}/outcome/preview`: where an outcome of a step leads.
struct WorkflowRoutingPreviewDto: Decodable, Equatable, Sendable {
    var outcome = ""
    var message = ""
    var roundsRemaining: Int?
    /// The tasks that run again, and the ones whose results do not count any more.
    var repeats: [String] = []
    var stale: [String] = []
    /// "limit": the round limit does not allow another round.
    var blockedBy: String?

    enum CodingKeys: String, CodingKey {
        case outcome, message, repeats, stale
        case roundsRemaining = "rounds_remaining"
        case blockedBy = "blocked_by"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        outcome = try c.value(.outcome, or: "")
        message = try c.value(.message, or: "")
        roundsRemaining = try c.decodeIfPresent(Int.self, forKey: .roundsRemaining)
        repeats = try c.value(.repeats, or: [])
        stale = try c.value(.stale, or: [])
        blockedBy = try c.decodeIfPresent(String.self, forKey: .blockedBy)
    }
}

/// Can the workflow be hidden or restored now, and what is in the way.
struct WorkflowVisibilityDto: Decodable, Equatable, Sendable {
    var revision = 0
    var taskCount = 0
    var liveTurns = 0
    var canHide = false
    var canRestore = false
    var blockers: [WorkflowBlockerDto] = []

    enum CodingKeys: String, CodingKey {
        case revision, blockers
        case taskCount = "task_count"
        case liveTurns = "live_turns"
        case canHide = "can_hide"
        case canRestore = "can_restore"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        revision = try c.value(.revision, or: 0)
        taskCount = try c.value(.taskCount, or: 0)
        liveTurns = try c.value(.liveTurns, or: 0)
        canHide = try c.value(.canHide, or: false)
        canRestore = try c.value(.canRestore, or: false)
        blockers = try c.value(.blockers, or: [])
    }
}

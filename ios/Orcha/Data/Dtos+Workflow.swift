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

    enum CodingKeys: String, CodingKey { case accepted, total }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        accepted = try c.value(.accepted, or: 0)
        total = try c.value(.total, or: 0)
    }
}

/// A repeat group: tasks that run again until the review reports the exit outcome.
struct WorkflowRepeatGroupDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var name = ""
    var maxRounds = 5
    var currentRound = 0
    var state = ""

    enum CodingKeys: String, CodingKey {
        case id, name, state
        case maxRounds = "max_rounds"
        case currentRound = "current_round"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        name = try c.value(.name, or: "")
        maxRounds = try c.value(.maxRounds, or: 5)
        currentRound = try c.value(.currentRound, or: 0)
        state = try c.value(.state, or: "")
    }
}

struct WorkflowTaskDto: Decodable, Equatable, Identifiable, Sendable {
    var id = ""
    var title = ""
    /// The owner decision this task waits for: limit_reached, stalled, missing_outcome or ask_owner.
    var awaitingLoopDecision: String?

    enum CodingKeys: String, CodingKey {
        case id, title
        case awaitingLoopDecision = "awaiting_loop_decision"
    }

    init() {}

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.value(.id, or: "")
        title = try c.value(.title, or: "")
        awaitingLoopDecision = try c.decodeIfPresent(String.self, forKey: .awaitingLoopDecision)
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
    var progress = WorkflowProgressDto()
    var completion = WorkflowCompletionDto()
    var tasks: [WorkflowTaskDto] = []
    var repeatGroups: [WorkflowRepeatGroupDto] = []

    enum CodingKeys: String, CodingKey {
        case id, title, goal, status, hidden, progress, completion, tasks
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
        progress = try c.value(.progress, or: WorkflowProgressDto())
        completion = try c.value(.completion, or: WorkflowCompletionDto())
        tasks = try c.value(.tasks, or: [])
        repeatGroups = try c.value(.repeatGroups, or: [])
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

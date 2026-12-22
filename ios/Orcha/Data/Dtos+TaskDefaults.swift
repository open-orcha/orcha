import Foundation

/// `GET/PUT /api/containers/{cid}/task-defaults`: Autonomy and Send to QA for new tasks.
/// An older server answers 404 (the section is then not shown).
struct TaskDefaultsDto: Decodable, Equatable, Sendable {
    var autonomy: String = "off"
    var sendToQa: String = "off"
    var maxFailedQaRounds: Int = 3
    var qaAgentId: String?
    var qaAgentAlias: String?
    /// Unfinished tasks that took Autonomy from this setting.
    var openAutonomousTasks: Int = 0

    var autonomyOn: Bool { autonomy == "on" }
    var sendToQaOn: Bool { sendToQa == "on" }
}

extension TaskDefaultsDto {
    private enum K: String, CodingKey {
        case autonomy
        case sendToQa = "send_to_qa"
        case maxFailedQaRounds = "max_failed_qa_rounds"
        case qaAgentId = "qa_agent_id"
        case qaAgentAlias = "qa_agent_alias"
        case openAutonomousTasks = "open_autonomous_tasks"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        autonomy = try c.decodeIfPresent(String.self, forKey: .autonomy) ?? "off"
        sendToQa = try c.decodeIfPresent(String.self, forKey: .sendToQa) ?? "off"
        maxFailedQaRounds = try c.decodeIfPresent(Int.self, forKey: .maxFailedQaRounds) ?? 3
        qaAgentId = try c.decodeIfPresent(String.self, forKey: .qaAgentId)
        qaAgentAlias = try c.decodeIfPresent(String.self, forKey: .qaAgentAlias)
        openAutonomousTasks = try c.decodeIfPresent(Int.self, forKey: .openAutonomousTasks) ?? 0
    }
}

/// One change of the project's settings. A field left nil is not sent, so it stays as it is.
struct TaskDefaultsChange: Equatable, Sendable {
    var autonomy: Bool?
    var sendToQa: Bool?
    var maxFailedQaRounds: Int?
    var qaAgentId: String?
    var createQaAgent: Bool?
    var alsoOpenTasks: Bool?

    func json(actor: String) -> [String: Any?] {
        [
            "autonomy": autonomy.map { $0 ? "on" : "off" },
            "send_to_qa": sendToQa.map { $0 ? "on" : "off" },
            "max_failed_qa_rounds": maxFailedQaRounds,
            "qa_agent_id": qaAgentId,
            "create_qa_agent": createQaAgent,
            "also_open_tasks": alsoOpenTasks,
            "actor_agent_id": actor,
        ]
    }
}

/// `tasks.qa_hold`: where a finished task is while QA tests it.
struct QaHoldDto: Decodable, Equatable, Sendable {
    /// waiting | retry | fixing | stopped
    var state: String?
    var failed: Int?
    var reason: String?
}

/// What a person has to do before this task goes on.
struct TaskWaitDto: Decodable, Equatable, Sendable {
    /// plan | question | qa_stopped
    var reason: String
    var text: String?
}

/// `PUT /api/tasks/{tid}/autonomy`.
struct TaskAutonomyResultDto: Decodable, Equatable, Sendable {
    let autonomy: String
    var autonomyRevision: Int?

    enum CodingKeys: String, CodingKey {
        case autonomy
        case autonomyRevision = "autonomy_revision"
    }
}

/// A task's own "Send to QA when finished"; nil = the project's Quality settings decide.
struct QaOnDoneDto: Decodable, Equatable, Sendable {
    var enabled: Bool = false

    init(enabled: Bool) { self.enabled = enabled }

    private enum K: String, CodingKey { case enabled }
    init(from decoder: Decoder) throws {
        enabled = try decoder.container(keyedBy: K.self).decodeIfPresent(Bool.self, forKey: .enabled) ?? false
    }
}

/// `PUT /api/tasks/{tid}/qa/on-done`.
struct QaOnDoneResultDto: Decodable, Equatable, Sendable {
    var onDone: QaOnDoneDto?
    enum CodingKeys: String, CodingKey { case onDone = "on_done" }
}

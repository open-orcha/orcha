import Foundation

/// A new workflow as the server reads it (`WorkflowDraft`): the review and the save send the same draft.
/// A field that is nil is left out.
struct WorkflowDraftBody: Encodable, Equatable, Sendable {
    struct Objective: Encodable, Equatable, Sendable { let title: String, criteria: String }

    struct Outcome: Encodable, Equatable, Sendable { let name: String }

    struct Route: Encodable, Equatable, Sendable {
        let outcome: String
        let destination: String
        let destination_task: String?
    }

    struct Step: Encodable, Equatable, Sendable {
        let client_key: String
        let title: String
        var description: String?
        var definition_of_done: String?
        var assignee_id: String?
        var depends_on: [String]?
        var outcomes: [Outcome]?
        var routes: [Route]?
    }

    struct Group: Encodable, Equatable, Sendable {
        let name: String
        let member_tasks: [String]
        let review_task: String
        let exit_outcome: String
        let max_rounds: Int
        let escalation_owner_id: String?
        let stall_rule: String
    }

    let title: String
    let goal: String
    let execution_mode: String
    let objectives: [Objective]?
    let tasks: [Step]
    let semantics_version = 2
    let repeat_groups: [Group]?

    // Only for the save.
    var idempotency_key: String?
    var preview_digest: String?

    private enum CodingKeys: String, CodingKey {
        case title, goal, execution_mode, objectives, tasks, semantics_version, repeat_groups, idempotency_key, preview_digest
    }
}

extension WorkflowWrite {
    /// Saves a new workflow as the review showed it. It starts no work.
    static func create(_ project: String, _ draft: WorkflowDraftBody, digest: String?, key: String) -> WorkflowWrite {
        var body = draft
        body.idempotency_key = key
        body.preview_digest = digest
        return WorkflowWrite(path: "/api/containers/\(project)/workflows", operation: "create", key: key, body)
    }
}

extension OrchaApiClient {
    /// The server checks a new workflow; it saves nothing.
    func workflowDraftPreview(_ base: String, _ cid: String, _ draft: WorkflowDraftBody, actor: String?) async throws -> WorkflowPreviewDto {
        try await workflowAsk(base, "/api/containers/\(cid)/workflows/preview", draft, actor: actor)
    }
}

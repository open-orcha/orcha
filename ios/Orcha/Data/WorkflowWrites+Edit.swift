import Foundation

// The changes of the edit sheets (Android: `WorkflowWrites.kt`). A field that is nil is left out.
extension WorkflowWrite {
    /// The fields that each body has.
    private struct Change<More: Encodable>: Encodable {
        let revision: Int
        let key: String
        let reason: String?
        let more: More

        private enum CodingKeys: String, CodingKey { case expected_revision, idempotency_key, reason }

        func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(revision, forKey: .expected_revision)
            try c.encode(key, forKey: .idempotency_key)
            try c.encodeIfPresent(reason, forKey: .reason)
            try more.encode(to: encoder)
        }
    }

    private init(_ path: String, _ operation: String, revision: Int, key: String, reason: String = "", method: String = "POST", _ more: some Encodable) {
        self.init(path: path, operation: operation, key: key, method: method,
                  Change(revision: revision, key: key, reason: Self.clean(reason), more: more))
    }

    /// Why, for a result that a person writes.
    private struct Narrative: Encodable {
        let narrative: String
        var task_revisions: [String: Int] = [:]
        var evidence_sets: [String] = []
    }

    // MARK: the workflow

    struct Settings: Equatable {
        var title: String?
        var goal: String?
        var execution_mode: String?
        var task_limit: Int?
        var round_limit: Int?
        var turn_allowance: Int?
    }

    static func settings(_ id: String, _ changed: Settings, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite("/api/workflows/\(id)", "patch", revision: revision, key: key, reason: reason, method: "PATCH", changed)
    }

    static func objective(_ id: String, _ objective: String, title: String, criteria: String, revision: Int, key: String, reason: String) -> WorkflowWrite {
        struct More: Encodable { let title: String, criteria: String }
        return WorkflowWrite("/api/workflows/\(id)/objectives/\(objective)", "edit_objective", revision: revision, key: key, reason: reason, method: "PATCH",
                             More(title: clean(title) ?? "", criteria: clean(criteria) ?? ""))
    }

    static func transfer(_ id: String, to person: String, revision: Int, key: String, reason: String) -> WorkflowWrite {
        struct More: Encodable { let new_owner_id: String }
        return WorkflowWrite("/api/workflows/\(id)/transfer-owner", "transfer_owner", revision: revision, key: key, reason: reason, More(new_owner_id: person))
    }

    /// `to` nil: the tasks are in no workflow after it.
    static func move(_ id: String, tasks: [String], to: WorkflowDto?, revision: Int, key: String, reason: String) -> WorkflowWrite {
        struct More: Encodable {
            let task_ids: [String]
            let destination_workflow_id: String?
            let destination_revision: Int?
        }
        return WorkflowWrite("/api/workflows/\(id)/move", "move", revision: revision, key: key, reason: reason,
                             More(task_ids: tasks, destination_workflow_id: to?.id, destination_revision: to?.revision))
    }

    static func add(_ id: String, _ tasks: [NewTask], revision: Int, key: String) -> WorkflowWrite {
        struct More: Encodable { let tasks: [NewTask] }
        return WorkflowWrite("/api/workflows/\(id)/tasks", "add_tasks", revision: revision, key: key, More(tasks: tasks))
    }

    /// Adds existing tasks as the preview showed them. `accepted`: for each finished task the digest of
    /// the result that the person read, and why it is good. `release`: the tasks that can start.
    static func importTasks(_ id: String, _ tasks: [String], digest: String, accepted: [String: (digest: String, why: String)], release: [String],
                            revision: Int, key: String) -> WorkflowWrite {
        struct Accepted: Encodable { let reviewed_result_digest: String, evidence: Narrative }
        struct More: Encodable {
            let task_ids: [String]
            let preview_digest: String
            let acceptances: [String: Accepted]?
            let release_task_ids: [String]?
        }
        let results = accepted.mapValues { Accepted(reviewed_result_digest: $0.digest, evidence: Narrative(narrative: $0.why)) }
        return WorkflowWrite("/api/workflows/\(id)/import", "import", revision: revision, key: key,
                             More(task_ids: tasks, preview_digest: digest, acceptances: results.isEmpty ? nil : results,
                                  release_task_ids: release.isEmpty ? nil : release))
    }

    // MARK: one task

    private struct Work<More: Encodable>: Encodable {
        let work: Int
        let more: More?

        private enum CodingKeys: String, CodingKey { case expected_work_revision }

        func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(work, forKey: .expected_work_revision)
            try more?.encode(to: encoder)
        }
    }

    private struct Nothing: Encodable {}

    private struct Proof: Encodable {
        let evidence: Narrative
        var produced_by: String?
    }

    static func prerequisites(_ id: String, _ tasks: [String], work: Int, revision: Int, key: String) -> WorkflowWrite {
        struct More: Encodable { let depends_on: [String] }
        return WorkflowWrite("/api/tasks/\(id)/dependencies", "dependencies", revision: revision, key: key, method: "PUT",
                             Work(work: work, more: More(depends_on: tasks)))
    }

    static func withdraw(_ id: String, work: Int, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite("/api/tasks/\(id)/withdraw-from-scope", "withdraw", revision: revision, key: key, reason: reason, Work<Nothing>(work: work, more: nil))
    }

    static func outsideResult(_ id: String, result: String, evidence: String, producedBy: String, work: Int, revision: Int, key: String) -> WorkflowWrite {
        let text = "Result:\n\(clean(result) ?? "")\n\nEvidence:\n\(clean(evidence) ?? "")"
        return WorkflowWrite("/api/tasks/\(id)/external-result", "external_result", revision: revision, key: key,
                             Work(work: work, more: Proof(evidence: Narrative(narrative: text), produced_by: clean(producedBy))))
    }

    static func withdrawOutsideResult(_ id: String, _ result: String, work: Int, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite("/api/tasks/\(id)/external-result/\(result)/withdraw", "withdraw_evidence", revision: revision, key: key, reason: reason,
                      Work<Nothing>(work: work, more: nil))
    }

    static func evidence(_ workflow: String, task: String, _ text: String, work: Int, revision: Int, key: String) -> WorkflowWrite {
        WorkflowWrite("/api/workflows/\(workflow)/tasks/\(task)/evidence", "add_evidence", revision: revision, key: key,
                      Work(work: work, more: Proof(evidence: Narrative(narrative: clean(text) ?? ""))))
    }
}

extension WorkflowWrite.Settings: Encodable {}

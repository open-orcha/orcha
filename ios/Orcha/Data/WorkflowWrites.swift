import Foundation

/// One change to a workflow (Android: `WorkflowWrites.kt`): where it goes, its body, and what the
/// server needs to find the saved result again. A retry sends the same bytes with the same key, so
/// the server saves the change only one time.
struct WorkflowWrite: Equatable, Sendable {
    let path: String
    /// The route's `x-workflow-operation` in `/openapi.json`.
    let operation: String
    let key: String
    let body: Data

    /// One key for each open action sheet.
    static func newKey() -> String { "ios-\(UUID().uuidString.lowercased())" }

    /// pause, resume, cancel, hide, restore: the routes that take the `Mutation` body.
    static func workflow(_ id: String, _ action: String, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/\(action)", operation: action, key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason)))
    }

    /// Review start releases these tasks, at the work revisions that the check gave.
    static func start(_ id: String, tasks: [String: Int], revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/start", operation: "start", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason),
                           taskIds: tasks.keys.sorted(), taskRevisions: tasks))
    }

    /// The fields of every write body. One that is nil is left out.
    private struct Body: Encodable {
        let expectedRevision: Int
        let idempotencyKey: String
        var reason: String?
        var taskIds: [String]?
        var taskRevisions: [String: Int]?

        enum CodingKeys: String, CodingKey {
            case reason
            case expectedRevision = "expected_revision"
            case idempotencyKey = "idempotency_key"
            case taskIds = "task_ids"
            case taskRevisions = "task_revisions"
        }
    }

    private init(path: String, operation: String, key: String, _ body: Body) {
        self.path = path
        self.operation = operation
        self.key = key
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        // Only texts and numbers: this cannot fail.
        self.body = (try? encoder.encode(body)) ?? Data()
    }

    private static func clean(_ text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

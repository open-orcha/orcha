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

    /// Release holds of one task, at the work revision that the check gave.
    static func release(_ id: String, task: String, work: Int, holds: [String], revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/release", operation: "release", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason),
                           taskIds: [task], taskRevisions: [task: work], holds: holds))
    }

    /// An action of one task (`/api/tasks/{tid}/…`). `doneWhen` and `assignee` are only sent when the
    /// person changed them.
    static func task(_ id: String, _ action: WorkflowUx.TaskAction, work: Int, revision: Int, key: String, reason: String,
                     doneWhen: String? = nil, assignee: String? = nil) -> WorkflowWrite {
        WorkflowWrite(path: "/api/tasks/\(id)/" + action.rawValue.replacingOccurrences(of: "_", with: "-"),
                      operation: action.rawValue, key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason), expectedWorkRevision: work,
                           definitionOfDone: doneWhen.flatMap(clean), assigneeId: assignee))
    }

    /// The fields of every write body. One that is nil is left out.
    private struct Body: Encodable {
        let expectedRevision: Int
        let idempotencyKey: String
        var reason: String?
        var taskIds: [String]?
        var taskRevisions: [String: Int]?
        var holds: [String]?
        var expectedWorkRevision: Int?
        var definitionOfDone: String?
        var assigneeId: String?

        enum CodingKeys: String, CodingKey {
            case reason, holds
            case expectedWorkRevision = "expected_work_revision"
            case definitionOfDone = "definition_of_done"
            case assigneeId = "assignee_id"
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

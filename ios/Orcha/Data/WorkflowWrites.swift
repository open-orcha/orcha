import Foundation

/// One change to a workflow (Android: `WorkflowWrites.kt`): where it goes, its body, and what the
/// server needs to find the saved result again. A retry sends the same bytes with the same key, so
/// the server saves the change only one time.
struct WorkflowWrite: Equatable, Sendable {
    let path: String
    /// The route's `x-workflow-operation` in `/openapi.json`.
    let operation: String
    let key: String
    var method = "POST"
    let body: Data

    /// One key for each open action sheet.
    static func newKey() -> String { "ios-\(UUID().uuidString.lowercased())" }

    /// pause, resume, cancel, finish, hide, restore: the routes that take the `Mutation` body.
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

    /// Accepts the finished work of a task with its saved evidence.
    static func accept(_ id: String, evidence: WorkflowEvidencePageDto.EvidenceSet, work: Int, revision: Int, key: String,
                       reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/tasks/\(id)/accept", operation: "accept", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason), expectedWorkRevision: work,
                           evidence: .files(Evidence(evidence))))
    }

    /// Sends the finished work back.
    static func reject(_ id: String, work: Int, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/tasks/\(id)/reject", operation: "reject", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason), expectedWorkRevision: work))
    }

    /// Reports the outcome of a step. Empty findings are left out.
    static func outcome(_ id: String, _ outcome: String, findings: [String], note: String, work: Int, revision: Int,
                        key: String) -> WorkflowWrite {
        let texts = findings.compactMap(clean).map(Finding.init)
        return WorkflowWrite(path: "/api/tasks/\(id)/outcome", operation: "report_outcome", key: key,
                             Body(expectedRevision: revision, idempotencyKey: key, expectedWorkRevision: work,
                                  outcome: outcome, findings: texts.isEmpty ? nil : texts, note: clean(note)))
    }

    /// The owner's choice for a loop or a step that stopped. The text goes to the worker and to Activity.
    static func decision(_ id: String, _ choice: WorkflowDecisionCase.Choice, task: String, maxRounds: Int?, assignee: String?,
                         outcome: String?, note: String, revision: Int, key: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/decisions", operation: "loop_decision", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(note), assigneeId: assignee, outcome: outcome,
                           note: clean(note), kind: choice.rawValue, taskId: task, newMaxRounds: maxRounds))
    }

    /// Accepts an objective, or the goal when `objective` is nil: why, and the saved evidence of the
    /// tasks that the person ticked.
    static func accept(_ id: String, objective: String?, why: String, evidence: [(task: WorkflowTaskDto, set: WorkflowEvidencePageDto.EvidenceSet)],
                       revision: Int, key: String) -> WorkflowWrite {
        let path = "/api/workflows/\(id)/" + (objective.map { "objectives/\($0)/accept" } ?? "goal/accept")
        let basis = Basis(narrative: clean(why) ?? "", task_revisions: Dictionary(evidence.map { ($0.task.id, $0.set.workRevision) }) { $1 },
                          evidence_sets: evidence.map { Evidence($0.set) })
        return WorkflowWrite(path: path, operation: objective == nil ? "accept_goal" : "accept_objective", key: key,
                             Body(expectedRevision: revision, idempotencyKey: key, evidence: .basis(basis)))
    }

    /// Closes the open findings of a review without another round.
    static func resolve(_ id: String, review: String, revision: Int, key: String, reason: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/review-loops/\(review)/resolve", operation: "resolve_loop", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, reason: clean(reason)))
    }

    /// A task that a review outcome adds (`NewTask`).
    struct NewTask: Encodable, Equatable {
        let client_key: String
        let title: String
        let definition_of_done: String
        let assignee_id: String?
        var description: String?
        var priority: Int?
        var depends_on: [String]?
        var outcomes: [WorkflowDraftBody.Outcome]?
        var routes: [WorkflowDraftBody.Route]?
        var step: WorkflowDraftBody.Kind?
        var qa: WorkflowDraftBody.Qa?
    }

    /// Records what a review found. With `pair` it also adds a correction and the review of it.
    static func reviewRound(_ id: String, loop: String, review: String, reviewed: String, evidence: WorkflowEvidencePageDto.EvidenceSet,
                            outcome: String, pair: (correction: NewTask, next: NewTask)?, revision: Int, key: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/review-rounds", operation: "review_round", key: key,
                      Body(expectedRevision: revision, idempotencyKey: key, outcome: outcome, loopKey: loop, reviewTaskId: review,
                           reviewedTaskId: reviewed, reviewedArtifact: Evidence(evidence), correction: pair?.correction, nextReview: pair?.next))
    }

    private struct Finding: Encodable { let text: String }

    /// Why, and on what (`EvidenceBasis`).
    private struct Basis: Encodable {
        let narrative: String
        let task_revisions: [String: Int]
        let evidence_sets: [Evidence]
    }

    /// `evidence` is the files of one task, or a basis with the files of more tasks.
    private enum Proof: Encodable {
        case files(Evidence), basis(Basis)

        func encode(to encoder: Encoder) throws {
            switch self {
            case let .files(evidence): try evidence.encode(to: encoder)
            case let .basis(basis): try basis.encode(to: encoder)
            }
        }
    }

    /// The exact files that the person accepts (`EvidenceReference`).
    private struct Evidence: Encodable {
        struct Item: Encodable {
            let item_id: String
            let deliverable_id: String
            let deliverable_version: Int
            let sha256: String
        }

        let evidence_set_id: String
        let items: [Item]

        init(_ set: WorkflowEvidencePageDto.EvidenceSet) {
            evidence_set_id = set.id
            items = set.items.map {
                Item(item_id: $0.itemId, deliverable_id: $0.deliverableId, deliverable_version: $0.deliverableVersion, sha256: $0.sha256)
            }
        }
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
        var evidence: Proof?
        var outcome: String?
        var findings: [Finding]?
        var note: String?
        var kind: String?
        var taskId: String?
        var newMaxRounds: Int?
        var loopKey: String?
        var reviewTaskId: String?
        var reviewedTaskId: String?
        var reviewedArtifact: Evidence?
        var correction: NewTask?
        var nextReview: NewTask?

        enum CodingKeys: String, CodingKey {
            case reason, holds, evidence, outcome, findings, note, kind, correction
            case loopKey = "loop_key"
            case reviewTaskId = "review_task_id"
            case reviewedTaskId = "reviewed_task_id"
            case reviewedArtifact = "reviewed_artifact"
            case nextReview = "next_review"
            case taskId = "task_id"
            case newMaxRounds = "new_max_rounds"
            case expectedWorkRevision = "expected_work_revision"
            case definitionOfDone = "definition_of_done"
            case assigneeId = "assignee_id"
            case expectedRevision = "expected_revision"
            case idempotencyKey = "idempotency_key"
            case taskIds = "task_ids"
            case taskRevisions = "task_revisions"
        }
    }

    init(path: String, operation: String, key: String, method: String = "POST", _ body: some Encodable) {
        self.path = path
        self.method = method
        self.operation = operation
        self.key = key
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        // Only texts and numbers: this cannot fail.
        self.body = (try? encoder.encode(body)) ?? Data()
    }

    static func clean(_ text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

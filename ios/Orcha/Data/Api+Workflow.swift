import Foundation

/// A workflow call that did not succeed. `uncertain` means a WRITE may or may not have been saved
/// (no reply, a 5xx or 408, or an unreadable reply): the caller must check the saved result
/// before it offers to send the same change again.
struct WorkflowApiError: LocalizedError, Equatable {
    let message: String
    var status = 0
    var code = ""
    var uncertain = false

    var errorDescription: String? { message }

    static let connection = "Could not reach Embodent. Check your connection and try again."
    static let signIn = "Sign in again to reach this project."
    static let unreadable = "Embodent returned an unreadable response. Check the saved result before trying again."

    /// Reads the server's `detail` (a string, `{code, message}` or a validation list) into one message.
    static func from(status: Int, body: Data, mutation: Bool) -> WorkflowApiError {
        var message = "Embodent could not complete this request."
        var code = ""
        switch (try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["detail"] {
        case let text as String: message = text
        case let detail as [String: Any]:
            if let text = detail["message"] as? String { message = text }
            if let value = detail["code"] as? String { code = value }
        case is [Any]: message = "Check the highlighted fields and review again. Nothing was saved."
        default: break
        }
        return WorkflowApiError(message: message, status: status, code: code,
                                uncertain: mutation && (status >= 500 || status == 408))
    }
}

/// Workflow routes, checked against `/openapi.json`. Every call names the paired person in
/// `X-Orcha-Local-Actor`, the same claim the web and Android send. The server checks it again.
extension OrchaApiClient {
    static let workflowActorHeader = "X-Orcha-Local-Actor"
    static let workflowTimeout: TimeInterval = 15

    func workflowCapability(_ base: String, _ cid: String, actor: String?) async throws -> WorkflowCapabilityDto {
        try await workflowGet(base, "/api/containers/\(cid)/workflows/capability", actor: actor)
    }

    /// `visibility` "hidden" gives the hidden workflows; without it the server leaves them out.
    func workflows(_ base: String, _ cid: String, actor: String?, status: String?, cursor: String?,
                   visibility: String? = nil, limit: Int = 50) async throws -> WorkflowListDto {
        try await workflowGet(base, "/api/containers/\(cid)/workflows" + query([
            "status": status, "cursor": cursor, "visibility": visibility, "limit": String(limit),
        ]), actor: actor)
    }

    func workflow(_ base: String, _ wid: String, actor: String?) async throws -> WorkflowDto {
        try await workflowGet(base, "/api/workflows/\(wid)", actor: actor)
    }

    /// One page of activity, the newest first. `before` is where the page before it ended.
    func workflowActivity(_ base: String, _ wid: String, actor: String?, before: (at: String, id: String?)?,
                          limit: Int = 50) async throws -> WorkflowActivityPageDto {
        try await workflowGet(base, "/api/workflows/\(wid)/activity" + query([
            "before_at": before?.at, "before_id": before?.id, "limit": String(limit),
        ]), actor: actor)
    }

    /// The saved evidence of one task, the newest set first. `before` is where the page before it ended.
    func workflowEvidence(_ base: String, _ wid: String, _ tid: String, actor: String?,
                          before: Int? = nil) async throws -> WorkflowEvidencePageDto {
        try await workflowGet(base, "/api/workflows/\(wid)/tasks/\(tid)/evidence"
            + query(["before_revision": before.map(String.init)]), actor: actor)
    }

    func workflowRoundContext(_ base: String, _ tid: String, actor: String?) async throws -> WorkflowRoundContextDto {
        try await workflowGet(base, "/api/tasks/\(tid)/round-context", actor: actor)
    }

    /// The workflow that a task belongs to, or nil.
    func workflowId(_ base: String, _ cid: String, ofTask tid: String, actor: String?) async throws -> String? {
        let found: WorkflowTaskSearchDto = try await workflowGet(
            base, "/api/containers/\(cid)/workflow-task-search" + query(["query": "", "selected": tid, "limit": "5"]), actor: actor)
        return found.selected.first { $0.id == tid }?.workflowId
    }

    /// `check` is "start-check", "cancellation-check" or "release-check". Without `tasks` the server
    /// takes every prepared task. `holds` is only for a release.
    func workflowImpact(_ base: String, _ wid: String, _ check: String, tasks: [String] = [], holds: [String] = [],
                        actor: String?) async throws -> WorkflowImpactAnswerDto {
        let names = (tasks.map { query(["task_ids": $0]) } + holds.map { query(["holds": $0]) }).map { $0.dropFirst() }
        return try await workflowGet(base, "/api/workflows/\(wid)/\(check)"
            + (names.isEmpty ? "" : "?" + names.joined(separator: "&")), actor: actor)
    }

    func workflowVisibility(_ base: String, _ wid: String, actor: String?) async throws -> WorkflowVisibilityDto {
        try await workflowGet(base, "/api/workflows/\(wid)/visibility-check", actor: actor)
    }

    /// Can the workflow finish now, and what is missing.
    func workflowCompletion(_ base: String, _ wid: String, actor: String?) async throws -> WorkflowCompletionDto {
        try await workflowGet(base, "/api/workflows/\(wid)/completion-check", actor: actor)
    }

    /// Where an outcome of a step would lead. It saves nothing.
    func workflowOutcomePreview(_ base: String, _ tid: String, _ outcome: String, work: Int,
                                actor: String?) async throws -> WorkflowRoutingPreviewDto {
        struct Choice: Encodable {
            let outcome: String
            let expected_work_revision: Int
        }
        let choice = try JSONEncoder().encode(Choice(outcome: outcome, expected_work_revision: work))
        return try await workflowCall(base, "/api/tasks/\(tid)/outcome/preview", actor: actor, json: choice)
    }

    /// Up to five tasks that match, and the tasks of `selected`.
    func workflowTaskSearch(_ base: String, _ cid: String, _ text: String, selected: [String], actor: String?) async throws -> WorkflowTaskSearchDto {
        let picked = selected.map { "&" + query(["selected": $0]).dropFirst() }.joined()
        return try await workflowGet(base, "/api/containers/\(cid)/workflow-task-search" + query(["query": text, "limit": "5"]) + picked, actor: actor)
    }

    /// What adding existing tasks would do. It saves nothing.
    func workflowImportPreview(_ base: String, _ wid: String, _ tasks: [String], actor: String?) async throws -> WorkflowPreviewDto {
        struct Ask: Encodable { let task_ids: [String] }
        return try await workflowCall(base, "/api/workflows/\(wid)/import-preview", actor: actor, json: JSONEncoder().encode(Ask(task_ids: tasks)))
    }

    /// Sends one change; the server answers with the whole workflow after it.
    func sendWorkflowWrite(_ base: String, _ write: WorkflowWrite, actor: String) async throws -> WorkflowDto {
        if write.operation == WorkflowWrite.checkNow {
            struct Reading: Decodable { let workflow: WorkflowDto }
            let answer: Reading = try await workflowCall(base, write.path, actor: actor, json: write.body, method: write.method)
            return answer.workflow
        }
        return try await workflowCall(base, write.path, actor: actor, json: write.body, method: write.method)
    }

    /// What the server saved for a change that got no reply.
    func workflowReceipt(_ base: String, _ cid: String, _ write: WorkflowWrite, actor: String) async throws -> WorkflowReceiptDto {
        try await workflowGet(base, "/api/containers/\(cid)/workflow-operations/\(write.key)"
            + query(["operation": write.operation]), actor: actor)
    }

    /// A question with a body. The server saves nothing for it.
    func workflowAsk<T: Decodable>(_ base: String, _ path: String, _ body: some Encodable, actor: String?) async throws -> T {
        try await workflowCall(base, path, actor: actor, json: JSONEncoder().encode(body))
    }

    func workflowGet<T: Decodable>(_ base: String, _ path: String, actor: String?) async throws -> T {
        try await workflowCall(base, path, actor: actor, json: nil)
    }

    /// Maps every failure to `WorkflowApiError`. A cancelled call stays a cancellation. A call with a
    /// body is a change: without a readable reply it is uncertain if the server saved it.
    private func workflowCall<T: Decodable>(_ base: String, _ path: String, actor: String?, json: Data?, method: String = "POST") async throws -> T {
        let change = json != nil
        var headers: [String: String] = [:]
        if let actor, !actor.isEmpty { headers[Self.workflowActorHeader] = actor }
        let data: Data, status: Int
        do {
            (data, status) = try await exchange(base, path, headers: headers, timeout: Self.workflowTimeout, json: json, method: method)
        } catch let ended as OrchaAuthRequiredError {
            throw WorkflowApiError(message: ended.pairAgain.map(PairingWords.short) ?? WorkflowApiError.signIn, status: 401, code: "auth_required")
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { throw CancellationError() }
            throw WorkflowApiError(message: WorkflowApiError.connection, code: "connection", uncertain: change)
        }
        guard (200..<300).contains(status) else {
            throw WorkflowApiError.from(status: status, body: data, mutation: change)
        }
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch {
            throw WorkflowApiError(message: WorkflowApiError.unreadable, code: "invalid_response", uncertain: change)
        }
    }
}

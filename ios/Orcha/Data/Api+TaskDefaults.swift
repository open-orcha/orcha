import Foundation

/// Autonomy and Send to QA: the project's settings for new tasks, and one task's own switches.
extension OrchaApiClient {

    func taskDefaults(_ base: String, _ cid: String) async throws -> TaskDefaultsDto {
        try await get(base, "/api/containers/\(cid)/task-defaults")
    }

    func putTaskDefaults(_ base: String, _ cid: String, actor: String, change: TaskDefaultsChange) async throws -> TaskDefaultsDto {
        try await putDecoding(base, "/api/containers/\(cid)/task-defaults", change.json(actor: actor))
    }

    /// Owner only (403 otherwise).
    func putTaskAutonomy(_ base: String, _ tid: String, actor: String, on: Bool) async throws -> TaskAutonomyResultDto {
        try await putDecoding(base, "/api/tasks/\(tid)/autonomy", [
            "autonomy": on ? "on" : "off", "actor_agent_id": actor,
        ])
    }

    func putTaskQaOnDone(_ base: String, _ tid: String, actor: String, enabled: Bool) async throws -> QaOnDoneResultDto {
        try await putDecoding(base, "/api/tasks/\(tid)/qa/on-done", [
            "enabled": enabled, "actor_agent_id": actor,
        ])
    }
}

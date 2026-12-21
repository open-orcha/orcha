import Foundation

/// Quality (QA) read slice: GET routes only (PRD 6.1). Nothing here writes.
/// `C` = `/api/containers/{cid}`.
extension OrchaApiClient {

    /// `GET C/qa/setup/readiness`. A laptop whose Orcha has no Quality answers 404:
    /// that surfaces as `OrchaApiError(status: 404)` so callers can hide the card (R5).
    func qaReadiness(_ base: String, _ cid: String) async throws -> QaReadinessDto {
        try await get(base, "/api/containers/\(cid)/qa/setup/readiness")
    }

    /// `GET C/qa/overview`: per-platform drafts and open findings.
    func qaOverview(_ base: String, _ cid: String) async throws -> QaOverviewDto {
        try await get(base, "/api/containers/\(cid)/qa/overview")
    }

    /// `GET C/qa/targets`: the platforms set up for QA.
    func qaTargets(_ base: String, _ cid: String) async throws -> QaTargetsDto {
        try await get(base, "/api/containers/\(cid)/qa/targets")
    }

    /// `GET C/qa/sessions` newest first. `limit` nil = server default (the Runs poll sends none).
    func qaSessions(
        _ base: String, _ cid: String,
        kind: String? = nil, status: String? = nil, platform: String? = nil, taskId: String? = nil, limit: Int? = nil
    ) async throws -> QaSessionListDto {
        try await get(base, "/api/containers/\(cid)/qa/sessions" + query([
            "kind": kind,
            "status": status,
            "platform": platform,
            "task_id": taskId,
            "limit": limit.map(String.init),
        ]))
    }

    /// `GET /api/qa/sessions/{sid}`.
    func qaSession(_ base: String, _ sid: String) async throws -> QaSessionDetailDto {
        try await get(base, "/api/qa/sessions/\(sid)")
    }

    /// `GET /api/qa/sessions/{sid}/run`: steps, verdicts and a check run's scenarios.
    func qaSessionRun(_ base: String, _ sid: String) async throws -> QaSessionRunDto {
        try await get(base, "/api/qa/sessions/\(sid)/run")
    }

    /// `GET C/qa/triage`: findings in three groups.
    func qaTriage(_ base: String, _ cid: String) async throws -> QaTriageDto {
        try await get(base, "/api/containers/\(cid)/qa/triage")
    }

    /// `GET C/qa/scenarios` (no paging on the server: one load).
    func qaScenarios(_ base: String, _ cid: String, status: String? = nil, platform: String? = nil) async throws -> QaScenarioListDto {
        try await get(base, "/api/containers/\(cid)/qa/scenarios" + query([
            "status": status,
            "platform": platform,
        ]))
    }

    /// `GET /api/qa/scenarios/{scid}`: the scenario with its evidence and frames.
    func qaScenario(_ base: String, _ scid: String) async throws -> QaScenarioDto {
        try await get(base, "/api/qa/scenarios/\(scid)")
    }

    /// `GET C/qa/requests` newest first. `status` is an exact match on the server.
    func qaRequests(_ base: String, _ cid: String, status: String? = nil, limit: Int? = nil) async throws -> QaRequestListDto {
        try await get(base, "/api/containers/\(cid)/qa/requests" + query([
            "status": status,
            "limit": limit.map(String.init),
        ]))
    }

    /// `GET /api/qa/requests/{rid}`: the request with its rounds and runs.
    func qaRequest(_ base: String, _ rid: String) async throws -> QaRequestDto {
        try await get(base, "/api/qa/requests/\(rid)")
    }

    /// `GET /api/tasks/{tid}/qa`.
    func qaTask(_ base: String, _ tid: String) async throws -> QaTaskDto {
        try await get(base, "/api/tasks/\(tid)/qa")
    }

    /// `GET /api/qa/frames/{fid}`: the screenshot bytes (JPEG; the spec says JSON, gap G5).
    func qaFrame(_ base: String, _ fid: String) async throws -> Data {
        try await download(base, "/api/qa/frames/\(fid)")
    }
}

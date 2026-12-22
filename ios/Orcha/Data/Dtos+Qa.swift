import Foundation

// Quality (QA) read slice. Built against the routes in PRD 6.1 on server commit 10d0fd8c.
// Most of these routes have no response model in /openapi.json (a contract gap the PRD
// records), so every field here is one a live answer carries, and every decode is
// tolerant: a missing or mistyped field becomes nil / empty, never a failed screen.
// Decoding inits live in extensions so the memberwise inits stay for tests and previews.

// MARK: - tolerant decode helpers

private extension KeyedDecodingContainer {
    func qaString(_ key: Key) -> String? { (try? decodeIfPresent(String.self, forKey: key)) ?? nil }
    func qaInt(_ key: Key) -> Int? {
        if let v = try? decodeIfPresent(Int.self, forKey: key) { return v }
        if let d = try? decodeIfPresent(Double.self, forKey: key) { return Int(d) }
        return nil
    }
    func qaDouble(_ key: Key) -> Double? { (try? decodeIfPresent(Double.self, forKey: key)) ?? nil }
    func qaBool(_ key: Key) -> Bool? { (try? decodeIfPresent(Bool.self, forKey: key)) ?? nil }
    func qaStrings(_ key: Key) -> [String] { (try? decodeIfPresent([String].self, forKey: key)) ?? [] }
    func qaList<T: Decodable>(_ type: T.Type, _ key: Key) -> [T] {
        guard let lossy = try? decodeIfPresent(QaLossyList<T>.self, forKey: key) else { return [] }
        return lossy.items
    }
    func qaObject<T: Decodable>(_ type: T.Type, _ key: Key) -> T? { (try? decodeIfPresent(T.self, forKey: key)) ?? nil }
    /// The length of a JSON array of any element type; nil when the key is missing or not an array.
    func qaCount(_ key: Key) -> Int? {
        guard let lossy = try? decodeIfPresent(QaAnyList.self, forKey: key) else { return nil }
        return lossy.count
    }
}

/// A list that drops the rows that fail to decode instead of failing the whole list.
struct QaLossyList<T: Decodable>: Decodable {
    let items: [T]
    init(from decoder: Decoder) throws {
        var c = try decoder.unkeyedContainer()
        var out: [T] = []
        while !c.isAtEnd {
            if let v = try? c.decode(T.self) { out.append(v) } else { _ = try? c.decode(QaSkip.self) }
        }
        items = out
    }
}

/// Counts the elements of an array without decoding them.
private struct QaAnyList: Decodable {
    let count: Int
    init(from decoder: Decoder) throws {
        var c = try decoder.unkeyedContainer()
        var n = 0
        while !c.isAtEnd { _ = try? c.decode(QaSkip.self); n += 1 }
        count = n
    }
}

/// Consumes one JSON value of any type.
private struct QaSkip: Decodable {
    init(from decoder: Decoder) throws {}
}

// MARK: - readiness, overview, targets

/// `GET C/qa/setup/readiness`. `available == false` → the Home card reads "Set up Quality on the web".
struct QaReadinessDto: Decodable, Equatable, Sendable {
    var available: Bool = false
    var reason: String?
    var platforms: [QaReadinessPlatformDto] = []
}

extension QaReadinessDto {
    private enum K: String, CodingKey { case available, reason, platforms }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        available = c.qaBool(.available) ?? false
        reason = c.qaString(.reason)
        platforms = c.qaList(QaReadinessPlatformDto.self, .platforms)
    }
}

struct QaReadinessPlatformDto: Decodable, Equatable, Sendable {
    var platform: String = ""
    var ready: Bool = false
    var words: String?
}

extension QaReadinessPlatformDto {
    private enum K: String, CodingKey { case platform, ready, words }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        platform = c.qaString(.platform) ?? ""
        ready = c.qaBool(.ready) ?? false
        words = c.qaString(.words)
    }
}

/// `GET C/qa/overview`: per-platform counts. Only the counts the phone shows are read.
struct QaOverviewDto: Decodable, Equatable, Sendable {
    var platforms: [String: QaOverviewPlatformDto] = [:]

    /// Every count the Home card adds is in the answer: at least one platform, and each
    /// platform has its drafts and its open findings. The server sends all of them.
    var isWhole: Bool {
        !platforms.isEmpty && platforms.values.allSatisfy { $0.scenarios?.draft != nil && $0.openFindings != nil }
    }

    /// Drafts to review, every platform; nil when a count is missing (unknown, not zero).
    var draftCount: Int? { isWhole ? platforms.values.compactMap { $0.scenarios?.draft }.reduce(0, +) : nil }
    /// Open findings, every platform; nil when a count is missing (unknown, not zero).
    var openFindingCount: Int? { isWhole ? platforms.values.compactMap(\.openFindings).reduce(0, +) : nil }
}

extension QaOverviewDto {
    private enum K: String, CodingKey { case platforms }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        if let raw = try? c.decodeIfPresent([String: QaOverviewPlatformDto].self, forKey: .platforms) {
            platforms = raw
        }
    }
}

struct QaOverviewPlatformDto: Decodable, Equatable, Sendable {
    var scenarios: QaScenarioCountsDto?
    var openFindings: Int?
    var untriaged: Int?
}

extension QaOverviewPlatformDto {
    private enum K: String, CodingKey {
        case scenarios, untriaged
        case openFindings = "open_findings"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        scenarios = c.qaObject(QaScenarioCountsDto.self, .scenarios)
        openFindings = c.qaInt(.openFindings)
        untriaged = c.qaInt(.untriaged)
    }
}

struct QaScenarioCountsDto: Decodable, Equatable, Sendable {
    var draft: Int?
    var validated: Int?
    var paused: Int?
    var retired: Int?
}

extension QaScenarioCountsDto {
    private enum K: String, CodingKey { case draft, validated, paused, retired }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        draft = c.qaInt(.draft)
        validated = c.qaInt(.validated)
        paused = c.qaInt(.paused)
        retired = c.qaInt(.retired)
    }
}

/// `GET C/qa/targets`: which platforms have an app set up (the Platform chip's choices).
struct QaTargetsDto: Decodable, Equatable, Sendable {
    var targets: [QaTargetDto] = []
}

extension QaTargetsDto {
    private enum K: String, CodingKey { case targets }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        targets = c.qaList(QaTargetDto.self, .targets)
    }
}

struct QaTargetDto: Decodable, Equatable, Sendable {
    var platform: String = ""
    var appId: String?
    var appName: String?
    var deviceName: String?
}

extension QaTargetDto {
    private enum K: String, CodingKey {
        case platform
        case appId = "app_id"
        case appName = "app_name"
        case deviceName = "device_name"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        platform = c.qaString(.platform) ?? ""
        appId = c.qaString(.appId)
        appName = c.qaString(.appName)
        deviceName = c.qaString(.deviceName)
    }
}

// MARK: - runs (sessions)

/// `GET C/qa/sessions` → `{sessions: [...]}`.
struct QaSessionListDto: Decodable, Equatable, Sendable {
    var sessions: [QaSessionDto] = []
}

extension QaSessionListDto {
    private enum K: String, CodingKey { case sessions }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        sessions = c.qaList(QaSessionDto.self, .sessions)
    }
}

/// One QA run. Kinds: map, explore, draft, check. Statuses: running, done, failed, cancelled, abandoned.
struct QaSessionDto: Decodable, Equatable, Identifiable, Sendable {
    var id: String
    var kind: String = ""
    var platform: String = ""
    var status: String = ""
    var name: String?
    var goal: String?
    var taskId: String?
    var taskTitle: String?
    var agentId: String?
    var agentAlias: String?
    var requestId: String?
    var deviceName: String?
    var appId: String?
    var buildLabel: String?
    var budgetMinutes: Int?
    var startedAt: String?
    var endedAt: String?
    var stopReason: String?
    var result: QaSessionResultDto?
}

extension QaSessionDto {
    private enum K: String, CodingKey {
        case id, kind, platform, status, name, goal, result
        case taskId = "task_id"
        case taskTitle = "task_title"
        case agentId = "agent_id"
        case agentAlias = "agent_alias"
        case requestId = "request_id"
        case deviceName = "device_name"
        case appId = "app_id"
        case buildLabel = "build_label"
        case budgetMinutes = "budget_minutes"
        case startedAt = "started_at"
        case endedAt = "ended_at"
        case stopReason = "stop_reason"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        guard let id = c.qaString(.id) else {
            throw DecodingError.keyNotFound(K.id, .init(codingPath: c.codingPath, debugDescription: "run without id"))
        }
        self.id = id
        kind = c.qaString(.kind) ?? ""
        platform = c.qaString(.platform) ?? ""
        status = c.qaString(.status) ?? ""
        name = c.qaString(.name)
        goal = c.qaString(.goal)
        taskId = c.qaString(.taskId)
        taskTitle = c.qaString(.taskTitle)
        agentId = c.qaString(.agentId)
        agentAlias = c.qaString(.agentAlias)
        requestId = c.qaString(.requestId)
        deviceName = c.qaString(.deviceName)
        appId = c.qaString(.appId)
        buildLabel = c.qaString(.buildLabel)
        budgetMinutes = c.qaInt(.budgetMinutes)
        startedAt = c.qaString(.startedAt)
        endedAt = c.qaString(.endedAt)
        stopReason = c.qaString(.stopReason)
        result = c.qaObject(QaSessionResultDto.self, .result)
    }
}

/// A run's `result`. `findingCount` is the length of `result.findings` (dismissed ones
/// included; nil when the answer has no list, so the row shows no count).
struct QaSessionResultDto: Decodable, Equatable, Sendable {
    var steps: Int?
    var screens: Int?
    var findingCount: Int?
    var draftCount: Int?
    var reason: String?
    var error: String?
    var budget: QaBudgetDto?
}

extension QaSessionResultDto {
    private enum K: String, CodingKey { case steps, screens, findings, drafts, reason, error, budget }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        steps = c.qaInt(.steps)
        screens = c.qaInt(.screens)
        findingCount = c.qaCount(.findings)
        draftCount = c.qaCount(.drafts)
        reason = c.qaString(.reason)
        error = c.qaString(.error)
        budget = c.qaObject(QaBudgetDto.self, .budget)
    }
}

struct QaBudgetDto: Decodable, Equatable, Sendable {
    var minutes: Double?
    var usedSeconds: Double?
    var endedEarly: Bool?
}

extension QaBudgetDto {
    private enum K: String, CodingKey {
        case minutes
        case usedSeconds = "used_s"
        case endedEarly = "ended_early"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        minutes = c.qaDouble(.minutes)
        usedSeconds = c.qaDouble(.usedSeconds)
        endedEarly = c.qaBool(.endedEarly)
    }
}

/// `GET /api/qa/sessions/{sid}`: the run's own fields plus its findings, verdicts and counts.
struct QaSessionDetailDto: Decodable, Equatable, Sendable {
    var session: QaSessionDto
    var findings: [QaFindingDto] = []
    var verdicts: [QaVerdictDto] = []
    var framesCount: Int?
    var stepsCount: Int?
}

extension QaSessionDetailDto {
    private enum K: String, CodingKey {
        case findings, verdicts
        case framesCount = "frames_count"
        case stepsCount = "steps_count"
    }
    init(from decoder: Decoder) throws {
        session = try QaSessionDto(from: decoder)
        let c = try decoder.container(keyedBy: K.self)
        findings = c.qaList(QaFindingDto.self, .findings)
        verdicts = c.qaList(QaVerdictDto.self, .verdicts)
        framesCount = c.qaInt(.framesCount)
        stepsCount = c.qaInt(.stepsCount)
    }
}

/// `GET /api/qa/sessions/{sid}/run`: the run with its steps, verdicts and the scenarios a
/// check run ran.
struct QaSessionRunDto: Decodable, Equatable, Sendable {
    var session: QaSessionDto
    var findings: [QaFindingDto] = []
    var verdicts: [QaVerdictDto] = []
    var scenarios: [QaScenarioDto] = []
    var steps: [QaStepDto] = []
}

extension QaSessionRunDto {
    private enum K: String, CodingKey { case session, findings, verdicts, scenarios, steps }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        session = try c.decode(QaSessionDto.self, forKey: .session)
        findings = c.qaList(QaFindingDto.self, .findings)
        verdicts = c.qaList(QaVerdictDto.self, .verdicts)
        scenarios = c.qaList(QaScenarioDto.self, .scenarios)
        steps = c.qaList(QaStepDto.self, .steps)
    }
}

/// One step a run took (`tap`, `type`, `screen`, …). `args` stays raw text for the steps list.
struct QaStepDto: Decodable, Equatable, Sendable {
    var seq: Int = 0
    var kind: String = ""
    var target: String?
    var text: String?
    /// The step's own line, when the run wrote one (the web's repro uses it first).
    var result: String?
    var frameId: String?
}

extension QaStepDto {
    private enum K: String, CodingKey {
        case seq, kind, args, result
        case frameId = "frame_id"
    }
    private enum A: String, CodingKey { case target, text, key, url, app, direction, ms }
    /// `args.target` is an object on current servers: `{spec, label, role}`; only the label
    /// reads as words (a spec is a screen ref or coordinates).
    private enum T: String, CodingKey { case label }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        seq = c.qaInt(.seq) ?? 0
        kind = c.qaString(.kind) ?? ""
        frameId = c.qaString(.frameId)
        result = c.qaString(.result)
        if let a = try? c.nestedContainer(keyedBy: A.self, forKey: .args) {
            let label = (try? a.nestedContainer(keyedBy: T.self, forKey: .target))?.qaString(.label)
            target = [label, a.qaString(.target), a.qaString(.key), a.qaString(.url), a.qaString(.app), a.qaString(.direction)]
                .compactMap { $0 }.first { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            text = a.qaString(.text)
        }
    }
}

/// A check run's verdict on one criterion of one scenario: pass, fail, blocked, inconclusive.
struct QaVerdictDto: Decodable, Equatable, Sendable {
    var scenarioId: String?
    var criterionIndex: Int?
    var verdict: String = ""
    var note: String?
    var frameIds: [String] = []
}

extension QaVerdictDto {
    private enum K: String, CodingKey {
        case verdict, note
        case scenarioId = "scenario_id"
        case criterionIndex = "criterion_index"
        case frameIds = "frame_ids"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        scenarioId = c.qaString(.scenarioId)
        criterionIndex = c.qaInt(.criterionIndex)
        verdict = c.qaString(.verdict) ?? ""
        note = c.qaString(.note)
        frameIds = c.qaStrings(.frameIds)
    }
}

// MARK: - findings

/// One finding. Severity: blocker, major, minor, trivial. Status: open, filed, dismissed.
struct QaFindingDto: Decodable, Equatable, Identifiable, Sendable {
    var id: String
    var sessionId: String?
    var taskId: String?
    var taskTitle: String?
    var severity: String = ""
    var status: String = ""
    var title: String = ""
    var detail: String?
    var expected: String?
    var actual: String?
    var frameIds: [String] = []
    var startSeq: Int?
    var endSeq: Int?
    var screenKey: String?
    var platform: String?
    var filedTaskId: String?
    var filedTaskTitle: String?
    var agentAlias: String?
    var createdAt: String?
}

extension QaFindingDto {
    private enum K: String, CodingKey {
        case id, severity, status, title, detail, expected, actual, platform
        case sessionId = "session_id"
        case taskId = "task_id"
        case taskTitle = "task_title"
        case frameIds = "frame_ids"
        case startSeq = "start_seq"
        case endSeq = "end_seq"
        case screenKey = "screen_key"
        case filedTaskId = "filed_task_id"
        case filedTaskTitle = "filed_task_title"
        case agentAlias = "agent_alias"
        case createdAt = "created_at"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        guard let id = c.qaString(.id) else {
            throw DecodingError.keyNotFound(K.id, .init(codingPath: c.codingPath, debugDescription: "finding without id"))
        }
        self.id = id
        sessionId = c.qaString(.sessionId)
        taskId = c.qaString(.taskId)
        taskTitle = c.qaString(.taskTitle)
        severity = c.qaString(.severity) ?? ""
        status = c.qaString(.status) ?? ""
        title = c.qaString(.title) ?? ""
        detail = c.qaString(.detail)
        expected = c.qaString(.expected)
        actual = c.qaString(.actual)
        frameIds = c.qaStrings(.frameIds)
        startSeq = c.qaInt(.startSeq)
        endSeq = c.qaInt(.endSeq)
        screenKey = c.qaString(.screenKey)
        platform = c.qaString(.platform)
        filedTaskId = c.qaString(.filedTaskId)
        filedTaskTitle = c.qaString(.filedTaskTitle)
        agentAlias = c.qaString(.agentAlias)
        createdAt = c.qaString(.createdAt)
    }
}

/// `GET C/qa/triage` → three groups of findings (each row carries `platform`).
struct QaTriageDto: Decodable, Equatable, Sendable {
    var untriaged: [QaFindingDto] = []
    var needsPerson: [QaFindingDto] = []
    var decided: [QaFindingDto] = []
}

extension QaTriageDto {
    private enum K: String, CodingKey {
        case untriaged, decided
        case needsPerson = "needs_person"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        untriaged = c.qaList(QaFindingDto.self, .untriaged)
        needsPerson = c.qaList(QaFindingDto.self, .needsPerson)
        decided = c.qaList(QaFindingDto.self, .decided)
    }
}

// MARK: - scenarios (drafts)

/// `GET C/qa/scenarios` → `{scenarios: [...]}`.
struct QaScenarioListDto: Decodable, Equatable, Sendable {
    var scenarios: [QaScenarioDto] = []
}

extension QaScenarioListDto {
    private enum K: String, CodingKey { case scenarios }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        scenarios = c.qaList(QaScenarioDto.self, .scenarios)
    }
}

/// A scenario. Status: draft, validated, paused, retired; `quarantinedAt` set = the web's
/// Quarantined marker. `evidence` / `frames` come only from `GET /api/qa/scenarios/{scid}`.
struct QaScenarioDto: Decodable, Equatable, Identifiable, Sendable {
    var id: String
    var platform: String = ""
    var name: String = ""
    var category: String?
    var persona: String?
    var description: String?
    var criteria: [String] = []
    var source: String?
    var status: String = ""
    var statusReason: String?
    var statusUntil: String?
    var quarantinedAt: String?
    var createdAt: String?
    var updatedAt: String?
    var evidence: [QaEvidenceDto] = []
    var frames: [QaFrameRefDto] = []

    var isQuarantined: Bool { quarantinedAt != nil }
}

extension QaScenarioDto {
    private enum K: String, CodingKey {
        case id, platform, name, category, persona, description, criteria, source, status, evidence, frames
        case statusReason = "status_reason"
        case statusUntil = "status_until"
        case quarantinedAt = "quarantined_at"
        case createdAt = "created_at"
        case updatedAt = "updated_at"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        guard let id = c.qaString(.id) else {
            throw DecodingError.keyNotFound(K.id, .init(codingPath: c.codingPath, debugDescription: "scenario without id"))
        }
        self.id = id
        platform = c.qaString(.platform) ?? ""
        name = c.qaString(.name) ?? ""
        category = c.qaString(.category)
        persona = c.qaString(.persona)
        description = c.qaString(.description)
        criteria = c.qaStrings(.criteria)
        source = c.qaString(.source)
        status = c.qaString(.status) ?? ""
        statusReason = c.qaString(.statusReason)
        statusUntil = c.qaString(.statusUntil)
        quarantinedAt = c.qaString(.quarantinedAt)
        createdAt = c.qaString(.createdAt)
        updatedAt = c.qaString(.updatedAt)
        evidence = c.qaList(QaEvidenceDto.self, .evidence)
        frames = c.qaList(QaFrameRefDto.self, .frames)
    }
}

/// Evidence for one criterion: verified, unconfirmed, code_only.
struct QaEvidenceDto: Decodable, Equatable, Sendable {
    var criterionIndex: Int?
    var status: String = ""
    var frameId: String?
    var note: String?
}

extension QaEvidenceDto {
    private enum K: String, CodingKey {
        case status, note
        case criterionIndex = "criterion_index"
        case frameId = "frame_id"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        criterionIndex = c.qaInt(.criterionIndex)
        status = c.qaString(.status) ?? ""
        frameId = c.qaString(.frameId)
        note = c.qaString(.note)
    }
}

struct QaFrameRefDto: Decodable, Equatable, Sendable {
    var id: String = ""
    var width: Int?
    var height: Int?
}

extension QaFrameRefDto {
    private enum K: String, CodingKey { case id, width, height }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        id = c.qaString(.id) ?? ""
        width = c.qaInt(.width)
        height = c.qaInt(.height)
    }
}

// MARK: - QA requests

/// `GET C/qa/requests` → `{requests: [...]}`.
struct QaRequestListDto: Decodable, Equatable, Sendable {
    var requests: [QaRequestDto] = []
}

extension QaRequestListDto {
    private enum K: String, CodingKey { case requests }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        requests = c.qaList(QaRequestDto.self, .requests)
    }
}

/// A QA request. Status: requested (waiting), running, passed, failed, blocked, cancelled.
/// `rounds` / `sessions` come only from `GET /api/qa/requests/{rid}`.
struct QaRequestDto: Decodable, Equatable, Identifiable, Sendable {
    var id: String
    var kind: String = ""
    var platform: String = ""
    var status: String = ""
    var origin: String?
    var round: Int?
    var maxRounds: Int?
    var minutes: Int?
    var focus: String?
    var acceptance: [String] = []
    /// `report` (report back) or `reopen` (send the task back).
    var onFail: String?
    var sourceTaskId: String?
    var sourceTaskTitle: String?
    var sourceWorkflowId: String?
    var sourceWorkflowTitle: String?
    var requestedByAlias: String?
    var approvedByAgentId: String?
    var approvedByAlias: String?
    var qaTaskId: String?
    var qaTaskTitle: String?
    var sessionId: String?
    var sessionStatus: String?
    var createdAt: String?
    var finishedAt: String?
    var build: QaBuildDto?
    var result: QaRequestResultDto?
    var rounds: [QaRoundDto] = []
    var sessions: [QaSessionDto] = []
}

extension QaRequestDto {
    private enum K: String, CodingKey {
        case id, kind, platform, status, origin, round, minutes, focus, acceptance, build, result, rounds, sessions
        case maxRounds = "max_rounds"
        case onFail = "on_fail"
        case sourceTaskId = "source_task_id"
        case sourceTaskTitle = "source_task_title"
        case sourceWorkflowId = "source_workflow_id"
        case sourceWorkflowTitle = "source_workflow_title"
        case requestedByAlias = "requested_by_alias"
        case approvedByAgentId = "approved_by_agent_id"
        case approvedByAlias = "approved_by_alias"
        case qaTaskId = "qa_task_id"
        case qaTaskTitle = "qa_task_title"
        case sessionId = "session_id"
        case sessionStatus = "session_status"
        case createdAt = "created_at"
        case finishedAt = "finished_at"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        guard let id = c.qaString(.id) else {
            throw DecodingError.keyNotFound(K.id, .init(codingPath: c.codingPath, debugDescription: "request without id"))
        }
        self.id = id
        kind = c.qaString(.kind) ?? ""
        platform = c.qaString(.platform) ?? ""
        status = c.qaString(.status) ?? ""
        origin = c.qaString(.origin)
        round = c.qaInt(.round)
        maxRounds = c.qaInt(.maxRounds)
        minutes = c.qaInt(.minutes)
        focus = c.qaString(.focus)
        acceptance = c.qaStrings(.acceptance)
        onFail = c.qaString(.onFail)
        sourceTaskId = c.qaString(.sourceTaskId)
        sourceTaskTitle = c.qaString(.sourceTaskTitle)
        sourceWorkflowId = c.qaString(.sourceWorkflowId)
        sourceWorkflowTitle = c.qaString(.sourceWorkflowTitle)
        requestedByAlias = c.qaString(.requestedByAlias)
        approvedByAgentId = c.qaString(.approvedByAgentId)
        approvedByAlias = c.qaString(.approvedByAlias)
        qaTaskId = c.qaString(.qaTaskId)
        qaTaskTitle = c.qaString(.qaTaskTitle)
        sessionId = c.qaString(.sessionId)
        sessionStatus = c.qaString(.sessionStatus)
        createdAt = c.qaString(.createdAt)
        finishedAt = c.qaString(.finishedAt)
        build = c.qaObject(QaBuildDto.self, .build)
        result = c.qaObject(QaRequestResultDto.self, .result)
        rounds = c.qaList(QaRoundDto.self, .rounds)
        sessions = c.qaList(QaSessionDto.self, .sessions)
    }
}

struct QaBuildDto: Decodable, Equatable, Sendable {
    var branch: String?
    var commit: String?
    var url: String?
}

extension QaBuildDto {
    private enum K: String, CodingKey { case branch, commit, url }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        branch = c.qaString(.branch)
        commit = c.qaString(.commit)
        url = c.qaString(.url)
    }
}

/// What QA sent back: per-line verdicts, findings, summary.
struct QaRequestResultDto: Decodable, Equatable, Sendable {
    var summary: String?
    var lines: [QaResultLineDto] = []
    var findingCount: Int?
    var failingFindings: Int?
}

extension QaRequestResultDto {
    private enum K: String, CodingKey {
        case summary, lines
        case findingIds = "finding_ids"
        case failingFindings = "failing_findings"
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        summary = c.qaString(.summary)
        lines = c.qaList(QaResultLineDto.self, .lines)
        findingCount = c.qaCount(.findingIds)
        failingFindings = c.qaInt(.failingFindings)
    }
}

struct QaResultLineDto: Decodable, Equatable, Sendable {
    var index: Int?
    var text: String = ""
    var verdict: String = ""
    var note: String?
}

extension QaResultLineDto {
    private enum K: String, CodingKey { case index, text, verdict, note }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        index = c.qaInt(.index)
        text = c.qaString(.text) ?? ""
        verdict = c.qaString(.verdict) ?? ""
        note = c.qaString(.note)
    }
}

struct QaRoundDto: Decodable, Equatable, Sendable {
    var id: String = ""
    var round: Int?
    var status: String = ""
    var summary: String?
}

extension QaRoundDto {
    private enum K: String, CodingKey { case id, round, status, summary }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        id = c.qaString(.id) ?? ""
        round = c.qaInt(.round)
        status = c.qaString(.status) ?? ""
        summary = c.qaString(.summary)
    }
}

// MARK: - task page

/// `GET /api/tasks/{tid}/qa`: the QA requests, runs and scenarios tied to one task.
struct QaTaskDto: Decodable, Equatable, Sendable {
    var requests: [QaRequestDto] = []
    var sessions: [QaSessionDto] = []
    var scenarios: [QaScenarioDto] = []
    var findings: [QaFindingDto] = []
    /// The task's own "Send to QA when finished"; nil = the project's Quality settings decide.
    var onDone: QaOnDoneDto?
    /// False on a server that does not know the choice.
    var hasOnDone = false

    /// No QA on this task → the task page draws no Quality section.
    var isEmpty: Bool { requests.isEmpty && sessions.isEmpty && scenarios.isEmpty }
}

extension QaTaskDto {
    private enum K: String, CodingKey { case requests, sessions, scenarios, findings, onDone = "on_done" }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: K.self)
        hasOnDone = c.contains(.onDone)
        onDone = c.qaObject(QaOnDoneDto.self, .onDone)
        requests = c.qaList(QaRequestDto.self, .requests)
        sessions = c.qaList(QaSessionDto.self, .sessions)
        scenarios = c.qaList(QaScenarioDto.self, .scenarios)
        findings = c.qaList(QaFindingDto.self, .findings)
    }
}

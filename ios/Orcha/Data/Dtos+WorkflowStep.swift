import Foundation

// The step types of Workflows 2.0: what a step is, what a watch read, and the proof that a gate shows.

/// Who or what does a step.
enum WorkflowStepKind: String, CaseIterable, Sendable {
    case agent, qa, watch, person, gate

    /// Such a step never has a worker.
    var hasNoAgent: Bool { self == .person || self == .gate || self == .watch }
}

/// `StepSpec`: only what the phone shows or needs for an answer.
struct WorkflowStepDto: Decodable, Equatable, Sendable {
    var kind = "agent"
    /// The person of a person step or a gate; nil: the owner of the workflow.
    var personId: String?
    /// It cannot be undone, for example a release to a store; `outward` says where it goes.
    var irreversible = false
    var outward: String?
    var gate: Gate?
    var watch: Watch?

    struct Gate: Decodable, Equatable, Sendable {
        var choices = ["go", "no_go", "send_back"]
        var requireReason = ["no_go", "send_back"]

        enum CodingKeys: String, CodingKey {
            case choices
            case requireReason = "require_reason"
        }

        init() {}

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            choices = try c.value(.choices, or: ["go", "no_go", "send_back"])
            requireReason = try c.value(.requireReason, or: ["no_go", "send_back"])
        }
    }

    struct Watch: Decodable, Equatable, Sendable {
        /// Which outcome each outside state leads to.
        var stateMap: [String: String] = [:]

        enum CodingKeys: String, CodingKey { case stateMap = "state_map" }

        init(from decoder: Decoder) throws {
            stateMap = try decoder.container(keyedBy: CodingKeys.self).value(.stateMap, or: [:])
        }
    }

    enum CodingKeys: String, CodingKey {
        case kind, irreversible, outward, gate, watch
        case personId = "person_id"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        kind = try c.value(.kind, or: "agent")
        personId = try c.decodeIfPresent(String.self, forKey: .personId)
        irreversible = try c.value(.irreversible, or: false)
        outward = try c.decodeIfPresent(String.self, forKey: .outward)
        gate = try c.decodeIfPresent(Gate.self, forKey: .gate)
        watch = try c.decodeIfPresent(Watch.self, forKey: .watch)
    }
}

/// What a QA step tests.
struct WorkflowQaStepDto: Decodable, Equatable, Sendable {
    var kind = "check"
    var platform: String?
    var device: String?
    var focus: String?

    enum CodingKeys: String, CodingKey { case kind, platform, device, focus }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        kind = try c.value(.kind, or: "check")
        platform = try c.decodeIfPresent(String.self, forKey: .platform)
        device = try c.decodeIfPresent(String.self, forKey: .device)
        focus = try c.decodeIfPresent(String.self, forKey: .focus)
    }
}

/// The readings of a watch step.
struct WorkflowWatchDto: Decodable, Equatable, Sendable {
    var observations: [Reading] = []
    var latest: Reading?
    var nextCheckAt: String?
    /// The status command or address failed; it tries again.
    var error: String?
    /// The readings stopped: only a person can say what happened.
    var needsOwner: String?
    var outcomes: [String] = []

    struct Reading: Decodable, Equatable, Sendable {
        var state = ""
        var summary = ""
        var at: String?

        private enum CodingKeys: String, CodingKey { case state, summary, observed_at, created_at }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            state = try c.value(.state, or: "")
            summary = try c.value(.summary, or: "")
            at = try c.decodeIfPresent(String.self, forKey: .observed_at) ?? c.decodeIfPresent(String.self, forKey: .created_at)
        }
    }

    enum CodingKeys: String, CodingKey {
        case observations, latest, error, outcomes
        case nextCheckAt = "next_check_at"
        case needsOwner = "needs_owner"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        observations = try c.value(.observations, or: [])
        latest = try c.decodeIfPresent(Reading.self, forKey: .latest)
        nextCheckAt = try c.decodeIfPresent(String.self, forKey: .nextCheckAt)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        needsOwner = try c.decodeIfPresent(String.self, forKey: .needsOwner)
        outcomes = try c.value(.outcomes, or: [])
    }
}

/// One outcome that a step reported, with the round of its loop.
struct WorkflowStepReportDto: Decodable, Equatable, Sendable {
    var round: Int?
    var outcome = ""
    var note = ""
    var findings: [String] = []

    enum CodingKeys: String, CodingKey { case round, outcome, note, findings }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        round = try c.decodeIfPresent(Int.self, forKey: .round)
        outcome = try c.value(.outcome, or: "")
        note = try c.value(.note, or: "")
        findings = try c.value(.findings, or: [])
    }
}

/// `GET /api/workflows/{wid}/proof?step=…`: what a person reads before Go.
struct WorkflowProofDto: Decodable, Equatable, Sendable {
    var digest = ""
    /// The counts of a dry run are not from a real QA run.
    var dryRun = false
    var platforms: [Platform] = []
    var findings: [Finding] = []
    var unitOnly: [String] = []
    var warnings: [String] = []

    struct Counts: Decodable, Equatable, Sendable {
        var passed = 0, failed = 0, blocked = 0, skipped = 0

        private enum CodingKeys: String, CodingKey { case passed, failed, blocked, skipped }

        init() {}

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            passed = try c.value(.passed, or: 0)
            failed = try c.value(.failed, or: 0)
            blocked = try c.value(.blocked, or: 0)
            skipped = try c.value(.skipped, or: 0)
        }
    }

    struct Failure: Decodable, Equatable, Sendable {
        var title = ""
        var reason = ""

        private enum CodingKeys: String, CodingKey { case title, reason }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            title = try c.value(.title, or: "")
            reason = try c.value(.reason, or: "")
        }
    }

    struct Build: Decodable, Equatable, Sendable {
        var type: String?, version: String?, build: String?, commit: String?, env: String?
    }

    /// One screenshot of the QA run.
    struct Frame: Decodable, Equatable, Sendable {
        var id = ""
        var caption = ""

        private enum CodingKeys: String, CodingKey { case id, caption }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.value(.id, or: "")
            caption = try c.value(.caption, or: "")
        }
    }

    /// The validated scenarios of a platform against the number that the project wants.
    struct Coverage: Decodable, Equatable, Sendable {
        var validated = 0, shared = 0, draft = 0, threshold = 0
        /// Fewer validated scenarios than wanted.
        var warn = false

        private enum CodingKeys: String, CodingKey { case validated, shared, draft, threshold, warn }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            validated = try c.value(.validated, or: 0)
            shared = try c.value(.shared, or: 0)
            draft = try c.value(.draft, or: 0)
            threshold = try c.value(.threshold, or: 0)
            warn = try c.value(.warn, or: false)
        }
    }

    /// One QA step of a platform.
    struct Step: Decodable, Equatable, Sendable {
        var scope: String?
        var status = ""
        var outcome: String?
        /// The build that QA tested, or the planned one while `buildTested` is false.
        var build: Build?
        var buildTested = false
        var failures: [Failure] = []
        var frames: [Frame] = []

        private enum CodingKeys: String, CodingKey { case scope, status, outcome, build, build_tested, failures, frames }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            scope = try c.decodeIfPresent(String.self, forKey: .scope)
            status = try c.value(.status, or: "")
            outcome = try c.decodeIfPresent(String.self, forKey: .outcome)
            build = try c.decodeIfPresent(Build.self, forKey: .build)
            buildTested = try c.value(.build_tested, or: false)
            failures = try c.value(.failures, or: [])
            frames = try c.value(.frames, or: [])
        }
    }

    struct Platform: Decodable, Equatable, Sendable {
        var platform = ""
        var word = ""
        var totals = Counts()
        var checked = false
        var steps: [Step] = []
        var coverage: Coverage?
        var failures: [Failure] { steps.flatMap(\.failures) }

        private enum CodingKeys: String, CodingKey { case platform, word, totals, checked, steps, coverage }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            platform = try c.value(.platform, or: "")
            word = try c.value(.word, or: "")
            totals = try c.value(.totals, or: Counts())
            checked = try c.value(.checked, or: false)
            steps = try c.value(.steps, or: [])
            coverage = try c.decodeIfPresent(Coverage.self, forKey: .coverage)
        }
    }

    struct Finding: Decodable, Equatable, Sendable {
        var title = ""
        var severity = ""
        var state = ""

        private enum CodingKeys: String, CodingKey { case title, severity, state }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            title = try c.value(.title, or: "")
            severity = try c.value(.severity, or: "")
            state = try c.value(.state, or: "")
        }
    }

    private struct Findings: Decodable { let items: [Finding]? }
    private struct Titled: Decodable { let title: String? }

    private enum CodingKeys: String, CodingKey { case digest, dry_run, platforms, findings, unit_only, warnings }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        digest = try c.value(.digest, or: "")
        dryRun = try c.value(.dry_run, or: false)
        platforms = try c.value(.platforms, or: [])
        findings = try c.decodeIfPresent(Findings.self, forKey: .findings)?.items ?? []
        unitOnly = try c.value(.unit_only, or: [Titled]()).compactMap(\.title)
        warnings = try c.value(.warnings, or: [])
    }
}

extension WorkflowTaskDto {
    /// An older server and a kind that the app does not know count as an agent's step.
    var kind: WorkflowStepKind { step.map { WorkflowStepKind(rawValue: $0.kind) ?? .agent } ?? (qa == nil ? .agent : .qa) }
}

extension WorkflowWrite {
    /// These routes take no request key and no revision: the server takes one answer for a step that
    /// waits, and refuses a second one.
    static func decide(_ id: String, step: String, choice: String? = nil, outcome: String? = nil, reason: String, backTo: String? = nil,
                       proof: String? = nil, key: String) -> WorkflowWrite {
        struct Decision: Encodable { let choice: String?, outcome: String?, reason: String?, send_back_to: String?, proof_digest: String? }
        return WorkflowWrite(path: "/api/workflows/\(id)/steps/\(step)/decide", operation: "decide_step", key: key,
                             Decision(choice: choice, outcome: outcome, reason: clean(reason), send_back_to: backTo, proof_digest: proof))
    }

    /// A person says what a watch step waits for.
    static func resolve(_ id: String, step: String, state: String, key: String) -> WorkflowWrite {
        struct State: Encodable { let state: String }
        return WorkflowWrite(path: "/api/workflows/\(id)/steps/\(step)/resolve", operation: "resolve_watch", key: key, State(state: state))
    }

    static let checkNow = "check_now"

    /// Reads the outside status of a watch step now. The server answers with the workflow in `workflow`.
    static func checkNow(_ id: String, step: String, key: String) -> WorkflowWrite {
        WorkflowWrite(path: "/api/workflows/\(id)/steps/\(step)/check-now", operation: checkNow, key: key, [String: String]())
    }
}

extension OrchaApiClient {
    func workflowProof(_ base: String, _ wid: String, gate: String, actor: String?) async throws -> WorkflowProofDto {
        try await workflowGet(base, "/api/workflows/\(wid)/proof" + query(["step": gate]), actor: actor)
    }
}

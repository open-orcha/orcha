import Foundation

// The texts of one workflow task (Android: `WorkflowTaskSheet.kt` and the Workflow section of
// `TaskScreens.kt`), word for word. State words, blockers and warnings come from the server.
extension WorkflowUx {
    // MARK: task sheet

    static func releaseLine(_ t: WorkflowTaskDto, timeZone: TimeZone = .current) -> String? {
        t.displayState.releaseAvailableAt.map { "Release lost worker becomes available at \(clock($0, timeZone: timeZone))." }
    }

    static func holdLine(_ t: WorkflowTaskDto, nameOf: (String?) -> String?) -> String? {
        t.humanHoldReason.map { "On hold: \($0)" + (nameOf(t.humanHoldBy).map { " (\($0))" } ?? "") }
    }

    static func roundTitle(_ g: WorkflowRoundContextDto.Group) -> String { "Round \(g.round) of \(g.maxRounds) · \(g.name)" }

    static func exitLine(_ g: WorkflowRoundContextDto.Group) -> String {
        "Exits when \(g.reviewStep ?? "the review") reports \(g.exitOutcome)."
    }

    /// What the task waits for, and who decides when it is another person.
    static func decisionLine(_ t: WorkflowTaskDto, isOwner: Bool) -> String? {
        guard let decision = t.awaitingLoopDecision else { return nil }
        let heading = switch decision {
        case "limit_reached": "The loop reached its round limit"
        case "stalled": "The loop stalled: the same findings came back on unchanged work"
        case "missing_outcome": "This step was accepted without an outcome"
        case "ask_owner": "This step's rule asks you what happens next"
        default: "Waiting for the owner"
        }
        return heading + (isOwner ? "." : ". The workflow owner decides what happens next.")
    }

    static func acceptedLine(_ a: WorkflowAcceptanceDto, now: Date = Date()) -> String {
        let age = age(a.acceptedAt, now: now)
        return ["Accepted by \(a.actorAlias) (\(a.actorKind))", "revision \(a.workRevision)",
                age == "now" ? "just now" : age.isEmpty ? "" : "\(age) ago"]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }

    static func acceptedAutonomyLine(_ a: WorkflowAcceptanceDto) -> String {
        "Autonomy at acceptance: \(a.autonomyAtAcceptance.uppercased()) · \(spaced(a.acceptanceSource))"
    }

    static func acceptedFileLine(_ i: WorkflowEvidenceItemDto) -> String {
        ["v\(i.deliverableVersion)", String(i.sha256.prefix(8)), i.storageState.map(spaced), i.capturedByAlias.map { "by \($0)" }]
            .compactMap { $0 }.joined(separator: " · ")
    }

    static func evidenceTitle(_ set: WorkflowEvidencePageDto.EvidenceSet) -> String {
        "Work revision \(set.workRevision) · result \(set.resultRevision)"
    }

    static func evidenceFileLine(_ i: WorkflowEvidenceItemDto) -> String {
        [i.kind.map(spaced) ?? "file", "v\(i.deliverableVersion)", String(i.sha256.prefix(8)),
         [i.source, i.snapshotPhase].compactMap { $0 }.joined(separator: " "),
         i.capturedByAlias ?? "", i.complete == false ? "incomplete" : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }

    static func authorityLine(_ t: WorkflowTaskDto) -> String {
        t.autonomy == "on"
            ? "Task authority: Autonomy ON — the agent acts without asking for plan or result approval."
            : "Task authority: Autonomy OFF — the agent asks for plan approval and a human verifies finished work."
    }

    private static func spaced(_ text: String) -> String { text.replacingOccurrences(of: "_", with: " ") }

    // MARK: task page

    static let taskPageNote = "Workflow tasks are reviewed, accepted and stopped from the workflow's task controls."
    static let taskPageStale = "Showing the last loaded workflow. Refresh before making changes."
    static let checkingTask = "Checking whether this task is in a workflow…"

    static func checkFailed(_ message: String) -> String { "Couldn't check whether this task is in a workflow. \(message)" }

    static func acceptanceStatus(_ t: WorkflowTaskDto) -> String {
        guard let a = t.acceptance else { return "Not accepted yet" }
        guard a.workRevision == t.workRevision else { return "Accepted an earlier revision; this revision needs review" }
        return "Accepted by \(a.actorAlias.isEmpty ? "the owner" : a.actorAlias)"
    }

    /// "Can be released from Dec 23, 14:05", on this phone's clock.
    static func releaseFrom(_ t: WorkflowTaskDto, timeZone: TimeZone = .current) -> String? {
        guard let at = t.displayState.releaseAvailableAt else { return nil }
        guard let date = MobileUx.parseInstant(at) else { return "Can be released from \(at)" }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = timeZone
        format.dateFormat = "MMM d, HH:mm"
        return "Can be released from \(format.string(from: date))"
    }
}

/// Whether a task is in a workflow. While this is not known, the page offers none of the controls
/// that a workflow's task does not have.
enum WorkflowMembership: Equatable, Sendable {
    case checking
    case failed(String)
    case none
    case member(WorkflowDto)

    var workflow: WorkflowDto? { if case let .member(w) = self { w } else { nil } }
}

/// A place in the Workflows tab: the page of one workflow, open on a part or with a task sheet.
struct WorkflowPlace: Hashable, Sendable {
    let id: String
    var part: WorkflowPagePart?
    var task: String?
    /// The task opens in the review of its finished work, not in its sheet.
    var reviews = false
    /// Another number for each time a link or a button opens the place, so the page opens again.
    var visit = 0
}

/// What a link to a workflow needs to know: the titles of the workflows that are loaded.
/// There is no value on a server without workflows: its links stay plain text.
struct WorkflowLinks: Equatable, Sendable {
    var titles: [String: String] = [:]
}

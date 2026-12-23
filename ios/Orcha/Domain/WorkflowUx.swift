import Foundation

/// The rules and texts of the Workflows screens: the iPhone copy of Android's `WorkflowLogic.kt`,
/// word for word. State words of a task, blockers and refusal reasons come from the server.
enum WorkflowUx {
    /// The Workflows symbol of the tab bar and the empty states.
    static let symbol = "point.3.connected.trianglepath.dotted"

    /// The filter chips. The server filters by status only; the finer chips filter the loaded rows.
    enum Filter: String, CaseIterable, Sendable {
        case open, preparing, active, paused, ready, completed, cancelled, all

        var label: String {
            switch self {
            case .open: "Open"
            case .preparing: "Preparing"
            case .active: "Active"
            case .paused: "Paused"
            case .ready: "Ready to finish"
            case .completed: "Completed"
            case .cancelled: "Cancelled"
            case .all: "All"
            }
        }

        /// The `status` the server gets, or nil for every status.
        var serverStatus: String? {
            switch self {
            case .preparing, .active, .ready: "active"
            case .paused, .completed, .cancelled: rawValue
            case .open, .all: nil
            }
        }

        func matches(_ w: WorkflowDto) -> Bool {
            guard !w.hidden else { return false }
            switch self {
            case .open: return w.status == "active" || w.status == "paused"
            case .preparing: return w.status == "active" && !w.launchEnabled
            case .ready: return w.status == "active" && w.completion.canFinish
            case .active: return w.status == "active" && w.launchEnabled
            case .paused, .completed, .cancelled: return w.status == rawValue
            case .all: return true
            }
        }
    }

    static func count(_ filter: Filter, in loaded: [WorkflowDto]) -> Int {
        loaded.filter(filter.matches).count
    }

    /// Chip, owner and search over the loaded rows (title and goal, any case).
    static func visible(_ loaded: [WorkflowDto], filter: Filter, query: String, ownerId: String?) -> [WorkflowDto] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return loaded.filter { w in
            filter.matches(w) && (ownerId == nil || w.ownerHumanId == ownerId)
                && (q.isEmpty || w.title.lowercased().contains(q) || w.goal.lowercased().contains(q))
        }
    }

    /// The owners of the loaded rows, each one time, in order of first appearance.
    static func owners(_ loaded: [WorkflowDto]) -> [String] {
        var seen = Set<String>()
        return loaded.map(\.ownerHumanId).filter { seen.insert($0).inserted }
    }

    static func countLine(shown: Int, loaded: Int, more: Bool) -> String {
        "\(shown) of \(loaded) loaded" + (more ? " · more available" : "")
    }

    static func label(_ w: WorkflowDto) -> String {
        if w.status == "active" {
            if !w.launchEnabled { return "Preparing" }
            return w.completion.canFinish ? "Ready to finish" : "Active"
        }
        switch w.status {
        case "paused": return "Paused"
        case "completed": return "Completed"
        case "cancelled": return "Cancelled"
        default: return w.status.prefix(1).uppercased() + w.status.dropFirst()
        }
    }

    /// The status the shared `LStatusGlyph` draws.
    static func glyphStatus(_ w: WorkflowDto) -> String {
        switch label(w) {
        case "Preparing": "pending"
        case "Ready to finish": "needs_verification"
        case "Active": "in_progress"
        default: w.status
        }
    }

    static let groupOrder = ["Preparing", "Active", "Ready to finish", "Paused", "Completed", "Cancelled"]

    /// The rows of the All chip under one header for each status, in `groupOrder`.
    static func grouped(_ rows: [WorkflowDto]) -> [(label: String, rows: [WorkflowDto])] {
        let groups = Dictionary(grouping: rows, by: label)
        let known = groupOrder.filter { groups[$0] != nil }
        let other = groups.keys.filter { !groupOrder.contains($0) }.sorted()
        return (known + other).map { ($0, groups[$0] ?? []) }
    }

    static func mode(_ executionMode: String) -> String { executionMode == "parallel" ? "Parallel" : "Serial" }

    /// "Round 2 of 5" of the repeat group that runs now, or nil. The server's states of a group are
    /// open, limit_reached, stalled, awaiting_owner, exited and stopped (Android looks for
    /// "running", which the server never sends).
    static func runningRound(_ w: WorkflowDto) -> String? {
        w.repeatGroups.first { $0.state == "open" && $0.currentRound > 0 }
            .map { "Round \($0.currentRound) of \($0.maxRounds)" }
    }

    /// The owner decision of the first task that waits for one, in words.
    static func decisionTag(_ w: WorkflowDto) -> String? {
        switch w.tasks.lazy.compactMap(\.awaitingLoopDecision).first {
        case nil: nil
        case "limit_reached": "Limit reached"
        case "stalled": "Stalled"
        default: "Needs your decision"
        }
    }

    enum Tone: Sendable { case warn, info }

    /// The tags of a card, in order: mode, the first blocker, the running round, a waiting decision.
    static func tags(_ w: WorkflowDto) -> [(text: String, tone: Tone?)] {
        var tags: [(text: String, tone: Tone?)] = [(mode(w.executionMode), nil)]
        if let blocker = w.completion.blockers.first { tags.append((blocker.message, .warn)) }
        if let round = runningRound(w) { tags.append((round, .info)) }
        if let decision = decisionTag(w) { tags.append((decision, .warn)) }
        return tags
    }

    /// What VoiceOver says for a card.
    static func spoken(_ w: WorkflowDto, ownerName: String?) -> String {
        let progress = w.progress.total == 0 ? "No tasks yet"
            : "\(w.progress.accepted) of \(w.progress.total) tasks accepted"
        let parts = [label(w), w.title, w.goal] + tags(w).map(\.text)
            + [progress, ownerName.map { "Owner \($0)" } ?? "", age(w.createdAt)]
        return parts.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    /// "now", "12m", "3h", "2d"; empty when the time is not known.
    static func age(_ iso: String?, now: Date = Date()) -> String {
        guard let then = MobileUx.parseInstant(iso) else { return "" }
        let mins = max(0, Int(now.timeIntervalSince(then) / 60))
        switch mins {
        case ..<1: return "now"
        case ..<60: return "\(mins)m"
        case ..<(60 * 24): return "\(mins / 60)h"
        default: return "\(mins / (60 * 24))d"
        }
    }

    /// The age for VoiceOver, which can read "14m" as "14 metres".
    static func spokenAge(_ iso: String?, now: Date = Date()) -> String {
        guard let then = MobileUx.parseInstant(iso) else { return "" }
        let mins = max(0, Int(now.timeIntervalSince(then) / 60))
        func ago(_ n: Int, _ unit: String) -> String { "\(n) \(unit)\(n == 1 ? "" : "s") ago" }
        switch mins {
        case ..<1: return "just now"
        case ..<60: return ago(mins, "minute")
        case ..<(60 * 24): return ago(mins / 60, "hour")
        default: return ago(mins / (60 * 24), "day")
        }
    }

    static let staleText = "Showing the last loaded workflow data. Refresh before making changes."
}

/// Whether the open project's server has workflows for this person.
enum WorkflowSupport: Equatable, Sendable {
    case checking
    case supported
    /// 404: an older server without workflows.
    case unsupported
    /// 401 or 403.
    case forbidden(String)
    /// No answer, or a server fault.
    case unreachable(String)

    static func failed(_ error: WorkflowApiError) -> WorkflowSupport {
        switch error.status {
        case 404: .unsupported
        case 401, 403: .forbidden(error.message)
        default: .unreachable(error.message)
        }
    }
}

/// The two parts of the Workflows tab.
enum WorkflowsPart: String, CaseIterable, Sendable {
    case workflows, tasks

    var label: String { self == .workflows ? "Workflows" : "Tasks" }
}

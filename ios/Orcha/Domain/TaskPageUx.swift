import Foundation

/// Words of the task page that are the same on Android: work held for QA, the routine of a task,
/// the files of a risk flag, and the approval history.

enum QaHoldUx {
    /// What happens now with work that QA tests.
    static func line(_ hold: QaHoldDto?) -> String {
        hold?.state == "retry"
            ? "QA gave no result, so it tests this work again. You have nothing to do now."
            : "QA tests this work. You have nothing to do now."
    }

    static func failedRounds(_ hold: QaHoldDto?) -> String? {
        guard let n = hold?.failed, n > 0 else { return nil }
        return n == 1 ? "1 failed round so far" : "\(n) failed rounds so far"
    }
}

enum TaskRoutineLinkUx {
    /// "Recurring · Every Monday at 09:00", or "Recurring · paused · …".
    static func line(_ routine: RoutineDto?) -> String? {
        guard let routine else { return nil }
        return ["Recurring", routine.enabled ? "" : "paused", routine.scheduleText]
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .joined(separator: " · ")
    }
}

enum RiskFlagUx {
    /// "db/001.sql, db/002.sql +2 more" — the server sends the first files and how many there are.
    static func files(_ flag: RiskFlagDto) -> String? {
        guard !flag.files.isEmpty else { return nil }
        let more = flag.count - flag.files.count
        return flag.files.joined(separator: ", ") + (more > 0 ? " +\(more) more" : "")
    }
}

enum TaskApprovalUx {
    static let none = "No plan or finished-work approvals yet."

    /// "Plan approved · Kedar · Dec 24, 17:05", on this phone's clock.
    static func title(_ a: TaskApprovalDto, timeZone: TimeZone = .current) -> String {
        let phase = switch a.phase {
        case "plan": "Plan approved"
        case "completion": "Finished work approved"
        default: "Approved (\(a.phase))"
        }
        return [phase, a.actorAlias.isEmpty ? a.actorKind : a.actorAlias, moment(a.approvedAt, timeZone: timeZone)]
            .joined(separator: " · ")
    }

    static func detail(_ a: TaskApprovalDto) -> String {
        "Autonomy \(a.autonomyAtApproval.uppercased()) · \(a.permissionSource.replacingOccurrences(of: "_", with: " ")) · work revision \(a.workRevision)"
    }

    /// Which text was approved: the start of the two fingerprints.
    static func fingerprints(_ a: TaskApprovalDto) -> String {
        "Requirements \(a.requirementsSha256.prefix(12)) · submission \(a.submissionSha256.prefix(12))"
    }

    private static func moment(_ iso: String, timeZone: TimeZone) -> String {
        guard let date = MobileUx.parseInstant(iso) else { return iso }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = timeZone
        format.dateFormat = "MMM d, HH:mm"
        return format.string(from: date)
    }
}

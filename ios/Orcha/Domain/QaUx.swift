import Foundation

/// Pure presentation logic for Quality on the phone (README 6.2 item 2, section 7; the
/// design boards in docs/design/mobile/quality/). Words come from the web Quality page,
/// so the phone and the web say the same thing. No colours here: only token names.
enum QaUx {

    // MARK: tones (existing palette tokens only; `.muted` = a tag with no dot)

    enum Tone: String, Equatable, Sendable {
        case ok, info, warn, danger, violet, muted

        /// The `Palette.tint(_:)` name, nil for muted (the tag then shows no colour dot).
        var tintName: String? { self == .muted ? nil : rawValue }
    }

    /// A status as the phone draws it: the word, its tag tone and the `LStatusGlyph` key.
    struct Status: Equatable, Sendable {
        let word: String
        let tone: Tone
        let glyph: String
    }

    // MARK: words

    static func platformWord(_ p: String?) -> String {
        switch p?.lowercased() {
        case "ios": "iOS"
        case "android": "Android"
        case "web": "Web"
        case let other?: humanize(other)
        case nil: "—"
        }
    }

    /// Short run kind, as on the Runs rows and the run header tag.
    static func sessionKindWord(_ k: String?) -> String {
        switch k {
        case "map": "Map"
        case "explore": "Explore"
        case "draft": "Draft"
        case "check": "Check"
        default: humanize(k)
        }
    }

    static func requestKindWord(_ k: String?) -> String {
        switch k {
        case "map": "Map the app"
        case "explore": "Explore"
        case "draft": "Draft scenarios"
        case "check": "Check scenarios"
        case "triage": "Triage"
        default: humanize(k)
        }
    }

    static func sessionStatus(_ s: String?) -> Status {
        switch s {
        case "running": Status(word: "Running", tone: .info, glyph: "running")
        case "done": Status(word: "Finished", tone: .ok, glyph: "completed")
        case "failed": Status(word: "Failed", tone: .danger, glyph: "failed")
        case "cancelled": Status(word: "Stopped", tone: .muted, glyph: "cancelled")
        case "abandoned": Status(word: "Stopped responding", tone: .muted, glyph: "orphaned")
        default: Status(word: humanize(s), tone: .muted, glyph: "unknown")
        }
    }

    /// Request status words; a triage request that confirms a bug never reads as failed (web).
    static func requestStatus(_ s: String?, kind: String? = nil) -> Status {
        if kind == "triage" {
            if s == "failed" { return Status(word: "Bug confirmed", tone: .danger, glyph: "failed") }
            if s == "passed" { return Status(word: "Nothing to fix", tone: .ok, glyph: "passed") }
        }
        switch s {
        case "requested": return Status(word: "Waiting", tone: .warn, glyph: "waiting")
        case "running": return Status(word: "Running", tone: .info, glyph: "running")
        case "passed": return Status(word: "Passed", tone: .ok, glyph: "passed")
        case "failed": return Status(word: "Failed", tone: .danger, glyph: "failed")
        case "blocked": return Status(word: "Blocked", tone: .warn, glyph: "blocked")
        case "cancelled": return Status(word: "Cancelled", tone: .muted, glyph: "cancelled")
        default: return Status(word: humanize(s), tone: .muted, glyph: "unknown")
        }
    }

    static func findingStatus(_ s: String?) -> Status {
        switch s {
        case "open": Status(word: "Open", tone: .info, glyph: "open")
        case "filed": Status(word: "Filed as task", tone: .ok, glyph: "converted_to_task")
        case "dismissed": Status(word: "Dismissed", tone: .muted, glyph: "closed")
        default: Status(word: humanize(s), tone: .muted, glyph: "unknown")
        }
    }

    static func scenarioStatus(_ s: String?) -> Status {
        switch s {
        case "draft": Status(word: "Draft", tone: .muted, glyph: "draft")
        case "validated": Status(word: "Approved", tone: .ok, glyph: "completed")
        case "paused": Status(word: "Paused", tone: .warn, glyph: "paused")
        case "retired": Status(word: "Retired", tone: .muted, glyph: "cancelled")
        default: Status(word: humanize(s), tone: .muted, glyph: "unknown")
        }
    }

    /// The web's Quarantined marker: a flag on a scenario, drawn as a warn tag next to the status.
    static let quarantinedWord = "Quarantined"
    static let quarantinedTone: Tone = .warn

    static func verdict(_ v: String?) -> Status {
        switch v {
        case "pass": Status(word: "Pass", tone: .ok, glyph: "passed")
        case "fail": Status(word: "Fail", tone: .danger, glyph: "failed")
        case "blocked": Status(word: "Blocked", tone: .warn, glyph: "blocked")
        case "inconclusive": Status(word: "Inconclusive", tone: .muted, glyph: "pending")
        default: Status(word: humanize(v), tone: .muted, glyph: "unknown")
        }
    }

    static func severity(_ s: String?) -> (word: String, tone: Tone) {
        switch s {
        case "blocker": ("Blocker", .danger)
        case "major": ("Major", .warn)
        case "minor": ("Minor", .info)
        case "trivial": ("Trivial", .muted)
        default: (humanize(s), .muted)
        }
    }

    /// Most severe first.
    static let severityOrder = ["blocker", "major", "minor", "trivial"]
    static func severityRank(_ s: String?) -> Int { severityOrder.firstIndex(of: s ?? "") ?? severityOrder.count }

    /// Evidence words as drawn on the `draft` board.
    static func evidence(_ s: String?) -> (word: String, tone: Tone) {
        switch s {
        case "verified": ("verified on screen", .ok)
        case "unconfirmed": ("unconfirmed", .warn)
        case "code_only": ("code only", .muted)
        default: (humanize(s), .muted)
        }
    }

    static func scenarioSource(_ s: String?) -> (word: String, tone: Tone)? {
        switch s {
        case "authored": ("Written by a person", .muted)
        case "generated": ("Drafted from the code", .violet)
        case "walk": ("Drafted from a walk through the app", .violet)
        default: nil
        }
    }

    static func roundWord(_ round: Int?, _ max: Int?) -> String? {
        guard let round else { return nil }
        if let max { return "Round \(round) of \(max)" }
        return "Round \(round)"
    }

    static func count(_ n: Int, _ one: String, _ many: String) -> String { "\(n) \(n == 1 ? one : many)" }

    /// Raw enum → readable word, never a raw value with underscores.
    static func humanize(_ s: String?) -> String {
        guard let s, !s.isEmpty else { return "—" }
        let spaced = s.replacingOccurrences(of: "_", with: " ")
        return spaced.prefix(1).uppercased() + spaced.dropFirst()
    }

    // MARK: QA requests

    static func isOpenRequest(_ r: QaRequestDto) -> Bool { r.status == "requested" || r.status == "running" }

    /// "Time limit waiting for you": the request waits for a person to approve its time
    /// limit. Narrowed (plan note 3): status requested, nobody approved yet and not a
    /// workflow step. Other requested rows show Waiting without that line.
    static func isWaitingOnYou(_ r: QaRequestDto) -> Bool {
        r.status == "requested" && r.approvedByAgentId == nil && r.sourceWorkflowId == nil
    }

    /// Row title: the task the request came from, else its focus, else what it asked for.
    static func requestTitle(_ r: QaRequestDto) -> String {
        if let t = r.sourceTaskTitle?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty { return t }
        if let f = r.focus?.trimmingCharacters(in: .whitespacesAndNewlines), !f.isEmpty { return f }
        return "\(requestKindWord(r.kind)) on \(platformWord(r.platform))"
    }

    /// "14 of 14 pass" from the result lines; nil without lines.
    static func linesTally(_ r: QaRequestDto) -> String? {
        guard let lines = r.result?.lines, !lines.isEmpty else { return nil }
        let pass = lines.filter { $0.verdict == "pass" }.count
        return "\(pass) of \(lines.count) pass"
    }

    /// The row's result: how many lines passed, else the finding count; nil while open.
    static func requestResultWord(_ r: QaRequestDto) -> String? {
        if isOpenRequest(r) { return nil }
        if let tally = linesTally(r) { return tally }
        if let n = r.result?.findingCount, n > 0 { return count(n, "finding", "findings") }
        return nil
    }

    /// Requests row meta: kind · platform · (result | round).
    static func requestMeta(_ r: QaRequestDto) -> String {
        var parts = [requestKindWord(r.kind), platformWord(r.platform)]
        if let result = requestResultWord(r) {
            parts.append(result)
        } else if let round = roundWord(r.round, r.maxRounds) {
            parts.append(round)
        }
        return parts.joined(separator: " · ")
    }

    static let waitingForYouLine = "Time limit waiting for you"

    /// The asked time limit in words: no choice keeps the 20-minute default (`qa_time.py`),
    /// 0 is no limit (Dana's ruling, the web's `r.minutes ?? 20`).
    static func timeLimitWords(_ minutes: Int?) -> String {
        switch minutes ?? 20 {
        case 0: "No limit"
        case 1: "1 minute"
        case let m: "\(m) minutes"
        }
    }

    /// The evidence header after "Evidence · ": "N of M verified on screen"; "code only" when
    /// nothing is verified and every evidence row is code only; nil without evidence rows.
    static func evidenceSummary(_ sc: QaScenarioDto) -> String? {
        guard !sc.evidence.isEmpty else { return nil }
        let verified = Set(sc.evidence.filter { $0.status == "verified" }.compactMap(\.criterionIndex)).count
        if verified == 0 && sc.evidence.allSatisfy({ $0.status == "code_only" }) { return "code only" }
        return "\(verified) of \(sc.criteria.count) verified on screen"
    }

    // MARK: runs

    /// Runs row first meta line: "Explore · iOS · started 12m ago" / "Check · Android · 1h ago".
    static func sessionMeta(_ s: QaSessionDto, now: Date = Date()) -> String {
        var parts = [sessionKindWord(s.kind), platformWord(s.platform)]
        if let ago = MobileUx.agoLabel(s.startedAt, now: now) {
            parts.append(s.status == "running" ? "started \(ago)" : ago)
        }
        return parts.joined(separator: " · ")
    }

    /// Runs row result line. The count is the length of `result.findings` (dismissed ones
    /// included; plan note F); no count when the answer has none.
    static func sessionResultLine(_ s: QaSessionDto) -> String? {
        var parts: [String] = []
        // No "Running" word here: the row's Running tag says it (Dana's design check).
        if s.status != "running", let reason = s.stopReason?.trimmingCharacters(in: .whitespacesAndNewlines), !reason.isEmpty {
            parts.append(reason.hasSuffix(".") ? String(reason.dropLast()) : reason)
        }
        switch s.kind {
        case "draft":
            if let n = s.result?.draftCount { parts.append(count(n, "draft", "drafts")) }
        case "map":
            if let n = s.result?.screens { parts.append(count(n, "screen", "screens")) }
        case "check":
            // A check run never says "No findings": with verdicts but no findings it would
            // read as a pass (Dana's ruling). An empty list shows no count part.
            if let n = s.result?.findingCount, n > 0 { parts.append(count(n, "finding", "findings")) }
        default:
            if let n = s.result?.findingCount {
                if n > 0 {
                    parts.append(count(n, "finding", "findings"))
                } else if s.status != "running" {
                    parts.append("No findings")
                }
            }
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// A row's meta line as drawn: a " · " separator stays at the end of its line (never
    /// starts the next one) and "14 of 14" never splits, at any text size.
    static func keepTogether(_ line: String) -> String {
        line.replacingOccurrences(of: " · ", with: "\u{00A0}· ")
            .replacingOccurrences(of: #"(\d+) of (\d+)"#, with: "$1\u{00A0}of\u{00A0}$2", options: .regularExpression)
    }

    /// Run title: its name, else its task, else its goal, else "<Kind> on <platform>".
    static func sessionTitle(_ s: QaSessionDto) -> String {
        for candidate in [s.name, s.taskTitle, s.goal] {
            if let c = candidate?.trimmingCharacters(in: .whitespacesAndNewlines), !c.isEmpty {
                return c.replacingOccurrences(of: #"^QA (explore|check|map|draft): "#, with: "", options: .regularExpression)
            }
        }
        return "\(sessionKindWord(s.kind)) on \(platformWord(s.platform))"
    }

    /// "12 of 20 min" from the run's budget; nil without one.
    static func timeUsed(_ s: QaSessionDto, now: Date = Date()) -> String? {
        let limit = s.result?.budget?.minutes.map { Int($0.rounded()) } ?? s.budgetMinutes
        var usedSeconds = s.result?.budget?.usedSeconds
        if usedSeconds == nil, let start = MobileUx.parseInstant(s.startedAt) {
            let end = MobileUx.parseInstant(s.endedAt) ?? now
            usedSeconds = max(0, end.timeIntervalSince(start))
        }
        guard let usedSeconds else { return nil }
        let used = Int((usedSeconds / 60).rounded())
        if let limit, limit > 0 { return "\(used) of \(limit) min" }
        return "\(used) min"
    }

    /// A check run's tally over its verdicts.
    struct Tally: Equatable, Sendable {
        var pass = 0, fail = 0, blocked = 0, inconclusive = 0
    }

    /// The check run's tally counts scenarios by their worst verdict ("11 pass · 3 fail ·
    /// 0 blocked" for 14 scenarios, as drawn on the `check` board).
    static func tally(_ results: [ScenarioResult]) -> Tally {
        var t = Tally()
        for r in results {
            switch r.worst {
            case "pass": t.pass += 1
            case "fail": t.fail += 1
            case "blocked": t.blocked += 1
            default: t.inconclusive += 1
            }
        }
        return t
    }

    /// A check run's scenarios with their verdicts, failed first (web `VERDICT_ORDER`).
    struct ScenarioResult: Identifiable, Equatable, Sendable {
        let scenario: QaScenarioDto
        /// One per criterion, in criterion order; nil where no verdict came back.
        let criteria: [(text: String, verdict: String?)]
        var id: String { scenario.id }
        var passCount: Int { criteria.filter { $0.verdict == "pass" }.count }
        /// fail < blocked < inconclusive < pass (the worst verdict of the scenario). Only an
        /// explicit "pass" counts as pass: no verdict, or a word the app does not know, is
        /// inconclusive.
        var worst: String {
            for v in ["fail", "blocked"] where criteria.contains(where: { $0.verdict == v }) { return v }
            return criteria.allSatisfy { $0.verdict == "pass" } ? "pass" : "inconclusive"
        }

        static func == (a: ScenarioResult, b: ScenarioResult) -> Bool {
            a.scenario == b.scenario && a.criteria.map(\.text) == b.criteria.map(\.text) && a.criteria.map(\.verdict) == b.criteria.map(\.verdict)
        }
    }

    static func scenarioResults(_ run: QaSessionRunDto) -> [ScenarioResult] {
        let order = ["fail": 0, "blocked": 1, "inconclusive": 2, "pass": 3]
        let rows = run.scenarios.map { sc -> ScenarioResult in
            let mine = run.verdicts.filter { $0.scenarioId == sc.id }
            let criteria = sc.criteria.enumerated().map { i, text in
                (text: text, verdict: mine.last(where: { $0.criterionIndex == i })?.verdict)
            }
            return ScenarioResult(scenario: sc, criteria: criteria)
        }
        return rows.enumerated()
            .sorted { (order[$0.element.worst] ?? 4, $0.offset) < (order[$1.element.worst] ?? 4, $1.offset) }
            .map(\.element)
    }

    /// Findings grouped by severity, most severe first.
    static func bySeverity(_ findings: [QaFindingDto]) -> [(severity: String, findings: [QaFindingDto])] {
        let groups = Dictionary(grouping: findings, by: { $0.severity })
        return groups.keys
            .sorted { severityRank($0) < severityRank($1) }
            .map { ($0, groups[$0] ?? []) }
    }

    /// Steps to reproduce: the run's steps from `start_seq` to `end_seq`, as plain lines.
    static func reproSteps(_ finding: QaFindingDto, steps: [QaStepDto]) -> [String] {
        guard let start = finding.startSeq else { return [] }
        let end = finding.endSeq ?? start
        return steps
            .filter { $0.seq >= start && $0.seq <= end && $0.kind != "screen" && $0.kind != "wait" && $0.kind != "note" }
            .map(stepLine)
    }

    static func stepLine(_ s: QaStepDto) -> String {
        if let line = s.result?.trimmingCharacters(in: .whitespacesAndNewlines), !line.isEmpty { return line }
        let target = s.target.map { "\"\($0)\"" }
        switch s.kind {
        case "tap": return ["Tap", target].compactMap { $0 }.joined(separator: " ")
        case "type": return s.text.map { "Type \"\($0)\"" + (target.map { " in \($0)" } ?? "") } ?? "Type"
        case "swipe": return ["Swipe", s.target].compactMap { $0 }.joined(separator: " ")
        case "press": return ["Press", s.target].compactMap { $0 }.joined(separator: " ")
        case "open_url": return ["Open", s.target].compactMap { $0 }.joined(separator: " ")
        case "launch": return "Open the app"
        case "terminate": return "Close the app"
        default: return humanize(s.kind) + (target.map { " \($0)" } ?? "")
        }
    }

    // MARK: pill counts

    /// A list answer is whole when it held fewer rows than the limit sent; else nil.
    static func wholeCount(_ count: Int, limit: Int) -> Int? { count < limit ? count : nil }

    /// Triage is two reads of 100 (`qa_triage.py`): Untriaged, and Needs a person plus Decided.
    static func triageIsWhole(_ t: QaTriageDto) -> Bool {
        t.untriaged.count < 100 && t.needsPerson.count + t.decided.count < 100
    }

    // MARK: freshness (README section 4)

    /// "Updated just now" / "Updated 12 min ago", plus " · may be out of date" while offline.
    static func updatedLine(_ loadedAt: Date?, offline: Bool, now: Date = Date()) -> String? {
        guard let loadedAt else { return nil }
        let mins = Int(now.timeIntervalSince(loadedAt) / 60)
        let age: String
        switch mins {
        case ..<1: age = "Updated just now"
        case ..<60: age = "Updated \(mins) min ago"
        case ..<(60 * 24): age = "Updated \(mins / 60) h ago"
        default: age = "Updated \(mins / (60 * 24)) d ago"
        }
        return offline ? age + " · may be out of date" : age
    }

    static func offlineBanner(_ what: String) -> String {
        "Can't reach this Embodent. Showing the last loaded \(what). Changes are off until it's back."
    }

    /// An item with nothing to show while the laptop is away: "This run opens when your laptop is back."
    static func offlineItemMessage(_ itemName: String?) -> String {
        "\(itemName ?? "This item") opens when your laptop is back."
    }

    /// The agent's question on a run, cut at 200 characters so it never fills the screen.
    static func waitingQuestion(_ payload: String) -> String {
        let text = payload.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.count > 200 else { return text }
        return text.prefix(200).trimmingCharacters(in: .whitespacesAndNewlines) + "…"
    }

    /// A list with nothing to show while the laptop is away: "Runs show when your laptop is back."
    static func offlineListHelp(_ what: String) -> String {
        "\(what.prefix(1).uppercased())\(what.dropFirst()) show when your laptop is back."
    }

    static let homeOfflineBanner = "Can't reach this Embodent. Showing what was last loaded."
    static let loadErrorHelp = "Check that Embodent is running on your laptop."
}

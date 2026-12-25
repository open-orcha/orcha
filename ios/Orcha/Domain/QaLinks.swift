import Foundation

/// The four parts of the Quality screen (pill row order).
enum QaSection: String, CaseIterable, Identifiable, Hashable, Sendable {
    case runs, findings, drafts, requests

    var id: String { rawValue }

    var title: String {
        switch self {
        case .runs: "Runs"
        case .findings: "Findings"
        case .drafts: "Drafts"
        case .requests: "Requests"
        }
    }
}

/// Where a Quality link lands (README section 3 "Where each link shape lands", PRD 7.2).
/// Agreed with Android: a link without an item id selects its section only, and only
/// `platform=` sets a chip.
enum QaLink: Hashable, Sendable {
    /// The Quality screen at one section; `platform` sets the Platform chip when present.
    case quality(QaSection, platform: String?)
    /// Run detail. `part` = the web tab (an unknown part opens the top); `sub == "run"` =
    /// a check run opened at its scenario list.
    case run(sid: String, part: String?, sub: String?)
    /// One finding of a run: `index` is the web's 1-based `finding=<n>` (its place in the
    /// run's findings list). Opens without G4.
    case finding(sid: String, index: Int)
    case scenario(scid: String)
    case request(rid: String)
    /// The link names an item with an id no item can have: "This item is no longer available".
    case unavailable

    /// The web's `view` names → the phone's sections. sessions, none, unknown and triage
    /// open Runs (agreed with Android).
    static func section(forView view: String?) -> QaSection {
        switch view {
        case "scenarios": .drafts
        case "requests": .requests
        default: .runs
        }
    }

    /// Every Quality item has a UUID.
    private static func isItemId(_ s: String) -> Bool { UUID(uuidString: s) != nil }

    /// Parse the query of a `/qa?…` link (or of `orcha://qa/<cid>?…`).
    static func parse(_ q: [String: String]) -> QaLink {
        func value(_ key: String) -> String? {
            guard let v = q[key]?.trimmingCharacters(in: .whitespaces), !v.isEmpty else { return nil }
            return v
        }
        let view = value("view")
        // `triage` is the web's old name for a run (its `qaViewOf`).
        if view == nil || view == "sessions" || view == "triage", let sid = value("session") {
            guard isItemId(sid) else { return .unavailable }
            if value("sub") == "run", let n = value("finding").flatMap(Int.init), n >= 1 {
                return .finding(sid: sid, index: n)
            }
            return .run(sid: sid, part: value("part"), sub: value("sub"))
        }
        if view == "scenarios", let scid = value("scenario") { return isItemId(scid) ? .scenario(scid: scid) : .unavailable }
        if view == "requests", let rid = value("request") { return isItemId(rid) ? .request(rid: rid) : .unavailable }
        let platform = value("platform").map { $0.lowercased() }
        return .quality(section(forView: view), platform: ["ios", "android", "web"].contains(platform ?? "") ? platform : nil)
    }

    /// `orcha://qa/<cid>?…` → (project id, link). Nil for any other URL.
    static func parse(appURL url: URL) -> (cid: String, link: QaLink)? {
        guard url.scheme?.lowercased() == "orcha", url.host?.lowercased() == "qa" else { return nil }
        let cid = url.pathComponents.first(where: { $0 != "/" }) ?? ""
        guard !cid.isEmpty else { return nil }
        var q: [String: String] = [:]
        for item in URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? [] where q[item.name] == nil {
            q[item.name] = item.value ?? ""
        }
        return (cid, parse(q))
    }

    /// What the link opens, in words, for the link chip in message text.
    var label: String {
        switch self {
        case .quality, .unavailable: "Open Quality"
        case .run: "Open QA run"
        case .finding: "Open finding"
        case .scenario: "Open scenario"
        case .request: "Open QA request"
        }
    }
}

/// How the Quality screen opens: its section and the filters a Home count or a link sets.
/// Nil fields leave the section's filters as the person left them.
struct QaEntry: Hashable, Sendable {
    var section: QaSection
    var platform: String?
    var runsStatus: String?
    var findingsStatus: String?
    /// A Home count promises a project-wide number: clear the section's other chips.
    var clearsOtherFilters = false

    /// Home counts (README section 1).
    static let runsGoing = QaEntry(section: .runs, runsStatus: "running", clearsOtherFilters: true)
    static let draftsToReview = QaEntry(section: .drafts, clearsOtherFilters: true)
    static let openFindings = QaEntry(section: .findings, findingsStatus: "open", clearsOtherFilters: true)
    static let openRequests = QaEntry(section: .requests, clearsOtherFilters: true)

    func apply(to f: inout QaFilters) {
        f.section = section
        switch section {
        case .runs:
            if clearsOtherFilters { f.runsPlatform = nil; f.runsKind = nil; f.runsStatus = nil }
            if let platform { f.runsPlatform = platform }
            if let runsStatus { f.runsStatus = runsStatus }
        case .findings:
            if clearsOtherFilters { f.findingsPlatform = nil; f.findingsSeverity = nil; f.findingsStatus = nil }
            if let platform { f.findingsPlatform = platform }
            if let findingsStatus { f.findingsStatus = findingsStatus }
        case .drafts:
            if clearsOtherFilters { f.draftsPlatform = nil; f.draftsStatus = "draft" }
            if let platform { f.draftsPlatform = platform }
        case .requests:
            if clearsOtherFilters { f.requests = .open }
        }
    }
}

/// A Quality screen on the Home tab's stack.
enum QaRoute: Hashable, Sendable {
    /// Nil = the section and filters as the person left them (the card header).
    case quality(QaEntry?)
    case run(sid: String, part: String?, sub: String?)
    /// `index` = the web's 1-based `finding=<n>`; `findingId` when opened from a list.
    case finding(sid: String, index: Int?, findingId: String?)
    case scenario(scid: String)
    case request(rid: String)
    /// A link to a project this phone has not paired: "This item is no longer available" +
    /// Open Quality for the project that stays open (README section 3, S10).
    case unavailable
}

extension QaLink {
    /// The Home stack an outside link builds: the item sits on Quality, so Back goes to
    /// Quality, then Home (a finding: Finding, Run, Quality, Home).
    var homePath: [QaRoute] {
        switch self {
        case let .quality(section, platform):
            [.quality(QaEntry(section: section, platform: platform))]
        case let .run(sid, part, sub):
            [.quality(QaEntry(section: .runs)), .run(sid: sid, part: part, sub: sub)]
        case let .finding(sid, index):
            [.quality(QaEntry(section: .runs)), .run(sid: sid, part: nil, sub: "run"), .finding(sid: sid, index: index, findingId: nil)]
        case let .scenario(scid):
            [.quality(QaEntry(section: .drafts)), .scenario(scid: scid)]
        case let .request(rid):
            [.quality(QaEntry(section: .requests)), .request(rid: rid)]
        case .unavailable:
            [.quality(nil), .unavailable]
        }
    }

    /// A link chip inside the app pushes just the item.
    var route: QaRoute { homePath.last ?? .quality(nil) }
}

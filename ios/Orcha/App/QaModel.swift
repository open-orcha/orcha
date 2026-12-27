import Foundation
import Observation
import UIKit

/// Why a Quality load did not land (README section 4).
enum QaLoadError: Equatable, Sendable {
    /// The laptop can't be reached: keep the last loaded data under the warn banner.
    case offline
    /// The route or the item answered 404: an older Orcha (R5) or a removed item.
    case notFound
    /// The sign-in for a remote address ended.
    case signIn
    /// The answer came back without a number the screen needs. The last loaded data stays
    /// with its age line; with none, "Couldn't load …" + Try again.
    case incomplete
    /// Anything else: "Couldn't load …" + Try again.
    case failed(String)

    static func classify(_ error: Error) -> QaLoadError {
        if error is OrchaAuthRequiredError { return .signIn }
        if error is QaIncompleteAnswerError { return .incomplete }
        if let api = error as? OrchaApiError {
            if api.status == 404 { return .notFound }
            return .failed(api.localizedDescription)
        }
        if let url = error as? URLError {
            switch url.code {
            case .cancelled: return .failed(url.localizedDescription)
            default: return .offline
            }
        }
        return .failed(error.localizedDescription)
    }
}

/// An answer that decoded but lacks a number the screen needs: the load counts as failed.
struct QaIncompleteAnswerError: Error {}

/// One loaded thing plus when it loaded and why the last load failed. The value stays when a
/// later load fails, so an offline screen keeps the last data at full contrast.
struct QaResource<T: Sendable>: Sendable {
    var value: T?
    var loadedAt: Date?
    var error: QaLoadError?
    var loading = false
    /// Goes up with each load (first page, "load more", a chip change, Try again). An answer
    /// asked for under an older number is out of date: it is dropped, and the newer load
    /// owns the resource (a slow older answer never shows under a newer chip).
    var generation = 0
    /// The server chips `value` was loaded with, and the ones `error` came back for (empty
    /// when the server filters nothing). `under(_:)` gives each out only under those chips.
    var valueQuery: [String?] = []
    var errorQuery: [String?] = []

    var isOffline: Bool { error == .offline }
    /// The last load failed for a reason that ends when the project answers again.
    var waitsForConnection: Bool { !loading && (error == .offline || error == .signIn) }

    /// Land one load's answer, asked for with the server chips `query`. An answer from an
    /// older generation changes nothing. A cancelled call (leaving the screen) only clears
    /// `loading`; a failure keeps the value.
    /// True when a new value landed.
    @discardableResult
    mutating func finish(_ result: Result<T, Error>, generation: Int, query: [String?] = []) -> Bool {
        guard generation == self.generation else { return false }
        loading = false
        switch result {
        case let .success(v):
            value = v
            valueQuery = query
            loadedAt = Date()
            error = nil
            return true
        case let .failure(e):
            if e is CancellationError || (e as? URLError)?.code == .cancelled { return false }
            error = QaLoadError.classify(e)
            errorQuery = query
            return false
        }
    }

    /// This resource as the chips `query` may show it. Rows loaded with other chips stay held
    /// but are not given out, and neither is another chip's failure: under a new chip the
    /// skeleton shows while its load runs, then its rows or its own failed state. The held
    /// rows show again when the chips go back (same rule on Android).
    func under(_ query: [String?]) -> QaResource<T> {
        var r = self
        if valueQuery != query { r.value = nil; r.loadedAt = nil }
        if errorQuery != query { r.error = nil }
        return r
    }

    /// First load still out: draw the skeleton.
    var showsSkeleton: Bool { value == nil && error == nil }

    /// The value a screen may draw (README section 4). Offline keeps the last data on screen;
    /// a removed item, an ended sign-in or a failed load draws its own state, never old data.
    var shownValue: T? { error == nil || error == .offline ? value : nil }

    /// The Home card only (the designer's ruling, both apps): any failed load keeps the last
    /// good numbers, and its age line then says "may be out of date" (`cardIsStale`). A
    /// missing Quality (404) and an ended sign-in draw their own state.
    var cardValue: T? { error == .notFound || error == .signIn ? nil : value }
    var cardIsStale: Bool { cardValue != nil && error != nil }
}

/// The Home card's numbers and the QA rows for Needs you, from the last Home load.
struct QaHomeData: Equatable, Sendable {
    var available: Bool
    var runningCount: Int
    var draftCount: Int
    var draftPlatforms: [String]
    var openFindingCount: Int
    /// QA requests whose time limit waits for a person (oldest first).
    var waitingRequests: [QaRequestDto]

    /// Waiting on you = the QA rows in Needs you: each waiting time limit, plus one
    /// "Review N draft scenarios" row while drafts wait (interim until G1).
    var waitingCount: Int { waitingRequests.count + (draftCount > 0 ? 1 : 0) }
    var isQuiet: Bool { waitingCount == 0 && runningCount == 0 && draftCount == 0 && openFindingCount == 0 }
}

/// Filters for each section. They live as long as the app does, per project, so they
/// survive leaving the Quality screen and coming back.
struct QaFilters: Equatable, Sendable {
    var section: QaSection = .runs
    var runsPlatform: String?
    var runsStatus: String?
    var runsKind: String?
    var findingsStatus: String?
    var findingsPlatform: String?
    var findingsSeverity: String?
    var draftsPlatform: String?
    var draftsStatus: String = "draft"
    var requests: QaRequestFilter = .all

    /// The filters the server applies for a section (the others filter on the phone). When
    /// they change, from a chip or from a link, the section reloads from its first page.
    func serverQuery(_ section: QaSection) -> [String?] {
        switch section {
        case .runs: [runsPlatform, runsStatus, runsKind]
        case .drafts: [draftsPlatform, draftsStatus]
        case .findings, .requests: []
        }
    }
}

enum QaRequestFilter: String, CaseIterable, Identifiable, Sendable {
    case all, open, passed, failed
    var id: String { rawValue }
    var title: String {
        switch self {
        case .all: "All"
        case .open: "Open"
        case .passed: "Passed"
        case .failed: "Failed"
        }
    }

    /// Web words: Open = requested or running; Failed = failed or blocked.
    func matches(_ r: QaRequestDto) -> Bool {
        switch self {
        case .all: true
        case .open: QaUx.isOpenRequest(r)
        case .passed: r.status == "passed"
        case .failed: r.status == "failed" || r.status == "blocked"
        }
    }
}

/// Paging without G3: ask again with a larger limit (50 → 100 → 200, the server maximum).
enum QaPaging {
    static let steps = [50, 100, 200]
    static func next(after limit: Int) -> Int? { steps.first { $0 > limit } }
    /// The answer filled the limit, so more rows may exist.
    static func mayHaveMore(count: Int, limit: Int) -> Bool { count >= limit && next(after: limit) != nil }
    static func reachedEnd(count: Int, limit: Int) -> Bool { count >= limit && next(after: limit) == nil }
}

/// Everything Quality holds for one project.
struct QaProjectState: Sendable {
    var filters = QaFilters()
    var home = QaResource<QaHomeData>()
    var platforms: [String] = []
    var runs = QaResource<[QaSessionDto]>()
    var runsLimit = QaPaging.steps[0]
    var findings = QaResource<QaTriageDto>()
    var drafts = QaResource<[QaScenarioDto]>()
    var requests = QaResource<[QaRequestDto]>()
    var requestsLimit = QaPaging.steps[0]
    var sessionDetails: [String: QaResource<QaSessionDetailDto>] = [:]
    var sessionRuns: [String: QaResource<QaSessionRunDto>] = [:]
    var scenarios: [String: QaResource<QaScenarioDto>] = [:]
    var requestDetails: [String: QaResource<QaRequestDto>] = [:]
    var taskQa: [String: QaResource<QaTaskDto>] = [:]

    /// Runs and Drafts as the chips on screen may show them. The rows, the pill number, the
    /// "Loading more" row, the poll and "Draft 1 of 6" all read these, never `runs` / `drafts`.
    var runsShown: QaResource<[QaSessionDto]> { runs.under(filters.serverQuery(.runs)) }
    var draftsShown: QaResource<[QaScenarioDto]> { drafts.under(filters.serverQuery(.drafts)) }
}

/// Quality's read state. Data loads only while a Quality screen, the Home card or the task
/// page's Quality section is on screen (R4); nothing here joins the 30-second main poll.
@MainActor
@Observable
final class QaModel {
    /// Runs poll while a visible row is Running; a running run's detail reloads as often.
    static let pollInterval: Duration = .seconds(8)

    private let api: OrchaApiClient
    private(set) var projects: [String: QaProjectState] = [:]

    init(api: OrchaApiClient, projects: [String: QaProjectState] = [:]) {
        self.api = api
        self.projects = projects
    }

    func state(_ cid: String) -> QaProjectState { projects[cid] ?? QaProjectState() }

    private func update(_ cid: String, _ change: (inout QaProjectState) -> Void) {
        var s = projects[cid] ?? QaProjectState()
        change(&s)
        projects[cid] = s
    }

    func setFilters(_ cid: String, _ change: (inout QaFilters) -> Void) {
        update(cid) {
            let before = $0.filters
            change(&$0.filters)
            $0.runsLimit = Self.runsLimit(after: $0.filters, before: before, limit: $0.runsLimit)
        }
    }

    /// New Runs filters start again at the first page (the Requests chips filter on the phone,
    /// so their paging stays).
    nonisolated static func runsLimit(after new: QaFilters, before old: QaFilters, limit: Int) -> Int {
        new.serverQuery(.runs) == old.serverQuery(.runs) ? limit : QaPaging.steps[0]
    }

    /// A Quality link sets the section and chips of the Quality screen it lands on when it
    /// opens. A Quality screen already on the stack keeps its view (its own entry applied
    /// once), so the link must set the shared filters here; that screen reads them.
    func applyLink(_ link: QaLink, cid: String) {
        guard case let .quality(entry?)? = link.homePath.first else { return }
        setFilters(cid) { entry.apply(to: &$0) }
    }

    /// Run one load into a resource: keep the old value on failure, stamp the time on success.
    /// Each load takes a new generation; an answer (or failure) that comes back after a newer
    /// load started is dropped. `landed` runs with the new value, in the same change.
    private func load<T: Sendable>(
        _ cid: String,
        _ path: WritableKeyPath<QaProjectState, QaResource<T>>,
        query: [String?] = [],
        landed: (inout QaProjectState) -> Void = { _ in },
        _ fetch: () async throws -> T
    ) async {
        var generation = 0
        update(cid) {
            $0[keyPath: path].generation += 1
            $0[keyPath: path].loading = true
            generation = $0[keyPath: path].generation
        }
        let result: Result<T, Error>
        do { result = .success(try await fetch()) } catch { result = .failure(error) }
        update(cid) {
            if $0[keyPath: path].finish(result, generation: generation, query: query) { landed(&$0) }
        }
    }

    // MARK: Home card

    func loadHome(base: String, cid: String) async {
        await load(cid, \.home) {
            let readiness = try await api.qaReadiness(base, cid)
            guard readiness.available else {
                return QaHomeData(available: false, runningCount: 0, draftCount: 0, draftPlatforms: [],
                                  openFindingCount: 0, waitingRequests: [])
            }
            async let overview = api.qaOverview(base, cid)
            async let running = api.qaSessions(base, cid, status: "running", limit: 10)
            async let requested = api.qaRequests(base, cid, status: "requested", limit: 200)
            return try await Self.homeData(overview: overview, running: running.sessions, requested: requested.requests)
        }
    }

    /// The card's numbers from the three answers. An overview with a missing count is a failed
    /// load of the card: never 0, never "All clear", no partial sum (Dana's ruling, both apps).
    nonisolated static func homeData(
        overview: QaOverviewDto, running: [QaSessionDto], requested: [QaRequestDto]
    ) throws -> QaHomeData {
        guard let drafts = overview.draftCount, let findings = overview.openFindingCount else {
            throw QaIncompleteAnswerError()
        }
        return QaHomeData(
            available: true,
            runningCount: running.count,
            draftCount: drafts,
            draftPlatforms: overview.platforms
                .filter { ($0.value.scenarios?.draft ?? 0) > 0 }
                .map(\.key)
                .sorted { platformRank($0) < platformRank($1) },
            openFindingCount: findings,
            waitingRequests: requested
                .filter(QaUx.isWaitingOnYou)
                .sorted { ($0.createdAt ?? "") < ($1.createdAt ?? "") }
        )
    }

    nonisolated static func platformRank(_ p: String) -> Int { ["ios", "android", "web"].firstIndex(of: p) ?? 3 }

    // MARK: sections

    func loadPlatforms(base: String, cid: String) async {
        guard let targets = try? await api.qaTargets(base, cid) else { return }
        let list = Array(Set(targets.targets.map(\.platform).filter { !$0.isEmpty }))
            .sorted { Self.platformRank($0) < Self.platformRank($1) }
        update(cid) { $0.platforms = list }
    }

    func loadRuns(base: String, cid: String, limit: Int? = nil) async {
        let f = state(cid).filters
        let lim = limit ?? state(cid).runsLimit
        let query = f.serverQuery(.runs)
        // The limit moves with the rows it loaded: until then, and when "load more" fails, 50
        // rows of 50 are still not the whole list (no "Runs 50", the last row stays).
        await load(cid, \.runs, query: query, landed: {
            if $0.filters.serverQuery(.runs) == query { $0.runsLimit = lim }
        }) {
            try await api.qaSessions(base, cid, kind: f.runsKind, status: f.runsStatus, platform: f.runsPlatform, limit: lim).sessions
        }
    }

    func loadMoreRuns(base: String, cid: String) async {
        let s = state(cid)
        guard !s.runs.loading, let next = QaPaging.next(after: s.runsLimit),
              QaPaging.mayHaveMore(count: s.runsShown.value?.count ?? 0, limit: s.runsLimit) else { return }
        await loadRuns(base: base, cid: cid, limit: next)
    }

    /// One 8-second poll: ask only for the running runs (same Platform and Kind chips, no
    /// limit), merge by id, add new ones by start time; when a run leaves Running, reload
    /// the list once.
    func pollRunningRuns(base: String, cid: String) async {
        let asked = state(cid)
        guard !asked.runs.loading, let rows = asked.runsShown.value, rows.contains(where: { $0.status == "running" })
        else { return }
        let f = asked.filters
        let fresh: [QaSessionDto]
        do {
            fresh = try await api.qaSessions(base, cid, kind: f.runsKind, status: "running", platform: f.runsPlatform).sessions
        } catch {
            // The list keeps its rows; a lost laptop shows the offline banner and age line.
            guard let failure = Self.pollFailure(error), Self.pollStillApplies(asked: asked, now: state(cid)) else { return }
            update(cid) {
                $0.runs.error = failure
                $0.runs.errorQuery = f.serverQuery(.runs)
            }
            return
        }
        // Read the state again after the call: the list may have changed while it was out.
        guard let merged = Self.applyPoll(fresh, asked: asked, now: state(cid)) else { return }
        if merged.left {
            await loadRuns(base: base, cid: cid)
        } else {
            update(cid) {
                $0.runs.value = merged.rows
                $0.runs.loadedAt = Date()
                $0.runs.error = nil
            }
        }
    }

    /// A poll answer applies only to the list it was asked for. A load, "load more" or chip
    /// change that started while the poll was out wins: the answer is dropped (nil).
    /// Otherwise it merges into the list as it is NOW, never into the copy read before.
    nonisolated static func applyPoll(_ fresh: [QaSessionDto], asked: QaProjectState, now: QaProjectState)
        -> (rows: [QaSessionDto], left: Bool)? {
        guard pollStillApplies(asked: asked, now: now), let rows = now.runsShown.value else { return nil }
        return mergeRunning(rows, fresh: fresh, statusFilter: now.filters.runsStatus)
    }

    nonisolated static func pollStillApplies(asked: QaProjectState, now: QaProjectState) -> Bool {
        now.runs.generation == asked.runs.generation && !now.runs.loading
            && now.runsLimit == asked.runsLimit
            && now.filters.runsKind == asked.filters.runsKind
            && now.filters.runsStatus == asked.filters.runsStatus
            && now.filters.runsPlatform == asked.filters.runsPlatform
    }

    /// A failed poll: nil for a cancelled call (leaving the screen), else the load error.
    nonisolated static func pollFailure(_ error: Error) -> QaLoadError? {
        if error is CancellationError || (error as? URLError)?.code == .cancelled { return nil }
        return QaLoadError.classify(error)
    }

    /// Merge a running-only answer into the list. `left` = a row that was Running is not in
    /// the answer any more (it finished, failed or stopped): the caller reloads the list.
    nonisolated static func mergeRunning(_ rows: [QaSessionDto], fresh: [QaSessionDto], statusFilter: String?)
        -> (rows: [QaSessionDto], left: Bool) {
        let freshById = Dictionary(fresh.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let left = rows.contains { $0.status == "running" && freshById[$0.id] == nil }
        var out = rows.map { freshById[$0.id] ?? $0 }
        let known = Set(rows.map(\.id))
        if statusFilter == nil || statusFilter == "running" {
            for new in fresh where !known.contains(new.id) {
                let at = out.firstIndex { ($0.startedAt ?? "") < (new.startedAt ?? "") } ?? out.endIndex
                out.insert(new, at: at)
            }
        }
        return (out, left)
    }

    func loadFindings(base: String, cid: String) async {
        await load(cid, \.findings) { try await api.qaTriage(base, cid) }
    }

    func loadDrafts(base: String, cid: String) async {
        let f = state(cid).filters
        await load(cid, \.drafts, query: f.serverQuery(.drafts)) {
            try await api.qaScenarios(base, cid, status: f.draftsStatus, platform: f.draftsPlatform).scenarios
        }
    }

    /// The Requests list loads newest first without a status (the server matches one status
    /// exactly) and the chip filters on the phone, as the web does.
    func loadRequests(base: String, cid: String, limit: Int? = nil) async {
        let lim = limit ?? state(cid).requestsLimit
        await load(cid, \.requests, landed: { $0.requestsLimit = lim }) { try await api.qaRequests(base, cid, limit: lim).requests }
    }

    func loadMoreRequests(base: String, cid: String) async {
        let s = state(cid)
        guard !s.requests.loading, let next = QaPaging.next(after: s.requestsLimit),
              QaPaging.mayHaveMore(count: s.requests.value?.count ?? 0, limit: s.requestsLimit) else { return }
        await loadRequests(base: base, cid: cid, limit: next)
    }

    func loadSection(_ section: QaSection, base: String, cid: String) async {
        switch section {
        case .runs: await loadRuns(base: base, cid: cid)
        case .findings: await loadFindings(base: base, cid: cid)
        case .drafts: await loadDrafts(base: base, cid: cid)
        case .requests: await loadRequests(base: base, cid: cid)
        }
    }

    // MARK: details (cached by id, so an offline screen keeps the last data)

    private func loadKeyed<T: Sendable>(
        _ cid: String, _ id: String,
        _ path: WritableKeyPath<QaProjectState, [String: QaResource<T>]>,
        _ fetch: () async throws -> T
    ) async {
        var generation = 0
        update(cid) {
            $0[keyPath: path][id, default: QaResource()].generation += 1
            $0[keyPath: path][id, default: QaResource()].loading = true
            generation = $0[keyPath: path][id, default: QaResource()].generation
        }
        let result: Result<T, Error>
        do { result = .success(try await fetch()) } catch { result = .failure(error) }
        update(cid) { $0[keyPath: path][id, default: QaResource()].finish(result, generation: generation) }
    }

    func loadSession(base: String, cid: String, sid: String) async {
        await loadKeyed(cid, sid, \.sessionDetails) { try await api.qaSession(base, sid) }
    }

    func loadSessionRun(base: String, cid: String, sid: String) async {
        await loadKeyed(cid, sid, \.sessionRuns) { try await api.qaSessionRun(base, sid) }
    }

    func loadScenario(base: String, cid: String, scid: String) async {
        await loadKeyed(cid, scid, \.scenarios) { try await api.qaScenario(base, scid) }
    }

    func loadRequest(base: String, cid: String, rid: String) async {
        await loadKeyed(cid, rid, \.requestDetails) { try await api.qaRequest(base, rid) }
    }

    func loadTaskQa(base: String, cid: String, tid: String) async {
        await loadKeyed(cid, tid, \.taskQa) { try await api.qaTask(base, tid) }
    }

    /// The task's saved "Send to QA when finished". An answer still on its way is older: it is dropped.
    func landTaskOnDone(cid: String, tid: String, _ value: QaOnDoneDto?) {
        update(cid) {
            guard $0.taskQa[tid]?.value != nil else { return }
            $0.taskQa[tid]?.generation += 1
            $0.taskQa[tid]?.loading = false
            $0.taskQa[tid]?.value?.onDone = value
        }
    }

    // MARK: screenshots

    let frames = QaFrameCache()
}

/// Screenshots through the signed-in client, decoded off the main thread and cached by
/// frame id (full picture and thumbnail separately). Thumbnails are made on the phone from
/// the full picture until the server sends small ones (G5).
final class QaFrameCache: @unchecked Sendable {
    private let full = NSCache<NSString, UIImage>()
    private let thumbs = NSCache<NSString, UIImage>()

    init() {
        full.countLimit = 12
        thumbs.countLimit = 120
    }

    func cachedThumb(_ fid: String) -> UIImage? { thumbs.object(forKey: fid as NSString) }
    func cachedFull(_ fid: String) -> UIImage? { full.object(forKey: fid as NSString) }

    /// The full picture (≤ 2048 px on its long edge).
    func image(api: OrchaApiClient, base: String, fid: String) async throws -> UIImage {
        if let hit = cachedFull(fid) { return hit }
        let data = try await api.qaFrame(base, fid)
        let image = try await Self.decode(data, maxEdge: CommentAttachmentImages.viewerMaxEdge)
        rememberFull(image, for: fid)
        return image
    }

    func rememberFull(_ image: UIImage, for fid: String) { full.setObject(image, forKey: fid as NSString) }

    /// A small picture for the thumbnail strip.
    func thumbnail(api: OrchaApiClient, base: String, fid: String) async throws -> UIImage {
        if let hit = cachedThumb(fid) { return hit }
        let data = try await api.qaFrame(base, fid)
        let image = try await Self.decode(data, maxEdge: 336)
        thumbs.setObject(image, forKey: fid as NSString)
        return image
    }

    struct DecodeError: Error {}

    private static func decode(_ data: Data, maxEdge: Int) async throws -> UIImage {
        try await Task.detached(priority: .userInitiated) {
            guard let image = CommentAttachmentImages.downsample(data, maxEdge: maxEdge) else { throw DecodeError() }
            return image
        }.value
    }
}

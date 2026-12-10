import SwiftUI

/// Maps a Quality route to its screen (Home stack, link chips, request screen).
struct QaRouteView: View {
    let route: QaRoute

    var body: some View {
        switch route {
        case let .quality(entry): QualityScreen(entry: entry)
        case let .run(sid, part, sub): QaRunDetailScreen(sid: sid, part: part, sub: sub)
        case let .finding(sid, index, findingId): QaFindingDetailScreen(sid: sid, index: index, findingId: findingId)
        case let .scenario(scid): QaDraftDetailScreen(scid: scid)
        case let .request(rid): QaRequestDetailScreen(rid: rid)
        case .unavailable: QaUnavailableScreen()
        }
    }
}

/// The Quality screen: pill row Runs / Findings / Drafts / Requests, each with its filter
/// chips. Filters live in `QaModel` per project, so they survive leaving and coming back.
/// Read only in this version: no decision or action controls.
struct QualityScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.scenePhase) private var scenePhase
    let entry: QaEntry?
    @State private var applied = false
    /// Set once this section answers 404: true when the readiness route also answers 404
    /// (Quality itself is missing on the laptop), false when only this section's route is.
    @State private var qualityMissing: Bool?

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var qa: QaModel { model.qa }
    private var state: QaProjectState { qa.state(cid) }
    private var filters: QaFilters { state.filters }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: LSpace.m, pinnedViews: []) {
                let chrome = Self.chrome(sectionNotFound: sectionNotFound, qualityMissing: qualityMissing)
                if chrome.pills {
                    LSegmented(QaSection.allCases.map { ($0, pillTitle($0)) }, selection: sectionBinding)
                        .accessibilityLabel("Quality sections")
                }
                if chrome.chips { chips }
                sectionBody
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .background(p.bg)
        .navigationTitle("Quality")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await reload() }
        .onAppear {
            guard !applied else { return }
            applied = true
            if let entry { qa.setFilters(cid) { entry.apply(to: &$0) } }
        }
        .task(id: LoadKey(cid: cid, section: filters.section, query: filters.serverQuery(filters.section))) {
            if state.platforms.isEmpty { await qa.loadPlatforms(base: base, cid: cid) }
            await qa.loadSection(filters.section, base: base, cid: cid)
        }
        .qaPoll(active: pollActive, id: cid) {
            await qa.pollRunningRuns(base: base, cid: cid)
        }
        .task(id: MissingKey(cid: cid, sectionNotFound: sectionNotFound)) {
            guard sectionNotFound else { qualityMissing = nil; return }
            await checkReadiness()
        }
    }

    /// Older laptop (README 4, R5; Dana's design check): filter chips filter nothing once the
    /// section answers 404, so they go. The pill row goes too when Quality itself is missing
    /// (readiness 404, the signal that hides the Home card): the message alone. It stays when
    /// only this section's route is missing and another section can load, and while the
    /// readiness answer is still out.
    nonisolated static func chrome(sectionNotFound: Bool, qualityMissing: Bool?) -> (pills: Bool, chips: Bool) {
        guard sectionNotFound else { return (true, true) }
        return (qualityMissing != true, false)
    }

    private struct MissingKey: Equatable { let cid: String; let sectionNotFound: Bool }

    /// The section shows the update message: its route answered 404 and no value is shown.
    private var sectionNotFound: Bool {
        switch filters.section {
        case .runs: state.runsShown.shownValue == nil && state.runsShown.error == .notFound
        case .findings: state.findings.shownValue == nil && state.findings.error == .notFound
        case .drafts: state.draftsShown.shownValue == nil && state.draftsShown.error == .notFound
        case .requests: state.requests.shownValue == nil && state.requests.error == .notFound
        }
    }

    /// Readiness answers 404 only when Quality itself is missing; any other answer or failure
    /// keeps the pill row.
    private func checkReadiness() async {
        do {
            _ = try await model.api.qaReadiness(base, cid)
            qualityMissing = false
        } catch {
            if !Task.isCancelled { qualityMissing = QaLoadError.classify(error) == .notFound }
        }
    }

    /// A change of project, section or the section's server filters (from a chip or a link)
    /// reloads the section; QaModel.setFilters already reset its paging.
    private struct LoadKey: Equatable { let cid: String; let section: QaSection; let query: [String?] }

    /// Runs polls every 8 s only while the Runs section is on screen with a Running row in
    /// its (filtered) list, and only while the app is in front.
    private var pollActive: Bool {
        scenePhase == .active && filters.section == .runs
            && (state.runsShown.value ?? []).contains { $0.status == "running" }
    }

    private var sectionBinding: Binding<QaSection> {
        Binding(get: { filters.section }, set: { value in qa.setFilters(cid) { $0.section = value } })
    }

    private func reload() async {
        await qa.loadSection(filters.section, base: base, cid: cid)
    }

    /// "Runs 5": the rows the section's list shows under its chips, only once that list is
    /// whole (Dana's ruling: a pill number must be a true count; no "50+").
    private func pillTitle(_ s: QaSection) -> String {
        let n: Int? = switch s {
        case .runs:
            state.runsShown.shownValue.flatMap { QaUx.wholeCount($0.count, limit: state.runsLimit) }
        case .findings:
            state.findings.shownValue.flatMap { t in
                QaUx.triageIsWhole(t) ? filteredFindings(t).reduce(0) { $0 + $1.rows.count } : nil
            }
        case .drafts:
            state.draftsShown.shownValue?.count
        case .requests:
            state.requests.shownValue.flatMap { all in
                QaUx.wholeCount(all.count, limit: state.requestsLimit).map { _ in all.filter(filters.requests.matches).count }
            }
        }
        return n.map { "\(s.title) \($0)" } ?? s.title
    }

    // MARK: chips

    private var platformOptions: [(value: String?, title: String)] {
        [(nil, "All")] + state.platforms.map { (Optional($0), QaUx.platformWord($0)) }
    }

    @ViewBuilder private var chips: some View {
        switch filters.section {
        case .runs:
            QaChipRow {
                QaFilterMenu(label: "Platform", options: platformOptions, selection: filters.runsPlatform) { v in
                    setAndReload { $0.runsPlatform = v }
                }
                QaFilterMenu(label: "Status", options: [(nil, "All")] + ["running", "done", "failed", "cancelled", "abandoned"].map {
                    (Optional($0), QaUx.sessionStatus($0).word)
                }, selection: filters.runsStatus) { v in setAndReload { $0.runsStatus = v } }
                QaFilterMenu(label: "Kind", options: [(nil, "All")] + ["map", "explore", "draft", "check"].map {
                    (Optional($0), QaUx.sessionKindWord($0))
                }, selection: filters.runsKind) { v in setAndReload { $0.runsKind = v } }
            }
        case .findings:
            QaChipRow {
                QaFilterMenu(label: "Status", options: [(nil, "All")] + ["open", "filed", "dismissed"].map {
                    (Optional($0), QaUx.findingStatus($0).word)
                }, selection: filters.findingsStatus) { v in qa.setFilters(cid) { $0.findingsStatus = v } }
                QaFilterMenu(label: "Platform", options: platformOptions, selection: filters.findingsPlatform) { v in
                    qa.setFilters(cid) { $0.findingsPlatform = v }
                }
                QaFilterMenu(label: "Severity", options: [(nil, "All")] + QaUx.severityOrder.map {
                    (Optional($0), QaUx.severity($0).word)
                }, selection: filters.findingsSeverity) { v in qa.setFilters(cid) { $0.findingsSeverity = v } }
            }
        case .drafts:
            QaChipRow {
                QaFilterMenu(label: "Platform", options: platformOptions, selection: filters.draftsPlatform) { v in
                    setAndReload { $0.draftsPlatform = v }
                }
                QaFilterMenu(label: "Status", options: ["draft", "validated", "paused", "retired"].map {
                    (Optional($0), QaUx.scenarioStatus($0).word)
                }, selection: filters.draftsStatus) { v in setAndReload { $0.draftsStatus = v ?? "draft" } }
            }
        case .requests:
            QaChipRow {
                ForEach(QaRequestFilter.allCases) { f in
                    QaRequestChip(title: f.title, selected: filters.requests == f) { qa.setFilters(cid) { $0.requests = f } }
                }
            }
        }
    }

    /// Set a filter. A server-side filter change reloads the section from its first page
    /// through the load task (its key holds those filters), as a link's change does.
    private func setAndReload(_ change: @escaping (inout QaFilters) -> Void) {
        qa.setFilters(cid, change)
    }

    private func clearFilters() {
        setAndReload { f in
            switch f.section {
            case .runs: f.runsPlatform = nil; f.runsStatus = nil; f.runsKind = nil
            case .findings: f.findingsPlatform = nil; f.findingsStatus = nil; f.findingsSeverity = nil
            case .drafts: f.draftsPlatform = nil; f.draftsStatus = "draft"
            case .requests: f.requests = .all
            }
        }
    }

    // MARK: sections

    @ViewBuilder private var sectionBody: some View {
        switch filters.section {
        case .runs: runsSection
        case .findings: findingsSection
        case .drafts: draftsSection
        case .requests: requestsSection
        }
    }

    /// Banner + age line over held rows while offline, then the rows; or the empty / error /
    /// unreachable / skeleton state.
    @ViewBuilder
    private func frame<T>(
        _ res: QaResource<T>, what: String, errorTitle: String, retryWord: String = "Retry",
        @ViewBuilder rows: (T) -> some View
    ) -> some View {
        if res.isOffline, res.value != nil {
            QaOfflineBanner(text: QaUx.offlineBanner(what)) { Task { await reload() } }
            QaStaleLine(loadedAt: res.loadedAt, offline: true)
        }
        if let value = res.shownValue {
            rows(value)
        } else if res.error == .notFound {
            QaEmptyState(title: "Update Orcha on your laptop",
                         message: "This Embodent runs an Orcha without Quality for phones. Update it, then try again.")
        } else if res.error == .signIn {
            QaLandingState(error: .signIn) { Task { await reload() } }
        } else if let error = res.error, error != .offline {
            QaEmptyState(title: errorTitle, message: QaUx.loadErrorHelp, actionTitle: retryWord) { Task { await reload() } }
        } else if res.error == .offline {
            // No rows held for these chips (or a first open): the link landing's state, never
            // "Showing the last loaded runs" over nothing (the designer's ruling, both apps).
            QaEmptyState(title: "Can't reach this Embodent", message: QaUx.offlineListHelp(what), actionTitle: "Try again") {
                Task { await reload() }
            }
        } else {
            QaSkeletonList(rows: 5)
        }
    }

    // Runs

    private var runsFiltered: Bool { filters.runsPlatform != nil || filters.runsStatus != nil || filters.runsKind != nil }

    @ViewBuilder private var runsSection: some View {
        frame(state.runsShown, what: "runs", errorTitle: "Couldn't load runs") { rows in
            if rows.isEmpty {
                if runsFiltered {
                    QaEmptyState(title: "Nothing here", message: "No run matches this filter.", actionTitle: "Clear filters") { clearFilters() }
                } else {
                    QaEmptyState(title: "No runs yet", message: "Every check, exploration and drafting run shows here.")
                }
            } else {
                QaListCard(items: rows) { s in
                    NavigationLink(value: WorkspaceRoute.qa(.run(sid: s.id, part: nil, sub: nil))) {
                        QaRunRow(session: s)
                    }
                    .buttonStyle(.lRow)
                }
                pagingFooter(count: rows.count, limit: state.runsLimit, offline: state.runsShown.isOffline,
                             loading: state.runsShown.loading, offlineWords: "Older runs load when the laptop is back") {
                    await qa.loadMoreRuns(base: base, cid: cid)
                }
            }
        }
    }

    /// The "Loading more" row: asks again with a larger limit when it comes on screen and
    /// the answer was full; at the server maximum, a muted "Showing the newest 200.".
    @ViewBuilder
    private func pagingFooter(count: Int, limit: Int, offline: Bool, loading: Bool, offlineWords: String,
                              more: @escaping () async -> Void) -> some View {
        if QaPaging.mayHaveMore(count: count, limit: limit) {
            HStack(spacing: 6) {
                if offline {
                    Text(offlineWords)
                } else {
                    ProgressView().controlSize(.small)
                    Text("Loading more")
                }
            }
            .ltype(.meta)
            .foregroundStyle(p.muted)
            .frame(maxWidth: .infinity, minHeight: 44)
            .onAppear { if !offline && !loading { Task { await more() } } }
            // A new page gives a new row, so it asks again when it comes on screen.
            .id(limit)
        } else if QaPaging.reachedEnd(count: count, limit: limit) {
            Text("Showing the newest \(limit).")
                .ltype(.meta)
                .foregroundStyle(p.muted)
                .frame(maxWidth: .infinity, minHeight: 44)
        }
    }

    // Findings

    private struct FindingGroup: Identifiable {
        let title: String
        let rows: [QaFindingDto]
        let decided: Bool
        var id: String { title }
    }

    private func filteredFindings(_ t: QaTriageDto) -> [FindingGroup] {
        func keep(_ f: QaFindingDto) -> Bool {
            (filters.findingsStatus == nil || f.status == filters.findingsStatus)
                && (filters.findingsPlatform == nil || f.platform == filters.findingsPlatform)
                && (filters.findingsSeverity == nil || f.severity == filters.findingsSeverity)
        }
        return [
            FindingGroup(title: "Needs a person", rows: t.needsPerson.filter(keep), decided: false),
            FindingGroup(title: "Untriaged", rows: t.untriaged.filter(keep), decided: false),
            FindingGroup(title: "Decided", rows: t.decided.filter(keep), decided: true),
        ].filter { !$0.rows.isEmpty }
    }

    @ViewBuilder private var findingsSection: some View {
        frame(state.findings, what: "findings", errorTitle: "Couldn't load findings") { triage in
            let groups = filteredFindings(triage)
            let total = triage.untriaged.count + triage.needsPerson.count + triage.decided.count
            if groups.isEmpty {
                if total > 0 {
                    QaEmptyState(title: "Nothing here", message: "No finding matches this filter.", actionTitle: "Clear filters") { clearFilters() }
                } else {
                    QaEmptyState(title: "No findings yet", message: "When a QA run finds a problem, it shows here with its screenshots.")
                }
            } else {
                ForEach(groups) { group in
                    LSection(group.title, count: group.decided ? nil : group.rows.count) {
                        QaListCard(items: group.rows) { f in
                            NavigationLink(value: WorkspaceRoute.qa(.finding(sid: f.sessionId ?? "", index: nil, findingId: f.id))) {
                                QaFindingRow(finding: f, decided: group.decided)
                            }
                            .buttonStyle(.lRow)
                            .disabled(f.sessionId == nil)
                        }
                    }
                }
            }
        }
    }

    // Drafts

    @ViewBuilder private var draftsSection: some View {
        frame(state.draftsShown, what: "drafts", errorTitle: "Couldn't load scenarios", retryWord: "Try again") { rows in
            if rows.isEmpty {
                if filters.draftsStatus != "draft" || filters.draftsPlatform != nil {
                    QaEmptyState(title: "Nothing here", message: "No scenario matches this filter.", actionTitle: "Clear filters") { clearFilters() }
                } else {
                    QaEmptyState(title: "No drafts to review", message: "When a QA agent drafts scenarios, they show here for you to validate.")
                }
            } else {
                if filters.draftsStatus == "draft" {
                    Text(QaUx.count(rows.count, "draft to review", "drafts to review"))
                        .ltype(.meta)
                        .foregroundStyle(p.text2)
                }
                QaListCard(items: rows) { sc in
                    NavigationLink(value: WorkspaceRoute.qa(.scenario(scid: sc.id))) {
                        QaScenarioRow(scenario: sc)
                    }
                    .buttonStyle(.lRow)
                }
            }
        }
    }

    // Requests

    @ViewBuilder private var requestsSection: some View {
        frame(state.requests, what: "requests", errorTitle: "Couldn't load the requests") { all in
            let rows = all.filter(filters.requests.matches)
            if rows.isEmpty {
                if !all.isEmpty || filters.requests != .all {
                    QaEmptyState(title: "Nothing here", message: "No request matches this filter.")
                } else {
                    QaEmptyState(title: "No requests yet",
                                 message: "When an agent or a person sends a task to QA, the request and its result show up here.")
                }
            } else {
                QaListCard(items: rows) { r in
                    NavigationLink(value: WorkspaceRoute.qa(.request(rid: r.id))) {
                        QaRequestRow(request: r)
                    }
                    .buttonStyle(.lRow)
                }
            }
            pagingFooter(count: all.count, limit: state.requestsLimit, offline: state.requests.isOffline,
                         loading: state.requests.loading, offlineWords: "Older requests load when the laptop is back") {
                await qa.loadMoreRequests(base: base, cid: cid)
            }
        }
    }
}

// MARK: rows (also used by the task page and the detail screens)

struct QaRunRow: View {
    let session: QaSessionDto

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { context in
            let status = QaUx.sessionStatus(session.status)
            QaListRow(
                glyph: status.glyph,
                title: QaUx.sessionTitle(session),
                lines: [QaUx.sessionMeta(session, now: context.date), QaUx.sessionResultLine(session)].compactMap { $0 },
                tag: status,
                accessibilityText: [QaUx.sessionTitle(session), QaUx.sessionKindWord(session.kind),
                                    QaUx.platformWord(session.platform), status.word,
                                    QaUx.sessionResultLine(session)].compactMap { $0 }.joined(separator: ", ")
            )
        }
    }
}

struct QaFindingRow: View {
    let finding: QaFindingDto
    var decided = false
    var showSource = true

    var body: some View {
        let sev = QaUx.severity(finding.severity)
        let ago = MobileUx.agoLabel(finding.createdAt)?.replacingOccurrences(of: " ago", with: "")
        if decided {
            let status = QaUx.findingStatus(finding.status)
            let line = finding.filedTaskTitle.map { "Task: \($0)" } ?? sev.word
            QaListRow(title: finding.title, lines: [line], leadTags: [(status.word, status.tone)],
                      accessibilityText: [finding.title, status.word, line].joined(separator: ", "))
        } else {
            let parts = [finding.platform.map(QaUx.platformWord), showSource ? finding.taskTitle.map(Self.shortTitle) : nil, ago]
                .compactMap { $0 }
            QaListRow(title: finding.title, lines: [parts.joined(separator: " · ")], leadTags: [(sev.word, sev.tone)],
                      accessibilityText: ([finding.title, sev.word] + parts).joined(separator: ", "))
        }
    }

    static func shortTitle(_ t: String) -> String {
        t.replacingOccurrences(of: #"^QA (explore|check|map|draft): "#, with: "", options: .regularExpression)
    }
}

struct QaScenarioRow: View {
    let scenario: QaScenarioDto

    var body: some View {
        let status = QaUx.scenarioStatus(scenario.status)
        var tags: [(String, QaUx.Tone)] = [(QaUx.platformWord(scenario.platform), .muted)]
        if let source = QaUx.scenarioSource(scenario.source) { tags.append(source) }
        if scenario.status != "draft" { tags.insert((status.word, status.tone), at: 0) }
        if scenario.isQuarantined { tags.insert((QaUx.quarantinedWord, QaUx.quarantinedTone), at: 1) }
        let criteria = QaUx.count(scenario.criteria.count, "criterion", "criteria")
        return QaListRow(glyph: status.glyph, title: scenario.name, lines: [criteria], leadTags: tags,
                         accessibilityText: ([scenario.name] + tags.map(\.0) + [criteria]).joined(separator: ", "))
    }
}

struct QaRequestRow: View {
    let request: QaRequestDto

    var body: some View {
        let status = QaUx.requestStatus(request.status, kind: request.kind)
        var lines = [QaUx.requestMeta(request)]
        if QaUx.isWaitingOnYou(request) { lines.append(QaUx.waitingForYouLine) }
        return QaListRow(glyph: status.glyph, title: QaUx.requestTitle(request), lines: lines, tag: status,
                         accessibilityText: ([QaUx.requestTitle(request)] + lines + [status.word]).joined(separator: ", "))
    }
}

/// The Requests filter chips: the `LChip` look, but never narrower than 44 pt, so the short
/// "All" chip is a full tap target (README 5.1, requests board). `LChip` hugs its text (36 pt).
private struct QaRequestChip: View {
    @Environment(\.palette) private var p
    let title: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .ltype(.meta)
                .fontWeight(.medium)
                .foregroundStyle(selected ? p.text : p.text2)
                .lineLimit(1)
                .padding(.horizontal, 10)
                .frame(minWidth: 44, minHeight: 26)
                .background(selected ? p.lSelected : Color.clear, in: Capsule())
                .overlay(Capsule().strokeBorder(selected ? p.border2 : p.border, lineWidth: 1))
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

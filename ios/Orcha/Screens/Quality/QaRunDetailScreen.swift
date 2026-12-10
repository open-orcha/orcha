import SwiftUI

/// Run detail for an exploration run and a check run (boards `run`, `check`). Read only:
/// Stop, Continue and Run again come with the actions task.
struct QaRunDetailScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let sid: String
    var part: String?
    var sub: String?
    @State private var expanded: Set<String> = []
    @State private var scrolledToPart = false

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var qa: QaModel { model.qa }
    private var detail: QaResource<QaSessionDetailDto> { qa.state(cid).sessionDetails[sid] ?? QaResource() }
    private var run: QaResource<QaSessionRunDto> { qa.state(cid).sessionRuns[sid] ?? QaResource() }
    /// A check run (or a `sub=run` link) reads `/run`, which carries the scenarios.
    private var usesRun: Bool { sub == "run" || detail.value?.session.kind == "check" || run.value != nil }

    private var session: QaSessionDto? { run.value?.session ?? detail.value?.session }
    private var findings: [QaFindingDto] { run.value?.findings ?? detail.value?.findings ?? [] }
    private var loadedAt: Date? { [detail.loadedAt, run.loadedAt].compactMap { $0 }.max() }
    private var lastError: QaLoadError? { usesRun ? run.error : detail.error }
    /// A removed run, an ended sign-in or a failed load wins over cached data; only offline
    /// keeps the last data on screen (README section 4).
    private var blockingError: QaLoadError? { lastError == .offline ? nil : lastError }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    if lastError == .offline, session != nil {
                        QaOfflineBanner(text: QaUx.offlineBanner("run")) { Task { await load() } }
                    }
                    if let session, blockingError == nil {
                        header(session)
                        waitingBanner(session)
                        if session.kind == "check" || run.value?.scenarios.isEmpty == false {
                            checkBody(session).id("scenarios")
                        } else {
                            facts(session).id("overview")
                        }
                        findingsSection(session).id("findings")
                        cameFrom(session)
                    } else {
                        QaLandingState(error: lastError, errorTitle: "Couldn't load this run",
                                       qualityMissing: qualityMissing) { Task { await load() } }
                    }
                }
                .padding(.horizontal, LSpace.l)
                .padding(.vertical, LSpace.m)
            }
            // A link's part (`part=findings`, `sub=run`) applies once, whether the run is already
            // cached when the screen opens or arrives later; Back keeps the reader's position.
            .onAppear { scrollToPart(proxy) }
            .onChange(of: session != nil) { _, loaded in if loaded { scrollToPart(proxy) } }
            .onChange(of: [part ?? "", sub ?? ""]) { _, _ in
                scrolledToPart = false
                scrollToPart(proxy)
            }
        }
        .background(p.bg)
        .navigationTitle("Run")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task(id: sid) { await load() }
        .qaPoll(active: scenePhase == .active && session?.status == "running", id: sid) { await load() }
    }

    @State private var qualityMissing = false

    /// The run part a link names: the check run's scenario list for `sub=run`, else a known
    /// `part`; an unknown part opens the top (README section 3).
    static func scrollTarget(part: String?, sub: String?) -> String? {
        if sub == "run" { return "scenarios" }
        return ["findings", "scenarios"].contains(part ?? "") ? part : nil
    }

    private func scrollToPart(_ proxy: ScrollViewProxy) {
        guard session != nil, blockingError == nil, !scrolledToPart else { return }
        scrolledToPart = true
        guard let target = Self.scrollTarget(part: part, sub: sub) else { return }
        // After this layout pass, so a cached run's sections exist when the scroll runs.
        DispatchQueue.main.async {
            if reduceMotion { proxy.scrollTo(target, anchor: .top) } else { withAnimation { proxy.scrollTo(target, anchor: .top) } }
        }
    }

    /// One read per refresh: `/run` for a check run (or a `sub=run` link), else the run
    /// itself; a run that turns out to be a check run then reads `/run` once.
    private func load() async {
        if usesRun {
            await qa.loadSessionRun(base: base, cid: cid, sid: sid)
        } else {
            await qa.loadSession(base: base, cid: cid, sid: sid)
            if detail.value?.session.kind == "check" {
                await qa.loadSessionRun(base: base, cid: cid, sid: sid)
            }
        }
        if lastError == .notFound {
            // A 404 on the run: is Quality itself missing (older Orcha) or only the run?
            do { _ = try await model.api.qaReadiness(base, cid) } catch {
                qualityMissing = QaLoadError.classify(error) == .notFound
            }
        }
    }

    // MARK: header

    private func header(_ s: QaSessionDto) -> some View {
        let status = QaUx.sessionStatus(s.status)
        return VStack(alignment: .leading, spacing: 6) {
            // Tags wrap at large text (README 5.1, run board).
            QaTagWrap(tags: [(QaUx.sessionKindWord(s.kind), .muted), (QaUx.platformWord(s.platform), .muted),
                             (status.word, status.tone)])
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                LStatusGlyph(status: status.glyph, size: 16).accessibilityHidden(true)
                Text(QaUx.sessionTitle(s))
                    .ltype(.title)
                    .foregroundStyle(p.text)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
            }
            Text(headerLine(s))
                .ltype(.meta)
                .foregroundStyle(p.text2)
        }
    }

    private func headerLine(_ s: QaSessionDto) -> String {
        var parts: [String] = []
        if let who = s.agentAlias { parts.append(who) }
        if let ago = MobileUx.agoLabel(s.startedAt) { parts.append(s.status == "running" ? "started \(ago)" : ago) }
        if s.kind == "check", let n = run.value?.scenarios.count, n > 0 { parts.append(QaUx.count(n, "scenario", "scenarios")) }
        if lastError == .offline, let line = QaUx.updatedLine(loadedAt, offline: false) { parts.append(line) }
        return parts.joined(separator: " · ")
    }

    /// "<agent> is waiting for an answer: …" when the run's agent has an open Orcha request
    /// to a person (from the requests the app already holds; no extra call).
    @ViewBuilder
    private func waitingBanner(_ s: QaSessionDto) -> some View {
        let humanId = model.humanId
        let open = (model.snapshot?.requests ?? []).first { r in
            r.status == "open" && r.requesterId != nil && r.requesterId == s.agentId
                && (r.targetId == nil || r.targetId == humanId)
        }
        if let open {
            let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
            VStack(alignment: .leading, spacing: 6) {
                (Text("\(s.agentAlias ?? "The agent") is waiting for an answer: ").bold() + Text(open.payload))
                    .font(p.uiFont(13))
                    .foregroundStyle(p.text)
                    .lineLimit(4)
                NavigationLink(value: WorkspaceRoute.request(open.id)) {
                    Text("Open the request")
                        .font(p.uiFont(13, .semibold))
                        .foregroundStyle(p.accent)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.top, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(p.warnSoft, in: shape)
            .overlay(shape.strokeBorder(p.warnLine, lineWidth: 1))
        }
    }

    // MARK: exploration facts

    private func facts(_ s: QaSessionDto) -> some View {
        let n = findings.count
        let result = s.stopReason ?? (s.status == "running"
            ? (n == 0 ? "No findings yet" : QaUx.count(n, "finding", "findings") + " so far")
            : (n == 0 ? "No findings" : QaUx.count(n, "finding", "findings")))
        let rows: [(String, String)] = [
            ("Result", result),
            ("Goal", s.goal),
            ("Time used", QaUx.timeUsed(s)),
            ("Device", s.deviceName),
        ].compactMap { k, v in v.map { (k, $0) } }
        return QaFactsCard(rows: rows)
    }

    // MARK: check run

    @ViewBuilder
    private func checkBody(_ s: QaSessionDto) -> some View {
        let results = run.value.map(QaUx.scenarioResults) ?? []
        let tally = QaUx.tally(results)
        if (run.value?.verdicts ?? []).isEmpty {
            LCard {
                Text(s.status == "running" ? "No verdicts yet. The check is starting." : "No verdicts.")
                    .ltype(.meta)
                    .foregroundStyle(p.text2)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            LCard {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: LSpace.m) { tallyItems(tally) }
                    VStack(alignment: .leading, spacing: 6) { tallyItems(tally) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(tally.pass) pass, \(tally.fail) fail, \(tally.blocked) blocked")
            }
        }
        if !results.isEmpty {
            LSection("Scenarios", count: results.count) {
                LCard(padding: 0) {
                    VStack(spacing: 0) {
                        ForEach(Array(results.enumerated()), id: \.element.id) { index, r in
                            if index > 0 { LDivider() }
                            scenarioRow(r, open: expanded.contains(r.id) || (r.worst == "fail" && !expanded.contains("closed:" + r.id)))
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func tallyItems(_ t: QaUx.Tally) -> some View {
        tallyItem("passed", t.pass, "pass")
        tallyItem("failed", t.fail, "fail")
        tallyItem("blocked", t.blocked, "blocked")
    }

    private func tallyItem(_ glyph: String, _ n: Int, _ word: String) -> some View {
        HStack(spacing: 4) {
            LStatusGlyph(status: glyph, size: 14).accessibilityHidden(true)
            Text("\(n)").ltype(.bodyEmph).foregroundStyle(p.text)
            Text(word).ltype(.body).foregroundStyle(p.text2)
        }
    }

    /// A scenario with its verdict per criterion; failed ones open expanded, others on tap.
    private func scenarioRow(_ r: QaUx.ScenarioResult, open: Bool) -> some View {
        let worst = QaUx.verdict(r.worst)
        let passLine = "\(r.passCount) of \(r.criteria.count) criteria pass"
        return Button {
            if open {
                expanded.remove(r.id)
                expanded.insert("closed:" + r.id)
            } else {
                expanded.insert(r.id)
                expanded.remove("closed:" + r.id)
            }
        } label: {
            HStack(alignment: .top, spacing: LSpace.m) {
                LStatusGlyph(status: worst.glyph, size: 15).padding(.top, 2).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(r.scenario.name).ltype(.bodyEmph).foregroundStyle(p.text)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(passLine).ltype(.meta).foregroundStyle(p.muted)
                    if open {
                        ForEach(Array(r.criteria.enumerated()), id: \.offset) { i, c in
                            criterionLine(i + 1, c.text, c.verdict)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: open ? "chevron.up" : "chevron.down")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(p.muted)
                    .padding(.top, 4)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, LSpace.m)
            .padding(.vertical, LSpace.s + 2)
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(.lRow)
        .accessibilityElement(children: .combine)
        .accessibilityHint(open ? "Hides the criteria" : "Shows the criteria")
    }

    private func criterionLine(_ n: Int, _ text: String, _ verdict: String?) -> some View {
        let v = QaUx.verdict(verdict ?? "inconclusive")
        let color: Color = switch v.tone {
        case .ok: p.ok
        case .danger: p.danger
        case .warn: p.warn
        default: p.text2
        }
        return ViewThatFits(in: .horizontal) {
            (Text("\(n). \(text) — ").foregroundStyle(p.text2) + Text(v.word).bold().foregroundStyle(color))
                .ltype(.meta)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(n). \(text)").ltype(.meta).foregroundStyle(p.text2)
                Text(v.word).ltype(.meta).bold().foregroundStyle(color)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Criterion \(n), \(text), \(v.word)")
    }

    // MARK: findings by severity

    @ViewBuilder
    private func findingsSection(_ s: QaSessionDto) -> some View {
        LSection("Findings", count: findings.isEmpty ? nil : findings.count) {
            if findings.isEmpty {
                LCard {
                    Text(s.status == "running" ? "None yet. They appear here as the agent reports them." : "No findings.")
                        .ltype(.meta)
                        .foregroundStyle(p.text2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                VStack(alignment: .leading, spacing: LSpace.s) {
                    ForEach(QaUx.bySeverity(findings), id: \.severity) { group in
                        Text("\(QaUx.severity(group.severity).word) · \(group.findings.count)")
                            .ltype(.meta)
                            .fontWeight(.semibold)
                            .foregroundStyle(p.text2)
                            .accessibilityAddTraits(.isHeader)
                        QaListCard(items: group.findings) { f in
                            NavigationLink(value: WorkspaceRoute.qa(.finding(
                                sid: sid, index: findings.firstIndex(of: f).map { $0 + 1 }, findingId: f.id))) {
                                QaRunFindingRow(finding: f)
                            }
                            .buttonStyle(.lRow)
                        }
                    }
                }
            }
        }
    }

    /// "Came from": the QA request this run answers.
    @ViewBuilder
    private func cameFrom(_ s: QaSessionDto) -> some View {
        if let rid = s.requestId {
            let known = qa.state(cid).requestDetails[rid]?.value ?? qa.state(cid).requests.value?.first { $0.id == rid }
            LSection("Came from") {
                LCard(padding: 0) {
                    NavigationLink(value: WorkspaceRoute.qa(.request(rid: rid))) {
                        QaListRow(
                            title: known.map(QaUx.requestTitle) ?? s.taskTitle.map(QaFindingRow.shortTitle) ?? "QA request",
                            lines: [(["QA request", known.map { QaUx.requestKindWord($0.kind) } ?? QaUx.sessionKindWord(s.kind),
                                      QaUx.platformWord(s.platform)] + [known.flatMap { QaUx.roundWord($0.round, $0.maxRounds) }].compactMap { $0 })
                                .joined(separator: " · ")]
                        )
                    }
                    .buttonStyle(.lRow)
                }
            }
        }
    }
}

/// A finding inside a run: severity tag, then status and age.
struct QaRunFindingRow: View {
    let finding: QaFindingDto

    var body: some View {
        let sev = QaUx.severity(finding.severity)
        let status = QaUx.findingStatus(finding.status)
        let line = [status.word, MobileUx.agoLabel(finding.createdAt)].compactMap { $0 }.joined(separator: " · ")
        QaListRow(title: finding.title, lines: [line], leadTags: [(sev.word, sev.tone)],
                  accessibilityText: [finding.title, sev.word, line].joined(separator: ", "))
    }
}

/// Label / value rows; at accessibility sizes the label sits above the value.
struct QaFactsCard: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let rows: [(String, String)]

    var body: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                    if index > 0 { LDivider() }
                    let layout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                        : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: LSpace.m))
                    layout {
                        Text(row.0)
                            .ltype(.meta)
                            .foregroundStyle(p.text2)
                            .frame(width: typeSize.isAccessibilitySize ? nil : 92, alignment: .leading)
                        Text(row.1)
                            .ltype(.body)
                            .foregroundStyle(p.text)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }
}

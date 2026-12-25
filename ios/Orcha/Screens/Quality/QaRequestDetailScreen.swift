import SwiftUI

/// A QA request, read only (board `request`: its read state). Status, kind, platform, round,
/// Result, What was asked, Rounds, Runs. Approve time limit and Cancel request come with the
/// actions task: they are hidden, never shown off (Dana's ruling).
struct QaRequestDetailScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.scenePhase) private var scenePhase
    let rid: String

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var qa: QaModel { model.qa }
    private var res: QaResource<QaRequestDto> { qa.state(cid).requestDetails[rid] ?? QaResource() }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                if res.isOffline, res.value != nil {
                    QaOfflineBanner(text: QaUx.offlineBanner("request")) { Task { await load() } }
                }
                if let r = res.shownValue {
                    content(r)
                } else {
                    QaLandingState(error: res.error, itemName: "This request", errorTitle: "Couldn't load this request") { Task { await load() } }
                }
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .background(p.bg)
        .navigationTitle("QA request")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .qaLoad(id: rid) { await load() }
        .qaPoll(active: scenePhase == .active && res.value?.status == "running", id: rid) { await load() }
    }

    private func load() async { await qa.loadRequest(base: base, cid: cid, rid: rid) }

    @ViewBuilder
    private func content(_ r: QaRequestDto) -> some View {
        let status = QaUx.requestStatus(r.status, kind: r.kind)
        VStack(alignment: .leading, spacing: 6) {
            QaTagWrap(tags: [(status.word, status.tone), (QaUx.requestKindWord(r.kind), .muted),
                             (QaUx.platformWord(r.platform), .muted)]
                + [QaUx.roundWord(r.round, r.maxRounds).map { ($0, QaUx.Tone.muted) }].compactMap { $0 })
            Text(QaUx.requestTitle(r))
                .ltype(.title)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Text([r.requestedByAlias.map { "Asked by \($0)" }, MobileUx.agoLabel(r.createdAt)].compactMap { $0 }.joined(separator: " · "))
                .ltype(.meta)
                .foregroundStyle(p.text2)
            if res.isOffline, let line = QaUx.updatedLine(res.loadedAt, offline: true) {
                Text(line).ltype(.meta).foregroundStyle(p.muted)
            }
        }

        LSection("Result") {
            LCard {
                Group {
                    if let text = resultText(r) {
                        Text(text).ltype(.body).foregroundStyle(p.text)
                    } else {
                        Text("Nothing back yet. QA is still on it.").ltype(.meta).foregroundStyle(p.text2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
            }
        }

        asked(r)

        if r.rounds.count > 1 {
            LSection("Rounds") {
                LCard(padding: 0) {
                    VStack(spacing: 0) {
                        ForEach(Array(r.rounds.enumerated()), id: \.offset) { i, round in
                            if i > 0 { LDivider() }
                            let st = QaUx.requestStatus(round.status, kind: r.kind)
                            let row = QaListRow(glyph: st.glyph, title: "Round \(round.round ?? i + 1)",
                                                lines: [[st.word, round.summary].compactMap { $0 }.joined(separator: " · ")],
                                                chevron: round.id != rid && !round.id.isEmpty)
                            if round.id != rid && !round.id.isEmpty {
                                NavigationLink(value: WorkspaceRoute.qa(.request(rid: round.id))) { row }.buttonStyle(.lRow)
                            } else {
                                row
                            }
                        }
                    }
                }
            }
        }

        LSection("Runs") {
            if r.sessions.isEmpty {
                LCard {
                    Text(QaUx.isWaitingOnYou(r) ? "No run yet. The run starts when you approve the time limit." : "No run yet.")
                        .ltype(.meta)
                        .foregroundStyle(p.text2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                QaListCard(items: r.sessions) { s in
                    NavigationLink(value: WorkspaceRoute.qa(.run(sid: s.id, part: nil, sub: nil))) {
                        QaRunRow(session: s)
                    }
                    .buttonStyle(.lRow)
                }
            }
        }
    }

    private func resultText(_ r: QaRequestDto) -> String? {
        if let summary = r.result?.summary, !summary.isEmpty { return summary }
        return QaUx.linesTally(r)
    }

    /// "What was asked": Came from (a button to the task), Kind, Platform, Time limit, If it
    /// fails, Plan approved by.
    @ViewBuilder
    private func asked(_ r: QaRequestDto) -> some View {
        LSection("What was asked") {
            VStack(alignment: .leading, spacing: LSpace.s) {
                if let tid = r.sourceTaskId {
                    LCard(padding: 0) {
                        NavigationLink(value: WorkspaceRoute.task(tid)) {
                            QaCameFromRow(taskTitle: r.sourceTaskTitle ?? "The task")
                        }
                        .buttonStyle(.lRow)
                    }
                }
                QaFactsCard(rows: [
                    ("Kind", QaUx.requestKindWord(r.kind)),
                    ("Platform", QaUx.platformWord(r.platform)),
                    ("Time limit", QaUx.timeLimitWords(r.minutes)),
                    ("If it fails", r.onFail.map { $0 == "reopen" ? "Send the task back" : "Report back" }),
                    ("Plan approved by", r.approvedByAlias),
                    ("Focus", r.focus),
                ].compactMap { k, v in v.map { (k, $0) } })
                if !r.acceptance.isEmpty {
                    LCard {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(r.acceptance.enumerated()), id: \.offset) { i, line in
                                Text("\(i + 1). \(line)").ltype(.meta).foregroundStyle(p.text)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }
}

/// "What was asked" → Came from: the label first, then the task's name, as the board's
/// key-value row; one button that opens the task. At accessibility sizes the label sits
/// above the name, as in `QaFactsCard`.
struct QaCameFromRow: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let taskTitle: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: LSpace.m) {
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: LSpace.m))
            layout {
                Text("Came from")
                    .ltype(.meta)
                    .foregroundStyle(p.text2)
                    .frame(width: typeSize.isAccessibilitySize ? nil : 92, alignment: .leading)
                Text(taskTitle)
                    .ltype(.bodyEmph)
                    .foregroundStyle(p.text)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Image(systemName: "chevron.right")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(p.muted)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, LSpace.s + 2)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Came from, \(taskTitle)")
    }
}

import SwiftUI

/// A scenario, read only (board `draft`: its read state). Name, platform, source,
/// description, acceptance criteria with the evidence words, evidence pictures. A scenario
/// has no steps list (README section 8). Validate and Retire come with the actions task.
struct QaDraftDetailScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let scid: String
    @State private var viewer: QaViewerItem?

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var qa: QaModel { model.qa }
    private var res: QaResource<QaScenarioDto> { qa.state(cid).scenarios[scid] ?? QaResource() }

    /// "Draft 1 of 6" while the Drafts list holds this draft; else "Scenario".
    private var title: String {
        guard let sc = res.shownValue, sc.status == "draft",
              let list = qa.state(cid).draftsShown.value, let i = list.firstIndex(where: { $0.id == scid })
        else { return "Scenario" }
        return "Draft \(i + 1) of \(list.count)"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                if res.isOffline, res.value != nil {
                    QaOfflineBanner(text: QaUx.offlineBanner("draft")) { Task { await load() } }
                    QaStaleLine(loadedAt: res.loadedAt, offline: true)
                }
                if let sc = res.shownValue {
                    content(sc)
                } else {
                    QaLandingState(error: res.error, itemName: "This scenario", errorTitle: "Couldn't load this scenario") { Task { await load() } }
                }
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .background(p.bg)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .qaLoad(id: scid) { await load() }
        .fullScreenCover(item: $viewer) { item in
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                QaScreenshotViewer(frames: item.frames, start: item.start, base: base)
            }
        }
    }

    private func load() async { await qa.loadScenario(base: base, cid: cid, scid: scid) }

    @ViewBuilder
    private func content(_ sc: QaScenarioDto) -> some View {
        if sc.status == "retired" || sc.status == "paused" {
            LCard {
                VStack(alignment: .leading, spacing: 4) {
                    // Only `updated_at` exists (a later edit moves it too): "Retired · updated 2d ago".
                    Text([QaUx.scenarioStatus(sc.status).word, MobileUx.agoLabel(sc.updatedAt).map { "updated \($0)" }]
                        .compactMap { $0 }.joined(separator: " · "))
                        .ltype(.bodyEmph)
                        .foregroundStyle(p.text)
                    if let reason = sc.statusReason, !reason.isEmpty {
                        Text("Reason: \(reason)").ltype(.meta).foregroundStyle(p.text2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if sc.status == "paused", let until = MobileUx.parseInstant(sc.statusUntil) {
                        Text("Until \(until.formatted(date: .abbreviated, time: .omitted))").ltype(.meta).foregroundStyle(p.text2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }

        VStack(alignment: .leading, spacing: 6) {
            QaTagWrap(tags: headerTags(sc))
            Text(sc.name)
                .ltype(.title)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let d = sc.description, !d.isEmpty {
                Text(d).ltype(.body).foregroundStyle(p.text2).fixedSize(horizontal: false, vertical: true)
            }
        }

        LSection("Acceptance criteria", count: sc.criteria.count) {
            LCard(padding: 0) {
                VStack(spacing: 0) {
                    ForEach(Array(sc.criteria.enumerated()), id: \.offset) { i, text in
                        if i > 0 { LDivider() }
                        criterion(i, text, sc)
                    }
                }
            }
        }

        let frames = evidenceFrames(sc)
        if let summary = QaUx.evidenceSummary(sc) {
            LSection("Evidence · \(summary)") {
                if !frames.isEmpty {
                    QaThumbnailStrip(frameIds: frames, base: base) { i in
                        viewer = QaViewerItem(frames: frames.map { QaViewerFrame(id: $0, caption: caption($0, sc)) }, start: i)
                    }
                }
            }
        }
    }

    private func headerTags(_ sc: QaScenarioDto) -> [(String, QaUx.Tone)] {
        let status = QaUx.scenarioStatus(sc.status)
        var tags: [(String, QaUx.Tone)] = [(status.word, status.tone)]
        if sc.isQuarantined { tags.append((QaUx.quarantinedWord, QaUx.quarantinedTone)) }
        tags.append((QaUx.platformWord(sc.platform), .muted))
        if let source = QaUx.scenarioSource(sc.source) { tags.append(source) }
        return tags
    }

    private func criterion(_ i: Int, _ text: String, _ sc: QaScenarioDto) -> some View {
        let ev = sc.evidence.last { $0.criterionIndex == i }
        let word = ev.map { QaUx.evidence($0.status) }
        return VStack(alignment: .leading, spacing: 6) {
            Text("\(i + 1). \(text)")
                .ltype(.body)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
            if let word { QaTag(word.word, tone: word.tone) }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, LSpace.s)
        .accessibilityElement(children: .combine)
    }

    /// Evidence pictures in criterion order, then any other frame of the scenario.
    private func evidenceFrames(_ sc: QaScenarioDto) -> [String] {
        var seen = Set<String>()
        let ordered = sc.evidence.compactMap(\.frameId) + sc.frames.map(\.id)
        return ordered.filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    private func caption(_ fid: String, _ sc: QaScenarioDto) -> String? {
        guard let ev = sc.evidence.first(where: { $0.frameId == fid }), let i = ev.criterionIndex else { return nil }
        return "Criterion \(i + 1) · \(QaUx.evidence(ev.status).word)"
    }
}

/// Tags that wrap onto more lines at large text.
struct QaTagWrap: View {
    let tags: [(String, QaUx.Tone)]

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 6) { items }
            VStack(alignment: .leading, spacing: 4) { items }
        }
    }

    @ViewBuilder private var items: some View {
        ForEach(Array(tags.enumerated()), id: \.offset) { _, t in QaTag(t.0, tone: t.1) }
    }
}

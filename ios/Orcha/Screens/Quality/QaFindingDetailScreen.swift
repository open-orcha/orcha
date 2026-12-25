import SwiftUI

/// Finding detail (board `finding`): severity, status, platform, title, screenshots, Expected /
/// Actual, steps to reproduce, the run it was found in. Read only: File as task, Dismiss and
/// More come with the actions task. Reads the run's `/run` answer, whose findings list is the
/// numbering a web `finding=<n>` link uses.
struct QaFindingDetailScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let sid: String
    var index: Int?
    var findingId: String?
    @State private var viewer: QaViewerItem?

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var qa: QaModel { model.qa }
    private var run: QaResource<QaSessionRunDto> { qa.state(cid).sessionRuns[sid] ?? QaResource() }

    private var position: Int? {
        guard let all = run.value?.findings else { return nil }
        if let findingId, let i = all.firstIndex(where: { $0.id == findingId }) { return i }
        if let index, index >= 1, index <= all.count { return index - 1 }
        return nil
    }

    private var finding: QaFindingDto? { position.flatMap { run.value?.findings[$0] } }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                if run.isOffline, finding != nil {
                    QaOfflineBanner(text: QaUx.offlineBanner("finding")) { Task { await load() } }
                    QaStaleLine(loadedAt: run.loadedAt, offline: true)
                }
                if let finding, let doc = run.shownValue {
                    content(finding, doc)
                } else if run.shownValue != nil {
                    // The run loaded but has no such finding.
                    QaLandingState(error: .notFound, checksQuality: false) { Task { await load() } }
                } else {
                    QaLandingState(error: run.error, itemName: "This finding", errorTitle: "Couldn't load this finding") { Task { await load() } }
                }
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .background(p.bg)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .qaLoad(id: sid) { await load() }
        .fullScreenCover(item: $viewer) { item in
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                QaScreenshotViewer(frames: item.frames, start: item.start, base: base)
            }
        }
    }

    private var title: String {
        guard let position, let n = run.value?.findings.count else { return "Finding" }
        return "Finding \(position + 1) of \(n)"
    }

    private func load() async {
        await qa.loadSessionRun(base: base, cid: cid, sid: sid)
    }

    @ViewBuilder
    private func content(_ f: QaFindingDto, _ doc: QaSessionRunDto) -> some View {
        let sev = QaUx.severity(f.severity)
        VStack(alignment: .leading, spacing: 6) {
            QaTagWrap(tags: [(sev.word, sev.tone), (QaUx.findingStatus(f.status).word, QaUx.findingStatus(f.status).tone),
                             (QaUx.platformWord(f.platform ?? doc.session.platform), .muted)])
            Text(f.title)
                .ltype(.title)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            Text([QaUx.sessionTitle(doc.session), MobileUx.agoLabel(f.createdAt).map { "found \($0)" }]
                .compactMap { $0 }.joined(separator: " · "))
                .ltype(.meta)
                .foregroundStyle(p.text2)
        }

        LSection("Screenshots", count: f.frameIds.isEmpty ? nil : f.frameIds.count) {
            QaThumbnailStrip(frameIds: f.frameIds, base: base, emptyText: "No screenshot for this finding") { i in
                viewer = QaViewerItem(frames: f.frameIds.map { QaViewerFrame(id: $0, caption: caption(for: $0, doc)) }, start: i)
            }
        }

        LCard {
            VStack(alignment: .leading, spacing: 6) {
                Text("Expected").ltype(.meta).foregroundStyle(p.text2)
                recorded(f.expected)
                Text("Actual").ltype(.meta).foregroundStyle(p.text2).padding(.top, 4)
                recorded(f.actual)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }

        let steps = QaUx.reproSteps(f, steps: doc.steps)
        if !steps.isEmpty {
            LSection("Steps to reproduce") {
                LCard {
                    VStack(alignment: .leading, spacing: 4) {
                        ForEach(Array(steps.enumerated()), id: \.offset) { i, line in
                            Text("\(i + 1). \(line)")
                                .ltype(.body)
                                .foregroundStyle(p.text)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }

        LSection("Found in") {
            LCard(padding: 0) {
                NavigationLink(value: WorkspaceRoute.qa(.run(sid: sid, part: nil, sub: nil))) {
                    QaListRow(
                        glyph: QaUx.sessionStatus(doc.session.status).glyph,
                        title: QaUx.sessionTitle(doc.session),
                        lines: [[QaUx.sessionKindWord(doc.session.kind), QaUx.platformWord(doc.session.platform),
                                 QaUx.sessionStatus(doc.session.status).word].joined(separator: " · ")]
                    )
                }
                .buttonStyle(.lRow)
            }
        }
    }

    @ViewBuilder
    private func recorded(_ text: String?) -> some View {
        if let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            Text(text).ltype(.body).foregroundStyle(p.text).fixedSize(horizontal: false, vertical: true)
        } else {
            Text("Not recorded").ltype(.body).foregroundStyle(p.muted)
        }
    }

    /// "Step 4 · Tap Pair": the step that took the picture, when the run names it.
    private func caption(for fid: String, _ doc: QaSessionRunDto) -> String? {
        guard let step = doc.steps.first(where: { $0.frameId == fid }) else { return nil }
        let line = QaUx.stepLine(step)
        return "Step \(step.seq) · \(line)"
    }
}

// MARK: thumbnails

/// One scrolling row of 88 × 168 pt screenshot tiles. Each tile loads on its own; a failed
/// one is a "Couldn't load picture · Try again" tile and the rest still show (S4 AC3).
struct QaThumbnailStrip: View {
    @Environment(\.palette) private var p
    let frameIds: [String]
    let base: String
    var emptyText = "No screenshot"
    /// What VoiceOver says after "Screenshot 1 of 6"; empty when the pictures have no captions.
    var captions: [String] = []
    let onOpen: (Int) -> Void

    static func label(_ i: Int, of count: Int, caption: String?) -> String {
        "Screenshot \(i + 1) of \(count)" + (caption.flatMap { $0.isEmpty ? nil : ". \($0)" } ?? "")
    }

    var body: some View {
        if frameIds.isEmpty {
            Text(emptyText)
                .ltype(.meta)
                .foregroundStyle(p.muted)
                .frame(width: 168, height: 88)
                .background(p.surface2, in: RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous))
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: LSpace.s) {
                    ForEach(Array(frameIds.enumerated()), id: \.element) { i, fid in
                        QaThumbnailTile(fid: fid, base: base, label: Self.label(i, of: frameIds.count, caption: i < captions.count ? captions[i] : nil)) { onOpen(i) }
                    }
                }
            }
        }
    }
}

private struct QaThumbnailTile: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let fid: String
    let base: String
    let label: String
    let onOpen: () -> Void
    @State private var image: UIImage?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        Group {
            if let image {
                Button(action: onOpen) {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                        .frame(width: 88, height: 168)
                        .clipShape(shape)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(label)
                .accessibilityHint("Opens the picture full screen")
            } else if failed {
                Button { failed = false; attempt += 1 } label: {
                    VStack(spacing: 6) {
                        Text("Couldn't load picture").ltype(.micro).foregroundStyle(p.text2).multilineTextAlignment(.center)
                        Text("Try again").ltype(.meta).fontWeight(.semibold).foregroundStyle(p.accent)
                    }
                    .padding(6)
                    .frame(width: 88, height: 168)
                    .background(p.surface2, in: shape)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(label), couldn't load picture")
                .accessibilityHint("Try again")
            } else {
                ProgressView()
                    .frame(width: 88, height: 168)
                    .background(p.surface2, in: shape)
                    .accessibilityLabel("\(label), loading")
            }
        }
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
        .qaPictureLoad(attempt: attempt) {
            guard image == nil, !failed else { return }
            if let hit = model.qa.frames.cachedThumb(fid) { image = hit; return }
            do {
                image = try await model.qa.frames.thumbnail(api: model.api, base: base, fid: fid)
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}

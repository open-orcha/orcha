import SwiftUI
import UIKit

/// "Live changes" — what an agent's running run is changing on disk (web
/// `LiveChangesPanel` parity). Polls `…/changes?since=` every few seconds while the
/// screen is up; an unchanged poll is a tiny `{unchanged:true}`. A finished run reads once.
struct AgentLiveChangesSection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let agentId: String
    let runId: String
    var live = true

    @State private var payload: RunChangesDto?
    @State private var failed = false

    private static let pollInterval: Duration = .seconds(3)

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionH(title: live ? "Live changes" : "Changes", count: countLabel)
            content
        }
        .task(id: runId) { await poll() }
    }

    private var countLabel: String? {
        guard let payload, payload.available else { return nil }
        let s = payload.summary
        return "\(s.files) \(s.files == 1 ? "file" : "files") · +\(s.additions) −\(s.deletions)"
    }

    @ViewBuilder
    private var content: some View {
        if let payload {
            if !payload.available {
                OrchaCard {
                    Text(AgentChangesUx.unavailableCopy(payload.reason, detail: payload.detail))
                        .ltype(.meta).foregroundStyle(p.muted)
                }
            } else if payload.files.isEmpty {
                OrchaCard {
                    Text(live ? "No file changes yet — they appear here as the agent edits." : "This run changed no files.")
                        .ltype(.meta).foregroundStyle(p.muted)
                }
            } else {
                LCard(padding: 0) {
                    VStack(spacing: 0) {
                        ForEach(payload.files) { file in
                            if file.id != payload.files.first?.id { LDivider(inset: LSpace.m) }
                            NavigationLink {
                                RunChangeDiffScreen(
                                    agentId: agentId, runId: runId, file: file,
                                    version: payload.version, live: live && payload.running
                                )
                            } label: {
                                RunChangedFileRow(file: file)
                            }
                            .buttonStyle(.lRow)
                        }
                    }
                }
                if payload.truncated {
                    Text("Showing the first \(payload.files.count) files.").ltype(.micro).foregroundStyle(p.faint)
                }
            }
        } else if failed {
            OrchaCard { Text("Couldn't read this run's changes.").ltype(.meta).foregroundStyle(p.muted) }
        } else {
            OrchaCard {
                ProgressView().controlSize(.small).frame(maxWidth: .infinity)
                    .accessibilityLabel("Loading changes")
            }
        }
    }

    private func poll() async {
        payload = nil
        failed = false
        while !Task.isCancelled {
            await tick()
            // A finished run's captured diff never changes: one read.
            guard live, payload?.running ?? true else { return }
            try? await Task.sleep(for: Self.pollInterval)
        }
    }

    private func tick() async {
        guard let base = model.selectedContainer?.baseUrl else { return }
        do {
            let next = try await model.api.runChanges(base, agentId, runId, since: payload?.version)
            if next.unchanged {
                if var held = payload { held.running = next.running; payload = held }
            } else {
                payload = next
            }
            failed = false
        } catch is CancellationError {
        } catch {
            if payload == nil { failed = true }
        }
    }
}

/// One changed file: type glyph, name over its folder, status word, +/− counts.
private struct RunChangedFileRow: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let file: RunChangedFile

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                // At accessibility text sizes the counts go under the name, and the name and
                // its line may wrap, so neither is cut to a few letters (iPhone only; Android
                // keeps one row of one line each).
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    names(lines: 3)
                    counts
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, LSpace.s)
            } else {
                HStack(spacing: LSpace.s) {
                    Image(systemName: AgentChangesUx.isImage(file.path) ? "photo" : "doc.text")
                        .font(.system(size: 12))
                        // One width for both glyphs ("photo" is wider than "doc.text"), so the
                        // file names line up as on Android.
                        .frame(width: 16)
                        .foregroundStyle(p.muted)
                        .accessibilityHidden(true)
                    names(lines: 1)
                    Spacer(minLength: LSpace.s)
                    counts
                }
            }
        }
        .padding(.horizontal, LSpace.m)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("Opens the diff")
    }

    private func names(lines: Int) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(AgentChangesUx.fileName(file.path))
                .ltype(.mono).foregroundStyle(p.text).lineLimit(lines).truncationMode(.middle)
            // Android draws this line LType.Meta + muted (RunLiveChanges.kt:198); faint was
            // under 4.5:1 in the Swiss and Minimal skins, and the line now carries the old path.
            Text(AgentChangesUx.fileLine(file))
                .ltype(.meta).foregroundStyle(p.muted).lineLimit(lines)
        }
    }

    @ViewBuilder private var counts: some View {
        if let a = file.additions, let d = file.deletions {
            DiffCounts(adds: a, dels: d, compact: true)
        } else if let word = AgentChangesUx.countsWord(file) {
            Text(word).ltype(.micro).foregroundStyle(p.faint)
        }
    }
}

/// One changed file's diff (`…/changes/diff?path=`) in the shared `DiffViewer`. Image
/// files render as before/after previews from `…/changes/raw` instead of "binary".
/// While the run is live the page follows it, as on Android: each time the agent changes
/// the files again (a new changes version), the diff and the images load again.
struct RunChangeDiffScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let agentId: String
    let runId: String
    let file: RunChangedFile
    /// The changes version the file list showed when this file was opened.
    let version: String?
    /// The run is still running: keep checking for new changes.
    let live: Bool

    @State private var diff: RunDiffDto?
    @State private var error: String?
    /// The changes version of the diff and images on screen; a new one reloads the images.
    @State private var shownVersion: String?

    private static let pollInterval: Duration = .seconds(3)

    init(agentId: String, runId: String, file: RunChangedFile, version: String? = nil, live: Bool = false) {
        self.agentId = agentId
        self.runId = runId
        self.file = file
        self.version = version
        self.live = live
        _shownVersion = State(initialValue: version)
    }

    private var isImage: Bool { AgentChangesUx.isImage(file.path) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                Text(file.path).ltype(.mono).foregroundStyle(p.text2).textSelection(.enabled)
                if isImage {
                    imagePreviews
                } else if let diff {
                    if !diff.available {
                        Banner(kind: .info, text: AgentChangesUx.unavailableCopy(diff.reason, detail: diff.detail))
                    } else if diff.binary {
                        OrchaCard { Text("Binary file — no textual diff.").ltype(.meta).foregroundStyle(p.muted) }
                    } else {
                        DiffViewer(diff: diff.diff ?? "")
                        if diff.truncated {
                            Text("This diff was truncated.").ltype(.micro).foregroundStyle(p.faint)
                        }
                    }
                } else if let error {
                    Banner(kind: .danger, text: error)
                } else {
                    ProgressView().frame(maxWidth: .infinity, minHeight: 120)
                        .accessibilityLabel("Loading diff")
                }
            }
            .padding(LSpace.l)
        }
        .background(p.bg)
        .navigationTitle(AgentChangesUx.fileName(file.path))
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task(id: file.path) { await follow() }
    }

    @ViewBuilder
    private var imagePreviews: some View {
        let status = AgentChangesUx.statusLabel(file.status)
        if status != "Added" {
            RunChangeImage(agentId: agentId, runId: runId, path: file.path, side: "old", caption: "Before", version: shownVersion)
        }
        if status != "Deleted" {
            RunChangeImage(
                agentId: agentId, runId: runId, path: file.path, side: "new",
                caption: status == "Added" ? "Added" : "After", version: shownVersion
            )
        }
    }

    /// First read, then (live run only) follow the run until it ends or the page closes.
    private func follow() async {
        if !isImage { await load() }
        guard live else { return }
        await RunChangesFollower.follow(from: version, interval: Self.pollInterval) { since in
            guard let base = model.selectedContainer?.baseUrl else { throw URLError(.badURL) }
            return try await model.api.runChanges(base, agentId, runId, since: since)
        } reload: { next in
            // The diff on screen stays until the new one is read (no "loading" flash).
            if !isImage, !(await load()) { return false }
            shownVersion = next
            return true
        }
    }

    @discardableResult
    private func load() async -> Bool {
        guard let base = model.selectedContainer?.baseUrl else { return false }
        do {
            diff = try await model.api.runChangeDiff(base, agentId, runId, path: file.path)
            error = nil
            return true
        } catch {
            // Leaving the page cancels the read: that is not an error to show.
            if !Task.isCancelled { self.error = model.friendly(error) }
            return false
        }
    }
}

/// One side of an image change, fetched as raw bytes.
private struct RunChangeImage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let agentId: String
    let runId: String
    let path: String
    let side: String
    let caption: String
    /// The changes version to show; a new one reads the image again.
    var version: String?

    @State private var image: UIImage?
    @State private var missing = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(caption).ltype(.meta).fontWeight(.medium).foregroundStyle(p.text2)
            LCard {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFit()
                        .frame(maxWidth: .infinity, maxHeight: 360)
                        .accessibilityLabel("\(caption): \(AgentChangesUx.fileName(path))")
                } else if missing {
                    Text("No preview available.").ltype(.meta).foregroundStyle(p.muted)
                } else {
                    ProgressView().frame(maxWidth: .infinity, minHeight: 80)
                        .accessibilityLabel("Loading image")
                }
            }
        }
        .task(id: version) {
            // The image on screen stays until the new one is read.
            guard let base = model.selectedContainer?.baseUrl else { return }
            do {
                let data = try await model.api.runChangeRaw(base, agentId, runId, path: path, side: side)
                if let img = UIImage(data: data) {
                    image = img
                    missing = false
                } else {
                    image = nil
                    missing = true
                }
            } catch {
                // A newer version (or leaving the page) cancelled this read: keep what is shown.
                guard !Task.isCancelled else { return }
                image = nil
                missing = true
            }
        }
    }
}

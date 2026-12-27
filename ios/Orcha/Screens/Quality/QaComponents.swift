import SwiftUI

// Shared parts of the Quality screens, built from the app's Linear components and
// palette tokens only (README 6.1; no new colours).

/// A Quality tag: the reused `LTag` (secondary text on surface 2) with the tone's colour dot.
struct QaTag: View {
    @Environment(\.palette) private var p
    let text: String
    let tone: QaUx.Tone

    init(_ text: String, tone: QaUx.Tone = .muted) {
        self.text = text
        self.tone = tone
    }

    var body: some View {
        LTag(text, tint: tone.tintName.map { p.tint($0).color })
    }
}

extension QaTag {
    init(_ status: QaUx.Status) { self.init(status.word, tone: status.tone) }
}

/// One Quality list row: status glyph, title, one or two meta lines, a trailing status tag
/// and a chevron. One VoiceOver element. At accessibility text sizes the tag moves under
/// the title so titles break only between words (README 5.1).
struct QaListRow: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    var glyph: String?
    let title: String
    var lines: [String] = []
    /// Tags drawn at the start of the first meta line (severity, QA, platform…).
    var leadTags: [(String, QaUx.Tone)] = []
    var tag: QaUx.Status?
    var chevron = true
    var accessibilityText: String?

    var body: some View {
        HStack(alignment: .top, spacing: LSpace.m) {
            if let glyph {
                LStatusGlyph(status: glyph, size: 15)
                    .padding(.top, 2)
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .ltype(.bodyEmph)
                    .foregroundStyle(p.text)
                    .fixedSize(horizontal: false, vertical: true)
                if typeSize.isAccessibilitySize, let tag { QaTag(tag) }
                if !leadTags.isEmpty {
                    FlowTags(tags: leadTags, trailing: lines.first.map(QaUx.keepTogether))
                }
                ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                    if !(index == 0 && !leadTags.isEmpty) {
                        Text(QaUx.keepTogether(line))
                            .ltype(.meta)
                            .foregroundStyle(p.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !typeSize.isAccessibilitySize, let tag { QaTag(tag) }
            if chevron {
                Image(systemName: "chevron.right")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(p.muted)
                    .padding(.top, 4)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, LSpace.s + 2)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityText ?? defaultAccessibility)
    }

    private var defaultAccessibility: String {
        ([title] + leadTags.map(\.0) + lines + [tag?.word].compactMap { $0 }).joined(separator: ", ")
    }
}

/// Tags then text on one wrapping line (the `QA` tag + "Check scenarios on iOS asks for 60 minutes").
private struct FlowTags: View {
    @Environment(\.palette) private var p
    let tags: [(String, QaUx.Tone)]
    let trailing: String?

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 6) { content }
            VStack(alignment: .leading, spacing: 4) { content }
        }
    }

    @ViewBuilder private var content: some View {
        ForEach(Array(tags.enumerated()), id: \.offset) { _, t in QaTag(t.0, tone: t.1) }
        if let trailing {
            Text(trailing)
                .ltype(.meta)
                .foregroundStyle(p.muted)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// A list card: rows on the surface with hairlines between them.
struct QaListCard<Item: Identifiable, Row: View>: View {
    @Environment(\.palette) private var p
    let items: [Item]
    @ViewBuilder let row: (Item) -> Row

    var body: some View {
        LCard(padding: 0) {
            VStack(spacing: 0) {
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    if index > 0 { LDivider() }
                    row(item)
                }
            }
        }
    }
}

/// A filter chip that opens a menu: "Platform: All ▾". 44 pt tall.
struct QaFilterMenu: View {
    @Environment(\.palette) private var p
    let label: String
    let options: [(value: String?, title: String)]
    let selection: String?
    let onSelect: (String?) -> Void

    var body: some View {
        let current = options.first { $0.value == selection }?.title ?? "All"
        Menu {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                Button {
                    onSelect(option.value)
                } label: {
                    if option.value == selection {
                        Label(option.title, systemImage: "checkmark")
                    } else {
                        Text(option.title)
                    }
                }
            }
        } label: {
            HStack(spacing: 4) {
                Text("\(label): \(current)")
                    .ltype(.meta)
                    .fontWeight(.medium)
                    .foregroundStyle(selection == nil ? p.text2 : p.text)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(.system(size: 9, weight: .bold))
                    .foregroundStyle(p.muted)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(selection == nil ? Color.clear : p.lSelected, in: Capsule())
            .overlay(Capsule().strokeBorder(selection == nil ? p.border : p.border2, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel("\(label) filter")
        .accessibilityValue(current)
    }
}

/// The scrolling row of filter chips under the pill row.
struct QaChipRow<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) { content }
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
    }
}

/// Warn banner while the laptop can't be reached, with Try again (44 pt). Rows under it keep
/// full contrast (no dimming: dimmed text fails 4.5:1).
struct QaOfflineBanner: View {
    @Environment(\.palette) private var p
    let text: String
    let onRetry: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .center, spacing: 10) {
                icon
                words
                retry
            }
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 10) { icon; words }
                retry
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .background(p.warnSoft, in: shape)
        .overlay(shape.strokeBorder(p.warnLine, lineWidth: 1))
    }

    private var icon: some View {
        Image(systemName: "exclamationmark.triangle.fill")
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(p.warn)
            .accessibilityHidden(true)
    }

    private var words: some View {
        Text(text)
            .font(p.uiFont(13, .medium))
            .foregroundStyle(p.text)
            .frame(maxWidth: .infinity, alignment: .leading)
            .fixedSize(horizontal: false, vertical: true)
    }

    private var retry: some View {
        Button("Try again", action: onRetry)
            .buttonStyle(.plain)
            .font(p.uiFont(13, .semibold))
            .foregroundStyle(p.accent)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
    }
}

/// "Updated 12 min ago · may be out of date" (muted token: faint fails 4.5:1 on light).
struct QaStaleLine: View {
    @Environment(\.palette) private var p
    let loadedAt: Date?
    let offline: Bool

    var body: some View {
        TimelineView(.periodic(from: .now, by: 30)) { context in
            if let line = QaUx.updatedLine(loadedAt, offline: offline, now: context.date) {
                Text(line)
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
            }
        }
    }
}

/// Skeleton rows in a list's own layout.
struct QaSkeletonList: View {
    var rows = 4
    var height: CGFloat = 64

    var body: some View {
        VStack(spacing: LSpace.s) {
            ForEach(0..<rows, id: \.self) { _ in SkeletonBlock(height: height) }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading")
    }
}

/// Empty / error state inside a Quality section: title, one line, optional button.
struct QaEmptyState: View {
    let title: String
    let message: String
    var actionTitle: String?
    var action: (() -> Void)?

    var body: some View {
        LEmptyState(icon: "checklist", title: title, message: message, actionTitle: actionTitle, action: action)
            .frame(maxWidth: .infinity)
            .padding(.vertical, LSpace.xl)
    }
}

/// What a Quality item screen shows when it has nothing loaded to show: the link landings
/// (alerts board) and the screen's own error. `itemName` names the item when known.
struct QaLandingState: View {
    @Environment(AppModel.self) private var model
    let error: QaLoadError?
    var itemName: String?
    var errorTitle = "Couldn't load this run"
    /// Quality itself answers 404 (an older Orcha): "Update Orcha on your laptop".
    var qualityMissing = false
    /// On an item 404, ask the readiness route whether Quality itself is missing (an older
    /// laptop) before saying the item was removed (README section 4). Off for a link to a
    /// project this phone has not paired.
    var checksQuality = true
    let onRetry: () -> Void
    /// Nil until the readiness answer for this 404 is back.
    @State private var readinessMissing: Bool?

    /// What a 404 lands on: the update ask, the readiness check still out, or the removed item.
    enum NotFoundLanding: Equatable { case updateOrcha, checking, removed }

    static func notFoundLanding(qualityMissing: Bool, checksQuality: Bool, readinessMissing: Bool?) -> NotFoundLanding {
        if qualityMissing || readinessMissing == true { return .updateOrcha }
        if checksQuality, readinessMissing == nil { return .checking }
        return .removed
    }

    var body: some View {
        Group {
            switch error {
            case nil:
                opening
            case .notFound?:
                switch Self.notFoundLanding(qualityMissing: qualityMissing, checksQuality: checksQuality,
                                            readinessMissing: readinessMissing) {
                case .updateOrcha:
                    QaEmptyState(title: "Update Embodent on your laptop",
                                 message: "This Embodent has no Quality for phones yet. Update it, then try again.")
                case .checking:
                    opening.task { await checkReadiness() }
                case .removed:
                    QaEmptyState(title: "This item is no longer available", message: "It was removed from this project.",
                                 actionTitle: "Open Quality") { openQuality() }
                }
            case .offline?:
                QaEmptyState(title: "Can't reach this Embodent",
                             message: QaUx.offlineItemMessage(itemName),
                             actionTitle: "Try again", action: onRetry)
            case .signIn?:
                QaEmptyState(title: "Sign in again to open this",
                             message: "Your sign-in for \(model.selectedContainer?.displayName ?? "this project") ended.",
                             actionTitle: "Sign in") { signIn() }
            case .incomplete?, .failed?:
                QaEmptyState(title: errorTitle, message: QaUx.loadErrorHelp, actionTitle: "Try again", action: onRetry)
            }
        }
    }

    private var opening: some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            HStack(spacing: 6) {
                ProgressView().controlSize(.small)
                Text("Opening").ltype(.meta)
            }
            QaSkeletonList(rows: 3)
        }
    }

    /// Readiness answers 404 only when Quality itself is missing; any other failure keeps the
    /// item's own 404 ("no longer available").
    private func checkReadiness() async {
        guard let c = model.selectedContainer else { readinessMissing = false; return }
        do {
            _ = try await model.api.qaReadiness(c.baseUrl, c.id)
            readinessMissing = false
        } catch {
            if !Task.isCancelled { readinessMissing = QaLoadError.classify(error) == .notFound }
        }
    }

    /// The app's own sign-in (GitHub, device token) for this project's address; the screen
    /// reloads after it with Try again.
    private func signIn() {
        // A project paired with a one-time code has no GitHub sign-in: "Pair this phone again" covers the screen.
        guard model.selectedContainer?.isPaired != true else { return }
        model.connectDraft = model.selectedContainer?.baseUrl
        Task {
            if await model.signInWithGitHub() { onRetry() }
        }
    }

    private func openQuality() {
        model.homePath = [.qa(.quality(nil))]
    }
}

extension View {
    /// The 8-second loop that runs only while `active` and the view is on screen; timers stop
    /// in the background (the scene's tasks are cancelled with the view).
    func qaPoll(active: Bool, id: some Equatable, _ tick: @escaping () async -> Void) -> some View {
        task(id: QaPollKey(active: active, id: AnyHashable(String(describing: id)))) {
            guard active else { return }
            while !Task.isCancelled {
                try? await Task.sleep(for: QaModel.pollInterval)
                if Task.isCancelled { return }
                await tick()
            }
        }
    }
}

extension View {
    /// Loads when the screen opens or `id` changes, and again when the person returns to the
    /// app with this screen in front (the same rule as on Android). A screen under another one
    /// or in another tab stays quiet: it loads when it comes back on screen.
    func qaLoad(id: some Hashable, _ load: @escaping () async -> Void) -> some View {
        modifier(QaLoad(id: AnyHashable(id), load: load))
    }
}

struct QaLoad: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @State private var onScreen = false
    @State private var returns = 0
    let id: AnyHashable
    let load: () async -> Void

    private struct Key: Equatable { let id: AnyHashable; let returns: Int }

    nonisolated static func isReturn(from old: ScenePhase, to new: ScenePhase, onScreen: Bool) -> Bool {
        onScreen && new == .active && old != .active
    }

    func body(content: Content) -> some View {
        content
            .onAppear { onScreen = true }
            .onDisappear { onScreen = false }
            .onChange(of: scenePhase) { old, new in
                if Self.isReturn(from: old, to: new, onScreen: onScreen) { returns += 1 }
            }
            .task(id: Key(id: id, returns: returns)) { await load() }
    }
}

extension View {
    /// Loads a picture only while the app is in front (README 4: Quality loads only while it
    /// is on screen). Leaving the app cancels the download; coming back starts it again, so a
    /// download iOS cut in the background is never a false "Couldn't load picture".
    func qaPictureLoad(attempt: Int, _ load: @escaping () async -> Void) -> some View {
        modifier(QaPictureLoad(attempt: attempt, load: load))
    }
}

struct QaPictureLoad: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    let attempt: Int
    let load: () async -> Void

    struct Key: Equatable { let attempt: Int; let front: Bool }

    /// The app switcher and Control Center (`.inactive`) keep a download; the background stops it.
    nonisolated static func inFront(_ phase: ScenePhase) -> Bool { phase != .background }

    func body(content: Content) -> some View {
        let front = Self.inFront(scenePhase)
        content.task(id: Key(attempt: attempt, front: front)) {
            if front { await load() }
        }
    }
}

private struct QaPollKey: Equatable {
    let active: Bool
    let id: AnyHashable
}

/// A link to a project this phone has not paired (route `.unavailable`): the removed-item
/// landing, with Open Quality for the project that stays open.
struct QaUnavailableScreen: View {
    @Environment(\.palette) private var p

    var body: some View {
        ScrollView {
            QaLandingState(error: .notFound, checksQuality: false) {}
                .padding(.horizontal, LSpace.l)
                .padding(.vertical, LSpace.m)
        }
        .background(p.bg)
        .navigationTitle("Quality")
        .navigationBarTitleDisplayMode(.inline)
    }
}

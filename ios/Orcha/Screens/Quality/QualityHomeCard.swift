import SwiftUI

/// Home: the Quality card (board `home`). Sits after the Workspace brief, directly above
/// Needs you. Loads only while Home is on screen (README R4), never in the main poll.
/// Hidden when this laptop's Orcha has no Quality (readiness answers 404, R5).
struct QualityHomeCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.scenePhase) private var scenePhase

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var home: QaResource<QaHomeData> { model.qa.state(cid).home }

    var body: some View {
        Group {
            if home.error == .notFound && home.value == nil {
                EmptyView()
            } else if let data = home.value {
                VStack(alignment: .leading, spacing: LSpace.s) {
                    if home.isOffline {
                        QaOfflineBanner(text: QaUx.homeOfflineBanner) { reload() }
                    }
                    if data.available { counts(data) } else { notSetUp }
                }
            } else if let error = home.error, error != .notFound {
                errorCard
            } else {
                loadingCard
            }
        }
        .task(id: cid) { await model.qa.loadHome(base: base, cid: cid) }
        // Coming back to the app with Home on screen reloads the card (agreed with Android).
        // The tab view keeps Home alive under another tab or a pushed screen: no Quality
        // call then (README load rule).
        .onChange(of: scenePhase) { old, new in
            guard new == .active, old != .active,
                  Self.isOnScreen(tab: model.selectedTab, homePathIsEmpty: model.homePath.isEmpty) else { return }
            reload()
        }
    }

    /// The card is on screen only with the Home tab selected and nothing pushed over Home.
    nonisolated static func isOnScreen(tab: WorkspaceTab, homePathIsEmpty: Bool) -> Bool {
        tab == .home && homePathIsEmpty
    }

    private func reload() { Task { await model.qa.loadHome(base: base, cid: cid) } }

    // MARK: states

    private var loadingCard: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                header(glyph: "draft", title: "Quality", chevron: false)
                SkeletonBlock(height: 14)
                SkeletonBlock(height: 14).padding(.trailing, 60)
                SkeletonBlock(height: 14).padding(.trailing, 110)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Quality, loading")
    }

    private var errorCard: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                header(glyph: "failed", title: "Quality", chevron: false)
                ViewThatFits(in: .horizontal) {
                    HStack { errorText; Spacer(); tryAgain }
                    VStack(alignment: .leading, spacing: 4) { errorText; tryAgain }
                }
            }
        }
    }

    private var errorText: some View {
        Text("Couldn't load Quality.").ltype(.body).foregroundStyle(p.text2)
    }

    private var tryAgain: some View {
        LButton("Try again", size: .small) { reload() }
            .frame(minHeight: 44)
    }

    /// S1 AC3: readiness says not available — no counts, no button.
    private var notSetUp: some View {
        LCard {
            VStack(alignment: .leading, spacing: 6) {
                header(glyph: "draft", title: "Set up Quality on the web", chevron: false)
                Text("Quality needs tools on your laptop. Open Orcha on your computer to set it up.")
                    .ltype(.meta)
                    .foregroundStyle(p.text2)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: content

    @ViewBuilder
    private func counts(_ d: QaHomeData) -> some View {
        LCard(padding: 0) {
            VStack(alignment: .leading, spacing: 0) {
                NavigationLink(value: WorkspaceRoute.qa(.quality(nil))) {
                    header(glyph: "completed", title: "Quality", chevron: true)
                        .padding(.horizontal, LSpace.m)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.lRow)
                .accessibilityLabel("Quality")
                .accessibilityHint("Opens Quality")
                LDivider()
                if d.isQuiet {
                    NavigationLink(value: WorkspaceRoute.qa(.quality(nil))) {
                        countRow("All clear. No runs going and nothing to review.", nil, dot: nil)
                    }
                    .buttonStyle(.lRow)
                } else {
                    NavigationLink(value: waitingRoute(d)) {
                        countRow("Waiting on you", d.waitingCount, dot: p.warn)
                    }
                    .buttonStyle(.lRow)
                    LDivider(inset: LSpace.m)
                    NavigationLink(value: WorkspaceRoute.qa(.quality(.runsGoing))) {
                        countRow("Runs going", d.runningCount, dot: p.info)
                    }
                    .buttonStyle(.lRow)
                    LDivider(inset: LSpace.m)
                    NavigationLink(value: WorkspaceRoute.qa(.quality(.draftsToReview))) {
                        countRow("Drafts to review", d.draftCount, dot: nil)
                    }
                    .buttonStyle(.lRow)
                    LDivider(inset: LSpace.m)
                    NavigationLink(value: WorkspaceRoute.qa(.quality(.openFindings))) {
                        countRow("Open findings", d.openFindingCount, dot: nil)
                    }
                    .buttonStyle(.lRow)
                }
                QaStaleLine(loadedAt: home.loadedAt, offline: home.isOffline)
                    .padding(.horizontal, LSpace.m)
                    .padding(.vertical, LSpace.s)
            }
        }
    }

    /// Waiting on you opens the one waiting item, else the section of the oldest one (a time
    /// limit → Requests with Open set; only drafts → Drafts). README section 7.
    private func waitingRoute(_ d: QaHomeData) -> WorkspaceRoute {
        if d.waitingCount == 1, let only = d.waitingRequests.first { return .qa(.request(rid: only.id)) }
        if !d.waitingRequests.isEmpty { return .qa(.quality(.openRequests)) }
        if d.draftCount > 0 { return .qa(.quality(.draftsToReview)) }
        return .qa(.quality(nil))
    }

    private func header(glyph: String, title: String, chevron: Bool) -> some View {
        HStack(spacing: LSpace.s) {
            LStatusGlyph(status: glyph, size: 15).accessibilityHidden(true)
            Text(title)
                .ltype(.headline)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if chevron {
                Image(systemName: "chevron.right")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(p.muted)
                    .accessibilityHidden(true)
            }
        }
        .accessibilityAddTraits(.isHeader)
    }

    /// One count row: a 44 pt button, one VoiceOver element ("Waiting on you, 3"). At
    /// accessibility sizes the label wraps above its number.
    private func countRow(_ label: String, _ n: Int?, dot: Color?) -> some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(alignment: .center, spacing: LSpace.s))
        return HStack(spacing: LSpace.s) {
            layout {
                HStack(spacing: 6) {
                    if let dot { Circle().fill(dot).frame(width: 7, height: 7).accessibilityHidden(true) }
                    Text(label)
                        .ltype(.body)
                        .foregroundStyle(n == nil ? p.text2 : p.text)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if !typeSize.isAccessibilitySize { Spacer(minLength: 0) }
                if let n {
                    Text("\(n)").ltype(.bodyEmph).monospacedDigit().foregroundStyle(p.text)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "chevron.right")
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(p.muted)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, 6)
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(n.map { "\(label), \($0)" } ?? label)
    }
}

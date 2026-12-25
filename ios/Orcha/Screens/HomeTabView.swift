import SwiftUI

/// Flow 04 H5/H6 — the Home tab, Linear-style: a calm project header (name,
/// objective, agent stack, one-line task tally), then "Needs you", "Active
/// work" and an "Updates" feed as hairline rows under muted captions.
struct HomeTabView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Binding var showCreateTask: Bool
    @Binding var showMetrics: Bool
    @State private var planSheetTask: TaskDto?
    @State private var verifySheetTask: TaskDto?
    @State private var showRepoConnect = false
    @State private var showObjectiveEditor = false
    @State private var showPlanUsage = false

    var body: some View {
        Group {
            // The parts, not `model.snapshot` (lag fix): Home stays alive behind the other tabs
            // and must not redraw or sort again when a refresh changed nothing it shows.
            if let container = model.wsContainer {
                content(container)
            } else if model.loading || model.partsPending {
                skeleton
            } else {
                UnreachableState()
            }
        }
        .background(p.bg)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Create task", systemImage: "square.and.pencil") { showCreateTask = true }
            }
        }
        .sheet(item: $planSheetTask) { task in
            PlanApprovalSheet(task: task)
        }
        .sheet(item: $verifySheetTask) { task in
            VerifyTaskSheet(task: task)
        }
        .sheet(isPresented: $showRepoConnect) {
            ConnectRepoSheet()
        }
        .sheet(isPresented: $showObjectiveEditor) {
            ObjectiveEditorSheet(current: model.wsContainer?.description ?? "")
        }
        .sheet(isPresented: $showPlanUsage) {
            PlanUsageSheet()
        }
        // Plan usage: read now, then every 2 minutes while Home is visible.
        .task(id: pairedBases) {
            while !Task.isCancelled {
                await model.planUsage.refresh(bases: pairedBases)
                try? await Task.sleep(for: PlanUsageUx.pollInterval)
            }
        }
    }

    /// Every paired server, once each — plan usage merges the newest snapshot per provider.
    private var pairedBases: [String] { Array(Set(model.containers.map(\.baseUrl))).sorted() }

    private var skeleton: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                SkeletonBlock(height: 72)
                SkeletonBlock(height: 52)
                SkeletonBlock(height: 52)
                SkeletonBlock(height: 52)
                SkeletonBlock(height: 52)
            }
            .padding(LSpace.l)
        }
    }

    private func content(_ container: ContainerDto) -> some View {
        // One Needs you list (QA rows included) feeds this count and the Home tab badge.
        let needs = model.needsYouItems
        let needsCount = needs.count
        // Filtered and sorted once per change, off the main thread (`WorkspaceParts.build`).
        let active = model.homeActive
        let activity = model.homeActivity
        let digest = model.wsDigest

        return ScrollView {
            // Not lazy: after a scroll, a LazyVStack here can place its last section again and again with the
            // same result, and Home freezes. A section always builds all its rows, so lazy saved little.
            VStack(alignment: .leading, spacing: LSpace.xl) {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    ConnectionBanners()
                    HomeHeader(
                        container: container,
                        agents: model.wsAgents,
                        tally: model.homeTally,
                        canEditObjective: model.access.canManage(Grant.manageAutonomy),
                        onAgents: { model.selectedTab = .agents },
                        onConnectRepo: { showRepoConnect = true },
                        onEditObjective: { showObjectiveEditor = true }
                    )
                    // Plan usage (Claude / Codex limits from the desktop) in place of "This week",
                    // only when the portal-wide "Show plan usage" setting is on (off by default).
                    if model.planUsage.display.show {
                        PlanUsageCard(
                            providers: model.planUsage.shownProviders,
                            loaded: model.planUsage.loaded,
                            onOpen: { showPlanUsage = true }
                        )
                    }
                    if let cu = model.catchUp {
                        CatchUpCard(
                            previous: cu.previous,
                            current: digest,
                            gap: cu.gapLabel,
                            onDismiss: { model.catchUp = nil }
                        )
                    }
                    WorkspaceBriefCard(digest: digest)
                    // Quality: after the Workspace brief, directly above Needs you.
                    QualityHomeCard()
                }

                LSection("Needs you", count: needsCount) {
                    if needsCount == 0 {
                        HomeQuietRow(text: "Nothing needs you right now.")
                    } else {
                        VStack(spacing: 0) {
                            ForEach(Array(needs.enumerated()), id: \.element.id) { index, item in
                                needsRow(item)
                                    .shellRowEntrance(index)
                            }
                        }
                    }
                }

                LSection("Active work", count: active.count) {
                    if active.isEmpty {
                        HomeQuietRow(text: "No tasks in flight.")
                    } else {
                        VStack(spacing: 0) {
                            ForEach(Array(active.enumerated()), id: \.element.id) { index, task in
                                NavigationLink(value: WorkspaceRoute.task(task.id)) {
                                    ActiveTaskRow(task: task)
                                }
                                .buttonStyle(.lRow)
                                .shellRowEntrance(index)
                            }
                        }
                    }
                }

                if !activity.isEmpty {
                    LSection("Updates", count: activity.count) {
                        VStack(spacing: 0) {
                            ForEach(Array(activity.enumerated()), id: \.element.task.id) { index, item in  // one row per task; summary messages often carry no message_id
                                UpdateRow(task: item.task, message: item.message)
                                    // A newer comment on the task starts a fresh row (collapsed, nothing fetched).
                                    .id("\(item.task.id)|\(item.message.createdAt ?? "")")
                                    .shellRowEntrance(index)
                            }
                        }
                    }
                }

                if let error = model.error {
                    Banner(kind: .danger, text: error)
                }
            }
            // A row that is too wide at large text must not widen the page.
            .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .refreshable {
            async let snapshot: Void = model.pullToRefresh()
            async let plan: Void = model.planUsage.refresh(bases: pairedBases)
            async let quality: Void = refreshQuality()
            async let workflows: Void = model.workflows.refreshForHome()
            _ = await (snapshot, plan, quality, workflows)
        }
    }

    private func refreshQuality() async {
        guard let c = model.selectedContainer else { return }
        await model.qa.loadHome(base: c.baseUrl, cid: c.id)
    }

    @ViewBuilder
    private func needsRow(_ item: NeedsYouItem) -> some View {
        switch item {
        case let .qaTimeLimit(r):
            NavigationLink(value: WorkspaceRoute.qa(.request(rid: r.id))) {
                ClockTicking {
                    QaListRow(
                        title: "Approve time limit",
                        lines: [[NeedsYou.timeLimitLine(r), MobileUx.agoLabel(r.createdAt)?.replacingOccurrences(of: " ago", with: "")]
                            .compactMap { $0 }.joined(separator: " · ")],
                        leadTags: [("QA", .violet)],
                        accessibilityText: "Approve time limit, QA, \(NeedsYou.timeLimitLine(r))"
                    )
                }
            }
            .buttonStyle(.lRow)
        case let .qaDrafts(count, platforms):
            NavigationLink(value: WorkspaceRoute.qa(.quality(.draftsToReview))) {
                let title = "Review \(QaUx.count(count, "draft scenario", "draft scenarios"))"
                let line = platforms.map(QaUx.platformWord).joined(separator: " · ")
                QaListRow(title: title, lines: line.isEmpty ? [] : [line], leadTags: [("QA", .violet)],
                          accessibilityText: [title, "QA", line].filter { !$0.isEmpty }.joined(separator: ", "))
            }
            .buttonStyle(.lRow)
        case let .plan(task):
            Button { planSheetTask = task } label: {
                NeedsYouRow(task: task, kind: "Plan", tint: p.warn)
            }
            .buttonStyle(.lRow)
        case let .verify(task):
            // Collab v1: a verify assigned to someone else's review is dimmed + tagged (web
            // renderQueue parity).
            Button { if !model.reviewInWorkflow(task) { verifySheetTask = task } } label: {
                NeedsYouRow(task: task, kind: "Verify", tint: p.ok, reviewTag: MobileUx.reviewTag(for: task, identity: model.identity))
            }
            .buttonStyle(.lRow)
        case let .request(req):
            NavigationLink(value: WorkspaceRoute.request(req.id)) {
                NeedsYouRequestRow(request: req, agents: model.wsAgents)
            }
            .buttonStyle(.lRow)
        case let .decision(workflow, line):
            Button { model.openWorkflows(at: WorkflowPlace(id: workflow.id)) } label: {
                LRow(title: line, subtitle: workflow.title, titleLines: nil, subtitleLines: nil) {
                    LStatusGlyph(status: "blocked")
                } trailing: {
                    LTag("Decide", tint: p.warn)
                }
                .accessibilityElement(children: .combine)
                .accessibilityHint("Opens the workflow")
            }
            .buttonStyle(.lRow)
        }
    }
}

// MARK: - Header

private struct HomeHeader: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let container: ContainerDto
    let agents: [AgentDto]
    /// `WorkspaceParts.homeTally`: counted once per change, off the main thread.
    let tally: String
    let canEditObjective: Bool
    let onAgents: () -> Void
    let onConnectRepo: () -> Void
    let onEditObjective: () -> Void

    private var aiAgents: [AgentDto] {
        MobileUx.orderAgents(agents.filter { $0.kind == "ai" })
    }

    /// The objective; owners / manage_autonomy tap it to edit (web ObjectiveRow).
    @ViewBuilder
    private var objective: some View {
        let text = (container.description ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if canEditObjective && text.isEmpty {
            Button(action: onEditObjective) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("Add an objective…")
                        .ltype(.body)
                        .foregroundStyle(p.muted)
                        .multilineTextAlignment(.leading)
                    Image(systemName: "pencil")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(p.faint)
                        .accessibilityHidden(true)
                }
                .frame(minHeight: 44, alignment: .leading)
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Add an objective")
        } else if !text.isEmpty {
            // GH #378: a long objective opens in place with Show more; the pencil stays its own button.
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                ExpandableText(collapsedLines: 3) {
                    Text(text)
                        .ltype(.body)
                        .foregroundStyle(p.text2)
                }
                if canEditObjective {
                    Button(action: onEditObjective) {
                        Image(systemName: "pencil")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(p.faint)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Edit objective")
                }
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            Text(container.name)
                .ltype(.title)
                .foregroundStyle(p.text)
                .accessibilityAddTraits(.isHeader)
            objective
            Text(tally)
                .ltype(.meta)
                .foregroundStyle(p.muted)
            let big = typeSize.isAccessibilitySize
            let line = big ? AnyLayout(WrapLayout(spacing: LSpace.s)) : AnyLayout(HStackLayout(spacing: LSpace.s))
            line {
                if !aiAgents.isEmpty {
                    // Row 84 (as on Android): one agent opens that agent, more open the Agents tab.
                    if aiAgents.count == 1, let only = aiAgents.first {
                        NavigationLink(value: WorkspaceRoute.agent(only.id)) { AgentStack(agents: aiAgents) }
                            .buttonStyle(.plain)
                            .accessibilityHint("Opens the agent")
                    } else {
                        Button(action: onAgents) { AgentStack(agents: aiAgents) }
                            .buttonStyle(.plain)
                            .accessibilityHint("Opens Agents")
                    }
                }
                GitHubRepoChip(repo: container.githubRepo, action: onConnectRepo)
                if container.githubRepo != nil {
                    // The portal's GitHub hub (issues/PRs) — only once a repo is bound.
                    NavigationLink(value: WorkspaceRoute.githubHub) {
                        Label("Hub", systemImage: "arrow.triangle.pull")
                            .ltype(.meta)
                            .foregroundStyle(p.text2)
                            .padding(.horizontal, LSpace.s)
                            .frame(minHeight: 28)
                            .overlay(Capsule().strokeBorder(p.border, lineWidth: 1))
                            .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("GitHub hub")
                    .accessibilityHint("Open issues and pull requests to start work")
                }
                if !big { Spacer(minLength: 0) }
            }
            .padding(.top, LSpace.xs)
        }
    }
}

/// Overlapping round avatars of the project's agents — a glance, read as one element.
private struct AgentStack: View {
    @Environment(\.palette) private var p
    let agents: [AgentDto]

    var body: some View {
        HStack(spacing: -6) {
            ForEach(agents.prefix(5)) { agent in
                // Plain faces in an overlapping stack: the ✦ badge and presence dot
                // sit where the next avatar overlaps and render as clipped fragments.
                LAvatar(name: agent.alias, size: 24)
                    .padding(1.5)
                    .background(p.bg, in: Circle())
            }
            if agents.count > 5 {
                Text("+\(agents.count - 5)")
                    .ltype(.micro)
                    .foregroundStyle(p.text2)
                    // The circle keeps the size of the faces at every text size.
                    .lineLimit(1)
                    .minimumScaleFactor(0.2)
                    .frame(width: 27, height: 27)
                    .background(p.surface2, in: Circle())
            }
        }
        .frame(minHeight: 44)
        .contentShape(.rect)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(agents.count) \(agents.count == 1 ? "agent" : "agents"): \(agents.prefix(5).map(\.alias).joined(separator: ", "))")
    }
}

// MARK: - Rows

private struct HomeQuietRow: View {
    @Environment(\.palette) private var p
    let text: String

    var body: some View {
        Text(text)
            .ltype(.body)
            .foregroundStyle(p.muted)
            .padding(.horizontal, LSpace.m)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
    }
}

/// Needs-you row for plan approvals / verifications: status glyph, title, kind tag, time.
private struct NeedsYouRow: View {
    @Environment(\.palette) private var p
    let task: TaskDto
    let kind: String
    let tint: Color
    var reviewTag: String? = nil

    // Redraws every 30 seconds for the time words (see ClockTicking).
    var body: some View {
        ClockTicking { rowBody }
    }

    @ViewBuilder
    private var rowBody: some View {
        // Row 91: why QA stopped, when it did: the person decides now.
        let lines = [task.qaStoppedText, reviewTag.map { "Review: \($0)" }].compactMap { $0 }
        LRow(title: task.title, subtitle: lines.isEmpty ? nil : lines.joined(separator: "\n"), subtitleLines: 3) {
            LStatusGlyph(status: task.displayStatus)
        } trailing: {
            HStack(spacing: LSpace.s) {
                // At the largest text sizes the time goes to a second line, not the word of the tag.
                LTag(kind, tint: tint).layoutPriority(1)
                if let ago = MobileUx.agoLabel(task.planMessage?.createdAt ?? task.startedAt ?? task.createdAt) {
                    Text(ago)
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                }
            }
        }
        .opacity(reviewTag == nil ? 1 : 0.65)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Review and decide")
    }
}

private struct NeedsYouRequestRow: View {
    @Environment(\.palette) private var p
    let request: RequestDto
    let agents: [AgentDto]

    private var from: String { MobileUx.requesterName(request, in: agents) ?? "agent" }

    // Redraws every 30 seconds for the time words (see ClockTicking).
    var body: some View {
        ClockTicking { rowBody }
    }

    @ViewBuilder
    private var rowBody: some View {
        LRow(title: request.payload, subtitle: "\(from) → you") {
            LAvatar(name: from, isAI: !MobileUx.isPerson(request.requesterId, in: agents), size: 20)
        } trailing: {
            HStack(spacing: LSpace.s) {
                LTag("Request", tint: p.danger).layoutPriority(1)
                if let ago = MobileUx.agoLabel(request.createdAt) {
                    Text(ago)
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityHint("Respond")
    }
}

/// Active-work row: priority, short id (mono), status, title, assignee avatar.
private struct ActiveTaskRow: View {
    @Environment(\.palette) private var p
    let task: TaskDto

    var body: some View {
        LRow(title: task.title) {
            HStack(spacing: LSpace.s) {
                LPriorityGlyph(priority: task.priority)
                Text(task.shortId)
                    .ltype(.mono)
                    .foregroundStyle(p.muted)
                LStatusGlyph(status: task.displayStatus)
            }
        } trailing: {
            if let assignee = task.assignees.first {
                LAvatar(name: assignee, isAI: true, size: 20)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(task.title)
        .accessibilityValue([MobileUx.statusCopy(task.status), task.assignees.first.map { "assigned to \($0)" }]
            .compactMap { $0 }.joined(separator: ", "))
    }
}

/// Updates header: name, "on <task>" and time on one line while the task title gets at least
/// `taskTitleMinWidth`; otherwise (large text, long name) the title moves to its own line instead of
/// shrinking to a sliver (GH #378 QA round 2). The name stays on one line.
struct UpdateHeader: View {
    @Environment(\.palette) private var p
    let actor: String
    let taskTitle: String
    let ago: String

    /// The narrowest "on <task>" worth showing beside the name: "on" and the start of a word. Scales with Dynamic Type.
    @ScaledMetric(relativeTo: .body) private var taskTitleMinWidth: CGFloat = 64

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .firstTextBaseline, spacing: LSpace.xs) {
                // The name stays whole; the task title shortens first (QA: names split mid-word).
                name
                title
                    .frame(minWidth: taskTitleMinWidth, idealWidth: taskTitleMinWidth,
                           maxWidth: .infinity, alignment: .leading)
                time
                    .padding(.leading, LSpace.s - LSpace.xs)
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline, spacing: LSpace.xs) {
                    name
                    Spacer(minLength: LSpace.s)
                    time
                }
                title
            }
        }
    }

    private var name: some View {
        Text(actor)
            .ltype(.bodyEmph)
            .foregroundStyle(p.text)
            .lineLimit(1)
            .layoutPriority(1)
    }

    private var title: some View {
        Text("on \(taskTitle)")
            .ltype(.body)
            .foregroundStyle(p.text2)
            .lineLimit(1)
    }

    private var time: some View {
        Text(ago)
            .ltype(.meta)
            .foregroundStyle(p.muted)
            .lineLimit(1)
            .fixedSize()
    }
}

/// Updates feed row: avatar, actor + action, muted time, and a 2-line preview of the task's latest comment.
/// The row opens the task; Show more sits below it as its own button (and its own VoiceOver element).
/// The task list sends only the first 140 characters of that comment, so Show more fetches the complete
/// comment before expanding (GH #378 QA round 1).
private struct UpdateRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let task: TaskDto
    let message: TaskMessageDto

    @State private var expanded = false
    @State private var completeBody: String?
    @State private var loading = false
    @State private var loadFailed = false

    private static let avatarSize: CGFloat = 24

    private var actor: String {
        message.authorAlias ?? (message.isHuman ? "you" : "system")
    }

    /// The comment as far as this row knows it: the fetched complete text, else the summary.
    private var shownBody: String { completeBody ?? message.body }

    private var cut: Bool { completeBody == nil && CommentExpansion.summaryMayBeCut(message.body) }

    // Redraws every 30 seconds for the time words (see ClockTicking).
    var body: some View {
        ClockTicking { rowBody }
    }

    @ViewBuilder
    private var rowBody: some View {
        VStack(alignment: .leading, spacing: 0) {
            ExpandableComment(expanded: expanded, onToggle: toggle, collapsedLines: 2,
                              knownCut: cut, loading: loading,
                              controlLeading: LSpace.m + Self.avatarSize + LSpace.m,
                              header: { EmptyView() }) {
                NavigationLink(value: WorkspaceRoute.task(task.id)) {
                    HStack(alignment: .top, spacing: LSpace.m) {
                        LAvatar(name: actor, isAI: !message.isHuman, size: Self.avatarSize)
                        VStack(alignment: .leading, spacing: 2) {
                            UpdateHeader(actor: actor, taskTitle: task.title,
                                         ago: MobileUx.agoLabel(message.createdAt) ?? "")
                            Text(expanded ? ActivityCopy.humanize(shownBody) : preview)
                                .ltype(.meta)
                                .foregroundStyle(p.muted)
                        }
                    }
                    .padding(.horizontal, LSpace.m)
                    .padding(.vertical, LSpace.s + 2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(.rect)
                    .accessibilityElement(children: .combine)
                }
                .buttonStyle(.lRow)
            }
            if loadFailed {
                Text(CommentExpansion.loadFailedNote)
                    .ltype(.meta)
                    .foregroundStyle(p.danger)
                    .padding(.leading, LSpace.m + Self.avatarSize + LSpace.m)
                    .padding(.trailing, LSpace.m)
                    .padding(.bottom, LSpace.s)
            }
        }
    }

    /// Collapsed preview; a cut summary ends in "…" so it never reads as the whole comment.
    private var preview: String {
        let text = ActivityCopy.preview(shownBody)
        return cut ? text + "…" : text
    }

    private func toggle() {
        if expanded || !cut {
            expanded.toggle()
            return
        }
        guard !loading else { return }
        loading = true
        loadFailed = false
        Task {
            let complete = await model.completeLatestComment(task.id, summary: message)
            loading = false
            if let complete {
                completeBody = complete
                // The button's own transaction ended before the reply arrived, so honour Reduce Motion here.
                withAnimation(CommentExpansion.toggleAnimation(reduceMotion: reduceMotion)) { expanded = true }
            } else {
                loadFailed = true
            }
        }
    }
}

// MARK: - Motion

/// Rows fade + rise into place once, staggered by index; static under Reduce Motion.
private struct ShellRowEntrance: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown = false
    let index: Int

    func body(content: Content) -> some View {
        content
            .opacity(shown || reduceMotion ? 1 : 0)
            .offset(y: shown || reduceMotion ? 0 : 8)
            .onAppear {
                guard !shown, !reduceMotion else { shown = true; return }
                withAnimation(.lSpring.delay(Double(min(index, 8)) * 0.035)) {
                    shown = true
                }
            }
    }
}

extension View {
    /// One-time staggered fade/slide-in for list rows (Reduce Motion aware).
    func shellRowEntrance(_ index: Int) -> some View {
        modifier(ShellRowEntrance(index: index))
    }
}

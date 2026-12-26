import SwiftUI

/// Global search across the workspace — tasks, agents, and requests in one
/// place (the portal's "Search agents, tasks, requests…" field, phone-shaped).
/// Lives in the tab bar's search role: on iOS 26 that's the separated
/// bottom-right glass circle (the Apple Music pattern); earlier OSes show it
/// as a fifth tab. Results deep-link into the same per-tab routes.
struct SearchTabView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @State private var query = ""
    /// Recent queries, newest first (per-device, small).
    @AppStorage("search.recents") private var recentsRaw = ""

    @FocusState private var searching: Bool

    private var trimmed: String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var recents: [String] {
        recentsRaw.split(separator: "\n").map(String.init)
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: LSpace.xl) {
                LSearchField("Search tasks, agents, requests", text: $query)
                    .accessibilityElement(children: .contain)
                    .accessibilityLabel("Search")
                    .focused($searching)
                    .onSubmit(rememberQuery)
                if trimmed.isEmpty {
                    idle
                } else {
                    results
                }
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.m)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(p.bg)
        // Row 107: type at once. Back from a result keeps the words, so the keyboard stays away then.
        .onAppear { if trimmed.isEmpty { searching = true } }
    }

    @ViewBuilder
    private var idle: some View {
        if recents.isEmpty {
            LEmptyState(
                icon: "magnifyingglass",
                title: "Search this workspace",
                message: "Tasks, agents, and requests — matches open the same detail screens as the tabs."
            )
            .padding(.top, 40)
        } else {
            LSection("Recent", count: recents.count, trailing: AnyView(
                Button("Clear") { recentsRaw = "" }
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                    .frame(minHeight: 44)
            )) {
                VStack(spacing: 0) {
                    ForEach(Array(recents.enumerated()), id: \.element) { index, recent in
                        Button { query = recent } label: {
                            LRow(title: recent) {
                                Image(systemName: "clock.arrow.circlepath")
                                    .foregroundStyle(p.muted)
                                    .accessibilityHidden(true)
                            } trailing: {
                                Image(systemName: "arrow.up.left")
                                    .foregroundStyle(p.faint)
                                    .accessibilityHidden(true)
                            }
                        }
                        .buttonStyle(.lRow)
                        .accessibilityHint("Search again")
                        .shellRowEntrance(index)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var results: some View {
        // The parts (lag fix): the Search tab stays alive behind the others.
        // With the rows read past the snapshot's 1000-row cap, as in the Tasks tab.
        let loaded = TaskPaging.merge(model.wsTasks, model.taskPages.extra)
        let remaining = TaskPaging.remaining(taskTotal: model.wsTaskTotal, loaded: loaded.count)
        let tasks = Self.matches(loaded, trimmed)
        let agents = matchAgents(model.wsAgents)
        let requests = matchRequests(model.wsRequests)

        if tasks.isEmpty && agents.isEmpty && requests.isEmpty {
            LEmptyState(
                icon: "text.magnifyingglass",
                title: "No matches",
                message: Self.nothing(trimmed, more: remaining > 0)
            )
            .padding(.top, 24)
        }
        if !tasks.isEmpty {
            LSection("Tasks", count: tasks.count) {
                VStack(spacing: 0) {
                    ForEach(Array(tasks.enumerated()), id: \.element.id) { index, task in
                        NavigationLink(value: WorkspaceRoute.task(task.id)) {
                            LRow(title: task.title, subtitle: MobileUx.statusCopy(task.displayStatus)) {
                                HStack(spacing: LSpace.s) {
                                    LPriorityGlyph(priority: task.priority)
                                    LStatusGlyph(status: task.displayStatus)
                                }
                            } trailing: {
                                Text(task.shortId)
                                    .ltype(.mono)
                            }
                            .accessibilityElement(children: .combine)
                        }
                        .buttonStyle(.lRow)
                        .simultaneousGesture(TapGesture().onEnded(rememberQuery))
                        .shellRowEntrance(index)
                    }
                }
            }
        }
        if remaining > 0 {
            ServerLoadMoreRow(remaining: remaining, loading: model.taskPages.loading, failed: model.taskPages.failed,
                              label: TaskPaging.searchLoadMoreLabel) { model.loadMoreTasks() }
        }
        if !agents.isEmpty {
            LSection("Agents", count: agents.count) {
                VStack(spacing: 0) {
                    ForEach(Array(agents.enumerated()), id: \.element.id) { index, agent in
                        NavigationLink(value: WorkspaceRoute.agent(agent.id)) {
                            LRow(title: agent.alias, subtitle: agent.role) {
                                LAvatar(name: agent.alias, isAI: agent.kind != "human", size: 24, status: agent.status)
                            } trailing: {
                                Text(MobileUx.statusCopy(agent.status ?? "idle"))
                            }
                            .accessibilityElement(children: .combine)
                        }
                        .buttonStyle(.lRow)
                        .simultaneousGesture(TapGesture().onEnded(rememberQuery))
                        .shellRowEntrance(index)
                    }
                }
            }
        }
        if !requests.isEmpty {
            LSection("Requests", count: requests.count) {
                VStack(spacing: 0) {
                    ForEach(Array(requests.enumerated()), id: \.element.id) { index, req in
                        NavigationLink(value: WorkspaceRoute.request(req.id)) {
                            LRow(title: req.payload, subtitle: MobileUx.requestDirection(req, agents: model.snapshot?.agents ?? [], humanId: model.humanId)) {
                                Image(systemName: MobileUx.requestStatusGlyph(req.status, escalated: req.targetId == nil))
                                    .foregroundStyle(p.muted)
                                    .accessibilityHidden(true)
                            } trailing: {
                                // Redraws every 30 seconds for the time word (see ClockTicking).
                                ClockTicking { Text(MobileUx.agoLabel(req.createdAt) ?? "") }
                            }
                            .accessibilityElement(children: .combine)
                        }
                        .buttonStyle(.lRow)
                        .simultaneousGesture(TapGesture().onEnded(rememberQuery))
                        .shellRowEntrance(index)
                    }
                }
            }
        }
    }

    /// Pushes the current query to the front of the recents (deduped, max 6).
    private func rememberQuery() {
        let q = trimmed
        guard !q.isEmpty else { return }
        let next = [q] + recents.filter { $0.caseInsensitiveCompare(q) != .orderedSame }
        recentsRaw = next.prefix(6).joined(separator: "\n")
    }

    /// `more`: the server has tasks that are not loaded.
    static func nothing(_ words: String, more: Bool) -> String {
        more ? "Nothing matches in the loaded tasks. Load more to search the rest."
            : "Nothing matches “\(words)”. Try a title, an agent, or a status."
    }

    // Case-insensitive contains over the fields a human would scan for.
    private static func hit(_ words: String, _ hay: [String?]) -> Bool {
        let needle = words.lowercased()
        return hay.contains { ($0 ?? "").lowercased().contains(needle) }
    }

    private func hit(_ hay: String?...) -> Bool { Self.hit(trimmed, hay) }

    static func matches(_ tasks: [TaskDto], _ words: String) -> [TaskDto] {
        tasks.filter { hit(words, [$0.title, $0.description, $0.status, $0.ownerAlias] + $0.assignees) }
    }

    private func matchAgents(_ agents: [AgentDto]) -> [AgentDto] {
        agents.filter { hit($0.alias, $0.role, $0.status) }
    }

    private func matchRequests(_ requests: [RequestDto]) -> [RequestDto] {
        requests.filter { hit($0.payload, $0.requesterAlias, $0.targetAlias, $0.status) }
    }
}

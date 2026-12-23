import SwiftUI

/// The Workflows tab (Android: `WorkflowsTab.kt`): the workflow list, and the task list that was
/// the Tasks tab before.
struct WorkflowsTabView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Binding var showCreateTask: Bool
    @Binding var showSettings: Bool

    private struct Scope: Equatable { let project: String?; let human: String?; let address: String? }

    var body: some View {
        let flows = model.workflows
        Group {
            switch flows.part {
            case .workflows: WorkflowListView(flows: flows) { showSettings = true }
            case .tasks: TasksTabView(showCreateTask: $showCreateTask)
            }
        }
        .background(p.bg)
        .task(id: Scope(project: model.selectedContainer?.id, human: model.humanId,
                        address: model.selectedContainer?.baseUrl)) {
            await flows.bind(model.selectedContainer)
        }
    }
}

private struct WorkflowListView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let flows: WorkflowsModel
    let chooseActingHuman: () -> Void

    var body: some View {
        List {
            Group {
                ConnectionBanners()
                WorkflowsPartPills()
            }
            .workflowRow()

            switch flows.support {
            case .checking:
                WorkflowSkeleton().workflowRow()
            case .supported:
                supported
            case .unsupported:
                LEmptyState(
                    icon: WorkflowUx.symbol,
                    title: "This Orcha runs an older version without workflows",
                    message: "Update Orcha on the laptop to use workflows here. Your tasks are unchanged.",
                    actionTitle: "Open tasks"
                ) { flows.choose(.tasks) }
                    .workflowRow()
            case let .forbidden(message):
                noAccess(message).workflowRow()
            case let .unreachable(message):
                LEmptyState(icon: "wifi.slash", title: "Can't reach workflows", message: message,
                            actionTitle: "Retry") { Task { await flows.refresh() } }
                    .workflowRow()
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .environment(\.defaultMinListRowHeight, 1)
        .scrollDismissesKeyboard(.immediately)
        .refreshable { await flows.refresh() }
        .onChange(of: flows.stale) { _, stale in
            if stale { AccessibilityNotification.Announcement(WorkflowUx.staleText).post() }
        }
    }

    // MARK: the list

    @ViewBuilder private var supported: some View {
        @Bindable var flows = flows
        let shown = flows.shown
        filterChips
            .workflowRow(EdgeInsets())
        HStack(spacing: 6) {
            LSearchField("Search loaded workflows", text: $flows.query)
            ownerMenu
        }
        .workflowRow()
        Text(WorkflowUx.countLine(shown: shown.count, loaded: flows.loaded.count, more: flows.nextCursor != nil))
            .ltype(.meta)
            .foregroundStyle(p.muted)
            .workflowRow()
        if flows.stale {
            Banner(kind: .warn, text: WorkflowUx.staleText, action: "Retry") { Task { await flows.refresh() } }
                .workflowRow()
        }

        // Also after a chip change: the old rows do not match, and the new ones are not here yet.
        if flows.loading, shown.isEmpty {
            WorkflowSkeleton().workflowRow()
        } else if flows.loaded.isEmpty {
            LEmptyState(icon: WorkflowUx.symbol, title: "No workflows yet",
                        message: "Create one to plan steps, loops and approvals for your agents.")
                .workflowRow()
        } else if shown.isEmpty {
            LEmptyState(icon: "magnifyingglass", title: "No loaded workflows match these filters",
                        message: "Search and owner filters apply to the loaded pages.")
                .workflowRow()
        } else if flows.filter == .all {
            ForEach(WorkflowUx.grouped(shown), id: \.label) { group in
                Section {
                    cards(group.rows)
                } header: {
                    Text("\(group.label) · \(group.rows.count)")
                        .ltype(.meta)
                        .foregroundStyle(p.text2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, 6)
                        .background(p.bg)
                        .listRowInsets(EdgeInsets())
                        .accessibilityAddTraits(.isHeader)
                }
            }
        } else {
            cards(shown)
        }

        if flows.nextCursor != nil {
            Button { Task { await flows.loadMore() } } label: {
                Text(flows.loadingMore ? "Loading…" : "Load more")
                    .ltype(.bodyEmph)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(!flows.canLoadMore)
            .workflowRow()
        }
    }

    private func cards(_ rows: [WorkflowDto]) -> some View {
        ForEach(rows) { WorkflowCard(workflow: $0, ownerName: name($0.ownerHumanId)).workflowRow() }
    }

    private var filterChips: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(WorkflowUx.Filter.allCases, id: \.self) { filter in
                        LChip("\(filter.label) \(WorkflowUx.count(filter, in: flows.loaded))",
                              selected: flows.filter == filter) { Task { await flows.select(filter) } }
                            .id(filter)
                    }
                }
                .padding(.horizontal, LSpace.l)
            }
            .onAppear { proxy.scrollTo(flows.filter) }
            .onChange(of: flows.filter) { _, next in proxy.scrollTo(next, anchor: .center) }
        }
    }

    private var ownerMenu: some View {
        @Bindable var flows = flows
        return Menu {
            Picker("Owner filter", selection: $flows.ownerId) {
                Text("Any owner").tag(String?.none)
                ForEach(WorkflowUx.owners(flows.loaded), id: \.self) { id in
                    Text(ownerLabel(id)).tag(String?.some(id))
                }
            }
        } label: {
            Image(systemName: "line.3.horizontal.decrease")
                .font(.system(size: 17, weight: .medium))
                .foregroundStyle(flows.ownerId == nil ? p.text2 : p.accent)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("Owner filter")
        .accessibilityValue(flows.ownerId.map(ownerLabel) ?? "Any owner")
    }

    private func name(_ id: String) -> String? { model.snapshot?.agents.first { $0.id == id }?.alias }
    private func ownerLabel(_ id: String) -> String { name(id) ?? "Unknown owner" }

    // MARK: no access

    private func noAccess(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            Banner(kind: .danger, text: message)
            Text("Re-pair this phone as a current human member of the project, then try again.")
                .ltype(.body)
                .foregroundStyle(p.text2)
                .fixedSize(horizontal: false, vertical: true)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: LSpace.s) { accessButtons(wide: false) }
                VStack(spacing: LSpace.xs) { accessButtons(wide: true) }
            }
        }
    }

    @ViewBuilder private func accessButtons(wide: Bool) -> some View {
        ForEach(["Choose acting human", "Try again"], id: \.self) { title in
            Button {
                if title == "Try again" { Task { await flows.refresh() } } else { chooseActingHuman() }
            } label: {
                Text(title).ltype(.bodyEmph).frame(maxWidth: wide ? .infinity : nil)
            }
            .buttonStyle(LButtonStyle())
        }
    }
}

private extension View {
    /// A row of the Workflows list: no separator, the page colour, the page margins.
    func workflowRow(_ insets: EdgeInsets = EdgeInsets(top: LSpace.xs, leading: LSpace.l,
                                                       bottom: LSpace.xs, trailing: LSpace.l)) -> some View {
        modifier(WorkflowRowStyle(insets: insets))
    }
}

private struct WorkflowRowStyle: ViewModifier {
    @Environment(\.palette) private var p
    let insets: EdgeInsets

    func body(content: Content) -> some View {
        content
            .listRowInsets(insets)
            .listRowSeparator(.hidden)
            .listRowBackground(p.bg)
    }
}

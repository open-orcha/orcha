import SwiftUI

/// Settings › Project › New tasks: the values every new task starts with (Autonomy, Send to QA,
/// Failed QA rounds). An owner or the manage_autonomy grant changes them; others read them.
/// The settings screen shows it only when the server has these settings.
struct NewTasksSection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var settings: NewTasksModel
    let retry: () -> Void

    private var canEdit: Bool { model.humanId != nil && model.access.canManage(Grant.manageAutonomy) }

    private var readOnlyReason: String? {
        if let reason = model.access.manageDenialReason(Grant.manageAutonomy, action: "Changing these settings") { return reason }
        return model.humanId == nil ? TaskAutonomyUx.missingHuman : nil
    }

    var body: some View {
        LSection("New tasks") {
            VStack(alignment: .leading, spacing: LSpace.s) {
                if let saved = settings.saved {
                    card(saved)
                } else if let error = settings.loadError {
                    Banner(kind: .warn, text: "Couldn't load these settings. \(error)", action: "Retry", onAction: retry)
                }
                if let error = settings.actionError { Banner(kind: .danger, text: error) }
                if settings.saved != nil, !canEdit, let readOnlyReason {
                    Text(readOnlyReason).ltype(.micro).foregroundStyle(p.muted).padding(.horizontal, 4)
                }
            }
        }
        .confirmationDialog(
            "Turn off Autonomy for",
            isPresented: Binding(get: { settings.openTasksQuestion != nil }, set: { if !$0 { settings.cancelQuestion() } }),
            titleVisibility: .visible,
            presenting: settings.openTasksQuestion
        ) { count in
            Button("New tasks only") { save(TaskDefaultsChange(autonomy: false)) }
            Button(TaskAutonomyUx.openTasksLabel(count)) { save(TaskDefaultsChange(autonomy: false, alsoOpenTasks: true)) }
            Button("Cancel", role: .cancel) {}
        }
        .sheet(item: Binding(get: { settings.qaAgentQuestion }, set: { if $0 == nil { settings.cancelQuestion() } })) { question in
            QaAgentPickerSheet { pick in
                var change = question.change
                switch pick {
                case let .agent(id): change.qaAgentId = id
                case .create: change.createQaAgent = true
                }
                save(change)
            }
        }
    }

    private func card(_ saved: TaskDefaultsDto) -> some View {
        LCard(padding: 0) {
            VStack(spacing: 0) {
                LSwitchRow(
                    title: "Autonomy",
                    detail: "New tasks run by themselves, from your request to completion: no plan approval, no verification. QA tests the work.",
                    isOn: settings.autonomyOn,
                    disabled: !canEdit || settings.busy
                ) { on in
                    if let change = settings.askAutonomy(on) { save(change) }
                }
                LDivider(inset: LSpace.m)
                LSwitchRow(
                    title: "Send to QA",
                    detail: "Every new task goes to QA when its agent finishes it.",
                    note: saved.autonomyOn ? TaskAutonomyUx.pairNote : nil,
                    isOn: settings.sendToQaOn,
                    disabled: !canEdit || settings.busy || saved.autonomyOn
                ) { on in save(TaskDefaultsChange(sendToQa: on)) }
                if saved.autonomyOn {
                    LDivider(inset: LSpace.m)
                    rounds(saved)
                }
            }
        }
    }

    private func rounds(_ saved: TaskDefaultsDto) -> some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            Stepper(value: $settings.roundsDraft, in: TaskAutonomyUx.roundsRange) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Failed QA rounds: \(settings.roundsDraft)").ltype(.bodyEmph).foregroundStyle(p.text)
                    Text("A task stops and asks you after this many failed rounds.").ltype(.meta).foregroundStyle(p.muted)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .disabled(!canEdit || settings.busy)
            .accessibilityLabel("Failed QA rounds")
            .accessibilityValue("\(settings.roundsDraft)")
            .accessibilityHint("A task stops and asks you after this many failed rounds.")
            if canEdit, settings.roundsDraft != saved.maxFailedQaRounds {
                LButton("Save", kind: .primary, size: .small) {
                    save(TaskDefaultsChange(maxFailedQaRounds: settings.roundsDraft))
                }
                .disabled(settings.busy)
                .frame(minHeight: 44)
            }
        }
        .padding(LSpace.m)
    }

    private func save(_ change: TaskDefaultsChange) {
        guard let sel = model.selectedContainer, let actor = model.humanId else { return }
        Task {
            let ok = await settings.save(change) {
                try await model.api.putTaskDefaults(sel.baseUrl, sel.id, actor: actor, change: $0)
            }
            // The open tasks or the agent list changed too.
            if ok, change.alsoOpenTasks == true || change.createQaAgent == true { await model.refresh() }
        }
    }
}

/// "This project has no QA agent.": pick one of the project's agents, or create one.
private struct QaAgentPickerSheet: View {
    enum Pick: Equatable { case agent(String), create }

    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let onPick: (Pick) -> Void
    @State private var picked: Pick?

    private var agents: [AgentDto] {
        (model.snapshot?.agents ?? []).filter { $0.kind == "ai" && $0.terminatedAt == nil }
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollView {
                    VStack(alignment: .leading, spacing: LSpace.l) {
                        Text("This project has no QA agent.")
                            .ltype(.body)
                            .foregroundStyle(p.text2)
                        LCard(padding: 0) {
                            row(.create, title: "Create a QA agent", sub: nil) {
                                Image(systemName: "plus")
                                    .font(.footnote.weight(.semibold))
                                    .foregroundStyle(p.text2)
                                    .frame(width: 28, height: 28)
                                    .background(p.surface2, in: Circle())
                                    .accessibilityHidden(true)
                            }
                        }
                        if !agents.isEmpty {
                            LSection("Agents", count: agents.count) {
                                LCard(padding: 0) {
                                    VStack(spacing: 0) {
                                        ForEach(Array(agents.enumerated()), id: \.element.id) { index, agent in
                                            if index > 0 { LDivider() }
                                            row(.agent(agent.id), title: agent.alias, sub: agent.role) {
                                                LAvatar(name: agent.alias, isAI: true, size: 28)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    .padding(.horizontal, LSpace.l)
                    .padding(.vertical, LSpace.m)
                }
                .background(p.surface)
                .safeAreaInset(edge: .bottom) {
                    LButton(confirmTitle, kind: .primary) { if let picked { onPick(picked) } }
                        .frame(maxWidth: .infinity)
                        .disabled(picked == nil)
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.s)
                        .background(p.surface)
                }
            }
            .navigationTitle("QA agent")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.surface, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarLeading) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .sensoryFeedback(.selection, trigger: picked)
    }

    private var confirmTitle: String {
        switch picked {
        case nil: "Choose an agent"
        case .create: "Create a QA agent"
        case let .agent(id): "Use \(agents.first { $0.id == id }?.alias ?? "this agent")"
        }
    }

    private func row(_ pick: Pick, title: String, sub: String?, @ViewBuilder avatar: () -> some View) -> some View {
        Button { withAnimation(.lQuick) { picked = pick } } label: {
            HStack(spacing: LSpace.m) {
                avatar()
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).ltype(.bodyEmph).foregroundStyle(p.text)
                    if let sub, !sub.isEmpty { Text(sub).ltype(.meta).foregroundStyle(p.faint).lineLimit(2) }
                }
                Spacer()
                Image(systemName: "checkmark")
                    .font(.callout.weight(.semibold))
                    .foregroundStyle(p.accent)
                    .opacity(picked == pick ? 1 : 0)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, LSpace.m)
            .padding(.vertical, LSpace.s)
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(picked == pick ? [.isSelected] : [])
    }
}

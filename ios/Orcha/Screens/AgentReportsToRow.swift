import SwiftUI

/// Agent detail "Reports to" section (org chart parity, Android AgentReportsToSection): one
/// row per manager up the line — direct manager first — each tappable, or "Nobody" at the
/// top of the org chart. Owners and `manage_agents` holders get "Change manager…".
/// Hidden only on an older server without reporting lines.
struct AgentReportsToRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let agentId: String
    var alias: String = "This agent"
    /// Retired agents' lines can't change (server 409) — no edit affordance.
    var retired = false

    @State private var line: ReportsToDto?
    @State private var editing = false

    private var canEdit: Bool {
        !retired && model.humanId != nil && model.access.canManage(Grant.manageAgents)
    }

    var body: some View {
        // A stack, not a Group: an empty Group renders nothing, so `.task` would never
        // fire and the row could never load itself.
        VStack(alignment: .leading, spacing: LSpace.s) {
            if let line {
                // Row 283 (Android AgentReportsToSection): a "Reports to" section; every
                // manager up the line is its own row with its level, and each one opens
                // (retired ones do not). "Change manager…" sits at the section's right.
                // Not LSection: its header joins its children into one heading, which
                // would hide the button from VoiceOver.
                VStack(alignment: .leading, spacing: LSpace.s) {
                    // At accessibility text sizes the button goes on its own line under the
                    // header, so neither wraps beside the other.
                    Group {
                        if typeSize.isAccessibilitySize {
                            VStack(alignment: .leading, spacing: 0) {
                                header
                                if canEdit { changeButton }
                            }
                        } else {
                            HStack(spacing: 6) {
                                header
                                Spacer(minLength: LSpace.s)
                                if canEdit { changeButton }
                            }
                        }
                    }
                    .padding(.horizontal, 4)
                    LCard(padding: 0) {
                        if line.chain.isEmpty {
                            nobodyRow
                                .accessibilityElement(children: .combine)
                        } else {
                            VStack(spacing: 0) {
                                ForEach(Array(line.chain.enumerated()), id: \.element.id) { i, m in
                                    if i > 0 { LDivider().padding(.leading, LSpace.m) }
                                    chainRow(m, depth: i)
                                }
                            }
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: agentId) { await load() }
        .sheet(isPresented: $editing) {
            ReportsToPickerSheet(
                agentId: agentId,
                alias: alias,
                currentManagerId: line?.reportsToAgentId
            ) { saved in
                line = saved
            }
        }
    }

    private var header: some View {
        Text("Reports to")
            .ltype(.meta)
            .fontWeight(.medium)
            .foregroundStyle(p.text2)
            .accessibilityAddTraits(.isHeader)
    }

    private var changeButton: some View {
        Button {
            editing = true
        } label: {
            Text("Change manager…")
                .ltype(.meta)
                .foregroundStyle(p.accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint("Pick who \(alias) reports to")
    }

    /// Android's "Nobody" row: no icon, and the fixed sentence shows in full at every size.
    private var nobodyRow: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text("Nobody")
                .ltype(.bodyEmph)
                .foregroundStyle(p.text)
            Text("Top of the org chart — no manager set")
                .ltype(.meta)
                .foregroundStyle(p.muted)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
        .padding(LSpace.m)
    }

    @ViewBuilder
    private func chainRow(_ m: ReportsToChainEntry, depth: Int) -> some View {
        let name = Self.name(m)
        let row = HStack(spacing: LSpace.s) {
            LAvatar(name: name, isAI: m.kind != "human", size: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(name)
                    .ltype(.bodyEmph)
                    .foregroundStyle(p.text)
                    .lineLimit(typeSize.isAccessibilitySize ? 4 : 1)
                Text(Self.chainSubtitle(m, depth: depth))
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
            }
            Spacer(minLength: 0)
            if m.terminated != true {
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(p.faint)
                    .accessibilityHidden(true)
            }
        }
        .frame(minHeight: 44)
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, LSpace.s)
        .contentShape(Rectangle())
        if m.terminated == true {
            row.accessibilityElement(children: .combine)
        } else {
            NavigationLink(value: WorkspaceRoute.agent(m.id)) { row }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
                .accessibilityHint("Opens \(name)")
        }
    }

    static func name(_ m: ReportsToChainEntry) -> String {
        let a = (m.alias ?? "").trimmingCharacters(in: .whitespaces)
        return a.isEmpty ? "Unknown" : a
    }

    /// Android ChainRow: "Direct manager · AI agent", "Manager · 2 levels up · Human · Retired".
    static func chainSubtitle(_ m: ReportsToChainEntry, depth: Int) -> String {
        let place = depth == 0 ? "Direct manager" : "Manager · \(depth) level\(depth == 1 ? "" : "s") up"
        let kind = m.kind == "human" ? "Human" : "AI agent"
        return ([place, kind] + (m.terminated == true ? ["Retired"] : [])).joined(separator: " · ")
    }

    private func load() async {
        guard let base = model.selectedContainer?.baseUrl else { return }
        if let fresh = try? await model.api.reportsTo(base, agentId) { line = fresh }
    }
}

import SwiftUI

/// "Hidden workflows" (Android: `HiddenWorkflows` in `WorkflowsTab.kt`): each hidden workflow with
/// Restore. A card does not open the workflow.
struct WorkflowsHiddenView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let flows = model.workflows
        ScrollView {
            LazyVStack(spacing: LSpace.s) {
                if flows.hidden.isEmpty {
                    if flows.hiddenLoading {
                        WorkflowSkeleton()
                    } else {
                        LEmptyState(icon: "eye.slash", title: "No hidden workflows", message: "Hidden workflows appear here with Restore.")
                    }
                }
                ForEach(flows.hidden) { card($0, flows) }
            }
            .padding(LSpace.l)
        }
        .background(p.bg)
        .workflowNotice(flows.saves, shown: model.workflowsPath.last == .hiddenWorkflows)
        .navigationTitle("Hidden workflows")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: [model.selectedContainer?.baseUrl, model.humanId]) { await flows.loadHidden(in: model.selectedContainer) }
    }

    private func card(_ w: WorkflowDto, _ flows: WorkflowsModel) -> some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        let reason = WorkflowUx.actionReason(w, "restore", hasHuman: model.humanId != nil)
        let name = model.snapshot?.agents.first { $0.id == w.hiddenByHumanId }?.alias
        return VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine(w.title, .bodyEmph, p.text)
            WorkflowFormLine("Was \(WorkflowUx.label(w))", .meta, p.text2)
            WorkflowFormLine(WorkflowUx.hiddenLine(w, name: name), .meta, p.muted)
            Button { Task { await flows.restore(w.id) } } label: { WorkflowButtonLabel("Restore", wide: typeSize.isAccessibilitySize) }
                .buttonStyle(LButtonStyle(outlineWhenOff: true))
                .disabled(reason != nil || flows.restoring || flows.saves.busy)
                .accessibilityLabel("Restore \(w.title)")
                .accessibilityHint(reason ?? "")
            if let reason { WorkflowFormLine(reason, .meta, p.muted) }
        }
        .padding(LSpace.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(p.surface, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
    }
}

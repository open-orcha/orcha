import SwiftUI

/// "Back to {workflow}" over the header of a task page: opens the task in its workflow.
struct TaskWorkflowCrumb: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let taskId: String

    var body: some View {
        if let workflow = model.workflows.membership(of: taskId).workflow {
            Button { model.openWorkflows(at: WorkflowPlace(id: workflow.id, task: taskId)) } label: {
                Text("Back to \(workflow.title)").ltype(.meta).fontWeight(.medium).foregroundStyle(p.accent)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // The 44 pt target reaches into the space around the line.
            .padding(.vertical, -LSpace.m)
        }
    }
}

/// The Workflow section of a task page (Android: `TaskScreens.kt`): which workflow the task belongs
/// to, its state there, and the way to its controls. A task in no workflow has no section.
struct TaskWorkflowSection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let taskId: String

    var body: some View {
        switch model.workflows.membership(of: taskId) {
        case .none:
            EmptyView()
        case .checking:
            line(WorkflowUx.checkingTask, p.muted)
        case let .failed(message):
            Banner(kind: .warn, text: WorkflowUx.checkFailed(message), action: "Try again", onAction: refresh)
        case let .member(workflow):
            LSection("Workflow") { LCard { card(workflow, stale: model.workflows.isStale(workflow)) } }
        }
    }

    private func card(_ workflow: WorkflowDto, stale: Bool) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: LSpace.s) {
                Button { open(workflow) } label: {
                    Text(workflow.title).ltype(.bodyEmph).foregroundStyle(p.accent)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Button(action: refresh) {
                    Image(systemName: "arrow.clockwise")
                        .font(.system(size: 16, weight: .medium))
                        .foregroundStyle(p.text2)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Refresh workflow")
            }
            if stale { Banner(kind: .warn, text: WorkflowUx.taskPageStale) }
            if let task = workflow.tasks.first(where: { $0.id == taskId }) {
                line(task.displayState.label + (stale ? " (last loaded)" : ""), p.text2)
                ForEach(Array(task.blockers.enumerated()), id: \.offset) { _, blocker in
                    line("• \(blocker.message)", p.text2)
                }
                if let warning = task.displayState.warning { line(warning, p.warn) }
                if let release = WorkflowUx.releaseFrom(task) { line(release, p.text2) }
                line(WorkflowUx.acceptanceStatus(task), p.text2)
            }
            line(WorkflowUx.taskPageNote, p.muted)
            Button { open(workflow) } label: {
                Text("Open task controls").ltype(.bodyEmph)
                    .frame(maxWidth: typeSize.isAccessibilitySize ? .infinity : nil)
            }
            .buttonStyle(LButtonStyle(kind: .primary))
        }
    }

    private func line(_ text: String, _ color: Color) -> some View {
        Text(text).ltype(.meta).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }

    private func open(_ workflow: WorkflowDto) {
        model.openWorkflows(at: WorkflowPlace(id: workflow.id, task: taskId))
    }

    private func refresh() { Task { await model.workflows.check(taskId, in: model.selectedContainer) } }
}

import SwiftUI

struct TaskSheetItem: Identifiable, Hashable { let id: String }

/// A task over the screen that opened it, for a place with no workspace stack (Settings ›
/// Routines). Done goes back there; the links of the task page work as in a tab.
struct TaskSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let taskId: String

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) { TaskDetailScreen(taskId: taskId) }
                .toolbar { ToolbarItem(placement: .topBarLeading) { Button("Done") { dismiss() } } }
                .navigationDestination(for: WorkspaceRoute.self) { WorkspaceRouteView(route: $0) }
        }
        .closesForWorkflows()
    }
}

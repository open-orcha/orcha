import SwiftUI

/// Task page, "Task authority": one task's own Autonomy and "Send to QA when finished", and who
/// approved its plan and its finished work. Autonomy is the owner's choice; Send to QA is any
/// member's who can write. Finished tasks keep their values.
struct TaskAutonomySection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let task: TaskDto
    let page: TaskPageModel
    let readApprovals: () -> Void

    /// The asked value while its change is on the way; nil shows the saved one.
    @State private var autonomyAsked: Bool?
    @State private var qaAsked: Bool?
    @State private var failure: String?

    /// Loaded by the Quality section of the same page.
    private var qa: QaTaskDto? { model.qa.state(model.selectedContainer?.id ?? "").taskQa[task.id]?.value }
    private var busy: Bool { autonomyAsked != nil || qaAsked != nil }
    private var finished: Bool { TaskAutonomyUx.isFinished(task) }
    private var canWrite: Bool { model.humanId != nil && model.access.canWrite }
    private var ownerRole: Bool { !model.access.trusted || model.access.isOwner }
    private var isOwner: Bool { canWrite && ownerRole }

    var body: some View {
        let showsAutonomy = TaskAutonomyUx.showsAutonomy(task)
        let showsQa = TaskAutonomyUx.showsSendToQa(task, qa: qa)
        LSection("Task authority") {
            VStack(alignment: .leading, spacing: LSpace.s) {
                if showsAutonomy || showsQa {
                    LCard(padding: 0) {
                        VStack(spacing: 0) {
                            if showsAutonomy { autonomyRow }
                            if showsAutonomy && showsQa { LDivider(inset: LSpace.m) }
                            if showsQa { qaRow }
                        }
                    }
                    if let failure { Banner(kind: .danger, text: failure) }
                    if let why = TaskAutonomyUx.why(task, showsAutonomy: showsAutonomy, isOwner: ownerRole) {
                        Text(why).ltype(.meta).foregroundStyle(p.muted).fixedSize(horizontal: false, vertical: true)
                    }
                }
                TaskApprovalHistory(page: page, read: readApprovals)
            }
        }
    }

    private var autonomyRow: some View {
        let on = autonomyAsked ?? task.autonomyOn
        return LSwitchRow(
            title: "Autonomy",
            detail: on ? "This task runs by itself" : "You approve the plan and the finished work",
            isOn: on,
            disabled: finished || !isOwner || busy
        ) { next in
            autonomyAsked = next
            run { try await model.setTaskAutonomy(task.id, on: next) }
        }
    }

    private var qaRow: some View {
        let saved = qa?.onDone?.enabled ?? false
        let locked = TaskAutonomyUx.qaLocked(task, sendToQa: saved)
        return LSwitchRow(
            title: "Send to QA when finished",
            note: locked ? TaskAutonomyUx.taskPairNote : nil,
            isOn: qaAsked ?? saved,
            disabled: finished || !canWrite || busy || locked
        ) { next in
            qaAsked = next
            run { try await model.setTaskSendToQa(task.id, on: next) }
        }
    }

    /// Clearing the asked value shows the saved one: the new value, or the old one after a failure.
    private func run(_ change: @escaping () async throws -> Void) {
        failure = nil
        Task {
            do { try await change() } catch { failure = InboxErrorText.describe(error) }
            autonomyAsked = nil
            qaAsked = nil
        }
    }
}

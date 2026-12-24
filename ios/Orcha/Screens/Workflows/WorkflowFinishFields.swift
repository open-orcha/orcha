import SwiftUI

/// The Finish checklist: the tasks, the objectives and the goal with what is accepted, and the links
/// that accept the rest.
struct WorkflowFinishFields: View {
    @Environment(\.palette) private var p
    let sheet: WorkflowMenuActionModel

    var body: some View {
        if let w = sheet.page.detail {
            VStack(alignment: .leading, spacing: LSpace.m) {
                if let accepted = sheet.accepted {
                    Banner(kind: .info, text: accepted)
                        .onAppear { AccessibilityNotification.Announcement(accepted).post() }
                }
                let tasks = WorkflowUx.requiredTasks(w)
                part("Required tasks", empty: tasks.isEmpty ? "No required tasks." : nil) {
                    ForEach(Array(tasks.enumerated()), id: \.offset) { _, task in line(task) }
                }
                part("Objectives", empty: w.objectives.isEmpty ? "No objectives were added to this workflow." : nil) {
                    ForEach(w.objectives) { objective in
                        let state = WorkflowUx.objectiveLine(objective, in: w)
                        line(state)
                        if !state.done { accept("Accept objective…", objective, in: w) }
                    }
                }
                part("Goal") {
                    let state = WorkflowUx.goalLine(w)
                    line(state)
                    if !state.done { accept("Accept goal…", nil, in: w) }
                }
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    ForEach(Array(WorkflowUx.completionLines(sheet.completion).enumerated()), id: \.offset) { _, text in
                        WorkflowFormLine(text, .meta, sheet.completion == nil ? p.muted : sheet.completion?.canFinish == true ? p.text : p.text2)
                    }
                }
            }
        }
    }

    private func part(_ title: String, empty: String? = nil, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine(title, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            if let empty { WorkflowFormLine(empty, .meta, p.muted) }
            content()
        }
    }

    private func line(_ line: WorkflowUx.CheckLine) -> some View {
        // The words say the state too: the mark is not read.
        WorkflowFormLine(line.text, .meta, line.done ? p.text : p.text2).accessibilityLabel(String(line.text.dropFirst(2)))
    }

    /// The link, or why this person cannot accept it.
    @ViewBuilder private func accept(_ title: String, _ objective: WorkflowObjectiveDto?, in w: WorkflowDto) -> some View {
        if let reason = WorkflowUx.acceptReason(w, objective: objective?.id, hasHuman: sheet.page.hasHuman) {
            WorkflowFormLine(reason, .meta, p.muted)
        } else {
            WorkflowLink(title, off: sheet.locked) { sheet.page.accept(objective: objective?.id, from: sheet) }
                .accessibilityLabel([title, objective?.title].compactMap { $0 }.joined(separator: ", "))
        }
    }
}

/// A text that is a button; the whole line is the target.
struct WorkflowLink: View {
    @Environment(\.palette) private var p
    let title: String
    let off: Bool
    let action: () -> Void

    init(_ title: String, off: Bool, action: @escaping () -> Void) {
        self.title = title
        self.off = off
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            WorkflowFormLine(title, .bodyEmph, off ? p.muted : p.accent)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        // The plain style of iOS dims a link that is off, and then it is hard to read.
        .buttonStyle(.lRow)
        .disabled(off)
    }
}

/// The fields of "Accept objective" and "Accept goal": what is accepted, the evidence, and why.
struct WorkflowAcceptanceFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowAcceptanceModel

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            if let objective = sheet.objective {
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    WorkflowFormLine(objective.title, .bodyEmph, p.text)
                    if !objective.criteria.isEmpty { WorkflowFormLine(objective.criteria, .meta, p.text2) }
                }
            } else if let w = sheet.page.detail {
                WorkflowFormLine(w.goal, .body, p.text2)
            }
            if !sheet.hasEvidence {
                WorkflowFormLine("Saved evidence is unavailable on this connection. Acceptance and Finish remain unavailable.", .meta, p.muted)
            }
            VStack(alignment: .leading, spacing: LSpace.xs) {
                WorkflowFormLine("Evidence", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                if sheet.tasks.isEmpty { WorkflowFormLine("No task has saved evidence yet.", .meta, p.muted) }
                ForEach(sheet.tasks) { task in
                    WorkflowTickRow(title: "Use current saved evidence from \(task.title)", note: nil, on: sheet.picks[task.id] != nil,
                                    waits: sheet.isReading(task) ? "Loading saved evidence" : nil) {
                        Task { await sheet.toggle(task) }
                    }
                }
                if let error = sheet.pickError { WorkflowFormLine(error, .meta, p.danger) }
                WorkflowFormLine("\(sheet.picks.count) current saved evidence sets selected. Missing or stale files cannot be accepted.", .meta, p.text2)
            }
            if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
        }
        .onChange(of: sheet.pickError) { _, error in
            if let error { AccessibilityNotification.Announcement(error).post() }
        }
    }
}

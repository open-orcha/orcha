import SwiftUI

/// The fields of an action of the workflow, over the Check button.
struct WorkflowMenuFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowMenuActionModel

    var body: some View {
        switch sheet.action {
        case .start:
            if let impact = sheet.impact {
                VStack(alignment: .leading, spacing: 0) {
                    WorkflowFormLine("Tasks to release", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                    ForEach(impact.tasks) { task in
                        if task.id != impact.tasks.first?.id { LDivider() }
                        WorkflowTickRow(title: task.title, note: WorkflowUx.startNote(task), on: sheet.isPicked(task),
                                        enabled: WorkflowUx.canTick(task) || sheet.isPicked(task)) { sheet.toggle(task) }
                    }
                }
                if !sheet.unavailable.isEmpty {
                    Button { sheet.removeUnavailable() } label: {
                        WorkflowFormLine("Remove unavailable selections", .bodyEmph, p.accent)
                            .frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                WorkflowImpactCard(impact: impact)
            } else {
                WorkflowFormLine("Check to see which tasks this releases.", .meta, p.muted)
            }
            if let w = sheet.page.detail, w.semanticsVersion >= 2 {
                WorkflowFormLine("Agent turns \(w.turnsUsed) of \(w.turnAllowance). Change the allowance in Workflow settings.", .meta, p.text2)
            }
            reason
        case .cancel:
            reason
            if let impact = sheet.impact { WorkflowImpactCard(impact: impact) }
        case .hide, .restore:
            if let answer = sheet.visibility {
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    WorkflowFormLine("\(answer.taskCount) tasks · \(answer.liveTurns) running", .meta, p.text2)
                    ForEach(Array(answer.blockers.enumerated()), id: \.offset) { _, blocker in
                        WorkflowFormLine("• \(blocker.message)", .meta, p.text2)
                    }
                }
            }
        case .pause, .resume:
            reason
        }
    }

    @ViewBuilder private var reason: some View {
        if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
    }
}

/// "What this action will do": each task of the check with the status it gets and what holds it back.
/// The answer also holds the other tasks of the workflow. The action does nothing to those.
struct WorkflowImpactCard: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let impact: WorkflowImpactDto

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("What this action will do", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            if !impact.countsByState.isEmpty { WorkflowFormLine(WorkflowUx.countsLine(impact.countsByState), .meta, p.text2) }
            if !impact.acceptedRetained.isEmpty {
                WorkflowFormLine("\(impact.acceptedRetained.count) accepted results are kept.", .meta, p.text2)
            }
            if !impact.workersToStop.isEmpty {
                WorkflowFormLine("Workers to stop: " + impact.workersToStop.map { $0.name ?? "a worker" }.joined(separator: ", "), .meta, p.warn)
            }
            ForEach(impact.tasks.filter(\.selected)) { row($0) }
        }
        .padding(LSpace.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(p.surface, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
    }

    private func row(_ task: WorkflowImpactTaskDto) -> some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: LSpace.s))
        return VStack(alignment: .leading, spacing: 2) {
            layout {
                WorkflowFormLine(task.title, .body, p.text).frame(maxWidth: .infinity, alignment: .leading)
                LTag(WorkflowUx.words(task.resultingStatus), tint: tint(task.resultingStatus), wraps: true)
            }
            if let refusal = task.refusal { WorkflowFormLine(refusal.message, .meta, p.danger) }
            ForEach(Array(task.blockers.enumerated()), id: \.offset) { _, blocker in
                WorkflowFormLine(blocker.message, .meta, p.text2)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func tint(_ status: String) -> Color? {
        switch WorkflowUx.impactTone(status) {
        case nil: nil
        case .good: p.ok
        case .bad: p.danger
        }
    }
}

/// A row with a tick box; the whole row is the button. A row that is off says why.
struct WorkflowTickRow: View {
    @Environment(\.palette) private var p
    let title: String
    let note: String?
    let on: Bool
    var enabled = true
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: on ? "checkmark.square.fill" : "square")
                    .foregroundStyle(on ? p.accent : p.muted)
                    .ltype(.title)
                VStack(alignment: .leading, spacing: 2) {
                    WorkflowFormLine(title, .body, enabled ? p.text : p.muted)
                    if let note { WorkflowFormLine(note, .meta, p.text2) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.vertical, 10)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        // The plain style of iOS dims a row that is off, and then its reason is hard to read.
        .buttonStyle(.lRow)
        .disabled(!enabled)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([title, note].compactMap { $0 }.joined(separator: ", "))
        .accessibilityValue(on ? "Ticked" : "Not ticked")
        .accessibilityAddTraits(.isButton)
    }
}

/// Text of a sheet that goes to more lines and is never cut.
struct WorkflowFormLine: View {
    let text: String
    let type: LType
    let color: Color

    init(_ text: String, _ type: LType, _ color: Color) {
        self.text = text
        self.type = type
        self.color = color
    }

    var body: some View {
        Text(text).ltype(type).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }
}

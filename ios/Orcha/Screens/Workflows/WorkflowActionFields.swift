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
                        WorkflowTickRow(title: task.title, note: WorkflowUx.startNote(task, in: sheet.page.detail), on: sheet.isPicked(task),
                                        enabled: sheet.canTick(task) || sheet.isPicked(task)) { sheet.toggle(task) }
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
        case .finish:
            WorkflowFinishFields(sheet: sheet)
        case .reviewRound, .addTasks, .importTasks, .move, .settings, .transferOwner:
            EmptyView()
        }
    }

    @ViewBuilder private var reason: some View {
        if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
    }
}

/// The fields of an action of one task, over the Check button.
struct WorkflowTaskFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowTaskActionModel

    var body: some View {
        switch sheet.action {
        case .prepare:
            WorkflowTextField(label: "Done when", text: $sheet.doneWhen)
            if !sheet.task.kind.hasNoAgent { picker("Assignee") }
        case .retry:
            reason
            if !sheet.task.kind.hasNoAgent { picker("Reassign for this attempt (optional)", keep: "Keep the current assignment") }
        case .release:
            if !sheet.releasable.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    WorkflowFormLine("Holds to release", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                    WorkflowFormCard {
                        ForEach(sheet.releasable, id: \.self) { hold in
                            if hold != sheet.releasable.first { LDivider() }
                            WorkflowTickRow(title: WorkflowUx.holdLabel(hold, of: sheet.task), note: nil,
                                            on: sheet.holds.contains(hold)) { sheet.toggle(hold) }
                                .padding(.horizontal, LSpace.m)
                        }
                    }
                }
            }
            reason
            if let impact = sheet.impact { WorkflowImpactCard(impact: impact) }
        case .releaseLostWorker:
            reason
            WorkflowFormCard {
                WorkflowTickRow(title: "I understand the worker may still be running", note: nil,
                                on: sheet.riskAccepted) { sheet.riskAccepted.toggle() }
                    .padding(.horizontal, LSpace.m)
            }
            if let wait = WorkflowUx.releaseWait(sheet.task) { WorkflowFormLine(wait, .meta, p.muted) }
        case .hold, .stop, .reissueStop, .withdraw, .withdrawEvidence:
            reason
        case .dependencies:
            WorkflowPrerequisitePicker(sheet: sheet)
        case .submitOutsideResult:
            WorkflowFormLine("Done when: \(sheet.task.definitionOfDone)", .meta, p.text2)
            WorkflowTextField(label: "Result", text: $sheet.result, lines: 3...12)
            WorkflowTextField(label: "Evidence", text: $sheet.evidence)
            WorkflowTextField(label: "Produced by (optional)", text: $sheet.producedBy, lines: 1...4)
        case .addEvidence:
            WorkflowTextField(label: "Evidence", text: $sheet.evidence, lines: 3...12)
        }
    }

    @ViewBuilder private var reason: some View {
        if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
    }

    private func picker(_ label: String, keep: String? = nil) -> some View {
        WorkflowAgentPicker(label: label, agents: WorkflowUx.assignees(model.snapshot?.agents ?? [], me: model.humanId),
                            keep: keep, chosen: $sheet.assignee)
    }
}

/// One agent out of a list. With `keep` the first row chooses nobody.
struct WorkflowAgentPicker: View {
    @Environment(\.palette) private var p
    let label: String
    /// The new task that this is a field of: the label is then the one of a field, and VoiceOver says the task too.
    var task: String?
    let agents: [AgentDto]
    var keep: String?
    @Binding var chosen: String?

    var body: some View {
        if let task {
            VStack(alignment: .leading, spacing: 6) {
                WorkflowFieldLabel(label)
                list
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("\(task), \(label.lowercased())")
        } else {
            VStack(alignment: .leading, spacing: 6) {
                WorkflowFormLine(label, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                list
            }
        }
    }

    private var list: some View {
        WorkflowFormCard {
            if let keep { row(keep, nil) }
            ForEach(agents) { agent in
                if keep != nil || agent.id != agents.first?.id { LDivider() }
                row(agent.alias, agent.id)
            }
        }
    }

    private func row(_ name: String, _ id: String?) -> some View {
        WorkflowRadioRow(title: name, on: chosen == id, inset: LSpace.m) { chosen = id }
    }
}

/// One choice out of a list; the whole row is the button.
struct WorkflowRadioRow: View {
    @Environment(\.palette) private var p
    let title: String
    /// What VoiceOver says when it is not the title.
    var spoken: String?
    var note: String?
    var danger = false
    /// The note says why.
    var off = false
    let on: Bool
    var inset: CGFloat = 0
    let choose: () -> Void

    var body: some View {
        Button(action: choose) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: on ? "largecircle.fill.circle" : "circle")
                    .foregroundStyle(on ? p.accent : p.muted)
                    .ltype(.title)
                VStack(alignment: .leading, spacing: 2) {
                    WorkflowFormLine(title, .body, off ? p.text2 : danger ? p.danger : p.text)
                    if let note { WorkflowFormLine(note, .meta, p.text2) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.vertical, 10)
            .padding(.horizontal, inset)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.lRow)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([spoken ?? title, note].compactMap { $0 }.joined(separator: ". "))
        .accessibilityAddTraits(on ? [.isButton, .isSelected] : .isButton)
        // Last, or VoiceOver does not say that the row is off.
        .disabled(off)
    }
}

/// Rows of choices with a border.
struct WorkflowFormCard<Content: View>: View {
    @Environment(\.palette) private var p
    @ViewBuilder let content: Content

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        VStack(spacing: 0) { content }
            .background(p.surface, in: shape)
            .overlay(shape.strokeBorder(p.border, lineWidth: 1))
            .clipShape(shape)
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
                LTag(WorkflowUx.words(WorkflowUx.resultingStatus(task)), tint: tint(WorkflowUx.resultingStatus(task)), wraps: true)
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
    /// What the tick waits for, or nil.
    var waits: String?
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: on ? "checkmark.square.fill" : "square")
                    .foregroundStyle(on ? p.accent : p.muted)
                    .ltype(.title)
                    .opacity(waits == nil ? 1 : 0)
                    .overlay { if waits != nil { ProgressView() } }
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
        .accessibilityValue(waits ?? (on ? "Ticked" : "Not ticked"))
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

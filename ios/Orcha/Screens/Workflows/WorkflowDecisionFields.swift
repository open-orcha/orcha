import SwiftUI

/// The fields of an owner decision: what came back, the choices with their consequence, and what the
/// choice needs.
struct WorkflowDecisionFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    /// Minus is lower than plus: one frame gives both buttons the same size, also at the largest text.
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 20
    @Bindable var sheet: WorkflowDecisionModel

    var body: some View {
        let decision = sheet.decision
        VStack(alignment: .leading, spacing: LSpace.m) {
            if let title = decision.cardsTitle { heading(title) }
            ForEach(Array(decision.cards(previous: sheet.previous).enumerated()), id: \.offset) { _, card in
                self.card(card.title, card.lines)
            }
            if let line = decision.stepLine { WorkflowFormLine(line, .body, p.text2) }
            VStack(spacing: LSpace.s) {
                ForEach(decision.choices, id: \.self) { choice in
                    WorkflowRadioRow(title: decision.label(choice, extra: sheet.extra), note: decision.consequence(choice),
                                     danger: choice == .stop, off: decision.offReason(choice) != nil, on: sheet.choice == choice,
                                     inset: LSpace.m) { sheet.choice = choice }
                        .background(p.surface, in: shape)
                        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
                }
            }
            switch sheet.choice {
            case .raiseLimit: rounds(decision)
            case .reassign:
                WorkflowAgentPicker(label: decision.workerPicker, agents: WorkflowUx.assignees(model.snapshot?.agents ?? [], me: model.humanId),
                                    chosen: $sheet.assignee)
            case .pick: outcomes(decision)
            case .accept, .resume, .stop, nil: EmptyView()
            }
            if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
        }
        .task(id: sheet.roundKey) { await sheet.readRound() }
    }

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous) }

    private func heading(_ text: String) -> some View {
        WorkflowFormLine(text, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
    }

    private func card(_ title: String, _ lines: [String]) -> some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine(title, .bodyEmph, p.text)
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in WorkflowFormLine(line, .meta, p.text2) }
        }
        .padding(LSpace.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(p.surface2, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
        .accessibilityElement(children: .combine)
    }

    private func rounds(_ decision: WorkflowDecisionCase) -> some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: LSpace.s))
            : AnyLayout(HStackLayout(spacing: LSpace.s))
        return layout {
            WorkflowFormLine("More rounds", .body, p.text).frame(maxWidth: .infinity, alignment: .leading)
            HStack(spacing: LSpace.m) {
                step("minus", -1, decision)
                WorkflowFormLine("\(sheet.extra)", .bodyEmph, p.text)
                step("plus", 1, decision)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("More rounds")
        .accessibilityValue("\(sheet.extra)")
        .accessibilityAdjustableAction { sheet.more($0 == .increment ? 1 : -1) }
    }

    private func step(_ icon: String, _ by: Int, _ decision: WorkflowDecisionCase) -> some View {
        Button { sheet.more(by) } label: { Image(systemName: icon).frame(minWidth: side, minHeight: side) }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(!decision.mayAllow(sheet.extra + by))
    }

    private func outcomes(_ decision: WorkflowDecisionCase) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            heading("Outcome")
            ForEach(decision.outcomes, id: \.self) { name in
                let line = WorkflowUx.outcomeSentence(name, of: decision.task) { id in sheet.page.detail?.tasks.first { $0.id == id }?.title }
                WorkflowRadioRow(title: line, spoken: WorkflowUx.spokenRoute(line), on: sheet.outcome == name) { sheet.outcome = name }
            }
        }
    }
}

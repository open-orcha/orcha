import SwiftUI

/// The fields of "Record review outcome": the sequence, the review, what it reviewed with its saved
/// evidence, the outcome, and maybe two new tasks.
struct WorkflowReviewRoundFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowReviewRoundModel

    var body: some View {
        if let w = sheet.page.detail {
            VStack(alignment: .leading, spacing: LSpace.m) {
                part("Review sequence") {
                    choice("New review sequence", on: sheet.sequence == nil) { sheet.choose(nil) }
                    ForEach(WorkflowUx.reviewSequences(w)) { sequence in
                        let title = w.tasks.first { $0.id == sequence.review }?.title ?? "Review sequence"
                        choice("\(title) — round \(sequence.round)", on: sheet.sequence?.id == sequence.id) { sheet.choose(sequence) }
                    }
                }
                part("Review task") {
                    if sheet.sequence != nil {
                        WorkflowFormLine(sheet.review?.title ?? "", .body, p.text2)
                    } else {
                        ForEach(w.tasks) { task in choice(task.title, on: sheet.review?.id == task.id) { sheet.chooseReview(task.id) } }
                    }
                }
                part("Task that was reviewed") {
                    ForEach(w.tasks) { task in choice(task.title, on: sheet.reviewed?.id == task.id) { sheet.chooseReviewed(task.id) } }
                    if let reviewed = sheet.reviewed { evidence(reviewed).id(reviewed.id) }
                }
                part("Review outcome") {
                    ForEach(WorkflowUx.ReviewOutcome.allCases, id: \.self) { outcome in
                        choice(outcome.label, on: sheet.outcome == outcome) { sheet.outcome = outcome }
                    }
                    if sheet.outcome == .changes {
                        WorkflowTickRow(title: "Add a fresh correction and follow-up review together", note: nil, on: sheet.pair) { sheet.pair.toggle() }
                    }
                }
                if sheet.addsPair {
                    newTask("Correction task", $sheet.correction, note: "Depends on acceptance of the current review report. Task autonomy OFF.")
                    newTask("Follow-up review task", $sheet.next, note: "Depends on acceptance of the correction. Task autonomy OFF.")
                }
            }
        }
    }

    private func part(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            WorkflowFormLine(title, .bodyEmph, p.text).accessibilityAddTraits(.isHeader).padding(.bottom, LSpace.xs)
            content()
        }
    }

    private func choice(_ title: String, on: Bool, _ choose: @escaping () -> Void) -> some View {
        WorkflowRadioRow(title: title, on: on, choose: choose)
    }

    private func evidence(_ reviewed: WorkflowTaskModel) -> some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            if let error = reviewed.evidenceError {
                Banner(kind: .warn, text: error, action: "Retry") { Task { await reviewed.readEvidence() } }
            } else if sheet.sets == nil {
                WorkflowFormLine("Loading saved evidence…", .meta, p.muted)
            }
            if sheet.sets?.isEmpty == true { WorkflowFormLine("This task has no saved evidence to review.", .meta, p.muted) }
            ForEach(sheet.sets ?? []) { set in
                let on = sheet.evidenceId == set.id
                Button { sheet.evidenceId = set.id } label: {
                    HStack(alignment: .top, spacing: 10) {
                        Image(systemName: on ? "largecircle.fill.circle" : "circle")
                            .foregroundStyle(on ? p.accent : p.muted)
                            .ltype(.title)
                            .padding(.top, 10)
                        WorkflowEvidenceCard(set: set, current: set.id == reviewed.evidence?.currentSetId)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.lRow)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(on ? [.isButton, .isSelected] : .isButton)
            }
        }
        .padding(.top, LSpace.xs)
        .task(id: reviewed.evidenceKey) { await reviewed.readEvidence() }
    }

    private func newTask(_ title: String, _ task: Binding<WorkflowReviewRoundModel.NewTask>, note: String) -> some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            WorkflowFormLine(title, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            WorkflowTextField(label: "Title", text: task.title, lines: 1...8)
            WorkflowTextField(label: "Done when", text: task.doneWhen)
            WorkflowAgentPicker(label: "Assignee", task: title, agents: (model.snapshot?.agents ?? []).filter { $0.kind != "human" }, chosen: task.assignee)
            WorkflowFormLine(note, .meta, p.muted)
        }
    }
}

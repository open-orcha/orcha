import SwiftUI

/// The fields of "Review result", over the Review decision button: what done means, the saved
/// evidence, the outcome of the step with its findings, and the decision.
struct WorkflowReviewFields: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    @Bindable var sheet: WorkflowResultReviewModel

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            VStack(alignment: .leading, spacing: LSpace.xs) {
                WorkflowFormLine("Done when: \(sheet.task.definitionOfDone)", .body, p.text2)
                WorkflowFormLine("Work revision \(sheet.task.workRevision)", .meta, p.text2)
            }
            evidence
            if sheet.showsOutcomes { outcomes }
            VStack(alignment: .leading, spacing: 0) {
                heading("Decision")
                WorkflowRadioRow(title: "Accept result — the result counts toward the workflow.",
                                 on: sheet.decision == .accept) { sheet.choose(.accept) }
                WorkflowRadioRow(title: "Request changes — the task goes back with your note.",
                                 on: sheet.decision == .reject) { sheet.choose(.reject) }
            }
            if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
            if sheet.showsOutcomes, let preview = sheet.preview { card(preview) }
        }
        .task(id: sheet.reader.evidenceKey) { await sheet.reader.readEvidence() }
    }

    private func heading(_ text: String) -> some View {
        WorkflowFormLine(text, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
    }

    @ViewBuilder private var evidence: some View {
        if let error = sheet.reader.evidenceError { Banner(kind: .warn, text: error) }
        if let warning = sheet.evidenceWarning { Banner(kind: .warn, text: warning) }
        ForEach(sheet.reader.evidence?.sets.prefix(3) ?? []) { WorkflowEvidenceCard(set: $0, current: $0.id == sheet.current?.id) }
        if sheet.saved != nil {
            WorkflowTickRow(title: "Use current saved evidence", note: nil, on: sheet.usesEvidence) { sheet.toggleEvidence() }
        }
    }

    @ViewBuilder private var outcomes: some View {
        VStack(alignment: .leading, spacing: 0) {
            heading("Outcome")
            if let reported = sheet.task.reportedOutcome {
                WorkflowFormLine(WorkflowUx.reportedLine(reported, canChange: sheet.canReport), .body, p.text2)
                    .padding(.top, LSpace.xs)
            } else if !sheet.canReport {
                WorkflowFormLine("Waiting for the assigned reviewer to report an outcome.", .meta, p.muted)
            }
            if sheet.canReport {
                ForEach(sheet.task.outcomes, id: \.name) { outcome in
                    let line = WorkflowUx.outcomeSentence(outcome.name, of: sheet.task, titleOf: title)
                    WorkflowRadioRow(title: line, spoken: WorkflowUx.spokenRoute(line),
                                     on: sheet.decision == .outcome && sheet.outcome == outcome.name) {
                        sheet.choose(.outcome, outcome: outcome.name)
                    }
                }
            }
        }
        if sheet.canReport {
            VStack(alignment: .leading, spacing: LSpace.s) {
                heading("Findings")
                ForEach($sheet.findings) { $finding in
                    let number = (sheet.findings.firstIndex { $0.id == finding.id } ?? 0) + 1
                    let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
                        : AnyLayout(HStackLayout(alignment: .bottom, spacing: LSpace.xs))
                    layout {
                        WorkflowTextField(label: "Finding \(number)", text: $finding.text)
                        Button { sheet.findings.removeAll { $0.id == finding.id } } label: {
                            WorkflowButtonLabel("Remove", wide: false).foregroundStyle(p.accent)
                        }
                        .buttonStyle(LButtonStyle(kind: .ghost))
                        .accessibilityLabel("Remove finding \(number)")
                    }
                }
                Button { sheet.addFinding() } label: { WorkflowButtonLabel("Add finding", wide: typeSize.isAccessibilitySize) }
                    .buttonStyle(LButtonStyle())
                WorkflowFormLine("Reporting an outcome cannot change the success criteria.", .meta, p.muted)
            }
        }
    }

    private func card(_ preview: WorkflowRoutingPreviewDto) -> some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        return VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine(preview.message, .body, p.text)
            ForEach(Array(WorkflowUx.previewLines(preview, titleOf: title).enumerated()), id: \.offset) { _, line in
                WorkflowFormLine(line.text, .meta, line.warn ? p.warn : p.text2)
            }
        }
        .padding(LSpace.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(p.surface2, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
        .accessibilityElement(children: .combine)
    }

    private func title(_ id: String?) -> String? { sheet.page.detail?.tasks.first { $0.id == id }?.title }
}

/// The list in the place of the four parts of the page: what needs the person's input.
struct WorkflowInputList: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let items: [WorkflowUx.InputItem]
    let open: (WorkflowUx.InputItem) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine(WorkflowUx.inputTitle(items.count), .headline, p.text).accessibilityAddTraits(.isHeader)
            WorkflowFormLine(WorkflowUx.inputNote, .meta, p.muted)
        }
        .workflowRow()
        ForEach(items) { item in
            Button { open(item) } label: { row(item) }.buttonStyle(.plain).workflowRow()
        }
    }

    private func row(_ item: WorkflowUx.InputItem) -> some View {
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: LSpace.xs))
            : AnyLayout(HStackLayout(spacing: LSpace.s))
        return LCard {
            layout {
                LTag(item.kind.label, wraps: true)
                VStack(alignment: .leading, spacing: 2) {
                    WorkflowFormLine(item.title, .body, p.text)
                    if !item.from.isEmpty { WorkflowFormLine(item.from, .meta, p.text2) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([item.kind.label, item.title, item.from].filter { !$0.isEmpty }.joined(separator: ", "))
    }
}

/// "Verify" in a list (Android: `WorkspaceScreen.kt`). Finished work of a workflow task is reviewed in
/// its workflow. Until the server says that the task is in no workflow, the verify sheet does not show.
struct VerifyTaskSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let task: TaskDto
    var late: ((String) -> Void)?

    var body: some View {
        Group {
            switch model.workflows.membership(of: task.id) {
            case .none: VerifySheet(task: task, late: late)
            case .checking: waiting { WorkflowFormLine(WorkflowUx.checkingTask, .meta, p.muted) }
            case let .failed(message):
                waiting { Banner(kind: .warn, text: WorkflowUx.checkFailed(message), action: "Try again") { Task { await check() } } }
            case .member: Color.clear
            }
        }
        .task { await check() }
        .onChange(of: model.workflows.membership(of: task.id).workflow?.id, initial: true) { _, workflow in
            guard workflow != nil else { return }
            dismiss()
            model.reviewInWorkflow(task)
        }
    }

    private func check() async { await model.workflows.check(task.id, in: model.selectedContainer) }

    private func waiting(@ViewBuilder _ content: () -> some View) -> some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollView { content().frame(maxWidth: .infinity, alignment: .leading).padding(LSpace.l) }
                    .background(p.surface)
            }
            .navigationTitle("Verify task")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.surface, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}

extension AppModel {
    /// Opens the review of a workflow task in the Workflows tab. False when the task is in no
    /// workflow, or when that is not known yet.
    @discardableResult
    func reviewInWorkflow(_ task: TaskDto) -> Bool {
        guard let workflow = workflows.membership(of: task.id).workflow else { return false }
        openWorkflows(at: WorkflowPlace(id: workflow.id, task: task.id, reviews: true))
        return true
    }

    /// The answer to a plan, from the page of its workflow: the page is read again and says what was
    /// saved. nil when it is saved, else why not.
    func decidePlan(_ task: TaskDto, approve: Bool, reason: String?, on page: WorkflowPageModel) async -> String? {
        guard let project = selectedContainer, let actor = project.humanAgentId else { return WorkflowSaves.noHuman }
        do {
            try await api.decidePlan(project.baseUrl, task.id, actor: actor, approve: approve, reason: reason,
                                     target: task.ownerId ?? task.createdByAgentId)
        } catch {
            return friendly(error)
        }
        await refresh()
        page.saves.say(.init(approve ? "Plan approved" : "Plan sent back"))
        Task { await page.refresh() }
        return nil
    }
}

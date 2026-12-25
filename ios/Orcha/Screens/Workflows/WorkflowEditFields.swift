import SwiftUI

/// The fields of "Workflow settings".
struct WorkflowSettingsFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowSettingsModel

    var body: some View {
        WorkflowTextField(label: "Title", text: $sheet.name, lines: 1...6)
        WorkflowTextField(label: "Goal", text: $sheet.goal)
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("Run tasks", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            WorkflowFormCard {
                WorkflowRadioRow(title: "One task at a time", on: sheet.mode == "serial", inset: LSpace.m) { sheet.mode = "serial" }
                LDivider()
                WorkflowRadioRow(title: "Independent tasks together", on: sheet.mode == "parallel", inset: LSpace.m) { sheet.mode = "parallel" }
            }
        }
        WorkflowNumberField(label: "Task limit", text: $sheet.taskLimit)
        WorkflowNumberField(label: "Round limit", text: $sheet.roundLimit)
        if sheet.countsTurns { WorkflowNumberField(label: "Agent-turn allowance", text: $sheet.turns) }
        WorkflowTextField(label: "Reason", text: $sheet.reason)
        VStack(alignment: .leading, spacing: 0) {
            WorkflowFormLine("Objectives", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            let objectives = sheet.page.detail?.objectives ?? []
            if objectives.isEmpty {
                WorkflowFormLine("No objectives were added to this workflow.", .meta, p.muted).padding(.top, LSpace.xs)
            }
            ForEach(objectives) { objective in
                WorkflowLinkButton("Edit objective: \(objective.title)") { sheet.edit(objective) }
            }
        }
    }
}

/// The fields of "Edit objective", with the criteria now and after the save.
struct WorkflowObjectiveFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowObjectiveModel

    var body: some View {
        WorkflowTextField(label: "Objective title", text: $sheet.name, lines: 1...6)
        WorkflowTextField(label: "Objective done when", text: $sheet.criteria)
        WorkflowTextField(label: "Reason for changing objective", text: $sheet.reason)
        VStack(alignment: .leading, spacing: LSpace.xs) {
            WorkflowFormLine("Current: \(sheet.current)", .meta, p.text2)
            WorkflowFormLine("Proposed: \(sheet.criteria.trimmingCharacters(in: .whitespacesAndNewlines))", .meta, p.text)
        }
    }
}

/// The other people of the project, and a reason.
struct WorkflowTransferFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowTransferModel

    var body: some View {
        let people = (model.snapshot?.agents ?? []).filter { $0.kind == "human" && $0.id != sheet.page.detail?.ownerHumanId }
        if people.isEmpty {
            WorkflowFormLine("No other human in this project can own it.", .body, p.muted)
        } else {
            WorkflowFormCard {
                ForEach(people) { person in
                    if person.id != people.first?.id { LDivider() }
                    WorkflowRadioRow(title: person.alias, on: sheet.owner == person.id, inset: LSpace.m) { sheet.owner = person.id }
                }
            }
        }
        WorkflowTextField(label: "Reason (optional)", text: $sheet.reason)
    }
}

/// The tasks to move, and where they go.
struct WorkflowMoveFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowMoveModel

    var body: some View {
        let tasks = sheet.page.detail?.tasks ?? []
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("Tasks to move", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            WorkflowFormCard {
                ForEach(tasks) { task in
                    if task.id != tasks.first?.id { LDivider() }
                    WorkflowTickRow(title: task.title, note: nil, on: sheet.picked.contains(task.id)) { sheet.toggle(task.id) }
                        .padding(.horizontal, LSpace.m)
                }
            }
        }
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("Move to", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            WorkflowFormCard {
                WorkflowRadioRow(title: "No workflow (standalone tasks)", on: sheet.destination == nil, inset: LSpace.m) { sheet.destination = nil }
                ForEach(sheet.destinations) { workflow in
                    LDivider()
                    WorkflowRadioRow(title: workflow.title, on: sheet.destination == workflow.id, inset: LSpace.m) { sheet.destination = workflow.id }
                }
            }
        }
        WorkflowTextField(label: "Reason", text: $sheet.reason)
    }
}

/// "Edit prerequisites": the other tasks of the workflow. A row that is off says why.
struct WorkflowPrerequisitePicker: View {
    @Environment(\.palette) private var p
    let sheet: WorkflowTaskActionModel

    var body: some View {
        let others = (sheet.page.detail?.tasks ?? []).filter { $0.id != sheet.task.id }
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("\(sheet.prerequisites.count) of \(WorkflowUx.mostPrerequisites) prerequisites", .meta, p.text2)
            if !others.isEmpty {
                WorkflowFormCard {
                    ForEach(others) { other in
                        let on = sheet.isPrerequisite(other), reason = sheet.prerequisiteReason(other)
                        if other.id != others.first?.id { LDivider() }
                        WorkflowTickRow(title: other.title, note: on ? "\(sheet.task.title) will wait for \(other.title) to be accepted." : reason,
                                        on: on, enabled: on || reason == nil) { sheet.togglePrerequisite(other) }
                            .padding(.horizontal, LSpace.m)
                    }
                }
            }
        }
    }
}

/// "Add new tasks": one card for each draft, then what the save adds.
struct WorkflowAddTasksFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowAddTasksModel

    private var agents: [AgentDto] { (model.snapshot?.agents ?? []).filter { $0.kind != "human" } }

    var body: some View {
        ForEach($sheet.drafts) { $draft in
            card($draft, number: (sheet.drafts.firstIndex { $0.id == draft.id } ?? 0) + 1)
        }
        if sheet.drafts.count < WorkflowAddTasksModel.most { WorkflowLinkButton("Add task summary") { sheet.add() } }
        if !sheet.drafts.isEmpty {
            VStack(alignment: .leading, spacing: LSpace.xs) {
                WorkflowFormLine("\(WorkflowUx.count(sheet.drafts.count, "new task")) will join this workflow atomically. Existing progress may decrease as scope grows; goal acceptance will need review.", .meta, p.text2)
                ForEach(sheet.drafts) { draft in
                    WorkflowFormLine(sheet.summary(draft) { id in agents.first { $0.id == id }?.alias }, .meta, p.text2)
                }
            }
        }
    }

    private func card(_ draft: Binding<WorkflowUx.NewTaskDraft>, number: Int) -> some View {
        let task = draft.wrappedValue, choices = sheet.choices(for: task), kind = task.type.kind
        return LCard {
            VStack(alignment: .leading, spacing: LSpace.m) {
                WorkflowFormLine(kind.hasNoAgent ? "Draft" : "Draft · Autonomy OFF", .micro, p.muted)
                if sheet.hasStepTypes {
                    WorkflowStepTypePicker(type: draft.type, name: "New task \(number)") { sheet.choose($0, qa: $1, for: task.id) }
                }
                WorkflowTextField(label: "New task \(number)", text: draft.title, lines: 1...6)
                WorkflowTextField(label: "Done when", text: draft.doneWhen)
                if kind == .watch { WorkflowWatchFields(type: draft.type) }
                if !kind.hasNoAgent {
                    WorkflowAgentPicker(label: "Assignee", task: "New task \(number)", agents: agents, keep: kind == .qa ? "Your QA agent" : "Keep the current assignment", chosen: draft.assignee)
                }
                if !choices.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        WorkflowFieldLabel("Depends on")
                        WorkflowFormCard {
                            ForEach(choices, id: \.id) { other in
                                let reason = WorkflowUx.newTaskReason(sheet.drafts, task, other.id)
                                if other.id != choices.first?.id { LDivider() }
                                WorkflowTickRow(title: other.title, note: reason, on: task.dependsOn.contains(other.id), enabled: reason == nil) {
                                    sheet.toggle(other.id, for: task.id)
                                }
                                .padding(.horizontal, LSpace.m)
                            }
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityLabel("New task \(number), depends on")
                }
                WorkflowTextField(label: "Instructions (optional)", text: draft.instructions)
                if sheet.hasDependents(task) {
                    Button {} label: { WorkflowButtonLabel("Change dependents first", wide: false) }
                        .buttonStyle(LButtonStyle(kind: .ghost, outlineWhenOff: true))
                        .disabled(true)
                        .accessibilityLabel("Remove new task \(number): change dependents first")
                } else {
                    WorkflowLinkButton("Remove new task \(number)") { sheet.remove(task) }
                }
            }
        }
    }
}

/// "Add existing tasks": search, the picked tasks, the whole group, and each finished result.
struct WorkflowImportFields: View {
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowImportModel

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            LSearchField("Find an existing task", text: $sheet.search)
            WorkflowFormLine("Search runs on the server and shows up to five matches. Embodent checks membership, workers and the whole connected dependency group before saving.", .meta, p.text2)
        }
        .task(id: sheet.searchKey) {
            try? await Task.sleep(for: .milliseconds(200))
            if !Task.isCancelled { await sheet.find() }
        }
        if !sheet.selection.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                WorkflowFormLine("Selected tasks", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                list(sheet.selection)
            }
        }
        if !sheet.others.isEmpty { list(sheet.others) }
        if let error = sheet.searchError { Banner(kind: .danger, text: error) }
        if let line = sheet.noMatch { WorkflowFormLine(line, .body, p.muted) }
        if let preview = sheet.preview {
            group(preview)
            if !sheet.deadReleases.isEmpty {
                WorkflowLinkButton("Some saved start choices are no longer available. Remove unavailable start choices") { sheet.removeDeadReleases() }
            }
            ForEach(preview.taskImpacts.filter(\.requiresAcceptance)) { WorkflowImportReviewCard(sheet: sheet, task: $0) }
        }
    }

    private func list(_ tasks: [WorkflowImportModel.Choice]) -> some View {
        WorkflowFormCard {
            ForEach(tasks) { task in
                let on = sheet.picked.contains(task.id)
                if task.id != tasks.first?.id { LDivider() }
                WorkflowTickRow(title: task.title, note: sheet.note(task), on: on, enabled: on || sheet.canPick(task)) { sheet.toggle(task.id) }
                    .padding(.horizontal, LSpace.m)
            }
        }
    }

    private func group(_ preview: WorkflowPreviewDto) -> some View {
        let count = Set(preview.selectedTaskIds + preview.requiredTaskIds).count
        return LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                WorkflowFormLine("Review the complete task group", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                WorkflowFormLine("\(WorkflowUx.count(count, "task")) in the connected group. Threads, results and assignments stay with their tasks. "
                    + (sheet.release.isEmpty ? "No work starts from this save; holds remain in place."
                        : "Selected tasks may start when ready after saving. Human holds, prerequisites and turn rules still apply."), .meta, p.text2)
                ForEach(preview.taskImpacts) { task in row(task) }
                ForEach(Array(preview.blockers.enumerated()), id: \.offset) { _, blocker in WorkflowFormLine("• \(blocker.message)", .meta, p.text2) }
                if !sheet.missing.isEmpty {
                    WorkflowFormLine("Adding your selection also requires \(WorkflowUx.count(sheet.missing.count, "related task")). Nothing has been added.", .body, p.text)
                    WorkflowLinkButton("Include the whole group and review again") { sheet.includeGroup() }
                }
            }
        }
    }

    private func row(_ task: WorkflowPreviewDto.ImportTask) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            VStack(alignment: .leading, spacing: 2) {
                WorkflowFormLine(task.title, .body, p.text)
                WorkflowFormLine(WorkflowUx.importState(task), .meta, p.text2)
                if let hold = task.humanHoldReason { WorkflowFormLine("Hold retained: \(hold)", .meta, p.text2) }
                if task.requiresAcceptance {
                    WorkflowFormLine("This finished task needs explicit review of its exact saved result before import.", .meta, p.text2)
                }
            }
            .accessibilityElement(children: .combine)
            let on = sheet.release.contains(task.id)
            if sheet.canRelease || on {
                let off = !sheet.canRelease || !task.releasable || !task.eligible
                WorkflowTickRow(title: "Start this task when it is ready: \(task.title)",
                                note: off ? "Starting this task from import is unavailable in this preview." : nil,
                                on: on, enabled: on || (!off && sheet.picked.contains(task.id))) { sheet.toggleRelease(task.id) }
            }
        }
    }
}

/// The saved result of a finished task: the person says why it is good and accepts exactly this one.
private struct WorkflowImportReviewCard: View {
    @Environment(\.palette) private var p
    let sheet: WorkflowImportModel
    let task: WorkflowPreviewDto.ImportTask

    var body: some View {
        let review = sheet.review(task), available = WorkflowUx.hasResult(task)
        LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                WorkflowFormLine("Review finished result: \(task.title)", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                WorkflowFormLine("This accepts the exact saved result while adding the task. It does not finish the workflow.", .meta, p.text2)
                WorkflowFormLine("Done when: " + (WorkflowUx.isBlank(task.definitionOfDone) ? "No completion criteria recorded" : task.definitionOfDone), .meta, p.text2)
                if let text = task.description { WorkflowFormLine(text, .meta, p.text2) }
                if let text = task.resultText { WorkflowFormLine(text, .body, p.text) }
                if let at = task.completedAt { WorkflowFormLine("Completed: " + at.prefix(16).replacingOccurrences(of: "T", with: " "), .meta, p.text2) }
                if available {
                    WorkflowTextField(label: "Why this result satisfies \(task.title)",
                                      text: Binding { review?.why ?? "" } set: { if $0 != review?.why ?? "" { sheet.explain(task, $0) } })
                } else {
                    WorkflowFormLine("The exact saved result is unavailable. Refresh the preview before accepting this import.", .meta, p.text2)
                }
                WorkflowTickRow(title: "I accept this saved result for \(task.title).", note: nil, on: sheet.isAccepted(task),
                                enabled: available && !WorkflowUx.isBlank(review?.why ?? "")) { sheet.toggleAccepted(task) }
                if let review, review.source != WorkflowUx.importSource(task) {
                    WorkflowFormLine("The result or its criteria changed. Read this preview and accept it again.", .meta, p.text2)
                }
            }
        }
    }
}

/// "Workflow membership" of a task in no workflow: a row opens "Add existing tasks" of that workflow.
struct WorkflowMembershipSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let taskId: String

    var body: some View {
        let workflows = model.workflows.openWorkflows
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollView {
                    VStack(alignment: .leading, spacing: LSpace.m) {
                        WorkflowFormLine("This task is not in a workflow.", .body, p.text2)
                        if workflows.isEmpty {
                            WorkflowFormLine("No open workflow is loaded. Open the Workflows tab to load them.", .body, p.muted)
                        } else {
                            WorkflowFormCard {
                                ForEach(workflows) { workflow in
                                    if workflow.id != workflows.first?.id { LDivider() }
                                    row(workflow)
                                }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(LSpace.l)
                }
                .background(p.bg)
            }
            .navigationTitle("Workflow membership")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.bg, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarLeading) { Button("Close") { dismiss() } } }
        }
        .tint(p.accent)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func row(_ workflow: WorkflowDto) -> some View {
        let reason = WorkflowUx.menuReason(workflow, .importTasks, hasHuman: model.humanId != nil)
        return Button {
            dismiss()
            model.openWorkflows(at: WorkflowPlace(id: workflow.id, adds: taskId))
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                WorkflowFormLine("Add to \(workflow.title)", .body, reason == nil ? p.accent : p.text2)
                if let reason { WorkflowFormLine(reason, .meta, p.text2) }
            }
            .padding(.horizontal, LSpace.m)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.lRow)
        .disabled(reason != nil)
    }
}

/// A text that is a button, 44 pt high.
struct WorkflowLinkButton: View {
    @Environment(\.palette) private var p
    let text: String
    let action: () -> Void

    init(_ text: String, action: @escaping () -> Void) {
        self.text = text
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            WorkflowFormLine(text, .bodyEmph, p.accent)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// A whole number under its name. The number pad has no return key, so it has a Done button.
struct WorkflowNumberField: View {
    @Environment(\.palette) private var p
    let label: String
    @Binding var text: String
    @FocusState private var focused: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFieldLabel(label)
            TextField("", text: $text)
                .keyboardType(.numberPad)
                .ltype(.body)
                .foregroundStyle(p.text)
                .focused($focused)
                .padding(LSpace.m)
                .background(p.surface2, in: shape)
                .overlay(shape.strokeBorder(focused ? p.accentLine : p.border, lineWidth: 1))
                .contentShape(shape)
                .onTapGesture { focused = true }
                .accessibilityLabel(label)
                .toolbar {
                    if focused {
                        ToolbarItemGroup(placement: .keyboard) {
                            Spacer()
                            Button("Done") { focused = false }
                        }
                    }
                }
        }
    }
}

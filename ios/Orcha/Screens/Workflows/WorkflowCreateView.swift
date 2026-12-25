import SwiftUI

/// "New workflow" (Android: `WorkflowCreateScreen.kt`): the goal, the steps, then the review by the
/// server and the save. The draft stays while the app is open. Nothing starts from here.
struct WorkflowCreateView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.dismiss) private var dismiss
    @State private var draft: WorkflowCreateDraft
    @State private var asksDiscard = false

    init(draft: WorkflowCreateDraft) { _draft = State(initialValue: draft) }

    private var saves: WorkflowSaves { model.workflows.saves }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    pageLine.id("top")
                    WorkflowFormLine("Draft kept while this app stays open. Nothing starts until you review Start.", .meta, p.muted)
                    WorkflowSaveNotice(saves: saves)
                    switch draft.page {
                    case .goal: WorkflowCreateGoalPage(draft: draft)
                    case .steps: WorkflowCreateStepsPage(draft: draft)
                    case .review: WorkflowCreateReviewPage(draft: draft)
                    }
                }
                .padding(LSpace.l)
            }
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: draft.page) { proxy.scrollTo("top", anchor: .top) }
            // The notice of a save is at the top of the page.
            .onChange(of: saves.operation) { _, next in if next != nil { proxy.scrollTo("top", anchor: .top) } }
        }
        .background(p.bg)
        .safeAreaInset(edge: .bottom, spacing: 0) { bottomBar }
        .workflowNotice(saves, shown: model.workflowsPath.last == .newWorkflow)
        .navigationTitle("New workflow")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        // While a save is on its way or unclear, the person stays here and reads why.
        .navigationBarBackButtonHidden(saves.busy)
        .toolbar {
            if saves.busy {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Workflows", systemImage: "chevron.backward") { saves.say(WorkflowSaves.stillSavingScreen) }
                        .tint(p.muted)
                }
            }
        }
        .alert("Discard this draft?", isPresented: $asksDiscard) {
            Button("Discard", role: .destructive) {
                model.workflows.discard(draft)
                dismiss()
            }
            Button("Keep draft", role: .cancel) {}
        } message: {
            Text("The steps, routes and repeat group you set here are removed. Nothing was saved to the server.")
        }
    }

    private var pageLine: some View {
        WrapLayout {
            ForEach(WorkflowCreateDraft.Page.allCases, id: \.self) { page in
                let here = page == draft.page
                WorkflowFormLine(page.label, here ? .bodyEmph : .meta, here ? p.text : p.muted).padding(.trailing, LSpace.s)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Page \(draft.page.rawValue + 1) of 3, \(draft.page.label.dropFirst(3))")
        .accessibilityAddTraits(.isHeader)
    }

    // MARK: the buttons

    @ViewBuilder private var bottomBar: some View {
        Group {
            if typeSize.isAccessibilitySize {
                VStack(spacing: LSpace.xs) {
                    mainButton
                    HStack(spacing: LSpace.s) {
                        discardButton(wide: true)
                        backButton(wide: true)
                    }
                }
            } else {
                HStack(spacing: LSpace.s) {
                    discardButton(wide: false)
                    backButton(wide: false)
                    mainButton
                }
            }
        }
        .padding(.horizontal, LSpace.l)
        .padding(.vertical, LSpace.s)
        .frame(maxWidth: .infinity)
        .background(alignment: .top) {
            p.surface.overlay(alignment: .top) { LDivider() }.ignoresSafeArea(edges: .bottom)
        }
    }

    private func discardButton(wide: Bool) -> some View {
        Button { asksDiscard = true } label: {
            Text("Discard draft…").ltype(.bodyEmph).foregroundStyle(saves.busy ? p.muted : p.accent)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: !wide, vertical: true)
                .frame(maxWidth: wide ? .infinity : nil, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.lRow)
        .disabled(saves.busy)
    }

    @ViewBuilder private func backButton(wide: Bool) -> some View {
        if let before = WorkflowCreateDraft.Page(rawValue: draft.page.rawValue - 1) {
            Button { draft.page = before } label: { WorkflowButtonLabel("Back", wide: wide) }
                .buttonStyle(LButtonStyle(outlineWhenOff: true))
                .disabled(saves.busy)
        }
    }

    @ViewBuilder private var mainButton: some View {
        switch draft.page {
        case .goal: main("Next", on: draft.goalReady) { draft.page = .steps }
        case .steps: main("Next", on: draft.stepsReady) { draft.page = .review }
        case .review where draft.reviewed:
            main("Save workflow", on: !saves.busy && model.humanId != nil) {
                model.workflows.save(draft) { saved in
                    if model.workflowsPath.last == .newWorkflow { model.workflowsPath.removeLast() }
                    model.workflowsPath.append(.workflow(WorkflowPlace(id: saved.id)))
                }
            }
        case .review:
            main(draft.reviewing ? "Reviewing…" : "Review draft", on: !draft.reviewing && draft.goalReady && draft.stepsReady) {
                Task { await model.workflows.review(draft) }
            }
        }
    }

    private func main(_ title: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { WorkflowButtonLabel(title) }
            .buttonStyle(LButtonStyle(kind: .primary, outlineWhenOff: true))
            .disabled(!on)
    }
}

/// Page 1: the name, the goal, how work runs, and the objectives.
private struct WorkflowCreateGoalPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var draft: WorkflowCreateDraft

    var body: some View {
        WorkflowTextField(label: "Name", text: $draft.title, lines: 1...4)
        WorkflowFormLine("Owner: " + ((model.snapshot?.agents ?? []).first { $0.kind == "human" && $0.id == draft.person }?.alias ?? "you"), .meta, p.text2)
        WorkflowTextField(label: "Goal", text: $draft.goal, lines: 3...10)
        WorkflowFormLine("How work runs", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
        WrapLayout {
            WorkflowPickChip(text: "Serial", on: draft.mode == "serial") { draft.mode = "serial" }
            WorkflowPickChip(text: "Parallel", on: draft.mode == "parallel") { draft.mode = "parallel" }
        }
        WorkflowFormLine(draft.mode == "serial" ? "One task runs at a time, in order." : "Ready tasks can run at the same time.", .meta, p.muted)
        WorkflowFormLine("Objectives (\(draft.objectives.count)/\(WorkflowCreateDraft.mostObjectives))", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
        ForEach($draft.objectives) { $objective in
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    WorkflowTextField(label: "Title", text: $objective.title, lines: 1...6)
                    WorkflowTextField(label: "Done when", text: $objective.doneWhen)
                    WorkflowLinkButton("Remove") { draft.objectives.removeAll { $0.id == objective.id } }
                }
            }
        }
        if draft.objectives.count < WorkflowCreateDraft.mostObjectives { WorkflowAddButton("Add objective") { draft.addObjective() } }
    }
}

/// Page 2: each step in a card, then the repeat group.
private struct WorkflowCreateStepsPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var draft: WorkflowCreateDraft

    var body: some View {
        let people = model.snapshot?.agents ?? []
        WorkflowFormLine("Steps (\(draft.steps.count)/\(WorkflowCreateDraft.mostSteps)). The graph view is read-only on the phone; draw on the laptop.", .meta, p.muted)
        ForEach($draft.steps) { $step in
            WorkflowCreateStepCard(draft: draft, step: $step, number: (draft.steps.firstIndex { $0.id == step.id } ?? 0) + 1,
                                   agents: people.filter { $0.kind != "human" })
        }
        if draft.steps.count < WorkflowCreateDraft.mostSteps { WorkflowAddButton("Add step") { draft.addStep() } }
        if draft.group == nil {
            WorkflowAddButton("Add repeat group") { draft.group = .init() }.disabled(draft.steps.count < 2)
        } else {
            WorkflowCreateGroupCard(draft: draft, humans: people.filter { $0.kind == "human" })
        }
    }
}

private struct WorkflowCreateStepCard: View {
    @Environment(\.palette) private var p
    let draft: WorkflowCreateDraft
    @Binding var step: WorkflowCreateDraft.Step
    let number: Int
    let agents: [AgentDto]
    @State private var showsInstructions = false
    @State private var otherOutcome = ""
    /// The outcome whose choices are open.
    @State private var openRoute: String?

    var body: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.m) {
                WorkflowFormLine(step.kind.hasNoAgent ? "Draft" : "Draft · Autonomy OFF", .micro, p.muted)
                stepType
                WorkflowTextField(label: "Step \(number)", text: $step.title, lines: 1...6)
                WorkflowTextField(label: "Done when", text: $step.doneWhen)
                if step.kind == .watch { watch }
                if !step.kind.hasNoAgent {
                    WorkflowAgentPicker(label: "Assignee", task: "Step \(number)", agents: agents, keep: step.kind == .qa ? "Your QA agent" : "Keep the current assignment", chosen: $step.assignee)
                    WorkflowFormLine("The agent asks you to approve its plan and its finished work before anything counts.", .meta, p.muted)
                }
                dependsOn
                WorkflowLinkButton(showsInstructions ? "Hide instructions" : "Instructions…") { showsInstructions.toggle() }
                if showsInstructions { WorkflowTextField(label: "Instructions", text: $step.instructions) }
                outcomes
                Button { draft.remove(step) } label: { WorkflowButtonLabel(draft.hasDependents(step) ? "Change dependents first" : "Remove step", wide: false) }
                    .buttonStyle(LButtonStyle(kind: .ghost, outlineWhenOff: true))
                    .disabled(draft.hasDependents(step) || draft.steps.count < 2)
                    .accessibilityLabel(draft.hasDependents(step) ? "Remove step \(number): change dependents first" : "Remove step \(number)")
            }
        }
        .onAppear { if !step.instructions.isEmpty { showsInstructions = true } }
    }

    /// The web's "Add a step": the kinds, and for QA what it tests.
    private var stepType: some View {
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFieldLabel("Step type")
            WrapLayout {
                ForEach(WorkflowStepKind.allCases, id: \.self) { kind in
                    WorkflowPickChip(text: WorkflowUx.word(kind), on: step.kind == kind) { draft.choose(kind, for: step) }
                }
            }
            WorkflowFormLine(WorkflowUx.about(step.kind), .meta, p.muted)
            if step.kind == .qa {
                WorkflowFieldLabel("QA work")
                WrapLayout {
                    ForEach(["map", "explore", "draft", "check", "triage"], id: \.self) { work in
                        WorkflowPickChip(text: WorkflowUx.sentence(work), on: step.qaWork == work) { draft.choose(.qa, for: step, qa: work) }
                    }
                }
                WorkflowFieldLabel("Platform")
                WrapLayout {
                    ForEach([nil, "ios", "android", "web"], id: \.self) { platform in
                        WorkflowPickChip(text: platform.map(QaUx.platformWord) ?? "Any", on: step.platform == platform) { step.platform = platform }
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Step \(number), type")
    }

    @ViewBuilder private var watch: some View {
        WorkflowTextField(label: "Status command or web address", text: $step.source, lines: 1...6)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
        WorkflowFormLine("It answers with JSON like {\"state\": \"waiting\"}. A command runs on the computer that runs Orcha, from the project folder, and only a project owner can start it.", .meta, p.muted)
        WorkflowTextField(label: "States that finish the step", text: $step.doneStates, lines: 1...4)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
        WorkflowFormLine("Separate them with commas. Any other state keeps watching.", .meta, p.muted)
    }

    @ViewBuilder private var dependsOn: some View {
        let others = draft.steps.filter { $0.id != step.id }
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("Depends on", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            ForEach(others) { other in
                let reason = draft.reason(step, other.id)
                if other.id != others.first?.id { LDivider() }
                WorkflowTickRow(title: other.name, note: reason, on: step.dependsOn.contains(other.id), enabled: reason == nil) {
                    draft.toggle(other.id, for: step)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Step \(number), depends on")
    }

    @ViewBuilder private var outcomes: some View {
        let suggestions = WorkflowCreateDraft.suggestions
        WorkflowFormLine("Outcomes this step can report", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
        // The kinds that are not an agent's have fixed outcomes: the server or the answer of the person needs them.
        if step.kind == .agent {
            WrapLayout {
                ForEach(suggestions + step.outcomes.filter { !suggestions.contains($0) }, id: \.self) { outcome in
                    WorkflowPickChip(text: outcome, on: step.outcomes.contains(outcome), box: true) { draft.toggle(outcome: outcome, of: step) }
                }
            }
        } else {
            WorkflowFormLine(step.outcomes.joined(separator: " · "), .body, p.text2)
        }
        if step.kind == .agent, step.outcomes.count < WorkflowCreateDraft.mostOutcomes {
            HStack(alignment: .bottom, spacing: LSpace.s) {
                WorkflowTextField(label: "Other outcome", text: Binding { otherOutcome } set: { otherOutcome = String($0.prefix(40)) }, lines: 1...3)
                Button {
                    draft.add(outcome: otherOutcome, to: step)
                    otherOutcome = ""
                } label: {
                    WorkflowFormLine("Add", .bodyEmph, p.accent).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Add outcome")
            }
        }
        if !step.routes.isEmpty {
            WorkflowFormLine("What happens next", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            ForEach(step.routes, id: \.outcome) { route in
                if route.outcome != step.routes.first?.outcome { LDivider() }
                WorkflowRouteRow(draft: draft, step: step, route: route, open: openRoute == route.outcome) {
                    openRoute = openRoute == route.outcome ? nil : route.outcome
                }
            }
        }
    }
}

/// One outcome and where it leads; a tap shows the choices.
private struct WorkflowRouteRow: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let draft: WorkflowCreateDraft
    let step: WorkflowCreateDraft.Step
    let route: WorkflowCreateDraft.Route
    let open: Bool
    let toggle: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button(action: toggle) {
                let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                    : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: LSpace.s))
                layout {
                    WorkflowFormLine(route.outcome, .bodyEmph, p.text).frame(maxWidth: .infinity, alignment: .leading)
                    WorkflowFormLine("→ " + draft.label(route), .body, p.text2).multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("\(route.outcome): \(draft.label(route))")
            .accessibilityHint(open ? "Hides the choices" : "Shows the choices")
            if open {
                ForEach(WorkflowCreateDraft.destinations, id: \.0) { key, text in
                    if key == "step" {
                        ForEach(draft.steps.filter { $0.id != step.id }) { target in
                            choice("Go to: \(target.name)", on: route.destination == key && route.step == target.id, key, target.id)
                        }
                    } else {
                        choice(text, on: route.destination == key, key, nil)
                    }
                }
            }
        }
    }

    private func choice(_ text: String, on: Bool, _ destination: String, _ target: String?) -> some View {
        WorkflowRadioRow(title: text, on: on) {
            draft.route(route.outcome, of: step, to: destination, step: target)
            toggle()
        }
    }
}

/// The steps that run again until the review step reports the exit outcome.
private struct WorkflowCreateGroupCard: View {
    @Environment(\.palette) private var p
    @Bindable var draft: WorkflowCreateDraft
    let humans: [AgentDto]

    var body: some View {
        if let group = draft.group {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    WorkflowFormLine("Repeat group", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                    WorkflowTextField(label: "Name", text: Binding { draft.group?.name ?? "" } set: { draft.group?.name = $0 }, lines: 1...3)
                    rows("Steps in the group (2–10)", draft.steps) { step in
                        WorkflowTickRow(title: step.name, note: nil, on: group.members.contains(step.id)) { draft.toggleMember(step.id) }
                    }
                    rows("Review step", draft.steps.filter { group.members.contains($0.id) }) { step in
                        WorkflowRadioRow(title: step.name, on: group.review == step.id) { draft.choose(review: step) }
                    }
                    exit(group)
                    rounds(group)
                    VStack(alignment: .leading, spacing: 0) {
                        WorkflowFormLine("Escalation owner", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                        WorkflowRadioRow(title: "Workflow owner", on: group.escalation == nil) { draft.group?.escalation = nil }
                        ForEach(humans) { person in
                            LDivider()
                            WorkflowRadioRow(title: person.alias, on: group.escalation == person.id) { draft.group?.escalation = person.id }
                        }
                    }
                    WorkflowTickRow(title: "Stop early when a round repeats the same findings and result", note: nil, on: group.stopsEarly) {
                        draft.group?.stopsEarly.toggle()
                    }
                    WorkflowLinkButton("Remove repeat group") { draft.group = nil }
                }
            }
        }
    }

    private func rows(_ title: String, _ steps: [WorkflowCreateDraft.Step], @ViewBuilder row: @escaping (WorkflowCreateDraft.Step) -> some View) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            WorkflowFormLine(title, .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            ForEach(steps) { step in
                if step.id != steps.first?.id { LDivider() }
                row(step)
            }
        }
    }

    private func exit(_ group: WorkflowCreateDraft.Group) -> some View {
        let outcomes = draft.step(group.review)?.outcomes ?? []
        return VStack(alignment: .leading, spacing: 6) {
            WorkflowFormLine("Exit when the review step reports", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            if outcomes.isEmpty { WorkflowFormLine("Give the review step an outcome first.", .meta, p.muted) }
            WrapLayout {
                ForEach(outcomes, id: \.self) { outcome in
                    WorkflowPickChip(text: outcome, on: group.exit == outcome) { draft.group?.exit = outcome }
                }
            }
        }
    }

    private func rounds(_ group: WorkflowCreateDraft.Group) -> some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            HStack(spacing: LSpace.s) {
                WorkflowFormLine("Most rounds: \(group.maxRounds)", .body, p.text).frame(maxWidth: .infinity, alignment: .leading)
                Button("Fewer rounds", systemImage: "minus") { draft.rounds(-1) }.disabled(group.maxRounds <= 1)
                Button("More rounds", systemImage: "plus") { draft.rounds(1) }.disabled(group.maxRounds >= 20)
            }
            .labelStyle(.iconOnly)
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            WorkflowFormLine("At the limit, the owner decides what happens next.", .meta, p.muted)
        }
    }
}

/// Page 3: what the server says about the draft.
private struct WorkflowCreateReviewPage: View {
    @Environment(\.palette) private var p
    let draft: WorkflowCreateDraft

    var body: some View {
        if let problem = draft.problem {
            Banner(kind: .danger, text: problem)
                .onAppear { AccessibilityNotification.Announcement(problem).post() }
        }
        if let preview = draft.preview {
            if preview.blockers.isEmpty { ready } else {
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    WorkflowFormLine("Fix these before saving", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                    ForEach(Array(preview.blockers.enumerated()), id: \.offset) { _, blocker in
                        WorkflowFormLine("• \(blocker.message)", .body, p.text2)
                    }
                }
            }
        } else {
            WorkflowFormLine("Review the draft to check it with the server before saving.", .body, p.text2)
            WorkflowFormLine("\(draft.steps.count) steps · \(draft.objectives.count) objectives" + (draft.group.map { " · repeat group \"\($0.name)\"" } ?? ""),
                             .meta, p.muted)
        }
    }

    private var ready: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.xs) {
                WorkflowFormLine("Ready to save", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                WorkflowFormLine("\(draft.title.trimmingCharacters(in: .whitespacesAndNewlines)) · \(draft.steps.count) steps", .body, p.text2)
                WorkflowFormLine("Saving does not start work. Tasks start after you review Start.", .meta, p.muted)
                WorkflowFormLine("Each agent gets up to 40 turns by default.", .meta, p.muted)
            }
        }
        .onAppear { AccessibilityNotification.Announcement("Ready to save").post() }
    }
}

// MARK: parts

/// A choice with a border. `box`: more than one can be on.
struct WorkflowPickChip: View {
    @Environment(\.palette) private var p
    let text: String
    let on: Bool
    var box = false
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusButton, style: .continuous)
        Button(action: action) {
            WorkflowFormLine(text, .bodyEmph, on ? p.text : p.text2)
                .padding(.horizontal, LSpace.m)
                .frame(minHeight: 44)
                .background(on ? p.accentSoft : p.surface2, in: shape)
                .overlay(shape.strokeBorder(on ? p.accent : p.border, lineWidth: 1))
                .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
        .accessibilityValue(box ? (on ? "Ticked" : "Not ticked") : "")
    }
}

/// "Add …": the width of its text; the whole line at the largest text sizes.
private struct WorkflowAddButton: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let title: String
    let action: () -> Void

    init(_ title: String, action: @escaping () -> Void) {
        self.title = title
        self.action = action
    }

    var body: some View {
        Button(action: action) { WorkflowButtonLabel(title, wide: typeSize.isAccessibilitySize) }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
    }
}

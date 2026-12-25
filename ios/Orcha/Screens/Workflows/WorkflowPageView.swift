import SwiftUI

/// The page of one workflow (Android: `WorkflowDetailScreen.kt`): the header, what is wrong with the
/// data, and the parts Tasks, Route, Review and Activity. A task opens in a sheet, and so do the
/// actions of the workflow.
struct WorkflowPageView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @State private var page: WorkflowPageModel
    /// The Route part opens on the list each time.
    @State private var showsGraph = false
    /// The plan that the person answers.
    @State private var plan: TaskDto?

    init(page: WorkflowPageModel) {
        _page = State(initialValue: page)
    }

    var body: some View {
        List {
            if let w = page.detail {
                let inputs = WorkflowUx.inputItems(w, tasks: model.snapshot?.tasks ?? [])
                Group {
                    WorkflowHeader(page: page, workflow: w, ownerName: name(w.ownerHumanId))
                    if page.stale {
                        Banner(kind: .warn, text: WorkflowUx.staleText, action: "Retry") { Task { await page.refresh() } }
                    }
                    if let reason = page.readOnlyReason(hasHuman: model.humanId != nil) {
                        Banner(kind: .info, text: reason)
                    }
                    if page.saves.operation != nil { WorkflowSaveNotice(saves: page.saves) }
                    if let decision = WorkflowDecisionCase(w) {
                        let mine = model.humanId == w.ownerHumanId
                        Banner(kind: .warn, text: (mine ? "Needs you. " : "Waiting for \(name(w.ownerHumanId) ?? "the owner"). ") + decision.bar,
                               action: mine && !page.frozen ? "Decide…" : nil) { page.decide(decision.task.id) }
                    }
                    ForEach(WorkflowUx.asking(in: w, model.humanId)) { step in
                        let mine = WorkflowUx.mayAnswer(step, in: w, model.humanId)
                        Banner(kind: .warn, text: (mine ? "Needs you. " : "Waiting for \(name(WorkflowUx.answerer(step, in: w)) ?? "a person"). ") + step.title,
                               action: mine && !page.frozen ? "Answer…" : nil) { page.answer(step) }
                    }
                    // With the list open it stays after the last item: its button is the way back.
                    if !inputs.isEmpty || page.showsInput {
                        Banner(kind: .info, text: WorkflowUx.inputTitle(inputs.count), action: page.showsInput ? "Close" : "View") {
                            page.showsInput.toggle()
                        }
                    }
                    if !page.showsInput {
                        LSegmented(WorkflowPagePart.allCases.map { ($0, $0.label(w)) },
                                   selection: Binding(get: { page.part }, set: { showsGraph = false; page.choose($0) }))
                    }
                }
                .workflowRow()
                if page.showsInput {
                    WorkflowInputList(items: inputs, open: open)
                } else {
                    switch page.part {
                    case .tasks: tasks(w)
                    case .route: WorkflowRoutePart(workflow: w, showsGraph: $showsGraph) { page.openTask = $0 }
                    case .review: WorkflowReviewPart(page: page, workflow: w)
                    case .activity: WorkflowActivityPart(page: page, workflow: w)
                    }
                }
            } else if let error = page.error {
                LEmptyState(icon: "wifi.slash", title: "Can't load this workflow", message: error,
                            actionTitle: "Retry") { Task { await page.refresh() } }
                    .workflowRow()
            } else {
                WorkflowSkeleton().workflowRow()
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .environment(\.defaultMinListRowHeight, 1)
        .background(p.bg)
        .refreshable { await page.refresh() }
        .workflowNotice(page.saves, shown: isOnTop && page.sheet == nil && plan == nil && !page.showsTask)
        .navigationTitle(page.detail?.title ?? "Workflow")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if page.detail != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("More workflow actions", systemImage: "ellipsis") { page.sheet = .actions }
                        .labelStyle(.iconOnly)
                }
            }
        }
        .task(id: [model.selectedContainer?.baseUrl, model.humanId]) { await page.open(in: model.selectedContainer) }
        .sheet(isPresented: Binding(get: { page.showsTask }, set: { if !$0 { page.openTask = nil } })) {
            WorkflowTaskSheet(page: page)
        }
        .sheet(isPresented: Binding(get: { page.sheet != nil }, set: { if !$0 { page.sheet = nil } })) {
            WorkflowPageSheet(page: page)
        }
        .sheet(item: $plan) { PlanApprovalSheet(task: $0, page: page) }
        .onChange(of: page.stale) { _, stale in
            if stale { AccessibilityNotification.Announcement(WorkflowUx.staleText).post() }
        }
    }

    private func name(_ id: String?) -> String? { model.snapshot?.agents.first { $0.id == id }?.alias }

    private func open(_ item: WorkflowUx.InputItem) {
        switch item.kind {
        case .decision: page.decide(item.taskId)
        case .finished: page.review(item.taskId)
        case .plan:
            plan = model.snapshot?.tasks.first { $0.id == item.taskId }
            // The task page has the same plan.
            if plan == nil { model.workflowsPath.append(.task(item.taskId)) }
        }
    }

    /// No other page is over this one.
    private var isOnTop: Bool {
        if case let .workflow(place)? = model.workflowsPath.last { place.id == page.id } else { false }
    }

    // MARK: tasks

    @ViewBuilder private func tasks(_ w: WorkflowDto) -> some View {
        if w.tasks.isEmpty {
            LEmptyState(icon: "checklist", title: "No tasks yet", message: "The tasks of this workflow appear here.")
                .workflowRow()
        } else {
            ForEach(WorkflowUx.grouped(w.tasks, groups: w.repeatGroups)) { row in
                switch row {
                case let .single(task):
                    taskRow(task).workflowRow()
                case let .loop(group, members):
                    WorkflowLoopBracket(
                        group: group,
                        sentence: WorkflowUx.loopSentence(
                            group, reviewTitle: w.tasks.first { $0.id == group.reviewTask }?.title,
                            ownerName: name(group.escalationOwnerId) ?? name(w.ownerHumanId))
                    ) {
                        ForEach(members) { taskRow($0) }
                    }
                    .workflowRow()
                }
            }
        }
    }

    private func taskRow(_ task: WorkflowTaskDto) -> some View {
        Button { page.openTask = task.id } label: { WorkflowTaskRow(task: task, kind: page.detail.flatMap { WorkflowUx.kindTag(task, in: $0) }, answerer: page.detail.map { WorkflowUx.answerer(task, in: $0) }, nameOf: name) }
            .buttonStyle(.plain)
    }
}

/// Title, status, owner, mode, what is accepted, the goal and its state, the agent turns, and the
/// main button.
private struct WorkflowHeader: View {
    @Environment(\.palette) private var p
    let page: WorkflowPageModel
    let workflow: WorkflowDto
    let ownerName: String?

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            Text(workflow.title).ltype(.title).foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            WrapLayout(spacing: 8) {
                HStack(spacing: 6) {
                    LStatusGlyph(status: WorkflowUx.glyphStatus(workflow))
                    fact(WorkflowUx.label(workflow))
                }
                if let ownerName {
                    HStack(spacing: 6) {
                        LAvatar(name: ownerName, size: 18).accessibilityHidden(true)
                        fact(ownerName)
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Owner \(ownerName)")
                }
                LTag(WorkflowUx.mode(workflow.executionMode))
                if workflow.dryRun { LTag("Dry run") }
                fact(WorkflowUx.progressText(workflow.progress))
                if WorkflowUx.goalAccepted(workflow) {
                    LTag("Goal accepted", tint: p.ok, wraps: true)
                } else {
                    Button { page.choose(.finish) } label: {
                        LTag("Goal needs acceptance", tint: page.frozen ? nil : p.warn, wraps: true)
                            .contentShape(Rectangle().inset(by: -12))
                    }
                    .buttonStyle(.lRow)
                    .disabled(page.frozen)
                    .accessibilityHint("Opens the finish checklist")
                }
                if workflow.semanticsVersion >= 2 {
                    fact("Agent turns \(workflow.turnsUsed) of \(workflow.turnAllowance)")
                }
            }
            if !workflow.goal.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                ExpandableText(collapsedLines: 2) {
                    Text(workflow.goal).ltype(.body).foregroundStyle(p.text2)
                }
            }
            let action = WorkflowUx.mainAction(workflow, hasHuman: page.hasHuman)
            Button { page.choose(action) } label: { WorkflowButtonLabel(action.label) }
                .buttonStyle(LButtonStyle(kind: .primary, outlineWhenOff: true))
                .disabled(page.frozen)
        }
    }

    private func fact(_ text: String) -> some View {
        Text(text).ltype(.meta).foregroundStyle(p.text2).fixedSize(horizontal: false, vertical: true)
    }
}

/// One task: status, title, the server's words about it, its tags and who does it.
private struct WorkflowTaskRow: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let task: WorkflowTaskDto
    let kind: WorkflowStepKind?
    /// Who answers a person step or a gate.
    let answerer: String?
    let nameOf: (String?) -> String?

    var body: some View {
        HStack(spacing: 10) {
            LStatusGlyph(status: task.status)
            VStack(alignment: .leading, spacing: 4) {
                Text(task.title).ltype(.body).foregroundStyle(p.text)
                    .strikethrough(task.routeState == "not_selected")
                    .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                    .fixedSize(horizontal: false, vertical: true)
                Text(WorkflowUx.statusLine(task, nameOf: nameOf)).ltype(.meta).foregroundStyle(p.text2)
                    .fixedSize(horizontal: false, vertical: true)
                WrapLayout {
                    if let kind { WorkflowKindTag(kind: kind) }
                    ForEach(Array(WorkflowUx.taskTags(task).enumerated()), id: \.offset) { _, tag in
                        LTag(tag.text, tint: tag.tone == .warn ? p.warn : nil, wraps: true)
                    }
                }
                // At the largest text the pictures go under the text, so no word is squeezed.
                if typeSize.isAccessibilitySize { assignees }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !typeSize.isAccessibilitySize { assignees }
            Image(systemName: "chevron.right").font(.caption2.weight(.semibold)).foregroundStyle(p.muted)
        }
        .padding(.vertical, 6)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
        .overlay(alignment: .bottom) { LDivider() }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken)
    }

    private var assignees: some View {
        HStack(spacing: 4) {
            if task.kind == .watch {
                EmptyView()
            } else if task.kind.hasNoAgent {
                LAvatar(name: nameOf(answerer) ?? "?", size: 22)
            } else if task.assigneeIds.isEmpty {
                Circle().strokeBorder(p.muted, style: StrokeStyle(lineWidth: 1, dash: [3, 3])).frame(width: 22, height: 22)
            } else {
                ForEach(task.assigneeIds.prefix(2), id: \.self) { LAvatar(name: nameOf($0) ?? "?", size: 22) }
            }
        }
    }

    private var spoken: String {
        let people = task.kind.hasNoAgent ? [task.kind == .watch ? nil : nameOf(answerer)].compactMap { $0 } : task.assigneeIds.compactMap(nameOf)
        let kind = kind.map { ["\(WorkflowUx.word($0)) step"] } ?? []
        return ([task.title] + kind + [ WorkflowUx.statusLine(task, nameOf: nameOf)] + WorkflowUx.taskTags(task).map(\.text)
            + [people.isEmpty ? (task.kind == .watch ? "Watched for you" : "No assignee") : "Assigned to \(people.joined(separator: ", "))"])
            .joined(separator: ", ")
    }
}

/// The tasks of a repeat group beside an accent line, under its name, its rule and its rounds.
private struct WorkflowLoopBracket<Content: View>: View {
    @Environment(\.palette) private var p
    let group: WorkflowRepeatGroupDto
    let sentence: String
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            VStack(alignment: .leading, spacing: 4) {
                Text(group.name).ltype(.bodyEmph).foregroundStyle(p.text)
                Text(sentence).ltype(.meta).foregroundStyle(p.text2)
                WrapLayout(spacing: 4) {
                    ForEach(Array(WorkflowUx.roundDots(group).enumerated()), id: \.offset) { _, dot in
                        Circle()
                            .fill(dot == .done ? p.accent : dot == .current ? p.accentSoft : p.surface3)
                            .overlay { if dot == .current { Circle().strokeBorder(p.accent, lineWidth: 2) } }
                            .frame(width: 8, height: 8)
                    }
                }
                .accessibilityHidden(true)
            }
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            content
        }
        .padding(.leading, 12)
        .overlay(alignment: .leading) { Capsule().fill(p.accent).frame(width: 3) }
    }
}

// MARK: route

private struct WorkflowRoutePart: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let workflow: WorkflowDto
    @Binding var showsGraph: Bool
    let open: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            Text(WorkflowUx.routeNote).ltype(.meta).foregroundStyle(p.muted)
                .fixedSize(horizontal: false, vertical: true)
            let wide = typeSize.isAccessibilitySize
            let layout = wide ? AnyLayout(VStackLayout(spacing: LSpace.s)) : AnyLayout(HStackLayout(spacing: LSpace.s))
            layout {
                choice("List", on: !showsGraph, wide: wide) { showsGraph = false }
                choice("Graph", on: showsGraph, wide: wide) { showsGraph = true }
            }
        }
        .workflowRow()
        if showsGraph {
            WorkflowGraphView(tasks: workflow.tasks, open: open).workflowRow()
        } else {
            ForEach(workflow.tasks) { task in
                Button { open(task.id) } label: { card(task) }.buttonStyle(.plain).workflowRow()
            }
        }
    }

    private func choice(_ title: String, on: Bool, wide: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).ltype(.bodyEmph).frame(maxWidth: wide ? .infinity : nil)
        }
        .buttonStyle(LButtonStyle(kind: on ? .primary : .secondary))
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func card(_ task: WorkflowTaskDto) -> some View {
        let depends = WorkflowUx.dependsLine(task, all: workflow.tasks)
        let routes = task.routes.map { WorkflowUx.routeSentence($0, titleOf: title) }
        return LCard {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: LSpace.s) {
                    LStatusGlyph(status: task.status)
                    Text(task.title).ltype(.body).foregroundStyle(p.text)
                }
                if let kind = WorkflowUx.kindTag(task, in: workflow) { WorkflowKindTag(kind: kind) }
                ForEach(Array(([depends] + routes).enumerated()), id: \.offset) { _, line in
                    Text(line).ltype(.meta).foregroundStyle(p.text2)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(([task.title, WorkflowUx.kindTag(task, in: workflow).map { "\(WorkflowUx.word($0)) step" } ?? "", task.displayState.label, depends] + routes.map(WorkflowUx.spokenRoute))
            .filter { !$0.isEmpty }.joined(separator: ", "))
    }

    private func title(_ id: String?) -> String? { workflow.tasks.first { $0.id == id }?.title }
}

// MARK: review

private struct WorkflowReviewPart: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let page: WorkflowPageModel
    let workflow: WorkflowDto

    var body: some View {
        Text("Round limit \(workflow.roundLimit) · used \(workflow.reviewRounds.count)")
            .ltype(.bodyEmph)
            .foregroundStyle(p.text)
            .workflowRow()
        if workflow.limitReached {
            Banner(kind: .warn, text: "Limit reached — no new starts").workflowRow()
        }
        VStack(alignment: .leading, spacing: LSpace.xs) {
            let reason = WorkflowUx.menuReason(workflow, .reviewRound, hasHuman: page.hasHuman)
            Button { page.choose(.reviewRound) } label: {
                WorkflowButtonLabel(WorkflowUx.MenuAction.reviewRound.label, wide: typeSize.isAccessibilitySize)
            }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(page.frozen || reason != nil)
            if let reason { WorkflowFormLine(reason, .meta, p.muted) }
        }
        .workflowRow()
        if workflow.reviewRounds.isEmpty {
            LEmptyState(icon: "checkmark.seal", title: "No review rounds yet",
                        message: "Recorded review outcomes appear here, one card per round.")
                .workflowRow()
        } else {
            ForEach(workflow.reviewRounds) { card($0).workflowRow() }
        }
    }

    private func card(_ round: WorkflowReviewRoundDto) -> some View {
        let resolve = WorkflowUx.resolve(round, in: workflow, hasHuman: page.hasHuman)
        return LCard {
            VStack(alignment: .leading, spacing: 0) {
                facts(round)
                if resolve != .absent {
                    WorkflowLink("Resolve findings by owner decision…", off: page.frozen || resolve == .off) { page.resolve(round.reviewTaskId) }
                }
            }
        }
    }

    private func facts(_ round: WorkflowReviewRoundDto) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            WrapLayout(spacing: 8) {
                Text("Round \(round.roundNumber)").ltype(.bodyEmph).foregroundStyle(p.text)
                if let outcome = round.outcome {
                    LTag(outcome.replacingOccurrences(of: "_", with: " "), tint: outcome == "accepted" ? p.ok : p.warn, wraps: true)
                }
            }
            ForEach(Array(WorkflowUx.roundLines(round, titleOf: title).enumerated()), id: \.offset) { _, line in
                Text(line.text).ltype(.meta).foregroundStyle(line.muted ? p.muted : p.text2)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func title(_ id: String?) -> String? { workflow.tasks.first { $0.id == id }?.title }
}

// MARK: activity

private struct WorkflowActivityPart: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let page: WorkflowPageModel
    let workflow: WorkflowDto

    var body: some View {
        if let error = page.activityError {
            Banner(kind: .warn, text: page.activity.isEmpty ? error : "Showing previously loaded activity.",
                   action: "Retry") { Task { await page.refresh() } }
                .workflowRow()
        }
        if page.activity.isEmpty, page.activityLoading {
            WorkflowSkeleton().workflowRow()
        } else if page.activity.isEmpty, page.activityError == nil {
            LEmptyState(icon: "clock", title: "No activity yet", message: "Changes to this workflow appear here.")
                .workflowRow()
        }
        ForEach(page.activity) { row($0).workflowRow() }
        if page.activityNext != nil {
            Button { Task { await page.loadEarlierActivity() } } label: {
                Text(page.activityLoading ? "Loading…" : "Load earlier activity")
                    .ltype(.bodyEmph)
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(page.activityLoading)
            .workflowRow()
        }
    }

    private func row(_ entry: WorkflowActivityDto) -> some View {
        let line = WorkflowUx.activityLine(entry) { id in workflow.tasks.first { $0.id == id }?.title }
        let detail = WorkflowUx.activityDetail(entry)
        let age = Text(WorkflowUx.age(entry.createdAt)).ltype(.meta).foregroundStyle(p.muted)
        return HStack(alignment: .top, spacing: 10) {
            LAvatar(name: entry.actorAlias.isEmpty ? "?" : entry.actorAlias, isAI: entry.actorKind == "ai", size: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(line).ltype(.body).foregroundStyle(p.text)
                if !detail.isEmpty { Text(detail).ltype(.meta).foregroundStyle(p.text2) }
                if typeSize.isAccessibilitySize { age }
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            if !typeSize.isAccessibilitySize { age }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(WorkflowUx.spokenActivity(entry, line: line))
    }
}

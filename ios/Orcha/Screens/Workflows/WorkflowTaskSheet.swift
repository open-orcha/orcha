import SwiftUI
import UIKit   // keyboard notification

/// The sheet over the workflow page with one task (Android: `WorkflowTaskSheet.kt`): its state and
/// round, what the person can do, what it needs, what was accepted, the saved evidence and the thread. A prerequisite opens
/// in the same sheet.
struct WorkflowTaskSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let page: WorkflowPageModel
    /// The task on the screen; it stays there while the sheet goes away.
    @State private var id: String

    init(page: WorkflowPageModel) {
        self.page = page
        _id = State(initialValue: page.openTask ?? "")
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                WorkflowTaskBody(sheet: page.task(id)).id(id)
                    .background(p.bg)
                    .workflowNotice(page.saves, shown: page.taskAction == nil)
            }
            .onChange(of: page.openTask) { _, next in if let next { id = next } }
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.bg, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Open task page", systemImage: "arrow.up.forward.square", action: openTaskPage)
                        .labelStyle(.iconOnly)
                }
                ToolbarItem(placement: .topBarTrailing) { Button("Done") { page.openTask = nil } }
            }
        }
        .tint(p.accent)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .sheet(item: Bindable(page).taskAction) { WorkflowTaskActionSheet(sheet: $0) }
    }

    private func openTaskPage() {
        page.openTask = nil
        model.workflowsPath.append(.task(id))
    }
}

private struct WorkflowTaskBody: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @State private var sheet: WorkflowTaskModel

    init(sheet: WorkflowTaskModel) { _sheet = State(initialValue: sheet) }

    static let send = "send"

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                if let task = sheet.task, let workflow = sheet.page.detail {
                    VStack(alignment: .leading, spacing: LSpace.l) {
                        WorkflowTaskHeader(task: task, kind: WorkflowUx.kindTag(task, in: workflow), answerer: name(WorkflowUx.answerer(task, in: workflow)), nameOf: name)
                        WorkflowStepPart(page: sheet.page, workflow: workflow, task: task, me: model.humanId, answerer: name(WorkflowUx.answerer(task, in: workflow)))
                        WorkflowTaskState(page: sheet.page, workflow: workflow, task: task, round: sheet.round, isOwner: model.humanId == workflow.ownerHumanId, nameOf: name)
                        WorkflowTaskActions(page: sheet.page, workflow: workflow, task: task)
                        WorkflowTaskPrerequisites(task: task, all: workflow.tasks) { sheet.page.openTask = $0 }
                        if let acceptance = task.acceptance {
                            WorkflowTaskPart("Acceptance record") { WorkflowAcceptanceCard(acceptance: acceptance) }
                        }
                        WorkflowTaskEvidence(sheet: sheet)
                        WorkflowTaskDiscussion(sheet: sheet, canPost: model.humanId != nil)
                        Text(WorkflowUx.authorityLine(task)).ltype(.meta).foregroundStyle(p.text2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(LSpace.l)
                }
            }
            // The keyboard does not cover Send, also when the text gets more lines or a banner shows.
            .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardDidShowNotification)) { _ in
                withAnimation { proxy.scrollTo(Self.send, anchor: .bottom) }
            }
            .onChange(of: sheet.draft) { proxy.scrollTo(Self.send, anchor: .bottom) }
            .onChange(of: sheet.sendFailed) { proxy.scrollTo(Self.send, anchor: .bottom) }
        }
        .scrollDismissesKeyboard(.interactively)
        .task(id: sheet.evidenceKey) { await sheet.readEvidence() }
        .task(id: sheet.page.project?.baseUrl) { await sheet.readThread() }
    }

    private func name(_ id: String?) -> String? { model.snapshot?.agents.first { $0.id == id }?.alias }
}

/// A part of the sheet: its name, then its lines.
struct WorkflowTaskPart<Content: View>: View {
    @Environment(\.palette) private var p
    let title: String
    @ViewBuilder let content: Content

    init(_ title: String, @ViewBuilder content: () -> Content) {
        self.title = title
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).ltype(.headline).foregroundStyle(p.text).accessibilityAddTraits(.isHeader)
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// One line of text that is never cut.
struct WorkflowTaskLine: View {
    let text: String
    var type: LType = .meta
    let color: Color

    var body: some View {
        Text(text).ltype(type).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }
}

/// What holds a task: one line for each blocker, nothing when no blocker holds it.
struct WorkflowTaskBlockers: View {
    @Environment(\.palette) private var p
    let task: WorkflowTaskDto
    var type: LType = .meta

    var body: some View {
        ForEach(Array(WorkflowUx.heldBy(task).enumerated()), id: \.offset) { _, blocker in
            WorkflowTaskLine(text: "• \(blocker.message)", type: type, color: p.text2)
        }
    }
}

private struct WorkflowTaskHeader: View {
    @Environment(\.palette) private var p
    @ScaledMetric(relativeTo: .title3) private var glyph: CGFloat = 14
    @ScaledMetric(relativeTo: .footnote) private var avatar: CGFloat = 20
    let task: WorkflowTaskDto
    let kind: WorkflowStepKind?
    let answerer: String?
    let nameOf: (String?) -> String?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: LSpace.s) {
                LStatusGlyph(status: task.status, size: glyph)
                WorkflowTaskLine(text: task.title, type: .title, color: p.text).accessibilityAddTraits(.isHeader)
            }
            WrapLayout(spacing: 6) {
                if let kind { WorkflowKindTag(kind: kind) }
                if task.kind.hasNoAgent {
                    WorkflowTaskLine(text: task.kind == .watch ? "Watched for you" : answerer ?? "The workflow owner", color: p.text2)
                } else if task.assigneeIds.isEmpty {
                    WorkflowTaskLine(text: "Unassigned", color: p.muted)
                }
                ForEach(task.assigneeIds, id: \.self) { id in
                    HStack(spacing: 6) {
                        LAvatar(name: nameOf(id) ?? "?", size: avatar).accessibilityHidden(true)
                        WorkflowTaskLine(text: nameOf(id) ?? "Unknown", color: p.text2)
                    }
                }
                if !task.kind.hasNoAgent { LTag("Autonomy \(task.autonomy.uppercased())", wraps: true) }
                WorkflowTaskLine(text: String(task.id.prefix(8)), type: .mono, color: p.muted)
            }
        }
    }
}

private struct WorkflowTaskState: View {
    @Environment(\.palette) private var p
    let page: WorkflowPageModel
    let workflow: WorkflowDto
    let task: WorkflowTaskDto
    let round: WorkflowRoundContextDto.Group?
    let isOwner: Bool
    let nameOf: (String?) -> String?

    var body: some View {
        WorkflowTaskPart("State") {
            WorkflowTaskLine(text: task.displayState.label, type: .bodyEmph, color: p.text)
            WorkflowTaskBlockers(task: task, type: .body)
            if let warning = task.displayState.warning { Banner(kind: .warn, text: warning) }
            if let line = WorkflowUx.releaseLine(task) { WorkflowTaskLine(text: line, color: p.text2) }
            if let line = WorkflowUx.holdLine(task, nameOf: nameOf) { WorkflowTaskLine(text: line, color: p.text2) }
            if let round { roundLines(round) }
            if let line = WorkflowUx.decisionLine(task, in: workflow, isOwner: isOwner) {
                WorkflowTaskLine(text: line, type: .body, color: p.warn)
                if isOwner {
                    Button { page.decideInTask(task.id) } label: { WorkflowButtonLabel("Decide…") }
                        .buttonStyle(LButtonStyle(kind: .primary, outlineWhenOff: true))
                        .disabled(page.frozen)
                }
            }
        }
    }

    @ViewBuilder private func roundLines(_ round: WorkflowRoundContextDto.Group) -> some View {
        WorkflowTaskLine(text: WorkflowUx.roundTitle(round), type: .bodyEmph, color: p.text)
        WorkflowTaskLine(text: WorkflowUx.exitLine(round), color: p.text2)
        if let trigger = round.trigger { WorkflowTaskLine(text: "Why it runs: \(trigger)", color: p.text2) }
        if !round.findings.isEmpty {
            WorkflowTaskLine(text: "Received this round", color: p.text2)
            ForEach(Array(round.findings.enumerated()), id: \.offset) { _, finding in
                WorkflowTaskLine(text: "• \(finding)", type: .body, color: p.text)
            }
        }
        if let note = round.ownerNote { WorkflowTaskLine(text: "Owner note: \(note)", color: p.text2) }
    }
}

/// A button for each action that the server allows now. The other ones are lines with the reason.
private struct WorkflowTaskActions: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let page: WorkflowPageModel
    let workflow: WorkflowDto
    let task: WorkflowTaskDto
    @State private var showsMore = false

    var body: some View {
        let rows = WorkflowUx.taskActions(workflow, task, hasHuman: page.hasHuman)
        let on = rows.filter { $0.reason == nil }.map(\.action), off = rows.filter { $0.reason != nil }
        WorkflowTaskPart("Actions") {
            if WorkflowUx.canReviewResult(task) {
                Button { page.taskAction = WorkflowResultReviewModel(task, page: page) } label: { WorkflowButtonLabel("Review result…") }
                    .buttonStyle(LButtonStyle(kind: .primary, outlineWhenOff: true))
                    .disabled(page.frozen)
            }
            if !on.isEmpty {
                let wide = typeSize.isAccessibilitySize
                let layout = wide ? AnyLayout(VStackLayout(alignment: .leading, spacing: LSpace.s)) : AnyLayout(WrapLayout(spacing: LSpace.s))
                layout {
                    ForEach(on.filter { showsMore || !$0.underMore }, id: \.self) { button($0, wide: wide) }
                    if !showsMore, on.contains(where: \.underMore) {
                        Button { showsMore = true } label: { WorkflowButtonLabel("More", wide: wide).foregroundStyle(p.accent) }
                            .buttonStyle(LButtonStyle(kind: .ghost))
                            .accessibilityLabel("More task actions")
                    }
                }
            }
            if !off.isEmpty {
                WorkflowTaskLine(text: "Not available now", color: p.text2)
                ForEach(off, id: \.action) { row in
                    WorkflowTaskLine(text: "\(WorkflowUx.label(row.action, of: task)): \(row.reason ?? "")", color: p.muted)
                }
            }
            if task.availableActions.isEmpty { WorkflowTaskLine(text: "No actions for this task right now.", color: p.muted) }
        }
    }

    private func button(_ action: WorkflowUx.TaskAction, wide: Bool) -> some View {
        Button { page.taskAction = WorkflowTaskActionModel(action, of: task, page: page) } label: {
            WorkflowButtonLabel(WorkflowUx.label(action, of: task) + "…", wide: wide)
        }
        .buttonStyle(LButtonStyle(kind: action.danger ? .danger : .secondary, outlineWhenOff: true))
        .disabled(page.frozen)
    }
}

private struct WorkflowTaskPrerequisites: View {
    @Environment(\.palette) private var p
    let task: WorkflowTaskDto
    let all: [WorkflowTaskDto]
    let open: (String) -> Void

    var body: some View {
        WorkflowTaskPart("Prerequisites") {
            chips("Depends on", task.dependsOn.map { id in (id, title(id) ?? "Task") })
            chips("Needed by", all.filter { $0.dependsOn.contains(task.id) }.map { ($0.id, $0.title) })
            ForEach(Array(task.routes.enumerated()), id: \.offset) { _, route in
                let line = WorkflowUx.routeSentence(route, titleOf: title)
                WorkflowTaskLine(text: line, color: p.text2).accessibilityLabel(WorkflowUx.spokenRoute(line))
            }
        }
    }

    @ViewBuilder private func chips(_ name: String, _ tasks: [(id: String, title: String)]) -> some View {
        WorkflowTaskLine(text: name, color: p.text2)
        if tasks.isEmpty {
            WorkflowTaskLine(text: "Nothing", color: p.muted)
        } else {
            WrapLayout(spacing: 6) {
                ForEach(tasks, id: \.id) { item in
                    Button { open(item.id) } label: {
                        Text(item.title).ltype(.meta).fontWeight(.medium).multilineTextAlignment(.leading)
                    }
                    .buttonStyle(LButtonStyle())
                    // A task that is not in the workflow has no sheet.
                    .disabled(title(item.id) == nil)
                }
            }
        }
    }

    private func title(_ id: String?) -> String? { all.first { $0.id == id }?.title }
}

private struct WorkflowAcceptanceCard: View {
    @Environment(\.palette) private var p
    let acceptance: WorkflowAcceptanceDto

    var body: some View {
        LCard(padding: 10) {
            VStack(alignment: .leading, spacing: 2) {
                WorkflowTaskLine(text: WorkflowUx.acceptedLine(acceptance), color: p.text)
                WorkflowTaskLine(text: WorkflowUx.acceptedAutonomyLine(acceptance), color: p.text2)
                ForEach(Array(acceptance.evidenceItems.enumerated()), id: \.offset) { _, item in
                    WorkflowTaskLine(text: WorkflowUx.acceptedFileLine(item), type: .mono, color: p.text2)
                }
            }
        }
        .accessibilityElement(children: .combine)
    }
}

private struct WorkflowTaskEvidence: View {
    @Environment(\.palette) private var p
    let sheet: WorkflowTaskModel

    var body: some View {
        WorkflowTaskPart("Saved evidence") {
            if let error = sheet.evidenceError {
                Banner(kind: .warn, text: error, action: "Refresh") { Task { await sheet.refresh() } }
            } else {
                link("Refresh evidence") { await sheet.readEvidence() }
            }
            if let evidence = sheet.evidence {
                if evidence.sets.isEmpty { WorkflowTaskLine(text: "No saved evidence yet.", color: p.muted) }
                ForEach(evidence.sets) { WorkflowEvidenceCard(set: $0, current: $0.id == evidence.currentSetId) }
                if evidence.nextBeforeRevision != nil {
                    link("Load earlier evidence") { await sheet.loadEarlierEvidence() }
                }
            }
        }
    }

    private func link(_ title: String, action: @escaping () async -> Void) -> some View {
        Button { Task { await action() } } label: {
            Text(title).ltype(.meta).fontWeight(.medium).foregroundStyle(p.accent)
                .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// One saved set of evidence: which result it belongs to, its state and its files.
struct WorkflowEvidenceCard: View {
    @Environment(\.palette) private var p
    let set: WorkflowEvidencePageDto.EvidenceSet
    let current: Bool

    var body: some View {
        LCard(padding: 10) {
            VStack(alignment: .leading, spacing: 4) {
                WrapLayout(spacing: 6) {
                    LTag(current ? "Current" : "Earlier")
                    LTag(set.state.prefix(1).uppercased() + set.state.dropFirst(), tint: tint(set.state), wraps: true)
                    WorkflowTaskLine(text: WorkflowUx.evidenceTitle(set), color: p.text2)
                }
                if let reason = set.missingReason { WorkflowTaskLine(text: reason, color: p.warn) }
                ForEach(Array(set.items.enumerated()), id: \.offset) { _, item in
                    WorkflowTaskLine(text: WorkflowUx.evidenceFileLine(item), type: .mono, color: p.text2)
                }
            }
        }
        .accessibilityElement(children: .combine)
    }

    private func tint(_ state: String) -> Color? {
        switch state {
        case "saved": p.ok
        case "missing": p.danger
        case "pending": p.warn
        default: nil
        }
    }
}

/// The last ten messages of the task's thread and a field to add one.
private struct WorkflowTaskDiscussion: View {
    @Environment(\.palette) private var p
    @FocusState private var typing: Bool
    @Bindable var sheet: WorkflowTaskModel
    let canPost: Bool

    var body: some View {
        WorkflowTaskPart("Discussion") {
            if let messages = sheet.messages {
                ForEach(Array(messages.suffix(10).enumerated()), id: \.offset) { _, message in
                    LCard(padding: LSpace.s) {
                        VStack(alignment: .leading, spacing: 2) {
                            WorkflowTaskLine(text: message.authorAlias ?? "Someone", color: p.text2)
                            WorkflowTaskLine(text: ActivityCopy.humanize(message.body), type: .body, color: p.text)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            } else {
                WorkflowTaskLine(text: "Loading the thread…", color: p.muted)
            }
            if canPost { field }
        }
    }

    @ViewBuilder private var field: some View {
        if sheet.sendFailed { Banner(kind: .danger, text: "Couldn't send. Your draft is kept.") }
        VStack(alignment: .leading, spacing: 6) {
            Text("Message").ltype(.meta).fontWeight(.medium).foregroundStyle(p.text2).accessibilityHidden(true)
            TextField("", text: $sheet.draft, axis: .vertical)
                .ltype(.body)
                .foregroundStyle(p.text)
                .lineLimit(1...8)
                .focused($typing)
                .padding(LSpace.m)
                .frame(minHeight: 44)
                .background(p.surface2, in: RoundedRectangle(cornerRadius: p.radiusButton, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: p.radiusButton, style: .continuous)
                    .strokeBorder(typing ? p.accentLine : p.border2, lineWidth: 1).allowsHitTesting(false))
                .accessibilityLabel("Message")
            Button { Task { await sheet.send() } } label: {
                Text(sheet.sending ? "Sending…" : "Send").ltype(.bodyEmph).padding(.horizontal, LSpace.s)
            }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(!sheet.canSend)
            .padding(.bottom, LSpace.xs)
            .id(WorkflowTaskBody.send)
        }
    }
}

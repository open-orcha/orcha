import SwiftUI

/// Flow 08 — plan-approval sheet. Plan text renders in full (never truncated);
/// "Request changes" reveals a REQUIRED feedback field. Shared with task detail.
struct PlanApprovalSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    let task: TaskDto
    /// The page of the workflow that the plan was opened from.
    var page: WorkflowPageModel?
    /// Says why the answer was not saved when the sheet is closed, on a screen that does not show `model.error`.
    var late: ((String) -> Void)?
    @State private var rejecting = false
    @State private var reason = ""
    @State private var answer = PlanAnswerModel()
    @State private var approvedTick = 0
    /// GH #140 — a tapped task-id link pushes onto this sheet's own `NavigationStack`.
    @State private var linkedTaskId: String?

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: LSpace.l) {
                            ApprovalHeader(kicker: "Plan approval", title: task.title, shortId: task.shortId)
                            if let author = task.planMessage?.authorAlias {
                                HStack(spacing: LSpace.s) {
                                    LAvatar(name: author, isAI: true, size: 22)
                                    Text("\(author) proposes a plan")
                                        .ltype(.meta)
                                        .foregroundStyle(p.text2)
                                }
                            }
                            if let body = task.planMessage?.body, !body.isEmpty {
                                PlanBriefCard(text: body)
                            }
                            LSection("Proposed plan") {
                                LCard(padding: LSpace.l) {
                                    if let body = task.planMessage?.body, !body.isEmpty {
                                        ChatMarkdownView(text: body, tasks: model.snapshot?.tasks ?? [], onTapTask: { linkedTaskId = $0 })
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    } else {
                                        Text("No plan text found on the thread.")
                                            .ltype(.body)
                                            .foregroundStyle(p.faint)
                                    }
                                }
                            }
                            // Collab v1: honest gating — a viewer / trusted non-member
                            // sees WHY the decision buttons are off (server 403s anyway).
                            if let denial = model.access.writeDenialReason {
                                Banner(kind: .info, text: denial)
                            }
                            if rejecting {
                                FeedbackField(
                                    prompt: "What should change?",
                                    note: "\(task.planMessage?.authorAlias ?? "The agent") sees this on the next wake. Required.",
                                    text: $reason
                                )
                            }
                            if let error = answer.error { Banner(kind: .danger, text: error).id(answerFailure) }
                        }
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.m)
                        .animation(.lQuick, value: rejecting)
                    }
                    .background(p.surface)
                    .safeAreaInset(edge: .bottom) { actions }
                    .onChange(of: answer.error) { showFailure(answer.error, in: proxy) }
                }
            }
            .navigationTitle("Review plan")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.surface, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
            .navigationDestination(item: $linkedTaskId) { TaskDetailScreen(taskId: $0) }
        }
        .onAppear { answer.closed = false }
        .onDisappear { answer.closed = true }
        .closesForWorkflows()
        // At the largest text sizes, half the screen holds only the title and the buttons.
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .sensoryFeedback(.success, trigger: approvedTick)
    }

    private var actions: some View {
        ApprovalActionBar {
            if rejecting {
                LButton("Cancel", kind: .ghost) { rejecting = false }
                LButton("Send back", kind: .danger, outlineWhenOff: true) { send(approve: false) }
                    .disabled(changes.isEmpty || busy)
            } else {
                LButton("Request changes…", kind: .secondary, outlineWhenOff: true) { rejecting = true }
                    .disabled(busy)
                LButton("Approve plan", icon: "checkmark", kind: .primary, outlineWhenOff: true) { send(approve: true) }
                    .disabled(busy)
            }
        }
    }

    private var changes: String { reason.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var busy: Bool { answer.sending || model.actionInFlight || !model.access.canWrite }

    private func send(approve: Bool) {
        Task {
            guard await answer.send(task, approve: approve, reason: approve ? nil : changes, on: page, in: model, late: late) else { return }
            if approve { approvedTick += 1 }
            dismiss()
        }
    }
}

/// Flow 08 — verify sheet. Done-when + claimed result; "Reject…" reveals REQUIRED feedback.
struct VerifySheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    let task: TaskDto
    /// Says why the answer was not saved when the sheet is closed, on a screen that does not show `model.error`.
    var late: ((String) -> Void)?
    @State private var rejecting: Bool
    @State private var feedback = ""
    @State private var answer = PlanAnswerModel()
    @State private var acceptedTick = 0
    /// GH #140 — a tapped task-id link pushes onto this sheet's own `NavigationStack`.
    @State private var linkedTaskId: String?

    init(task: TaskDto, startRejecting: Bool = false, late: ((String) -> Void)? = nil) {
        self.task = task
        self.late = late
        _rejecting = State(initialValue: startRejecting)
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: LSpace.l) {
                            ApprovalHeader(kicker: "Verify task", title: task.title, shortId: task.shortId)
                            if let stopped = task.qaStoppedText { Banner(kind: .warn, text: stopped) }
                            if let claimed = task.result ?? task.messageSummary?.last.map({ ActivityCopy.humanize($0.body) }) {
                                LSection("Result") {
                                    LCard(padding: LSpace.l) {
                                        ChatMarkdownView(text: claimed, tasks: model.snapshot?.tasks ?? [], onTapTask: { linkedTaskId = $0 })
                                            // GH #378: the Verify sheet shows the whole result, like Android.
                                            .frame(maxWidth: .infinity, alignment: .leading)
                                    }
                                }
                            }
                            LSection("Done when") {
                                LCard(padding: LSpace.l) {
                                    DoneWhenLines(definitionOfDone: task.definitionOfDone)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            }
                            // Collab v1: the assigned-reviewer chip ("review: <login>")
                            // when this verify belongs to someone else — informational,
                            // never a lock (the verify gate stays permissive).
                            if let tag = MobileUx.reviewTag(for: task, identity: model.identity) {
                                Banner(kind: .info, text: "Assigned to \(tag) for review — you can still verify if needed.")
                            }
                            // Honest gating — a viewer / trusted non-member sees WHY the
                            // buttons are off (the server 403s the write anyway).
                            if let denial = model.access.writeDenialReason {
                                Banner(kind: .info, text: denial)
                            }
                            if rejecting {
                                FeedbackField(
                                    prompt: "What's missing?",
                                    note: "Returns the task to in progress. Required.",
                                    text: $feedback
                                )
                            }
                            if let error = answer.error { Banner(kind: .danger, text: error).id(answerFailure) }
                        }
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.m)
                        .animation(.lQuick, value: rejecting)
                    }
                    .background(p.surface)
                    .safeAreaInset(edge: .bottom) { actions }
                    .onChange(of: answer.error) { showFailure(answer.error, in: proxy) }
                }
            }
            .navigationTitle("Verify")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.surface, for: .navigationBar)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() } } }
            .navigationDestination(item: $linkedTaskId) { TaskDetailScreen(taskId: $0) }
        }
        .onAppear { answer.closed = false }
        .onDisappear { answer.closed = true }
        .closesForWorkflows()
        // At the largest text sizes, half the screen holds only the title and the buttons.
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .sensoryFeedback(.success, trigger: acceptedTick)
    }

    private var actions: some View {
        ApprovalActionBar {
            if rejecting {
                LButton("Cancel", kind: .ghost) { rejecting = false }
                LButton("Send back", kind: .danger, outlineWhenOff: true) { send(approve: false) }
                    .disabled(missing.isEmpty || busy)
            } else {
                LButton("Reject…", kind: .secondary, outlineWhenOff: true) { rejecting = true }
                    .disabled(busy)
                LButton("Accept", icon: "checkmark", kind: .primary, outlineWhenOff: true) { send(approve: true) }
                    .disabled(busy)
            }
        }
    }

    private var missing: String { feedback.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var busy: Bool { answer.sending || model.actionInFlight || !model.access.canWrite }

    private func send(approve: Bool) {
        Task {
            guard await answer.verify(task, approve: approve, feedback: approve ? nil : missing, in: model, late: late) else { return }
            if approve { acceptedTick += 1 }
            dismiss()
        }
    }
}

// MARK: - shared pieces

private let answerFailure = "failure"

/// Under a long plan or result the banner is out of view: scroll to it, and say it.
@MainActor private func showFailure(_ error: String?, in proxy: ScrollViewProxy) {
    guard let error else { return }
    withAnimation(.lQuick) { proxy.scrollTo(answerFailure, anchor: .bottom) }
    AccessibilityNotification.Announcement(error).post()
}

private struct ApprovalHeader: View {
    @Environment(\.palette) private var p
    let kicker: String
    let title: String
    let shortId: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            // One text, so that the largest sizes wrap it as a sentence.
            Text("\(kicker) · \(Text(shortId).font(LType.mono.font(for: p)))")
                .ltype(.meta)
                .foregroundStyle(p.faint)
                .fixedSize(horizontal: false, vertical: true)
            Text(title)
                .ltype(.title)
                .foregroundStyle(p.text)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
        }
    }
}

private struct FeedbackField: View {
    @Environment(\.palette) private var p
    let prompt: String
    let note: String
    @Binding var text: String
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            TextField(prompt, text: $text, prompt: Text(prompt).foregroundStyle(p.muted), axis: .vertical)
                .lineLimit(3...6)
                .ltype(.body)
                .focused($focused)
                .padding(LSpace.m)
                .background(p.surface2, in: RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(focused ? p.accentLine : p.border, lineWidth: 1))
            Text(note)
                .ltype(.micro)
                .foregroundStyle(p.faint)
        }
        .transition(.opacity.combined(with: .move(edge: .bottom)))
        .onAppear { focused = true }
    }
}

/// Bottom-pinned, right-aligned action bar: one primary, the rest secondary/ghost.
private struct ApprovalActionBar<Content: View>: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    @ViewBuilder let content: Content

    var body: some View {
        // Side by side, the largest text sizes cut the labels: one button per line.
        let stacked = typeSize.isAccessibilitySize
        let layout = stacked ? AnyLayout(VStackLayout(spacing: LSpace.s)) : AnyLayout(HStackLayout(spacing: LSpace.s))
        VStack(spacing: 0) {
            LDivider()
            layout { content }
                .environment(\.lButtonsFillWidth, stacked)
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.horizontal, LSpace.l)
                .padding(.vertical, LSpace.s)
        }
        .background(p.surface)
    }
}

import SwiftUI
import UIKit   // the swipe that a locked sheet refuses

/// The sheet over the workflow page: the list of actions, and in the same sheet the action that
/// the person takes from it.
struct WorkflowPageSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let page: WorkflowPageModel
    /// The sheet keeps what it showed while it goes away.
    @State private var last: WorkflowPageModel.Sheet?

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                Group {
                    switch page.sheet ?? last {
                    case .actions: WorkflowActionList(page: page)
                    case let .action(sheet): WorkflowActionForm(sheet: sheet).id(ObjectIdentifier(sheet))
                    case nil: Color.clear
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(p.bg)
                .workflowNotice(page.saves)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.bg, for: .navigationBar)
        }
        .tint(p.accent)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .onAppear { last = page.sheet }
        .onChange(of: title) { if page.sheet != nil { last = page.sheet } }
    }

    private var title: String? {
        switch page.sheet {
        case nil: nil
        case .actions: ""
        case let .action(sheet): sheet.title
        }
    }
}

/// The sheet over the sheet of a task: one action of the task.
struct WorkflowTaskActionSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let sheet: WorkflowActionModel

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                WorkflowActionForm(sheet: sheet)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(p.bg)
                    .workflowNotice(sheet.page.saves)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.bg, for: .navigationBar)
        }
        .tint(p.accent)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }
}

/// "Workflow actions": every action of the workflow, and under each one that is off the reason of
/// the server (Android: the menu next to the main button).
private struct WorkflowActionList: View {
    @Environment(\.palette) private var p
    let page: WorkflowPageModel

    var body: some View {
        ScrollView {
            VStack(spacing: LSpace.m) {
                if let workflow = page.detail {
                    ForEach(WorkflowUx.listedActions(workflow, hasHuman: page.hasHuman), id: \.self) { group in
                        card(group, workflow)
                    }
                }
            }
            .padding(LSpace.l)
        }
        .navigationTitle("Workflow actions")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { Button("Done") { page.sheet = nil } }
        }
    }

    private func card(_ group: [WorkflowUx.MenuAction], _ workflow: WorkflowDto) -> some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        return VStack(spacing: 0) {
            ForEach(group, id: \.self) { action in
                if action != group.first { LDivider() }
                row(action, off: page.frozen ? WorkflowUx.frozenReason
                    : WorkflowUx.menuReason(workflow, action, hasHuman: page.hasHuman))
            }
        }
        .background(p.surface, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
    }

    @ViewBuilder private func row(_ action: WorkflowUx.MenuAction, off reason: String?) -> some View {
        if let reason {
            VStack(alignment: .leading, spacing: 2) {
                line(action.listLabel, .bodyEmph, p.muted)
                line(reason, .meta, p.text2)
            }
            .padding(.vertical, LSpace.s)
            .modifier(Cell())
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(action.listLabel), dimmed, \(reason)")
        } else {
            Button { page.choose(action) } label: {
                line(action.listLabel, .bodyEmph, action.danger ? p.danger : p.text).modifier(Cell())
            }
            .buttonStyle(.plain)
        }
    }

    private func line(_ text: String, _ type: LType, _ color: Color) -> some View {
        Text(text).ltype(type).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }

    private struct Cell: ViewModifier {
        func body(content: Content) -> some View {
            content
                .padding(.horizontal, LSpace.m)
                .frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
                .contentShape(Rectangle())
        }
    }
}

/// Check, then confirm: what the action does, its fields, the check, the save and one line that
/// says why the confirm button is off.
private struct WorkflowActionForm: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowActionModel
    @State private var asksAgain = false
    @State private var asksDiscard = false

    var body: some View {
        ScrollViewReader { scroll in form(scroll) }
    }

    private func form(_ scroll: ScrollViewProxy) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.m) {
                if !sheet.titleInBar { line(sheet.title, .headline, p.text).accessibilityAddTraits(.isHeader) }
                line(sheet.about, .body, p.text2)
                if let menu = sheet as? WorkflowMenuActionModel {
                    WorkflowMenuFields(sheet: menu)
                } else if let task = sheet as? WorkflowTaskActionModel {
                    WorkflowTaskFields(sheet: task)
                } else if let review = sheet as? WorkflowResultReviewModel {
                    WorkflowReviewFields(sheet: review)
                } else if let decision = sheet as? WorkflowDecisionModel {
                    WorkflowDecisionFields(sheet: decision)
                } else if let answer = sheet as? WorkflowStepAnswerModel {
                    WorkflowStepAnswerFields(sheet: answer, scroll: scroll)
                } else if let acceptance = sheet as? WorkflowAcceptanceModel {
                    WorkflowAcceptanceFields(sheet: acceptance)
                } else if let round = sheet as? WorkflowReviewRoundModel {
                    WorkflowReviewRoundFields(sheet: round)
                } else if let settings = sheet as? WorkflowSettingsModel {
                    WorkflowSettingsFields(sheet: settings)
                } else if let objective = sheet as? WorkflowObjectiveModel {
                    WorkflowObjectiveFields(sheet: objective)
                } else if let transfer = sheet as? WorkflowTransferModel {
                    WorkflowTransferFields(sheet: transfer)
                } else if let move = sheet as? WorkflowMoveModel {
                    WorkflowMoveFields(sheet: move)
                } else if let add = sheet as? WorkflowAddTasksModel {
                    WorkflowAddTasksFields(sheet: add)
                } else if let existing = sheet as? WorkflowImportModel {
                    WorkflowImportFields(sheet: existing)
                } else if let label = sheet.reasonLabel {
                    WorkflowTextField(label: label, text: $sheet.reason)
                }
                if sheet.checks { check }
                WorkflowSaveNotice(saves: sheet.page.saves)
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    Button { if sheet.danger { asksAgain = true } else { confirm() } } label: { WorkflowButtonLabel(sheet.confirmLabel) }
                        .buttonStyle(LButtonStyle(kind: sheet.confirmIsRed ? .danger : .primary, outlineWhenOff: true))
                        .disabled(!sheet.canConfirm)
                    if let hint = sheet.hint { line(hint, .meta, p.muted) }
                }
            }
            .padding(LSpace.l)
        }
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(sheet.titleInBar ? sheet.title : "")
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button { leave() } label: { Text("Close").foregroundStyle(sheet.locked ? p.muted : p.accent) }
                    .disabled(sheet.locked)
            }
        }
        // A swipe also hides the keyboard, so it must not throw a typed text away.
        .sheetStays(while: sheet.locked || sheet.isDirty || sheet.back?.isDirty == true) {
            if sheet.locked { sheet.page.saves.say(WorkflowSaves.stillSaving) } else { leave() }
        }
        .onChange(of: sheet.checkError ?? sheet.checkedNote) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
        .alert(sheet.title, isPresented: $asksAgain) {
            Button("Keep", role: .cancel) {}
            Button(sheet.confirmLabel, role: .destructive) { confirm() }
        } message: {
            Text("This cannot be undone from the phone. \(sheet.about)")
        }
        .alert("Discard your changes?", isPresented: $asksDiscard) {
            Button("Discard", role: .destructive) { sheet.close() }
            Button("Keep editing", role: .cancel) {}
        } message: {
            Text("What you changed here was not saved.")
        }
    }

    /// Close, or a swipe down.
    private func leave() {
        sheet.willLeave()
        if sheet.isDirty { asksDiscard = true } else { sheet.close() }
    }

    private var check: some View {
        VStack(alignment: .leading, spacing: LSpace.xs) {
            Button { Task { await sheet.check() } } label: {
                WorkflowButtonLabel(sheet.checking ? "Checking…" : sheet.checkLabel)
            }
            .buttonStyle(LButtonStyle(outlineWhenOff: true))
            .disabled(!sheet.canCheck)
            if let error = sheet.checkError { Banner(kind: .danger, text: error) }
            if let note = sheet.checkedNote { line(note, .meta, p.muted) }
        }
    }

    private func confirm() { sheet.confirm { model.leaveWorkflow(sheet.page.id) } }

    private func line(_ text: String, _ type: LType, _ color: Color) -> some View {
        Text(text).ltype(type).foregroundStyle(color).fixedSize(horizontal: false, vertical: true)
    }
}

/// The name over a field. VoiceOver says it with the field.
struct WorkflowFieldLabel: View {
    @Environment(\.palette) private var p
    let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).ltype(.meta).fontWeight(.semibold).foregroundStyle(p.text2).accessibilityHidden(true)
    }
}

/// A field under its name. The text wraps, and the field grows with it.
struct WorkflowTextField: View {
    @Environment(\.palette) private var p
    let label: String
    @Binding var text: String
    var lines = 2...8
    @FocusState private var focused: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFieldLabel(label)
            TextField("", text: $text, axis: .vertical)
                .lineLimit(lines)
                .ltype(.body)
                .foregroundStyle(p.text)
                .focused($focused)
                .padding(LSpace.m)
                .background(p.surface2, in: shape)
                .overlay(shape.strokeBorder(focused ? p.accentLine : p.border, lineWidth: 1))
                .contentShape(shape)
                .onTapGesture { focused = true }
                .accessibilityLabel(label)
                // An empty field takes a drag for itself, and the page does not scroll. This cover
                // gives the drag to the page and the tap to the field.
                .overlay {
                    if text.isEmpty, !focused {
                        Color.clear.contentShape(shape).onTapGesture { focused = true }.accessibilityHidden(true)
                    }
                }
        }
    }
}

// MARK: a sheet that cannot close now

private extension View {
    /// While `locked`, a swipe down does not close the sheet; it calls `refused`.
    func sheetStays(while locked: Bool, refused: @escaping () -> Void) -> some View {
        interactiveDismissDisabled(locked).background(SheetSwipeWatcher(refused: refused).accessibilityHidden(true))
    }
}

/// SwiftUI does not say that a person tried to swipe a locked sheet away. UIKit tells it to the
/// delegate of the presentation: this one listens and gives every other call to SwiftUI's own.
private struct SheetSwipeWatcher: UIViewControllerRepresentable {
    let refused: () -> Void

    func makeUIViewController(context: Context) -> Watcher { Watcher() }

    func updateUIViewController(_ watcher: Watcher, context: Context) { watcher.delegate.refused = refused }

    final class Watcher: UIViewController {
        let delegate = Delegate()

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            var top: UIViewController = self
            while let parent = top.parent { top = parent }
            guard let presentation = top.presentationController, presentation.delegate !== delegate else { return }
            delegate.original = presentation.delegate
            presentation.delegate = delegate
        }
    }

    final class Delegate: NSObject, UIAdaptivePresentationControllerDelegate {
        weak var original: UIAdaptivePresentationControllerDelegate?
        var refused: () -> Void = {}

        func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
            original?.presentationControllerDidAttemptToDismiss?(presentationController)
            refused()
        }

        override func responds(to selector: Selector!) -> Bool {
            super.responds(to: selector) || original?.responds(to: selector) == true
        }

        override func forwardingTarget(for selector: Selector!) -> Any? {
            original?.responds(to: selector) == true ? original : super.forwardingTarget(for: selector)
        }
    }
}

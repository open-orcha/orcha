import SwiftUI

/// What happens with a save (Android: `OperationNotice`): it is on its way, it got no reply, or the
/// server refused it. It shows on the workflow page and in the open action sheet.
struct WorkflowSaveNotice: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let saves: WorkflowSaves

    var body: some View {
        Group {
            switch saves.operation {
            case nil: EmptyView()
            case let .sending(label): Banner(kind: .info, text: Self.sending(label))
            case let .refused(message): Banner(kind: .danger, text: message, action: "Dismiss") { saves.dismiss() }
            case let .unclear(_, message, _):
                VStack(alignment: .leading, spacing: LSpace.s) {
                    Banner(kind: .warn, text: message)
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: LSpace.s) { choices(wide: false) }
                        VStack(spacing: LSpace.s) { choices(wide: true) }
                    }
                }
            }
        }
        .onChange(of: spoken, initial: true) { _, text in
            if let text { AccessibilityNotification.Announcement(text).post() }
        }
    }

    @ViewBuilder private func choices(wide: Bool) -> some View {
        Button { saves.checkSaved() } label: { WorkflowButtonLabel("Check saved result", wide: wide) }
            .buttonStyle(LButtonStyle())
        Button { saves.retrySame() } label: { WorkflowButtonLabel("Retry same request", wide: wide) }
            .buttonStyle(LButtonStyle())
    }

    private static func sending(_ label: String) -> String { "Saving… keep this screen open. (\(label))" }

    private var spoken: String? {
        switch saves.operation {
        case nil: nil
        case let .sending(label): Self.sending(label)
        case let .unclear(_, message, _), let .refused(message): message
        }
    }
}

/// The text of a button of the workflow screens; `wide` fills the line.
struct WorkflowButtonLabel: View {
    let text: String
    var wide: Bool

    init(_ text: String, wide: Bool = true) {
        self.text = text
        self.wide = wide
    }

    var body: some View {
        Text(text).ltype(.bodyEmph).multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: wide ? .infinity : nil)
    }
}

extension View {
    /// The short text of a save over the lower edge. Only the screen on top shows it.
    func workflowNotice(_ saves: WorkflowSaves, shown: Bool = true) -> some View {
        modifier(WorkflowNoticePill(saves: saves, shown: shown))
    }
}

private struct WorkflowNoticePill: ViewModifier {
    let saves: WorkflowSaves
    let shown: Bool

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if shown, let notice = saves.notice {
                    WorkflowNoticeText(notice: notice) { saves.clear(notice) }
                        .padding(.horizontal, LSpace.m)
                        .padding(.bottom, LSpace.s)
                        .transition(.opacity)
                        .task(id: notice.id) {
                            AccessibilityNotification.Announcement(notice.text).post()
                            guard notice.message.restore == nil else { return }
                            // As long as a short Android snackbar.
                            try? await Task.sleep(for: .seconds(4))
                            if !Task.isCancelled { saves.clear(notice) }
                        }
                }
            }
            .lAnimation(.lQuick, value: shown ? saves.notice?.id : nil)
    }
}

/// The text of a save. After a hide it has Restore and a close button, and it waits for the person.
private struct WorkflowNoticeText: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var typeSize
    let notice: WorkflowSaves.Notice
    let close: () -> Void

    var body: some View {
        Group {
            if let id = notice.message.restore {
                let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0))
                    : AnyLayout(HStackLayout(spacing: LSpace.xs))
                layout {
                    text.frame(maxWidth: .infinity, alignment: .leading)
                    HStack(spacing: LSpace.xs) {
                        Button("Restore") {
                            close()
                            Task { await model.workflows.restore(id) }
                        }
                        .ltype(.bodyEmph)
                        // The ground is the text colour of this theme: the accent of the other one is readable on it.
                        .foregroundStyle(Palette.current(.auto, skin: model.skinMode, systemDark: scheme != .dark).accent)
                        .frame(minWidth: 44, minHeight: 44)
                        if typeSize.isAccessibilitySize { Spacer(minLength: 0) }
                        Button("Close", systemImage: "xmark", action: close)
                            .labelStyle(.iconOnly)
                            .ltype(.bodyEmph)
                            .foregroundStyle(p.bg)
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .buttonStyle(.plain)
                }
                .padding(.leading, LSpace.l)
                .padding(.trailing, LSpace.s)
                .padding(.vertical, LSpace.xs)
            } else {
                text.multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, LSpace.l)
                    .padding(.vertical, LSpace.m)
            }
        }
        .background(p.text, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }

    private var text: some View {
        Text(notice.text).ltype(.bodyEmph).foregroundStyle(p.bg).fixedSize(horizontal: false, vertical: true)
    }
}

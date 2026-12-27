import SwiftUI

/// App root: Containers home until a workspace is open, then the tabbed workspace.
struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
            Group {
                if model.selectedContainer == nil {
                    ContainersHomeScreen()
                } else {
                    WorkspaceScreen()
                        // Over the screens and not in their place: a text that is not sent yet stays.
                        .overlay { pairAgain }
                }
            }
            .alert("One more step on the computer", isPresented: Binding(
                get: { model.pairingNotice != nil }, set: { if !$0 { model.pairingNotice = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(model.pairingNotice ?? "")
            }
            .lAnimation(.lQuick, value: model.selectedContainer?.id)
            .toastOverlay()
        }
    }

    @ViewBuilder private var pairAgain: some View {
        if let project = model.selectedContainer, let reason = model.pairAgain[project.id] {
            PairAgainScreen(project: project, reason: reason)
        }
    }
}

/// Snackbar-ish transient feedback for AppModel.toast (iOS top-banner idiom).
private struct ToastOverlay: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p

    func body(content: Content) -> some View {
        content.overlay(alignment: .top) {
            if let toast = model.toast {
                HStack(spacing: LSpace.s) {
                    Image(systemName: model.toastWarns ? "exclamationmark.circle.fill" : "checkmark.circle.fill")
                        .foregroundStyle(model.toastWarns ? p.warn : p.ok)
                        .accessibilityHidden(true)
                    Text(toast)
                        .ltype(.bodyEmph)
                        .foregroundStyle(p.text)
                }
                .padding(.horizontal, LSpace.l)
                .padding(.vertical, LSpace.s + 2)
                .accessibilityElement(children: .combine)
                .modifier(ToastSurface(raised: p.raised, border: p.border2))
                .padding(.top, 8)
                .transition(.move(edge: .top).combined(with: .opacity))
                .task {
                    try? await Task.sleep(for: .seconds(2.4))
                    model.toast = nil
                }
            }
        }
        .lAnimation(.lSpring, value: model.toast != nil)
    }
}

extension View {
    func toastOverlay() -> some View {
        modifier(ToastOverlay())
    }
}

/// Toast chrome: Liquid Glass capsule on iOS 26, raised-surface capsule earlier.
private struct ToastSurface: ViewModifier {
    let raised: Color
    let border: Color

    func body(content: Content) -> some View {
        if #available(iOS 26, *) {
            content.glassEffect(.regular, in: .capsule)
        } else {
            content
                .background(raised, in: Capsule())
                .overlay(Capsule().strokeBorder(border, lineWidth: 1))
                .shadow(color: .black.opacity(0.12), radius: 8, y: 3)
        }
    }
}

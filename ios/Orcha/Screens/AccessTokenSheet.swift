import SwiftUI

/// Settings › Access token: sign in again through GitHub, or paste, change or remove the token
/// of one server. A sheet and not an alert: at large text an alert hides its last buttons under
/// the keyboard. The sign-in runs while the sheet is open, so a failure shows next to the
/// button and the person can try again or paste a token right there.
struct AccessTokenSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @ScaledMetric(relativeTo: .body) private var markSize: CGFloat = 15
    let container: StoredContainer
    let onSignedIn: () -> Void

    @State private var token = ""
    @State private var signingIn = false
    @State private var failure: String?
    @State private var detent: PresentationDetent = .medium
    @FocusState private var tokenFocused: Bool

    private var draft: String { token.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollView {
                    VStack(alignment: .leading, spacing: LSpace.l) {
                        Text("Sent with every request to \(container.displayName) and all projects on its server.")
                            .ltype(.meta)
                            .foregroundStyle(p.muted)
                        signInSection
                        pasteSection
                        if container.accessToken != nil { removeButton }
                    }
                    .padding(LSpace.l)
                }
                .background(p.bg)
            }
            .navigationTitle("Access token")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents(typeSize.isAccessibilitySize ? [.large] : [.medium, .large], selection: $detent)
        .presentationBackground(p.bg)
    }

    private var signInSection: some View {
        VStack(alignment: .leading, spacing: LSpace.s) {
            Button(action: signIn) {
                HStack(spacing: LSpace.s) {
                    GitHubMark()
                        .frame(width: markSize, height: markSize)
                        .accessibilityHidden(true)
                    Text(signingIn ? "Waiting for GitHub…" : "Sign in again")
                        .ltype(.bodyEmph)
                        .multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
            }
            .buttonStyle(LButtonStyle(kind: .primary))
            .disabled(signingIn)
            if let failure {
                Banner(kind: .danger, text: failure)
            }
            Text("Gets a fresh token through GitHub.")
                .ltype(.meta)
                .foregroundStyle(p.muted)
        }
    }

    private var pasteSection: some View {
        LSection("Or paste a token") {
            VStack(alignment: .leading, spacing: LSpace.s) {
                SecureField("Team access token", text: $token)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($tokenFocused)
                    .submitLabel(.done)
                    .onSubmit(save)
                    .pairingField(p, focused: tokenFocused)
                    .accessibilityLabel("Access token")
                Text("Only if your admin gave you one.")
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                LButton("Save", kind: .secondary, action: save)
                    .disabled(draft.isEmpty || signingIn)
            }
        }
    }

    private var removeButton: some View {
        LCard(padding: 0) {
            Button(role: .destructive) {
                model.setAccessToken(container.id, to: nil)
                dismiss()
            } label: {
                Text("Remove token")
                    .ltype(.bodyEmph)
                    .foregroundStyle(p.danger)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.horizontal, LSpace.m)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.lRow)
            .disabled(signingIn)
        }
    }

    private func save() {
        guard !draft.isEmpty, !signingIn else { return }
        model.setAccessToken(container.id, to: draft)
        model.toast = "Access token saved"
        dismiss()
    }

    private func signIn() {
        tokenFocused = false
        failure = nil
        signingIn = true
        Task {
            let result = await model.signInAgain(container.id)
            signingIn = false
            switch result {
            case .signedIn:
                dismiss()
                onSignedIn()
            case .cancelled: break
            case let .failed(message):
                failure = message
                detent = .large // the message takes room: keep Remove token in sight
                AccessibilityNotification.Announcement(message).post()
            }
        }
    }
}

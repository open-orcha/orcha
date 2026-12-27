import SwiftUI

/// A project that was paired with a one-time code and cannot answer: the computer refused the key, the
/// key is gone, or a different computer answered. The way on is a new code. There is no way to go on
/// with a different certificate.
struct PairAgainScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let project: StoredContainer
    let reason: PairAgain
    @State private var scanning = false
    @State private var typing = false
    @State private var trying = false

    var body: some View {
        GeometryReader { area in
          ScrollView {
            StateLayout(title: "Pair this phone again", sub: PairingWords.detail(reason, project: project.displayName), danger: true) {
                Image(systemName: "lock.iphone")
                    .font(.system(size: 28, weight: .regular))
                    .foregroundStyle(p.danger)
            } actions: {
                VStack(spacing: LSpace.s) {
                    OrchaCard {
                        ForEach(Array(PairingWords.steps.enumerated()), id: \.offset) { n, step in
                            Text("\(n + 1)  \(step)").frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                    .font(p.uiFont(13))
                    .foregroundStyle(p.text2)
                    .padding(.bottom, LSpace.xs)
                    LButton("Scan the new code", icon: "qrcode.viewfinder", kind: .primary) { scanning = true }
                    LButton("Type the address and code", icon: "keyboard", kind: .secondary) {
                        if model.pairingCode.isEmpty { model.connectDraft = project.shownAddress }
                        typing = true
                    }
                    if reason != .noKey {
                        LButton(trying ? "Trying…" : "Try again", icon: "arrow.clockwise", kind: .ghost) {
                            Task {
                                trying = true
                                await model.tryPairingAgain(project.id)
                                trying = false
                            }
                        }
                        .disabled(trying)
                    }
                    LButton("All projects", icon: "chevron.left", kind: .ghost) { model.closeWorkspace() }
                }
            }
            .padding(.vertical, LSpace.l)
            .frame(maxWidth: .infinity, minHeight: area.size.height)
          }
          .scrollBounceBehavior(.basedOnSize)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(p.bg)
        .accessibilityAddTraits(.isModal)
        .pairingFlow(scanning: $scanning, typing: $typing)
    }
}

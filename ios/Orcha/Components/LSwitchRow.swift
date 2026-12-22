import SwiftUI

/// A switch with its title, what it does, and (when it cannot change) why.
struct LSwitchRow: View {
    @Environment(\.palette) private var p
    let title: String
    var detail: String?
    var note: String?
    let isOn: Bool
    let disabled: Bool
    let onChange: (Bool) -> Void

    var body: some View {
        Toggle(isOn: Binding(get: { isOn }, set: { onChange($0) })) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).ltype(.bodyEmph).foregroundStyle(p.text)
                if let detail { Text(detail).ltype(.meta).foregroundStyle(p.muted) }
                if let note { Text(note).ltype(.meta).foregroundStyle(p.text2) }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .tint(p.accent)
        .disabled(disabled)
        .padding(.horizontal, LSpace.m)
        .padding(.vertical, LSpace.s)
        .frame(minHeight: 44)
        .accessibilityLabel(title)
        .accessibilityHint([detail, note].compactMap { $0 }.joined(separator: " "))
    }
}

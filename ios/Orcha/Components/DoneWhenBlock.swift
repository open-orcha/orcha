import SwiftUI

/// "Done when" — the definition of done as green-check lines, with its bold, code and links.
struct DoneWhenBlock: View {
    @Environment(\.palette) private var p
    let definitionOfDone: String?
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Done when")
                .ltype(compact ? .micro : .meta)
                .foregroundStyle(p.faint)
                .accessibilityAddTraits(.isHeader)
            DoneWhenLines(definitionOfDone: definitionOfDone)
        }
    }
}

/// The lines alone, for a place that has its own heading: one tick for each line.
struct DoneWhenLines: View {
    @Environment(\.palette) private var p
    let definitionOfDone: String?

    static func lines(_ definitionOfDone: String?) -> [String] {
        (definitionOfDone ?? "")
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .map { $0.hasPrefix("- ") ? String($0.dropFirst(2)) : $0 }
            .filter { !$0.isEmpty }
    }

    var body: some View {
        let lines = Self.lines(definitionOfDone)
        VStack(alignment: .leading, spacing: 6) {
            if lines.isEmpty {
                Text("No definition of done was provided.")
                    .ltype(.body)
                    .foregroundStyle(p.faint)
            }
            ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                HStack(alignment: .firstTextBaseline, spacing: LSpace.s) {
                    Image(systemName: "checkmark.circle")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(p.ok)
                        .accessibilityHidden(true)
                    ChatInlineText(text: line)
                        .ltype(.body)
                        .foregroundStyle(p.text)
                }
            }
        }
    }
}

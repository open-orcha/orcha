import SwiftUI

/// A CSV file as a table: the first row is the header, wide tables scroll to the side, and a tap on a
/// row shows its long cells in full (tap again to fold it).
struct FileTableView: View {
    @Environment(\.palette) private var p
    // 8 a letter for the 13 pt text (as in chat tables): 7 cut short words with "…".
    @ScaledMetric(relativeTo: .footnote) private var letter: CGFloat = 8
    let table: FileTable
    @State private var open: Set<Int> = []

    var body: some View {
        if table.rows.isEmpty {
            Text("Empty table.").ltype(.meta).foregroundStyle(p.muted)
        } else {
            VStack(alignment: .leading, spacing: LSpace.s) {
                let widths = table.longest.map { min(max(CGFloat($0) * letter + 24, 64), max(220, letter * 26)) }
                ScrollView(.horizontal) {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(table.rows.indices, id: \.self) { r in
                            if r > 0 { LDivider() }
                            row(r, widths)
                        }
                    }
                }
                .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
                .background(p.surface)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
                if let note = table.note { Text(note).ltype(.meta).foregroundStyle(p.muted) }
            }
        }
    }

    private func row(_ r: Int, _ widths: [CGFloat]) -> some View {
        let cells = table.rows[r]
        let isOpen = open.contains(r)
        return Button {
            open.formSymmetricDifference([r])
        } label: {
            HStack(alignment: .top, spacing: 0) {
                ForEach(cells.indices, id: \.self) { c in
                    Text(cells[c])
                        .ltype(.meta)
                        .fontWeight(r == 0 ? .semibold : nil)
                        .foregroundStyle(r == 0 ? p.text : p.text2)
                        .lineLimit(isOpen ? nil : 1)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 10)
                        .frame(width: widths[c], alignment: .leading)
                }
            }
            .padding(.vertical, 6)
            .frame(minHeight: 44)
            .background(r == 0 ? p.surface2 : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(spoken(r))
        .accessibilityAddTraits(r == 0 ? .isHeader : [])
        .accessibilityValue(isOpen ? "Expanded" : "Collapsed")
        .accessibilityHint(isOpen ? "Folds the row" : "Shows the full row")
    }

    /// A row is one element: "Plant Basil, Price 3.50".
    private func spoken(_ r: Int) -> String {
        let cells = table.rows[r]
        guard r > 0 else { return "Columns: " + cells.filter { !$0.isEmpty }.joined(separator: ", ") }
        return cells.indices.filter { !cells[$0].isEmpty }.map { "\(table.rows[0][$0]) \(cells[$0])" }.joined(separator: ", ")
    }
}

/// The text of a file: a table for CSV, line breaks for JSON, else as it is.
struct FileTextPreview: View {
    @Environment(\.palette) private var p
    let text: String
    let table: FileTable?

    /// Off the main actor: a file can have many cells.
    nonisolated static func prepare(_ text: String, name: String, csv: Bool, json: Bool, truncated: Bool) -> (text: String, table: FileTable?) {
        if csv { return (text, FileTable(text, name: name)) }
        // The start of a long JSON file is not JSON.
        return (json && !truncated ? FileJson.pretty(text) : text, nil)
    }

    var body: some View {
        if let table {
            FileTableView(table: table)
        } else {
            LCard {
                ScrollView(.horizontal) {
                    Text(text.isEmpty ? "(empty file)" : text)
                        .ltype(.mono).foregroundStyle(p.text2)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: true, vertical: false)
                }
            }
        }
    }
}

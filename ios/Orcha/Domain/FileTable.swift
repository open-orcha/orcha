import Foundation

/// A CSV or TSV file as rows for the preview: quotes, quotes in quotes and line breaks in a cell.
/// The first row is the header. Long files stop at `maxRows`, wide ones at `maxColumns`.
struct FileTable: Equatable {
    static let maxRows = 200
    static let maxColumns = 40

    /// With the header; every row has `columns` cells.
    var rows: [[String]] = []
    var columns = 0
    /// Why a part of the file is not here; nil when all of it is.
    var note: String?
    /// The longest line of each column, in letters. Counted once: the view asks for it on each draw.
    var longest: [Int] = []

    init(_ text: String, name: String) {
        let found = Self.parse(text, name.lowercased().hasSuffix(".tsv") ? "\t" : ",", limit: Self.maxRows + 2)
        let widest = found.map(\.count).max() ?? 0
        guard found.contains(where: { $0.contains { !$0.isEmpty } }) else { return }
        columns = min(widest, Self.maxColumns)
        rows = found.prefix(Self.maxRows + 1).map { row in (0..<columns).map { $0 < row.count ? row[$0] : "" } }
        let cut = [found.count > Self.maxRows + 1 ? "\(Self.maxRows) rows" : nil,
                   widest > Self.maxColumns ? "\(Self.maxColumns) columns" : nil].compactMap { $0 }
        if !cut.isEmpty { note = "Showing the first \(cut.joined(separator: " and "))." }
        longest = (0..<columns).map { c in
            rows.map { $0[c].split(whereSeparator: \.isNewline).map(\.count).max() ?? 0 }.max() ?? 0
        }
    }

    /// Reads Unicode scalars: "\r\n" is one `Character` in Swift, and would never match a line break.
    private static func parse(_ text: String, _ delimiter: Unicode.Scalar, limit: Int) -> [[String]] {
        var rows: [[String]] = []
        var row: [String] = []
        var cell = String.UnicodeScalarView()
        var quoted = false
        func endCell() { row.append(String(cell)); cell.removeAll() }
        let scalars = text.unicodeScalars
        var i = scalars.startIndex
        while i < scalars.endIndex, rows.count < limit {
            let c = scalars[i]
            let next = scalars.index(after: i)
            if quoted {
                if c == "\"", next < scalars.endIndex, scalars[next] == "\"" {
                    cell.append(c)
                    i = scalars.index(after: next)
                    continue
                }
                if c == "\"" { quoted = false } else { cell.append(c) }
            } else if c == "\"", cell.isEmpty {
                quoted = true
            } else if c == delimiter {
                endCell()
            } else if c == "\n" {
                endCell()
                rows.append(row)
                row = []
            } else if c != "\r" {
                cell.append(c)
            }
            i = next
        }
        if rows.count < limit, !cell.isEmpty || !row.isEmpty { endCell(); rows.append(row) }
        return rows
    }
}

enum FileJson {
    /// The same JSON with line breaks and two spaces for each level. Order and numbers stay as they are
    /// in the file. Text that is not JSON comes back unchanged.
    static func pretty(_ text: String) -> String {
        guard (try? JSONSerialization.jsonObject(with: Data(text.utf8), options: .fragmentsAllowed)) != nil else { return text }
        var out = String.UnicodeScalarView()
        var depth = 0
        var inString = false, escaped = false
        var opened: Unicode.Scalar?
        func newLine() { out.append("\n"); for _ in 0..<(depth * 2) { out.append(" ") } }
        for c in text.unicodeScalars {
            if inString {
                out.append(c)
                if escaped { escaped = false } else if c == "\\" { escaped = true } else if c == "\"" { inString = false }
                continue
            }
            if [" ", "\n", "\r", "\t", "\u{FEFF}"].contains(c) { continue }
            if c == "}" || c == "]" {
                depth -= 1
                // Nothing between the two: "{}" stays on its line.
                if opened == nil { newLine() }
                opened = nil
                out.append(c)
                continue
            }
            if opened != nil { newLine(); opened = nil }
            out.append(c)
            switch c {
            case "{", "[": depth += 1; opened = c
            case ",": newLine()
            case ":": out.append(" ")
            case "\"": inString = true
            default: break
            }
        }
        return String(out)
    }
}

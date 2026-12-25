import Foundation

/// Chat-scale markdown for agent-authored turn content (web `mdText` parity, the
/// subset the portal renders: headings, bold/italic, inline code, fenced blocks,
/// lists, tick boxes, pipe tables, links, horizontal rules, paragraphs).
///
/// Approach — the most maintainable native split:
///   * BLOCK segmentation is a small custom pass (fenced code, headings, rules,
///     list items, paragraphs) because Foundation's full-markdown init flattens
///     blocks into PresentationIntents that SwiftUI `Text` ignores.
///   * INLINE formatting inside each block goes through
///     `AttributedString(markdown:)` with `.inlineOnlyPreservingWhitespace` —
///     bold, italic, `code`, and [links](…) parse natively, and fenced-block
///     content never reaches it (verbatim by construction).
/// There is no HTML sink (SwiftUI `Text`), so escape-safety is structural; link
/// FOLLOWING is still restricted by the rendering view (http(s) + the in-app
/// task scheme only).
enum ChatMarkdown {

    /// One rendered block. `listItem.marker` is presentation-ready ("•" / "3.").
    enum Block: Equatable {
        case heading(level: Int, text: String)
        case paragraph(String)
        case code(String)
        case listItem(depth: Int, marker: String, text: String)
        case task(checked: Bool, depth: Int, text: String)
        case table(Table)
        case rule
    }

    /// A pipe table. Each row has as many cells as the header.
    struct Table: Equatable {
        enum Align: Equatable { case leading, center, trailing }
        var header: [String]
        var aligns: [Align]
        var rows: [[String]]

        /// The longest text of each column as it is drawn, without the marks.
        var longest: [Int] {
            header.indices.map { c in
                ([header] + rows).map { ChatMarkdown.inline($0[c]).characters.count }.max() ?? 0
            }
        }
    }

    // MARK: block segmentation

    private static let headingRe = /^ {0,3}(#{1,6})\s+(.+)$/
    private static let ruleRe = /^ {0,3}(?:-{3,}|\*{3,}|_{3,})\s*$/
    /// The line under a table's header: `| --- | :---: | ---: |`, two columns or more.
    private static let tableRuleRe = /^\s*\|?\s*:?-+:?\s*(?:\|\s*:?-+:?\s*)+\|?\s*$/
    private static let taskRe = /^(\s*)[-*+]\s+\[([ xX])\]\s+(\S.*)$/
    private static let listRe = /^(\s*)(?:([-*+])|(\d{1,9})[.)])\s+(\S.*)$/

    static func blocks(_ src: String) -> [Block] {
        let lines = src.replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: "\n")
        var out: [Block] = []
        var para: [String] = []

        func flushParagraph() {
            guard !para.isEmpty else { return }
            out.append(.paragraph(para.joined(separator: "\n")))
            para.removeAll()
        }

        var i = 0
        while i < lines.count {
            let line = lines[i]
            let trimmed = line.trimmingCharacters(in: .whitespaces)

            // Fenced code ```lang … ``` — contents verbatim, never inline-formatted.
            if trimmed.hasPrefix("```") {
                flushParagraph()
                var body: [String] = []
                var j = i + 1
                while j < lines.count, !lines[j].trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                    body.append(lines[j])
                    j += 1
                }
                out.append(.code(body.joined(separator: "\n")))
                i = j + 1               // skip the closing fence (or run off the end)
                continue
            }
            if trimmed.isEmpty {         // blank line = paragraph break
                flushParagraph()
                i += 1
                continue
            }
            if line.contains("|"), i + 1 < lines.count, lines[i + 1].wholeMatch(of: tableRuleRe) != nil {
                flushParagraph()
                let header = cells(line)
                let rules = cells(lines[i + 1])
                var rows: [[String]] = []
                var j = i + 2
                while j < lines.count, lines[j].contains("|") {
                    let row = cells(lines[j])
                    rows.append(header.indices.map { $0 < row.count ? row[$0] : "" })
                    j += 1
                }
                let aligns = header.indices.map { $0 < rules.count ? align(rules[$0]) : .leading }
                out.append(.table(Table(header: header, aligns: aligns, rows: rows)))
                i = j
                continue
            }
            if let m = line.wholeMatch(of: headingRe) {
                flushParagraph()
                // h5/h6 clamp to chat-scale h4, matching the portal.
                let level = min(m.1.count, 4)
                out.append(.heading(level: level, text: String(m.2).trimmingCharacters(in: .whitespaces)))
                i += 1
                continue
            }
            if line.wholeMatch(of: ruleRe) != nil {
                flushParagraph()
                out.append(.rule)
                i += 1
                continue
            }
            if let m = line.wholeMatch(of: taskRe) {
                flushParagraph()
                out.append(.task(checked: m.2 != " ", depth: depth(m.1), text: String(m.3)))
                i += 1
                continue
            }
            if let m = line.wholeMatch(of: listRe) {
                flushParagraph()
                let marker = m.3.map { "\($0)." } ?? "•"
                out.append(.listItem(depth: depth(m.1), marker: marker, text: String(m.4)))
                i += 1
                continue
            }
            para.append(line)
            i += 1
        }
        flushParagraph()
        return out
    }

    /// Two spaces (or one tab) before the marker nest an item one step.
    private static func depth(_ indent: Substring) -> Int {
        indent.replacingOccurrences(of: "\t", with: "  ").count / 2
    }

    /// The cells of one table line; `\|` is a bar in the text.
    private static func cells(_ line: String) -> [String] {
        var row = line.replacingOccurrences(of: "\\|", with: "\u{0}").trimmingCharacters(in: .whitespaces)
        if row.hasPrefix("|") { row.removeFirst() }
        if row.hasSuffix("|") { row.removeLast() }
        return row.components(separatedBy: "|").map {
            $0.replacingOccurrences(of: "\u{0}", with: "|").trimmingCharacters(in: .whitespaces)
        }
    }

    private static func align(_ rule: String) -> Table.Align {
        guard rule.hasSuffix(":") else { return .leading }
        return rule.hasPrefix(":") ? .center : .trailing
    }

    // MARK: inline formatting

    /// The collapsed text of the task page's plan and result cards (Android `PreviewText.clean`,
    /// rows 441, 442, 446, 448). The text is shown inline, so block marks would show as raw
    /// characters: a heading mark (1-6 "#" and a space) is dropped, so "## Plan" reads "Plan" but
    /// "#42 is fixed" keeps "#42"; a table shows its cells joined by " · " and its rule line
    /// ("|---|---|") is dropped. A table is found with the same rule as the full review sheet.
    /// Inline formatting then runs like any other preview.
    static func preview(_ body: String) -> String {
        let lines = body.components(separatedBy: "\n")
        var out: [String] = []
        var i = 0
        while i < lines.count {
            let line = lines[i]
            if line.contains("|"), i + 1 < lines.count, lines[i + 1].wholeMatch(of: tableRuleRe) != nil {
                out.append(previewCells(line))
                var j = i + 2
                while j < lines.count, lines[j].contains("|"), !lines[j].trimmingCharacters(in: .whitespaces).isEmpty {
                    out.append(previewCells(lines[j]))
                    j += 1
                }
                i = j
            } else {
                out.append(dropHeadingMark(line))
                i += 1
            }
        }
        return out.joined(separator: "\n")
    }

    private static let headingMarkRe = /^\s*#{1,6}(?:\s+|$)/

    private static func dropHeadingMark(_ line: String) -> String {
        guard let m = line.prefixMatch(of: headingMarkRe) else { return String(line.drop { $0.isWhitespace }) }
        return String(line[m.range.upperBound...])
    }

    private static func previewCells(_ line: String) -> String {
        cells(dropHeadingMark(line)).filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// Inline markdown (bold / italic / `code` / links) via Foundation's parser;
    /// a malformed span degrades to the plain text, never an error.
    static func inline(_ text: String) -> AttributedString {
        var options = AttributedString.MarkdownParsingOptions()
        options.interpretedSyntax = .inlineOnlyPreservingWhitespace
        return (try? AttributedString(markdown: text, options: options)) ?? AttributedString(text)
    }

    /// Inline formatting + bare task-id references made tappable (GH #140 parity
    /// with `LinkedMessageText`): tokens resolving to a real task get the in-app
    /// `orcha-task:` link. Existing links and inline-code runs are left alone.
    static func inline(_ text: String, tasks: [TaskDto]) -> AttributedString {
        linkifyTaskRefs(inline(text), tasks: tasks)
    }

    private static let taskRefRe = /[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})?/

    static func linkifyTaskRefs(_ attr: AttributedString, tasks: [TaskDto]) -> AttributedString {
        guard !tasks.isEmpty else { return attr }
        // Collect (character offset, length, url) first — indices are only safe on
        // the instance they came from, so mutations re-resolve offsets below.
        var links: [(offset: Int, length: Int, url: URL)] = []
        for run in attr.runs {
            guard run.link == nil else { continue }
            if let intent = run.inlinePresentationIntent, intent.contains(.code) { continue }
            let runOffset = attr.characters.distance(from: attr.startIndex, to: run.range.lowerBound)
            let text = String(attr.characters[run.range])
            for m in text.matches(of: taskRefRe) {
                // Word-boundary guard (the regex itself can't anchor mid-run cheaply).
                if m.range.lowerBound > text.startIndex,
                   isWordChar(text[text.index(before: m.range.lowerBound)]) { continue }
                if m.range.upperBound < text.endIndex, isWordChar(text[m.range.upperBound]) { continue }
                guard let task = MobileUx.resolveTaskRef(String(m.0), in: tasks),
                      let url = MobileUx.taskLinkURL(task.id) else { continue }
                links.append((
                    offset: runOffset + text.distance(from: text.startIndex, to: m.range.lowerBound),
                    length: text.distance(from: m.range.lowerBound, to: m.range.upperBound),
                    url: url
                ))
            }
        }
        guard !links.isEmpty else { return attr }
        var result = attr
        for link in links {
            let start = result.characters.index(result.startIndex, offsetBy: link.offset)
            let end = result.characters.index(start, offsetBy: link.length)
            result[start..<end].link = link.url
        }
        return result
    }

    private static func isWordChar(_ c: Character) -> Bool {
        c.isLetter || c.isNumber || c == "_" || c == "-"
    }
}

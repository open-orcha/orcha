import SwiftUI

/// Renders agent-authored chat content as chat-scale markdown (web `mdText`
/// parity): headings, bold/italic, inline code, fenced blocks (mono + horizontal
/// scroll), lists, tick boxes, tables (horizontal scroll), links, and rules. Task-id references stay tappable (GH #140),
/// external links open in Safari; any other scheme is discarded, mirroring the
/// portal's http(s)-only rule.
struct ChatMarkdownView: View {
    @Environment(\.palette) private var p
    @Environment(\.workflowLinks) private var workflowLinks
    let text: String
    var tasks: [TaskDto] = []
    var onTapTask: ((String) -> Void)?
    /// Portal-link chips (request-screen parity): when set, portal paths and links on the
    /// paired portal (`portalBase`) render as "↗ Open task · …" and call this on tap.
    var portalBase: String? = nil
    var onTapPortal: ((PortalLink) -> Void)? = nil

    var body: some View {
        let blocks = ChatMarkdown.blocks(text)
        VStack(alignment: .leading, spacing: LSpace.s) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                blockView(block)
            }
        }
        .environment(\.openURL, Self.linkRouting(onTapTask: onTapTask, onTapPortal: onTapPortal))
    }

    /// Where a tapped link goes: portal chips and task refs stay in the app; only http(s)
    /// links open outside it (portal parity — javascript:, data: and custom schemes stay inert).
    static func linkRouting(onTapTask: ((String) -> Void)?, onTapPortal: ((PortalLink) -> Void)?) -> OpenURLAction {
        OpenURLAction { url in
            if let link = PortalLinks.link(fromURL: url) {
                onTapPortal?(link)
                return .handled
            }
            if let taskId = MobileUx.taskIdFromLinkURL(url) {
                onTapTask?(taskId)
                return .handled
            }
            return ["http", "https"].contains(url.scheme?.lowercased() ?? "") ? .systemAction : .discarded
        }
    }

    /// Inline markdown + task-ref links (and portal chips when `portalLinks`), with every link
    /// run made visually distinct (accent + underline) whatever the ambient foreground.
    static func styledInline(_ text: String, tasks: [TaskDto], portalLinks: Bool, portalBase: String?,
                             workflows: WorkflowLinks? = nil, accent: Color) -> AttributedString {
        var attr = portalLinks
            ? ChatMarkdown.inline(text, tasks: tasks, portalBase: portalBase, workflows: workflows)
            : ChatMarkdown.inline(text, tasks: tasks)
        let linkRanges = attr.runs.filter { $0.link != nil }.map(\.range)
        for range in linkRanges {
            attr[range].underlineStyle = .single
            attr[range].foregroundColor = accent
        }
        return attr
    }

    @ViewBuilder
    private func blockView(_ block: ChatMarkdown.Block) -> some View {
        switch block {
        case let .heading(level, text):
            Text(styledInline(text))
                .ltype(level <= 2 ? .headline : .bodyEmph)
                .foregroundStyle(p.text)
                .padding(.top, level <= 2 ? 6 : 2)
                .accessibilityAddTraits(.isHeader)
        case let .paragraph(text):
            Text(styledInline(text))
                .ltype(.body)
                .foregroundStyle(p.text)
                .frame(maxWidth: .infinity, alignment: .leading)
        case let .code(code):
            ScrollView(.horizontal, showsIndicators: false) {
                Text(code)
                    .ltype(.mono)
                    .foregroundStyle(p.text2)
                    .textSelection(.enabled)
                    .padding(.horizontal, LSpace.m)
                    .padding(.vertical, 10)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(p.surface, in: RoundedRectangle(cornerRadius: 8))
            .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
        case let .listItem(depth, marker, text):
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(marker)
                    .ltype(.body)
                    .foregroundStyle(p.muted)
                Text(styledInline(text))
                    .ltype(.body)
                    .foregroundStyle(p.text)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.leading, CGFloat(min(depth, 4)) * 14)
        case let .task(checked, depth, text):
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Image(systemName: checked ? "checkmark.square.fill" : "square")
                    .foregroundStyle(checked ? p.ok : p.muted)
                    .accessibilityLabel(checked ? "Done" : "Not done")
                Text(styledInline(text))
                    .foregroundStyle(checked ? p.muted : p.text)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .ltype(.body)
            .padding(.leading, CGFloat(min(depth, 4)) * 14)
            .accessibilityElement(children: .combine)
        case let .table(table):
            ChatMarkdownTable(table: table, styled: styledInline)
        case .rule:
            LDivider()
                .padding(.vertical, 4)
                .accessibilityHidden(true)
        }
    }

    private func styledInline(_ text: String) -> AttributedString {
        Self.styledInline(text, tasks: tasks, portalLinks: onTapPortal != nil, portalBase: portalBase,
                          workflows: workflowLinks, accent: p.accent)
    }
}

/// GH #378: one run of inline markdown with the thread's links and routing (task refs open the
/// task, portal chips route in the app, only http(s) leaves it) — for text that must honour
/// `.lineLimit`, such as a collapsible comment.
struct ChatInlineText: View {
    @Environment(\.palette) private var p
    @Environment(\.workflowLinks) private var workflowLinks
    let text: String
    var tasks: [TaskDto] = []
    var onTapTask: ((String) -> Void)?
    var portalBase: String? = nil
    var onTapPortal: ((PortalLink) -> Void)? = nil

    var body: some View {
        Text(ChatMarkdownView.styledInline(text, tasks: tasks, portalLinks: onTapPortal != nil,
                                           portalBase: portalBase, workflows: workflowLinks, accent: p.accent))
            .environment(\.openURL, ChatMarkdownView.linkRouting(onTapTask: onTapTask, onTapPortal: onTapPortal))
    }
}

/// A pipe table. Each column is as wide as its longest text, up to a limit; longer text wraps in its
/// cell, and a table that is wider than the screen scrolls to the side.
private struct ChatMarkdownTable: View {
    @Environment(\.palette) private var p
    // 7 a letter made "Thyme" wrap in its own column for the 13 pt text here. 8 keeps a short word
    // on one line. Android counts the same 8 dp a letter for its 13 sp text.
    @ScaledMetric(relativeTo: .footnote) private var letter: CGFloat = 8
    let table: ChatMarkdown.Table
    let styled: (String) -> AttributedString

    var body: some View {
        let widths = table.longest.map { min(max(CGFloat($0) * letter + 20, 36), max(220, letter * 26)) }
        ScrollView(.horizontal) {
            VStack(alignment: .leading, spacing: 0) {
                row(table.header, widths, header: true)
                ForEach(Array(table.rows.enumerated()), id: \.offset) { _, cells in
                    LDivider()
                    row(cells, widths, header: false)
                }
            }
        }
        .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        .frame(maxWidth: .infinity, alignment: .leading)
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Table, \(table.rows.count) \(table.rows.count == 1 ? "row" : "rows")")
    }

    private func row(_ cells: [String], _ widths: [CGFloat], header: Bool) -> some View {
        HStack(alignment: .top, spacing: 0) {
            ForEach(Array(cells.enumerated()), id: \.offset) { c, cell in
                let align = table.aligns[c]
                Text(styled(cell))
                    .ltype(.meta)
                    .fontWeight(header ? .semibold : nil)
                    .foregroundStyle(header ? p.text : p.text2)
                    .multilineTextAlignment(align == .leading ? .leading : align == .center ? .center : .trailing)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 6)
                    .frame(width: widths[c], alignment: align == .leading ? .leading : align == .center ? .center : .trailing)
                    .accessibilityAddTraits(header ? .isHeader : [])
            }
        }
        .background(header ? p.surface2 : .clear)
    }
}

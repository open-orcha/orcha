import Foundation
import Testing
@testable import Orcha

/// Plans, results and Done when as formatted text: tables, tick boxes, one tick for each line.

@Suite struct ChatMarkdownTableTests {
    private func table(_ src: String) -> ChatMarkdown.Table? {
        for case let .table(t) in ChatMarkdown.blocks(src) { return t }
        return nil
    }

    @Test func aPipeTableBetweenTwoTexts() {
        let blocks = ChatMarkdown.blocks("""
        Prices:
        | Plant | Price | Stock |
        | :--- | ---: | :---: |
        | Basil | 3.50 | 12 |
        | **Mint** | 2.90 |
        | Thyme | 3.10 | 0 | too much |

        Ask Milo.
        """)
        #expect(blocks == [
            .paragraph("Prices:"),
            .table(.init(header: ["Plant", "Price", "Stock"], aligns: [.leading, .trailing, .center],
                         rows: [["Basil", "3.50", "12"], ["**Mint**", "2.90", ""], ["Thyme", "3.10", "0"]])),
            .paragraph("Ask Milo."),
        ])
    }

    @Test func barsAtTheEndsAreNotNecessary() {
        #expect(table("a | b\n--- | ---\n1 | 2") == .init(header: ["a", "b"], aligns: [.leading, .leading], rows: [["1", "2"]]))
        #expect(table("| a | b |\n|---|---|")?.rows == [])
        // The rule line can be shorter than the header.
        #expect(table("| a | b | c |\n|---|--:|\n| 1 | 2 | 3 |")?.aligns == [.leading, .trailing, .leading])
    }

    @Test func aBarInTheTextIsNotACell() {
        #expect(table(#"| a | b |"# + "\n|---|---|\n" + #"| x \| y | 2 |"#)?.rows == [["x | y", "2"]])
    }

    @Test func textWithABarIsNoTable() {
        #expect(ChatMarkdown.blocks("a | b\nc | d") == [.paragraph("a | b\nc | d")])
        #expect(ChatMarkdown.blocks("| a |\n---") == [.paragraph("| a |"), .rule])
        #expect(ChatMarkdown.blocks("```\n| a | b |\n|---|---|\n```") == [.code("| a | b |\n|---|---|")])
    }

    @Test func aColumnIsAsWideAsItsTextWithoutTheMarks() {
        #expect(table("| a | long header |\n|---|---|\n| **four** | x |")?.longest == [4, 11])
    }

    @Test func tickBoxesAreNotBullets() {
        #expect(ChatMarkdown.blocks("- [x] done\n* [X] also\n- [ ] open\n  - [ ] deeper\n- [] no box\n- [y] no box") == [
            .task(checked: true, depth: 0, text: "done"),
            .task(checked: true, depth: 0, text: "also"),
            .task(checked: false, depth: 0, text: "open"),
            .task(checked: false, depth: 1, text: "deeper"),
            .listItem(depth: 0, marker: "•", text: "[] no box"),
            .listItem(depth: 0, marker: "•", text: "[y] no box"),
        ])
    }

    @Test func doneWhenHasOneLineForEachLine() {
        #expect(DoneWhenLines.lines("- **Six** pots\r\n\n  - `oil` is dry\nSee [care](https://x.y)") == ["**Six** pots", "`oil` is dry", "See [care](https://x.y)"])
        #expect(DoneWhenLines.lines(nil) == [] && DoneWhenLines.lines(" \n") == [])
    }

    /// Row 441: the "Plan waiting for approval" card drops the heading marks of each line, and its
    /// bold text is bold, not stars.
    @Test func thePlanCardDropsHeadingMarksAndFormatsBold() {
        let preview = ChatMarkdown.preview("## Plan\n  ### Step one\nBuy **six** pots\n#\nKeep # in the middle")
        #expect(preview == "Plan\nStep one\nBuy **six** pots\n\nKeep # in the middle")
        let shown = ChatMarkdown.inline(preview)
        #expect(String(shown.characters) == "Plan\nStep one\nBuy six pots\n\nKeep # in the middle")
        let bold = shown.runs.first { String(shown.characters[$0.range]) == "six" }
        #expect(bold?.inlinePresentationIntent?.contains(.stronglyEmphasized) == true)
        #expect(ChatMarkdown.preview("") == "")
    }

    /// Rows 442 + 446: the plan and result previews show a table line as its cells joined by
    /// " · " (Android `PreviewText.clean`), and the rule line goes.
    @Test func thePreviewShowsTableCellsWithoutPipes() {
        let body = "## The shop page is ready\n| Plant | Price | Stock |\n|---|:--:|--:|\n| Fern | $12 | 4 |\n|Thyme||2|\n\nAll done."
        #expect(ChatMarkdown.preview(body) == "The shop page is ready\nPlant · Price · Stock\nFern · $12 · 4\nThyme · 2\n\nAll done.")
        // A line with a pipe and no rule line under it is not a table.
        #expect(ChatMarkdown.preview("a | b\nnext") == "a | b\nnext")
        // A table ends at the first line without a pipe.
        #expect(ChatMarkdown.preview("| A | B |\n| - | - |\n| 1 | 2 |\nafter") == "A · B\n1 · 2\nafter")
    }

    /// Row 448: only 1-6 "#" and a space make a heading mark, so "#42 is fixed" keeps "#42".
    @Test func thePreviewKeepsAHashThatIsNotAHeading() {
        #expect(ChatMarkdown.preview("#42 is fixed\n# Title\n###### Six\n####### Seven\n#tag") == "#42 is fixed\nTitle\nSix\n####### Seven\n#tag")
    }
}

/// The verify sheet says why its answer was not saved.
@MainActor @Suite struct VerifyAnswerTests {
    private let work = TaskDto(id: "t1", title: "Build", status: "needs_verification")

    private func model(_ server: StubServer) -> AppModel {
        let model = AppModel()
        model.selectedContainer = WorkflowSaveTests().project(server.base)
        return model
    }

    @Test func theSheetSaysWhyAndTheScreenUnderItDoesNot() async throws {
        let server = try await StubServer { $0.path.hasSuffix("/verify") ? .init(status: 409, json: #"{"detail":"The task changed."}"#) : .init() }
        let model = model(server), answer = PlanAnswerModel()
        #expect(await !answer.verify(work, approve: false, feedback: "Add a test", in: model))
        #expect(answer.error == OrchaApiError(status: 409, body: "").localizedDescription && !answer.sending && model.error == nil)
        let post = try #require(server.requests.first { $0.path == "/api/tasks/t1/verify" })
        #expect(post.body.contains("Add a test") && post.body.contains(#""approve":false"#))
    }

    @Test func theScreenUnderAClosedSheetSaysIt() async throws {
        let server = try await StubServer { $0.path.hasSuffix("/verify") ? .init(status: 409, json: #"{"detail":"The task changed."}"#) : .init() }
        let model = model(server), answer = PlanAnswerModel()
        answer.closed = true
        #expect(await !answer.verify(work, approve: true, feedback: nil, in: model))
        #expect(answer.error != nil && model.error == answer.error)
        var said: String?
        #expect(await !answer.verify(work, approve: true, feedback: nil, in: model, late: { said = $0 }))
        #expect(said == answer.error && said != nil && model.error == nil)
    }

    @Test func aSavedAnswerClearsTheOldReason() async throws {
        let refuse = Flag()
        let server = try await StubServer { request in
            request.path.hasSuffix("/verify") && refuse.on ? .init(status: 409, json: #"{"detail":"no"}"#) : .init()
        }
        let model = model(server), answer = PlanAnswerModel()
        refuse.on = true
        #expect(await !answer.verify(work, approve: true, feedback: nil, in: model))
        refuse.on = false
        #expect(await answer.verify(work, approve: true, feedback: nil, in: model))
        #expect(answer.error == nil && !answer.sending)
    }
}

private final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false
    var on: Bool { get { lock.withLock { value } } set { lock.withLock { value = newValue } } }
}

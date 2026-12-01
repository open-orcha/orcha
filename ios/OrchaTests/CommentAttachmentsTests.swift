import Foundation
import Testing
@testable import Orcha

/// GH #423: comment attachments as the server sends them (`attachment_ref_for`), decoded and
/// classified the same way as Android `CommentAttachmentsTest`.
struct CommentAttachmentsTests {

    /// A thread page shaped like `GET /api/tasks/{tid}/messages` (TaskThreadResponse in /openapi.json).
    private let page = """
    {"task_id":"t1","messages":[
      {"message_id":"m1","author_id":null,"author_alias":"Kedar","is_human":true,"body":"see screenshot",
       "created_at":"2026-12-01T19:00:00Z","attachments":[
         {"id":"0a1b_screen.png","name":"screen.png","size":20480,"content_type":"image/png","kind":"image",
          "url":"/api/tasks/t1/attachments/0a1b_screen.png","extracted_text":"OCR text"},
         {"id":"0c2d_report.pdf","name":"report.pdf","size":512,"content_type":"application/pdf","kind":"file",
          "url":"/api/tasks/t1/attachments/0c2d_report.pdf"}]},
      {"message_id":"m2","author_id":null,"author_alias":"Andrew","is_human":false,"body":"no files",
       "created_at":"2026-12-01T19:01:00Z","attachments":[]},
      {"message_id":"m3","author_id":null,"author_alias":"Old","is_human":false,"body":"older row, no key",
       "created_at":"2026-12-01T19:02:00Z"}
    ]}
    """

    private struct Page: Decodable { let messages: [TaskMessageDto] }

    private func messages() throws -> [TaskMessageDto] {
        try JSONDecoder().decode(Page.self, from: Data(page.utf8)).messages
    }

    @Test func parsesTheServerShapeInOrder() throws {
        let msgs = try messages()
        let atts = CommentAttachments.parse(msgs[0].attachments)
        #expect(atts.map(\.name) == ["screen.png", "report.pdf"])
        #expect(atts[0].kind == .image)
        #expect(atts[1].kind == .file)
        #expect(atts[0].url == "/api/tasks/t1/attachments/0a1b_screen.png")
        #expect(atts[0].size == 20480)
        #expect(atts[0].contentType == "image/png")
        #expect(CommentAttachments.parse(msgs[1].attachments).isEmpty)
        #expect(msgs[2].attachments.isEmpty)
    }

    @Test func malformedItemsAreSkippedNotFatal() throws {
        let json = """
        {"message_id":"m","is_human":true,"body":"b","attachments":[
          "not an object",
          {"name":"no-id.png","url":"/api/tasks/t/attachments/x"},
          {"id":"x_no-url.png"},
          {"id":"x_ok.txt","url":"/api/tasks/t/attachments/x_ok.txt","size":"big"},
          []
        ]}
        """
        let msg = try JSONDecoder().decode(TaskMessageDto.self, from: Data(json.utf8))
        #expect(msg.body == "b")
        let atts = CommentAttachments.parse(msg.attachments)
        #expect(atts.count == 1)
        #expect(atts.first?.name == "ok.txt") // the stored name minus its uuid prefix
        #expect(atts.first?.size == nil)
        #expect(atts.first.flatMap(CommentAttachments.sizeLabel) == nil)
    }

    @Test func onlyServerPathsAreFetched() {
        #expect(CommentAttachments.isServerPath("/api/tasks/t/attachments/a_b.png"))
        #expect(!CommentAttachments.isServerPath("https://evil.example/a.png"))
        #expect(!CommentAttachments.isServerPath("//evil.example/api/a.png"))
        #expect(!CommentAttachments.isServerPath("/static/a.png"))
        #expect(!CommentAttachments.isServerPath("/api/x?next=http://evil"))
        let offServer = TaskAttachmentDto(id: "a_b.png", kind: "image", url: "https://evil.example/a_b.png")
        #expect(CommentAttachments.parse([offServer]).isEmpty)
    }

    @Test func kindFallsBackToTheExtensionLikeTheServer() {
        func kind(_ name: String, _ k: String?) -> CommentAttachments.Kind? {
            CommentAttachments.parse([TaskAttachmentDto(id: "u_\(name)", name: name, kind: k, url: "/api/tasks/t/attachments/u_\(name)")]).first?.kind
        }
        #expect(kind("a.JPG", nil) == .image)
        #expect(kind("a.webp", "unknown") == .image)
        #expect(kind("a.pdf", nil) == .file)
        #expect(kind("a.png", "file") == .file) // the server's word wins
    }

    @Test func previewModesMatchTheDeliverablesViewers() {
        func mode(_ name: String) -> CommentAttachments.Preview? {
            CommentAttachments.parse([TaskAttachmentDto(id: "u_\(name)", name: name, url: "/api/x/u_\(name)")]).first.map(CommentAttachments.preview)
        }
        #expect(mode("a.gif") == .image)
        #expect(mode("a.pdf") == .pdf)
        #expect(mode("a.md") == .markdown)
        #expect(mode("a.csv") == .csv)
        #expect(mode("a.json") == .json)
        #expect(mode("a.log") == .text)
        #expect(mode("a.txt") == .text)
        #expect(mode("a.bin") == CommentAttachments.Preview.none)
    }

    @Test func labelsReadLikeTheWebChip() throws {
        let a = try #require(CommentAttachments.parse([
            TaskAttachmentDto(id: "u_r.pdf", name: "r.pdf", size: 1536, kind: "file", url: "/api/x/u_r.pdf"),
        ]).first)
        #expect(CommentAttachments.sizeLabel(a) == "1.5 KB")
        #expect(CommentAttachments.accessibilityLabel(a) == "File attachment r.pdf, 1.5 KB")
    }

    @Test func previewTextIsCappedAndBomStripped() {
        let small = CommentAttachments.previewText(Data("\u{FEFF}hello".utf8))
        #expect(small.text == "hello")
        #expect(!small.truncated)
        let big = CommentAttachments.previewText(Data(repeating: UInt8(ascii: "a"), count: CommentAttachments.maxPreviewChars + 10))
        #expect(big.text.count == CommentAttachments.maxPreviewChars)
        #expect(big.truncated)
    }

    @Test func cacheFileNamesStayInOneFolder() {
        #expect(CommentAttachments.cacheFileName("a_b.png") == "a_b.png")
        #expect(CommentAttachments.cacheFileName("../../etc/passwd") == "passwd")
        #expect(CommentAttachments.cacheFileName("..") == "file")
        #expect(CommentAttachments.cacheFileName("my file(1).txt") == "my_file_1_.txt")
    }
}

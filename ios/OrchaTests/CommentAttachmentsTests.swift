import Foundation
import SwiftUI
import Testing
import UIKit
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
        #expect(CommentAttachments.sizeLabel(a) == "1.5\u{00A0}KB")
        #expect(CommentAttachments.accessibilityLabel(a) == "File attachment r.pdf, 1.5\u{00A0}KB")
    }

    @Test func previewTextIsCappedAndBomStripped() {
        let small = CommentAttachments.previewText(Data("\u{FEFF}hello".utf8))
        #expect(small.text == "hello")
        #expect(!small.truncated)
        let big = CommentAttachments.previewText(Data(repeating: UInt8(ascii: "a"), count: CommentAttachments.maxPreviewChars + 10))
        #expect(big.text.count == CommentAttachments.maxPreviewChars)
        #expect(big.truncated)
        let exact = CommentAttachments.previewText(Data(repeating: UInt8(ascii: "b"), count: CommentAttachments.maxPreviewChars))
        #expect(exact.text.count == CommentAttachments.maxPreviewChars)
        #expect(!exact.truncated)
    }

    private func png(width: Int, height: Int) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format)
            .pngData { ctx in UIColor.red.setFill(); ctx.fill(CGRect(x: 0, y: 0, width: width, height: height)) }
    }

    /// Review (Ethan, PR #451): a big image is down-sampled at decode time, never kept at full size.
    @Test func imagesDecodeDownSampledAndNeverScaleUp() async throws {
        let big = try #require(CommentAttachmentImages.downsample(png(width: 3000, height: 1500), maxEdge: 1024))
        #expect(big.cgImage?.width == 1024)
        #expect(big.cgImage?.height == 512)
        let small = try #require(await CommentAttachmentImages.decode(png(width: 40, height: 20), maxEdge: 2048))
        #expect(small.cgImage?.width == 40)
        #expect(small.cgImage?.height == 20)
        #expect(CommentAttachmentImages.downsample(Data("not an image".utf8), maxEdge: 1024) == nil)
    }

    @Test func viewerPreparesOnceIntoItsOwnShareCopy() async throws {
        let img = try #require(CommentAttachments.parse([
            TaskAttachmentDto(id: "u1_shot.png", name: "shot.png", kind: "image", url: "/api/tasks/t1/attachments/u1_shot.png"),
        ]).first)
        let a = await PreparedAttachment.prepare(img, png(width: 4000, height: 1000))
        #expect(a.image?.cgImage?.width == CommentAttachmentImages.viewerMaxEdge)
        #expect(a.text == nil)
        let first = try #require(a.fileURL)
        #expect(first.lastPathComponent == "shot.png")

        let txt = try #require(CommentAttachments.parse([
            TaskAttachmentDto(id: "u2_notes.txt", name: "notes.txt", kind: "file", url: "/api/tasks/t1/attachments/u2_notes.txt"),
        ]).first)
        let b = await PreparedAttachment.prepare(txt, Data("hi".utf8))
        #expect(b.image == nil)
        #expect(b.text?.text == "hi")
        let second = try #require(b.fileURL)
        #expect(FileManager.default.fileExists(atPath: second.path))
        AttachmentShareFiles.remove(first)
        AttachmentShareFiles.remove(second)
        #expect(!FileManager.default.fileExists(atPath: first.deletingLastPathComponent().path))
        #expect(!FileManager.default.fileExists(atPath: second.deletingLastPathComponent().path))
    }

    /// Code Reviewer, PR #451 round 2: a viewer closed while preparing finishes late and cleans
    /// up; that must never delete the Share file of the viewer that is open now.
    @Test func lateCleanupNeverDeletesAnotherViewersShareFile() throws {
        let txt = try #require(CommentAttachments.parse([
            TaskAttachmentDto(id: "u3_notes.txt", name: "notes.txt", kind: "file", url: "/api/tasks/t1/attachments/u3_notes.txt"),
        ]).first)
        let closed = try AttachmentShareFiles.write(txt, Data("old".utf8))
        let open = try AttachmentShareFiles.write(txt, Data("new".utf8))
        #expect(closed != open)
        #expect(open.lastPathComponent == "notes.txt")

        AttachmentShareFiles.remove(closed)
        #expect(!FileManager.default.fileExists(atPath: closed.path))
        #expect(try Data(contentsOf: open) == Data("new".utf8))

        // Only a folder `write` made is ever removed.
        let outside = FileManager.default.temporaryDirectory.appendingPathComponent("keep-\(UUID().uuidString)")
        try Data("x".utf8).write(to: outside)
        AttachmentShareFiles.remove(outside)
        #expect(FileManager.default.fileExists(atPath: outside.path))
        try? FileManager.default.removeItem(at: outside)
        AttachmentShareFiles.remove(open)
        #expect(!FileManager.default.fileExists(atPath: open.path))
    }

    /// Review (Ethan, PR #451): thread rows key on the message id, so a reload keeps state in place.
    @Test func threadRowsKeyOnMessageId() {
        let rows = MobileUx.threadRows([
            TaskMessageDto(body: "a", messageId: "m1"),
            TaskMessageDto(body: "b"),
            TaskMessageDto(body: "c", messageId: "m1"),
            TaskMessageDto(body: "d", messageId: "m2"),
        ])
        #expect(rows.map(\.id) == ["m:m1", "i:1", "i:2", "m:m2"])
        let shifted = MobileUx.threadRows([TaskMessageDto(body: "z", messageId: "m0"), TaskMessageDto(body: "d", messageId: "m2")])
        #expect(shifted.last?.id == "m:m2")
    }

    @Test func cacheFileNamesStayInOneFolder() {
        #expect(CommentAttachments.cacheFileName("a_b.png") == "a_b.png")
        #expect(CommentAttachments.cacheFileName("../../etc/passwd") == "passwd")
        #expect(CommentAttachments.cacheFileName("..") == "file")
        #expect(CommentAttachments.cacheFileName("my file(1).txt") == "my_file_1_.txt")
    }
}

/// Code Reviewer, PR #451: a file chip must fit its column, and a downloaded file is never
/// mistaken for a sign-in page because of what it contains.
@MainActor struct CommentAttachmentReviewTests {
    private func chip(_ name: String) -> CommentAttachments.Attachment {
        CommentAttachments.parse([
            TaskAttachmentDto(id: "u_" + name, name: name, size: 2048, kind: "file", url: "/api/tasks/t1/attachments/u_" + name),
        ])[0]
    }

    private let longName = "Project_specification_2026_12_01_review_and_acceptance_notes.pdf"

    @Test func fileChipFitsANarrowActivityColumn() {
        let host = UIHostingController(rootView: CommentAttachmentList(attachments: [chip(longName)]).environment(AppModel()))
        #expect(host.sizeThatFits(in: CGSize(width: 240, height: 800)).width <= 240)
    }

    @Test func ownBubbleWithAFileFitsASmallPhone() {
        let host = UIHostingController(rootView: Bubble(.mine, "Attached file", hasAttachments: true) {
            CommentAttachmentList(attachments: [chip(longName)])
        }.environment(AppModel()))
        #expect(host.sizeThatFits(in: CGSize(width: 343, height: 800)).width <= 343)
    }

    @Test func shortFileChipHugsItsName() {
        let host = UIHostingController(rootView: CommentAttachmentList(attachments: [chip("a.txt")]).environment(AppModel()))
        #expect(host.sizeThatFits(in: CGSize(width: 600, height: 800)).width < 200)
    }

    private func response(_ status: Int, _ contentType: String) -> HTTPURLResponse {
        HTTPURLResponse(url: URL(string: "http://127.0.0.1/api/tasks/t1/attachments/u_a.txt")!, statusCode: status,
                        httpVersion: "HTTP/1.1", headerFields: ["Content-Type": contentType])!
    }

    @Test func htmlSourceInATextFileDownloads() throws {
        let body = Data("<!DOCTYPE html>\n<html>source saved as plain text</html>\n".utf8)
        #expect(try OrchaApiClient.acceptDownload(response(200, "text/plain; charset=utf-8"), body) == body)
    }

    @Test func downloadStillSurfacesAuthAndHttpErrors() {
        #expect(throws: OrchaAuthRequiredError.self) { try OrchaApiClient.acceptDownload(response(401, "application/json"), Data()) }
        #expect(throws: OrchaAuthRequiredError.self) { try OrchaApiClient.acceptDownload(response(200, "text/html; charset=utf-8"), Data("<html>".utf8)) }
        #expect(throws: OrchaApiError.self) { try OrchaApiClient.acceptDownload(response(404, "application/json"), Data("{}".utf8)) }
    }
}

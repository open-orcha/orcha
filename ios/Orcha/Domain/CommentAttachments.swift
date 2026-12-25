import Foundation

/// GH #423: the files and images posted with a task comment, as the phone shows them.
///
/// Mirrors Android `domain/CommentAttachments.kt`. The shape follows the server's
/// `attachment_ref_for`: `id`, `name`, `size`, `content_type`, `kind` ("image" | "file"),
/// `url`. Parsing is lenient: an unusable item is skipped, never fatal to its comment.
enum CommentAttachments {

    enum Kind: Equatable { case image, file }

    /// How the in-app viewer shows a file (the deliverables previewers).
    enum Preview: Equatable { case image, pdf, markdown, csv, json, text, none }

    struct Attachment: Identifiable, Equatable {
        /// The stored name (uuid-prefixed); unique within the task.
        let id: String
        /// What the person attached it as, e.g. "screenshot.png".
        let name: String
        let size: Int?
        let contentType: String?
        let kind: Kind
        /// Server-relative download path, e.g. `/api/tasks/{tid}/attachments/{id}`.
        let url: String

        var ext: String {
            let e = CommentAttachments.extOf(name)
            return e.isEmpty ? CommentAttachments.extOf(id) : e
        }
    }

    /// The server serves these inline (`ATTACHMENT_INLINE_EXT`); the web portal shows them as images.
    static let imageExt: Set<String> = ["png", "jpg", "jpeg", "gif", "webp"]

    static func extOf(_ name: String) -> String {
        let last = name.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? name
        guard let dot = last.lastIndex(of: ".") else { return "" }
        return String(last[last.index(after: dot)...]).lowercased()
    }

    /// Typed refs from the decoded `attachments` array, in server order.
    static func parse(_ raw: [TaskAttachmentDto]) -> [Attachment] {
        raw.compactMap { r in
            guard let id = nonBlank(r.id), let url = nonBlank(r.url), isServerPath(url) else { return nil }
            let name = nonBlank(r.name) ?? (id.firstIndex(of: "_").map { String(id[id.index(after: $0)...]) } ?? id)
            let kind: Kind
            switch r.kind {
            case "image": kind = .image
            case "file": kind = .file
            // Older or future rows without a known kind: decide the way the server does, by extension.
            default: kind = (imageExt.contains(extOf(name)) || imageExt.contains(extOf(id))) ? .image : .file
            }
            return Attachment(id: id, name: name, size: r.size.flatMap { $0 >= 0 ? $0 : nil },
                              contentType: nonBlank(r.contentType), kind: kind, url: url)
        }
    }

    /// Only a path on the paired server is fetched (with the phone's token). An absolute or
    /// protocol-relative URL would send that token to another host, so it is dropped.
    static func isServerPath(_ url: String) -> Bool {
        url.hasPrefix("/api/") && !url.hasPrefix("//") && !url.contains("://") && !url.contains("\\")
    }

    static func preview(_ a: Attachment) -> Preview {
        if a.kind == .image { return .image }
        switch a.ext {
        case "pdf": return .pdf
        case "md": return .markdown
        case "csv": return .csv
        case "json": return .json
        case "txt", "log": return .text
        default: return .none
        }
    }

    /// Web `fmtSize`; a missing size shows nothing rather than "0 B".
    static func sizeLabel(_ a: Attachment) -> String? {
        a.size.map { DeliverableUx.formatBytes($0) }
    }

    /// VoiceOver label for a chip or preview.
    static func accessibilityLabel(_ a: Attachment) -> String {
        (a.kind == .image ? "Image attachment " : "File attachment ") + a.name + (sizeLabel(a).map { ", \($0)" } ?? "")
    }

    /// A picture that cannot be shown keeps its name and size, for VoiceOver too.
    static let imageFailed = "Couldn't load this image."
    static func failedImageLabel(_ a: Attachment) -> String { accessibilityLabel(a) + ". " + imageFailed }

    /// Characters the phone renders from a text attachment (the server allows files up to 10 MiB).
    static let maxPreviewChars = 200_000

    /// UTF-8 text for the in-app viewer, capped at `maxPreviewChars`. Runs once per open, off
    /// the main actor (`PreparedAttachment.prepare`).
    static func previewText(_ data: Data) -> (text: String, truncated: Bool) {
        var all = String(decoding: data, as: UTF8.self)
        if all.hasPrefix("\u{FEFF}") { all.removeFirst() }
        // O(cap), not O(file): stop walking Characters at the cap.
        guard let end = all.index(all.startIndex, offsetBy: maxPreviewChars, limitedBy: all.endIndex),
              end < all.endIndex else { return (all, false) }
        return (String(all[..<end]), true)
    }

    /// A file name that is safe as one path segment in the phone's temp folder (Share hand-off).
    static func cacheFileName(_ raw: String) -> String {
        let last = raw.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? raw
        let allowed = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._-")
        var safe = String(last.map { allowed.contains($0) ? $0 : "_" })
        while safe.hasPrefix(".") { safe.removeFirst() }
        return safe.isEmpty ? "file" : String(safe.prefix(120))
    }

    private static func nonBlank(_ s: String?) -> String? {
        guard let s, !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return s
    }
}

import ImageIO
import SwiftUI
import UIKit

/// GH #423: a task comment's attachments, under its text on the task page (Activity) and in
/// the thread. Web parity (`TaskDetail.tsx` `AttRow`): an image shows as a preview, any other
/// file as a chip with its name and size. Tapping either opens an in-app viewer with Share.
/// Mirrors Android `CommentAttachmentViews.kt`. Bytes come only through `AppModel`'s
/// authenticated client.
struct CommentAttachmentList: View {
    let attachments: [CommentAttachments.Attachment]
    @State private var open: CommentAttachments.Attachment?

    var body: some View {
        if !attachments.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                ForEach(attachments) { a in
                    AttachmentButton(attachment: a) { open = a }
                }
            }
            .padding(.top, 4)
            .sheet(item: $open) { a in AttachmentViewer(attachment: a) }
        }
    }
}

private struct AttachmentButton: View {
    let attachment: CommentAttachments.Attachment
    let open: () -> Void
    /// The picture did not load, or it is not a picture.
    @State private var failed = false

    var body: some View {
        Button(action: open) {
            if attachment.kind == .image {
                AttachmentThumb(attachment: attachment, failed: $failed)
            } else {
                AttachmentChip(attachment: attachment)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(failed ? CommentAttachments.failedImageLabel(attachment) : CommentAttachments.accessibilityLabel(attachment))
        .accessibilityHint(attachment.kind == .image ? "Opens the image" : "Opens the file")
    }
}

private struct AttachmentThumb: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let attachment: CommentAttachments.Attachment
    @Binding var failed: Bool
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: 280, maxHeight: 200, alignment: .leading)
            } else if failed {
                CappedWidth(limit: 280) {
                    VStack(alignment: .leading, spacing: 4) {
                        AttachmentNameLine(attachment: attachment)
                        Text(CommentAttachments.imageFailed).ltype(.meta).foregroundStyle(p.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(10)
                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
                }
            } else {
                Text("Loading preview…")
                    .ltype(.meta).foregroundStyle(p.faint)
                    .frame(width: 200, height: 80)
            }
        }
        .background(p.surface2, in: RoundedRectangle(cornerRadius: 8))
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .task(id: attachment.url) {
            failed = false
            do {
                guard let data = try await model.fetchTaskAttachment(attachment.url) else { failed = true; return }
                image = await CommentAttachmentImages.decode(data, maxEdge: CommentAttachmentImages.thumbMaxEdge)
                failed = image == nil
            } catch is CancellationError {
            } catch { failed = true }
        }
    }
}

private struct AttachmentChip: View {
    @Environment(\.palette) private var p
    let attachment: CommentAttachments.Attachment

    var body: some View {
        CappedWidth(limit: 320) {
            AttachmentNameLine(attachment: attachment)
            .padding(.horizontal, 10)
            .frame(minHeight: 44)
            .background(p.surface2, in: RoundedRectangle(cornerRadius: 8))
            .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
            .contentShape(RoundedRectangle(cornerRadius: 8))
        }
    }
}

/// Icon, file name and size on one line. At the largest text sizes the size goes under the
/// name and the name gets 2 lines, as it is the only way to tell which file a failed picture is.
private struct AttachmentNameLine: View {
    @Environment(\.palette) private var p
    @Environment(\.dynamicTypeSize) private var typeSize
    let attachment: CommentAttachments.Attachment

    var body: some View {
        let large = typeSize.isAccessibilitySize
        let layout = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2)) : AnyLayout(HStackLayout(spacing: 8))
        layout {
            HStack(spacing: 8) {
                Image(systemName: "doc").font(.system(size: 15)).foregroundStyle(p.text2)
                    .fixedSize()
                // A middle cut keeps the text on one line, so the 2 lines end-cut.
                Text(attachment.name).ltype(.meta).foregroundStyle(p.text)
                    .lineLimit(large ? 2 : 1)
                    .truncationMode(large ? .tail : .middle)
                    .fixedSize(horizontal: false, vertical: large)
            }
            if let size = CommentAttachments.sizeLabel(attachment) {
                Text(size).ltype(.micro).foregroundStyle(p.faint)
                    .fixedSize()
            }
        }
    }
}

/// Hugs its content but never grows past `limit` or the width it is offered, so a chip with a
/// long file name truncates inside a narrow column or an own-message bubble instead of pushing
/// past it (Code Reviewer, PR #451).
struct CappedWidth: Layout {
    let limit: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        subviews.first?.sizeThatFits(capped(proposal)) ?? .zero
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: capped(ProposedViewSize(bounds.size)))
    }

    private func capped(_ p: ProposedViewSize) -> ProposedViewSize {
        ProposedViewSize(width: min(p.width ?? limit, limit), height: p.height)
    }
}

enum CommentAttachmentImages {
    /// Longest edge, in pixels, of a comment-list preview.
    static let thumbMaxEdge = 1024
    /// Longest edge, in pixels, in the viewer (Android `RawImagePreview` parity).
    static let viewerMaxEdge = 2048

    /// Decodes straight to a down-sampled bitmap with ImageIO, so a 12 MP photo or a 5K
    /// screenshot (the server allows 10 MiB) never decodes at full size. Keeps the EXIF
    /// orientation and never scales up. Nil when the bytes are not an image.
    static func downsample(_ data: Data, maxEdge: Int) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              CGImageSourceGetCount(source) > 0 else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxEdge,
        ]
        guard let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cgImage)
    }

    /// `downsample` off the main actor (a View's `.task` runs on it), so scrolling a thread
    /// with several screenshots doesn't stall.
    static func decode(_ data: Data, maxEdge: Int) async -> UIImage? {
        await Task.detached(priority: .userInitiated) { downsample(data, maxEdge: maxEdge) }.value
    }
}

/// What the viewer shows, prepared once off the main actor when the bytes arrive (not in `body`).
struct PreparedAttachment {
    let data: Data
    /// `.image` only: the down-sampled bitmap (nil when the bytes don't decode).
    let image: UIImage?
    /// Text kinds only: the capped preview.
    let text: (text: String, truncated: Bool)?
    /// CSV only: the text as a table.
    let table: FileTable?
    /// The Share hand-off copy (nil when it couldn't be written).
    let fileURL: URL?

    static func prepare(_ a: CommentAttachments.Attachment, _ bytes: Data) async -> PreparedAttachment {
        await Task.detached(priority: .userInitiated) {
            let kind = CommentAttachments.preview(a)
            let raw = [CommentAttachments.Preview.markdown, .csv, .json, .text].contains(kind) ? CommentAttachments.previewText(bytes) : nil
            let shown = raw.map { FileTextPreview.prepare($0.text, name: a.name, csv: kind == .csv, json: kind == .json, truncated: $0.truncated) }
            return PreparedAttachment(
                data: bytes,
                image: kind == .image ? CommentAttachmentImages.downsample(bytes, maxEdge: CommentAttachmentImages.viewerMaxEdge) : nil,
                text: raw.map { (shown?.text ?? $0.text, $0.truncated) },
                table: shown?.table,
                fileURL: try? AttachmentShareFiles.write(a, bytes)
            )
        }.value
    }
}

/// The viewer's Share hand-off copies. Each open writes its own folder,
/// tmp/attachments/<random>/<name> (the receiving app sees the person's file name), and removes
/// only that folder when it closes, so one viewer, or a cancelled preparation finishing late,
/// never deletes another viewer's file. The first write of a launch clears copies an earlier
/// launch left behind (a crash or kill skips the close).
enum AttachmentShareFiles {
    static var root: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("attachments", isDirectory: true)
    }

    /// Runs once per launch (a lazy static), before any viewer of this launch has written.
    private static let clearEarlierLaunches: Void = { try? FileManager.default.removeItem(at: root) }()

    static func write(_ a: CommentAttachments.Attachment, _ bytes: Data) throws -> URL {
        _ = clearEarlierLaunches
        let dir = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(CommentAttachments.cacheFileName(a.name))
        try bytes.write(to: url, options: .atomic)
        return url
    }

    /// Removes the folder `write` made for `url`, and nothing outside it.
    static func remove(_ url: URL?) {
        guard let url else { return }
        let dir = url.deletingLastPathComponent()
        guard dir.deletingLastPathComponent().standardizedFileURL.path == root.standardizedFileURL.path else { return }
        try? FileManager.default.removeItem(at: dir)
    }
}

/// Full-screen viewer: the file itself (images, PDFs, text kinds) and a Share hand-off.
struct AttachmentViewer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let attachment: CommentAttachments.Attachment
    @State private var loaded: PreparedAttachment?
    @State private var error: String?

    private static let cantPreview = "This file can't be previewed on the phone. Use Share to open it in another app."

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    if let error {
                        Banner(kind: .danger, text: error)
                    } else if let loaded {
                        content(loaded)
                    } else {
                        ProgressView().frame(maxWidth: .infinity, minHeight: 120)
                            .accessibilityLabel("Loading \(attachment.name)")
                    }
                }
                .padding(LSpace.l)
            }
            .background(p.bg)
            .navigationTitle(attachment.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
                ToolbarItem(placement: .primaryAction) {
                    if let fileURL = loaded?.fileURL {
                        ShareLink(item: fileURL) { Image(systemName: "square.and.arrow.up") }
                            .accessibilityLabel("Share \(attachment.name)")
                    }
                }
            }
        }
        .task(id: attachment.url) {
            // This open owns its Share copy: keep it while the viewer is open, remove it on close.
            let shared = await load()
            await Self.untilCancelled()
            AttachmentShareFiles.remove(shared)
        }
    }

    private static func untilCancelled() async {
        while !Task.isCancelled { try? await Task.sleep(for: .seconds(3600)) }
    }

    @ViewBuilder
    private func content(_ loaded: PreparedAttachment) -> some View {
        switch CommentAttachments.preview(attachment) {
        case .image:
            if let image = loaded.image {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel(attachment.name)
            } else {
                Text(Self.cantPreview).ltype(.meta).foregroundStyle(p.faint)
            }
        case .pdf:
            PDFDocumentView(data: loaded.data)
                .frame(height: 560)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .accessibilityLabel("PDF preview of \(attachment.name)")
        case .none:
            Text(Self.cantPreview).ltype(.meta).foregroundStyle(p.faint)
        case .markdown, .csv, .json, .text:
            let t = loaded.text ?? (text: "", truncated: false)
            if t.truncated {
                Text("Showing the first part of this file. Use Share to see all of it.")
                    .ltype(.meta).foregroundStyle(p.faint)
            }
            if CommentAttachments.preview(attachment) == .markdown {
                LCard {
                    ChatMarkdownView(text: t.text, tasks: model.snapshot?.tasks ?? [])
                        .ltype(.body).foregroundStyle(p.text2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                FileTextPreview(text: t.text, table: loaded.table)
            }
        }
    }

    /// Returns the Share copy this open now owns (nil when none was shown).
    private func load() async -> URL? {
        loaded = nil
        error = nil
        do {
            guard let bytes = try await model.fetchTaskAttachment(attachment.url) else {
                error = "Couldn't load \(attachment.name)."
                return nil
            }
            let prepared = await PreparedAttachment.prepare(attachment, bytes)
            guard !Task.isCancelled else {
                // Closed while preparing: the copy it wrote is this open's alone, so remove it.
                AttachmentShareFiles.remove(prepared.fileURL)
                return nil
            }
            loaded = prepared
            return prepared.fileURL
        } catch is CancellationError {
            return nil
        } catch {
            self.error = "Couldn't load \(attachment.name). " + model.friendly(error)
            return nil
        }
    }
}

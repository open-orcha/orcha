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
                    Button { open = a } label: {
                        if a.kind == .image { AttachmentThumb(attachment: a) } else { AttachmentChip(attachment: a) }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(CommentAttachments.accessibilityLabel(a))
                    .accessibilityHint(a.kind == .image ? "Opens the image" : "Opens the file")
                }
            }
            .padding(.top, 4)
            .sheet(item: $open) { a in AttachmentViewer(attachment: a) }
        }
    }
}

private struct AttachmentThumb: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let attachment: CommentAttachments.Attachment
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: 280, maxHeight: 200, alignment: .leading)
            } else {
                Text(failed ? "Couldn't load this image." : "Loading preview…")
                    .ltype(.meta).foregroundStyle(p.faint)
                    .frame(width: 200, height: 80)
            }
        }
        .background(p.surface2, in: RoundedRectangle(cornerRadius: 8))
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .task(id: attachment.url) {
            do {
                guard let data = try await model.fetchTaskAttachment(attachment.url) else { failed = true; return }
                image = CommentAttachmentImages.thumbnail(data)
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
        HStack(spacing: 8) {
            Image(systemName: "doc").font(.system(size: 15)).foregroundStyle(p.text2)
            Text(attachment.name).ltype(.meta).foregroundStyle(p.text)
                .lineLimit(1).truncationMode(.middle)
            if let size = CommentAttachments.sizeLabel(attachment) {
                Text(size).ltype(.micro).foregroundStyle(p.faint)
            }
        }
        .padding(.horizontal, 10)
        .frame(minHeight: 44)
        .frame(maxWidth: 320, alignment: .leading)
        .fixedSize(horizontal: true, vertical: false)
        .background(p.surface2, in: RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
        .contentShape(RoundedRectangle(cornerRadius: 8))
    }
}

enum CommentAttachmentImages {
    /// Decodes and down-samples so a huge screenshot doesn't blow the memory budget.
    static func thumbnail(_ data: Data, maxEdge: CGFloat = 1024) -> UIImage? {
        guard let image = UIImage(data: data) else { return nil }
        let longest = max(image.size.width, image.size.height)
        guard longest > maxEdge else { return image }
        let scale = maxEdge / longest
        return image.preparingThumbnail(of: CGSize(width: image.size.width * scale, height: image.size.height * scale)) ?? image
    }
}

/// Full-screen viewer: the file itself (images, PDFs, text kinds) and a Share hand-off.
struct AttachmentViewer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let attachment: CommentAttachments.Attachment
    @State private var data: Data?
    @State private var fileURL: URL?
    @State private var error: String?

    private static let cantPreview = "This file can't be previewed on the phone. Use Share to open it in another app."

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    if let error {
                        Banner(kind: .danger, text: error)
                    } else if let data {
                        content(data)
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
                    if let fileURL {
                        ShareLink(item: fileURL) { Image(systemName: "square.and.arrow.up") }
                            .accessibilityLabel("Share \(attachment.name)")
                    }
                }
            }
        }
        .task(id: attachment.url) { await load() }
    }

    @ViewBuilder
    private func content(_ data: Data) -> some View {
        switch CommentAttachments.preview(attachment) {
        case .image:
            if let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFit()
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel(attachment.name)
            } else {
                Text(Self.cantPreview).ltype(.meta).foregroundStyle(p.faint)
            }
        case .pdf:
            PDFDocumentView(data: data)
                .frame(height: 560)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .accessibilityLabel("PDF preview of \(attachment.name)")
        case .none:
            Text(Self.cantPreview).ltype(.meta).foregroundStyle(p.faint)
        case .markdown, .csv, .json, .text:
            let t = CommentAttachments.previewText(data)
            if t.truncated {
                Text("Showing the first part of this file. Use Share to see all of it.")
                    .ltype(.meta).foregroundStyle(p.faint)
            }
            LCard {
                if CommentAttachments.preview(attachment) == .markdown {
                    ChatMarkdownView(text: t.text, tasks: model.snapshot?.tasks ?? [])
                        .ltype(.body).foregroundStyle(p.text2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    ScrollView(.horizontal) {
                        Text(t.text.isEmpty ? "(empty file)" : t.text)
                            .ltype(.mono).foregroundStyle(p.text2)
                            .textSelection(.enabled)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }
            }
        }
    }

    private func load() async {
        do {
            guard let bytes = try await model.fetchTaskAttachment(attachment.url) else {
                error = "Couldn't load \(attachment.name)."
                return
            }
            data = bytes
            fileURL = try? Self.writeForSharing(attachment, bytes)
        } catch is CancellationError {
        } catch {
            self.error = "Couldn't load \(attachment.name). " + model.friendly(error)
        }
    }

    /// tmp/attachments/<id>/<name>, so the receiving app sees the person's file name.
    private static func writeForSharing(_ a: CommentAttachments.Attachment, _ bytes: Data) throws -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("attachments", isDirectory: true)
            .appendingPathComponent(CommentAttachments.cacheFileName(a.id), isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(CommentAttachments.cacheFileName(a.name))
        try bytes.write(to: url, options: .atomic)
        return url
    }
}

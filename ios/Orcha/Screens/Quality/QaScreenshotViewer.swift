import SwiftUI
import UIKit

struct QaViewerFrame: Hashable, Sendable {
    let id: String
    var caption: String?
}

struct QaViewerItem: Identifiable, Hashable {
    let frames: [QaViewerFrame]
    let start: Int
    var id: String { frames.map(\.id).joined(separator: ",") + "#\(start)" }
}

/// Full-screen screenshot viewer (board `viewer`): black stage in both themes, counter
/// "2 of 3", caption, Share, Close. Pinch up to 4×, double tap fit ↔ 2.5×; a swipe pages
/// only at fit and pans while zoomed. Agreed with Android.
struct QaScreenshotViewer: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let frames: [QaViewerFrame]
    let base: String
    @State private var page: Int
    @State private var zoomed = false
    @State private var shown: [String: UIImage] = [:]

    static let doubleTapScale: CGFloat = 2.5
    static let maxScale: CGFloat = 4

    init(frames: [QaViewerFrame], start: Int, base: String) {
        self.frames = frames
        self.base = base
        _page = State(initialValue: min(max(0, start), max(0, frames.count - 1)))
    }

    private let caption = Color(red: 0xE6 / 255, green: 0xE6 / 255, blue: 0xE9 / 255)

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            TabView(selection: $page) {
                ForEach(Array(frames.enumerated()), id: \.element.id) { i, frame in
                    QaViewerPage(fid: frame.id, base: base, zoomed: i == page ? $zoomed : .constant(false), reduceMotion: reduceMotion) { img in
                        shown[frame.id] = img
                    }
                    .tag(i)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .scrollDisabled(zoomed)
            // A page change (swipe at fit, or the VoiceOver actions) starts the new page at fit.
            .onChange(of: page) { zoomed = false }
            .ignoresSafeArea()
            .accessibilityElement(children: .contain)
            .accessibilityAction(named: "Next picture") { if page < frames.count - 1 { page += 1 } }
            .accessibilityAction(named: "Previous picture") { if page > 0 { page -= 1 } }

            VStack(spacing: 0) {
                HStack {
                    Button("Close") { dismiss() }
                        .font(.system(size: 17, weight: .regular))
                        .foregroundStyle(.white)
                        .frame(minWidth: 48, minHeight: 48)
                        .contentShape(Rectangle())
                    Spacer()
                    Text("\(page + 1) of \(frames.count)")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                        .accessibilityLabel("Picture \(page + 1) of \(frames.count)")
                    Spacer()
                    shareButton
                }
                .padding(.horizontal, 8)
                .background(Color.black.opacity(0.6))
                Spacer()
                if let text = frames[safe: page]?.caption {
                    Text(text)
                        .font(.system(size: 15))
                        .foregroundStyle(caption)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.m)
                        .frame(maxWidth: .infinity)
                        .background(Color.black.opacity(0.6))
                }
            }
        }
        .onChange(of: page) { _, _ in zoomed = false }
        .preferredColorScheme(.dark)
    }

    @ViewBuilder private var shareButton: some View {
        if let id = frames[safe: page]?.id, let image = shown[id] {
            ShareLink(item: Image(uiImage: image), preview: SharePreview("Screenshot", image: Image(uiImage: image))) {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: 19, weight: .regular))
                    .foregroundStyle(.white)
                    .frame(width: 48, height: 48)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("Share")
        } else {
            Color.clear.frame(width: 48, height: 48)
        }
    }
}

private extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}

/// One picture: loading, the zoomable picture, 404 words, or an error with Try again.
private struct QaViewerPage: View {
    @Environment(AppModel.self) private var model
    let fid: String
    let base: String
    @Binding var zoomed: Bool
    let reduceMotion: Bool
    let onLoaded: (UIImage) -> Void
    @State private var image: UIImage?
    @State private var error: QaLoadError?
    @State private var attempt = 0

    private let words = Color(red: 0xE6 / 255, green: 0xE6 / 255, blue: 0xE9 / 255)

    var body: some View {
        Group {
            if let image {
                QaZoomableImage(image: image, zoomed: $zoomed, reduceMotion: reduceMotion)
                    .accessibilityLabel("Screenshot")
                    .accessibilityAddTraits(.isImage)
            } else if let error {
                VStack(spacing: 14) {
                    Text(message(error))
                        .font(.system(size: 15))
                        .foregroundStyle(words)
                        .multilineTextAlignment(.center)
                    if error != .notFound {
                        Button("Try again") { self.error = nil; attempt += 1 }
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 16)
                            .frame(minHeight: 44)
                            .background(Color(white: 0.11), in: RoundedRectangle(cornerRadius: 8))
                            .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(Color(white: 0.24)))
                    }
                }
                .padding(30)
            } else {
                VStack(spacing: 10) {
                    if let thumb = model.qa.frames.cachedThumb(fid) {
                        Image(uiImage: thumb).resizable().scaledToFit().blur(radius: 8).frame(maxHeight: 200)
                    }
                    ProgressView().tint(.white).controlSize(.large)
                    Text("Loading picture").font(.system(size: 15)).foregroundStyle(words)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: attempt) {
            if let hit = model.qa.frames.cachedFull(fid) { image = hit; onLoaded(hit); return }
            do {
                let img = try await model.qa.frames.image(api: model.api, base: base, fid: fid)
                image = img
                onLoaded(img)
            } catch {
                if !Task.isCancelled { self.error = QaLoadError.classify(error) }
            }
        }
    }

    private func message(_ e: QaLoadError) -> String {
        switch e {
        case .notFound: "This picture is no longer on the laptop."
        case .offline: "Can't reach this Embodent. Pictures you opened before still show."
        default: "Couldn't load this picture."
        }
    }
}

/// A picture in a `UIScrollView`: pinch to 4×, double tap fit ↔ 2.5×, pan while zoomed.
struct QaZoomableImage: UIViewRepresentable {
    let image: UIImage
    @Binding var zoomed: Bool
    let reduceMotion: Bool

    func makeCoordinator() -> Coordinator { Coordinator(zoomed: $zoomed, reduceMotion: reduceMotion) }

    func makeUIView(context: Context) -> UIScrollView {
        let scroll = UIScrollView()
        scroll.delegate = context.coordinator
        scroll.minimumZoomScale = 1
        scroll.maximumZoomScale = QaScreenshotViewer.maxScale
        scroll.showsHorizontalScrollIndicator = false
        scroll.showsVerticalScrollIndicator = false
        scroll.bouncesZoom = !reduceMotion
        scroll.backgroundColor = .clear
        scroll.contentInsetAdjustmentBehavior = .never
        let view = UIImageView(image: image)
        view.contentMode = .scaleAspectFit
        view.isUserInteractionEnabled = true
        view.accessibilityIgnoresInvertColors = true
        scroll.addSubview(view)
        context.coordinator.imageView = view
        let doubleTap = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.doubleTapped(_:)))
        doubleTap.numberOfTapsRequired = 2
        scroll.addGestureRecognizer(doubleTap)
        return scroll
    }

    func updateUIView(_ scroll: UIScrollView, context: Context) {
        // An off-page picture gets a constant binding; when its page becomes current it gets
        // the live one, so its zoom reaches the viewer (paging off while zoomed).
        context.coordinator.zoomed = $zoomed
        context.coordinator.imageView?.image = image
        context.coordinator.layout(scroll)
        if !zoomed, scroll.zoomScale > 1 { scroll.setZoomScale(1, animated: false) }
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var zoomed: Binding<Bool>
        let reduceMotion: Bool
        weak var imageView: UIImageView?
        private var lastBounds: CGRect = .zero

        init(zoomed: Binding<Bool>, reduceMotion: Bool) {
            self.zoomed = zoomed
            self.reduceMotion = reduceMotion
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

        /// Fit the picture to the screen at scale 1.
        func layout(_ scroll: UIScrollView) {
            guard let imageView, scroll.bounds.size != .zero, scroll.bounds != lastBounds || scroll.zoomScale == 1 else { return }
            lastBounds = scroll.bounds
            guard scroll.zoomScale == 1 else { return }
            imageView.frame = scroll.bounds
            scroll.contentSize = scroll.bounds.size
        }

        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            let isZoomed = scrollView.zoomScale > 1.01
            if zoomed.wrappedValue != isZoomed { zoomed.wrappedValue = isZoomed }
        }

        @objc func doubleTapped(_ g: UITapGestureRecognizer) {
            guard let scroll = g.view as? UIScrollView else { return }
            if scroll.zoomScale > 1.01 {
                scroll.setZoomScale(1, animated: !reduceMotion)
            } else {
                let point = g.location(in: imageView)
                let scale = QaScreenshotViewer.doubleTapScale
                let size = CGSize(width: scroll.bounds.width / scale, height: scroll.bounds.height / scale)
                let rect = CGRect(x: point.x - size.width / 2, y: point.y - size.height / 2, width: size.width, height: size.height)
                scroll.zoom(to: rect, animated: !reduceMotion)
            }
        }
    }
}

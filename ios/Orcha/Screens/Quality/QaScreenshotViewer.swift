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

    /// The caption may take at most this share of the viewer's height; a longer caption
    /// scrolls, so the picture's stage and the bar stay usable at any text size.
    static let captionShare: CGFloat = 0.3

    var body: some View {
        // Bar, stage, caption (board `viewer`): the picture fits the stage between the bar and
        // the caption, so neither covers it.
        GeometryReader { geo in
            VStack(spacing: 0) {
                HStack {
                    // Text styles, not fixed sizes: the bar and the caption grow with the text size
                    // (README 5.1); one line each, shrinking before they would cut off.
                    Button("Close") { dismiss() }
                        .font(.body)
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .foregroundStyle(.white)
                        .frame(minWidth: 48, minHeight: 48)
                        .contentShape(Rectangle())
                    Spacer()
                    QaViewerCounter(page: page, count: frames.count)
                    Spacer()
                    shareButton
                }
                .padding(.horizontal, 8)

                TabView(selection: $page) {
                    ForEach(Array(frames.enumerated()), id: \.element.id) { i, frame in
                        QaViewerPage(fid: frame.id, base: base, zoomed: i == page ? $zoomed : .constant(false), reduceMotion: reduceMotion) { img in
                            shown[frame.id] = img
                        }
                        .tag(i)
                    }
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                // Paging stops while the picture is zoomed: `QaZoomableImage` turns the page
                // scroller itself off (`.scrollDisabled` does not reach the page TabView's scroller).
                // A page change (swipe at fit, or the VoiceOver actions) starts the new page at fit.
                .onChange(of: page) { zoomed = false }
                .clipped()
                .accessibilityElement(children: .contain)
                .accessibilityAction(named: "Next picture") { if page < frames.count - 1 { page += 1 } }
                .accessibilityAction(named: "Previous picture") { if page > 0 { page -= 1 } }

                if let text = frames[safe: page]?.caption {
                    QaViewerCaption(text: text, color: caption, maxHeight: geo.size.height * Self.captionShare)
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.m)
                        .frame(maxWidth: .infinity)
                }
            }
        }
        .background(Color.black.ignoresSafeArea())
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

/// The viewer's "2 of 3": a text style, so it grows with the text size (README 5.1).
struct QaViewerCounter: View {
    let page: Int
    let count: Int

    var body: some View {
        Text("\(page + 1) of \(count)")
            .font(.body.weight(.semibold))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .foregroundStyle(.white)
            .accessibilityLabel("Picture \(page + 1) of \(count)")
    }
}

/// The viewer's caption under the picture: a text style that grows with the text size and
/// wraps. It is never taller than `maxHeight`: a caption that does not fit scrolls, so the
/// picture's stage keeps the height that is left.
struct QaViewerCaption: View {
    let text: String
    var color: Color = .white
    var maxHeight: CGFloat = .infinity

    var body: some View {
        QaHeightCap(maxHeight: maxHeight) {
            ViewThatFits(in: .vertical) {
                label
                ScrollView {
                    label.frame(maxWidth: .infinity)
                }
                .scrollBounceBehavior(.basedOnSize)
                .scrollIndicatorsFlash(onAppear: true)
            }
        }
    }

    private var label: some View {
        Text(text)
            .font(.subheadline)
            .foregroundStyle(color)
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// Offers its one child at most `maxHeight` and takes the child's own height, so a short
/// child stays short (a `.frame(maxHeight:)` would stretch it to the limit).
private struct QaHeightCap: Layout {
    let maxHeight: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let child = subviews.first else { return .zero }
        let size = child.sizeThatFits(capped(proposal))
        return CGSize(width: size.width, height: min(size.height, maxHeight))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(width: bounds.width, height: bounds.height))
    }

    private func capped(_ proposal: ProposedViewSize) -> ProposedViewSize {
        ProposedViewSize(width: proposal.width, height: min(proposal.height ?? maxHeight, maxHeight))
    }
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
                        .font(.subheadline)
                        .foregroundStyle(words)
                        .multilineTextAlignment(.center)
                    if error != .notFound {
                        Button("Try again") { self.error = nil; attempt += 1 }
                            .font(.subheadline.weight(.semibold))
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
                    Text("Loading picture").font(.subheadline).foregroundStyle(words)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .qaPictureLoad(attempt: attempt) {
            guard image == nil, error == nil else { return }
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

    func makeUIView(context: Context) -> QaZoomScrollView {
        let scroll = QaZoomScrollView()
        scroll.delegate = context.coordinator
        // Fit once the scroll view has its size (first display, rotation): `updateUIView` can
        // run while the bounds are still zero.
        scroll.onLayout = { [weak coordinator = context.coordinator] in coordinator?.layout($0) }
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

    func updateUIView(_ scroll: QaZoomScrollView, context: Context) {
        // An off-page picture gets a constant binding; when its page becomes current it gets
        // the live one, so its zoom reaches the viewer.
        context.coordinator.zoomed = $zoomed
        context.coordinator.imageView?.image = image
        if !zoomed, scroll.zoomScale > 1 { scroll.setZoomScale(1, animated: false) }
        scroll.setNeedsLayout()
    }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var zoomed: Binding<Bool>
        let reduceMotion: Bool
        weak var imageView: UIImageView?
        private var lastSize: CGSize = .zero

        init(zoomed: Binding<Bool>, reduceMotion: Bool) {
            self.zoomed = zoomed
            self.reduceMotion = reduceMotion
        }

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

        /// Fit the picture to the screen at scale 1. A new screen size starts again at fit; a
        /// zoomed picture keeps its zoom while only its position moves.
        func layout(_ scroll: UIScrollView) {
            guard let imageView, scroll.bounds.width > 0, scroll.bounds.height > 0 else { return }
            if scroll.bounds.size != lastSize {
                lastSize = scroll.bounds.size
                if scroll.zoomScale != 1 { scroll.setZoomScale(1, animated: false) }
            }
            guard scroll.zoomScale == 1 else { return }
            let fit = CGRect(origin: .zero, size: scroll.bounds.size)
            if imageView.frame != fit { imageView.frame = fit }
            if scroll.contentSize != fit.size { scroll.contentSize = fit.size }
        }

        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            let isZoomed = scrollView.zoomScale > 1.01
            Self.pager(of: scrollView)?.isScrollEnabled = !isZoomed
            if zoomed.wrappedValue != isZoomed { zoomed.wrappedValue = isZoomed }
        }

        /// The page scroller around this picture (the page TabView's paging scroll view).
        static func pager(of view: UIView) -> UIScrollView? {
            var next = view.superview
            while let v = next {
                if let s = v as? UIScrollView, s.isPagingEnabled { return s }
                next = v.superview
            }
            return nil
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

/// The zoomable picture's scroll view: tells the coordinator after each layout pass, so the
/// picture fits as soon as the view has its real size.
final class QaZoomScrollView: UIScrollView {
    var onLayout: ((UIScrollView) -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        onLayout?(self)
    }
}

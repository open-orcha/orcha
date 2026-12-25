import SwiftUI
import UIKit

/// The route as a read-only graph (Android: `WorkflowGraph.kt`): a line goes from a task to the task
/// that needs it, a dashed line goes back to an earlier step for a new round. Drag to move, pinch to
/// zoom, tap a task to select it and open its sheet. The text does not follow the text size setting:
/// the list next to it has the same facts as text.
struct WorkflowGraphView: View {
    @Environment(\.palette) private var p
    let tasks: [WorkflowTaskDto]
    let open: (String) -> Void
    @State private var camera = WorkflowGraphCamera()
    @State private var selected: String?

    private static let height: CGFloat = 360

    var body: some View {
        let nodes = WorkflowGraphLayout.nodes(tasks)
        let shape = RoundedRectangle(cornerRadius: p.radiusCard, style: .continuous)
        Canvas { context, _ in draw(nodes, in: &context) }
            .dynamicTypeSize(.large)
            .frame(height: Self.height)
            .background(p.surface)
            .overlay {
                WorkflowGraphTouches(boxes: nodes.map(WorkflowGraphLayout.frame), camera: $camera) { point in
                    guard let node = nodes.first(where: { WorkflowGraphLayout.frame($0).contains(point) }) else { return }
                    selected = node.id
                    open(node.id)
                }
            }
            .clipShape(shape)
            .overlay(shape.strokeBorder(p.border, lineWidth: 1).allowsHitTesting(false))
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Read-only workflow graph with \(tasks.count) tasks")
            .accessibilityHint("The list has the same tasks and routes.")
            .accessibilityAddTraits(.isImage)
    }

    private func draw(_ nodes: [WorkflowGraphLayout.Node], in context: inout GraphicsContext) {
        context.translateBy(x: camera.offset.x, y: camera.offset.y)
        context.scaleBy(x: camera.scale, y: camera.scale)
        let frames = Dictionary(nodes.map { ($0.id, WorkflowGraphLayout.frame($0)) }, uniquingKeysWith: { first, _ in first })
        for task in tasks {
            guard let to = frames[task.id] else { continue }
            for from in task.dependsOn.compactMap({ frames[$0] }) {
                context.stroke(line(CGPoint(x: from.maxX, y: from.midY), CGPoint(x: to.minX, y: to.midY)),
                               with: .color(p.text2), lineWidth: 1)
            }
            for back in task.routes.filter({ $0.destination == "return" }).compactMap({ frames[$0.destinationTask ?? ""] }) {
                context.stroke(line(CGPoint(x: to.midX, y: to.maxY), CGPoint(x: back.midX, y: back.maxY)),
                               with: .color(p.accent), style: StrokeStyle(lineWidth: 1.5, dash: [5, 5]))
            }
        }
        let linked = selected.map { WorkflowGraphLayout.linked(to: $0, in: tasks) }
        for task in tasks {
            guard let frame = frames[task.id] else { continue }
            let box = Path(roundedRect: frame, cornerRadius: 8)
            let isSelected = task.id == selected
            let isLinked = linked?.contains(task.id) == true
            // With a selection, the tasks that are not linked to it lose their fill; no text is dimmed.
            context.fill(box, with: .color(linked == nil || isSelected || isLinked ? p.surface2 : p.surface))
            context.stroke(box, with: .color(isSelected || isLinked ? p.accent : p.border2), lineWidth: isSelected ? 2.5 : 1)
            let text = frame.insetBy(dx: 7, dy: 5)
            context.draw(Text(task.title).font(p.uiFont(12, .medium)).foregroundStyle(p.text),
                         in: CGRect(x: text.minX, y: text.minY, width: text.width, height: 30))
            let kind = task.kind == .agent ? Text(verbatim: "") : Text(Image(systemName: WorkflowUx.symbol(task.kind))) + Text(verbatim: " ")
            context.draw((kind + Text(task.displayState.label)).font(p.uiFont(11)).foregroundStyle(p.text2),
                         in: CGRect(x: text.minX, y: text.maxY - 14, width: text.width, height: 15))
        }
    }

    private func line(_ a: CGPoint, _ b: CGPoint) -> Path {
        Path { $0.move(to: a); $0.addLine(to: b) }
    }
}

/// Drag, pinch and tap for the graph. UIKit recognizers, because a drag that starts in the panel has
/// to move the graph and not the page around it.
private struct WorkflowGraphTouches: UIViewRepresentable {
    let boxes: [CGRect]
    @Binding var camera: WorkflowGraphCamera
    let onTap: (CGPoint) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.isAccessibilityElement = false
        let coordinator = context.coordinator
        let recognizers = [
            UIPanGestureRecognizer(target: coordinator, action: #selector(Coordinator.pan)),
            UIPinchGestureRecognizer(target: coordinator, action: #selector(Coordinator.pinch)),
            UITapGestureRecognizer(target: coordinator, action: #selector(Coordinator.tap)),
        ]
        for recognizer in recognizers {
            recognizer.delegate = coordinator
            view.addGestureRecognizer(recognizer)
        }
        return view
    }

    func updateUIView(_ view: UIView, context: Context) { context.coordinator.parent = self }

    @MainActor final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var parent: WorkflowGraphTouches

        init(_ parent: WorkflowGraphTouches) { self.parent = parent }

        @objc func pan(_ recognizer: UIPanGestureRecognizer) {
            guard let view = recognizer.view else { return }
            parent.camera.pan(by: recognizer.translation(in: view), boxes: parent.boxes, panel: view.bounds.size)
            recognizer.setTranslation(.zero, in: view)
        }

        @objc func pinch(_ recognizer: UIPinchGestureRecognizer) {
            guard let view = recognizer.view, recognizer.state == .began || recognizer.state == .changed else { return }
            parent.camera.zoom(by: recognizer.scale, around: recognizer.location(in: view),
                               boxes: parent.boxes, panel: view.bounds.size)
            recognizer.scale = 1
        }

        @objc func tap(_ recognizer: UITapGestureRecognizer) {
            guard let view = recognizer.view else { return }
            parent.onTap(parent.camera.drawingPoint(recognizer.location(in: view)))
        }

        /// Two fingers can move and zoom at the same time.
        func gestureRecognizer(_ recognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            recognizer.view === other.view
        }

        /// The page's own scroll and the swipe back wait for a drag that starts in the panel.
        func gestureRecognizer(_ recognizer: UIGestureRecognizer,
                               shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool {
            recognizer is UIPanGestureRecognizer && other is UIPanGestureRecognizer && recognizer.view !== other.view
        }
    }
}

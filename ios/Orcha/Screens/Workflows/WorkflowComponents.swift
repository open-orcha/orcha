import SwiftUI

/// Workflows | Tasks: the two parts of the Workflows tab. The first row of each part.
struct WorkflowsPartPills: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let flows = model.workflows
        LSegmented(WorkflowsPart.allCases.map { ($0, $0.label) },
                   selection: Binding(get: { flows.part }, set: { flows.choose($0) }))
    }
}

/// One workflow of the list: status, owner, age, title, goal, tags and accepted/total.
struct WorkflowCard: View {
    @Environment(\.palette) private var p
    let workflow: WorkflowDto
    let ownerName: String?

    var body: some View {
        LCard {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: LSpace.s) {
                    LStatusGlyph(status: WorkflowUx.glyphStatus(workflow))
                    Text(WorkflowUx.label(workflow)).ltype(.meta).foregroundStyle(p.text2)
                    Spacer(minLength: LSpace.s)
                    if let ownerName { LAvatar(name: ownerName, size: 20) }
                    Text(WorkflowUx.age(workflow.createdAt)).ltype(.meta).foregroundStyle(p.muted)
                }
                Text(workflow.title).ltype(.bodyEmph).foregroundStyle(p.text)
                    .fixedSize(horizontal: false, vertical: true)
                if !workflow.goal.isEmpty {
                    Text(workflow.goal).ltype(.body).foregroundStyle(p.text2).lineLimit(1)
                }
                WrapLayout {
                    ForEach(Array(WorkflowUx.tags(workflow).enumerated()), id: \.offset) { _, tag in
                        LTag(tag.text, tint: color(tag.tone), wraps: true)
                    }
                }
                WorkflowProgressLine(progress: workflow.progress)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(WorkflowUx.spoken(workflow, ownerName: ownerName))
    }

    private func color(_ tone: WorkflowUx.Tone?) -> Color? {
        switch tone {
        case nil: nil
        case .warn: p.warn
        case .info: p.info
        }
    }
}

/// Accepted/total with a bar, or "No tasks yet".
struct WorkflowProgressLine: View {
    @Environment(\.palette) private var p
    let progress: WorkflowProgressDto

    var body: some View {
        if progress.total == 0 {
            Text("No tasks yet").ltype(.meta).foregroundStyle(p.muted)
        } else {
            HStack(spacing: LSpace.s) {
                Capsule().fill(p.surface3)
                    .overlay(alignment: .leading) {
                        GeometryReader { box in
                            Capsule().fill(p.ok)
                                .frame(width: box.size.width * min(1, Double(progress.accepted) / Double(progress.total)))
                        }
                    }
                    .frame(height: 4)
                Text("\(progress.accepted)/\(progress.total)").ltype(.meta).monospacedDigit().foregroundStyle(p.text2)
            }
        }
    }
}

/// Three grey blocks while workflow data loads for the first time.
struct WorkflowSkeleton: View {
    var body: some View {
        VStack(spacing: LSpace.s) {
            ForEach(0..<3, id: \.self) { _ in SkeletonBlock(height: 96) }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Loading workflows")
    }
}

extension View {
    /// A row of the Workflows list and of the workflow page: no separator, the page colour, the page margins.
    func workflowRow(_ insets: EdgeInsets = EdgeInsets(top: LSpace.xs, leading: LSpace.l,
                                                       bottom: LSpace.xs, trailing: LSpace.l)) -> some View {
        modifier(WorkflowRowStyle(insets: insets))
    }
}

private struct WorkflowRowStyle: ViewModifier {
    @Environment(\.palette) private var p
    let insets: EdgeInsets

    func body(content: Content) -> some View {
        content
            .listRowInsets(insets)
            .listRowSeparator(.hidden)
            .listRowBackground(p.bg)
    }
}

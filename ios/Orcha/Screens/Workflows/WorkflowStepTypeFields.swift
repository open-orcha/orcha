import SwiftUI

/// The web's "Add a step": the kinds, and for QA what it tests.
struct WorkflowStepTypePicker: View {
    @Environment(\.palette) private var p
    @Binding var type: WorkflowUx.StepType
    /// The step in its card, for VoiceOver.
    let name: String
    let choose: (_ kind: WorkflowStepKind, _ qaWork: String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            VStack(alignment: .leading, spacing: 6) {
                chips("Step type") {
                    ForEach(WorkflowStepKind.allCases, id: \.self) { kind in
                        WorkflowPickChip(text: WorkflowUx.word(kind), on: type.kind == kind) { choose(kind, "check") }
                    }
                }
                WorkflowFormLine(WorkflowUx.about(type.kind), .meta, p.muted)
            }
            if type.kind == .qa {
                chips("QA work") {
                    ForEach(["map", "explore", "draft", "check", "triage"], id: \.self) { work in
                        WorkflowPickChip(text: WorkflowUx.sentence(work), on: type.qaWork == work) { choose(.qa, work) }
                    }
                }
                chips("Platform") {
                    ForEach([nil, "ios", "android", "web"], id: \.self) { platform in
                        WorkflowPickChip(text: platform.map(QaUx.platformWord) ?? "Any", on: type.platform == platform) { type.platform = platform }
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("\(name), type")
    }

    private func chips(_ label: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            WorkflowFieldLabel(label)
            WrapLayout { content() }
        }
    }
}

/// Where a watch step looks, and what ends it.
struct WorkflowWatchFields: View {
    @Environment(\.palette) private var p
    @Binding var type: WorkflowUx.StepType

    var body: some View {
        WorkflowTextField(label: "Status command or web address", text: $type.source, lines: 1...6)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
        WorkflowFormLine("It answers with JSON like {\"state\": \"waiting\"}. A command runs on the computer that runs Embodent, from the project folder, and only a project owner can start it.", .meta, p.muted)
        WorkflowTextField(label: "States that finish the step", text: $type.doneStates, lines: 1...4)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
        WorkflowFormLine("Separate them with commas. Any other state keeps watching.", .meta, p.muted)
    }
}

import SwiftUI

/// The kind of a step: a picture and one word.
struct WorkflowKindTag: View {
    @Environment(\.palette) private var p
    let kind: WorkflowStepKind

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: p.radiusTag, style: .continuous)
        HStack(spacing: 4) {
            Image(systemName: WorkflowUx.symbol(kind)).ltype(.micro).foregroundStyle(p.text2)
            Text(WorkflowUx.word(kind)).ltype(.micro).foregroundStyle(p.text2)
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 2)
        .background(p.surface2, in: shape)
        .overlay(shape.strokeBorder(p.border, lineWidth: 1))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(WorkflowUx.word(kind)) step")
    }
}

/// What a step of Workflows 2.0 is, on the sheet of its task: the QA work, the readings of a watch,
/// where it goes, the answer that it waits for, and what it reported in each round.
struct WorkflowStepPart: View {
    @Environment(\.palette) private var p
    let page: WorkflowPageModel
    let workflow: WorkflowDto
    let task: WorkflowTaskDto
    let me: String?
    let answerer: String?

    private var mine: Bool { WorkflowUx.mayAnswer(task, in: workflow, me) }

    var body: some View {
        let answer = WorkflowUx.answerLines(task)
        // A gate or a person step that nobody asks about now has nothing to show before its answer.
        if task.qa != nil || task.watch != nil || WorkflowUx.asks(task) || WorkflowUx.outwardLine(task) != nil || !answer.isEmpty {
            WorkflowTaskPart("\(WorkflowUx.word(task.kind)) step") {
                if let line = WorkflowUx.outwardLine(task) {
                    WorkflowTaskLine(text: line + ". It can't be undone.", type: .body, color: p.warn)
                }
                if let qa = task.qa { WorkflowTaskLine(text: WorkflowUx.qaLine(qa), type: .body, color: p.text) }
                if let watch = task.watch { readings(watch) }
                if WorkflowUx.asks(task) { ask }
                ForEach(Array(answer.enumerated()), id: \.offset) { i, line in
                    WorkflowTaskLine(text: line, type: .body, color: i == 0 ? p.text : p.text2)
                }
                if task.kind == .watch, task.status == "ready", mine {
                    Button { page.checkNow(task) } label: { WorkflowButtonLabel("Check now") }
                        .buttonStyle(LButtonStyle(outlineWhenOff: true))
                        .disabled(page.frozen)
                }
            }
        }
        if WorkflowUx.showsRounds(task) {
            WorkflowTaskPart("Rounds") {
                ForEach(Array(task.history.enumerated()), id: \.offset) { index, report in
                    VStack(alignment: .leading, spacing: 2) {
                        WorkflowTaskLine(text: (report.round.map { "Round \($0)" } ?? "Report \(index + 1)") + ": " + WorkflowUx.sentence(report.outcome), type: .body, color: p.text)
                        if !report.note.isEmpty { WorkflowTaskLine(text: report.note, color: p.text2) }
                        ForEach(Array(report.findings.enumerated()), id: \.offset) { _, finding in
                            WorkflowTaskLine(text: "• \(finding)", color: p.text2)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }

    @ViewBuilder private var ask: some View {
        if let why = task.watch?.needsOwner { WorkflowTaskLine(text: why, type: .body, color: p.warn) }
        if mine {
            Button { page.answerInTask(task) } label: { WorkflowButtonLabel(task.kind == .gate ? "Go or No-go…" : "Answer…") }
                .buttonStyle(LButtonStyle(kind: .primary, outlineWhenOff: true))
                .disabled(page.frozen)
        } else {
            WorkflowTaskLine(text: "Only \(answerer ?? "the workflow owner") can answer this.", color: p.text2)
        }
    }

    @ViewBuilder private func readings(_ watch: WorkflowWatchDto) -> some View {
        let line = WorkflowUx.readings(watch)
        WorkflowTaskLine(text: line, type: .body, color: p.text).accessibilityLabel("Status readings: " + line.replacingOccurrences(of: "→", with: "then"))
        if let latest = watch.latest, latest.state != "error", !latest.summary.isEmpty { WorkflowTaskLine(text: latest.summary, color: p.text2) }
        if let problem = WorkflowUx.watchProblem(watch) { Banner(kind: .warn, text: problem) }
        if task.status == "ready", watch.needsOwner == nil, let next = watch.nextCheckAt {
            WorkflowTaskLine(text: "Next check at \(WorkflowUx.clock(next))", color: p.text2)
        }
    }
}

/// The fields of an answer: the proof of a gate, the choices, where the work goes back to, and why.
struct WorkflowStepAnswerFields: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Bindable var sheet: WorkflowStepAnswerModel
    let scroll: ScrollViewProxy
    @State private var viewer: QaViewerItem?
    static let changed = "The proof changed after you opened it. Read it again, then choose."

    var body: some View {
        VStack(alignment: .leading, spacing: LSpace.m) {
            if sheet.proofChanged { Banner(kind: .warn, text: Self.changed).id(Self.changed) }
            if sheet.proofKey != nil { proof }
            if let watch = sheet.task.watch { WorkflowFormLine(WorkflowUx.readings(watch), .body, p.text) }
            WorkflowFormCard {
                ForEach(sheet.choices, id: \.self) { choice in
                    if choice != sheet.choices.first { LDivider() }
                    WorkflowRadioRow(title: choice.title, note: choice.id == "go" ? sheet.destination.map { "Go sends this to \($0)" } : nil,
                                     danger: choice.id == "no_go", on: sheet.choice == choice.id, inset: LSpace.m) { sheet.choice = choice.id }
                }
            }
            if sheet.choice == "send_back", sheet.proofKey != nil {
                VStack(alignment: .leading, spacing: 6) {
                    WorkflowFieldLabel("Send back to")
                    WorkflowFormCard {
                        ForEach(sheet.backTo) { step in
                            if step.id != sheet.backTo.first?.id { LDivider() }
                            WorkflowRadioRow(title: step.title, on: (sheet.target ?? sheet.backTo.first?.id) == step.id, inset: LSpace.m) { sheet.target = step.id }
                        }
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel("Send back to")
            }
            if let label = sheet.reasonLabel { WorkflowTextField(label: label, text: $sheet.reason) }
        }
        .task(id: sheet.proofKey) { await sheet.readProof() }
        .onChange(of: sheet.stops) { _, stops in
            guard stops > 0 else { return }
            // The button is one or more screens under the proof.
            withAnimation { scroll.scrollTo(Self.changed, anchor: .top) }
            AccessibilityNotification.Announcement(Self.changed).post()
        }
        .fullScreenCover(item: $viewer) { item in
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                QaScreenshotViewer(frames: item.frames, start: item.start, base: sheet.page.project?.baseUrl ?? "")
            }
        }
    }

    /// The screenshots of the QA run, as the Quality screens show them.
    @ViewBuilder private func pictures(_ frames: [WorkflowProofDto.Frame]) -> some View {
        if !frames.isEmpty, let base = sheet.page.project?.baseUrl {
            WorkflowFormLine("Screenshots", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
            QaThumbnailStrip(frameIds: frames.map(\.id), base: base, captions: frames.map(\.caption)) { i in
                viewer = QaViewerItem(frames: frames.map { QaViewerFrame(id: $0.id, caption: $0.caption.isEmpty ? nil : $0.caption) }, start: i)
            }
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Screenshots")
        }
    }

    private func tint(_ verdict: WorkflowUx.ProofVerdict) -> Color {
        switch verdict {
        case .passed: p.ok
        case .failed: p.danger
        case .blocked: p.warn
        case .waiting: p.muted
        }
    }

    @ViewBuilder private var proof: some View {
        if let proof = sheet.proof {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.s) {
                    VStack(alignment: .leading, spacing: 2) {
                        WorkflowFormLine("Proof", .bodyEmph, p.text).accessibilityAddTraits(.isHeader)
                        if !proof.digest.isEmpty {
                            WorkflowFormLine(proof.digest, .meta, p.muted).monospaced().accessibilityLabel("Proof code \(proof.digest)")
                        }
                    }
                    let platforms = WorkflowUx.platforms(proof)
                    ForEach(proof.warnings, id: \.self) { WorkflowFormLine($0, .body, p.warn) }
                    if platforms.isEmpty { WorkflowFormLine("No QA proof for this step.", .body, p.text2) }
                    ForEach(Array(platforms.enumerated()), id: \.offset) { _, platform in
                        VStack(alignment: .leading, spacing: 2) {
                            let verdict = WorkflowUx.verdict(platform), n = platform.totals
                            WrapLayout(spacing: LSpace.s) {
                                WorkflowFormLine(platform.word, .bodyEmph, p.text)
                                LTag(verdict.rawValue, tint: tint(verdict), wraps: true)
                            }
                            WorkflowFormLine("\(n.passed) passed · \(n.failed) failed · \(n.blocked) blocked · \(n.skipped) skipped", .meta, n.failed > 0 ? p.danger : p.text2)
                            if let build = WorkflowUx.buildLine(platform) { WorkflowFormLine(build, .meta, p.text2) }
                            if let coverage = platform.coverage { WorkflowFormLine(WorkflowUx.coverageLine(coverage), .meta, coverage.warn ? p.warn : p.text2) }
                            ForEach(Array(platform.failures.enumerated()), id: \.offset) { _, failure in
                                WorkflowFormLine("• \(failure.title)" + (failure.reason.isEmpty ? "" : ": \(failure.reason)"), .meta, p.text2)
                            }
                        }
                        .accessibilityElement(children: .combine)
                    }
                    pictures(WorkflowUx.pictures(proof))
                    if !proof.findings.isEmpty {
                        WorkflowFormLine("Findings", .bodyEmph, p.text)
                        ForEach(Array(proof.findings.enumerated()), id: \.offset) { _, finding in
                            WorkflowFormLine("• \(finding.title) (\([finding.severity, finding.state].filter { !$0.isEmpty }.joined(separator: ", ")))", .meta, p.text2)
                        }
                    }
                    if !proof.unitOnly.isEmpty { WorkflowFormLine("Unit tests only: " + proof.unitOnly.joined(separator: ", "), .meta, p.text2) }
                }
            }
        } else if let error = sheet.proofError {
            Banner(kind: .warn, text: "Couldn't read the proof: \(error)", action: "Retry") { Task { await sheet.readProof() } }
        } else {
            WorkflowFormLine("Assembling the proof…", .body, p.muted)
        }
    }
}

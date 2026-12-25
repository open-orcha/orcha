import SwiftUI

/// "Make recurring…" (web `MakeRecurringDialog`): a routine that creates a COPY of this
/// task on a schedule. The task itself is never changed; the routine records where it
/// came from (`origin_task_id`). The title and the definition of done of the copies can be
/// changed. Hourly to Monthly, on the device's timezone, with the server's plain-English
/// preview and next runs.
struct MakeRecurringSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let task: TaskDto

    @State private var title: String
    @State private var dod: String
    @State private var form = RoutineScheduleForm()
    @State private var time = Calendar.current.date(bySettingHour: 9, minute: 0, second: 0, of: .now) ?? .now
    @State private var skipIfOpen = true
    /// The server's answer, and the schedule it is about.
    @State private var checked: (cron: String, preview: TaskRoutinePreviewDto)?

    init(task: TaskDto) {
        self.task = task
        _title = State(initialValue: task.title)
        _dod = State(initialValue: task.definitionOfDone ?? "")
    }

    private let timezone = TimeZone.current.identifier

    private var cron: String { RoutineScheduleUx.toCron(form.at(time)) }

    /// Nil while the chosen schedule is not checked yet.
    private var preview: TaskRoutinePreviewDto? { TaskRoutineUx.preview(checked, for: cron) }

    private var draft: TaskRoutineDraft {
        TaskRoutineUx.draft(from: task, title: title, definitionOfDone: dod, agents: model.snapshot?.agents ?? [],
                            cron: cron, timezone: timezone, skipIfOpen: skipIfOpen)
    }

    private var assigneeNote: String {
        guard let id = draft.assigneeAgentId,
              let alias = model.snapshot?.agents.first(where: { $0.id == id })?.alias else {
            return "Each run is created unassigned."
        }
        return "Each run is assigned to \(alias)."
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollViewReader { scroller in
                    Form {
                        Section {
                            TextField("Title", text: $title, axis: .vertical)
                                .lineLimit(1...3)
                                .accessibilityLabel("Title")
                        } header: {
                            Text("Title")
                        } footer: {
                            Text("Creates a copy of this task on a schedule. The task itself is unchanged. \(assigneeNote)")
                        }
                        Section("Definition of done") {
                            TextField("How a reviewer knows it's finished", text: $dod, axis: .vertical)
                                .lineLimit(2...6)
                                .accessibilityLabel("Definition of done")
                        }
                        Section("Schedule") {
                            RoutineScheduleFields(form: $form, time: $time, presets: RoutineSchedulePreset.allCases.filter { $0 != .custom })
                            LabeledContent("Timezone", value: timezone.replacingOccurrences(of: "_", with: " "))
                            VStack(alignment: .leading, spacing: 4) {
                                if let preview, !preview.valid {
                                    Text(preview.error ?? "That schedule isn't valid.").foregroundStyle(p.danger)
                                } else {
                                    Text(preview?.scheduleText ?? RoutineScheduleUx.describe(cron, timezone: timezone)).foregroundStyle(p.text)
                                    if let next = nextRunsText {
                                        Text("Next: \(next)").foregroundStyle(p.muted)
                                    }
                                }
                            }
                            .ltype(.meta)
                            .accessibilityElement(children: .combine)
                        }
                        Section {
                            Toggle("Skip a run while the previous task is still open", isOn: $skipIfOpen)
                        } footer: {
                            Text("Each run creates a normal task as you — plan approval, verification and autonomy rules apply as usual.")
                        }
                        if let error = model.error {
                            Section { Banner(kind: .danger, text: error).id(Self.errorRow) }
                        }
                    }
                    .scrollContentBackground(.hidden)
                    .background(p.surface)
                    // The tap is in the bar at the top and the error is the last row: bring it into view.
                    .onChange(of: model.error) { _, error in
                        guard error != nil else { return }
                        withAnimation { scroller.scrollTo(Self.errorRow, anchor: .bottom) }
                    }
                }
            }
            .navigationTitle("Make recurring")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.surface, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    // One verb, so the title "Make recurring" is not cut (Android: "Create routine" at the bottom).
                    Button("Create", action: create)
                        .disabled(model.actionInFlight || preview?.valid == false || !draft.isComplete)
                }
            }
        }
        .presentationDetents([.large])
        .task(id: cron) {
            let asked = cron
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled, let answer = await model.previewTaskRoutine(cron: asked, timezone: timezone),
                  !Task.isCancelled else { return }
            checked = (asked, answer)
        }
    }

    private static let errorRow = "make-recurring-error"

    private var nextRunsText: String? {
        let dates = (preview?.valid == true ? preview?.nextRuns ?? [] : []).compactMap { MobileUx.parseInstant($0) }
        guard !dates.isEmpty else { return nil }
        return dates
            .map { $0.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day().hour().minute()) }
            .joined(separator: " · ")
    }

    private func create() {
        let draft = draft
        Task {
            if await model.makeTaskRecurring(draft) { dismiss() }
        }
    }
}

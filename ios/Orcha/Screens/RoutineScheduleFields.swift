import SwiftUI

/// The controls of a schedule: how often, and the time, day or minute that goes with it. The routine
/// editor and "Make recurring" both use them, in a `Form`.
struct RoutineScheduleFields: View {
    @Binding var form: RoutineScheduleForm
    @Binding var time: Date
    var presets: [RoutineSchedulePreset] = RoutineSchedulePreset.allCases

    var body: some View {
        Picker("Repeat", selection: $form.preset) {
            ForEach(presets) { Text($0.label).tag($0) }
        }
        switch form.preset {
        case .hourly:
            Stepper("At minute \(form.minute)", value: $form.minute, in: 0...59)
        case .weekly:
            Picker("On", selection: $form.weekday) {
                ForEach([1, 2, 3, 4, 5, 6, 0], id: \.self) { Text(RoutineScheduleUx.dayNames[$0]).tag($0) }
            }
        case .monthly:
            Picker("On day", selection: $form.monthDay) {
                ForEach(1...28, id: \.self) { Text("\($0)").tag($0) }
            }
        case .custom:
            TextField("minute hour day month weekday", text: $form.cron)
                .font(.system(.body, design: .monospaced))
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .accessibilityLabel("Cron schedule")
        case .daily, .weekdays:
            EmptyView()
        }
        if form.preset != .hourly && form.preset != .custom {
            DatePicker("At", selection: $time, displayedComponents: .hourAndMinute)
        }
    }
}

extension RoutineScheduleForm {
    /// The form with the hour and minute of the time picker.
    func at(_ time: Date) -> RoutineScheduleForm {
        var form = self
        let parts = Calendar.current.dateComponents([.hour, .minute], from: time)
        form.hour = parts.hour ?? 9
        form.timeMinute = parts.minute ?? 0
        return form
    }
}

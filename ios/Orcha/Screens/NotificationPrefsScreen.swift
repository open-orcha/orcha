import SwiftUI

/// Settings › Notifications › Notification preferences (web Settings › Notifications):
/// pause/snooze, mute this project, the category × channel rules for this project or for all
/// projects, the ready-made presets, and quiet hours. It shows the channels that the server
/// can deliver on. The budget in-app switch is locked on (server critical lock).
struct NotificationPrefsScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p

    @State private var prefs: NotificationPrefsDto?
    @State private var loadError: String?
    @State private var saveError: String?
    @State private var notice: String?
    @State private var saving = false
    @State private var showCustomPause = false
    @State private var editScope = NotificationPrefsUx.EditScope.project

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: LSpace.xl) {
                if let prefs {
                    loadedContent(prefs)
                } else if let loadError {
                    LEmptyState(icon: "bell.slash", title: "Couldn't load your notification settings", message: loadError, actionTitle: "Try again") {
                        Task { await load() }
                    }
                } else {
                    ProgressView("Loading…").frame(maxWidth: .infinity).padding(.top, LSpace.xl)
                }
            }
            .padding(.horizontal, LSpace.l)
            .padding(.vertical, LSpace.l)
        }
        .background(p.bg)
        .navigationTitle("Notification preferences")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
        .sheet(isPresented: $showCustomPause) {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                CustomPauseSheet { date in
                    Task { await setPause(NotifPause(until: date.timeIntervalSince1970.rounded()), note: "Notifications paused.") }
                }
            }
        }
    }

    @ViewBuilder
    private func loadedContent(_ prefs: NotificationPrefsDto) -> some View {
        if let saveError { Banner(kind: .danger, text: "Couldn't save — " + saveError) }
        if let notice { Banner(kind: .info, text: notice) }
        if !prefs.editable {
            Banner(kind: .warn, text: "Notification settings belong to members of this project.")
        }
        Group {
            pauseSection(prefs)
            muteSection(prefs)
            rulesSection(prefs)
            QuietHoursSection(current: prefs.defaults.quietHours, saving: saving) { qh in
                Task { await setQuietHours(qh) }
            }
        }
        .disabled(!prefs.editable || saving)
    }

    // MARK: pause

    private func pauseSection(_ prefs: NotificationPrefsDto) -> some View {
        LSection("Pause notifications") {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    if let text = NotificationPrefsUx.pauseText(prefs.defaults.pause) {
                        Label(text, systemImage: "moon.zzz")
                            .ltype(.bodyEmph)
                            .foregroundStyle(p.warn)
                        LButton("Turn back on", icon: "bell", kind: .primary, size: .small) {
                            Task { await setPause(nil, note: "Notifications are back on.") }
                        }
                    } else {
                        Text("Everything is on.")
                            .ltype(.body)
                            .foregroundStyle(p.text2)
                        Text("Pause all notifications").ltype(.micro).foregroundStyle(p.muted)
                        FlowButtons {
                            ForEach(NotificationPrefsUx.PauseChoice.allCases) { choice in
                                LButton(choice.label, size: .small) {
                                    Task { await setPause(NotificationPrefsUx.pause(for: choice), note: "Notifications paused.") }
                                }
                            }
                            LButton("Custom…", size: .small) { showCustomPause = true }
                        }
                    }
                }
            }
        }
    }

    // MARK: mute

    private func muteSection(_ prefs: NotificationPrefsDto) -> some View {
        LSection("This project") {
            LCard {
                Toggle(isOn: Binding(
                    get: { prefs.project.muted },
                    set: { on in Task { await setMuted(on) } }
                )) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Mute this project").ltype(.bodyEmph).foregroundStyle(p.text)
                        Text("Muting only silences alerts. Anything that needs your decision still waits in Needs you.")
                            .ltype(.meta)
                            .foregroundStyle(p.muted)
                    }
                }
                .tint(p.accent)
            }
        }
    }

    // MARK: rules

    private func rulesSection(_ prefs: NotificationPrefsDto) -> some View {
        let rules = NotificationPrefsUx.rules(prefs, for: editScope)
        let preset = NotificationPrefsUx.matchingPreset(prefs, rules: rules)
        return LSection(
            "Notification rules",
            trailing: editScope == .project && !prefs.project.rules.isEmpty ? AnyView(
                LButton("Use defaults", kind: .ghost, size: .small) { Task { await resetProject() } }
            ) : nil
        ) {
            VStack(alignment: .leading, spacing: LSpace.s) {
                LSegmented([(.project, "This project"), (.allProjects, "All projects")], selection: $editScope)
                    .accessibilityLabel("Rules for")
                Text(editScope == .project
                     ? "Changes here apply to this project only; everything else follows your defaults."
                     : "Your defaults — every project without its own setting follows these.")
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                    .padding(.horizontal, 4)
                if let presets = prefs.catalog.presets, !presets.isEmpty {
                    WrapLayout(spacing: LSpace.s) {
                        ForEach(presets) { item in
                            LChip(item.label, selected: preset == item.key, wraps: true) { Task { await use(item) } }
                                .accessibilityHint(item.description ?? "")
                        }
                    }
                }
                ForEach(prefs.catalog.categories) { category in
                    CategoryRuleCard(
                        category: category,
                        prefs: prefs,
                        rule: rules[category.key],
                        changedHere: editScope == .project && prefs.project.rules[category.key] != nil,
                        onScope: { scope in Task { await setRule(category.key, scope: scope) } },
                        onChannel: { channel, on in Task { await setRule(category.key, channel: channel, on: on) } },
                        onUseDefault: { Task { await useDefault(category.key) } }
                    )
                }
                if let note = NotificationPrefsUx.hiddenChannelsNote(prefs) {
                    Text(note).ltype(.micro).foregroundStyle(p.muted).padding(.horizontal, 4)
                }
            }
        }
    }

    // MARK: writes

    private var ctx: (base: String, cid: String)? {
        model.selectedContainer.map { ($0.baseUrl, $0.id) }
    }

    private func load() async {
        guard let ctx else { return }
        do {
            prefs = try await model.api.notificationPrefs(ctx.base, ctx.cid, actor: model.humanId)
            loadError = nil
        } catch {
            loadError = InboxErrorText.describe(error)
        }
    }

    private func write(_ note: String?, _ op: (String, String) async throws -> NotificationPrefsDto) async {
        guard let ctx else { return }
        saving = true
        defer { saving = false }
        do {
            prefs = try await op(ctx.base, ctx.cid)
            saveError = nil
            notice = note
        } catch {
            saveError = InboxErrorText.describe(error)
            notice = nil
        }
    }

    private func setPause(_ pause: NotifPause?, note: String) async {
        await write(note) { base, cid in
            try await model.api.putDefaultNotificationPrefs(base, cid, actor: model.humanId, pause: .some(pause), quietHours: nil)
        }
    }

    private func setQuietHours(_ qh: NotifQuietHours?) async {
        await write(qh == nil ? "Quiet hours are off." : "Quiet hours saved.") { base, cid in
            try await model.api.putDefaultNotificationPrefs(base, cid, actor: model.humanId, pause: nil, quietHours: .some(qh))
        }
    }

    private func setMuted(_ muted: Bool) async {
        await write(muted ? "This project is muted." : "This project is unmuted.") { base, cid in
            try await model.api.putProjectNotificationPrefs(base, cid, actor: model.humanId, rules: nil, muted: muted)
        }
    }

    private func setRule(_ category: String, scope: String? = nil, channel: String? = nil, on: Bool? = nil) async {
        guard let prefs else { return }
        if editScope == .allProjects {
            await putDefaults(NotificationPrefsUx.defaultRules(prefs, category: category, scope: scope, channel: channel, on: on))
        } else {
            await putProject(NotificationPrefsUx.projectRules(prefs.project.rules, category: category, scope: scope, channel: channel, on: on))
        }
    }

    /// Row 63: a preset sets every category at once.
    private func use(_ preset: NotifPreset) async {
        if editScope == .allProjects {
            await putDefaults(preset.rules)
        } else {
            await putProject(preset.rules.mapValues { NotifPartialRule(scope: $0.scope, channels: $0.channels) })
        }
    }

    /// Row 64: one category follows the person's defaults again.
    private func useDefault(_ category: String) async {
        guard var rules = prefs?.project.rules else { return }
        rules[category] = nil
        await putProject(rules)
    }

    private func putProject(_ rules: [String: NotifPartialRule]) async {
        await write(nil) { base, cid in
            try await model.api.putProjectNotificationPrefs(base, cid, actor: model.humanId, rules: rules, muted: nil)
        }
    }

    private func putDefaults(_ rules: [String: NotifRule]) async {
        await write(nil) { base, cid in
            try await model.api.putDefaultNotificationPrefs(base, cid, actor: model.humanId, rules: rules, pause: nil, quietHours: nil)
        }
    }

    private func resetProject() async {
        await write("This project follows your defaults again.") { base, cid in
            try await model.api.resetProjectNotificationPrefs(base, cid, actor: model.humanId)
        }
    }
}

/// One category: label + description, the scope picker, and its channel switches.
private struct CategoryRuleCard: View {
    @Environment(\.palette) private var p
    let category: NotifCategory
    let prefs: NotificationPrefsDto
    let rule: NotifRule?
    /// This project has its own rule for this category.
    let changedHere: Bool
    let onScope: (String) -> Void
    let onChannel: (String, Bool) -> Void
    let onUseDefault: () -> Void

    var body: some View {
        LCard {
            VStack(alignment: .leading, spacing: LSpace.s) {
                WrapLayout(spacing: LSpace.s) {
                    Text(category.label).ltype(.bodyEmph).foregroundStyle(p.text)
                    if changedHere { LTag("This project", tint: p.accent) }
                }
                .accessibilityElement(children: .combine)
                if let d = category.description {
                    Text(d).ltype(.meta).foregroundStyle(p.muted)
                }
                Picker("Notify me about", selection: Binding(
                    get: { rule?.scope ?? "all" },
                    set: { onScope($0) }
                )) {
                    ForEach(prefs.catalog.scopes, id: \.key) { s in
                        Text(s.label).tag(s.key)
                    }
                }
                .pickerStyle(.segmented)
                .accessibilityLabel("Notify me about \(category.label)")

                let off = rule?.scope == "off"
                ForEach(NotificationPrefsUx.channels(prefs)) { channel in
                    channelRow(channel, off: off)
                }
                if changedHere {
                    LButton("Use your default", kind: .ghost, size: .small, action: onUseDefault)
                        .accessibilityLabel("Use your default for \(category.label)")
                }
            }
        }
    }

    @ViewBuilder
    private func channelRow(_ channel: NotifChannel, off: Bool) -> some View {
        let on = rule?.channels[channel.key] ?? false
        let lock = NotificationPrefsUx.lockReason(prefs.catalog, category: category.key, channel: channel.key)

        if let lock {
            HStack {
                Text(channel.label).ltype(.meta).foregroundStyle(p.text2)
                Spacer()
                Label("Always on", systemImage: "lock.fill")
                    .ltype(.micro)
                    .foregroundStyle(p.muted)
            }
            .frame(minHeight: 44)
            .accessibilityElement(children: .combine)
            .accessibilityHint(lock)
        } else {
            Toggle(isOn: Binding(get: { on }, set: { onChannel(channel.key, $0) })) {
                VStack(alignment: .leading, spacing: 1) {
                    Text(channel.label).ltype(.meta).foregroundStyle(p.text2)
                    if off {
                        Text("Turn this category on first").ltype(.micro).foregroundStyle(p.faint)
                    }
                }
            }
            .tint(p.accent)
            .disabled(off)
            .frame(minHeight: 44)
        }
    }
}

/// Quiet hours: on/off, from–to, time zone. Edits save with an explicit button.
private struct QuietHoursSection: View {
    @Environment(\.palette) private var p
    let current: NotifQuietHours?
    let saving: Bool
    let onSave: (NotifQuietHours?) -> Void

    @State private var enabled = false
    @State private var start = 22 * 60
    @State private var end = 8 * 60
    @State private var tz = TimeZone.current.identifier

    private var draft: NotifQuietHours {
        NotifQuietHours(start: NotificationPrefsUx.hhmm(start), end: NotificationPrefsUx.hhmm(end), tz: tz)
    }

    private var dirty: Bool { enabled && draft != current }

    var body: some View {
        LSection("Quiet hours") {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    Toggle(isOn: Binding(get: { enabled }, set: { on in
                        enabled = on
                        if !on, current != nil { onSave(nil) }
                    })) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Quiet hours").ltype(.bodyEmph).foregroundStyle(p.text)
                            Text("Desktop, mobile and Slack stay silent (they are not sent later); the in-app bell keeps collecting.")
                                .ltype(.meta)
                                .foregroundStyle(p.muted)
                        }
                    }
                    .tint(p.accent)
                    if enabled {
                        DatePicker("Quiet hours start", selection: timeBinding($start), displayedComponents: .hourAndMinute)
                            .ltype(.meta)
                        DatePicker("Quiet hours end", selection: timeBinding($end), displayedComponents: .hourAndMinute)
                            .ltype(.meta)
                        Picker("Time zone", selection: $tz) {
                            ForEach(zones, id: \.self) { Text($0).tag($0) }
                        }
                        .pickerStyle(.navigationLink)
                        .ltype(.meta)
                        if dirty || (current == nil) {
                            LButton("Save quiet hours", icon: "checkmark", kind: .primary, size: .small) { onSave(draft) }
                                .disabled(saving || start == end)
                        }
                    }
                }
            }
        }
        .onAppear(perform: sync)
        .onChange(of: current) { sync() }
    }

    private var zones: [String] {
        var list = TimeZone.knownTimeZoneIdentifiers
        if !list.contains(tz) { list.insert(tz, at: 0) }
        return list
    }

    private func sync() {
        enabled = current != nil
        if let current {
            start = NotificationPrefsUx.minutes(current.start) ?? start
            end = NotificationPrefsUx.minutes(current.end) ?? end
            tz = current.tz
        }
    }

    private func timeBinding(_ minutes: Binding<Int>) -> Binding<Date> {
        Binding(
            get: { Calendar.current.startOfDay(for: Date()).addingTimeInterval(TimeInterval(minutes.wrappedValue * 60)) },
            set: { date in
                let c = Calendar.current.dateComponents([.hour, .minute], from: date)
                minutes.wrappedValue = (c.hour ?? 0) * 60 + (c.minute ?? 0)
            }
        )
    }
}

/// "Custom…" snooze: pick when notifications come back on.
private struct CustomPauseSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.palette) private var p
    let onPick: (Date) -> Void
    @State private var until = Date().addingTimeInterval(3 * 3600)

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: LSpace.l) {
                DatePicker("Pause until", selection: $until, in: Date().addingTimeInterval(60)..., displayedComponents: [.date, .hourAndMinute])
                    .datePickerStyle(.graphical)
                LButton("Pause notifications", icon: "moon.zzz", kind: .primary) {
                    onPick(until)
                    dismiss()
                }
                Spacer()
            }
            .padding(LSpace.l)
            .background(p.bg)
            .navigationTitle("Pause notifications")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .presentationDetents([.large])
    }
}

/// Wrapping row of small buttons.
private struct FlowButtons<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: LSpace.s) { content }
            VStack(alignment: .leading, spacing: LSpace.s) { content }
        }
    }
}

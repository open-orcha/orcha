import Foundation

/// Pure helpers for the notification preferences screen (web
/// `pages/settings/notifications/notificationPrefs.ts` parity).
enum NotificationPrefsUx {

    /// What the rules on screen are for (row 62).
    enum EditScope: Hashable { case project, allProjects }

    /// The rules shown: this project's effective rules, or the person's defaults alone. A lock is always on.
    static func rules(_ p: NotificationPrefsDto, for scope: EditScope) -> [String: NotifRule] {
        var out = scope == .project ? p.effective.rules : p.defaults.rules
        for lock in p.catalog.locks { out[lock.category]?.channels[lock.channel] = true }
        return out
    }

    /// The whole defaults map with one category changed: the PUT needs every category.
    static func defaultRules(
        _ p: NotificationPrefsDto, category: String,
        scope: String? = nil, channel: String? = nil, on: Bool? = nil
    ) -> [String: NotifRule] {
        var out = p.defaults.rules
        var rule = out[category] ?? NotifRule(scope: "all", channels: [:])
        if let scope { rule.scope = scope }
        if let channel, let on { rule.channels[channel] = on }
        out[category] = rule
        return out
    }

    /// The preset that these rules match, or nil (row 63).
    static func matchingPreset(_ p: NotificationPrefsDto, rules: [String: NotifRule]) -> String? {
        (p.catalog.presets ?? []).first { preset in
            p.catalog.categories.allSatisfy { category in
                guard let a = rules[category.key], let b = preset.rules[category.key], a.scope == b.scope else { return false }
                return p.catalog.channels.allSatisfy { (a.channels[$0.key] ?? false) == (b.channels[$0.key] ?? false) }
            }
        }?.key
    }

    /// The channels that this server can deliver on (row 61): the phone edits all of them.
    static func channels(_ p: NotificationPrefsDto) -> [NotifChannel] {
        p.catalog.channels.filter { p.channels[$0.key]?.available != false }
    }

    /// The channels that are not shown: "Slack isn't set up here."
    static func hiddenChannelsNote(_ p: NotificationPrefsDto) -> String? {
        let hidden = p.catalog.channels.filter { p.channels[$0.key]?.available == false }.map(\.label)
        guard let last = hidden.last else { return nil }
        let names = hidden.count == 1 ? last : hidden.dropLast().joined(separator: ", ") + " and " + last
        return "\(names) \(hidden.count == 1 ? "isn't" : "aren't") set up here."
    }

    enum PauseChoice: String, CaseIterable, Identifiable {
        case oneHour, tomorrow, forever
        var id: String { rawValue }
        var label: String {
            switch self {
            case .oneHour: "For 1 hour"
            case .tomorrow: "Until tomorrow"
            case .forever: "Until I turn it back on"
            }
        }
    }

    /// The `pause` value for a snooze choice. "Until tomorrow" = 8:00 tomorrow, local time.
    static func pause(for choice: PauseChoice, now: Date = Date(), calendar: Calendar = .current) -> NotifPause {
        switch choice {
        case .forever: return NotifPause(until: nil)
        case .oneHour: return NotifPause(until: (now.timeIntervalSince1970 + 3600).rounded())
        case .tomorrow:
            let startToday = calendar.startOfDay(for: now)
            let tomorrow8 = calendar.date(byAdding: DateComponents(day: 1, hour: 8), to: startToday) ?? now.addingTimeInterval(86_400)
            return NotifPause(until: tomorrow8.timeIntervalSince1970.rounded())
        }
    }

    static func isPaused(_ pause: NotifPause?, now: Date = Date()) -> Bool {
        guard let pause else { return false }
        guard let until = pause.until else { return true }
        return now.timeIntervalSince1970 < until
    }

    /// "Paused until 3:40 PM" / "Paused until tomorrow, 8:00 AM" / "Paused until you turn them back on".
    static func pauseText(_ pause: NotifPause?, now: Date = Date(), calendar: Calendar = .current, locale: Locale = .current) -> String? {
        guard isPaused(pause, now: now) else { return nil }
        guard let until = pause?.until else { return "Paused until you turn them back on" }
        let d = Date(timeIntervalSince1970: until)
        let tf = DateFormatter()
        tf.locale = locale
        tf.calendar = calendar
        tf.timeZone = calendar.timeZone
        tf.dateStyle = .none
        tf.timeStyle = .short
        let time = tf.string(from: d)
        if calendar.isDate(d, inSameDayAs: now) { return "Paused until " + time }
        if let tmr = calendar.date(byAdding: .day, value: 1, to: now), calendar.isDate(d, inSameDayAs: tmr) {
            return "Paused until tomorrow, " + time
        }
        let df = DateFormatter()
        df.locale = locale
        df.calendar = calendar
        df.timeZone = calendar.timeZone
        df.setLocalizedDateFormatFromTemplate("MMMd")
        return "Paused until " + df.string(from: d) + ", " + time
    }

    static func lockReason(_ catalog: NotifCatalog, category: String, channel: String) -> String? {
        catalog.locks.first { $0.category == category && $0.channel == channel }.map { $0.reason ?? "Always on" }
    }

    /// The project's override with one category changed (the PUT replaces the whole map,
    /// so the rest is carried over untouched).
    static func projectRules(
        _ current: [String: NotifPartialRule], category: String,
        scope: String? = nil, channel: String? = nil, on: Bool? = nil
    ) -> [String: NotifPartialRule] {
        var out = current
        var rule = out[category] ?? NotifPartialRule(scope: nil, channels: nil)
        if let scope { rule.scope = scope }
        if let channel, let on {
            var ch = rule.channels ?? [:]
            ch[channel] = on
            rule.channels = ch
        }
        out[category] = rule
        return out
    }

    /// "22:00" ⇄ minutes after midnight.
    static func minutes(_ hhmm: String) -> Int? {
        let parts = hhmm.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0..<24).contains(h), (0..<60).contains(m) else { return nil }
        return h * 60 + m
    }

    static func hhmm(_ minutes: Int) -> String {
        let m = ((minutes % 1440) + 1440) % 1440
        return String(format: "%02d:%02d", m / 60, m % 60)
    }

    /// Scope key → its catalog label ("Only mine"), never the raw key.
    static func scopeLabel(_ key: String, catalog: NotifCatalog) -> String {
        catalog.scopes.first { $0.key == key }?.label ?? (key == "mine" ? "Only mine" : key.capitalized)
    }
}

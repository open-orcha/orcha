import BackgroundTasks
import SwiftUI
import UserNotifications

/// Local "needs you" notifications — no server, no cloud. A background app
/// refresh (iOS-scheduled, opportunistic — think "within the hour", not
/// real-time) fetches every paired container's snapshot over whichever address
/// answers (LAN or the Tailscale remote), diffs the needs-you set against what
/// was already seen or notified, and posts one notification per NEW item.
/// Tapping a notification deep-links to the exact task/request screen.
@MainActor
final class NotificationCoordinator: NSObject, UNUserNotificationCenterDelegate {
    static let shared = NotificationCoordinator()
    static let refreshTaskId = "io.openorcha.mobile.refresh"
    private static let seenKey = "orcha_notified_ids"

    /// Assigned by the app root so notification taps can drive navigation.
    weak var model: AppModel?

    // MARK: permission

    func requestPermission() async -> Bool {
        let center = UNUserNotificationCenter.current()
        let granted = (try? await center.requestAuthorization(options: [.alert, .badge, .sound])) ?? false
        return granted
    }

    // MARK: background refresh

    /// Must run before the app finishes launching (called from OrchaApp.init).
    nonisolated static func registerBackgroundTask() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: refreshTaskId, using: nil) { task in
            guard let refresh = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            Task { await NotificationCoordinator.shared.handleAppRefresh(refresh) }
        }
    }

    nonisolated static func scheduleAppRefresh() {
        let request = BGAppRefreshTaskRequest(identifier: refreshTaskId)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    private func handleAppRefresh(_ task: BGAppRefreshTask) async {
        Self.scheduleAppRefresh()   // keep the chain alive regardless of outcome
        let work = Task { await self.sweepAndNotify() }
        task.expirationHandler = { work.cancel() }
        await work.value
        task.setTaskCompleted(success: true)
    }

    // MARK: the sweep

    /// One needs-you item, flattened for diffing + notification content.
    struct Item {
        let key: String            // "cid|kind|id" — stable identity + notification id
        let route: NotifRoute
        let title: String
        let body: String
    }

    struct NotifRoute {
        let containerId: String
        let kind: String           // "task" | "request"
        let id: String
    }

    func sweepAndNotify() async {
        let store = ContainerStore()
        guard store.loadNotificationsEnabled() else { return }
        let api = OrchaApiClient()
        let seen = seenKeys
        var answers: [Answer] = []
        // The on-device headline is for the project in front of the widget only: the background
        // window is ~30s and inference isn't free.
        let headlined = WidgetStore.load().first?.id ?? store.load().first?.id
        for saved in store.load() {
            guard !Task.isCancelled else { return }
            let snap: ContainerSnapshot
            do {
                snap = try await Self.fetchSnapshot(api, saved)
            } catch {
                if error is OrchaAuthRequiredError { WidgetPublisher.signedOut(saved.id) }
                answers.append(Answer(containerId: saved.id, items: nil))
                continue
            }
            // A project that was never opened has no saved person yet.
            let stored = saved.withPerson(from: snap)
            answers.append(Answer(containerId: stored.id, items: Self.needsYou(snap, container: stored)))
            var headline: String?
            if stored.id == headlined, #available(iOS 26, *), DecisionAssist.isAvailable {
                headline = try? await DecisionAssist.statusBrief(for: WorkspaceDigest.make(snap)).headline
            }
            if store.load().contains(where: { $0.id == stored.id }) {
                WidgetPublisher.publish(snap, container: stored, headline: headline, opened: false)
            }
        }
        WidgetPublisher.reload()
        // The person opened the app, turned the alerts off or removed a project while the answers
        // came in: what the app knows now is newer.
        guard store.loadNotificationsEnabled(), seenKeys == seen else { return }
        let paired = Set(store.load().map(\.id))
        answers.removeAll { !paired.contains($0.containerId) }
        let result = Self.compare(answers, seen: seen)
        seenKeys = result.seen
        counts = Self.counts(answers, before: counts)

        let center = UNUserNotificationCenter.current()
        let finished = Self.finished(await center.deliveredNotifications().map(\.request.identifier), answers)
        center.removeDeliveredNotifications(withIdentifiers: finished)
        for item in result.fresh where store.loadNotificationsEnabled() {
            let content = UNMutableNotificationContent()
            content.title = item.title
            content.body = item.body
            content.sound = .default
            content.userInfo = [
                "cid": item.route.containerId, "kind": item.route.kind, "id": item.route.id,
            ]
            try? await center.add(UNNotificationRequest(identifier: item.key, content: content, trigger: nil))
        }
        if store.loadNotificationsEnabled() { showBadge() } else { turnedOff() }
    }

    // MARK: what is saved between the checks

    private static let countsKey = "orcha_needs_counts"

    private var seenKeys: [String] {
        get { UserDefaults.standard.stringArray(forKey: Self.seenKey) ?? [] }
        set { UserDefaults.standard.set(newValue, forKey: Self.seenKey) }
    }

    /// How many items wait in each project, from its last answer.
    private var counts: [String: Int] {
        get { UserDefaults.standard.dictionary(forKey: Self.countsKey) as? [String: Int] ?? [:] }
        set { UserDefaults.standard.set(newValue, forKey: Self.countsKey) }
    }

    /// The number on the app icon: everything that waits, in all projects.
    private func showBadge() {
        UNUserNotificationCenter.current().setBadgeCount(counts.values.reduce(0, +))
    }

    /// What one project said in a sweep: its needs-you items, or nil when it did not answer.
    struct Answer {
        let containerId: String
        let items: [Item]?
    }

    /// The items to alert about now, and the new seen list.
    ///
    /// Seen = everything currently pending (bounded by live items, so it can't grow without limit;
    /// resolved items fall out and may re-notify if they ever come back, which is the correct
    /// behavior for a re-opened gate). A project that did not answer (its laptop sleeps) says
    /// nothing about its items, so what was seen of it stays seen.
    nonisolated static func compare(_ answers: [Answer], seen: [String]) -> (fresh: [Item], seen: [String]) {
        let known = Set(seen)
        let items = answers.flatMap { $0.items ?? [] }
        let silent = answers.filter { $0.items == nil }.map { $0.containerId + "|" }
        let kept = seen.filter { key in silent.contains { key.hasPrefix($0) } }
        return (items.filter { !known.contains($0.key) }, items.map(\.key) + kept)
    }

    /// The number of waiting items per project. A project that did not answer (its laptop sleeps)
    /// keeps its last number, so the number on the app icon does not drop.
    nonisolated static func counts(_ answers: [Answer], before: [String: Int]) -> [String: Int] {
        answers.reduce(into: [:]) { $0[$1.containerId] = $1.items?.count ?? before[$1.containerId] }
    }

    /// The delivered alerts whose item does not wait any more: it was handled somewhere else. Only a
    /// project that answered says that.
    nonisolated static func finished(_ delivered: [String], _ answers: [Answer]) -> [String] {
        let waiting = Set(answers.flatMap { $0.items ?? [] }.map(\.key))
        let answered = answers.filter { $0.items != nil }.map { $0.containerId + "|" }
        return delivered.filter { key in !waiting.contains(key) && answered.contains { key.hasPrefix($0) } }
    }

    /// Foreground catch-up: anything visible in the open app counts as seen and
    /// must never fire later from the background sweep.
    /// The project answered just now, so its other items are finished, and their alerts go too.
    func markSeen(_ snap: ContainerSnapshot, container: StoredContainer) {
        let current = Self.needsYou(snap, container: container).map(\.key)
        let prefix = container.id + "|"
        seenKeys = seenKeys.filter { !$0.hasPrefix(prefix) } + current
        counts[container.id] = current.count
        if ContainerStore().loadNotificationsEnabled() { showBadge() }
        clearDelivered { $0.identifier.hasPrefix(prefix) }
    }

    private func clearDelivered(_ gone: @escaping @Sendable (UNNotificationRequest) -> Bool) {
        Task {
            let center = UNUserNotificationCenter.current()
            let ids = await center.deliveredNotifications().map(\.request).filter(gone).map(\.identifier)
            if !ids.isEmpty { center.removeDeliveredNotifications(withIdentifiers: ids) }
        }
    }

    /// The switch is off: no more checks, and no alert or number stays behind. The seen list stays,
    /// so an item that alerted does not alert again after the switch is on.
    func turnedOff() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.refreshTaskId)
        let center = UNUserNotificationCenter.current()
        center.removeAllPendingNotificationRequests()
        center.removeAllDeliveredNotifications()
        center.setBadgeCount(0)
    }

    /// Only these projects are paired now. The alerts of the others have nothing to open.
    func keepOnly(_ containers: [StoredContainer]) {
        let paired = Set(containers.map(\.id))
        seenKeys = seenKeys.filter { paired.contains(String($0.prefix { $0 != "|" })) }
        counts = counts.filter { paired.contains($0.key) }
        if ContainerStore().loadNotificationsEnabled() { showBadge() }
        let gone: @Sendable (UNNotificationRequest) -> Bool = { request in
            (request.content.userInfo["cid"] as? String).map { !paired.contains($0) } ?? false
        }
        clearDelivered(gone)
        Task {
            let center = UNUserNotificationCenter.current()
            center.removePendingNotificationRequests(withIdentifiers: await center.pendingNotificationRequests().filter(gone).map(\.identifier))
        }
    }

    /// Asks the second address too. It throws the sign-in demand of the server when no address answers.
    private static func fetchSnapshot(_ api: OrchaApiClient, _ stored: StoredContainer) async throws -> ContainerSnapshot {
        do {
            return try await api.snapshot(stored.baseUrl, stored.id)
        } catch {
            guard let remote = stored.remoteBaseUrl, !remote.isEmpty else { throw error }
            do {
                return try await api.snapshot(remote, stored.id)
            } catch let second {
                throw error is OrchaAuthRequiredError ? error : second
            }
        }
    }

    /// The same gate set the Home tab surfaces (plans awaiting approval, tasks
    /// awaiting verification, open requests aimed at the paired human).
    static func needsYou(_ snap: ContainerSnapshot, container: StoredContainer) -> [Item] {
        let cid = container.id
        let name = container.displayName
        var items: [Item] = []
        for t in snap.tasks where t.waitsForPlanApproval {
            items.append(Item(
                key: "\(cid)|task|\(t.id)|plan",
                route: NotifRoute(containerId: cid, kind: "task", id: t.id),
                title: "Plan approval — \(name)",
                body: t.title
            ))
        }
        for t in snap.tasks where t.waitsForVerification {
            items.append(Item(
                key: "\(cid)|task|\(t.id)|verify",
                route: NotifRoute(containerId: cid, kind: "task", id: t.id),
                title: "Verify task — \(name)",
                body: t.title
            ))
        }
        for r in snap.requests where r.status == "open" && (r.targetId == container.humanAgentId || r.targetId == nil) {
            items.append(Item(
                key: "\(cid)|request|\(r.id)",
                route: NotifRoute(containerId: cid, kind: "request", id: r.id),
                title: "Request for you — \(name)",
                body: String(r.payload.prefix(140))
            ))
        }
        return items
    }

    // MARK: taps → the exact screen

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let info = response.notification.request.content.userInfo
        guard
            let cid = info["cid"] as? String,
            let kind = info["kind"] as? String,
            let id = info["id"] as? String
        else { return }
        await MainActor.run {
            let route: WorkspaceRoute = kind == "request" ? .request(id) : .task(id)
            self.model?.openFromNotification(containerId: cid, route: route)
        }
    }

    /// The in-app "Needs you" badge already covers the foreground for REAL
    /// alerts — but the test alert must present in-foreground, or the button
    /// depends on backgrounding the app within 3s and reads as broken when the
    /// race is lost (the notification is discarded without a trace).
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        notification.request.identifier == "orcha-test" ? [.banner, .sound] : []
    }

    // MARK: test hook (Settings → "Send test notification")

    /// Posts a real notification 3s out, targeting the first live needs-you item
    /// so the tap exercises the exact deep-link path end-to-end. Every outcome
    /// is reported back — a silent no-op here is indistinguishable from broken.
    func sendTest(model: AppModel) async -> (text: String, failed: Bool) {
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        guard settings.authorizationStatus == .authorized else {
            return ("iOS has notifications blocked for Embodent — allow them in Settings → Apps → Embodent → Notifications, then retry.", true)
        }
        var target: Item?
        if let sel = model.selectedContainer, let snap = model.snapshot {
            target = Self.needsYou(snap, container: sel).first
        }
        let content = UNMutableNotificationContent()
        content.title = target?.title ?? "Embodent — test"
        content.body = target?.body ?? "Notifications are working. Nothing needs you right now."
        content.sound = .default
        if let target {
            content.userInfo = [
                "cid": target.route.containerId, "kind": target.route.kind, "id": target.route.id,
            ]
        } else if let project = model.selectedContainer {
            // It opens nothing, but it goes when its project is removed.
            content.userInfo = ["cid": project.id]
        }
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: 3, repeats: false)
        do {
            try await center.add(
                UNNotificationRequest(identifier: "orcha-test", content: content, trigger: trigger)
            )
            return (target == nil
                ? "Arriving in 3 seconds — it shows even while the app is open."
                : "Arriving in 3 seconds — tap it to jump straight to that item. It shows even while the app is open.", false)
        } catch {
            return ("Couldn't schedule the alert: \(error.localizedDescription)", true)
        }
    }
}

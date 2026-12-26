import Foundation
import WidgetKit

/// App-side writer for the widget's shared state. Called from the foreground
/// refresh (the open workspace) and the background notification sweep (all
/// workspaces). The Decision Assist headline is only ever GENERATED elsewhere
/// (sweep / Home card, iOS 26); here we thread through whatever is provided,
/// falling back to the previously published headline while its numbers are still true.
enum WidgetPublisher {
    /// The numbers of a workspace that answered. `opened`: the person has it open now.
    static func publish(_ snap: ContainerSnapshot, container: StoredContainer, headline: String? = nil, opened: Bool) {
        let all = WidgetStore.load()
        let next = WidgetStore.placed(
            row(snap, container: container, headline: headline, previous: all.first { $0.id == container.id }), in: all, opened: opened)
        WidgetStore.save(next)
        // The foreground poll reads every 30 seconds: only touch the WidgetKit reload budget when
        // something changed. The new time shows when the app closes; a sweep reloads at its end.
        if opened, next.map(shown) != all.map(shown) { reload() }
    }

    static func row(_ snap: ContainerSnapshot, container: StoredContainer, headline: String?, previous: WidgetWorkspace?,
                    now: Date = .now) -> WidgetWorkspace {
        let verify = snap.tasks.filter(\.waitsForVerification).count
        let plans = snap.tasks.filter(\.waitsForPlanApproval).count
        let escalations = snap.requests.filter {
            $0.status == "open" && ($0.targetId == container.humanAgentId || $0.targetId == nil)
        }.count
        // A headline speaks about the numbers that it was made with. With other numbers it leaves.
        let kept = previous.flatMap { ($0.verify, $0.plans, $0.escalations) == (verify, plans, escalations) ? $0.headline : nil }
        return WidgetWorkspace(
            id: container.id,
            name: container.displayName,
            verify: verify,
            plans: plans,
            escalations: escalations,
            agents: snap.agents.filter { $0.kind == "ai" }.map { WidgetAgent(alias: $0.alias, status: $0.status ?? "idle") },
            headline: headline ?? kept,
            updatedAt: now
        )
    }

    /// All that the widget shows of a workspace, without the time.
    private static func shown(_ w: WidgetWorkspace) -> WidgetWorkspace {
        WidgetWorkspace(id: w.id, name: w.name, verify: w.verify, plans: w.plans, escalations: w.escalations, agents: w.agents,
                        headline: w.headline, updatedAt: .distantPast, signedOut: w.signedOut)
    }

    /// The server asks for a new sign-in: the old numbers stay, with a sign.
    static func signedOut(_ id: String) {
        var all = WidgetStore.load()
        guard let at = all.firstIndex(where: { $0.id == id }), all[at].signedOut != true else { return }
        all[at].signedOut = true
        WidgetStore.save(all)
        reload()
    }

    /// Only these workspaces are paired now: the numbers of the others go.
    static func keepOnly(_ containers: [StoredContainer]) {
        let all = WidgetStore.load(), paired = Set(containers.map(\.id))
        let left = all.filter { paired.contains($0.id) }
        guard left.count != all.count else { return }
        WidgetStore.save(left)
        reload()
    }

    static func reload() { WidgetCenter.shared.reloadAllTimelines() }
}

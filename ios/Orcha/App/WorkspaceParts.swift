import Foundation

/// Lag fix (task 724bff25): the parts of the project snapshot that the tab bodies read,
/// sorted and counted once per snapshot change, OFF the main thread.
///
/// Why: a TabView keeps every tab body alive, and each body read `model.snapshot`. So each
/// 30-second refresh redrew and re-sorted ALL tabs, also the hidden ones, also when nothing
/// had changed (profile: TasksTabView sort + HomeTabView sort + WorkspaceScreen request
/// groups on the main thread at each refresh). `AppModel` now replaces each part only when
/// its value changed, so a screen redraws only when the part it reads changed.
struct WorkspaceParts: Equatable {
    var container: ContainerDto?
    var agents: [AgentDto] = []
    var tasks: [TaskDto] = []
    var requests: [RequestDto] = []
    /// The Tasks tab order: status group, then priority, then newest first.
    var tasksOrdered: [TaskDto] = []
    /// The snapshot's `task_total` and `task_status_counts` (nil on an older server).
    var taskTotal: Int?
    var taskStatusCounts: [String: Int]?
    /// Home "Active work": the first 8 in-flight tasks.
    var homeActive: [TaskDto] = []
    /// Home "Updates": the 8 newest last messages.
    var homeActivity: [HomeActivityItem] = []
    /// The Home header's one-line task tally.
    var homeTally = ""
    /// The Requests tab groups and its badge, for `humanId`.
    var requestGroups = RequestGroups.empty
    /// The tasks and open requests the Needs you list picks from (a small subset).
    var needsTasks: [TaskDto] = []
    var needsRequests: [RequestDto] = []
    /// `WorkspaceDigest.make` of the snapshot (Home brief, catch-up, last-seen).
    var digest = ""
    /// The human the request groups were built for.
    var humanId: String?

    static let empty = WorkspaceParts()

    /// Builds the parts of `snap`. A part that equals the same part of `old` keeps the OLD
    /// value, so the main thread's `!=` check before it replaces a part is cheap (arrays
    /// that share storage compare at once) and nothing redraws for an unchanged part.
    static func build(_ snap: ContainerSnapshot, humanId: String?, old: WorkspaceParts) -> WorkspaceParts {
        var p = WorkspaceParts()
        p.humanId = humanId
        p.container = snap.container
        p.agents = snap.agents
        p.tasks = snap.tasks
        p.requests = snap.requests
        p.tasksOrdered = snap.tasks.sorted(by: tasksTabOrder)
        p.taskTotal = snap.taskTotal
        p.taskStatusCounts = snap.taskStatusCounts
        p.homeActive = Array(
            snap.tasks
                .filter { ["in_progress", "blocked", "ready"].contains($0.status) }
                .sorted { lhs, rhs in
                    let l = MobileUx.taskGroupRank(lhs.status), r = MobileUx.taskGroupRank(rhs.status)
                    return l != r ? l < r : (lhs.priority ?? 100) < (rhs.priority ?? 100)
                }
                .prefix(8)
        )
        p.homeActivity = Array(
            snap.tasks
                .compactMap { task in task.messageSummary?.last.map { HomeActivityItem(task: task, message: $0) } }
                .sorted { ($0.message.createdAt ?? "") > ($1.message.createdAt ?? "") }
                .prefix(8)
        )
        p.homeTally = homeTally(snap.tasks, serverCounts: snap.taskStatusCounts)
        p.requestGroups = MobileUx.requestGroups(snap.requests, humanId: humanId)
        p.needsTasks = snap.tasks.filter { $0.waitsForPlanApproval || $0.waitsForVerification }
        p.needsRequests = snap.requests.filter { $0.status == "open" }
        p.digest = WorkspaceDigest.make(snap)
        return p.keepingUnchanged(from: old)
    }

    /// The Tasks tab comparator (was inline in `TasksTabView.content`). Filtering a list
    /// sorted by it keeps the order, so the tab filters this list and does not sort.
    static func tasksTabOrder(_ a: TaskDto, _ b: TaskDto) -> Bool {
        let ra = MobileUx.taskGroupRank(a.displayStatus), rb = MobileUx.taskGroupRank(b.displayStatus)
        if ra != rb { return ra < rb }
        let pa = a.priority ?? 100, pb = b.priority ?? 100
        if pa != pb { return pa < pb }
        return (a.createdAt ?? "") > (b.createdAt ?? "")
    }

    /// "3 in progress · 1 to verify · 2 blocked · 40 done" (was `HomeHeader.tally`).
    static func homeTally(_ t: [TaskDto], serverCounts: [String: Int]? = nil) -> String {
        let inProgress = t.filter { $0.displayStatus == "in_progress" }.count
        let verify = t.filter { $0.waitsForVerification && $0.waitsForPerson == nil }.count
        let inQa = t.filter(\.isInQa).count
        // A task that waits for a person counts as blocked, as in the task list.
        let blocked = t.filter { $0.displayStatus == "blocked" }.count
        // The number of the Tasks "Done" filter: the server counts the tasks that are not loaded too.
        let done = TaskPaging.scopeCounts(t, serverCounts: serverCounts)[.done] ?? 0
        return "\(inProgress) in progress · \(verify) to verify · \(inQa > 0 ? "\(inQa) in QA · " : "")\(blocked) blocked · \(done) done"
    }

    private func keepingUnchanged(from old: WorkspaceParts) -> WorkspaceParts {
        var p = self
        if p.container == old.container { p.container = old.container }
        if p.agents == old.agents { p.agents = old.agents }
        if p.tasks == old.tasks { p.tasks = old.tasks }
        if p.requests == old.requests { p.requests = old.requests }
        if p.tasksOrdered == old.tasksOrdered { p.tasksOrdered = old.tasksOrdered }
        if p.homeActive == old.homeActive { p.homeActive = old.homeActive }
        if p.homeActivity == old.homeActivity { p.homeActivity = old.homeActivity }
        if p.requestGroups == old.requestGroups { p.requestGroups = old.requestGroups }
        if p.needsTasks == old.needsTasks { p.needsTasks = old.needsTasks }
        if p.needsRequests == old.needsRequests { p.needsRequests = old.needsRequests }
        return p
    }
}

/// One Home "Updates" row: a task and its newest message.
struct HomeActivityItem: Equatable, Identifiable {
    let task: TaskDto
    let message: TaskMessageDto
    var id: String { task.id }
}

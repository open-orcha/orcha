import Foundation

/// Tasks past the snapshot's 1000-row cap (same rules as Android `TaskPaging.kt`): the snapshot
/// holds the first rows, "Load more (N more)" reads the next `serverPage` rows from
/// `GET /api/containers/{cid}/tasks`, and the two lists merge by task id.
enum TaskPaging {
    /// The paged route's largest page (the server clamps `limit` to 100).
    static let serverPage = 100

    static let retryLabel = "Couldn't load more. Tap to retry."
    static let loadingLabel = "Loading more tasks"

    static func loadMoreLabel(_ remaining: Int) -> String { "Load more (\(remaining) more)" }
    /// The Search tab names the tasks: its row can stand directly above "Agents" or "Requests".
    static func searchLoadMoreLabel(_ remaining: Int) -> String { "Load more tasks (\(remaining) more)" }

    /// Snapshot rows first, then the extra page rows the snapshot does not hold. The snapshot
    /// row wins for a task in both, because the 30-second poll is newer than an older page.
    static func merge(_ snapshot: [TaskDto], _ extra: [TaskDto]) -> [TaskDto] {
        if extra.isEmpty { return snapshot }
        var seen = Set(snapshot.map(\.id))
        let tail = extra.filter { seen.insert($0.id).inserted }
        return tail.isEmpty ? snapshot : snapshot + tail
    }

    /// A new page replaces the older copy of the same task in the kept pages.
    static func addPage(_ kept: [TaskDto], _ page: [TaskDto]) -> [TaskDto] {
        var seen = Set<String>()
        let fresh = page.filter { seen.insert($0.id).inserted }
        return kept.filter { !seen.contains($0.id) } + fresh
    }

    /// Tasks the phone has not loaded yet; 0 on an older server without `task_total`.
    static func remaining(taskTotal: Int?, loaded: Int) -> Int {
        guard let taskTotal else { return 0 }
        return max(0, taskTotal - loaded)
    }

    /// Pill counts. With `serverCounts` (the snapshot's `task_status_counts`: every task past the
    /// 1000-row cap, root excluded) the pills show the true totals; a loaded root task row adds
    /// one, so "All" and the list agree. Without them (an older server, a lens or a search) the
    /// pills count `rows`, as before.
    static func scopeCounts(_ rows: [TaskDto], serverCounts: [String: Int]?) -> [TaskScope: Int] {
        var counts: [TaskScope: Int] = [:]
        if let serverCounts {
            for (status, n) in serverCounts { counts[TaskScope.of(status), default: 0] += n }
            for row in rows where row.isRoot { counts[TaskScope.of(row.status), default: 0] += 1 }
        } else {
            for row in rows { counts[TaskScope.of(row.status), default: 0] += 1 }
        }
        counts[.all] = counts.values.reduce(0, +)
        return counts
    }

    /// The Tasks tab rows: `ordered` (snapshot rows, already in `WorkspaceParts.tasksTabOrder`)
    /// with the kept page rows it does not hold, in the same order. `extraOrdered` must be sorted
    /// by the same rule; one pass merges the two, so a 30-second poll does not sort 1000 rows again.
    static func tabRows(_ ordered: [TaskDto], _ extraOrdered: [TaskDto],
                        by before: (TaskDto, TaskDto) -> Bool = WorkspaceParts.tasksTabOrder) -> [TaskDto] {
        if extraOrdered.isEmpty { return ordered }
        let known = Set(ordered.map(\.id))
        let tail = extraOrdered.filter { !known.contains($0.id) }
        if tail.isEmpty { return ordered }
        var out: [TaskDto] = []
        out.reserveCapacity(ordered.count + tail.count)
        var i = 0, j = 0
        while i < ordered.count, j < tail.count {
            if before(tail[j], ordered[i]) { out.append(tail[j]); j += 1 } else { out.append(ordered[i]); i += 1 }
        }
        out.append(contentsOf: ordered[i...])
        out.append(contentsOf: tail[j...])
        return out
    }
}

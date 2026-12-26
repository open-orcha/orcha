import CoreGraphics
import Foundation

// The rules and texts of the workflow page (Android: `WorkflowLogic.kt`, `WorkflowDetailScreen.kt`
// and `WorkflowGraph.kt`), word for word.
extension WorkflowUx {
    // MARK: read-only

    /// Why this person cannot change the workflow, or nil. The reason of the project (`project`)
    /// comes first, then a missing person, then the reason of this workflow ("only the owner",
    /// which is what the server always says when it gets no person).
    static func readOnlyReason(project: WorkflowCapabilityDto?, workflow: WorkflowCapabilityDto, hasHuman: Bool) -> String? {
        project.flatMap(writeReason) ?? (hasHuman ? writeReason(workflow) : chooseHuman)
    }

    private static let chooseHuman = "Choose a current human member of this project to change workflows."

    private static func writeReason(_ capability: WorkflowCapabilityDto) -> String? {
        guard !capability.workflowHumanWrite else { return nil }
        switch capability.reason {
        case "integration_required": return "Workflow changes are not available on this server yet. You can continue reading."
        case "local_workflow_writes_unavailable": return "Workflow changes are unavailable on this older server. Update Embodent and try again."
        case "verified_sign_in_required": return "Sign in as a current human member of this project to change workflows on this hosted server."
        case "human_required": return chooseHuman
        case "workflow_owner_required": return "Only this workflow’s owner can make these changes."
        default: return "You do not have permission to change workflows on this connection."
        }
    }

    // MARK: header

    static func progressText(_ progress: WorkflowProgressDto) -> String {
        "\(progress.accepted)/\(progress.total) tasks · \(progress.objectivesAccepted)/\(progress.objectivesTotal) objectives"
    }

    /// The accepted revision stays when the work behind the acceptance changed: the server then asks
    /// for the goal again.
    static func goalAccepted(_ w: WorkflowDto) -> Bool {
        w.goalAcceptedRevision == w.goalRevision && !serverAsks(w, "goal_unaccepted")
    }

    /// The server names this as a reason why the workflow cannot finish.
    static func serverAsks(_ w: WorkflowDto, _ code: String) -> Bool { w.completion.blockers.contains { $0.code == code } }

    // MARK: tasks

    /// The rows of the Tasks part: a task alone, or the tasks of one repeat group in a bracket.
    enum TaskGroup: Equatable, Identifiable {
        case single(WorkflowTaskDto)
        case loop(WorkflowRepeatGroupDto, [WorkflowTaskDto])

        var id: String {
            switch self {
            case let .single(task): "t:\(task.id)"
            case let .loop(group, tasks): "g:\(group.id):\(tasks.first?.id ?? "")"
            }
        }
    }

    /// Tasks of one repeat group that follow each other share a bracket. A task that the route did
    /// not select stays outside, also when it belongs to the group.
    static func grouped(_ tasks: [WorkflowTaskDto], groups: [WorkflowRepeatGroupDto]) -> [TaskGroup] {
        var rows: [TaskGroup] = []
        for task in tasks {
            let group = task.routeState == "not_selected" ? nil
                : groups.first { $0.id == task.repeatGroupId }
                    ?? groups.first { ($0.memberTasks + [$0.reviewTask]).contains(task.id) }
            guard let group else {
                rows.append(.single(task))
                continue
            }
            if case let .loop(last, members)? = rows.last, last.id == group.id {
                rows[rows.count - 1] = .loop(group, members + [task])
            } else {
                rows.append(.loop(group, [task]))
            }
        }
        return rows
    }

    /// "Round 2 of 5 · exits when Review reports Passed · then asks Kedar".
    static func loopSentence(_ g: WorkflowRepeatGroupDto, reviewTitle: String?, ownerName: String?) -> String {
        [
            g.currentRound > 0 ? "Round \(g.currentRound) of \(g.maxRounds)" : "Up to \(g.maxRounds) rounds",
            "exits when \(reviewTitle ?? "the review") reports \(sentence(g.exitOutcome))",
            "then asks \(ownerName ?? "the owner")",
        ].joined(separator: " · ")
    }

    enum RoundDot: Equatable { case done, current, remaining }

    static func roundDots(_ g: WorkflowRepeatGroupDto) -> [RoundDot] {
        (1...min(max(g.maxRounds, 1), 20)).map {
            $0 < g.currentRound ? .done : $0 == g.currentRound ? .current : .remaining
        }
    }

    /// What holds a task, as on the web. A task that is over, or whose own turn it is, waits for nothing.
    static func heldBy(_ t: WorkflowTaskDto) -> [WorkflowBlockerDto] {
        guard !["completed", "cancelled"].contains(t.status) else { return [] }
        return t.blockers.filter { !["task_not_waiting", "reservation_live"].contains($0.code) }
    }

    /// The first blocker that says more than the state of the task.
    static func blockerUnlessRepeated(_ t: WorkflowTaskDto) -> String? {
        func bare(_ text: String) -> String {
            let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
            return text.hasSuffix(".") ? String(text.dropLast()) : text
        }
        let label = bare(t.displayState.label).lowercased()
        return heldBy(t).map { bare($0.message) }.first { !$0.isEmpty && $0.lowercased() != label }
    }

    /// The line under the title of a task: the server's state, the round, the first blocker, the
    /// lost-worker time and who withdrew it.
    static func statusLine(_ t: WorkflowTaskDto, timeZone: TimeZone = .current, nameOf: (String?) -> String?) -> String {
        var parts = [t.displayState.label]
        // "Watching an outside status" does not say that the watch needs a person.
        if asks(t), let why = t.watch?.needsOwner { parts.append(why) }
        if let round = t.round { parts.append("Round \(round)") }
        if let blocker = blockerUnlessRepeated(t) { parts.append(blocker) }
        if let at = t.displayState.releaseAvailableAt {
            parts.append("Release lost worker becomes available at \(clock(at, timeZone: timeZone))")
        }
        if t.withdrawnAt != nil { parts.append("Withdrawn by \(nameOf(t.withdrawnBy) ?? t.withdrawnBy ?? "someone")") }
        return parts.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// "14:05" on this phone's clock; the text itself when it is not a time.
    static func clock(_ iso: String, timeZone: TimeZone = .current) -> String {
        guard let date = MobileUx.parseInstant(iso) else { return iso }
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = timeZone
        format.dateFormat = "HH:mm"
        return format.string(from: date)
    }

    static func taskTags(_ t: WorkflowTaskDto) -> [(text: String, tone: Tone?)] {
        // No agent works on a person step, a gate or a watch: autonomy says nothing about it.
        var tags: [(text: String, tone: Tone?)] = t.kind.hasNoAgent ? [] : [("Autonomy \(t.autonomy.uppercased())", nil)]
        if let line = outwardLine(t) { tags.append((line, .warn)) }
        if t.displayState.listWarning { tags.append((t.displayState.warning ?? "Check this task", .warn)) }
        if t.routeState == "not_selected" { tags.append(("Not selected", nil)) }
        return tags
    }

    // MARK: route

    static let routeNote = "Routes and the repeat group were set when this workflow was created. Drawing the graph stays on the laptop."

    static func routeSentence(_ r: WorkflowRouteDto, titleOf: (String?) -> String?) -> String {
        let outcome = sentence(r.outcome)
        return switch r.destination {
        case "next": "\(outcome) → next step"
        case "step": "\(outcome) → \(titleOf(r.destinationTask) ?? "a step")"
        case "return": "\(outcome) ↺ \(titleOf(r.destinationTask) ?? "an earlier step") (round)"
        case "ask_owner": "\(outcome) → ask the owner"
        case "exit_group": "\(outcome) → leave the repeat group"
        case "stop": "\(outcome) → end of route"
        default: "\(outcome) → \(r.destination)"
        }
    }

    /// The same sentence with words in place of the arrows, for VoiceOver.
    static func spokenRoute(_ sentence: String) -> String {
        sentence.replacingOccurrences(of: "→", with: "goes to").replacingOccurrences(of: "↺", with: "returns to")
    }

    static func dependsLine(_ t: WorkflowTaskDto, all: [WorkflowTaskDto]) -> String {
        let needs = t.dependsOn.map { id in all.first { $0.id == id }?.title ?? "an earlier task" }
        let neededBy = all.filter { $0.dependsOn.contains(t.id) }.map(\.title)
        let parts = [
            needs.isEmpty ? nil : "Depends on \(needs.joined(separator: ", "))",
            neededBy.isEmpty ? nil : "Needed by \(neededBy.joined(separator: ", "))",
        ].compactMap { $0 }
        return parts.isEmpty ? "No prerequisites" : parts.joined(separator: " · ")
    }

    // MARK: review

    /// The lines of a round card, in order; `muted` is the line of the files.
    static func roundLines(_ r: WorkflowReviewRoundDto, titleOf: (String?) -> String?) -> [(text: String, muted: Bool)] {
        func title(_ id: String?) -> String { titleOf(id) ?? "a task" }
        func revision(_ n: Int?) -> String { n.map { " · revision \($0)" } ?? "" }
        var lines = [(text: "Review: \(title(r.reviewTaskId))\(revision(r.reviewWorkRevision))", muted: false)]
        if let id = r.reviewedTaskId { lines.append(("Reviewed: \(title(id))\(revision(r.reviewedWorkRevision))", false)) }
        if let items = r.reviewedArtifact?.items, !items.isEmpty {
            lines.append(("Files: " + items.map { "v\($0.deliverableVersion) · \($0.sha256.prefix(8))" }.joined(separator: ", "), true))
        }
        if let id = r.correctionTaskId { lines.append(("Correction: \(title(id))", false)) }
        if r.resolvedByOwner != nil { lines.append(("Resolved by owner decision: \(r.resolvedReason ?? "")", false)) }
        return lines
    }

    // MARK: activity

    /// "review_round.recorded" -> "Review round recorded".
    static func eventText(_ event: String) -> String {
        let words = event.replacingOccurrences(of: ".", with: " ").replacingOccurrences(of: "_", with: " ")
            .trimmingCharacters(in: .whitespaces)
        return words.prefix(1).uppercased() + words.dropFirst()
    }

    static func activityLine(_ a: WorkflowActivityDto, titleOf: (String?) -> String?) -> String {
        [a.actorAlias, eventText(a.event), titleOf(a.taskId)].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    static func activityDetail(_ a: WorkflowActivityDto) -> String { a.detail?.lines.joined(separator: " · ") ?? "" }

    /// An activity row for VoiceOver: "agent" stands for the mark on the picture.
    static func spokenActivity(_ a: WorkflowActivityDto, line: String, now: Date = Date()) -> String {
        [(a.actorKind == "ai" ? "agent " : "") + line, activityDetail(a), spokenAge(a.createdAt, now: now)]
            .filter { !$0.isEmpty }.joined(separator: ", ")
    }
}

/// The four parts of the workflow page.
enum WorkflowPagePart: String, CaseIterable, Sendable {
    case tasks, route, review, activity

    func label(_ w: WorkflowDto) -> String {
        switch self {
        case .tasks: "Tasks \(w.tasks.count)"
        case .route: "Route"
        case .review: "Review \(w.reviewRounds.count)/\(w.roundLimit)"
        case .activity: "Activity"
        }
    }
}

/// The place of each task in the read-only graph: the column is how many steps it is from the
/// start, the row is its order in that column.
enum WorkflowGraphLayout {
    struct Node: Equatable, Identifiable {
        let id: String
        let column: Int
        let row: Int
    }

    static let node = CGSize(width: 150, height: 52)
    static let gap = CGSize(width: 60, height: 24)
    static let margin: CGFloat = 16
    static let zoom: ClosedRange<CGFloat> = 0.4...3

    static func nodes(_ tasks: [WorkflowTaskDto]) -> [Node] {
        let needs = Dictionary(tasks.map { ($0.id, $0.dependsOn) }, uniquingKeysWith: { first, _ in first })
        var depth: [String: Int] = [:]
        // `path` stops a circle of prerequisites, which the server does not allow.
        func column(_ id: String, _ path: Set<String>) -> Int {
            if let known = depth[id] { return known }
            let before = (needs[id] ?? []).filter { needs[$0] != nil && !path.contains($0) && $0 != id }
            let value = before.map { column($0, path.union([id])) + 1 }.max() ?? 0
            depth[id] = value
            return value
        }
        var rows: [Int: Int] = [:]
        return tasks.map { task in
            let col = column(task.id, [])
            let row = rows[col, default: 0]
            rows[col] = row + 1
            return Node(id: task.id, column: col, row: row)
        }
    }

    /// The box of a node before zoom and pan.
    static func frame(_ n: Node) -> CGRect {
        CGRect(origin: CGPoint(x: margin + CGFloat(n.column) * (node.width + gap.width),
                               y: margin + CGFloat(n.row) * (node.height + gap.height)), size: node)
    }

    /// The tasks that `id` needs and the tasks that need it.
    static func linked(to id: String, in tasks: [WorkflowTaskDto]) -> Set<String> {
        Set((tasks.first { $0.id == id }?.dependsOn ?? []) + tasks.filter { $0.dependsOn.contains(id) }.map(\.id))
    }
}

/// Zoom and place of the graph in its panel.
struct WorkflowGraphCamera: Equatable {
    private(set) var scale: CGFloat = 1
    private(set) var offset: CGPoint = .zero

    mutating func pan(by delta: CGPoint, boxes: [CGRect], panel: CGSize) {
        offset.x += delta.x
        offset.y += delta.y
        keepABoxInSight(boxes, panel)
    }

    /// Zooms and keeps the point under the fingers in its place.
    mutating func zoom(by factor: CGFloat, around point: CGPoint, boxes: [CGRect], panel: CGSize) {
        let next = min(max(scale * factor, WorkflowGraphLayout.zoom.lowerBound), WorkflowGraphLayout.zoom.upperBound)
        let change = next / scale
        offset.x = point.x - (point.x - offset.x) * change
        offset.y = point.y - (point.y - offset.y) * change
        scale = next
        keepABoxInSight(boxes, panel)
    }

    /// The point of the drawing under a point of the panel.
    func drawingPoint(_ point: CGPoint) -> CGPoint {
        CGPoint(x: (point.x - offset.x) / scale, y: (point.y - offset.y) / scale)
    }

    /// A box in the panel.
    func placed(_ box: CGRect) -> CGRect {
        CGRect(x: box.minX * scale + offset.x, y: box.minY * scale + offset.y,
               width: box.width * scale, height: box.height * scale)
    }

    /// The panel is never empty: when no box is in it, the nearest one comes back 44 pt over the edge.
    private mutating func keepABoxInSight(_ boxes: [CGRect], _ panel: CGSize) {
        let sight = CGRect(origin: .zero, size: panel).insetBy(dx: min(44, panel.width / 2), dy: min(44, panel.height / 2))
        func back(_ from: CGFloat, _ to: CGFloat, _ low: CGFloat, _ high: CGFloat) -> CGFloat {
            to < low ? low - to : from > high ? high - from : 0
        }
        let moves = boxes.map(placed).map {
            CGPoint(x: back($0.minX, $0.maxX, sight.minX, sight.maxX), y: back($0.minY, $0.maxY, sight.minY, sight.maxY))
        }
        guard let least = moves.min(by: { $0.x * $0.x + $0.y * $0.y < $1.x * $1.x + $1.y * $1.y }) else { return }
        offset.x += least.x
        offset.y += least.y
    }
}

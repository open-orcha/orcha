import Foundation

/// One "Needs you" row. The app builds the rows in one place and uses the size of that one
/// list for the Home tab badge and for the Needs you count, so the two always match
/// (Dana's ruling for Quality). QA rows come from the Quality data Home loaded last.
enum NeedsYouItem: Identifiable {
    case qaTimeLimit(QaRequestDto)
    case qaDrafts(count: Int, platforms: [String])
    case plan(TaskDto)
    case verify(TaskDto)
    case request(RequestDto)
    /// A loop or a step that waits for the owner of its workflow, or a step that waits for this person.
    case decision(WorkflowDto, line: String)

    var id: String {
        switch self {
        case let .qaTimeLimit(r): "qa-request:\(r.id)"
        case .qaDrafts: "qa-drafts"
        case let .plan(t): "plan:\(t.id)"
        case let .verify(t): "verify:\(t.id)"
        case let .request(r): "request:\(r.id)"
        case let .decision(w, _): "workflow:\(w.id)"
        }
    }
}

enum NeedsYou {
    /// A task held for QA is not in the list until QA stops and asks for a person.
    /// QA rows first (as drawn on the `home` board), then plans, verifications and requests, and the
    /// decisions about the person's own workflows last.
    /// Until the server gives one needs-you list (G1), QA adds one row per time limit that
    /// waits for a person and one "Review N draft scenarios" row.
    static func items(tasks: [TaskDto], requests: [RequestDto], humanId: String?, qa: QaHomeData?,
                      workflows: [WorkflowDto] = []) -> [NeedsYouItem] {
        var out: [NeedsYouItem] = []
        if let qa, qa.available {
            out += qa.waitingRequests.map(NeedsYouItem.qaTimeLimit)
            if qa.draftCount > 0 { out.append(.qaDrafts(count: qa.draftCount, platforms: qa.draftPlatforms)) }
        }
        out += tasks.filter(\.waitsForPlanApproval).map(NeedsYouItem.plan)
        out += tasks.filter(\.waitsForVerification).map(NeedsYouItem.verify)
        out += requests.filter { $0.status == "open" && ($0.targetId == humanId || $0.targetId == nil) }.map(NeedsYouItem.request)
        out += workflows.filter { !$0.hidden }.compactMap { w in
            if w.ownerHumanId == humanId, let decision = WorkflowDecisionCase(w) { return .decision(w, line: decision.bar) }
            // A person step, a gate or a watch that waits for this person.
            return w.tasks.first { WorkflowUx.asks($0) && WorkflowUx.mayAnswer($0, in: w, humanId) }.map { .decision(w, line: WorkflowUx.askLine($0)) }
        }
        return out
    }

    /// "Check scenarios on iOS asks for 60 minutes"
    static func timeLimitLine(_ r: QaRequestDto) -> String {
        let what = "\(QaUx.requestKindWord(r.kind)) on \(QaUx.platformWord(r.platform))"
        let limit = QaUx.timeLimitWords(r.minutes)
        return limit == "No limit" ? "\(what) asks for no time limit" : "\(what) asks for \(limit)"
    }
}

extension AppModel {
    /// The one Needs you list for the open project (Home tab badge and the Home section).
    var needsYouItems: [NeedsYouItem] {
        let cid = selectedContainer?.id ?? ""
        return NeedsYou.items(
            // The small pre-filtered parts (lag fix): the badge must not redraw the tab bar
            // for each change of any task or request.
            tasks: needsTasks,
            requests: needsRequests,
            humanId: humanId,
            qa: qa.state(cid).home.value,
            workflows: workflows.known
        )
    }
}

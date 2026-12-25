import Foundation

// The rules of the sheets that change a workflow (Android: `WorkflowLogic.kt`), word for word.
extension WorkflowUx {
    static func objectiveReason(_ w: WorkflowDto, _ objective: String, _ action: String, hasHuman: Bool) -> String? {
        if w.hidden { return restoreFirst }
        return reason(for: action, in: w.objectives.first { $0.id == objective }?.availableActions ?? [],
                      capability: w.capability, hasHuman: hasHuman)
    }

    static func isBlank(_ text: String) -> Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    // MARK: Workflow settings

    /// A started workflow changes how work runs only while it is paused.
    static func modeReason(_ w: WorkflowDto, mode: String) -> String? {
        w.launchEnabled && w.status != "paused" && w.executionMode != mode
            ? "Pause the workflow and wait for current turns before changing how work runs." : nil
    }

    /// `turns` counts only for a workflow with outcomes and repeat groups (version 2).
    static func settingsProblem(_ w: WorkflowDto, title: String, goal: String, reason: String, limits: [String], turns: String) -> String? {
        if isBlank(title) || isBlank(goal) || isBlank(reason) { return "Give the workflow a name, goal and reason for the change." }
        let loops = w.semanticsVersion == 2
        guard (limits + (loops ? [turns] : [])).allSatisfy({ (Int($0) ?? 0) > 0 }) else { return "Enter positive whole-number limits." }
        return loops && (Int(turns) ?? 0) > 1000 ? "The agent-turn allowance can be at most 1000." : nil
    }

    // MARK: prerequisites of a task

    static let mostPrerequisites = 3

    /// Why `other` cannot be a prerequisite of `task`, or nil.
    static func prerequisiteReason(_ task: WorkflowTaskDto, _ other: WorkflowTaskDto, all: [WorkflowTaskDto], chosen: [String]) -> String? {
        if other.withdrawnAt != nil { return "Withdrawn tasks cannot be prerequisites." }
        let waits = { (id: String) in id == task.id ? chosen.filter { $0 != other.id } : all.first { $0.id == id }?.dependsOn ?? [] }
        if reaches(task.id, from: other.id, waits) { return "This would create a cycle." }
        return !chosen.contains(other.id) && chosen.count >= mostPrerequisites ? "At most \(mostPrerequisites) prerequisites." : nil
    }

    /// `from` waits for `target`, also through other tasks.
    static func reaches(_ target: String, from: String, _ waits: (String) -> [String]) -> Bool {
        var seen: Set<String> = [], open = [from]
        while let id = open.popLast() {
            if id == target { return true }
            if seen.insert(id).inserted { open += waits(id) }
        }
        return false
    }

    // MARK: Add new tasks

    struct NewTaskDraft: Identifiable, Equatable, Sendable {
        /// The name of the task in the request.
        let id: String
        var title = ""
        var doneWhen = ""
        var instructions = ""
        var assignee: String?
        var dependsOn: [String] = []
        var type = StepType()

        var name: String { WorkflowUx.isBlank(title) ? "Untitled task" : title }
    }

    /// Why `task` cannot wait for `other`, or nil. A task of the workflow never waits for a new one.
    static func newTaskReason(_ drafts: [NewTaskDraft], _ task: NewTaskDraft, _ other: String) -> String? {
        if task.dependsOn.contains(other) { return nil }
        if other == task.id { return "A task cannot wait for itself" }
        if task.dependsOn.count >= mostPrerequisites { return "At most 3 prerequisites" }
        return waits(drafts, other, for: task.id) ? "Would create a cycle" : nil
    }

    private static func waits(_ drafts: [NewTaskDraft], _ from: String, for target: String) -> Bool {
        reaches(target, from: from) { id in drafts.first { $0.id == id }?.dependsOn ?? [] }
    }

    static func newTasksProblem(_ drafts: [NewTaskDraft], existing: [String]) -> String? {
        if drafts.isEmpty { return "Add at least one task summary." }
        for (index, task) in drafts.enumerated() {
            if isBlank(task.title) { return "Name task \(index + 1)." }
            let name = task.title.trimmingCharacters(in: .whitespacesAndNewlines)
            if task.dependsOn.count > mostPrerequisites || Set(task.dependsOn).count != task.dependsOn.count {
                return "\(name) needs no more than three different dependencies."
            }
            for other in task.dependsOn {
                let isDraft = drafts.contains { $0.id == other }
                if !isDraft, !existing.contains(other) { return "\(name) refers to a task that is no longer in this draft." }
                if isDraft, waits(drafts, other, for: task.id) { return "\(name): Would create a cycle" }
            }
            if !task.type.isComplete { return "\(name) needs a status command or web address, and a state that finishes it." }
        }
        return nil
    }

    // MARK: Add existing tasks

    /// Why a found task cannot be picked, or nil.
    static func importReason(_ task: WorkflowTaskSearchDto.Choice, members: [String]) -> String? {
        if members.contains(task.id) { return "Already in this workflow" }
        if task.workflowId != nil { return "Already in another workflow" }
        if task.isRoot { return "Project objectives cannot join a workflow" }
        return switch task.status {
        case "in_progress", "needs_verification": "Wait for the current work and review to end"
        case "cancelled": "Retry this task before adding it"
        default: nil
        }
    }

    static func importNote(_ task: WorkflowTaskSearchDto.Choice, members: [String]) -> String {
        if task.status == "unknown" { return "Details unavailable; this selection is kept" }
        return importReason(task, members: members)
            ?? (task.status == "completed" ? "Review its saved result before adding" : "Will stay held until explicitly released")
    }

    /// The acceptance of a finished task. It is for exactly the result that the person read.
    struct ImportReview: Equatable, Sendable {
        var source: String
        var why = ""
        var accepted = false
    }

    static func importSource(_ t: WorkflowPreviewDto.ImportTask) -> String {
        [t.resultDigest, t.resultText, t.definitionOfDone, t.description, t.completedAt, t.resultByAgentId]
            .map { $0 ?? "null" }.joined(separator: "\u{0}")
    }

    /// The saved result can be read and named.
    static func hasResult(_ t: WorkflowPreviewDto.ImportTask) -> Bool {
        t.eligible && t.resultText != nil && t.resultDigest?.wholeMatch(of: /[a-f0-9]{64}/) != nil
    }

    /// The acceptances that the save can name.
    static func importAccepted(_ preview: WorkflowPreviewDto, _ reviews: [String: ImportReview]) -> [String: (digest: String, why: String)] {
        var accepted: [String: (digest: String, why: String)] = [:]
        for task in preview.taskImpacts where task.requiresAcceptance {
            guard let digest = task.resultDigest, task.resultText != nil, digest.wholeMatch(of: /[a-f0-9]{64}/) != nil,
                  let review = reviews[task.id], review.accepted, review.source == importSource(task), !isBlank(review.why) else { continue }
            accepted[task.id] = (digest, review.why.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return accepted
    }

    /// The start choices that the preview does not allow.
    static func deadReleases(_ release: [String], _ preview: WorkflowPreviewDto?, picked: [String], canRelease: Bool) -> [String] {
        release.filter { id in
            !canRelease || !picked.contains(id) || preview?.taskImpacts.contains { $0.id == id && $0.eligible && $0.releasable } != true
        }
    }

    /// Why the tasks cannot be added now, or nil.
    static func importProblem(_ preview: WorkflowPreviewDto?, picked: [String], reviews: [String: ImportReview], dead: [String]) -> String? {
        guard let preview else { return "Review the selected tasks first." }
        if !preview.blockers.isEmpty { return preview.blockers.map(\.message).joined(separator: "\n") }
        if preview.requiredTaskIds.contains(where: { !picked.contains($0) }) { return "Include the whole connected group, then review again." }
        if preview.taskImpacts.contains(where: { !$0.eligible }) { return "Some selected tasks cannot be added." }
        let accepted = importAccepted(preview, reviews)
        if preview.taskImpacts.contains(where: { $0.requiresAcceptance && accepted[$0.id] == nil }) {
            return "Review and accept each finished result before adding it."
        }
        return dead.isEmpty ? nil : "Remove the start choices that are no longer available."
    }

    static func importState(_ t: WorkflowPreviewDto.ImportTask) -> String {
        (!t.eligible ? "Cannot be added" : t.preparationState == "draft" ? "Draft" : "Prepared") + (t.startHold ? " · Awaiting release" : "")
    }

    static func count(_ n: Int, _ noun: String) -> String { "\(n) \(noun)\(n == 1 ? "" : "s")" }
}

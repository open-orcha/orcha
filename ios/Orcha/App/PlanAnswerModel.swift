import Accessibility
import Foundation
import Observation

/// The answer to one plan or to finished work, from its sheet. The sheet says why the answer was not
/// saved and keeps the typed text. When the person closed the sheet before that, the screen under it says it.
@MainActor
@Observable
final class PlanAnswerModel {
    private(set) var sending = false
    /// Why the answer was not saved.
    private(set) var error: String?
    /// The sheet is not on the screen any more.
    @ObservationIgnored var closed = false

    /// `page` is the page of the workflow that the plan was opened from. `late` says the reason on a screen
    /// that does not show the error of the app. True when the answer is saved.
    func send(_ task: TaskDto, approve: Bool, reason: String?, on page: WorkflowPageModel?, in model: AppModel,
              late: ((String) -> Void)? = nil) async -> Bool {
        sending = true
        error = nil
        defer { sending = false }
        if let page {
            error = await model.decidePlan(task, approve: approve, reason: reason, on: page)
            if closed, let error { page.saves.refuse(error) }
            return error == nil
        }
        if await model.decidePlan(task, approve: approve, reason: reason) { return true }
        return refused(in: model, late: late)
    }

    /// Accept or send back the finished work of a task that is in no workflow.
    func verify(_ task: TaskDto, approve: Bool, feedback: String?, in model: AppModel,
                late: ((String) -> Void)? = nil) async -> Bool {
        sending = true
        error = nil
        defer { sending = false }
        if await model.verifyTask(task.id, approve: approve, feedback: feedback) { return true }
        return refused(in: model, late: late)
    }

    private func refused(in model: AppModel, late: ((String) -> Void)?) -> Bool {
        let reason = model.error ?? WorkflowApiError.connection
        error = reason
        model.error = nil
        if closed {
            if let late { late(reason) } else { model.error = reason }
            AccessibilityNotification.Announcement(reason).post()
        }
        return false
    }
}

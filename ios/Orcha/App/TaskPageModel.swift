import Foundation
import Observation

/// What the task page reads for itself: the routine made from this task, the tasks it waits for, and
/// who approved the plan and the finished work. Only the newest read counts; an answer that comes late is dropped.
@MainActor @Observable
final class TaskPageModel {
    private(set) var routine: RoutineDto?
    /// The tasks that this task waits for. The task list does not carry them.
    private(set) var dependsOn: [UpstreamTaskDto] = []
    /// Nil until the person reads the history.
    private(set) var approvals: [TaskApprovalDto]?
    private(set) var approvalsReading = false
    private(set) var approvalsFailure: String?

    /// The address and the person the page was read for.
    @ObservationIgnored private var reader: [String?] = []
    @ObservationIgnored private var routineRead = 0
    @ObservationIgnored private var dependsOnRead = 0
    @ObservationIgnored private var approvalsRead = 0

    /// The routines that are on come first. A failed read keeps what is on the page.
    func readRoutine(_ api: OrchaApiClient, base: String, cid: String, taskId: String) async {
        routineRead += 1
        let mine = routineRead
        guard let found = try? await api.routines(base, cid, fromTask: taskId), mine == routineRead else { return }
        routine = found.first
    }

    /// A failed read keeps what is on the page.
    func readDependsOn(_ api: OrchaApiClient, base: String, taskId: String) async {
        dependsOnRead += 1
        let mine = dependsOnRead
        guard let found = try? await api.closeImplications(base, taskId), mine == dependsOnRead else { return }
        dependsOn = found.upstreamTasks
    }

    func readApprovals(_ api: OrchaApiClient, base: String, taskId: String) async {
        approvalsRead += 1
        let mine = approvalsRead
        approvalsReading = true
        approvalsFailure = nil
        do {
            let found = try await api.taskApprovals(base, taskId).approvals
            guard mine == approvalsRead else { return }
            approvals = found
        } catch {
            guard mine == approvalsRead else { return }
            approvalsFailure = InboxErrorText.describe(error)
        }
        approvalsReading = false
    }

    /// Another person or another address: what was read before does not count.
    func open(as reader: [String?]) {
        guard reader != self.reader else { return }
        self.reader = reader
        routineRead += 1
        dependsOnRead += 1
        approvalsRead += 1
        routine = nil
        dependsOn = []
        approvals = nil
        approvalsReading = false
        approvalsFailure = nil
    }
}

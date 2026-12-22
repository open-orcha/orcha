import Foundation
import Observation

/// Settings › New tasks: the saved values, the change on its way, and the two questions a
/// change can lead to. A switch shows the asked value while a change is open, and goes back
/// to the saved one when the change fails or the person cancels the question.
@MainActor
@Observable
final class NewTasksModel {
    struct QaAgentQuestion: Identifiable, Equatable {
        let id = UUID()
        let change: TaskDefaultsChange
    }

    let cid: String?
    private(set) var saved: TaskDefaultsDto?
    private(set) var loadError: String?
    private(set) var actionError: String?
    private(set) var busy = false
    private(set) var pending: TaskDefaultsChange?
    /// "New tasks only" or "Also N open tasks": how many are open.
    private(set) var openTasksQuestion: Int?
    private(set) var qaAgentQuestion: QaAgentQuestion?
    var roundsDraft = 3
    /// Goes up with each save: an answer to an older load must not replace a newer saved value.
    private var saves = 0

    init(cid: String? = nil) { self.cid = cid }

    /// Nothing to show: not loaded yet, or an older server (404).
    var hidden: Bool { saved == nil && loadError == nil }
    var autonomyOn: Bool { pending?.autonomy ?? saved?.autonomyOn ?? false }
    var sendToQaOn: Bool { pending?.sendToQa ?? saved?.sendToQaOn ?? false }

    func load(_ fetch: () async throws -> TaskDefaultsDto) async {
        let asked = saves
        do {
            let value = try await fetch()
            if asked == saves { land(value) }
            loadError = nil
        } catch let error as OrchaApiError where error.status == 404 {
            saved = nil
            loadError = nil
        } catch is CancellationError {
        } catch let error as URLError where error.code == .cancelled {
        } catch {
            loadError = InboxErrorText.describe(error)
        }
    }

    /// The change to save now, or nil when the person must answer about the open tasks first.
    func askAutonomy(_ on: Bool) -> TaskDefaultsChange? {
        guard let saved, !busy else { return nil }
        let change = TaskAutonomyUx.autonomyChange(on, now: saved)
        if !on, saved.openAutonomousTasks > 0 {
            actionError = nil
            pending = change
            openTasksQuestion = saved.openAutonomousTasks
            return nil
        }
        return change
    }

    @discardableResult
    func save(_ change: TaskDefaultsChange, put: (TaskDefaultsChange) async throws -> TaskDefaultsDto) async -> Bool {
        guard !busy else { return false }
        busy = true
        saves += 1
        pending = change
        openTasksQuestion = nil
        qaAgentQuestion = nil
        actionError = nil
        defer { busy = false }
        do {
            land(try await put(change))
            pending = nil
            return true
        } catch {
            if TaskAutonomyUx.needsQaAgent(error) {
                qaAgentQuestion = QaAgentQuestion(change: change)
            } else {
                pending = nil
                roundsDraft = saved?.maxFailedQaRounds ?? roundsDraft
                actionError = InboxErrorText.describe(error)
            }
            return false
        }
    }

    /// The person closed a question without an answer.
    func cancelQuestion() {
        guard !busy else { return }
        openTasksQuestion = nil
        qaAgentQuestion = nil
        pending = nil
    }

    private func land(_ value: TaskDefaultsDto) {
        saved = value
        roundsDraft = value.maxFailedQaRounds
    }
}

import Foundation
import Observation

/// The changes to workflows of the open project (Android: the write part of `WorkflowsController`
/// and `WorkflowsRepository.send`). One save runs at a time. A save that got no reply holds back all
/// other changes until the person checks the saved result or sends the same request again.
@MainActor
@Observable
final class WorkflowSaves {
    enum Operation: Equatable {
        case sending(String)
        /// No reply: the change can be saved or not.
        case unclear(String, message: String, write: WorkflowWrite)
        case refused(String)
    }

    /// The text after a save. With `restore`, the id of a hidden workflow, it has a Restore button.
    struct Message: Equatable {
        let text: String
        let restore: String?

        init(_ text: String, restore: String? = nil) {
            self.text = text
            self.restore = restore
        }
    }

    struct Notice: Equatable, Identifiable {
        let id: Int
        let message: Message
        var text: String { message.text }
    }

    private(set) var operation: Operation?
    /// A short text over the page: what was saved, or why the sheet stays open.
    private(set) var notice: Notice?

    /// How many changes the server refused because the workflow or its task is newer than what the
    /// person checked. A check from before such a refusal does not count any more.
    private(set) var outdated = 0

    /// A save is on its way or unclear: nothing else can change.
    var busy: Bool {
        switch operation {
        case .sending, .unclear: true
        case .refused, nil: false
        }
    }

    @ObservationIgnored private let api: OrchaApiClient
    @ObservationIgnored private let saved: @MainActor (WorkflowDto) -> Void
    @ObservationIgnored private var project: StoredContainer?
    /// Goes up with each other project or person: an answer for the one before is dropped.
    /// Another project or person: a change that is not sent yet belongs to the old one.
    @ObservationIgnored private(set) var session = 0
    @ObservationIgnored private var notices = 0

    /// How many saves came back, and the last answer for each workflow.
    @ObservationIgnored private(set) var count = 0
    @ObservationIgnored private var answers: [String: (number: Int, workflow: WorkflowDto)] = [:]

    private static let savedLater = Message("Saved")
    static let noHuman = "Choose a current human member of this project to change workflows."
    static let noReply = "We did not get a reply. Check saved result, or retry the same request."
    static let nothingSaved = "Embodent has no saved result for this change yet. Retry the same request, or refresh."
    static let stillSaving = Message("Still saving — keep this sheet open.")
    static let stillSavingScreen = Message("Still saving — keep this screen open.")

    /// `saved` gets the workflow after each change.
    init(api: OrchaApiClient, saved: @escaping @MainActor (WorkflowDto) -> Void) {
        self.api = api
        self.saved = saved
    }

    func open(_ next: StoredContainer) {
        let same = project?.id == next.id && project?.humanAgentId == next.humanAgentId
        project = next
        guard !same else { return }
        session += 1
        operation = nil
        notice = nil
    }

    /// Sends one change. `done` runs when the server saved it at once (`made` also gets the workflow), `refused` when it did not save it.
    func send(_ write: WorkflowWrite, label: String, notice: Message?, refused: @escaping @MainActor (WorkflowApiError) -> Void = { _ in },
              made: @escaping @MainActor (WorkflowDto) -> Void = { _ in }, done: @escaping @MainActor () -> Void = {}) {
        guard !busy, let project else { return }
        guard let actor = project.humanAgentId else {
            operation = .refused(Self.noHuman)
            return
        }
        operation = .sending(label)
        run { [self] in
            do {
                return .saved(try await api.sendWorkflowWrite(project.baseUrl, write, actor: actor), notice)
            } catch let error as WorkflowApiError where !error.uncertain {
                return .refused(error)
            } catch {
                // First the app looks for the saved result itself.
                if let result = await receipt(write) { return .saved(result, notice) }
                return .open(.unclear(label, message: Self.noReply, write: write))
            }
        } refused: { refused($0) } done: { made($0); done() }
    }

    /// "Check saved result".
    func checkSaved() {
        guard case let .unclear(label, _, write) = operation else { return }
        operation = .sending(label)
        run { [self] in
            if let result = await receipt(write) { return .saved(result, Self.savedLater) }
            return .open(.unclear(label, message: Self.nothingSaved, write: write))
        }
    }

    /// "Retry same request": the same write with the same key.
    func retrySame() {
        guard case let .unclear(label, _, write) = operation else { return }
        operation = nil
        send(write, label: label, notice: Self.savedLater)
    }

    func dismiss() {
        if case .refused = operation { operation = nil }
    }

    /// Says why an answer that is not a change of the workflow was not saved. A change that is on its way stays.
    func refuse(_ message: String) {
        if busy { say(.init(message)) } else { operation = .refused(message) }
    }

    func say(_ message: Message) {
        notices += 1
        notice = Notice(id: notices, message: message)
    }

    /// The notice was on the screen long enough. A newer one stays.
    func clear(_ shown: Notice) {
        if notice == shown { notice = nil }
    }

    /// The copy to show for a read that was asked when `asked` saves had come back: a save that came
    /// back after that is newer than the read, unless the read has a later revision: then another
    /// person changed the workflow after the save.
    func newest(_ read: WorkflowDto, asked: Int) -> WorkflowDto {
        guard let answer = answers[read.id], answer.number > asked,
              answer.workflow.revision >= read.revision else { return read }
        return answer.workflow
    }

    private enum Outcome {
        case saved(WorkflowDto, Message?)
        case refused(WorkflowApiError)
        case open(Operation)
    }

    /// In its own task: a sheet or a page that goes away does not stop a save.
    private func run(_ work: @escaping @MainActor () async -> Outcome, refused: @escaping @MainActor (WorkflowApiError) -> Void = { _ in },
                     done: @escaping @MainActor (WorkflowDto) -> Void = { _ in }) {
        let mine = session
        Task {
            let outcome = await work()
            guard mine == session else { return }
            switch outcome {
            case let .open(next): operation = next
            case let .refused(error):
                operation = .refused(error.message)
                if ["revision_changed", "work_revision_changed"].contains(error.code) { outdated += 1 }
                refused(error)
            case let .saved(workflow, message):
                count += 1
                answers[workflow.id] = (count, workflow)
                operation = nil
                saved(workflow)
                if let message { say(message) }
                done(workflow)
            }
        }
    }

    /// The saved result, or nil when there is none or it cannot be read. It asks on the address that
    /// the project has now.
    private func receipt(_ write: WorkflowWrite) async -> WorkflowDto? {
        guard let project, let actor = project.humanAgentId else { return nil }
        let receipt = try? await api.workflowReceipt(project.baseUrl, project.id, write, actor: actor)
        return receipt?.status == "saved" ? receipt?.result : nil
    }
}

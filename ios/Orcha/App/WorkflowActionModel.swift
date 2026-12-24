import Foundation
import Observation

/// One open action sheet (Android: `WorkflowActionSheet` and `WorkflowMenuSheet`). The person
/// checks the action against the newest workflow, then confirms it. Every try of one sheet has the
/// same key, so the server saves the change only one time.
@MainActor
@Observable
final class WorkflowActionModel {
    let action: WorkflowUx.MenuAction
    let page: WorkflowPageModel

    var reason = "" {
        didSet {
            let scalars = reason.unicodeScalars
            if scalars.count > Self.textLimit { reason = String(scalars.prefix(Self.textLimit)) }
        }
    }
    private(set) var checking = false
    private(set) var checkError: String?
    private var passed: (revision: Int, outdated: Int)?

    @ObservationIgnored private let key = WorkflowWrite.newKey()

    /// The server counts code points: one flag or family emoji is more than one.
    static let textLimit = 4000

    init(_ action: WorkflowUx.MenuAction, page: WorkflowPageModel) {
        self.action = action
        self.page = page
    }

    var title: String { action.label }
    private var saves: WorkflowSaves { page.saves }

    /// The sheet stays open while its save is on its way or unclear.
    var locked: Bool { saves.busy }
    var canCheck: Bool { !checking && !locked }
    var canConfirm: Bool { hint == nil && !locked }

    /// Why the confirm button is off, or nil.
    var hint: String? {
        if page.stale { return "Refresh the workflow before making changes." }
        if !checked { return "Run the check first." }
        return serverReason
    }

    /// The revision for which the last check passed. The change names it, so the server refuses the
    /// change when the workflow is newer than what the person checked. Then a new check is needed.
    var checkedRevision: Int? { passed.flatMap { $0.outdated == saves.outdated ? $0.revision : nil } }
    var checked: Bool { checkedRevision != nil }
    var checkedNote: String? { checkedRevision.map { "Checked against revision \($0)." } }

    private var serverReason: String? {
        page.detail.flatMap { WorkflowUx.menuReason($0, action, hasHuman: page.hasHuman) }
    }

    /// Reads the workflow again and asks if the action is still possible.
    func check() async {
        guard canCheck else { return }
        checking = true
        checkError = nil
        passed = nil
        await Task {
            do {
                try await page.readForCheck()
                checkError = serverReason
                if checkError == nil, let now = page.detail { passed = (now.revision, saves.outdated) }
            } catch {
                checkError = WorkflowPageModel.message(error)
            }
        }.value
        checking = false
    }

    func confirm() {
        guard canConfirm, let revision = checkedRevision else { return }
        saves.send(.workflow(page.id, action.rawValue, revision: revision, key: key, reason: reason),
                   label: title, notice: "\(title) saved") { [self] in close() }
    }

    func close() { page.sheet = nil }
}

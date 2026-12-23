import Foundation
import Observation

/// What the sheet of one workflow task reads by itself: the round, the saved evidence and the
/// thread. The rest of the sheet draws from the workflow of the page.
@MainActor
@Observable
final class WorkflowTaskModel: Identifiable {
    let id: String
    let page: WorkflowPageModel
    @ObservationIgnored private let api: OrchaApiClient

    private(set) var round: WorkflowRoundContextDto.Group?
    private(set) var evidence: WorkflowEvidencePageDto?
    /// The last read of the evidence failed; the sets of the read before it stay.
    private(set) var evidenceError: String?
    /// nil until the thread is read.
    private(set) var messages: [TaskMessageDto]?

    var draft = "" { didSet { if draft.count > Self.draftLimit { draft = String(draft.prefix(Self.draftLimit)) } } }
    private(set) var sending = false
    private(set) var sendFailed = false

    static let draftLimit = 4000

    /// Goes up with each read of the evidence; an answer of an older read is dropped.
    @ObservationIgnored private var reads = 0
    @ObservationIgnored private var loadingEarlier = false

    init(id: String, page: WorkflowPageModel, api: OrchaApiClient) {
        self.id = id
        self.page = page
        self.api = api
    }

    /// The task in the newest workflow of the page; nil when it is not in it any more.
    var task: WorkflowTaskDto? { page.detail?.tasks.first { $0.id == id } }

    var canSend: Bool { !sending && !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    /// Every read runs in its own task, so a sheet that closes does not turn it into an error.
    func readEvidence() async { await Task { await loadEvidence() }.value }

    /// Refresh on the evidence banner: the workflow, then the evidence.
    func refresh() async {
        await page.refresh()
        await readEvidence()
    }

    private func loadEvidence() async {
        guard let project = page.project, let task else { return }
        reads += 1
        let mine = reads
        if task.repeatGroupId != nil || !task.outcomes.isEmpty,
           let context = try? await api.workflowRoundContext(project.baseUrl, id, actor: project.humanAgentId),
           mine == reads {
            round = context.group
        }
        do {
            let fresh = try await api.workflowEvidence(project.baseUrl, page.id, id, actor: project.humanAgentId)
            guard mine == reads else { return }
            evidence = fresh
            evidenceError = nil
        } catch {
            guard mine == reads else { return }
            evidenceError = WorkflowPageModel.message(error)
        }
    }

    /// Adds the earlier page under the sets on the screen. A load that fails changes nothing.
    func loadEarlierEvidence() async {
        guard let project = page.project, let before = evidence?.nextBeforeRevision, !loadingEarlier else { return }
        loadingEarlier = true
        let mine = reads
        let more = try? await api.workflowEvidence(project.baseUrl, page.id, id, actor: project.humanAgentId, before: before)
        loadingEarlier = false
        guard let more, mine == reads, let now = evidence else { return }
        let known = Set(now.sets.map(\.id))
        evidence?.sets += more.sets.filter { !known.contains($0.id) }
        evidence?.nextBeforeRevision = more.nextBeforeRevision
    }

    func readThread() async {
        guard let project = page.project else { return }
        let read = await Task { try? await api.taskMessages(project.baseUrl, id, limit: 20).messages }.value
        if let read { messages = read }
    }

    /// Posts the draft as the paired person. A draft that could not be sent stays in the field.
    func send() async {
        guard canSend, let project = page.project, let actor = project.humanAgentId else { return }
        let sent = draft
        sending = true
        sendFailed = false
        do {
            try await api.postTaskMessage(project.baseUrl, id, actor: actor,
                                          body: sent.trimmingCharacters(in: .whitespacesAndNewlines))
            if draft == sent { draft = "" }
        } catch {
            sendFailed = true
        }
        sending = false
        if !sendFailed { await readThread() }
    }
}

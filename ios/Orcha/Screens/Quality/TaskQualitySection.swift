import SwiftUI

/// The task page's Quality section (board `task-qa`), after Deliverables: the latest QA
/// request (kind · platform · round, status, findings and pass / fail tally) and, when
/// there are any, "N drafted scenarios · To review". A task without QA has no section.
/// Loads only while the task page is open (R4).
struct TaskQualitySection: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    let taskId: String

    private var cid: String { model.selectedContainer?.id ?? "" }
    private var base: String { model.selectedContainer?.baseUrl ?? "" }
    private var res: QaResource<QaTaskDto> { model.qa.state(cid).taskQa[taskId] ?? QaResource() }

    var body: some View {
        Group {
            if let qa = res.shownValue {
                if !qa.isEmpty {
                    LSection("Quality") {
                        VStack(alignment: .leading, spacing: LSpace.s) {
                            if res.isOffline {
                                QaOfflineBanner(text: QaUx.offlineBanner("task")) { reload() }
                                QaStaleLine(loadedAt: res.loadedAt, offline: true)
                            }
                            rows(qa)
                        }
                    }
                }
            } else if res.error == .notFound || res.error == .signIn {
                // An older Orcha without Quality, or the sign-in ended (the page says so).
                EmptyView()
            } else if res.error != nil {
                LSection("Quality") {
                    LCard {
                        ViewThatFits(in: .horizontal) {
                            HStack { errorText; Spacer(); tryAgain }
                            VStack(alignment: .leading, spacing: 4) { errorText; tryAgain }
                        }
                    }
                }
            } else {
                LSection("Quality") {
                    LCard {
                        VStack(alignment: .leading, spacing: LSpace.s) {
                            SkeletonBlock(height: 16)
                            SkeletonBlock(height: 12).padding(.trailing, 120)
                        }
                    }
                }
            }
        }
        .qaLoad(id: taskId) { await model.qa.loadTaskQa(base: base, cid: cid, tid: taskId) }
    }

    private func reload() { Task { await model.qa.loadTaskQa(base: base, cid: cid, tid: taskId) } }

    private var errorText: some View {
        Text("Couldn't load QA for this task.").ltype(.body).foregroundStyle(p.text2)
    }

    private var tryAgain: some View {
        LButton("Try again", size: .small) { reload() }.frame(minHeight: 44)
    }

    @ViewBuilder
    private func rows(_ qa: QaTaskDto) -> some View {
        let drafts = qa.scenarios.filter { $0.status == "draft" }
        LCard(padding: 0) {
            VStack(spacing: 0) {
                if let latest = Self.latestRequest(qa.requests) {
                    NavigationLink(value: WorkspaceRoute.qa(.request(rid: latest.id))) {
                        let status = QaUx.requestStatus(latest.status, kind: latest.kind)
                        let title = Self.requestLine(latest)
                        let meta = Self.resultLine(latest, qa)
                        QaListRow(glyph: status.glyph, title: title, lines: meta.isEmpty ? [] : [meta], tag: status,
                                  accessibilityText: (["Quality", title] + [meta, status.word].filter { !$0.isEmpty }).joined(separator: ", "))
                    }
                    .buttonStyle(.lRow)
                } else if let run = qa.sessions.max(by: { ($0.startedAt ?? "") < ($1.startedAt ?? "") }) {
                    NavigationLink(value: WorkspaceRoute.qa(.run(sid: run.id, part: nil, sub: nil))) {
                        QaRunRow(session: run)
                    }
                    .buttonStyle(.lRow)
                }
                if !drafts.isEmpty {
                    LDivider()
                    NavigationLink(value: WorkspaceRoute.qa(.quality(.draftsToReview))) {
                        QaListRow(glyph: "draft", title: QaUx.count(drafts.count, "drafted scenario", "drafted scenarios"),
                                  lines: ["To review"])
                    }
                    .buttonStyle(.lRow)
                }
            }
        }
    }

    /// Latest request first (newest `created_at`).
    static func latestRequest(_ requests: [QaRequestDto]) -> QaRequestDto? {
        requests.max { ($0.createdAt ?? "") < ($1.createdAt ?? "") }
    }

    /// "Check scenarios · iOS · Round 1 of 2"
    static func requestLine(_ r: QaRequestDto) -> String {
        ([QaUx.requestKindWord(r.kind), QaUx.platformWord(r.platform)] + [QaUx.roundWord(r.round, r.maxRounds)].compactMap { $0 })
            .joined(separator: " · ")
    }

    /// "3 findings · 11 pass · 3 fail" from the request's result lines and the task's findings.
    static func resultLine(_ r: QaRequestDto, _ qa: QaTaskDto) -> String {
        var parts: [String] = []
        let findings = r.result?.findingCount ?? qa.findings.filter { $0.status != "dismissed" }.count
        if findings > 0 { parts.append(QaUx.count(findings, "finding", "findings")) }
        if let lines = r.result?.lines, !lines.isEmpty {
            let pass = lines.filter { $0.verdict == "pass" }.count
            let fail = lines.filter { $0.verdict == "fail" }.count
            parts.append("\(pass) pass")
            if fail > 0 { parts.append("\(fail) fail") }
        }
        return parts.joined(separator: " · ")
    }
}

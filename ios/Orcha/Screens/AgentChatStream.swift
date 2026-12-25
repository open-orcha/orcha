import SwiftUI

/// Live chat reply (Android `ConversationLiveReply.kt`, web `LiveTurn` parity, row 316):
/// while a reply is in flight, find the agent's running run and follow its SSE stream
/// (`…/runs/{rid}/stream`): "Working · 12s", the current step, and the reply text as it is
/// written. When the run ends the block freezes as "Worked for …", the durable reply turn
/// is read at once, and the block goes when the reply is in the chat. Another run of the
/// agent (not this chat's) shows its steps only. The reply-watch poll in `AppModel` keeps
/// running underneath as the fallback.
@MainActor
@Observable
final class ChatRunStream {
    private(set) var runId: String?
    /// The run answers this chat. Another run of the agent shows its steps only: its text is no reply.
    private(set) var answersChat = false
    private(set) var startedAt: Date?
    private(set) var endedAt: Date?
    /// The reply as it is written: the streamed narration, chunks joined, capped.
    var text = ""
    /// The latest classified rows of the live run (newest last, capped).
    private(set) var rows: [RunFeedRow] = []
    /// nil while the run is live; its end status after.
    private(set) var endStatus: String?
    /// The last line read: a stream that is opened again goes on after it.
    private(set) var lastSeq = 0
    private var lastDelta = false
    private var doneStatus: String?

    static let maxRows = 4
    /// Max streamed characters kept on screen (the durable turn replaces it anyway).
    static let textCap = 4_000
    /// Runs in the first look: the run for this chat can have a newer one next to it.
    static let firstLook = 3
    /// Looks 2 s apart before the pace drops to 15 s: a first wake can take a minute.
    static let fastLooks = 30

    /// A live (or just-finished) run is on screen: the plain awaiting line hides.
    var showing: Bool { runId != nil }
    var live: Bool { showing && endStatus == nil }

    // MARK: state (Android ChatLiveReplyState)

    func follow(_ run: RunDto, answers: Bool) {
        if runId == run.runId {
            answersChat = answers // the chat can load after its run was found
            return
        }
        reset()
        runId = run.runId
        answersChat = answers
        startedAt = MobileUx.parseInstant(run.startedAt) ?? Date()
    }

    func line(seq: Int, _ line: String) {
        if seq <= lastSeq { return } // sent twice
        lastSeq = seq
        let new = RunFeed.classifyLine(line)
        for row in new {
            if row.type == "narrate", row.label == "narration", row.delta || !Self.blank(row.text) {
                text = String(((row.delta && lastDelta) ? text + row.text : row.text).suffix(Self.textCap))
            }
            lastDelta = row.delta
        }
        // A blank Gemini text chunk still counts: it may carry the space between two chunks.
        let visible = new.filter { ($0.delta || !Self.blank($0.text)) && $0.type != "boot" }
        guard !visible.isEmpty else { return }
        var merged = rows
        RunFeed.append(visible, to: &merged)
        rows = Array(merged.suffix(Self.maxRows))
    }

    func end(_ status: String?, at now: Date = Date()) {
        endStatus = status ?? "exited"
        endedAt = now
    }

    func reset() {
        runId = nil; answersChat = false; startedAt = nil; endedAt = nil; text = ""; rows = []
        endStatus = nil; lastSeq = 0; lastDelta = false; doneStatus = nil
    }

    /// The reply text to show: only for a run that answers this chat while a reply is due.
    func reply(replyDue: Bool) -> String? {
        answersChat && replyDue && !Self.blank(text) ? text : nil
    }

    /// The steps to show: the reply shows in full below, so it is no step.
    func steps(reply: String?) -> [RunFeedRow] {
        guard let reply else { return rows }
        return rows.filter { !($0.type == "narrate" && reply.hasSuffix($0.text)) }
    }

    // MARK: rules

    /// The run to follow: one that answers this chat first, else any running run of the agent.
    static func pickLiveRun(_ runs: [RunDto], conversationId: String?) -> RunDto? {
        let running = runs.filter { $0.status == "running" }
        return running.first { $0.answers(conversationId) } ?? running.first
    }

    /// The run to follow after a look: a running run of this chat first; else the run still on
    /// screen (`held`), also when it ended since its stream dropped; else any running run.
    static func pickRun(_ runs: [RunDto], conversationId: String?, held: String?) -> RunDto? {
        if let mine = runs.first(where: { $0.status == "running" && $0.answers(conversationId) }) { return mine }
        if let held, let same = runs.first(where: { $0.runId == held }) { return same }
        return pickLiveRun(runs, conversationId: conversationId)
    }

    /// The seconds in the header. Live: since the run started. Ended (row 458): since the person's message that
    /// this run answers, the same span as the "Worked for" line of the reply, so the number stays when it lands.
    func seconds(now: Date, askedAt: Date?) -> Int {
        let start = startedAt ?? now
        if live { return max(0, Int(now.timeIntervalSince(start))) }
        let end = endedAt ?? now
        let from = answersChat ? askedAt.flatMap { $0 <= end ? $0 : nil } ?? start : start
        return max(0, Int(end.timeIntervalSince(from).rounded()))
    }

    /// "Working · 12s" while live; "Failed after …", "Stopped after …", else "Worked for …".
    static func headline(endStatus: String?, secs: Int) -> String {
        guard let endStatus else { return "Working · \(elapsedLabel(secs))" }
        switch endStatus {
        case "failed", "error", "crashed", "timeout", "timed_out": return "Failed after \(elapsedLabel(secs))"
        case "stopped", "killed", "cancelled": return "Stopped after \(elapsedLabel(secs))"
        default: return ConversationScreen.workedForLabel(TimeInterval(secs)) ?? "Worked"
        }
    }

    /// Android `AgentInsights.elapsedLabel`: "12s", "3m 4s", "1h 2m".
    static func elapsedLabel(_ secs: Int) -> String {
        if secs < 60 { return "\(max(secs, 0))s" }
        if secs < 3600 { return "\(secs / 60)m \(secs % 60)s" }
        return "\(secs / 3600)h \((secs % 3600) / 60)m"
    }

    /// One line for a step: "Using Bash", "Thinking", or its own words.
    static func stepText(_ row: RunFeedRow) -> String {
        if row.type == "tool" { return "Using \(row.text)" }
        if row.text == "(thinking)" { return "Thinking" }
        return row.text.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces)
    }

    private static func blank(_ s: String) -> Bool { s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    // MARK: loop (Android rememberChatLiveReply)

    /// Runs until cancelled (owned by a `.task(id:)` that flips with "a reply is in flight or
    /// the agent works" and with the chat id). Only while a reply is due does it ask for the
    /// agent's runs: the first look, and each look while a run is on screen, asks for
    /// `firstLook` runs; else for the newest one only (a finished run carries its whole output).
    /// Else the snapshot's `active_run` is enough. A run that answers this chat takes the place
    /// of another one, and after its end it stays until the reply is in the chat.
    /// After a drop the run on screen stays, also when a newer run of the agent started or the
    /// run ended in the meantime: found again by its id, it goes on after its last line (the
    /// stream of an ended run sends the rest and its end).
    func follow(
        model: AppModel,
        agentId: String,
        replyDue: @escaping @MainActor () -> Bool,
        conversationId: @escaping @MainActor () -> String?
    ) async {
        guard let base = model.selectedContainer?.baseUrl else { return }
        var looks = 0
        var endedRun: String? // the snapshot is up to 30 s old and can still name it
        func find(_ limit: Int, keepHeld: Bool = false) async -> RunDto? {
            guard let runs = try? await model.api.agentRuns(base, agentId, limit: limit).runs else { return nil }
            let held = keepHeld && live ? runId : nil
            return Self.pickRun(runs, conversationId: conversationId(), held: held)
        }
        func otherRun() -> RunDto? {
            guard let active = model.snapshot?.agents.first(where: { $0.id == agentId })?.activeRun,
                  active.runId != endedRun else { return nil }
            return RunDto(runId: active.runId, status: "running", wakeEvent: active.wakeEvent, startedAt: active.startedAt)
        }
        while !Task.isCancelled {
            let asked = replyDue()
            if !asked { looks = 0 }
            let found: RunDto?
            if asked {
                found = await find(looks == 0 || live ? Self.firstLook : 1, keepHeld: true)
                looks += 1
            } else {
                found = otherRun()
            }
            guard let run = found else {
                try? await Task.sleep(for: .seconds(asked ? (looks <= Self.fastLooks ? 2 : 15) : 1))
                continue
            }
            let answers = asked && run.answers(conversationId())
            follow(run, answers: answers)
            doneStatus = nil
            await withTaskGroup(of: Void.self) { group in
                group.addTask { @MainActor in
                    do {
                        for try await event in model.api.runStream(base, agentId, run.runId, afterSeq: self.lastSeq) {
                            switch event {
                            case let .line(seq, text): self.line(seq: seq, text)
                            case let .done(_, status): self.doneStatus = status
                            }
                        }
                    } catch {
                        // Dropped: find the run again shortly.
                    }
                }
                if !answers {
                    // Following another run while a reply is due: switch when this chat's run starts.
                    group.addTask { @MainActor in
                        while !Task.isCancelled {
                            if replyDue(), await find(1)?.answers(conversationId()) == true { return }
                            try? await Task.sleep(for: .seconds(3))
                        }
                    }
                }
                await group.next()
                group.cancelAll()
            }
            if Task.isCancelled { return }
            guard let status = doneStatus else {
                try? await Task.sleep(for: .seconds(1)) // dropped, or this chat's run started
                continue
            }
            if status == "stream_timeout" { continue } // the server's 30-min cap: reopen
            end(status)
            endedRun = run.runId
            looks = 0
            if answers {
                await settle(model: model, agentId: agentId)
                while replyDue(), !Task.isCancelled { try? await Task.sleep(for: .seconds(1)) }
            }
            reset()
            try? await Task.sleep(for: .seconds(2))
        }
    }

    /// The run ended: its reply turn is posted as it finishes — read it now, and a few
    /// more times over ~5 s in case it lands a beat later.
    private func settle(model: AppModel, agentId: String) async {
        for _ in 0..<5 where !Task.isCancelled {
            let before = model.turns.last?.seq
            await model.refreshConversationDelta(agentId, quiet: true)
            if model.turns.last?.seq != before { return }
            try? await Task.sleep(for: .seconds(1))
        }
    }
}

/// The live reply block (Android `ChatLiveReplyBlock`): avatar, name, clock and
/// "Working · 12s" (then "Worked for …"); while live the current step and the older steps;
/// the reply text as it is written, as Markdown.
struct ChatLiveReplyBlock<Reply: View>: View {
    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let stream: ChatRunStream
    let alias: String
    let replyDue: Bool
    /// When the person sent the message that waits for this reply.
    var askedAt: Date?
    @ViewBuilder let replyView: (String) -> Reply
    @State private var pulse = false

    var body: some View {
        let reply = stream.reply(replyDue: replyDue)
        let steps = stream.steps(reply: reply)
        VStack(alignment: .leading, spacing: 6) {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                header(now: context.date)
            }
            if stream.live, let current = steps.last {
                Text(ChatRunStream.stepText(current))
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                    .lineLimit(2)
                ChatLiveSteps(rows: steps)
            }
            if let reply { replyView(reply) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
    }

    private func header(now: Date) -> some View {
        let headline = ChatRunStream.headline(endStatus: stream.endStatus, secs: stream.seconds(now: now, askedAt: askedAt))
        return HStack(spacing: LSpace.s) {
            LAvatar(name: alias, isAI: true, size: 20, status: stream.live ? "working" : nil)
                .accessibilityHidden(true)
            Text(alias).ltype(.bodyEmph).foregroundStyle(p.text)
            Image(systemName: "clock")
                .font(.system(size: 12))
                .foregroundStyle(p.faint)
                .accessibilityHidden(true)
            Text(headline)
                .ltype(.meta)
                .foregroundStyle(stream.live ? p.accent : p.faint)
                .opacity(stream.live && !reduceMotion && pulse ? 0.45 : 1)
                .onAppear {
                    guard !reduceMotion else { return }
                    withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) { pulse = true }
                }
        }
        .accessibilityElement(children: .combine)
    }
}

/// The streamed steps before the newest one (older ones above, faded).
struct ChatLiveSteps: View {
    @Environment(\.palette) private var p
    let rows: [RunFeedRow]

    var body: some View {
        if rows.count > 1 {
            VStack(alignment: .leading, spacing: 3) {
                ForEach(Array(rows.dropLast().enumerated()), id: \.offset) { _, row in
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Image(systemName: icon(row.type))
                            .font(.system(size: 9, weight: .semibold))
                            .accessibilityHidden(true)
                        Text(ChatRunStream.stepText(row))
                            .ltype(.micro)
                            .lineLimit(1)
                    }
                    .foregroundStyle(p.faint)
                }
            }
            .padding(.leading, 26)
            .accessibilityElement(children: .combine)
            .accessibilityLabel("Recent steps")
        }
    }

    private func icon(_ type: String) -> String {
        switch type {
        case "tool": "wrench.and.screwdriver"
        case "think": "brain"
        case "result": "checkmark"
        case "error", "warning": "exclamationmark.triangle"
        default: "text.bubble"
        }
    }
}

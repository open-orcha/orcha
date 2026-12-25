import Foundation
import Testing
@testable import Orcha

/// Row 316 (parity 6, PR c): the live reply block, Android `ConversationLiveReply.kt`.

@MainActor @Suite struct ChatLiveReplyRuleTests {
    private func run(_ id: String, _ status: String = "running", lane: String? = nil, conv: String? = nil, wake: String? = nil) -> RunDto {
        var run = RunDto(runId: id, status: status, wakeEvent: wake)
        run.lane = lane
        run.conversationId = conv
        return run
    }

    /// The narration line of a Claude run, as the stream sends it.
    static func says(_ text: String) -> String {
        #"{"type":"assistant","message":{"content":[{"type":"text","text":"\#(text)"}]}}"#
    }

    /// A Gemini text chunk.
    static func chunk(_ text: String) -> String {
        #"{"type":"message","role":"assistant","content":"\#(text)","delta":true}"#
    }

    static func tool(_ name: String) -> String {
        #"{"type":"assistant","message":{"content":[{"type":"tool_use","name":"\#(name)","input":{}}]}}"#
    }

    @Test func aRunAnswersTheChatByItsIdThenByItsLane() {
        #expect(run("r", conv: "c1").answers("c1"))
        #expect(!run("r", conv: "c1").answers("c2"))
        #expect(!run("r", conv: "c1").answers(nil)) // the chat is not loaded yet
        #expect(run("r", lane: "conversation").answers("c1"))
        #expect(run("r", wake: "conversation_turn").answers(nil))
        #expect(!run("r", lane: "task", wake: "task_assigned").answers("c1"))
    }

    @Test func theRunsListCarriesTheLaneAndTheChat() throws {
        let json = #"{"runs":[{"run_id":"r1","status":"running","lane":"conversation","conversation_id":"c1","started_at":"2026-12-25T10:00:00Z"}]}"#
        let runs = try JSONDecoder().decode(RunsResponse.self, from: Data(json.utf8)).runs
        #expect(runs.first?.lane == "conversation")
        #expect(runs.first?.conversationId == "c1")
        #expect(runs.first?.answers("c1") == true)
    }

    @Test func theRunOfThisChatGoesFirstElseAnyRunningRun() {
        let runs = [run("old", "exited", conv: "c1"), run("task", lane: "task"), run("chat", conv: "c1")]
        #expect(ChatRunStream.pickLiveRun(runs, conversationId: "c1")?.runId == "chat")
        #expect(ChatRunStream.pickLiveRun(runs, conversationId: "c2")?.runId == "task")
        #expect(ChatRunStream.pickLiveRun([run("old", "exited")], conversationId: "c1") == nil)
    }

    @Test func theHeadlineSaysHowLongAndHowItEnded() {
        #expect(ChatRunStream.headline(endStatus: nil, secs: 12) == "Working · 12s")
        #expect(ChatRunStream.headline(endStatus: nil, secs: 184) == "Working · 3m 4s")
        #expect(ChatRunStream.headline(endStatus: nil, secs: 3_720) == "Working · 1h 2m")
        #expect(ChatRunStream.headline(endStatus: "failed", secs: 5) == "Failed after 5s")
        #expect(ChatRunStream.headline(endStatus: "timed_out", secs: 65) == "Failed after 1m 5s")
        #expect(ChatRunStream.headline(endStatus: "cancelled", secs: 30) == "Stopped after 30s")
        #expect(ChatRunStream.headline(endStatus: "exited", secs: 47) == "Worked for 47 sec")
        #expect(ChatRunStream.headline(endStatus: "exited", secs: 0) == "Worked")
    }

    @Test func aStepIsOneLine() {
        #expect(ChatRunStream.stepText(RunFeedRow(type: "tool", label: "Bash", text: "Bash")) == "Using Bash")
        #expect(ChatRunStream.stepText(RunFeedRow(type: "think", label: "thinking", text: "(thinking)")) == "Thinking")
        #expect(ChatRunStream.stepText(RunFeedRow(type: "narrate", label: "narration", text: " Two\nlines ")) == "Two lines")
    }

    @Test func theReplyIsTheNewestNarrationAndChunksJoin() {
        let stream = ChatRunStream()
        stream.follow(run("r1", conv: "c1"), answers: true)
        stream.line(seq: 1, Self.says("Looking at the beds."))
        stream.line(seq: 2, Self.tool("Read"))
        stream.line(seq: 3, Self.says("Bed 4 needs water."))
        #expect(stream.text == "Bed 4 needs water.")
        stream.line(seq: 4, Self.chunk("Water "))
        stream.line(seq: 5, Self.chunk("it today."))
        #expect(stream.text == "Water it today.")
        stream.line(seq: 5, Self.chunk("it today.")) // sent twice: the stream was opened again
        #expect(stream.text == "Water it today.")
        #expect(stream.lastSeq == 5)
    }

    @Test func theReplyTextIsCapped() {
        let stream = ChatRunStream()
        stream.follow(run("r1"), answers: true)
        stream.line(seq: 1, Self.chunk(String(repeating: "a", count: 3_000)))
        stream.line(seq: 2, Self.chunk(String(repeating: "b", count: 3_000)))
        #expect(stream.text.count == ChatRunStream.textCap)
        #expect(stream.text.hasSuffix("b"))
    }

    @Test func onlyTheLastFourStepsStay() {
        let stream = ChatRunStream()
        stream.follow(run("r1"), answers: true)
        for (i, name) in ["Read", "Grep", "Bash", "Edit", "Write"].enumerated() { stream.line(seq: i + 1, Self.tool(name)) }
        #expect(stream.rows.map(\.text) == ["Grep", "Bash", "Edit", "Write"])
    }

    @Test func theReplyShowsOnlyForThisChatWhileOneIsDue() {
        let stream = ChatRunStream()
        stream.follow(run("r1", conv: "c1"), answers: true)
        stream.line(seq: 1, Self.tool("Read"))
        stream.line(seq: 2, Self.says("Bed 4 needs water."))
        #expect(stream.reply(replyDue: true) == "Bed 4 needs water.")
        #expect(stream.reply(replyDue: false) == nil)
        // The reply shows in full: it is no step.
        #expect(stream.steps(reply: "Bed 4 needs water.").map(\.text) == ["Read"])
        #expect(stream.steps(reply: nil).count == 2)

        let other = ChatRunStream()
        other.follow(run("t1", lane: "task"), answers: false)
        other.line(seq: 1, Self.says("Planning the winter garden."))
        #expect(other.reply(replyDue: true) == nil)
        #expect(other.rows.count == 1)
    }

    @Test func theSameRunFoundAgainKeepsWhatItRead() {
        let stream = ChatRunStream()
        stream.follow(run("r1", conv: "c1"), answers: false)
        stream.line(seq: 1, Self.says("Hi"))
        stream.follow(run("r1", conv: "c1"), answers: true) // the chat loaded after the run was found
        #expect(stream.answersChat && stream.text == "Hi" && stream.lastSeq == 1)
        stream.follow(run("r2"), answers: true)
        #expect(stream.text.isEmpty && stream.lastSeq == 0 && stream.runId == "r2")
    }

    @Test func anEndedRunStopsTheClock() {
        let stream = ChatRunStream()
        stream.follow(run("r1"), answers: true)
        #expect(stream.live)
        stream.end(nil)
        #expect(!stream.live && stream.showing && stream.endStatus == "exited")
        stream.reset()
        #expect(!stream.showing)
    }
}

/// A laptop with agent a1: a chat c1 that waits for its reply, a task run and the chat's run.
final class LiveReplyLaptop: @unchecked Sendable {
    private let lock = NSLock()
    private var streams: [String] // one answer per call of the chat run's stream
    private var replied = false
    private(set) var server: StubServer!

    init(streams: [String]) async throws {
        self.streams = streams
        server = try await StubServer { [weak self] in self?.answer($0) ?? .init(status: 503) }
    }

    static func sse(_ frames: [String]) -> String { frames.map { "data: \($0)\n\n" }.joined() }
    static func line(_ seq: Int, _ text: String) -> String {
        let escaped = String(decoding: try! JSONSerialization.data(withJSONObject: [text], options: [.fragmentsAllowed]), as: UTF8.self)
        return #"{"seq":\#(seq),"line":\#(escaped.dropFirst().dropLast())}"#
    }
    static func done(_ seq: Int, _ status: String) -> String { #"{"seq":\#(seq),"done":true,"status":"\#(status)"}"# }

    func paths(_ prefix: String) -> [String] { server.requests.map(\.path).filter { $0.hasPrefix(prefix) } }

    private func answer(_ request: StubServer.Request) -> StubServer.Response {
        let path = String(request.path.split(separator: "?").first ?? "")
        switch path {
        case "/api/agents/a1/conversation":
            return .init(json: #"{"conversation":{"id":"c1","status":"active"},"turns":[{"id":"t1","seq":1,"role":"human","author_agent_id":"h1","content":"Which bed needs water?"}]}"#)
        case "/api/agents/a1/runs":
            return .init(json: #"{"runs":[{"run_id":"task1","status":"running","lane":"task","started_at":"2026-12-25T10:00:00Z"},{"run_id":"r1","status":"running","lane":"conversation","conversation_id":"c1","started_at":"2026-12-25T10:00:00Z"}]}"#)
        case "/api/agents/a1/runs/r1/stream":
            return .init(json: lock.withLock { streams.count > 1 ? streams.removeFirst() : streams[0] })
        case "/api/conversations/c1/turns":
            let first = lock.withLock { () -> Bool in defer { replied = true }; return !replied }
            return .init(json: first
                ? #"{"turns":[{"id":"t2","seq":2,"role":"agent","author_agent_id":"a1","content":"Bed 4."}]}"#
                : #"{"turns":[]}"#)
        default:
            return .init(status: 404)
        }
    }
}

@MainActor @Suite struct ChatLiveReplyFollowTests {
    private func model(_ base: String) -> AppModel {
        let model = AppModel()
        model.selectedContainer = StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: "h1")
        return model
    }

    private func wait(_ what: Comment, until done: () -> Bool) async throws {
        for _ in 0..<240 where !done() { try await Task.sleep(for: .milliseconds(25)) }
        #expect(done(), what)
    }

    // The chat's own run is followed (not the task run next to it), its reply text shows, and
    // when it ends the reply turn is read at once.
    @Test func theChatsRunIsFollowedAndItsReplyIsReadWhenItEnds() async throws {
        let L = LiveReplyLaptop.self
        let laptop = try await LiveReplyLaptop(streams: [L.sse([
            L.line(1, ChatLiveReplyRuleTests.tool("Read")),
            L.line(2, ChatLiveReplyRuleTests.says("Bed 4.")),
            L.done(3, "exited"),
        ])])
        let model = model(laptop.server.base)
        await model.loadConversation("a1")
        var due = true
        let stream = ChatRunStream()
        let follow = Task { await stream.follow(model: model, agentId: "a1", replyDue: { due }, conversationId: { model.conversation?.id }) }
        defer { follow.cancel() }

        try await wait("the run ended") { stream.endStatus != nil }
        #expect(stream.runId == "r1" && stream.answersChat)
        #expect(stream.reply(replyDue: due) == "Bed 4.")
        #expect(stream.steps(reply: "Bed 4.").map(\.text) == ["Read"])
        #expect(laptop.paths("/api/agents/a1/runs?").first?.contains("limit=3") == true)
        try await wait("the reply turn is read") { model.turns.last?.seq == 2 }
        // The block stays until the reply is in the chat.
        #expect(stream.showing)
        due = false
        try await wait("the block goes") { !stream.showing }
    }

    // A stream that drops is opened again after its last line: no line twice.
    @Test func aDroppedStreamGoesOnAfterItsLastLine() async throws {
        let L = LiveReplyLaptop.self
        let laptop = try await LiveReplyLaptop(streams: [
            L.sse([L.line(1, ChatLiveReplyRuleTests.chunk("Bed ")), L.line(2, ChatLiveReplyRuleTests.chunk("4 "))]),
            L.sse([L.line(2, ChatLiveReplyRuleTests.chunk("4 ")), L.line(3, ChatLiveReplyRuleTests.chunk("today.")), L.done(4, "exited")]),
        ])
        let model = model(laptop.server.base)
        await model.loadConversation("a1")
        let stream = ChatRunStream()
        let follow = Task { await stream.follow(model: model, agentId: "a1", replyDue: { true }, conversationId: { model.conversation?.id }) }
        defer { follow.cancel() }

        try await wait("the run ended") { stream.endStatus != nil }
        #expect(stream.text == "Bed 4 today.")
        #expect(laptop.paths("/api/agents/a1/runs/r1/stream") == ["/api/agents/a1/runs/r1/stream", "/api/agents/a1/runs/r1/stream?after_seq=2"])
    }
}

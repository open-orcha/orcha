import Foundation
import Testing
@testable import Orcha

/// Parity 6, chat (PR c): late answers in the chat, against a real local server.
/// Android rule (PR #520, ChatSendActions.kt): an answer belongs to the chat and the send it was made for.

/// A laptop with two agents, a1 (chat c1) and a2 (chat c2). Any answer can be held back.
final class ChatLaptop: @unchecked Sendable {
    private let lock = NSLock()
    private var gates: [String: DispatchSemaphore] = [:]
    private var failing: Set<String> = []
    private var chats: [String: String] = ["a1": #"{"id":"c1","status":"active"}"#, "a2": #"{"id":"c2","status":"active"}"#]
    private(set) var server: StubServer!

    init() async throws {
        server = try await StubServer { [weak self] in self?.answer($0) ?? .init(status: 503) }
    }

    /// The next answer for this method and path waits until `open`.
    func hold(_ call: String) { lock.withLock { gates[call] = DispatchSemaphore(value: 0) } }
    func open(_ call: String) { lock.withLock { gates.removeValue(forKey: call) }?.signal() }
    /// This method and path answers 500 from now on.
    func fail(_ call: String) { _ = lock.withLock { failing.insert(call) } }
    func heal(_ call: String) { _ = lock.withLock { failing.remove(call) } }
    /// The agent has no conversation yet (a first message starts one).
    func noChat(_ agent: String) { _ = lock.withLock { chats.removeValue(forKey: agent) } }

    func calls(_ call: String) -> Int {
        server.requests.filter { "\($0.method) \($0.path.split(separator: "?").first ?? "")" == call }.count
    }

    private func answer(_ request: StubServer.Request) -> StubServer.Response {
        let path = String(request.path.split(separator: "?").first ?? "")
        let call = "\(request.method) \(path)"
        // The answer is made when the call comes in; a held one goes out only after `open`.
        let response = respond(call, path)
        if let gate = lock.withLock({ gates[call] }) { gate.wait() }
        return response
    }

    private func respond(_ call: String, _ path: String) -> StubServer.Response {
        if lock.withLock({ failing.contains(call) }) { return .init(status: 500, json: #"{"detail":"test failure"}"#) }
        switch call {
        case "GET /api/agents/a1/conversation", "GET /api/agents/a2/conversation":
            let agent = path.split(separator: "/")[2]
            let chat = lock.withLock { chats[String(agent)] }
            let turns = agent == "a2" ? #"[{"id":"t9","seq":4,"role":"agent","content":"Hi from a2"}]"# : "[]"
            return .init(json: #"{"conversation":\#(chat ?? "null"),"turns":\#(chat == nil ? "[]" : turns)}"#)
        case "POST /api/agents/a1/conversations":
            lock.withLock { chats["a1"] = #"{"id":"c1","status":"active"}"# }
            return .init(json: #"{"conversation":{"id":"c1","status":"active"},"turns":[]}"#)
        case "POST /api/conversations/c1/turns", "POST /api/conversations/c2/turns":
            return .init(json: #"{"ok":true}"#)
        default:
            if path.hasPrefix("/api/conversations/") && path.hasSuffix("/turns") { return .init(json: #"{"turns":[]}"#) }
            return .init(status: 404)
        }
    }
}

@MainActor @Suite struct ChatLateAnswerTests {
    private func model(_ base: String) -> AppModel {
        let model = AppModel()
        model.selectedContainer = StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: "h1")
        return model
    }

    private func wait(_ what: Comment, until done: () -> Bool) async throws {
        for _ in 0..<200 where !done() { try await Task.sleep(for: .milliseconds(25)) }
        #expect(done(), what)
    }

    // Row 425: a send to a1 fails after the person opened a2's chat: a2's chat shows no error.
    @Test func aLateSendErrorStaysOutOfAnotherChat() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        await model.loadConversation("a1")
        laptop.fail("POST /api/conversations/c1/turns")
        laptop.hold("POST /api/conversations/c1/turns")
        let send = Task { await model.sendTurn("a1", content: "Water bed 4") }
        try await wait("the send is out") { laptop.calls("POST /api/conversations/c1/turns") == 1 }

        await model.loadConversation("a2")
        #expect(model.conversation?.id == "c2")
        // The person writes to a2 while the answer for a1 is still out.
        laptop.hold("POST /api/conversations/c2/turns")
        let second = Task { await model.sendTurn("a2", content: "Hello a2") }
        try await wait("the second send is out") { laptop.calls("POST /api/conversations/c2/turns") == 1 }
        laptop.open("POST /api/conversations/c1/turns")
        _ = await send.value

        #expect(model.conversation?.id == "c2")
        #expect(model.sendFlow.isSending && !model.sendFlow.isFailed)
        laptop.open("POST /api/conversations/c2/turns")
        #expect(await second.value)
        #expect(!model.sendFlow.isFailed)
    }

    // Row 425: a first message to a1 starts its chat late: a2's chat keeps its own conversation,
    // so the next message goes to a2, not to a1.
    @Test func aLateNewChatIsNotKeptForAnotherAgent() async throws {
        let laptop = try await ChatLaptop()
        laptop.noChat("a1")
        let model = model(laptop.server.base)
        await model.loadConversation("a1")
        #expect(model.conversation == nil)
        laptop.hold("POST /api/agents/a1/conversations")
        let send = Task { await model.sendTurn("a1", content: "Hello") }
        try await wait("the start is out") { laptop.calls("POST /api/agents/a1/conversations") == 1 }

        await model.loadConversation("a2")
        laptop.open("POST /api/agents/a1/conversations")
        _ = await send.value

        #expect(model.conversation?.id == "c2")
        #expect(!model.sendFlow.showsAwaitingReply)
        #expect(await model.sendTurn("a2", content: "Next one"))
        #expect(laptop.calls("POST /api/conversations/c2/turns") == 1)
    }

    // Row 424: the chat is opened again while the first message starts it, and the older load
    // (no conversation yet) answers last: the message stays.
    @Test func anOlderEmptyLoadKeepsTheFirstMessage() async throws {
        let laptop = try await ChatLaptop()
        laptop.noChat("a1")
        let model = model(laptop.server.base)
        await model.loadConversation("a1")
        laptop.hold("GET /api/agents/a1/conversation")
        let reload = Task { await model.loadConversation("a1") }
        try await wait("the load is out") { laptop.calls("GET /api/agents/a1/conversation") == 2 }
        #expect(await model.sendTurn("a1", content: "Hello"))
        #expect(model.conversation?.id == "c1")
        laptop.open("GET /api/agents/a1/conversation")
        await reload.value
        #expect(model.conversation?.id == "c1")
        #expect(model.sendFlow.showsPendingBubble && model.sendFlow.showsAwaitingReply)
    }

    // Row 424 keeps "End conversation" as it is: a load that began with the chat empties it.
    @Test func aChatThatEndedIsEmptyAfterTheLoad() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        await model.loadConversation("a2")
        #expect(model.conversation?.id == "c2" && model.turns.count == 1)
        laptop.noChat("a2")
        await model.loadConversation("a2")
        #expect(model.conversation == nil && model.turns.isEmpty)
    }

    // A chat load that answers after the person opened another agent's chat is dropped.
    @Test func aLateLoadStaysOutOfAnotherChat() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        laptop.hold("GET /api/agents/a2/conversation")
        let late = Task { await model.loadConversation("a2") }
        try await wait("the load is out") { laptop.calls("GET /api/agents/a2/conversation") == 1 }
        await model.loadConversation("a1")
        laptop.open("GET /api/agents/a2/conversation")
        await late.value
        #expect(model.conversation?.id == "c1" && model.turns.isEmpty)
    }
}

/// Row 423: the first chat load fails.
@MainActor @Suite struct ChatFirstLoadTests {
    private func model(_ base: String) -> AppModel {
        let model = AppModel()
        model.selectedContainer = StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: "h1")
        return model
    }

    // The error belongs to the chat (no banner, no "No conversation yet"); a load that works clears it.
    @Test func aFailedFirstLoadIsTheChatsOwnState() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        laptop.fail("GET /api/agents/a2/conversation")
        await model.loadConversation("a2")
        #expect(model.conversationLoadError != nil)
        #expect(model.error == nil)
        #expect(model.turns.isEmpty)
        laptop.heal("GET /api/agents/a2/conversation")
        await model.loadConversation("a2")
        #expect(model.conversationLoadError == nil)
        #expect(model.turns.map(\.id) == ["t9"])
    }

    // A chat that shows messages keeps them and shows the error banner, as before.
    @Test func aFailedReloadKeepsTheMessages() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        await model.loadConversation("a2")
        laptop.fail("GET /api/agents/a2/conversation")
        await model.loadConversation("a2")
        #expect(model.turns.map(\.id) == ["t9"])
        #expect(model.error != nil)
    }

    // Opening another agent's chat drops the old chat's load error.
    @Test func anotherChatStartsWithoutTheError() async throws {
        let laptop = try await ChatLaptop()
        let model = model(laptop.server.base)
        laptop.fail("GET /api/agents/a2/conversation")
        await model.loadConversation("a2")
        laptop.hold("GET /api/agents/a1/conversation")
        let next = Task { await model.loadConversation("a1") }
        try await Task.sleep(for: .milliseconds(100))
        #expect(model.conversationLoadError == nil)
        laptop.open("GET /api/agents/a1/conversation")
        await next.value
    }
}

/// Parity 6, chat: words.
@MainActor @Suite struct ChatWordsTests {
    // Row 422: the end of a send (idle) does not scroll; each other step does (Android).
    @Test func theEndOfASendDoesNotScroll() {
        #expect(!ConversationScreen.followsPhase(.idle))
        #expect(ConversationScreen.followsPhase(.sending))
        #expect(ConversationScreen.followsPhase(.sent))
        #expect(ConversationScreen.followsPhase(.failed("x")))
        #expect(ConversationScreen.followsPhase(.overdue))
    }

    // Row 426: a person who cannot write sees only "No conversation yet" (Android, PR #520).
    @Test func aReadOnlyPersonSeesNoWakeLine() {
        #expect(ConversationScreen.emptyMessage(alias: "Rosa", canWrite: true) == "Send a message to wake Rosa.")
        #expect(ConversationScreen.emptyMessage(alias: "Rosa", canWrite: false) == nil)
    }
}

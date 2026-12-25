import Foundation
import Testing
@testable import Orcha

/// Row 439: scanning a paired, protected server again (or typing its address) without a
/// token must keep its saved sign-in. No token means "no new token", never "clear".
/// Android: ContainerNavigationActions.kt `accessToken = trimmedToken ?: prev?.accessToken ?: serverToken`.
@MainActor @Suite struct RescanSignInTests {
    nonisolated private static func snapshot(_ cid: String) -> String {
        #"""
        {"container":{"id":"\#(cid)","name":"P","status":"active"},
         "agents":[{"id":"h1","alias":"Kedar","kind":"human"}],
         "tasks":[],"requests":[]}
        """#
    }

    /// The address form the app accepts (it refuses 127.0.0.1 as "this phone").
    nonisolated private static func address(_ server: StubServer) -> String {
        server.base.replacingOccurrences(of: "127.0.0.1", with: "0.0.0.0")
    }

    /// A server behind the sign-in check: every call without `Bearer tok` is refused.
    private func protectedServer(_ projects: @escaping @Sendable () -> [String]) async throws -> StubServer {
        try await StubServer { request in
            guard request.bearer == "tok" else { return .init(status: 401, json: #"{"detail":"Not authenticated"}"#) }
            if request.path == "/api/containers" {
                let rows = projects().map { #"{"id":"\#($0)","name":"\#($0)","status":"active"}"# }.joined(separator: ",")
                return .init(json: #"{"containers":[\#(rows)]}"#)
            }
            let path = request.path.split(separator: "?").first.map(String.init) ?? ""
            let cid = path.split(separator: "/").dropFirst(2).first.map(String.init) ?? ""
            return .init(json: Self.snapshot(cid))
        }
    }

    private func model() throws -> (AppModel, () -> Void) {
        let name = "rescan-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        let model = AppModel(store: ContainerStore(defaults: defaults))
        return (model, { model.closeWorkspace(); defaults.removePersistentDomain(forName: name) })
    }

    @Test func scanAgainWithoutATokenKeepsTheSavedSignIn() async throws {
        let cid = "p-\(UUID().uuidString)"
        let server = try await protectedServer { [cid] }
        let base = Self.address(server)
        let (model, done) = try model()
        defer { done() }
        #expect(await model.connect(base, accessToken: "tok"))
        #expect(model.containers.first { $0.id == cid }?.accessToken == "tok")

        // The same code again, no token: the check passes with the saved sign-in.
        #expect(await model.connect(base))
        #expect(model.containers.first { $0.id == cid }?.accessToken == "tok")
        #expect(BearerTokens.token(for: base) == "tok")

        // The next call still goes through.
        #expect(await model.connect(base))
    }

    @Test func aNewProjectOfASignedInServerGetsItsSignIn() async throws {
        let first = "p-\(UUID().uuidString)"
        let second = "q-\(UUID().uuidString)"
        let listed = Listed([first])
        let server = try await protectedServer { listed.ids }
        let base = Self.address(server)
        let (model, done) = try model()
        defer { done() }
        #expect(await model.connect(base, accessToken: "tok"))

        // A second project appears on the server; the person scans again without a token.
        listed.ids = [first, second]
        #expect(await model.connect(base))
        #expect(model.containers.first { $0.id == second }?.accessToken == "tok")
        #expect(model.containers.first { $0.id == first }?.accessToken == "tok")
    }

    @Test func aNewTokenStillReplacesTheOldOne() async throws {
        let cid = "p-\(UUID().uuidString)"
        let server = try await StubServer { request in
            guard request.bearer == "tok" || request.bearer == "tok2" else { return .init(status: 401, json: "{}") }
            if request.path == "/api/containers" { return .init(json: #"{"containers":[{"id":"\#(cid)","name":"P","status":"active"}]}"#) }
            return .init(json: Self.snapshot(cid))
        }
        let base = Self.address(server)
        let (model, done) = try model()
        defer { done() }
        #expect(await model.connect(base, accessToken: "tok"))
        #expect(await model.connect(base, accessToken: "tok2"))
        #expect(model.containers.first { $0.id == cid }?.accessToken == "tok2")
    }

    /// Row 33: the app starts in the project that was open last, never in one that only came along with its server.
    @Test func theAppStartsInTheProjectThatWasOpenLast() async throws {
        let server = try await protectedServer { ["first", "second", "third"] }
        let name = "start-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = AppModel(store: ContainerStore(defaults: defaults))
        #expect(await model.connect(Self.address(server), accessToken: "tok"))
        let opened = try #require(model.selectedContainer?.id)
        model.closeWorkspace()

        let again = AppModel(store: ContainerStore(defaults: defaults))
        #expect(again.selectedContainer == nil)
        again.openLastProject()
        #expect(again.selectedContainer?.id == opened)

        // A project that a link opened first stays.
        again.closeWorkspace()
        let other = try #require(again.containers.first { $0.id != opened }?.id)
        again.openContainer(other)
        again.openLastProject()
        #expect(again.selectedContainer?.id == other)
        again.closeWorkspace()
        #expect(AppModel(store: ContainerStore(defaults: defaults)).containers.first?.id == other)

        let empty = AppModel(store: ContainerStore(defaults: try #require(UserDefaults(suiteName: name + "-empty"))))
        empty.openLastProject()
        #expect(empty.selectedContainer == nil)
    }
}

/// The project list the stub server answers with; tests change it between scans.
final class Listed: @unchecked Sendable {
    private let lock = NSLock()
    private var value: [String]
    init(_ ids: [String]) { value = ids }
    var ids: [String] {
        get { lock.withLock { value } }
        set { lock.withLock { value = newValue } }
    }
}

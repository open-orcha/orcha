import Foundation
import Testing
@testable import Orcha

/// Android/iPhone parity rows 29 and 30: an ended sign-in reads "Signed out" in the projects
/// list, and Settings can sign in again without a change to the pairing or the open project.

@Suite struct ProjectHealthTests {
    @Test func anEndedSignInIsNotUnreachable() {
        let icon = ProjectIcon.emoji("🌱")
        let health = ContainerHealth.failed(OrchaAuthRequiredError(), icon: icon)
        #expect(health.state == "signin")
        #expect(health.icon == icon)
        #expect(ProjectHealthUx.meta(health) == "Signed out — sign in again in Settings")
        #expect(ProjectHealthUx.label(health) == "Signed out")
    }

    @Test(arguments: [URLError(.cannotConnectToHost), URLError(.timedOut)])
    func aServerThatDoesNotAnswerIsUnreachable(error: URLError) {
        let health = ContainerHealth.failed(error, icon: nil)
        #expect(ProjectHealthUx.meta(health) == "Unreachable — is this project up?")
        #expect(ProjectHealthUx.label(health) == "Unreachable")
    }

    @Test func aServerErrorIsNotASignOut() {
        #expect(ContainerHealth.failed(OrchaApiError(status: 500, body: ""), icon: nil).state == "unreachable")
    }

    @Test func theOtherStatesKeepTheirWords() {
        #expect(ProjectHealthUx.meta(nil) == "Checking…")
        #expect(ProjectHealthUx.meta(ContainerHealth(state: "probing", agents: 3)) == "Checking…")
        #expect(ProjectHealthUx.meta(ContainerHealth(state: "polling", agents: 1, tasks: 2, githubRepo: "a/b"))
            == "1 agent · 2 open tasks · a/b")
        #expect(ProjectHealthUx.label(ContainerHealth(state: "polling")) == "Running")
    }
}

extension SharedTokenTests {
/// The whole path runs against a real local server that wants the bearer token "fresh".
@MainActor @Suite(.serialized) struct SignInAgainTests {
    private static func server() async throws -> StubServer {
        try await StubServer { request in
            guard request.bearer == "fresh" else { return .init(status: 401, json: #"{"detail":"sign in"}"#) }
            if request.path == "/api/containers" {
                return .init(json: #"{"containers":[{"id":"p1","name":"First","status":"active"},{"id":"p2","name":"Second","status":"active"}]}"#)
            }
            return .init(json: #"{"container":{"id":"p2","name":"Second","status":"active"},"agents":[],"tasks":[],"requests":[]}"#)
        }
    }

    /// Two projects of one server with the old token, plus one project of another server.
    private func withModel(_ base: String, _ body: (AppModel) async throws -> Void) async throws {
        let name = "orcha-tests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let store = ContainerStore(defaults: defaults)
        store.save([
            StoredContainer(id: "p1", displayName: "First", baseUrl: base, humanAgentId: "h1", accessToken: "old"),
            StoredContainer(id: "p2", displayName: "My name", baseUrl: base, humanAgentId: "h2", accessToken: "old"),
            StoredContainer(id: "x", displayName: "Other", baseUrl: "http://127.0.0.1:9", accessToken: "other"),
        ])
        let model = AppModel(store: store)
        defer { model.closeWorkspace() }
        try await body(model)
    }

    private func callback(_ query: String) -> (URL) async throws -> URL {
        { _ in URL(string: "orcha://auth/callback?" + query)! }
    }

    @Test func theFreshTokenGoesToEveryProjectOfThatServerAndNothingElseChanges() async throws {
        let server = try await Self.server()
        try await withModel(server.base) { model in
            model.selectedContainer = model.containers.first { $0.id == "p2" }
            var started: URL?
            model.webAuthOverride = { started = $0; return URL(string: "orcha://auth/callback?host=127.0.0.1&token=fresh")! }

            #expect(await model.signInAgain("p1") == .signedIn)

            #expect(started?.absoluteString == server.base + "/oauth2/start?rd=%2Fauth%2Fdevice")
            let tokens = Dictionary(uniqueKeysWithValues: model.containers.map { ($0.id, $0.accessToken) })
            #expect(tokens["p1"] == "fresh" && tokens["p2"] == "fresh" && tokens["x"] == "other")
            // The open project stays open, with its own name and person, and it loads again.
            #expect(model.selectedContainer?.id == "p2")
            #expect(model.selectedContainer?.displayName == "My name")
            #expect(model.selectedContainer?.humanAgentId == "h2")
            for _ in 0..<100 where !server.requests.contains(where: { $0.path.contains("p2") }) {
                try await Task.sleep(for: .milliseconds(20))
            }
            #expect(server.requests.contains { $0.path.contains("p2") })
            #expect(model.deviceAuth.phase == .connected)
        }
    }

    @Test func fromTheProjectsListNoProjectOpens() async throws {
        let server = try await Self.server()
        try await withModel(server.base) { model in
            model.webAuthOverride = callback("host=127.0.0.1&token=fresh")
            #expect(await model.signInAgain("p1") == .signedIn)
            #expect(model.selectedContainer == nil)
        }
    }

    @Test func aTokenTheServerRefusesIsNotSaved() async throws {
        let server = try await Self.server()
        try await withModel(server.base) { model in
            model.webAuthOverride = callback("host=127.0.0.1&token=wrong")
            #expect(await model.signInAgain("p1")
                == .failed("That sign-in wasn't accepted. Try again, or use an access token instead."))
            #expect(model.containers.filter { $0.accessToken == "old" }.count == 2)
        }
    }

    @Test func aTokenForAnotherServerIsNotSent() async throws {
        let server = try await Self.server()
        try await withModel(server.base) { model in
            model.webAuthOverride = callback("host=evil.example.com&token=fresh")
            guard case .failed = await model.signInAgain("p1") else { Issue.record("expected a failure"); return }
            #expect(server.requests.isEmpty)
            #expect(model.containers.filter { $0.accessToken == "old" }.count == 2)
        }
    }

    @Test func closingTheBrowserReportsNothing() async throws {
        try await withModel("http://127.0.0.1:9") { model in
            model.webAuthOverride = { _ in throw CancellationError() }
            #expect(await model.signInAgain("p1") == .cancelled)
            #expect(model.deviceAuth.phase == .options)
        }
    }

    @Test func theProjectsListShowsAnEndedSignIn() async throws {
        let server = try await Self.server()
        try await withModel(server.base) { model in
            model.probeContainers()
            for _ in 0..<100 where model.containerHealth["p1"]?.state != "signin" || model.containerHealth["x"]?.state != "unreachable" {
                try await Task.sleep(for: .milliseconds(50))
            }
            #expect(model.containerHealth["p1"]?.state == "signin")
            #expect(model.containerHealth["x"]?.state == "unreachable")
        }
    }
}
}

import Foundation
import SwiftUI
import Testing
@testable import Orcha

/// Android/iPhone parity rows 225, 302 and 405: screens that kept old data, or lost good data.

@Suite struct KeptListTests {
    private struct Item: Identifiable, Equatable { let id: Int; var name = "" }

    @Test func aFailedRefreshKeepsTheRowsAndSaysSo() {
        var list = KeptList<Item>()
        list.loaded([Item(id: 1), Item(id: 2)])
        list.failed(OrchaApiError(status: 500, body: #"{"detail":"test failure"}"#))
        #expect(list.rows?.map(\.id) == [1, 2])
        #expect(list.refreshError == "Couldn't refresh — Test failure.")
        // A reason that already ends with a full stop keeps one.
        list.failed(URLError(.cannotConnectToHost))
        #expect(list.refreshError == "Couldn't refresh — Embodent couldn't be reached.")
        #expect(list.firstLoadError == nil)

        list.loaded([Item(id: 3)])
        #expect(list.rows?.map(\.id) == [3])
        #expect(list.refreshError == nil)
    }

    @Test func aFailedFirstLoadShowsTheErrorInPlaceOfTheList() {
        var list = KeptList<Item>()
        #expect(list.rows == nil && list.firstLoadError == nil)
        list.failed(URLError(.cannotConnectToHost))
        #expect(list.firstLoadError == "Embodent couldn't be reached.")
        #expect(list.refreshError == nil)
    }

    @Test func anEmptyListIsKeptToo() {
        var list = KeptList<Item>()
        list.loaded([])
        list.failed(URLError(.timedOut))
        #expect(list.rows?.isEmpty == true)
        #expect(list.firstLoadError == nil && list.refreshError != nil)
    }

    @Test(arguments: [URLError(.cancelled) as Error, CancellationError()])
    func leavingTheScreenIsNotAFailure(error: Error) {
        var list = KeptList<Item>()
        list.loaded([Item(id: 1)])
        list.failed(error)
        #expect(list.refreshError == nil)
    }

    @Test func oneRowChangesInPlace() {
        var list = KeptList<Item>()
        list.loaded([Item(id: 1), Item(id: 2)])
        list.replace(Item(id: 2, name: "new"))
        list.replace(Item(id: 9))
        list.remove(1)
        #expect(list.rows == [Item(id: 2, name: "new")])
    }
}

@Suite struct QualityReturnTests {
    @Test func aReturnToTheAppLoadsAgain() {
        #expect(QaLoad.isReturn(from: .inactive, to: .active, onScreen: true))
        #expect(QaLoad.isReturn(from: .background, to: .active, onScreen: true))
    }

    @Test func leavingTheAppDoesNotLoad() {
        #expect(!QaLoad.isReturn(from: .active, to: .inactive, onScreen: true))
        #expect(!QaLoad.isReturn(from: .inactive, to: .background, onScreen: true))
        #expect(!QaLoad.isReturn(from: .background, to: .inactive, onScreen: true))
    }

    @Test func aScreenUnderAnotherOneStaysQuiet() {
        #expect(!QaLoad.isReturn(from: .inactive, to: .active, onScreen: false))
    }
}

/// Home's Quality card after the computer was away: the next good refresh of the project loads it again.
@MainActor @Suite struct QualityCardLoadsAgainTests {
    private nonisolated static func computer(drafts: Int) async throws -> StubServer {
        try await StubServer { request in
            let path = request.path
            if path.hasSuffix("/qa/setup/readiness") { return .init(json: #"{"available":true}"#) }
            if path.hasSuffix("/qa/overview") {
                return .init(json: #"{"platforms":{"ios":{"scenarios":{"draft":\#(drafts)},"open_findings":0}}}"#)
            }
            if path.contains("/qa/") { return .init(json: #"{"sessions":[],"requests":[]}"#) }
            guard path.hasPrefix("/api/containers/c1") else { return .init(status: 404) }
            return .init(json: #"{"container":{"id":"c1","name":"C","status":"active"},"agents":[{"id":"h1","alias":"K","kind":"human"}],"tasks":[],"requests":[]}"#)
        }
    }

    /// A project whose card has 2 drafts from `first`, and then no answer.
    private func offlineModel(_ first: StubServer, _ defaults: UserDefaults) async -> AppModel {
        let model = AppModel(store: ContainerStore(defaults: defaults))
        model.selectedContainer = StoredContainer(id: "c1", displayName: "C", baseUrl: first.base, humanAgentId: "h1")
        await model.qa.loadHome(base: first.base, cid: "c1")
        #expect(model.qa.state("c1").home.value?.draftCount == 2)
        first.stop()
        await model.qa.loadHome(base: first.base, cid: "c1")
        #expect(model.qa.state("c1").home.isOffline)
        return model
    }

    private func loads(_ server: StubServer) -> Int { server.requests.count { $0.path.hasSuffix("/qa/setup/readiness") } }

    private func wait(until done: () -> Bool) async throws {
        for _ in 0..<200 where !done() { try await Task.sleep(for: .milliseconds(25)) }
    }

    @Test func theCardLoadsAgainWhenTheProjectAnswers() async throws {
        let name = "quality-card-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = await offlineModel(try await Self.computer(drafts: 2), defaults)
        let back = try await Self.computer(drafts: 3)
        model.selectedContainer?.baseUrl = back.base

        // Home is under another tab: no Quality call.
        model.selectedTab = .workflows
        await model.refresh()
        try await Task.sleep(for: .milliseconds(200))
        #expect(model.error == nil && loads(back) == 0)

        model.selectedTab = .home
        await model.refresh()
        try await wait { model.qa.state("c1").home.value?.draftCount == 3 }
        #expect(model.qa.state("c1").home.value?.draftCount == 3 && !model.qa.state("c1").home.isOffline)
        #expect(loads(back) == 1)

        // The card is good again, so it stays out of the poll.
        await model.refresh()
        try await Task.sleep(for: .milliseconds(200))
        #expect(loads(back) == 1)
    }

    @Test func theCardLoadsAgainOverTheSecondAddress() async throws {
        let name = "quality-card-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let model = await offlineModel(try await Self.computer(drafts: 2), defaults)
        let second = try await Self.computer(drafts: 3)
        model.selectedContainer?.remoteBaseUrl = second.base
        await model.refresh()
        try await wait { model.qa.state("c1").home.value?.draftCount == 3 }
        #expect(model.selectedContainer?.baseUrl == second.base)
        #expect(model.qa.state("c1").home.value?.draftCount == 3 && !model.qa.state("c1").home.isOffline)
    }
}

/// The run page against a real local server: the app's own stream reader and stop call.
@MainActor @Suite struct RunEndsWhileOpenTests {
    private final class Flag: @unchecked Sendable {
        private let lock = NSLock()
        private var value = false
        func set() { lock.withLock { value = true } }
        var isSet: Bool { lock.withLock { value } }
    }

    private final class Counter: @unchecked Sendable {
        private let lock = NSLock()
        private var value = 0
        func next() -> Int { lock.withLock { value += 1; return value } }
    }

    private let run = RunDto(runId: "r1", agentId: "a1", taskId: "t1", status: "running")
    private nonisolated static let line = #"data: {"seq": 1, "line": "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"hello\"}]}}"}"# + "\n\n"
    private nonisolated static func done(_ status: String) -> String {
        #"data: {"seq": 2, "done": true, "status": "\#(status)"}"# + "\n\n"
    }

    private func model(_ base: String) -> AppModel {
        let model = AppModel()
        model.selectedContainer = StoredContainer(id: "c1", displayName: "C", baseUrl: base, humanAgentId: "h1")
        return model
    }

    private func wait(_ what: Comment, until done: () -> Bool) async throws {
        for _ in 0..<200 where !done() { try await Task.sleep(for: .milliseconds(25)) }
        #expect(done(), what)
    }

    @Test func theStatusChangesWhenTheRunEnds() async throws {
        let ended = Flag()
        let server = try await StubServer { request in
            guard request.path.hasSuffix("/runs/r1/stream") else { return .init(status: 404) }
            return .init(json: Self.line + (ended.isSet ? Self.done("exited") : ""))
        }
        let model = model(server.base)
        model.startRunLog(run)
        try await wait("the log runs") { !model.runFeed.isEmpty }
        #expect(model.currentRun(run).status == "running")

        ended.set()
        try await wait("the run ends") { model.currentRun(run).status == "exited" }
        #expect(!model.runLogStreaming)
        // Another run, and a row that already has its final status, keep their own.
        #expect(model.currentRun(RunDto(runId: "r2", status: "running")).status == "running")
        #expect(model.currentRun(RunDto(runId: "r1", status: "killed")).status == "killed")
    }

    @Test func stopRunKeepsTheLogOpenUntilTheRunEnds() async throws {
        let stopped = Flag()
        let server = try await StubServer { request in
            if request.method == "POST", request.path == "/api/runs/r1/stop" {
                stopped.set()
                return .init(json: #"{"run_id":"r1","stop_requested":true,"status":"running"}"#)
            }
            guard request.path.hasSuffix("/runs/r1/stream") else { return .init(status: 404) }
            return .init(json: Self.line + (stopped.isSet ? Self.done("killed") : ""))
        }
        let model = model(server.base)
        model.startRunLog(run)
        try await wait("the log runs") { !model.runFeed.isEmpty }

        #expect(await model.stopRun(run))
        try await wait("the run ends") { model.currentRun(run).status == "killed" }
        #expect(model.runFeed.last?.text == "killed")
    }

    @Test func anOlderServerWithoutTheStreamEndsTheRunToo() async throws {
        let server = try await StubServer { request in
            request.path.hasPrefix("/api/tasks/t1/runs")
                ? .init(json: #"{"runs":[{"run_id":"r1","agent_id":"a1","task_id":"t1","status":"failed"}]}"#)
                : .init(status: 404)
        }
        let model = model(server.base)
        model.startRunLog(run)
        try await wait("the run ends") { model.currentRun(run).status == "failed" }
    }

    @Test func oneLostAnswerDoesNotEndThePollOfAnOlderServer() async throws {
        let reads = Counter()
        let server = try await StubServer { request in
            guard request.path.hasPrefix("/api/tasks/t1/runs") else { return .init(status: 404) }
            return reads.next() == 1 ? .init(status: 500)
                : .init(json: #"{"runs":[{"run_id":"r1","agent_id":"a1","task_id":"t1","status":"failed"}]}"#)
        }
        let model = model(server.base)
        model.startRunLog(run)
        try await wait("the page says so") { model.runStreamNote != nil }
        #expect(model.runLogStreaming)
        try await wait("the run ends") { model.currentRun(run).status == "failed" }
        #expect(model.runStreamNote == nil)
    }

    /// The person taps Stop and leaves before the server answers: no log starts behind them.
    @Test func stopRunStartsNoLogWhenItsPageIsGone() async throws {
        let server = try await stopServer()
        let model = model(server.base)
        model.startRunLog(run)
        try await wait("the log runs") { !model.runFeed.isEmpty }
        model.closeRunLog(run)
        let before = streams(server)

        #expect(await model.stopRun(run))
        #expect(!model.runLogStreaming)
        try await Task.sleep(for: .milliseconds(400))
        #expect(streams(server) == before)
    }

    /// The same, with the page of another run open: that page keeps its own log.
    @Test func stopRunLeavesTheLogOfAnotherOpenRunAlone() async throws {
        let server = try await stopServer()
        let model = model(server.base)
        let other = RunDto(runId: "r2", agentId: "a1", taskId: "t1", status: "exited")
        model.startRunLog(run)
        try await wait("the log runs") { !model.runFeed.isEmpty }
        model.closeRunLog(run)
        model.startRunLog(other)
        model.closeRunLog(run) // a late "left the screen" of the first page
        try await wait("the other log is there") { model.runFeed.contains { $0.text == "other" } }
        let before = streams(server)

        #expect(await model.stopRun(run))
        try await Task.sleep(for: .milliseconds(400))
        #expect(model.runFeed.contains { $0.text == "other" })
        #expect(streams(server) == before)
    }

    private func streams(_ server: StubServer) -> Int {
        server.requests.count { $0.path.hasSuffix("/runs/r1/stream") }
    }

    private func stopServer() async throws -> StubServer {
        try await StubServer { request in
            if request.method == "POST" {
                return .init(json: #"{"run_id":"r1","stop_requested":true,"status":"running"}"#)
            }
            if request.path.contains("/runs/r2/stream") {
                return .init(json: Self.line.replacingOccurrences(of: "hello", with: "other") + Self.done("exited"))
            }
            guard request.path.hasSuffix("/runs/r1/stream") else { return .init(status: 404) }
            return .init(json: Self.line)
        }
    }
}

/// iOS takes the name in "… Wants to Use <server> to Sign In" from the bundle name.
@Suite struct AppNameTests {
    @Test(arguments: ["CFBundleName", "CFBundleDisplayName"])
    func theAppIsCalledEmbodent(key: String) {
        #expect(Bundle.main.object(forInfoDictionaryKey: key) as? String == "Embodent")
    }
}

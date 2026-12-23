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
        #expect(list.refreshError == "Couldn't refresh — Test failure")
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

/// The run page against a real local server: the app's own stream reader and stop call.
@MainActor @Suite struct RunEndsWhileOpenTests {
    private final class Flag: @unchecked Sendable {
        private let lock = NSLock()
        private var value = false
        func set() { lock.withLock { value = true } }
        var isSet: Bool { lock.withLock { value } }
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
}

/// iOS takes the name in "… Wants to Use <server> to Sign In" from the bundle name.
@Suite struct AppNameTests {
    @Test(arguments: ["CFBundleName", "CFBundleDisplayName"])
    func theAppIsCalledEmbodent(key: String) {
        #expect(Bundle.main.object(forInfoDictionaryKey: key) as? String == "Embodent")
    }
}

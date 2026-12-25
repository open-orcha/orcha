import Foundation
import Testing
@testable import Orcha

/// Parity 6, run pages (Android RunDetailScreen + RunLiveChanges): the line under the run
/// number, a renamed file's old path, and an open diff that follows the live run.
struct RunParityTests {
    private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try JSONDecoder().decode(T.self, from: Data(json.utf8))
    }

    private func run(title: String? = nil, wake: String? = nil) -> RunDto {
        RunDto(runId: "e84545e9-44f6-4010-a16f-fa70cc6d26e5", taskTitle: title, wakeEvent: wake)
    }

    // MARK: row 303 — the run page names the task

    @Test func runPageSubtitleIsTheTaskTitleElseTheWakeReason() {
        #expect(RunDetailScreen.subtitle(run(title: "Plan the winter garden", wake: "task_assigned")) == "Plan the winter garden")
        #expect(RunDetailScreen.subtitle(run(wake: "task_assigned")) == "Task assigned")
        #expect(RunDetailScreen.subtitle(run(wake: "request_answered")) == "Request answered")
        #expect(RunDetailScreen.subtitle(run()) == nil)
        #expect(RunDetailScreen.subtitle(run(wake: " ")) == nil)
    }

    // MARK: row 309 — a renamed file says where it came from

    @Test func decodesTheOldPathOfARenamedFile() throws {
        // GET /api/agents/{aid}/runs/{rid}/changes on a live run (throwaway portal, 12-25).
        let c = try decode(RunChangesDto.self, """
        {"available":true,"running":true,"run_status":"running","source":"live","root":"worktree",
         "files":[{"path":"docs/winter-garden-plan.md","status":"R","additions":1,"deletions":0,"orig_path":"docs/winter-notes.md"},
                  {"path":"assets/leaf.png","status":"M","additions":null,"deletions":null,"binary":true}],
         "summary":{"files":2,"additions":1,"deletions":0},"truncated":false,"version":"976a48bdafab8ee8"}
        """)
        #expect(c.files[0].origPath == "docs/winter-notes.md")
        #expect(c.files[1].origPath == nil)
        #expect(c.files[0].binary == nil)
        #expect(c.files[1].binary == true)
    }

    @Test func fileLineMatchesAndroid() {
        let renamed = RunChangedFile(path: "docs/winter-garden-plan.md", status: "R", additions: 1, deletions: 0, origPath: "docs/winter-notes.md")
        #expect(AgentChangesUx.fileLine(renamed) == "Renamed · docs · from docs/winter-notes.md")
        let nested = RunChangedFile(path: "app/src/garden.py", status: "M", additions: 4, deletions: 0)
        #expect(AgentChangesUx.fileLine(nested) == "Modified · app/src")
        let atRoot = RunChangedFile(path: "README.md", status: "??")
        #expect(AgentChangesUx.fileLine(atRoot) == "Added")
    }

    // MARK: row 455 — the word for a file without line counts

    @Test func aFileWithoutCountsSaysImageOrBinaryAsOnAndroid() {
        #expect(AgentChangesUx.binaryLabel("assets/leaf.png") == "Image")
        #expect(AgentChangesUx.binaryLabel("assets/Photo.JPEG") == "Image")
        #expect(AgentChangesUx.binaryLabel("photos/garden.heif") == "Image")
        #expect(AgentChangesUx.binaryLabel("build/app.zip") == "Binary")
        #expect(AgentChangesUx.binaryLabel("Makefile") == "Binary")
    }

    // Code Reviewer, PR #536 round 1: the server sends no counts and no `binary` flag for a
    // new file over 512 KB, a new symlink and each new file after the 200th
    // (run_changes_routes.py:320-339). Android shows no word for them; only a flagged file
    // says "Image" or "Binary".
    @Test func onlyAFileTheServerMarksBinaryGetsTheWord() throws {
        let c = try decode(RunChangesDto.self, """
        {"available":true,"running":true,"source":"live",
         "files":[{"path":"exports/export.csv","status":"??","additions":null,"deletions":null},
                  {"path":"links/current","status":"??","additions":null,"deletions":null},
                  {"path":"assets/leaf.png","status":"M","additions":null,"deletions":null,"binary":true},
                  {"path":"build/app.zip","status":"A","additions":null,"deletions":null,"binary":true},
                  {"path":"src/garden.py","status":"M","additions":3,"deletions":1}],
         "summary":{"files":5,"additions":3,"deletions":1},"truncated":false,"version":"v1"}
        """)
        #expect(c.files.map(AgentChangesUx.countsWord) == [nil, nil, "Image", "Binary", nil])
    }

    // MARK: row 308 — an open diff follows the live run

    /// Server answers in order; records each `since` the follower sent and each reload.
    @MainActor
    private final class Script {
        var answers: [Result<RunChangesDto, Error>]
        var sent: [String?] = []
        var reloads: [String?] = []
        var reloadWorks: [Bool]
        init(_ answers: [Result<RunChangesDto, Error>], reloadWorks: [Bool] = []) {
            self.answers = answers
            self.reloadWorks = reloadWorks
        }
        func fetch(_ since: String?) throws -> RunChangesDto {
            sent.append(since)
            // Out of answers: the run has ended (so a wrong follower cannot loop for ever).
            guard !answers.isEmpty else {
                return try JSONDecoder().decode(RunChangesDto.self, from: Data(#"{"unchanged":true,"running":false}"#.utf8))
            }
            return try answers.removeFirst().get()
        }
        func reload(_ version: String?) -> Bool {
            reloads.append(version)
            return reloadWorks.isEmpty ? true : reloadWorks.removeFirst()
        }
    }

    private func full(_ version: String, running: Bool = true) throws -> RunChangesDto {
        try decode(RunChangesDto.self, #"{"available":true,"running":\#(running),"files":[],"version":"\#(version)"}"#)
    }

    private func same(_ version: String, running: Bool = true) throws -> RunChangesDto {
        try decode(RunChangesDto.self, #"{"unchanged":true,"version":"\#(version)","running":\#(running)}"#)
    }

    @MainActor
    @Test func aNewVersionReloadsAndTheEndOfTheRunStops() async throws {
        let s = Script([.success(try same("v1")), .success(try full("v2")), .success(try same("v2")), .success(try full("v3", running: false))])
        await RunChangesFollower.follow(from: "v1", interval: .zero, fetch: { try s.fetch($0) }, reload: { s.reload($0) })
        #expect(s.reloads == ["v2", "v3"])
        #expect(s.sent == ["v1", "v1", "v2", "v2"])
    }

    @MainActor
    @Test func aFailedReloadIsTriedAgainAtTheNextCheck() async throws {
        let s = Script([.success(try full("v2")), .success(try full("v2")), .success(try same("v2", running: false))], reloadWorks: [false, true])
        await RunChangesFollower.follow(from: "v1", interval: .zero, fetch: { try s.fetch($0) }, reload: { s.reload($0) })
        #expect(s.reloads == ["v2", "v2"])
        // The version moves on only after the reload worked.
        #expect(s.sent == ["v1", "v1", "v2"])
    }

    @MainActor
    @Test func aFailedCheckKeepsFollowing() async throws {
        let s = Script([.failure(URLError(.timedOut)), .success(try full("v2", running: false))])
        await RunChangesFollower.follow(from: "v1", interval: .zero, fetch: { try s.fetch($0) }, reload: { s.reload($0) })
        #expect(s.reloads == ["v2"])
    }

    @MainActor
    @Test func anEndedRunWithTheSameVersionDoesNotReload() async throws {
        let s = Script([.success(try same("v1", running: false))])
        await RunChangesFollower.follow(from: "v1", interval: .zero, fetch: { try s.fetch($0) }, reload: { s.reload($0) })
        #expect(s.reloads.isEmpty)
        #expect(s.sent == ["v1"])
    }
}

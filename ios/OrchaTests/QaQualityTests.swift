import Foundation
import SwiftUI
import Testing
import UIKit
@testable import Orcha

/// Quality read part: decoding of the QA answers (hand-made fixtures in the live shapes of
/// server commit 10d0fd8c; no real project data), the QA status words and tones, the link
/// routing, the one Needs you list, the Runs poll merge and the paging steps.
@Suite struct QaModelsTests {

    private func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
        try JSONDecoder().decode(T.self, from: Data(json.utf8))
    }

    static let sessionsJSON = """
    {"sessions":[
     {"id":"s-run","kind":"explore","platform":"ios","status":"running","name":null,"goal":"Sign-in and pairing",
      "task_title":"QA explore: Sign-in and pairing","agent_id":"a1","agent_alias":"Agent One",
      "budget_minutes":20,"started_at":"2026-12-10T10:00:00+00:00","ended_at":null,"stop_reason":null,
      "result":{"steps":12,"screens":3,"findings":["f1","f2"],"drafts":[],"budget":{"minutes":20.0,"used_s":720.0,"ended_early":false}}},
     {"id":"s-stop","kind":"explore","platform":"web","status":"done","stop_reason":"Stopped at the 20-minute time limit.",
      "started_at":"2026-12-10T07:00:00+00:00","result":{"findings":["a","b","c","d"]}},
     {"id":"s-draft","kind":"draft","platform":"ios","status":"done","result":{"drafts":["x","y","z","w","v","u"]}},
     {"id":"s-map","kind":"map","platform":"android","status":"done","result":{"screens":42}},
     {"id":"s-noresult","kind":"check","platform":"android","status":"failed","result":"not an object"},
     {"kind":"explore","status":"done"}
    ]}
    """

    @Test func sessionsDecodeTolerantlyAndDropRowsWithoutId() throws {
        let list = try decode(QaSessionListDto.self, Self.sessionsJSON)
        #expect(list.sessions.map(\.id) == ["s-run", "s-stop", "s-draft", "s-map", "s-noresult"])
        let run = list.sessions[0]
        #expect(run.result?.findingCount == 2)
        #expect(run.result?.draftCount == 0)
        #expect(run.result?.budget?.usedSeconds == 720)
        #expect(run.agentAlias == "Agent One")
        #expect(list.sessions[4].result == nil)
    }

    @Test func runRowWordsFollowTheBoard() throws {
        let s = try decode(QaSessionListDto.self, Self.sessionsJSON).sessions
        let now = MobileUx.parseInstant("2026-12-10T10:12:00Z")!
        #expect(QaUx.sessionMeta(s[0], now: now) == "Explore · iOS · started 12m ago")
        // The Running tag says it; the result line does not repeat it (Dana's design check).
        #expect(QaUx.sessionResultLine(s[0]) == "2 findings")
        #expect(QaUx.sessionMeta(s[1], now: now) == "Explore · Web · 3h ago")
        #expect(QaUx.sessionResultLine(s[1]) == "Stopped at the 20-minute time limit · 4 findings")
        #expect(QaUx.sessionResultLine(s[2]) == "6 drafts")
        #expect(QaUx.sessionResultLine(s[3]) == "42 screens")
        // No list in the answer: no count, never "No findings".
        #expect(QaUx.sessionResultLine(s[4]) == nil)
        // A check run with an empty list shows no count part; an exploration says "No findings".
        let check = QaSessionDto(id: "c", kind: "check", platform: "ios", status: "done",
                                 result: QaSessionResultDto(findingCount: 0))
        #expect(QaUx.sessionResultLine(check) == nil)
        var explore = check
        explore.kind = "explore"
        #expect(QaUx.sessionResultLine(explore) == "No findings")
        #expect(QaUx.sessionTitle(s[0]) == "Sign-in and pairing")
        #expect(QaUx.timeUsed(s[0], now: now) == "12 of 20 min")
    }

    @Test func runDetailCarriesFindingsAndVerdicts() throws {
        let json = """
        {"session":{"id":"s1","kind":"check","platform":"android","status":"failed"},
         "findings":[{"id":"f1","severity":"major","status":"open","title":"Pair stays off","frame_ids":["fr1","fr2"],"start_seq":3,"end_seq":5}],
         "verdicts":[{"scenario_id":"sc1","criterion_index":0,"verdict":"pass"},{"scenario_id":"sc1","criterion_index":1,"verdict":"fail"},
                     {"scenario_id":"sc2","criterion_index":0,"verdict":"pass"}],
         "scenarios":[{"id":"sc2","name":"Close a task","criteria":["Close works"],"status":"validated","platform":"android"},
                      {"id":"sc1","name":"Pair a phone","criteria":["Opens","Pair turns on","Shows on Home"],"status":"validated","platform":"android"}],
         "steps":[{"seq":3,"kind":"tap","args":{"target":{"spec":"e8","label":"Add","role":"Button"}}},{"seq":4,"kind":"screen"},{"seq":5,"kind":"type","args":{"text":"hi"},"result":"Typed the code"}]}
        """
        let run = try decode(QaSessionRunDto.self, json)
        let results = QaUx.scenarioResults(run)
        #expect(results.map(\.scenario.id) == ["sc1", "sc2"])   // failed first
        #expect(results[0].passCount == 1)
        #expect(results[0].criteria.map(\.verdict) == ["pass", "fail", nil])
        #expect(QaUx.tally(results) == QaUx.Tally(pass: 1, fail: 1, blocked: 0, inconclusive: 0))
        #expect(QaUx.reproSteps(run.findings[0], steps: run.steps) == ["Tap \"Add\"", "Typed the code"])
    }

    /// Only an explicit "pass" is a pass: a verdict word the app does not know is inconclusive,
    /// in the scenario's own verdict and in the run's tally.
    @Test func anUnknownVerdictWordIsNeverAPass() {
        func result(_ id: String, _ verdicts: [String?]) -> QaUx.ScenarioResult {
            QaUx.ScenarioResult(scenario: QaScenarioDto(id: id), criteria: verdicts.map { (text: "c", verdict: $0) })
        }
        #expect(result("a", ["pass", "pass"]).worst == "pass")
        #expect(result("b", ["pass", "skipped"]).worst == "inconclusive")
        #expect(result("c", ["pass", ""]).worst == "inconclusive")
        #expect(result("d", ["pass", nil]).worst == "inconclusive")
        #expect(result("e", ["skipped", "blocked"]).worst == "blocked")
        #expect(result("f", ["skipped", "blocked", "fail"]).worst == "fail")
        let tally = QaUx.tally([result("a", ["pass"]), result("b", ["skipped"])])
        #expect(tally == QaUx.Tally(pass: 1, fail: 0, blocked: 0, inconclusive: 1))
    }

    @Test func requestScenarioTriageAndTaskDecode() throws {
        let request = try decode(QaRequestDto.self, """
        {"id":"r1","kind":"check","platform":"ios","status":"passed","round":2,"max_rounds":2,"minutes":60,"on_fail":"reopen",
         "source_task_title":"Add paging to QA lists","requested_by_alias":"Agent One","approved_by_agent_id":"h1","approved_by_alias":"Person One",
         "result":{"summary":"14 of 14 scenarios pass.","lines":[{"text":"a","verdict":"pass"},{"text":"b","verdict":"pass"}],"finding_ids":["f1"]},
         "rounds":[{"id":"r0","round":1,"status":"failed","summary":"3 findings"},{"id":"r1","round":2,"status":"passed"}],
         "sessions":[{"id":"s1","kind":"check","platform":"ios","status":"done"}]}
        """)
        #expect(request.rounds.count == 2)
        #expect(request.sessions.first?.id == "s1")
        #expect(request.onFail == "reopen")
        #expect(QaUx.requestMeta(request) == "Check scenarios · iOS · 2 of 2 pass")
        #expect(QaUx.requestTitle(request) == "Add paging to QA lists")

        let scenario = try decode(QaScenarioDto.self, """
        {"id":"sc1","platform":"ios","name":"Pair a phone","source":"generated","status":"draft","criteria":["a","b","c"],
         "quarantined_at":"2026-12-01T00:00:00Z",
         "evidence":[{"criterion_index":0,"status":"verified","frame_id":"fr1"},{"criterion_index":1,"status":"unconfirmed"}],
         "frames":[{"id":"fr1","width":374,"height":768}]}
        """)
        #expect(scenario.evidence.count == 2)
        #expect(scenario.frames.first?.id == "fr1")
        #expect(scenario.isQuarantined)
        #expect(QaUx.evidenceSummary(scenario) == "1 of 3 verified on screen")
        var codeOnly = scenario
        codeOnly.evidence = [QaEvidenceDto(criterionIndex: 0, status: "code_only")]
        #expect(QaUx.evidenceSummary(codeOnly) == "code only")
        codeOnly.evidence = []
        #expect(QaUx.evidenceSummary(codeOnly) == nil)

        let triage = try decode(QaTriageDto.self, """
        {"untriaged":[{"id":"f1","severity":"major","status":"open","title":"t","platform":"ios"}],"needs_person":[],
         "decided":[{"id":"f2","severity":"minor","status":"filed","title":"u","filed_task_title":"Fix it"}]}
        """)
        #expect(triage.untriaged.first?.platform == "ios")
        #expect(triage.decided.first?.filedTaskTitle == "Fix it")

        let task = try decode(QaTaskDto.self, #"{"task_id":"t","requests":[],"sessions":[],"scenarios":[],"findings":[]}"#)
        #expect(task.isEmpty)
    }

    private static let wholeOverview = """
    {"platforms":{"ios":{"scenarios":{"draft":2,"validated":1},"open_findings":3,"untriaged":0},
                  "web":{"scenarios":{"draft":4},"open_findings":1},
                  "android":{"scenarios":{"draft":0},"open_findings":0}}}
    """

    /// A missing count is unknown, not zero: the card's load fails (no "All clear", no partial sum).
    @Test func anOverviewWithAMissingCountIsAFailedLoad() throws {
        let whole = try decode(QaOverviewDto.self, Self.wholeOverview)
        let data = try QaModel.homeData(overview: whole, running: [], requested: [])
        #expect(data.draftCount == 6 && data.openFindingCount == 4)
        #expect(data.draftPlatforms == ["ios", "web"])
        // Every count there and zero: that is a real "All clear".
        let zero = try decode(QaOverviewDto.self, #"{"platforms":{"ios":{"scenarios":{"draft":0},"open_findings":0}}}"#)
        #expect(try QaModel.homeData(overview: zero, running: [], requested: []).isQuiet)

        let broken = [
            "{}",
            #"{"platforms":{}}"#,
            #"{"platforms":[]}"#,
            #"{"platforms":{"ios":{"open_findings":3}}}"#,
            #"{"platforms":{"ios":{"scenarios":{"validated":1},"open_findings":3}}}"#,
            #"{"platforms":{"ios":{"scenarios":{"draft":2}}}}"#,
            #"{"platforms":{"ios":{"scenarios":{"draft":2},"open_findings":null}}}"#,
            // One whole platform does not hide the broken one (no partial sum).
            #"{"platforms":{"ios":{"scenarios":{"draft":2},"open_findings":3},"web":{"open_findings":1}}}"#,
            #"{"platforms":{"ios":{"scenarios":{"draft":2},"open_findings":3},"web":"unreadable"}}"#,
        ]
        for json in broken {
            let overview = try decode(QaOverviewDto.self, json)
            #expect(overview.draftCount == nil && overview.openFindingCount == nil, "\(json)")
            #expect(throws: QaIncompleteAnswerError.self, "\(json)") {
                try QaModel.homeData(overview: overview, running: [], requested: [])
            }
        }
    }

    /// After such an answer the last loaded numbers stay under their own age, and so do the
    /// Needs you row and the Home tab badge. With nothing loaded before: the error card.
    @Test func anIncompleteOverviewKeepsTheLastNumbersAndTheNeedsYouRow() throws {
        let good = try QaModel.homeData(overview: decode(QaOverviewDto.self, Self.wholeOverview), running: [], requested: [])
        var home = QaResource<QaHomeData>()
        home.generation = 1
        home.finish(.failure(QaIncompleteAnswerError()), generation: 1)
        #expect(home.error == .incomplete && home.cardValue == nil && !home.cardIsStale && !home.showsSkeleton)
        #expect(NeedsYou.items(tasks: [], requests: [], humanId: "h1", qa: home.value).isEmpty)

        home.generation = 2
        home.finish(.success(good), generation: 2)
        let loadedAt = home.loadedAt
        home.generation = 3
        home.finish(.failure(QaIncompleteAnswerError()), generation: 3)
        #expect(home.cardValue == good && home.loadedAt == loadedAt && !home.isOffline)
        let items = NeedsYou.items(tasks: [], requests: [], humanId: "h1", qa: home.value)
        #expect(items.map(\.id) == ["qa-drafts"])
        guard case let .qaDrafts(count, platforms)? = items.first else { Issue.record("no drafts row"); return }
        #expect(count == 6 && platforms == ["ios", "web"])
    }

    /// The Home card after a failed reload: the last good numbers stay and the age line says
    /// they may be out of date. Lists and details keep their own rule (no old rows).
    @Test func aFailedHomeReloadKeepsTheNumbersMarkedAsMaybeOutOfDate() throws {
        let good = try QaModel.homeData(overview: decode(QaOverviewDto.self, Self.wholeOverview), running: [], requested: [])
        var home = QaResource<QaHomeData>()
        home.generation = 1
        home.finish(.success(good), generation: 1)
        let loadedAt = try #require(home.loadedAt)
        func line() -> String? {
            QaUx.updatedLine(home.loadedAt, offline: home.cardIsStale, now: loadedAt.addingTimeInterval(12 * 60))
        }
        #expect(line() == "Updated 12 min ago")
        let failures: [Error] = [OrchaApiError(status: 500, body: ""), QaIncompleteAnswerError(), URLError(.cannotConnectToHost)]
        for (i, failure) in failures.enumerated() {
            home.generation = 2 + i
            home.finish(.failure(failure), generation: 2 + i)
            #expect(home.cardValue == good && home.loadedAt == loadedAt)
            #expect(line() == "Updated 12 min ago · may be out of date")
            // The warn banner is for the unreachable laptop only.
            #expect(home.isOffline == (failure is URLError))
        }
        // Quality gone from the laptop, or the sign-in ended: no old numbers.
        for (i, failure) in ([OrchaApiError(status: 404, body: ""), OrchaAuthRequiredError()] as [Error]).enumerated() {
            home.generation = 10 + i
            home.finish(.failure(failure), generation: 10 + i)
            #expect(home.cardValue == nil && !home.cardIsStale)
        }
        // A list keeps its own rule: after a server error no old rows, the error state.
        var runs = QaResource<[QaSessionDto]>()
        runs.finish(.success([QaSessionDto(id: "r1", kind: "explore", platform: "ios", status: "done", startedAt: nil)]), generation: 0)
        runs.finish(.failure(OrchaApiError(status: 500, body: "")), generation: 0)
        #expect(runs.shownValue == nil && runs.error != nil && !runs.isOffline)
        // The next good answer clears the mark.
        home.generation = 20
        home.finish(.success(good), generation: 20)
        #expect(home.cardValue == good && !home.cardIsStale)
    }

    @Test func homeDataCountsTheQaRows() {
        let waiting = QaRequestDto(id: "r1", kind: "check", platform: "ios", status: "requested", minutes: 60)
        let data = QaHomeData(available: true, runningCount: 1, draftCount: 6, draftPlatforms: ["ios"],
                              openFindingCount: 9, waitingRequests: [waiting])
        #expect(data.waitingCount == 2)
        #expect(!data.isQuiet)
        #expect(NeedsYou.timeLimitLine(waiting) == "Check scenarios on iOS asks for 60 minutes")
        var noChoice = waiting
        noChoice.minutes = nil
        #expect(NeedsYou.timeLimitLine(noChoice) == "Check scenarios on iOS asks for 20 minutes")
        noChoice.minutes = 0
        #expect(NeedsYou.timeLimitLine(noChoice) == "Check scenarios on iOS asks for no time limit")
        #expect(QaUx.timeLimitWords(1) == "1 minute")
    }
}

@Suite struct QaStatusMappingTests {

    @Test func sessionStatusWordsAndTones() {
        #expect(QaUx.sessionStatus("running") == .init(word: "Running", tone: .info, glyph: "running"))
        #expect(QaUx.sessionStatus("done") == .init(word: "Finished", tone: .ok, glyph: "completed"))
        #expect(QaUx.sessionStatus("failed").word == "Failed")
        #expect(QaUx.sessionStatus("failed").tone == .danger)
        #expect(QaUx.sessionStatus("cancelled").word == "Stopped")
        #expect(QaUx.sessionStatus("cancelled").tone == .muted)
        #expect(QaUx.sessionStatus("abandoned").word == "Stopped responding")
    }

    @Test func requestFindingScenarioVerdictSeverityWords() {
        #expect(["requested", "running", "passed", "failed", "blocked", "cancelled"].map { QaUx.requestStatus($0).word }
            == ["Waiting", "Running", "Passed", "Failed", "Blocked", "Cancelled"])
        #expect(QaUx.requestStatus("requested").tone == .warn)
        #expect(QaUx.requestStatus("failed", kind: "triage").word == "Bug confirmed")
        #expect(["open", "filed", "dismissed"].map { QaUx.findingStatus($0).word } == ["Open", "Filed as task", "Dismissed"])
        #expect(["draft", "validated", "paused", "retired"].map { QaUx.scenarioStatus($0).word } == ["Draft", "Approved", "Paused", "Retired"])
        #expect(["pass", "fail", "blocked", "inconclusive"].map { QaUx.verdict($0).word } == ["Pass", "Fail", "Blocked", "Inconclusive"])
        #expect(QaUx.severityOrder.map { QaUx.severity($0).tone } == [.danger, .warn, .info, .muted])
        #expect(QaUx.evidence("code_only").word == "code only")
        #expect(QaUx.scenarioSource("walk")?.word == "Drafted from a walk through the app")
        #expect(QaUx.humanize("some_new_state") == "Some new state")
    }

    @Test func mutedTagsHaveNoDotAndNoNewColours() {
        #expect(QaUx.Tone.muted.tintName == nil)
        #expect([QaUx.Tone.ok, .info, .warn, .danger, .violet].compactMap(\.tintName) == ["ok", "info", "warn", "danger", "violet"])
    }

    @Test func waitingOnYouIsNarrow() {
        let waiting = QaRequestDto(id: "a", status: "requested")
        #expect(QaUx.isWaitingOnYou(waiting))
        #expect(!QaUx.isWaitingOnYou(QaRequestDto(id: "b", status: "requested", approvedByAgentId: "h1")))
        #expect(!QaUx.isWaitingOnYou(QaRequestDto(id: "c", status: "requested", sourceWorkflowId: "w1")))
        #expect(!QaUx.isWaitingOnYou(QaRequestDto(id: "d", status: "running")))
    }

    @Test func requestFiltersMatchTheWeb() {
        let rows = ["requested", "running", "passed", "failed", "blocked", "cancelled"].map { QaRequestDto(id: $0, status: $0) }
        #expect(rows.filter(QaRequestFilter.open.matches).map(\.id) == ["requested", "running"])
        #expect(rows.filter(QaRequestFilter.failed.matches).map(\.id) == ["failed", "blocked"])
        #expect(rows.filter(QaRequestFilter.passed.matches).map(\.id) == ["passed"])
        #expect(rows.filter(QaRequestFilter.all.matches).count == 6)
    }

    @Test func updatedLine() {
        let now = Date(timeIntervalSince1970: 10_000)
        #expect(QaUx.updatedLine(now.addingTimeInterval(-20), offline: false, now: now) == "Updated just now")
        #expect(QaUx.updatedLine(now.addingTimeInterval(-12 * 60), offline: true, now: now) == "Updated 12 min ago · may be out of date")
        #expect(QaUx.updatedLine(nil, offline: true, now: now) == nil)
    }
}

@Suite struct QaLinkRoutingTests {

    @Test func runLinkPartPicksItsSection() {
        #expect(QaRunDetailScreen.scrollTarget(part: "findings", sub: nil) == "findings")
        #expect(QaRunDetailScreen.scrollTarget(part: nil, sub: "run") == "scenarios")
        #expect(QaRunDetailScreen.scrollTarget(part: "logs", sub: nil) == nil)
        #expect(QaRunDetailScreen.scrollTarget(part: nil, sub: nil) == nil)
    }

    private func link(_ path: String) -> QaLink? {
        guard case let .qa(l)? = PortalLinks.parse(path)?.target else { return nil }
        return l
    }

    private let sid = "0b1c2d3e-4f50-4a61-8b72-9c83ad94be05"
    private let item = "7A6B5C4D-3e2f-4101-9283-a4b5c6d7e8f9"

    @Test func webLinkShapesLandOnTheirItems() {
        #expect(link("/qa") == .quality(.runs, platform: nil))
        #expect(link("/qa?platform=android") == .quality(.runs, platform: "android"))
        #expect(link("/qa?view=sessions&session=\(sid)") == .run(sid: sid, part: nil, sub: nil))
        #expect(link("/qa?view=sessions&session=\(sid)&part=findings") == .run(sid: sid, part: "findings", sub: nil))
        #expect(link("/qa?view=sessions&session=\(sid)&sub=run") == .run(sid: sid, part: nil, sub: "run"))
        #expect(link("/qa?view=sessions&session=\(sid)&sub=run&finding=2") == .finding(sid: sid, index: 2))
        #expect(link("/qa?view=scenarios&scenario=\(item)") == .scenario(scid: item))
        #expect(link("/qa?view=requests&request=\(item)") == .request(rid: item))
    }

    @Test func viewWithoutItemSelectsItsSectionOnly() {
        #expect(link("/qa?view=scenarios") == .quality(.drafts, platform: nil))
        #expect(link("/qa?view=requests&platform=ios") == .quality(.requests, platform: "ios"))
        #expect(link("/qa?view=triage") == .quality(.runs, platform: nil))
        #expect(link("/qa?view=nonsense") == .quality(.runs, platform: nil))
        #expect(link("/qa?view=sessions&session=\(sid)&sub=run&finding=0") == .run(sid: sid, part: nil, sub: "run"))
        #expect(link("/qa?platform=windows") == .quality(.runs, platform: nil))
    }

    @Test func qaLinksAreFoundInMessageText() {
        let text = "See /qa?view=requests&request=\(item). Also /qa-thing and /qa."
        let found = PortalLinks.matches(in: text, baseURL: nil).map(\.link.path)
        #expect(found == ["/qa?view=requests&request=\(item)", "/qa"])
        #expect(PortalLinks.parse("/qa?view=requests&request=\(item)")?.label() == "Open QA request")
    }

    @Test func appLinkNamesTheProject() {
        let url = URL(string: "orcha://qa/cid-1?view=sessions&session=\(sid)&sub=run&finding=3")!
        let parsed = QaLink.parse(appURL: url)
        #expect(parsed?.cid == "cid-1")
        #expect(parsed?.link == .finding(sid: sid, index: 3))
        #expect(QaLink.parse(appURL: URL(string: "orcha://needs/cid-1")!) == nil)
        #expect(QaLink.parse(appURL: URL(string: "orcha://qa/")!) == nil)
    }

    @Test func anOldTriageLinkAndALinkWithoutAViewOpenTheRun() {
        #expect(link("/qa?view=triage&session=\(sid)") == .run(sid: sid, part: nil, sub: nil))
        #expect(link("/qa?view=triage&session=\(sid)&sub=run&finding=2") == .finding(sid: sid, index: 2))
        #expect(link("/qa?session=\(sid)&part=findings") == .run(sid: sid, part: "findings", sub: nil))
    }

    @Test func anIdNoItemCanHaveSaysTheItemIsNotAvailable() {
        for path in ["/qa?view=sessions&session=nope", "/qa?view=triage&session=1", "/qa?session=\(sid)0",
                     "/qa?view=scenarios&scenario=sc-1", "/qa?view=requests&request=r9"] {
            #expect(link(path) == .unavailable, "\(path)")
        }
        #expect(QaLink.unavailable.homePath == [.quality(nil), .unavailable])
        #expect(QaLink.unavailable.route == .unavailable)
        #expect(QaLink.unavailable.label == "Open Quality")
    }

    @Test func backGoesToQualityThenHome() {
        #expect(QaLink.run(sid: "s1", part: nil, sub: nil).homePath
            == [.quality(QaEntry(section: .runs)), .run(sid: "s1", part: nil, sub: nil)])
        #expect(QaLink.finding(sid: "s1", index: 2).homePath
            == [.quality(QaEntry(section: .runs)), .run(sid: "s1", part: nil, sub: "run"), .finding(sid: "s1", index: 2, findingId: nil)])
        #expect(QaLink.request(rid: "r1").homePath.first == .quality(QaEntry(section: .requests)))
        #expect(QaLink.request(rid: "r1").route == .request(rid: "r1"))
    }

    @Test func homeCountsSetTheirFilters() {
        var f = QaFilters()
        f.runsPlatform = "ios"
        QaEntry.runsGoing.apply(to: &f)
        #expect(f.section == .runs && f.runsStatus == "running" && f.runsPlatform == nil)
        QaEntry.openFindings.apply(to: &f)
        #expect(f.section == .findings && f.findingsStatus == "open")
        QaEntry.openRequests.apply(to: &f)
        #expect(f.section == .requests && f.requests == .open)
        // A link's platform sets only the chip; other filters stay.
        f.runsKind = "check"
        QaEntry(section: .runs, platform: "web").apply(to: &f)
        #expect(f.runsPlatform == "web" && f.runsKind == "check")
    }
}

@Suite struct QaBehaviourTests {

    private func session(_ id: String, _ status: String, _ started: String) -> QaSessionDto {
        QaSessionDto(id: id, kind: "explore", platform: "ios", status: status, startedAt: started)
    }

    @Test func pollMergesRunningRowsAndAddsNewOnesByStartTime() {
        let rows = [session("a", "running", "2026-12-10T10:00:00Z"), session("b", "done", "2026-12-10T09:00:00Z")]
        var updated = session("a", "running", "2026-12-10T10:00:00Z")
        updated.name = "renamed"
        let fresh = [session("n", "running", "2026-12-10T11:00:00Z"), updated]
        let merged = QaModel.mergeRunning(rows, fresh: fresh, statusFilter: nil)
        #expect(!merged.left)
        #expect(merged.rows.map(\.id) == ["n", "a", "b"])
        #expect(merged.rows[1].name == "renamed")
    }

    @Test func aRunLeavingRunningAsksForOneReload() {
        let rows = [session("a", "running", "2026-12-10T10:00:00Z")]
        #expect(QaModel.mergeRunning(rows, fresh: [], statusFilter: nil).left)
        // With the Status chip on Finished, new running rows are not added.
        let merged = QaModel.mergeRunning([session("b", "done", "x")], fresh: [session("n", "running", "y")], statusFilter: "done")
        #expect(merged.rows.map(\.id) == ["b"])
    }

    @Test func aPollAnswerNeverWritesAnOldListOverANewerOne() {
        let fresh = [session("a", "running", "2026-12-10T10:00:00Z")]
        var asked = QaProjectState()
        asked.runs.value = [session("a", "running", "2026-12-10T10:00:00Z")]
            + (1...49).map { session("d\($0)", "done", "2026-12-09T00:00:00Z") }
        asked.runs.generation = 1
        asked.runs.valueQuery = asked.filters.serverQuery(.runs)

        // "Load more" landed while the poll was out: 100 rows, limit 100. The poll is dropped,
        // so the list does not fall back to 50 rows.
        var more = asked
        more.runs.value = (asked.runs.value ?? []) + (50...99).map { session("d\($0)", "done", "2026-12-08T00:00:00Z") }
        more.runsLimit = 100
        more.runs.generation = 2
        #expect(QaModel.applyPoll(fresh, asked: asked, now: more) == nil)

        // A Status chip changed (its reload not back yet): the old filter's rows stay out.
        var chip = asked
        chip.filters.runsStatus = "done"
        #expect(QaModel.applyPoll(fresh, asked: asked, now: chip) == nil)
        var loading = asked
        loading.runs.loading = true
        #expect(QaModel.applyPoll(fresh, asked: asked, now: loading) == nil)

        // Nothing changed: the answer merges into the list as it is now.
        var now = asked
        now.runs.value?.append(session("late", "done", "2026-12-01T00:00:00Z"))
        let merged = QaModel.applyPoll(fresh, asked: asked, now: now)
        #expect(merged?.left == false)
        #expect(merged?.rows.count == 51)
        #expect(merged?.rows.last?.id == "late")
    }

    @Test func aSlowOlderAnswerNeverLandsUnderANewerChip() {
        // Platform iOS asked (generation 1), then Android (generation 2); iOS answers last.
        var drafts = QaResource<[QaScenarioDto]>()
        drafts.generation = 2
        drafts.loading = true
        drafts.finish(.success([QaScenarioDto(id: "android-1")]), generation: 2)
        drafts.finish(.success([QaScenarioDto(id: "ios-1")]), generation: 1)
        #expect(drafts.value?.map(\.id) == ["android-1"])
        #expect(!drafts.loading)
        // An older failure does not mark the newer list offline either.
        drafts.finish(.failure(URLError(.cannotConnectToHost)), generation: 1)
        #expect(drafts.error == nil)
        // The current load failing keeps the rows and shows the offline state.
        drafts.generation = 3
        drafts.finish(.failure(URLError(.cannotConnectToHost)), generation: 3)
        #expect(drafts.isOffline && drafts.value?.count == 1)
        // Leaving the screen (cancelled call) is no error.
        drafts.generation = 4
        drafts.error = nil
        drafts.finish(.failure(CancellationError()), generation: 4)
        #expect(drafts.error == nil)
    }

    /// Nothing listens on this port: each load fails as an unreachable laptop.
    private static let unreachable = "http://127.0.0.1:9"

    @MainActor @Test func runsOfTheOldChipNeverShowUnderANewChip() async {
        // iOS runs loaded (one Running), then the laptop goes away and the person picks Android.
        var held = QaProjectState()
        held.filters.runsPlatform = "ios"
        held.runs.generation = 1
        held.runs.finish(.success([session("ios-1", "running", "2026-12-10T10:00:00Z")]), generation: 1,
                         query: held.filters.serverQuery(.runs))
        let qa = QaModel(api: OrchaApiClient(), projects: ["c1": held])
        #expect(qa.state("c1").runsShown.shownValue?.map(\.id) == ["ios-1"])

        // The chip changed and its load is still out: the skeleton, no rows, no poll.
        qa.setFilters("c1") { $0.runsPlatform = "android" }
        #expect(qa.state("c1").runsShown.showsSkeleton && qa.state("c1").runsShown.loadedAt == nil)
        #expect(QaModel.applyPoll([], asked: qa.state("c1"), now: qa.state("c1")) == nil)

        // The load fails offline: the unreachable state, still without the iOS rows.
        await qa.loadRuns(base: Self.unreachable, cid: "c1")
        #expect(qa.state("c1").runsShown.isOffline && qa.state("c1").runsShown.shownValue == nil)

        // Back on iOS: the held rows with their own age; after a failed reload, the banner too.
        qa.setFilters("c1") { $0.runsPlatform = "ios" }
        #expect(qa.state("c1").runsShown.shownValue?.map(\.id) == ["ios-1"])
        #expect(qa.state("c1").runsShown.error == nil && qa.state("c1").runsShown.loadedAt != nil)
        await qa.loadRuns(base: Self.unreachable, cid: "c1")
        #expect(qa.state("c1").runsShown.isOffline && qa.state("c1").runsShown.shownValue?.count == 1)
    }

    @MainActor @Test func draftsOfTheOldChipNeverShowUnderANewChip() async {
        var held = QaProjectState()
        held.drafts.generation = 1
        held.drafts.finish(.success([QaScenarioDto(id: "s1"), QaScenarioDto(id: "s2")]), generation: 1,
                           query: held.filters.serverQuery(.drafts))
        let qa = QaModel(api: OrchaApiClient(), projects: ["c1": held])
        #expect(qa.state("c1").draftsShown.shownValue?.count == 2)

        qa.setFilters("c1") { $0.draftsStatus = "validated" }
        #expect(qa.state("c1").draftsShown.showsSkeleton)
        await qa.loadDrafts(base: Self.unreachable, cid: "c1")
        #expect(qa.state("c1").draftsShown.isOffline && qa.state("c1").draftsShown.shownValue == nil)

        // The Platform chip follows the same rule.
        qa.setFilters("c1") { $0.draftsStatus = "draft"; $0.draftsPlatform = "web" }
        #expect(qa.state("c1").draftsShown.showsSkeleton)
        qa.setFilters("c1") { $0.draftsPlatform = nil }
        #expect(qa.state("c1").draftsShown.shownValue?.map(\.id) == ["s1", "s2"])
    }

    @MainActor @Test func aFailedLoadMoreKeepsTheListMarkedAsNotWhole() async {
        var full = QaProjectState()
        full.runs.generation = 1
        full.runs.finish(.success((1...50).map { session("r\($0)", "done", "2026-12-09T00:00:00Z") }), generation: 1,
                         query: full.filters.serverQuery(.runs))
        full.requests.generation = 1
        full.requests.finish(.success((1...50).map { QaRequestDto(id: "q\($0)") }), generation: 1)
        let qa = QaModel(api: OrchaApiClient(), projects: ["c1": full])
        await qa.loadMoreRuns(base: Self.unreachable, cid: "c1")
        await qa.loadMoreRequests(base: Self.unreachable, cid: "c1")
        let s = qa.state("c1")
        // 50 rows of a first page stay "more may exist": no "Runs 50", the last row stays.
        #expect(s.runsShown.isOffline && QaUx.wholeCount(s.runsShown.value?.count ?? 0, limit: s.runsLimit) == nil)
        #expect(QaPaging.mayHaveMore(count: 50, limit: s.runsLimit))
        #expect(s.requests.isOffline && s.requestsLimit == 50)
    }

    @Test func anUnreachableListWithNoRowsNamesItsSection() {
        #expect(["runs", "findings", "drafts", "requests"].map(QaUx.offlineListHelp) == [
            "Runs show when your laptop is back.", "Findings show when your laptop is back.",
            "Drafts show when your laptop is back.", "Requests show when your laptop is back.",
        ])
    }

    @Test func picturesLoadOnlyWhileTheAppIsInFront() {
        #expect(QaPictureLoad.inFront(.active) && QaPictureLoad.inFront(.inactive))
        #expect(!QaPictureLoad.inFront(.background))
        // Leaving and coming back changes the load's key: the download stops, then starts again.
        #expect(QaPictureLoad.Key(attempt: 0, front: true) != QaPictureLoad.Key(attempt: 0, front: false))
    }

    @Test func aFailedPollShowsTheOfflineState() {
        #expect(QaModel.pollFailure(URLError(.cannotConnectToHost)) == .offline)
        #expect(QaModel.pollFailure(URLError(.cancelled)) == nil)
        #expect(QaModel.pollFailure(CancellationError()) == nil)
        var asked = QaProjectState()
        asked.runs.value = [session("a", "running", "2026-12-10T10:00:00Z")]
        #expect(QaModel.pollStillApplies(asked: asked, now: asked))
        // A chip change while the poll was out: its failure is not recorded on the new list.
        var chip = asked
        chip.filters.runsPlatform = "android"
        #expect(!QaModel.pollStillApplies(asked: asked, now: chip))
    }

    @MainActor @Test func aSecondLinkWhileQualityIsOpenSwitchesTheSection() {
        let qa = QaModel(api: OrchaApiClient())
        qa.applyLink(.quality(.drafts, platform: nil), cid: "c1")
        #expect(qa.state("c1").filters.section == .drafts)
        qa.applyLink(.quality(.requests, platform: nil), cid: "c1")
        #expect(qa.state("c1").filters.section == .requests)
        // The person moves to Runs; the same Requests link again still lands on Requests.
        qa.setFilters("c1") { $0.section = .runs }
        qa.applyLink(.quality(.requests, platform: nil), cid: "c1")
        #expect(qa.state("c1").filters.section == .requests)
        // An item link sets the section under the item, where Back lands.
        qa.applyLink(.scenario(scid: "s1"), cid: "c1")
        #expect(qa.state("c1").filters.section == .drafts)
        qa.applyLink(.quality(.runs, platform: "web"), cid: "c1")
        #expect(qa.state("c1").filters.section == .runs && qa.state("c1").filters.runsPlatform == "web")
        // Other projects keep their own filters.
        #expect(qa.state("c2").filters.section == .runs && qa.state("c2").filters.runsPlatform == nil)
    }

    @MainActor @Test func aLinkThatChangesServerFiltersReloadsFromTheFirstPage() {
        // The load task's key holds the section's server filters: an Android link after an
        // iOS link (same section) changes it, so the screen reloads.
        let qa = QaModel(api: OrchaApiClient())
        qa.applyLink(.quality(.runs, platform: "ios"), cid: "c1")
        let iosKey = qa.state("c1").filters.serverQuery(.runs)
        qa.applyLink(.quality(.runs, platform: "android"), cid: "c1")
        #expect(qa.state("c1").filters.serverQuery(.runs) != iosKey)
        qa.applyLink(.quality(.drafts, platform: "ios"), cid: "c1")
        let draftsKey = qa.state("c1").filters.serverQuery(.drafts)
        qa.applyLink(.quality(.drafts, platform: "web"), cid: "c1")
        #expect(qa.state("c1").filters.serverQuery(.drafts) != draftsKey)

        // New Runs filters start at the first page; a phone-side chip keeps the paging.
        var ios = QaFilters()
        ios.runsPlatform = "ios"
        var android = ios
        android.runsPlatform = "android"
        #expect(QaModel.runsLimit(after: android, before: ios, limit: 200) == 50)
        var findings = ios
        findings.findingsStatus = "open"
        findings.requests = .failed
        #expect(QaModel.runsLimit(after: findings, before: ios, limit: 200) == 200)
        #expect(QaFilters().serverQuery(.findings).isEmpty && QaFilters().serverQuery(.requests).isEmpty)
    }

    @Test func removedItemsEndedSignInAndErrorsWinOverCachedData() {
        var r = QaResource<QaScenarioDto>()
        r.generation = 1
        r.finish(.success(QaScenarioDto(id: "s1")), generation: 1)
        #expect(r.shownValue?.id == "s1")
        // Removed since: the "no longer available" state, not the old draft.
        r.generation = 2
        r.finish(.failure(OrchaApiError(status: 404, body: "")), generation: 2)
        #expect(r.error == .notFound && r.value != nil && r.shownValue == nil)
        r.generation = 3
        r.finish(.failure(OrchaAuthRequiredError()), generation: 3)
        #expect(r.error == .signIn && r.shownValue == nil)
        r.generation = 4
        r.finish(.failure(OrchaApiError(status: 500, body: "")), generation: 4)
        #expect(r.shownValue == nil)
        // Offline keeps the last data on screen, at full contrast under the banner.
        r.generation = 5
        r.finish(.failure(URLError(.cannotConnectToHost)), generation: 5)
        #expect(r.isOffline && r.shownValue?.id == "s1")
        r.generation = 6
        r.finish(.success(QaScenarioDto(id: "s2")), generation: 6)
        #expect(r.error == nil && r.shownValue?.id == "s2")
    }

    @MainActor @Test func aViewerPageTakesTheLiveZoomBindingWhenItBecomesCurrent() throws {
        let box = ZoomBox()
        let live = Binding(get: { box.zoomed }, set: { box.zoomed = $0 })
        let image = UIGraphicsImageRenderer(size: CGSize(width: 40, height: 40)).image { ctx in
            UIColor.gray.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 40, height: 40))
        }
        // Off page first (constant binding), then the same view becomes the current page.
        let host = UIHostingController(rootView: QaZoomableImage(image: image, zoomed: .constant(false), reduceMotion: true))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 320, height: 480))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        settle(host.view)
        let scroll = try #require(Self.scrollView(in: host.view))
        host.rootView = QaZoomableImage(image: image, zoomed: live, reduceMotion: true)
        settle(host.view)
        #expect(Self.scrollView(in: host.view) === scroll)
        scroll.setZoomScale(QaScreenshotViewer.doubleTapScale, animated: false)
        #expect(box.zoomed)
        scroll.setZoomScale(1, animated: false)
        #expect(!box.zoomed)
    }

    @MainActor @Test func aViewerPictureFitsOnceItsScrollViewHasItsSize() throws {
        // A tall picture (800 x 1600) must fit the viewport, not keep its own size.
        let image = UIGraphicsImageRenderer(size: CGSize(width: 800, height: 1600)).image { ctx in
            UIColor.gray.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 800, height: 1600))
        }
        let host = UIHostingController(rootView: QaZoomableImage(image: image, zoomed: .constant(false), reduceMotion: true))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 738))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        settle(host.view)
        let scroll = try #require(Self.scrollView(in: host.view))
        let imageView = try #require(scroll.subviews.compactMap { $0 as? UIImageView }.first { $0.image === image })
        #expect(scroll.bounds.width > 0 && scroll.bounds.height > 0)
        #expect(imageView.frame.size == scroll.bounds.size)
        #expect(scroll.contentSize == scroll.bounds.size)
    }

    @MainActor @Test func viewerCaptionAndCounterGrowWithTheTextSize() {
        func size(_ view: some View, _ type: DynamicTypeSize) -> CGSize {
            UIHostingController(rootView: view.environment(\.dynamicTypeSize, type))
                .sizeThatFits(in: CGSize(width: 390, height: CGFloat.greatestFiniteMagnitude))
        }
        let caption = QaViewerCaption(text: "Step 5 · Scan the QR code from the portal")
        #expect(size(caption, .accessibility3).height > size(caption, .large).height * 1.5)
        let counter = QaViewerCounter(page: 1, count: 3)
        #expect(size(counter, .accessibility3).height > size(counter, .large).height * 1.5)
    }

    @MainActor @Test func aCaptionTallerThanItsLimitScrollsAndAShortOneKeepsItsHeight() {
        func height(_ view: some View, _ type: DynamicTypeSize) -> CGFloat {
            UIHostingController(rootView: view.environment(\.dynamicTypeSize, type))
                .sizeThatFits(in: CGSize(width: 370, height: 874)).height
        }
        let long = QaViewerCaption(text: Self.longCaption, maxHeight: 200)
        #expect(height(long, .accessibility3) == 200)
        let short = QaViewerCaption(text: "Step 5 · Scan the QR code", maxHeight: 200)
        let natural = height(QaViewerCaption(text: "Step 5 · Scan the QR code"), .large)
        #expect(height(short, .large) == natural)
        #expect(natural < 100)
    }

    @MainActor @Test func aLongCaptionAtTheLargestTextLeavesThePictureStageAndTheBar() async throws {
        // The production viewer at a real phone size (402 x 874), accessibility extra extra
        // large, one picture with a 355-character caption.
        let model = AppModel()
        let image = UIGraphicsImageRenderer(size: CGSize(width: 800, height: 1600)).image { ctx in
            UIColor.gray.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 800, height: 1600))
        }
        model.qa.frames.rememberFull(image, for: "f-long")
        #expect(Self.longCaption.count == 355)
        let viewer = QaScreenshotViewer(frames: [QaViewerFrame(id: "f-long", caption: Self.longCaption)], start: 0, base: "http://127.0.0.1:1")
            .environment(model)
            .environment(\.dynamicTypeSize, .accessibility3)
            // A hosted view has no app scene (its phase reads as background): pictures load in front.
            .environment(\.scenePhase, .active)
        let host = UIHostingController(rootView: viewer)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 402, height: 874))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        for _ in 0..<5 {
            settle(host.view)
            try await Task.sleep(for: .milliseconds(100))
        }
        settle(host.view)
        // The picture is on screen and keeps most of the height; the caption takes its share.
        let zoom = try #require(Self.views(QaZoomScrollView.self, in: host.view).first)
        let stage = zoom.convert(zoom.bounds, to: window)
        #expect(stage.height >= 874 * 0.45)
        #expect(stage.minY >= 44)
        // The caption scrolls inside its share of the height, under the stage.
        let captionScroll = try #require(Self.views(UIScrollView.self, in: host.view).first { !($0 is QaZoomScrollView) && !$0.isPagingEnabled })
        let caption = captionScroll.convert(captionScroll.bounds, to: window)
        #expect(caption.height <= 874 * QaScreenshotViewer.captionShare + 1)
        #expect(caption.height >= 100)
        #expect(caption.minY >= stage.maxY)
    }

    static let longCaption = String(String(repeating: "Step 5 · Tap Pair on the laptop, then scan the QR code and wait for the green tick. ", count: 5).prefix(355))

    @MainActor private static func views<V: UIView>(_ type: V.Type, in view: UIView) -> [V] {
        var found: [V] = []
        if let v = view as? V { found.append(v) }
        for sub in view.subviews { found += views(type, in: sub) }
        return found
    }

    @MainActor @Test func aZoomedPictureStopsTheCurrentPagerAndFitTurnsItBackOn() {
        let box = ZoomBox()
        let coordinator = QaZoomableImage.Coordinator(zoomed: Binding(get: { box.zoomed }, set: { box.zoomed = $0 }), reduceMotion: true)
        let pager = UIScrollView(frame: CGRect(x: 0, y: 0, width: 320, height: 480))
        pager.isPagingEnabled = true
        let page = UIView(frame: pager.bounds)
        pager.addSubview(page)
        let scroll = QaZoomScrollView(frame: page.bounds)
        scroll.delegate = coordinator
        scroll.minimumZoomScale = 1
        scroll.maximumZoomScale = QaScreenshotViewer.maxScale
        let imageView = UIImageView(frame: scroll.bounds)
        scroll.addSubview(imageView)
        coordinator.imageView = imageView
        page.addSubview(scroll)
        #expect(QaZoomableImage.Coordinator.pager(of: scroll) === pager)
        scroll.setZoomScale(QaScreenshotViewer.doubleTapScale, animated: false)
        #expect(!pager.isScrollEnabled && box.zoomed)
        scroll.setZoomScale(1, animated: false)
        #expect(pager.isScrollEnabled && !box.zoomed)
    }

    @Test func anItem404AsksReadinessBeforeSayingRemoved() {
        typealias L = QaLandingState
        #expect(L.notFoundLanding(qualityMissing: false, checksQuality: true, readinessMissing: nil) == .checking)
        #expect(L.notFoundLanding(qualityMissing: false, checksQuality: true, readinessMissing: true) == .updateOrcha)
        #expect(L.notFoundLanding(qualityMissing: false, checksQuality: true, readinessMissing: false) == .removed)
        #expect(L.notFoundLanding(qualityMissing: true, checksQuality: false, readinessMissing: nil) == .updateOrcha)
        // A link to a project this phone has not paired: no readiness call, straight to removed.
        #expect(L.notFoundLanding(qualityMissing: false, checksQuality: false, readinessMissing: nil) == .removed)
    }

    @MainActor @Test func aLinkToAnUnpairedProjectKeepsTheOpenProjectAndSaysUnavailable() throws {
        let model = AppModel()
        let open = StoredContainer(id: "project-a", displayName: "A", baseUrl: "http://a.local",
                                   humanAgentId: nil, humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        model.containers = [open]
        model.selectedContainer = open
        model.selectedTab = .workflows
        let link = try #require(QaLink.parse(appURL: URL(string: "orcha://qa/unknown-project?view=scenarios&scenario=sc1")!))
        model.openQa(cid: link.cid, link: link.link)
        #expect(model.selectedContainer?.id == "project-a")
        #expect(model.selectedTab == .home)
        #expect(model.homePath == [.qa(.unavailable)])
    }

    @MainActor private func settle(_ view: UIView) {
        view.setNeedsLayout()
        view.layoutIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.1))
        view.layoutIfNeeded()
    }

    @MainActor private static func scrollView(in view: UIView) -> UIScrollView? {
        if let scroll = view as? UIScrollView { return scroll }
        for sub in view.subviews { if let found = scrollView(in: sub) { return found } }
        return nil
    }

    @Test func homeCardReloadsOnlyWithHomeOnScreen() {
        #expect(QualityHomeCard.isOnScreen(tab: .home, homePathIsEmpty: true))
        #expect(!QualityHomeCard.isOnScreen(tab: .workflows, homePathIsEmpty: true))
        #expect(!QualityHomeCard.isOnScreen(tab: .home, homePathIsEmpty: false))
    }

    @Test func pillCountsOnlyForWholeLists() {
        #expect(QaUx.wholeCount(27, limit: 50) == 27)
        #expect(QaUx.wholeCount(50, limit: 50) == nil)
        let full = QaTriageDto(untriaged: Array(repeating: QaFindingDto(id: "f"), count: 100))
        #expect(!QaUx.triageIsWhole(full))
        #expect(QaUx.triageIsWhole(QaTriageDto()))
    }

    @Test func pagingSteps() {
        #expect(QaPaging.next(after: 50) == 100)
        #expect(QaPaging.next(after: 100) == 200)
        #expect(QaPaging.next(after: 200) == nil)
        #expect(QaPaging.mayHaveMore(count: 50, limit: 50))
        #expect(!QaPaging.mayHaveMore(count: 37, limit: 50))
        #expect(!QaPaging.mayHaveMore(count: 200, limit: 200))
        #expect(QaPaging.reachedEnd(count: 200, limit: 200))
    }

    @Test func homeTabBadgeEqualsTheNeedsYouSection() {
        let tasks = [
            TaskDto(id: "t1", title: "Verify me", status: "needs_verification"),
            TaskDto(id: "t2", title: "Working", status: "in_progress"),
        ]
        let requests = [
            RequestDto(id: "q1", status: "open", payload: "p", targetId: "h1"),
            RequestDto(id: "q2", status: "open", payload: "p", targetId: "someone-else"),
        ]
        let qa = QaHomeData(available: true, runningCount: 0, draftCount: 6, draftPlatforms: ["ios"], openFindingCount: 0,
                            waitingRequests: [QaRequestDto(id: "r1", status: "requested")])
        let items = NeedsYou.items(tasks: tasks, requests: requests, humanId: "h1", qa: qa)
        // QA rows first: one per waiting time limit + one drafts row; then verify, then request.
        #expect(items.map(\.id) == ["qa-request:r1", "qa-drafts", "verify:t1", "request:q1"])
        let unavailable = QaHomeData(available: false, runningCount: 0, draftCount: 6, draftPlatforms: [], openFindingCount: 0,
                                     waitingRequests: [])
        #expect(NeedsYou.items(tasks: tasks, requests: requests, humanId: "h1", qa: unavailable).count == 2)
        #expect(NeedsYou.items(tasks: tasks, requests: requests, humanId: "h1", qa: nil).count == 2)
    }

    /// Older laptop on the Quality screen (Dana's design check, change C): chips go on a
    /// section 404; the pill row goes only once readiness says Quality itself is missing.
    @Test func olderLaptopHidesChipsAndPillsOnlyWhenQualityIsMissing() {
        let all = QualityScreen.chrome(sectionNotFound: false, qualityMissing: nil)
        #expect(all.pills && all.chips)
        let checking = QualityScreen.chrome(sectionNotFound: true, qualityMissing: nil)
        #expect(checking.pills && !checking.chips)
        let sectionOnly = QualityScreen.chrome(sectionNotFound: true, qualityMissing: false)
        #expect(sectionOnly.pills && !sectionOnly.chips)
        let missing = QualityScreen.chrome(sectionNotFound: true, qualityMissing: true)
        #expect(!missing.pills && !missing.chips)
    }

    @Test func metaLinesKeepTheirSeparatorAndCountsTogether() {
        #expect(QaUx.keepTogether("Stopped at the 20-minute time limit · 4 findings")
                == "Stopped at the 20-minute time limit\u{00A0}· 4 findings")
        #expect(QaUx.keepTogether("Check · iOS · 14 of 14 pass") == "Check\u{00A0}· iOS\u{00A0}· 14\u{00A0}of\u{00A0}14 pass")
        #expect(QaUx.keepTogether("6 drafts") == "6 drafts")
    }

    @Test func loadErrorsClassify() {
        #expect(QaLoadError.classify(OrchaApiError(status: 404, body: "")) == .notFound)
        #expect(QaLoadError.classify(OrchaAuthRequiredError()) == .signIn)
        #expect(QaLoadError.classify(URLError(.cannotConnectToHost)) == .offline)
        #expect(QaLoadError.classify(URLError(.timedOut)) == .offline)
        if case .failed = QaLoadError.classify(OrchaApiError(status: 500, body: "")) {} else { Issue.record("500 is a failure") }
    }
}

/// The viewer's zoom state, outside SwiftUI, for the binding test.
private final class ZoomBox: @unchecked Sendable {
    var zoomed = false
}

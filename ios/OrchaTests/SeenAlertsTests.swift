import Foundation
import Testing
@testable import Orcha

/// The background sweep: one alert per new item, and none again after a laptop slept.
@MainActor @Suite struct SeenAlertsTests {
    private typealias Coordinator = NotificationCoordinator

    private func answer(_ cid: String, _ ids: [String]?) throws -> Coordinator.Answer {
        guard let ids else { return .init(containerId: cid, items: nil) }
        let requests = ids.map { #"{"id":"\#($0)","type":"info","status":"open","payload":"Q","target_id":"me"}"# }
        let snap = try JSONDecoder().decode(ContainerSnapshot.self, from: Data(#"""
        {"container":{"id":"\#(cid)","name":"P","status":"active"},"agents":[],"tasks":[],"requests":[\#(requests.joined(separator: ","))]}
        """#.utf8))
        let stored = StoredContainer(id: cid, displayName: "P", baseUrl: "http://x", humanAgentId: "me", humanAlias: "h",
                                     pairingToken: nil, accessToken: nil, remoteBaseUrl: nil)
        return .init(containerId: cid, items: Coordinator.needsYou(snap, container: stored))
    }

    /// Runs the sweeps one after the other; gives the alerts of each.
    private func alerts(_ sweeps: [[(String, [String]?)]]) throws -> [[String]] {
        var seen: [String] = []
        return try sweeps.map { sweep in
            let result = Coordinator.compare(try sweep.map { try answer($0.0, $0.1) }, seen: seen)
            seen = result.seen
            return result.fresh.map(\.key)
        }
    }

    @Test func aProjectThatDidNotAnswerDoesNotAlertAgain() throws {
        let fired = try alerts([
            [("awake", ["a1"]), ("asleep", ["s1", "s2"])],
            [("awake", ["a1"]), ("asleep", nil)],
            [("awake", ["a1"]), ("asleep", ["s1", "s2"])],
        ])
        #expect(fired == [["awake|request|a1", "asleep|request|s1", "asleep|request|s2"], [], []])
    }

    @Test func aNewItemAfterTheSleepAlertsOnce() throws {
        let fired = try alerts([
            [("asleep", ["s1"])],
            [("asleep", nil)],
            [("asleep", ["s1", "s2"])],
            [("asleep", ["s1", "s2"])],
        ])
        #expect(fired == [["asleep|request|s1"], [], ["asleep|request|s2"], []])
    }

    @Test func aResolvedItemLeavesTheSeenList() throws {
        let seen = ["p|request|r1", "p|request|r2"]
        #expect(Coordinator.compare([try answer("p", ["r2"])], seen: seen).seen == ["p|request|r2"])
        // It comes back later: a new alert.
        #expect(try alerts([[("p", ["r1"])], [("p", [])], [("p", ["r1"])]]) == [["p|request|r1"], [], ["p|request|r1"]])
    }

    @Test func aProjectThatIsNoLongerPairedLeavesTheSeenList() throws {
        let seen = ["gone|request|g1", "p|request|r1", "p2|request|x"]
        #expect(Coordinator.compare([try answer("p", nil)], seen: seen).seen == ["p|request|r1"])
    }

    @Test func theNumberOnTheAppIconDoesNotDropWhileALaptopSleeps() throws {
        let first = Coordinator.counts([try answer("a", ["1"]), try answer("s", ["1", "2"])], before: [:])
        #expect(first == ["a": 1, "s": 2])
        let asleep = Coordinator.counts([try answer("a", []), try answer("s", nil)], before: first)
        #expect(asleep == ["a": 0, "s": 2])
        // A project that is not paired any more has no number, and one that never answered has none.
        #expect(Coordinator.counts([try answer("a", []), try answer("new", nil)], before: asleep) == ["a": 0])
    }

    @Test func anAlertGoesWhenItsItemWasHandledSomewhereElse() throws {
        let delivered = ["a|request|1", "a|request|2", "s|request|1", "orcha-test"]
        #expect(Coordinator.finished(delivered, [try answer("a", ["2"]), try answer("s", nil)]) == ["a|request|1"])
        #expect(Coordinator.finished(delivered, [try answer("a", nil), try answer("s", nil)]).isEmpty)
    }

    @Test func aProjectThatWasNeverOpenedHasItsPersonFromTheAnswer() throws {
        func stored(_ person: String?, _ name: String?) -> StoredContainer {
            StoredContainer(id: "p", displayName: "P", baseUrl: "http://x", humanAgentId: person, humanAlias: name, pairingToken: nil, remoteBaseUrl: nil)
        }
        func snap(_ people: String) throws -> ContainerSnapshot {
            try JSONDecoder().decode(ContainerSnapshot.self, from: Data(#"""
            {"container":{"id":"p","name":"P","status":"active"},"agents":[{"id":"a1","alias":"Ann","kind":"ai"},\#(people)],"tasks":[],
             "requests":[{"id":"r1","type":"info","status":"open","payload":"Q","target_id":"h2"}]}
            """#.utf8))
        }
        let two = try snap(#"{"id":"h1","alias":"Bo","kind":"human"},{"id":"h2","alias":"Kedar","kind":"human"}"#)
        #expect(stored(nil, "Kedar").withPerson(from: two).humanAgentId == "h2")
        #expect(Coordinator.needsYou(two, container: stored(nil, "Kedar").withPerson(from: two)).map(\.key) == ["p|request|r1"])
        // Never a guess between two people, and a saved person stays.
        #expect(stored(nil, "Cy").withPerson(from: two).humanAgentId == nil && stored("h1", "Bo").withPerson(from: two).humanAgentId == "h1")
        #expect(stored(nil, nil).withPerson(from: try snap(#"{"id":"h2","alias":"Kedar","kind":"human"}"#)).humanAgentId == "h2")
    }
}

/// What the app writes for the Home Screen widget.
@Suite struct WidgetStateTests {
    private func row(_ id: String, _ verify: Int = 0) -> WidgetWorkspace {
        WidgetWorkspace(id: id, name: id, verify: verify, plans: 0, escalations: 0, agents: [], headline: nil, updatedAt: .distantPast)
    }

    @Test func onlyAnOpenedProjectMovesToTheFront() {
        let all = [row("a"), row("b")]
        let checked = WidgetStore.placed(row("b", 3), in: all, opened: false)
        #expect(checked.map(\.id) == ["a", "b"] && checked[1].verify == 3)
        #expect(WidgetStore.placed(row("c"), in: all, opened: false).map(\.id) == ["a", "b", "c"])
        #expect(WidgetStore.placed(row("b", 3), in: all, opened: true).map(\.id) == ["b", "a"])
        #expect(WidgetStore.placed(row("n"), in: (1...8).map { row("\($0)") }, opened: true).map(\.id) == ["n"] + (1...7).map(String.init))
    }

    @Test func aReadThatWorksHasItsTimeAndEndsTheSign() throws {
        var old = row("p", 1)
        old.signedOut = true
        let snap = try JSONDecoder().decode(ContainerSnapshot.self, from: Data(#"""
        {"container":{"id":"p","name":"P","status":"active"},"agents":[{"id":"a1","alias":"Ann","kind":"ai","status":"working"}],"tasks":[],"requests":[]}
        """#.utf8))
        let stored = StoredContainer(id: "p", displayName: "Mine", baseUrl: "http://x", humanAgentId: "h1", humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let new = WidgetPublisher.row(snap, container: stored, headline: nil, previous: old, now: now)
        #expect(new.updatedAt == now && new.signedOut == nil && new.verify == 0 && new.name == "Mine" && new.agents.map(\.status) == ["working"])
    }

    /// Row 494: a headline is about the numbers that it was made with.
    @Test func aHeadlineLeavesWhenItsNumbersChange() throws {
        let stored = StoredContainer(id: "p", displayName: "P", baseUrl: "http://x", humanAgentId: "h1", humanAlias: nil, pairingToken: nil, remoteBaseUrl: nil)
        func made(verify: Int, requests: Int = 0, headline: String? = nil, after old: WidgetWorkspace?) throws -> WidgetWorkspace {
            let tasks = (0..<verify).map { #"{"id":"t\#($0)","title":"T","status":"needs_verification"}"# }.joined(separator: ",")
            let asks = (0..<requests).map { #"{"id":"r\#($0)","type":"info","status":"open","target_id":"h1"}"# }.joined(separator: ",")
            let json = #"{"container":{"id":"p","name":"P","status":"active"},"agents":[],"tasks":[\#(tasks)],"requests":[\#(asks)]}"#
            let snap = try JSONDecoder().decode(ContainerSnapshot.self, from: Data(json.utf8))
            return WidgetPublisher.row(snap, container: stored, headline: headline, previous: old)
        }
        let first = try made(verify: 2, headline: "Two results wait.", after: nil)
        #expect(first.verify == 2 && first.headline == "Two results wait.")
        let same = try made(verify: 2, after: first)
        #expect(same.headline == "Two results wait.")
        #expect(try made(verify: 1, after: same).headline == nil)
        #expect(try made(verify: 2, requests: 1, after: same).headline == nil)
        #expect(try made(verify: 1, headline: "One result waits.", after: same).headline == "One result waits.")
    }

    @Test func numbersOfAnOlderAppStillLoad() throws {
        let saved = #"[{"id":"p","name":"P","verify":1,"plans":0,"escalations":0,"agents":[],"updatedAt":0}]"#
        let rows = try JSONDecoder().decode([WidgetWorkspace].self, from: Data(saved.utf8))
        #expect(rows.first?.signedOut == nil && rows.first?.needsYou == 1)
    }
}

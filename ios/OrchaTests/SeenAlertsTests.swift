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
}

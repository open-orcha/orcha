import Foundation
import Testing
@testable import Orcha

/// Parity 6, agents: the words and rules the iPhone copies from the Android agent page.

@MainActor
@Suite struct AgentParityTests {
    // Row 280: a cadence that is not a preset shows as one more option, after the presets.
    @Test func aCustomCadenceIsItsOwnOption() {
        let presets = AutoWakeSheet.options(current: nil).map(\.1)
        #expect(presets == ["Off", "5m", "15m", "1h"])
        #expect(AutoWakeSheet.options(current: 900).map(\.1) == presets)
        let custom = AutoWakeSheet.options(current: 7200)
        #expect(custom.map(\.1) == ["Off", "5m", "15m", "1h", "Every 2h"])
        #expect(custom.last?.0 == 7200)
        #expect(AutoWakeSheet.options(current: 600).last?.1 == "Every 10m")
    }

    // Row 280: the custom option is read-only; a tap on it keeps the choice (Android onSelect).
    @Test func theCustomOptionCannotBePicked() {
        #expect(AutoWakeSheet.pick(7200, into: 300) == 300)
        #expect(AutoWakeSheet.pick(900, into: 7200) == 900)
        #expect(AutoWakeSheet.pick(nil, into: 7200) == nil)
    }

    // Row 283: each manager up the line says its level and kind (Android ChainRow).
    @Test func eachManagerSaysItsLevel() {
        let milo = ReportsToChainEntry(id: "m", alias: "Milo", kind: "ai", terminated: false)
        let kedar = ReportsToChainEntry(id: "k", alias: "Kedar", kind: "human", terminated: nil)
        let old = ReportsToChainEntry(id: "o", alias: " ", kind: "ai", terminated: true)
        #expect(AgentReportsToRow.chainSubtitle(milo, depth: 0) == "Direct manager · AI agent")
        #expect(AgentReportsToRow.chainSubtitle(kedar, depth: 1) == "Manager · 1 level up · Human")
        #expect(AgentReportsToRow.chainSubtitle(old, depth: 2) == "Manager · 2 levels up · AI agent · Retired")
        #expect(AgentReportsToRow.name(old) == "Unknown")
        #expect(AgentReportsToRow.name(milo) == "Milo")
    }

    // Row 284: the picker says why some agents are missing (Android ManagerPickerSheet).
    @Test func thePickerExplainsTheLoop() {
        #expect(ReportsToPickerSheet.loopNote("Rosa") == "Agents that already report to Rosa aren't listed — that would make a loop.")
    }

    // Row 293: a prompt is not shown in full in the restore confirmation.
    @Test func aPromptRestoreLineIsShort() {
        let long = String(repeating: "You are Rosa. ", count: 400)
        #expect(AgentConfigHistoryUx.restoreLine(field: "system_prompt", current: .string(long), target: .string("Short"))
            == "Prompt: replaced with this version's prompt")
        #expect(AgentConfigHistoryUx.restoreLine(field: "role", current: .string("Designer"), target: .string("Backend engineer"))
            == "Role: Designer → Backend engineer")
        #expect(AgentConfigHistoryUx.restoreLine(field: "auto_wake_interval_secs", current: .null, target: .number(3600))
            == "Auto-wake: Off → \(AgentConfigHistoryUx.value("auto_wake_interval_secs", .number(3600)))")
    }

    // Person page header (team lead decision on request 9a285a0a): copy Android AgentDetailContent.
    @Test func aPersonHeaderMatchesAndroid() {
        let maya = AgentDto(id: "h", alias: "Maya", kind: "human", status: "idle", githubLogin: "maya", memberRole: "member")
        #expect(AgentDetailScreen.subtitle(maya) == "Human authority")
        var lead = maya; lead.role = "Design lead"
        #expect(AgentDetailScreen.subtitle(lead) == "Design lead")
        #expect(AgentDetailScreen.subtitle(AgentDto(id: "a", alias: "Rosa", kind: "ai")) == "agent")
        #expect(!AgentDetailScreen.showsStatus(maya))
        #expect(AgentDetailScreen.showsStatus(AgentDto(id: "a", alias: "Rosa", kind: "ai", status: "idle")))
        #expect(!AgentDetailScreen.showsMeta(maya))
        var seen = maya; seen.lastActive = "2026-12-25T09:00:00Z"
        #expect(AgentDetailScreen.showsMeta(seen))
        #expect(AgentDetailScreen.showsMeta(AgentDto(id: "a", alias: "Rosa", kind: "ai", model: "claude-opus-5-5")))
    }

    // Row 290 (Code Reviewer round 1): a request count always lands on the Requests list, as
    // Android does (MainActivity.kt:354-357). Pages open on that tab close, and a sheet over the
    // tabs gets the signal to close.
    @Test func aRequestCountOpensTheRequestsList() {
        let model = AppModel()
        model.selectedTab = .agents
        model.requestsPath = [.request("r1"), .agent("a1")]
        let visits = model.requestsVisits
        model.openRequestsList()
        #expect(model.selectedTab == .requests)
        #expect(model.requestsPath.isEmpty)
        #expect(model.requestsVisits == visits + 1)
        model.requestsPath = [.request("r2")]
        model.openRequestsList()
        #expect(model.requestsPath.isEmpty && model.requestsVisits == visits + 2)
    }
}

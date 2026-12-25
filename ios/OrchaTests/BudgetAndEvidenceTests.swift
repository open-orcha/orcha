import Foundation
import Testing
@testable import Orcha

/// iPhone parity (task 895d3eed): figures behind a spending suggestion (row 125), plan usage that
/// reaches no server (130), spend of every agent (136), budget field typing mistakes, and the
/// Quality words of rows 406 and 407.
@Suite struct BudgetAndEvidenceTests {

    private func insight(_ evidence: String) throws -> InsightDto {
        try JSONDecoder().decode(InsightDto.self, from: Data("""
        {"id":"x:1","severity":"high","title":"T","detail":"D","action":"A","evidence":\(evidence)}
        """.utf8))
    }

    @Test func evidenceReadsAsLabelledFiguresInTheServersOrder() throws {
        #expect(try UsageUx.evidenceChips(insight("""
        {"agent_alias":"Atlas","cache_read_input_tokens":346600,"input_tokens":37500000,"cache_hit_ratio":0.0091,"runs":1234}
        """)) == ["Agent Atlas", "Cache reads 346.6K", "Input tokens 37.5M", "Cache hit 0.9%", "Runs 1,234"])
        #expect(try UsageUx.evidenceChips(insight("""
        {"agent_alias":"Atlas","tiny_runs":9,"total_runs":10,"tiny_fraction":0.9}
        """)) == ["Agent Atlas", "Tiny runs 9", "Runs 10", "Tiny share 90%"])
        #expect(try UsageUx.evidenceChips(insight("""
        {"cache_read_input_tokens":5,"cache_creation_input_tokens":10,"read_to_creation_ratio":0.5,"runs":1}
        """)) == ["Cache reads 5", "Cache writes 10", "Reads per write 0.5×", "Runs 1"])
    }

    @Test func evidenceDropsIdsAndNestedValues() throws {
        #expect(try UsageUx.evidenceChips(insight("""
        {"task_id":"t1","task_title":"Long name","task_cost_usd":12.5,"window_cost_usd":25,"fraction":0.5,"parts":{"a":1},"note":null}
        """)) == ["Task cost $12.50", "Window total $25.00", "Share of spend 50%"])
        #expect(try UsageUx.evidenceChips(insight("""
        {"wait_seconds":125,"is_loop":true,"saved_usd":3,"score":1.256}
        """)) == ["Is loop yes", "Saved $3.00", "Score 1.26", "Wait seconds 2m 5s"])
        #expect(try UsageUx.evidenceChips(insight("{}")).isEmpty)
    }

    @Test func aLoneDollarSignOrPartOfATokenIsAMistake() {
        for raw in ["$", " $ ", ",", "0x1F", "1e3", "12f", "1.2.3", "inf"] {
            #expect(AgentBudgetUx.parseLimit(raw, integer: false) == .invalid, "\(raw)")
        }
        for raw in ["1.5", "$", "2.0", "99999999999999999999"] {
            #expect(AgentBudgetUx.parseLimit(raw, integer: true) == .invalid, "\(raw)")
        }
        #expect(AgentBudgetUx.parseLimit("  \n", integer: false) == .none)
        #expect(AgentBudgetUx.parseLimit(" $ 12.5 ", integer: false) == .value(12.5))
        #expect(AgentBudgetUx.parseLimit("2,000,000", integer: true) == .value(2_000_000))
    }

    @Test func anAgentsLineShowsSpendAndTokensWithTheirLimits() throws {
        func budget(_ json: String) throws -> AgentBudgetDto { try JSONDecoder().decode(AgentBudgetDto.self, from: Data(json.utf8)) }
        #expect(try AgentBudgetUx.usageLine(budget("""
        {"alias":"Atlas","limits":{"usd":5,"tokens":2000000},"usage":{"spend_usd":1.2,"tokens":45000,"runs":3}}
        """)) == "$1.20 of $5.00 · 45k tokens of 2M")
        #expect(try AgentBudgetUx.usageLine(budget("""
        {"alias":"Atlas","limits":{},"usage":{"spend_usd":1.2,"tokens":812,"runs":3}}
        """)) == "$1.20 · 812 tokens")
    }

    @Test func offlineTextNamesTheItemAndALongQuestionIsCut() {
        #expect(QaUx.offlineItemMessage("This run") == "This run opens when your laptop is back.")
        #expect(QaUx.offlineItemMessage(nil) == "This item opens when your laptop is back.")
        #expect(QaUx.waitingQuestion(" Which account? \n") == "Which account?")
        let long = String(repeating: "a", count: 199) + " " + String(repeating: "b", count: 40)
        #expect(QaUx.waitingQuestion(long) == String(repeating: "a", count: 199) + "…")
    }

    @MainActor @Test func planUsageSaysWhenNoServerAnswered() async throws {
        let model = PlanUsageModel()
        await model.refresh(bases: ["http://127.0.0.1:1"])
        #expect(model.loaded && model.providers.isEmpty)
        #expect(model.unreachable)
        let server = try await StubServer { .init(status: $0.path == "/api/plan-usage" ? 200 : 404, json: #"{"snapshots":[]}"#) }
        await model.refresh(bases: ["http://127.0.0.1:1", server.base])
        #expect(!model.unreachable, "one server answered: there is just no usage yet")
        await model.refresh(bases: [])
        #expect(!model.unreachable)
    }
}

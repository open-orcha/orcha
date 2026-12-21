import Foundation
import Testing
@testable import Orcha

/// GH #432 — Fable 5.1 leaves the offered catalog (`/api/models`), but agents, runs and
/// config history that already used it must still read as a Claude model with a readable
/// name. The picker offers exactly the server catalog; nothing re-inserts a saved model.
/// Task cbba072e — the same holds for the superseded Codex models (gpt-6-astra, gpt-5.6-*,
/// gpt-5.5, gpt-5.4, gpt-5.4-mini, gpt-5.3-codex-spark): the catalog offers only the newest
/// Codex model of each line, and old ids in history keep their OpenAI mark.
/// Task 1a67fbe4 — Opus 5.6 and Sonnet 5.6 replace Opus 5.5 and Sonnet 5.5: the catalog offers
/// the 5.6 models only, and 5.5 ids in agents, runs and usage keep the Claude mark and their own
/// readable name (never the 5.6 catalog name).
@MainActor
@Suite("Model catalog removal (GH #432)")
struct ModelCatalogRemovalTests {
    /// `/api/models` as the server returns it after the removals (the live shape, extra
    /// `reasoning_efforts` key included, with `claude-fable-5-1`, the old Codex ids and the Claude
    /// 5.5 ids gone).
    private static let catalogJson = #"""
    {"models":[
     {"id":"claude-fable-5-2","name":"Fable 5.2","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
     {"id":"claude-opus-5-6","name":"Opus 5.6","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
     {"id":"claude-sonnet-5-6","name":"Sonnet 5.6","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
     {"id":"claude-fable-5","name":"Fable 5","runtime":"claude","reasoning_efforts":["low","medium","high","xhigh","max"]},
     {"id":"claude-haiku-4-5-20251001","name":"Haiku 4.5","runtime":"claude","reasoning_efforts":["low","medium","high"]},
     {"id":"gpt-6.3-astra","name":"GPT-6.3 Astra","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
     {"id":"gpt-6.2-sol","name":"GPT-6.2 Sol","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
     {"id":"gpt-6.1-terra","name":"GPT-6.1 Terra","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max","ultra"]},
     {"id":"gpt-6-luna","name":"GPT-6 Luna","runtime":"codex","reasoning_efforts":["low","medium","high","xhigh","max"]}
    ]}
    """#

    private func catalog() throws -> [ModelDto] {
        try JSONDecoder().decode(ModelsResponse.self, from: Data(Self.catalogJson.utf8)).models
    }

    @Test func catalogDecodesWithoutFable51() throws {
        let ids = try catalog().map(\.id)
        #expect(ids.contains("claude-fable-5-2"))
        #expect(!ids.contains("claude-fable-5-1"))
    }

    @Test func pickerOffersExactlyTheServerCatalog() throws {
        let models = try catalog()
        let groups = ModelPickerSheet.groups(models)
        let offered = groups.flatMap { $0.1.map(\.id) }
        #expect(Set(offered) == Set(models.map(\.id)))
        #expect(offered.count == models.count)
        #expect(!offered.contains("claude-fable-5-1"))
        #expect(groups.map(\.0) == ["Claude", "OpenAI"])
        let claude = groups.first { $0.0 == "Claude" }?.1.map(\.id) ?? []
        #expect(claude.first == "claude-fable-5-2") // server order kept within a group
    }

    @Test func emptyCatalogOffersNothing() {
        // No private fallback list: an empty/failed catalog shows no rows.
        #expect(ModelPickerSheet.groups([]).isEmpty)
    }

    @Test func historicalFable51KeepsProviderAndName() throws {
        let models = try catalog()
        #expect(ModelProvider.for("claude-fable-5-1") == .claude)
        // Not in the catalog → readable id; must not borrow the "Fable 5" catalog name.
        #expect(UsageUx.modelName("claude-fable-5-1", catalog: models) == "Claude Fable 5.1")
        #expect(UsageUx.modelName("claude-fable-5-2", catalog: models) == "Fable 5.2")
        #expect(UsageUx.modelName("claude-fable-5", catalog: models) == "Fable 5")
        #expect(AgentConfigHistoryUx.value("model", .string("claude-fable-5-1")) == "claude-fable-5-1")
    }

    private static let removedCodex = [
        "gpt-6-astra", "gpt-5.6-sol", "gpt-5.6-terra", "gpt-5.6-luna",
        "gpt-5.5", "gpt-5.4", "gpt-5.4-mini", "gpt-5.3-codex-spark",
    ]

    @Test func openAIGroupOffersOnlyTheNewestCodexModels() throws {
        let groups = ModelPickerSheet.groups(try catalog())
        let openAI = groups.first { $0.0 == "OpenAI" }?.1.map(\.id) ?? []
        #expect(openAI == ["gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna"])
        let offered = Set(groups.flatMap { $0.1.map(\.id) })
        #expect(offered.isDisjoint(with: Self.removedCodex))
    }

    @Test func historicalCodexIdsKeepTheOpenAIMarkAndRawId() throws {
        let models = try catalog()
        for id in Self.removedCodex {
            #expect(ModelProvider.for(id) == .openai)
            #expect(AgentConfigHistoryUx.value("model", .string(id)) == id)
            // Not in the catalog → a readable id, never the replacement's catalog name.
            let name = UsageUx.modelName(id, catalog: models)
            #expect(name != nil)
            #expect(!models.contains { $0.name == name })
        }
        #expect(UsageUx.modelName("gpt-6.3-astra", catalog: models) == "GPT-6.3 Astra")
    }

    private static let removedClaude55 = ["claude-opus-5-5": "Claude Opus 5.5", "claude-sonnet-5-5": "Claude Sonnet 5.5"]

    @Test func claudeGroupOffersOpusAndSonnet56NotThe55Models() throws {
        let groups = ModelPickerSheet.groups(try catalog())
        let claude = groups.first { $0.0 == "Claude" }?.1.map(\.id) ?? []
        #expect(Array(claude.prefix(3)) == ["claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"])
        #expect(Set(claude).isDisjoint(with: Self.removedClaude55.keys))
        let names = groups.flatMap { $0.1.compactMap(\.name) }
        #expect(!names.contains("Opus 5.5") && !names.contains("Sonnet 5.5"))
    }

    @Test func historicalClaude55IdsKeepTheClaudeMarkAndTheirOwnName() throws {
        let models = try catalog()
        for (id, name) in Self.removedClaude55 {
            #expect(ModelProvider.for(id) == .claude)
            #expect(AgentConfigHistoryUx.value("model", .string(id)) == id)
            // Not in the catalog → its own readable name, never the 5.6 successor's catalog name.
            #expect(UsageUx.modelName(id, catalog: models) == name)
        }
        #expect(UsageUx.modelName("claude-opus-5-6", catalog: models) == "Opus 5.6")
        #expect(UsageUx.modelName("claude-sonnet-5-6", catalog: models) == "Sonnet 5.6")
    }
}

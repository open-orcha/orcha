import Foundation
import Testing
@testable import Orcha

@Suite("ModelProvider mapping")
struct ModelProviderTests {
    @Test("Claude model ids and runtime map to Claude", arguments: [
        "claude", "claude-opus-4-1", "opus", "Sonnet 4.5", "claude-haiku-4-5", "fable", "anthropic", " CLAUDE ",
        "claude-fable-5-1", "claude-fable-5-2",
    ])
    func claude(_ input: String) {
        #expect(ModelProvider.for(input) == .claude)
    }

    @Test("OpenAI model ids and runtime map to OpenAI", arguments: [
        "codex", "gpt-5", "gpt-5-codex", "GPT-4o", "o1", "o3", "o4-mini", "openai/o3-pro", "openai",
    ])
    func openai(_ input: String) {
        #expect(ModelProvider.for(input) == .openai)
    }

    @Test("Gemini model ids (current and retired) and runtime map to Google", arguments: [
        "gemini", "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite",
        "gemini-2.5-pro", "gemini-4-hydrogen", " GEMINI-HELIUM ", "Google",
    ])
    func google(_ input: String) {
        #expect(ModelProvider.for(input) == .google)
    }

    @Test("Unknown, blank or nil map to nil", arguments: [
        nil, "", "   ", "default", "llama3", "foo3", "aider", "mistral-o1x",
    ] as [String?])
    func none(_ input: String?) {
        #expect(ModelProvider.for(input) == nil)
    }

    @Test func labelsAndAssets() {
        #expect(ModelProvider.claude.label == "Claude")
        #expect(ModelProvider.openai.label == "OpenAI")
        #expect(ModelProvider.google.label == "Google")
        #expect(ModelProvider.claude.assetName == "BrandClaude")
        #expect(ModelProvider.openai.assetName == "BrandOpenAI")
        #expect(ModelProvider.google.assetName == "BrandGemini")
    }

    @Test @MainActor func pickerGroupsGeminiUnderGoogleAfterOpenAI() throws {
        let json = #"""
        {"models":[
         {"id":"gemini-4-carbon","name":"Gemini 4 Carbon","runtime":"gemini"},
         {"id":"llama3","name":"Llama 3","runtime":"ollama"},
         {"id":"gpt-6.3-astra","name":"GPT-6.3 Astra","runtime":"codex"},
         {"id":"gemini-4-neon","name":"Gemini 4 Neon","runtime":"gemini"},
         {"id":"claude-opus-5-6","name":"Opus 5.6","runtime":"claude"},
         {"id":"gemini-helium","name":"Gemini Helium","runtime":"gemini"},
         {"id":"gemini-3.5-flash-lite","name":"Gemini 3.5 Flash-Lite","runtime":"gemini"}
        ]}
        """#
        let models = try JSONDecoder().decode(ModelsResponse.self, from: Data(json.utf8)).models
        let groups = ModelPickerSheet.groups(models)
        #expect(groups.map(\.0) == ["Claude", "OpenAI", "Google", "ollama"])
        let google = groups.first { $0.0 == "Google" }?.1.map(\.id) ?? []
        #expect(google == ["gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite"])
        // The group header's mark resolves from its label.
        #expect(ModelProvider.for("Google") == .google)
    }
}

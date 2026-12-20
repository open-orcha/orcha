import Foundation
import Testing
@testable import Orcha

/// A 1:1 Swift Testing port of the Android `RunFeedTest.kt`: the run-line classifier
/// (RunFeed.classifyLine / classifyCodex, web app.js 1288-1439) against captured real
/// stream-json lines — narration, thinking, tool calls, orcha self-actions, results,
/// system frames, codex events, and the non-JSON fallback.
@Suite struct RunFeedTests {
    @Test func assistantTextBecomesNarration() {
        let rows = RunFeed.classifyLine(
            #"{"type":"assistant","message":{"content":[{"type":"text","text":"Investigating the four issues now."}]}}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "narrate")
        #expect(rows[0].label == "narration")
        #expect(rows[0].text == "Investigating the four issues now.")
    }

    @Test func assistantThinkingCollapsesWithDetail() {
        let rows = RunFeed.classifyLine(
            #"{"type":"assistant","message":{"content":[{"type":"thinking","thinking":"secret chain of thought"}]}}"#
        )
        #expect(rows[0].type == "think")
        #expect(rows[0].text == "(thinking)")
        #expect(rows[0].detail == "secret chain of thought")
    }

    @Test func toolUseShowsNameWithInputAsDetail() {
        let rows = RunFeed.classifyLine(
            #"{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"ls -la"}}]}}"#
        )
        #expect(rows[0].type == "tool")
        #expect(rows[0].text == "Bash")
        #expect(rows[0].detail?.contains("ls -la") == true)
    }

    @Test func orchaSelfActionToolCallIsADecisionRow() {
        // selfAction: input hitting an orcha skill/API path flips tool → orcha-action
        let rows = RunFeed.classifyLine(
            #"{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"curl /api/tasks/123/done"}}]}}"#
        )
        #expect(rows[0].type == "decision")
        #expect(rows[0].label == "orcha-action")
    }

    @Test func toolResultRowAndDecisionResultRow() {
        let plain = RunFeed.classifyLine(
            #"{"type":"user","message":{"content":[{"type":"tool_result","content":"total 12"}]}}"#
        )
        #expect(plain[0].type == "result")
        #expect(plain[0].detail == "total 12")

        let decision = RunFeed.classifyLine(
            #"{"type":"user","message":{"content":[{"type":"tool_result","content":"{\"decision_id\":\"abc\"}"}]}}"#
        )
        #expect(decision[0].type == "decision")
    }

    @Test func systemInitIsBootAndResultIsDone() {
        let boot = RunFeed.classifyLine(#"{"type":"system","subtype":"init","cwd":"/repo"}"#)
        #expect(boot[0].type == "boot")
        #expect(boot[0].text.contains("/repo"))

        let done = RunFeed.classifyLine(#"{"type":"result","subtype":"success","result":"all four fixed"}"#)
        #expect(done[0].type == "done")
    }

    @Test func codexReasoningAndExecMap() {
        let reasoning = RunFeed.classifyLine(
            #"{"msg":{"type":"agent_reasoning_section_break"},"id":"1"}"#
        )
        #expect(reasoning[0].type == "think")

        let exec = RunFeed.classifyLine(
            #"{"msg":{"type":"exec_command_begin","command":["bash","-lc","ls"]},"id":"2"}"#
        )
        #expect(exec[0].type == "tool")
        #expect(exec[0].text == "exec")
    }

    @Test func nonJsonLineFallsBackToPlainLogRow() {
        let rows = RunFeed.classifyLine("plain progress text from a legacy worker")
        #expect(rows.count == 1)
        #expect(rows[0].type == "narrate")
        #expect(rows[0].label == "log")
    }

    @Test func blankLineYieldsNothing() {
        #expect(RunFeed.classifyLine("   ").isEmpty)
    }

    @Test func multiBlockAssistantMessageYieldsOneRowPerBlock() {
        let rows = RunFeed.classifyLine(
            #"""
            {"type":"assistant","message":{"content":[
                {"type":"text","text":"Running tests."},
                {"type":"tool_use","name":"Bash","input":{"command":"./gradlew test"}}
            ]}}
            """#
        )
        #expect(rows.count == 2)
        #expect(rows[0].type == "narrate")
        #expect(rows[1].type == "tool")
    }

    // GH #378: text cut at a character limit keeps the whole of it in the tap-to-expand detail.
    @Test func longPlainLogLineKeepsTheWholeLineInDetail() {
        let line = String(repeating: "x", count: 300)
        let rows = RunFeed.classifyLine(line)
        #expect(rows.count == 1)
        #expect(rows[0].text.count == 240)
        #expect(rows[0].text.hasSuffix("…"))
        #expect(rows[0].detail == line)
    }

    @Test func shortPlainLogLineHasNoDetail() {
        #expect(RunFeed.classifyLine("short line").first?.detail == nil)
    }

    @Test func longRunResultKeepsTheWholeResultInDetail() {
        let result = String(repeating: "r", count: 250)
        let rows = RunFeed.classifyLine(#"{"type":"result","result":"\#(result)"}"#)
        #expect(rows.count == 1)
        #expect(rows[0].label == "run-complete")
        #expect(rows[0].text.hasSuffix("…"))
        #expect(rows[0].detail?.contains(result) == true)
    }

    // MARK: Gemini CLI `-o stream-json` lines

    /// Classifies lines one by one and assembles them the way the app's feeds do.
    private func feed(_ lines: [String]) -> [RunFeedRow] {
        var rows: [RunFeedRow] = []
        for line in lines { RunFeed.append(RunFeed.classifyLine(line), to: &rows) }
        return rows
    }

    @Test func geminiInitIsWakeBoot() {
        let rows = RunFeed.classifyLine(
            #"{"type":"init","timestamp":"2026-12-20T20:00:00.000Z","session_id":"5f0c","model":"gemini-helium"}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "boot")
        #expect(rows[0].label == "wake")
        #expect(rows[0].text == "wake start · model gemini-helium")
    }

    @Test func geminiUserMessageIsInjectedPrompt() {
        let rows = RunFeed.classifyLine(
            #"{"type":"message","timestamp":"2026-12-20T20:00:00.000Z","role":"user","content":"Pick up task 42."}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "boot")
        #expect(rows[0].label == "injected prompt")
        #expect(rows[0].text == "Pick up task 42.")
    }

    @Test func geminiAssistantDeltasJoinIntoOneNarrationRow() {
        let chunk = { (text: String) in
            #"{"type":"message","timestamp":"2026-12-20T20:00:01.000Z","role":"assistant","content":"\#(text)","delta":true}"#
        }
        let one = RunFeed.classifyLine(chunk("I'll"))
        #expect(one.count == 1)
        #expect(one[0].type == "narrate")
        #expect(one[0].delta)

        let rows = feed([
            chunk("I'll"), chunk(" "), chunk("run the tests."),
            #"{"type":"tool_use","timestamp":"2026-12-20T20:00:02.000Z","tool_name":"run_shell_command","tool_id":"t1","parameters":{"command":"make test"}}"#,
            chunk("All"), chunk(" green."),
        ])
        #expect(rows.count == 3)
        #expect(rows[0].type == "narrate")
        #expect(rows[0].label == "narration")
        #expect(rows[0].text == "I'll run the tests.")
        #expect(rows[1].type == "tool")
        #expect(rows[2].text == "All green.")
    }

    @Test func blankGeminiChunkWithNothingToJoinIsDropped() {
        let rows = feed([#"{"type":"message","role":"assistant","content":"  ","delta":true}"#])
        #expect(rows.isEmpty)
    }

    @Test func claudeNarrationRowsNeverJoin() {
        let line = #"{"type":"assistant","message":{"content":[{"type":"text","text":"Step one."}]}}"#
        let rows = feed([line, line])
        #expect(rows.count == 2)
        #expect(!rows[0].delta)
    }

    @Test func geminiToolUseShowsNameAndShortParameters() {
        let rows = RunFeed.classifyLine(
            #"{"type":"tool_use","timestamp":"2026-12-20T20:00:02.000Z","tool_name":"run_shell_command","tool_id":"t1","parameters":{"command":"ls -la\n   src","description":"List the files"}}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "tool")
        #expect(rows[0].label == "tool")
        #expect(rows[0].text == "run_shell_command · ls -la src")
        #expect(rows[0].detail?.contains("List the files") == true)

        let bare = RunFeed.classifyLine(#"{"type":"tool_use","tool_name":"list_directory","tool_id":"t2","parameters":{}}"#)
        #expect(bare[0].text == "list_directory")

        let selfAction = RunFeed.classifyLine(
            #"{"type":"tool_use","tool_name":"run_shell_command","tool_id":"t3","parameters":{"command":"curl -s localhost:8004/api/tasks/123/done"}}"#
        )
        #expect(selfAction[0].type == "decision")
        #expect(selfAction[0].label == "orcha-action")
    }

    @Test func geminiToolResultIsResultRow() {
        let rows = RunFeed.classifyLine(
            #"{"type":"tool_result","timestamp":"2026-12-20T20:00:03.000Z","tool_id":"t1","status":"success","output":"total 12"}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "result")
        #expect(rows[0].label == "tool result")
        #expect(rows[0].detail == "total 12")
    }

    @Test func geminiFailedToolResultIsErrorRow() {
        let rows = RunFeed.classifyLine(
            #"{"type":"tool_result","timestamp":"2026-12-20T20:00:03.000Z","tool_id":"t1","status":"error","output":"Error: no such file: a.txt","error":{"type":"file_not_found","message":"File not found"}}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "error")
        #expect(rows[0].label == "tool error")
        #expect(rows[0].text == "File not found")
        #expect(rows[0].detail == "Error: no such file: a.txt")
    }

    @Test func geminiErrorEventIsErrorOrWarningRow() {
        let error = RunFeed.classifyLine(
            #"{"type":"error","timestamp":"2026-12-20T20:00:04.000Z","severity":"error","message":"Quota exceeded"}"#
        )
        #expect(error[0].type == "error")
        #expect(error[0].label == "error")
        #expect(error[0].text == "Quota exceeded")

        let warning = RunFeed.classifyLine(
            #"{"type":"error","timestamp":"2026-12-20T20:00:04.000Z","severity":"warning","message":"Loop detected"}"#
        )
        #expect(warning[0].type == "warning")
        #expect(warning[0].label == "warning")
        #expect(warning[0].text == "Loop detected")
    }

    @Test func codexErrorLineWithoutSeverityStaysCodex() {
        let rows = RunFeed.classifyLine(#"{"type":"error","message":"stream disconnected"}"#)
        #expect(rows.count == 1)
        #expect(rows[0].type == "error")
        #expect(rows[0].text == "stream disconnected")
        #expect(rows[0].detail?.contains("stream disconnected") == true) // codex keeps the whole event as detail
    }

    @Test func geminiResultIsRunCompleteSummary() {
        let ok = RunFeed.classifyLine(
            #"{"type":"result","timestamp":"2026-12-20T20:01:00.000Z","status":"success","stats":{"total_tokens":12345,"input_tokens":10000,"output_tokens":2345,"cached":0,"input":10000,"duration_ms":41200,"tool_calls":3,"models":{"gemini-helium":{"total_tokens":12345,"input_tokens":10000,"output_tokens":2345,"cached":0,"input":10000}}}}"#
        )
        #expect(ok.count == 1)
        #expect(ok[0].type == "done")
        #expect(ok[0].label == "run-complete")
        #expect(ok[0].text == "success · 12,345 tokens (10,000 in, 2,345 out)")

        let failed = RunFeed.classifyLine(
            #"{"type":"result","timestamp":"2026-12-20T20:01:00.000Z","status":"error","error":{"type":"turn_limit","message":"Maximum session turns reached"},"stats":{"total_tokens":500,"input_tokens":400,"output_tokens":100}}"#
        )
        #expect(failed[0].type == "error")
        #expect(failed[0].label == "run-complete")
        #expect(failed[0].text == "error · Maximum session turns reached · 500 tokens (400 in, 100 out)")
    }

    @Test func claudeResultLineStillParsesAsClaude() {
        let rows = RunFeed.classifyLine(
            #"{"type":"result","subtype":"success","is_error":false,"duration_ms":9000,"num_turns":4,"result":"all four fixed","session_id":"s1","total_cost_usd":0.42,"usage":{"input_tokens":10,"output_tokens":5}}"#
        )
        #expect(rows.count == 1)
        #expect(rows[0].type == "done")
        #expect(rows[0].label == "run-complete")
        #expect(rows[0].text == #""all four fixed""#)

        // A Claude error result stays a done row with its subtype (Gemini would make it an error row).
        let maxTurns = RunFeed.classifyLine(#"{"type":"result","subtype":"error_max_turns","is_error":true}"#)
        #expect(maxTurns[0].type == "done")
        #expect(maxTurns[0].text == #""error_max_turns""#)
    }
}

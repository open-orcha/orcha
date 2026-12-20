package io.openorcha.mobile.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A2: the Kotlin port of the portal's run-line classifier (app.js classifyLine /
 * classifyCodex, 1288-1439) against captured real stream-json lines — narration,
 * thinking, tool calls, orcha self-actions, results, system frames, codex events,
 * and the non-JSON fallback.
 */
class RunFeedTest {
    @Test
    fun assistantTextBecomesNarration() {
        val rows = RunFeed.classifyLine(
            """{"type":"assistant","message":{"content":[{"type":"text","text":"Investigating the four issues now."}]}}""",
        )
        assertEquals(1, rows.size)
        assertEquals("narrate", rows[0].type)
        assertEquals("narration", rows[0].label)
        assertEquals("Investigating the four issues now.", rows[0].text)
    }

    @Test
    fun assistantThinkingCollapsesWithDetail() {
        val rows = RunFeed.classifyLine(
            """{"type":"assistant","message":{"content":[{"type":"thinking","thinking":"secret chain of thought"}]}}""",
        )
        assertEquals("think", rows[0].type)
        assertEquals("(thinking)", rows[0].text)
        assertEquals("secret chain of thought", rows[0].detail)
    }

    @Test
    fun toolUseShowsNameWithInputAsDetail() {
        val rows = RunFeed.classifyLine(
            """{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"ls -la"}}]}}""",
        )
        assertEquals("tool", rows[0].type)
        assertEquals("Bash", rows[0].text)
        assertTrue(rows[0].detail!!.contains("ls -la"))
    }

    @Test
    fun orchaSelfActionToolCallIsADecisionRow() {
        // web selfAction: input hitting an orcha skill/API path flips tool → orcha-action
        val rows = RunFeed.classifyLine(
            """{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"curl /api/tasks/123/done"}}]}}""",
        )
        assertEquals("decision", rows[0].type)
        assertEquals("orcha-action", rows[0].label)
    }

    @Test
    fun toolResultRowAndDecisionResultRow() {
        val plain = RunFeed.classifyLine(
            """{"type":"user","message":{"content":[{"type":"tool_result","content":"total 12"}]}}""",
        )
        assertEquals("result", plain[0].type)
        assertEquals("total 12", plain[0].detail)

        val decision = RunFeed.classifyLine(
            """{"type":"user","message":{"content":[{"type":"tool_result","content":"{\"decision_id\":\"abc\"}"}]}}""",
        )
        assertEquals("decision", decision[0].type)
    }

    @Test
    fun systemInitIsBootAndResultIsDone() {
        val boot = RunFeed.classifyLine("""{"type":"system","subtype":"init","cwd":"/repo"}""")
        assertEquals("boot", boot[0].type)
        assertTrue(boot[0].text.contains("/repo"))

        val done = RunFeed.classifyLine("""{"type":"result","subtype":"success","result":"all four fixed"}""")
        assertEquals("done", done[0].type)
    }

    @Test
    fun codexReasoningAndExecMap() {
        val reasoning = RunFeed.classifyLine(
            """{"msg":{"type":"agent_reasoning_section_break"},"id":"1"}""",
        )
        assertEquals("think", reasoning[0].type)

        val exec = RunFeed.classifyLine(
            """{"msg":{"type":"exec_command_begin","command":["bash","-lc","ls"]},"id":"2"}""",
        )
        assertEquals("tool", exec[0].type)
        assertEquals("exec", exec[0].text)
    }

    @Test
    fun nonJsonLineFallsBackToPlainLogRow() {
        val rows = RunFeed.classifyLine("plain progress text from a legacy worker")
        assertEquals(1, rows.size)
        assertEquals("narrate", rows[0].type)
        assertEquals("log", rows[0].label)
    }

    @Test
    fun blankLineYieldsNothing() {
        assertTrue(RunFeed.classifyLine("   ").isEmpty())
    }

    @Test
    fun multiBlockAssistantMessageYieldsOneRowPerBlock() {
        val rows = RunFeed.classifyLine(
            """{"type":"assistant","message":{"content":[
                {"type":"text","text":"Running tests."},
                {"type":"tool_use","name":"Bash","input":{"command":"./gradlew test"}}
            ]}}""".trimIndent(),
        )
        assertEquals(2, rows.size)
        assertEquals("narrate", rows[0].type)
        assertEquals("tool", rows[1].type)
    }

    // GH #378: text cut at a character limit keeps the whole of it in the tap-to-expand detail.
    @Test
    fun longPlainLogLineKeepsTheWholeLineInDetail() {
        val line = "x".repeat(300)
        val row = RunFeed.classifyLine(line).single()
        assertEquals(240, row.text.length)
        assertTrue(row.text.endsWith("…"))
        assertEquals(line, row.detail)
    }

    @Test
    fun shortPlainLogLineHasNoDetail() {
        assertEquals(null, RunFeed.classifyLine("short line").single().detail)
    }

    @Test
    fun longRunResultKeepsTheWholeResultInDetail() {
        val result = "r".repeat(250)
        val row = RunFeed.classifyLine("""{"type":"result","result":"$result"}""").single()
        assertEquals("run-complete", row.label)
        assertTrue(row.text.endsWith("…"))
        assertEquals("\"$result\"", row.detail)
    }

    // ---- Gemini CLI `-o stream-json` (one event per line) ----

    @Test
    fun geminiInitIsAWakeRowNamingTheModel() {
        val row = RunFeed.classifyLine(
            """{"type":"init","timestamp":"2026-12-20T20:00:00Z","session_id":"s-1","model":"gemini-helium"}""",
        ).single()
        assertEquals("boot", row.type)
        assertEquals("wake", row.label)
        assertEquals("wake start · model gemini-helium", row.text)
    }

    @Test
    fun geminiUserMessageIsTheInjectedPromptNotNarration() {
        val row = RunFeed.classifyLine(
            """{"type":"message","timestamp":"2026-12-20T20:00:00Z","role":"user","content":"Wake: check your inbox"}""",
        ).single()
        assertEquals("boot", row.type)
        assertEquals("injected prompt", row.label)
        assertEquals("Wake: check your inbox", row.text)
    }

    @Test
    fun geminiAssistantChunksJoinIntoOneNarrationRow() {
        val feed = mutableListOf<RunFeedRow>()
        listOf("Looking at", " the four", " issues now.").forEach { chunk ->
            RunFeed.appendRows(
                feed,
                RunFeed.classifyLine("""{"type":"message","timestamp":"t","role":"assistant","content":"$chunk","delta":true}"""),
            )
        }
        val row = feed.single()
        assertEquals("narrate", row.type)
        assertEquals("narration", row.label)
        assertEquals("Looking at the four issues now.", row.text)
    }

    @Test
    fun geminiChunksOnlyJoinWhenConsecutive() {
        val feed = mutableListOf<RunFeedRow>()
        listOf(
            """{"type":"message","role":"assistant","content":"Running tests.","delta":true}""",
            """{"type":"tool_use","tool_name":"run_shell_command","tool_id":"c1","parameters":{"command":"ls"}}""",
            """{"type":"message","role":"assistant","content":"All green.","delta":true}""",
        ).forEach { RunFeed.appendRows(feed, RunFeed.classifyLine(it)) }
        assertEquals(listOf("narrate", "tool", "narrate"), feed.map { it.type })
        assertEquals("All green.", feed[2].text)
    }

    @Test
    fun geminiWhitespaceChunkJoinsButNeverStartsARow() {
        val feed = mutableListOf<RunFeedRow>()
        listOf("\\n", "Done.", "\\n\\n", "Next.").forEach { chunk ->
            RunFeed.appendRows(
                feed,
                RunFeed.classifyLine("""{"type":"message","role":"assistant","content":"$chunk","delta":true}"""),
            )
        }
        assertEquals("Done.\n\nNext.", feed.single().text)
    }

    @Test
    fun claudeNarrationRowsNeverJoin() {
        val feed = mutableListOf<RunFeedRow>()
        repeat(2) {
            RunFeed.appendRows(
                feed,
                RunFeed.classifyLine("""{"type":"assistant","message":{"content":[{"type":"text","text":"Step $it."}]}}"""),
            )
        }
        assertEquals(listOf("Step 0.", "Step 1."), feed.map { it.text })
    }

    @Test
    fun geminiToolUseShowsToolNameAndShortParameters() {
        val row = RunFeed.classifyLine(
            """{"type":"tool_use","timestamp":"t","tool_name":"run_shell_command","tool_id":"c1",""" +
                """"parameters":{"command":"ls   -la\n  src","description":"List files"}}""",
        ).single()
        assertEquals("tool", row.type)
        assertEquals("tool", row.label)
        assertEquals("run_shell_command · ls -la src", row.text)
        assertTrue(row.detail!!.contains("List files"))
    }

    @Test
    fun geminiOrchaSelfActionToolCallIsADecisionRow() {
        val row = RunFeed.classifyLine(
            """{"type":"tool_use","tool_name":"run_shell_command","tool_id":"c2","parameters":{"command":"curl /api/tasks/123/done"}}""",
        ).single()
        assertEquals("decision", row.type)
        assertEquals("orcha-action", row.label)
    }

    @Test
    fun geminiToolResultSuccessIsAResultRow() {
        val row = RunFeed.classifyLine(
            """{"type":"tool_result","timestamp":"t","tool_id":"c1","status":"success","output":"total 12"}""",
        ).single()
        assertEquals("result", row.type)
        assertEquals("tool result", row.label)
        assertEquals("total 12", row.detail)
    }

    @Test
    fun geminiToolResultErrorIsAnErrorRow() {
        val row = RunFeed.classifyLine(
            """{"type":"tool_result","timestamp":"t","tool_id":"c1","status":"error","output":"",""" +
                """"error":{"type":"file_not_found","message":"File not found: /repo/x.txt"}}""",
        ).single()
        assertEquals("error", row.type)
        assertEquals("tool error", row.label)
        assertEquals("File not found: /repo/x.txt", row.text)
    }

    @Test
    fun geminiErrorEventIsAnErrorOrWarningRowBySeverity() {
        val warning = RunFeed.classifyLine(
            """{"type":"error","timestamp":"t","severity":"warning","message":"Loop detected, retrying"}""",
        ).single()
        assertEquals("warning", warning.type)
        assertEquals("Loop detected, retrying", warning.text)

        val error = RunFeed.classifyLine(
            """{"type":"error","timestamp":"t","severity":"error","message":"Quota exceeded"}""",
        ).single()
        assertEquals("error", error.type)
        assertEquals("Quota exceeded", error.text)
    }

    @Test
    fun geminiResultIsAFinalSummaryWithStatusAndTokens() {
        val done = RunFeed.classifyLine(
            """{"type":"result","timestamp":"t","status":"success","stats":{"total_tokens":12345,""" +
                """"input_tokens":12000,"output_tokens":345,"cached":0,"input":12000,"duration_ms":4100,"tool_calls":3,"models":{}}}""",
        ).single()
        assertEquals("done", done.type)
        assertEquals("run-complete", done.label)
        assertEquals("success · 12,345 tokens (12,000 in, 345 out)", done.text)

        val failed = RunFeed.classifyLine(
            """{"type":"result","status":"error","error":{"type":"turn_limit","message":"Turn limit reached"},""" +
                """"stats":{"total_tokens":900}}""",
        ).single()
        assertEquals("error", failed.type)
        assertEquals("error · Turn limit reached · 900 tokens", failed.text)
    }

    @Test
    fun claudeResultLineStillParsesAsClaude() {
        // Claude's result has subtype/result/total_cost_usd/usage and no stats/status.
        val row = RunFeed.classifyLine(
            """{"type":"result","subtype":"success","is_error":false,"result":"all four fixed",""" +
                """"total_cost_usd":0.12,"usage":{"input_tokens":10,"output_tokens":5}}""",
        ).single()
        assertEquals("done", row.type)
        assertEquals("run-complete", row.label)
        assertEquals("\"all four fixed\"", row.text)
    }
}

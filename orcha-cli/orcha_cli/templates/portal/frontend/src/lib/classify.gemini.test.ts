/**
 * Gemini CLI `-o stream-json` events (0.74.x) render like Claude stream-json: init is the
 * wake row, the prompt is "injected prompt", assistant delta chunks join into ONE narration
 * row, run_shell_command is a "Bash" tool row, tool_result is a "tool result" row, a warning
 * is not an error, and the terminal result (stats/status, no subtype) is the run-complete row.
 * Claude's own `result` line and Codex's error event keep their readers.
 */
import { describe, expect, it } from "vitest";
import { classifyLine, isGeminiResult, joinDelta, pushEvents, type LogEvent } from "./classify";
import { logRowView } from "../pages/activity/logRow";
import { activityText, appendEvents, emptyLiveTurn, liveTurnView, outputErrorLine, paintFinished, reduceLiveTurn } from "../pages/agents/runlog";
import { finishedRows } from "../hooks/useRunStream";
import type { Run } from "../types";

const TS = "2026-12-20T20:00:00.000Z";
const INIT = { type: "init", timestamp: TS, session_id: "5f0c7d1e-0000-4000-8000-000000000001", model: "gemini-helium" };
const PROMPT = { type: "message", timestamp: TS, role: "user", content: "You are forge. Fix the cart test." };
const chunk = (content: string) => ({ type: "message", timestamp: TS, role: "assistant", content, delta: true });
const TOOL = { type: "tool_use", timestamp: TS, tool_name: "run_shell_command", tool_id: "run_shell_command-1", parameters: { command: "npm test -- cart", description: "Run the cart tests" } };
const TOOL_OK = { type: "tool_result", timestamp: TS, tool_id: "run_shell_command-1", status: "success", output: "PASS src/cart.test.js\nTests: 4 passed" };
const TOOL_ERR = { type: "tool_result", timestamp: TS, tool_id: "read_file-2", status: "error", output: "", error: { type: "file_not_found", message: "File not found: /workspace/shop/nope.js" } };
const READ = { type: "tool_use", timestamp: TS, tool_name: "read_file", tool_id: "read_file-2", parameters: { absolute_path: "/workspace/shop/src/cart.js" } };
const EDIT = { type: "tool_use", timestamp: TS, tool_name: "replace", tool_id: "replace-3", parameters: { file_path: "/workspace/shop/src/cart.js", old_string: "qty", new_string: "Math.min(qty, 10)" } };
const WARN = { type: "error", timestamp: TS, severity: "warning", message: "Loop detected, stopping execution" };
const FATAL = { type: "error", timestamp: TS, severity: "error", message: "Quota exceeded for gemini-helium" };
const STATS = { total_tokens: 12345, input_tokens: 12000, output_tokens: 345, cached: 8000, input: 4000, duration_ms: 42100, tool_calls: 3, models: { "gemini-helium": { total_tokens: 12345, input_tokens: 12000, output_tokens: 345, cached: 8000, input: 4000 } } };
const RESULT_OK = { type: "result", timestamp: TS, status: "success", stats: STATS };
const RESULT_ERR = { type: "result", timestamp: TS, status: "error", error: { type: "FatalTurnLimitedError", message: "Reached max session turns" }, stats: STATS };

const line = (o: unknown) => JSON.stringify(o);
const rows = (...events: unknown[]): LogEvent[] => events.flatMap((e) => classifyLine(line(e)));

describe("classifyLine: Gemini CLI stream-json", () => {
  it("init → wake row naming the model; the user prompt → injected prompt", () => {
    expect(rows(INIT)).toEqual([{ type: "boot", label: "wake", text: "wake start · model gemini-helium" }]);
    expect(rows(PROMPT)).toEqual([{ type: "boot", label: "injected prompt", text: "You are forge. Fix the cart test." }]);
  });

  it("assistant delta chunks are narration rows marked delta (whitespace chunks kept for the join)", () => {
    expect(rows(chunk("Looking at"))).toEqual([{ type: "narrate", label: "narration", text: "Looking at", delta: true }]);
    expect(rows(chunk(" "))).toEqual([{ type: "narrate", label: "narration", text: " ", delta: true }]);
    expect(rows(chunk(""))).toEqual([]);
    // a complete (non-delta) assistant message is one narration row
    expect(rows({ type: "message", timestamp: TS, role: "assistant", content: "Done." })).toEqual([{ type: "narrate", label: "narration", text: "Done." }]);
  });

  it("built-in tools read like Claude's: run_shell_command → Bash, read_file → Read (file_path), replace → Edit", () => {
    const [bash] = rows(TOOL);
    expect(bash).toMatchObject({ type: "tool", label: "tool", text: "Bash" });
    expect(JSON.parse(bash.detail!)).toEqual({ command: "npm test -- cart", description: "Run the cart tests" });
    expect(activityText(bash)).toBe("Run the cart tests");
    const [read] = rows(READ);
    expect(read.text).toBe("Read");
    expect(JSON.parse(read.detail!).file_path).toBe("/workspace/shop/src/cart.js");
    expect(activityText(read)).toBe("Reading cart.js");
    const [edit] = rows(EDIT);
    expect(edit.text).toBe("Edit");
    expect(JSON.parse(edit.detail!)).toMatchObject({ file_path: "/workspace/shop/src/cart.js", old_string: "qty", new_string: "Math.min(qty, 10)" });
    // an unknown tool keeps its own name
    expect(rows({ type: "tool_use", timestamp: TS, tool_name: "list_directory", tool_id: "l-1", parameters: { dir_path: "/workspace" } })[0].text).toBe("list_directory");
  });

  it("an Orcha action through run_shell_command is a decision row", () => {
    const [r] = rows({ ...TOOL, parameters: { command: "curl -s -X POST $ORCHA/api/tasks/t1/done" } });
    expect(r).toMatchObject({ type: "decision", label: "orcha-action", text: "Bash" });
  });

  it("tool_result → tool result row (output, or 'Error: …' on a failed tool)", () => {
    expect(rows(TOOL_OK)).toEqual([{ type: "result", label: "tool result", text: "tool result", detail: "PASS src/cart.test.js\nTests: 4 passed" }]);
    expect(rows(TOOL_ERR)[0]).toMatchObject({ type: "result", detail: "Error: File not found: /workspace/shop/nope.js" });
    expect(rows({ type: "tool_result", timestamp: TS, tool_id: "x", status: "success" })[0].detail).toBe("(no output)");
  });

  it("a warning is not an error; an error event is", () => {
    expect(rows(WARN)).toEqual([{ type: "narrate", label: "warning", text: "Loop detected, stopping execution", detail: "Loop detected, stopping execution" }]);
    expect(logRowView(rows(WARN)[0]).kind).toBe("Warning");
    expect(logRowView(rows(WARN)[0]).tone).not.toBe("danger");
    expect(rows(FATAL)).toEqual([{ type: "error", label: "error", text: "Quota exceeded for gemini-helium", detail: "Quota exceeded for gemini-helium" }]);
  });

  it("the terminal result (stats/status, no subtype) → run-complete row with tokens, tool calls and time; an error result adds the error row", () => {
    expect(isGeminiResult(RESULT_OK)).toBe(true);
    const [done] = rows(RESULT_OK);
    expect(done).toMatchObject({ type: "done", label: "run-complete", text: "success · 12,345 tokens · 3 tool calls · 42.1 s" });
    expect(JSON.parse(done.detail!).total_tokens).toBe(12345);
    const err = rows(RESULT_ERR);
    expect(err.map((e) => e.type)).toEqual(["error", "done"]);
    expect(err[0].text).toBe("Reached max session turns");
    expect(err[1].text).toMatch(/^error · /);
  });

  it("no Gemini row carries raw JSON", () => {
    for (const e of rows(INIT, PROMPT, chunk("Hi"), TOOL, TOOL_OK, TOOL_ERR, READ, EDIT, WARN, FATAL, RESULT_OK, RESULT_ERR)) {
      const v = logRowView(e);
      expect(v.raw).toBeNull();
      expect(v.text).not.toMatch(/"type"\s*:/);
    }
  });
});

describe("Claude and Codex lines keep their readers", () => {
  it("Claude's result line (subtype, no stats/status) is unchanged", () => {
    const claude = { type: "result", subtype: "success", is_error: false, result: "All 4 tests pass.", total_cost_usd: 0.12, usage: { input_tokens: 10, output_tokens: 5 } };
    expect(isGeminiResult(claude)).toBe(false);
    expect(rows(claude)).toEqual([{ type: "done", label: "run-complete", text: JSON.stringify("All 4 tests pass.") }]);
    // even a Claude result that happens to carry a status-like key stays Claude's (it has a subtype)
    expect(rows({ ...claude, status: "x" })).toEqual([{ type: "done", label: "run-complete", text: JSON.stringify("All 4 tests pass.") }]);
  });

  it("Claude's system init and assistant blocks are unchanged", () => {
    expect(rows({ type: "system", subtype: "init", cwd: "/workspace" })).toEqual([{ type: "boot", label: "wake", text: "wake start · cwd /workspace" }]);
    expect(rows({ type: "assistant", message: { content: [{ type: "text", text: "On it." }] } })).toEqual([{ type: "narrate", label: "narration", text: "On it." }]);
  });

  it("Codex's error event (no severity) is still an error row", () => {
    expect(rows({ type: "error", message: "stream disconnected before completion" })[0]).toMatchObject({ type: "error", text: "stream disconnected before completion" });
  });
});

const STREAM = [INIT, PROMPT, chunk("Looking"), chunk(" at the cart"), chunk(" test.\n"), TOOL, TOOL_OK, chunk("All 4"), chunk(" pass."), RESULT_OK];

describe("consecutive delta chunks join into one narration row", () => {
  it("joinDelta / pushEvents", () => {
    const a: LogEvent = { type: "narrate", label: "narration", text: "Hel", delta: true };
    expect(joinDelta(a, { ...a, text: "lo" })).toEqual({ ...a, text: "Hello" });
    expect(joinDelta({ type: "narrate", label: "narration", text: "Hel" }, a)).toBeNull(); // a complete message never grows
    expect(joinDelta(a, { type: "tool", label: "tool", text: "Bash" })).toBeNull();
    const out = pushEvents([], rows(...STREAM));
    expect(out.filter((e) => e.label === "narration").map((e) => e.text)).toEqual(["Looking at the cart test.\n", "All 4 pass."]);
    expect(out.map((e) => e.type)).toEqual(["boot", "boot", "narrate", "tool", "result", "narrate", "done"]);
  });

  it("a finished run's captured output (useRunStream.finishedRows)", () => {
    const run = { output: STREAM.map(line).join("\n"), status: "completed", exit_code: 0 } as unknown as Run;
    const narr = finishedRows(run).filter((e) => e.label === "narration").map((e) => e.text);
    expect(narr).toEqual(["Looking at the cart test.\n", "All 4 pass."]);
  });

  it("the imperative run log (paintFinished / appendEvents) paints one row per joined message", () => {
    const el = document.createElement("div");
    paintFinished(el, { output: STREAM.map(line).join("\n"), status: "completed", exit_code: 0 });
    const said = Array.from(el.querySelectorAll(".ln.t-narrate .tx")).map((n) => n.textContent);
    expect(said).toEqual(["Looking at the cart test.\n", "All 4 pass."]);
    expect(el.children.length).toBe(7);
    // live: each chunk grows the row in place; any other row ends it
    const live = document.createElement("div");
    appendEvents(live, rows(chunk("All 4")));
    appendEvents(live, rows(chunk(" pass.")));
    expect(live.children.length).toBe(1);
    expect(live.querySelector(".tx")?.textContent).toBe("All 4 pass.");
    appendEvents(live, rows(RESULT_OK));
    appendEvents(live, rows(chunk("Next")));
    expect(live.children.length).toBe(3);
    expect(live.lastElementChild?.querySelector(".tx")?.textContent).toBe("Next");
  });

  it("the live chat reply grows chunk by chunk (no blank lines between chunks); a tool moves the narration into a step", () => {
    const m = emptyLiveTurn();
    let seq = 0;
    const feed = (o: unknown) => reduceLiveTurn(m, { seq: ++seq, line: line(o) }, 1000 + seq);
    [INIT, PROMPT, chunk("Looking"), chunk(" at the cart"), chunk(" test.")].forEach(feed);
    expect(liveTurnView(m).text).toBe("Looking at the cart test.");
    feed(TOOL);
    feed(TOOL_OK);
    [chunk("All 4"), chunk(" pass.")].forEach(feed);
    const v = liveTurnView(m);
    expect(v.text).toBe("All 4 pass.");
    expect(v.steps.map((s) => [s.kind, s.label])).toEqual([["text", "Looking at the cart test."], ["tool", "Run the cart tests"]]);
    feed(RESULT_OK); // a lifecycle line, not reply text
    expect(liveTurnView(m).text).toBe("All 4 pass.");
  });

  it("outputErrorLine finds a Gemini error result; a warning alone is no error", () => {
    expect(outputErrorLine([INIT, WARN, RESULT_OK].map(line).join("\n"))).toBe("");
    expect(outputErrorLine([INIT, chunk("Trying"), RESULT_ERR].map(line).join("\n"))).toBe("Reached max session turns");
  });
});

"""Run Antigravity CLI (``agy``) and write its stream in the Gemini CLI stream-json shape.

Usage (spawned by the notifier, never by a person)::

    python -m orcha_cli.agy_bridge -- agy -p <prompt> --output-format stream-json ...

A Gemini agent runs either Gemini CLI (API key) or agy (Google One sign-in). Every Orcha
reader of a Gemini run log -- run end and failure, reply text, usage, the command evidence
pack, the QA and web run logs, the phone run feed -- already reads Gemini CLI's stream-json.
So instead of teaching each of them a second format, this bridge rewrites agy's events
(agy 1.6.1: ``init``, ``step_update``, ``result``) into Gemini CLI events line by line.
Plain text lines (agy's own ``error: ...`` notices) pass through; the run log keeps them,
and the readers already skip non-JSON lines. The bridge exits with agy's exit code and
forwards a stop signal to it, so a stopped run ends both processes.

Session ids are written as ``agy:<conversation id>`` so a later resume on the Gemini CLI
path never receives an agy id (and the other way round).
"""

from __future__ import annotations

import json
import os
import re
import signal
import subprocess
import sys
from typing import Iterable, Optional

AGY_SESSION_PREFIX = "agy:"
# ``--refuse <message>``: start no CLI, write <message> as the run's failed result and exit 1.
# Used for a Gemini model the chosen path cannot run (notifier_agy.refusal), so the agent's
# reply says why instead of the run quietly using another model.
REFUSE_FLAG = "--refuse"
REFUSE_EXIT_CODE = 1
# agy tool -> the Gemini CLI tool name the readers know (shell commands feed the evidence).
_TOOL_NAMES = {
    "run_command": "run_shell_command",
    "view_file": "read_file",
    "write_to_file": "write_file",
    "replace_file_content": "replace",
    "multi_replace_file_content": "replace",
    "list_dir": "list_directory",
    "grep_search": "search_file_content",
    "search_web": "google_web_search",
    "read_url_content": "web_fetch",
}
_EXIT_LINE = re.compile(r"Command exited with code (-?\d+)")
_AUTH_RE = re.compile(r"authentication required|not signed in|please (?:log|sign) ?in", re.I)
NOT_SIGNED_IN = (
    "Antigravity CLI (agy) is not signed in on this computer. Run `agy login` in Terminal "
    "and sign in with your Google account, or turn on a Gemini API key for this agent in "
    "Settings, then try again."
)


# Tool step states (agy 1.6.1): ACTIVE while it runs, then one terminal state. Every terminal
# state closes the tool call, so the liveness check (``tail_is_live``) never waits on a step
# that already ended, and a failed shell command still shows its output in the evidence.
_TOOL_DONE = "DONE"
_TOOL_FAILED = frozenset({"ERROR", "CANCELED", "CANCELLED", "INTERRUPTED", "FAILED"})


def _error_text(error: object) -> str:
    """agy's ``tool_info.error`` is ``{"type", "message"}``; older shapes may be a string."""
    if isinstance(error, dict):
        return str(error.get("message") or error.get("type") or "")
    return str(error or "")


def _tool_event(update: dict) -> Optional[dict]:
    info = update.get("tool_info") if isinstance(update.get("tool_info"), dict) else {}
    name = str(update.get("tool_name") or info.get("name") or "")
    tool_id = f"agy-{update.get('step_index')}"
    params = info.get("parameters") if isinstance(info.get("parameters"), dict) else {}
    state = str(update.get("state") or "").upper()
    if state == _TOOL_DONE or state in _TOOL_FAILED:
        output = str(info.get("output") or "")
        found = _EXIT_LINE.findall(output)
        if found:  # the Gemini readers take the exit from a last "Exit Code: N" line
            output = f"{output.rstrip()}\nExit Code: {found[-1]}"
        error = _error_text(info.get("error"))
        failed = state in _TOOL_FAILED or bool(error)
        event = {"type": "tool_result", "tool_id": tool_id,
                 "status": "error" if failed else "success", "output": output}
        if failed:
            event["error"] = {"message": error or output or f"{name or 'tool'} {state.lower()}"}
        return event
    if state == "ACTIVE":
        mapped = dict(params)
        if "CommandLine" in params:
            mapped["command"] = params["CommandLine"]
        return {"type": "tool_use", "tool_id": tool_id,
                "tool_name": _TOOL_NAMES.get(name, name), "parameters": mapped}
    return None


def _usage_stats(usage: object) -> dict:
    usage = usage if isinstance(usage, dict) else {}

    def num(key: str) -> int:
        value = usage.get(key)
        return value if isinstance(value, int) else 0

    # agy sums its usage over every model call of the run, and its input_tokens are only the
    # UNCACHED prompt tokens: a 2-minute task run reported 74,803 input next to 589,462
    # cache_read, and its total_tokens (86,423) = input + output, leaving out cache reads and
    # thinking. Gemini CLI's input_tokens is the whole prompt WITH its cached part, and its
    # total includes thinking, so convert to that meaning for the shared Gemini reader
    # (notifier_process._gemini_usage), which subtracts the cached part again.
    fresh, cached = num("input_tokens"), num("cache_read_tokens")
    output, thinking = num("output_tokens"), num("thinking_tokens")
    return {
        "input_tokens": fresh + cached,
        "cached": cached,
        "output_tokens": output,
        "thoughts_tokens": thinking,
        "total_tokens": fresh + cached + output + thinking,
    }


def translate(event: dict) -> list[dict]:
    """One agy event -> zero or more Gemini CLI events."""
    kind = event.get("event")
    if kind == "init":
        init = event.get("init") if isinstance(event.get("init"), dict) else {}
        conv = str(event.get("conversation_id") or "")
        return [{"type": "init", "session_id": f"{AGY_SESSION_PREFIX}{conv}" if conv else "",
                 "model": init.get("model"), "cli": "agy"}]
    if kind == "step_update":
        update = event.get("step_update") if isinstance(event.get("step_update"), dict) else {}
        step = update.get("step_type")
        if step == "agent_response" and update.get("text_delta"):
            return [{"type": "message", "role": "assistant",
                     "content": str(update["text_delta"]), "delta": True}]
        if step == "tool":
            tool = _tool_event(update)
            return [tool] if tool else []
        return []
    if kind == "result":
        result = event.get("result") if isinstance(event.get("result"), dict) else {}
        ok = str(result.get("status") or "").upper() == "SUCCESS"
        out: dict = {"type": "result", "status": "success" if ok else "error",
                     "stats": _usage_stats(result.get("usage"))}
        if not ok:
            message = result.get("error")
            if isinstance(message, dict):
                message = message.get("message")
            message = str(message or result.get("finished_reason") or "agy run failed")
            # agy appends a model list etc. after the first line; the cause is the first line
            message = next((line.strip() for line in message.splitlines() if line.strip()),
                           "agy run failed")
            if _AUTH_RE.search(message):
                message = NOT_SIGNED_IN
            out["error"] = {"type": "agy_error", "message": message}
        return [out]
    return []


def translate_lines(lines: Iterable[bytes]) -> Iterable[bytes]:
    """agy stdout lines -> run-log lines (Gemini shape; plain text passes through).

    agy writes no ``init`` when it fails before starting (unknown model, missing
    conversation); one is added ahead of that ``result`` so the log still reads as a
    Gemini-family run. The ``result`` carries the model from ``init``."""
    seen_init = False
    model = None
    for raw in lines:
        text = raw.rstrip(b"\r\n")
        if not text.strip():
            continue
        try:
            event = json.loads(text)
        except ValueError:
            yield text + b"\n"
            continue
        if not isinstance(event, dict) or "event" not in event:
            yield text + b"\n"
            continue
        for out in translate(event):
            if out["type"] == "init":
                seen_init = True
                model = out.get("model") or model
            elif out["type"] == "result" and model:
                # the model agy really ran (its id carries the effort: gemini-4-neon-high), so
                # the portal prices the run at it; the result line survives the log tail cap
                out["model"] = model
            if out["type"] != "init" and not seen_init:
                seen_init = True
                yield json.dumps({"type": "init", "session_id": "", "model": None,
                                  "cli": "agy"}).encode() + b"\n"
            yield json.dumps(out, ensure_ascii=False).encode() + b"\n"


def refuse(message: str) -> int:
    """Write a Gemini-shaped init + failed result naming ``message``; return the exit code."""
    out = sys.stdout
    # no "cli" key: no CLI ran (the refusal also serves the Gemini CLI path)
    out.write(json.dumps({"type": "init", "session_id": "", "model": None}) + "\n")
    out.write(json.dumps({"type": "result", "status": "error", "stats": {}, "error": {
        "type": "model_not_offered", "message": message}}, ensure_ascii=False) + "\n")
    out.flush()
    return REFUSE_EXIT_CODE


def main(argv: Optional[list[str]] = None) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    if args[:1] == [REFUSE_FLAG]:
        return refuse(args[1] if len(args) > 1 else "This Gemini model cannot run on this path.")
    if args[:1] == ["--"]:
        args = args[1:]
    if not args:
        print("usage: python -m orcha_cli.agy_bridge -- agy -p <prompt> ...", file=sys.stderr)
        return 2
    try:
        proc = subprocess.Popen(
            args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT
        )
    except OSError as exc:
        sys.stdout.write(json.dumps({"type": "result", "status": "error", "error": {
            "type": "agy_error", "message": f"could not start agy: {exc}"}, "stats": {}}) + "\n")
        sys.stdout.flush()
        return 127

    def forward(signum, _frame):
        try:
            proc.send_signal(signum)
        except OSError:
            pass

    for signum in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(signum, forward)
    out = sys.stdout.buffer
    assert proc.stdout is not None
    for line in translate_lines(iter(proc.stdout.readline, b"")):
        out.write(line)
        out.flush()
    return proc.wait()


if __name__ == "__main__":
    sys.exit(main())

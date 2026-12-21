"""Read a Gemini CLI ``-o stream-json`` worker log: run end, failure, quota limits, liveness.

Event shapes (Gemini CLI 0.74.1): ``init`` (session_id, model), ``message`` (role, content,
delta), ``tool_use`` (tool_name, tool_id, parameters), ``tool_result`` (tool_id, status,
output, error), ``error`` (severity, message) and one terminal ``result``
(status success|error, error {type, message}, stats {...}). Claude's stream also ends with a
``result`` line, but it carries ``subtype`` and never ``stats``/``status``.
"""

from __future__ import annotations

import json
import os
import re
from typing import Optional

_TAIL_BYTES = 65536
# Quota / rate-limit wording from the Gemini API (HTTP 429 RESOURCE_EXHAUSTED) and the CLI,
# plus the Google One plan limits agy reports ("Usage limit reached", "5-hour usage limit
# reached"; strings in the agy 1.6.1 binary).
_RATE_LIMIT_RE = re.compile(
    r"\b429\b|resource[_ ]exhausted|quota|rate[- ]?limit|too many requests|usage limit",
    re.IGNORECASE,
)


def is_gemini_result(event: object) -> bool:
    """True for Gemini's terminal ``result`` event (not Claude's)."""
    return (
        isinstance(event, dict)
        and event.get("type") == "result"
        and ("stats" in event or "status" in event)
        and "subtype" not in event
    )


def _tail_events(log_path) -> tuple[list[dict], bool]:
    """Complete JSON events of the log tail, and whether the final line is still partial."""
    if not log_path:
        return [], False
    try:
        with open(log_path, "rb") as log:
            log.seek(0, os.SEEK_END)
            log.seek(max(0, log.tell() - _TAIL_BYTES))
            tail = log.read()
    except OSError:
        return [], False
    events: list[dict] = []
    partial = False
    # stderr shares the log, so plain-text lines (CLI notices) are skipped; only a final
    # line without its newline that does not parse is a JSON line still being written.
    ends_complete = tail.endswith(b"\n")
    lines = [raw.strip() for raw in tail.split(b"\n") if raw.strip()]
    for index, raw in enumerate(lines):
        try:
            event = json.loads(raw)
        except ValueError:
            partial = index == len(lines) - 1 and not ends_complete
            continue
        if isinstance(event, dict):
            events.append(event)
    return events, partial


def log_is_gemini(log_path) -> bool:
    """A Gemini CLI stream log opens with its ``init`` event (Claude: ``system``, Codex:
    ``thread.started``)."""
    if not log_path:
        return False
    try:
        with open(log_path, "rb") as log:
            head = log.read(_TAIL_BYTES)
    except OSError:
        return False
    for raw in head.split(b"\n"):
        raw = raw.strip()
        if not raw:
            continue
        try:
            event = json.loads(raw)
        except ValueError:
            continue
        if isinstance(event, dict):
            return event.get("type") == "init" and "session_id" in event
    return False


def result_status(log_path) -> Optional[str]:
    """'success' / 'error' once the terminal ``result`` line is the last line, else None."""
    events, partial = _tail_events(log_path)
    if partial or not events:
        return None
    last = events[-1]
    if not is_gemini_result(last):
        return None
    return "error" if last.get("status") == "error" else "success"


def result_error(log_path) -> Optional[str]:
    """The terminal error message of a failed run (for the run log), else None."""
    events, _partial = _tail_events(log_path)
    for event in reversed(events):
        if is_gemini_result(event):
            error = event.get("error")
            if isinstance(error, dict) and error.get("message"):
                return str(error["message"])
            return None
    return None


def tail_is_rate_limited(log_path) -> bool:
    """Whether the run ended on a Gemini quota or rate limit (treated like a Codex 429)."""
    events, _partial = _tail_events(log_path)
    for event in reversed(events):
        if is_gemini_result(event):
            if event.get("status") != "error":
                return False
            error = event.get("error") or {}
            text = f"{error.get('type', '')} {error.get('message', '')}"
            return bool(_RATE_LIMIT_RE.search(text))
        if event.get("type") == "error" and event.get("severity") != "warning":
            return bool(_RATE_LIMIT_RE.search(str(event.get("message") or "")))
    return False


# Gemini CLI 0.74.1 FatalError exit codes (packages/core utils/errors) -> plain cause for a person.
_EXIT_HINTS = {
    41: (
        "Gemini CLI is not signed in on this computer. Run `gemini` once in Terminal and "
        "sign in, or add a Gemini API key for this agent in Settings, then try again."
    ),
    42: "Gemini CLI rejected the run input.",
    44: "Gemini CLI could not start its sandbox.",
    52: "Gemini CLI could not read its settings file.",
    53: "Gemini CLI stopped at its turn limit.",
    54: "A Gemini CLI tool call failed and ended the run.",
    55: "Gemini CLI does not trust the run folder.",
}


def exit_hint(returncode) -> Optional[str]:
    """Plain-language cause for a Gemini CLI fatal exit code, else None."""
    return _EXIT_HINTS.get(returncode) if isinstance(returncode, int) else None


def exit_status(log_path, returncode) -> str:
    """'rate_limited' / 'failed' / 'exited' for a finished Gemini worker."""
    if tail_is_rate_limited(log_path):
        return "rate_limited"
    status = result_status(log_path)
    if status == "error":
        return "failed"
    if status is None and returncode not in (0, None):
        return "failed"
    return "exited"


def tail_is_live(log_path) -> bool:
    """A quiet Gemini log is still working when a tool call has not returned yet."""
    events, _partial = _tail_events(log_path)
    open_tools: set = set()
    for event in events:
        kind = event.get("type")
        if kind == "tool_use" and event.get("tool_id"):
            open_tools.add(event["tool_id"])
        elif kind == "tool_result":
            open_tools.discard(event.get("tool_id"))
        elif is_gemini_result(event):
            open_tools.clear()
    return bool(open_tools)


def last_assistant_text(log_path, cap: int = 20_000) -> Optional[str]:
    """Join the assistant ``message`` deltas after the last tool call: the run's final reply."""
    if not log_path:
        return None
    try:
        with open(log_path, "rb") as log:
            data = log.read()
    except OSError:
        return None
    chunks: list[str] = []
    for raw in data.split(b"\n"):
        raw = raw.strip()
        if not raw:
            continue
        try:
            event = json.loads(raw)
        except ValueError:
            continue
        if not isinstance(event, dict):
            continue
        if event.get("type") in ("tool_use", "tool_result"):
            chunks = []
        elif event.get("type") == "message" and event.get("role") == "assistant":
            chunks.append(str(event.get("content") or ""))
    text = "".join(chunks).strip()
    return text[-cap:] if text else None

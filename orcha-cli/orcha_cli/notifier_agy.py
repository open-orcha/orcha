"""Build Antigravity CLI (``agy``) one-shot worker arguments for Gemini agents on Google One.

A Gemini agent has two paths, chosen per run the way Claude and Codex agents choose between
an API key and a subscription:

- the project's Gemini key switch is ON and its key opens: Gemini CLI with that key
  (``notifier_gemini``);
- otherwise: ``agy`` on the person's own Google sign-in (Google One / personal plan), which
  Google moved from Gemini CLI to Antigravity CLI on 2026-06-18.

agy runs mirror Gemini CLI runs: one ``agy -p`` process per wake with persona and memory in
the prompt (no system-prompt flag), no approval prompts, a per-run time cap, and the
stream-json log read by ``notifier_agy_events``. agy picks the model and its thinking effort
from one slug (``gemini-helium-high``), so the agent's reasoning effort applies on this path.
"""

from __future__ import annotations

import json
import os
import pathlib
import sys
from typing import Optional

from . import notifier_runtime as runtime

# Models `agy models` offers on a personal Google plan (checked 2026-12-20, agy 1.6.1):
# Gemini Helium and Gemini 4 Hydrogen, each at low/medium/high/xhigh. Helium succeeds
# Hydrogen, so only Helium is offered (the newest-only rule the model pickers follow).
AGY_MODELS = ("gemini-helium",)
AGY_DEFAULT_MODEL = "gemini-helium"
AGY_EFFORTS = ("low", "medium", "high", "xhigh")
AGY_DEFAULT_EFFORT = "high"
# A cap on one print-mode turn, so a stuck run ends on its own (agy waits forever by
# default). One minute under the 20-minute headless worker cap, so agy's own timeout result
# reaches the run log before the worker is stopped.
AGY_PRINT_TIMEOUT_S = 19 * 60
# --no-server: every run uses its own embedded server. With the person's "Shared Server"
# setting on (attach / auto-start), -p would attach to a shared server whose tools and hooks
# run with that server's env (no ORCHA_RUN_TOKEN for this run) and keep running after a stop.
_BASE_FLAGS = (
    "--output-format", "stream-json", "--dangerously-skip-permissions", "--no-server",
)

# agy reads hooks from ``<workspace>/.agents/hooks.json`` (no flag, no trust prompt in print
# mode; checked 2026-12-20 on agy 1.6.1). Each top-level key is one named hook set, so Orcha
# owns exactly the ``orcha-file-guard`` key and leaves a person's own sets alone. The hook
# payload names the canonical tool (``write_file``, ``edit_file``); the other names are the
# model-facing tool ids agy lists at start-up, matched too in case a version reports them.
AGY_HOOKS_FILE = (".agents", "hooks.json")
AGY_HOOK_SET = "orcha-file-guard"
AGY_EDIT_TOOLS_MATCHER = (
    "write_file|edit_file|write_to_file|replace_file_content|multi_replace_file_content"
    "|sed_file|notebook_edit"
)
# agy hook timeouts are seconds. The pre-edit guard may wait on another session's lock for up
# to ORCHA_FILE_LOCK_WAIT_SECS (600 s by default), as the Claude/Codex/Gemini entries allow.
_AGY_HOOKS = {
    "PreToolUse": [{"matcher": AGY_EDIT_TOOLS_MATCHER, "hooks": [
        {"type": "command", "command": "orcha file-guard", "timeout": 660}]}],
    "PostToolUse": [{"matcher": AGY_EDIT_TOOLS_MATCHER, "hooks": [
        {"type": "command", "command": "orcha file-guard", "timeout": 10}]}],
    # Stop takes a flat list of handlers (no matcher level): agy 1.6.1 drops the whole set
    # with "Stop[0]: command hook must specify 'command'" for the nested shape.
    "Stop": [{"type": "command", "command": "orcha file-guard", "timeout": 10}],
}


def workspace_hooks_path(cwd: str) -> pathlib.Path:
    return pathlib.Path(cwd, *AGY_HOOKS_FILE)


def ensure_workspace_hooks(cwd: str, *, hooks: bool = True) -> bool:
    """Bring Orcha's file-lock hook set in ``<cwd>/.agents/hooks.json`` to what THIS run wants.

    Adds the ``orcha-file-guard`` set when wanted and removes it when not (a workflow launch);
    every other hook set stays as it is. A file left empty after the removal is deleted (and
    an empty ``.agents`` folder with it). Written only when something changed. Returns False
    when the file is unreadable or not a JSON object: it is then left alone and the caller logs
    it (agy fails open on a broken hooks file, so the run itself still works)."""
    path = workspace_hooks_path(cwd)
    data: dict = {}
    existed = path.exists()
    if existed:
        try:
            data = json.loads(path.read_text() or "{}")
        except (OSError, ValueError):
            return False
        if not isinstance(data, dict):
            return False
    if hooks:
        if data.get(AGY_HOOK_SET) == _AGY_HOOKS:
            return True
        data[AGY_HOOK_SET] = json.loads(json.dumps(_AGY_HOOKS))
    else:
        if AGY_HOOK_SET not in data:
            return True
        del data[AGY_HOOK_SET]
    try:
        if not data:
            path.unlink()
            try:
                path.parent.rmdir()   # only when empty
            except OSError:
                pass
            return True
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, indent=2) + "\n")
    except OSError:
        return False
    return True


def model_slug(model: Optional[str], effort: Optional[str]) -> str:
    """``gemini-helium`` + ``xhigh`` -> ``gemini-helium-xhigh``.

    A Gemini model agy does not offer on a personal plan (an API-key-only model such as
    gemini-4-carbon) runs on the agy default model instead; the caller logs that."""
    base = model if model in AGY_MODELS else AGY_DEFAULT_MODEL
    level = effort if effort in AGY_EFFORTS else AGY_DEFAULT_EFFORT
    return f"{base}-{level}"


def resume_conversation_id(session_id: Optional[str]) -> Optional[str]:
    """The agy conversation id inside an ``agy:<id>`` session id; a Gemini CLI session id
    (no prefix) cannot be resumed by agy, so that run starts fresh."""
    from .agy_bridge import AGY_SESSION_PREFIX

    if session_id and session_id.startswith(AGY_SESSION_PREFIX):
        return session_id[len(AGY_SESSION_PREFIX):] or None
    return None


def build_argv(
    executable: str,
    prompt: str,
    *,
    system_prompt: Optional[str],
    model: Optional[str],
    reasoning_effort: Optional[str],
    resume_conversation_id: Optional[str],
    extra: list[str],
) -> list[str]:
    """``agy -p <prompt> --output-format stream-json --dangerously-skip-permissions
    --no-server --model <slug> --print-timeout <N>s [--conversation <id>]``.

    A resumed conversation already holds the persona, so only the wake prompt is sent then."""
    text = prompt if resume_conversation_id else runtime._gemini_prompt(prompt, system_prompt)
    argv = [
        executable, "-p", text, *_BASE_FLAGS,
        "--model", model_slug(model, reasoning_effort),
        "--print-timeout", f"{AGY_PRINT_TIMEOUT_S}s",
    ]
    if resume_conversation_id:
        argv += ["--conversation", resume_conversation_id]
    argv.extend(extra)
    return argv


def note_model_fallback(model: Optional[str]) -> None:
    """Say on the notifier log when an API-key-only model runs on the agy default model."""
    if model and model.startswith("gemini") and model not in AGY_MODELS:
        print(
            f"[notifier] {model} needs the project's Gemini API key; this Google One "
            f"(agy) run uses {AGY_DEFAULT_MODEL}",
            file=sys.stderr,
        )


def describe(
    cwd: str,
    *,
    alias: Optional[str],
    model: Optional[str],
    reasoning_effort: Optional[str],
    system_prompt: Optional[str],
    resume_conversation_id: Optional[str],
    extra: list[str],
    log_path,
) -> str:
    """Log-safe command summary: never the prompt, the persona or any secret."""
    resume_note = f" --conversation {resume_conversation_id}" if resume_conversation_id else ""
    persona_note = (
        " <prompt includes persona+digest>"
        if system_prompt and not resume_conversation_id else ""
    )
    extra_note = f" {' '.join(extra)}" if extra else ""
    log_note = f" >{log_path}" if log_path else ""
    return (
        f"(cd {cwd} && ORCHA_ALIAS={alias or '?'} ORCHA_HEADLESS_WORKER=1 "
        f"agy -p <prompt> {' '.join(_BASE_FLAGS)} --model {model_slug(model, reasoning_effort)}"
        f" --print-timeout {AGY_PRINT_TIMEOUT_S}s{resume_note}{persona_note}{extra_note}{log_note})"
    )


def prepare_env(env: dict, executable: Optional[str]) -> None:
    """agy runs on the person's own Google sign-in: no API key reaches it.

    agy would use GEMINI_API_KEY only with ``"modelProvider": "gemini"`` in its settings;
    dropping it keeps a person's own key export from ever billing a Google One run."""
    env.pop("GEMINI_API_KEY", None)
    env.pop("GOOGLE_API_KEY", None)
    if executable and os.path.isabs(executable):
        bin_dir = os.path.dirname(executable)
        parts = [p for p in (env.get("PATH") or "").split(os.pathsep) if p]
        if bin_dir not in parts:
            env["PATH"] = os.pathsep.join([bin_dir, *parts])
    env.setdefault("NO_BROWSER", "true")

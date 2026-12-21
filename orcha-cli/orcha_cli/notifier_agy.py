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
from one id (``gemini-4-neon-xhigh``), so the agent's reasoning effort applies on this path.

A model agy does not offer (Gemini 3.5 Flash-Lite) never silently runs as another model: the run
ends at once with a message that says how to run it (``refusal``). The other way round, a model
only agy offers (the Orchestrators) never reaches Gemini CLI (``gemini_cli_refusal``).
"""

from __future__ import annotations

import json
import os
import pathlib
import sys
from typing import Optional

from . import notifier_runtime as runtime

# Gemini models `agy models` offers on a personal Google plan (checked 2026-12-21, agy 1.6.1),
# with the effort levels agy lists for each. agy takes the model and the effort as ONE id
# (``gemini-4-neon-xhigh``; it rejects one it does not list, such as gemini-4-carbon-xhigh). A
# model with no levels (the Orchestrators: a Neon or Carbon planner with a faster executor) runs
# on its bare id. agy also lists Gemini 4 Hydrogen, which Gemini Helium succeeds (the
# newest-only rule the model pickers follow), and Claude models, which are never a Gemini choice.
AGY_MODEL_EFFORTS: dict[str, tuple[str, ...]] = {
    "gemini-4-neon": ("low", "medium", "high", "xhigh"),
    "gemini-4-carbon": ("low", "medium", "high"),
    "gemini-helium": ("low", "medium", "high", "xhigh"),
    "gemini-pro-orchestrator-neon": (),
    "gemini-pro-orchestrator": (),
}
AGY_MODELS = tuple(AGY_MODEL_EFFORTS)
# Models only agy offers: Google's Gemini API model list has no Orchestrator (checked
# 2026-12-21), so Gemini CLI on an API key cannot run them.
AGY_ONLY_MODELS = ("gemini-pro-orchestrator-neon", "gemini-pro-orchestrator")
# The runtime's own default (model_policy.DEFAULT_GEMINI_MODEL) for an agent with no saved
# model; never a stand-in for a model agy does not offer.
AGY_DEFAULT_MODEL = "gemini-helium"
# Used when the agent has no saved effort; every agy model with levels has it.
AGY_DEFAULT_EFFORT = "high"
# Used for a saved effort the model does not list (only an older server sends one): the
# portal's own fallback (model_policy.DEFAULT_REASONING_EFFORT), so both sides agree.
AGY_UNLISTED_EFFORT = "medium"
# Readable names for the messages below (the /api/models names).
_MODEL_NAMES = {
    "gemini-3.5-flash-lite": "Gemini 3.5 Flash-Lite",
    "gemini-pro-orchestrator-neon": "Orchestrator (Neon)",
    "gemini-pro-orchestrator": "Orchestrator (Carbon)",
}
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
    """The exact ``agy models`` id: ``gemini-4-neon`` + ``xhigh`` -> ``gemini-4-neon-xhigh``;
    an Orchestrator -> its bare id. No saved model -> the runtime default (Gemini Helium).

    No saved effort -> ``high``. The portal already resolves the effort per model
    (model_policy), so an effort the model does not list arrives only from an older server; it
    runs at ``medium`` then, as the portal would resolve it. Raises ``ValueError`` for a model
    agy does not offer: check ``refusal`` first."""
    base = model or AGY_DEFAULT_MODEL
    if base not in AGY_MODEL_EFFORTS:
        raise ValueError(f"agy does not offer {base}")
    levels = AGY_MODEL_EFFORTS[base]
    if not levels:
        return base
    if effort in levels:
        return f"{base}-{effort}"
    return f"{base}-{AGY_DEFAULT_EFFORT if effort is None else AGY_UNLISTED_EFFORT}"


def _model_name(model: str) -> str:
    return _MODEL_NAMES.get(model, model)


def refusal(model: Optional[str]) -> Optional[str]:
    """The message that ends an agy run of a model agy does not offer, else None.

    Such a run used to start on Gemini Helium without a word; now nothing starts and the
    agent's reply says how to run the model it is set to."""
    if not model or model in AGY_MODEL_EFFORTS:
        return None
    return (
        f"{_model_name(model)} is not offered by Antigravity CLI (agy), which runs Gemini agents "
        "on your Google sign-in. It runs only through Gemini CLI on this project's Gemini API "
        "key. Turn on the Gemini key for agent runs in Settings, or pick another Gemini model "
        "for this agent."
    )


# Why a run of a Gemini agent would use Gemini CLI, with what the person can change. Each
# message names only the cause that applies (``gemini_cli_refusal``).
GEMINI_CLI_CAUSES = {
    "key": (
        "this run would use Gemini CLI, because the project's Gemini key is on for agent runs",
        "Turn off the Gemini key for agent runs in Settings",
    ),
    "sandbox": (
        "this run would use Gemini CLI, because sandboxed runs cannot use agy",
        "Turn off sandbox mode for this project (orcha sandbox off)",
    ),
    "no_agy": (
        "this run would use Gemini CLI, because Antigravity CLI is not installed on this computer",
        "Install Antigravity CLI and sign in with your Google account",
    ),
    "terminal": (
        "the agent terminal opens Gemini CLI, so it cannot start for this agent "
        "(the agent's own runs are not affected)",
        "To use the terminal",
    ),
}


def gemini_cli_refusal(model: Optional[str], cause: str) -> Optional[str]:
    """The message that ends a Gemini CLI start of a model only agy offers, else None.

    ``cause`` (a ``GEMINI_CLI_CAUSES`` key) says why Gemini CLI would run: the project's Gemini
    key is on for agent runs, the run is sandboxed, Antigravity CLI is not installed, or it is
    the agent terminal (always Gemini CLI). The run is not moved to agy, because that would
    change who pays for it."""
    if model not in AGY_ONLY_MODELS:
        return None
    why, change = GEMINI_CLI_CAUSES[cause]
    joiner = ", " if cause == "terminal" else ", or "
    return (
        f"{_model_name(model)} runs only through Antigravity CLI (agy) on your Google sign-in, "
        f"and {why}. {change}{joiner}pick another Gemini model for this agent."
    )


def refusal_argv(message: str) -> list[str]:
    """Bridge command that writes ``message`` as the run's failed result without starting a CLI."""
    from . import agy_bridge

    return [
        sys.executable, "-I", str(pathlib.Path(agy_bridge.__file__).resolve()),
        agy_bridge.REFUSE_FLAG, message,
    ]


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

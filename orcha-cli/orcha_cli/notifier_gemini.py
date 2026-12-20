"""Build Gemini CLI one-shot worker arguments, workspace settings, and child env.

Gemini runs mirror Codex runs: one ``gemini -p`` process per wake, persona and memory
inside the prompt (Gemini CLI has no system-prompt flag), no approval prompts, and the
stream-json log parsed by ``notifier_gemini_events``.

Run settings. Gemini CLI 0.74 has no flag for hooks or tool servers, and it ignores a
system settings file (``GEMINI_CLI_SYSTEM_SETTINGS_PATH``) unless root owns it and its
folders. So the Orcha file-lock hooks and the QA tool server go into the workspace
settings ``<cwd>/.gemini/settings.json`` (read because ``--skip-trust`` trusts the run's
folder), merged in without touching anything else there -- the same place Codex keeps
``.codex/hooks.json``. A person's own ``~/.gemini`` is never changed. Gemini thinking
levels cannot be set per run that way, so Gemini models offer no reasoning effort.
"""

from __future__ import annotations

import json
import os
import pathlib
from typing import Optional

from . import notifier_runtime as runtime

GEMINI_WORKSPACE_SETTINGS = (".gemini", "settings.json")
# Gemini CLI hook timeouts are milliseconds. The file-guard BeforeTool entry may wait on
# another agent's lock (cli_file_lock.DEFAULT_WAIT_SECS = 600 s), so its cap sits above it.
GEMINI_HOOKS = (
    ("BeforeTool", "orcha file-guard", "*", 660_000),
    ("AfterTool", "orcha file-guard", "replace|write_file", 10_000),
    ("SessionEnd", "orcha file-guard", None, 10_000),
)
# Auth type Gemini CLI uses for GEMINI_API_KEY (its AuthType.USE_GEMINI).
GEMINI_API_KEY_AUTH = "gemini-api-key"
# Flags the CLI uses for the no-prompt mode Codex and Claude workers also run in.
_BASE_FLAGS = ("--output-format", "stream-json", "--approval-mode", "yolo", "--skip-trust")


def workspace_settings_path(cwd: str) -> pathlib.Path:
    return pathlib.Path(cwd).joinpath(*GEMINI_WORKSPACE_SETTINGS)


def ensure_workspace_settings(
    cwd: str,
    *,
    hooks: bool = True,
    mcp_servers: Optional[dict] = None,
) -> bool:
    """Merge the Orcha hooks and tool servers into ``<cwd>/.gemini/settings.json``.

    Additive: other hooks, servers and settings stay as they are, and the file is written
    only when something changed. Returns False when the file is unreadable or not a JSON
    object (it is then left alone and the run goes ahead without the merge)."""
    from .cli_hooks import _ensure_hooks

    path = workspace_settings_path(cwd)
    settings: dict = {}
    if path.exists():
        try:
            settings = json.loads(path.read_text() or "{}")
        except (OSError, ValueError):
            return False
        if not isinstance(settings, dict):
            return False
    changed = False
    if hooks:
        added = _ensure_hooks(settings, GEMINI_HOOKS)
        if added is None:
            return False
        changed = changed or added
    if mcp_servers:
        servers = settings.setdefault("mcpServers", {})
        if not isinstance(servers, dict):
            return False
        for name, entry in mcp_servers.items():
            if servers.get(name) != entry:
                servers[name] = entry
                changed = True
    if not changed:
        return True
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(settings, indent=2) + "\n")
    except OSError:
        return False
    return True


def qa_mcp_servers(cwd: str, *, sandboxed: bool) -> Optional[dict]:
    """The QA tool server entry for a project with QA on (same server Claude/Codex get)."""
    try:
        from .qa import launch as qa_launch

        if sandboxed or os.environ.get("ORCHA_QA_TOOLS") == "off":
            return None
        path = qa_launch.config_path(cwd)
        entry = qa_launch._entry(path) if path else None
        if not entry:
            return None
        server = {
            "command": entry["command"],
            "args": list(entry.get("args") or []),
            "timeout": qa_launch.CODEX_TOOL_TIMEOUT_S * 1000,
            "trust": True,
        }
        if entry.get("env"):
            server["env"] = dict(entry["env"])
        return {qa_launch.SERVER_NAME: server}
    except Exception:
        return None


def build_argv(
    executable: str,
    prompt: str,
    *,
    system_prompt: Optional[str],
    model: Optional[str],
    resume_session_id: Optional[str],
    extra: list[str],
) -> list[str]:
    """``gemini -p <prompt> -o stream-json --approval-mode yolo --skip-trust [-m M] [-r S]``.

    A resumed session already holds the persona, so only the wake prompt is sent then.
    """
    text = prompt if resume_session_id else runtime._gemini_prompt(prompt, system_prompt)
    argv = [executable, "-p", text, *_BASE_FLAGS]
    if model:
        argv += ["--model", model]
    if resume_session_id:
        argv += ["--resume", resume_session_id]
    argv.extend(extra)
    return argv


def describe(
    cwd: str,
    *,
    alias: Optional[str],
    model: Optional[str],
    system_prompt: Optional[str],
    resume_session_id: Optional[str],
    extra: list[str],
    log_path: Optional[pathlib.Path],
) -> str:
    """Log-safe command summary: never the prompt, the persona or any secret."""
    model_note = f" --model {model}" if model else ""
    resume_note = f" --resume {resume_session_id}" if resume_session_id else ""
    persona_note = (
        " <prompt includes persona+digest>" if system_prompt and not resume_session_id else ""
    )
    extra_note = f" {' '.join(extra)}" if extra else ""
    log_note = f" >{log_path}" if log_path else ""
    return (
        f"(cd {cwd} && ORCHA_ALIAS={alias or '?'} ORCHA_HEADLESS_WORKER=1 "
        f"gemini -p <prompt> {' '.join(_BASE_FLAGS)}{model_note}"
        f"{resume_note}{persona_note}{extra_note}{log_note})"
    )


def prepare_env(env: dict, executable: Optional[str]) -> None:
    """Pick the API-key sign-in when the run env holds a key, and make the CLI's Node findable.

    A key in the run env (the project's opted-in key or the person's own export) wins over a
    saved Google sign-in, as ANTHROPIC_API_KEY does for Claude. Gemini CLI is a Node script
    (``#!/usr/bin/env node``); an nvm or Homebrew install keeps ``node`` beside ``gemini``, a
    folder a launchd-started notifier often lacks.
    """
    if env.get("GEMINI_API_KEY"):
        env["GEMINI_CLI_AUTH_OVERRIDE"] = GEMINI_API_KEY_AUTH
    if executable and os.path.isabs(executable):
        bin_dir = os.path.dirname(executable)
        parts = [p for p in (env.get("PATH") or "").split(os.pathsep) if p]
        if bin_dir not in parts:
            env["PATH"] = os.pathsep.join([bin_dir, *parts])
    # Headless runs must never open a browser sign-in or stop on an update prompt.
    env.setdefault("NO_BROWSER", "true")

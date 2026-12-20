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


# Names Orcha owns inside the workspace settings: removed again when a run does not want them.
ORCHA_MCP_SERVERS = ("orcha-qa",)
# Gemini CLI drops env names matching TOKEN/KEY/AUTH before it starts a stdio tool server
# (and before it expands mcpServers.env). The QA server needs the run token to attribute its
# session to the run, so the token name goes on the settings' redaction allow-list while the
# QA server is configured, and comes off again when it is not.
ORCHA_ALLOWED_ENV = ("ORCHA_RUN_TOKEN",)


def _orcha_hook_commands() -> set:
    return {command for _event, command, _matcher, _timeout in GEMINI_HOOKS}


def _drop_orcha_hooks(settings: dict) -> Optional[bool]:
    """Remove Orcha's own hook commands; other hooks stay. None = unusable shape."""
    hooks = settings.get("hooks")
    if hooks is None:
        return False
    if not isinstance(hooks, dict):
        return None
    owned = _orcha_hook_commands()
    changed = False
    for event in list(hooks):
        entries = hooks[event]
        if not isinstance(entries, list):
            continue
        kept_entries = []
        for entry in entries:
            if isinstance(entry, dict) and isinstance(entry.get("hooks"), list):
                kept = [h for h in entry["hooks"]
                        if not (isinstance(h, dict) and h.get("command") in owned)]
                if len(kept) != len(entry["hooks"]):
                    changed = True
                    if not kept:
                        continue
                    entry = {**entry, "hooks": kept}
            kept_entries.append(entry)
        if kept_entries:
            hooks[event] = kept_entries
        else:
            del hooks[event]
    if not hooks:
        del settings["hooks"]
    return changed


def _reconcile_servers(settings: dict, wanted: dict) -> Optional[bool]:
    servers = settings.get("mcpServers")
    if servers is None:
        servers = {}
    if not isinstance(servers, dict):
        return None
    changed = False
    for name in ORCHA_MCP_SERVERS:
        if name not in wanted and name in servers:
            del servers[name]
            changed = True
    for name, entry in wanted.items():
        if servers.get(name) != entry:
            servers[name] = entry
            changed = True
    if servers:
        settings["mcpServers"] = servers
    else:
        settings.pop("mcpServers", None)
    return changed


def _reconcile_allowed_env(settings: dict, want: bool) -> Optional[bool]:
    security = settings.get("security", {})
    if not isinstance(security, dict):
        return None
    redaction = security.get("environmentVariableRedaction", {})
    if not isinstance(redaction, dict):
        return None
    allowed = redaction.get("allowed", [])
    if not isinstance(allowed, list):
        return None
    if want:
        missing = [n for n in ORCHA_ALLOWED_ENV if n not in allowed]
        if not missing:
            return False
        redaction["allowed"] = [*allowed, *missing]
    else:
        kept = [n for n in allowed if n not in ORCHA_ALLOWED_ENV]
        if len(kept) == len(allowed):
            return False
        if kept:
            redaction["allowed"] = kept
        else:
            redaction.pop("allowed", None)
    if redaction:
        security["environmentVariableRedaction"] = redaction
    else:
        security.pop("environmentVariableRedaction", None)
    if security:
        settings["security"] = security
    else:
        settings.pop("security", None)
    return True


def ensure_workspace_settings(
    cwd: str,
    *,
    hooks: bool = True,
    mcp_servers: Optional[dict] = None,
) -> bool:
    """Bring Orcha's entries in ``<cwd>/.gemini/settings.json`` to what THIS run wants.

    Adds the file-lock hooks (``hooks``) and the QA tool server (``mcp_servers``) when wanted,
    and removes Orcha's own hooks, server and token allow-list entry when not (QA turned off,
    a sandboxed run, a workflow launch), so a reused folder never keeps a stale tool server.
    Everything else in the file stays as it is. A file left with nothing but Orcha's entries
    removed is deleted again. Written only when something changed. Returns False when the file
    is unreadable or not a plain JSON object (Gemini also accepts ``//`` comments, which this
    reader cannot keep): it is then left alone and the caller logs it."""
    from .cli_hooks import _ensure_hooks

    path = workspace_settings_path(cwd)
    settings: dict = {}
    existed = path.exists()
    if existed:
        try:
            settings = json.loads(path.read_text() or "{}")
        except (OSError, ValueError):
            return False
        if not isinstance(settings, dict):
            return False
    wanted = dict(mcp_servers or {})
    steps = (
        _ensure_hooks(settings, GEMINI_HOOKS) if hooks else _drop_orcha_hooks(settings),
        _reconcile_servers(settings, wanted),
        _reconcile_allowed_env(settings, any(n in wanted for n in ORCHA_MCP_SERVERS)),
    )
    if any(step is None for step in steps):
        return False
    if not any(steps):
        return True
    try:
        if not settings:
            if existed:
                path.unlink()
                try:
                    path.parent.rmdir()   # only when empty
                except OSError:
                    pass
            return True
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

    A resumed session already holds the persona, so only the wake prompt is sent then. An
    agy session (``agy:<id>``, from a Google One run) cannot be resumed here: fresh start.
    """
    if resume_session_id and resume_session_id.startswith("agy:"):
        resume_session_id = None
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
    if resume_session_id and resume_session_id.startswith("agy:"):
        resume_session_id = None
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


def prepare_env(env: dict, executable: Optional[str], *, key_injected: bool = False) -> None:
    """Pick the API-key sign-in for the project's opted-in key, and make the CLI's Node findable.

    Only a key Orcha injected for this run (the project's Gemini key switch is ON) forces the
    API-key sign-in. A person's own GEMINI_API_KEY export does not override their saved
    Google sign-in; the CLI itself still falls back to that key when nothing is saved. Gemini
    CLI is a Node script (``#!/usr/bin/env node``); an nvm or Homebrew install keeps ``node``
    beside ``gemini``, a folder a launchd-started notifier often lacks.
    """
    if key_injected and env.get("GEMINI_API_KEY"):
        env["GEMINI_CLI_AUTH_OVERRIDE"] = GEMINI_API_KEY_AUTH
    if executable and os.path.isabs(executable):
        bin_dir = os.path.dirname(executable)
        parts = [p for p in (env.get("PATH") or "").split(os.pathsep) if p]
        if bin_dir not in parts:
            env["PATH"] = os.pathsep.join([bin_dir, *parts])
    # Headless runs must never open a browser sign-in or stop on an update prompt.
    env.setdefault("NO_BROWSER", "true")

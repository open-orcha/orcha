"""Resolve host runtime executables, prompts, and compatible command-line flags."""

from __future__ import annotations

import glob
import os
import pathlib
import shutil
from typing import Optional

RUNTIME_CLAUDE = "claude"
RUNTIME_CODEX = "codex"
RUNTIME_GEMINI = "gemini"
ORCHA_CLAUDE_EXEC = "ORCHA_CLAUDE_EXEC"
ORCHA_CODEX_EXEC = "ORCHA_CODEX_EXEC"
ORCHA_GEMINI_EXEC = "ORCHA_GEMINI_EXEC"
_CODEX_EXEC_FALLBACKS = (
    "/Applications/Codex.app/Contents/Resources/codex",
    "/opt/homebrew/bin/codex",
    "/usr/local/bin/codex",
    "~/.local/bin/codex",
)
# Gemini CLI installs through npm, so it usually lives under the Node that installed it
# (nvm on most Macs), which a launchd-started notifier does not have on PATH.
_GEMINI_EXEC_FALLBACKS = (
    "/opt/homebrew/bin/gemini",
    "/usr/local/bin/gemini",
    "~/.local/bin/gemini",
    "~/.npm-global/bin/gemini",
    "~/.volta/bin/gemini",
)
_GEMINI_NVM_GLOB = "~/.nvm/versions/node/*/bin/gemini"
# Antigravity CLI (agy): the Google One / personal-account path for Gemini agents (Google
# moved those accounts from Gemini CLI to agy on 2026-06-18). Its official installer puts
# the native binary in ~/.local/bin, which a launchd-started notifier may lack on PATH.
ORCHA_AGY_EXEC = "ORCHA_AGY_EXEC"
_AGY_EXEC_FALLBACKS = (
    "~/.local/bin/agy",
    "/opt/homebrew/bin/agy",
    "/usr/local/bin/agy",
)
# Codex accepts these values verbatim; per-model validation happens in the portal catalog.
_CODEX_EFFORT = {
    effort: effort for effort in ("low", "medium", "high", "xhigh", "max", "ultra")
}
_RUNTIME_EXECUTABLES = {
    RUNTIME_CLAUDE: "claude",
    RUNTIME_CODEX: "codex",
    RUNTIME_GEMINI: "gemini",
}
_RUNTIME_EXEC_OVERRIDES = {
    RUNTIME_CLAUDE: ORCHA_CLAUDE_EXEC,
    RUNTIME_CODEX: ORCHA_CODEX_EXEC,
    RUNTIME_GEMINI: ORCHA_GEMINI_EXEC,
}


def _normalize_runtime(runtime: Optional[str]) -> str:
    return runtime if runtime in (RUNTIME_CODEX, RUNTIME_GEMINI) else RUNTIME_CLAUDE


def _runtime_executable(runtime: Optional[str]) -> str:
    return _RUNTIME_EXECUTABLES[_normalize_runtime(runtime)]


def _is_one_shot_cli_runtime(runtime: Optional[str]) -> bool:
    """True for runtimes that take persona text inside the prompt (Codex, Gemini)."""
    return _normalize_runtime(runtime) in (RUNTIME_CODEX, RUNTIME_GEMINI)


def _gemini_exec_fallbacks() -> tuple[str, ...]:
    """Fixed install spots plus every nvm Node bin, newest Node version first."""
    nvm = sorted(
        glob.glob(os.path.expanduser(_GEMINI_NVM_GLOB)),
        key=_node_version_key,
        reverse=True,
    )
    return (*_GEMINI_EXEC_FALLBACKS, *nvm)


def _node_version_key(path: str) -> tuple[int, ...]:
    """Sort key for ~/.nvm/versions/node/v22.18.0/bin/gemini -> (22, 18, 0)."""
    version = pathlib.Path(path).parent.parent.name.lstrip("v")
    parts = []
    for piece in version.split("."):
        parts.append(int(piece) if piece.isdigit() else -1)
    return tuple(parts)


def _executable_override(env_var: str) -> Optional[str]:
    override = os.environ.get(env_var)
    if not override:
        return None
    if shutil.which(override):
        return override
    p = pathlib.Path(override).expanduser()
    return str(p) if p.is_file() and os.access(p, os.X_OK) else None


def _resolve_runtime_executable(
    runtime: Optional[str],
    fallbacks: Optional[tuple[str, ...]] = None,
) -> Optional[str]:
    runtime = _normalize_runtime(runtime)
    leaf = _runtime_executable(runtime)
    override = _executable_override(_RUNTIME_EXEC_OVERRIDES[runtime])
    if override:
        return override
    if shutil.which(leaf):
        return leaf
    candidates: tuple[str, ...] = ()
    if runtime == RUNTIME_CODEX:
        candidates = fallbacks or _CODEX_EXEC_FALLBACKS
    elif runtime == RUNTIME_GEMINI:
        candidates = fallbacks or _gemini_exec_fallbacks()
    for candidate in candidates:
        p = pathlib.Path(candidate).expanduser()
        if p.is_file() and os.access(p, os.X_OK):
            return str(p)
    return None


def _resolve_agy_executable() -> Optional[str]:
    """agy for a Gemini agent on the Google One path: override, PATH, then install spots."""
    override = _executable_override(ORCHA_AGY_EXEC)
    if override:
        return override
    if shutil.which("agy"):
        return "agy"
    for candidate in _AGY_EXEC_FALLBACKS:
        p = pathlib.Path(candidate).expanduser()
        if p.is_file() and os.access(p, os.X_OK):
            return str(p)
    return None


def _codex_prompt(prompt: str, system_prompt: Optional[str]) -> str:
    if not system_prompt:
        return prompt
    return f"{system_prompt.strip()}\n\n## Orcha Wake Instruction\n{prompt}"


# Gemini CLI has no system-prompt flag either: persona + digest go first in the one prompt.
_gemini_prompt = _codex_prompt


def _runtime_extra_flags(runtime: Optional[str], flags: Optional[str]) -> list[str]:
    """Carry user-supplied headless flags, dropping Claude-only permission flags elsewhere."""
    extra = flags.split() if flags else []
    if not _is_one_shot_cli_runtime(runtime):
        return extra
    filtered: list[str] = []
    skip_next = False
    for flag in extra:
        if skip_next:
            skip_next = False
            continue
        if flag == "--dangerously-skip-permissions":
            continue
        if flag == "--permission-mode":
            skip_next = True
            continue
        if flag.startswith("--permission-mode="):
            continue
        filtered.append(flag)
    return filtered

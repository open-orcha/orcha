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

import os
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
# default). Matches the 20-minute headless worker cap.
AGY_PRINT_TIMEOUT_S = 20 * 60
_BASE_FLAGS = ("--output-format", "stream-json", "--dangerously-skip-permissions")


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
    --model <slug> --print-timeout <N>s [--conversation <id>]``.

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

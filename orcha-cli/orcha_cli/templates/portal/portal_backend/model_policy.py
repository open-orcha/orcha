"""Define supported worker models and resolve persisted runtime preferences."""

from typing import Optional

try:  # Rendered portal modules sit beside llm_catalog; native installs use the package.
    from llm_catalog import MODEL_REPLACEMENTS, RETIRED_MODEL_IDS
except ImportError:
    from orcha_cli.llm_catalog import MODEL_REPLACEMENTS, RETIRED_MODEL_IDS

_STANDARD_EFFORTS = ["low", "medium", "high", "xhigh"]
_MAX_EFFORTS = [*_STANDARD_EFFORTS, "max"]
_ULTRA_EFFORTS = [*_MAX_EFFORTS, "ultra"]
# A Gemini agent runs one of two paths (notifier_headless): Gemini CLI on the project's Gemini
# API key ("api_key"), or Antigravity CLI (agy) on the person's Google sign-in ("google_sign_in").
# Each Gemini row's "gemini_paths" names the paths that offer the model; a model run on a path
# that lacks it ends at once with a message, never as another model (notifier_agy).
_GEMINI_API_KEY = "api_key"
_GEMINI_SIGN_IN = "google_sign_in"
_GEMINI_BOTH_PATHS = [_GEMINI_API_KEY, _GEMINI_SIGN_IN]
# The effort lists are what `agy models` offers (checked 2026-12-21, agy 1.6.1): agy takes the
# effort in the model id (gemini-4-neon-xhigh), so it applies on the Google sign-in path. Gemini
# CLI cannot set a thinking level per run (it reads one only from a settings file per project,
# notifier_gemini), so on the API-key path a model runs at its own default level.
_GEMINI_FOUR_EFFORTS = list(_STANDARD_EFFORTS)
_GEMINI_CARBON_EFFORTS = ["low", "medium", "high"]
_GEMINI_NO_EFFORTS: list[str] = []

AVAILABLE_MODELS = [
    {
        "id": "claude-fable-5-2",
        "name": "Fable 5.2",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    # Opus 5.6 and Sonnet 5.6 replace Opus 5.5 and Sonnet 5.5, which move to them through
    # MODEL_REPLACEMENTS. Both take all five effort levels (platform.claude.com/docs effort
    # page, checked 2026-12-21).
    {
        "id": "claude-opus-5-6",
        "name": "Opus 5.6",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    {
        "id": "claude-sonnet-5-6",
        "name": "Sonnet 5.6",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    {
        "id": "claude-fable-5",
        "name": "Fable 5",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    {
        "id": "claude-opus-5",
        "name": "Opus 5",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    {
        "id": "claude-sonnet-5",
        "name": "Sonnet 5",
        "runtime": "claude",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    {
        "id": "claude-haiku-4-5-20251001",
        "name": "Haiku 4.5",
        "runtime": "claude",
        "reasoning_efforts": [],
    },
    {
        "id": "gpt-6.3-astra",
        "name": "GPT-6.3 Astra",
        "runtime": "codex",
        "reasoning_efforts": _ULTRA_EFFORTS,
    },
    {
        "id": "gpt-6.2-sol",
        "name": "GPT-6.2 Sol",
        "runtime": "codex",
        "reasoning_efforts": _ULTRA_EFFORTS,
    },
    {
        "id": "gpt-6.1-terra",
        "name": "GPT-6.1 Terra",
        "runtime": "codex",
        "reasoning_efforts": _ULTRA_EFFORTS,
    },
    {
        "id": "gpt-6-luna",
        "name": "GPT-6 Luna",
        "runtime": "codex",
        "reasoning_efforts": _MAX_EFFORTS,
    },
    # Newest Gemini models only (aistudio.google.com/docs/models + changelog, and `agy models`,
    # checked 2026-12-21). Superseded Gemini ids move to these through MODEL_REPLACEMENTS: agy
    # still lists Gemini 4 Hydrogen, which Gemini Helium succeeds, so Hydrogen is not offered.
    # agy's Claude models are never a Gemini choice.
    {
        "id": "gemini-4-carbon",
        "name": "Gemini 4 Carbon",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_CARBON_EFFORTS,
        "gemini_paths": _GEMINI_BOTH_PATHS,
    },
    {
        "id": "gemini-4-neon",
        "name": "Gemini 4 Neon",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_FOUR_EFFORTS,
        "gemini_paths": _GEMINI_BOTH_PATHS,
    },
    {
        "id": "gemini-helium",
        "name": "Gemini Helium",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_FOUR_EFFORTS,
        "gemini_paths": _GEMINI_BOTH_PATHS,
    },
    # Not offered by agy: Gemini CLI on the API key only.
    {
        "id": "gemini-3.5-flash-lite",
        "name": "Gemini 3.5 Flash-Lite",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_NO_EFFORTS,
        "gemini_paths": [_GEMINI_API_KEY],
    },
    # agy only (not in Google's API model list): a Neon or Carbon planner paired with a faster
    # executor. agy lists no effort levels for them.
    {
        "id": "gemini-pro-orchestrator-neon",
        "name": "Orchestrator (Neon)",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_NO_EFFORTS,
        "gemini_paths": [_GEMINI_SIGN_IN],
    },
    {
        "id": "gemini-pro-orchestrator",
        "name": "Orchestrator (Carbon)",
        "runtime": "gemini",
        "reasoning_efforts": _GEMINI_NO_EFFORTS,
        "gemini_paths": [_GEMINI_SIGN_IN],
    },
]
DEFAULT_MODEL = "claude-opus-5-6"
# The model an agent lands on when a person switches it to the Gemini runtime.
DEFAULT_GEMINI_MODEL = "gemini-helium"
MODEL_IDS = {model["id"] for model in AVAILABLE_MODELS}
MODELS_BY_ID = {model["id"]: model for model in AVAILABLE_MODELS}

AVAILABLE_REASONING_EFFORTS = [
    {"id": "low", "name": "Low"},
    {"id": "medium", "name": "Medium"},
    {"id": "high", "name": "High"},
    {"id": "xhigh", "name": "Extra-high"},
    {"id": "max", "name": "Maximum"},
    {"id": "ultra", "name": "Ultra"},
]
DEFAULT_REASONING_EFFORT = "medium"
REASONING_EFFORT_IDS = {effort["id"] for effort in AVAILABLE_REASONING_EFFORTS}
REASONING_EFFORT_IDS_BY_MODEL = {
    model["id"]: set(model["reasoning_efforts"]) for model in AVAILABLE_MODELS
}


def resolve_model(model: Optional[str], supported: set[str] = MODEL_IDS) -> str:
    """Return a supported model, falling back without mutating persisted state.

    A retired id with a named replacement resolves to that replacement, so an agent saved on a
    superseded Codex model keeps running on Codex instead of silently becoming a Claude agent.
    """
    seen = set()
    while model not in supported and model in MODEL_REPLACEMENTS and model not in seen:
        seen.add(model)
        model = MODEL_REPLACEMENTS[model]
    return model if model in supported else DEFAULT_MODEL


def resolve_model_runtime(
    model: Optional[str],
    supported: set[str] = MODEL_IDS,
) -> str:
    """Return the local worker runtime for a supported persisted model."""
    resolved = resolve_model(model, supported)
    return MODELS_BY_ID.get(resolved, {}).get("runtime", "claude")


def reasoning_efforts_for_model(model: Optional[str]) -> set[str]:
    """Return the exact effort ids supported by a curated worker model."""
    resolved = resolve_model(model)
    return REASONING_EFFORT_IDS_BY_MODEL.get(resolved, set())


def resolve_reasoning_effort(
    effort: Optional[str], model: Optional[str] = None
) -> Optional[str]:
    """Return a model-compatible effort while preserving an unset preference."""
    if effort is None:
        return None
    if model is None:
        return effort if effort in REASONING_EFFORT_IDS else DEFAULT_REASONING_EFFORT
    supported = reasoning_efforts_for_model(model)
    if effort in supported:
        return effort
    return DEFAULT_REASONING_EFFORT if DEFAULT_REASONING_EFFORT in supported else None

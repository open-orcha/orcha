"""Estimate the dollar cost of a Gemini agent run from its token usage.

The Gemini CLI reports token counts on its terminal stream-json `result` event but no dollar
figure, so a Gemini run's cost is ESTIMATED here from the agent's model, like a Codex run's.

THE TABLE IS AN ESTIMATE: Google's paid Standard-tier list price per 1M tokens (input, cached
input, output including thinking) from https://aistudio.google.com/docs/pricing, read
2026-12-20. It is not read from a bill and goes stale when prices change. A model that is not
listed gets NO cost (None) — tokens are still recorded — never a guessed $0. Free-tier, Batch,
Flex, Priority and the 2027-01-12 cache-write charge for Gemini 4 models are not modelled.

Token convention (matches the Claude fields): `input_tokens` is the UNCACHED input,
`cache_read_input_tokens` the cached input, `output_tokens` the output (thinking included).
The daemon's log parser does that split (notifier_process._gemini_usage).
"""

from __future__ import annotations

from typing import Optional

from portal_backend.codex_pricing import _count

# model id -> (input, cached input, output) USD per 1M tokens. ESTIMATES — see module docstring.
GEMINI_PRICES_PER_MTOK: dict[str, tuple[float, float, float]] = {
    "gemini-4-carbon": (4.00, 0.20, 20.00),
    "gemini-4-neon": (3.00, 0.15, 15.00),
    "gemini-helium": (1.50, 0.075, 7.50),
    "gemini-3.5-flash-lite": (0.30, 0.03, 2.50),
}


def estimate_gemini_cost_usd(
    model: Optional[str],
    *,
    input_tokens=None,
    cache_read_input_tokens=None,
    output_tokens=None,
) -> Optional[float]:
    """Estimated USD for one Gemini run, or None when the model is unpriced or no tokens arrived."""
    if not model:
        return None
    price = GEMINI_PRICES_PER_MTOK.get(str(model).strip().lower())
    if price is None:
        return None
    if input_tokens is None and cache_read_input_tokens is None and output_tokens is None:
        return None
    fresh, cached, out = price
    cost = (
        _count(input_tokens) * fresh
        + _count(cache_read_input_tokens) * cached
        + _count(output_tokens) * out
    ) / 1_000_000
    return round(cost, 6)

"""Gemini as a third agent runtime, portal side: catalog, settings writes, wake-scan, key slot,
cost estimate, run metrics and command evidence.

Plan for task 09eaa764 (approved 2026-12-20): the picker offers only the newest Gemini models;
an agent on one wakes on the `gemini` runtime; superseded Gemini ids move to their replacement,
never to Claude. Task bf042823 (approved 2026-12-21) added the agy effort levels and the two
agy-only Orchestrator models.
"""

import json
import pathlib
import sys
import types

import pytest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "orcha-cli"))
from orcha_cli import notifier_agent_keys, secret_box  # noqa: E402
from orcha_cli.llm_catalog import MODEL_REPLACEMENTS, RETIRED_MODEL_IDS  # noqa: E402
from portal_backend.container_metrics_routes import parse_output_tail  # noqa: E402
from portal_backend.evidence_parse import extract_commands  # noqa: E402
from portal_backend.model_policy import (  # noqa: E402
    AVAILABLE_MODELS,
    DEFAULT_GEMINI_MODEL,
    MODEL_IDS,
    MODELS_BY_ID,
    resolve_model,
    resolve_model_runtime,
)

GEMINI_PICKER = [
    "gemini-4-carbon", "gemini-4-neon", "gemini-helium", "gemini-3.5-flash-lite",
    "gemini-pro-orchestrator-neon", "gemini-pro-orchestrator",
]
# Effort levels per Gemini model = what `agy models` lists (agy 1.6.1, 2026-12-21), and the paths
# that offer each model (Gemini CLI on the API key, Antigravity CLI on the Google sign-in).
GEMINI_EFFORTS = {
    "gemini-4-carbon": ["low", "medium", "high"],
    "gemini-4-neon": ["low", "medium", "high", "xhigh"],
    "gemini-helium": ["low", "medium", "high", "xhigh"],
    "gemini-3.5-flash-lite": [],
    "gemini-pro-orchestrator-neon": [],
    "gemini-pro-orchestrator": [],
}
BOTH = ["api_key", "google_sign_in"]
GEMINI_PATHS = {
    "gemini-4-carbon": BOTH, "gemini-4-neon": BOTH, "gemini-helium": BOTH,
    "gemini-3.5-flash-lite": ["api_key"],
    "gemini-pro-orchestrator-neon": ["google_sign_in"], "gemini-pro-orchestrator": ["google_sign_in"],
}
MASTER = "gemini-agent-keys-master-0123456789"
GEMINI_KEY = "test-gemini-key-not-real-0009999"


@pytest.fixture(autouse=True)
def _reset_agent_keys():
    notifier_agent_keys.reset()
    yield
    notifier_agent_keys.reset()


async def _scan_candidate(client, container, aid):
    scan = (await client.get(f"/api/containers/{container['id']}/wake-scan")).json()
    return next(c for c in scan["candidates"] if c["agent_id"] == aid)


# ---- catalog ------------------------------------------------------------------------------


def test_catalog_lists_only_the_newest_gemini_models_on_the_gemini_runtime():
    gemini = [m["id"] for m in AVAILABLE_MODELS if m["runtime"] == "gemini"]
    assert gemini == GEMINI_PICKER
    assert DEFAULT_GEMINI_MODEL == "gemini-helium" and DEFAULT_GEMINI_MODEL in gemini
    assert {m: MODELS_BY_ID[m]["reasoning_efforts"] for m in GEMINI_PICKER} == GEMINI_EFFORTS
    assert {m: MODELS_BY_ID[m]["gemini_paths"] for m in GEMINI_PICKER} == GEMINI_PATHS
    assert MODELS_BY_ID["gemini-pro-orchestrator-neon"]["name"] == "Orchestrator (Neon)"
    assert MODELS_BY_ID["gemini-pro-orchestrator"]["name"] == "Orchestrator (Carbon)"
    # Helium succeeds Hydrogen; agy's Claude models are never a Gemini choice
    assert "gemini-4-hydrogen" not in MODEL_IDS
    assert MODEL_REPLACEMENTS["gemini-4-hydrogen"] == "gemini-helium"
    # the agy table agrees with the catalog: same efforts, and exactly the sign-in models
    from orcha_cli.notifier_agy import AGY_MODEL_EFFORTS, AGY_ONLY_MODELS
    sign_in = [m for m in GEMINI_PICKER if "google_sign_in" in GEMINI_PATHS[m]]
    assert sorted(AGY_MODEL_EFFORTS) == sorted(sign_in)
    assert all(list(AGY_MODEL_EFFORTS[m]) == GEMINI_EFFORTS[m] for m in sign_in)
    assert sorted(AGY_ONLY_MODELS) == sorted(m for m in GEMINI_PICKER if GEMINI_PATHS[m] == ["google_sign_in"])


def test_gemini_efforts_resolve_per_model():
    from portal_backend.model_policy import resolve_reasoning_effort

    assert resolve_reasoning_effort("xhigh", "gemini-4-neon") == "xhigh"
    assert resolve_reasoning_effort("xhigh", "gemini-4-carbon") == "medium"   # Carbon tops at high
    assert resolve_reasoning_effort("high", "gemini-pro-orchestrator") is None
    assert resolve_reasoning_effort("low", "gemini-3.5-flash-lite") is None


def test_superseded_gemini_ids_resolve_to_a_current_gemini_model_never_claude():
    gemini_old = [old for old in MODEL_REPLACEMENTS if old.startswith("gemini-")]
    assert {"gemini-2.5-pro", "gemini-2.5-flash", "gemini-4-hydrogen"} <= set(gemini_old)
    for old in gemini_old:
        assert old in RETIRED_MODEL_IDS and old not in MODEL_IDS
        # one hop: every target is a model the picker offers today
        assert MODEL_REPLACEMENTS[old] in GEMINI_PICKER, old
        assert resolve_model(old) in GEMINI_PICKER
        assert resolve_model_runtime(old) == "gemini"


async def test_models_route_offers_gemini_with_its_runtime(client):
    models = (await client.get("/api/models")).json()["models"]
    by_id = {m["id"]: m for m in models}
    for mid in GEMINI_PICKER:
        assert by_id[mid]["runtime"] == "gemini"
        assert by_id[mid]["reasoning_efforts"] == GEMINI_EFFORTS[mid]
        assert by_id[mid]["gemini_paths"] == GEMINI_PATHS[mid]
    assert by_id["gemini-pro-orchestrator-neon"]["name"] == "Orchestrator (Neon)"
    assert by_id["gemini-pro-orchestrator"]["name"] == "Orchestrator (Carbon)"
    assert "gemini-2.5-pro" not in by_id and "gemini-4-hydrogen" not in by_id
    assert not any(m["runtime"] == "gemini" and not m["id"].startswith("gemini-") for m in models)


# ---- settings writes + wake-scan -----------------------------------------------------------


async def test_agent_switched_to_gemini_wakes_on_the_gemini_runtime(client, container, make_agent):
    aid = (await make_agent("Gem", "engineer"))["agent_id"]
    r = await client.post(f"/api/agents/{aid}/model", json={"model": "gemini-4-neon"})
    assert r.status_code == 200, r.text
    candidate = await _scan_candidate(client, container, aid)
    assert candidate["model"] == "gemini-4-neon"
    assert candidate["model_runtime"] == "gemini"
    # back to Claude: the runtime follows the model
    claude = next(m["id"] for m in AVAILABLE_MODELS if m["runtime"] == "claude")
    r = await client.post(f"/api/agents/{aid}/model", json={"model": claude})
    assert r.status_code == 200, r.text
    assert (await _scan_candidate(client, container, aid))["model_runtime"] == "claude"


async def test_gemini_efforts_are_saved_only_where_agy_offers_them(client, make_agent):
    aid = (await make_agent("Carbon", "engineer"))["agent_id"]
    assert (await client.post(f"/api/agents/{aid}/model", json={"model": "gemini-4-carbon"})).status_code == 200
    r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "high"})
    assert r.status_code == 200, r.text
    r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "xhigh"})
    assert r.status_code == 400, r.text                     # agy has no gemini-4-carbon-xhigh
    assert (await client.post(f"/api/agents/{aid}/model", json={"model": "gemini-4-neon"})).status_code == 200
    r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "xhigh"})
    assert r.status_code == 200, r.text
    for model in ("gemini-pro-orchestrator-neon", "gemini-pro-orchestrator", "gemini-3.5-flash-lite"):
        assert (await client.post(f"/api/agents/{aid}/model", json={"model": model})).status_code == 200
        r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "high"})
        assert r.status_code == 400, (model, r.text)        # no levels on these


async def test_retired_gemini_id_is_refused_for_a_new_choice(client, make_agent):
    aid = (await make_agent("Old", "engineer"))["agent_id"]
    r = await client.post(f"/api/agents/{aid}/model", json={"model": "gemini-2.5-pro"})
    assert r.status_code == 400, r.text


async def test_wake_claim_accepts_the_gemini_launcher(client, make_agent):
    aid = (await make_agent("Claimer", "engineer"))["agent_id"]
    await client.post(f"/api/agents/{aid}/model", json={"model": "gemini-helium"})
    r = await client.post(f"/api/agents/{aid}/wake-claim", json={
        "lease_ttl": 600, "kind": "ephemeral", "expected_model_runtime": "gemini"})
    assert r.status_code == 200, r.text
    assert r.json()["model_runtime"] == "gemini"


async def test_openapi_documents_the_gemini_runtime(client):
    spec = (await client.get("/openapi.json")).json()
    claim = spec["components"]["schemas"]["WakeClaim"]["properties"]["expected_model_runtime"]
    patterns = [claim.get("pattern")] + [s.get("pattern") for s in claim.get("anyOf", [])]
    assert "^(claude|codex|gemini)$" in patterns
    status = json.dumps(spec["components"]["schemas"]["ProviderKeyStatus"])
    assert '"gemini"' in status


# ---- Gemini key slot ------------------------------------------------------------------------


async def test_gemini_key_is_an_agent_only_slot_sealed_into_the_wake_scan(client, container, make_agent, monkeypatch):
    monkeypatch.setenv("ORCHA_SECRET_KEY", MASTER)
    monkeypatch.setenv("ORCHA_LLM_API_KEY", "sk-env-override-0000")  # never the Gemini agent key
    cid = container["id"]
    hid = (await make_agent("Operator", kind="human"))["agent_id"]
    r = await client.put(f"/api/containers/{cid}/settings/provider-keys/gemini",
                         json={"actor_agent_id": hid, "api_key": GEMINI_KEY})
    assert r.status_code == 200, r.text
    assert GEMINI_KEY not in r.text
    keys = {k["provider"]: k for k in (await client.get(f"/api/containers/{cid}/settings/provider-keys")).json()["keys"]}
    assert keys["gemini"]["agent_runtime"] == "gemini" and keys["gemini"]["agent_only"] is True
    assert (await client.get(f"/api/containers/{cid}/wake-scan")).json()["agent_keys_enc"]["gemini"] is None

    r = await client.put(f"/api/containers/{cid}/settings/provider-keys/gemini/agent-use",
                         json={"actor_agent_id": hid, "use_for_agents": True})
    assert r.status_code == 200, r.text
    assert r.json() == {"provider": "gemini", "use_for_agents": True, "agent_runtime": "gemini"}
    scan = (await client.get(f"/api/containers/{cid}/wake-scan")).json()
    blob = scan["agent_keys_enc"]["gemini"]
    assert blob and GEMINI_KEY not in json.dumps(scan)
    assert secret_box.unseal(blob) == GEMINI_KEY
    assert scan["agent_keys_enc"]["claude"] is None and scan["agent_keys_enc"]["codex"] is None


def test_daemon_puts_the_gemini_key_only_into_a_gemini_child_env(monkeypatch):
    monkeypatch.setenv("ORCHA_SECRET_KEY", MASTER)
    services = types.SimpleNamespace(_secret_box=secret_box)
    notifier_agent_keys.remember(
        "CID-G", {"agent_keys_enc": {"claude": None, "codex": None, "gemini": secret_box.seal(GEMINI_KEY)}}
    )
    env = {"GOOGLE_API_KEY": "other", "PATH": "/bin"}
    assert notifier_agent_keys.inject(env, "gemini", None, services, quiet=True)
    assert env["GEMINI_API_KEY"] == GEMINI_KEY
    assert "GOOGLE_API_KEY" not in env  # the CLI would prefer it over GEMINI_API_KEY
    codex_env = {"PATH": "/bin"}
    assert not notifier_agent_keys.inject(codex_env, "codex", None, services, quiet=True)
    assert "GEMINI_API_KEY" not in codex_env


# ---- cost, metrics, evidence -----------------------------------------------------------------


async def test_finish_estimates_gemini_cost_from_the_agent_model(client, make_agent, db):
    aid = (await make_agent("Gemma", "eng"))["agent_id"]
    db.execute("UPDATE agents SET model='gemini-helium' WHERE id=%s", (aid,))
    rid = (await client.post(f"/api/agents/{aid}/runs",
                             json={"wake_kind": "ephemeral", "runtime": "gemini"})).json()["run_id"]
    f = await client.post(f"/api/runs/{rid}/finish", json={
        "status": "exited", "exit_code": 0, "input_tokens": 600, "cache_read_input_tokens": 400,
        "output_tokens": 500, "cache_creation_input_tokens": 0})
    assert f.status_code == 200, f.text
    row = db.execute("SELECT total_cost_usd FROM worker_runs WHERE run_id=%s", (rid,))[0]
    expected = (600 * 1.50 + 400 * 0.075 + 500 * 7.50) / 1_000_000
    assert float(row["total_cost_usd"]) == pytest.approx(expected, rel=1e-4)


async def test_finish_prices_an_antigravity_run_at_the_model_it_ran(client, make_agent, db):
    """agy (Google One path) runs an API-key-only model as Helium; the bridge names that model
    on the result line, so the estimate uses Helium prices, not the saved Carbon ones."""
    aid = (await make_agent("Gemma", "eng"))["agent_id"]
    db.execute("UPDATE agents SET model='gemini-4-carbon' WHERE id=%s", (aid,))
    rid = (await client.post(f"/api/agents/{aid}/runs",
                             json={"wake_kind": "ephemeral", "runtime": "gemini"})).json()["run_id"]
    log = "\n".join([
        json.dumps({"type": "init", "session_id": "agy:c1", "model": "gemini-helium-high", "cli": "agy"}),
        json.dumps({"type": "result", "status": "success", "stats": {}, "model": "gemini-helium-high"}),
    ])
    f = await client.post(f"/api/runs/{rid}/finish", json={
        "status": "exited", "exit_code": 0, "output": log, "input_tokens": 600,
        "cache_read_input_tokens": 400, "output_tokens": 500, "cache_creation_input_tokens": 0})
    assert f.status_code == 200, f.text
    row = db.execute("SELECT total_cost_usd FROM worker_runs WHERE run_id=%s", (rid,))[0]
    expected = (600 * 1.50 + 400 * 0.075 + 500 * 7.50) / 1_000_000
    assert float(row["total_cost_usd"]) == pytest.approx(expected, rel=1e-4)


def test_run_metrics_read_gemini_tokens_from_the_result_stats():
    tail = "\n".join([
        json.dumps({"type": "message", "role": "assistant", "content": "ok", "delta": True}),
        json.dumps({"type": "result", "status": "success",
                    "stats": {"total_tokens": 30, "input_tokens": 20, "output_tokens": 10}}),
    ])
    assert parse_output_tail(tail) == {"cost": None, "tokens_in": 20, "tokens_out": 10}


def test_command_evidence_reads_gemini_shell_calls():
    # CLI 0.74.1 stream-json: tool_result.output = the raw command output (resultDisplay);
    # status stays "success" on a non-zero exit, and "Exit Code:" appears only in debug mode.
    log = "\n".join(json.dumps(o) for o in [
        {"type": "init", "session_id": "s", "model": "gemini-helium"},
        {"type": "tool_use", "tool_name": "run_shell_command", "tool_id": "a",
         "parameters": {"command": "pytest -q"}},
        {"type": "tool_result", "tool_id": "a", "status": "success", "output": "1 failed, 3 passed"},
        {"type": "tool_use", "tool_name": "read_file", "tool_id": "b", "parameters": {}},
        {"type": "tool_result", "tool_id": "b", "status": "success", "output": "x"},
        {"type": "tool_use", "tool_name": "run_shell_command", "tool_id": "c",
         "parameters": {"command": "false"}},
        # debug-mode text: the LAST "Exit Code:" line is the real one
        {"type": "tool_result", "tool_id": "c", "status": "success",
         "output": "Output: Exit Code: 0 (printed by the script)\nExit Code: 1"},
        {"type": "tool_use", "tool_name": "run_shell_command", "tool_id": "d",
         "parameters": {"command": "nosuchcmd"}},
        {"type": "tool_result", "tool_id": "d", "status": "error",
         "error": {"type": "execution_failed", "message": "spawn failed"}},
    ])
    cmds = extract_commands(log)
    assert [c["command"] for c in cmds] == ["pytest -q", "false", "nosuchcmd"]
    # "success" status is NOT exit 0: unknown, so the evidence pack never says exit_ok
    assert cmds[0]["exit_code"] is None and cmds[0]["is_error"] is None and "3 passed" in cmds[0]["output"]
    assert cmds[1]["exit_code"] == 1 and cmds[1]["is_error"] is True
    assert cmds[2]["exit_code"] is None and cmds[2]["is_error"] is True and "spawn failed" in cmds[2]["output"]


def test_failure_text_reads_gemini_fatal_end_and_skips_warnings():
    from portal_backend.run_failure_text import failure_reason, last_error

    out = "\n".join([
        json.dumps({"type": "init", "session_id": "s", "model": "gemini-helium"}),
        json.dumps({"type": "error", "severity": "warning", "message": "YOLO mode is enabled."}),
        json.dumps({"type": "result", "status": "error",
                    "error": {"type": "FatalAuthenticationError", "message": "Please set an Auth method"}}),
    ])
    assert last_error(out) == "Please set an Auth method"
    assert failure_reason({"status": "failed", "output": out}) == "Please set an Auth method"
    # a warning alone is not a failure reason
    warn = json.dumps({"type": "error", "severity": "warning", "message": "YOLO mode is enabled."})
    assert last_error(warn) is None
    # Claude's error result is unchanged
    claude = json.dumps({"type": "result", "subtype": "error_during_execution", "is_error": True, "result": "boom"})
    assert last_error(claude) == "boom"


def test_qa_run_log_reads_gemini_tool_calls_and_end_errors():
    from portal_backend.qa_run_log import lines_of

    def line(o):
        return lines_of(json.dumps(o).encode())

    shell = line({"type": "tool_use", "tool_name": "run_shell_command", "tool_id": "a",
                  "parameters": {"command": "xcodebuild test"}})
    assert len(shell) == 1 and shell[0]["text"]  # read as a shell command (Bash)
    assert line({"type": "tool_use", "tool_name": "capture_evidence", "tool_id": "b"})[0]["text"] == "Captured evidence"
    assert line({"type": "tool_use", "tool_name": "tap", "tool_id": "c"}) == []  # device steps live in qa_steps
    assert line({"type": "message", "role": "assistant", "content": "chunk", "delta": True}) == []
    quota = line({"type": "result", "status": "error", "error": {"message": "429 RESOURCE_EXHAUSTED"}})
    assert quota[0]["kind"] == "limit"
    failed = line({"type": "result", "status": "error", "error": {"message": "auth failed"}})
    assert failed[0] == {"kind": "error", "level": "error", "text": "auth failed", "at": None}
    assert line({"type": "result", "status": "success", "stats": {}}) == []
    # Claude's error result is still read the Claude way
    claude = line({"type": "result", "subtype": "error_during_execution", "is_error": True, "result": "boom"})
    assert claude[0]["text"] == "boom"

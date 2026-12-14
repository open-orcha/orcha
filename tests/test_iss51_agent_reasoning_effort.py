"""GH #51 — per-agent reasoning effort, wired through to the worker spawn.

POST /api/agents/{aid}/reasoning-effort {reasoning_effort} persists agents.reasoning_effort;
it flows through the container read payload and the wake-scan candidate, where the daemon
passes it to the worker — `claude --effort <level>` (or Codex `model_reasoning_effort`).
Validation is curated per model; humans carry no effort. An unknown/NULL value
is not the same thing: NULL preserves the runtime default by omitting the argv, while unknown
stale data resolves to the server default rather than reaching the argv.
"""
import pathlib
import sys
import uuid

import pytest

import main

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent / "orcha-cli"))
from orcha_cli import notifier  # noqa: E402


async def _effort_in_payload(client, cid, alias):
    r = await client.get(f"/api/containers/{cid}")
    assert r.status_code == 200, r.text
    a = next(x for x in r.json()["agents"] if x["alias"] == alias)
    return a["reasoning_effort"]


# ---------- set / read / validate ----------

async def test_set_effort_persists_and_flows_through_read_payload(client, container, make_agent):
    a = await make_agent("Effo", "eng")
    aid = a["agent_id"]
    assert await _effort_in_payload(client, container["id"], "Effo") is None   # NULL = server default

    r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "high"})
    assert r.status_code == 200, r.text
    assert r.json() == {"agent_id": aid, "reasoning_effort": "high"}
    assert await _effort_in_payload(client, container["id"], "Effo") == "high"

    r = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": None})
    assert r.status_code == 200, r.text
    assert r.json() == {"agent_id": aid, "reasoning_effort": None}
    assert await _effort_in_payload(client, container["id"], "Effo") is None


async def test_unknown_effort_rejected(client, container, make_agent):
    a = await make_agent("Picky", "eng")
    r = await client.post(f"/api/agents/{a['agent_id']}/reasoning-effort",
                          json={"reasoning_effort": "ludicrous"})
    assert r.status_code == 400, r.text
    assert "not valid" in r.text


async def test_unknown_agent_404(client):
    r = await client.post(f"/api/agents/{uuid.uuid4()}/reasoning-effort",
                          json={"reasoning_effort": "high"})
    assert r.status_code == 404, r.text


async def test_bad_uuid_400(client):
    r = await client.post("/api/agents/not-a-uuid/reasoning-effort",
                          json={"reasoning_effort": "high"})
    assert r.status_code == 400, r.text


async def test_human_rejected(client, container, make_agent):
    h = await make_agent("Human", "human", kind="human")
    r = await client.post(f"/api/agents/{h['agent_id']}/reasoning-effort",
                          json={"reasoning_effort": "high"})
    assert r.status_code == 400, r.text
    assert "humans carry no reasoning effort" in r.text


async def test_effort_changed_event_emitted(client, container, make_agent, db):
    a = await make_agent("Eventy", "eng")
    aid = a["agent_id"]
    await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "xhigh"})
    rows = db.execute(
        "SELECT detail FROM events WHERE entity_id=%s AND event_type='reasoning_effort_changed'", (aid,))
    assert rows and rows[0]["detail"]["reasoning_effort"] == "xhigh"


async def test_list_efforts_endpoint(client):
    r = await client.get("/api/reasoning-efforts")
    assert r.status_code == 200, r.text
    body = r.json()
    ids = {e["id"] for e in body["efforts"]}
    assert ids == {"low", "medium", "high", "xhigh", "max", "ultra"}
    assert body["default"] == "medium"


async def test_effort_validation_is_model_specific(client, make_agent):
    a = await make_agent("ModelEffort", "eng")
    aid = a["agent_id"]

    assert (await client.post(
        f"/api/agents/{aid}/model", json={"model": "gpt-6-luna"}
    )).status_code == 200
    assert (await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "max"}
    )).status_code == 200
    rejected = await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "ultra"}
    )
    assert rejected.status_code == 400
    assert "not valid for model 'gpt-6-luna'" in rejected.text

    assert (await client.post(
        f"/api/agents/{aid}/model", json={"model": "gpt-6.2-sol"}
    )).status_code == 200
    assert (await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "ultra"}
    )).status_code == 200

    assert (await client.post(
        f"/api/agents/{aid}/model", json={"model": "claude-haiku-4-5-20251001"}
    )).status_code == 200
    rejected = await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "low"}
    )
    assert rejected.status_code == 400
    assert "choose one of []" in rejected.text


async def test_effort_validation_uses_default_for_retired_model(
    client, container, make_agent, db
):
    a = await make_agent("RetiredModelEffort", "eng")
    aid = a["agent_id"]
    db.execute("UPDATE agents SET model='retired-model' WHERE id=%s", (aid,))

    changed = await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "high"}
    )
    assert changed.status_code == 200, changed.text
    assert changed.json() == {"agent_id": aid, "reasoning_effort": "high"}
    assert (
        await _effort_in_payload(client, container["id"], "RetiredModelEffort")
        == "high"
    )


async def test_model_change_clears_an_incompatible_effort(client, container, make_agent):
    a = await make_agent("ResetEffort", "eng")
    aid = a["agent_id"]
    assert (await client.post(
        f"/api/agents/{aid}/model", json={"model": "gpt-6.2-sol"}
    )).status_code == 200
    assert (await client.post(
        f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "ultra"}
    )).status_code == 200

    changed = await client.post(
        f"/api/agents/{aid}/model", json={"model": "gpt-6-luna"}  # Luna has no "ultra"
    )
    assert changed.status_code == 200, changed.text
    assert changed.json()["reasoning_effort"] is None
    assert await _effort_in_payload(client, container["id"], "ResetEffort") is None


# ---------- resolver fallback (the spawn seam) ----------

def test_resolve_reasoning_effort_falls_back(monkeypatch):
    assert main.resolve_reasoning_effort("high") == "high"
    assert main.resolve_reasoning_effort("xhigh") == "xhigh"
    assert main.resolve_reasoning_effort(None) is None
    assert main.resolve_reasoning_effort("bogus") == main.DEFAULT_REASONING_EFFORT
    assert main.resolve_reasoning_effort("max", "gpt-6-luna") == "max"
    assert main.resolve_reasoning_effort("ultra", "gpt-6-luna") == main.DEFAULT_REASONING_EFFORT
    assert main.resolve_reasoning_effort("ultra", "gpt-6.3-astra") == "ultra"
    # A saved superseded id resolves to its replacement's efforts (gpt-6-astra -> gpt-6.3-astra).
    assert main.resolve_reasoning_effort("ultra", "gpt-6-astra") == "ultra"
    assert main.resolve_reasoning_effort("low", "claude-haiku-4-5-20251001") is None


# ---------- daemon candidates carry the explicit effort only when one is set ----------

async def test_wake_scan_candidate_preserves_unset_effort_end_to_end(client, container, make_agent, db):
    a = await make_agent("Scanny", "eng")
    aid = a["agent_id"]
    # default (NULL) preserves "no explicit worker flag" on the daemon candidate.
    r = await client.get(f"/api/containers/{container['id']}/wake-scan")
    cand = next(c for c in r.json()["candidates"] if c["agent_id"] == aid)
    assert cand["reasoning_effort"] is None
    _, repr_, _ = notifier.spawn_headless("/proj", "do it", None, True,
                                          alias="A", reasoning_effort=cand["reasoning_effort"],
                                          runtime="claude")
    assert "--effort" not in repr_

    await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "xhigh"})
    r = await client.get(f"/api/containers/{container['id']}/wake-scan")
    cand = next(c for c in r.json()["candidates"] if c["agent_id"] == aid)
    assert cand["reasoning_effort"] == "xhigh"

    db.execute("UPDATE agents SET reasoning_effort='bogus' WHERE id=%s", (aid,))
    r = await client.get(f"/api/containers/{container['id']}/wake-scan")
    cand = next(c for c in r.json()["candidates"] if c["agent_id"] == aid)
    assert cand["reasoning_effort"] == main.DEFAULT_REASONING_EFFORT


async def test_active_conversations_candidate_preserves_unset_effort_end_to_end(client, container, make_agent):
    human = await make_agent("KedarEffort", "human", kind="human")
    a = await make_agent("ResidentEffort", "eng")
    aid = a["agent_id"]
    r = await client.post(f"/api/agents/{aid}/conversations", json={"actor_agent_id": human["agent_id"]})
    assert r.status_code in (200, 201), r.text
    conv_id = r.json()["conversation"]["id"]

    r = await client.get(f"/api/containers/{container['id']}/active-conversations")
    cand = next(c for c in r.json()["conversations"] if c["conversation_id"] == conv_id)
    assert cand["reasoning_effort"] is None
    _, repr_, _ = notifier.spawn_resident("/proj", alias="A",
                                          reasoning_effort=cand["reasoning_effort"],
                                          runtime="claude", dry_run=True)
    assert "--effort" not in repr_

    await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "high"})
    r = await client.get(f"/api/containers/{container['id']}/active-conversations")
    cand = next(c for c in r.json()["conversations"] if c["conversation_id"] == conv_id)
    assert cand["reasoning_effort"] == "high"


# ---------- spawn argv: the effort reaches the worker command ----------

def test_spawn_headless_claude_appends_effort_flag():
    _, repr_, _ = notifier.spawn_headless("/proj", "do it", None, True,
                                          alias="A", reasoning_effort="xhigh", runtime="claude")
    assert "--effort xhigh" in repr_


def test_spawn_headless_codex_maps_effort_to_config():
    _, repr_, _ = notifier.spawn_headless("/proj", "do it", None, True,
                                          alias="A", reasoning_effort="xhigh", runtime="codex")
    assert "-c model_reasoning_effort=xhigh" in repr_
    _, repr_lo, _ = notifier.spawn_headless("/proj", "do it", None, True,
                                            alias="A", reasoning_effort="low", runtime="codex")
    assert "-c model_reasoning_effort=low" in repr_lo
    _, repr_max, _ = notifier.spawn_headless("/proj", "do it", None, True,
                                             alias="A", reasoning_effort="max", runtime="codex")
    assert "-c model_reasoning_effort=max" in repr_max


def test_spawn_headless_no_effort_no_flag():
    _, repr_, _ = notifier.spawn_headless("/proj", "do it", None, True, alias="A", runtime="claude")
    assert "--effort" not in repr_


def test_spawn_resident_appends_effort_flag():
    _, repr_, _ = notifier.spawn_resident("/proj", alias="A", reasoning_effort="high",
                                          runtime="claude", dry_run=True)
    assert "--effort high" in repr_

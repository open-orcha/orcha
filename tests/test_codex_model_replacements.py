"""Superseded Codex models leave the picker; agents saved on them move to the Codex replacement.

Task cbba072e (2026-12-14): the Codex picker keeps only the newest model of each line, per the
installed Codex CLI's model list. An agent saved on a removed id must never silently become a
Claude agent: launches resolve to the named Codex replacement at once, and the saved preference
moves at the next idle boundary through the same audited retirement path as GH #432.
"""

import uuid

import pytest

from orcha_cli.llm_catalog import MODEL_REPLACEMENTS, RETIRED_MODEL_IDS
from portal_backend.model_policy import AVAILABLE_MODELS, MODEL_IDS, MODELS_BY_ID

REPLACEMENTS = {
    "gpt-6-astra": "gpt-6.3-astra",
    "gpt-5.6-sol": "gpt-6.2-sol",
    "gpt-5.6-terra": "gpt-6.1-terra",
    "gpt-5.6-luna": "gpt-6-luna",
    "gpt-5.5": "gpt-6.2-sol",
    "gpt-5.4": "gpt-6.2-sol",
    "gpt-5.4-mini": "gpt-6-luna",
    "gpt-5.3-codex-spark": "gpt-6-luna",
}


def saved(db, aid):
    return db.execute("SELECT model, reasoning_effort FROM agents WHERE id=%s", (aid,))[0]


async def agent_on(make_agent, db, model, effort):
    aid = (await make_agent(f"On-{model}", "engineer"))["agent_id"]
    db.execute("UPDATE agents SET model=%s, reasoning_effort=%s WHERE id=%s", (model, effort, aid))
    return aid


async def scan(client, container):
    response = await client.get(f"/api/containers/{container['id']}/wake-scan")
    assert response.status_code == 200, response.text
    return response.json()


def test_replacement_map_is_the_approved_plan_and_targets_current_codex_models():
    codex_entries = {
        old: new for old, new in MODEL_REPLACEMENTS.items() if not old.startswith("gemini-")
    }
    assert codex_entries == REPLACEMENTS
    assert set(REPLACEMENTS) <= RETIRED_MODEL_IDS
    assert "claude-fable-5-1" in RETIRED_MODEL_IDS  # the earlier Claude retirement stays
    for old, new in REPLACEMENTS.items():
        assert old not in MODEL_IDS
        assert MODELS_BY_ID[new]["runtime"] == "codex"
    codex = [m["id"] for m in AVAILABLE_MODELS if m["runtime"] == "codex"]
    assert codex == ["gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna"]


async def test_removed_codex_ids_are_not_offered_or_newly_assignable(client, container, make_agent):
    ids = {m["id"] for m in (await client.get("/api/models")).json()["models"]}
    assert not set(REPLACEMENTS) & ids
    aid = (await make_agent("Picker", "engineer"))["agent_id"]
    for old in REPLACEMENTS:
        response = await client.post(f"/api/agents/{aid}/model", json={"model": old})
        assert response.status_code == 400, response.text


@pytest.mark.parametrize("old,effort", [
    ("gpt-6-astra", "max"), ("gpt-5.6-sol", "ultra"), ("gpt-5.6-terra", "ultra"),
    ("gpt-5.6-luna", "max"), ("gpt-5.5", "xhigh"), ("gpt-5.4", "high"),
    ("gpt-5.4-mini", "low"), ("gpt-5.3-codex-spark", "medium"),
])
async def test_idle_codex_agent_moves_to_its_codex_replacement_once(client, container, make_agent, db, old, effort):
    new = REPLACEMENTS[old]
    aid = await agent_on(make_agent, db, old, effort)
    for _ in range(2):
        candidate = next(c for c in (await scan(client, container))["candidates"] if c["agent_id"] == aid)
        assert candidate["model"] == new
        assert candidate["model_runtime"] == "codex"
        assert candidate["reasoning_effort"] == effort  # every old effort exists on the replacement
    assert saved(db, aid) == {"model": new, "reasoning_effort": effort}
    persona = (await client.get(f"/api/agents/{aid}/persona")).json()
    assert persona["model"] == new and persona["model_runtime"] == "codex"
    events = db.execute("SELECT detail FROM events WHERE entity_id=%s AND event_type='model_changed'", (aid,))
    assert len(events) == 1
    assert events[0]["detail"]["previous_model"] == old
    assert events[0]["detail"]["model"] == new
    assert events[0]["detail"]["reason"] == "model_retired"
    revisions = db.execute(
        "SELECT snapshot, source FROM agent_config_revisions WHERE agent_id=%s ORDER BY revision_no", (aid,))
    assert [r["snapshot"]["model"] for r in revisions] == [old, new]
    assert all(r["snapshot"]["provider"] == "codex" for r in revisions)  # history keeps Codex


async def test_busy_codex_agent_launches_on_the_replacement_and_moves_when_idle(client, container, make_agent, db):
    aid = await agent_on(make_agent, db, "gpt-5.6-sol", "ultra")
    run = db.execute(
        "INSERT INTO worker_runs(agent_id,wake_kind,status,lane) VALUES (%s,'ephemeral','running','work') RETURNING *",
        (aid,),
    )[0]
    human = (await make_agent("Operator", kind="human"))["agent_id"]
    sid = str(uuid.uuid4())
    conv = db.execute(
        "INSERT INTO conversations(container_id,agent_id,started_by,session_id,session_pinned_at) "
        "VALUES (%s,%s,%s,%s,now()) RETURNING id", (container["id"], aid, human, sid),
    )[0]["id"]
    await scan(client, container)
    assert saved(db, aid)["model"] == "gpt-5.6-sol"  # never changed under a running worker
    active = (await client.get(f"/api/containers/{container['id']}/active-conversations")).json()
    candidate = next(c for c in active["conversations"] if c["conversation_id"] == str(conv))
    assert candidate["model"] == "gpt-6.2-sol"
    assert candidate["model_runtime"] == "codex"
    assert candidate["reasoning_effort"] == "ultra"
    assert candidate["cold_required"] is True  # never resume a session pinned to the old model
    db.execute("UPDATE worker_runs SET status='exited',ended_at=now() WHERE run_id=%s", (run["run_id"],))
    await scan(client, container)
    assert saved(db, aid) == {"model": "gpt-6.2-sol", "reasoning_effort": "ultra"}
    assert db.execute("SELECT session_id FROM conversations WHERE id=%s", (conv,))[0]["session_id"] is None


async def test_claim_moves_a_codex_agent_and_returns_a_cold_codex_launch(client, make_agent, db):
    aid = await agent_on(make_agent, db, "gpt-6-astra", "max")
    response = await client.post(f"/api/agents/{aid}/wake-claim", json={"lease_ttl": 600, "kind": "ephemeral"})
    assert response.status_code == 200, response.text
    claim = response.json()
    assert claim["claimed"] is True
    assert claim["model"] == "gpt-6.3-astra"
    assert claim["model_runtime"] == "codex"
    assert claim["reasoning_effort"] == "max"
    assert claim["cold_required"] is True
    assert saved(db, aid)["model"] == "gpt-6.3-astra"


async def test_effort_on_a_not_yet_moved_codex_agent_is_checked_against_the_replacement(
    client, make_agent, db,
):
    """Before the idle scan moves it, an agent still saved on a removed Codex id launches on the
    replacement, so an effort change is checked against the replacement's efforts, not Claude's."""
    aid = await agent_on(make_agent, db, "gpt-6-astra", "high")
    response = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "ultra"})
    assert response.status_code == 200, response.text
    assert saved(db, aid) == {"model": "gpt-6-astra", "reasoning_effort": "ultra"}
    luna = await agent_on(make_agent, db, "gpt-5.4-mini", "low")
    response = await client.post(f"/api/agents/{luna}/reasoning-effort", json={"reasoning_effort": "ultra"})
    assert response.status_code == 400, response.text  # GPT-6 Luna goes up to max only
    assert "'max'" in response.json()["detail"]


async def test_restore_of_a_removed_codex_model_is_blocked(client, container, make_agent, db):
    aid = await agent_on(make_agent, db, "gpt-6-astra", "max")
    await scan(client, container)  # revision 1 = gpt-6-astra, revision 2 = gpt-6.3-astra
    human = (await make_agent("Owner", kind="human"))["agent_id"]
    preview = (await client.get(f"/api/agents/{aid}/config-revisions/1")).json()
    assert any(b["field"] == "model" for b in preview["restore_blocked"])
    response = await client.post(f"/api/agents/{aid}/config-revisions/1/restore", json={"actor_agent_id": human})
    assert response.status_code == 409, response.text
    assert saved(db, aid)["model"] == "gpt-6.3-astra"


async def test_current_codex_agents_are_left_alone(client, container, make_agent, db):
    agents = []
    for model in ("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna"):
        agents.append((await agent_on(make_agent, db, model, "high"), model))
    await scan(client, container)
    assert [(aid, saved(db, aid)["model"]) for aid, _ in agents] == agents

"""Claude Opus 5.6 and Sonnet 5.6 replace Opus 5.5 and Sonnet 5.5 in the offered catalog.

Task 1a67fbe4 (2026-12-21). Source: platform.claude.com/docs models overview and effort page
(ids `claude-opus-5-6` / `claude-sonnet-5-6`, all five effort levels on both), and a live
Claude CLI run on each id. Agents saved on a 5.5 id move to its 5.6 successor at the next idle
boundary through the audited retirement path (GH #432, Codex cleanup); runs, usage and config
history recorded on 5.5 are never rewritten.
"""

import uuid

import pytest

from orcha_cli import llm_catalog
from orcha_cli.llm_catalog import MODEL_REPLACEMENTS, RETIRED_MODEL_IDS
from portal_backend.model_policy import (
    AVAILABLE_MODELS,
    DEFAULT_MODEL,
    MODEL_IDS,
    MODELS_BY_ID,
    resolve_model,
    resolve_model_runtime,
    resolve_reasoning_effort,
)

SUCCESSORS = {"claude-opus-5-5": "claude-opus-5-6", "claude-sonnet-5-5": "claude-sonnet-5-6"}
ALL_EFFORTS = ["low", "medium", "high", "xhigh", "max"]


def saved(db, aid):
    return db.execute("SELECT model, reasoning_effort FROM agents WHERE id=%s", (aid,))[0]


async def agent_on(make_agent, db, model, effort):
    aid = (await make_agent(f"On-{model}-{effort}", "engineer"))["agent_id"]
    db.execute("UPDATE agents SET model=%s, reasoning_effort=%s WHERE id=%s", (model, effort, aid))
    return aid


async def scan(client, container):
    response = await client.get(f"/api/containers/{container['id']}/wake-scan")
    assert response.status_code == 200, response.text
    return response.json()


def test_policy_offers_56_with_every_effort_and_defaults_to_opus_56():
    assert DEFAULT_MODEL == "claude-opus-5-6"
    for new in SUCCESSORS.values():
        assert MODELS_BY_ID[new]["runtime"] == "claude"
        assert MODELS_BY_ID[new]["reasoning_efforts"] == ALL_EFFORTS
    assert MODELS_BY_ID["claude-opus-5-6"]["name"] == "Opus 5.6"
    assert MODELS_BY_ID["claude-sonnet-5-6"]["name"] == "Sonnet 5.6"
    claude = [m["id"] for m in AVAILABLE_MODELS if m["runtime"] == "claude"]
    assert claude[:3] == ["claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"]
    for old, new in SUCCESSORS.items():
        assert old not in MODEL_IDS
        assert old in RETIRED_MODEL_IDS
        assert MODEL_REPLACEMENTS[old] == new
        assert resolve_model(old) == new
        assert resolve_model_runtime(old) == "claude"
        # A not-yet-moved agent keeps its effort: every 5.5 level exists on the successor.
        for effort in ALL_EFFORTS:
            assert resolve_reasoning_effort(effort, old) == effort


def test_llm_helper_moves_to_56_and_keeps_the_forced_tool_rule_for_both_generations():
    assert llm_catalog.MODEL_OPUS == "claude-opus-5-6"
    assert llm_catalog.MODEL_SONNET == "claude-sonnet-5-6"
    for use_case in ("onboarding", "curation", "vision"):
        assert llm_catalog.resolve_spec(use_case).model == "claude-sonnet-5-6"
    anthropic = next(p for p in llm_catalog.provider_catalog() if p["id"] == "anthropic")
    offered = {m["id"]: m["name"] for m in anthropic["models"]}
    assert offered["claude-opus-5-6"] == "Opus 5.6"
    assert offered["claude-sonnet-5-6"] == "Sonnet 5.6"
    for old, new in SUCCESSORS.items():
        assert old not in offered
        assert not llm_catalog.is_catalog_choice("anthropic", old)
        assert llm_catalog.is_catalog_choice("anthropic", new)
        # Both generations reject a forced tool_choice; a saved 5.5 setting must still work.
        assert {old, new} <= llm_catalog.FORCED_TOOL_CHOICE_UNSUPPORTED


async def test_55_ids_are_not_offered_or_newly_assignable(client, container, make_agent):
    body = (await client.get("/api/models")).json()
    ids = {m["id"] for m in body["models"]}
    assert set(SUCCESSORS.values()) <= ids
    assert not set(SUCCESSORS) & ids
    assert body["default"] == "claude-opus-5-6"
    aid = (await make_agent("Picker", "engineer"))["agent_id"]
    for old in SUCCESSORS:
        response = await client.post(f"/api/agents/{aid}/model", json={"model": old})
        assert response.status_code == 400, response.text
        response = await client.post(f"/api/containers/{container['id']}/agents", json={
            "alias": f"New-{old}", "role": "engineer", "kind": "ai", "model": old,
        })
        assert response.status_code == 400, response.text
    for new in SUCCESSORS.values():
        response = await client.post(f"/api/agents/{aid}/model", json={"model": new})
        assert response.status_code == 200, response.text
    providers = (await client.get(f"/api/containers/{container['id']}/settings/providers")).json()
    offered = {m["id"] for p in providers["providers"] for m in p["models"]}
    assert not set(SUCCESSORS) & offered
    assert set(SUCCESSORS.values()) <= offered


async def test_new_agent_without_a_model_gets_opus_56(client, make_agent, db):
    aid = (await make_agent("Fresh", "engineer"))["agent_id"]
    assert saved(db, aid)["model"] == "claude-opus-5-6"
    persona = (await client.get(f"/api/agents/{aid}/persona")).json()
    assert persona["model"] == "claude-opus-5-6"


@pytest.mark.parametrize("old", sorted(SUCCESSORS))
@pytest.mark.parametrize("effort", ["low", "xhigh", "max", None])
async def test_idle_55_agent_moves_once_to_its_56_successor_and_history_stays(
    client, container, make_agent, db, old, effort,
):
    new = SUCCESSORS[old]
    aid = await agent_on(make_agent, db, old, effort)
    run_output = f'{{"model":"{old}","usage":{{"input_tokens":50}}}}'
    history = db.execute(
        "INSERT INTO worker_runs(agent_id,wake_kind,status,output,input_tokens,total_cost_usd) "
        "VALUES (%s,'ephemeral','exited',%s,50,0.1) RETURNING *", (aid, run_output),
    )[0]
    for _ in range(3):
        candidate = next(c for c in (await scan(client, container))["candidates"] if c["agent_id"] == aid)
        assert candidate["model"] == new
        assert candidate["model_runtime"] == "claude"
        assert candidate["reasoning_effort"] == effort
    assert saved(db, aid) == {"model": new, "reasoning_effort": effort}
    persona = (await client.get(f"/api/agents/{aid}/persona")).json()
    assert persona["model"] == new and persona["model_runtime"] == "claude"
    events = db.execute("SELECT detail FROM events WHERE entity_id=%s AND event_type='model_changed'", (aid,))
    assert len(events) == 1
    assert events[0]["detail"]["previous_model"] == old
    assert events[0]["detail"]["model"] == new
    assert events[0]["detail"]["reason"] == "model_retired"
    revisions = db.execute(
        "SELECT snapshot FROM agent_config_revisions WHERE agent_id=%s ORDER BY revision_no", (aid,))
    assert [r["snapshot"]["model"] for r in revisions] == [old, new]
    assert all(r["snapshot"]["provider"] == "claude" for r in revisions)
    # The run recorded on 5.5 (its usage and cost) is untouched.
    assert db.execute("SELECT * FROM worker_runs WHERE run_id=%s", (history["run_id"],))[0] == history


async def test_config_history_still_reads_the_55_revision(client, container, make_agent, db):
    aid = await agent_on(make_agent, db, "claude-opus-5-5", "high")
    await scan(client, container)
    response = await client.get(f"/api/agents/{aid}/config-revisions")
    assert response.status_code == 200, response.text
    revisions = sorted(response.json()["revisions"], key=lambda r: r["revision_no"])
    assert [r["revision_no"] for r in revisions] == [1, 2]
    changes = {c["field"]: c for c in revisions[1]["changes"]}
    assert (changes["model"]["before"], changes["model"]["after"]) == ("claude-opus-5-5", "claude-opus-5-6")
    assert "provider" not in changes  # still a Claude agent
    preview = (await client.get(f"/api/agents/{aid}/config-revisions/1")).json()
    assert preview["snapshot"]["model"] == "claude-opus-5-5"
    assert preview["snapshot"]["provider"] == "claude"
    assert any(b["field"] == "model" for b in preview["restore_blocked"])
    human = (await make_agent("Owner", kind="human"))["agent_id"]
    response = await client.post(f"/api/agents/{aid}/config-revisions/1/restore", json={"actor_agent_id": human})
    assert response.status_code == 409, response.text
    assert saved(db, aid)["model"] == "claude-opus-5-6"


async def test_busy_55_agent_waits_and_its_next_launch_is_cold_on_56(client, container, make_agent, db):
    aid = await agent_on(make_agent, db, "claude-opus-5-5", "max")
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
    assert saved(db, aid)["model"] == "claude-opus-5-5"  # never changed under a running worker
    active = (await client.get(f"/api/containers/{container['id']}/active-conversations")).json()
    candidate = next(c for c in active["conversations"] if c["conversation_id"] == str(conv))
    assert candidate["model"] == "claude-opus-5-6"
    assert candidate["reasoning_effort"] == "max"
    assert candidate["cold_required"] is True  # a 5.5 session pin is never resumed on 5.6
    db.execute("UPDATE worker_runs SET status='exited',ended_at=now() WHERE run_id=%s", (run["run_id"],))
    await scan(client, container)
    assert saved(db, aid) == {"model": "claude-opus-5-6", "reasoning_effort": "max"}
    assert db.execute("SELECT session_id FROM conversations WHERE id=%s", (conv,))[0]["session_id"] is None


async def test_claim_moves_a_sonnet_55_agent_and_returns_a_cold_56_launch(client, make_agent, db):
    aid = await agent_on(make_agent, db, "claude-sonnet-5-5", "xhigh")
    response = await client.post(f"/api/agents/{aid}/wake-claim", json={"lease_ttl": 600, "kind": "ephemeral"})
    assert response.status_code == 200, response.text
    claim = response.json()
    assert claim["claimed"] is True
    assert claim["model"] == "claude-sonnet-5-6"
    assert claim["model_runtime"] == "claude"
    assert claim["reasoning_effort"] == "xhigh"
    assert claim["cold_required"] is True
    assert saved(db, aid)["model"] == "claude-sonnet-5-6"


async def test_effort_change_on_a_not_yet_moved_55_agent_is_checked_against_56(client, make_agent, db):
    aid = await agent_on(make_agent, db, "claude-sonnet-5-5", "low")
    response = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "max"})
    assert response.status_code == 200, response.text
    assert saved(db, aid) == {"model": "claude-sonnet-5-5", "reasoning_effort": "max"}
    response = await client.post(f"/api/agents/{aid}/reasoning-effort", json={"reasoning_effort": "ultra"})
    assert response.status_code == 400, response.text  # ultra is a Codex level only


async def test_current_claude_agents_are_left_alone(client, container, make_agent, db):
    agents = []
    for model in ("claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6", "claude-opus-5"):
        agents.append((await agent_on(make_agent, db, model, "high"), model))
    await scan(client, container)
    assert [(aid, saved(db, aid)["model"]) for aid, _ in agents] == agents
    assert not db.execute(
        "SELECT 1 FROM events WHERE event_type='model_changed' AND entity_id IN (%s,%s,%s,%s)",
        tuple(aid for aid, _ in agents),
    )

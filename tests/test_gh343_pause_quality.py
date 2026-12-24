"""GH #343 with QA outside Autonomy: a paused task goes to QA after the resume, whatever would have
started the run, a paused QA task takes no Run again and no Continue, and a worker that restarts from
a retired model never keeps the agent's work slot for a paused task."""

from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

import main
from orcha_cli import notifier_checkpoint, notifier_workflow
from orcha_cli.llm_catalog import RETIRED_MODEL_IDS
from portal_backend import qa_handoff, sql
from portal_backend.database import db_cursor
from test_gh343_task_pause import pause, resume
from test_qa_handoff_triage import finding
from test_qa_run_tasks import (  # noqa: F401 (fixtures)
    done, finish, hand, inline, proved, qa_of, read, session, setting, task, team,
)
from test_qa_time_limits import timeout
from test_workflows import create, prepare_and_start, setup_workflow  # noqa: F401 (fixture)


async def paused(team, tid):
    r = await pause(team["client"], tid, team["human"])
    assert r.status_code == 200, r.text


async def resumed(team, tid):
    r = await resume(team["client"], tid, team["human"])
    assert r.status_code == 200 and r.json()["changed"], r.text


async def settings(team, **body):
    r = await team["client"].put(f"/api/containers/{team['cid']}/qa/settings", json={"actor_agent_id": team["human"], **body})
    assert r.status_code == 200, r.text


def says_paused(r, words="Resume the task first."):
    assert r.status_code == 409, r.text
    assert r.json()["detail"]["code"] == "task_paused" and words in r.json()["detail"]["message"]


def runs(db, tid):
    return db.execute("SELECT origin, kind FROM qa_requests WHERE source_task_id=%s ORDER BY created_at", (tid,))


async def test_the_trigger_waits_for_the_resume_and_starts_once(team, db):
    await settings(team, trigger="always")
    tid = await task(team)
    await paused(team, tid)
    await done(team, tid, team["dev"])
    assert runs(db, tid) == []
    await resumed(team, tid)
    assert [r["origin"] for r in runs(db, tid)] == ["trigger"]
    await paused(team, tid)
    await resumed(team, tid)
    assert len(runs(db, tid)) == 1  # what waited is used up


async def test_ui_changes_wait_too(team, db, monkeypatch):
    monkeypatch.setattr(qa_handoff, "ui_touched", lambda cur, tid: True)
    await settings(team, trigger="ui_changes")
    tid = await task(team)
    await paused(team, tid)
    await done(team, tid, team["dev"])
    assert runs(db, tid) == []
    await resumed(team, tid)
    assert [r["origin"] for r in runs(db, tid)] == ["trigger"]


async def test_work_that_a_person_sent_back_while_paused_starts_nothing(team, db):
    await settings(team, trigger="always")
    tid = await task(team)
    await paused(team, tid)
    await done(team, tid, team["dev"])
    r = await team["client"].post(f"/api/tasks/{tid}/verify", json={"actor_agent_id": team["human"], "approve": False, "feedback": "Redo"})
    assert r.status_code == 200, r.text
    await resumed(team, tid)
    assert runs(db, tid) == []
    await done(team, tid, team["dev"])
    assert len(runs(db, tid)) == 1


def test_a_workflow_resume_starts_the_qa_that_waited_after_its_commit(setup_workflow, monkeypatch):
    cid, actor, worker, other_human, hooks, execute = setup_workflow
    w = prepare_and_start(setup_workflow, create(setup_workflow, mode="parallel", count=2))
    seen = []

    def started(tid, finished=False):
        with db_cursor(readonly=True) as (_, cur):
            cur.execute("SELECT paused_at FROM tasks WHERE id=%s", (tid,))
            seen.append((tid, cur.fetchone()["paused_at"]))

    monkeypatch.setattr(qa_handoff, "after_resume", started)
    execute("pause", {}, w["id"])
    assert seen == []
    execute("resume", {}, w["id"])
    assert sorted(seen) == sorted((t["id"], None) for t in w["tasks"])


async def test_a_paused_task_cannot_be_sent_to_qa(team, db):
    tid = await task(team)
    await done(team, tid, team["dev"])
    await paused(team, tid)
    says_paused(await team["client"].post(f"/api/tasks/{tid}/qa/requests", json={"actor_agent_id": team["human"], "platform": "web"}))
    assert runs(db, tid) == []
    await resumed(team, tid)
    await hand(team, tid)


async def test_automatic_triage_waits_for_the_resume(team, db):
    await settings(team, auto_triage="critical")
    tid = await task(team)
    out = await hand(team, tid)
    s = await session(team, request_id=out["request"]["id"])
    await finding(team, s["id"])
    await paused(team, tid)
    await finish(team, s)
    assert [r["kind"] for r in runs(db, tid)] == ["explore"]
    await resumed(team, tid)
    assert [r["kind"] for r in runs(db, tid)] == ["explore", "triage"]


async def test_the_final_decision_waits_for_the_resume(team):
    await setting(team)
    source, _, s = await proved(team)
    before = (await qa_of(team, source))["final_decision"]
    await paused(team, source)
    await finish(team, s)
    assert (await read(team, source))["status"] == "needs_verification"
    assert (await qa_of(team, source))["final_decision"] == before
    await resumed(team, source)
    assert (await read(team, source))["status"] == "completed"


@pytest.mark.parametrize("path, body", [("again", {}), ("continue", {"minutes": 45})])
async def test_a_paused_qa_task_does_not_go_on(team, db, path, body):
    out, s = await timeout(team)
    await paused(team, out["qa_task_id"])
    url = f"/api/qa/sessions/{s['id']}/{path}"
    count = db.execute("SELECT count(*) AS n FROM qa_sessions")[0]["n"]
    if path == "again":  # a run that stopped goes on with its open task
        db.execute("UPDATE qa_sessions SET status='abandoned' WHERE id=%s", (s["id"],))
    says_paused(await team["client"].post(url, json={"actor_agent_id": team["human"], **body}))
    assert db.execute("SELECT count(*) AS n FROM qa_sessions")[0]["n"] == count
    await resumed(team, out["qa_task_id"])
    r = await team["client"].post(url, json={"actor_agent_id": team["human"], **body})
    assert r.status_code == 201, r.text


async def test_a_worker_starts_no_session_on_a_paused_qa_task(team):
    out = await hand(team, await task(team))
    await paused(team, out["qa_task_id"])
    says_paused(await team["client"].post(f"/api/containers/{team['cid']}/qa/sessions", json={
        "actor_agent_id": team["qa"], "kind": "explore", "platform": "web", "request_id": out["request"]["id"]}))
    await resumed(team, out["qa_task_id"])
    await session(team, request_id=out["request"]["id"])


async def test_a_paused_qa_task_takes_no_replacement_request(team, db):
    out, _ = await timeout(team)
    await paused(team, out["qa_task_id"])
    other = await task(team, "Other")
    says_paused(await team["client"].post(f"/api/tasks/{other}/qa/requests", json={
        "actor_agent_id": team["human"], "platform": "web", "qa_task_id": out["qa_task_id"]}))
    assert runs(db, other) == []


async def test_a_retired_model_restart_leaves_the_slot_free_while_paused(client, make_agent, make_task, db, monkeypatch):
    """The restart claims the work slot again for the new model. With no worker behind it that claim
    would block the agent until it runs out, so the pause is checked first."""
    aid = (await make_agent("Builder"))["agent_id"]
    tid = (await make_task("Paused work", "Done", assignee_alias="Builder"))["id"]
    db.execute("INSERT INTO agent_wake_state (agent_id, wake_lease_until) VALUES (%s,%s)", (aid, sql.from_now(600)))
    run = await client.post(f"/api/agents/{aid}/runs", json={"wake_kind": "ephemeral", "lane": "work", "pid": 123456789, "task_id": tid})
    assert run.status_code == 201, run.text
    rid = run.json()["run_id"]
    db.execute("UPDATE tasks SET paused_at=now() WHERE id=%s", (tid,))
    api, seen = TestClient(main.app), []

    def post(url, body, *args, **kwargs):
        seen.append(url.rsplit("/", 1)[1])
        r = api.post(url.replace("http://x", ""), json=body)
        assert r.status_code < 300, (url, r.text)
        return r.json()

    def get(url, **kwargs):
        r = api.get(url.replace("http://x", ""))
        return r.json() if r.status_code < 300 else None

    def never(*args, **kwargs):
        raise AssertionError("a paused task got a new worker")

    monkeypatch.setattr(notifier_workflow, "runner_post", post)
    worker = {"proc": SimpleNamespace(pid=123456789, returncode=0, poll=lambda: 0), "run_id": rid, "agent_id": aid, "cap": 1200,
              "task_worktree": False, "lane": "work", "run_token": "old",
              "respawn_ctx": {"model": sorted(RETIRED_MODEL_IDS)[0], "model_runtime": "claude", "task_id": tid}}
    services = SimpleNamespace(
        HARD_CAP_MIN_SECS=1200, HARD_CAP_RESPAWN_MAX=3, _post_json=post, _get_json=get, _kill_worker=lambda *a, **k: None,
        _capture_diff=lambda *a, **k: "", _reap_sandbox_artifacts=lambda *a: None,
        _finish_run=lambda base, run_id, status, exit_code, *a: bool(post(f"{base}/api/runs/{run_id}/finish", {"status": status, "exit_code": exit_code})),
        _revoke_or_defer=lambda base, token: seen.append(f"revoked {token}"),
        _mint_embodiment_token=never, _build_persona=never, spawn_headless=never)
    notifier_checkpoint.checkpoint_and_respawn("http://x", aid, worker, {aid: worker}, True, services)
    assert worker["respawns"] == services.HARD_CAP_RESPAWN_MAX and "revoked old" in seen and "wake-claim" not in seen
    # The reaper releases the slot of the worker that exited; the agent is free for other work at once.
    post(f"http://x/api/agents/{aid}/wake-ack", {"kind": "worker_exited", "release_lease": True, "lane": "work", "run_id": rid})
    assert (await client.post(f"/api/agents/{aid}/wake-claim", json={})).json()["claimed"]

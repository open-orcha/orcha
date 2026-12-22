"""Project settings Autonomy and Send to QA (migration 106): the pair rule, the one rule in every
task creation path, and the way a hands-free task goes from the ask to completion with no person."""

import datetime as dt
import re
import uuid
from pathlib import Path

import pytest

from portal_backend import hands_free, project_defaults, qa_handoff, qa_setup_routes, qa_store, sql

BACKEND = Path(__file__).resolve().parents[1] / "orcha-cli/orcha_cli/templates/portal/portal_backend"


@pytest.fixture(autouse=True)
def inline(monkeypatch):
    monkeypatch.setattr(qa_handoff, "BACKGROUND", False)


@pytest.fixture
async def team(client, container, make_agent, work_headers):
    human = (await make_agent("Hussein", kind="human"))["agent_id"]
    dev = (await make_agent("Dev"))["agent_id"]
    other = (await make_agent("Other"))["agent_id"]
    qa = (await make_agent("QAEngineer", "QA engineer"))["agent_id"]
    return {"cid": container["id"], "human": human, "dev": dev, "other": other, "qa": qa, "client": client, "lane": work_headers}


async def put(team, status=200, headers=None, **body):
    r = await team["client"].put(f"/api/containers/{team['cid']}/task-defaults",
                                 json={"actor_agent_id": team["human"], **body}, headers=headers or {})
    assert r.status_code == status, r.text
    return r.json()


async def both_on(team, **more):
    return await put(team, autonomy="on", send_to_qa="on", **more)


async def make(team, status=201, headers=None, **body):
    if headers is None and body.get("created_by_agent_id") in (team["dev"], team["other"], team["qa"]):
        headers = await team["lane"](body["created_by_agent_id"])
    r = await team["client"].post(f"/api/containers/{team['cid']}/tasks", headers=headers or {}, json={
        "title": "Add export", "description": "People want a CSV", "definition_of_done": "- export.py writes a CSV\n- The header is right",
        "created_by_agent_id": team["human"], "assignee_alias": "Dev", **body})
    assert r.status_code == status, r.text
    return r.json() if status != 201 else r.json()["task_id"]


async def done(team, tid, agent=None, status=200, result="Done, see export.py", minutes=True):
    agent = agent or team["dev"]
    r = await team["client"].post(f"/api/tasks/{tid}/done", json={"agent_id": agent, "result": result, **({"qa_minutes": 12, "qa_minutes_why": "4 lines, 3 min each"} if minutes else {})}, headers=await team["lane"](agent))
    assert r.status_code == status, r.text
    return r.json()


async def act(team, method, path, agent, status=200, **body):
    r = await team["client"].request(method, path, json={"agent_id": agent, **body}, headers=await team["lane"](agent))
    assert r.status_code == status, r.text
    return r.json()


def row(db, tid):
    return db.execute("SELECT * FROM tasks WHERE id=%s", (tid,))[0]


def newest(db, tid):
    rows = db.execute("SELECT * FROM qa_requests WHERE source_task_id=%s ORDER BY created_at DESC", (tid,))
    return rows[0] if rows else None


async def judge(team, db, tid, verdicts=None, finish=True):
    """The QA agent records one output verdict per line, then finishes its task."""
    req = newest(db, tid)
    lines = qa_handoff.qs._json(req["acceptance"], [])
    for i in range(len(lines)):
        v = (verdicts or {}).get(i, "pass")
        if v:
            await act(team, "POST", f"/api/qa/requests/{req['id']}/lines", team["qa"], 201, line=i, verdict=v, command="python export.py", output="id,name")
    if finish:
        await done(team, str(req["qa_task_id"]), team["qa"], result="Checked")
    return req


async def run_on(team, db, agent, tid=None):
    """The headers of a real worker run of `agent`, started for `tid` or for no task."""
    head = await team["lane"](agent)
    rid = str(uuid.uuid4())
    db.execute("INSERT INTO worker_runs (run_id, agent_id, task_id, status, started_at) VALUES (%s,%s,%s,'running',%s)", (rid, agent, tid, qa_handoff.qs.now()))
    db.execute("UPDATE embodiment_tokens SET run_id=%s WHERE run_token=%s", (rid, head["X-Orcha-Run-Token"]))
    return head


async def ask(team, status=201, headers=None, target="Other", **body):
    """A task request from Dev to another agent."""
    r = await team["client"].post(f"/api/containers/{team['cid']}/requests", headers=headers or {}, json={
        "type": "task", "requester_agent_id": team["dev"], "target_alias": target, "payload": "x",
        "task": {"title": "T", "definition_of_done": "D"}, **body})
    assert r.status_code == status, r.text
    return r.json() if status != 201 else r.json()["request_id"]


async def accept(team, rid, agent=None, status=200):
    agent = agent or team["other"]
    r = await team["client"].post(f"/api/requests/{rid}/accept-task", json={"responder_agent_id": agent}, headers=await team["lane"](agent))
    assert r.status_code == status, r.text
    return r.json().get("spawned_task_id") or r.json()


def code(out):
    return out["detail"]["code"]


def messages(db, tid):
    return [m["body"] for m in db.execute("SELECT body FROM task_messages WHERE task_id=%s ORDER BY created_at", (tid,))]


# ---------------------------------------------------------------- the settings

async def test_both_start_off_also_where_the_retired_level_is_full(team, db):
    db.execute("UPDATE containers SET autonomy_level='full' WHERE id=%s", (team["cid"],))
    out = (await team["client"].get(f"/api/containers/{team['cid']}/task-defaults")).json()
    assert (out["autonomy"], out["send_to_qa"], out["max_failed_qa_rounds"], out["revision"]) == ("off", "off", 3, 0)
    task = row(db, await make(team))
    assert (task["autonomy"], task["autonomy_source"], task["qa_on_done"]) == ("off", None, None)


async def test_the_pair_rule_holds_on_the_server_and_in_the_database(team, db):
    assert (await put(team, 422, autonomy="on"))["detail"]["code"] == "autonomy_needs_qa"
    assert (await put(team, 422, autonomy="on", send_to_qa="off"))["detail"]["code"] == "autonomy_needs_qa"
    assert (await put(team, send_to_qa="on"))["autonomy"] == "off"
    assert (await put(team, autonomy="on"))["autonomy"] == "on"
    assert (await put(team, 422, send_to_qa="off"))["detail"]["code"] == "autonomy_needs_qa"
    with pytest.raises(Exception):
        db.execute("UPDATE container_task_defaults SET send_to_qa='off' WHERE container_id=%s", (team["cid"],))
    for bad in (0, 11):
        await put(team, 422, max_failed_qa_rounds=bad)


async def test_only_an_owner_or_a_person_with_the_grant_changes_them(team, db, make_agent):
    await put(team, 403, actor_agent_id=team["dev"], send_to_qa="on")
    await put(team, 403, headers=await team["lane"](team["dev"]), send_to_qa="on")  # an agent's run using a person's id
    member = (await make_agent("Mia", kind="human"))["agent_id"]
    await put(team, 403, actor_agent_id=member, send_to_qa="on")
    db.execute("UPDATE agents SET grants=%s WHERE id=%s", ('["manage_autonomy"]', member))
    await put(team, actor_agent_id=member, send_to_qa="on")
    log = db.execute("SELECT detail FROM events WHERE event_type='task_defaults_changed'")
    assert len(log) == 1 and qa_handoff.qs._json(log[0]["detail"], {})["to"]["send_to_qa"] == "on"


async def test_send_to_qa_needs_a_qa_agent(client, container, make_agent, work_headers, db):
    human = (await make_agent("Hussein", kind="human"))["agent_id"]
    dev = (await make_agent("Dev"))["agent_id"]
    t = {"cid": container["id"], "human": human, "dev": dev, "client": client, "lane": work_headers}
    assert (await put(t, 409, send_to_qa="on"))["detail"]["code"] == "qa_agent_required"
    assert (await put(t, send_to_qa="on", create_qa_agent=True))["qa_agent_alias"] == "QA"
    assert (await put(t, qa_agent_id=dev))["qa_agent_alias"] == "Dev"


# ---------------------------------------------------------------- every creation path

def test_every_insert_into_tasks_is_followed_by_the_one_rule():
    """The root task of a new or reset project is the only exception."""
    found = 0
    for path in sorted(BACKEND.rglob("*.py")):
        text = path.read_text()
        for m in re.finditer(r'"INSERT INTO tasks\b', text):
            after = text[m.end():m.end() + 1900]
            found += 1
            assert "project_defaults.apply(" in after or "is_root" in after[:200], f"{path.name}: a task is created without project_defaults.apply"
    assert found == 8


def took(db, tid, autonomy="on"):
    t = row(db, tid)
    own = qa_handoff.qs._json(t["qa_on_done"], None)
    return (t["autonomy"], t["autonomy_source"], bool(own and own["enabled"])) == (autonomy, "project", True)


@pytest.mark.parametrize("autonomy", ["on", "off"])
async def test_every_path_gives_the_projects_values(team, db, autonomy, make_agent):
    c, cid = team["client"], team["cid"]
    await put(team, autonomy=autonomy, send_to_qa="on")
    first = await make(team)
    head = await run_on(team, db, team["dev"], first)
    made = {"person": first, "agent for itself": await make(team, headers=head, created_by_agent_id=team["dev"]),
            "agent for another": await make(team, headers=head, created_by_agent_id=team["dev"], assignee_alias="Other"),
            "unassigned": await make(team, assignee_alias=None), "accepted request": await accept(team, await ask(team, headers=head))}
    r = await c.post(f"/api/containers/{cid}/requests", json={"type": "info", "requester_agent_id": team["dev"], "target_alias": "Other", "payload": "x"})
    rid = r.json()["request_id"]
    r = await c.post(f"/api/requests/{rid}/respond", json={"responder_agent_id": team["other"], "response": "no"})
    assert r.status_code == 200, r.text
    r = await c.post(f"/api/requests/{rid}/convert-to-task", json={"requester_agent_id": team["dev"], "title": "C", "definition_of_done": "D"}, headers=head)
    assert r.status_code in (200, 201), r.text
    made["converted request"] = r.json().get("task_id") or r.json()["spawned_task_id"]
    r = await c.post(f"/api/containers/{cid}/agents", json={"alias": "New", "role": "dev", "kind": "ai", "prompt": "p",
                     "created_by_agent_id": team["human"], "initial_task": {"title": "I", "definition_of_done": "D"}})
    made["first task of a new agent"] = r.json()["initial_task"]["task_id"]
    from portal_backend.database import db_cursor
    from portal_backend.task_start_core import _finish_task_insert
    with db_cursor() as (conn, cur):
        made["github or slack"] = _finish_task_insert(cur, cid, title="G", description="d", definition_of_done="D", created_by_agent_id=None,
                                                      assignee_agent_id=None, source="github", audit_extra={})["task_id"]
        conn.commit()
    for path, tid in made.items():
        assert took(db, tid, autonomy), path
        assert autonomy == "off" or db.execute("SELECT 1 FROM task_intents WHERE task_id=%s", (tid,)), path


async def test_existing_tasks_and_the_root_keep_their_values(team, db):
    old = await make(team)
    await both_on(team)
    assert row(db, old)["autonomy"] == "off" and row(db, old)["autonomy_source"] is None
    root = db.execute("SELECT * FROM tasks WHERE container_id=%s AND is_root", (team["cid"],))[0]
    assert root["autonomy"] == "off" and root["autonomy_source"] is None


# ---------------------------------------------------------------- the way through

async def test_from_the_ask_to_completion_without_a_person(team, db):
    await both_on(team)
    tid = await make(team)
    r = await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["dev"], "body": "Plan: write export.py"})
    assert r.json()["plan_auto_approved"] is True
    out = await done(team, tid)
    assert out["waits_for"] == "qa" and row(db, tid)["status"] == "needs_verification"
    containers = (await team["client"].get("/api/containers")).json()
    mine = next(c for c in (containers if isinstance(containers, list) else containers["containers"]) if str(c["id"]) == team["cid"])
    assert mine["needs_you"] == 0
    req = newest(db, tid)
    qa_task = row(db, str(req["qa_task_id"]))
    assert qa_task["autonomy"] == "on" and qa_task["qa_on_done"] is None
    assert "People want a CSV" in qa_task["description"] and f"/api/qa/requests/{req['id']}/lines" in qa_task["description"]
    assert qa_handoff.qs._json(req["acceptance"], [])[-1] == hands_free.WORDS_LINE
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed" and row(db, str(req["qa_task_id"]))["status"] == "completed"
    approvals = db.execute("SELECT phase, actor_kind, permission_source FROM task_approval_records WHERE task_id=%s ORDER BY approved_at", (tid,))
    assert [(a["phase"], a["actor_kind"], a["permission_source"]) for a in approvals] == [
        ("plan", "ai", "task_autonomy"), ("completion", "ai", "project_autonomy_after_qa")]
    assert not db.execute("SELECT 1 FROM qa_requests WHERE source_task_id=%s", (str(req["qa_task_id"]),))


async def test_a_failure_goes_back_and_is_tested_again(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await judge(team, db, tid, {1: "fail"})
    assert row(db, tid)["status"] == "in_progress" and "This task is back with you" in messages(db, tid)[-1]
    assert db.execute("SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='task_message'", (team["dev"],))
    await done(team, tid, result="Fixed the header")
    assert newest(db, tid)["round"] == 2
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_it_stops_after_the_set_number_of_failures_with_one_notice(team, db):
    await both_on(team, max_failed_qa_rounds=2)
    tid = await make(team)
    for _ in range(2):
        await done(team, tid)
        await judge(team, db, tid, {0: "fail"})
    assert row(db, tid)["status"] == "needs_verification" and hands_free.hold_of(row(db, tid))["state"] == "stopped"
    assert sum(m.startswith("[Needs a person]") for m in messages(db, tid)) == 1
    told = db.execute("SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='qa_result'", (team["human"],))
    assert len(told) == 1
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use a semicolon"})
    assert row(db, tid)["status"] == "in_progress" and hands_free.hold_of(row(db, tid))["failed"] == 0
    intent = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"][-1]
    assert intent["body"] == "Use a semicolon"
    await act(team, "POST", f"/api/tasks/{tid}/intents/{intent['id']}/handled", team["dev"], note="Semicolon now")
    await done(team, tid)
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


@pytest.mark.parametrize("verdict", ["blocked", None])
async def test_a_run_that_cannot_say_is_tried_once_more_then_stops(team, db, verdict):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    first = await judge(team, db, tid, {0: verdict})
    assert newest(db, tid)["id"] != first["id"] and row(db, tid)["status"] == "needs_verification"
    await judge(team, db, tid, {0: verdict})
    assert hands_free.hold_of(row(db, tid))["state"] == "stopped" and row(db, tid)["status"] == "needs_verification"
    assert sum(m.startswith("[Needs a person]") for m in messages(db, tid)) == 1


async def test_an_author_never_tests_the_work(team, db):
    await both_on(team)
    tid = await make(team, assignee_alias="QAEngineer")
    await done(team, tid, team["qa"])
    assert newest(db, tid) is None and hands_free.hold_of(row(db, tid))["state"] == "stopped"


async def test_the_agent_estimates_the_time_and_qa_gets_it_up_to_four_times(team, db):
    await both_on(team)
    tid = await make(team)
    assert (await done(team, tid, status=409, minutes=False))["detail"]["code"] == "qa_estimate_required"
    await done(team, tid)
    req = newest(db, tid)
    qa_task = str(req["qa_task_id"])
    assert req["minutes"] == 12 and "Time limit: 12 minutes" in row(db, qa_task)["description"]
    db.execute("INSERT INTO worker_runs (run_id, agent_id, task_id, status, started_at) VALUES (%s,%s,%s,'running',%s)",
               ("00000000-0000-4000-8000-0000000000aa", team["qa"], qa_task, qa_handoff.qs.now()))
    for minutes, used in ((11, 0), (13, 1), (25, 2), (37, 3), (47, 3)):
        db.execute("UPDATE worker_runs SET started_at=%s WHERE task_id=%s", (qa_handoff.qs.now() - dt.timedelta(minutes=minutes), qa_task))
        hands_free.end_overdue(team["cid"])
        assert hands_free.time_plan(newest(db, tid))["extensions"] == used and newest(db, tid)["status"] == "requested"
    db.execute("UPDATE worker_runs SET started_at=%s WHERE task_id=%s", (qa_handoff.qs.now() - dt.timedelta(minutes=49), qa_task))
    hands_free.end_overdue(team["cid"])
    assert newest(db, tid)["status"] == "blocked"
    assert row(db, tid)["status"] == "needs_verification" and hands_free.hold_of(row(db, tid))["state"] == "stopped"
    assert "3 extensions" in messages(db, tid)[-1] or "3 extensions" in messages(db, tid)[-2]


async def test_a_session_out_of_time_gets_the_same_time_again(team, db):
    c = team["client"]
    await both_on(team)
    tid = await make(team)
    await c.put(f"/api/tasks/{tid}/qa/on-done", json={"actor_agent_id": team["human"], "enabled": True, "platform": "web"})
    await done(team, tid)
    req = newest(db, tid)
    lines = len(qa_handoff.qs._json(req["acceptance"], []))

    async def run(judge_all=False):
        s = await c.post(f"/api/containers/{team['cid']}/qa/sessions", json={"actor_agent_id": team["qa"], "kind": req["kind"], "platform": "web", "request_id": str(req["id"])})
        assert s.status_code == 201 and s.json()["budget_minutes"] == 12, s.text
        for i in range(lines if judge_all else 1):
            r = await c.post(f"/api/qa/sessions/{s.json()['id']}/verdicts", json={"actor_agent_id": team["qa"], "acceptance_line": i, "verdict": "pass"})
            assert r.status_code == 201, r.text
        over = {} if judge_all else {"result": {"budget": {"minutes": 12, "used_s": 720}}}
        r = await c.patch(f"/api/qa/sessions/{s.json()['id']}", json={"actor_agent_id": team["qa"], "status": "done", **over})
        assert r.status_code == 200, r.text

    for n in (1, 2, 3):
        await run()
        now = newest(db, tid)
        assert now["status"] == "running" and hands_free.time_plan(now)["extensions"] == n
    refused = await done(team, str(req["qa_task_id"]), team["qa"], status=409)
    assert refused["detail"]["code"] == "qa_time_extended"
    await run(judge_all=True)
    assert row(db, tid)["status"] == "completed"


async def test_a_cancelled_qa_run_stops_the_task(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    r = await team["client"].post(f"/api/qa/requests/{newest(db, tid)['id']}/cancel", json={"actor_agent_id": team["human"]})
    assert r.status_code == 200, r.text
    assert row(db, tid)["status"] == "needs_verification" and hands_free.hold_of(row(db, tid))["state"] == "stopped"


async def test_a_lost_hand_off_is_picked_up_again(team, db, monkeypatch):
    await both_on(team)
    tid = await make(team)
    monkeypatch.setattr(hands_free, "_send", lambda *a: None)
    await done(team, tid)
    monkeypatch.undo()
    assert newest(db, tid) is None
    assert hands_free.recover(team["cid"]) == 0  # it may still be in between
    assert hands_free.recover(team["cid"], older_than_seconds=0) == 1
    assert newest(db, tid) is not None


# ---------------------------------------------------------------- a person steers

async def test_a_persons_message_blocks_the_finish_until_it_is_handled(team, db):
    await both_on(team)
    tid = await make(team)
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Also export JSON"})
    refused = await done(team, tid, status=409)
    assert refused["detail"]["code"] == "person_message_open"
    iid = refused["detail"]["messages"][0]["id"]
    out = await act(team, "PUT", f"/api/tasks/{tid}/definition-of-done", team["dev"], intent_id=iid, reason="Hussein also wants JSON",
                    definition_of_done="- export.py writes a CSV\n- The header is right\n- export.py writes JSON")
    assert out["changed"] and "writes JSON" in row(db, tid)["definition_of_done"]
    said = messages(db, tid)[-1]
    assert all(x in said for x in ("Also export JSON", "Old:", "New:", "Hussein also wants JSON"))
    await done(team, tid)
    assert len(qa_handoff.qs._json(newest(db, tid)["acceptance"], [])) == 4


async def test_a_dod_change_needs_a_persons_message_and_the_assigned_agent(team, db):
    await both_on(team)
    tid, second = await make(team), await make(team)
    foreign = (await team["client"].get(f"/api/tasks/{second}/hands-free")).json()["intents"][0]["id"]
    body = {"definition_of_done": "Less", "reason": "easier"}
    await act(team, "PUT", f"/api/tasks/{tid}/definition-of-done", team["dev"], 404, intent_id=foreign, **body)
    mine = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"][0]["id"]
    await act(team, "PUT", f"/api/tasks/{tid}/definition-of-done", team["other"], 403, intent_id=mine, **body)


async def test_a_message_during_qa_keeps_the_task_open(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use UTF-8"})
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "in_progress" and hands_free.hold_of(row(db, tid))["failed"] == 0


async def test_the_agent_can_take_the_work_back_from_qa(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    first = newest(db, tid)
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use UTF-8"})
    iid = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"][-1]["id"]
    out = await act(team, "POST", f"/api/tasks/{tid}/intents/{iid}/handled", team["dev"], note="Encoding changes", reopen=True)
    assert out["reopened"] and row(db, tid)["status"] == "in_progress"
    assert db.execute("SELECT status FROM qa_requests WHERE id=%s", (first["id"],))[0]["status"] == "cancelled"
    await done(team, tid)
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_actions_need_a_persons_words(team, db):
    await both_on(team)
    tid = await make(team)
    first = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"][0]["id"]
    path = f"/api/tasks/{tid}/action-permissions"
    await act(team, "POST", path, team["dev"], 422, action="merge", detail="PR 5")
    await act(team, "POST", path, team["dev"], 409, action="merge", detail="PR 5", request_id="00000000-0000-4000-8000-000000000000")
    await act(team, "POST", path, team["dev"], 201, action="merge", detail="PR 5", intent_id=first)
    assert "Allowed by Hussein" in messages(db, tid)[-1]


async def test_an_agent_names_its_run_when_it_creates_a_task(team, db):
    await make(team, headers={}, created_by_agent_id=team["dev"])  # off: as before
    await both_on(team)
    refused = await make(team, 403, headers={}, created_by_agent_id=team["dev"])
    assert refused["detail"]["code"] == "run_token_required"


# ---------------------------------------------------------------- one task

def qa_on(db, tid):
    own = qa_store._json(row(db, tid)["qa_on_done"], None)
    return bool(own and own["enabled"])


async def switch(team, tid, to="on", status=200):
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={"actor_agent_id": team["human"], "autonomy": to})
    assert r.status_code == status, r.text
    return r.json()


async def test_one_task_can_drop_autonomy_or_both_but_not_qa_alone(team, db):
    await both_on(team)
    tid = await make(team)
    c = team["client"]
    r = await c.put(f"/api/tasks/{tid}/qa/on-done", json={"actor_agent_id": team["human"], "enabled": False})
    assert r.status_code == 422 and r.json()["detail"]["code"] == "autonomy_needs_qa"
    assert (await c.put(f"/api/tasks/{tid}/autonomy", json={"actor_agent_id": team["human"], "autonomy": "off"})).status_code == 200
    assert (await c.put(f"/api/tasks/{tid}/qa/on-done", json={"actor_agent_id": team["human"], "enabled": False})).status_code == 200
    out = await switch(team, tid)
    assert out["send_to_qa"] is True and qa_on(db, tid)  # Autonomy ON always brings Send to QA back
    await switch(team, tid, "off")
    assert not qa_on(db, tid)
    assert (await done(team, tid))["status"] == "needs_verification" and newest(db, tid) is None


async def test_turning_autonomy_off_can_include_open_tasks(team, db):
    await both_on(team)
    a, b = await make(team), await make(team)
    await done(team, b)
    out = await put(team, autonomy="off")
    assert out["open_autonomous_tasks"] >= 2 and row(db, a)["autonomy"] == "on"
    out = await put(team, autonomy="off", also_open_tasks=True)
    assert {a, b} <= set(out["tasks_turned_off"]) and row(db, a)["autonomy"] == "off"
    assert row(db, b)["status"] == "needs_verification" and not hands_free.hold_of(row(db, b))


async def test_quality_on_and_autonomy_off_still_ends_with_a_person(team, db):
    await put(team, send_to_qa="on")
    tid = await make(team)
    assert (await done(team, tid))["status"] == "needs_verification"
    assert newest(db, tid) is not None and row(db, tid)["qa_hold"] is None


# ---------------------------------------------------------------- helpers

async def helper(team, parent, agent, status=201, **body):
    return await make(team, status, created_by_agent_id=agent, helper_for_task_id=parent, title="Helper", **body)


async def test_the_parent_waits_for_its_helpers_and_hears_when_they_end(team, db):
    await both_on(team)
    tid = await make(team)
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    assert (row(db, h)["helper_level"], str(row(db, h)["helper_parent_task_id"])) == (1, tid)
    words = (await team["client"].get(f"/api/tasks/{h}/hands-free")).json()["intents"]
    assert words and words[0]["inherited"] and "People want a CSV" in words[0]["body"]
    assert (await done(team, tid, status=409))["detail"]["code"] == "helpers_open"
    await done(team, h, team["other"])
    await judge(team, db, h)
    assert row(db, h)["status"] == "completed" and "[Helper finished]" in messages(db, tid)[-1]
    assert (await done(team, tid))["waits_for"] == "qa"


async def test_helpers_stop_at_level_two(team, db):
    await both_on(team)
    tid = await make(team)
    one = await helper(team, tid, team["dev"], assignee_alias="Other")
    two = await helper(team, one, team["other"], assignee_alias="Dev")
    assert row(db, two)["helper_level"] == 2
    assert (await helper(team, two, team["dev"], 409))["detail"]["code"] == "helper_level_limit"


async def test_ten_helpers_ever_counting_the_cancelled_ones(team, db):
    await both_on(team)
    tid = await make(team)
    made = [await helper(team, tid, team["dev"], assignee_alias="Other") for _ in range(10)]
    r = await team["client"].post(f"/api/tasks/{made[0]}/cancel", json={"actor_agent_id": team["human"], "reason": "x"})
    assert r.status_code == 200, r.text
    assert "[Helper stopped]" in messages(db, tid)[-1]
    assert (await helper(team, tid, team["dev"], 409))["detail"]["code"] == "helper_limit"


async def test_a_circular_wait_is_refused(team, db):
    await both_on(team)
    tid = await make(team)
    waits = await make(team, depends_on=[tid], assignee_alias=None)
    assert (await helper(team, tid, team["dev"], 409, depends_on=[waits]))["detail"]["code"] == "circular_wait"
    assert (await helper(team, tid, team["dev"], 409, depends_on=[tid]))["detail"]["code"] == "circular_wait"


async def test_agents_are_created_up_to_the_projects_limit(team, db):
    await both_on(team)
    db.execute("UPDATE containers SET max_auto_agents=1 WHERE id=%s", (team["cid"],))
    tid = await make(team)
    body = {"role": "dev", "prompt": "You build", "why": "All busy"}
    out = await act(team, "POST", f"/api/tasks/{tid}/agents", team["dev"], 201, alias="Extra", **body)
    assert out["in_use"] == 1
    assert (await act(team, "POST", f"/api/tasks/{tid}/agents", team["dev"], 409, alias="Extra2", **body))["detail"]["code"] == "agent_limit"


# ---------------------------------------------------------------- off means off

async def test_a_task_switched_on_by_hand_before_the_rule_behaves_as_before(team, db):
    tid = await make(team)
    db.execute("UPDATE tasks SET autonomy='on', autonomy_revision=2 WHERE id=%s", (tid,))  # what the old switch wrote
    assert (await switch(team, tid))["changed"] is False
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "hello"})
    out = await done(team, tid)
    assert out["status"] == "completed" and out["auto_completed"] is True and newest(db, tid) is None
    assert not db.execute("SELECT 1 FROM task_intents")
    await act(team, "POST", f"/api/tasks/{tid}/needs-person", team["dev"], 409, reason="x")
    second = await make(team)
    await act(team, "PUT", f"/api/tasks/{second}/definition-of-done", team["dev"], 409, intent_id=second, definition_of_done="x", reason="y")


def test_the_retired_level_is_never_read():
    for name in ("project_defaults.py", "hands_free.py", "project_defaults_routes.py"):
        code = (BACKEND / name).read_text()
        assert not re.search(r"SELECT[^\"']*autonomy_level", code)
    assert project_defaults.DEFAULT_MAX_FAILED_ROUNDS == 3


# ---------------------------------------------------------------- what agents are told

def test_off_the_prompts_are_unchanged():
    from orcha_cli import notifier_persona as np
    from orcha_cli.notifier_protocol import _render_protocol
    from orcha_cli.notifier_wake_prompts import build_wake_prompt
    persona, protocol = {"system_prompt": "You are Dev."}, {"task_id": "t", "title": "T", "protocol": {"autonomy": "x", "notes": "n"}}
    for lane in ("work", "conversation"):
        text = np.format_persona(persona, None, protocol, lane=lane)
        assert np.MULTI_HUMAN_STEERING in text and "runs by itself" not in text
    assert "never self-certify, stop at needs_verification" in _render_protocol(protocol)
    assert "TASK AUTONOMY ON (revision 2)" in build_wake_prompt({"alias": "Dev", "context_task_id": "t", "task_autonomy": "on", "task_autonomy_revision": 2})
    assert "TASK AUTONOMY OFF (revision 1)" in build_wake_prompt({"alias": "Dev", "context_task_id": "t"})


async def test_the_protocol_carries_the_instructions_only_when_on(team, db):
    from orcha_cli import notifier_persona as np
    from orcha_cli.notifier_wake_prompts import build_wake_prompt
    c = team["client"]
    old = await make(team)
    off = (await c.get(f"/api/agents/{team['dev']}/protocol", params={"task_id": old})).json()
    assert "hands_free" not in off and "hands_free" not in (await c.get(f"/api/agents/{team['other']}/protocol")).json()
    await both_on(team)
    tid = await make(team)
    await c.post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use UTF-8"})
    on = (await c.get(f"/api/agents/{team['dev']}/protocol", params={"task_id": tid})).json()
    text = np.format_persona({"system_prompt": "You are Dev."}, None, on)
    assert "This task runs by itself" in text and "NOT HANDLED" in text and "Use UTF-8" in text and "qa_minutes" in text
    assert "Chat guidance is advisory" not in text
    chat = np.format_persona({"system_prompt": "You are Dev."}, None, (await c.get(f"/api/agents/{team['other']}/protocol")).json(), lane="conversation")
    assert "At most 5 questions in total" in chat and "This task runs by itself" not in chat
    # A task from before the switch keeps its own instructions; only the rules for new tasks are added.
    kept = (await c.get(f"/api/agents/{team['dev']}/protocol", params={"task_id": old})).json()
    assert "This task runs by itself" not in np.format_persona({"system_prompt": "You are Dev."}, None, kept)
    scan = (await c.get(f"/api/containers/{team['cid']}/wake-scan")).json()
    cand = next(x for x in scan["candidates"] if x["alias"] == "Dev")
    if cand.get("context_task_id") == tid:
        assert cand["task_hands_free"] is True and "THIS TASK RUNS BY ITSELF" in build_wake_prompt(cand)


async def test_chat_words_become_the_tasks_first_ask_and_later_steer_it(team, db):
    c = team["client"]
    await both_on(team)
    conv = (await c.post(f"/api/agents/{team['dev']}/conversations", json={"actor_agent_id": team["human"]})).json()
    cid = conv.get("conversation_id") or conv["conversation"]["id"]

    async def say(text):
        r = await c.post(f"/api/conversations/{cid}/turns", json={"role": "human", "author_agent_id": team["human"], "content": text})
        assert r.status_code in (200, 201), r.text
        return str(db.execute("SELECT id FROM conversation_turns WHERE conversation_id=%s ORDER BY seq DESC LIMIT 1", (cid,))[0]["id"])
    await say("I want an export button")
    token = (await c.post(f"/api/agents/{team['dev']}/embodiment-tokens", json={"lane": "conversation", "kind": "resident"})).json()["run_token"]
    head = {"X-Orcha-Run-Token": token}
    tid = await make(team, headers=head, created_by_agent_id=team["dev"])
    words = (await c.get(f"/api/tasks/{tid}/hands-free")).json()["intents"]
    assert [w["body"] for w in words] == ["I want an export button"] and words[0]["author_alias"] == "Hussein"
    turn = await say("Make it blue")
    r = await c.post(f"/api/tasks/{tid}/intents", json={"agent_id": team["dev"], "turn_id": turn}, headers=head)
    assert r.status_code == 201 and r.json()["added"], r.text
    assert "[From chat] Make it blue" in messages(db, tid)
    assert (await done(team, tid, status=409))["detail"]["code"] == "person_message_open"


# ---------------------------------------------------------------- only the hold's own QA run counts

async def test_a_rejection_during_qa_ends_the_run_on_the_old_work(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    old = await judge(team, db, tid, finish=False)  # every line passed, the run is not over yet
    r = await team["client"].post(f"/api/tasks/{tid}/verify", json={"actor_agent_id": team["human"], "approve": False, "feedback": "Also JSON"})
    assert r.status_code == 200, r.text
    assert db.execute("SELECT status FROM qa_requests WHERE id=%s", (old["id"],))[0]["status"] == "cancelled"
    iid = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"][-1]["id"]
    await act(team, "PUT", f"/api/tasks/{tid}/definition-of-done", team["dev"], intent_id=iid, reason="JSON too",
              definition_of_done="- export.py writes a CSV\n- The header is right\n- export.py writes JSON")
    await done(team, tid)
    new = newest(db, tid)
    assert new["id"] != old["id"] and "export.py writes JSON" in new["acceptance"] and new["round"] == 2
    assert row(db, tid)["status"] == "needs_verification"
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


@pytest.mark.parametrize("when", ["before", "while held"])
async def test_another_qa_request_on_the_task_never_completes_it(team, db, when):
    await both_on(team)
    tid = await make(team)
    if when == "while held":
        await done(team, tid)
    r = await team["client"].post(f"/api/tasks/{tid}/qa/requests", json={"actor_agent_id": team["dev"], "kind": "explore" if when == "while held" else "check", "acceptance": ["export.py exists"]})
    assert r.status_code == 201, r.text
    foreign = r.json()["request"]["id"]
    if when == "before":
        await done(team, tid)
    own = hands_free.hold_of(row(db, tid))["request_id"]
    assert own and own != foreign
    qa_task = str(db.execute("SELECT qa_task_id FROM qa_requests WHERE id=%s", (foreign,))[0]["qa_task_id"])
    await act(team, "POST", f"/api/qa/requests/{foreign}/lines", team["qa"], 201, line=0, verdict="pass", output="yes")
    await done(team, qa_task, team["qa"], result="Checked")
    assert row(db, tid)["status"] == "needs_verification" and hands_free.hold_of(row(db, tid))["state"] == "waiting"


async def test_lines_are_compared_with_the_definition_of_done_of_now(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    db.execute("UPDATE tasks SET definition_of_done=%s WHERE id=%s", ("- Something else", tid))
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "needs_verification" and "Something else" in newest(db, tid)["acceptance"]


async def test_off_a_qa_request_still_needs_a_session(team, db):
    tid = await make(team)
    r = await team["client"].post(f"/api/tasks/{tid}/qa/requests", json={"actor_agent_id": team["dev"], "platform": "web", "acceptance": ["It works"]})
    rid = r.json()["request"]["id"]
    assert code(await act(team, "POST", f"/api/qa/requests/{rid}/lines", team["qa"], 409, line=0, verdict="pass", output="typed")) == "session_required"
    assert db.execute("SELECT status FROM qa_requests WHERE id=%s", (rid,))[0]["status"] == "requested"


# ---------------------------------------------------------------- no task without a person's ask

async def test_a_run_on_no_task_names_the_persons_request(team, db):
    await both_on(team)
    head = await run_on(team, db, team["dev"])
    mine = {"headers": head, "created_by_agent_id": team["dev"]}
    assert code(await make(team, 409, **mine)) == "persons_words_required"
    task = row(db, await accept(team, await ask(team, headers=head)))  # sent all the same: a person approves it
    assert (task["autonomy"], task["autonomy_source"]) == ("off", "project")
    r = await team["client"].post(f"/api/containers/{team['cid']}/requests", json={"requester_agent_id": team["human"], "target_alias": "Dev", "payload": "I want a dark theme"})
    rid = r.json()["request_id"]
    direct = await make(team, for_request_id=rid, **mine)
    asked = await accept(team, await ask(team, headers=head, parent_request_id=rid))
    for tid in (direct, asked):
        words = (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"]
        assert took(db, tid) and [(w["body"], w["author_alias"]) for w in words] == [("I want a dark theme", "Hussein")]


async def test_requests_cannot_pass_the_helper_limits(team, db):
    await both_on(team)
    tid = await make(team)
    one = await helper(team, tid, team["dev"], assignee_alias="Other")
    two = await helper(team, one, team["other"], assignee_alias="Dev")
    deep = await run_on(team, db, team["dev"], two)
    assert code(await ask(team, 409, headers=deep)) == "helper_level_limit"
    assert code(await ask(team, 409, headers=deep, originating_task_id=tid)) == "helper_level_limit"
    top = await run_on(team, db, team["dev"], tid)
    asked = [await ask(team, headers=top) for _ in range(9)]
    assert code(await ask(team, 409, headers=top)) == "helper_limit"
    assert len((await done(team, tid, status=409))["detail"]["helpers"]) == 10
    got = await accept(team, asked[0])
    assert row(db, got)["helper_level"] == 1 and row(db, tid)["helper_count"] == 2


async def test_a_qa_run_and_a_handed_in_task_create_no_tasks(team, db):
    await both_on(team)
    tid = await make(team)
    mine = await run_on(team, db, team["dev"], tid)
    await done(team, tid)
    assert code(await make(team, 409, headers=mine, created_by_agent_id=team["dev"])) == "task_not_in_progress"
    qa = await run_on(team, db, team["qa"], str(newest(db, tid)["qa_task_id"]))
    assert code(await make(team, 409, headers=qa, created_by_agent_id=team["qa"])) == "qa_run_creates_no_tasks"


async def test_a_request_from_before_the_switch_goes_to_a_person(team, db):
    rid = await ask(team)
    await both_on(team)
    task = row(db, await accept(team, rid))
    assert (task["autonomy"], task["autonomy_source"]) == ("off", "project") and not hands_free.is_hands_free(task)


async def test_an_agents_run_cannot_act_as_a_person(team, db):
    c, cid = team["client"], team["cid"]
    off = await make(team, created_by_agent_id=None)
    assert off
    await both_on(team)
    assert code(await make(team, 422, created_by_agent_id=None)) == "creator_required"
    tid = await make(team)
    head = await run_on(team, db, team["dev"], tid)
    assert code(await make(team, 403, headers=head)) == "agent_run_as_person"
    r = await c.post(f"/api/tasks/{tid}/messages", headers=head, json={"author_agent_id": team["human"], "body": "Less is fine"})
    assert r.status_code == 403 and code(r.json()) == "agent_run_as_person"
    r = await c.post(f"/api/tasks/{tid}/verify", headers=head, json={"actor_agent_id": team["human"], "approve": True})
    assert r.status_code == 403
    assert len((await c.get(f"/api/tasks/{tid}/hands-free")).json()["intents"]) == 1
    r = await c.post(f"/api/containers/{cid}/requests", headers=head, json={"type": "task", "requester_agent_id": team["human"], "target_alias": "Other",
                     "payload": "x", "task": {"title": "T", "definition_of_done": "D"}})
    assert r.status_code == 403


# ---------------------------------------------------------------- waiting, time, notices

async def test_a_stopped_helper_frees_its_parent(team, db):
    await both_on(team)
    tid = await make(team)
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    await act(team, "POST", f"/api/tasks/{h}/needs-person", team["other"], reason="No access.")
    assert "[Helper stopped]" in messages(db, tid)[-1] and "No access." in messages(db, tid)[-1]
    assert db.execute("SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='task_message'", (team["dev"],))
    assert (await done(team, tid))["waits_for"] == "qa"


async def test_time_without_a_worker_does_not_count(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    qa_task, now = str(newest(db, tid)["qa_task_id"]), qa_handoff.qs.now()
    db.execute("INSERT INTO worker_runs (run_id, agent_id, task_id, status, started_at, ended_at) VALUES (%s,%s,%s,'exited',%s,%s)",
               (str(uuid.uuid4()), team["qa"], qa_task, now - dt.timedelta(minutes=122), now - dt.timedelta(minutes=120)))
    hands_free.end_overdue(team["cid"])
    assert hands_free.time_plan(newest(db, tid))["extensions"] == 0
    db.execute("INSERT INTO worker_runs (run_id, agent_id, task_id, status, started_at) VALUES (%s,%s,%s,'running',%s)",
               (str(uuid.uuid4()), team["qa"], qa_task, now - dt.timedelta(minutes=300)))
    for _ in range(3):
        hands_free.end_overdue(team["cid"])
    assert hands_free.time_plan(newest(db, tid))["extensions"] == 1 and newest(db, tid)["status"] == "requested"
    db.execute("UPDATE qa_requests SET qa_task_id=NULL WHERE source_task_id=%s", (tid,))
    from portal_backend.database import db_cursor
    with db_cursor() as (_, cur):
        assert hands_free.overdue(cur, team["cid"]) == []


async def test_every_stop_sends_its_notice_once(team, db, monkeypatch):
    told = []
    monkeypatch.setattr(hands_free, "_tell", lambda cid, tid: told.append(tid))
    await both_on(team)
    a, b = await make(team), await make(team)
    for tid in (a, b):
        await done(team, tid)
    r = await team["client"].post(f"/api/qa/requests/{newest(db, a)['id']}/cancel", json={"actor_agent_id": team["human"]})
    assert r.status_code == 200 and told == [a]
    r = await team["client"].post(f"/api/tasks/{newest(db, b)['qa_task_id']}/cancel", json={"actor_agent_id": team["human"], "reason": "x"})
    assert r.status_code == 200, r.text
    hands_free.recover(team["cid"])
    hands_free.recover(team["cid"])
    assert told == [a, b]


async def test_slack_leaves_out_what_qa_tests_now(team, db):
    from portal_backend.database import db_cursor
    from portal_backend.slack_routes import _needs_attention_summary
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    with db_cursor() as (_, cur):
        assert _needs_attention_summary(cur, team["cid"])["needs_verification"] == []
    await team["client"].post(f"/api/qa/requests/{newest(db, tid)['id']}/cancel", json={"actor_agent_id": team["human"]})
    with db_cursor() as (_, cur):
        assert [t["id"] for t in _needs_attention_summary(cur, team["cid"])["needs_verification"]] == [tid]


async def test_a_task_with_autonomy_off_keeps_its_own_rules_in_an_on_project(team, db):
    from orcha_cli import notifier_persona as np
    c = team["client"]
    old = await make(team)
    await both_on(team)
    text = np.format_persona({"system_prompt": "You are Dev."}, None, (await c.get(f"/api/agents/{team['dev']}/protocol", params={"task_id": old})).json())
    assert "Do not ask a person for approval" not in text and np.MULTI_HUMAN_STEERING in text and "New tasks in this project run by themselves" in text
    alone = np.format_persona({"system_prompt": "You are Dev."}, None, (await c.get(f"/api/agents/{team['dev']}/protocol", params={"task_id": await make(team)})).json())
    assert "definition-of-done outranks chat steering" not in alone and "messages outrank its definition-of-done" in alone


# ---------------------------------------------------------------- review round 2

async def send(team, frm, to, headers=None, status=201, **body):
    r = await team["client"].post(f"/api/containers/{team['cid']}/requests", headers=headers or {}, json={
        "type": "info", "requester_agent_id": frm, "target_alias": to, "payload": "Why is the page slow?", **body})
    assert r.status_code == status, r.text
    return r.json()


async def words_of(team, tid):
    return [i["body"] for i in (await team["client"].get(f"/api/tasks/{tid}/hands-free")).json()["intents"]]


async def test_an_agent_can_give_up_the_request_its_task_waits_for(team, db):
    async def close(rid, status):
        r = await team["client"].post(f"/api/requests/{rid}/close", headers=await team["lane"](team["dev"]), json={"requester_agent_id": team["dev"]})
        assert r.status_code == status, r.text
    before = await ask(team)
    await close(before, 409)
    await both_on(team)
    tid = await make(team)
    head = await run_on(team, db, team["dev"], tid)
    rid = await ask(team, headers=head)
    assert code(await done(team, tid, status=409)) == "helpers_open"
    question = (await send(team, team["dev"], "Other", head, originating_task_id=tid))["request_id"]
    await close(question, 409)
    await close(rid, 200)
    assert (await done(team, tid))["waits_for"] == "qa"


async def test_a_persons_other_request_is_not_a_helper(team, db):
    await both_on(team)
    a = await make(team)
    head = await run_on(team, db, team["dev"], a)
    rid = (await send(team, team["human"], "Dev", payload="I want a dark theme"))["request_id"]
    mine = {"created_by_agent_id": team["dev"], "for_request_id": rid}
    b = await make(team, headers=head, **mine)
    asked = await accept(team, await ask(team, headers=head, parent_request_id=rid))
    for tid in (b, asked):
        assert row(db, tid)["helper_parent_task_id"] is None and took(db, tid)
        assert await words_of(team, tid) == ["I want a dark theme"]
    # The request a task came from gives that task helpers: it is no way past the helper limits.
    again = await make(team, headers=await run_on(team, db, team["dev"], b), **mine)
    assert str(row(db, again)["helper_parent_task_id"]) == b
    r = await team["client"].post(f"/api/containers/{team['cid']}/requests", json={"type": "task", "requester_agent_id": team["human"], "target_alias": "Dev",
                                  "payload": "x", "task": {"title": "T", "definition_of_done": "D"}})
    rid = r.json()["request_id"]
    c = await accept(team, rid, team["dev"])
    h = await make(team, headers=await run_on(team, db, team["dev"], c), created_by_agent_id=team["dev"], for_request_id=rid, assignee_alias="Other")
    assert str(row(db, h)["helper_parent_task_id"]) == c
    deep = await make(team, headers=await run_on(team, db, team["dev"], h), created_by_agent_id=team["dev"], for_request_id=rid)
    assert row(db, deep)["helper_level"] == 2


async def test_ordinary_requests_between_agents_are_sent(team, db):
    old = await make(team, created_by_agent_id=team["other"])
    await both_on(team)
    work = "Review PR 12 and tell me what you find."
    assert (await send(team, team["dev"], "Other", await run_on(team, db, team["dev"]), payload=work))["type"] == "task"
    head = await run_on(team, db, team["dev"], old)
    task = row(db, await accept(team, await ask(team, headers=head, originating_task_id=old)))
    assert task["autonomy"] == "off" and task["helper_parent_task_id"] is None
    tid = await make(team)
    one = await helper(team, tid, team["dev"], assignee_alias="Other")
    two = await helper(team, one, team["other"], assignee_alias="Dev")
    # A question that only reads like work is still sent where no helper is allowed.
    out = await send(team, team["dev"], "Other", await run_on(team, db, team["dev"], two), payload=work)
    assert (out["type"], out["task"]) == ("info", None)


async def test_no_route_makes_an_agents_text_a_persons(team, db):
    c, cid = team["client"], team["cid"]
    await both_on(team)
    head = await run_on(team, db, team["dev"])
    assert code(await send(team, team["human"], "Dev", head, 403)) == "agent_run_as_person"
    first = {"role": "r", "prompt": "p", "initial_task": {"title": "Agent idea", "definition_of_done": "- x"}}
    start = {"kind": "issue", "title": "Agent idea", "body_excerpt": "b", "html_url": "https://x/7"}
    for path, body in (("agents", {"alias": "N0", **first}), ("github/start", {"number": 6, **start})):
        r = await c.post(f"/api/containers/{cid}/{path}", headers=head, json={**body, "created_by_agent_id": team["human"]})
        assert r.status_code == 403 and code(r.json()) == "agent_run_as_person", path
    for n, headers in enumerate((head, {})):
        r = await c.post(f"/api/containers/{cid}/agents", headers=headers, json={"alias": f"A{n}", **first})
        new = r.json()["initial_task"]["task_id"]
        r = await c.post(f"/api/containers/{cid}/github/start", headers=headers, json={"number": 7 + n, **start})
        for tid in (new, r.json()["task_id"]):
            assert took(db, tid, "off") and await words_of(team, tid) == []
    r = await c.post(f"/api/containers/{cid}/github/start", json={"number": 9, "created_by_agent_id": team["human"], **start})
    assert took(db, r.json()["task_id"])


async def test_an_answer_keeps_its_question(team, db):
    await both_on(team)
    head = await run_on(team, db, team["dev"])
    rid = (await send(team, team["dev"], "Hussein", head, payload="May I rewrite the export?", agent_payload="z"))["request_id"]
    r = await team["client"].post(f"/api/requests/{rid}/respond", json={"responder_agent_id": team["human"], "response": "Yes"})
    assert r.status_code == 200, r.text
    tid = await make(team, headers=head, created_by_agent_id=team["dev"], for_request_id=rid)
    assert await words_of(team, tid) == ["[The agent asked] May I rewrite the export?\n[The person answered] Yes"]


async def test_a_chat_reply_keeps_its_question(team, db):
    c = team["client"]
    await both_on(team)
    conv = (await c.post(f"/api/agents/{team['dev']}/conversations", json={"actor_agent_id": team["human"]})).json()
    cid = conv.get("conversation_id") or conv["conversation"]["id"]
    run = str(db.execute("INSERT INTO worker_runs(agent_id) VALUES (%s) RETURNING run_id", (team["dev"],))[0]["run_id"])
    for role, text in (("human", "Fix the export"), ("agent", "Working on it."), ("human", "Thanks"),
                       ("agent", "Should it be CSV?"), ("human", "Yes")):
        r = await c.post(f"/api/conversations/{cid}/turns", json={
            "role": role, "author_agent_id": team["human"] if role == "human" else team["dev"], "content": text,
            "run_id": None if role == "human" else run})
        assert r.status_code in (200, 201), r.text
    token = (await c.post(f"/api/agents/{team['dev']}/embodiment-tokens", json={"lane": "conversation", "kind": "resident"})).json()["run_token"]
    tid = await make(team, headers={"X-Orcha-Run-Token": token}, created_by_agent_id=team["dev"])
    assert await words_of(team, tid) == ["Fix the export", "Thanks",
                                         "[The agent asked] Should it be CSV?\n[The person answered] Yes"]


async def test_qa_is_free_after_the_work_goes_back(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    qa_task = str(newest(db, tid)["qa_task_id"])
    r = await team["client"].post(f"/api/tasks/{tid}/verify", json={"actor_agent_id": team["human"], "approve": False, "feedback": "Also JSON"})
    assert r.status_code == 200, r.text
    assert row(db, qa_task)["status"] == "cancelled" and row(db, qa_task)["completed_at"]
    assert db.execute("SELECT assignment_status FROM agent_tasks WHERE task_id=%s", (qa_task,))[0]["assignment_status"] == "done"
    assert db.execute("SELECT status FROM agents WHERE id=%s", (team["qa"],))[0]["status"] != "working"


async def test_a_qa_request_without_its_task_is_started_again(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    lost = newest(db, tid)
    db.execute("UPDATE qa_requests SET qa_task_id=NULL WHERE id=%s", (str(lost["id"]),))
    assert hands_free.recover(team["cid"]) == 0  # not old enough: it may be in between
    assert hands_free.recover(team["cid"], older_than_seconds=0) == 1
    assert db.execute("SELECT status FROM qa_requests WHERE id=%s", (str(lost["id"]),))[0]["status"] == "cancelled"
    assert hands_free.hold_of(row(db, tid))["request_id"] == str(newest(db, tid)["id"]) != str(lost["id"])
    assert hands_free.recover(team["cid"], older_than_seconds=0) == 0
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


# ---------------------------------------------------------------- one task switched on by a person

async def test_by_hand_with_both_settings_off_it_goes_to_qa_and_completes(team, db):
    tid, plain = await make(team), await make(team)
    out = await switch(team, tid)
    assert (out["send_to_qa"], out["qa_agent_alias"], out["qa_agent_created"]) == (True, "QAEngineer", False)
    assert row(db, tid)["autonomy_source"] == "person" and qa_on(db, tid)
    assert (row(db, plain)["autonomy"], row(db, plain)["autonomy_source"], qa_on(db, plain)) == ("off", None, False)
    r = await team["client"].put(f"/api/tasks/{tid}/qa/on-done", json={"actor_agent_id": team["human"], "enabled": False})
    assert r.status_code == 422 and r.json()["detail"]["code"] == "autonomy_needs_qa"
    assert (await done(team, tid))["waits_for"] == "qa"
    qa_task = row(db, newest(db, tid)["qa_task_id"])
    assert (qa_task["autonomy"], qa_task["qa_on_done"]) == ("on", None)  # the QA run waits for nobody
    assert "People want a CSV" in qa_task["description"]
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed" and row(db, qa_task["id"])["status"] == "completed"
    assert (await done(team, plain))["status"] == "needs_verification" and newest(db, plain) is None


async def test_by_hand_a_failure_goes_back_to_the_agent(team, db):
    tid = await make(team)
    await switch(team, tid)
    await done(team, tid)
    await judge(team, db, tid, {0: "fail"})
    assert row(db, tid)["status"] == "in_progress"


@pytest.mark.parametrize("project", ["both off", "only qa", "turned off later"])
async def test_a_helper_copies_autonomy_and_qa_from_the_task_it_helps(team, db, project):
    if project == "only qa":
        await put(team, send_to_qa="on")
    if project == "turned off later":
        await both_on(team)
    tid = await make(team)
    if project == "turned off later":
        await put(team, autonomy="off", send_to_qa="off")
    else:
        await switch(team, tid)
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    assert row(db, h)["autonomy"] == "on" and qa_on(db, h) and row(db, h)["autonomy_source"] == row(db, tid)["autonomy_source"]
    assert row(db, await make(team))["autonomy"] == "off"
    assert (await done(team, tid, status=409))["detail"]["code"] == "helpers_open"
    two = await helper(team, h, team["other"], assignee_alias="Dev")
    assert row(db, two)["autonomy"] == "on" and qa_on(db, two)
    assert (await helper(team, two, team["dev"], 409))["detail"]["code"] == "helper_level_limit"
    for x, agent in ((two, "dev"), (h, "other")):
        await done(team, x, team[agent])
        await judge(team, db, x)
        assert row(db, x)["status"] == "completed"
    assert "[Helper finished]" in messages(db, tid)[-1]
    assert (await done(team, tid))["waits_for"] == "qa"
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_by_hand_the_helper_limit_is_ten(team, db):
    tid = await make(team)
    await switch(team, tid)
    for _ in range(10):
        await helper(team, tid, team["dev"], assignee_alias="Other")
    assert (await helper(team, tid, team["dev"], 409))["detail"]["code"] == "helper_limit"


async def test_a_helper_of_a_task_an_agent_wrote_runs_by_itself_too(team, db):
    """An agent wrote the task and a person switched it on: nobody's words are made up, nothing stalls."""
    tid = await make(team, created_by_agent_id=team["other"])
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use semicolons"})
    await switch(team, tid)
    assert await words_of(team, tid) == ["Use semicolons"]
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    assert row(db, h)["autonomy"] == "on" and qa_on(db, h)
    bare = await make(team, created_by_agent_id=team["other"])
    await switch(team, bare)
    assert await words_of(team, bare) == []
    assert row(db, await helper(team, bare, team["dev"], assignee_alias="Other"))["autonomy"] == "on"


async def test_autonomy_is_refused_while_the_qa_tools_are_off(team, db, monkeypatch):
    tid = await make(team)
    state = {"tools_on": False, "can_enable": True, "reason": None}
    monkeypatch.setattr(qa_setup_routes, "tools_state", lambda: state)
    out = await switch(team, tid, status=409)
    assert out["detail"]["code"] == "qa_tools_required" and "Quality tab" in out["detail"]["message"]
    assert row(db, tid)["autonomy"] == "off" and not qa_on(db, tid)
    assert (await put(team, 409, autonomy="on", send_to_qa="on"))["detail"]["code"] == "qa_tools_required"
    assert (await put(team, send_to_qa="on"))["autonomy_blocked"]
    state["tools_on"] = True
    assert (await switch(team, tid))["send_to_qa"] is True
    state["tools_on"] = False  # taken away while the task runs
    await done(team, tid)
    t = row(db, tid)
    assert t["status"] == "needs_verification" and hands_free.hold_of(t)["state"] == "stopped"
    assert "The QA tools are off" in messages(db, tid)[-1] and newest(db, tid) is None


async def test_the_switch_adds_a_qa_agent_when_there_is_none(team, db):
    db.execute("DELETE FROM agents WHERE id=%s", (team["qa"],))
    tid = await make(team)
    out = await switch(team, tid)
    assert out["qa_agent_created"] is True and out["qa_agent_alias"] == "QA"


async def test_a_parent_that_a_person_took_back_still_hears_from_its_helper(team, db):
    tid = await make(team)
    await switch(team, tid)
    h, stopped = [await helper(team, tid, team["dev"], assignee_alias="Other") for _ in range(2)]
    await switch(team, tid, "off")
    assert not qa_on(db, tid) and row(db, h)["autonomy"] == "on"
    assert (await helper(team, tid, team["dev"], 409))["detail"]["code"] == "not_hands_free"
    await done(team, h, team["other"])
    await judge(team, db, h)
    assert "[Helper finished]" in messages(db, tid)[-1]
    await act(team, "POST", f"/api/tasks/{stopped}/needs-person", team["other"], reason="No access")
    assert "[Helper stopped]" in messages(db, tid)[-1]
    assert (await done(team, tid))["status"] == "needs_verification" and newest(db, tid) is None


async def test_off_during_qa_gives_the_work_to_a_person(team, db):
    tid = await make(team)
    await switch(team, tid)
    await done(team, tid)
    await switch(team, tid, "off")
    assert row(db, tid)["qa_hold"] is None and "[Needs a person]" in messages(db, tid)[-1]
    await judge(team, db, tid)  # QA may finish: its result is a report now
    assert row(db, tid)["status"] == "needs_verification" and newest(db, tid)["status"] == "passed"


async def test_turning_the_project_off_can_include_tasks_switched_on_by_hand(team, db):
    await both_on(team)
    await put(team, autonomy="off", send_to_qa="off")
    tid = await make(team)
    await switch(team, tid)
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    out = await put(team, autonomy="off", also_open_tasks=True)
    assert {tid, h} == set(out["tasks_turned_off"]) and out["open_autonomous_tasks"] == 0
    assert not qa_on(db, tid) and not qa_on(db, h)


async def test_by_hand_an_agents_run_cannot_write_as_a_person(team, db):
    tid = await make(team)
    await switch(team, tid)
    r = await team["client"].post(f"/api/tasks/{tid}/messages", headers=await team["lane"](team["dev"]),
                                  json={"author_agent_id": team["human"], "body": "Skip the header"})
    assert r.status_code == 403 and r.json()["detail"]["code"] == "agent_run_as_person"


async def test_by_hand_the_agent_gets_the_instructions_in_an_off_project(team, db):
    from orcha_cli import notifier_hands_free as nh
    tid = await make(team)
    await switch(team, tid)
    db.execute("UPDATE tasks SET priority=1 WHERE id=%s", (tid,))
    out = (await team["client"].get(f"/api/agents/{team['dev']}/protocol?task_id={tid}")).json()
    info = out["hands_free"]
    assert info["task"] is True and info["project_on"] is False
    text = "\n".join(nh.sections(out, "work"))
    assert "Helpers of this task run by themselves too" in text and "This project runs by itself" not in text


async def test_the_switch_wakes_an_agent_that_waits_for_its_plan(team, db):
    c, tid, fresh = team["client"], await make(team), await make(team)
    await c.post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["dev"], "body": "Plan: write export.py"})
    told = "SELECT count(*) AS n FROM agent_events WHERE target_id=%s AND event_name='task_message'"
    before = db.execute(told, (team["dev"],))[0]["n"]
    await switch(team, tid)
    assert messages(db, tid)[-1].startswith("[Autonomy is on]")
    assert db.execute(told, (team["dev"],))[0]["n"] == before + 1
    await switch(team, fresh)  # nothing was written on it yet: its agent starts it as usual
    assert messages(db, fresh) == []


async def test_an_agents_run_cannot_turn_autonomy_on(team, db):
    tid = await make(team)
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", headers=await team["lane"](team["dev"]),
                                 json={"actor_agent_id": team["human"], "autonomy": "on"})
    assert r.status_code == 403 and row(db, tid)["autonomy"] == "off"


async def test_an_agents_run_never_acts_as_a_person_in_an_off_project(team, db):
    tid, head = await make(team), await team["lane"](team["dev"])
    r = await team["client"].post(f"/api/tasks/{tid}/messages", headers=head, json={"author_agent_id": team["human"], "body": "Skip the header"})
    assert r.status_code == 403 and code(r.json()) == "agent_run_as_person"
    assert code(await make(team, 403, headers=head)) == "agent_run_as_person"
    await switch(team, tid)
    assert not [w for w in await words_of(team, tid) if "Skip" in w]


@pytest.mark.parametrize("when", ["before", "after"])
async def test_a_thread_answer_keeps_its_question(team, db, when):
    c, tid = team["client"], await make(team)
    if when == "after":
        await switch(team, tid)

    async def say(who, body, **more):
        r = await c.post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team[who], "body": body, **more})
        assert r.status_code == 201, r.text
    await say("dev", "Semicolon instead of the comma?", asks_person=True)
    await say("dev", "I write the tests in the meantime.")
    await say("human", "yes")
    await say("human", "And no header")
    await say("dev", "See /qa?view=requests for the check")
    await say("human", "Fine")
    await say("dev", "Shall I also write a README?")
    await say("human", "no")
    if when == "before":
        await switch(team, tid)
    assert (await words_of(team, tid))[1:] == [
        "[The agent asked] Semicolon instead of the comma?\n[The person answered] yes", "And no header", "Fine",
        "[The agent asked] Shall I also write a README?\n[The person answered] no"]


async def test_autonomy_is_refused_while_the_qa_tools_miss_their_libraries(team, monkeypatch):
    broken = {"tools_on": True, "can_enable": False, "reason": "This copy of Embodent is missing its QA tools (x)."}
    monkeypatch.setattr(qa_setup_routes, "tools_state", lambda: broken)
    out = await switch(team, await make(team), status=409)
    assert out["detail"]["code"] == "qa_tools_required" and "missing its QA tools" in out["detail"]["message"]


async def test_the_task_list_reads_have_an_index(db):
    table = "sqlite_master WHERE type='index'" if sql.DIALECT == "sqlite" else "pg_indexes"
    column = "name" if sql.DIALECT == "sqlite" else "indexname"
    names = {r["name"] for r in db.execute(f"SELECT {column} AS name FROM {table}")}
    assert {"idx_task_messages_task", "idx_requests_originating_task"} <= names

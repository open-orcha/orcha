"""GH #343 with Autonomy, Send to QA and helper tasks: a paused task starts no QA run and gets no
helper, a QA pass waits for the resume, and what waited starts then. A run or a helper that already
started goes on."""

import datetime as dt
import uuid

import pytest

from portal_backend import hands_free, qa_handoff
from test_gh343_task_pause import candidate, pause, resume
from test_project_task_defaults import (  # noqa: F401 (fixtures)
    accept, act, ask, both_on, code, done, helper, inline, judge, make, messages, newest, row, run_on, team,
)


async def paused(team, tid):
    r = await pause(team["client"], tid, team["human"])
    assert r.status_code == 200, r.text
    return r.json()


async def resumed(team, tid):
    r = await resume(team["client"], tid, team["human"])
    assert r.status_code == 200 and r.json()["changed"], r.text
    return r.json()


def requests_of(db, tid):
    return db.execute("SELECT * FROM qa_requests WHERE source_task_id=%s ORDER BY created_at", (tid,))


def make_old(db, tid):
    """A hold that is old enough for the recovery in the wake scan."""
    hold = {**hands_free.hold_of(row(db, tid)), "at": (qa_handoff.qs.now() - dt.timedelta(hours=1)).isoformat()}
    db.execute("UPDATE tasks SET qa_hold=%s WHERE id=%s", (qa_handoff.qs.dumps(hold), tid))


async def scan(team):
    r = await team["client"].get(f"/api/containers/{team['cid']}/wake-scan?cooldown=0&min_idle=0")
    assert r.status_code == 200, r.text


# ---------------------------------------------------------------- QA of a task that runs by itself

async def test_work_finished_while_paused_goes_to_qa_after_the_resume(team, db):
    await both_on(team)
    tid = await make(team)
    await paused(team, tid)
    await done(team, tid)  # the worker was asked to stop, and it finished first
    make_old(db, tid)
    await scan(team)  # the recovery looks for held work with no QA run
    hands_free.recover(team["cid"], older_than_seconds=0)
    assert requests_of(db, tid) == [] and row(db, tid)["status"] == "needs_verification"
    assert hands_free.hold_of(row(db, tid))["state"] == "waiting"
    await resumed(team, tid)
    assert len(requests_of(db, tid)) == 1 and newest(db, tid)["status"] == "requested"
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_a_qa_pass_waits_for_the_resume(team, db):
    await both_on(team)
    tid = await make(team)
    later = await make(team, title="Later", assignee_alias="Other", depends_on=[tid])
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid)  # the run had started, so it goes on
    held = row(db, tid)
    assert held["status"] == "needs_verification" and row(db, later)["status"] == "pending"
    assert "[Paused] QA passed. This task finishes when a person resumes it." in messages(db, tid)
    make_old(db, tid)
    await scan(team)
    hands_free.recover(team["cid"], older_than_seconds=0)
    assert len(requests_of(db, tid)) == 1  # the finished run is not repeated
    told = "SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='qa_result'"
    assert not db.execute(told, (team["human"],))
    out = await resumed(team, tid)
    assert out["woken_agent_ids"] == []
    assert row(db, tid)["status"] == "completed" and row(db, later)["status"] == "ready"
    assert len(db.execute(told, (team["human"],))) == 1 and len(requests_of(db, tid)) == 1


async def test_words_written_during_the_pause_send_the_passed_work_back(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid)
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": "Use a semicolon"})
    assert row(db, tid)["status"] == "needs_verification"
    out = await resumed(team, tid)
    assert row(db, tid)["status"] == "in_progress" and out["woken_agent_ids"] == [team["dev"]]


async def test_a_changed_definition_of_done_is_tested_again_after_the_resume(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid)
    db.execute("UPDATE tasks SET definition_of_done=%s WHERE id=%s", ("- export.py writes a CSV\n- It is fast", tid))
    await resumed(team, tid)
    assert row(db, tid)["status"] == "needs_verification" and len(requests_of(db, tid)) == 2
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_a_run_that_could_not_say_is_tried_again_only_after_the_resume(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid, {0: "blocked"})
    make_old(db, tid)
    await scan(team)
    assert len(requests_of(db, tid)) == 1 and hands_free.hold_of(row(db, tid))["state"] == "retry"
    await resumed(team, tid)
    assert len(requests_of(db, tid)) == 2


async def test_a_qa_failure_reopens_the_task_and_its_agent_waits_for_the_resume(team, db, client):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid, {0: "fail"})
    assert row(db, tid)["status"] == "in_progress"
    assert not (await candidate(client, team["cid"], team["dev"]))["should_wake"]
    assert (await resumed(team, tid))["woken_agent_ids"] == [team["dev"]]
    assert (await candidate(client, team["cid"], team["dev"]))["should_wake"]


async def test_a_pause_between_the_check_and_the_hand_off_is_not_a_stop(team, db, monkeypatch):
    await both_on(team)
    tid = await make(team)
    real = qa_handoff.hand_off

    def late(*args, **kwargs):
        db.execute("UPDATE tasks SET paused_at=now(), paused_by=%s WHERE id=%s", (team["human"], tid))
        return real(*args, **kwargs)

    monkeypatch.setattr(qa_handoff, "hand_off", late)
    await done(team, tid)
    monkeypatch.setattr(qa_handoff, "hand_off", real)
    assert hands_free.hold_of(row(db, tid))["state"] == "waiting" and requests_of(db, tid) == []
    await resumed(team, tid)
    assert len(requests_of(db, tid)) == 1


def switch(tid, person, *moves):
    """Pause or resume in the middle of something else, as another request would."""
    from portal_backend import task_pause
    from portal_backend.database import db_cursor

    for move in moves:
        with db_cursor() as (conn, cur):
            cur.execute("SELECT * FROM tasks WHERE id=%s", (tid,))
            getattr(task_pause, move)(cur, dict(cur.fetchone()), person)
            conn.commit()


@pytest.mark.parametrize("where", ["the QA task is made", "the request is written"])
async def test_a_pause_and_resume_during_a_hand_off_start_one_qa_run(team, db, monkeypatch, where):
    from portal_backend import task_creation_routes

    await both_on(team)
    tid = await make(team)
    place, name = (task_creation_routes, "create_task") if where == "the QA task is made" else (qa_handoff, "hand_off")
    real, calls = getattr(place, name), []

    def slow(*args, **kwargs):
        calls.append(1)
        if len(calls) == 1:
            switch(tid, team["human"], "pause_task", "resume_task")
        return real(*args, **kwargs)

    monkeypatch.setattr(place, name, slow)
    await done(team, tid)
    sent = requests_of(db, tid)
    assert [r["status"] for r in sent] == ["requested"] and sent[0]["qa_task_id"]
    assert row(db, tid)["status"] == "needs_verification" and hands_free.hold_of(row(db, tid))["request_id"] == str(sent[0]["id"])
    monkeypatch.undo()
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed"


async def test_a_request_that_never_got_its_qa_task_is_sent_again_after_the_resume(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    db.execute("UPDATE qa_requests SET qa_task_id=NULL WHERE id=%s", (str(newest(db, tid)["id"]),))  # the server stopped here
    await paused(team, tid)
    make_old(db, tid)
    await scan(team)
    assert len(requests_of(db, tid)) == 1
    await resumed(team, tid)
    make_old(db, tid)
    hands_free.recover(team["cid"])
    assert [r["status"] for r in requests_of(db, tid)] == ["cancelled", "requested"] and newest(db, tid)["qa_task_id"]


async def test_a_stop_of_a_paused_task_still_tells_its_people(team, db):
    await both_on(team, max_failed_qa_rounds=1)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid, {0: "fail"})
    assert hands_free.hold_of(row(db, tid))["state"] == "stopped" and hands_free.hold_of(row(db, tid))["told"]
    assert len(db.execute("SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='qa_result'", (team["human"],))) == 1
    await resumed(team, tid)
    assert hands_free.hold_of(row(db, tid))["state"] == "stopped" and len(requests_of(db, tid)) == 1


async def test_autonomy_switched_off_during_the_pause_leaves_the_work_to_a_person(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    await paused(team, tid)
    await judge(team, db, tid)
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={
        "actor_agent_id": team["human"], "autonomy": "off", "expected_revision": row(db, tid)["autonomy_revision"]})
    assert r.status_code == 200, r.text
    await resumed(team, tid)
    assert row(db, tid)["status"] == "needs_verification"


async def test_the_time_check_leaves_a_paused_qa_task_alone(team, db):
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    qa_task, now = str(newest(db, tid)["qa_task_id"]), qa_handoff.qs.now()
    db.execute("INSERT INTO worker_runs (run_id, agent_id, task_id, status, started_at, ended_at) VALUES (%s,%s,%s,'exited',%s,%s)",
               (str(uuid.uuid4()), team["qa"], qa_task, now - dt.timedelta(minutes=600), now))
    await paused(team, qa_task)
    for _ in range(6):
        await scan(team)
    assert newest(db, tid)["status"] == "requested" and hands_free.time_plan(newest(db, tid))["extensions"] == 0
    await resumed(team, qa_task)
    await scan(team)
    assert hands_free.time_plan(newest(db, tid))["extensions"] == 1


# ---------------------------------------------------------------- helpers

async def test_a_paused_task_gets_no_helper_and_no_agent(team, db):
    await both_on(team)
    tid = await make(team)
    top = await run_on(team, db, team["dev"], tid)
    await paused(team, tid)
    before = db.execute("SELECT count(*) AS n FROM tasks")[0]["n"]
    assert code(await helper(team, tid, team["dev"], 409, assignee_alias="Other")) == "task_paused"
    assert code(await make(team, 409, headers=top, created_by_agent_id=team["dev"], assignee_alias="Other")) == "task_paused"
    assert code(await ask(team, 409, headers=top)) == "task_paused"
    assert code(await act(team, "POST", f"/api/tasks/{tid}/agents", team["dev"], 409, alias="New", role="r", prompt="p", why="w")) == "task_paused"
    assert db.execute("SELECT count(*) AS n FROM tasks")[0]["n"] == before
    await resumed(team, tid)
    assert await helper(team, tid, team["dev"], assignee_alias="Other")


async def test_an_open_ask_for_a_helper_waits_for_the_resume(team, db, client):
    await both_on(team)
    tid = await make(team)
    rid = await ask(team, headers=await run_on(team, db, team["dev"], tid))
    assert (await candidate(client, team["cid"], team["other"]))["should_wake"]
    await paused(team, tid)
    waits = await candidate(client, team["cid"], team["other"])
    assert not waits["should_wake"] and not waits["has_pending_task_request"] and waits["notifications"] == []
    assert code(await accept(team, rid, status=409)) == "task_paused"
    assert db.execute("SELECT status FROM requests WHERE id=%s", (rid,))[0]["status"] == "open"
    await resumed(team, tid)
    again = await candidate(client, team["cid"], team["other"])
    assert again["should_wake"] and again["has_pending_task_request"]
    assert str(row(db, await accept(team, rid))["helper_parent_task_id"]) == tid


async def sweep(team):
    r = await team["client"].post(f"/api/containers/{team['cid']}/sweep?actor_agent_id={team['human']}")
    assert r.status_code == 200, r.text
    return r.json()


def ago(minutes):
    return qa_handoff.qs.now() - dt.timedelta(minutes=minutes)


async def test_an_ask_keeps_its_time_during_a_pause_that_is_longer_than_its_deadline(team, db, client):
    await both_on(team)
    tid = await make(team)
    rid = await ask(team, headers=await run_on(team, db, team["dev"], tid))
    await paused(team, tid)
    # asked 200 minutes ago, paused 20 minutes later, with 40 of its 60 minutes left
    db.execute("UPDATE requests SET created_at=%s, expires_at=%s WHERE id=%s", (ago(200), ago(140), rid))
    db.execute("UPDATE tasks SET paused_at=%s WHERE id=%s", (ago(180), tid))
    assert (await sweep(team))["escalated_count"] == 0
    await resumed(team, tid)
    after = db.execute("SELECT target_id, expires_at FROM requests WHERE id=%s", (rid,))[0]
    left = (hands_free._when(after["expires_at"]) - qa_handoff.qs.now()).total_seconds() / 60
    assert str(after["target_id"]) == team["other"] and 39 < left <= 40
    assert (await sweep(team))["escalated_count"] == 0  # the sweep just after the resume
    assert (await candidate(client, team["cid"], team["other"]))["should_wake"]
    assert str(row(db, await accept(team, rid))["helper_parent_task_id"]) == tid


async def test_an_ask_of_a_resumed_task_still_goes_to_a_person_at_its_deadline(team, db):
    await both_on(team)
    tid = await make(team)
    rid = await ask(team, headers=await run_on(team, db, team["dev"], tid))
    await paused(team, tid)
    await resumed(team, tid)
    db.execute("UPDATE requests SET expires_at=%s WHERE id=%s", (ago(1), rid))
    assert (await sweep(team))["escalated_count"] == 1
    assert str(db.execute("SELECT target_id FROM requests WHERE id=%s", (rid,))[0]["target_id"]) == team["human"]


async def test_a_waiting_ask_to_a_person_brings_no_reminder_during_the_pause(team, db):
    await both_on(team)
    tid = await make(team)
    rid = await ask(team, headers=await run_on(team, db, team["dev"], tid))
    db.execute("UPDATE requests SET target_id=%s, expires_at=%s WHERE id=%s", (team["human"], ago(1), rid))
    await paused(team, tid)
    assert (await sweep(team))["reminded_count"] == 0
    await resumed(team, tid)


async def test_the_sweep_leaves_an_ask_whose_deadline_moved_since_it_was_read(team, db, monkeypatch):
    """On PostgreSQL a resume can commit between the sweep's read and its write."""
    from portal_backend import container_event_routes

    await both_on(team)
    tid = await make(team)
    rid = await ask(team, headers=await run_on(team, db, team["dev"], tid))
    db.execute("UPDATE requests SET expires_at=%s WHERE id=%s", (ago(1), rid))
    real = container_event_routes.route_via_manager

    def resumed_now(cur, *args, **kwargs):
        cur.execute("UPDATE requests SET expires_at=%s WHERE id=%s", (qa_handoff.qs.now() + dt.timedelta(minutes=40), rid))
        return real(cur, *args, **kwargs)

    monkeypatch.setattr(container_event_routes, "route_via_manager", resumed_now)
    assert (await sweep(team))["escalated_count"] == 0
    assert str(db.execute("SELECT target_id FROM requests WHERE id=%s", (rid,))[0]["target_id"]) == team["other"]


async def test_a_resume_locks_the_asks_before_the_task(team, db, monkeypatch):
    """Accepting an ask locks the ask, then the task that asked. A resume in the other order would
    wait in a circle with it on PostgreSQL."""
    from portal_backend import database, sql

    await both_on(team)
    tid = await make(team)
    await ask(team, headers=await run_on(team, db, team["dev"], tid))
    await paused(team, tid)
    seen, real = [], database.Cursor.execute

    def execute(self, query, params=None):
        words = query.split()
        if "/*row lock*/" in query:
            seen.append(words[words.index("FROM") + 1])
        elif words[0] == "UPDATE":
            seen.append(words[1])
        return real(self, query, params)

    monkeypatch.setattr(sql, "for_update", lambda **_: " /*row lock*/")
    monkeypatch.setattr(database.Cursor, "execute", execute)
    await resumed(team, tid)
    assert seen.index("requests") < seen.index("tasks"), seen


async def test_other_work_still_wakes_the_agent_with_a_waiting_ask(team, db, client):
    await both_on(team)
    tid = await make(team)
    await ask(team, headers=await run_on(team, db, team["dev"], tid))
    await paused(team, tid)
    mine = await make(team, title="Mine", assignee_alias="Other")
    woken = await candidate(client, team["cid"], team["other"])
    assert woken["should_wake"] and woken["context_task_id"] == mine


async def test_a_started_helper_goes_on_and_its_parent_hears_after_the_resume(team, db, client):
    await both_on(team)
    tid = await make(team)
    h = await helper(team, tid, team["dev"], assignee_alias="Other")
    await paused(team, tid)
    assert (await candidate(client, team["cid"], team["other"]))["should_wake"]
    await done(team, h, team["other"])
    await judge(team, db, h)
    assert row(db, h)["status"] == "completed" and "[Helper finished]" in messages(db, tid)[-1]
    assert not (await candidate(client, team["cid"], team["dev"]))["should_wake"]
    await resumed(team, tid)
    assert (await candidate(client, team["cid"], team["dev"]))["should_wake"]


async def test_the_autonomy_switch_does_not_wake_the_agent_of_a_paused_task(team, db, client):
    tid = await make(team)
    await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["dev"], "body": "Plan"})
    db.execute("UPDATE tasks SET status='in_progress' WHERE id=%s", (tid,))
    await paused(team, tid)
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={
        "actor_agent_id": team["human"], "autonomy": "on", "expected_revision": row(db, tid)["autonomy_revision"]})
    assert r.status_code == 200, r.text
    assert not (await candidate(client, team["cid"], team["dev"]))["should_wake"]

"""Faults the full review of Workflows 2.0 found: a step that cannot be undone after a No-go, a
proof pack that shows the planned build, an old owner who still says Go, templates that fail."""

import json
import threading

import pytest

from portal_backend import sql
from portal_backend import workflow_steps as steps
from portal_backend.database import db_cursor
from test_workflow_release_guards import (  # noqa: F401
    due, evidence_dir, mutation, one, person, run, says, watch, watching,
)
from test_workflow_release_template import PARAMS, Project, by_key, local_lane, uid  # noqa: F401

GO = [{"name": "go", "kind": "success"}, {"name": "no_go", "kind": "failure"}]


def step(key, spec, after=(), **more):
    return {"client_key": key, "title": key, "definition_of_done": "Done", "depends_on": list(after), "step": spec, **more}


def submit(p, *after):
    return step("submit", {"kind": "agent", "irreversible": True, "outward": "App Store"}, after, assignee_id=p.rel)


async def started(p, *tasks, **extra):
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows",
                     {"title": "x", "goal": "x", "idempotency_key": uid(), "semantics_version": 2, "tasks": list(tasks), **extra}, 201)
    w = await p.call("POST", f"/api/workflows/{w['id']}/launch", mutation(w))
    return w, {t["title"]: t["id"] for t in w["tasks"]}


def named(w, title):
    return next(t for t in w["tasks"] if t["title"] == title)


async def release(p, **params):
    return await p.call("POST", f"/api/containers/{p.cid}/workflows/from-template",
                        {"key": "mobile_app_release", "params": {**PARAMS, **params}, "dry_run": True, "idempotency_key": uid()})


# ---- only a Go lets a step start that cannot be undone ---------------------------------


@pytest.mark.asyncio
@pytest.mark.parametrize("choice,starts", [("go", True), ("no_go", False)])
async def test_a_no_go_that_goes_on_never_starts_a_step_that_cannot_be_undone(client, choice, starts):
    p = Project(client)
    gate = step("gate", {"kind": "gate"}, outcomes=GO, routes=[
        {"outcome": "go", "destination": "next"}, {"outcome": "no_go", "destination": "next"}])
    w, ids = await started(p, gate, submit(p, "gate"))
    w = await p.call("POST", f"/api/workflows/{w['id']}/steps/{ids['gate']}/decide", {"choice": choice, "reason": "Wrong fee"})
    blocked = [b["message"] for b in named(w, "submit")["blockers"] if b["code"] == "gate_required"]
    assert (blocked == []) is starts
    assert starts or "did not say go" in blocked[0]


@pytest.mark.asyncio
async def test_a_send_back_is_not_accepted_as_a_go_at_the_round_limit(client):
    p = Project(client)
    build = step("build", {"kind": "person"}, outcomes=[{"name": "done", "kind": "success"}],
                 routes=[{"outcome": "done", "destination": "next"}])
    gate = step("gate", {"kind": "gate"}, ["build"], outcomes=[*GO, {"name": "send_back", "kind": "changes"}], routes=[
        {"outcome": "go", "destination": "exit_group"}, {"outcome": "no_go", "destination": "stop"},
        {"outcome": "send_back", "destination": "return", "destination_task": "build"}])
    w, ids = await started(p, build, gate, submit(p, "gate"), repeat_groups=[
        {"name": "Approval", "member_tasks": ["build", "gate"], "review_task": "gate", "exit_outcome": "go", "max_rounds": 1}])

    async def built():
        return await p.call("POST", f"/api/workflows/{w['id']}/steps/{ids['build']}/decide", {"outcome": "done"})

    await built()
    at = f"/api/workflows/{w['id']}/steps/{ids['gate']}/decide"
    w = await p.call("POST", at, {"choice": "send_back", "reason": "Wrong fee"})
    assert named(w, "gate")["awaiting_loop_decision"] == "limit_reached"
    decisions = f"/api/workflows/{w['id']}/decisions"
    refused = await p.call("POST", decisions, mutation(w, kind="accept_override", task_id=ids["gate"]), 422)
    assert refused["detail"]["options"] == ["raise_limit", "reassign_continue", "stop"]
    # The way on: one more round, and then a real Go.
    w = await p.call("POST", decisions, mutation(w, kind="raise_limit", task_id=ids["gate"], new_max_rounds=2))
    assert "gate_required" in {b["code"] for b in named(w, "submit")["blockers"]}
    await built()
    w = await p.call("POST", at, {"choice": "go"})
    assert "gate_required" not in {b["code"] for b in named(w, "submit")["blockers"]}


@pytest.mark.asyncio
@pytest.mark.parametrize("first_gate", [True, False])
async def test_a_gate_on_a_branch_not_taken_asks_nobody_but_one_must_say_go(client, first_gate):
    p = Project(client)
    go = {"outcomes": GO[:1], "routes": [{"outcome": "go", "destination": "next"}]}
    choose = step("choose", {"kind": "person"}, ["gate0"] if first_gate else [],
                  outcomes=[{"name": "a", "kind": "success"}, {"name": "b", "kind": "success"}],
                  routes=[{"outcome": "a", "destination": "step", "destination_task": "gate1"},
                          {"outcome": "b", "destination": "step", "destination_task": "submit"}])
    tasks = [*([step("gate0", {"kind": "gate"}, **go)] if first_gate else []), choose,
             step("gate1", {"kind": "gate"}, ["choose"], **go), submit(p, "choose", "gate1")]
    w, ids = await started(p, *tasks)
    if first_gate:
        await p.call("POST", f"/api/workflows/{w['id']}/steps/{ids['gate0']}/decide", {"choice": "go"})
    w = await p.call("POST", f"/api/workflows/{w['id']}/steps/{ids['choose']}/decide", {"outcome": "b"})
    assert named(w, "gate1")["route_state"] == "not_selected"
    assert ("gate_required" in {b["code"] for b in named(w, "submit")["blockers"]}) is not first_gate


@pytest.mark.asyncio
async def test_steps_added_to_a_run_get_the_same_check_as_a_draft(client):
    p = Project(client)
    w = await watching(p)
    at = f"/api/workflows/{w['id']}/tasks"
    for bad, code in [
        (step("g", {"kind": "gate"}, outcomes=[{"name": "yes", "kind": "success"}], routes=[{"outcome": "yes", "destination": "next"}]), "gate_outcomes"),
        (submit(p), "irreversible_without_gate"),
        (step("w", {"kind": "watch", "watch": {"adapter": {}}}), "watch_adapter"),
    ]:
        assert (await p.call("POST", at, mutation(w, tasks=[bad]), 422))["detail"]["code"] == code
    gate = step("g", {"kind": "gate"}, outcomes=GO, routes=[
        {"outcome": "go", "destination": "next"}, {"outcome": "no_go", "destination": "stop"}])
    w = await p.call("POST", at, mutation(w, tasks=[gate, submit(p, "g")]))
    assert len(w["tasks"]) == 3
    # A later step may stand behind the gate that is already in the run.
    w = await p.call("POST", at, mutation(w, tasks=[{**submit(p, named(w, "g")["id"]), "title": "second"}]))
    assert len(w["tasks"]) == 4


# ---- whose Go it is --------------------------------------------------------------------


@pytest.mark.asyncio
async def test_after_a_transfer_the_new_owner_decides_and_the_old_one_does_not(client):
    p = Project(client)
    new, theirs = person(p, "owner")
    other, _ = person(p, "member")
    go = {"outcomes": GO[:1], "routes": [{"outcome": "go", "destination": "next"}]}
    w, ids = await started(p, step("mine", {"kind": "gate", "person_id": p.owner}, **go),
                           step("hers", {"kind": "gate", "person_id": other}, **go))
    w = await p.call("POST", f"/api/workflows/{w['id']}/transfer-owner", mutation(w, new_owner_id=new))
    assert named(w, "mine")["step"]["person_id"] == new and named(w, "hers")["step"]["person_id"] == other
    at = f"/api/workflows/{w['id']}/steps/{ids['mine']}/decide"
    await p.call("POST", at, {"choice": "go"}, 403)
    await p.call("POST", at, {"choice": "go"}, headers=theirs)


# ---- the proof pack --------------------------------------------------------------------


@pytest.mark.asyncio
async def test_the_proof_shows_the_build_qa_tested_and_warns_when_it_is_another_one(client):
    p = Project(client)
    w = await release(p)
    ks = by_key(w)
    url = f"/api/workflows/{w['id']}/proof?step={ks['gate']['id']}"
    before = await p.call("GET", url)
    assert not any(s["build_tested"] for x in before["platforms"] for s in x["steps"]) and before["commits"] == []
    for key, commit in (("qa_full_ios", "a" * 40), ("qa_full_android", "b" * 40)):
        run("INSERT INTO qa_requests(id,container_id,source_workflow_id,qa_task_id,kind,platform,status,round,build,result,created_at) "
            "VALUES (%s,%s,%s,%s,'check',%s,'passed',1,%s,%s,%s)",
            uid(), p.cid, w["id"], ks[key]["id"], key.rsplit("_", 1)[1],
            json.dumps({"commit": commit, "build": "3", "notes": "internal"}),
            json.dumps({"scenarios": [{"name": "s", "verdict": "pass"}]}), sql.ts(sql.utcnow()))
    out = await p.call("GET", url)
    ios = next(s for x in out["platforms"] for s in x["steps"] if s["key"] == "qa_full_ios")
    assert ios["build_tested"] and ios["build"] == {"commit": "a" * 40, "build": "3"}
    assert ios["planned_build"]["build"] == PARAMS["build"]
    assert out["commits"] == ["a" * 40, "b" * 40]
    assert any("more than one commit" in x for x in out["warnings"])
    assert any("QA tested build 3, but this release plans build" in x for x in out["warnings"])


@pytest.mark.asyncio
async def test_a_reopened_finding_is_open_again_in_the_proof(client):
    p = Project(client)
    w = await release(p)
    rid, sid, fid = uid(), uid(), uid()
    run("INSERT INTO qa_requests(id,container_id,source_workflow_id,qa_task_id,kind,platform,status,round) "
        "VALUES (%s,%s,%s,%s,'check','ios','passed',1)", rid, p.cid, w["id"], by_key(w)["qa_full_ios"]["id"])
    run("INSERT INTO qa_sessions(id,container_id,kind,platform,request_id) VALUES (%s,%s,'check','ios',%s)", sid, p.cid, rid)
    run("INSERT INTO qa_findings(id,container_id,session_id,title,severity,request_id) VALUES (%s,%s,%s,'Fee wrong','major',%s)",
        fid, p.cid, sid, rid)

    async def tally():
        return (await p.call("GET", f"/api/workflows/{w['id']}/proof"))["findings"]["tally"]

    for action, now in (("mark_fixed", "fixed"), ("mark_verified", "verified"), ("dismiss", "dismissed"), ("reopen", "open")):
        await p.call("PATCH", f"/api/qa/findings/{fid}", {"action": action, "fixed_ref": "PR 1", "actor_agent_id": p.owner})
        assert await tally() == {now: 1}
    # The old fix does not count: verifying needs a new one.
    await p.call("PATCH", f"/api/qa/findings/{fid}", {"action": "mark_verified", "actor_agent_id": p.owner}, 409)


# ---- templates that come from a file ---------------------------------------------------

STEP = {"client_key": "s", "title": "S"}
FINE = {"key": "mine", "name": "Mine", "stages": [{"key": "a", "title": "A", "steps": [STEP, {"client_key": "t", "title": "T", "after": ["s"]}]}]}


def stage(**step_fields):
    return {"stages": [{"key": "a", "title": "A", "steps": [{**STEP, **step_fields}]}]}


@pytest.mark.asyncio
@pytest.mark.parametrize("change", [
    {"version": "abc"}, {"version": True}, {"stages": "abc"}, {"stages": [{"key": "a", "title": "A", "steps": None}]},
    {"stages": [{"steps": [STEP]}]}, {"parameters": "x"}, {"parameters": [{"label": "x"}]}, {"roles": ["qa"]},
    {"repeat_groups": [{"name": "g"}]}, {"default_roles": ["x"]},
    {"repeat_groups": [{"name": "g", "review_task": "t", "exit_outcome": "ok", "member_tasks": ["t", "gone"]}]},
    stage(title=None), stage(after="s"), stage(outcomes=[{"kind": "success"}]), stage(routes=["next"]), stage(watch="x"),
    stage(watch={"adapter": "x"}), stage(watch={"adapter": {"command": ["x"]}}), stage(gate={"proof_steps": "s"}), stage(when={"param": []}),
], ids=str)
async def test_a_template_with_a_wrong_shape_is_refused_with_its_reason(client, change):
    p = Project(client)
    r = await p.call("POST", f"/api/containers/{p.cid}/workflow-templates", {"template": {**FINE, **change}}, 422)
    assert r["detail"]["code"] == "template_invalid" and len(r["detail"]["message"]) > 10


@pytest.mark.asyncio
async def test_a_template_problem_is_shown_and_never_a_server_fault(client):
    p = Project(client)
    base = f"/api/containers/{p.cid}/workflow-templates"
    await p.call("POST", base, {"template": {**FINE, **stage(outcomes=[{"name": "ok", "kind": "strange"}])}})
    out = await p.call("POST", f"{base}/mine/compile", {"params": {}, "dry_run": True})
    assert any(x["code"] == "template_invalid" and x["task_id"] == "s" for x in out["problems"]) and not out["ready"]
    release_url = f"{base}/mobile_app_release/compile"
    out = await p.call("POST", release_url, {"params": {**PARAMS, "coverage_threshold": "12a"}})
    assert any(x.get("param") == "coverage_threshold" for x in out["problems"])
    await p.call("POST", release_url, {"params": {**PARAMS, "platforms": 5}}, 422)
    late = {"client_key": "n", "title": "N", "insert_after": "not_here"}
    r = await p.call("POST", release_url, {"params": PARAMS, "added": [late]}, 422)
    assert r["detail"]["code"] == "step_anchor"
    await p.call("POST", release_url, {"params": PARAMS, "added": [{"client_key": "n", "insert_after": "gate"}]}, 422)


@pytest.mark.asyncio
async def test_a_projects_copy_gives_its_agents_back(client):
    p = Project(client)
    base = f"/api/containers/{p.cid}/workflow-templates"
    await p.call("POST", base, {"from_key": "mobile_app_release", "key": "ours", "name": "Ours",
                                "roles": {"release": p.rel, "engineer": uid()}, "params": {"asc_status_command": "", "play_status_command": "", "inventory_command": ""}})
    out = await p.call("POST", f"{base}/ours/compile", {"params": PARAMS})
    assert out["default_roles"] == {"release": p.rel}  # an agent that is not in the project is left out
    assert {s["assignee_id"] for s in out["steps"] if s["role"] == "release" and s["kind"] == "agent" and not s["removed"]} == {p.rel}
    cleared = await p.call("POST", f"{base}/ours/compile", {"params": PARAMS, "roles": {"release": None}})
    assert {s["assignee_id"] for s in cleared["steps"] if s["role"] == "release"} == {None}


# ---- reading the stores ----------------------------------------------------------------


@pytest.mark.asyncio
async def test_a_review_that_is_read_is_not_stalled_and_a_paused_project_is_quiet(client, monkeypatch):
    p = Project(client)
    w = await watching(p)
    says(monkeypatch, "in_review")

    async def stalled():
        return (await p.call("GET", f"/api/workflows/{w['id']}"))["stalled"]

    run("UPDATE workflow_history SET created_at=%s WHERE workflow_id=%s", sql.ts(sql.from_now(-4 * 86400)), w["id"])
    assert await stalled()
    steps.driver_pass()
    assert await stalled() is None
    run("UPDATE workflow_watch_observations SET created_at=%s WHERE workflow_id=%s", sql.ts(sql.from_now(-3.5 * 86400)), w["id"])
    assert 3.4 < (await stalled())["days"] < 3.6
    run("UPDATE containers SET status='paused' WHERE id=%s", p.cid)
    assert await stalled() is None
    steps.notify_stalled()
    assert one("SELECT count(*) AS n FROM agent_events WHERE event_name='workflow_stalled' AND container_id=%s", p.cid)["n"] == 0


@pytest.mark.asyncio
async def test_a_slow_store_does_not_delay_the_others(client, monkeypatch):
    p = Project(client)
    slow, quick = await watching(p), await watching(p, watch({"command": "quick"}))
    hold, read, calls = threading.Event(), threading.Event(), []

    def adapter(spec, *_a, **_k):
        calls.append(spec["command"])
        if spec["command"] == "quick":
            read.set()
        else:
            hold.wait(20)
        return {"state": "in_review", "summary": "In review"}

    monkeypatch.setattr(steps, "run_adapter", adapter)
    try:
        steps.driver_pass(steps._read_beside)
        assert read.wait(10), "the quick store waits for the slow one"
        due(slow["tasks"][0]["id"])
        steps.driver_pass(steps._read_beside)
        assert calls.count("status") == 1  # never two readings of one step
    finally:
        hold.set()
        for t in [t for t in threading.enumerate() if t.name == "workflow-reader"]:
            t.join(10)
    assert not steps._reading and quick["id"] != slow["id"]


@pytest.mark.asyncio
async def test_only_the_newest_reading_brings_its_data(client):
    p = Project(client)
    w = await watching(p)
    with db_cursor() as (_, cur):
        for n in range(3):
            steps.record_reading(cur, {"id": w["id"]}, {**w["tasks"][0]}, {"state": "in_review", "data": {"n": n}}, "adapter")
    seen = (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]
    assert "n" in seen["latest"]["data"] and [x["data"] for x in seen["observations"]] == [None] * 3


@pytest.mark.parametrize("text,secret", [
    ("APPLE_API_KEY=abcd1234value", "abcd1234value"), ("client_secret=abcd1234", "abcd1234"),
    ('{"token": "abcd 1234efgh", "state": "live"}', "1234efgh"), ("Authorization: Bearer abcd1234.efgh", "abcd1234"),
    ("GITHUB_TOKEN=abcd1234", "abcd1234"), ("AWS_SECRET_ACCESS_KEY = abcd1234", "abcd1234"),
    ("github" + "_pat_11ABCDEFG0abcdefghijklmnop", "11ABCDEFG0"), ("https://me:abcd1234@host.example/x", "abcd1234"),
    ("password: hunter2", "hunter2"),
])
def test_named_secrets_are_hidden(text, secret):
    out = steps.redact(text)
    assert secret not in out and "[hidden]" in out and steps.redact(out) == out


def test_redaction_keeps_ordinary_words_and_is_quick():
    text = "The token was fine; 5 tokens: used. Build 8 of 1.0.2 is live."
    assert steps.redact(text) == text
    assert steps._redact_obj({"token": "abc", "version": "1.0", "n": [{"client_secret": "x"}]}) == {
        "token": "[hidden]", "version": "1.0", "n": [{"client_secret": "[hidden]"}]}
    for long in ("-" * 200_000, "a-" * 100_000, "token" * 40_000):
        assert steps.redact(long)

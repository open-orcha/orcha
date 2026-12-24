"""What a release workflow must never do: hold the database while it reads a store, run a command
that no project owner gave, read for ever, lose its gates in a copy, or let Autonomy pass a gate."""

import json
import threading

import pytest

from portal_backend import project_defaults, sql
from portal_backend import workflow_evidence_service as evidence
from portal_backend import workflow_steps as steps
from portal_backend import workflow_templates as templates
from portal_backend.database import db_cursor
from test_workflow_release_template import PARAMS, Project, by_key, local_lane, uid  # noqa: F401
from test_workflow_review_handoff import stopped


@pytest.fixture(autouse=True)
def evidence_dir(monkeypatch, tmp_path):
    monkeypatch.setenv("ORCHA_ATTACHMENTS_DIR", str(tmp_path))
    monkeypatch.setattr(evidence.store, "attachments_dir", lambda: tmp_path)


def person(p, role, kind="human"):
    aid = uid()
    with db_cursor() as (_, cur):
        cur.execute(
            "INSERT INTO agents(id,container_id,alias,role,kind,member_role) VALUES (%s,%s,%s,'t',%s,%s)",
            (aid, p.cid, role + aid[:6], kind, role))
    return aid, {"X-Orcha-Local-Actor": aid}


def watch(adapter, **extra):
    return {"kind": "watch", "watch": {"adapter": adapter, "interval_s": 300, "state_map": {"live": "live"}, **extra}}


def draft(step, *more, **extra):
    task = {"client_key": "w", "title": "Watch the store", "definition_of_done": "It is live",
            "outcomes": [{"name": "live", "kind": "success"}], "routes": [{"outcome": "live", "destination": "next"}],
            "step": step}
    return {"title": "Watch", "goal": "Watch", "idempotency_key": uid(), "semantics_version": 2,
            "tasks": [task, *more], **extra}


def mutation(w, **extra):
    return {"expected_revision": w["revision"], "idempotency_key": uid(), "reason": "", **extra}


async def watching(p, step=None, headers=None, **extra):
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows", draft(step or watch({"command": "status"}), **extra), 201, headers)
    return await p.call("POST", f"/api/workflows/{w['id']}/launch", mutation(w), headers=headers)


def one(query, *args):
    with db_cursor(readonly=True) as (_, cur):
        cur.execute(query, args)
        row = cur.fetchone()
        return dict(row) if row else None


def run(query, *args):
    with db_cursor() as (_, cur):
        cur.execute(query, args)


def says(monkeypatch, *states):
    """The adapter reports these states, one a reading (the last one repeats). Returns the calls."""
    calls = []

    def adapter(spec, cwd, secrets=()):
        calls.append(spec)
        state = states[min(len(calls), len(states)) - 1]
        return steps._error("Couldn't read the status.", "no network") if state == "error" else {"state": state, "summary": state}

    monkeypatch.setattr(steps, "run_adapter", adapter)
    return calls


def due(tid):
    run("UPDATE workflow_watch_state SET next_check_at=%s WHERE task_id=%s", sql.ts(sql.from_now(-1)), tid)


# ---- reading a store ----------------------------------------------------------------


@pytest.mark.asyncio
@pytest.mark.parametrize("by_hand", [False, True])
async def test_others_can_save_while_a_status_is_read(client, monkeypatch, by_hand):
    p = Project(client)
    w = await watching(p)
    tid, saved = w["tasks"][0]["id"], []

    def slow(*_a, **_k):
        def write():
            run("UPDATE containers SET name='Saved meanwhile' WHERE id=%s", p.cid)
            saved.append(True)
        other = threading.Thread(target=write)
        other.start()
        other.join(4)  # less than the lock's own wait: a held lock fails here
        assert saved, "the reading holds the database"
        return {"state": "in_review", "summary": "In review"}

    monkeypatch.setattr(steps, "run_adapter", slow)
    if by_hand:
        out = await p.call("POST", f"/api/workflows/{w['id']}/steps/{tid}/check-now")
        assert out["reading"]["state"] == "in_review" and out["outcome"] is None
    else:
        steps.driver_pass()
    assert saved and one("SELECT state FROM workflow_watch_observations WHERE task_id=%s", tid)["state"] == "in_review"


@pytest.mark.asyncio
async def test_a_step_settled_by_hand_during_a_reading_keeps_the_persons_answer(client, monkeypatch):
    p = Project(client)
    w = await watching(p)
    tid = w["tasks"][0]["id"]

    def meanwhile(*_a, **_k):
        with db_cursor() as (_, cur):
            from portal_backend.workflow_integration import IntegratedWorkflowHooks
            from portal_backend.workflow_service import WorkflowService

            svc = WorkflowService(cur, IntegratedWorkflowHooks())
            steps.check_watch(svc, svc.workflow(w["id"]), tid, manual_state="live", by={"alias": "Owner"})
        return {"state": "live"}

    monkeypatch.setattr(steps, "run_adapter", meanwhile)
    assert steps.take_reading(w["id"], tid)["outcome"] is None
    with db_cursor(readonly=True) as (_, cur):
        cur.execute("SELECT source FROM workflow_watch_observations WHERE task_id=%s", (tid,))
        assert [r["source"] for r in cur.fetchall()] == ["manual"]
    assert one("SELECT status FROM tasks WHERE id=%s", tid)["status"] == "completed"


@pytest.mark.asyncio
async def test_the_driver_reads_once_an_interval_and_not_in_a_paused_project(client, monkeypatch):
    p = Project(client)
    w = await watching(p)
    calls = says(monkeypatch, "in_review")
    run("UPDATE containers SET status='paused' WHERE id=%s", p.cid)
    steps.driver_pass()
    assert calls == []
    run("UPDATE containers SET status='active' WHERE id=%s", p.cid)
    steps.driver_pass()
    steps.driver_pass()
    assert len(calls) == 1
    due(w["tasks"][0]["id"])
    steps.driver_pass()
    assert len(calls) == 2


@pytest.mark.asyncio
async def test_a_reading_that_cannot_finish_its_step_waits_for_the_next_interval(client, monkeypatch):
    p = Project(client)
    w = await watching(p)
    tid = w["tasks"][0]["id"]
    calls = says(monkeypatch, "live")

    def refused(*_a, **_k):
        steps.conflict("blocked", "The workflow can't take this result now.")

    with monkeypatch.context() as m:
        m.setattr(steps, "finish", refused)
        steps.driver_pass()
        steps.driver_pass()
    assert len(calls) == 1  # not every two seconds
    state = one("SELECT attempts, last_state FROM workflow_watch_state WHERE task_id=%s", tid)
    assert (state["attempts"], state["last_state"]) == (1, "live")
    due(tid)
    steps.driver_pass()
    assert one("SELECT status FROM tasks WHERE id=%s", tid)["status"] == "completed"


@pytest.mark.asyncio
async def test_a_status_that_never_reads_asks_the_owner_at_the_time_limit(client, monkeypatch):
    p = Project(client)
    w = await watching(p, watch({"command": "status"}, timeout_h=1))
    tid = w["tasks"][0]["id"]
    calls = says(monkeypatch, "error")
    steps.driver_pass()
    view = (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]
    assert view["error"] and view["needs_owner"] is None
    run("UPDATE workflow_watch_state SET started_at=%s WHERE task_id=%s", sql.ts(sql.from_now(-7200)), tid)
    due(tid)
    steps.driver_pass()
    view = (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]
    assert "time limit" in view["needs_owner"]
    steps.driver_pass()
    assert len(calls) == 2  # it stopped reading
    asked = one("SELECT count(*) AS n FROM agent_events WHERE event_name='workflow_watch_needs_owner' AND target_id=%s", p.owner)
    assert asked["n"] == 1


@pytest.mark.asyncio
async def test_a_new_round_gets_its_own_time_limit_and_its_own_question(client, monkeypatch):
    p = Project(client)
    w = await watching(p, watch({"command": "status"}, timeout_h=1, owner_states=["unknown"]))
    tid = w["tasks"][0]["id"]
    says(monkeypatch, "unknown", "in_review", "in_review")
    steps.driver_pass()
    assert (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]["needs_owner"]
    run("UPDATE workflow_watch_state SET started_at=%s WHERE task_id=%s", sql.ts(sql.from_now(-7200)), tid)
    run("UPDATE tasks SET work_revision=work_revision+1 WHERE id=%s", tid)  # the loop came round again
    assert (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]["needs_owner"] is None
    for _ in range(2):
        steps.driver_pass()
        due(tid)
    assert (await p.call("GET", f"/api/workflows/{w['id']}"))["tasks"][0]["watch"]["needs_owner"] is None


def test_a_long_watch_and_a_large_answer_still_save():
    class Cursor:
        def execute(self, query, params):
            self.params = params

    cur = Cursor()
    steps._schedule(cur, {"id": "t", "work_revision": 1}, watch({}, backoff=4), 5000, "in_review")
    assert cur.params[3] == 5000
    assert json.loads(steps._data_json({"log": "x " * 30_000}))["truncated"]
    assert json.loads(steps._data_json({"version": "1.0.2"})) == {"version": "1.0.2"}


# ---- who gives a command ---------------------------------------------------------------


@pytest.mark.asyncio
async def test_only_a_project_owner_saves_or_starts_a_status_command(client):
    p = Project(client)
    member, as_member = person(p, "member")
    _, as_viewer = person(p, "viewer")
    url = f"/api/containers/{p.cid}/workflows"
    out = await p.call("POST", url, draft(watch({"command": "id"})), 403, as_member)
    assert out["detail"]["code"] == "command_owner_required"
    await p.call("POST", url, draft(watch({"command": "id"})), 403, as_viewer)
    # An agent's draft is saved in a person's name, so it brings no command either.
    run("INSERT INTO embodiment_tokens(run_token,agent_id,lane,kind) VALUES (%s,%s,'work','headless')", token := uid(), p.eng)
    out = await p.call("POST", url, {**draft(watch({"command": "id"})), "for_human_id": p.owner}, 403, {"X-Orcha-Run-Token": token})
    assert out["detail"]["code"] == "command_owner_required"
    # A web address is not a command.
    await p.call("POST", url, draft(watch({"http": "https://status.example/app"})), 201, as_member)

    release = {"key": "mobile_app_release", "idempotency_key": uid(), "params": {**PARAMS, "platforms": ["android"]},
               "roles": {"engineer": p.eng, "release": p.rel, "qa": p.qa}}
    out = await p.call("POST", f"{url}/from-template", release, 403, as_member)
    assert out["detail"]["code"] == "command_owner_required"
    # A rehearsal runs no command.
    await p.call("POST", f"{url}/from-template", {**release, "idempotency_key": uid(), "roles": {}, "dry_run": True}, headers=as_member)
    library = f"/api/containers/{p.cid}/workflow-templates"
    compiled = await p.call("POST", f"{library}/mobile_app_release/compile",
                            {k: release[k] for k in ("params", "roles")}, headers=as_member)
    assert [x["code"] for x in compiled["problems"]] == ["command_owner_required"] and not compiled["ready"]
    out = await p.call("POST", library, {"from_key": "mobile_app_release", "key": "ours"}, 403, as_member)
    assert out["detail"]["code"] == "command_owner_required"
    await p.call("POST", library, {"from_key": "mobile_app_release", "key": "ours"})
    plain = {"key": "plain", "name": "Plain", "stages": [{"key": "a", "title": "A", "steps": [
        {"client_key": "s", "title": "S", "definition_of_done": "d", "kind": "person"}]}]}
    await p.call("POST", library, {"template": plain}, headers=as_member)

    # A workflow an owner saved and handed to a member: starting it is the owner's too.
    w = await p.call("POST", url, draft(watch({"command": "id"})), 201)
    run("UPDATE workflows SET owner_human_id=%s WHERE id=%s", member, w["id"])
    out = await p.call("POST", f"/api/workflows/{w['id']}/launch", mutation(w), 403, as_member)
    assert out["detail"]["code"] == "command_owner_required"


@pytest.mark.asyncio
async def test_a_status_address_is_a_web_address(client, tmp_path):
    p = Project(client)
    local = tmp_path / "status.json"
    local.write_text('{"state": "live"}')
    out = await p.call("POST", f"/api/containers/{p.cid}/workflows", draft(watch({"http": local.as_uri()})), 422)
    assert out["detail"]["code"] == "watch_url"
    assert steps.run_adapter({"http": local.as_uri()}, None)["state"] == "error"


def test_a_status_command_does_not_see_the_portals_secrets(monkeypatch):
    monkeypatch.setenv("ORCHA_SECRET_KEY", "x")
    monkeypatch.setenv("ORCHA_GITHUB_PAT", "x")
    monkeypatch.setenv("SOME_API_KEY", "x")
    monkeypatch.setenv("ASC_KEY", "x")
    monkeypatch.setenv("ASC_KEY_ID", "x")
    monkeypatch.setenv("COMPATIBLE", "yes")
    env = steps.adapter_env(["ASC_KEY", "ORCHA_SECRET_KEY"])
    assert "PATH" in env and env["ASC_KEY"] == env["ASC_KEY_ID"] == "x" and env["COMPATIBLE"] == "yes"
    assert not {"ORCHA_SECRET_KEY", "ORCHA_GITHUB_PAT", "SOME_API_KEY"} & set(env)
    assert "ASC_KEY" not in steps.adapter_env()
    # The built-in release names the store key that its status scripts read.
    release = templates.mobile_app_release()
    assert all(s["secrets"] for s in templates.all_steps(release) if s["kind"] == "watch")


@pytest.mark.asyncio
async def test_only_the_steps_person_or_the_workflow_owner_settles_a_watch(client, monkeypatch):
    p = Project(client)
    theirs, as_theirs = person(p, "member")
    _, as_other = person(p, "member")
    w = await watching(p, {**watch({"command": "status"}), "person_id": theirs})
    url = f"/api/workflows/{w['id']}/steps/{w['tasks'][0]['id']}"
    calls = says(monkeypatch, "in_review")
    for path, body in (("check-now", None), ("resolve", {"state": "live"})):
        out = await p.call("POST", f"{url}/{path}", body, 403, as_other)
        assert out["detail"]["code"] == "person_step_owner"
    assert calls == []
    await p.call("POST", f"{url}/check-now", headers=as_theirs)
    await p.call("POST", f"{url}/resolve", {"state": "live"}, headers=as_theirs)


# ---- copies ------------------------------------------------------------------------------


GATE = {"client_key": "go", "title": "Go or no-go", "definition_of_done": "Decided",
        "outcomes": [{"name": "go", "kind": "success"}, {"name": "no_go", "kind": "failure"}],
        "routes": [{"outcome": "go", "destination": "next"}, {"outcome": "no_go", "destination": "stop"}],
        "step": {"kind": "gate"}}


@pytest.mark.asyncio
async def test_run_again_keeps_the_gate_and_the_step_it_guards(client):
    p = Project(client)
    body = {"title": "Ship", "goal": "Ship", "idempotency_key": uid(), "semantics_version": 2, "tasks": [
        GATE, {"client_key": "ship", "title": "Ship it", "definition_of_done": "Shipped", "assignee_id": p.rel,
               "depends_on": ["go"], "step": {"kind": "agent", "irreversible": True}}]}
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows", body, 201)
    run("UPDATE workflows SET status='completed' WHERE id=%s", w["id"])
    copy = await p.call("POST", f"/api/workflows/{w['id']}/run_again", mutation(w))
    tasks = by_key(copy)
    assert copy["id"] != w["id"] and tasks["go"]["step"]["kind"] == "gate" and tasks["ship"]["step"]["irreversible"]
    started = await p.call("POST", f"/api/workflows/{copy['id']}/launch", mutation(copy))
    ship = by_key(started)["ship"]
    assert not ship["can_start"] and "gate_required" in {b["code"] for b in ship["blockers"]}


@pytest.mark.asyncio
async def test_a_release_runs_again_from_its_template_with_a_new_version(client):
    p = Project(client)
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows/from-template", {
        "key": "mobile_app_release", "params": {**PARAMS, "platforms": ["android"]}, "start": False,
        "roles": {"engineer": p.eng, "release": p.rel, "qa": p.qa}, "idempotency_key": uid()})
    run("UPDATE workflows SET status='completed' WHERE id=%s", w["id"])
    out = await p.call("POST", f"/api/workflows/{w['id']}/run_again", mutation(w), 409)
    assert out["detail"]["code"] == "run_again_from_template"


# ---- Autonomy and Send to QA -----------------------------------------------------------------


@pytest.mark.asyncio
async def test_with_autonomy_on_qa_runs_once_and_the_gate_still_waits_for_a_person(client):
    from test_qa_handoff_workflow import end, line, session
    from test_workflow_local_launch import Project as Local

    p = Local(client)
    with db_cursor() as (_, cur):
        project_defaults.save(cur, p.cid, p.owner, autonomy="on", send_to_qa="on", max_failed_qa_rounds=3)
    await p.call("PUT", f"/api/containers/{p.cid}/qa/settings", {"actor_agent_id": p.owner, "agent_id": p.bob})
    outcome = [{"name": "pass", "kind": "success"}, {"name": "fail", "kind": "failure"}]
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows", {
        "title": "Release", "goal": "Release", "idempotency_key": uid(), "semantics_version": 2, "tasks": [
            {"client_key": "build", "title": "Build", "definition_of_done": "- The total is right", "assignee_id": p.ann,
             "step": {"kind": "agent"}},
            {"client_key": "check", "title": "Check", "definition_of_done": "- The total is right", "assignee_id": p.bob,
             "depends_on": ["build"], "outcomes": outcome, "qa": {"kind": "check", "platform": "web"},
             "routes": [{"outcome": "pass", "destination": "next"}, {"outcome": "fail", "destination": "ask_owner"}],
             "step": {"kind": "qa"}},
            {**GATE, "depends_on": ["check"]},
            {"client_key": "ship", "title": "Ship it", "definition_of_done": "Shipped", "assignee_id": p.ann,
             "depends_on": ["go"], "step": {"kind": "agent", "irreversible": True}}]}, 201)
    p.wid = w["id"]
    await p.call("POST", f"/api/workflows/{p.wid}/launch", p.mutation(w))
    p.tasks = {t["step"]["key"]: t["id"] for t in w["tasks"]}

    async def work(aid, key):
        reserved = await p.reserve(aid, key)
        return {**reserved, "token": (await p.activate(aid, reserved))["run_token"]}

    async def done(aid, key, turn):
        r = await client.post(f"/api/tasks/{p.tasks[key]}/done", json={"agent_id": aid, "result": f"{key} finished"},
                              headers={"X-Orcha-Run-Token": turn["token"]})
        assert r.status_code == 200, r.text
        await stopped(p, aid, turn)

    def requests():
        with db_cursor(readonly=True) as (_, cur):
            cur.execute("SELECT * FROM qa_requests WHERE container_id=%s", (p.cid,))
            return [dict(r) for r in cur.fetchall()]

    turn = await work(p.ann, "build")
    await done(p.ann, "build", turn)
    assert requests() == []  # the workflow's own QA step tests this work, so the project setting starts none
    assert by_key(await p.detail(p.wid))["build"]["status"] == "completed"

    turn = await work(p.bob, "check")
    assert len(requests()) == 1
    s = await session(p, {"id": str(requests()[0]["id"])})
    await line(p, s["id"])
    await end(p, s["id"])
    await done(p.bob, "check", turn)
    now = by_key(await p.detail(p.wid))
    assert now["check"]["status"] == "completed" and len(requests()) == 1

    # Nobody but a person passes the gate, whatever Autonomy says.
    assert now["go"]["status"] == "ready" and not now["ship"]["can_start"]
    run("INSERT INTO embodiment_tokens(run_token,agent_id,lane,kind) VALUES (%s,%s,'work','headless')", "gate-token", p.ann)
    for path, body in ((f"/api/workflows/{p.wid}/steps/{p.tasks['go']}/decide", {"choice": "go"}),
                       (f"/api/tasks/{p.tasks['go']}/done", {"agent_id": p.ann, "result": "go"}),
                       (f"/api/tasks/{p.tasks['go']}/verify", {"actor_agent_id": p.ann, "approve": True})):
        r = await client.post(path, json=body, headers={"X-Orcha-Run-Token": "gate-token"})
        assert r.status_code >= 400, (path, r.text)
    assert by_key(await p.detail(p.wid))["go"]["status"] == "ready"
    await p.call("POST", f"/api/workflows/{p.wid}/steps/{p.tasks['go']}/decide", {"choice": "go"})
    assert by_key(await p.detail(p.wid))["ship"]["can_start"]


@pytest.mark.asyncio
async def test_a_person_step_is_prepared_without_an_agent(client):
    p = Project(client)
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows", {
        "title": "Go", "goal": "Go", "idempotency_key": uid(), "semantics_version": 2, "tasks": [GATE]}, 201)
    task = w["tasks"][0]
    run("UPDATE tasks SET preparation_state='draft' WHERE id=%s", task["id"])
    out = await p.call("POST", f"/api/tasks/{task['id']}/prepare", mutation(w, expected_work_revision=task["work_revision"]))
    assert out["tasks"][0]["preparation_state"] == "prepared"


SHIP = {"client_key": "ship", "title": "Ship it", "definition_of_done": "Shipped", "depends_on": ["go"],
        "step": {"kind": "agent", "irreversible": True}}


@pytest.mark.asyncio
async def test_no_ordinary_task_action_passes_a_gate(client):
    """The phone apps and the task page have assign, outside result and accept, not the gate's own decision."""
    from portal_backend.workflow_integration import IntegratedWorkflowHooks
    from portal_backend.workflow_service import WorkflowActor, WorkflowService

    p = Project(client)
    _, member = person(p, "member")
    w = await p.call("POST", f"/api/containers/{p.cid}/workflows", {
        "title": "Go", "goal": "Go", "idempotency_key": uid(), "semantics_version": 2,
        "tasks": [GATE, {**SHIP, "assignee_id": p.eng}]}, 201)
    w = await p.call("POST", f"/api/workflows/{w['id']}/launch", mutation(w))
    wid, go = w["id"], by_key(w)["go"]
    assert go["display_state"]["label"] == "Waiting for a go or no-go"
    assert [b["code"] for b in go["blockers"]] == ["no_worker_step"]  # not "Choose an available assignee."

    await p.call("POST", f"/api/tasks/{go['id']}/assign", {"agent_id": p.eng, "actor_agent_id": p.owner}, 422)
    run("INSERT INTO agent_tasks(agent_id,task_id,assignment_status) VALUES (%s,%s,'assigned')", p.eng, go["id"])
    assert not by_key(await p.call("GET", f"/api/workflows/{wid}"))["go"]["can_start"]  # no turn, however it got there

    await p.call("POST", f"/api/tasks/{go['id']}/external-result", mutation(
        w, expected_work_revision=go["work_revision"],
        evidence={"narrative": "Looks fine", "task_revisions": {}, "evidence_sets": []}))
    with db_cursor() as (_, cur):
        WorkflowService(cur, IntegratedWorkflowHooks()).reserve_turn(go["id"], WorkflowActor(p.owner, True))

    async def accept(headers, expect):
        w = await p.call("GET", f"/api/workflows/{wid}", headers=headers)
        task = by_key(w)["go"]
        may = next(a for a in task["available_actions"] if a["action"] == "accept")
        with db_cursor() as (_, cur):
            sid = one("SELECT current_evidence_set_id AS id FROM workflow_executions WHERE task_id=%s", go["id"])["id"]
            items = steps._evidence_items(cur, str(sid))
        await p.call("POST", f"/api/tasks/{go['id']}/accept", mutation(
            w, expected_work_revision=task["work_revision"],
            evidence={"evidence_set_id": str(sid), "items": items}), expect, headers)
        return may

    may = await accept(member, 403)
    assert not may["enabled"] and may["reason"] == "workflow_owner_required"
    assert (await accept(p.headers, 200))["enabled"]
    after = by_key(await p.call("GET", f"/api/workflows/{wid}"))
    assert after["go"]["awaiting_loop_decision"] == "missing_outcome"  # accepted is not "go": the owner still chooses
    assert not after["ship"]["can_start"]


@pytest.mark.asyncio
async def test_a_workers_run_cannot_name_a_person_to_act_as_one(client):
    p = Project(client)
    run("INSERT INTO embodiment_tokens(run_token,agent_id,lane,kind) VALUES (%s,%s,'work','headless')", token := uid(), p.eng)
    library, flows = f"/api/containers/{p.cid}/workflow-templates", f"/api/containers/{p.cid}/workflows"
    plain = {"key": "plain", "name": "Plain", "stages": [{"key": "a", "title": "A", "steps": [
        {"client_key": "s", "title": "S", "definition_of_done": "d", "kind": "person"}]}]}
    await p.call("POST", library, {"template": plain})
    w = await p.call("POST", flows, {"title": "Go", "goal": "Go", "idempotency_key": uid(), "semantics_version": 2, "tasks": [GATE]}, 201)
    w = await p.call("POST", f"/api/workflows/{w['id']}/launch", mutation(w))
    step = f"/api/workflows/{w['id']}/steps/{w['tasks'][0]['id']}"
    both = {**p.headers, "X-Orcha-Run-Token": token}
    for method, url, body in (
        ("POST", library, {"template": {**plain, "name": "Changed"}}),
        ("POST", f"{flows}/from-template", {"key": "plain", "idempotency_key": uid()}),
        ("DELETE", f"{library}/plain", None),
        ("GET", f"{library}/mobile_app_release/inventory", None),
        ("POST", f"/api/workflows/{w['id']}/snooze", {"days": 1}),
        ("POST", f"/api/workflows/{w['id']}/close", {}),
        ("POST", f"{step}/decide", {"choice": "go"}),
        ("POST", f"{step}/check-now", None),
        ("POST", f"{step}/resolve", {"state": "live"}),
    ):
        r = await client.request(method, url, json=body, headers=both)
        assert r.status_code == 403, (method, url, r.text)
    assert (await p.call("GET", library))["templates"][-1]["name"] == "Plain"

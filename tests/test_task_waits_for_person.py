"""The "Blocked" group: `waits_for_person` on every task row (portal_backend/task_waits.py)."""

import pytest


@pytest.fixture
async def team(client, container, make_agent, work_headers):
    human = (await make_agent("Hussein", kind="human"))["agent_id"]
    dev = (await make_agent("Dev"))["agent_id"]
    return {"cid": container["id"], "human": human, "dev": dev, "client": client, "lane": work_headers}


async def make(team, autonomy="off"):
    r = await team["client"].post(f"/api/containers/{team['cid']}/tasks", json={
        "title": "Add export", "definition_of_done": "- It works", "created_by_agent_id": team["human"], "assignee_alias": "Dev"})
    assert r.status_code == 201, r.text
    tid = r.json()["task_id"]
    if autonomy == "on":
        r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={"actor_agent_id": team["human"], "autonomy": "on"})
        assert r.status_code == 200, r.text
    return tid


async def post(team, tid, who, body, status=201, **more):
    head = await team["lane"](team[who]) if who == "dev" else {}
    r = await team["client"].post(f"/api/tasks/{tid}/messages", headers=head, json={"author_agent_id": team[who], "body": body, **more})
    assert r.status_code == status, r.text


async def waits(team, tid):
    """The same value on the task list and on the snapshot."""
    c, cid = team["client"], team["cid"]
    rows = [next(t for t in (await c.get(url)).json()["tasks"] if t["id"] == tid)
            for url in (f"/api/containers/{cid}/tasks", f"/api/containers/{cid}")]
    assert rows[0]["waits_for_person"] == rows[1]["waits_for_person"]
    assert "open_question" not in rows[0] and "open_person_request" not in rows[0]
    return rows[0]["waits_for_person"]


async def test_a_plan_blocks_until_it_is_approved(team):
    tid = await make(team)
    assert await waits(team, tid) is None
    await post(team, tid, "dev", "Plan: write export.py")
    out = await waits(team, tid)
    assert out["reason"] == "plan" and "export.py" in out["text"] and out["since"]
    r = await team["client"].post("/api/decisions", json={"subject_type": "plan_approval", "subject_id": tid, "decision": "approve",
                                                          "actor_agent_id": team["human"], "container_id": team["cid"]})
    assert r.status_code in (200, 201), r.text
    assert await waits(team, tid) is None


@pytest.mark.parametrize("autonomy", ["off", "on"])
async def test_a_question_blocks_until_a_person_writes(team, db, autonomy):
    tid = await make(team, autonomy)
    if autonomy == "off":  # past its plan
        db.execute("INSERT INTO decisions (container_id, subject_type, subject_id, decision, actor_agent_id) VALUES (%s,'plan_approval',%s,'approve',%s)",
                   (team["cid"], tid, team["human"]))
    await post(team, tid, "dev", "Half done")
    assert await waits(team, tid) is None  # an update asks nothing
    await post(team, tid, "dev", "Comma or semicolon?", asks_person=True)
    await post(team, tid, "dev", "I go on with the header")
    out = await waits(team, tid)
    assert (out["reason"], out["text"]) == ("question", "Comma or semicolon?") and out["message_id"]
    await post(team, tid, "human", "Semicolon")
    assert await waits(team, tid) is None
    await post(team, tid, "dev", "And the encoding?", asks_person=True)
    assert (await waits(team, tid))["text"] == "And the encoding?"
    await post(team, tid, "dev", "Found it in the readme: UTF-8", asks_person=False)
    assert await waits(team, tid) is None


@pytest.mark.parametrize("asked", ["post", "request", "answered", "taken_back", None])
async def test_turning_autonomy_on_does_not_answer_an_open_question(team, db, asked):
    tid = await make(team)
    await post(team, tid, "dev", "Plan: write export.py")
    if asked == "request":
        db.execute("INSERT INTO requests (container_id, requester_id, target_id, type, payload, status, originating_task_id) "
                   "VALUES (%s,%s,%s,'info','Comma or semicolon?','open',%s)", (team["cid"], team["dev"], team["human"], tid))
    elif asked:
        await post(team, tid, "dev", "Comma or semicolon?", asks_person=True)
    if asked == "answered":
        await post(team, tid, "human", "Semicolon")
    if asked == "taken_back":
        await post(team, tid, "dev", "Found it: semicolon", asks_person=False)
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={"actor_agent_id": team["human"], "autonomy": "on"})
    assert r.status_code == 200, r.text
    line = db.execute("SELECT body FROM task_messages WHERE task_id=%s AND body LIKE '[Autonomy is on]%%'", (tid,))[0]["body"]
    still_open = asked in ("post", "request")
    assert ("question to a person is still open" in line) is still_open
    assert ("go on with the work." in line) is not still_open
    out = await waits(team, tid)
    assert (out and out["reason"]) == ("question" if still_open else None)


async def test_only_an_agent_asks_a_person(team):
    tid = await make(team)
    await post(team, tid, "human", "Why?", 422, asks_person=True)


async def test_a_stop_blocks_and_ordinary_verification_does_not(team):
    stopped, plain = await make(team, "on"), await make(team)
    r = await team["client"].post(f"/api/tasks/{stopped}/needs-person", headers=await team["lane"](team["dev"]),
                                  json={"agent_id": team["dev"], "reason": "No access to the server"})
    assert r.status_code == 200, r.text
    out = await waits(team, stopped)
    assert out["reason"] == "qa_stopped" and "No access" in out["text"]
    await post(team, stopped, "human", "Access is there now")
    assert await waits(team, stopped) is None
    r = await team["client"].post(f"/api/tasks/{plain}/done", headers=await team["lane"](team["dev"]), json={"agent_id": team["dev"], "result": "Done"})
    assert r.status_code == 200 and await waits(team, plain) is None

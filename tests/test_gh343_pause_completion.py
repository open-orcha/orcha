"""GH #343: a task with Autonomy on and no QA of its own completes by itself on /done, a workflow step
when its worker stopped. Paused, both wait: the result is saved and the resume completes the task."""

import pytest
from fastapi import HTTPException

from portal_backend import pause_completion
from portal_backend.database import db_cursor
from test_gh343_pause_autonomy import paused, resumed
from test_gh343_task_pause import candidate, pause, resume
from test_project_task_defaults import (  # noqa: F401 (fixtures)
    both_on, done, inline, judge, make, messages, newest, row, team,
)
from test_workflow_workers import activate_turn, turn  # noqa: F401 (fixture)

HELD = "[Paused] The work is finished. This task completes when a person resumes it."


async def alone(team, db, **body):
    """A started task with Autonomy on from before Send to QA came with it."""
    tid = await make(team, **body)
    db.execute("UPDATE tasks SET autonomy='on', status='in_progress' WHERE id=%s", (tid,))
    return tid


async def say(team, tid, body="Use semicolons, please."):
    r = await team["client"].post(f"/api/tasks/{tid}/messages", json={"author_agent_id": team["human"], "body": body})
    assert r.status_code in (200, 201), r.text


# ---------------------------------------------------------------- an ordinary task

async def test_finished_work_completes_the_task_on_the_resume_and_not_before(team, db):
    tid = await alone(team, db)
    later = await make(team, title="Later", assignee_alias="Other", depends_on=[tid])
    await paused(team, tid)
    out = await done(team, tid)
    assert (out["status"], out["waits_for"]) == ("needs_verification", "resume")
    assert row(db, tid)["status"] == "needs_verification" and row(db, later)["status"] == "pending"
    assert HELD in messages(db, tid)
    ready = "SELECT 1 FROM agent_events WHERE event_key=%s AND event_name='task_ready'"
    assert db.execute(ready, (team["other"],)) == []
    assert (await resumed(team, tid))["woken_agent_ids"] == []  # nothing is left to do
    assert row(db, tid)["status"] == "completed" and row(db, later)["status"] == "ready"
    assert len(db.execute(ready, (team["other"],))) == 1
    said = db.execute("SELECT actor_id, permission_source FROM task_approval_records WHERE task_id=%s AND phase='completion'", (tid,))
    assert [(str(r["actor_id"]), r["permission_source"]) for r in said] == [(team["dev"], "task_autonomy")]


async def test_without_a_pause_it_completes_at_once(team, db):
    tid = await alone(team, db)
    await paused(team, tid)
    await resumed(team, tid)
    assert (await done(team, tid))["status"] == "completed"


async def test_words_written_during_the_pause_come_before_the_finish(team, db, client):
    tid = await alone(team, db)
    await paused(team, tid)
    await say(team, tid)
    await done(team, tid)
    assert (await resumed(team, tid))["woken_agent_ids"] == [team["dev"]]
    assert row(db, tid)["status"] == "in_progress"
    assert (await candidate(client, team["cid"], team["dev"]))["should_wake"]
    assert (await done(team, tid))["status"] == "completed"


async def test_a_task_whose_autonomy_went_off_during_the_pause_is_a_persons_to_verify(team, db):
    tid = await alone(team, db)
    await paused(team, tid)
    await done(team, tid)
    r = await team["client"].put(f"/api/tasks/{tid}/autonomy", json={"actor_agent_id": team["human"], "autonomy": "off"})
    assert r.status_code == 200, r.text
    await resumed(team, tid)
    assert row(db, tid)["status"] == "needs_verification" and any("[Needs a person]" in m for m in messages(db, tid))


async def test_work_handed_in_for_a_person_does_not_complete_on_a_resume(team, db):
    """Autonomy went on after the work was handed in: a person was asked, and nothing waited."""
    tid = await make(team)
    await done(team, tid)
    db.execute("UPDATE tasks SET autonomy='on' WHERE id=%s", (tid,))
    await paused(team, tid)
    await resumed(team, tid)
    assert row(db, tid)["status"] == "needs_verification"


@pytest.mark.parametrize("approve", [True, False])
async def test_a_person_can_decide_during_the_pause(team, db, approve):
    tid = await alone(team, db)
    await paused(team, tid)
    await done(team, tid)
    r = await team["client"].post(f"/api/tasks/{tid}/verify", json={"actor_agent_id": team["human"], "approve": approve, "feedback": "Redo"})
    assert r.status_code == 200, r.text
    await resumed(team, tid)
    assert row(db, tid)["status"] == ("completed" if approve else "in_progress")
    if not approve:  # the old wait is over: the next finish stands for itself
        await paused(team, tid)
        await resumed(team, tid)
        assert row(db, tid)["status"] == "in_progress"
        assert (await done(team, tid))["status"] == "completed"


async def test_the_projects_qa_trigger_still_starts_once(team, db):
    r = await team["client"].put(f"/api/containers/{team['cid']}/qa/settings", json={"actor_agent_id": team["human"], "trigger": "always"})
    assert r.status_code == 200, r.text
    usual, tid = await alone(team, db, title="Usual"), await alone(team, db)
    await done(team, usual)
    await paused(team, tid)
    await done(team, tid)
    assert newest(db, usual) and newest(db, tid) is None
    await resumed(team, tid)
    assert row(db, tid)["status"] == "completed" and newest(db, tid)["origin"] == newest(db, usual)["origin"]


async def test_a_refused_finish_leaves_the_task_to_a_person_and_the_resume_holds(team, db):
    tid = await alone(team, db)
    await paused(team, tid)
    await done(team, tid)
    db.execute("DELETE FROM agent_tasks WHERE task_id=%s", (tid,))  # nobody is assigned any more, so nobody can finish it
    await resumed(team, tid)
    after = row(db, tid)
    assert after["status"] == "needs_verification" and after["paused_at"] is None
    assert any("could not complete by itself" in m for m in messages(db, tid))


async def test_a_paused_qa_task_gives_its_result_back_and_completes_on_its_resume(team, db):
    """A pause holds only its own task: the work that QA tested goes on."""
    await both_on(team)
    tid = await make(team)
    await done(team, tid)
    qa_task = str(newest(db, tid)["qa_task_id"])
    await paused(team, qa_task)
    await judge(team, db, tid)
    assert row(db, tid)["status"] == "completed" and row(db, qa_task)["status"] == "needs_verification"
    await resumed(team, qa_task)
    assert row(db, qa_task)["status"] == "completed" and len(db.execute("SELECT id FROM qa_requests")) == 1


# ---------------------------------------------------------------- a workflow step

@pytest.fixture
def step(turn, client, db):  # noqa: F811
    token = activate_turn(turn)["run_token"]
    db.execute("UPDATE tasks SET autonomy='on', autonomy_revision=2 WHERE id=%s", (turn["tid"],))

    class Step:
        tid = turn["tid"]

        async def done(self):
            r = await client.post(f"/api/tasks/{self.tid}/done", json={"agent_id": turn["aid"], "result": "Saved"},
                                  headers={"X-Orcha-Run-Token": token})
            assert r.status_code == 200 and r.json()["status"] == "needs_verification", r.text

        async def stops(self):
            run = turn["launch"]["run_id"]
            r = await client.post(f"/api/runs/{run}/finish", json={"status": "exited", "exit_code": 0, "output": "ok", "diff": ""})
            assert r.status_code == 200, r.text
            r = await client.post(f"/api/agents/{turn['aid']}/runs/{run}/confirm-stopped", json={"generation": 1})
            assert r.status_code == 200, r.text

        async def pause(self):
            assert (await pause(client, self.tid, turn["human"])).status_code == 200

        async def resume(self):
            r = await resume(client, self.tid, turn["human"])
            assert r.status_code == 200 and r.json()["changed"], r.text
            return r.json()

        def status(self):
            return row(db, self.tid)["status"]

        def accepted_by(self):
            return [r["actor_kind"] for r in db.execute("SELECT actor_kind FROM workflow_task_acceptances WHERE task_id=%s", (self.tid,))]

    return Step()


@pytest.mark.parametrize("when", ["before /done", "between /done and the stop"])
async def test_a_step_completes_on_the_resume_and_not_before(step, db, when):
    if when == "before /done":
        await step.pause()
    await step.done()
    if when != "before /done":
        await step.pause()
    await step.stops()
    await step.stops()  # the notifier may report the same stop again
    assert step.status() == "needs_verification" and step.accepted_by() == []
    assert messages(db, step.tid).count(HELD) == 1
    assert (await step.resume())["woken_agent_ids"] == []
    assert step.status() == "completed" and step.accepted_by() == ["ai"]


async def test_a_step_resumed_before_its_worker_stopped_completes_at_the_stop(step):
    await step.pause()
    await step.done()
    await step.resume()
    assert step.status() == "needs_verification"
    await step.stops()
    assert step.status() == "completed" and step.accepted_by() == ["ai"]


async def test_a_workflow_pause_and_resume_hold_and_complete_its_step(step, turn, db):  # noqa: F811
    from portal_backend.workflow_integration import IntegratedWorkflowHooks
    from portal_backend.workflow_service import WorkflowActor, WorkflowService

    def workflow(operation):
        with db_cursor() as (_, cur):
            svc = WorkflowService(cur, IntegratedWorkflowHooks())
            cid = str(svc.workflow(turn["wid"])["container_id"])
            svc.mutate(cid, WorkflowActor(turn["human"], True), operation,
                       {"expected_revision": svc.workflow(turn["wid"])["revision"], "idempotency_key": operation}, wid=turn["wid"])

    await step.done()
    workflow("pause")
    await step.stops()
    assert step.status() == "needs_verification"
    workflow("resume")
    assert step.status() == "completed" and step.accepted_by() == ["ai"]


async def test_words_written_on_a_paused_step_leave_it_to_a_person(step, turn, client, db):  # noqa: F811
    await step.pause()
    await step.done()
    await step.stops()
    r = await client.post(f"/api/tasks/{step.tid}/messages", json={"author_agent_id": turn["human"], "body": "Wait, check the header"})
    assert r.status_code in (200, 201), r.text
    await step.resume()
    assert step.status() == "needs_verification" and step.accepted_by() == []
    assert any(m.startswith("[Needs a person] A person wrote") for m in messages(db, step.tid))


async def test_a_step_paused_again_right_after_the_resume_goes_on_waiting(step, turn, db, monkeypatch):  # noqa: F811
    from portal_backend import task_pause

    await step.pause()
    await step.done()
    await step.stops()
    real = pause_completion.accept_step

    def late(tid):
        monkeypatch.undo()
        with db_cursor() as (_, cur):
            cur.execute("SELECT * FROM tasks WHERE id=%s", (tid,))
            task_pause.pause_task(cur, dict(cur.fetchone()), turn["human"])
        return real(tid)

    monkeypatch.setattr(pause_completion, "accept_step", late)
    await step.resume()
    assert step.status() == "needs_verification"
    await step.resume()
    assert step.status() == "completed"


async def test_an_agent_cannot_accept_a_paused_step(step, turn, db):  # noqa: F811
    from portal_backend.workflow_evidence_service import evidence_reference
    from portal_backend.workflow_integration import IntegratedWorkflowHooks
    from portal_backend.workflow_service import WorkflowActor, WorkflowService

    await step.pause()
    await step.done()
    await step.stops()
    with db_cursor() as (_, cur), pytest.raises(HTTPException) as refused:
        svc = WorkflowService(cur, IntegratedWorkflowHooks())
        cur.execute("SELECT current_evidence_set_id AS e FROM workflow_executions WHERE task_id=%s", (step.tid,))
        svc.accept_task(step.tid, WorkflowActor(turn["aid"], True, True), evidence_reference(cur, cur.fetchone()["e"]),
                        expected_revision=svc.workflow(turn["wid"])["revision"], expected_work_revision=1, idempotency_key="by-hand")
    assert refused.value.detail["code"] == "task_paused"

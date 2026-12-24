"""Finished work of a paused task waits for the resume (GH #343).

A task with Autonomy on completes by itself: an ordinary task without QA of its own on `/done`, a
workflow step when its worker stopped. While a person has it paused neither happens. The result is
saved, the task stays at needs_verification, and the resume completes it. What a person wrote
during the pause comes first: no agent has read it yet. A person can still verify the task at any
time.

The task events `completion_waits_for_resume` and `completion_wait_over` say what waits. A task that
only sits at needs_verification with Autonomy on (switched on after the work was handed in) waits
for a person and never completes here.
"""

import logging
from typing import Any, Optional

from fastapi import HTTPException

from portal_backend import qa_store as qs, sql, task_pause
from portal_backend.agent_status import log_event, recompute_agent_status
from portal_backend.database import db_cursor

logger = logging.getLogger(__name__)

WAITS, WAIT_OVER = "completion_waits_for_resume", "completion_wait_over"
#: What `resumed` did with work that waited.
COMPLETED, REOPENED, ACCEPT_STEP = "completed", "reopened", "accept_step"


def _task(cur, tid: str) -> Optional[dict]:
    cur.execute("SELECT * FROM tasks WHERE id=%s" + sql.for_update(), (tid,))
    row = cur.fetchone()
    return dict(row) if row else None


def _say(cur, task: dict, body: str) -> None:
    from portal_backend import hands_free

    hands_free._say(cur, task, body)


def _waiting(cur, tid: str) -> Optional[dict]:
    """What the newest wait says, or None when it is over."""
    cur.execute("""SELECT event_type, detail FROM events WHERE entity_type='task' AND entity_id=%s
                      AND event_type IN (%s,%s) ORDER BY created_at DESC, id DESC LIMIT 1""", (tid, WAITS, WAIT_OVER))
    row = cur.fetchone()
    return (qs._json(row["detail"], None) or {}) if row and row["event_type"] == WAITS else None


def is_held(cur, tid: str) -> bool:
    """A person has this task paused. Locks the task: a pause cannot come in before the caller commits."""
    return task_pause.holds(_task(cur, tid))


def wait(cur, task: dict, agent_id: str) -> None:
    """The work is finished and saved: it completes on the resume."""
    tid = str(task["id"])
    detail = {"agent_id": str(agent_id), "work_revision": task["work_revision"], "autonomy_revision": task["autonomy_revision"]}
    if _waiting(cur, tid) == detail:
        return
    log_event(cur, str(task["container_id"]), "system", None, "task", tid, WAITS, detail)
    _say(cur, task, "[Paused] The work is finished. This task completes when a person resumes it.")


def resumed(cur, tid: str, paused_at: Any) -> Optional[str]:
    """In the transaction of a resume: complete the work that waited, or give it back when a person
    wrote during the pause. `ACCEPT_STEP` = the caller accepts the step after its commit."""
    from portal_backend import hands_free

    waited = _waiting(cur, tid)
    task = _task(cur, tid)
    if waited is None or not task:
        return None
    log_event(cur, str(task["container_id"]), "system", None, "task", tid, WAIT_OVER, {"status": task["status"]})
    if task["status"] != "needs_verification":
        return None  # a person decided in the meantime
    if (task["autonomy"] != "on" or task["autonomy_revision"] != waited["autonomy_revision"]
            or task["work_revision"] != waited["work_revision"] or hands_free.is_hands_free(task)):
        _say(cur, task, "[Needs a person] The task's Autonomy changed while it was paused. Its work is ready for a person to verify.")
        return None
    step = bool(task["workflow_id"])
    if _person_wrote(cur, tid, paused_at):
        if step:
            _say(cur, task, "[Needs a person] A person wrote on this task while it was paused. Approve the work, or send it back.")
            return None
        _back_to_work(cur, task)
        return REOPENED
    if step:
        return ACCEPT_STEP
    try:
        _complete(cur, task, waited["agent_id"])
    except HTTPException as refused:
        _refused(cur, task, refused)
        return None
    return COMPLETED


def _person_wrote(cur, tid: str, since: Any) -> bool:
    cur.execute("""SELECT 1 AS hit FROM task_messages m JOIN agents a ON a.id=m.author_id
                    WHERE m.task_id=%s AND a.kind='human' AND m.created_at >= %s LIMIT 1""", (tid, since))
    return cur.fetchone() is not None


def _back_to_work(cur, task: dict) -> None:
    tid = str(task["id"])
    cur.execute("UPDATE tasks SET status='in_progress' WHERE id=%s", (tid,))
    cur.execute("UPDATE agent_tasks SET assignment_status='working' WHERE task_id=%s AND assignment_status='done' RETURNING agent_id", (tid,))
    for row in cur.fetchall():
        recompute_agent_status(cur, str(row["agent_id"]))
    log_event(cur, str(task["container_id"]), "system", None, "task", tid, "status_changed",
              {"to": "in_progress", "reason": "person_wrote_during_pause"})
    _say(cur, task, "[Back to work] A person wrote on this task while it was paused. The agent reads that first.")


def _complete(cur, task: dict, agent_id: str) -> None:
    """What `/done` does for this task when it is not paused."""
    from portal_backend.task_approval_policy import ApprovalPhase
    from portal_backend.task_autonomy_service import completion_submission, record_approval, task_completion_blockers
    from portal_backend.task_completion_support import _complete_and_unblock

    tid, cid = str(task["id"]), str(task["container_id"])
    blockers = [b for b in task_completion_blockers(task) if b != "task_not_in_progress"]  # it was, when the work came in
    record_approval(cur, task, agent_id, ApprovalPhase.COMPLETION, completion_submission(task), blockers=blockers,
                    permission_source="task_autonomy")
    unblocked = _complete_and_unblock(cur, cid, tid)
    recompute_agent_status(cur, agent_id)
    log_event(cur, cid, "ai", agent_id, "task", tid, "status_changed",
              {"to": "completed", "task_autonomy": "on", "autonomy_revision": task["autonomy_revision"], "auto_completed": True,
               "waited_for": "resume", "unblocked": unblocked})
    _say(cur, task, "[Completed] A person resumed this task and its work was finished.")


def _refused(cur, task: dict, refused: HTTPException) -> None:
    why = refused.detail.get("message") if isinstance(refused.detail, dict) else str(refused.detail)
    _say(cur, task, f"[Needs a person] The finished work could not complete by itself: {why} A person verifies it.")


# ---------------------------------------------------------------- a workflow step

def finish_step(cur, svc, workflow: dict, task: dict, execution: dict) -> Optional[dict]:
    """A step with Autonomy on completes once its worker stopped and its evidence is saved. Returns the
    workflow then, else None: a person decides, or the step is paused and waits. The caller holds the
    workflow and task locks."""
    from portal_backend.workflow_evidence_service import evidence_reference
    from portal_backend.workflow_service import WorkflowActor

    tid, claimant = str(task["id"]), str(execution["claimant_id"])
    cur.execute("""SELECT id FROM workflow_review_handoffs
        WHERE (source_task_id=%s AND source_work_revision=%s)
           OR (review_task_id=%s AND review_work_revision=%s)
           OR ((source_task_id=%s OR review_task_id=%s) AND phase='cancelled')
        LIMIT 1""", (tid, task["work_revision"], tid, task["work_revision"], tid, tid))
    if (cur.fetchone() is not None or task["status"] != "needs_verification" or task.get("autonomy") != "on"
            or execution["evidence_state"] != "saved" or not execution["current_evidence_set_id"]):
        return None
    if task_pause.holds(task):
        wait(cur, task, claimant)
        return None
    return svc.accept_task(
        tid,
        WorkflowActor(claimant, True, True),
        evidence_reference(cur, execution["current_evidence_set_id"]),
        expected_revision=workflow["revision"],
        expected_work_revision=task["work_revision"],
        idempotency_key=f"auto-accept:{execution['id']}:{execution['generation']}",
    )


def accept_step(tid: str) -> bool:
    """After the commit of a resume: accept the step that waited. Never raises; a refusal leaves the step
    to a person."""
    from portal_backend.workflow_integration import IntegratedWorkflowHooks
    from portal_backend.workflow_service import WorkflowService

    try:
        with db_cursor() as (_, cur):
            cur.execute("SELECT workflow_id FROM tasks WHERE id=%s", (tid,))
            wid = str(cur.fetchone()["workflow_id"])
            svc = WorkflowService(cur, IntegratedWorkflowHooks())
            workflow, task = svc.lock(wid), svc.task(wid, tid)
            cur.execute("""SELECT * FROM workflow_executions WHERE task_id=%s AND work_revision=%s AND worker_stopped_at IS NOT NULL
                            ORDER BY generation DESC LIMIT 1""", (tid, task["work_revision"]))
            execution = cur.fetchone()
            return bool(execution and finish_step(cur, svc, workflow, task, dict(execution)))
    except HTTPException as refused:
        with db_cursor() as (_, cur):
            _refused(cur, _task(cur, tid), refused)
    except Exception:  # noqa: BLE001 - the resume already happened; a person can approve the step
        logger.exception("A finished step did not complete after the resume: task %s", tid)
    return False

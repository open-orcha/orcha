"""Owner-only task autonomy controls and read history."""

from fastapi import HTTPException, Request

from portal_backend import hands_free, project_defaults, qa_handoff, sql, task_intents
from portal_backend.agent_status import log_event
from portal_backend.application import app
from portal_backend.database import db_cursor
from portal_backend.guards import require_task, valid_uuid
from portal_backend.identity_routes import require_member_read, require_owner
from portal_backend.schemas.task_operations import (
    TaskApprovalHistory,
    TaskAutonomyResult,
    TaskAutonomyUpdate,
)


@app.put(
    "/api/tasks/{tid}/autonomy",
    response_model=TaskAutonomyResult,
    openapi_extra={"x-workflow-operation": "task_autonomy"},
)
def update_task_autonomy(tid: str, body: TaskAutonomyUpdate, request: Request):
    """Turn Autonomy on or off for one task. ON also turns Send to QA on for it, whatever the project
    settings are, and adds a QA agent when the project has none. Refused while the project's QA tools are
    off (409 qa_tools_required). OFF gives the approvals back to a person. A workflow step and a QA run's
    own task change only their Autonomy. An agent that already works on it is told to go on. Only a person can
    do this: a call with an agent's run token gets 403."""
    task_intents.refuse_agents(request)
    if not valid_uuid(tid):
        raise HTTPException(400, "task_id is not a valid UUID")
    with db_cursor() as (_, cur):
        task = require_task(cur, tid)
        owner = require_owner(
            cur, request, str(task["container_id"]), body.actor_agent_id
        )
        if task["is_root"]:
            raise HTTPException(409, "the project root task always requires a person")
        if task["status"] in {"completed", "cancelled"}:
            raise HTTPException(
                409, "finished tasks keep their recorded autonomy history"
            )
        if task.get("autonomy") == body.autonomy:
            return {
                "task_id": tid,
                "autonomy": task["autonomy"],
                "autonomy_revision": task["autonomy_revision"],
                "changed": False,
            }
        had_qa_agent = bool(qa_handoff.qa_agent_id(cur, str(task["container_id"])))
        with_qa = body.autonomy == "on" and project_defaults.switch_on(cur, task, str(owner["id"]))
        cur.execute(
            """UPDATE tasks SET autonomy=%s,autonomy_revision=autonomy_revision+1,
                      autonomy_changed_at=%s,autonomy_changed_by=%s
                 WHERE id=%s
                 RETURNING autonomy,autonomy_revision,autonomy_changed_at""",
            (body.autonomy, sql.utcnow(), owner["id"], tid),
        )
        changed = cur.fetchone()
        if body.autonomy == "off":
            project_defaults.switched_off(cur, task)
        else:
            hands_free.switched_on(cur, task)
        log_event(
            cur,
            task["container_id"],
            "human",
            owner["id"],
            "task",
            tid,
            "task_autonomy_changed",
            {
                "from": task.get("autonomy") or "off",
                "to": changed["autonomy"],
                "autonomy_revision": changed["autonomy_revision"],
                "applies_to": "future_actions_only",
                "send_to_qa": with_qa,
            },
        )
        qa = qa_handoff.settings(cur, str(task["container_id"])) if with_qa else {}
        return {
            "task_id": tid,
            "autonomy": changed["autonomy"],
            "autonomy_revision": changed["autonomy_revision"],
            "changed_at": changed["autonomy_changed_at"],
            "changed": True,
            "send_to_qa": with_qa,
            "qa_agent_alias": qa.get("agent_alias"),
            "qa_agent_created": with_qa and not had_qa_agent,
        }


@app.get(
    "/api/tasks/{tid}/approvals",
    response_model=TaskApprovalHistory,
    openapi_extra={"x-workflow-operation": "task_approvals"},
)
def task_approvals(tid: str, request: Request):
    if not valid_uuid(tid):
        raise HTTPException(400, "task_id is not a valid UUID")
    with db_cursor(readonly=True) as (_, cur):
        task = require_task(cur, tid)
        require_member_read(cur, request, str(task["container_id"]))
        cur.execute(
            """SELECT r.id,r.phase,r.work_revision,r.requirements_sha256,
                      r.submission_sha256,r.actor_id,r.actor_kind,a.alias actor_alias,
                      r.autonomy_at_approval,r.autonomy_revision,
                      r.permission_source,r.approved_at
                 FROM task_approval_records r
                 JOIN agents a ON a.id=r.actor_id
                WHERE r.task_id=%s
                ORDER BY r.approved_at,r.id""",
            (tid,),
        )
        approvals = cur.fetchall()
        for approval in approvals:
            # psycopg returns native UUID objects while SQLite returns text.  Keep
            # the public contract identical on both engines.
            approval["id"] = str(approval["id"])
            approval["actor_id"] = str(approval["actor_id"])
        return {"task_id": tid, "approvals": approvals}

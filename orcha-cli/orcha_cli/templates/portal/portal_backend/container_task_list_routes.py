"""Serve filtered, paginated container task lists."""

from typing import Any, Optional

from fastapi import HTTPException, Query, Request

from portal_backend.application import app
from portal_backend.database import db_cursor
from portal_backend.guards import require_container, valid_uuid
from portal_backend.identity_routes import require_member_read
from portal_backend.list_sorting import sort_clause, validate_sort
from portal_backend import task_waits
from portal_backend.task_list_query import (
    TASK_DEFAULT_ORDER_SQL,
    TASK_STATUS_BUCKET_SQL,
    _task_list_sql,
)


@app.get("/api/containers/{cid}/tasks")
def list_container_tasks(
    cid: str,
    request: Request,
    limit: int = 10,
    offset: int = 0,
    agent: Optional[str] = None,
    task: Optional[str] = Query(
        default=None,
        description="Only this task (uuid): zero or one row. Reads one task of the project "
        "that is not among the snapshot's rows.",
    ),
    status: Optional[str] = None,
    unassigned: Optional[bool] = None,
    sort: Optional[str] = None,
    sort_dir: Optional[str] = Query(default=None, alias="dir"),
):
    """ISS-68: paginated TRIMMED task rows for lazy list loading. Default order per Kedar's
    spec: waiting (needs_verification) → in_progress → other open tasks → finished (completed /
    cancelled), then priority, created_at, id. The snapshot uses the same order, so a client can
    page on from the snapshot's last row with `offset`.
    `agent` (uuid) scopes to that agent's assigned tasks (agent-detail current-tasks list).
    Returns {tasks, total, has_more} — `total` lets the UI gate the 'load more' affordance.

    #326 (B1): additive filters make this a first-class READY-QUEUE view so the orchestrator reads
    its live queue in ONE cheap query instead of pulling the whole list and filtering client-side:
      `status`     — exact status filter (e.g. 'ready'); a 'not_ready' held task is naturally absent.
      `unassigned` — true → only tasks with NO active assignee (owner==null).
      `sort=priority` — order strictly by priority, created_at (drops the status-bucket ordering).
    The canonical queue read is `?status=ready&unassigned=true&sort=priority`.

    ISS-331: optional `sort=priority|time` + `dir=asc|desc`. `sort=time` re-orders the SORTABLE key
    within the (unchanged) status bucket; `sort=priority` keeps #326's bucket-free strict-priority
    queue ordering and additionally honors `dir`. All optional: omit them for the default order."""
    if not valid_uuid(cid):
        raise HTTPException(400, "container_id is not a valid UUID")
    if agent is not None and not valid_uuid(agent):
        raise HTTPException(400, "agent is not a valid UUID")
    if task is not None and not valid_uuid(task):
        raise HTTPException(400, "task is not a valid UUID")
    validate_sort(sort, sort_dir)
    limit = max(1, min(limit, 100))
    offset = max(0, offset)
    with db_cursor(readonly=True) as (_, cur):
        require_container(cur, cid)
        # Access model: reads are project-isolated (trusted non-member 403).
        require_member_read(cur, request, cid)
        where = "t.container_id = %s"
        params: list[Any] = [cid]
        if agent:
            where += " AND EXISTS (SELECT 1 FROM agent_tasks at WHERE at.task_id = t.id AND at.agent_id = %s)"
            params.append(agent)
        if task:
            where += " AND t.id = %s"
            params.append(task)
        if status:
            where += " AND t.status = %s"
            params.append(status)
        if unassigned:
            where += (
                " AND t.is_root = false"
                " AND NOT EXISTS (SELECT 1 FROM agent_tasks at WHERE at.task_id = t.id "
                "AND at.assignment_status IN ('assigned','accepted','working'))"
            )
        cur.execute(f"SELECT count(*) AS n FROM tasks t WHERE {where}", tuple(params))
        total = cur.fetchone()["n"]
        if sort == "priority":
            direction = "DESC" if sort_dir == "desc" else "ASC"
            order = f"ORDER BY t.priority {direction}, t.created_at"
        else:
            order = sort_clause(
                sort,
                sort_dir,
                bucket=TASK_STATUS_BUCKET_SQL,
                time_col="t.created_at",
                prio_col="t.priority",
                id_col="t.id",
                default=TASK_DEFAULT_ORDER_SQL,
            )
        cur.execute(_task_list_sql(where, order), (*params, limit, offset))
        tasks = task_waits.add(cur.fetchall())
    return {
        "tasks": tasks,
        "total": total,
        "has_more": offset + len(tasks) < total,
    }

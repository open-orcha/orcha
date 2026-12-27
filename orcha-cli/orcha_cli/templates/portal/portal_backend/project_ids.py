"""Which project does an id belong to? The phone door asks this for every id in a request.

Many routes carry only a task, request or run id, so the route text cannot show the project.
A phone is paired with one project; an id of another project is refused before any route code
runs. Native (SQLite) projects only: the phone door does not exist anywhere else.
"""

from __future__ import annotations

import uuid
from functools import lru_cache
from typing import Iterable, Optional

# Tables without a container_id: how to get from the row to its project.
_THROUGH = {
    ("containers", "id"): "SELECT id FROM containers WHERE id=%s",
    ("worker_runs", "run_id"): "SELECT a.container_id FROM worker_runs x JOIN agents a ON a.id=x.agent_id WHERE x.run_id=%s",
    ("embodiment_tokens", "run_token"): "SELECT a.container_id FROM embodiment_tokens x JOIN agents a ON a.id=x.agent_id WHERE x.run_token=%s",
    ("managed_jobs", "job_id"): "SELECT t.container_id FROM managed_jobs x JOIN tasks t ON t.id=x.task_id WHERE x.job_id=%s",
}
# (child table, its foreign key, parent): the parent has the container_id.
_CHILDREN = (
    ("agent_self_wake", "agent_id", "agents"),
    ("code_thread_messages", "thread_id", "code_threads"),
    ("conversation_turns", "conversation_id", "conversations"),
    ("qa_output_verdicts", "request_id", "qa_requests"),
    ("task_action_permissions", "task_id", "tasks"),
    ("task_deliverable_versions", "deliverable_id", "task_deliverables"),
    ("task_dod_changes", "task_id", "tasks"),
    ("task_intents", "task_id", "tasks"),
    ("task_messages", "task_id", "tasks"),
    ("task_outside_evidence", "task_id", "tasks"),
    ("verdikt_autofix_attempts", "task_id", "tasks"),
    ("workflow_definition_versions", "workflow_id", "workflows"),
    ("workflow_evidence_sets", "workflow_id", "workflows"),
    ("workflow_executions", "workflow_id", "workflows"),
    ("workflow_group_rounds", "workflow_id", "workflows"),
    ("workflow_history", "workflow_id", "workflows"),
    ("workflow_objectives", "workflow_id", "workflows"),
    ("workflow_outcome_reports", "workflow_id", "workflows"),
    ("workflow_owner_decisions", "workflow_id", "workflows"),
    ("workflow_repeat_groups", "workflow_id", "workflows"),
    ("workflow_review_handoffs", "workflow_id", "workflows"),
    ("workflow_review_rounds", "workflow_id", "workflows"),
    ("workflow_route_decisions", "workflow_id", "workflows"),
    ("workflow_task_acceptances", "workflow_id", "workflows"),
    ("workflow_watch_observations", "workflow_id", "workflows"),
)
_TWO_STEPS = {
    ("workflow_evidence", "id"): "SELECT t.container_id FROM workflow_evidence x JOIN task_deliverables d "
                                 "ON d.id=x.deliverable_id JOIN tasks t ON t.id=d.task_id WHERE x.id=%s",
    ("workflow_stop_intents", "id"): "SELECT w.container_id FROM workflow_stop_intents x JOIN workflow_executions e "
                                     "ON e.id=x.execution_id JOIN workflows w ON w.id=e.workflow_id WHERE x.id=%s",
}
# No project behind these ids: settings of the whole computer, or not reachable by an id.
NO_PROJECT = frozenset({"plan_usage_display", "push_devices"})


def lookups(cur) -> dict[tuple[str, str], str]:
    """{(table, id column): SELECT that returns the project of one id}."""
    found = {**_THROUGH, **_TWO_STEPS}
    for table, key, parent in _CHILDREN:
        found[(table, "id")] = (f"SELECT p.container_id FROM {table} x JOIN {parent} p "
                                f"ON p.id=x.{key} WHERE x.id=%s")
    cur.execute("SELECT name FROM sqlite_master WHERE type='table'")
    for row in cur.fetchall():
        table = row["name"]
        cur.execute(f'SELECT name FROM pragma_table_info(\'{table}\')')
        columns = {c["name"] for c in cur.fetchall()}
        if {"id", "container_id"} <= columns:
            found[(table, "id")] = f"SELECT container_id FROM {table} WHERE id=%s"
    return found


@lru_cache(maxsize=1)
def _statement(_schema: int) -> tuple[str, int]:
    from portal_backend.database import db_cursor

    with db_cursor(readonly=True) as (_, cur):
        parts = list(lookups(cur).values())
    return " UNION ALL ".join(parts), len(parts)


def canonical_uuid(value) -> Optional[str]:
    """The normal form of an id-like text, else None. Accepts every form uuid.UUID accepts,
    because a route may do the same before it asks the database."""
    if not isinstance(value, str) or not 32 <= len(value.strip()) <= 45:
        return None
    try:
        return str(uuid.UUID(value.strip()))
    except ValueError:
        return None


def foreign_ids(cur, ids: Iterable[str], container_id: str) -> list[str]:
    """The ids that belong to a different project. Ids that exist nowhere are not listed:
    the route answers those with its normal 404."""
    statement, count = _statement(0)
    bad = []
    for one in set(ids):
        if one == container_id:
            continue
        cur.execute(statement, (one,) * count)
        owners = {str(next(iter(row.values()))) for row in cur.fetchall()}
        if owners - {container_id}:
            bad.append(one)
    return bad

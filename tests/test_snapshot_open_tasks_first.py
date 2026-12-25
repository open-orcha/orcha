"""Open tasks come before finished ones in the project snapshot and the paged list.

The snapshot stops at 1000 task rows. Its order used to put every task that was not
needs_verification / in_progress in one group sorted by priority and age, so in a project
with more than 1000 tasks the OLD finished tasks pushed out NEW open ones: a workflow step
that had just been added was in no list, and its autonomy could not be turned on.
"""
import uuid

import pytest

from portal_backend import database
from portal_backend.task_list_query import TASK_DEFAULT_ORDER_SQL

FINISHED = {"completed", "cancelled"}


def _insert(cur, cid, title, status, priority, created_at, workflow_id=None):
    cur.execute(
        "INSERT INTO tasks (container_id, title, definition_of_done, status, priority, "
        "created_at, workflow_id) VALUES (%s, %s, 'dod', %s, %s, %s, %s) RETURNING id",
        (cid, title, status, priority, created_at, workflow_id),
    )
    return str(cur.fetchone()["id"])


async def _page_from(client, cid, offset):
    """What a phone does after the snapshot: read on, 100 rows at a time."""
    rows = []
    while True:
        r = await client.get(
            f"/api/containers/{cid}/tasks", params={"limit": 100, "offset": offset})
        assert r.status_code == 200, r.text
        body = r.json()
        rows += body["tasks"]
        offset += len(body["tasks"])
        if not body["has_more"]:
            return rows


@pytest.mark.parametrize("task_total", [1000, 1001])
async def test_new_open_tasks_stay_in_the_snapshot(client, container, make_agent, task_total):
    cid = container["id"]
    owner = await make_agent("Owner", kind="human")
    workflow_id = str(uuid.uuid4())
    # The newest rows with the worst priority: last in the old order.
    new_open = ("pending", "not_ready", "ready")
    with database.db_cursor() as (_conn, cur):
        cur.execute(
            "INSERT INTO workflows (id, container_id, owner_human_id, created_by_human_id, "
            "title, goal) VALUES (%s, %s, %s, %s, 'Release', 'Ship it')",
            (workflow_id, cid, owner["agent_id"], owner["agent_id"]),
        )
        for i in range(task_total - 1 - len(new_open)):  # the root task is one of the total
            _insert(cur, cid, f"old {i}", ("completed", "cancelled")[i % 2], 1,
                    "2026-01-01 00:00:00")
        open_ids = [
            _insert(cur, cid, f"new {status} step", status, 900, "2026-12-25 00:00:00", workflow_id)
            for status in new_open
        ]

    snap = (await client.get(f"/api/containers/{cid}")).json()
    assert snap["task_total"] == task_total
    assert len(snap["tasks"]) == 1000
    in_snapshot = {t["id"]: t for t in snap["tasks"]}
    assert set(open_ids) <= set(in_snapshot)
    assert {in_snapshot[i]["workflow_id"] for i in open_ids} == {workflow_id}
    finished = [t["status"] in FINISHED for t in snap["tasks"]]
    assert finished == sorted(finished), "a finished task came before an open one"

    # Phones: the snapshot rows plus the pages after them are every task exactly once. All
    # old tasks tie on status group, priority and age here, so only the id decides the order.
    ids = [t["id"] for t in snap["tasks"] + await _page_from(client, cid, 1000)]
    assert len(ids) == len(set(ids)) == task_total


async def test_status_groups_in_order(client, container):
    """needs_verification, in_progress, other open, finished: priority only counts inside one."""
    cid = container["id"]
    with database.db_cursor() as (_conn, cur):
        for priority, status in enumerate((
            "cancelled", "completed", "not_ready", "pending", "ready",
            "in_progress", "needs_verification",
        ), start=1):
            _insert(cur, cid, status, status, priority, "2026-01-01 00:00:00")
    expected = ["needs_verification", "in_progress", "not_ready", "pending", "ready",
                "cancelled", "completed"]
    snap = (await client.get(f"/api/containers/{cid}")).json()
    paged = (await client.get(f"/api/containers/{cid}/tasks", params={"limit": 50})).json()
    by_time = (await client.get(f"/api/containers/{cid}/tasks",
                                params={"limit": 50, "sort": "time"})).json()
    for rows in (snap["tasks"], paged["tasks"]):
        assert [t["title"] for t in rows if not t["is_root"]] == expected
    # `sort` changes the order inside a group, never the groups.
    assert {t["title"] for t in by_time["tasks"][-2:]} == FINISHED


def test_default_order_is_total():
    """Without a unique last key, Postgres may repeat or skip tied rows between two pages."""
    assert TASK_DEFAULT_ORDER_SQL.endswith(", t.id")

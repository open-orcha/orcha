"""GET /api/containers/{cid} task_status_counts (phones past the 1000-row cap).

The snapshot caps task rows at 1000. Phones need the true per-status totals and a way
to page the rest: the snapshot carries `task_status_counts` (status -> count over every
non-root task, not limited by task_limit), and GET /api/containers/{cid}/tasks pages
the same order from offset=1000.
"""
from collections import Counter

import pytest

from portal_backend import database

# Statuses across all four order buckets (needs_verification, in_progress, open, finished).
FILLER_STATUSES = ("ready", "completed", "needs_verification", "in_progress", "cancelled")
LAST_PRIORITY = 1_000_000  # finished + the largest priority: always the final row


def _insert_tasks(cid, n):
    """Insert n non-root tasks into cid; the last one sorts after every other row.

    Returns (status Counter of the inserted tasks, id of the last-ordered task)."""
    counts = Counter()
    with database.db_cursor() as (_conn, cur):
        for i in range(n - 1):
            status = FILLER_STATUSES[i % len(FILLER_STATUSES)]
            counts[status] += 1
            cur.execute(
                "INSERT INTO tasks (container_id, title, definition_of_done, status, priority) "
                "VALUES (%s, %s, 'dod', %s, %s)",
                (cid, f"filler {i}", status, i + 1),
            )
        cur.execute(
            "INSERT INTO tasks (container_id, title, definition_of_done, status, priority) "
            "VALUES (%s, 'the last task', 'dod', 'completed', %s) RETURNING id",
            (cid, LAST_PRIORITY),
        )
        last_id = str(cur.fetchone()["id"])
    counts["completed"] += 1
    return counts, last_id


async def _page_all(client, cid):
    """Every row of the paged list route, 100 at a time, in its order."""
    rows, offset = [], 0
    while True:
        r = await client.get(f"/api/containers/{cid}/tasks", params={"limit": 100, "offset": offset})
        assert r.status_code == 200, r.text
        body = r.json()
        rows += body["tasks"]
        offset += len(body["tasks"])
        if not body["has_more"]:
            return rows, body["total"]


@pytest.mark.parametrize("task_total", [1000, 1001])
async def test_status_counts_and_paging_at_the_cap(client, container, task_total):
    cid = container["id"]
    # task_total counts the root, so task_total - 1 real tasks reach exactly task_total rows.
    expected, last_id = _insert_tasks(cid, task_total - 1)

    r = await client.get(f"/api/containers/{cid}")
    assert r.status_code == 200, r.text
    snap = r.json()
    assert snap["task_total"] == task_total
    assert len(snap["tasks"]) == 1000  # the cap is unchanged
    assert snap["task_status_counts"] == dict(expected)  # root excluded, over ALL tasks
    assert sum(snap["task_status_counts"].values()) == task_total - 1
    # task_open_total and the counts agree on what "open" means.
    open_n = sum(n for s, n in snap["task_status_counts"].items()
                 if s not in ("completed", "cancelled"))
    assert snap["task_open_total"] == open_n

    # The paged route has the same order as the snapshot over the first 1000 rows.
    paged, total = await _page_all(client, cid)
    assert total == task_total
    assert len(paged) == task_total
    assert [t["id"] for t in paged[:1000]] == [t["id"] for t in snap["tasks"]]

    r = await client.get(f"/api/containers/{cid}/tasks", params={"limit": 100, "offset": 1000})
    assert r.status_code == 200, r.text
    tail = r.json()
    assert tail["total"] == task_total
    assert tail["has_more"] is False
    if task_total == 1000:
        assert tail["tasks"] == []
        assert last_id in {t["id"] for t in snap["tasks"]}
    else:
        # The 1001st task is past the snapshot cap and comes back at offset=1000.
        assert [t["id"] for t in tail["tasks"]] == [last_id]
        assert last_id not in {t["id"] for t in snap["tasks"]}


async def test_status_counts_small_project_and_task_limit(client, container, make_task):
    cid = container["id"]
    r = await client.get(f"/api/containers/{cid}")
    assert r.json()["task_status_counts"] == {}  # a brand-new project: only the root
    for i in range(3):
        await make_task(f"work {i}", "done")
    r = await client.get(f"/api/containers/{cid}", params={"task_limit": 1})
    snap = r.json()
    assert len(snap["tasks"]) == 1
    # task_limit caps rows, never the counts.
    assert sum(snap["task_status_counts"].values()) == 3
    assert snap["task_total"] == 4


async def test_status_counts_are_project_scoped(client, container, make_task):
    await make_task("in the first project", "done")
    r = await client.post("/api/containers", json={"name": "second", "additional": True})
    assert r.status_code == 201, r.text
    other = r.json()["container_id"]
    _insert_tasks(other, 5)

    first = (await client.get(f"/api/containers/{container['id']}")).json()
    second = (await client.get(f"/api/containers/{other}")).json()
    assert sum(first["task_status_counts"].values()) == 1
    assert sum(second["task_status_counts"].values()) == 5


async def test_openapi_documents_task_status_counts(client):
    spec = (await client.get("/openapi.json")).json()
    op = spec["paths"]["/api/containers/{cid}"]["get"]
    ref = op["responses"]["200"]["content"]["application/json"]["schema"]["$ref"]
    model = spec["components"]["schemas"][ref.rsplit("/", 1)[-1]]
    field = model["properties"]["task_status_counts"]
    assert field["type"] == "object"
    assert field["additionalProperties"] == {"type": "integer"}
    for key in ("task_total", "task_open_total", "tasks"):
        assert key in model["properties"]

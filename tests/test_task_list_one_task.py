"""GET /api/containers/{cid}/tasks?task=<id>: read one task of the project.

The portal opens /tasks?task=<id> with it when the task is past the snapshot's 1000 rows.
"""


async def test_reads_one_task_in_the_list_row_shape(client, container, make_task):
    cid = container["id"]
    wanted = await make_task("wanted", "dod")
    await make_task("other", "dod")
    listed = (await client.get(f"/api/containers/{cid}/tasks", params={"limit": 50})).json()
    r = await client.get(f"/api/containers/{cid}/tasks", params={"task": wanted["id"]})
    assert r.status_code == 200, r.text
    body = r.json()
    assert (body["total"], body["has_more"]) == (1, False)
    assert body["tasks"] == [t for t in listed["tasks"] if t["id"] == wanted["id"]]


async def test_a_task_of_another_project_is_not_returned(client, container, make_task):
    r = await client.post("/api/containers", json={"name": "second", "additional": True})
    other = r.json()["container_id"]
    task = await make_task("private", "dod", container_id=other)
    r = await client.get(f"/api/containers/{container['id']}/tasks", params={"task": task["id"]})
    assert r.json() == {"tasks": [], "total": 0, "has_more": False}


async def test_rejects_a_bad_id_and_is_documented(client, container):
    path = f"/api/containers/{container['id']}/tasks"
    assert (await client.get(path, params={"task": "nope"})).status_code == 400
    spec = (await client.get("/openapi.json")).json()
    params = spec["paths"]["/api/containers/{cid}/tasks"]["get"]["parameters"]
    assert "task" in {p["name"] for p in params if p["in"] == "query"}

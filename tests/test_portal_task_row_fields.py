"""The portal's test row must have every task field that the server sends.

The portal copies each task field by field (mapSnapshot in frontend/src/api/client.ts), so a new
server field stays invisible until somebody adds it there. client.test.ts sends
serverTaskRow.testdata.ts through that mapping and names each dropped field. This test keeps that
row equal to the real answer: a new server column fails here first.
"""
import re
from pathlib import Path

ROW = (Path(__file__).resolve().parents[1]
       / "orcha-cli/orcha_cli/templates/portal/frontend/src/api/serverTaskRow.testdata.ts")


def _test_row_fields() -> set[str]:
    """Top-level keys of the object that serverTaskRow() returns."""
    body = ROW.read_text().split("return {", 1)[1].rsplit("...extra", 1)[0]
    body = re.sub(r'"(?:[^"\\\\]|\\\\.)*"', '""', body)  # no text values
    while re.search(r"\{[^{}]*\}|\[[^\[\]]*\]", body):  # no nested objects or lists
        body = re.sub(r"\{[^{}]*\}|\[[^\[\]]*\]", "0", body)
    return set(re.findall(r"(\w+)\s*:", body))


async def test_portal_test_row_has_every_server_task_field(client, container, make_task):
    await make_task("Build the page", "It works")
    snapshot = await client.get(f"/api/containers/{container['id']}")
    assert snapshot.status_code == 200, snapshot.text
    sent = {key for task in snapshot.json()["tasks"] for key in task}
    assert _test_row_fields() == sent, (
        "Update serverTaskRow.testdata.ts. If a page needs the new field, add it to the task mapping in client.ts.")

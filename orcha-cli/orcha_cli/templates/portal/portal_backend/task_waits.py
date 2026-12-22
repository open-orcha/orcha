"""What a task waits for a person to do: the "Blocked" group of the task list.

`waits_for_person` on every task row is {reason, text, since, message_id} or null:

  plan        its agent posted a plan and Autonomy is OFF: approve it
  question    its agent asks a person something: a thread post marked `asks_person`, until a person
              writes on the thread, or an open request to a person from this task
  qa_stopped  a task that runs by itself stopped (hands_free.stop): reply or verify

Autonomy ON or OFF makes no difference to a question. Finished work that waits for an ordinary
verification is not blocked: it has its own group.
"""

from __future__ import annotations

from typing import Any, Optional

from portal_backend import qa_store as qs
from portal_backend import sql

PLAN, QUESTION, QA_STOPPED = "plan", "question", "qa_stopped"
_DONE = ("completed", "cancelled", "needs_verification")


def question_sql() -> str:
    """The newest post that asks or takes a question back, when no person wrote after it."""
    fields = sql.json_object("'asks'", sql.json_bool("q.asks_person"), "'text'", sql.left("q.body", 300),
                             "'since'", "q.created_at", "'message_id'", "q.id")
    return f"""(SELECT {fields} FROM task_messages q WHERE q.task_id = t.id AND q.asks_person IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM task_messages p JOIN agents pa ON pa.id = p.author_id
                                   WHERE p.task_id = t.id AND pa.kind = 'human' AND p.created_at > q.created_at)
                ORDER BY q.created_at DESC LIMIT 1)"""


def request_sql() -> str:
    """The oldest open request to a person that an agent sent from this task."""
    fields = sql.json_object("'text'", sql.left("r.payload", 300), "'since'", "r.created_at")
    return f"""(SELECT {fields} FROM requests r JOIN agents ra ON ra.id = r.target_id JOIN agents rr ON rr.id = r.requester_id
                 WHERE r.originating_task_id = t.id AND r.status = 'open' AND ra.kind = 'human' AND rr.kind <> 'human'
                ORDER BY r.created_at LIMIT 1)"""


def has_question(cur, tid: str) -> bool:
    """An agent's question on this task still waits for a person's answer."""
    cur.execute(f"SELECT {question_sql()} AS asked, {request_sql()} AS request FROM tasks t WHERE t.id=%s", (tid,))
    row = cur.fetchone()
    return bool(row and ((qs._json(row["asked"], None) or {}).get("asks") or qs._json(row["request"], None)))


def _wait(reason: str, row: Optional[dict], text: Any = None, since: Any = None) -> dict:
    row = row or {}
    return {"reason": reason, "text": text or row.get("text"), "since": qs.iso(since or row.get("since")),
            "message_id": str(row["message_id"]) if row.get("message_id") else None}


def waits(task: dict) -> Optional[dict]:
    """The one thing a person has to do first."""
    if task.get("is_root") or task["status"] in ("completed", "cancelled"):
        return None
    hold = qs._json(task.get("qa_hold"), None) or {}
    if hold.get("state") == "stopped":
        return _wait(QA_STOPPED, None, hold.get("reason"), hold.get("at"))
    if task["status"] in _DONE:
        return None
    plan = qs._json(task.get("plan_message"), None)
    if task["status"] == "in_progress" and task.get("autonomy") != "on" and plan and not qs._json(task.get("plan_decision"), None):
        return _wait(PLAN, None, (plan.get("body") or "")[:300], plan.get("at"))
    asked = qs._json(task.get("open_question"), None)
    if asked and asked.get("asks"):
        return _wait(QUESTION, asked)
    request = qs._json(task.get("open_person_request"), None)
    return _wait(QUESTION, request) if request else None


def add(rows: list) -> list[dict]:
    """Every task row with `waits_for_person`, without the columns it was worked out from."""
    out = []
    for row in map(dict, rows):
        row["waits_for_person"] = waits(row)
        row.pop("open_question", None)
        row.pop("open_person_request", None)
        out.append(row)
    return out

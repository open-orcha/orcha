"""A person's own words on a hands-free task: kept as written, never edited (migration 106).

The first ask is kind `prompt`; what the person says later is kind `message`. A message stays open
until the assigned agent says how it handled it, and the task cannot finish before that. A helper
task gets a copy of its parent's words, so nobody works from a summary alone.
"""

from __future__ import annotations

import re
from typing import Any, Iterable, Optional

from fastapi import HTTPException

from portal_backend import qa_store as qs

MAX_TURNS = 20
RUN_TOKEN_HEADER = "X-Orcha-Run-Token"


def run_token(request: Any) -> Optional[str]:
    headers = getattr(request, "headers", None)
    return headers.get(RUN_TOKEN_HEADER) if headers is not None else None


def token_row(cur, request: Any, agent_id: Optional[str]) -> Optional[dict]:
    """The live run token this call carries, when it belongs to `agent_id`."""
    token = run_token(request)
    if not token or not agent_id:
        return None
    cur.execute("SELECT * FROM embodiment_tokens WHERE run_token=%s AND agent_id=%s AND revoked_at IS NULL",
                (token, str(agent_id)))
    row = cur.fetchone()
    return dict(row) if row else None


def require_agent_token(cur, cid: str, creator_id: Optional[str], request: Any) -> None:
    """A call that creates a task with an agent's run token never does so as a person. With the project's
    Autonomy ON, the call also says who makes the task, and an agent's call carries its own run token: it
    says whose words the task comes from, and which task it helps. Portal-internal calls are not asked."""
    from portal_backend import project_defaults

    if not getattr(request, "scope", {}).get("client"):
        return
    refuse_as_person(cur, creator_id, request)
    if not project_defaults.autonomy_on(cur, cid):
        return
    if not creator_id:
        raise HTTPException(422, {"code": "creator_required",
                                  "message": "This project has Autonomy on: say who creates this task (created_by_agent_id)."})
    if _kind(cur, creator_id) == "ai" and not token_row(cur, request, creator_id):
        raise HTTPException(403, {"code": "run_token_required",
                                  "message": "This project has Autonomy on: send your run token with this call "
                                             "(header X-Orcha-Run-Token: $ORCHA_RUN_TOKEN), so the task keeps the person's own words."})


def refuse_as_person(cur, person_id: Optional[str], request: Any) -> None:
    """A call that carries an agent's run token cannot act as a person, in any project. A person can turn
    Autonomy on for a task at any time, and what people wrote on it then counts as their words."""
    if run_token(request) and _kind(cur, person_id) == "human":
        raise HTTPException(403, {"code": "agent_run_as_person",
                                  "message": "This call carries an agent's run token, so it cannot act as a person. Use your own agent id."})


def refuse_agents(request: Any) -> None:
    """A call from an agent's own run can never change what people decide."""
    if run_token(request):
        raise HTTPException(403, "only a person can change this setting")


def by_person(cur, cid: str, creator_id: Optional[str], request: Any) -> bool:
    """A person of this project made this call: it names them, and carries no agent's run token."""
    if not creator_id or not qs.valid_uuid(creator_id) or run_token(request):
        return False
    cur.execute("SELECT kind FROM agents WHERE id=%s AND container_id=%s", (str(creator_id), cid))
    row = cur.fetchone()
    return bool(row and row["kind"] == "human")


def add(cur, tid: str, kind: str, body: str, *, author_id: Optional[str], handled: bool = False,
        message_id: Optional[str] = None, turn_id: Optional[str] = None, request_id: Optional[str] = None,
        inherited_from: Optional[str] = None, at: Any = None) -> Optional[str]:
    if not (body or "").strip():
        return None
    iid = qs.new_id()
    now = qs.now()
    cur.execute(
        """INSERT INTO task_intents (id, task_id, kind, author_id, body, source_message_id, source_turn_id,
                                     source_request_id, inherited_from_id, created_at, handled_at)
           VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
        (iid, tid, kind, author_id, body, message_id, turn_id, request_id, inherited_from, at or now,
         now if handled else None))
    return iid


def of_task(cur, tid: str) -> list[dict]:
    cur.execute("""SELECT i.*, a.alias AS author_alias FROM task_intents i LEFT JOIN agents a ON a.id=i.author_id
                    WHERE i.task_id=%s ORDER BY i.created_at, i.id""", (tid,))
    return [dict(r) for r in cur.fetchall()]


def open_ones(cur, tid: str) -> list[dict]:
    return [i for i in of_task(cur, tid) if i["handled_at"] is None]


def load(cur, tid: str, iid: str) -> dict:
    qs.require_uuid(iid, "intent_id")
    cur.execute("SELECT * FROM task_intents WHERE id=%s AND task_id=%s", (iid, tid))
    row = cur.fetchone()
    if not row:
        raise HTTPException(404, "That message from a person is not on this task.")
    return dict(row)


def handled(cur, intent: dict, agent_id: str, note: str) -> None:
    cur.execute("UPDATE task_intents SET handled_at=%s, handled_by_agent_id=%s, handled_note=%s WHERE id=%s AND handled_at IS NULL",
                (qs.now(), agent_id, note, str(intent["id"])))


def _kind(cur, aid: Optional[str]) -> Optional[str]:
    if not aid:
        return None
    cur.execute("SELECT kind FROM agents WHERE id=%s", (str(aid),))
    row = cur.fetchone()
    return row["kind"] if row else None


def _asking_turns(cur, agent_id: str) -> list[dict]:
    """What the person said in the agent's open chat since the chat last led to a task. A second
    task from the same words gets the same words."""
    cur.execute("""SELECT id FROM conversations WHERE agent_id=%s AND status='active'
                    ORDER BY COALESCE(last_turn_at, created_at) DESC LIMIT 1""", (agent_id,))
    row = cur.fetchone()
    if not row:
        return []
    cid = str(row["id"])
    cur.execute("""SELECT t.id, t.conversation_id, t.seq, t.content, t.author_agent_id, t.created_at FROM conversation_turns t
                    WHERE t.conversation_id=%s AND t.role='human' ORDER BY t.seq""", (cid,))
    turns = [dict(r) for r in cur.fetchall()]
    if not turns:
        return []
    cur.execute("""SELECT DISTINCT t.seq FROM task_intents i JOIN conversation_turns t ON t.id=i.source_turn_id
                    WHERE t.conversation_id=%s AND i.inherited_from_id IS NULL AND i.kind='prompt'""", (cid,))
    used = sorted(int(r["seq"]) for r in cur.fetchall())
    newest = turns[-1]["seq"]
    if newest in used:
        cur.execute("""SELECT i.source_turn_id FROM task_intents i WHERE i.task_id=(
                         SELECT x.task_id FROM task_intents x WHERE x.source_turn_id=%s AND x.inherited_from_id IS NULL
                           AND x.kind='prompt' ORDER BY x.created_at LIMIT 1)""", (str(turns[-1]["id"]),))
        same = {str(r["source_turn_id"]) for r in cur.fetchall()}
        turns = [t for t in turns if str(t["id"]) in same]
    else:
        after = used[-1] if used else -1
        turns = [t for t in turns if t["seq"] > after]
    return turns[-MAX_TURNS:]


def answer(question: str, reply: str) -> str:
    """A person's reply with the question it answers: "yes" alone says nothing to QA."""
    return f"[The agent asked] {question.strip()[-3000:]}\n[The person answered] {reply}"


def with_question(cur, turn: dict) -> str:
    """A chat turn of a person, with the agent's questions right before it when there were any."""
    cur.execute("SELECT role, content FROM conversation_turns WHERE conversation_id=%s AND seq<%s ORDER BY seq DESC LIMIT 1",
                (str(turn["conversation_id"]), turn["seq"]))
    before = cur.fetchone()
    if before and before["role"] == "agent" and "?" in (before["content"] or ""):
        return answer(before["content"], turn["content"])
    return turn["content"]


def with_thread_question(cur, tid: str, message_id: str, body: str) -> str:
    """A person's thread post, with the question it answers: the agent's newest post marked `asks_person`
    since a person last wrote, else the agent's post right before it when that has a question."""
    cur.execute("""SELECT m.body, m.asks_person, a.kind FROM task_messages m JOIN agents a ON a.id=m.author_id
                    WHERE m.task_id=%s AND m.id<>%s AND m.created_at <= (SELECT created_at FROM task_messages WHERE id=%s)
                    ORDER BY m.created_at DESC LIMIT 50""", (tid, message_id, message_id))
    posts = []
    for post in cur.fetchall():
        if post["kind"] == "human":
            break
        posts.append(post)
    marked = next((p for p in posts if p["asks_person"] is not None), None)
    if marked:
        return answer(marked["body"], body) if marked["asks_person"] else body
    if posts and re.search(r"\?(?=[\s\"')*_]|$)", posts[0]["body"] or ""):  # not the "?" of a link
        return answer(posts[0]["body"], body)
    return body


def copy(cur, source_tid: str, tid: str) -> int:
    rows = of_task(cur, source_tid)
    for r in rows:
        add(cur, tid, r["kind"], r["body"], author_id=str(r["author_id"]) if r["author_id"] else None, handled=True,
            message_id=r["source_message_id"], turn_id=r["source_turn_id"], request_id=r["source_request_id"],
            inherited_from=str(r["id"]), at=r["created_at"])
    return len(rows)


def record_first(cur, cid: str, tid: str, *, creator_id: Optional[str],
                 parent: Optional[dict], words: Optional[str], said: Optional[list[dict]]) -> bool:
    """The first ask of a new hands-free task, from where it came: its parent task, a person's words
    that hands_free.origin_of found, or the text a person wrote in the task itself. False when an
    agent created it and no person's words are known."""
    if parent and copy(cur, str(parent["id"]), tid):
        return True
    kept = [add(cur, tid, "prompt", s["body"], author_id=s.get("author_id"), handled=True, turn_id=s.get("turn_id"),
                request_id=s.get("request_id"), at=s.get("at")) for s in said or []]
    if any(kept):
        return True
    if _kind(cur, creator_id) == "ai":
        return False
    if words is None:
        cur.execute("SELECT title, description, definition_of_done FROM tasks WHERE id=%s", (tid,))
        t = cur.fetchone()
        words = "\n\n".join(x for x in (t["title"], t["description"], t["definition_of_done"]) if (x or "").strip())
    add(cur, tid, "prompt", words, author_id=str(creator_id) if creator_id else None, handled=True)
    return True


def catch_up(cur, task: dict) -> None:
    """A person turned Autonomy on for a task that exists: keep what people said on it so far. The task's
    own text counts only when a person wrote it. An agent's text is never a person's words."""
    tid = str(task["id"])
    rows = of_task(cur, tid)
    cur.execute("SELECT title, description, definition_of_done, created_at, created_by_agent_id FROM tasks WHERE id=%s", (tid,))
    t = cur.fetchone()
    author = str(t["created_by_agent_id"]) if t["created_by_agent_id"] else None
    if not rows and _kind(cur, author) == "human":
        add(cur, tid, "prompt", "\n\n".join(x for x in (t["title"], t["description"], t["definition_of_done"]) if (x or "").strip()),
            author_id=author, handled=True, at=t["created_at"])
    known = {str(r["source_message_id"]) for r in rows if r["source_message_id"]}
    cur.execute("""SELECT m.id, m.body, m.author_id, m.created_at FROM task_messages m JOIN agents a ON a.id=m.author_id
                    WHERE m.task_id=%s AND a.kind='human' ORDER BY m.created_at""", (tid,))
    for m in cur.fetchall():
        if str(m["id"]) not in known:
            add(cur, tid, "message", with_thread_question(cur, tid, str(m["id"]), m["body"]), author_id=str(m["author_id"]), handled=True, message_id=str(m["id"]), at=m["created_at"])


def quote(rows: Iterable[dict], limit: int = 6000) -> str:
    """The words, newest kept whole when they do not all fit."""
    out, size = [], 0
    for r in reversed(list(rows)):
        text = f"[{r['kind']}] {r['body'].strip()}"
        if out and size + len(text) > limit:
            out.append("[earlier messages: read them on the task]")
            break
        out.append(text[:limit])
        size += len(text)
    return "\n".join(reversed(out))


def public(row: dict) -> dict:
    return {"id": str(row["id"]), "kind": row["kind"], "body": row["body"],
            "author_id": str(row["author_id"]) if row["author_id"] else None, "author_alias": row.get("author_alias"),
            "created_at": qs.iso(row["created_at"]), "handled_at": qs.iso(row["handled_at"]),
            "handled_note": row["handled_note"], "inherited": bool(row["inherited_from_id"])}

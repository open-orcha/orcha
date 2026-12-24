"""What the agent on a hands-free task can do, and what everybody can read about it (hands_free.py).

Every write acts as the task's assigned agent and needs its work-lane run token. A chat session can
only bring a person's chat words to the task.
"""

from typing import Literal, Optional

from fastapi import HTTPException, Request
from pydantic import BaseModel, Field

from portal_backend import hands_free, hands_free_agents, project_defaults, qa_handoff, task_intents, task_pause
from portal_backend import qa_store as qs
from portal_backend.agent_status import log_event
from portal_backend.application import app
from portal_backend.database import db_cursor
from portal_backend.guards import require_task
from portal_backend.identity_routes import require_member_read
from portal_backend.limits import MAX_DOD_LEN, MAX_NAME_LEN, MAX_PAYLOAD_LEN
from portal_backend.worker_auth import require_work_lane


class IntentHandled(BaseModel):
    agent_id: str
    note: str = Field(..., min_length=1, max_length=2000, description="What you changed because of it, or why nothing changes")
    reopen: bool = Field(default=False, description="The work is already in and has to change: take it back from QA")


class ChatWords(BaseModel):
    agent_id: str
    turn_id: str = Field(description="The person's chat turn. The server copies its text as written.")


class DodChange(BaseModel):
    agent_id: str
    intent_id: str = Field(description="The message from a person that this change serves")
    definition_of_done: str = Field(..., min_length=1, max_length=MAX_DOD_LEN)
    reason: str = Field(..., min_length=1, max_length=2000)


class ActionPermission(BaseModel):
    agent_id: str
    action: Literal["merge", "publish", "deploy", "destructive"]
    detail: str = Field(..., min_length=1, max_length=1000, description="Exactly what the person allowed. It covers nothing else.")
    intent_id: Optional[str] = Field(default=None, description="The person's words on this task that allow it")
    request_id: Optional[str] = Field(default=None, description="Or: your request that a person answered")


class StopForPerson(BaseModel):
    agent_id: str
    reason: str = Field(..., min_length=1, max_length=1000)


class TaskAgentCreate(BaseModel):
    agent_id: str
    alias: str = Field(..., min_length=1, max_length=64)
    role: str = Field(..., min_length=1, max_length=MAX_NAME_LEN)
    prompt: str = Field(..., min_length=1, max_length=MAX_PAYLOAD_LEN)
    why: str = Field(..., min_length=1, max_length=1000, description="Why no current agent fits or is free")


class OutputVerdict(BaseModel):
    agent_id: str
    line: int = Field(ge=0, description="The acceptance line, from 0")
    verdict: Literal["pass", "fail", "blocked", "inconclusive"]
    command: Optional[str] = Field(default=None, max_length=2000, description="What you ran")
    output: str = Field(..., min_length=1, max_length=20000, description="What it printed, or what you saw in the file")


def _mine(cur, tid: str, agent_id: str, request: Request, *, status: tuple = ("in_progress",)) -> dict:
    """The hands-free task, when the calling agent is on it."""
    qs.require_uuid(tid, "task_id")
    qs.require_uuid(agent_id, "agent_id")
    task = require_task(cur, tid)
    require_work_lane(cur, agent_id, task_intents.run_token(request), request)
    cur.execute("SELECT * FROM tasks WHERE id=%s", (tid,))
    task = dict(cur.fetchone())
    cur.execute("SELECT 1 AS hit FROM agent_tasks WHERE task_id=%s AND agent_id=%s LIMIT 1", (tid, agent_id))
    if not cur.fetchone():
        raise HTTPException(403, "this agent isn't assigned to that task")
    if not hands_free.is_hands_free(task):
        raise HTTPException(409, {"code": "not_hands_free", "message": "This task does not run by itself: ask a person."})
    if task["status"] not in status:
        raise HTTPException(409, f"task is '{task['status']}'")
    return task


@app.get("/api/tasks/{tid}/hands-free")
def get_hands_free(tid: str, request: Request):
    """How this task runs by itself: its QA state, the person's words, each change to the
    definition of done, its helpers and what a person allowed."""
    qs.require_uuid(tid, "task_id")
    with db_cursor(readonly=True) as (_, cur):
        task = require_task(cur, tid)
        require_member_read(cur, request, str(task["container_id"]))
        cur.execute("SELECT * FROM tasks WHERE id=%s", (tid,))
        task = dict(cur.fetchone())
        hold = hands_free.hold_of(task)
        cur.execute("""SELECT d.*, a.alias FROM task_dod_changes d LEFT JOIN agents a ON a.id=d.changed_by_agent_id
                        WHERE d.task_id=%s ORDER BY d.created_at""", (tid,))
        changes = [{"id": str(r["id"]), "intent_id": str(r["intent_id"]), "before": r["before_text"], "after": r["after_text"],
                    "reason": r["reason"], "by_alias": r["alias"], "created_at": qs.iso(r["created_at"])} for r in cur.fetchall()]
        cur.execute("SELECT * FROM task_action_permissions WHERE task_id=%s ORDER BY created_at", (tid,))
        allowed = [{"id": str(r["id"]), "action": r["action"], "detail": r["detail"], "intent_id": str(r["intent_id"]),
                    "granted_by_agent_id": str(r["granted_by_agent_id"]) if r["granted_by_agent_id"] else None,
                    "created_at": qs.iso(r["created_at"])} for r in cur.fetchall()]
        cur.execute("""SELECT id, title, status, helper_level FROM tasks WHERE helper_parent_task_id=%s ORDER BY created_at""", (tid,))
        helpers = [{"id": str(r["id"]), "title": r["title"], "status": r["status"], "level": r["helper_level"]} for r in cur.fetchall()]
        limit = project_defaults.read(cur, str(task["container_id"]))["max_failed_qa_rounds"]
        return {"task_id": tid, "hands_free": hands_free.is_hands_free(task), "qa_state": hold.get("state"),
                "failed_qa_rounds": int(hold.get("failed") or 0), "max_failed_qa_rounds": limit, "stop_reason": hold.get("reason") if hold.get("state") == hands_free.STOPPED else None,
                "intents": [task_intents.public(i) for i in task_intents.of_task(cur, tid)], "definition_of_done_changes": changes,
                "permissions": allowed, "helper_level": task["helper_level"], "helpers_created": task["helper_count"],
                "max_helpers": hands_free.MAX_HELPERS, "max_helper_level": hands_free.MAX_HELPER_LEVEL,
                "helper_parent_task_id": str(task["helper_parent_task_id"]) if task["helper_parent_task_id"] else None, "helpers": helpers}


@app.post("/api/tasks/{tid}/intents/{iid}/handled")
def handle_intent(tid: str, iid: str, body: IntentHandled, request: Request):
    """Say how you handled a person's message. The task cannot finish while one is open."""
    with db_cursor() as (conn, cur):
        task = _mine(cur, tid, body.agent_id, request, status=("in_progress", "needs_verification"))
        intent = task_intents.load(cur, tid, iid)
        task_intents.handled(cur, intent, body.agent_id, body.note)
        reopened = False
        if body.reopen and task["status"] == "needs_verification":
            hands_free.take_back(cur, task, body.agent_id)
            reopened = True
        log_event(cur, task["container_id"], "ai", body.agent_id, "task", tid, "person_message_handled",
                  {"intent_id": iid, "note": body.note[:500], "reopened": reopened})
        conn.commit()
    return {"task_id": tid, "intent_id": iid, "handled": True, "reopened": reopened}


@app.post("/api/tasks/{tid}/intents", status_code=201)
def bring_chat_words(tid: str, body: ChatWords, request: Request):
    """Bring what a person said in chat about this task to the task, word for word, and wake its
    agent. The turn must be a person's turn in the calling agent's own conversation."""
    qs.require_uuid(tid, "task_id")
    qs.require_uuid(body.turn_id, "turn_id")
    with db_cursor() as (conn, cur):
        task = require_task(cur, tid)
        if not task_intents.token_row(cur, request, body.agent_id):
            raise HTTPException(403, "an active run token of this agent is required")
        cur.execute("""SELECT t.id, t.conversation_id, t.seq, t.content, t.author_agent_id, c.container_id, c.agent_id FROM conversation_turns t
                         JOIN conversations c ON c.id=t.conversation_id WHERE t.id=%s AND t.role='human'""", (body.turn_id,))
        turn = cur.fetchone()
        if not turn or str(turn["container_id"]) != str(task["container_id"]) or str(turn["agent_id"]) != body.agent_id:
            raise HTTPException(404, "that is not a person's turn in your conversation in this project")
        cur.execute("SELECT * FROM tasks WHERE id=%s", (tid,))
        task = dict(cur.fetchone())
        if not hands_free.is_hands_free(task) or task["status"] in hands_free.CLOSED:
            raise HTTPException(409, {"code": "not_hands_free", "message": "Post it on the task's thread instead."})
        cur.execute("SELECT id FROM task_intents WHERE task_id=%s AND source_turn_id=%s", (tid, body.turn_id))
        known = cur.fetchone()
        if known:
            return {"task_id": tid, "intent_id": str(known["id"]), "added": False}
        iid = hands_free.person_said_in_chat(cur, task, turn)
        conn.commit()
    return {"task_id": tid, "intent_id": iid, "added": True}


@app.put("/api/tasks/{tid}/definition-of-done")
def change_definition_of_done(tid: str, body: DodChange, request: Request):
    """Change the definition of done because of what a person said. The thread shows the old text, the
    new text, the reason and the message. QA checks the result against the person's words."""
    with db_cursor() as (conn, cur):
        task = _mine(cur, tid, body.agent_id, request)
        intent = task_intents.load(cur, tid, body.intent_id)
        before, after = task["definition_of_done"] or "", body.definition_of_done.strip()
        if not after:
            raise HTTPException(422, "the definition of done cannot be empty")
        if before.strip() == after:
            return {"task_id": tid, "changed": False}
        cur.execute("UPDATE tasks SET definition_of_done=%s WHERE id=%s", (after, tid))
        did = qs.new_id()
        cur.execute("""INSERT INTO task_dod_changes (id, task_id, intent_id, before_text, after_text, reason, changed_by_agent_id, created_at)
                       VALUES (%s,%s,%s,%s,%s,%s,%s,%s)""", (did, tid, body.intent_id, before, after, body.reason, body.agent_id, qs.now()))
        task_intents.handled(cur, intent, body.agent_id, f"Definition of done changed: {body.reason}")
        text = (f"[Definition of done changed]\nReason: {body.reason}\n\nThe person's message:\n{intent['body'][:800]}"
                f"\n\nOld:\n{before[:1200]}\n\nNew:\n{after[:1400]}")
        cur.execute("INSERT INTO task_messages (task_id, author_id, body) VALUES (%s,%s,%s)", (tid, body.agent_id, text))
        log_event(cur, task["container_id"], "ai", body.agent_id, "task", tid, "definition_of_done_changed",
                  {"change_id": did, "intent_id": body.intent_id, "reason": body.reason[:500]})
        conn.commit()
    return {"task_id": tid, "changed": True, "change_id": did}


@app.post("/api/tasks/{tid}/action-permissions", status_code=201)
def record_action_permission(tid: str, body: ActionPermission, request: Request):
    """Record that a person allowed one merge, publish, deploy or destructive action. The words must be
    a person's: on this task, or a person's answer to your request. It covers only the named action."""
    if bool(body.intent_id) == bool(body.request_id):
        raise HTTPException(422, "name one source: intent_id or request_id")
    with db_cursor() as (conn, cur):
        task = _mine(cur, tid, body.agent_id, request)
        if body.request_id:
            qs.require_uuid(body.request_id, "request_id")
            cur.execute("""SELECT r.id, r.response, r.target_id, a.kind FROM requests r JOIN agents a ON a.id=r.target_id
                            WHERE r.id=%s AND r.container_id=%s AND r.requester_id=%s AND r.status IN ('answered','closed')""",
                        (body.request_id, str(task["container_id"]), body.agent_id))
            answer = cur.fetchone()
            if not answer or answer["kind"] != "human" or not (answer["response"] or "").strip():
                raise HTTPException(409, "a person has not answered that request")
            iid = task_intents.add(cur, tid, "message", answer["response"], author_id=str(answer["target_id"]), handled=True,
                                   request_id=body.request_id)
            person = str(answer["target_id"])
        else:
            intent = task_intents.load(cur, tid, body.intent_id or "")
            if task_intents._kind(cur, intent["author_id"]) != "human":
                raise HTTPException(409, "those words are not from a person")
            iid, person = str(intent["id"]), str(intent["author_id"])
        pid = qs.new_id()
        cur.execute("""INSERT INTO task_action_permissions (id, task_id, action, detail, intent_id, granted_by_agent_id, recorded_by_agent_id, created_at)
                       VALUES (%s,%s,%s,%s,%s,%s,%s,%s)""", (pid, tid, body.action, body.detail, iid, person, body.agent_id, qs.now()))
        cur.execute("INSERT INTO task_messages (task_id, author_id, body) VALUES (%s,%s,%s)",
                    (tid, body.agent_id, f"[Allowed action] {body.action}: {body.detail}\nAllowed by {qa_handoff._alias(cur, person)}."))
        log_event(cur, task["container_id"], "ai", body.agent_id, "task", tid, "action_permission_recorded",
                  {"permission_id": pid, "action": body.action, "detail": body.detail[:500], "granted_by": person})
        conn.commit()
    return {"task_id": tid, "permission_id": pid, "intent_id": iid}


@app.post("/api/tasks/{tid}/needs-person")
def stop_for_person(tid: str, body: StopForPerson, request: Request):
    """Stop this task for a person: the work cannot do what the person asked for."""
    with db_cursor() as (conn, cur):
        task = _mine(cur, tid, body.agent_id, request)
        hands_free.stop(cur, task, body.reason, failed=int(hands_free.hold_of(task).get("failed") or 0))
        conn.commit()
    hands_free.follow_up(tid)
    return {"task_id": tid, "status": "needs_verification", "stopped": True}


@app.post("/api/tasks/{tid}/agents", status_code=201)
def create_agent_for_task(tid: str, body: TaskAgentCreate, request: Request):
    """Create one more agent because no suitable one is free, up to the project's agent limit
    (409 agent_limit: then the work waits)."""
    with db_cursor() as (conn, cur):
        task = _mine(cur, tid, body.agent_id, request)
        task_pause.refuse_if_paused(task, "A person paused this task, so it gets no new agent. Stop here: you are woken when it is resumed.")
        out = hands_free_agents.create_for_task(cur, task, body.agent_id, alias=body.alias, role=body.role, prompt=body.prompt, why=body.why)
        conn.commit()
    return {"task_id": tid, **out}


@app.post("/api/qa/requests/{rid}/lines", status_code=201)
def record_output_verdict(rid: str, body: OutputVerdict, request: Request):
    """QA of work without a screen, for a task that runs by itself: a verdict on one acceptance line, with
    the output that shows it. Only the agent on the QA task, never an author of the work. Every other QA
    request needs a session."""
    qs.require_uuid(body.agent_id, "agent_id")
    with db_cursor() as (conn, cur):
        req = qa_handoff.load(cur, rid)
        require_work_lane(cur, body.agent_id, task_intents.run_token(request), request)
        if req["status"] not in qa_handoff.OPEN:
            raise HTTPException(409, f"This QA request already ended ({req['status']}).")
        source = hands_free._task(cur, str(req["source_task_id"])) if req.get("source_task_id") else None
        # A run that started for a task that ran by itself may finish after a person took that task back.
        if req.get("platform") or not (hands_free.is_hands_free(source) or hands_free.time_plan(req)):
            raise HTTPException(409, {"code": "session_required",
                                      "message": "This QA request needs a session: record the verdict there, with the screen as evidence."})
        cur.execute("SELECT 1 AS hit FROM agent_tasks WHERE task_id=%s AND agent_id=%s LIMIT 1", (req["qa_task_id"] and str(req["qa_task_id"]), body.agent_id))
        if not req.get("qa_task_id") or not cur.fetchone():
            raise HTTPException(403, "only the agent on this QA task records its verdicts")
        if req.get("source_task_id"):
            cur.execute("SELECT 1 AS hit FROM agent_tasks WHERE task_id=%s AND agent_id=%s LIMIT 1", (str(req["source_task_id"]), body.agent_id))
            if cur.fetchone():
                raise HTTPException(403, "an author never tests their own work")
        lines = qs._json(req.get("acceptance"), [])
        if body.line >= len(lines):
            raise HTTPException(400, f"This request has acceptance lines 0 to {len(lines) - 1}." if lines else "This request has no acceptance lines.")
        vid = qs.new_id()
        cur.execute("""INSERT INTO qa_output_verdicts (id, request_id, line_index, verdict, command, output, agent_id, created_at)
                       VALUES (%s,%s,%s,%s,%s,%s,%s,%s)""", (vid, rid, body.line, body.verdict, body.command, body.output, body.agent_id, qs.now()))
        cur.execute("UPDATE qa_requests SET status='running' WHERE id=%s AND status='requested'", (rid,))
        conn.commit()
    return {"request_id": rid, "verdict_id": vid, "line": body.line, "text": lines[body.line], "verdict": body.verdict}

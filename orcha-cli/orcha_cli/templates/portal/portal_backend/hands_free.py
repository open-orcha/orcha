"""Hands-free tasks: work that goes from the person's ask to completion with no person in between.

A task is hands-free when it took the project's Autonomy (`autonomy_source='project'`) or a person
turned it on for this task (`'person'`), its autonomy is still ON and it goes to QA when finished. A
helper takes both from the task it helps. Nothing here touches any other task.

The way through:

  /done            refused while a helper task is open or a person's message is not handled;
                   then needs_verification with `qa_hold.state='waiting'`, and QA starts.
  QA passed        every line passed, on the newest work, by someone else: completed.
  QA failed        back to the agent, up to `max_failed_qa_rounds`; then stopped.
  QA cannot say    tried once more; then stopped.
  QA needs longer  the author's estimate is given again, up to 3 times; then stopped.
  stopped          one notice. The task is an ordinary needs_verification task for a person, and a
                   person's reply starts it again with a new count.
  paused           (GH #343) no new QA run and no new helper. A run that already started goes on, and
                   its pass waits (`passed` in the hold) until a person resumes the task.

`qa_hold` is JSON: {state: waiting|retry|fixing|stopped, request_id, previous_id, failed, tries,
reason, passed, at}. `request_id` is the QA request this hold started: only its result counts. A held task
never completes on a missing or failed QA result, or on the result of any other request.

A task that runs by itself always carries a person's words (`origin_of`): the task an agent works on,
the chat, or a request that a person sent or answered. An agent's task without them is refused.
"""

from __future__ import annotations

import logging
from typing import Any, Optional

from fastapi import HTTPException

from portal_backend import project_defaults as pd
from portal_backend import qa_store as qs
from portal_backend import sql, task_intents, task_pause, task_waits
from portal_backend.agent_status import log_event, recompute_agent_status
from portal_backend.database import db_cursor
from portal_backend.events import publish_event

logger = logging.getLogger(__name__)

WAITING, RETRY, FIXING, STOPPED = "waiting", "retry", "fixing", "stopped"
MAX_TRIES = 2
MAX_EXTENSIONS = 3
MAX_HELPERS = 10
MAX_HELPER_LEVEL = 2
CLOSED = ("completed", "cancelled")
#: The approval note on the QA task of a task that runs by itself.
QA_PLAN_WORDS = ("{who} turned on Autonomy, which approves the plan of this QA run: go straight on. "
                 "The result goes back to the task, and no person has to look at it in between.")
WORDS_LINE = ("The finished work and the definition of done both do what the person asked for, in the person's own "
              "words quoted in this task's description. If they disagree, the person's words win and this line fails.")


def is_hands_free(task: Optional[dict]) -> bool:
    if not task or task.get("is_root") or task.get("workflow_id"):
        return False
    own = qs._json(task.get("qa_on_done"), None)
    return bool(task.get("autonomy_source") in pd.SOURCES and task.get("autonomy") == "on"
                and isinstance(own, dict) and own.get("enabled"))


def hold_of(task: dict) -> dict:
    value = qs._json(task.get("qa_hold"), None)
    return value if isinstance(value, dict) else {}


def waits_for_qa(task: dict) -> bool:
    """Held for QA: no person is asked for anything."""
    return hold_of(task).get("state") in (WAITING, RETRY)


def _set_hold(cur, tid: str, value: Optional[dict]) -> None:
    if value is not None:
        value = {**value, "at": qs.now().isoformat()}
    cur.execute("UPDATE tasks SET qa_hold=%s WHERE id=%s", (qs.dumps(value) if value is not None else None, tid))


def _task(cur, tid: str, *, lock: bool = False) -> Optional[dict]:
    cur.execute("SELECT * FROM tasks WHERE id=%s" + (sql.for_update() if lock else ""), (tid,))
    row = cur.fetchone()
    return dict(row) if row else None


def _say(cur, task: dict, body: str, *, wake: bool = False) -> None:
    """A system line on the thread. `wake` also tells the task's agent."""
    tid, cid = str(task["id"]), str(task["container_id"])
    cur.execute("INSERT INTO task_messages (task_id, author_id, body) VALUES (%s,NULL,%s) RETURNING id", (tid, body))
    mid = str(cur.fetchone()["id"])
    targets: list[Optional[str]] = [None]
    if wake:
        cur.execute("SELECT DISTINCT agent_id FROM agent_tasks WHERE task_id=%s", (tid,))
        targets = [str(r["agent_id"]) for r in cur.fetchall()] or [None]
    for target in targets:
        publish_event(cur, cid, target, "task_message",
                      {"task_id": tid, "message_id": mid, "from_agent_id": None, "preview": body[:120]})


def for_prompt(cur, cid: str, tid: Optional[str]) -> Optional[dict]:
    """What the notifier needs to write the hands-free instructions, or None when none apply."""
    project_on = pd.autonomy_on(cur, cid)
    task = _task(cur, tid) if tid else None
    alone = is_hands_free(task)
    if not project_on and not alone:
        return None
    out: dict[str, Any] = {"project_on": project_on, "task": alone, "has_task": task is not None,
                           "task_autonomy_on": bool(task and task.get("autonomy") == "on" and task.get("autonomy_source") in pd.SOURCES)}
    if task and alone:
        words = task_intents.of_task(cur, str(task["id"]))
        out.update(task_id=str(task["id"]), helper_level=int(task["helper_level"] or 0), helpers_created=int(task["helper_count"] or 0),
                   intents=[task_intents.public(i) for i in words[-20:]])
    return out


def switched_on(cur, task: dict) -> None:
    """A person turned Autonomy on while the task was in progress. An agent that already wrote on it may
    wait for an approval that nobody gives now, so it is told to go on. The switch answers no question:
    one that is still open is named, so the agent does not take the switch as its answer."""
    if task["status"] != "in_progress":
        return
    cur.execute("""SELECT 1 AS hit FROM task_messages m JOIN agents a ON a.id=m.author_id
                    WHERE m.task_id=%s AND a.kind='ai' LIMIT 1""", (str(task["id"]),))
    if not cur.fetchone():
        return
    go_on = ("Its plan needs no approval now. The question to a person is still open and this is not its answer: "
             "go on only with work that does not need the answer." if task_waits.has_question(cur, str(task["id"]))
             else "Its plan needs no approval now: go on with the work.")
    _say(cur, task, f"[Autonomy is on] A person turned on Autonomy for this task. {go_on}", wake=True)


# ---------------------------------------------------------------- helper tasks

def open_helpers(cur, tid: str) -> list[dict]:
    """The helpers this task still waits for. One that stopped for a person is not waited for: the
    parent's agent replaces it or does that part."""
    cur.execute("""SELECT id, title, status, qa_hold FROM tasks WHERE helper_parent_task_id=%s
                     AND status NOT IN ('completed','cancelled') ORDER BY created_at""", (tid,))
    return [{k: r[k] for k in ("id", "title", "status")} for r in cur.fetchall() if hold_of(r).get("state") != STOPPED]


def asked_helpers(cur, tid: str) -> list[dict]:
    """Helpers this task asked for that nobody accepted yet: open task requests to other agents."""
    cur.execute("""SELECT r.id, r.payload FROM requests r JOIN agents a ON a.id=r.target_id
                    WHERE r.originating_task_id=%s AND r.type='task' AND r.status='open' AND a.kind='ai' ORDER BY r.created_at""", (tid,))
    return [{"request_id": str(r["id"]), "title": (r["payload"] or "")[:120], "status": "requested"} for r in cur.fetchall()]


def waits_for_resume(cur, req: dict) -> bool:
    """An open helper ask of a paused task: accepting it is refused, so it wakes nobody until the resume."""
    if req["type"] != "task" or req["status"] != "open" or not req.get("originating_task_id"):
        return False
    task = _task(cur, str(req["originating_task_id"]))
    return task_pause.holds(task) and is_hands_free(task)


def waiting_asks(cur, tid: str) -> list[dict]:
    """The open helper asks of a paused task, locked. Read them before the task's own row is locked:
    accepting an ask locks the ask and then the task, and the other way round the two could wait
    for each other."""
    if not is_hands_free(_task(cur, tid)):
        return []
    cur.execute("""SELECT id, created_at, expires_at FROM requests WHERE originating_task_id=%s AND type='task'
                      AND status='open' AND expires_at IS NOT NULL ORDER BY id""" + sql.for_update(), (tid,))
    return [dict(r) for r in cur.fetchall()]


def give_time_back(cur, asks: list[dict], paused_at: Any) -> None:
    """The time a task was paused does not count for its asks: nobody could accept them then."""
    now = qs.now()
    for ask in asks:
        waited = now - max(_when(paused_at), _when(ask["created_at"]))
        cur.execute("UPDATE requests SET expires_at=%s WHERE id=%s", (_when(ask["expires_at"]) + waited, str(ask["id"])))


def can_give_up(cur, req: dict) -> bool:
    """An open task request that a task that runs by itself waits for: its agent may close it."""
    return bool(req["type"] == "task" and req["status"] == "open" and req.get("originating_task_id")
                and is_hands_free(_task(cur, str(req["originating_task_id"]))))


def _run_tasks(cur, token: Optional[dict]) -> list[dict]:
    """The tasks the calling worker's run is on: the one it was started for, then those it took on."""
    if not token or token["lane"] != "work" or not token["run_id"]:
        return []
    rid = str(token["run_id"])
    cur.execute("SELECT task_id FROM worker_runs WHERE run_id=%s AND task_id IS NOT NULL", (rid,))
    ids = [str(r["task_id"]) for r in cur.fetchall()]
    cur.execute("SELECT task_id FROM worker_run_tasks WHERE run_id=%s", (rid,))
    ids += [str(r["task_id"]) for r in cur.fetchall()]
    return [t for t in (_task(cur, i) for i in dict.fromkeys(ids)) if t]


def _tested_by(cur, tid: str) -> Optional[dict]:
    """The task that runs by itself whose work this QA task tests."""
    cur.execute("SELECT source_task_id FROM qa_requests WHERE qa_task_id=%s AND source_task_id IS NOT NULL ORDER BY created_at DESC LIMIT 1", (tid,))
    row = cur.fetchone()
    source = _task(cur, str(row["source_task_id"])) if row and str(row["source_task_id"]) != tid else None
    return source if is_hands_free(source) else None


def tested_task(cur, tid: str) -> Optional[dict]:
    """The held task whose own QA run this task is."""
    source = _tested_by(cur, tid)
    if source is None or not hold_of(source).get("request_id"):
        return None
    cur.execute("SELECT 1 AS hit FROM qa_requests WHERE id=%s AND qa_task_id=%s", (hold_of(source)["request_id"], tid))
    return source if cur.fetchone() else None


def _task_words(cur, task: dict) -> list[dict]:
    """A person's words behind a task that does not run by itself: the ones it carries, else its own
    text when a person wrote it."""
    rows = task_intents.of_task(cur, str(task["id"]))
    if rows:
        return [{"body": r["body"], "author_id": str(r["author_id"]) if r["author_id"] else None, "turn_id": r["source_turn_id"],
                 "request_id": r["source_request_id"]} for r in rows]
    author = str(task["created_by_agent_id"]) if task.get("created_by_agent_id") else None
    if task_intents._kind(cur, author) != "human":
        return []
    return [{"body": "\n\n".join(x for x in (task["title"], task["description"], task["definition_of_done"]) if (x or "").strip()), "author_id": author}]


def _said_after(cur, task: dict) -> list[dict]:
    """What a person wrote on a finished task after it finished: a new ask."""
    if not task.get("completed_at"):
        return []
    cur.execute("""SELECT m.body, m.author_id FROM task_messages m JOIN agents a ON a.id=m.author_id
                    WHERE m.task_id=%s AND a.kind='human' AND m.created_at > %s ORDER BY m.created_at""", (str(task["id"]), task["completed_at"]))
    return [{"body": r["body"], "author_id": str(r["author_id"])} for r in cur.fetchall()]


def _helps(cur, task: dict) -> dict:
    task = _task(cur, str(task["id"]), lock=True) or task
    task_pause.refuse_if_paused(task, "A person paused your task, so it gets no new helper. Stop here: you are woken when it is resumed.")
    if task["status"] != "in_progress":
        raise HTTPException(409, {"code": "task_not_in_progress",
                                  "message": f"Your task is '{task['status']}', so it cannot get a helper. If a person's message changes the work, take it back first."})
    return {"parent": task, "said": []}


def _from_request(cur, cid: str, agent_id: str, rid: str, depth: int = 0) -> Optional[dict]:
    """Whose words a request carries: a person sent it to this agent, a person answered it, or it
    serves another agent's task that runs by itself."""
    qs.require_uuid(rid, "request_id")
    cur.execute("SELECT * FROM requests WHERE id=%s AND container_id=%s", (rid, cid))
    row = cur.fetchone()
    if not row or agent_id not in (str(row["requester_id"]), str(row["target_id"])):
        raise HTTPException(404, "that is not a request of yours in this project")
    asker, target = str(row["requester_id"]), str(row["target_id"])
    if task_intents._kind(cur, asker) == "human":
        return {"parent": None, "said": [{"body": row["payload"], "author_id": asker, "request_id": rid}]}
    if asker == agent_id and task_intents._kind(cur, target) == "human" and (row["response"] or "").strip():
        return {"parent": None, "said": [{"body": task_intents.answer(row["payload"], row["response"]), "author_id": target, "request_id": rid}]}
    if row["originating_task_id"]:
        task = _task(cur, str(row["originating_task_id"]))
        if is_hands_free(task):
            return _helps(cur, task)
    if row["parent_request_id"] and depth < 10:
        cur.execute("SELECT requester_id FROM requests WHERE id=%s", (str(row["parent_request_id"]),))
        up = cur.fetchone()
        return _from_request(cur, cid, str(up["requester_id"]), str(row["parent_request_id"]), depth + 1) if up else None
    said = (qs._json(row["detail"], None) or {}).get("said")
    return {"parent": None, "said": said} if said else None


def _new_ask(cur, cid: str, agent_id: str, rid: str, mine: list[dict]) -> Optional[dict]:
    """A person's request to this agent that the run's own tasks did not come from: work of its own,
    whatever task the run is on. The ask that a task came from gives it helpers, not new tasks."""
    qs.require_uuid(rid, "request_id")
    cur.execute("SELECT * FROM requests WHERE id=%s AND container_id=%s", (rid, cid))
    row = cur.fetchone()
    if not row or str(row["target_id"]) != agent_id or task_intents._kind(cur, str(row["requester_id"])) != "human":
        return None
    for task in mine:
        if any(str(w["source_request_id"]) == rid for w in task_intents.of_task(cur, str(task["id"]))):
            return None
        up: Optional[dict] = task
        while up:
            if str(row["spawned_task_id"]) == str(up["id"]):
                return None
            up = _task(cur, str(up["helper_parent_task_id"])) if up.get("helper_parent_task_id") else None
    return _from_request(cur, cid, agent_id, rid)


def origin_of(cur, cid: str, creator_id: Optional[str], request: Any, *, helper_for: Optional[str] = None,
              on_task: Optional[str] = None, for_request: Optional[str] = None, refuse: bool = True) -> dict:
    """Where a new task comes from: {parent, said}. `parent` is the task that runs by itself and waits
    for this one; `said` holds a person's words when there is no parent. With the project's Autonomy
    ON, an agent's task with neither is refused, so no task runs by itself without a person's ask.
    `refuse=False` (a request to another agent) returns neither: a person approves the accepted task."""
    none: dict = {"parent": None, "said": []}
    if helper_for:
        return {"parent": parent_for(cur, cid, creator_id, helper_for), "said": []}
    if task_intents._kind(cur, creator_id) != "ai" or not getattr(request, "scope", {}).get("client"):
        return none
    on = pd.autonomy_on(cur, cid)
    token = task_intents.token_row(cur, request, creator_id)
    mine = _run_tasks(cur, token)
    if on and for_request and not on_task:
        ask = _new_ask(cur, cid, str(creator_id), for_request, mine)
        if ask:
            return ask
    said: list[dict] = []
    for task in mine:
        tested = _tested_by(cur, str(task["id"]))
        if tested:
            raise HTTPException(409, {"code": "qa_run_creates_no_tasks",
                                      "message": f"This run tests task {tested['id']}. Record what is wrong as a failed line: its agent fixes it."})
        if is_hands_free(task):
            if task["status"] not in CLOSED:
                return _helps(cur, task)
            said += _said_after(cur, task)
        else:
            said += _task_words(cur, task)
    if on_task:
        task = _task(cur, on_task)
        if is_hands_free(task):
            return _helps(cur, task)
    if not on:
        return none
    if for_request:
        out = _from_request(cur, cid, str(creator_id), for_request)
        if out:
            return out
    if token and token["lane"] == "conversation":
        said = [{"body": task_intents.with_question(cur, t), "author_id": str(t["author_agent_id"]), "turn_id": str(t["id"]), "at": qs.iso(t["created_at"])}
                for t in task_intents._asking_turns(cur, str(creator_id))]
    if not said and refuse:
        raise HTTPException(409, {"code": "persons_words_required",
                                  "message": "This task would run by itself, and no person asked for it here. Name where a person asked: "
                                             "helper_for_task_id (your task) or for_request_id (a request a person sent you or answered). "
                                             "With none of these, ask a person first."})
    return {"parent": None, "said": said}


def parent_for(cur, cid: str, creator_id: Optional[str], tid: str) -> dict:
    """The task that runs by itself which a caller named as the one the new task helps."""
    qs.require_uuid(tid, "helper_for_task_id")
    task = _task(cur, tid, lock=True)
    if not task or str(task["container_id"]) != str(cid):
        raise HTTPException(404, "helper_for_task_id is not a task in this project")
    if not is_hands_free(task):
        raise HTTPException(409, {"code": "not_hands_free",
                                  "message": "Only a task that runs by itself can have helper tasks. Use depends_on."})
    if creator_id:
        cur.execute("SELECT 1 AS hit FROM agent_tasks WHERE task_id=%s AND agent_id=%s LIMIT 1", (tid, creator_id))
        if not cur.fetchone():
            raise HTTPException(403, "only the agent on a task can create a helper for it")
    return _helps(cur, task)["parent"]


def _reaches(cur, start: list[str], goal: str) -> bool:
    seen, frontier = set(), [str(s) for s in start]
    while frontier:
        if goal in frontier:
            return True
        seen.update(frontier)
        cur.execute(f"SELECT depends_on_id FROM task_dependencies WHERE {sql.in_list('task_id')}", (sql.list_param(frontier),))
        frontier = [x for x in {str(r["depends_on_id"]) for r in cur.fetchall()} if x not in seen]
    return False


def check_helper(cur, parent: dict, depends_on: list[str]) -> None:
    """Refuse before the insert: too deep, too many ever, or a circular wait."""
    if int(parent["helper_level"] or 0) >= MAX_HELPER_LEVEL:
        raise HTTPException(409, {"code": "helper_level_limit",
                                  "message": "A level 2 helper cannot create helpers. Do this part in the task itself."})
    if int(parent["helper_count"] or 0) + len(asked_helpers(cur, str(parent["id"]))) >= MAX_HELPERS:
        raise HTTPException(409, {"code": "helper_limit",
                                  "message": f"This task already created {MAX_HELPERS} helpers, the most it can. Do the rest in the task itself."})
    if depends_on and _reaches(cur, depends_on, str(parent["id"])):
        raise HTTPException(409, {"code": "circular_wait",
                                  "message": "This helper would wait for the task that waits for it."})


def link_helper(cur, parent: dict, tid: str) -> None:
    """The parent waits for this helper. Counted for good: finished and cancelled helpers stay in."""
    pid = str(parent["id"])
    cur.execute("UPDATE tasks SET helper_count=helper_count+1 WHERE id=%s AND helper_count<%s", (pid, MAX_HELPERS))
    if not cur.rowcount:
        raise HTTPException(409, {"code": "helper_limit", "message": "This task cannot create more helpers."})
    cur.execute("UPDATE tasks SET helper_parent_task_id=%s, helper_level=%s WHERE id=%s",
                (pid, int(parent["helper_level"] or 0) + 1, tid))
    cur.execute("INSERT INTO task_dependencies (task_id, depends_on_id) VALUES (%s,%s)", (pid, tid))
    log_event(cur, parent["container_id"], "system", None, "task", pid, "helper_created",
              {"helper_task_id": tid, "level": int(parent["helper_level"] or 0) + 1})


def helper_ended(cur, tid: str) -> None:
    """A helper completed or was cancelled: its parent's agent reads the output and goes on."""
    helper = _task(cur, tid)
    if not helper or not helper.get("helper_parent_task_id"):
        return
    parent = _task(cur, str(helper["helper_parent_task_id"]))
    if not parent or parent["status"] != "in_progress":
        return  # Autonomy may be off by now: its agent still waits for this helper
    left = open_helpers(cur, str(parent["id"]))
    if helper["status"] == "completed":
        words = (f"[Helper finished] {helper['title']} (task {tid}). Read its result and change your own work if it needs it.")
    else:
        words = (f"[Helper stopped] {helper['title']} (task {tid}) was cancelled. Replace it or do that part yourself.")
    words += f" Still open: {len(left)}." if left else " No helper is open now."
    _say(cur, parent, words, wake=True)


# ---------------------------------------------------------------- the agent finishes

def check_done(cur, task: dict, minutes: Optional[int] = None, why: Optional[str] = None) -> None:
    """Refuse /done while something this task waits for is open."""
    tid = str(task["id"])
    helpers = [{**h, "id": str(h["id"])} for h in open_helpers(cur, tid)] + asked_helpers(cur, tid)
    if helpers:
        raise HTTPException(409, {"code": "helpers_open", "helpers": helpers,
                                  "message": "Helper tasks are still open. Stop here: you are woken when one ends. A request nobody "
                                             "accepted counts too: close it if you do not need it."})
    words = task_intents.open_ones(cur, tid)
    if words:
        raise HTTPException(409, {"code": "person_message_open", "messages": [task_intents.public(i) for i in words],
                                  "message": "A person wrote on this task and you did not say how you handled it. Handle each "
                                             "message, then POST /api/tasks/{id}/intents/{intent_id}/handled."})
    if minutes is None or not (why or "").strip():
        raise HTTPException(409, {"code": "qa_estimate_required",
                                  "message": "Say how long QA needs: send qa_minutes and qa_minutes_why. Add up the time to start the "
                                             "work, to check each line of the definition of done, and to write down the evidence."})


def hold_for_qa(cur, task: dict, result_json: str, minutes: Optional[int], why: Optional[str]) -> None:
    """The work is in: hold it until QA says something."""
    tid = str(task["id"])
    before = hold_of(task)
    cur.execute("UPDATE tasks SET status='needs_verification', result=%s WHERE id=%s", (result_json, tid))
    cur.execute("DELETE FROM agent_self_wake WHERE task_id=%s", (tid,))
    _set_hold(cur, tid, {"state": WAITING, "failed": int(before.get("failed") or 0), "tries": 0, "request_id": None,
                         "previous_id": _last_request(before), "minutes": minutes, "why": (why or "").strip()})


def _last_request(hold: dict) -> Optional[str]:
    return hold.get("request_id") or hold.get("previous_id")


def own_request(cur, task: dict) -> Optional[dict]:
    """The QA request this hold started, whatever its state."""
    rid = hold_of(task).get("request_id")
    if not rid:
        return None
    cur.execute("SELECT * FROM qa_requests WHERE id=%s", (rid,))
    row = cur.fetchone()
    return dict(row) if row else None


def bind_request(cur, tid: str, rid: str) -> None:
    """Only this request's result counts for the held task from now on. One at a time: a second
    hand-off that raced the first is refused."""
    from portal_backend import qa_handoff

    task = _task(cur, tid, lock=True)
    if not is_hands_free(task) or not waits_for_qa(task) or task["status"] != "needs_verification":
        raise HTTPException(409, "This task does not wait for QA any more.")
    task_pause.refuse_if_paused(task, "A person paused this task. QA starts when it is resumed.")
    if (own_request(cur, task) or {}).get("status") in qa_handoff.OPEN:
        raise HTTPException(409, "QA already has this task.")
    hold = hold_of(task)
    _set_hold(cur, tid, {**hold, "request_id": rid, "previous_id": _last_request(hold)})


def lines_for(cur, source: dict) -> tuple[list[str], str]:
    """The lines QA has to pass for this task as it is now, and the person's words it gets with them."""
    from portal_backend import evidence_parse, qa_handoff

    words, more = brief(cur, source)
    return qa_handoff._clean_lines(evidence_parse.split_dod(source.get("definition_of_done") or "")) + qa_handoff._clean_lines(more), words


def _cancel_open_qa(cur, tid: str, why: str) -> None:
    """The work changes: what QA still tests is old work. The QA agent is free again."""
    from portal_backend import qa_handoff
    from portal_backend.task_completion_support import end_assignments

    cur.execute("SELECT * FROM qa_requests WHERE source_task_id=%s AND kind<>'triage' AND status IN ('requested','running')", (tid,))
    for req in map(dict, cur.fetchall()):
        qa_handoff._cancel_row(cur, req, None, why)
        if req.get("qa_task_id"):
            qa_tid = str(req["qa_task_id"])
            cur.execute("UPDATE tasks SET status='cancelled', completed_at=now() WHERE id=%s AND status NOT IN ('completed','cancelled')", (qa_tid,))
            if cur.rowcount:
                log_event(cur, req["container_id"], "system", None, "task", qa_tid, "cancelled", {"reason": why})
                end_assignments(cur, qa_tid)


def next_qa(cur, task: dict, agent_id: Optional[str]) -> Any:
    """What sends this held task to QA: a callable, or None when its own request is still open or a
    person paused the task (`after_resume` sends it then)."""
    from portal_backend import qa_handoff

    if task_pause.holds(task):
        return None
    own_req = own_request(cur, task)
    if own_req and own_req["status"] in qa_handoff.OPEN:
        if own_req.get("qa_task_id"):
            return None
        # The server stopped before this request got its QA task: nobody will answer it.
        _set_hold(cur, str(task["id"]), {**hold_of(task), "request_id": None, "previous_id": str(own_req["id"])})
        qa_handoff._cancel_row(cur, own_req, None, "Its QA task was never created.")
        task = _task(cur, str(task["id"])) or task
    latest = own_req
    if latest is None and hold_of(task).get("previous_id"):
        cur.execute("SELECT * FROM qa_requests WHERE id=%s", (hold_of(task)["previous_id"],))
        row = cur.fetchone()
        latest = dict(row) if row else None
    tid, cid = str(task["id"]), str(task["container_id"])
    conf = qa_handoff.settings(cur, cid)
    cur.execute("SELECT agent_id FROM agent_tasks WHERE task_id=%s", (tid,))
    authors = {str(r["agent_id"]) for r in cur.fetchall()}
    problem = pd.tools_problem()
    if problem:
        return lambda: stop_now(tid, f"QA cannot run. {problem}")
    if not conf["agent_id"]:
        return lambda: stop_now(tid, "QA cannot run: this project has no QA agent. Choose one in Project settings.")
    if conf["agent_id"] in authors:
        return lambda: stop_now(tid, "QA cannot run: the QA agent did this work itself, and an author never tests their own work.")
    own = qs._json(task.get("qa_on_done"), None) or {}
    who = qa_handoff._who(cur, own.get("by")) or qa_handoff._who(cur, agent_id) or qa_handoff._who(cur, conf["agent_id"])
    spec = {"platform": own.get("platform") or conf.get("default_platform"), "device": own.get("device"),
            "kind": own.get("kind"), "on_fail": "report", "conditions": own.get("conditions"), "held": True}
    hold = hold_of(task)
    if hold.get("minutes"):
        spec.update(minutes=int(hold["minutes"]), time_plan={"minutes": int(hold["minutes"]), "why": hold.get("why"), "extensions": 0})
    return lambda: _send(cid, who, spec, tid, latest)


def _send(cid: str, who: dict, spec: dict, tid: str, latest: Optional[dict]) -> None:
    from portal_backend import qa_handoff

    try:
        qa_handoff.hand_off(cid, who, spec, source_task_id=tid, origin="reopen" if latest else "trigger", previous=latest)
    except HTTPException as e:
        if task_pause.is_paused_refusal(e):
            return  # paused a moment ago: the resume sends it
        said = e.detail.get("message") if isinstance(e.detail, dict) else str(e.detail)
        with db_cursor(readonly=True) as (_, cur):
            task = _task(cur, tid)
            own = own_request(cur, task) if task else None
        if own and own["status"] in qa_handoff.OPEN:
            return  # QA has it already
        stop_now(tid, f"QA could not start: {said}")


def brief(cur, source: dict) -> tuple[str, list[str]]:
    """What QA gets beside the definition of done: the person's words, and the line about them."""
    rows = task_intents.of_task(cur, str(source["id"]))
    if not rows:
        return "", []
    return "The person's own words (they win over everything else here):\n" + task_intents.quote(rows), [WORDS_LINE]


def qa_task_text(req: dict, source: dict, words: str) -> str:
    """The QA task of a hands-free task: how to record the verdicts, what to prove, whose words win."""
    from portal_backend import qa_handoff

    rid, lines = str(req["id"]), qs._json(req.get("acceptance"), [])
    if req.get("platform"):
        text = qa_handoff._task_texts(req, source, None)[1]
        text = text.replace("The result goes back to whoever asked; a person still verifies the work.",
                            "The result goes straight back to the task: no person looks at it in between.")
    else:
        text = "\n".join([
            f"Test the finished work of task {source['id']} ({source['title']}) for QA request {rid} (round {req['round']}).",
            "It has no screen that the project's QA setup names, so run its verification steps yourself in the project and record the real output.",
            "Find the work first: read that task's thread and result for its branch, commit, folder or files.",
            f"Time limit: {req.get('minutes') or 20} minutes. It is given again up to {MAX_EXTENSIONS} times by itself; after that a person decides.",
            f"For each line below: POST /api/qa/requests/{rid}/lines with your run token and "
            '{"agent_id": "<you>", "line": <n>, "verdict": "pass|fail|blocked|inconclusive", "command": "<what you ran>", "output": "<what it printed>"}.',
            "A line you could not check is blocked, never pass. Every line needs a verdict.",
            "Prove these lines:", *[f"{i}. {t}" for i, t in enumerate(lines)],
            "Finish with /orcha-done. The result goes straight back to the task: no person looks at it in between."])
    result = qs._json(source.get("result"), None)
    said = result.get("result") if isinstance(result, dict) else None
    parts = [text, words, f"What the agent says it did:\n{str(said)[:3000]}" if said else ""]
    return "\n\n".join(p for p in parts if p)


def requested_by_task(cur, req: dict) -> dict:
    """Where an accepted task request comes from, {parent, said}, as `origin_of` settled it when the
    request was sent: its place among the helpers was counted then. A request from before the
    project's Autonomy was on has neither, and a person approves that task (project_defaults.apply)."""
    if req.get("originating_task_id"):
        task = _task(cur, str(req["originating_task_id"]), lock=True)
        if is_hands_free(task):
            task_pause.refuse_if_paused(task, "A person paused the task that asked for this. Leave the request open: you are woken for it "
                                              "when the task is resumed.")
            if task["status"] != "in_progress":
                raise HTTPException(409, {"code": "task_not_in_progress",
                                          "message": f"The task that asked for this is '{task['status']}' and no longer waits for it. Reject this request."})
            if int(task["helper_level"] or 0) < MAX_HELPER_LEVEL and int(task["helper_count"] or 0) < MAX_HELPERS:
                return {"parent": task, "said": []}
    return {"parent": None, "said": (qs._json(req.get("detail"), None) or {}).get("said") or []}


# ---------------------------------------------------------------- QA time

def time_plan(req: dict) -> dict:
    value = qs._json(req.get("time_plan"), None)
    return value if isinstance(value, dict) else {}


def _unjudged(cur, req: dict) -> list[int]:
    from portal_backend import qa_handoff

    return [x["index"] for x in qa_handoff._line_results(cur, req) if not x["verdict"]]


def extend(cur, req: dict, *, ran: Optional[float] = None) -> Optional[dict]:
    """The same time again for a run that used up its time, or None: no estimate, or no extension left.
    `ran` is the run time so far: the new time starts there."""
    plan = time_plan(req)
    used = int(plan.get("extensions") or 0)
    if not plan.get("minutes") or used >= MAX_EXTENSIONS:
        return None
    plan = {**plan, "extensions": used + 1, "extended_at": qs.now().isoformat()}
    if ran is not None:
        plan["ran"] = round(ran, 2)
    cur.execute("UPDATE qa_requests SET time_plan=%s WHERE id=%s", (qs.dumps(plan), str(req["id"])))
    log_event(cur, req["container_id"], "system", None, "qa_request", str(req["id"]), "qa_time_extended",
              {"extension": used + 1, "of": MAX_EXTENSIONS, "minutes": plan["minutes"]})
    return plan


def more_time(cur, req: dict, session: dict) -> bool:
    """A session stopped at its time with lines nobody judged: the request stays open for the next
    session, which gets the same time again. A failure already found ends the run at once."""
    from portal_backend import qa_handoff, qa_time

    if not time_plan(req) or not qa_time.reached(session) or not _unjudged(cur, req):
        return False
    if qa_handoff.rollup(cur, req)[0] == "failed":
        return False
    plan = extend(cur, req)
    if plan is None or not req.get("qa_task_id"):
        return False
    task = _task(cur, str(req["qa_task_id"]))
    if task and task["status"] not in CLOSED:
        _say(cur, task, _more_time_words(req, plan), wake=True)
    return True


def _more_time_words(req: dict, plan: dict) -> str:
    return (f"[More time] QA needs longer than the estimate: extension {plan['extensions']} of {MAX_EXTENSIONS}, {plan['minutes']} minutes. "
            f"Start a session again with request_id=\"{req['id']}\" and judge only the lines that have no verdict yet.")


def check_qa_task_done(cur, tid: str) -> None:
    """A QA task that just got more time goes on instead of finishing with lines nobody judged."""
    cur.execute("SELECT * FROM qa_requests WHERE qa_task_id=%s AND time_plan IS NOT NULL AND status IN ('requested','running')", (tid,))
    row = cur.fetchone()
    req = dict(row) if row else None
    at = time_plan(req).get("extended_at") if req else None
    if not at or not _unjudged(cur, req):
        return
    cur.execute(f"""SELECT 1 AS hit FROM qa_sessions WHERE request_id=%s AND started_at > {sql.ts_param()}
                    UNION SELECT 1 AS hit FROM qa_output_verdicts WHERE request_id=%s AND created_at > {sql.ts_param()}""",
                (str(req["id"]), at, str(req["id"]), at))
    if not cur.fetchone():
        raise HTTPException(409, {"code": "qa_time_extended", "message": _more_time_words(req, time_plan(req))})


def overdue(cur, cid: str) -> list[str]:
    """QA runs without a device session, by the time their worker really ran: past the estimate they get
    the next extension, one for each check; past the last one the request ends as blocked. Time with no
    worker does not count, and a paused QA task is not looked at. Returns the ended requests."""
    cur.execute("""SELECT q.* FROM qa_requests q WHERE q.container_id=%s AND q.time_plan IS NOT NULL AND q.status IN ('requested','running')
                     AND q.qa_task_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM qa_sessions s WHERE s.request_id=q.id)
                     AND NOT EXISTS (SELECT 1 FROM tasks t WHERE t.id=q.qa_task_id AND t.paused_at IS NOT NULL)""", (cid,))
    ended = []
    for req in map(dict, cur.fetchall()):
        cur.execute("""SELECT started_at, ended_at FROM worker_runs WHERE task_id=%s
                          OR run_id IN (SELECT run_id FROM worker_run_tasks WHERE task_id=%s)""", (str(req["qa_task_id"]), str(req["qa_task_id"])))
        spent = sum(max(0.0, ((_when(r["ended_at"]) or qs.now()) - _when(r["started_at"])).total_seconds()) for r in cur.fetchall()) / 60
        plan = time_plan(req)
        if not plan or spent < float(plan.get("ran") or 0) + plan["minutes"]:
            continue
        if extend(cur, req, ran=spent) is None:
            ended.append(str(req["id"]))
    return ended


def _when(value: Any):
    import datetime as dt

    if isinstance(value, str):
        value = dt.datetime.fromisoformat(value)
    if value is not None and value.tzinfo is None:
        value = value.replace(tzinfo=dt.timezone.utc)
    return value


def has_timed_runs(cur, cid: str) -> bool:
    cur.execute("""SELECT 1 AS hit FROM qa_requests WHERE container_id=%s AND time_plan IS NOT NULL
                     AND status IN ('requested','running') LIMIT 1""", (cid,))
    return cur.fetchone() is not None


def end_overdue(cid: str) -> None:
    from portal_backend import qa_handoff

    try:
        with db_cursor() as (conn, cur):
            sources = []
            for rid in overdue(cur, cid):
                req = qa_handoff.load(cur, rid)
                left = ", ".join(str(i + 1) for i in _unjudged(cur, req)) or "none"
                qa_handoff.finish(cur, req, timed_out=f"Lines without a verdict: {left}.")
                if req.get("source_task_id"):
                    sources.append(str(req["source_task_id"]))
            conn.commit()
        for tid in sources:
            follow_up(tid)
    except Exception:  # noqa: BLE001
        logger.exception("QA time check failed for project %s", cid)


# ---------------------------------------------------------------- QA answered

def qa_result(cur, req: dict, source: Optional[dict], result: dict) -> Optional[dict]:
    """What a finished QA request does to its held task, or None when the task is not held. In the
    transaction that finished the request."""
    if not source or not is_hands_free(source) or not waits_for_qa(source) or source["status"] != "needs_verification":
        return None
    if req["kind"] == "triage":
        return None
    tid, cid = str(source["id"]), str(source["container_id"])
    hold = hold_of(source)
    if str(req["id"]) != hold.get("request_id"):
        return {"other": True}  # not the check this task waits for: a report on the thread, nothing more
    failed, tries = int(hold.get("failed") or 0), int(hold.get("tries") or 0) + 1
    why = _not_proven(cur, req, source, result)
    if req["status"] == "failed":
        failed += 1
        top = pd.read(cur, cid)["max_failed_qa_rounds"]
        if failed >= top:
            stop(cur, source, f"QA failed {failed} time{'s' if failed != 1 else ''}, the limit for this project.", failed=failed)
            return {"stopped": True}
        _set_hold(cur, tid, {"state": FIXING, "failed": failed, "tries": 0, "previous_id": str(req["id"])})
        return {"reopen": True, "failed": failed, "limit": top}
    if why:
        if result.get("stop_reason") == "time_limit":
            stop(cur, source, f"QA used its estimated time and {MAX_EXTENSIONS} extensions and is not finished. {result.get('reason') or ''}".strip(), failed=failed)
            return {"stopped": True}
        if tries < MAX_TRIES:
            _set_hold(cur, tid, {**hold, "state": RETRY, "failed": failed, "tries": tries, "reason": why})
            return {"retry": True, "why": why}
        stop(cur, source, f"QA could not check this work: {why}", failed=failed)
        return {"stopped": True}
    if task_pause.holds(_task(cur, tid, lock=True)):
        # GH #343: the pass is kept and looked at again on the resume, with what changed since.
        _set_hold(cur, tid, {**hold, "state": WAITING, "passed": True})
        _say(cur, source, "[Paused] QA passed. This task finishes when a person resumes it.")
        return {"held": True}
    if task_intents.open_ones(cur, tid):
        _set_hold(cur, tid, {"state": FIXING, "failed": failed, "tries": 0, "previous_id": str(req["id"])})
        return {"reopen": True, "message": True}
    _complete(cur, source, req)
    return {"completed": True}


def resumed(cur, tid: str) -> Optional[str]:
    """A person resumed this task: a QA pass that waited is judged now, as if it came in now. In the
    transaction of the resume. Returns the task's status after it."""
    from portal_backend import qa_handoff

    task = _task(cur, tid, lock=True)
    if not task:
        return None
    req = own_request(cur, task) if hold_of(task).get("passed") else None
    if req is None or not waits_for_qa(task) or not is_hands_free(task) or task["status"] != "needs_verification":
        return task["status"]
    hold = {k: v for k, v in hold_of(task).items() if k != "passed"}
    _set_hold(cur, tid, hold)
    task["qa_hold"] = hold
    out = qa_result(cur, req, task, qs._json(req.get("result"), None) or {}) or {}
    if out.get("reopen"):
        qa_handoff._reopen(cur, req, task, "A person wrote on this task while it was paused.")
    elif out.get("completed"):
        qa_handoff.tell_people(cur, req, task)
    after = _task(cur, tid)
    return after["status"] if after else None


def after_resume(tid: str) -> None:
    """After the commit of a resume: QA that could not start while the task was paused. Never raises."""
    from portal_backend import qa_handoff

    try:
        with db_cursor() as (conn, cur):
            task = _task(cur, tid, lock=True)
            if (not is_hands_free(task) or task_pause.holds(task) or not waits_for_qa(task)
                    or task["status"] != "needs_verification"):
                return
            if (own_request(cur, task) or {}).get("status") in qa_handoff.OPEN:
                return  # sent before the pause, maybe a moment ago; `recover` finds one that never got its QA task
            _set_hold(cur, tid, {**hold_of(task), "state": RETRY})
            conn.commit()
    except Exception:  # noqa: BLE001 - the resume already happened; `recover` picks the task up
        logger.exception("QA after the resume failed for task %s", tid)
        return
    follow_up(tid)


def _not_proven(cur, req: dict, source: dict, result: dict) -> Optional[str]:
    """Why this result is not a pass on every line of the newest work, or None."""
    if req["status"] == "cancelled":
        return "the QA run was cancelled."
    if req["status"] != "passed":
        return result.get("reason") or result.get("summary") or "the run could not say."
    lines = result.get("lines") or []
    if not lines:
        return "the run judged no line of the definition of done."
    missing = [x["index"] + 1 for x in lines if x.get("verdict") != "pass"]
    if missing:
        return "no pass for line " + ", ".join(map(str, missing)) + "."
    now, _ = lines_for(cur, source)
    if [t for t in now if t not in {x.get("text") for x in lines}]:
        return "the definition of done changed after this check started."
    if any(s.get("verdict") != "pass" and not s.get("quarantined") for s in result.get("scenarios") or []):
        return "a scenario has no pass."
    if int(req.get("source_work_revision") or 1) != int(source.get("work_revision") or 1):
        return "the result is about older work."
    cur.execute("SELECT agent_id FROM agent_tasks WHERE task_id=%s", (str(source["id"]),))
    authors = {str(r["agent_id"]) for r in cur.fetchall()}
    cur.execute("""SELECT agent_id FROM qa_sessions WHERE request_id=%s UNION
                   SELECT agent_id FROM qa_output_verdicts WHERE request_id=%s""", (str(req["id"]), str(req["id"])))
    if authors & {str(r["agent_id"]) for r in cur.fetchall() if r["agent_id"]}:
        return "the agent that did the work also ran the check."
    return None


def _submitter(cur, task: dict) -> Optional[str]:
    by = (qs._json(task.get("result"), None) or {})
    by = by.get("by_agent_id") if isinstance(by, dict) else None
    cur.execute("SELECT agent_id FROM agent_tasks WHERE task_id=%s", (str(task["id"]),))
    ids = [str(r["agent_id"]) for r in cur.fetchall()]
    return str(by) if by and str(by) in ids else (ids[0] if ids else None)


def _permission(task: dict) -> str:
    return "project_autonomy_after_qa" if task.get("autonomy_source") == pd.PROJECT else "task_autonomy_after_qa"


def _complete(cur, task: dict, req: dict) -> None:
    """QA passed every line: the assigned agent's own acceptance stands and the task completes."""
    from portal_backend.task_approval_policy import ApprovalPhase
    from portal_backend.task_autonomy_service import completion_submission, record_approval
    from portal_backend.task_completion_support import _complete_and_unblock

    tid, cid = str(task["id"]), str(task["container_id"])
    agent = _submitter(cur, task)
    record_approval(cur, task, agent, ApprovalPhase.COMPLETION, completion_submission(task),
                    permission_source=_permission(task))
    _set_hold(cur, tid, None)
    unblocked = _complete_and_unblock(cur, cid, tid)
    log_event(cur, cid, "system", None, "task", tid, "status_changed",
              {"to": "completed", "auto_completed": True, "permission": _permission(task),
               "qa_request_id": str(req["id"]), "autonomy_revision": task["autonomy_revision"], "unblocked": unblocked})
    _say(cur, task, "[Completed] QA passed every line, so this task finished by itself.")
    recompute_agent_status(cur, agent)


def stop(cur, task: dict, reason: str, *, failed: int = 0) -> None:
    """The task needs a person now. One notice: on the thread, to the task's people."""
    from portal_backend import qa_handoff

    tid, cid = str(task["id"]), str(task["container_id"])
    cur.execute("UPDATE tasks SET status='needs_verification' WHERE id=%s AND status='in_progress'", (tid,))
    cur.execute("UPDATE agent_tasks SET assignment_status='done' WHERE task_id=%s AND assignment_status='working' RETURNING agent_id", (tid,))
    for r in cur.fetchall():
        recompute_agent_status(cur, str(r["agent_id"]))
    cur.execute("DELETE FROM agent_self_wake WHERE task_id=%s", (tid,))
    _set_hold(cur, tid, {"state": STOPPED, "failed": failed, "tries": 0, "reason": reason, "previous_id": _last_request(hold_of(task))})
    _say(cur, task, f"[Needs a person] {reason} Reply on this thread to start it again, or verify it yourself.")
    log_event(cur, cid, "system", None, "task", tid, "hands_free_stopped", {"reason": reason, "failed_rounds": failed})
    for person in qa_handoff._people(cur, {"container_id": cid, "requested_by_agent_id": None}, task):
        publish_event(cur, cid, person, "qa_result", {"task_id": tid, "request_id": None, "status": "stopped", "round": failed,
                                                      "reopened": False, "preview": f"{task['title']}: {reason}"[:200]})
    _helper_stopped(cur, task, reason)


def _helper_stopped(cur, helper: dict, reason: str) -> None:
    """A helper stopped: its parent goes on without it."""
    parent = _task(cur, str(helper["helper_parent_task_id"])) if helper.get("helper_parent_task_id") else None
    if not parent or parent["status"] != "in_progress":
        return
    left = open_helpers(cur, str(parent["id"]))
    _say(cur, parent, f"[Helper stopped] {helper['title']} (task {helper['id']}) stopped: {reason} Replace it or do that part yourself: "
                      "this task does not wait for it any more." + (f" Still open: {len(left)}." if left else " No helper is open now."), wake=True)


def _tell(cid: str, tid: str) -> None:
    """The phone and Slack notice of a stop, after its commit. Neither raises."""
    from portal_backend.push_outbox import push_task_verify
    from portal_backend.slack_notify import notify_task_needs_verification

    push_task_verify(cid, tid)
    notify_task_needs_verification(cid, tid)


def stop_now(tid: str, reason: str) -> None:
    with db_cursor() as (conn, cur):
        task = _task(cur, tid, lock=True)
        if not is_hands_free(task) or not waits_for_qa(task):
            return
        stop(cur, task, reason, failed=int(hold_of(task).get("failed") or 0))
        conn.commit()
    follow_up(tid)


def follow_up(tid: str) -> None:
    """After the commit of what ended a QA run: a second try, or the notice of a stop. Never raises."""
    try:
        with db_cursor() as (conn, cur):
            task = _task(cur, tid, lock=True)
            if not task:
                return
            state = hold_of(task).get("state")
            if state == STOPPED:
                if hold_of(task).get("told"):
                    return
                _set_hold(cur, tid, {**hold_of(task), "told": True})
                conn.commit()
                call = lambda: _tell(str(task["container_id"]), tid)  # noqa: E731
            elif state == RETRY and is_hands_free(task) and not task_pause.holds(task):
                _set_hold(cur, tid, {**hold_of(task), "state": WAITING})
                call = next_qa(cur, task, _submitter(cur, task)) or (lambda: None)
                conn.commit()
            else:
                return
        call()
    except Exception:  # noqa: BLE001 - what ended the run already happened
        logger.exception("Hands-free follow-up failed for task %s", tid)


def sources_of(cur, *, session_id: Optional[str] = None, task_id: Optional[str] = None) -> list[str]:
    """The held tasks a QA session or QA task was testing."""
    if session_id:
        cur.execute("""SELECT DISTINCT r.source_task_id AS id FROM qa_requests r JOIN qa_sessions s ON s.request_id=r.id
                        WHERE s.id=%s AND r.source_task_id IS NOT NULL""", (session_id,))
    else:
        cur.execute("SELECT DISTINCT source_task_id AS id FROM qa_requests WHERE qa_task_id=%s AND source_task_id IS NOT NULL", (task_id,))
    return [str(r["id"]) for r in cur.fetchall()]


def after_qa(*, session_id: Optional[str] = None, task_id: Optional[str] = None) -> None:
    try:
        with db_cursor(readonly=True) as (_, cur):
            ids = sources_of(cur, session_id=session_id, task_id=task_id)
    except Exception:  # noqa: BLE001
        logger.exception("Hands-free follow-up could not read its tasks")
        return
    for tid in ids:
        follow_up(tid)


# ---------------------------------------------------------------- a person steps in

def person_wrote(cur, task: dict, person_id: str, body: str, message_id: str) -> Optional[str]:
    """A person's thread message on a hands-free task: kept as written, with the question it answers, and
    open until handled. On a stopped task it also starts the work again with a new count."""
    if not is_hands_free(task) or task["status"] in CLOSED:
        return None
    tid = str(task["id"])
    words = task_intents.with_thread_question(cur, tid, message_id, body)
    iid = task_intents.add(cur, tid, "message", words, author_id=person_id, message_id=message_id)
    if hold_of(task).get("state") == STOPPED and task["status"] == "needs_verification":
        reopen(cur, task, "a person replied")
        _set_hold(cur, tid, {"state": FIXING, "failed": 0, "tries": 0, "previous_id": _last_request(hold_of(task))})
    return iid


def person_said_in_chat(cur, task: dict, turn: dict) -> Optional[str]:
    """The same for words from a chat: they go on the thread too, as the person's."""
    tid, cid, person = str(task["id"]), str(task["container_id"]), str(turn["author_agent_id"])
    cur.execute("INSERT INTO task_messages (task_id, author_id, body) VALUES (%s,%s,%s) RETURNING id",
                (tid, person, f"[From chat] {turn['content']}"))
    mid = str(cur.fetchone()["id"])
    iid = person_wrote(cur, task, person, turn["content"], mid)
    cur.execute("UPDATE task_intents SET source_turn_id=%s, body=%s WHERE id=%s",
                (str(turn["id"]), task_intents.with_question(cur, turn), iid))
    cur.execute("SELECT DISTINCT agent_id FROM agent_tasks WHERE task_id=%s", (tid,))
    for r in cur.fetchall():
        publish_event(cur, cid, str(r["agent_id"]), "task_message",
                      {"task_id": tid, "message_id": mid, "from_agent_id": person, "preview": turn["content"][:120]})
    return iid


def take_back(cur, task: dict, agent_id: str) -> None:
    """The agent takes held work back because a person's message changes it: not a failed round."""
    tid = str(task["id"])
    reopen(cur, task, "a person's message changes the work")
    _set_hold(cur, tid, {"state": FIXING, "failed": int(hold_of(task).get("failed") or 0), "tries": 0, "previous_id": _last_request(hold_of(task))})
    _cancel_open_qa(cur, tid, "The work changed because of a person's message.")


def qa_cancelled(cur, req: dict, why: str) -> None:
    """Its QA run was cancelled: nothing will answer, so the held task needs a person."""
    if not req.get("source_task_id") or req["kind"] == "triage":
        return
    task = _task(cur, str(req["source_task_id"]))
    if (is_hands_free(task) and waits_for_qa(task) and task["status"] == "needs_verification"
            and hold_of(task).get("request_id") == str(req["id"])):
        stop(cur, task, f"The QA run was cancelled: {why}", failed=int(hold_of(task).get("failed") or 0))


def reopen(cur, task: dict, why: str) -> None:
    tid, cid = str(task["id"]), str(task["container_id"])
    cur.execute("UPDATE tasks SET status='in_progress' WHERE id=%s AND status='needs_verification'", (tid,))
    cur.execute("UPDATE agent_tasks SET assignment_status='working' WHERE task_id=%s AND assignment_status='done' RETURNING agent_id", (tid,))
    for r in cur.fetchall():
        recompute_agent_status(cur, str(r["agent_id"]))
    log_event(cur, cid, "system", None, "task", tid, "status_changed", {"to": "in_progress", "reason": why})


def release(cur, task: dict) -> None:
    """The owner took autonomy or QA off this task: a held task is a person's to verify now."""
    if not waits_for_qa(task):
        if hold_of(task):
            _set_hold(cur, str(task["id"]), None)
        return
    _set_hold(cur, str(task["id"]), None)
    _say(cur, task, "[Needs a person] This task no longer runs by itself. Its work is ready for a person to verify.")


def verified(cur, task: dict, person_id: str, approve: bool, feedback: Optional[str]) -> None:
    """A person verified or rejected it: the count starts again, and the feedback is their words. After a
    rejection QA stops the run on the old work: the finished rework gets a new one."""
    if not hold_of(task) and not is_hands_free(task):
        return
    tid = str(task["id"])
    if approve or not is_hands_free(task):
        _set_hold(cur, tid, None)
        return
    _set_hold(cur, tid, {"state": FIXING, "failed": 0, "tries": 0, "previous_id": _last_request(hold_of(task))})
    _cancel_open_qa(cur, tid, "A person sent the work back.")
    if (feedback or "").strip():
        task_intents.add(cur, tid, "message", feedback, author_id=person_id)


def sweep(cur, cid: Optional[str] = None) -> list[str]:
    """Held tasks with no QA request of their own on the way (the server stopped between two steps), and
    stopped tasks whose people did not get their notice yet. A paused task starts no QA."""
    q = """SELECT t.* FROM tasks t WHERE t.qa_hold IS NOT NULL AND t.status='needs_verification'
             AND t.autonomy='on' AND t.autonomy_source IN ('project','person')"""
    args: tuple = ()
    if cid:
        q, args = q + " AND t.container_id=%s", (cid,)
    cur.execute(q, args)
    out = []
    for task in map(dict, cur.fetchall()):
        hold = hold_of(task)
        if hold.get("state") == STOPPED:
            if not hold.get("told"):
                out.append(str(task["id"]))
        elif not task_pause.holds(task):
            own = own_request(cur, task) or {}
            if own.get("status") not in ("requested", "running") or not own.get("qa_task_id"):
                out.append(str(task["id"]))
    return out


def recover(cid: Optional[str] = None, *, older_than_seconds: int = 120) -> int:
    """Pick up what `sweep` finds, once it is clearly not just in between."""
    import datetime as dt

    moved = 0
    try:
        with db_cursor() as (conn, cur):
            ids = []
            for tid in sweep(cur, cid):
                task = _task(cur, tid, lock=True)
                hold = hold_of(task)
                if hold.get("state") == STOPPED:
                    ids.append(tid)
                    continue
                if hold.get("state") not in (WAITING, RETRY):
                    continue
                at = dt.datetime.fromisoformat(hold["at"]) if hold.get("at") else None
                if at and at.tzinfo is None:
                    at = at.replace(tzinfo=dt.timezone.utc)
                if at and (dt.datetime.now(dt.timezone.utc) - at).total_seconds() < older_than_seconds:
                    continue
                _set_hold(cur, tid, {**hold, "state": RETRY})
                ids.append(tid)
            conn.commit()
        for tid in ids:
            follow_up(tid)
            moved += 1
    except Exception:  # noqa: BLE001
        logger.exception("Hands-free recovery failed")
    return moved

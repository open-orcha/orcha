"""Project settings for new tasks: Autonomy and Send to QA (migration 106 / sqlite 036).

`container_task_defaults` holds one row per project that changed them. No row means both are OFF.
`containers.autonomy_level` is retired history and is never read here.

`apply` is the ONE rule every task creation path calls right after its INSERT INTO tasks. With both
settings OFF it changes nothing. Otherwise the task copies the values and carries
`autonomy_source='project'`. A helper task is the exception: it copies Autonomy and Send to QA from the
task it helps, whatever the project settings are now.

A person who turns Autonomy on for one task (`switch_on`) gives it `autonomy_source='person'` and turns
Send to QA on with it. The hands-free rules (`hands_free.py`) look for either source. A task that was
switched on by hand before this rule has no source and keeps its earlier behaviour.
"""

from __future__ import annotations

from typing import Any, Optional

from fastapi import HTTPException

from portal_backend import qa_store as qs
from portal_backend import sql
from portal_backend.agent_status import log_event

ON, OFF = "on", "off"
PROJECT, PERSON = "project", "person"
#: Where the Autonomy of a task that runs by itself can come from.
SOURCES = (PROJECT, PERSON)
_SOURCES_SQL = "autonomy_source IN ('project','person')"
DEFAULT_MAX_FAILED_ROUNDS = 3


def read(cur, cid: str) -> dict:
    """The stored values, OFF when the project never changed them."""
    cur.execute("SELECT * FROM container_task_defaults WHERE container_id=%s", (cid,))
    row = dict(cur.fetchone() or {})
    return {
        "container_id": str(cid),
        "autonomy": row.get("autonomy") or OFF,
        "send_to_qa": row.get("send_to_qa") or OFF,
        "max_failed_qa_rounds": int(row.get("max_failed_qa_rounds") or DEFAULT_MAX_FAILED_ROUNDS),
        "revision": int(row.get("revision") or 0),
        "updated_at": qs.iso(row.get("updated_at")),
        "updated_by_agent_id": str(row["updated_by_agent_id"]) if row.get("updated_by_agent_id") else None,
    }


def autonomy_on(cur, cid: str) -> bool:
    return read(cur, cid)["autonomy"] == ON


def check_pair(autonomy: str, send_to_qa: str) -> None:
    if autonomy == ON and send_to_qa != ON:
        raise HTTPException(422, {
            "code": "autonomy_needs_qa",
            "message": "Autonomy needs Send to QA. Turn on Send to QA, or turn off Autonomy.",
        })


def save(cur, cid: str, who_id: str, *, autonomy: str, send_to_qa: str, max_failed_qa_rounds: int) -> dict:
    """Store the pair, with a record of the change. In the caller's transaction."""
    check_pair(autonomy, send_to_qa)
    before = read(cur, cid)
    after = {"autonomy": autonomy, "send_to_qa": send_to_qa, "max_failed_qa_rounds": max_failed_qa_rounds}
    if all(before[k] == v for k, v in after.items()):
        return before
    cur.execute(
        """INSERT INTO container_task_defaults
             (container_id, autonomy, send_to_qa, max_failed_qa_rounds, revision, updated_at, updated_by_agent_id)
           VALUES (%s,%s,%s,%s,1,%s,%s)
           ON CONFLICT (container_id) DO UPDATE SET
             autonomy=EXCLUDED.autonomy, send_to_qa=EXCLUDED.send_to_qa,
             max_failed_qa_rounds=EXCLUDED.max_failed_qa_rounds,
             revision=container_task_defaults.revision+1,
             updated_at=EXCLUDED.updated_at, updated_by_agent_id=EXCLUDED.updated_by_agent_id""",
        (cid, autonomy, send_to_qa, max_failed_qa_rounds, qs.now(), who_id),
    )
    log_event(cur, cid, "human", who_id, "container", cid, "task_defaults_changed",
              {"from": {k: before[k] for k in after}, "to": after, "applies_to": "new_tasks_only"})
    return read(cur, cid)


def on_done_value(by: Optional[str], source: str = PROJECT) -> dict:
    """`tasks.qa_on_done` as "Send to Quality when finished" stores it, turned on with Autonomy."""
    return {"enabled": True, "platform": None, "device": None, "kind": None, "conditions": None,
            "by": by, "at": qs.now().isoformat(), "source": source}


def apply(cur, cid: Any, tid: str, *, creator_id: Optional[str] = None,
          parent: Optional[dict] = None, words: Optional[str] = None, said: Optional[list[dict]] = None,
          by_person: bool = True) -> dict:
    """Give a new task the project's values. Call it after every INSERT INTO tasks, in the same
    transaction. The root task never comes here. Returns the values the task has now.

    An agent's task with no person's words behind it does not run by itself: it still goes to QA, and
    a person approves it. The routes refuse such a task first (hands_free.origin_of); what is left is
    a request with no person's ask behind it, and work the portal starts for an agent.
    `by_person=False`: the caller cannot show that a person made this task."""
    conf = read(cur, str(cid))
    if parent:
        return _as_helper(cur, conf, str(cid), tid, parent, creator_id)
    if conf["autonomy"] == OFF and conf["send_to_qa"] == OFF:
        return conf
    cur.execute(
        "UPDATE tasks SET autonomy=%s, qa_on_done=%s, autonomy_source=%s WHERE id=%s",
        (conf["autonomy"], qs.dumps(on_done_value(conf["updated_by_agent_id"])), PROJECT, tid),
    )
    if conf["autonomy"] == ON:
        from portal_backend import task_intents

        cur.execute("SELECT workflow_id FROM tasks WHERE id=%s", (tid,))
        step = cur.fetchone()["workflow_id"]
        kept = by_person and task_intents.record_first(cur, str(cid), tid, creator_id=creator_id, parent=None, words=words, said=said)
        if not kept and not step:
            cur.execute("UPDATE tasks SET autonomy='off' WHERE id=%s", (tid,))
            return {**conf, "autonomy": OFF}
    return conf


def _as_helper(cur, conf: dict, cid: str, tid: str, parent: dict, creator_id: Optional[str]) -> dict:
    """A helper runs by itself because the task it helps does. The routes name only such a parent."""
    from portal_backend import task_intents

    source = parent.get("autonomy_source") or PERSON
    by = (qs._json(parent.get("qa_on_done"), None) or {}).get("by")
    cur.execute("UPDATE tasks SET autonomy='on', qa_on_done=%s, autonomy_source=%s WHERE id=%s",
                (qs.dumps(on_done_value(by, source)), source, tid))
    task_intents.record_first(cur, cid, tid, creator_id=creator_id, parent=parent, words=None, said=None)
    return {**conf, "autonomy": ON, "send_to_qa": ON}


def tools_problem() -> Optional[str]:
    """Why work cannot go to QA here: the QA tools are off. None when they are on, and when this portal
    cannot tell (it runs without the QA package or the project folder)."""
    from portal_backend import qa_setup_routes

    state = qa_setup_routes.tools_state()
    if state["tools_on"]:
        return None
    if state["can_enable"]:
        return "The QA tools are off for this project. Turn them on in the Quality tab."
    return None if state["reason"] in (qa_setup_routes.NO_PACKAGE, qa_setup_routes.NO_FOLDER) else state["reason"]


def require_tools() -> None:
    """Nothing runs by itself without QA, so Autonomy cannot be turned on while the QA tools are off."""
    problem = tools_problem()
    if problem:
        raise HTTPException(409, {"code": "qa_tools_required", "message": f"Autonomy needs QA. {problem}"})


def switch_on(cur, task: dict, person_id: str) -> bool:
    """A person turned Autonomy on for one task: it goes to QA when finished, and QA gets what people said
    on it. False for a workflow step and for a QA run's own task: neither goes to QA by itself."""
    from portal_backend import hands_free_agents, task_intents

    tid, cid = str(task["id"]), str(task["container_id"])
    cur.execute("SELECT 1 AS hit FROM qa_runs WHERE task_id=%s", (tid,))
    if task.get("workflow_id") or cur.fetchone():
        return False
    require_tools()
    hands_free_agents.ensure_qa_agent(cur, cid, person_id, agent_id=None, create=True)
    own = qs._json(task.get("qa_on_done"), None)
    if not (isinstance(own, dict) and own.get("enabled")):
        own = on_done_value(person_id, PERSON)
    cur.execute("UPDATE tasks SET qa_on_done=%s, autonomy_source=%s WHERE id=%s",
                (qs.dumps(own), task.get("autonomy_source") or PERSON, tid))
    task_intents.catch_up(cur, task)
    return True


def switched_off(cur, task: dict) -> None:
    """Autonomy went off: the Send to QA that came with a person's switch goes with it, and people get
    their approvals back."""
    from portal_backend import hands_free

    own = qs._json(task.get("qa_on_done"), None)
    if isinstance(own, dict) and own.get("source") == PERSON:
        cur.execute("UPDATE tasks SET qa_on_done=NULL WHERE id=%s", (str(task["id"]),))
    hands_free.release(cur, task)


def as_qa_task(cur, cid: str, tid: str, tested: Optional[dict] = None) -> None:
    """A QA run's own task never goes to QA itself. It runs by itself when the task it tests does
    (`tested`), else it keeps the project's Autonomy."""
    if tested:
        cur.execute("UPDATE tasks SET qa_on_done=NULL, autonomy='on', autonomy_source=%s WHERE id=%s AND workflow_id IS NULL",
                    (tested["autonomy_source"], tid))
        return
    cur.execute("UPDATE tasks SET qa_on_done=NULL, autonomy=%s WHERE id=%s AND autonomy_source=%s AND workflow_id IS NULL",
                (read(cur, cid)["autonomy"], tid, PROJECT))


def open_tasks_with_autonomy(cur, cid: str) -> int:
    """How many unfinished tasks still run by themselves after the project turned Autonomy off."""
    cur.execute(
        f"""SELECT count(*) AS n FROM tasks WHERE container_id=%s AND autonomy='on' AND {_SOURCES_SQL}
             AND NOT is_root AND status NOT IN ('completed','cancelled')""", (cid,))
    return int(cur.fetchone()["n"] or 0)


def turn_off_open_tasks(cur, cid: str, who_id: str) -> list[str]:
    """The owner also wants people back on the open tasks. One change record per task."""
    cur.execute(
        f"""SELECT * FROM tasks WHERE container_id=%s AND autonomy='on' AND {_SOURCES_SQL}
             AND NOT is_root AND status NOT IN ('completed','cancelled')""", (cid,))
    out = []
    for task in map(dict, cur.fetchall()):
        tid = str(task["id"])
        cur.execute(
            """UPDATE tasks SET autonomy='off', autonomy_revision=autonomy_revision+1,
                      autonomy_changed_at=%s, autonomy_changed_by=%s WHERE id=%s""",
            (sql.utcnow(), who_id, tid))
        log_event(cur, cid, "human", who_id, "task", tid, "task_autonomy_changed",
                  {"from": "on", "to": "off", "autonomy_revision": task["autonomy_revision"] + 1,
                   "applies_to": "future_actions_only", "via": "project_setting"})
        switched_off(cur, task)
        out.append(tid)
    return out

"""Agents a hands-free project needs: its QA agent, and one more agent when all suitable ones are
busy. An agent can create one only for a task that runs by itself, up to the project's agent limit
(`containers.max_auto_agents`), which only a person can raise."""

from __future__ import annotations

from typing import Optional

from fastapi import HTTPException

from portal_backend import qa_store as qs
from portal_backend import sql
from portal_backend.agent_status import log_event

QA_ALIAS = "QA"
QA_ROLE = "QA engineer"
QA_PROMPT = """You are the QA engineer of this project. You test finished work and you never change it.
For each QA task: read the person's own words and every acceptance line, run the work the way a person would use it, and
record one verdict for each line with the evidence that shows it. Work with a screen: use the orcha-qa tools. Work without a
screen: run the verification steps and record the real output. Report what you saw, not what you expect. A line you could not
check is blocked, never pass. When the definition of done and the person's words disagree, the person's words win and the line
fails. Never test your own work."""


def insert_agent(cur, cid: str, *, alias: str, role: str, prompt: str, parent_id: Optional[str], auto: bool) -> str:
    try:
        cur.execute(
            """INSERT INTO agents (container_id, alias, role, system_prompt, is_auto_created, parent_agent_id)
               VALUES (%s,%s,%s,%s,%s,%s) RETURNING id""",
            (cid, alias, role, prompt, auto, parent_id))
    except Exception as exc:  # noqa: BLE001 - re-raised unless a unique violation
        if not sql.is_unique_violation(exc):
            raise
        raise HTTPException(409, f"alias '{alias}' already exists in this project") from exc
    return str(cur.fetchone()["id"])


def ensure_qa_agent(cur, cid: str, person_id: str, *, agent_id: Optional[str], create: bool) -> str:
    """The project's QA agent: the one named, the one it has, or a new one when asked."""
    from portal_backend import qa_handoff

    if agent_id:
        conf = qa_handoff.settings(cur, cid)
        who = {"id": person_id}
        qa_handoff.save_settings(cur, cid, who, agent_id=agent_id, default_platform=conf["default_platform"], trigger=conf["trigger"],
                                 on_fail=conf["on_fail"], max_rounds=conf["max_rounds"], auto_triage=conf["auto_triage"],
                                 max_per_run=conf["max_per_run"])
        return agent_id
    conf = qa_handoff.settings(cur, cid)
    if conf["agent_id"]:
        return conf["agent_id"]
    if not create:
        raise HTTPException(409, {"code": "qa_agent_required",
                                  "message": "Send to QA needs a QA agent. Choose an agent, or create one."})
    cur.execute("SELECT alias FROM agents WHERE container_id=%s", (cid,))
    taken = {r["alias"].casefold() for r in cur.fetchall()}
    alias = next(a for a in [QA_ALIAS, *(f"{QA_ALIAS}-{n}" for n in range(2, 1000))] if a.casefold() not in taken)
    aid = insert_agent(cur, cid, alias=alias, role=QA_ROLE, prompt=QA_PROMPT, parent_id=None, auto=False)
    log_event(cur, cid, "human", person_id, "agent", aid, "created", {"alias": alias, "role": QA_ROLE, "kind": "ai", "via": "task defaults"})
    return aid


def idle_agents(cur, cid: str) -> list[dict]:
    """Agents with no unfinished work now, the QA agent left out."""
    from portal_backend import qa_handoff

    qa = qa_handoff.settings(cur, cid)["agent_id"]
    cur.execute(
        """SELECT a.id, a.alias, a.role FROM agents a WHERE a.container_id=%s AND a.kind='ai' AND a.terminated_at IS NULL
             AND NOT EXISTS (SELECT 1 FROM agent_tasks x JOIN tasks t ON t.id=x.task_id
                              WHERE x.agent_id=a.id AND x.assignment_status<>'done'
                                AND t.status IN ('in_progress','ready','pending'))
           ORDER BY a.alias""", (cid,))
    return [{"id": str(r["id"]), "alias": r["alias"], "role": r["role"]} for r in cur.fetchall() if str(r["id"]) != str(qa)]


def create_for_task(cur, task: dict, agent_id: str, *, alias: str, role: str, prompt: str, why: str) -> dict:
    cid, tid = str(task["container_id"]), str(task["id"])
    cur.execute("SELECT max_auto_agents FROM containers WHERE id=%s" + sql.for_update(), (cid,))
    limit = int(cur.fetchone()["max_auto_agents"])
    cur.execute("""SELECT count(*) AS n FROM agents WHERE container_id=%s AND terminated_at IS NULL
                     AND kind='ai' AND is_auto_created""", (cid,))
    used = int(cur.fetchone()["n"])
    if used >= limit:
        raise HTTPException(409, {"code": "agent_limit", "limit": limit, "in_use": used,
                                  "message": f"This project already has {used} agents that agents created (the limit is {limit}). "
                                             "Give the work to an agent that is busy now; it waits for its turn."})
    aid = insert_agent(cur, cid, alias=alias.strip(), role=role.strip(), prompt=prompt, parent_id=agent_id, auto=True)
    log_event(cur, cid, "ai", agent_id, "agent", aid, "created",
              {"alias": alias, "role": role, "kind": "ai", "via": "hands-free task", "task_id": tid, "why": why,
               "idle_agents": [a["alias"] for a in idle_agents(cur, cid)][:20], "at": qs.now().isoformat()})
    return {"agent_id": aid, "alias": alias.strip(), "limit": limit, "in_use": used + 1}

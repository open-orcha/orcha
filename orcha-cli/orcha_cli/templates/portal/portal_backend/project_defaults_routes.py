"""Project settings: Autonomy and Send to QA for every new task (project_defaults.py).

  GET /api/containers/{cid}/task-defaults    the two settings (any member)
  PUT /api/containers/{cid}/task-defaults    change them (a person: owner or manage_autonomy)
"""

from typing import Literal, Optional

from fastapi import HTTPException, Request
from pydantic import BaseModel, Field

from portal_backend import hands_free_agents, project_defaults, qa_handoff, task_intents
from portal_backend.application import app
from portal_backend.database import db_cursor
from portal_backend.guards import require_container, valid_uuid
from portal_backend.identity_routes import require_grant, require_member_read

Switch = Literal["off", "on"]


class TaskDefaults(BaseModel):
    """The values every new task in this project starts with."""

    container_id: str
    autonomy: Switch = Field(description="ON: a new task needs no person after the first ask. Needs send_to_qa ON.")
    send_to_qa: Switch = Field(description="ON: a new task goes to QA when its agent finishes it.")
    max_failed_qa_rounds: int = Field(ge=1, le=10, description="A task that runs by itself stops for a person after this many failed QA rounds.")
    revision: int = Field(ge=0)
    updated_at: Optional[str] = None
    updated_by_agent_id: Optional[str] = None
    updated_by_alias: Optional[str] = None
    qa_agent_id: Optional[str] = Field(default=None, description="The agent that tests. Send to QA needs one.")
    qa_agent_alias: Optional[str] = None
    open_autonomous_tasks: int = Field(default=0, description="Unfinished tasks that run by themselves: from this setting, from a person's switch, and helpers.")
    autonomy_blocked: Optional[str] = Field(default=None, description="Why Autonomy cannot be turned on now: the QA tools are off.")
    tasks_turned_off: list[str] = Field(default_factory=list, description="Open tasks this change turned Autonomy off for.")


class TaskDefaultsUpdate(BaseModel):
    autonomy: Optional[Switch] = Field(default=None, description="Left out: no change.")
    send_to_qa: Optional[Switch] = Field(default=None, description="Left out: no change.")
    max_failed_qa_rounds: Optional[int] = Field(default=None, ge=1, le=10)
    qa_agent_id: Optional[str] = Field(default=None, description="Use this agent for QA.")
    create_qa_agent: bool = Field(default=False, description="Create a QA agent when the project has none.")
    also_open_tasks: bool = Field(default=False, description="With Autonomy OFF: also turn it off for open tasks.")
    actor_agent_id: Optional[str] = Field(default=None, description="The person making the change")


def refuse_agents(request: Request) -> None:
    """A call from an agent's own run can never change what people decide."""
    if task_intents.run_token(request):
        raise HTTPException(403, "only a person can change this setting")


def _out(cur, cid: str, **extra) -> dict:
    conf, qa = project_defaults.read(cur, cid), qa_handoff.settings(cur, cid)
    return {**conf, "updated_by_alias": qa_handoff._alias(cur, conf["updated_by_agent_id"]) or None,
            "qa_agent_id": qa["agent_id"], "qa_agent_alias": qa["agent_alias"], "autonomy_blocked": project_defaults.tools_problem(),
            "open_autonomous_tasks": project_defaults.open_tasks_with_autonomy(cur, cid), **extra}


@app.get("/api/containers/{cid}/task-defaults", response_model=TaskDefaults)
def get_task_defaults(cid: str, request: Request):
    """Autonomy and Send to QA for new tasks. Both are off until a person turns them on."""
    if not valid_uuid(cid):
        raise HTTPException(400, "container_id is not a valid UUID")
    with db_cursor(readonly=True) as (_, cur):
        require_container(cur, cid)
        require_member_read(cur, request, cid)
        return _out(cur, cid)


@app.put("/api/containers/{cid}/task-defaults", response_model=TaskDefaults)
def put_task_defaults(cid: str, body: TaskDefaultsUpdate, request: Request):
    """Change the settings for new tasks. Existing tasks keep their values, unless `also_open_tasks`
    is sent with Autonomy OFF. Autonomy ON with Send to QA OFF is refused (422 autonomy_needs_qa).
    Autonomy needs the QA tools (409 qa_tools_required). Send to QA needs a QA agent (409 qa_agent_required): name one or ask to create one."""
    if not valid_uuid(cid):
        raise HTTPException(400, "container_id is not a valid UUID")
    refuse_agents(request)
    if body.actor_agent_id is not None and not valid_uuid(body.actor_agent_id):
        raise HTTPException(400, "actor_agent_id is not a valid UUID")
    with db_cursor() as (conn, cur):
        require_container(cur, cid)
        who = require_grant(cur, request, cid, body.actor_agent_id, "manage_autonomy")
        now = project_defaults.read(cur, cid)
        autonomy = body.autonomy or now["autonomy"]
        send_to_qa = body.send_to_qa or now["send_to_qa"]
        project_defaults.check_pair(autonomy, send_to_qa)
        if body.also_open_tasks and autonomy == "on":
            raise HTTPException(422, "also_open_tasks only goes with Autonomy off")
        if autonomy == "on" and now["autonomy"] != "on":
            project_defaults.require_tools()
        if send_to_qa == "on":
            hands_free_agents.ensure_qa_agent(cur, cid, str(who["id"]), agent_id=body.qa_agent_id, create=body.create_qa_agent)
        project_defaults.save(cur, cid, str(who["id"]), autonomy=autonomy, send_to_qa=send_to_qa,
                              max_failed_qa_rounds=body.max_failed_qa_rounds or now["max_failed_qa_rounds"])
        turned = project_defaults.turn_off_open_tasks(cur, cid, str(who["id"])) if body.also_open_tasks else []
        conn.commit()
        return _out(cur, cid, tasks_turned_off=turned)

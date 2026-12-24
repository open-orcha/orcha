"""Request and response contracts for task operations endpoints."""

from datetime import datetime
from typing import Literal, Optional
from uuid import UUID

from pydantic import BaseModel, Field

from portal_backend.limits import MAX_FEEDBACK_LEN, MAX_PAYLOAD_LEN


class TaskMessage(BaseModel):
    system_notice: bool = Field(default=False, description="Non-waking, deduplicated system status; anonymous daemon only.")
    system_notice_key: Optional[UUID] = Field(default=None, description="Stable task-scoped retry key for an anonymous system notice; never authorizes a plan or action.")
    wake_notice_key: Optional[UUID] = Field(default=None, description="Stable task-scoped retry key for an anonymous daemon note that wakes assignees: a retry with the same key and content returns the first message and wakes nobody again; never authorizes a plan or action.")
    author_agent_id: Optional[str] = None
    body: str = Field(..., max_length=MAX_PAYLOAD_LEN)
    asks_person: Optional[bool] = Field(
        default=None,
        description="An agent's post only. true: this post asks a person something, so the task shows as Blocked until a "
                    "person writes on the thread. false: the question is no longer open. Left out: neither.",
    )
    # #301: optional attachment refs the client staged via POST .../attachments (uploaded
    # FIRST, then referenced here by stored `id`). Each is re-validated against disk on post
    # (see _validate_attachment_refs) — the client cannot poison the JSONB with arbitrary
    # paths/sizes. Each item: {"id": "<stored basename>", "name": "<display name>"}.
    attachments: Optional[list[dict]] = None


class TaskDone(BaseModel):
    agent_id: str
    result: str = Field(..., max_length=MAX_PAYLOAD_LEN)
    qa_minutes: Optional[int] = Field(
        default=None, ge=1, le=240,
        description="Your estimate of how long QA needs for this work. Required on a task that runs by itself.",
    )
    qa_minutes_why: Optional[str] = Field(
        default=None, max_length=500, description="How you worked the estimate out: what QA has to do, and the time for each part",
    )


class TaskAutonomyUpdate(BaseModel):
    """Only the project owner may change a task's future approval authority."""

    autonomy: Literal["off", "on"]
    actor_agent_id: Optional[str] = Field(
        default=None,
        description="Owner UUID fallback when verified proxy identity is unavailable",
    )


class TaskAutonomyResult(BaseModel):
    task_id: str
    autonomy: Literal["off", "on"]
    autonomy_revision: int = Field(ge=1)
    changed: bool
    changed_at: Optional[datetime] = None
    send_to_qa: bool = Field(default=False, description="This change also turned Send to QA on for the task.")
    qa_agent_alias: Optional[str] = Field(default=None, description="The agent that tests it.")
    qa_agent_created: bool = Field(default=False, description="The project had no QA agent, so this change added one.")


class TaskApprovalRecord(BaseModel):
    id: str
    phase: Literal["plan", "completion"]
    work_revision: int = Field(ge=1)
    requirements_sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    submission_sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    actor_id: str
    actor_kind: Literal["human", "ai"]
    actor_alias: str
    autonomy_at_approval: Literal["off", "on"]
    autonomy_revision: int = Field(ge=1)
    permission_source: str
    approved_at: datetime


class TaskApprovalHistory(BaseModel):
    task_id: str
    approvals: list[TaskApprovalRecord]


class AssignTask(BaseModel):
    actor_agent_id: str = Field(
        ...,
        description="the actor (human or dispatching AI orchestrator) — Orcha#30 + #327",
    )
    agent_id: str = Field(..., description="the AI agent to assign this task to")
    reassign: bool = Field(
        default=False,
        description="if the task already has a DIFFERENT active assignee, release them and reassign (else 409)",
    )


class TaskReadiness(BaseModel):
    """#326 (B3): POST /api/tasks/{tid}/readiness — flip a task between 'not_ready' (held) and
    'ready' (dispatchable). HUMAN-AUTHORITY gated (#327: AI cannot yet flip readiness). Holding
    parks a ready/pending row as 'not_ready' so it leaves the ready-queue and can't be claimed via
    /orcha-next; releasing returns it to 'ready' (or 'pending' if its deps aren't satisfied).
    """

    actor_agent_id: str = Field(
        ..., description="UUID of the human (kind='human') flipping readiness"
    )
    ready: bool = Field(
        ...,
        description="true = release to ready (or pending if deps unmet); false = hold as not_ready",
    )


class TaskReviewerUpdate(BaseModel):
    """PUT /api/tasks/{tid}/reviewer — owner names the human who should verify the task
    (collab v1). null clears it back to 'anyone'. Advisory: /verify stays permissive.
    `actor_agent_id` is the trust-off fallback actor (identity_routes.require_owner)."""

    reviewer_agent_id: Optional[str] = Field(
        default=None,
        description="UUID of the human member to assign as reviewer; null = anyone",
    )
    actor_agent_id: Optional[str] = Field(
        default=None,
        description="acting human's UUID when no trusted proxy identity is present",
    )


class TaskUnassign(BaseModel):
    """#326 (B2): POST /api/tasks/{tid}/unassign — clear the active assignee(s) so the row returns
    to the ready queue (owner==null). HUMAN-AUTHORITY gated (Orcha#30 — a deliberate dispatch reset,
    pairs with #327 AI-can't-assign). Mirrors the release half of the /assign reassign branch.
    """

    actor_agent_id: str = Field(
        ..., description="UUID of the human (kind='human') clearing the assignee"
    )


class TaskVerify(BaseModel):
    approve: bool
    feedback: Optional[str] = Field(default=None, max_length=MAX_FEEDBACK_LEN)
    actor_agent_id: str = Field(
        ..., description="UUID of the human agent verifying (kind='human')"
    )


class TaskCancel(BaseModel):
    """B7 (ISS-23) + #327: force-close a task. A human OR a dispatching AI orchestrator may cancel
    ANY non-root task. reason is required when the actor cancels a task assigned to someone else
    (routed to the displaced owner via the B0 decision primitive)."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the actor (human or AI orchestrator may cancel any non-root task)",
    )
    reason: Optional[str] = Field(default=None, max_length=MAX_FEEDBACK_LEN)


class TaskPauseUpdate(BaseModel):
    """A person pauses or resumes one task (GH #343). Agents cannot."""

    actor_agent_id: Optional[str] = Field(
        default=None,
        description="Human UUID fallback when verified proxy identity is unavailable",
    )
    reason: Optional[str] = Field(
        default=None,
        max_length=500,
        description="Why the task is paused; shown on the badge. Ignored on resume.",
    )


class TaskPauseState(BaseModel):
    """Whether a person has paused a task. Status is unchanged while paused."""

    task_id: str
    paused: bool
    paused_at: Optional[datetime] = None
    paused_by: Optional[str] = None
    paused_by_alias: Optional[str] = None
    reason: Optional[str] = None
    via_workflow: bool = Field(
        default=False,
        description="True when the pause came from pausing the task's workflow",
    )


class TaskPauseResult(TaskPauseState):
    changed: bool
    stopped_runs: list[str] = Field(
        default_factory=list,
        description="Runs on this task asked to stop and save their work (pause only)",
    )
    woken_agent_ids: list[str] = Field(
        default_factory=list,
        description="Assigned agents woken to pick the task back up (resume only)",
    )

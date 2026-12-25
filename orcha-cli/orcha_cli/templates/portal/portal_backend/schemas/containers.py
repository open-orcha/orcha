"""Container, credential, model-setting, and onboarding API schemas."""

from datetime import datetime
from typing import Any, Dict, Literal, Optional

from pydantic import BaseModel, ConfigDict, Field

from portal_backend.limits import MAX_DESC_LEN, MAX_NAME_LEN, MAX_PAYLOAD_LEN


class ContainerCreate(BaseModel):
    name: str = Field(..., max_length=MAX_NAME_LEN)
    description: Optional[str] = Field(default=None, max_length=MAX_DESC_LEN)
    # Multi-project (mig 037): the portal's "New project" flow passes additional=true to
    # create ANOTHER container in this stack (seeding its founding human owner). Without
    # it the historical `orcha init` 1:1:1 contract holds: a second create is a 409.
    additional: bool = Field(
        default=False,
        description="create an additional project even when one already exists "
        "(portal multi-project); omitted/false keeps the 1:1:1 init contract",
    )


class ContainerCreateResponse(BaseModel):
    container_id: str
    root_task_id: str
    # Multi-project additions (additive — CLI callers read container_id only).
    name: Optional[str] = None
    # The seeded founding human (additional=true only); null on the init path,
    # where the CLI registers the human itself via POST .../agents.
    human_agent_id: Optional[str] = None


class ContainerReset(BaseModel):
    # DESTRUCTIVE: `confirm` must equal the current container name.
    actor_agent_id: str
    confirm: str


class ContainerGithubBinding(BaseModel):
    """PUT /api/containers/{cid}/github — bind the container to a code source.

    `repo` is either the plain owner/name of a repository the GitHub App/PAT can
    reach (the portal's Connect-repo modal offers exactly that list), OR the literal
    sentinel `"local"` — Addendum 2's "this project's own working tree" binding,
    served by `portal_backend.local_git` instead of the GitHub API (the route layer
    additionally requires `local_git.available()` before accepting it — this schema
    only enforces SHAPE, not availability). null unbinds. The pattern accepts
    exactly one owner segment + one name segment, or the bare word "local".
    """

    repo: Optional[str] = Field(
        default=None,
        pattern=r"^(local|[\w.-]+/[\w.-]+)$",
        max_length=MAX_NAME_LEN,
        description="GitHub repo as owner/name, or the sentinel 'local'; null = unbind",
    )


class ContainerStatusUpdate(BaseModel):
    status: str = Field(..., description="active|paused|completed|cancelled|failed")
    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )


class LlmKeyUpdate(BaseModel):
    """#294 Item 1: store a per-container Anthropic API key (PUT .../settings/llm-key).
    HUMAN-AUTHORITY gated + audit-logged — writing a credential is a human action, mirroring
    /status and /auto-wake (Orcha#30). The key is sealed by secret_box before it touches the
    DB; the plaintext is never persisted and never returned."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    api_key: str = Field(
        ...,
        min_length=1,
        max_length=512,
        description="the Anthropic API key (plaintext, sealed server-side)",
    )


class LlmKeyActor(BaseModel):
    """Actor-only body for DELETE .../settings/llm-key (human-authority gated)."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )


class LlmKeyTest(BaseModel):
    """#294 Item 1: server-side credential ping (POST .../settings/llm-key/test). HUMAN-AUTHORITY
    gated. `api_key` is OPTIONAL — supply a candidate to test BEFORE saving (the setup flow), or
    omit to test the currently-resolved key (env override > stored)."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    api_key: Optional[str] = Field(
        default=None,
        max_length=512,
        description="candidate key to test; omit to test the stored/resolved key",
    )


class ProviderKeyAgentUse(BaseModel):
    """Opt one stored provider key in (or out) of AGENT RUNS (PUT .../settings/provider-keys/
    {provider}/agent-use, migration 071). HUMAN-AUTHORITY gated + audit-logged, same gate as
    storing the key. When on, the notifier injects the stored key into every agent run on this
    project for the matching runtime (anthropic -> Claude, openai -> Codex), so the run bills the
    API key instead of a Claude/ChatGPT subscription. Strict: a JSON boolean only."""

    model_config = ConfigDict(extra="forbid", strict=True)

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    use_for_agents: bool = Field(
        ...,
        description="true = agent runs on this project bill this API key; false = subscription (default)",
    )


class ProviderKeyAgentUseOut(BaseModel):
    """Response of PUT .../settings/provider-keys/{provider}/agent-use."""

    model_config = ConfigDict(extra="forbid")

    provider: str
    use_for_agents: bool
    agent_runtime: Optional[Literal["claude", "codex", "gemini"]] = Field(
        default=None,
        description="the agent runtime this provider's key is injected into, or null if none",
    )


class ProviderKeyStatus(BaseModel):
    """One provider row of GET .../settings/provider-keys. NEVER carries a secret."""

    provider: str
    name: str
    configured: bool
    source: Optional[Literal["db", "env"]] = None
    masked: Optional[str] = None
    set_at: Optional[datetime] = None
    stored: bool = Field(
        default=False,
        description="a key is stored (sealed) on this project — required for use_for_agents",
    )
    use_for_agents: bool = Field(
        default=False,
        description="agent runs on this project bill this stored key instead of a subscription",
    )
    agent_runtime: Optional[Literal["claude", "codex", "gemini"]] = Field(
        default=None,
        description="the agent runtime this key can serve (anthropic->claude, openai->codex, gemini->gemini), else null",
    )
    agent_only: bool = Field(
        default=False,
        description="this provider's key is used ONLY for agent runs (no Embodent helper uses it yet)",
    )


class ProviderKeyList(BaseModel):
    """GET .../settings/provider-keys."""

    keys: list[ProviderKeyStatus]


class GithubPatUpdate(BaseModel):
    """Orcha Cloud local run gap #1: store a per-container GitHub personal access token
    (PUT .../settings/github-pat). HUMAN-AUTHORITY gated + audit-logged — writing a
    credential is a human action, mirroring /settings/llm-key. The token is sealed by
    secret_box before it touches the DB; the plaintext is never persisted and never
    returned."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    token: str = Field(
        ...,
        min_length=1,
        max_length=512,
        description="the GitHub personal access token (plaintext, sealed server-side)",
    )


class GithubPatActor(BaseModel):
    """Actor-only body for DELETE .../settings/github-pat (human-authority gated)."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )


class GithubPatTest(BaseModel):
    """Server-side credential ping (POST .../settings/github-pat/test). HUMAN-AUTHORITY
    gated. `token` is OPTIONAL — supply a candidate to test BEFORE saving (the setup
    flow), or omit to test the currently-resolved token (env override > stored)."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    token: Optional[str] = Field(
        default=None,
        max_length=512,
        description="candidate token to test; omit to test the stored/resolved token",
    )


class ModelSettingOverride(BaseModel):
    """One per-use-case model override in a PUT .../settings/models body (SPEC-SETTINGS §3).
    `provider`+`model` both present = override that use-case; a use-case OMITTED from the body
    (or sent with both null) is reset to the shipped default. Validated against the #290 catalog
    server-side (llm_util.is_catalog_choice) so a stubbed provider / bogus model can't be stored."""

    key: str = Field(
        ...,
        max_length=64,
        description="the registered use-case key (e.g. 'triage', 'onboarding')",
    )
    provider: Optional[str] = Field(
        default=None,
        max_length=64,
        description="provider id from the catalog; null = reset",
    )
    model: Optional[str] = Field(
        default=None,
        max_length=128,
        description="model id from the catalog; null = reset",
    )


class ModelSettingsUpdate(BaseModel):
    """#294: replace the FULL set of per-container model overrides (SPEC-SETTINGS §2.2 — one PUT
    writes the full overridden set). HUMAN-AUTHORITY gated + audit-logged, like /settings/llm-key
    and /auto-wake — a model swap is a deliberate cost/quality decision. Any registered use-case
    NOT in `use_cases` is reset to its shipped default."""

    actor_agent_id: str = Field(
        ...,
        description="UUID of the human agent performing the action (kind='human')",
    )
    use_cases: list[ModelSettingOverride] = Field(
        default_factory=list,
        description="the full set of overrides to persist",
    )


class ProposeDialogueTurn(BaseModel):
    """One turn in the SPEC-292 turn-based clarify loop."""

    role: Literal["assistant", "user"]
    content: str = Field(..., max_length=MAX_PAYLOAD_LEN)


class ProposeBody(BaseModel):
    """SPEC-292 request body for POST /api/onboarding/propose."""

    cid: str = Field(..., description="container id for the workspace being staffed")
    goal: str = Field(..., max_length=MAX_PAYLOAD_LEN)
    dialogue: list[ProposeDialogueTurn] = Field(default_factory=list)


class ContainerIconUpdate(BaseModel):
    """D14: set (or with null, clear) a project's icon — cosmetic, shared by the portal
    and the desktop app. Validated server-side (portal_backend/project_icons.py)."""

    icon: Optional[Dict[str, Any]] = Field(
        ...,
        description=(
            '{"kind":"emoji","value":"🚀"} or {"kind":"glyph","value":"<name>",'
            '"color":0-9|null}; null resets to the default glyph'
        ),
        examples=[{"kind": "emoji", "value": "🚀"}],
    )
    actor_agent_id: Optional[str] = Field(
        default=None, description="who changed it (for the audit row)"
    )


class ContainerIconResponse(BaseModel):
    container_id: str
    icon: Optional[Dict[str, Any]] = None


class ContainerObjectiveUpdate(BaseModel):
    """Set (or with null / blank, clear) the project's stated objective — what the
    Overview's summary line and every task's goal chain read (``containers.description``,
    mirrored onto the root task's description as template apply does)."""

    objective: Optional[str] = Field(
        ...,
        max_length=MAX_DESC_LEN,
        description="the objective in plain words; null or blank clears it",
        examples=["Ship a checkout that never lets a cart exceed stock."],
    )
    actor_agent_id: Optional[str] = Field(
        default=None, description="who changed it (for the audit row)"
    )


class ContainerObjectiveResponse(BaseModel):
    container_id: str
    objective: Optional[str] = Field(None, description="the stored objective; null when none is set")


# Agent limit (mig 056): containers.max_auto_agents — how many live AI agents created
# FROM suggestions (agents.is_auto_created) the project may hold. Bounds match the UI.
MAX_AUTO_AGENTS_MIN = 1
MAX_AUTO_AGENTS_MAX = 50


class ContainerLimitsUpdate(BaseModel):
    """PUT /api/containers/{cid}/limits — owner-or-manage_agents, audited."""

    max_auto_agents: int = Field(
        ...,
        ge=MAX_AUTO_AGENTS_MIN,
        le=MAX_AUTO_AGENTS_MAX,
        description="how many agents created from suggestions this project may hold (1-50)",
    )
    actor_agent_id: str = Field(
        ...,
        description="UUID of the human (kind='human') changing the limit — an agent can "
        "never raise its own project's cap",
    )


class ContainerLimitsResponse(BaseModel):
    container_id: str
    max_auto_agents: int
    auto_agents_in_use: int = Field(
        ..., description="live AI agents created from suggestions (counted against the limit)"
    )
    min_max_auto_agents: int = MAX_AUTO_AGENTS_MIN
    max_max_auto_agents: int = MAX_AUTO_AGENTS_MAX


class SweepExpiredResponse(BaseModel):
    """Expiry outcomes; reminders preserve the recipient and open request status."""
    escalated_count: int
    request_ids: list[str]
    reminded_count: int
    reminded_request_ids: list[str]


class ContainerSnapshotResponse(BaseModel):
    """GET /api/containers/{cid}: the portal's poll snapshot.

    Documentation only (the route returns a plain dict and is not validated against
    this model). Row objects stay untyped here; the counts are the contract the
    phone apps page and filter against.
    """

    container: Dict[str, Any]
    agents: list[Dict[str, Any]]
    tasks: list[Dict[str, Any]] = Field(
        description="Up to task_limit (max 1000) task rows, root included, ordered "
        "needs_verification, in_progress, other open tasks, then finished ones "
        "(completed, cancelled); then priority, created_at, id. "
        "Page past the cap with GET /api/containers/{cid}/tasks?offset=N."
    )
    requests: list[Dict[str, Any]]
    task_total: int = Field(description="All tasks in the project, root included.")
    request_total: int
    task_open_total: int = Field(
        description="Tasks not completed or cancelled, root excluded."
    )
    request_open_total: int
    task_status_counts: Dict[str, int] = Field(
        description="status -> count over every task in the project, root excluded, "
        "not limited by task_limit. Only statuses with at least one task appear; a "
        "missing status means 0. The sum is task_total minus the root task."
    )

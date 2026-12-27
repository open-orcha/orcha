"""The routes that a paired phone may call. Everything else is refused on the phone door.

The list is what the iPhone and Android apps really use. A new route is closed for phones
until somebody adds it here on purpose; tests/test_phone_door_coverage.py fails when a route
is in neither this list nor the list of computer-only routes next to the test.

Never add: routes that act as an agent (work tokens, runs, inbox answers of agents), pairing
and network settings, provider keys and tokens, project export, import and delete.
"""

_ROUTES = """
PATCH /api/agents/{aid}
PATCH /api/agents/{aid}/auto-wake
GET,PUT /api/agents/{aid}/budget
GET /api/agents/{aid}/config-revisions
GET /api/agents/{aid}/config-revisions/{rev}
POST /api/agents/{aid}/config-revisions/{rev}/restore
GET /api/agents/{aid}/conversation
POST /api/agents/{aid}/conversations
GET /api/agents/{aid}/digest
GET /api/agents/{aid}/inbox
POST /api/agents/{aid}/model
GET /api/agents/{aid}/outbox
GET /api/agents/{aid}/persona
GET,PUT /api/agents/{aid}/reports-to
GET /api/agents/{aid}/resident-runs
POST /api/agents/{aid}/retire
GET /api/agents/{aid}/runs
GET /api/agents/{aid}/runs/{rid}/changes
GET /api/agents/{aid}/runs/{rid}/changes/diff
GET /api/agents/{aid}/runs/{rid}/changes/raw
GET /api/agents/{aid}/runs/{run_id}/stream
GET /api/containers
GET /api/containers/{cid}
GET /api/containers/{cid}/agent-worktrees
POST /api/containers/{cid}/agent-worktrees/actions
GET /api/containers/{cid}/agent-worktrees/actions/{aid}
PUT /api/containers/{cid}/agent-worktrees/settings
PUT /api/containers/{cid}/budget
GET /api/containers/{cid}/budgets
PUT /api/containers/{cid}/github
GET /api/containers/{cid}/github/checks
GET /api/containers/{cid}/github/issues
GET /api/containers/{cid}/github/issues/{number}
GET /api/containers/{cid}/github/pulls
GET /api/containers/{cid}/github/pulls/{number}
POST /api/containers/{cid}/github/start
PUT /api/containers/{cid}/icon
GET,PUT /api/containers/{cid}/limits
GET /api/containers/{cid}/members
GET /api/containers/{cid}/metrics
GET /api/containers/{cid}/metrics/agents/{aid}/spend
GET /api/containers/{cid}/metrics/insights
GET /api/containers/{cid}/metrics/performance
GET /api/containers/{cid}/metrics/performance/agents/{aid}
DELETE,GET,PUT /api/containers/{cid}/notification-prefs
PUT /api/containers/{cid}/notification-prefs/defaults
PUT /api/containers/{cid}/objective
GET /api/containers/{cid}/qa/overview
GET /api/containers/{cid}/qa/requests
GET /api/containers/{cid}/qa/scenarios
GET /api/containers/{cid}/qa/sessions
GET /api/containers/{cid}/qa/setup/readiness
GET /api/containers/{cid}/qa/targets
GET /api/containers/{cid}/qa/triage
GET /api/containers/{cid}/requests
GET,POST /api/containers/{cid}/routines
POST /api/containers/{cid}/routines/preview
GET,PUT /api/containers/{cid}/task-defaults
GET,POST /api/containers/{cid}/tasks
GET /api/containers/{cid}/token-usage
POST /api/containers/{cid}/wakes
GET /api/containers/{cid}/workflow-operations/{idempotency_key}
GET /api/containers/{cid}/workflow-task-search
GET,POST /api/containers/{cid}/workflows
GET /api/containers/{cid}/workflows/capability
POST /api/containers/{cid}/workflows/preview
POST /api/conversations/{conv_id}/end
GET,POST /api/conversations/{conv_id}/turns
POST /api/decisions
GET /api/github/repos
GET /api/me
GET /api/models
GET /api/plan-usage
GET,PUT /api/plan-usage/display
GET,PUT /api/prefs
GET /api/qa/frames/{fid}
GET /api/qa/requests/{rid}
GET /api/qa/scenarios/{scid}
GET /api/qa/sessions/{sid}
GET /api/qa/sessions/{sid}/run
POST /api/requests/{rid}/accept-task
POST /api/requests/{rid}/close
POST /api/requests/{rid}/convert-to-task
POST /api/requests/{rid}/escalate
POST /api/requests/{rid}/nudge
POST /api/requests/{rid}/reject-task
POST /api/requests/{rid}/respond
DELETE,GET,PATCH /api/routines/{rid}
POST /api/routines/{rid}/run
GET /api/routines/{rid}/runs
POST /api/runs/{run_id}/stop
POST /api/tasks/{tid}/accept
GET /api/tasks/{tid}/approvals
POST /api/tasks/{tid}/assign
GET /api/tasks/{tid}/attachments/{stored_name}
PUT /api/tasks/{tid}/autonomy
POST /api/tasks/{tid}/cancel
GET /api/tasks/{tid}/close-implications
GET,POST /api/tasks/{tid}/deliverables
GET /api/tasks/{tid}/deliverables/{did}
GET /api/tasks/{tid}/deliverables/{did}/diff
GET /api/tasks/{tid}/deliverables/{did}/versions/{version}/raw
GET /api/tasks/{tid}/deliverables/{did}/versions/{version}/text
PUT /api/tasks/{tid}/dependencies
GET /api/tasks/{tid}/evidence
POST /api/tasks/{tid}/external-result
POST /api/tasks/{tid}/external-result/{eid}/withdraw
GET /api/tasks/{tid}/goal-chain
POST /api/tasks/{tid}/hold
GET,POST /api/tasks/{tid}/messages
POST /api/tasks/{tid}/outcome
POST /api/tasks/{tid}/outcome/preview
POST /api/tasks/{tid}/prepare
GET /api/tasks/{tid}/qa
PUT /api/tasks/{tid}/qa/on-done
POST /api/tasks/{tid}/reissue-stop
POST /api/tasks/{tid}/reject
POST /api/tasks/{tid}/release-lost-worker
POST /api/tasks/{tid}/retry
PUT /api/tasks/{tid}/reviewer
GET /api/tasks/{tid}/round-context
GET /api/tasks/{tid}/runs
POST /api/tasks/{tid}/stop
POST /api/tasks/{tid}/verify
POST /api/tasks/{tid}/withdraw-from-scope
GET,PATCH /api/workflows/{wid}
GET /api/workflows/{wid}/activity
POST /api/workflows/{wid}/cancel
GET /api/workflows/{wid}/cancellation-check
GET /api/workflows/{wid}/completion-check
POST /api/workflows/{wid}/decisions
POST /api/workflows/{wid}/finish
POST /api/workflows/{wid}/goal/accept
POST /api/workflows/{wid}/hide
POST /api/workflows/{wid}/import
POST /api/workflows/{wid}/import-preview
POST /api/workflows/{wid}/move
PATCH /api/workflows/{wid}/objectives/{oid}
POST /api/workflows/{wid}/objectives/{oid}/accept
POST /api/workflows/{wid}/pause
GET /api/workflows/{wid}/proof
POST /api/workflows/{wid}/release
GET /api/workflows/{wid}/release-check
POST /api/workflows/{wid}/restore
POST /api/workflows/{wid}/resume
POST /api/workflows/{wid}/review-loops/{tid}/resolve
POST /api/workflows/{wid}/review-rounds
POST /api/workflows/{wid}/start
GET /api/workflows/{wid}/start-check
POST /api/workflows/{wid}/steps/{tid}/check-now
POST /api/workflows/{wid}/steps/{tid}/decide
POST /api/workflows/{wid}/steps/{tid}/resolve
POST /api/workflows/{wid}/tasks
GET,POST /api/workflows/{wid}/tasks/{tid}/evidence
POST /api/workflows/{wid}/transfer-owner
GET /api/workflows/{wid}/visibility-check
"""

PHONE_ROUTES: frozenset[tuple[str, str]] = frozenset(
    (method, line.split(" ", 1)[1])
    for line in _ROUTES.strip().splitlines()
    for method in line.split(" ", 1)[0].split(",")
)

# Open on the phone door without a key. They return no project data before the proof is right.
PAIRING_ROUTES: frozenset[tuple[str, str]] = frozenset({
    ("POST", "/api/pair/start"),
    ("POST", "/api/pair/finish"),
})

# A paired phone may remove itself.
DEVICE_ROUTES: frozenset[tuple[str, str]] = frozenset({("DELETE", "/api/pair/device")})

# Fields that say WHO acts. On the phone door they can only be the paired person.
ACTOR_FIELDS = frozenset({
    "actor_agent_id", "author_agent_id", "created_by_agent_id", "for_human_id",
    "human_agent_id", "requester_agent_id", "responder_agent_id", "by_agent_id",
    "granted_by_agent_id", "decided_by_agent_id", "verifier_agent_id", "author_id",
})

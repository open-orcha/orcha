/**
 * One task row as GET /api/containers/{cid} sends it (portal_backend/task_list_query.py): every
 * column of that query, each with a value, so a test sees any field that mapSnapshot drops.
 * tests/test_portal_task_row_fields.py compares these names with the real answer.
 */
export function serverTaskRow(extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: "t1aaaaaa", title: "Build the page", description: "Why", definition_of_done: "It works",
    status: "in_progress", priority: 50, is_root: false, created_by_agent_id: "h1", result: "Built",
    autonomy: "on", autonomy_revision: 2, autonomy_changed_at: "2026-12-25T10:00:00+00:00",
    autonomy_changed_by: "h1", autonomy_source: "person", qa_hold: { state: "waiting" },
    helper_parent_task_id: "t0", helper_level: 1, workflow_id: "w1", work_revision: 3,
    paused_at: "2026-12-25T18:19:08.521248+00:00", paused_reason: "Waiting on legal",
    paused_via_workflow: true, paused_by_alias: "kedar", workflow_hidden: false,
    protocol: { notes: "n" }, reviewer_agent_id: "h1", reviewer: { agent_id: "h1", alias: "kedar", github_login: null },
    review_routing: { routed_via: "owner" }, manager_review: { status: "approved" },
    created_at: "2026-12-25T09:00:00+00:00", started_at: "2026-12-25T09:01:00+00:00",
    completed_at: "2026-12-25T11:00:00+00:00", assignees: ["forge"],
    message_summary: { count: 1, last: { body: "hi", author_alias: "forge", at: "2026-12-25T09:02:00+00:00", is_human: false } },
    plan_decision: { decision: "approve", reason: null, actor: "kedar", at: "2026-12-25T09:03:00+00:00" },
    previous_plan_decision: { decision: "reject", reason: "too long", actor: "kedar", at: "2026-12-25T09:02:30+00:00" },
    plan_message: { body: "Plan", author_alias: "forge", at: "2026-12-25T09:02:00+00:00" },
    runs: { count: 1, latest: { status: "exited", exit_code: 0, started_at: "2026-12-25T09:01:00+00:00", ended_at: "2026-12-25T09:05:00+00:00" } },
    waits_for_person: { reason: "question", text: "Which one?", since: "2026-12-25T09:04:00+00:00", message_id: "m1" },
    ...extra,
  };
}

/** The autonomy switch of a step on the default workflow page (/workflows/:id): the task page's
 *  owner-only rule, confirmation and PUT /api/tasks/{tid}/autonomy. */
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { FlowDetail, FlowTask } from "./flowApi";

const context = vi.hoisted(() => ({ cid: "project", bump: 0, connection: "live", identityPending: false, refresh: async () => {}, snap: { agents: [{ id: "owner", alias: "Olive" }, { id: "bo", alias: "Bo" }] } }));
const authority = vi.hoisted(() => ({ human: { id: "owner", kind: "human", member_role: "owner" } as { id: string; kind: string; member_role: string } | null, reason: null as string | null }));
vi.mock("../../state/SnapshotProvider", async (original) => ({ ...await original<typeof import("../../state/SnapshotProvider")>(), useSnapshot: () => context, useActingAuthority: () => authority }));
import { Run } from "./Run";

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const task = (over: Partial<FlowTask>): FlowTask => ({ id: "t", title: "Build the app", definition_of_done: "done", status: "pending", work_revision: 1, preparation_state: "draft",
  autonomy: "off", autonomy_revision: 1, start_hold: true, human_hold_by: null, assignee_ids: ["bo"], depends_on: [], can_start: false, blockers: [], display_state: { label: "" }, outcomes: [], routes: [], ...over });
const proof = { platforms: [], findings: { items: [], tally: {} }, unit_only: [], watches: [], decisions: [], warnings: [], changed_since_last: [], commits: [], digest: "d1" };
let step: FlowTask;
let puts: { url: string; body: Record<string, unknown> }[];
let detailDown: boolean;
let loseAnswer: boolean;

beforeEach(() => {
  authority.human = { id: "owner", kind: "human", member_role: "owner" };
  step = task({});
  puts = [];
  detailDown = false;
  loseAnswer = false;
  context.bump = 0;
  vi.stubGlobal("fetch", vi.fn(async (url: string, init?: RequestInit) => {
    if (url === "/openapi.json") return json({ paths: { "/api/tasks/{tid}/autonomy": { put: {} }, "/api/tasks/{tid}/approvals": { get: {} } } });
    if (init?.method === "PUT") {
      const body = JSON.parse(String(init.body));
      puts.push({ url, body });
      step = { ...step, autonomy: body.autonomy, autonomy_revision: step.autonomy_revision! + 1 };
      if (loseAnswer) throw new TypeError("Failed to fetch"); // saved, but the answer never arrives
      return json({ task_id: step.id, autonomy: step.autonomy, autonomy_revision: step.autonomy_revision, changed: true });
    }
    if (url.includes("/proof")) return json(proof);
    if (url.startsWith("/api/containers/project/tasks?")) return json({ tasks: [{ ...step, priority: 50, assignees: ["bo"] }], total: 1, has_more: false });
    if (detailDown) return json({ detail: "down" }, 503);
    return json({ id: "w", container_id: "project", title: "Release", goal: "", owner_human_id: "owner", status: "active", launch_enabled: false, revision: 3, tasks: [step],
      progress: { accepted: 0, total: 1, percent: 0 }, completion: { can_finish: false, blockers: [] }, capability: { workflow_human_write: true, reason: null } } satisfies FlowDetail);
  }));
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

const row = () => document.getElementById("workflow-task-t")!;
const page = () => <MemoryRouter initialEntries={["/workflows/w?cid=project"]}><Routes><Route path="/workflows/:workflowId" element={<Run />} /></Routes></MemoryRouter>;
let rerender: ReturnType<typeof render>["rerender"];
async function openStep() {
  ({ rerender } = render(page()));
  fireEvent.click(await screen.findByRole("button", { name: `Open ${step.title}` }));
}
const toggle = () => screen.getByRole("switch", { name: "Task autonomy" });

it.each(["pending", "not_ready", "ready"])("the project owner turns a %s step ON and OFF, each after a confirmation", async (status) => {
  step = { ...step, status };
  await openStep();
  await waitFor(() => expect(toggle()).toBeEnabled());
  expect(within(row()).getByText("Autonomy OFF")).toBeVisible();

  fireEvent.click(toggle());
  expect(puts).toEqual([]);
  fireEvent.click(screen.getByRole("button", { name: "Save ON" }));
  await waitFor(() => expect(within(row()).getByText("Autonomy ON")).toBeVisible());
  expect(puts).toEqual([{ url: "/api/tasks/t/autonomy", body: { autonomy: "on", actor_agent_id: "owner" } }]);

  await waitFor(() => expect(toggle()).toBeEnabled());
  fireEvent.click(toggle());
  fireEvent.click(screen.getByRole("button", { name: "Save OFF" }));
  await waitFor(() => expect(within(row()).getByText("Autonomy OFF")).toBeVisible());
  expect(puts[1].body).toEqual({ autonomy: "off", actor_agent_id: "owner" });
});

it.each(["member", "viewer"])("a %s sees the switch locked, with the reason", async (role) => {
  authority.human = { id: "bo", kind: "human", member_role: role };
  await openStep();
  expect(toggle()).toBeDisabled();
  expect(screen.getByText("Only the human project owner can change task autonomy.")).toBeVisible();
  fireEvent.click(toggle());
  expect(screen.queryByRole("button", { name: "Save ON" })).toBeNull();
  expect(puts).toEqual([]);
});

it.each(["person", "gate", "watch"] as const)("a %s step has no switch: no agent plan or result to approve", async (kind) => {
  step = { ...step, step: { kind } };
  await openStep();
  expect(await screen.findByText("Actions")).toBeVisible();
  expect(screen.queryByRole("switch")).toBeNull();
  expect(within(row()).queryByText(/^Autonomy/)).toBeNull();
});

it("locks the switch while the workflow on screen may be old, and unlocks it after the next good read", async () => {
  await openStep();
  await waitFor(() => expect(toggle()).toBeEnabled());
  detailDown = true;
  context.bump++;
  rerender(page());
  await waitFor(() => expect(toggle()).toBeDisabled());
  expect(screen.getByText("Refresh before making changes.")).toBeVisible();
  detailDown = false;
  context.bump++;
  rerender(page());
  await waitFor(() => expect(toggle()).toBeEnabled());
});

it("reads the workflow again after Check current setting, so the step's row shows the setting", async () => {
  await openStep();
  await waitFor(() => expect(toggle()).toBeEnabled());
  loseAnswer = true;
  fireEvent.click(toggle());
  fireEvent.click(screen.getByRole("button", { name: "Save ON" }));
  const check = await screen.findByRole("button", { name: "Check current setting" });
  expect(within(row()).getByText("Autonomy OFF")).toBeVisible();
  fireEvent.click(check);
  await waitFor(() => expect(within(row()).getByText("Autonomy ON")).toBeVisible());
  expect(puts).toHaveLength(1);
});

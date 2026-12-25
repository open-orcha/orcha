/** The autonomy switch of a step on the workflow page: same owner-only rule, confirmation and
 *  PUT /api/tasks/{tid}/autonomy as the task page. */
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { exampleTask, exampleWorkflow, jsonResponse, workflowSpec, writeCapability } from "./workflowTestFixtures";
import type { WorkflowTask } from "./workflowContract.generated";

const context = vi.hoisted(() => ({ cid: "project", identity: null, identityTrusted: false, identityPending: false, refresh: vi.fn(async () => {}),
  snap: { agents: [{ id: "kedar", alias: "Kedar" }, { id: "andrew", alias: "Andrew" }], tasks: [] } }));
const authority = vi.hoisted(() => ({ human: null as null | { id: string; kind: string; member_role: string }, reason: null as string | null, readOnly: false, pending: false }));
vi.mock("../../shell/Shell", () => ({ Shell: ({ children }: { children: React.ReactNode }) => <main>{children}</main> }));
vi.mock("../../state/SnapshotProvider", async (original) => ({ ...await original<typeof import("../../state/SnapshotProvider")>(), useSnapshot: () => context, useActingAuthority: () => authority }));
import { WorkflowsPage } from "./WorkflowsPage";

const spec = { paths: { ...workflowSpec.paths, "/api/tasks/{tid}/autonomy": { put: {} }, "/api/tasks/{tid}/approvals": { get: {} } } };
let step: WorkflowTask;
let writes: { url: string; body: Record<string, unknown> }[];

beforeEach(() => {
  authority.human = { id: "kedar", kind: "human", member_role: "owner" };
  authority.reason = null;
  context.refresh.mockClear();
  step = exampleTask({ status: "pending", autonomy: "off", autonomy_revision: 1 });
  writes = [];
  // A server that keeps what it is told, so the page shows the saved value only after it reads it again.
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === "/openapi.json") return jsonResponse(spec);
    if (init?.method === "PUT") {
      const body = JSON.parse(String(init.body));
      writes.push({ url, body });
      step = { ...step, autonomy: body.autonomy, autonomy_revision: (step.autonomy_revision ?? 1) + 1 };
      return jsonResponse({ task_id: step.id, autonomy: step.autonomy, autonomy_revision: step.autonomy_revision, changed: true });
    }
    if (url.endsWith("/capability")) return jsonResponse(writeCapability);
    if (url === "/api/workflows/release") return jsonResponse(exampleWorkflow({ capability: writeCapability, tasks: [step] }));
    return jsonResponse({}, 404);
  }));
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

async function openStep() {
  render(<MemoryRouter initialEntries={["/workflows/release?cid=project"]}><WorkflowsPage /></MemoryRouter>);
  fireEvent.click(await screen.findByRole("option", { name: /Build Android/ }));
  return screen.findByRole("switch", { name: "Task autonomy" });
}

it.each(["pending", "not_ready", "ready"])("lets the project owner turn a %s step ON and OFF, each after a confirmation", async (status) => {
  step = { ...step, status };
  await openStep();
  const toggle = () => screen.getByRole("switch", { name: "Task autonomy" });
  await waitFor(() => expect(toggle()).toBeEnabled());
  expect(toggle()).toHaveAttribute("aria-checked", "false");

  fireEvent.click(toggle());
  expect(writes).toEqual([]);
  fireEvent.click(screen.getByRole("button", { name: "Save ON" }));
  expect(await screen.findByText(/Task autonomy ON saved/)).toBeVisible();
  expect(writes).toEqual([{ url: "/api/tasks/build/autonomy", body: { autonomy: "on", actor_agent_id: "kedar" } }]);
  // the step's row shows the new value too, without a reload
  const row = () => screen.getByRole("option", { name: /Build Android/ });
  await waitFor(() => expect(within(row()).getByText("Autonomy ON")).toBeVisible());

  await waitFor(() => expect(toggle()).toBeEnabled());
  fireEvent.click(toggle());
  fireEvent.click(screen.getByRole("button", { name: "Save OFF" }));
  await waitFor(() => expect(writes).toHaveLength(2));
  expect(writes[1].body).toEqual({ autonomy: "off", actor_agent_id: "kedar" });
  await waitFor(() => expect(within(row()).getByText("Autonomy OFF")).toBeVisible());
});

it.each(["member", "viewer"])("shows a %s the switch locked, with the reason", async (role) => {
  authority.human = { id: "andrew", kind: "human", member_role: role };
  const toggle = await openStep();
  expect(toggle).toBeDisabled();
  expect(screen.getByText("Only the human project owner can change task autonomy.")).toBeVisible();
  fireEvent.click(toggle);
  expect(screen.queryByRole("button", { name: "Save ON" })).toBeNull();
  expect(writes).toEqual([]);
});

it("locks the switch of a finished step", async () => {
  step = { ...step, status: "completed" };
  expect(await openStep()).toBeDisabled();
  expect(screen.getByText("Finished tasks keep their recorded autonomy history.")).toBeVisible();
});

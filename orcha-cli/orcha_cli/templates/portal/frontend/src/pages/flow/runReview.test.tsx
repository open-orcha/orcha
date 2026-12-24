import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { FlowDetail, FlowTask } from "./flowApi";

const context = vi.hoisted(() => ({ cid: "project", bump: 0, connection: "live", snap: { agents: [{ id: "owner", alias: "Olive" }, { id: "bo", alias: "Bo" }] } }));
const authority = vi.hoisted(() => ({ human: { id: "owner", kind: "human", member_role: "owner" } }));
vi.mock("../../state/SnapshotProvider", async (original) => ({ ...await original<typeof import("../../state/SnapshotProvider")>(), useSnapshot: () => context, useActingAuthority: () => authority }));
vi.mock("../../shell/Shell", () => ({ Shell: ({ children }: { children: unknown }) => children }));
import { Run } from "./Run";
import { WorkflowsHome } from "./WorkflowsHome";

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const refusal = (message: string, status = 409) => json({ detail: { code: "x", message } }, status);
beforeEach(() => { authority.human = { id: "owner", kind: "human", member_role: "owner" }; });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.useRealTimers(); });

const task = (over: Partial<FlowTask>): FlowTask => ({ id: "t", title: "Step", definition_of_done: "done", status: "pending", work_revision: 1, preparation_state: "prepared",
  start_hold: false, human_hold_by: null, assignee_ids: [], depends_on: [], can_start: false, blockers: [], display_state: { label: "" }, outcomes: [], routes: [], ...over });
const flow = (tasks: FlowTask[], over: Partial<FlowDetail> = {}): FlowDetail => ({ id: "w", container_id: "project", title: "Release", goal: "", owner_human_id: "owner", status: "active",
  launch_enabled: true, revision: 3, tasks, progress: { accepted: 0, total: 1, percent: 0 }, completion: { can_finish: false, blockers: [] }, ...over });
const emptyProof = { platforms: [], findings: { items: [], tally: {} }, unit_only: [], watches: [], decisions: [], warnings: [], changed_since_last: [], commits: [], digest: "d1" };
const gate = task({ id: "g", title: "Your go-ahead", status: "ready", step: { kind: "gate" }, outcomes: [{ name: "go", kind: "success" }, { name: "no_go", kind: "failure" }] });
const page = () => render(<MemoryRouter initialEntries={["/workflows/w?cid=project"]}><Routes><Route path="/workflows/:workflowId" element={<Run />} /></Routes></MemoryRouter>);

function serve(detail: () => unknown, post: (url: string, body: Record<string, unknown>) => Response = () => json(detail()), proof: () => Response = () => json(emptyProof)) {
  const posts: { url: string; body: Record<string, unknown> }[] = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, init?: RequestInit) => {
    if (init?.method === "POST") { const body = JSON.parse(String(init.body)); posts.push({ url, body }); return post(url, body); }
    return url.includes("/proof") ? proof() : json(detail());
  }));
  return posts;
}

it.each([
  ["limit_reached", "agent", "One more round", { kind: "raise_limit", new_max_rounds: 3 }, true],
  ["stalled", "agent", "Run it again", { kind: "resume_stalled" }, true],
  ["limit_reached", "gate", "One more round", { kind: "raise_limit", new_max_rounds: 3 }, false],
  ["stalled", "gate", "Run it again", { kind: "resume_stalled" }, false],
] as const)("a loop at %s on a %s step offers only what the server takes", async (wait, kind, first, sent, asIs) => {
  const t = task({ id: "r", title: "Review", status: "completed", awaiting_loop_decision: wait, step: { kind }, outcomes: [{ name: "go", kind: "success" }, { name: "send_back", kind: "changes" }] });
  const posts = serve(() => flow([t], { repeat_groups: [{ id: "l", name: "Loop", member_tasks: ["r"], review_task: "r", max_rounds: 2, current_round: 2, state: wait }] }));
  page();
  const button = await screen.findByRole("button", { name: first });
  expect(screen.queryByRole("button", { name: "Go" })).toBeNull();
  expect(screen.queryByRole("button", { name: "Send back" })).toBeNull();
  expect(!!screen.queryByRole("button", { name: "Accept as it is" })).toBe(asIs);
  expect(screen.getByRole("button", { name: "Stop here" })).toBeVisible();
  fireEvent.click(button);
  await waitFor(() => expect(posts[0]?.body).toMatchObject({ ...sent, task_id: "r" }));
});

it("a person step without outcomes can be marked done", async () => {
  const posts = serve(() => flow([task({ id: "p", title: "Sign the form", status: "ready", step: { kind: "person" } })]));
  page();
  fireEvent.click(await screen.findByRole("button", { name: "Done" }));
  await waitFor(() => expect(posts[0].url).toBe("/api/workflows/w/steps/p/decide"));
  expect(posts[0].body).not.toHaveProperty("outcome");
});

it("uses an answer that takes longer than the time between two reads", async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  let reads = 0;
  vi.stubGlobal("fetch", vi.fn(async (url: string, init?: RequestInit) => {
    if (url.includes("/proof")) return json(emptyProof);
    const n = ++reads;
    if (n > 1) await new Promise<void>((done, fail) => { setTimeout(done, 2500); init?.signal?.addEventListener("abort", () => fail(new DOMException("", "AbortError"))); });
    return json(flow([task({ id: "a", title: `Read ${n}`, status: "in_progress" })], { revision: n }));
  }));
  page();
  await screen.findAllByText(/Read 1/);
  await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
  expect(Number(/Read (\d)/.exec(document.body.textContent ?? "")![1])).toBeGreaterThan(1);
  expect(reads).toBeLessThan(5);
});

it("says that the proof could not be read, tries again, and then lets the person say Go", async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  let fails = true;
  serve(() => flow([gate]), undefined, () => (fails ? refusal("The proof is busy.", 500) : json(emptyProof)));
  page();
  expect(await screen.findByText(/Couldn't read the proof: The proof is busy\./)).toBeVisible();
  expect(screen.getByRole("button", { name: "Go" })).toBeDisabled();
  fails = false;
  await act(async () => { await vi.advanceTimersByTimeAsync(5_500); });
  await waitFor(() => expect(screen.getByRole("button", { name: "Go" })).toBeEnabled());
});

it("keeps a refusal on the page until the person hides it", async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  serve(() => flow([task({ id: "a", status: "in_progress" })]), () => refusal("Resume the project first."));
  page();
  fireEvent.click(await screen.findByRole("button", { name: "Pause" }));
  expect(await screen.findByText("Resume the project first.")).toBeVisible();
  await act(async () => { await vi.advanceTimersByTimeAsync(6_000); });
  expect(screen.getByText("Resume the project first.")).toBeVisible();
  fireEvent.click(screen.getByRole("button", { name: "Hide this message" }));
  expect(screen.queryByText("Resume the project first.")).toBeNull();
});

it("lists an open objective before Close, and closes when it is met", async () => {
  const done = task({ id: "a", status: "completed" });
  let met = false;
  const detail = () => flow([done], { objectives: [{ id: "o", title: "Fee is right", criteria: "Shown as a percentage", revision: 1, accepted_revision: met ? 1 : null, evidence_valid: true }],
    completion: { can_finish: false, blockers: [{ code: "goal_unaccepted", message: "Accept the goal." }, ...(met ? [] : [{ code: "objectives_unaccepted", message: "Accept every objective." }])] } });
  const posts = serve(detail, (url) => { if (url.includes("/objectives/")) met = true; return json(detail()); });
  page();
  expect(await screen.findByText("Shown as a percentage")).toBeVisible();
  expect(screen.getByRole("button", { name: "Close the release" })).toBeDisabled();
  fireEvent.click(screen.getByRole("button", { name: "Fee is right is met" }));
  await waitFor(() => expect(screen.getByRole("button", { name: "Close the release" })).toBeEnabled());
  expect(posts[0].url).toBe("/api/workflows/w/objectives/o/accept");
  fireEvent.click(screen.getByRole("button", { name: "Close the release" }));
  await waitFor(() => expect(posts.at(-1)!.url).toBe("/api/workflows/w/close"));
});

it("someone who may not answer sees who can, and no button that would be refused", async () => {
  authority.human = { id: "bo", kind: "human", member_role: "member" };
  const denied = ["pause", "cancel", "transfer_owner"].map((action) => ({ action, enabled: false, reason: "workflow_owner_required" }));
  serve(() => flow([gate, task({ id: "mine", title: "Check the text", status: "ready", step: { kind: "person", person_id: "bo" }, outcomes: [{ name: "fine" }] })], { available_actions: denied }));
  page();
  expect(await screen.findByText("Only Olive can answer this.")).toBeVisible();
  for (const name of ["Go", "No-go", "Pause", "Stop"]) expect(screen.queryByRole("button", { name })).toBeNull();
  expect(screen.getByRole("button", { name: "Fine" })).toBeEnabled(); // Bo's own step
});

it("the screenshot takes the focus, closes with Escape and gives the focus back", async () => {
  const step = { task_id: "q", title: "QA", platform: "ios", scope: "full", status: "completed", outcome: "pass", rounds: 1, build: { commit: "abcdef1234" }, build_tested: true,
    counts: { passed: 1, failed: 0, blocked: 0, skipped: 0 }, failures: [], scenarios: [], frames: [{ id: "f", caption: "Fee" }] };
  serve(() => flow([gate]), undefined, () => json({ ...emptyProof, platforms: [{ platform: "ios", word: "iOS", checked: true, totals: step.counts, coverage: null, steps: [step] }] }));
  page();
  const frame = await screen.findByRole("button", { name: "Open screenshot: Fee" });
  expect(screen.getByText(/Build QA tested/)).toHaveTextContent("abcdef12");
  frame.focus();
  fireEvent.click(frame);
  const close = screen.getByRole("button", { name: "Close the screenshot" });
  expect(close).toHaveFocus();
  fireEvent.keyDown(close, { key: "Escape" });
  expect(screen.queryByRole("dialog")).toBeNull();
  expect(frame).toHaveFocus();
});

/* ---- the editor and the gallery ---------------------------------------------------------- */

const summary = (key: string) => ({ key, name: `Template ${key}`, version: 1, description: key, icon: "loop", tone: "green", source: "project", stage_count: 1, step_count: 1, gates: 0, watches: 0, outward: 0, thread: [] });
const compiled = (key: string) => ({ template: summary(key), stages: [{ key: "a", title: "A" }], loops: [], roles: [{ key: "owner", label: "Owner", kind: "human" }, { key: "dev", label: "Dev", kind: "ai" }],
  parameters: [{ key: "version", label: "Version", type: "text", default: key }], values: {}, people: [{ id: "owner", alias: "Olive", kind: "human", role: "owner" }, { id: "ai", alias: "Dev one", kind: "ai", role: null }],
  steps: [{ client_key: "s", title: "Do it", kind: "agent", stage: "a", role: "dev", required: false, locked_reason: null, removed: false, platforms: [], irreversible: false, outward: null,
    done_when: "Done", description: "", after: [], loop: null, branches: [], assignee_id: null, added: false }], problems: [], ready: true, default_roles: { dev: "ai" } });
const app = (at: string) => render(<MemoryRouter initialEntries={[at]}><Routes><Route path="/workflows/new" element={<WorkflowsHome />} /><Route path="/workflows" element={<WorkflowsHome />} /><Route path="/workflows/:id" element={<p>run page</p>} /></Routes></MemoryRouter>);

function editorServer(start: () => Response | Promise<Response> = () => json({ id: "new" })) {
  const posts: { url: string; body: Record<string, any> }[] = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, init?: RequestInit) => {
    const body = init?.body ? JSON.parse(String(init.body)) : {};
    if (init?.method === "POST") posts.push({ url, body });
    if (url.endsWith("/compile")) return json(compiled(/workflow-templates\/(\w+)\/compile/.exec(url)![1]));
    if (url.endsWith("/from-template")) return start();
    if (url.includes("workflow-board")) return json({ workflows: [], finished_count: 0, stall_days: 3 });
    if (init?.method === "POST" && url.endsWith("/workflow-templates")) return body.template ? refusal("Pick a key that isn't a built-in template's.", 422) : json(summary("copy"));
    return json({ templates: [summary("one"), summary("two")] });
  }));
  return posts;
}

it("starts each template with its own values, and shows the agents saved with a copy", async () => {
  const posts = editorServer();
  app("/workflows/new?cid=project&template=one");
  await waitFor(() => expect(screen.getByLabelText("Version")).toHaveValue("one"));
  expect(screen.getByLabelText("Dev")).toHaveValue("ai");
  fireEvent.change(screen.getByLabelText("Version"), { target: { value: "typed" } });
  fireEvent.click(screen.getByRole("button", { name: "Templates" }));
  fireEvent.click(await screen.findByRole("button", { name: /Template two/ }));
  await waitFor(() => expect(screen.getByLabelText("Version")).toHaveValue("two"));
  expect(posts.filter((p) => p.url.includes("/two/")).every((p) => p.body.params.version !== "typed")).toBe(true);
});

it("a second press on Start after a lost answer sends the same key, and a changed form a new one", async () => {
  let lost = 0;
  const posts = editorServer(() => { if (++lost < 4) throw new TypeError("Failed to fetch"); return json({ id: "new" }); });
  app("/workflows/new?cid=project&template=one");
  const keys = () => posts.filter((p) => p.url.endsWith("/from-template")).map((p) => p.body.idempotency_key);
  const press = async (n: number) => { await waitFor(() => expect(screen.getByRole("button", { name: "Start" })).toBeEnabled(), { timeout: 3000 }); fireEvent.click(screen.getByRole("button", { name: "Start" })); await waitFor(() => expect(keys()).toHaveLength(n)); };
  await waitFor(() => expect(screen.getByLabelText("Version")).toHaveValue("one"));
  await press(1);
  await press(2);
  fireEvent.change(screen.getByLabelText("Version"), { target: { value: "1.1" } });
  await press(3);
  expect(keys()[0]).toBe(keys()[1]);
  expect(keys()[2]).not.toBe(keys()[0]);
});

it("names a copy in the page, and asks a watch step for its source", async () => {
  const posts = editorServer();
  app("/workflows/new?cid=project&template=one");
  await waitFor(() => expect(screen.getByLabelText("Version")).toHaveValue("one"));
  fireEvent.click(screen.getByRole("button", { name: "Save as this project's" }));
  fireEvent.change(screen.getByLabelText("Name of the copy"), { target: { value: "Our release" } });
  fireEvent.click(screen.getByRole("button", { name: "Save the copy" }));
  expect(await screen.findByText(/Saved as Our release/)).toBeVisible();
  expect(posts.find((p) => p.body.from_key)!.body).toMatchObject({ key: "our_release", name: "Our release" });
  fireEvent.click(screen.getByRole("button", { name: "Add a step after Do it" }));
  fireEvent.click(screen.getByRole("button", { name: /Watch a status/ }));
  expect(screen.getByRole("button", { name: "Add the step" })).toBeDisabled();
  fireEvent.change(screen.getByLabelText(/Status command/), { target: { value: "https://status.example/x" } });
  fireEvent.click(screen.getByRole("button", { name: "Add the step" }));
  await waitFor(() => expect(posts.at(-1)!.body.added?.[0]?.watch).toMatchObject({ adapter: { http: "https://status.example/x" }, state_map: { done: "done", live: "done" } }), { timeout: 3000 });
});

it.each(["/workflows?cid=project", "/workflows/new?cid=project"])("shows why a template was not imported on %s", async (at) => {
  editorServer();
  const { container } = app(at);
  await screen.findByText("Import a template");
  const file = new File([JSON.stringify({ key: "mobile_app_release" })], "t.json", { type: "application/json" });
  if (!file.text) Object.defineProperty(file, "text", { value: async () => JSON.stringify({ key: "mobile_app_release" }) });
  fireEvent.change(container.querySelector("input[type=file]")!, { target: { files: [file] } });
  expect(await screen.findByText("Pick a key that isn't a built-in template's.")).toBeVisible();
});

/** /tasks?task=<id> for a task the snapshot does not hold (it stops at 1000 rows). */
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { ToastProvider } from "../../components/ui";
import { SnapshotProvider } from "../../state/SnapshotProvider";
import { TasksPage } from "./TasksPage";

const row = (id: string, title: string, status: string, extra: Record<string, unknown> = {}) => ({
  id, title, status, priority: 50, assignees: ["forge"], created_by_agent_id: "h1", created_at: "2026-12-01T00:00:00Z",
  definition_of_done: "DoD for " + title, message_summary: { count: 0, last: null }, autonomy: "off", autonomy_revision: 1, is_root: false, ...extra,
});
const jsonRes = (data: unknown, status = 200) => ({ ok: status < 300, status, json: async () => data }) as Response;

let listed: ReturnType<typeof row>[];
let outside: ReturnType<typeof row>[];
let listStatus: number;
let reads: string[];
let writes: { url: string; body: unknown }[];

beforeEach(() => {
  listed = [row("in-list", "In the list", "in_progress")];
  outside = [row("past-cap", "Past the first thousand", "ready")];
  listStatus = 200;
  reads = [];
  writes = [];
  window.scrollTo = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === "/openapi.json") return jsonRes({ paths: { "/api/tasks/{tid}/autonomy": { put: {} }, "/api/tasks/{tid}/approvals": { get: {} } } });
    if (url === "/api/containers") return jsonRes([{ id: "c1", status: "active" }]);
    if (init?.method === "PUT" && url === "/api/tasks/past-cap/autonomy") {
      const body = JSON.parse(String(init.body));
      writes.push({ url, body });
      outside = [{ ...outside[0], autonomy: body.autonomy, autonomy_revision: 2 }];
      return jsonRes({ task_id: "past-cap", autonomy: body.autonomy, autonomy_revision: 2, changed: true });
    }
    if (url.startsWith("/api/containers/c1/tasks?")) {
      const id = new URLSearchParams(url.split("?")[1]).get("task");
      if (id) {
        reads.push(id);
        if (listStatus !== 200) return jsonRes({ detail: "down" }, listStatus);
        const tasks = [...listed, ...outside].filter((t) => t.id === id);
        return jsonRes({ tasks, total: tasks.length, has_more: false });
      }
    }
    if (url === "/api/containers/c1") return jsonRes({
      container: { id: "c1", name: "Orcha", status: "active", autonomy_level: "plan" }, task_total: 1130, requests: [], tasks: listed,
      agents: [{ id: "h1", alias: "kedar", kind: "human", status: "idle", member_role: "owner" }, { id: "a1", alias: "forge", kind: "ai", status: "idle" }],
    });
    if (/\/messages$/.test(url)) return jsonRes({ messages: [] });
    if (/\/runs$/.test(url)) return jsonRes([]);
    return jsonRes({});
  }));
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); localStorage.clear(); sessionStorage.clear(); });

const open = (id: string, more = "") => render(<ToastProvider><SnapshotProvider pollMs={50}>
  <MemoryRouter initialEntries={[`/tasks?task=${id}${more}`]}><TasksPage /></MemoryRouter></SnapshotProvider></ToastProvider>);
const pane = () => document.querySelector<HTMLElement>("#detailMain");

it("opens the task's page, and its autonomy switch saves", async () => {
  open("past-cap");
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("Past the first thousand"));
  expect(pane()!.textContent).toContain("DoD for Past the first thousand");
  expect(screen.queryByText("Task not found")).toBeNull();
  const toggle = () => screen.getByRole("switch", { name: "Task autonomy" });
  await waitFor(() => expect(toggle()).toBeEnabled());
  fireEvent.click(toggle());
  const save = () => screen.getByRole("button", { name: "Save ON" });
  await waitFor(() => expect(save()).toBeEnabled()); // locked while the page checks workflow membership
  fireEvent.click(save());
  await waitFor(() => expect(toggle()).toHaveAttribute("aria-checked", "true"));
  expect(writes).toEqual([{ url: "/api/tasks/past-cap/autonomy", body: { autonomy: "on", actor_agent_id: "h1" } }]);
});

it("opens it when a filter is on: the filter covers only the loaded tasks", async () => {
  open("past-cap", "&status=completed");
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("Past the first thousand"));
  expect(screen.queryByText("is hidden by the current filters")).toBeNull();
});

it("shows a change made elsewhere at the next refresh", async () => {
  open("past-cap");
  await waitFor(() => expect(pane()?.querySelector(".td-title")).toBeTruthy());
  outside = [row("past-cap", "Renamed by someone else", "ready")];
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("Renamed by someone else"));
});

it("keeps an open task on screen when it leaves the loaded list", async () => {
  open("in-list");
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("In the list"));
  expect(reads).toEqual([]); // a task in the list needs no read of its own
  outside = listed.map((t) => ({ ...t, status: "completed" }));
  listed = [];
  await waitFor(() => expect(reads).toContain("in-list"));
  expect(pane()?.querySelector(".td-title")?.textContent).toContain("In the list");
  expect(screen.queryByText("Task not found")).toBeNull();
});

it("keeps an open task on screen when it leaves the loaded list and the read by id fails", async () => {
  open("in-list");
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("In the list"));
  listStatus = 503;
  outside = listed.map((t) => ({ ...t, title: "In the list, finished", status: "completed" }));
  listed = [];
  await waitFor(() => expect(reads.length).toBeGreaterThan(1)); // the first read has failed by now
  expect(pane()?.querySelector(".td-title")?.textContent).toContain("In the list");
  expect(screen.queryByText("Could not load this task")).toBeNull();
  listStatus = 200;
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("In the list, finished"));
});

it("says not found only when the project has no such task", async () => {
  open("gone");
  expect(await screen.findByText("Task not found")).toBeInTheDocument();
  expect(reads).toContain("gone");
});

it("does not call a failed read 'not found', and Try again opens the task", async () => {
  listStatus = 503;
  open("past-cap");
  expect(await screen.findByText("Could not load this task")).toBeInTheDocument();
  expect(screen.queryByText("Task not found")).toBeNull();
  listStatus = 200;
  fireEvent.click(screen.getByRole("button", { name: "Try again" }));
  await waitFor(() => expect(pane()?.querySelector(".td-title")?.textContent).toContain("Past the first thousand"));
});

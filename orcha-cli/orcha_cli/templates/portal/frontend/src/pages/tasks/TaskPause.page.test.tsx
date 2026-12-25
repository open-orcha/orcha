/**
 * Pause and Resume on the real task page, with rows as the server sends them: the pause goes
 * through mapSnapshot and SnapshotProvider, not straight into a component.
 */
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { serverTaskRow } from "../../api/serverTaskRow.testdata";
import { ToastProvider } from "../../components/ui";
import { SnapshotProvider } from "../../state/SnapshotProvider";
import { TasksPage } from "./TasksPage";

const NOT_PAUSED = { paused_at: null, paused_by_alias: null, paused_reason: null, paused_via_workflow: false };
const PAUSED = { paused_at: new Date(Date.now() - 5 * 60_000).toISOString(), paused_by_alias: "kedar", paused_reason: null, paused_via_workflow: false };

let pause: typeof NOT_PAUSED | typeof PAUSED; // what the server has stored
let holdLoads: boolean; // project loads stay on their way until released
let held: (() => void)[];
let refuse: boolean;

const jsonRes = (data: unknown, status = 200) => ({ ok: status < 300, status, json: async () => data }) as Response;
const project = () => ({
  container: { id: "c1", name: "Orcha", status: "active", autonomy_level: "plan" },
  agents: [{ id: "h1", alias: "kedar", kind: "human", status: "idle" }, { id: "a1", alias: "forge", kind: "ai", status: "idle" }],
  tasks: [serverTaskRow({ qa_hold: null, waits_for_person: null, completed_at: null, workflow_id: null, ...pause })],
  requests: [],
});

beforeEach(() => {
  pause = NOT_PAUSED;
  holdLoads = false;
  held = [];
  refuse = false;
  window.scrollTo = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    const write = /\/api\/tasks\/t1aaaaaa\/(pause|resume)$/.exec(url);
    if (write && init?.method === "POST") {
      if (refuse) return jsonRes({ detail: "a finished task cannot be paused" }, 409);
      pause = write[1] === "pause" ? PAUSED : NOT_PAUSED;
      return jsonRes({
        task_id: "t1aaaaaa", paused: write[1] === "pause", changed: true, paused_at: pause.paused_at, paused_by: null,
        paused_by_alias: pause.paused_by_alias, reason: null, via_workflow: false, stopped_runs: [], woken_agent_ids: [],
      });
    }
    if (url === "/openapi.json") return jsonRes({ paths: {} });
    if (url === "/api/containers") return jsonRes([{ id: "c1", status: "active" }]);
    if (url === "/api/containers/c1") {
      const answer = jsonRes(project()); // read now, so a held load carries the state of this moment
      if (holdLoads) await new Promise<void>((done) => held.push(done));
      return answer;
    }
    if (/\/messages$/.test(url)) return jsonRes({ messages: [] });
    if (/\/runs$/.test(url)) return jsonRes([]);
    return jsonRes({});
  }));
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

const POLL_MS = 60;
const open = (url = "/tasks?task=t1aaaaaa") => render(
  <MemoryRouter initialEntries={[url]}>
    <ToastProvider><SnapshotProvider pollMs={POLL_MS}><TasksPage /></SnapshotProvider></ToastProvider>
  </MemoryRouter>,
);
// by attribute, not by role: a role lookup walks the whole page and is slow on a busy machine
const shown = () => [...document.querySelectorAll("[data-task-pause]")].map((b) => b.textContent);
const press = () => fireEvent.click(document.querySelector("[data-task-pause]")!);
const waitForButton = (name: "Pause" | "Resume") => waitFor(() => {
  expect(shown().length).toBeGreaterThan(0);
  expect(new Set(shown())).toEqual(new Set([name]));
});
const release = () => act(async () => { held.splice(0).forEach((done) => done()); await Promise.resolve(); });

describe("a paused task on the task page", () => {
  it("shows who paused it and Resume after a page load, also in the task list", async () => {
    pause = PAUSED;
    open();
    await waitForButton("Resume");
    expect(document.querySelector(".td-pause-chip")?.textContent).toMatch(/Paused by kedar/);
    expect(document.querySelector(".tl-pausechip")?.textContent).toMatch(/Paused by kedar/);
  });

  it("shows Resume next to the label on a phone's full page, where Properties is closed", async () => {
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: /max-width/.test(query), media: query, addEventListener: () => {}, removeEventListener: () => {},
      addListener: () => {}, removeListener: () => {},
    }));
    pause = PAUSED;
    open("/tasks?task=t1aaaaaa&full=1");
    await waitForButton("Resume");
    const summary = document.querySelector(".td-meta-full");
    expect(summary?.querySelector(".td-pause-chip")?.textContent).toMatch(/Paused by kedar/);
    expect(summary?.querySelector("[data-task-pause]")?.textContent).toBe("Resume");
  });

  it("changes the label and the button when the server confirms, before any project load ends", async () => {
    open();
    await waitForButton("Pause");
    holdLoads = true;
    await waitFor(() => expect(held.length).toBeGreaterThan(0)); // a load with the old state is on its way
    press();
    await waitForButton("Resume");
    expect(document.querySelector(".tl-pausechip")?.textContent).toMatch(/Paused by kedar/);

    // the old load ends now, after the pause: it must not bring "Pause" back
    const [oldLoad] = held.splice(0, 1);
    await act(async () => { oldLoad(); await new Promise((r) => setTimeout(r, 0)); });
    expect(shown()).not.toContain("Pause");
    expect(document.querySelector(".td-pause-chip")).not.toBeNull();

    press();
    await waitForButton("Pause");
    expect(document.querySelector(".td-pause-chip, .tl-pausechip")).toBeNull();
    holdLoads = false;
    await release();
    expect(shown()).not.toContain("Resume");
  });

  it("a newer project load still wins, for example when another person resumes the task", async () => {
    open();
    await waitForButton("Pause");
    press();
    await waitForButton("Resume");
    pause = NOT_PAUSED;
    await waitForButton("Pause");
    expect(document.querySelector(".td-pause-chip")).toBeNull();
  });

  it("keeps the old state when the server refuses", async () => {
    open();
    refuse = true;
    await waitForButton("Pause");
    press();
    await screen.findByText(/Pause failed \(409\)/);
    expect(shown()).not.toContain("Resume");
  });
});

/**
 * Settings → Execution › New tasks (mig 106): Autonomy and Send to QA for new tasks. Autonomy turns
 * Send to QA on with it and locks it; a project with no QA agent picks or creates one first; turning
 * Autonomy off asks about the open tasks; an older server shows nothing.
 */
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { resetIdentity } from "../../cloud/identity";
import { ToastProvider } from "../../components/ui";
import { extensions, type Identity } from "../../extensions";
import { inQa, qaStopReason } from "../../lib/qaHold";
import { selectAttention } from "../../state/attention";
import { SnapshotProvider } from "../../state/SnapshotProvider";
import type { Snapshot } from "../../types";
import { SettingsPage } from "./SettingsPage";

const OFF = { container_id: "c1", autonomy: "off", send_to_qa: "off", max_failed_qa_rounds: 3, revision: 0, qa_agent_id: "q1", qa_agent_alias: "QA", open_autonomous_tasks: 0, tasks_turned_off: [] };
let conf: Record<string, unknown> | null;
let puts: Record<string, unknown>[] = [];
const ORIG = { i: extensions.identity, t: extensions.identityTrusted };
const res = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function show(role: Identity["member_role"] = "owner") {
  extensions.identity = async () => ({ agent_id: "h1", alias: "kedar", member_role: role, grants: [] }) as unknown as Identity;
  extensions.identityTrusted = () => true;
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === "/api/containers/c1/task-defaults") {
      if (!conf) return res({ detail: "Not Found" }, 404);
      if (init?.method === "PUT") {
        const body = JSON.parse(String(init.body));
        puts.push(body);
        conf = { ...conf, ...body, ...(body.create_qa_agent ? { qa_agent_id: "q9", qa_agent_alias: "QA" } : {}), tasks_turned_off: body.also_open_tasks ? ["t1", "t2"] : [] };
      }
      return res(conf);
    }
    if (url === "/api/containers") return res({ containers: [{ id: "c1", name: "Orcha", status: "active" }] });
    if (url === "/api/containers/c1") return res({
      container: { id: "c1", name: "Orcha", status: "active" },
      agents: [{ id: "h1", alias: "kedar", kind: "human", member_role: role }, { id: "a1", alias: "Dev", kind: "ai" }], tasks: [], requests: [],
    });
    if (url.startsWith("/api/me")) return res({ identity: null, trusted: false });
    return res({});
  }));
  window.history.replaceState(null, "", window.location.pathname + "#tab=execution");
  render(<ToastProvider><SnapshotProvider><MemoryRouter><SettingsPage /></MemoryRouter></SnapshotProvider></ToastProvider>);
}
const autonomy = () => screen.findByRole("switch", { name: "Autonomy for new tasks" });
const qa = () => screen.findByRole("switch", { name: "Send new tasks to QA" });
const click = async (el: HTMLElement) => { await act(async () => { fireEvent.click(el); }); };
const ready = async (el: HTMLElement) => { await waitFor(() => expect(el).not.toBeDisabled()); return el; };

beforeEach(() => { conf = { ...OFF }; puts = []; localStorage.clear(); resetIdentity(); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); extensions.identity = ORIG.i; extensions.identityTrusted = ORIG.t; });

describe("Settings: new tasks", () => {
  it("both start off, and Autonomy turns on both in one change", async () => {
    show();
    const a = await ready(await autonomy());
    expect(a).toHaveAttribute("aria-checked", "false");
    expect(await qa()).toHaveAttribute("aria-checked", "false");
    await click(a);
    await waitFor(() => expect(puts).toEqual([{ autonomy: "on", send_to_qa: "on", actor_agent_id: "h1" }]));
    await waitFor(async () => expect(await qa()).toHaveAttribute("aria-checked", "true"));
    expect(await qa()).toBeDisabled();
    await click(await screen.findByRole("button", { name: "More failed QA rounds" }));
    await waitFor(() => expect(puts[1]).toEqual({ max_failed_qa_rounds: 4, actor_agent_id: "h1" }));
  });

  it("Send to QA alone leaves Autonomy off", async () => {
    show();
    await click(await ready(await qa()));
    await waitFor(() => expect(puts).toEqual([{ send_to_qa: "on", actor_agent_id: "h1" }]));
    expect(await autonomy()).toHaveAttribute("aria-checked", "false");
    expect(screen.queryByText("Failed QA rounds")).toBeNull();
  });

  it("with no QA agent it asks who tests, and changes nothing before the answer", async () => {
    conf = { ...OFF, qa_agent_id: null, qa_agent_alias: null };
    show();
    await click(await ready(await autonomy()));
    expect(puts).toEqual([]);
    fireEvent.change(await screen.findByRole("combobox", { name: /QA agent/ }), { target: { value: "a1" } });
    await click(screen.getByRole("button", { name: "Turn on" }));
    await waitFor(() => expect(puts).toEqual([{ autonomy: "on", send_to_qa: "on", qa_agent_id: "a1", actor_agent_id: "h1" }]));
  });

  it("turning Autonomy off asks about the open tasks", async () => {
    conf = { ...OFF, autonomy: "on", send_to_qa: "on", open_autonomous_tasks: 2 };
    show();
    await click(await ready(await autonomy()));
    expect(puts).toEqual([]);
    await click(await screen.findByRole("button", { name: "Also open tasks" }));
    await waitFor(() => expect(puts).toEqual([{ autonomy: "off", also_open_tasks: true, actor_agent_id: "h1" }]));
    expect(await screen.findByText(/Also turned off for 2 open tasks/)).toBeInTheDocument();
  });

  it("a member without the permission reads why", async () => {
    show("member");
    expect(await screen.findByTestId("task-defaults-reason")).toHaveTextContent("manage_autonomy");
    expect(await autonomy()).toBeDisabled();
  });

  it("an older server shows nothing", async () => {
    conf = null;
    show();
    await screen.findByText("Agent workspace");
    expect(screen.queryByText("New tasks")).toBeNull();
  });
});

describe("a task held for QA", () => {
  const snap = (state?: string) => ({
    container: { id: "c1" }, agents: [], requests: [],
    tasks: [{ id: "t1", title: "T", status: "needs_verification", autonomy: "on", ...(state ? { qa_hold: { state, reason: "QA failed 3 times." } } : {}) }],
  }) as unknown as Snapshot;
  it.each([["waiting", 0], ["retry", 0], ["stopped", 1], [undefined, 1]])("state %s counts %i for a person", (state, n) => {
    expect(selectAttention(snap(state), null).items).toHaveLength(n as number);
  });
  it("says why it stopped", () => {
    expect(qaStopReason({ status: "needs_verification", qa_hold: { state: "stopped", reason: "QA failed 3 times." } })).toBe("QA failed 3 times.");
    expect(qaStopReason({ status: "needs_verification", qa_hold: { state: "waiting" } })).toBeNull();
    expect(inQa({ status: "in_progress", qa_hold: { state: "waiting" } })).toBe(false);
  });
});

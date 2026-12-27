/**
 * PhoneAccessPanel: the phone access switch, one pairing at a time with a one-time code,
 * and the paired phones with Remove. The server is stubbed with a small state machine.
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PairingPanel } from "./PairingModal";
import { PhoneAccessPanel, POLL_MS, type PhoneAccess } from "./PhoneAccessPanel";

const BASE = "/api/containers/c1/pairing";
const phone = (id: string, label: string) => ({
  id, label, platform: "ios", person: "kedar", created_at: "2026-12-27T10:00:00+00:00", last_used_at: null,
});
interface Sent { method: string; url: string; body: Record<string, unknown> | undefined; keepalive?: boolean }

let state: PhoneAccess;
let sent: Sent[];
let refuseCode: { status: number; detail: unknown } | null;
let down: boolean;
let made: number;

const of = (method: string, end: string) => sent.filter((c) => c.method === method && c.url.endsWith(end));

beforeEach(() => {
  state = {
    enabled: true, open: true, available: true, reason: null, port: 9004,
    addresses: [{ address: "192.168.1.20", kind: "wifi" }, { address: "10.8.0.2", kind: "private" }],
    code: { live: false, wrong_tries: 0, ended: null, needs_confirmation: false }, phones: [],
  };
  sent = []; refuseCode = null; down = false; made = 0;
  vi.useFakeTimers({ shouldAdvanceTime: true });
  global.fetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input), method = init?.method ?? "GET";
    const body = init?.body ? JSON.parse(String(init.body)) as Record<string, unknown> : undefined;
    sent.push({ method, url, body, keepalive: init?.keepalive });
    if (down) throw new TypeError("Failed to fetch");
    const json = (data: unknown, status = 200) => ({ ok: status < 400, status, json: async () => data }) as unknown as Response;
    if (url === BASE + "/phones") return json(structuredClone(state));
    if (url === BASE + "/access") {
      state = { ...state, enabled: body!.enabled === true, open: body!.enabled === true };
      return json(structuredClone(state));
    }
    if (url === BASE + "/code" && method === "DELETE") {
      state.code = { ...state.code, live: false, ended: "cancelled" };
      return json({ cancelled: true });
    }
    if (url === BASE + "/code") {
      if (refuseCode && !body!.confirmed && !body!.human_agent_id) return json({ detail: refuseCode.detail }, refuseCode.status);
      made += 1;
      state.code = { live: true, wrong_tries: 0, ended: null, needs_confirmation: false };
      const address = (body!.address as string | null) ?? "192.168.1.20";
      return json({
        code: "ABCD-EFG" + made, address: address + ":9004", addresses: state.addresses,
        human: { id: (body!.human_agent_id as string | null) ?? "h1", alias: "kedar" },
        expires_at: new Date(Date.now() + 300e3).toISOString() + made, expires_in_seconds: 300, qr_svg: "<svg data-qr></svg>",
      }, 201);
    }
    if (url.startsWith(BASE + "/phones/")) {
      state.phones = state.phones.filter((p) => !url.endsWith(p.id));
      return json({ removed: true });
    }
    if (url === BASE) return json({ detail: { reason: "use_pairing_code" } }, 409);
    return json({ detail: "not stubbed: " + url }, 500);
  }) as unknown as typeof fetch;
});
afterEach(() => { cleanup(); vi.useRealTimers(); vi.restoreAllMocks(); });

const poll = () => act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS + 50); });

describe("PhoneAccessPanel", () => {
  it("turns phone access off with one click, and on again; the paired phones stay in the list", async () => {
    state.phones = [phone("d1", "Kedar's iPhone")];
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Turn off phone access" }));
    expect(await screen.findByText("Phone access is off")).toBeInTheDocument();
    expect(of("PUT", "/access")[0].body).toEqual({ enabled: false });
    expect(screen.getByText("No device on the network can reach this project.")).toBeInTheDocument();
    expect(screen.getByText("Kedar's iPhone")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Pair/ })).toBeNull(); // no pairing while it is off
    fireEvent.click(screen.getByRole("button", { name: "Turn on phone access" }));
    expect(await screen.findByText("Phone access is on")).toBeInTheDocument();
    expect(of("PUT", "/access")[1].body).toEqual({ enabled: true });
  });

  it("makes no code by itself; on a click it shows the code, the address and the QR", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    const pair = await screen.findByRole("button", { name: "Pair a phone" });
    await poll();
    expect(of("POST", "/code")).toHaveLength(0);
    fireEvent.click(pair);
    expect(await screen.findByText("ABCD-EFG1")).toBeInTheDocument();
    expect(document.getElementById("phoneAddress")!.textContent).toBe("192.168.1.20:9004");
    expect(document.querySelector(".pair-qr svg")).not.toBeNull();
    expect(screen.getByText(/Works once, for (5:00|4:5\d)/)).toBeInTheDocument();
  });

  it("another address makes a new code for that address and the same person", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    fireEvent.change(await screen.findByLabelText("Address of this computer"), { target: { value: "10.8.0.2" } });
    expect(await screen.findByText("ABCD-EFG2")).toBeInTheDocument();
    expect(of("POST", "/code")[1].body).toMatchObject({ human_agent_id: "h1", address: "10.8.0.2" });
    expect(document.getElementById("phoneAddress")!.textContent).toBe("10.8.0.2:9004");
  });

  it("says which phone was paired, and hides the used code", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    await screen.findByText("ABCD-EFG1");
    state.phones = [phone("d9", "New phone")];
    state.code = { live: false, wrong_tries: 0, ended: "used", needs_confirmation: false };
    await poll();
    expect(within(await screen.findByRole("status")).getByText("New phone")).toBeInTheDocument();
    expect(screen.queryByText("ABCD-EFG1")).toBeNull();
    expect(screen.getByRole("button", { name: "Pair another phone" })).toBeInTheDocument();
  });

  it("shows wrong tries, then that the code ended; a new code is made only on a click", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    await screen.findByText("ABCD-EFG1");
    state.code = { ...state.code, wrong_tries: 2 };
    await poll();
    expect(await screen.findByText("Wrong tries: 2 of 5")).toBeInTheDocument();
    state.code = { live: false, wrong_tries: 5, ended: "tries", needs_confirmation: false };
    await poll();
    expect(await screen.findByText("The code ended after 5 wrong tries.")).toBeInTheDocument();
    expect(screen.queryByText("ABCD-EFG1")).toBeNull();
    expect(of("POST", "/code")).toHaveLength(1);
    fireEvent.click(screen.getByRole("button", { name: "Show a new code" }));
    expect(await screen.findByText("ABCD-EFG2")).toBeInTheDocument();
  });

  it("an expired code disappears and is not renewed by itself", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    await screen.findByText("ABCD-EFG1");
    await act(async () => { await vi.advanceTimersByTimeAsync(301e3); });
    expect(await screen.findByText("The code expired.")).toBeInTheDocument();
    expect(screen.queryByText("ABCD-EFG1")).toBeNull();
    expect(of("POST", "/code")).toHaveLength(1);
  });

  it("cancels the code when the panel closes, also while the page unloads", async () => {
    const { unmount } = render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    await screen.findByText("ABCD-EFG1");
    unmount();
    expect(of("DELETE", "/code")).toHaveLength(1);
    expect(of("DELETE", "/code")[0].keepalive).toBe(true);
  });

  it("asks before it makes a code after many wrong codes", async () => {
    refuseCode = { status: 409, detail: { reason: "too_many_wrong_tries", message: "x" } };
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    expect(await screen.findByText("Many wrong codes were entered")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "It was me. Make a new code" }));
    expect(await screen.findByText("ABCD-EFG1")).toBeInTheDocument();
    expect(of("POST", "/code")[1].body).toMatchObject({ confirmed: true });
  });

  it("with several people, the person is chosen first", async () => {
    refuseCode = { status: 400, detail: { reason: "choose_human", humans: [{ id: "h1", alias: "kedar" }, { id: "h2", alias: "sam" }] } };
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Pair a phone" }));
    fireEvent.change(await screen.findByLabelText("Pair as"), { target: { value: "h2" } });
    expect(await screen.findByText("ABCD-EFG1")).toBeInTheDocument();
    expect(of("POST", "/code")[1].body).toMatchObject({ human_agent_id: "h2" });
  });

  it("removes a phone after a confirmation", async () => {
    state.phones = [phone("d1", "Old phone"), phone("d2", "Kept phone")];
    render(<PhoneAccessPanel cid="c1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Remove Old phone" }));
    expect(of("DELETE", "/phones/d1")).toHaveLength(0);
    fireEvent.click(await screen.findByRole("button", { name: "Remove phone" }));
    await waitFor(() => expect(screen.queryByText("Old phone")).toBeNull());
    expect(of("DELETE", "/phones/d1")).toHaveLength(1);
    expect(screen.getByText("Kept phone")).toBeInTheDocument();
  });

  it("says why phone access is on but closed, and can still be turned off", async () => {
    state = { ...state, open: false, reason: "Port 9004 is used by another program." };
    render(<PhoneAccessPanel cid="c1" />);
    expect(await screen.findByText("Phone access is on, but closed")).toBeInTheDocument();
    expect(screen.getByText("Port 9004 is used by another program.")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Pair a phone" })).toBeNull();
    expect(screen.getByRole("button", { name: "Try again" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Turn off phone access" }));
    expect(await screen.findByText("Phone access is off")).toBeInTheDocument();
  });

  it("a lost connection is said, and goes away when the portal answers again", async () => {
    render(<PhoneAccessPanel cid="c1" />);
    await screen.findByText("Phone access is on");
    down = true;
    await poll();
    expect(await screen.findByText(/Can't reach Embodent on this computer/)).toBeInTheDocument();
    down = false;
    await poll();
    await waitFor(() => expect(screen.queryByText(/Can't reach Embodent/)).toBeNull());
  });

  it("the pairing dialog of a project on this computer makes a code at once; settings does not", async () => {
    const { unmount } = render(<PairingPanel cid="c1" identity={null} pairNow />);
    expect(await screen.findByText("ABCD-EFG1")).toBeInTheDocument();
    unmount();
    render(<PairingPanel cid="c1" identity={null} />);
    expect(await screen.findByRole("button", { name: "Pair a phone" })).toBeInTheDocument();
    expect(of("POST", "/code")).toHaveLength(1);
  });

  it("the pairing dialog does not turn phone access on by itself", async () => {
    state = { ...state, enabled: false, open: false };
    render(<PairingPanel cid="c1" identity={null} pairNow />);
    fireEvent.click(await screen.findByRole("button", { name: "Turn on phone access" }));
    expect(await screen.findByText("ABCD-EFG1")).toBeInTheDocument(); // then the code follows at once
    expect(of("PUT", "/access")).toHaveLength(1);
  });
});

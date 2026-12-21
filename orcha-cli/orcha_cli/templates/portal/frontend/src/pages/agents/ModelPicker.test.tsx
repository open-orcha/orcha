/**
 * Agent Configuration provider/model picker (ModelPicker.tsx) — real brand marks,
 * EVERY /api/models row grouped by managed runtime, a cross-runtime pick confirms
 * inline and goes through the existing POST /api/agents/{id}/model, type-to-filter
 * + keyboard, and permission gating.
 */
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { ToastProvider } from "../../components/ui";
import { extensions, type Identity } from "../../extensions";
import { SnapshotProvider, _setActingIdentity } from "../../state/SnapshotProvider";
import { AgentsPage } from "./AgentsPage";
import { ModelPicker, geminiPathHint, managedRuntimeOf, type PickerModel } from "./ModelPicker";

// the real backend's shape (model_policy.py): all three runtimes (Gemini 4 Carbon listed before
// the Gemini default, Helium), plus a row tagged with a runtime the portal cannot wake a managed
// agent on — it must never be listed
const MODELS: PickerModel[] = [
  { id: "claude-opus-5", name: "Opus 5", runtime: "claude", reasoning_efforts: ["low", "medium", "high", "xhigh", "max"] },
  { id: "claude-sonnet-5", name: "Sonnet 5", runtime: "claude", reasoning_efforts: ["low", "medium", "high", "xhigh", "max"] },
  { id: "claude-haiku-4-5-20251001", name: "Haiku 4.5", runtime: "claude", reasoning_efforts: [] },
  { id: "gpt-6.2-sol", name: "GPT-6.2 Sol", runtime: "codex", reasoning_efforts: ["low", "medium", "high", "xhigh", "max", "ultra"] },
  { id: "gpt-6-luna", name: "GPT-6 Luna", runtime: "codex", reasoning_efforts: ["low", "medium", "high", "xhigh", "max"] },
  { id: "gemini-4-carbon", name: "Gemini 4 Carbon", runtime: "gemini", reasoning_efforts: [] },
  { id: "gemini-helium", name: "Gemini Helium", runtime: "gemini", reasoning_efforts: [] },
  { id: "copilot-x", name: "Copilot X", runtime: "copilot", reasoning_efforts: [] },
];
const EFF: Record<string, string> = { low: "Low", medium: "Medium", high: "High", xhigh: "Extra-high", max: "Maximum", ultra: "Ultra" };
const effortName = (id: string) => EFF[id] || id;

const SNAP = {
  container: { id: "c1", name: "Orcha", status: "active", autonomy_level: "plan" },
  agents: [
    { id: "h1", alias: "kedar", kind: "human", role: "Founder", status: "idle", member_role: "owner" },
    { id: "a1", alias: "atlas", kind: "ai", role: "Builder", status: "idle", model: "claude-opus-5", reasoning_effort: "high", wake_enabled: true, prompt_preview: "You are Atlas." },
  ],
  tasks: [],
  requests: [],
};

interface Call { url: string; init?: RequestInit }
let calls: Call[] = [];
const jsonRes = (d: unknown) => ({ ok: true, status: 200, json: async () => d }) as Response;
function stubFetch() {
  calls = [];
  global.fetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    calls.push({ url, init });
    if (url === "/api/containers") return jsonRes([{ id: "c1", status: "active" }]);
    if (url.startsWith("/api/containers/c1")) return jsonRes(SNAP);
    if (url === "/api/models") return jsonRes({ models: MODELS, default: "claude-opus-5" });
    if (url === "/api/reasoning-efforts") return jsonRes({ efforts: [] });
    if (url.includes("/digest")) return jsonRes({ digest: null });
    if (url.includes("/runs")) return jsonRes({ runs: [] });
    if (url.includes("/conversation")) return jsonRes({ conversation: null, turns: [] });
    if (url.includes("/persona")) return jsonRes({ system_prompt: "" });
    return jsonRes({});
  }) as unknown as typeof fetch;
}
function mount(path = "/agents?view=list&agent=atlas&tab=config") {
  return render(
    <ToastProvider>
      <SnapshotProvider>
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route path="*" element={<AgentsPage />} />
          </Routes>
        </MemoryRouter>
      </SnapshotProvider>
    </ToastProvider>,
  );
}
function must<T extends Element>(el: T | null): T {
  expect(el).toBeTruthy();
  return el as T;
}
const trigger = (c: HTMLElement) => (c.querySelector("#modelSeg") as HTMLElement).querySelector("button") as HTMLButtonElement;
const list = () => screen.getByRole("listbox", { name: "Models" });
const optionIds = () => within(list()).getAllByRole("option").map((o) => o.getAttribute("data-model"));
const modelPosts = () => calls.filter((c) => c.url === "/api/agents/a1/model" && c.init?.method === "POST");
/** wait until the fetched catalog (not the seed) is in the list */
async function openFetched(c: HTMLElement) {
  await waitFor(() => expect(trigger(c)).toBeTruthy());
  fireEvent.click(trigger(c));
  await waitFor(() =>
    expect(optionIds()).toEqual(["claude-opus-5", "claude-sonnet-5", "claude-haiku-4-5-20251001", "gpt-6.2-sol", "gpt-6-luna", "gemini-4-carbon", "gemini-helium"]),
  );
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  stubFetch();
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  delete extensions.identity;
  _setActingIdentity(null);
});

describe("Provider control + header chip carry the real marks", () => {
  it("Claude segment shows the Claude mark (brand colour), Codex the OpenAI mark (currentColor); names unchanged", async () => {
    const { container } = mount();
    const seg = await waitFor(() => must(container.querySelector("#modelRuntimeSeg")));
    const [claude, codex, gemini, ...rest] = Array.from(seg.querySelectorAll("button"));
    expect(rest).toEqual([]);
    expect(claude.textContent).toBe("Claude");
    expect(codex.textContent).toBe("Codex");
    expect(gemini.textContent).toBe("Gemini");
    expect(gemini.querySelector("svg[data-brand]")?.getAttribute("data-brand")).toBe("gemini");
    expect(gemini.getAttribute("aria-pressed")).toBe("false");
    const cm = claude.querySelector("svg[data-brand]") as SVGElement;
    const om = codex.querySelector("svg[data-brand]") as SVGElement;
    expect(cm.getAttribute("data-brand")).toBe("claude");
    expect(cm.getAttribute("style")).toContain("color: rgb(217, 119, 87)"); // #D97757
    expect(om.getAttribute("data-brand")).toBe("openai");
    expect(om.getAttribute("style")).toBeNull(); // monochrome: currentColor
    expect(cm.getAttribute("aria-hidden")).toBe("true"); // the text names the brand
    expect(cm.getAttribute("width")).toBe("14");
    expect(claude.getAttribute("aria-pressed")).toBe("true");
  });

  it("the header model chip and the picker trigger show the current runtime's mark", async () => {
    const { container } = mount();
    const chip = await waitFor(() => must(container.querySelector(".ahead .ag-model")));
    expect(chip.querySelector("svg")?.getAttribute("data-brand")).toBe("claude");
    expect(chip.querySelector("svg")?.getAttribute("width")).toBe("12");
    expect(chip.textContent).toBe("Opus 5 · High");
    await waitFor(() => expect(trigger(container).querySelector("svg")?.getAttribute("data-brand")).toBe("claude"));
    expect(trigger(container).textContent).toContain("Opus 5");
  });
});

describe("model picker lists every supported model from GET /api/models, grouped by runtime", () => {
  it("groups Claude, Codex then Gemini, logos on headers + rows, id + effort hint, current check; no unsupported runtime", async () => {
    const { container } = mount();
    await openFetched(container);
    const groups = Array.from(list().querySelectorAll<HTMLElement>("[role=group]"));
    expect(groups.map((g) => g.getAttribute("data-runtime"))).toEqual(["claude", "codex", "gemini"]);
    expect(groups.map((g) => g.querySelector(".mpk-gh svg")?.getAttribute("data-brand"))).toEqual(["claude", "openai", "gemini"]);
    expect(groups.map((g) => g.querySelector(".mpk-gh-t")?.textContent)).toEqual(["Claude", "Codex", "Gemini"]);
    expect(within(groups[1]).getAllByRole("option").every((o) => o.querySelector("svg")?.getAttribute("data-brand") === "openai")).toBe(true);
    expect(within(groups[2]).getAllByRole("option").every((o) => o.querySelector("svg")?.getAttribute("data-brand") === "gemini")).toBe(true);
    // truthfulness: the copilot-tagged row is not a managed runtime → never listed
    expect(list().textContent).not.toContain("Copilot");
    expect(list().querySelector('[data-model="gemini-helium"] .mpk-hint')?.textContent).toBe("No effort control");
    expect(list().querySelector('[data-model="gemini-4-carbon"] .mpk-hint')?.textContent).toBe("No effort control");
    expect(screen.getByText(/Other agents can be launched in desktop terminals/)).toBeInTheDocument();
    const opus = list().querySelector('[data-model="claude-opus-5"]') as HTMLElement;
    expect(opus.getAttribute("aria-selected")).toBe("true");
    expect(opus.querySelector(".mpk-check svg")).toBeTruthy();
    expect(opus.querySelector(".mpk-id")?.textContent).toBe("claude-opus-5");
    expect(opus.querySelector(".mpk-hint")?.textContent).toBe("Effort to Maximum");
    expect(list().querySelector('[data-model="gpt-6.2-sol"] .mpk-hint')?.textContent).toBe("Effort to Ultra");
    expect(list().querySelector('[data-model="claude-haiku-4-5-20251001"] .mpk-hint')?.textContent).toBe("No effort control");
    expect(list().querySelector('[data-model="gpt-6-luna"]')?.getAttribute("aria-selected")).toBe("false");
  });

  it("managedRuntimeOf keeps only the backend's managed runtimes", () => {
    expect(managedRuntimeOf({ id: "x", runtime: "codex" })).toBe("codex");
    expect(managedRuntimeOf({ id: "x", runtime: "CLAUDE" })).toBe("claude");
    expect(managedRuntimeOf({ id: "x", runtime: "gemini" })).toBe("gemini");
    expect(managedRuntimeOf({ id: "x", runtime: "copilot" })).toBeNull();
    expect(managedRuntimeOf({ id: "gpt-5" })).toBe("codex");
    expect(managedRuntimeOf({ id: "gemini-2.5-pro" })).toBe("gemini");
    expect(managedRuntimeOf({ id: "claude-opus-5" })).toBe("claude");
  });
});

describe("switching models", () => {
  it("same runtime: POSTs the model at once, no confirm", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.click(within(list()).getByText("Sonnet 5"));
    await waitFor(() => expect(modelPosts().map((c) => c.init!.body)).toEqual([JSON.stringify({ model: "claude-sonnet-5" })]));
    expect(screen.queryByRole("listbox", { name: "Models" })).toBeNull();
  });

  it("other runtime: confirms inline ('Switch atlas to Codex · GPT-6 Luna?'), then POSTs through /model; the provider follows", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.click(within(list()).getByText("GPT-6 Luna"));
    const conf = screen.getByRole("group", { name: "Confirm provider switch" });
    expect(conf.textContent).toContain("Switch atlas to Codex · GPT-6 Luna?");
    expect(conf.querySelector("svg")?.getAttribute("data-brand")).toBe("openai");
    expect(modelPosts()).toEqual([]); // nothing sent before the confirm
    expect(document.activeElement?.textContent).toBe("Switch");
    fireEvent.click(within(conf).getByRole("button", { name: "Switch" }));
    await waitFor(() => expect(modelPosts().map((c) => c.init!.body)).toEqual([JSON.stringify({ model: "gpt-6-luna" })]));
    // no invented provider endpoint
    expect(calls.some((c) => /\/(runtime|provider)\b/.test(c.url) && c.init?.method)).toBe(false);
    // optimistic: Codex is now the pressed provider and the trigger wears the OpenAI mark
    const codexBtn = within(container.querySelector("#modelRuntimeSeg") as HTMLElement).getByText("Codex").closest("button")!;
    await waitFor(() => expect(codexBtn.getAttribute("aria-pressed")).toBe("true"));
    expect(trigger(container).querySelector("svg")?.getAttribute("data-brand")).toBe("openai");
  });

  it("Cancel / Escape back out of the confirm without a POST; Escape again closes", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.click(within(list()).getByText("GPT-6.2 Sol"));
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("group", { name: "Confirm provider switch" })).toBeNull();
    fireEvent.click(within(list()).getByText("GPT-6.2 Sol"));
    fireEvent.keyDown(screen.getByRole("button", { name: "Switch" }), { key: "Escape" });
    expect(screen.queryByRole("group", { name: "Confirm provider switch" })).toBeNull();
    expect(list()).toBeInTheDocument(); // still open
    fireEvent.keyDown(screen.getByRole("combobox"), { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("listbox", { name: "Models" })).toBeNull());
    expect(document.activeElement).toBe(trigger(container));
    expect(modelPosts()).toEqual([]);
  });

  it("Gemini: confirms inline ('Switch atlas to Gemini · Gemini Helium?') with the Gemini mark, then POSTs; the provider follows", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.click(within(list()).getByText("Gemini Helium"));
    const conf = screen.getByRole("group", { name: "Confirm provider switch" });
    expect(conf.textContent).toContain("Switch atlas to Gemini · Gemini Helium?");
    expect(conf.querySelector("svg")?.getAttribute("data-brand")).toBe("gemini");
    expect(modelPosts()).toEqual([]);
    fireEvent.click(within(conf).getByRole("button", { name: "Switch" }));
    await waitFor(() => expect(modelPosts().map((c) => c.init!.body)).toEqual([JSON.stringify({ model: "gemini-helium" })]));
    const geminiBtn = within(container.querySelector("#modelRuntimeSeg") as HTMLElement).getByText("Gemini").closest("button")!;
    await waitFor(() => expect(geminiBtn.getAttribute("aria-pressed")).toBe("true"));
    expect(trigger(container).querySelector("svg")?.getAttribute("data-brand")).toBe("gemini");
    expect(container.querySelector(".model-ctrl .desc")?.textContent).toContain("Which Gemini model this agent wakes as");
  });

  it("the Gemini provider segment opens the picker on gemini-helium (the Gemini default), not the group's first row", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.keyDown(screen.getByRole("combobox"), { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("listbox", { name: "Models" })).toBeNull());
    fireEvent.click(within(container.querySelector("#modelRuntimeSeg") as HTMLElement).getByText("Gemini"));
    const combo = await screen.findByRole("combobox");
    await waitFor(() => expect(combo.getAttribute("aria-activedescendant")).toBeTruthy());
    const act = document.getElementById(combo.getAttribute("aria-activedescendant")!)!;
    expect(act.getAttribute("data-model")).toBe("gemini-helium");
    expect(act.closest("[data-runtime]")?.getAttribute("data-runtime")).toBe("gemini");
    expect(modelPosts()).toEqual([]);
    // Enter on it asks to switch to Gemini Helium
    fireEvent.keyDown(combo, { key: "Enter" });
    expect(screen.getByRole("group", { name: "Confirm provider switch" }).textContent).toContain("Gemini · Gemini Helium?");
  });

  it("the Codex provider segment opens the picker on the Codex group", async () => {
    const { container } = mount();
    await waitFor(() => expect(trigger(container)).toBeTruthy());
    fireEvent.click(within(container.querySelector("#modelRuntimeSeg") as HTMLElement).getByText("Codex"));
    const combo = await screen.findByRole("combobox");
    await waitFor(() => expect(combo.getAttribute("aria-activedescendant")).toBeTruthy());
    const act = document.getElementById(combo.getAttribute("aria-activedescendant")!)!;
    expect(act.getAttribute("data-model")).toBe("gpt-6.2-sol");
    expect(modelPosts()).toEqual([]);
  });
});

describe("keyboard: type-to-filter, arrows, Enter", () => {
  it("filters by name / id / runtime, arrows move the active row, Enter picks", async () => {
    const { container } = mount();
    await openFetched(container);
    const combo = screen.getByRole("combobox");
    expect(document.activeElement).toBe(combo); // focus lands in the filter
    fireEvent.change(combo, { target: { value: "gpt" } });
    expect(optionIds()).toEqual(["gpt-6.2-sol", "gpt-6-luna"]);
    expect(list().querySelectorAll("[role=group]").length).toBe(1);
    const activeId = () => document.getElementById(combo.getAttribute("aria-activedescendant") || "")?.getAttribute("data-model");
    await waitFor(() => expect(activeId()).toBe("gpt-6.2-sol"));
    fireEvent.keyDown(combo, { key: "ArrowDown" });
    expect(activeId()).toBe("gpt-6-luna");
    fireEvent.keyDown(combo, { key: "ArrowDown" }); // wraps
    expect(activeId()).toBe("gpt-6.2-sol");
    fireEvent.keyDown(combo, { key: "ArrowUp" });
    expect(activeId()).toBe("gpt-6-luna");
    fireEvent.keyDown(combo, { key: "Enter" }); // cross-runtime → confirm
    expect(screen.getByRole("group", { name: "Confirm provider switch" }).textContent).toContain("Codex · GPT-6 Luna?");
    fireEvent.keyDown(screen.getByRole("button", { name: "Switch" }), { key: "Escape" });

    fireEvent.change(screen.getByRole("combobox"), { target: { value: "haiku" } });
    expect(optionIds()).toEqual(["claude-haiku-4-5-20251001"]);
    fireEvent.keyDown(screen.getByRole("combobox"), { key: "Enter" }); // same runtime → immediate
    await waitFor(() => expect(modelPosts().map((c) => c.init!.body)).toEqual([JSON.stringify({ model: "claude-haiku-4-5-20251001" })]));

    fireEvent.click(trigger(container));
    fireEvent.change(screen.getByRole("combobox"), { target: { value: "zzz" } });
    expect(list().textContent).toContain("No models match");
  });

  it("filtering by runtime name lists that group", async () => {
    const { container } = mount();
    await openFetched(container);
    fireEvent.change(screen.getByRole("combobox"), { target: { value: "codex" } });
    expect(optionIds()).toEqual(["gpt-6.2-sol", "gpt-6-luna"]);
    fireEvent.change(screen.getByRole("combobox"), { target: { value: "gemini" } });
    expect(optionIds()).toEqual(["gemini-4-carbon", "gemini-helium"]);
  });
});

describe("gating: members without manage_agents / viewers", () => {
  it("provider segments disabled with the reason; model options disabled with the reason; nothing is sent", async () => {
    extensions.identity = async () => ({ agent_id: "h1", alias: "kedar", member_role: "member", grants: [] }) as unknown as Identity;
    const { container } = mount();
    await waitFor(() => expect(Array.from(container.querySelectorAll<HTMLButtonElement>("#modelRuntimeSeg button")).every((b) => b.disabled)).toBe(true));
    const seg = container.querySelector("#modelRuntimeSeg button") as HTMLButtonElement;
    expect(seg.getAttribute("title")).toContain("manage_agents");
    expect(trigger(container).getAttribute("title")).toContain("manage_agents");
    await openFetched(container);
    const opts = within(list()).getAllByRole("option");
    expect(opts.every((o) => o.getAttribute("aria-disabled") === "true")).toBe(true);
    expect(opts[3].getAttribute("title")).toContain("manage_agents");
    expect(screen.getByText(/manage_agents/, { selector: ".mpk-lock" })).toBeInTheDocument();
    fireEvent.click(opts[3]); // GPT-6.2 Sol
    expect(screen.queryByRole("group", { name: "Confirm provider switch" })).toBeNull();
    fireEvent.keyDown(screen.getByRole("combobox"), { key: "Enter" });
    await new Promise((r) => setTimeout(r, 20));
    expect(modelPosts()).toEqual([]);
  });
});

describe("ModelPicker (isolated)", () => {
  it("never reintroduces retired Fable 5.1 as a saved legacy choice", () => {
    const onPick = vi.fn();
    render(
      <ModelPicker
        agentAlias="atlas" models={MODELS} runtime="claude" currentId="claude-fable-5-1" legacyId="claude-fable-5-1" legacyLabel="Fable 5.1 (legacy)"
        defaultId="claude-opus-5" label="Opus 5" lockReason="" effortName={effortName} onPick={onPick}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: /Opus 5/ }));
    expect(list().querySelector('[data-model="claude-fable-5-1"]')).toBeNull();
    expect(within(list()).getByRole("option", { name: /Opus 5/ }).getAttribute("aria-selected")).toBe("true");
    expect(onPick).not.toHaveBeenCalled();
  });

  it("an agent still on a retired Gemini id shows its replacement as current, never the retired id", () => {
    const onPick = vi.fn();
    render(
      <ModelPicker
        agentAlias="atlas" models={MODELS} runtime="gemini" currentId="gemini-2.5-pro" legacyId={null}
        defaultId="claude-opus-5" label="Gemini Helium" lockReason="" effortName={effortName} onPick={onPick}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: /Gemini Helium/ }));
    expect(list().querySelector('[data-model="gemini-2.5-pro"]')).toBeNull();
    // gemini-2.5-pro → gemini-helium (the server's MODEL_REPLACEMENTS)
    expect(list().querySelector('[data-model="gemini-helium"]')?.getAttribute("aria-selected")).toBe("true");
    expect(list().querySelector('[data-model="claude-opus-5"]')?.getAttribute("aria-selected")).toBe("false");
    expect(list().querySelector('[data-runtime="gemini"] .mpk-gh-cur')?.textContent).toBe("Current provider");
  });

  it.each([
    ["claude-opus-5-5", "claude-opus-5-6", "Opus 5.6"],
    ["claude-sonnet-5-5", "claude-sonnet-5-6", "Sonnet 5.6"],
  ])("an agent still on %s shows %s as current and never re-adds the 5.5 row", (old, successor, label) => {
    const onPick = vi.fn();
    const withNew: PickerModel[] = [
      { id: "claude-opus-5-6", name: "Opus 5.6", runtime: "claude", reasoning_efforts: ["low", "medium", "high", "xhigh", "max"] },
      { id: "claude-sonnet-5-6", name: "Sonnet 5.6", runtime: "claude", reasoning_efforts: ["low", "medium", "high", "xhigh", "max"] },
      ...MODELS,
    ];
    render(
      <ModelPicker
        agentAlias="atlas" models={withNew} runtime="claude" currentId={old} legacyId={old} legacyLabel={`${old} (legacy)`}
        defaultId="claude-opus-5-6" label={label} lockReason="" effortName={effortName} onPick={onPick}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: new RegExp(label) }));
    expect(list().querySelector(`[data-model="${old}"]`)).toBeNull();
    // claude-*-5-5 → claude-*-5-6 (the server's MODEL_REPLACEMENTS)
    expect(list().querySelector(`[data-model="${successor}"]`)?.getAttribute("aria-selected")).toBe("true");
    expect(within(list()).queryByText(/5\.5/)).toBeNull();
    expect(onPick).not.toHaveBeenCalled();
  });

  it("a legacy id is listed first in its runtime group, current and not pickable", () => {
    const onPick = vi.fn();
    render(
      <ModelPicker
        agentAlias="atlas" models={MODELS} runtime="claude" currentId="claude-opus-4-1" legacyId="claude-opus-4-1" legacyLabel="Opus 4.1 (legacy)"
        defaultId="claude-opus-5" label="Opus 4.1 (legacy)" lockReason="" effortName={effortName} onPick={onPick}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: /Opus 4.1/ }));
    const first = within(list()).getAllByRole("option")[0];
    expect(first.textContent).toContain("Opus 4.1 (legacy)");
    expect(first.getAttribute("aria-disabled")).toBe("true");
    expect(first.getAttribute("aria-selected")).toBe("true");
    fireEvent.click(first);
    expect(onPick).not.toHaveBeenCalled();
    fireEvent.click(within(list()).getByText("Opus 5"));
    expect(onPick).toHaveBeenCalledWith("claude-opus-5");
  });
});

// task bf042823: the Gemini rows as model_policy serves them — agy effort levels per model, the two
// agy-only Orchestrators, and a note on a model only one Gemini path offers
const GEMINI_MODELS: PickerModel[] = [
  { id: "gemini-4-carbon", name: "Gemini 4 Carbon", runtime: "gemini", reasoning_efforts: ["low", "medium", "high"], gemini_paths: ["api_key", "google_sign_in"] },
  { id: "gemini-4-neon", name: "Gemini 4 Neon", runtime: "gemini", reasoning_efforts: ["low", "medium", "high", "xhigh"], gemini_paths: ["api_key", "google_sign_in"] },
  { id: "gemini-helium", name: "Gemini Helium", runtime: "gemini", reasoning_efforts: ["low", "medium", "high", "xhigh"], gemini_paths: ["api_key", "google_sign_in"] },
  { id: "gemini-3.5-flash-lite", name: "Gemini 3.5 Flash-Lite", runtime: "gemini", reasoning_efforts: [], gemini_paths: ["api_key"] },
  { id: "gemini-pro-orchestrator-neon", name: "Orchestrator (Neon)", runtime: "gemini", reasoning_efforts: [], gemini_paths: ["google_sign_in"] },
  { id: "gemini-pro-orchestrator", name: "Orchestrator (Carbon)", runtime: "gemini", reasoning_efforts: [], gemini_paths: ["google_sign_in"] },
];

describe("Gemini rows: agy efforts, Orchestrators, one-path notes", () => {
  const hints = (id: string) =>
    Array.from(list().querySelectorAll(`[data-model="${id}"] .mpk-hint`)).map((h) => h.textContent);

  it("lists every Gemini model with its effort range and a note where only one path runs it", () => {
    const onPick = vi.fn();
    render(
      <ModelPicker
        agentAlias="gem" models={GEMINI_MODELS} runtime="gemini" currentId="gemini-helium" legacyId={null}
        defaultId="gemini-helium" label="Gemini Helium" lockReason="" effortName={effortName} onPick={onPick}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: /Gemini Helium/ }));
    expect(within(list()).getAllByRole("option").map((o) => o.getAttribute("data-model"))).toEqual(GEMINI_MODELS.map((m) => m.id));
    expect(hints("gemini-4-neon")).toEqual(["Effort to Extra-high"]);
    expect(hints("gemini-4-carbon")).toEqual(["Effort to High"]);
    expect(hints("gemini-helium")).toEqual(["Effort to Extra-high"]);
    expect(hints("gemini-3.5-flash-lite")).toEqual(["Gemini key only", "No effort control"]);
    expect(hints("gemini-pro-orchestrator-neon")).toEqual(["Google sign-in only", "No effort control"]);
    expect(hints("gemini-pro-orchestrator")).toEqual(["Google sign-in only", "No effort control"]);
    fireEvent.click(within(list()).getByText("Orchestrator (Neon)"));
    expect(onPick).toHaveBeenCalledWith("gemini-pro-orchestrator-neon");
  });

  it("geminiPathHint names the one path, and stays quiet for both or none", () => {
    expect(geminiPathHint(GEMINI_MODELS[3])?.title).toMatch(/Gemini CLI on this project's Gemini API key/);
    expect(geminiPathHint(GEMINI_MODELS[4])?.title).toMatch(/Antigravity CLI on your Google sign-in/);
    expect(geminiPathHint(GEMINI_MODELS[0])).toBeNull();
    expect(geminiPathHint({ id: "claude-opus-5", name: "Opus 5" })).toBeNull();
  });
});

import { afterEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "@testing-library/react";
import { fetchModelCatalog, isRetiredModel, modelLabel, prettyModelId, replacementModel, resetModelCatalog, useModelName } from "./models";
import { modelLabel as onboardingModelLabel } from "../pages/onboarding/logic";

afterEach(() => {
  vi.unstubAllGlobals();
  resetModelCatalog();
});

const okModels = () =>
  vi.fn(async () => new Response(JSON.stringify({ models: [{ id: "claude-opus-5-6", name: "Claude Opus 5.6" }, "gpt-5"], default: "claude-opus-5-6" }), { status: 200, headers: { "Content-Type": "application/json" } }));

describe("lib/models — one display name per model id", () => {
  it("catalog name wins; otherwise a readable fallback", () => {
    const models = [{ id: "claude-opus-5-6", name: "Claude Opus 5.6" }];
    expect(modelLabel("claude-opus-5-6", models)).toBe("Claude Opus 5.6");
    // a retired id in a run log or usage row keeps its own readable name, never its successor's
    expect(modelLabel("claude-opus-5-5", models)).toBe("Opus 5.5");
    expect(modelLabel("claude-sonnet-5-5", models)).toBe("Sonnet 5.5");
    expect(modelLabel("gpt-5", models)).toBe("GPT-5");
    expect(prettyModelId("claude-sonnet")).toBe("Sonnet");
    // agy-only Gemini Orchestrators read as `agy models` names them (a run log names the bare id)
    expect(prettyModelId("gemini-pro-orchestrator-neon")).toBe("Orchestrator (Neon)");
    expect(prettyModelId("gemini-pro-orchestrator")).toBe("Orchestrator (Carbon)");
    expect(prettyModelId("gemini-4-neon")).toBe("Gemini 4 Neon");
    expect(modelLabel(null, models)).toBe("");
  });

  it("Opus 5.5 and Sonnet 5.5 are retired and move to their 5.6 successors", () => {
    expect(isRetiredModel("claude-opus-5-5")).toBe(true);
    expect(isRetiredModel("claude-sonnet-5-5")).toBe(true);
    expect(replacementModel("claude-opus-5-5")).toBe("claude-opus-5-6");
    expect(replacementModel("claude-sonnet-5-5")).toBe("claude-sonnet-5-6");
    for (const current of ["claude-opus-5-6", "claude-sonnet-5-6", "claude-fable-5-2", "claude-opus-5"]) {
      expect(isRetiredModel(current)).toBe(false);
      expect(replacementModel(current)).toBeNull();
    }
    expect(replacementModel("claude-fable-5-1")).toBeNull(); // no successor named: the default applies
  });

  it("onboarding re-exports the same helper (no second copy)", () => {
    expect(onboardingModelLabel).toBe(modelLabel);
  });

  it("fetches /api/models once per page, shared by every caller", async () => {
    const f = okModels();
    vi.stubGlobal("fetch", f);
    const [a, b] = await Promise.all([fetchModelCatalog(), fetchModelCatalog()]);
    expect(a).toBe(b);
    expect(a.defaultId).toBe("claude-opus-5-6");
    expect(a.models.map((m) => m.id)).toEqual(["claude-opus-5-6", "gpt-5"]);
    await fetchModelCatalog();
    expect(f).toHaveBeenCalledTimes(1);
  });

  it("a failed catalog is not cached — the next ask retries", async () => {
    const f = vi.fn(async () => { throw new TypeError("offline"); });
    vi.stubGlobal("fetch", f);
    const c = await fetchModelCatalog();
    expect(c.loaded).toBe(true);
    expect(c.models).toEqual([]);
    vi.stubGlobal("fetch", okModels());
    expect((await fetchModelCatalog()).models).toHaveLength(2);
  });

  it("useModelName shows a readable fallback first, then the catalog name", async () => {
    vi.stubGlobal("fetch", okModels());
    function Probe() {
      const name = useModelName();
      return <span data-testid="n" title="claude-opus-5-6">{name("claude-opus-5-6")}</span>;
    }
    render(<Probe />);
    expect(screen.getByTestId("n").textContent).toBe("Opus 5.6"); // never the raw id
    await waitFor(() => expect(screen.getByTestId("n").textContent).toBe("Claude Opus 5.6"));
  });
});

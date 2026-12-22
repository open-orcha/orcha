import { expect, it } from "vitest";
import { normalizeRequest } from "./api";
import { screenlessRuns } from "./ScreenlessRuns";

const row = (id: string, more: object) => normalizeRequest({ id, kind: "check", status: "passed", created_at: `2026-12-22T10:0${id}:00Z`, ...more });

it("lists what QA checked without a session, newest first", () => {
  const rows = [
    row("1", {}), row("2", { status: "running" }), row("3", { platform: "web" }), row("4", { session_id: "s" }),
    row("5", { kind: "triage" }), row("6", { status: "cancelled" }),
  ];
  expect(screenlessRuns(rows).map((r) => r.id)).toEqual(["2", "1"]);
});

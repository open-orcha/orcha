/**
 * Runs without an app screen: QA ran the verification steps and recorded their output, so there is no
 * session to open. They belong to no platform, so the Runs list shows them on every one. A row opens the
 * request, with each line's verdict and output.
 */
import { useEffect, useMemo, useState } from "react";
import { List } from "../../../components/primitives";
import { useLoad } from "../parts";
import type { QaNav } from "../QaPage";
import { listRequests, type QaRequest } from "./api";
import { isOpenRequest, newestFirst } from "./model";
import { RequestRow } from "./QaRequests";
import { useRequestsChanged } from "../../../state/qaRequestBus";

const POLL_MS = 5000;

/** Every request QA took on without a session. One that still waits for its agent counts too. */
export const screenlessRuns = (rows: readonly QaRequest[]): QaRequest[] =>
  newestFirst(rows.filter((r) => !r.platform && !r.session_id && r.kind !== "triage" && r.status !== "cancelled"));

export function useScreenlessRuns(cid: string, active: boolean, nonce: number): QaRequest[] | null {
  const [tick, setTick] = useState(0);
  const changed = useRequestsChanged();
  const res = useLoad(active ? (s) => listRequests(cid, {}, s) : null, [cid, active], nonce + tick + changed);
  const rows = useMemo(() => (res.data ? screenlessRuns(res.data) : res.error ? [] : null), [res.data, res.error]);
  const open = (rows ?? []).some(isOpenRequest);
  useEffect(() => {
    if (!open) return;
    const t = setInterval(() => setTick((n) => n + 1), POLL_MS);
    return () => clearInterval(t);
  }, [open]);
  return rows;
}

export function ScreenlessRuns({ rows, nav }: { rows: QaRequest[]; nav: QaNav }) {
  if (!rows.length) return null;
  return (
    <section className="qa-listwrap qa-screenless" aria-labelledby="qa-screenless-h" data-screenless-runs>
      <h3 id="qa-screenless-h" className="qa-taskqa-k">Checks without an app screen</h3>
      <List label="Checks without an app screen" className="qa-req-list">
        {rows.map((r) => <RequestRow key={r.id} r={r} selected={false} onOpen={() => nav.set({ view: "requests", request: r.id, kind: null, session: null })} />)}
      </List>
    </section>
  );
}

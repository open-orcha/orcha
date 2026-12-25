import { useEffect, useRef, useState } from "react";
import { fetchTask, type ApiError } from "../../api/client";
import { useSnapshot } from "../../state/SnapshotProvider";
import type { Task } from "../../types";

export type OutsideTask = {
  task: Task | null;
  /** loading = no answer yet · missing = the project has no such task · error = no usable answer */
  state: "idle" | "loading" | "ready" | "missing" | "error";
  retry: () => void;
};

/** A task the snapshot does not hold (it stops at 1000 rows): read by id, then again on every applied
 *  refresh so its status and gates stay current, and as soon as a page asks for a refresh (Pause,
 *  Accept, a new priority): a full project load can take many seconds. One read at a time; a refresh
 *  that lands during a read starts one more after it, so a change just saved is never left on screen
 *  in its old form. A failed read keeps the last row. */
export function useOutsideTask(taskId: string | null): OutsideTask {
  const { cid, snap, bump, asked } = useSnapshot();
  const [value, setValue] = useState<{ key: string; task: Task | null; state: OutsideTask["state"] }>({ key: "", task: null, state: "idle" });
  const agentsRef = useRef(snap?.agents ?? []);
  agentsRef.current = snap?.agents ?? [];
  const readRef = useRef<(() => void) | null>(null);
  const key = cid && taskId ? `${cid}/${taskId}` : "";

  useEffect(() => {
    if (!cid || !taskId) return;
    const controller = new AbortController();
    let busy = false;
    let again = false;
    const put = (state: OutsideTask["state"], task: Task | null) => setValue({ key, task, state });
    const read = () => {
      if (busy) {
        again = true;
        return;
      }
      busy = true;
      again = false;
      fetchTask(cid, taskId, agentsRef.current, controller.signal)
        .then((task) => { if (!controller.signal.aborted) put(task ? "ready" : "missing", task); })
        .catch((e: ApiError) => {
          if (controller.signal.aborted) return;
          // 400 = not a task id at all, 404 = gone: both are answers, not an outage
          if (e.status === 400 || e.status === 404) put("missing", null);
          else setValue((old) => (old.key === key && old.task ? old : { key, task: null, state: "error" }));
        })
        .finally(() => {
          busy = false;
          if (again && !controller.signal.aborted) read();
        });
    };
    put("loading", null);
    readRef.current = read;
    read();
    return () => {
      controller.abort();
      readRef.current = null;
    };
  }, [cid, taskId, key]);

  const seen = useRef({ bump, asked });
  useEffect(() => {
    if (seen.current.bump === bump && seen.current.asked === asked) return;
    seen.current = { bump, asked };
    readRef.current?.();
  }, [bump, asked]);

  const retry = () => {
    setValue((old) => (old.key === key && !old.task ? { ...old, state: "loading" } : old));
    readRef.current?.();
  };
  if (!key) return { task: null, state: "idle", retry };
  return value.key === key ? { task: value.task, state: value.state, retry } : { task: null, state: "loading", retry };
}

/** A finished task that runs by itself is held until QA passes it (mig 106, `tasks.qa_hold`). */
import type { Task } from "../types";

export interface QaHold { state?: string; failed?: number; reason?: string | null }

/** Held for QA: nobody is asked for anything. A stopped task is an ordinary "needs you" item. */
export function inQa(t: Pick<Task, "status" | "qa_hold">): boolean {
  return t.status === "needs_verification" && (t.qa_hold?.state === "waiting" || t.qa_hold?.state === "retry");
}

/** Why it stopped and needs a person, or null. */
export function qaStopReason(t: Pick<Task, "status" | "qa_hold">): string | null {
  return t.status === "needs_verification" && t.qa_hold?.state === "stopped" ? t.qa_hold.reason || "QA could not finish this task." : null;
}

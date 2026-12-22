/**
 * Autonomy and Send to QA for every new task of a project (mig 106).
 * GET / PUT /api/containers/{cid}/task-defaults. Autonomy needs Send to QA; the server enforces it.
 */
import { getJSON, sendJSON } from "../api/client";

export type Switched = "off" | "on";

export interface TaskDefaults {
  autonomy: Switched;
  send_to_qa: Switched;
  max_failed_qa_rounds: number;
  qa_agent_id: string | null;
  qa_agent_alias: string | null;
  open_autonomous_tasks: number;
  /** Why Autonomy cannot be turned on now: the QA tools are off. */
  autonomy_blocked?: string | null;
  tasks_turned_off?: string[];
}

export interface TaskDefaultsChange {
  autonomy?: Switched;
  send_to_qa?: Switched;
  max_failed_qa_rounds?: number;
  qa_agent_id?: string;
  create_qa_agent?: boolean;
  also_open_tasks?: boolean;
}

const url = (cid: string) => "/api/containers/" + encodeURIComponent(cid) + "/task-defaults";

/** The settings, or null from a server that has none (nothing to show then). */
export async function getTaskDefaults(cid: string, signal?: AbortSignal): Promise<TaskDefaults | null> {
  try {
    const d = await getJSON<TaskDefaults>(url(cid), signal);
    return d && (d.autonomy === "on" || d.autonomy === "off") ? d : null;
  } catch {
    return null;
  }
}

export function putTaskDefaults(cid: string, actor: string, change: TaskDefaultsChange): Promise<TaskDefaults> {
  return sendJSON<TaskDefaults>("PUT", url(cid), { ...change, actor_agent_id: actor });
}

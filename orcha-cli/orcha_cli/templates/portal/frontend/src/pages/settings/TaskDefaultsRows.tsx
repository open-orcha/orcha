/**
 * Settings → Execution › New tasks (mig 106): the values every new task starts with.
 *
 *   Autonomy          new tasks run by themselves, from the request to completion
 *   Send to QA        every new task goes to QA when its agent finishes it
 *   Failed QA rounds  when a task that runs by itself stops and asks (shown with Autonomy on)
 *
 * Autonomy needs Send to QA: turning Autonomy on turns both on, and Send to QA is locked while
 * Autonomy is on. Send to QA needs a QA agent: with none, the dialog picks or creates one.
 * Turning Autonomy off asks what happens to the open tasks. The server enforces all of it
 * (owner or manage_autonomy; people only). An older server (404) shows nothing.
 */
import { useEffect, useState } from "react";
import { Button, Dialog, Tooltip } from "../../components/primitives";
import { useToast } from "../../components/ui";
import { getTaskDefaults, putTaskDefaults, type TaskDefaults, type TaskDefaultsChange } from "../../lib/taskDefaults";
import { useSnapshot } from "../../state/SnapshotProvider";
import "../qa/map/utilities.css";
import "../qa/map/port.css";
import { Switch } from "../qa/map/kit/switch";
import { useGrantAuthority } from "./grantAuthority";
import { SettingRow, SettingRows, SettingsGroup, settingsErrText } from "./settingsUi";

const CREATE = "+create";
export const AUTONOMY_NEEDS_QA = "Autonomy needs Send to QA. Turn off Autonomy first.";

const tasksWord = (n: number) => `${n} open task${n === 1 ? "" : "s"}`;

export function TaskDefaultsGroup({ cid }: { cid: string | null }) {
  const toast = useToast();
  const { snap, refresh } = useSnapshot();
  const auth = useGrantAuthority("manage_autonomy");
  const [conf, setConf] = useState<TaskDefaults | null>(null);
  const [busy, setBusy] = useState(false);
  const [pickQa, setPickQa] = useState<TaskDefaultsChange | null>(null);
  const [agent, setAgent] = useState(CREATE);
  const [askOpen, setAskOpen] = useState(false);

  useEffect(() => {
    setConf(null);
    if (!cid) return;
    const ac = new AbortController();
    void getTaskDefaults(cid, ac.signal).then((d) => { if (!ac.signal.aborted) setConf(d); });
    return () => ac.abort();
  }, [cid]);

  if (!cid || !conf) return null;
  const locked = !auth.can || busy;
  const on = conf.autonomy === "on";
  const qa = conf.send_to_qa === "on";

  const save = async (change: TaskDefaultsChange, said: string) => {
    if (!auth.human || busy) return;
    setBusy(true);
    try {
      const next = await putTaskDefaults(cid, auth.human.id, change);
      setConf(next);
      setPickQa(null);
      setAskOpen(false);
      const n = next.tasks_turned_off?.length ?? 0;
      toast(n ? `${said} Also turned off for ${tasksWord(n)}.` : said, "ok");
      void refresh();
    } catch (e) {
      toast("Couldn't change this setting: " + settingsErrText(e) + ".", "danger");
    }
    setBusy(false);
  };
  const withQa = (change: TaskDefaultsChange, said: string) => {
    if (conf.qa_agent_id) void save(change, said);
    else { setAgent(CREATE); setPickQa(change); }
  };
  const turnAutonomy = (next: boolean) => {
    if (next) withQa({ autonomy: "on", send_to_qa: "on" }, "New tasks now run by themselves.");
    else if (conf.open_autonomous_tasks > 0) setAskOpen(true);
    else void save({ autonomy: "off" }, "New tasks now ask for your approval.");
  };
  const turnQa = (next: boolean) => {
    if (next) withQa({ send_to_qa: "on" }, "New tasks now go to QA when finished.");
    else void save({ send_to_qa: "off" }, "New tasks no longer go to QA by themselves.");
  };
  const noTools = !on && conf.autonomy_blocked ? `Autonomy needs QA. ${conf.autonomy_blocked}` : null;
  const why = !auth.can && auth.reason && !auth.pending ? auth.reason : null;
  const tip = (text: string | null, el: JSX.Element) => (
    <span className="qa-port">{text ? <Tooltip label={text} placement="left">{el}</Tooltip> : el}</span>
  );
  const agents = (snap?.agents ?? []).filter((a) => a.kind === "ai");
  const rounds = conf.max_failed_qa_rounds;
  const step = (n: number) => void save({ max_failed_qa_rounds: n }, `A task stops after ${n} failed QA round${n === 1 ? "" : "s"}.`);

  return (
    <SettingsGroup
      settab="execution" title="New tasks" flush
      help="These settings give every new task its starting values, also the tasks that agents create. Tasks that exist now do not change. The owner can change one task on the task itself."
    >
      <SettingRows id="execTaskDefaults">
        <SettingRow label="Autonomy" id="setTdAutonomyL" desc={<>
          New tasks run by themselves, from your request to completion: no plan approval and no verification. QA tests the work. You can still steer a task at any time.
          {why ? <> · <span data-testid="task-defaults-reason">{why}</span></> : null}
          {noTools ? <> · <span data-testid="task-defaults-no-tools">{noTools}</span></> : null}
        </>}>
          {tip(why || noTools, <Switch checked={on} disabled={locked || !!noTools} aria-label="Autonomy for new tasks" onCheckedChange={turnAutonomy} />)}
        </SettingRow>
        <SettingRow label="Send to QA" id="setTdQaL" desc={<>
          Every new task goes to QA when its agent finishes it.
          {conf.qa_agent_alias ? <> QA agent: {conf.qa_agent_alias}.</> : null}
          {on ? <> Autonomy needs it.</> : null}
        </>}>
          {tip(why || (on ? AUTONOMY_NEEDS_QA : null), <Switch checked={qa} disabled={locked || on} aria-label="Send new tasks to QA" onCheckedChange={turnQa} />)}
        </SettingRow>
        {on ? (
          <SettingRow label="Failed QA rounds" id="setTdRoundsL" desc={`A task stops and asks you after ${rounds} failed round${rounds === 1 ? "" : "s"}. Your reply starts a new count.`}>
            <div className="set-agent-limit" role="group" aria-labelledby="setTdRoundsL">
              <Button size="sm" variant="secondary" aria-label="Fewer failed QA rounds" disabled={locked || rounds <= 1} onClick={() => step(rounds - 1)}>−</Button>
              <output aria-live="polite">{rounds}</output>
              <Button size="sm" variant="secondary" aria-label="More failed QA rounds" disabled={locked || rounds >= 10} onClick={() => step(rounds + 1)}>+</Button>
            </div>
          </SettingRow>
        ) : null}
      </SettingRows>
      {pickQa ? (
        <Dialog
          title="Who tests the work?" size="sm" onClose={() => setPickQa(null)}
          description="This project has no QA agent. Finished tasks go to this agent, and it never tests its own work."
          footer={<>
            <Button variant="ghost" onClick={() => setPickQa(null)}>Cancel</Button>
            <Button variant="primary" busy={busy} onClick={() => void save(
              { ...pickQa, ...(agent === CREATE ? { create_qa_agent: true } : { qa_agent_id: agent }) },
              pickQa.autonomy === "on" ? "New tasks now run by themselves." : "New tasks now go to QA when finished.",
            )}>Turn on</Button>
          </>}
        >
          <label className="set-td-pick">QA agent{" "}
            <select value={agent} onChange={(e) => setAgent(e.target.value)}>
              <option value={CREATE}>Create a QA agent</option>
              {agents.map((a) => <option key={a.id} value={a.id}>{a.alias}</option>)}
            </select>
          </label>
        </Dialog>
      ) : null}
      {askOpen ? (
        <Dialog
          title="Turn off Autonomy" size="sm" onClose={() => setAskOpen(false)}
          description={`${tasksWord(conf.open_autonomous_tasks)} still run${conf.open_autonomous_tasks === 1 ? "s" : ""} by ${conf.open_autonomous_tasks === 1 ? "itself" : "themselves"}. Turn Autonomy off for new tasks only, or for these too?`}
          footer={<>
            <Button variant="ghost" onClick={() => setAskOpen(false)}>Cancel</Button>
            <Button variant="secondary" busy={busy} onClick={() => void save({ autonomy: "off", also_open_tasks: true }, "New tasks now ask for your approval.")}>Also open tasks</Button>
            <Button variant="primary" busy={busy} onClick={() => void save({ autonomy: "off" }, "New tasks now ask for your approval.")}>New tasks only</Button>
          </>}
        />
      ) : null}
    </SettingsGroup>
  );
}

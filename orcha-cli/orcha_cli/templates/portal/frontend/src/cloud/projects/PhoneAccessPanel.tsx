/**
 * PhoneAccessPanel: phones of a project that runs on this computer.
 *
 * Three things, in this order: the switch (phone access on or off, at once), pairing a phone
 * with a one-time code, and the paired phones with a Remove button. The server side is
 * portal_backend/pairing_routes.py; docs/phone-pairing-protocol.md describes the pairing.
 *
 * A code exists only while somebody looks at it: it is made on a click (or when the "Pair
 * your phone" dialog opens) and cancelled when this panel closes. It is never renewed by
 * itself, so a forgotten screen does not keep a pairing open.
 */
import { useCallback, useEffect, useRef, useState } from "react";
import { Icon } from "../../components/ui";
import { Button, ConfirmDialog } from "../../components/primitives";
import { relTime } from "../../lib/format";
import { CloudIcon } from "./icons";
import "./pairing-v2.css";

interface Phone { id: string; label: string | null; platform: string | null; person: string; created_at: string; last_used_at: string | null }
interface CodeState { live: boolean; wrong_tries: number; ended: string | null; needs_confirmation: boolean }
export interface PhoneAccess {
  enabled: boolean; open: boolean; available: boolean; reason: string | null; port: number | null;
  addresses: { address: string; kind: string }[]; code: CodeState; phones: Phone[];
}
interface NewCode {
  code: string; address: string; addresses: { address: string; kind: string }[];
  human: { id: string; alias: string }; expires_at: string; expires_in_seconds: number; qr_svg: string;
}
interface Detail { reason?: string; message?: string; humans?: { id: string; alias: string }[] }

export const POLL_MS = 2000;
const URGENT_MS = 30 * 1000;

class Refusal extends Error {
  constructor(readonly detail: Detail) { super(detail.message || "Something went wrong. Try again."); }
}

async function call<T>(method: string, url: string, body?: unknown, keepalive = false): Promise<T> {
  const r = await fetch(url, {
    method, keepalive, headers: { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const data = (await r.json().catch(() => null)) as { detail?: Detail | string } | null;
  if (r.ok) return data as T;
  const detail = data?.detail;
  throw new Refusal(typeof detail === "object" && detail ? detail : { message: typeof detail === "string" ? detail : undefined });
}

const clock = (ms: number) => {
  const total = Math.max(0, Math.ceil(ms / 1000));
  return Math.floor(total / 60) + ":" + String(total % 60).padStart(2, "0");
};
const OFFLINE = "Can't reach Embodent on this computer. This page tries again by itself.";
const ENDED: Record<string, string> = {
  tries: "The code ended after 5 wrong tries.",
  cancelled: "The code was stopped.",
};
const platformName = (p: string | null) => (p === "ios" ? "iPhone" : p === "android" ? "Android" : "Phone");
const addressName = (a: { address: string; kind: string }) =>
  a.address + (a.kind === "private" ? " (VPN or private network)" : " (this network)");

export function PhoneAccessPanel({ cid, pairNow = false }: {
  cid: string;
  /** make a code as soon as phone access is open: the "Pair your phone" dialog */
  pairNow?: boolean;
}) {
  const base = "/api/containers/" + encodeURIComponent(cid) + "/pairing";
  const [access, setAccess] = useState<PhoneAccess | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [offline, setOffline] = useState(false);
  const [code, setCode] = useState<NewCode | null>(null);
  const [left, setLeft] = useState(0);
  const [people, setPeople] = useState<{ id: string; alias: string }[] | null>(null);
  const [warned, setWarned] = useState(false);
  const [paired, setPaired] = useState<Phone | null>(null);
  const [removing, setRemoving] = useState<Phone | null>(null);
  const known = useRef<Set<string>>(new Set());
  const hasCode = useRef(false);
  const asked = useRef(false);
  const epoch = useRef(0); // an answer that was asked for before the last change is dropped
  hasCode.current = code !== null;

  const refresh = useCallback(async () => {
    const started = epoch.current;
    try {
      const now = await call<PhoneAccess>("GET", base + "/phones");
      if (started !== epoch.current) return;
      setAccess(now); setOffline(false);
    } catch (e) {
      if (e instanceof Refusal && e.detail.message) setError(e.message); else setOffline(true);
    }
  }, [base]);

  useEffect(() => {
    void refresh();
    const timer = setInterval(() => void refresh(), POLL_MS);
    return () => {
      clearInterval(timer);
      if (hasCode.current) void call("DELETE", base + "/code", undefined, true).catch(() => undefined);
    };
  }, [base, refresh]);

  const makeCode = useCallback(async (options: { human?: string; address?: string; confirmed?: boolean } = {}) => {
    setBusy("code"); setError(null); setPaired(null);
    try {
      const now = await call<PhoneAccess>("GET", base + "/phones");
      known.current = new Set(now.phones.map((p) => p.id));
      const made = await call<NewCode>("POST", base + "/code", {
        human_agent_id: options.human ?? null, address: options.address ?? null, confirmed: options.confirmed ?? false,
      });
      epoch.current += 1;
      setAccess({ ...now, code: { live: true, wrong_tries: 0, ended: null, needs_confirmation: false } });
      setCode(made); setLeft(made.expires_in_seconds * 1000); setPeople(null); setWarned(false);
    } catch (e) {
      const detail = e instanceof Refusal ? e.detail : {};
      setCode(null);
      if (detail.reason === "choose_human" && detail.humans) setPeople(detail.humans);
      else if (detail.reason === "too_many_wrong_tries") setWarned(true);
      else setError((e as Error).message);
    } finally { setBusy(null); }
  }, [base]);

  const endCode = useCallback(() => {
    setCode(null);
    void call("DELETE", base + "/code").catch(() => undefined);
  }, [base]);

  useEffect(() => {
    if (pairNow && access?.open && !asked.current) { asked.current = true; void makeCode(); }
  }, [pairNow, access?.open, makeCode]);

  // the countdown; the code is gone on the server at the same moment
  const expires = code?.expires_at;
  useEffect(() => {
    if (!expires) return;
    const end = Date.now() + (code?.expires_in_seconds ?? 0) * 1000;
    const timer = setInterval(() => setLeft(end - Date.now()), 500);
    return () => clearInterval(timer);
  }, [expires, code?.expires_in_seconds]);

  // a phone that was not in the list when the code was made has just been paired
  useEffect(() => {
    if (!code || !access) return;
    const fresh = access.phones.find((p) => !known.current.has(p.id));
    if (fresh) { setPaired(fresh); setCode(null); }
  }, [access, code]);

  const change = async (enabled: boolean) => {
    setBusy("access"); setError(null); setPaired(null); setPeople(null); setWarned(false);
    if (!enabled) setCode(null);
    try {
      const now = await call<PhoneAccess>("PUT", base + "/access", { enabled });
      epoch.current += 1;
      setAccess(now);
    } catch (e) {
      setError((e as Error).message); void refresh();
    } finally { setBusy(null); }
  };

  const remove = async (phone: Phone) => {
    setBusy("remove"); setError(null);
    try { await call("DELETE", base + "/phones/" + encodeURIComponent(phone.id)); await refresh(); } catch (e) {
      setError((e as Error).message);
    } finally { setBusy(null); setRemoving(null); }
  };

  if (!access) {
    return error || offline
      ? <div className="pair-warning" role="alert"><p>{error ?? OFFLINE}</p></div>
      : <div className="pair-loading"><Icon name="clock" cls="" /><span>Loading phone access...</span></div>;
  }
  if (!access.available) {
    return <p className="pair-foot">Phones cannot connect to this project directly. If it runs in Docker, move it with <code>orcha migrate-runtime</code> first.</p>;
  }

  // "used" is not an end to report: the phone that used the code appears in the list
  const over = code === null || (left > 0 && (access.code.live || access.code.ended === "used"))
    ? null : ENDED[access.code.ended ?? ""] ?? "The code expired.";
  return (
    <div className="phone-access">
      <div className="phone-switch">
        <div className="grow">
          <div className="phone-title" id="phoneAccessState">
            Phone access is {access.open ? "on" : access.enabled ? "on, but closed" : "off"}
          </div>
          <p className="pair-foot">
            {access.open
              ? "Only paired phones can connect. The connection is encrypted."
              : access.enabled
                ? access.reason
                : "No device on the network can reach this project."}
          </p>
        </div>
        {access.enabled && !access.open ? (
          <Button size="sm" variant="secondary" icon="refresh" busy={busy === "access"} onClick={() => void change(true)}>Try again</Button>
        ) : null}
        {access.enabled ? (
          <Button size="sm" variant="secondary" busy={busy === "access" && access.open} disabled={busy === "access"} onClick={() => void change(false)} data-act="phone-access-off">
            Turn off phone access
          </Button>
        ) : (
          <Button size="sm" variant="primary" icon="phone" busy={busy === "access"} onClick={() => void change(true)} data-act="phone-access-on">
            Turn on phone access
          </Button>
        )}
      </div>

      {error || offline ? <div className="pair-warning" role="alert"><p>{error ?? OFFLINE}</p></div> : null}
      {paired ? (
        <div className="phone-paired" role="status"><Icon name="check" cls="" /><span><b>{paired.label || platformName(paired.platform)}</b> is paired as {paired.person}.</span></div>
      ) : null}

      {access.open && warned ? (
        <div className="pair-warning" role="alert">
          <div className="pair-warn-title"><CloudIcon name="alert" cls="" /><span>Many wrong codes were entered</span></div>
          <p>Somebody on this network entered wrong codes several times. If it was not you, turn off phone access.</p>
          <div className="pair-acts">
            <Button size="sm" variant="secondary" busy={busy === "code"} onClick={() => void makeCode({ confirmed: true })}>It was me. Make a new code</Button>
          </div>
        </div>
      ) : null}

      {access.open && people ? (
        <div className="pair-chooser">
          <label className="pair-chooser-l" htmlFor="phoneFor">Pair as</label>
          <p className="pair-chooser-h">This project has several people. Choose whose phone this is.</p>
          <select id="phoneFor" defaultValue="" onChange={(e) => { if (e.target.value) void makeCode({ human: e.target.value }); }}>
            <option value="" disabled>Select a person…</option>
            {people.map((p) => <option key={p.id} value={p.id}>{p.alias}</option>)}
          </select>
        </div>
      ) : null}

      {access.open && code && !over ? (
        <div className="pair-grid">
          <div className="pair-card">
            <div className="pair-qr" role="img" aria-label="QR code to pair a phone" dangerouslySetInnerHTML={{ __html: code.qr_svg }} />
            <div className="pair-scanline">Scan with the Orcha mobile app</div>
          </div>
          <div className="pair-meta">
            <div><div className="pair-label">Pairing as</div><div className="pair-value">{code.human.alias}</div></div>
            <div>
              <div className="pair-label">Or type this address and code</div>
              <div className="pair-value mono" id="phoneAddress">{code.address}</div>
              <div className="pair-code mono" id="phoneCode">{code.code}</div>
            </div>
            {code.addresses.length > 1 ? (
              <div className="pair-chooser">
                <label className="pair-chooser-l" htmlFor="phoneVia">Address of this computer</label>
                <select id="phoneVia" value={code.address.replace(/:\d+$/, "")} disabled={busy === "code"}
                  onChange={(e) => void makeCode({ human: code.human.id, address: e.target.value })}>
                  {code.addresses.map((a) => <option key={a.address} value={a.address}>{addressName(a)}</option>)}
                </select>
              </div>
            ) : null}
            <div className={"pair-expiry" + (left <= URGENT_MS ? " is-urgent" : "")}><Icon name="clock" cls="gl" /><span>Works once, for {clock(left)}</span></div>
            {access.code.wrong_tries > 0 ? <p className="pair-foot" role="status">Wrong tries: {access.code.wrong_tries} of 5</p> : null}
            <div><Button size="sm" variant="secondary" onClick={endCode}>Stop pairing</Button></div>
          </div>
        </div>
      ) : null}

      {access.open && code && over ? (
        <div className="phone-again">
          <p role="status">{over}</p>
          <Button size="sm" variant="primary" busy={busy === "code"} onClick={() => void makeCode({ human: code.human.id })}>Show a new code</Button>
        </div>
      ) : null}

      {access.open && !code && !people && !warned ? (
        <div><Button size="sm" variant={access.phones.length ? "secondary" : "primary"} icon="phone" busy={busy === "code"} onClick={() => void makeCode()} data-act="phone-pair">
          {access.phones.length ? "Pair another phone" : "Pair a phone"}
        </Button></div>
      ) : null}

      <div className="phone-list">
        <div className="pair-label">Paired phones</div>
        {access.phones.length === 0 ? <p className="pair-foot">No phone is paired.</p> : (
          <ul>
            {access.phones.map((p) => (
              <li key={p.id}>
                <Icon name="phone" cls="" />
                <div className="grow">
                  <div className="pair-value">{p.label || platformName(p.platform)}</div>
                  <div className="pair-foot">{platformName(p.platform)} · {p.person} · paired {relTime(p.created_at)} · {p.last_used_at ? "last used " + relTime(p.last_used_at) : "never used"}</div>
                </div>
                <Button size="sm" variant="ghost" aria-label={"Remove " + (p.label || "phone")} onClick={() => setRemoving(p)}>Remove</Button>
              </li>
            ))}
          </ul>
        )}
      </div>

      {removing ? (
        <ConfirmDialog
          title={"Remove " + (removing.label || "this phone") + "?"}
          description="It loses access at once. To use it again, pair it with a new code."
          confirmLabel="Remove phone" danger busy={busy === "remove"}
          onConfirm={() => void remove(removing)} onClose={() => setRemoving(null)}
        />
      ) : null}
    </div>
  );
}

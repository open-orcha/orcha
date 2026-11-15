"""Claim, isolate, spawn, and register notifier work-lane workers."""

from __future__ import annotations

from .launch_model import admitted_candidate

import sys
import time
import uuid

from .notifier_routing_handoff import carry_previous_checkout
from . import notifier_workflow, notifier_managed_limits

# A move between checkouts never blocks a worker start (#288). When the saved
# files of the previous checkout cannot be carried into the destination, the
# worker starts anyway and the task thread gets ONE notice per interval naming
# the checkout that still holds them, so a human can collect them with
# "Bring changes into main" (or `orcha worktree bring-in`).
LEFT_BEHIND_NOTICE_INTERVAL_SECS = 1800.0

_LEFT_BEHIND_NOTICE_TS: dict = {}


def reset_notice_state() -> None:
    """Forget notice timestamps (tests and daemon restarts)."""
    _LEFT_BEHIND_NOTICE_TS.clear()


def _due(registry, key, interval, now=None):
    """Return whether a notice keyed by ``key`` may be posted again, stamping it if so."""
    now = time.time() if now is None else now
    last = registry.get(key)
    if last is not None and now - last < interval:
        return False
    registry[key] = now
    return True


def _previous_checkout_hint(api_base, candidate, task_id, services):
    """Best-effort path of the checkout whose files were not carried (for a notice)."""
    try:
        from .notifier_routing_handoff import previous_checkout

        return previous_checkout(
            api_base, candidate["agent_id"], services, task_id=task_id, lane="work"
        ) or "(unknown)"
    except Exception:  # noqa: BLE001 - the notice is informational only
        return "(unknown)"


def notice_left_behind(api_base, candidate, task_id, destination_cwd, services, *, quiet=False):
    """Tell the task thread (once per interval) which checkout still holds uncommitted work.

    The worker has already been routed to ``destination_cwd``; nothing is paused.
    """
    previous = _previous_checkout_hint(api_base, candidate, task_id, services)
    if not quiet:
        print(
            f"[notifier] {candidate.get('alias')}: starting in {destination_cwd} without "
            f"the uncommitted files saved in {previous}",
            file=sys.stderr,
        )
    if not task_id:
        return False
    if not _due(
        _LEFT_BEHIND_NOTICE_TS,
        (candidate["agent_id"], task_id),
        LEFT_BEHIND_NOTICE_INTERVAL_SECS,
    ):
        return False
    services._post_json(
        f"{api_base}/api/tasks/{task_id}/messages",
        {
            "author_agent_id": candidate["agent_id"],
            "body": (
                "Starting in my task checkout without the uncommitted files saved in my "
                f"previous checkout `{previous}`. That checkout is preserved as-is; use "
                "**Bring changes into main** on it (Code Space, or `orcha worktree "
                "bring-in`) to collect them."
            ),
        },
    )
    return True


def _worktree_for(candidate, auto_tasks, live_workers, dry_run, services):
    """Provision isolation appropriate to the candidate's likely work."""
    headless_cwd = candidate.get("headless_cwd")
    noncode_events = ("request_answered", "request_closed")
    single_noncode = (candidate.get("pending_events") or 0) <= 1 and candidate.get(
        "latest_event"
    ) in noncode_events
    code_wake = (
        bool(auto_tasks)
        or bool(candidate.get("wake_task_id"))
        or bool(candidate.get("context_task_id"))
        or not single_noncode
    )
    task_id = candidate.get("context_task_id") or (
        auto_tasks[0] if auto_tasks else candidate.get("wake_task_id")
    )
    worktree = branch = None
    task_worktree = False
    if code_wake and headless_cwd and not dry_run and live_workers is not None:
        if task_id:
            worktree, branch = services._provision_task_worktree(
                headless_cwd, candidate.get("alias"), task_id
            )
            task_worktree = worktree is not None
        if worktree is None:
            worktree, branch = services._provision_worktree(
                headless_cwd, candidate.get("alias")
            )
    return worktree, branch, task_worktree


def _worker_state(
    candidate,
    *,
    process,
    run_id,
    log_path,
    worktree,
    branch,
    task_worktree,
    cap,
    event,
    run_task_id,
    token,
    prompt,
    sandbox_container_id=None,
    launch_started_ts=None,
):
    """Build the daemon-owned state used by progress and completion reapers."""
    now = time.time()
    task_bound = run_task_id is not None
    handled = candidate.get("handled_event_ids") or []
    wake_ack_ts = candidate.get("ack_through_ts")
    if wake_ack_ts is None:
        wake_ack_ts = candidate.get("max_event_ts")
    respawn = {
        "prompt": prompt,
        "flags": candidate.get("headless_flags"),
        "alias": candidate.get("alias"),
        "model": candidate.get("model"),
        "reasoning_effort": candidate.get("reasoning_effort"),
        "model_runtime": candidate.get("model_runtime"),
        "task_id": run_task_id,
        "task_bound": task_bound,
        "task_worktree": task_worktree,
        "handled_event_ids": handled,
        "event": event,
    }
    return {
        "proc": process,
        "completion": candidate.get('completion'),
        "hard_deadline": (launch_started_ts or now) + cap,
        "launch_started_ts": launch_started_ts or now,
        "last_size": 0,
        "last_progress_ts": now,
        "run_id": run_id,
        "log_path": log_path,
        # I4: the wake's sandbox container rides the record so every
        # completion path can reap it (container + api-config) after stamping.
        "sandbox_container_id": sandbox_container_id,
        "worktree": worktree,
        "branch": branch,
        "base_cwd": candidate.get("headless_cwd"),
        # Task failure/retry semantics must not depend on whether durable
        # task-worktree provisioning succeeded. A generic fallback is still a
        # task-bound run and must never acknowledge directives after failure.
        "task_bound": task_bound,
        "task_worktree": task_worktree,
        "started_ts": now,
        "agent_id": candidate["agent_id"],
        "lines_offset": 0,
        "lines_seq": 1,
        "lines_buf": b"",
        "cap": cap,
        "respawns": 0,
        "wake_event": event,
        # The server may ground a sole assignment/rework directive through
        # context_task_id even when wake_task_id is empty. Preserve that task
        # identity so every failure path withholds the directive for retry.
        "wake_task_id": run_task_id,
        "wake_ack_ts": wake_ack_ts,
        "handled_event_ids": handled,
        "respawn_ctx": respawn,
        "run_token": token,
        "lane": "work",
    }


def _release_unlaunched(api_base, candidate, services, admission_id):
    """No worker started for this exact admission; a lost release keeps the attempt spent."""
    completion = candidate.get("completion")
    if completion and admission_id:
        services._post_json(
            f"{api_base}/api/tasks/{completion['task_id']}/job-monitors/"
            f"{completion['job_id']}/unlaunched-wake",
            {**completion, "admission_id": admission_id},
        )


def worker_cap(api_base, task_id, cap, services):
    """The worker's hard cap: a Quality run's task gets `QUALITY_CAP_SECS`."""
    if not task_id:
        return cap
    qa = services._get_json(f"{api_base}/api/tasks/{task_id}/qa") or {}
    quality = qa.get("is_run_task") or any(r.get("qa_task_id") == task_id for r in qa.get("requests") or [])
    return max(cap, services.QUALITY_CAP_SECS) if quality else cap


def spawn(
    api_base,
    candidate,
    *,
    prompt,
    event,
    dry_run,
    quiet,
    lease_ttl,
    live_workers,
    services,
):
    """Claim and launch one ephemeral worker, preserving all public wake seams."""
    cap = (
        max(lease_ttl, services.HARD_CAP_MIN_SECS)
        if live_workers is not None
        else lease_ttl
    )
    claim_ttl = services.WAKE_LEASE_TTL_SECS if live_workers is not None else cap
    lane = "work"
    # Each launcher owns its admission; only that identity can ever return it.
    admission_id = str(uuid.uuid4()) if candidate.get("completion") else None
    if not dry_run:
        claim = services._post_json(
            f"{api_base}/api/agents/{candidate['agent_id']}/wake-claim",
            {
                "lease_ttl": claim_ttl,
                "kind": "ephemeral",
                "event": event,
                "lane": lane,
                **({'completion':candidate['completion'], 'admission_id':admission_id}
                   if candidate.get('completion') else {}),
            },
        )
        if not (claim and claim.get("claimed")):
            if claim is None:
                _release_unlaunched(api_base, candidate, services, admission_id)
            reason = (claim or {}).get("reason", "claim failed (unreachable)")
            if not quiet:
                print(f"[notifier] skip {candidate['alias']} — single-flight: {reason}")
            return None

    if not dry_run:
        candidate = admitted_candidate(candidate, claim)
    auto_tasks = candidate.get("auto_start_task_ids") or []
    run_task_id = candidate.get("context_task_id") or (
        auto_tasks[0] if auto_tasks else candidate.get("wake_task_id")
    )
    workflow_launch = None
    if candidate.get("workflow_id") and not dry_run:
        if live_workers is None:
            return None  # no reaper means no positive stop observation
        workflow_launch = notifier_workflow.reserve_candidate(api_base, candidate)
        if not workflow_launch:
            services._post_json(f"{api_base}/api/agents/{candidate['agent_id']}/wake-ack",
                                {"kind": "workflow_admission_refused", "release_lease": True, "lane": lane})
            notifier_workflow.announce_refusal(api_base, candidate, services._post_json, quiet=quiet,
                                               log=getattr(services, "_lifecycle_log", None))
            return None
        candidate = admitted_candidate(candidate, workflow_launch)
    resume_rendered = False
    protocol_sink: dict = {}
    if dry_run:
        persona = None
    else:
        persona_result = services._build_persona(
            api_base,
            candidate["agent_id"],
            task_id=run_task_id,
            self_wake={
                "injected": candidate.get("self_wake_injected"),
                "task_id": candidate.get("self_wake_task_id"),
            },
            return_resume_rendered=True,
            protocol_sink=protocol_sink,
        )
        if isinstance(persona_result, tuple):
            persona, resume_rendered = persona_result
        else:
            persona = persona_result

    headless_cwd = candidate.get("headless_cwd")
    if not dry_run and run_task_id:
        from .job_guidance import startup_guidance
        persona = (persona or '') + startup_guidance(headless_cwd, run_task_id)
    log_path = None
    if headless_cwd and not dry_run:
        log_path = (
            services.pathlib.Path(headless_cwd)
            / ".claude"
            / ".orcha-wakes"
            / f"{candidate.get('alias', 'agent')}-{int(time.time())}.log"
        )
    worktree, branch, task_worktree = _worktree_for(
        candidate, auto_tasks, live_workers, dry_run, services
    )
    run_cwd = worktree or headless_cwd
    carried = dry_run or carry_previous_checkout(
        api_base,
        candidate["agent_id"],
        run_cwd,
        services,
        task_id=run_task_id,
        lane="work",
        require_taskless=run_task_id is None,
    )
    if not carried:
        notice_left_behind(
            api_base, candidate, run_task_id, run_cwd, services, quiet=quiet
        )
    token = (
        None
        if dry_run or workflow_launch
        else services._mint_embodiment_token(
            api_base, candidate["agent_id"], lane, "headless"
        )
    )
    if workflow_launch:
        # Recorded on the preallocated run at activation (the run is not POSTed here).
        workflow_launch["run_details"] = {
            "log_path": str(log_path) if log_path else None,
            "worktree": worktree,
            "branch": branch,
            "base_cwd": headless_cwd,
            "runtime": candidate.get("model_runtime"),
        }
    launch_started_ts = time.time()
    _spawn_info: dict = {}
    sent, command, process = services.spawn_headless(
        run_cwd,
        prompt,
        candidate.get("headless_flags"),
        dry_run,
        alias=candidate.get("alias"),
        system_prompt=persona,
        model=candidate.get("model"),
        reasoning_effort=candidate.get("reasoning_effort"),
        runtime=candidate.get("model_runtime"),
        log_path=log_path,
        run_token=token,
        conversation=False,
        spawn_info=_spawn_info,
        **({"workflow_launch": workflow_launch} if workflow_launch else {}),
    )
    # Issue #75: the box-wide concurrency cap deferred this spawn (ground-truth count
    # ≥ budget at decision time). NOT a failure — release everything we speculatively
    # claimed (lease, worktree) so the candidate re-competes cleanly on a later tick in
    # the SAME server-side ORDER BY created_at order (oldest agent first = fairness, no
    # starvation), and log the cap ONCE for this deferral (per tick, not per second).
    if _spawn_info.get("deferred"):
        if workflow_launch:
            notifier_workflow.abort_reserved(workflow_launch)
        if worktree:
            services._teardown_worktree(headless_cwd, worktree, branch)
        if not dry_run:
            services._revoke_or_defer(api_base, token)
            if not workflow_launch:
                _release_unlaunched(api_base, candidate, services, admission_id)
        if not quiet:
            print(
                f"[notifier] cap-deferred wake for {candidate.get('alias')}: "
                f"{command} — stays eligible next tick"
            )
        return None
    if sent and process is not None and live_workers is not None:
        _run_payload = {
            "wake_kind": "ephemeral",
            "wake_event": event,
            "task_id": run_task_id,
            "log_path": str(log_path) if log_path else None,
            "pid": getattr(process, "pid", None),
            "runtime": candidate.get("model_runtime"),
            "worktree": worktree,
            "branch": branch,
            "base_cwd": headless_cwd,
            "lane": lane,
            "token_id": token,
        }
        if "task_id" in protocol_sink:
            # GH #343: the task whose instructions the prompt carries, so pausing it stops us.
            _run_payload["protocol_task_id"] = protocol_sink["task_id"]
        # Remote-runner §3.3c: a sandbox wake stamps its container name (and wake_kind)
        # so re-adoption by label + container-runtime metering work off the run row.
        if _spawn_info.get("sandbox_container_id"):
            _run_payload["sandbox_container_id"] = _spawn_info["sandbox_container_id"]
            _run_payload["wake_kind"] = "sandbox"
        run = workflow_launch or services._post_json(
            f"{api_base}/api/agents/{candidate['agent_id']}/runs",
            _run_payload,
        )
        run_id = (run or {}).get("run_id")
        if not run_id and not quiet:
            print(
                f"[notifier] WARN: worker_run NOT recorded for "
                f"{candidate.get('alias')} — POST /runs failed "
                f"(returned {run!r}); the worker is running unseen",
                file=sys.stderr,
            )
        live_workers[candidate["agent_id"]] = _worker_state(
            candidate,
            process=process,
            run_id=run_id,
            log_path=log_path,
            worktree=worktree,
            branch=branch,
            task_worktree=task_worktree,
            cap=worker_cap(api_base, run_task_id, cap, services),
            event=event,
            run_task_id=run_task_id,
            token=token,
            prompt=prompt,
            sandbox_container_id=_spawn_info.get("sandbox_container_id"),
            launch_started_ts=launch_started_ts,
        )
        if workflow_launch:
            live_workers[candidate["agent_id"]].update(workflow=True, workflow_generation=workflow_launch["generation"])
        notifier_managed_limits.publish_limits(api_base, live_workers[candidate["agent_id"]], services)
    elif worktree and not sent:
        services._teardown_worktree(headless_cwd, worktree, branch)
        services._revoke_or_defer(api_base, token)
    elif not sent and not dry_run:
        services._revoke_or_defer(api_base, token)
    if workflow_launch and not sent:
        notifier_workflow.abort_reserved(workflow_launch)
    return {
        "sent": sent,
        "command": command,
        "resume_rendered": resume_rendered,
        "lane": lane,
    }

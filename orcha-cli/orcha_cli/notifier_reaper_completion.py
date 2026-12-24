"""Finalize exited, stopped, and completed notifier workers."""

from __future__ import annotations

import json
import subprocess
import time

from . import notifier_deliverables
from .notifier_runtime import RUNTIME_GEMINI, _is_one_shot_cli_runtime
from . import notifier_worktree_gc
from . import notifier_workflow
from . import notifier_managed_jobs
from . import notifier_background_survivors as bg


def _save_task_result(api_base, aid, worker, diff, failed_drains, services):
    task_id = (worker.get("respawn_ctx") or {}).get("task_id")
    sha = services._checkpoint_task_worktree(
        worker.get("base_cwd"),
        worker.get("worktree"),
        worker.get("branch"),
        task_id,
        worker.get("run_id"),
    )
    failed_drains.pop((aid, task_id), None)
    if sha or (diff or "").strip():
        saved = services._saved_ref(worker, sha, diff)
        human = services._saved_human_line(
            worker.get("base_cwd"), worker.get("branch"), sha
        )
        services._record_task_saved_ref(api_base, worker, saved, human)
        services._synthesize_task_digest(
            api_base, aid, task_id, saved, worker.get("started_ts"), human
        )


def _release_worker(api_base, aid, worker, lane, kind, services, *, task=False):
    body = {"kind": kind, "release_lease": True, "lane": lane, "run_id": worker.get("run_id")}
    if task:
        body["delivered_ts"] = None
    services._post_json(
        f"{api_base}/api/agents/{aid}/wake-ack",
        body,
    )


def _stray_background(proc, settle_secs=2.0, known=None):
    """GH #421: background commands the worker left behind (they outlive it).

    Returns ``(found, still_running)``. Only processes the worker provably owns count (see
    notifier_background_survivors). Re-checked after ``settle_secs`` so helpers the runtime is
    still shutting down (for example MCP servers) are not reported. Survivors are stopped:
    nothing supervises them; ``still_running`` lists any that could not be stopped."""
    if not isinstance(proc, subprocess.Popen) or proc.returncode is None:
        return [], []  # only a real, already-reaped worker leader
    try:
        return bg.sweep(bg.ownership_for(proc, known), settle_secs)
    except Exception:
        return [], []


def _exit_reason(api_base, worker, stray, services, still_running=None):
    """Run-history label for an ordinary exit; None when there is nothing to say."""
    reason = None
    if stray:
        # Review round 12: a forced stop whose run-history write failed left its own cause
        # (a checkpoint, for example); the history saved now keeps it.
        base = dict(worker.get("bg_pending_reason") or {})
        base["run_id"] = str(worker.get("run_id"))
        reason = bg.kill_reason(stray, base, still_running)
    elif _waiting_for_command(api_base, worker, services):
        reason = {"run_id": str(worker.get("run_id")), "cause": WAITING_FOR_COMMAND}
    return json.dumps(reason) if reason else None


WAITING_FOR_COMMAND = "waiting_for_command"


def _waiting_for_command(api_base, worker, services):
    """True when the worker yielded (`orcha job yield`) to wait for a running command."""
    getter = getattr(services, "_get_json", None)
    if not (getter and worker.get("run_id")):
        return False
    try:
        wait = getter(f"{api_base}/api/runs/{worker.get('run_id')}/job-wait")
    except Exception:
        return False
    return bool(wait and wait.get("waiting"))


def handle_exited(
    api_base,
    aid,
    worker,
    live_workers,
    failed_drains,
    agent_hold_until,
    now,
    quiet,
    services,
):
    """Finalize a child process which has already exited."""
    proc = worker["proc"]
    lane = worker.get("lane", "work")
    notifier_managed_jobs.prepare(api_base, worker, services, reason='worker_exited', stop=True)
    # Review round 11: what an earlier kill (a checkpoint, for example) already stopped
    # cannot be rediscovered here, so its evidence is joined with this sweep.
    stray, still_running = bg.merge(
        bg.take_cleanup(proc), _stray_background(proc, known=worker.get("bg_owner")))
    quiet_note = bool(worker.get("bg_note_quiet"))
    # A forced stop that already reported these commands (a workflow checkpoint) is not
    # repeated on the thread.
    new_stray = [row for row in stray if row["pid"] not in set(worker.get("bg_reported_pids") or ())]
    exit_reason = _exit_reason(api_base, worker, stray, services, still_running)
    diff = services._capture_diff(
        worker.get("worktree") or worker.get("base_cwd")
    )
    runtime = services._normalize_runtime(
        (worker.get("respawn_ctx") or {}).get("model_runtime")
    )
    # Review round 13: a forced stop (a checkpoint, for example) whose run-history write
    # failed is finalized here as that stop, under its own status and cause. Its signal exit
    # is not an unexpected one-shot CLI failure, so it never takes the failure drain.
    pending_status = worker.get("bg_pending_status") if worker.get("bg_pending_reason") else None
    status = pending_status or "exited"
    if (pending_status is None and _is_one_shot_cli_runtime(runtime)
            and not worker.get('workflow_checkpoint_finished')):
        status = _runtime_exit_status(services, runtime, worker.get("log_path"), proc.returncode)
    is_task_worktree = bool(worker.get("task_worktree"))
    is_task_bound = bool(worker.get("task_bound", is_task_worktree))
    task_id = (worker.get("respawn_ctx") or {}).get("task_id")
    if is_task_bound and status in ("rate_limited", "failed"):
        # Review round 8: a failed or rate-limited exit keeps its own cause and cooldown, but
        # the background commands cleanup found (and any still running) stay in run history
        # and on the task thread, with the same recovery advice as an ordinary exit.
        extra = {"background": bg.kill_reason(stray, None, still_running)} if stray else {}
        services._drain_task_failure(
            api_base,
            worker,
            aid,
            task_id,
            status,
            proc.returncode,
            diff,
            failed_drains=failed_drains,
            agent_hold_until=agent_hold_until,
            now=now,
            quiet=quiet,
            w_lane=lane,
            live_workers=live_workers,
            pid=proc.pid,
            drain_desc="drained",
            **extra,
        )
        if new_stray:
            bg.report(api_base, worker, stray, services, still_running=still_running,
                      wake=not quiet_note)
        notifier_workflow.confirm_exit(api_base, aid, worker)
        return
    if worker.get('workflow_checkpoint_finished') or services._finish_run(
        api_base,
        worker.get("run_id"),
        status,
        proc.returncode,
        worker.get("log_path"),
        diff,
        **({"kill_reason": exit_reason} if exit_reason else {}),
    ):
        bg.saved(worker, proc)  # review round 12
        services._reap_sandbox_artifacts(worker)  # I4: clean completion — reap once stamped
        notifier_workflow.confirm_exit(api_base, aid, worker)
    else:
        # Review round 13: this worker is retired below; the outbox retries the history.
        bg.retain_history(api_base, worker, services, status, proc.returncode, diff, exit_reason)
    if new_stray and is_task_bound:
        bg.report(api_base, worker, stray, services, still_running=still_running,
                      wake=not quiet_note)
    if is_task_bound:
        # Non-code deliverables: upload <cwd>/.orcha/outputs/* to the task (no-op when the
        # folder is absent; best-effort, never raises; before the checkpoint commit).
        notifier_deliverables.collect_for_worker(api_base, worker, quiet=quiet)
    if is_task_worktree:
        _save_task_result(api_base, aid, worker, diff, failed_drains, services)
        _release_worker(api_base, aid, worker, lane, "released", services, task=True)
    else:
        cleanup = (
            services._safe_teardown_worktree(
                worker.get("base_cwd"),
                worker.get("worktree"),
                worker.get("branch"),
            )
            if worker.get("worktree")
            else "noop"
        )
        _release_worker(api_base, aid, worker, lane, "released", services)
    # Agent-worktree housekeeping (mig 067): a clean wake worktree the legacy teardown kept only
    # because of Embodent's own scaffolding goes now; a has-output one gets its files attached
    # to the task. Never raises; a no-op when auto clean-up is off.
    notifier_worktree_gc.after_run(api_base, worker, live_workers, quiet=quiet)
    if proc.returncode == 0:
        services._post_json(
            f"{api_base}/api/agents/{aid}/events/ack-handled",
            {"event_ids": worker.get("handled_event_ids") or []},
        )
    services._retire_headless(api_base, live_workers, aid)
    if not quiet:
        disposition = (
            "task worktree preserved"
            if is_task_worktree
            else (
                "dirty worktree preserved"
                if cleanup == "preserved-dirty"
                else "clean worktree retired"
            )
        )
        print(
            f"[notifier] worker for {aid} (pid {proc.pid}, rc={proc.returncode}) "
            f"exited ({status}) — {disposition}, lease released"
        )


def handle_human_stop(api_base, aid, worker, live_workers, renew, quiet, services):
    """Gracefully stop the exact run named by a human stop request."""
    if not (
        renew
        and renew.get("stop_requested")
        and str(renew.get("stop_run_id")) == str(worker.get("run_id"))
    ):
        return False
    stop_worker(api_base, aid, worker, live_workers, quiet, services,
                cause='human_stop', actor=renew.get('stop_requested_by'))
    return True


def stop_worker(api_base, aid, worker, live_workers, quiet, services, *, cause, actor=None):
    """Stop after local evidence capture, including revoked managed authority."""
    proc = worker["proc"]
    lane = worker.get("lane", "work")
    notifier_managed_jobs.prepare(api_base, worker, services, reason=cause, stop=True)
    cleaned = services._kill_worker(proc, graceful=True)
    diff = services._capture_diff(
        worker.get("worktree") or worker.get("base_cwd")
    )
    diag = {
        "run_id": str(worker.get("run_id")),
        "agent_id": aid,
        "cause": cause,
        "by": actor,
    }
    # Review round 11: cleanup's evidence stays in run history and on the thread, as a quiet
    # note (a human stop or lost authority never restarts the task).
    diag = bg.forced_stop(api_base, worker, proc, services, diag, cleaned)
    if services._finish_run(
        api_base,
        worker.get("run_id"),
        "killed",
        proc.returncode,
        worker.get("log_path"),
        diff,
        kill_reason=json.dumps(diag),
    ):
        bg.saved(worker, proc)  # review round 12: evidence pending until history is saved
        # I4 (force-rm: takes a still-stopping container down with it, post-stamp)
        services._reap_sandbox_artifacts(worker)
        notifier_workflow.confirm_exit(api_base, aid, worker)
    else:
        # Review round 13: this worker is retired below; the outbox retries the history.
        bg.retain_history(api_base, worker, services, "killed", proc.returncode, diff,
                          json.dumps(diag))
    services._safe_teardown_worktree(
        worker.get("base_cwd"), worker.get("worktree"), worker.get("branch")
    )
    notifier_worktree_gc.after_run(api_base, worker, live_workers, quiet=quiet)
    services._post_json(
        f"{api_base}/api/agents/{aid}/wake-ack",
        {"kind": "worker_human_stopped" if cause == 'human_stop' else 'worker_authority_lost',
         "release_lease": True, "lane": lane, "run_id": worker.get("run_id")},
    )
    services._retire_headless(api_base, live_workers, aid)
    if not quiet:
        actor = actor or ('a human' if cause == 'human_stop' else 'loss of command authority')
        print(
            f"[notifier] worker for {aid} (pid {proc.pid}, run "
            f"{worker.get('run_id')}) STOPPED by {actor} — graceful kill, "
            "worktree preserved if dirty, lease released"
        )
    return True


def _runtime_exit_status(services, runtime, log_path, returncode) -> str:
    """'rate_limited' / 'failed' / 'exited' for a finished one-shot Codex or Gemini worker."""
    if runtime == RUNTIME_GEMINI:
        from . import notifier_gemini_events

        return notifier_gemini_events.exit_status(log_path, returncode)
    return services._codex_exit_status(log_path, returncode)

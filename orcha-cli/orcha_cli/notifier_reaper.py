"""Coordinate notifier worker progress, completion, and watchdog handling."""

from __future__ import annotations

import os
import time

from . import notifier_managed_limits, notifier_managed_jobs
from . import notifier_reaper_completion as completion
from . import notifier_reaper_watchdog as watchdog
from . import notifier_background_survivors as bg


def reap_workers(
    api_base,
    live_workers,
    quiet,
    stall_secs,
    failed_drains,
    agent_hold_until,
    services,
):
    """Reap completed workers and intervene only when progress has stopped."""
    now = time.time()
    bg.flush(services, now)  # GH #421 review round 13: retry pending history and notes
    for aid, worker in list(live_workers.items()):
        proc = worker["proc"]
        lane = worker.get("lane", "work")
        services._pump_one(api_base, aid, worker)
        if proc.poll() is not None:
            completion.handle_exited(
                api_base,
                aid,
                worker,
                live_workers,
                failed_drains,
                agent_hold_until,
                now,
                quiet,
                services,
            )
            continue
        bg.track(worker)  # GH #421: keep proof of the processes this worker owns
        notifier_managed_limits.publish_limits(api_base, worker, services)
        renewal = {"lease_ttl": services.WAKE_LEASE_TTL_SECS, "lane": lane}
        if worker.get("run_id"):
            renewal["run_id"] = worker["run_id"]
        renew = services._post_json(
            f"{api_base}/api/agents/{aid}/wake-renew",
            renewal,
        )
        if renew and renew.get("renewed"):
            worker["scheduling_lease_until"] = renew.get("wake_lease_until")
        worker["lease_renewal_failed"] = not bool(renew and renew.get("renewed"))
        if completion.handle_human_stop(
            api_base, aid, worker, live_workers, renew, quiet, services
        ):
            continue
        if not notifier_managed_jobs.reconcile_renewal(api_base, worker):
            completion.stop_worker(api_base, aid, worker, live_workers, quiet, services,
                                   cause='managed_authority_lost')
            continue
        notifier_managed_jobs.prepare_if_due(api_base, worker, services, now)
        if (worker.get('respawns', 0) < services.HARD_CAP_RESPAWN_MAX
                and notifier_managed_jobs.transfer_due(worker, now)):
            services._checkpoint_and_respawn(api_base, aid, worker, live_workers, quiet)
            continue
        size = worker.get("last_size", 0)
        if worker.get("log_path"):
            try:
                size = os.path.getsize(worker["log_path"])
            except OSError:
                pass
        if size > worker.get("last_size", 0):
            worker["last_size"] = size
            worker["last_progress_ts"] = now
        stalled = now - worker.get("last_progress_ts", now) > stall_secs
        over_cap = now > worker.get("hard_deadline", now)
        if not (stalled or over_cap):
            continue
        runtime = services._normalize_runtime(
            (worker.get("respawn_ctx") or {}).get("model_runtime")
        )
        if watchdog.handle_terminal_result(
            api_base,
            aid,
            worker,
            live_workers,
            failed_drains,
            agent_hold_until,
            now,
            quiet,
            runtime,
            services,
        ):
            continue
        is_live = services._worker_is_live(worker.get("log_path"), runtime=runtime)
        if stalled and not over_cap and is_live:
            if not quiet:
                print(
                    f"[notifier] worker for {aid} (pid {proc.pid}) log-silent "
                    "but ALIVE (in-flight tool / rate-limit backoff) — not stall-killing"
                )
            continue
        respawnable = (
            bool(worker.get("respawn_ctx"))
            and worker.get("respawns", 0) < services.HARD_CAP_RESPAWN_MAX
        )
        if respawnable and (not stalled or (over_cap and is_live)):
            services._checkpoint_and_respawn(api_base, aid, worker, live_workers, quiet)
            continue
        watchdog.kill_stalled(
            api_base,
            aid,
            worker,
            live_workers,
            stall_secs,
            now,
            stalled,
            over_cap,
            is_live,
            runtime,
            services,
        )

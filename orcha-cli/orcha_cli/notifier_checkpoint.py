"""Checkpoint long-running task workers and respawn them with fresh context."""

from __future__ import annotations
from uuid import uuid4

import json

from . import notifier_managed_limits, notifier_managed_jobs
from . import notifier_background_survivors as bg
from .llm_catalog import RETIRED_MODEL_IDS



def checkpoint_and_respawn(
    api_base: str,
    agent_id: str,
    worker: dict,
    live_workers: dict,
    quiet: bool,
    services,
) -> None:
    """Gracefully checkpoint a progressing worker and replace its process."""
    if worker.get("workflow"):
        from .notifier_workflow_checkpoint import checkpoint_and_continue
        checkpoint_and_continue(api_base, agent_id, worker, live_workers, quiet, services)
        return
    process = worker["proc"]
    getter = getattr(services, '_get_json', None)
    wait = getter(f"{api_base}/api/runs/{worker.get('run_id')}/job-wait") if getter else None
    if worker.get('completion') or worker.get('wake_event') == 'managed_command_completion' or (wait and wait.get('waiting')):
        # Reaper records exit and releases the lane. Only the scheduler may
        # spend another durable completion attempt; waiting spends none.
        # Review round 11: the reaper's exit sweep reads cleanup's evidence; its note is
        # quiet, so it never wakes the task outside the completion schedule.
        worker["bg_note_quiet"] = True
        services._kill_worker(process, graceful=True)
        return
    context = worker.get("respawn_ctx") or {}
    base_cwd = worker.get("base_cwd")
    worktree = worker.get("worktree")
    branch = worker.get("branch")
    respawns = worker.get("respawns", 0) + 1
    cap = worker.get("cap", services.HARD_CAP_MIN_SECS)

    jobs_stopped = notifier_managed_jobs.prepare_replacement(api_base, worker, services)
    worker["bg_note_quiet"] = True  # review round 11: if the exit path finalizes, stay quiet
    services._kill_worker(process, graceful=True)
    if not jobs_stopped or process.poll() is None:
        # Never replace a worker while a detached command's disposition is
        # unknown. The ordinary exit path preserves its durable launch fence.
        worker['respawns'] = services.HARD_CAP_RESPAWN_MAX
        return
    source_cwd = worktree or base_cwd
    diff = services._capture_diff(source_cwd)
    exit_confirmed = False
    # Review round 11: the replaced run keeps cleanup's evidence (quiet note: the
    # replacement is already being launched).
    background = bg.forced_stop(
        api_base, worker, process, services, {"run_id": str(worker.get("run_id"))},
        status="exited")
    background_reason = (
        json.dumps(background) if background.get("background_commands") else None)
    if services._finish_run(
        api_base,
        worker.get("run_id"),
        "exited",
        0,
        worker.get("log_path"),
        diff,
        **({"kill_reason": background_reason} if background_reason else {}),
    ):
        bg.saved(worker, process)  # review round 12: evidence pending until history is saved
        # I4: the OLD wake's container, once stamped
        services._reap_sandbox_artifacts(worker)
        from .notifier_workflow import confirm_exit
        exit_confirmed = confirm_exit(api_base, agent_id, worker)
    else:
        # Review round 13: below, this record is either retired or reused for the
        # replacement run, so the outbox retries the old run's history.
        bg.retain_history(api_base, worker, services, "exited", 0, diff, background_reason)
    if worker.get('managed_transfers') and not exit_confirmed:
        notifier_managed_jobs.prepare(api_base, worker, services, reason='worker_exit_unconfirmed', stop=True)
        worker['respawns'] = services.HARD_CAP_RESPAWN_MAX
        return
    current_run = _current_run(api_base, agent_id, worker, services)
    task_id = (
        current_run.get("task_id")
        if current_run is not None
        else context.get("task_id")
    )
    # #288: a checkpoint continuation always resumes in the worker's own checkout
    # (worktrees are never switched off), so no carry between checkouts happens here.
    task_worktree = bool(worker.get("task_worktree"))
    destination_cwd = worktree or base_cwd
    if task_id and _task_paused(api_base, task_id, services):
        # GH #343: a person paused this task while the worker ran. The old worker has
        # saved and exited; no replacement starts. Resume wakes the agent again. Before
        # the claim below: a claim with no worker behind it would block the agent.
        services._revoke_or_defer(api_base, worker.get("run_token"))
        worker["respawns"] = services.HARD_CAP_RESPAWN_MAX
        return
    if context.get("model") in RETIRED_MODEL_IDS:
        # Re-enter ordinary admission after the exact old run has stopped. A
        # persona read while we retain its lease would only resolve a fallback,
        # leaving the retired preference unsaved on every checkpoint.
        if not exit_confirmed:
            worker["respawns"] = services.HARD_CAP_RESPAWN_MAX
            return
        lane = worker.get("lane", "work")
        services._post_json(f"{api_base}/api/agents/{agent_id}/wake-ack", {
            "kind": "model_retired_checkpoint", "run_id": worker.get("run_id"),
            "release_lease": True, "lane": lane,
        })
        claim_id = str(uuid4())
        worker["checkpoint_claim_id"] = claim_id
        selection = services._post_json(f"{api_base}/api/agents/{agent_id}/wake-claim", {
            "kind": "ephemeral", "lease_kind": "ephemeral", "lane": lane,
            "lease_ttl": min(cap, 3600), "event": "checkpoint_respawn",
            "claim_id": claim_id,
        }) or {}
        if (not selection.get("claimed") or not selection.get("model")
                or selection["model"] in RETIRED_MODEL_IDS or selection.get("claim_id") != claim_id):
            worker["respawns"] = services.HARD_CAP_RESPAWN_MAX
            # The claim may have committed even when its reply was lost. Release
            # only this launcher's admission; a competitor remains untouched.
            services._post_json(f"{api_base}/api/agents/{agent_id}/wake-ack", {
                "kind": "model_retired_checkpoint_failed", "claim_id": claim_id,
                "release_lease": True, "lane": lane,
            })
            return
        context = {**context, "model": selection["model"],
                   "model_runtime": selection.get("model_runtime") or "claude",
                   "reasoning_effort": selection.get("reasoning_effort")}
    services._revoke_or_defer(api_base, worker.get("run_token"))
    new_token = services._mint_embodiment_token(api_base, agent_id, "work", "headless")
    protocol_sink: dict = {}
    persona = services._build_persona(
        api_base, agent_id, force_fresh=True, protocol_sink=protocol_sink
    )
    from .job_guidance import startup_guidance
    persona = (persona or '') + startup_guidance(base_cwd, task_id)
    log_path = _next_log_path(base_cwd, context, services)
    launch_started_ts = services.time.time()
    _spawn_info: dict = {}
    sent, _command, new_process = services.spawn_headless(
        worktree or base_cwd,
        context.get("prompt", ""),
        context.get("flags"),
        False,
        alias=context.get("alias"),
        system_prompt=persona,
        model=context.get("model"),
        reasoning_effort=context.get("reasoning_effort"),
        runtime=context.get("model_runtime"),
        log_path=log_path,
        run_token=new_token,
        spawn_info=_spawn_info,
    )
    if not (sent and new_process is not None):
        _handle_spawn_failure(
            api_base,
            agent_id,
            worker,
            live_workers,
            context,
            diff,
            new_token,
            quiet,
            services,
        )
        return

    _run_payload = {
        "wake_kind": "ephemeral",
        "wake_event": "checkpoint_respawn",
        "task_id": task_id,
        "log_path": str(log_path) if log_path else None,
        "pid": new_process.pid,
        "runtime": context.get("model_runtime"),
        "worktree": worktree,
        "branch": branch,
        "base_cwd": base_cwd,
        "lane": worker.get("lane", "work"),
        "token_id": new_token,
    }
    if "task_id" in protocol_sink:
        # GH #343: the task whose instructions the prompt carries, so pausing it stops us.
        _run_payload["protocol_task_id"] = protocol_sink["task_id"]
    # Remote-runner §3.3c: a sandbox wake stamps its container name on the run row (and its
    # wake_kind) so a restarted daemon re-adopts the live container by label instead of
    # orphaning it, and metering can attribute container runtime to the run.
    if _spawn_info.get("sandbox_container_id"):
        _run_payload["sandbox_container_id"] = _spawn_info["sandbox_container_id"]
        _run_payload["wake_kind"] = "sandbox"
    run = services._post_json(f"{api_base}/api/agents/{agent_id}/runs", _run_payload)
    now = services.time.time()
    live_workers[agent_id] = {
        "proc": new_process,
        "hard_deadline": launch_started_ts + cap,
        "launch_started_ts": launch_started_ts,
        "last_size": 0,
        "last_progress_ts": now,
        "run_id": (run or {}).get("run_id"),
        "log_path": log_path,
        "worktree": worktree,
        "branch": branch,
        "base_cwd": base_cwd,
        "task_bound": bool(worker.get("task_bound", bool(worker.get("task_worktree")))),
        "task_worktree": task_worktree,
        "wake_ack_ts": worker.get("wake_ack_ts"),
        "wake_task_id": worker.get("wake_task_id"),
        "started_ts": worker.get("started_ts"),
        "agent_id": worker.get("agent_id") or agent_id,
        "lines_offset": 0,
        "lines_seq": 1,
        "lines_buf": b"",
        "handled_event_ids": (
            context.get("handled_event_ids") or worker.get("handled_event_ids") or []
        ),
        "cap": cap,
        "respawns": respawns,
        "respawn_ctx": context,
        "lane": worker.get("lane", "work"),
        # I4: the NEW wake's sandbox container rides the record so every
        # Popen-completion path can reap it (container + api-config) after stamping.
        "sandbox_container_id": _spawn_info.get("sandbox_container_id"),
        "run_token": new_token,
    }
    notifier_managed_limits.publish_limits(api_base, live_workers[agent_id], services)
    notifier_managed_jobs.adopt_replacement(worker, live_workers[agent_id])
    services._post_json(
        f"{api_base}/api/agents/{agent_id}/wake-ack",
        {
            "kind": "worker_checkpoint_respawn",
            "run_id": live_workers[agent_id].get("run_id"),
            "release_lease": False,
            "lane": worker.get("lane", "work"),
        },
    )
    if not quiet:
        print(
            f"[notifier] worker for {agent_id} (pid {process.pid}) crossed "
            "the soft hard-cap while still progressing — checkpointed "
            f"(C1 digest) + respawned (pid {new_process.pid}, respawn "
            f"{respawns}/{services.HARD_CAP_RESPAWN_MAX}) in the selected project checkout"
        )


def _task_paused(api_base, task_id, services) -> bool:
    """True when a person has paused the task (GH #343). Unknown counts as not paused,
    matching the ordinary wake path, which re-checks the pause server-side."""
    data = services._get_json(f"{api_base}/api/tasks/{task_id}/pause")
    return bool(data and data.get("paused"))


def _current_run(api_base, agent_id, worker, services):
    """Return the persisted run record for the worker being checkpointed."""
    run_id = worker.get("run_id")
    data = services._get_json(f"{api_base}/api/agents/{agent_id}/runs?limit=20")
    if data and data.get("runs"):
        for run in data["runs"]:
            if run.get("run_id") == run_id:
                return run
    return None


def _next_log_path(base_cwd, context, services):
    """Build the replacement worker's log path without touching the filesystem."""
    if not base_cwd:
        return None
    return (
        services.pathlib.Path(base_cwd)
        / ".claude"
        / ".orcha-wakes"
        / f"{context.get('alias', 'agent')}-{int(services.time.time())}.log"
    )


def _handle_spawn_failure(
    api_base,
    agent_id,
    worker,
    live_workers,
    context,
    diff,
    new_token,
    quiet,
    services,
) -> None:
    """Preserve durable task work when the replacement process cannot start."""
    services._revoke_or_defer(api_base, new_token)
    is_task_worktree = bool(worker.get("task_worktree"))
    if is_task_worktree:
        task_id = context.get("task_id")
        sha = services._checkpoint_task_worktree(
            worker.get("base_cwd"),
            worker.get("worktree"),
            worker.get("branch"),
            task_id,
            worker.get("run_id"),
        )
        if sha or (diff or "").strip():
            saved = services._saved_ref(worker, sha, diff)
            human = services._saved_human_line(
                worker.get("base_cwd"), worker.get("branch"), sha
            )
            services._record_task_saved_ref(api_base, worker, saved, human)
            services._synthesize_task_digest(
                api_base,
                agent_id,
                task_id,
                saved,
                worker.get("started_ts"),
                human,
            )
    else:
        services._teardown_worktree(
            worker.get("base_cwd"),
            worker.get("worktree"),
            worker.get("branch"),
        )
    services._post_json(
        f"{api_base}/api/agents/{agent_id}/wake-ack",
        {
            "kind": "worker_checkpoint_respawn_failed",
            **({"claim_id": worker["checkpoint_claim_id"]} if worker.get("checkpoint_claim_id")
               else {"run_id": worker.get("run_id")}),
            "release_lease": True,
            "lane": worker.get("lane", "work"),
        },
    )
    worker["run_token"] = new_token
    services._retire_headless(api_base, live_workers, agent_id)
    if not quiet:
        outcome = (
            "task worktree preserved" if is_task_worktree else "worktree torn down"
        )
        print(
            f"[notifier] checkpoint-respawn for {agent_id} FAILED to spawn "
            f"a fresh worker — {outcome} + lease released"
        )

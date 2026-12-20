"""Start isolated one-shot Codex or Gemini workers for pending conversation turns."""

from __future__ import annotations

from .launch_model import admitted_candidate

import pathlib
import sys
import time

from . import notifier_startup_preflight as _preflight
from .notifier_reply_style import (
    chat_reply_style,
    delivered_style,
    forget_delivered,
    turn_style_note,
)
from .notifier_routing_handoff import carry_previous_checkout
from .notifier_runtime import RUNTIME_GEMINI, _is_one_shot_cli_runtime


def _answered_through(turns) -> int:
    """Newest agent turn seq that answered the human (the cold-boot history cursor)."""
    return max(
        [turn.get("seq", 0) for turn in turns if turn.get("role") == "agent"],
        default=0,
    )


def _runtime_for(services, candidate) -> str:
    """The one-shot runtime serving this conversation (Codex unless the model is Gemini)."""
    runtime = services._normalize_runtime(candidate.get("model_runtime"))
    return runtime if _is_one_shot_cli_runtime(runtime) else services.RUNTIME_CODEX


def start_candidate(
    services,
    api_base,
    conv_id,
    candidate,
    live_residents,
    *,
    base_cwd,
    quiet,
    dry_run,
) -> None:
    """Claim, launch, and register one pending Codex or Gemini conversation turn."""
    if live_residents.get(conv_id) is not None:
        return
    runtime = _runtime_for(services, candidate)
    label = "Gemini" if runtime == RUNTIME_GEMINI else "Codex"
    turns = (
        services._get_json(
            f"{api_base}/api/agents/{candidate['agent_id']}"
            "/conversation?limit=200"
        )
        or {}
    ).get("turns", [])
    resolved_through = _answered_through(turns)
    pending = [
        turn
        for turn in turns
        if turn.get("role") == "human"
        and turn.get("seq", 0) > resolved_through
    ]
    if not pending:
        return
    if dry_run:
        if not quiet:
            print(
                f"[notifier] DRY-RUN would start {label} conversation worker "
                f"for {candidate.get('agent_alias')}"
            )
        return
    if not _preflight.preflight(
        services,
        api_base,
        conv_id,
        candidate,
        base_cwd=base_cwd,
        quiet=quiet,
        kind="codex_conversation_failed",
    ):
        return
    claim = services._post_json(
        f"{api_base}/api/agents/{candidate['agent_id']}/wake-claim",
        {
            "lease_ttl": services.WAKE_LEASE_TTL_SECS,
            "kind": "conversation",
            "event": "conversation_turn",
            "lease_kind": "ephemeral",
            "expected_model_runtime": runtime,
        },
    )
    if not (claim and claim.get("claimed")):
        if not quiet:
            print(
                f"[notifier] {label} conversation skip "
                f"{candidate.get('agent_alias')} — "
                f"{(claim or {}).get('reason', 'claim failed')}"
            )
        return

    candidate = admitted_candidate(candidate, claim)
    in_git = services._is_git_repo(base_cwd)
    worktree, branch = (
        services._provision_resident_worktree(base_cwd, conv_id)
        if in_git
        else (None, None)
    )
    if in_git and worktree is None:
        _preflight.report_failure(
            services,
            api_base,
            candidate,
            conv_id,
            kind="codex_conversation_failed",
            reason=_preflight.ISOLATION_FAILED.format(base_cwd=base_cwd),
            release_lease=True,
            quiet=quiet,
            blocker="isolation_failed",
        )
        return
    run_cwd = worktree or base_cwd or str(pathlib.Path.cwd())

    if not carry_previous_checkout(
        api_base,
        candidate["agent_id"],
        run_cwd,
        services,
        conversation_id=conv_id,
    ) and not quiet:
        # #288: never block a resident boot on a carry; the previous checkout is preserved as-is.
        print(
            f"[notifier] {label} conversation {candidate.get('agent_alias')} — starting without "
            "the uncommitted files of its previous checkout (preserved; use Bring-in to collect)",
            file=sys.stderr,
        )
    log_path = services._conversation_log_path(base_cwd, conv_id)
    reply_path = services._conversation_reply_path(log_path)
    session_id = candidate.get("session_id")
    use_resume = (
        bool(session_id)
        and not candidate.get("cold_required")
        and conv_id not in services._CODEX_RESUME_FAILED
    )
    if use_resume:
        prompt = services._codex_resume_prompt(
            candidate.get("agent_alias"), pending
        )
        # Reply style: a resumed session keeps its first prompt, so a changed style (or, when
        # the last one is unknown, the current style) rides on the resume prompt.
        style_note = turn_style_note(
            chat_reply_style(candidate),
            delivered=delivered_style(conv_id),
        )
        if style_note:
            prompt = f"{style_note}\n\n{prompt}"
        style_sent = style_note is not None
        persona = None
    else:
        prompt = services._conversation_worker_prompt(
            candidate.get("agent_alias"),
            pending,
            [
                turn
                for turn in turns
                if turn.get("seq", 0) <= resolved_through
            ],
            api_base=api_base,
        )
        persona = services._build_persona(
            api_base, candidate["agent_id"], lane="conversation"
        )
        style_sent = True
    token = services._mint_embodiment_token(
        api_base, candidate["agent_id"], "conversation", "headless"
    )
    _spawn_info: dict = {}
    sent, _, process = services.spawn_headless(
        run_cwd,
        prompt,
        None,
        False,
        alias=candidate.get("agent_alias"),
        system_prompt=persona,
        model=candidate.get("model"),
        reasoning_effort=candidate.get("reasoning_effort"),
        runtime=runtime,
        resume_session_id=session_id if use_resume else None,
        log_path=log_path,
        # Gemini has no last-message file; its reply is read from the stream log.
        last_message_path=reply_path if runtime == services.RUNTIME_CODEX else None,
        run_token=token,
        conversation=True,
        spawn_info=_spawn_info,
    )
    if not sent or process is None:
        services._safe_teardown_worktree(base_cwd, worktree, branch)
        services._revoke_or_defer(api_base, token)
        _preflight.report_failure(
            services,
            api_base,
            candidate,
            conv_id,
            kind="codex_conversation_failed",
            reason=f"The {label} worker process could not be launched.",
            release_lease=True,
            quiet=quiet,
        )
        return
    # This launch carries style rules (the cold persona, or the resume prompt's style note). The
    # worker may still die before Codex reads them (an aborted launch below, a crash, a stop), so
    # the session's style stays unknown until the turn's reply is posted (see
    # notifier_codex_conversation.finish); a retry meanwhile states the current style again.
    if style_sent:
        forget_delivered(conv_id)
    _run_payload = {
        "wake_kind": "ephemeral",
        "wake_event": "conversation_turn",
        "log_path": str(log_path) if log_path else None,
        "pid": process.pid,
        "runtime": runtime,
        "conversation_id": conv_id,
        "conversation_ack_ts": candidate.get(
            "conversation_ack_ts"
        ),
        "last_message_path": (
            str(reply_path) if reply_path and runtime == services.RUNTIME_CODEX else None
        ),
        "worktree": worktree,
        "branch": branch,
        "base_cwd": base_cwd,
        "lane": "conversation",
        "token_id": token,
    }
    # Remote-runner §3.3c: a sandbox wake stamps its container name (and wake_kind)
    # so re-adoption by label + container-runtime metering work off the run row.
    if _spawn_info.get("sandbox_container_id"):
        _run_payload["sandbox_container_id"] = _spawn_info["sandbox_container_id"]
        _run_payload["wake_kind"] = "sandbox"
    run = services._post_json(
        f"{api_base}/api/agents/{candidate['agent_id']}/runs",
        _run_payload,
    )
    run_id = (run or {}).get("run_id")
    if not run_id:
        services._kill_worker(process, graceful=True)
        services._safe_teardown_worktree(base_cwd, worktree, branch)
        services._revoke_or_defer(api_base, token)
        _fail(
            services,
            api_base,
            candidate,
            quiet,
            "worker_run creation failed",
        )
        return
    _preflight.record_success(conv_id)
    live_residents[conv_id] = {
        "runtime": runtime,
        "proc": process,
        "agent_id": candidate["agent_id"],
        "conversation_id": conv_id,
        "alias": candidate.get("agent_alias"),
        "log_path": log_path,
        "last_message_path": reply_path if runtime == services.RUNTIME_CODEX else None,
        "worktree": worktree,
        "branch": branch,
        "base_cwd": base_cwd,
        "serviced_seq": max(turn.get("seq", 0) for turn in pending),
        "current_run_id": run_id,
        "run_id": run_id,
        # I4: this turn's sandbox container — the turn-completion path reaps
        # it (container + api-config) after the run row is stamped.
        "sandbox_container_id": _spawn_info.get("sandbox_container_id"),
        "conversation_ack_ts": candidate.get("conversation_ack_ts"),
        "resume_session_id": session_id if use_resume else None,
        # The style this turn delivered, recorded once its reply is posted (finish()).
        **({"reply_style_sent": chat_reply_style(candidate)} if style_sent else {}),
        "run_token": token,
        "hard_deadline": time.time() + services.HARD_CAP_MIN_SECS,
        "last_size": 0,
        "last_progress_ts": time.time(),
        "lines_offset": 0,
        "lines_buf": b"",
        "lines_seq": 1,
        "last_activity_ts": time.time(),
    }
    if not quiet:
        print(
            f"[notifier] {label} conversation worker for "
            f"{candidate.get('agent_alias')} spawned (pid {process.pid})"
        )


def _fail(services, api_base, candidate, quiet, reason=None) -> None:
    services._post_json(
        f"{api_base}/api/agents/{candidate['agent_id']}/wake-ack",
        {
            "kind": "codex_conversation_failed",
            "event": "conversation_turn",
            "release_lease": True,
            "lane": "conversation",
        },
    )
    if reason and not quiet:
        print(
            "[notifier] conversation skip "
            f"{candidate.get('agent_alias')} — {reason}"
        )

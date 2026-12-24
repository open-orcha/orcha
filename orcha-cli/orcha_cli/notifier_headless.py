"""Build and launch one-shot Claude, Codex or Gemini notifier workers."""

from __future__ import annotations

import pathlib
import json
import sys
from typing import Optional

# Remote-runner spec §3.2–3.4: sandbox wake execution. Imported as a module so
# tests can monkeypatch `_sandbox.preflight` etc. (attribute lookup at call time).
from . import agy_bridge as _agy_bridge
from . import notifier_agy as _agy
from . import notifier_gemini as _gemini
from . import notifier_runtime as _runtime
from . import personal_session
from . import sandbox as _sandbox


_CODEX_HOOK_TRUST_BYPASS: dict = {}


def _qa_tool_flags(cwd, codex: bool) -> list:
    """The QA tool server for a project with QA on (orcha_cli/qa/launch.py); [] otherwise."""
    try:
        from .qa import launch as qa_launch

        sandboxed = _sandbox.SandboxConfig.load(cwd).enabled
        build = qa_launch.codex_flags if codex else qa_launch.claude_flags
        return build(cwd, sandboxed=sandboxed)
    except Exception:
        return []


def codex_supports_hook_trust_bypass(executable, services) -> bool:
    """Probe (once per executable) whether `codex exec` accepts the hook-trust bypass."""
    key = str(executable)
    if key not in _CODEX_HOOK_TRUST_BYPASS:
        supported = False
        try:
            result = services.subprocess.run(
                [executable, "exec", "--help"],
                capture_output=True,
                text=True,
                timeout=15,
            )
            supported = "--dangerously-bypass-hook-trust" in (
                (getattr(result, "stdout", "") or "") + (getattr(result, "stderr", "") or "")
            )
        except Exception:
            supported = False
        _CODEX_HOOK_TRUST_BYPASS[key] = supported
    return _CODEX_HOOK_TRUST_BYPASS[key]


def _gemini_path(services, runtime: str, cwd: str) -> tuple[Optional[str], Optional[str]]:
    """``(agy executable, None)`` when this Gemini run takes the Google One path, else
    ``(None, cause)`` with the ``notifier_agy.GEMINI_CLI_CAUSES`` key for why it uses Gemini CLI.

    The project's Gemini key switch ON with a key that opens -> Gemini CLI (``key``).
    Otherwise agy, on the person's own Google sign-in, when it is installed (``no_agy`` when
    not). A sandboxed run keeps Gemini CLI (``sandbox``): the runner image has no agy and no
    keychain sign-in. Not a Gemini run (or no folder) -> ``(None, None)``."""
    if runtime != services.RUNTIME_GEMINI or not cwd:
        return None, None
    if _sandbox.SandboxConfig.load(cwd).enabled:
        return None, "sandbox"
    inject_key = getattr(services, "_inject_agent_key", None)
    if inject_key is not None and inject_key({}, runtime, cwd):
        return None, "key"
    agy_executable = _runtime._resolve_agy_executable()
    return (agy_executable, None) if agy_executable else (None, "no_agy")


def spawn_headless(
    cwd: str,
    prompt: str,
    flags: Optional[str],
    dry_run: bool,
    *,
    alias: Optional[str] = None,
    system_prompt: Optional[str] = None,
    model: Optional[str] = None,
    reasoning_effort: Optional[str] = None,
    runtime: Optional[str] = None,
    resume_session_id: Optional[str] = None,
    log_path: Optional[pathlib.Path] = None,
    last_message_path: Optional[pathlib.Path] = None,
    run_token: Optional[str] = None,
    conversation: bool = False,
    spawn_info: Optional[dict] = None,
    sandbox_sidecar: bool = False,
    workflow_launch: Optional[dict] = None,
    services,
) -> tuple[bool, str, object]:
    """Launch a one-shot worker while resolving patchable services through the facade.

    `spawn_info` is an out-param dict: sandbox mode stamps the container name into
    it as 'sandbox_container_id' so the caller can persist it on the run row.
    `sandbox_sidecar` (Task-5 REQUIREMENT): mark this wake's sandbox container with
    the `orcha.sidecar=1` label — the drain sidecar records NO worker_runs row by
    design (locked no-lease invariant), so without the label the reaper's
    orphan pass would see a live managed container with no open run row and stop
    it mid-drain. Host-mode spawns ignore it (no container to label).
    """
    runtime = services._normalize_runtime(runtime)
    extra = services._runtime_extra_flags(runtime, flags)
    executable = (
        services._resolve_runtime_executable(runtime)
        or services._runtime_executable(runtime)
    )
    agy_executable, gemini_cli_cause = _gemini_path(services, runtime, cwd)
    # A Gemini model the chosen path cannot run never starts as another model: the run is the
    # bridge writing why as its failed result (agy lacks Flash-Lite; only agy has the
    # Orchestrators), so the agent's reply tells the person what to change.
    refusal = None
    if agy_executable:
        refusal = _agy.refusal(model)
    elif gemini_cli_cause:
        refusal = _agy.gemini_cli_refusal(model, gemini_cli_cause)
    if refusal:
        argv = _agy.refusal_argv(refusal)
    elif agy_executable:
        # Google One path: agy, its stream rewritten into Gemini CLI's shape by the bridge
        # (a stdlib-only file run isolated, so the run folder cannot shadow an import).
        argv = [
            sys.executable, "-I", str(pathlib.Path(_agy_bridge.__file__).resolve()), "--",
            *_agy.build_argv(
                agy_executable,
                prompt,
                system_prompt=system_prompt,
                model=model,
                reasoning_effort=reasoning_effort,
                resume_conversation_id=_agy.resume_conversation_id(resume_session_id),
                extra=extra,
            ),
        ]
    elif runtime == services.RUNTIME_GEMINI:
        argv = _gemini.build_argv(
            executable,
            prompt,
            system_prompt=system_prompt,
            model=model,
            resume_session_id=resume_session_id,
            extra=extra,
        )
    elif runtime == services.RUNTIME_CODEX:
        argv = [executable, "exec"]
        if resume_session_id:
            argv += ["resume", resume_session_id]
        argv += [
            "--json",
            "--dangerously-bypass-approvals-and-sandbox",
            "--skip-git-repo-check",
        ]
        if not workflow_launch and codex_supports_hook_trust_bypass(executable, services):
            # Project hooks (<repo>/.codex/hooks.json — the per-file edit lock) need
            # persisted trust or this flag; a headless worker cannot answer the prompt.
            argv.append("--dangerously-bypass-hook-trust")
        if model:
            argv += ["--model", model]
        if reasoning_effort:
            effort = services._CODEX_EFFORT.get(reasoning_effort, reasoning_effort)
            argv += ["-c", f"model_reasoning_effort={effort}"]
        if last_message_path:
            argv += ["--output-last-message", str(last_message_path)]
        argv.extend(extra)
        argv.extend(_qa_tool_flags(cwd, codex=True))
        argv.append(
            prompt
            if resume_session_id
            else services._codex_prompt(prompt, system_prompt)
        )
    else:
        argv = [
            executable,
            "-p",
            prompt,
            "--output-format",
            "stream-json",
            "--include-partial-messages",
            "--verbose",
        ]
        if model:
            argv += ["--model", model]
        if reasoning_effort:
            argv += ["--effort", reasoning_effort]
        if system_prompt:
            argv += ["--append-system-prompt", system_prompt]
        if not any(
            flag.startswith("--permission-mode")
            or flag == "--dangerously-skip-permissions"
            for flag in extra
        ):
            argv.append("--dangerously-skip-permissions")
        argv.extend(extra)
        argv.extend(_qa_tool_flags(cwd, codex=False))

    persona_note = (
        " --append-system-prompt <persona+digest>"
        if system_prompt and runtime == services.RUNTIME_CLAUDE
        else ""
    )
    if system_prompt and runtime == services.RUNTIME_CODEX:
        persona_note = " <prompt includes persona+digest>"
    model_note = f" --model {model}" if model else ""
    if reasoning_effort:
        if runtime == services.RUNTIME_CLAUDE:
            model_note += f" --effort {reasoning_effort}"
        else:
            effort = services._CODEX_EFFORT.get(reasoning_effort, reasoning_effort)
            model_note += f" -c model_reasoning_effort={effort}"
    perm_note = ""
    if runtime == services.RUNTIME_CODEX:
        perm_note = " --dangerously-bypass-approvals-and-sandbox"
    elif not any(
        flag.startswith("--permission-mode")
        or flag == "--dangerously-skip-permissions"
        for flag in extra
    ):
        perm_note = " --dangerously-skip-permissions"
    log_note = f" >{log_path}" if log_path else ""
    last_note = (
        f" --output-last-message {last_message_path}" if last_message_path else ""
    )
    if refusal:
        repr_ = (
            f"(cd {cwd} && ORCHA_ALIAS={alias or '?'} agy_bridge --refuse <{model} is not "
            f"offered on this Gemini path>{log_note})"
        )
    elif agy_executable:
        repr_ = _agy.describe(
            cwd,
            alias=alias,
            model=model,
            reasoning_effort=reasoning_effort,
            system_prompt=system_prompt,
            resume_conversation_id=_agy.resume_conversation_id(resume_session_id),
            extra=extra,
            log_path=log_path,
        )
    elif runtime == services.RUNTIME_GEMINI:
        repr_ = _gemini.describe(
            cwd,
            alias=alias,
            model=model,
            system_prompt=system_prompt,
            resume_session_id=resume_session_id,
            extra=extra,
            log_path=log_path,
        )
    elif runtime == services.RUNTIME_CODEX:
        resume_note = f" resume {resume_session_id}" if resume_session_id else ""
        codex_persona_note = "" if resume_session_id else persona_note
        repr_ = (
            f"(cd {cwd} && ORCHA_ALIAS={alias or '?'} ORCHA_HEADLESS_WORKER=1 "
            f"codex exec{resume_note} --json{perm_note} --skip-git-repo-check"
            f"{model_note}{last_note}{codex_persona_note}"
            f"{(' ' + ' '.join(extra)) if extra else ''}{log_note})"
        )
    else:
        repr_ = (
            f"(cd {cwd} && ORCHA_ALIAS={alias or '?'} ORCHA_HEADLESS_WORKER=1 "
            "claude -p <prompt> --output-format stream-json "
            f"--include-partial-messages --verbose{model_note}{persona_note}{perm_note}"
            f"{(' ' + flags) if flags else ''}{log_note})"
        )
    # Remote-runner spec §3.2–3.4: sandbox mode wraps the fully-built argv in
    # `docker run`. The Popen contract below is untouched — the foreground docker
    # client lives as long as the container and exits with its exit code, and the
    # `-e KEY` passthrough flags pick their values from the env built below.
    sandbox_cfg = _sandbox.SandboxConfig.load(cwd)
    if workflow_launch and sandbox_cfg.enabled:
        return False, "(workflow remote launch is not integrated)", None
    # A refusal starts no CLI (the bridge only writes the reason), so it runs on the host.
    if sandbox_cfg.enabled and not refusal:
        reason = _sandbox.preflight(sandbox_cfg, cwd)
        if reason is not None:
            # Spec §3.2 hard rule: fail loudly; NEVER fall back to a host process.
            return False, f"(sandbox unavailable: {reason})", None
        # Issue #75 (OOM incident F1): the LAST-MOMENT box-wide budget check. Counting
        # ground-truth live managed containers HERE — after preflight, right before we
        # commit a container name and Popen — is what stops racing daemons from
        # double-booking the box between ticks (six-in-11s → global OOM). A deferral is
        # NOT a failure: stamp spawn_info['deferred'] so the caller keeps the candidate
        # eligible for a later tick (no worktree teardown, no "could not wake" noise)
        # and logs the cap ONCE per tick per deferral. NOT applied in dry-run (no real
        # container is created, so nothing is spent against the budget).
        if not dry_run:
            defer_reason = _sandbox.cap_defers_spawn(sandbox_cfg)
            if defer_reason is not None:
                if spawn_info is not None:
                    spawn_info["deferred"] = True
                return False, f"(deferred: {defer_reason})", None
        sbx_name = _sandbox.new_container_name()
        if spawn_info is not None:
            spawn_info["sandbox_container_id"] = sbx_name
        # Path-identical mounting: mount the workspace ROOT (a worktree cwd's
        # main checkout — its `.git` pointer file and the root's
        # .orcha/github-token must resolve in-container) and run in `cwd`.
        ws_root = str(_sandbox.workspace_root_for(cwd))
        # Dry-run must not touch the project dir — compute the mount path only.
        # A real spawn writes the sandbox-scoped api config, guarded: an
        # unwritable dir or garbled orcha.json fails the wake loudly (§3.2),
        # never escapes spawn_headless as an exception.
        if dry_run:
            api_cfg = str(
                pathlib.Path(cwd) / ".orcha" / "sandbox" / f"{sbx_name}.json"
            )
        else:
            try:
                api_cfg = _sandbox.write_api_config(cwd, sbx_name)
            except (OSError, ValueError) as e:
                return False, f"(sandbox unavailable: cannot write api config: {e})", None
            # Session-persistence: the agent-home dir backing the container's
            # ~/.claude must exist BEFORE docker run (docker would create a
            # missing source root-owned → the uid-1000 runner can't write it
            # and resumes quietly break again). Failure fails the wake loudly
            # (§3.2) — never a silent skip of the mount.
            try:
                _sandbox.ensure_agent_home(ws_root)
            except OSError as e:
                return False, f"(sandbox unavailable: cannot create agent home: {e})", None
        # Inside the runner image the binaries are bare `claude`/`codex` on
        # PATH — a host-resolved absolute executable path (which-hit or
        # ORCHA_*_EXEC override) is meaningless in the container.
        argv = [services._runtime_executable(runtime), *argv[1:]]
        # C1 (Task-5 review): stamp the PROJECT identity (current_container_id from
        # this project's .claude/orcha.json — the same file write_api_config reads)
        # so the reaper's orphan pass is cid-scoped: on a host running several
        # orcha stacks, one daemon must never stop another project's containers.
        # No cid resolvable → no label; a cid-filtered orphan pass then simply
        # never sees this container (fails SAFE — it is never stopped as an orphan).
        sbx_labels = []
        run_cid = services._container_id_for(pathlib.Path(cwd))
        if run_cid:
            sbx_labels.append(f"{_sandbox.LABEL_CID_KEY}={run_cid}")
        if sandbox_sidecar:
            # Task-5 REQUIREMENT: the drain sidecar's container is label-exempt
            # from the reaper's orphan pass (it owns no run row by design).
            sbx_labels.append(_sandbox.LABEL_SIDECAR)
        # Resolved at the ROOT (worktrees never carry the generated compose file or the
        # runtime key). GH #258 X2: compose network, host network (native Linux) or host gateway.
        network, add_hosts = _sandbox.network_for(ws_root, sandbox_cfg)
        argv = _sandbox.build_docker_argv(
            argv, cfg=sandbox_cfg, name=sbx_name, workspace=ws_root, workdir=cwd,
            network=network,
            add_hosts=add_hosts,
            api_config_mount=api_cfg,
            extra_labels=tuple(sbx_labels),
        )
        # Repr hygiene: like the host-mode reprs, NEVER include the prompt or
        # persona payload (this string lands in woke records / dry-run output).
        # argv[:12] is the docker head (name/labels/caps) — no argv tail.
        repr_ = (f"(sandbox {sbx_name}: {' '.join(argv[:12])} … "
                 f"{sandbox_cfg.image} {services._runtime_executable(runtime)} <prompt>)")
    if dry_run:
        return False, repr_, None
    # In sandbox mode docker IS the executable (preflight already validated it);
    # a cloud VM has no host claude/codex install, so only host mode requires one.
    if (
        (
            not sandbox_cfg.enabled
            and not agy_executable
            and not refusal
            and not services._resolve_runtime_executable(runtime)
        )
        or not cwd
        or not pathlib.Path(cwd).is_dir()
    ):
        return False, repr_, None

    if refusal:
        pass  # nothing runs, so no hooks or settings are written
    elif agy_executable:
        # agy reads hooks only from the run folder's .agents/hooks.json: Orcha's file-lock
        # set is added unless a workflow launch (and removed then), like the Gemini CLI path.
        if not _agy.ensure_workspace_hooks(cwd, hooks=not workflow_launch):
            print(
                f"[notifier] {_agy.workspace_hooks_path(cwd)} is not plain JSON (or could not "
                "be written): this Gemini (agy) run has no Orcha file-lock hooks",
                file=sys.stderr,
            )
        # A folder reused after a Gemini CLI (key) run may still hold that path's Orcha
        # entries (QA tool server, token allow-list, hooks): remove them, nothing wanted.
        _gemini.ensure_workspace_settings(cwd, hooks=False, mcp_servers=None)
    elif runtime == services.RUNTIME_GEMINI:
        # ...and the other way round: an earlier agy run's Orcha hook set goes.
        _agy.ensure_workspace_hooks(cwd, hooks=False)
        # Gemini reads hooks and tool servers only from settings files: bring Orcha's entries
        # in the run folder's .gemini/settings.json to what this run wants (file-lock hooks
        # unless a workflow launch, the QA tool server when QA is on and not sandboxed), the
        # way Codex keeps .codex/hooks.json. Only after the dry-run and folder checks, so a
        # dry run or a missing folder never writes anything.
        if not _gemini.ensure_workspace_settings(
            cwd,
            hooks=not workflow_launch,
            mcp_servers=_gemini.qa_mcp_servers(cwd, sandboxed=sandbox_cfg.enabled),
        ):
            print(
                f"[notifier] {_gemini.workspace_settings_path(cwd)} is not plain JSON "
                "(or could not be written): this Gemini run has no Orcha file-lock hooks "
                "or QA tools",
                file=sys.stderr,
            )
    env = personal_session.strip(dict(services.os.environ))
    env.pop("ORCHA_WORKFLOW_RUNNER_CREDENTIALS", None)
    env.pop("ORCHA_WORKFLOW_RUNNER_TOKEN", None)
    if alias:
        env["ORCHA_ALIAS"] = alias
    if run_token:
        env["ORCHA_RUN_TOKEN"] = run_token
    if conversation:
        env["ORCHA_CONVERSATION_WORKER"] = "1"
    else:
        env.pop("ORCHA_CONVERSATION_WORKER", None)
    env["ORCHA_AGENT_RUNTIME"] = runtime
    env["ORCHA_HEADLESS_WORKER"] = "1"
    # GH #421: a random owner value every descendant inherits; it proves which leftover
    # background processes belong to this worker (notifier_background_survivors).
    from . import notifier_background_survivors as _bg
    owner_value = _bg.new_owner_value()
    env[_bg.OWNER_ENV] = owner_value
    # Agent runs on an API key (migration 071): when this project opted its provider key in, the
    # key goes into THIS child env only (opened in memory; sandbox mode forwards it with `-e`).
    # Off → env untouched (subscription). Never in argv, the repr, or any log line.
    inject_key = getattr(services, "_inject_agent_key", None)
    key_injected = (
        bool(inject_key(env, runtime, cwd))
        if inject_key is not None and not agy_executable and not refusal else False
    )
    if agy_executable:
        _agy.prepare_env(env, agy_executable)
    elif runtime == services.RUNTIME_GEMINI:
        _gemini.prepare_env(
            env, None if sandbox_cfg.enabled else executable, key_injected=key_injected
        )
    out = services.subprocess.DEVNULL
    if log_path is not None:
        try:
            log_path.parent.mkdir(parents=True, exist_ok=True)
            out = open(log_path, "ab")
        except OSError:
            out = services.subprocess.DEVNULL
    proc = None
    try:
        configuration = {**workflow_launch, "command": argv} if workflow_launch else None
        if workflow_launch:
            # Use an absolute trusted module path: the task checkout must not be
            # able to substitute an importable bootstrap before activation.
            from . import workflow_bootstrap
            argv = [sys.executable, str(pathlib.Path(workflow_bootstrap.__file__).resolve())]
        proc = services.subprocess.Popen(
            argv,
            cwd=cwd,
            env=env,
            stdout=out,
            stderr=(
                services.subprocess.STDOUT
                if out is not services.subprocess.DEVNULL
                else services.subprocess.DEVNULL
            ),
            stdin=services.subprocess.PIPE if workflow_launch else services.subprocess.DEVNULL,
            start_new_session=True,
        )
        try:
            proc._orcha_bg_owner = owner_value
            from . import notifier_background_survivors as _bg
            _row = _bg.process(proc.pid)  # exact identity of the worker we started
            proc._orcha_bg_root_start = _row.start if _row is not None else None
        except Exception:
            pass
        if workflow_launch:
            proc.stdin.write(json.dumps(configuration).encode())
            proc.stdin.close()
        return True, repr_, proc
    except (OSError, services.subprocess.SubprocessError):
        if workflow_launch and proc is not None:
            # Retain the process handle even if delivery/acknowledgment is unknown.
            return True, repr_, proc
        return False, repr_, None
    finally:
        if out is not services.subprocess.DEVNULL:
            try:
                out.close()
            except OSError:
                pass

"""Gemini agents on Google One: the Antigravity CLI (agy) path.

Pins the path choice (key switch ON -> Gemini CLI, else agy), the agy argv (model+effort
slug, no prompts, time cap, resume), the env (no API key reaches agy), and the stream
bridge that rewrites agy's events into Gemini CLI's shape for every Orcha log reader.
The agy event samples are trimmed from real agy 1.6.1 runs (2026-12-20).
"""

from __future__ import annotations

import json
import sys

import pytest

from orcha_cli import agy_bridge
from orcha_cli import notifier_agy as agy
from orcha_cli import notifier_gemini_events as events
from orcha_cli import notifier_process
from orcha_cli import notifier_runtime

CONV = "dfb3956f-fe96-4f34-8f60-fae771978b48"
AGY_RUN = [
    {"event": "init", "conversation_id": CONV,
     "init": {"model": "gemini-helium-low", "cwd": "/w", "tools": ["run_command"], "permission_mode": "always-proceed"}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 0, "state": "DONE", "step_type": "user_input"}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 2, "state": "ACTIVE", "step_type": "tool",
     "tool_name": "run_command", "tool_info": {"name": "run_command", "parameters": {"CommandLine": "pytest -q"}}}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 2, "state": "DONE", "step_type": "tool",
     "tool_name": "run_command", "tool_info": {"name": "run_command", "parameters": {"CommandLine": "pytest -q"},
                                               "output": "Command exited with code 1.\n\n1 failed"}}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 3, "state": "ACTIVE", "step_type": "agent_response", "text_delta": "DO"}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 3, "state": "DONE", "step_type": "agent_response", "text_delta": "NE\n"}},
    {"event": "result", "result": {"conversation_id": CONV, "status": "SUCCESS", "response": "DONE\n", "num_turns": 1,
     "usage": {"input_tokens": 18947, "output_tokens": 96, "thinking_tokens": 47, "cache_read_tokens": 14404, "total_tokens": 19043}}},
]


def _bridged(tmp_path, rows, *, plain=()):
    raw = [*plain, *(json.dumps(r) for r in rows)]
    path = tmp_path / "run.log"
    path.write_bytes(b"".join(agy_bridge.translate_lines(line.encode() + b"\n" for line in raw)))
    return path


# ---- path choice + argv ----------------------------------------------------------------


# `agy models` on agy 1.6.1 (2026-12-21), Gemini part: every id Orcha may start agy with.
AGY_LISTED_IDS = {
    *(f"gemini-4-neon-{e}" for e in ("low", "medium", "high", "xhigh")),
    *(f"gemini-4-carbon-{e}" for e in ("low", "medium", "high")),
    *(f"gemini-helium-{e}" for e in ("low", "medium", "high", "xhigh")),
    "gemini-pro-orchestrator-neon", "gemini-pro-orchestrator",
}


@pytest.mark.parametrize("model,effort,slug", [
    ("gemini-4-neon", "xhigh", "gemini-4-neon-xhigh"),
    ("gemini-4-neon", "low", "gemini-4-neon-low"),
    ("gemini-4-carbon", "medium", "gemini-4-carbon-medium"),
    ("gemini-helium", "xhigh", "gemini-helium-xhigh"),
    ("gemini-helium", None, "gemini-helium-high"),            # no saved effort -> high
    # an effort the model lacks (only an older server sends one) -> medium, as the portal
    # resolves it (model_policy.resolve_reasoning_effort)
    ("gemini-4-carbon", "xhigh", "gemini-4-carbon-medium"),   # agy has no carbon-xhigh
    ("gemini-helium", "max", "gemini-helium-medium"),         # not an agy level
    ("gemini-pro-orchestrator-neon", "high", "gemini-pro-orchestrator-neon"),  # no levels
    ("gemini-pro-orchestrator", None, "gemini-pro-orchestrator"),
    (None, None, "gemini-helium-high"),                       # no saved model -> runtime default
])
def test_model_slug_is_the_exact_agy_id(model, effort, slug):
    assert agy.model_slug(model, effort) == slug
    assert slug in AGY_LISTED_IDS


def test_every_agy_model_and_level_is_an_id_agy_lists():
    built = {agy.model_slug(m, e) for m, levels in agy.AGY_MODEL_EFFORTS.items() for e in (levels or (None,))}
    assert built == AGY_LISTED_IDS
    assert "gemini-4-hydrogen" not in agy.AGY_MODEL_EFFORTS   # Helium succeeds it
    assert not any(m.startswith("claude") for m in agy.AGY_MODEL_EFFORTS)


def test_a_model_agy_does_not_offer_is_refused_never_run_as_helium():
    with pytest.raises(ValueError):
        agy.model_slug("gemini-3.5-flash-lite", "high")
    message = agy.refusal("gemini-3.5-flash-lite")
    assert "Gemini 3.5 Flash-Lite" in message and "Gemini key" in message
    assert "Helium" not in message
    assert agy.refusal("gemini-some-future-model").startswith("gemini-some-future-model ")
    for model in (None, *agy.AGY_MODELS):
        assert agy.refusal(model) is None


def test_unlisted_effort_runs_at_the_effort_the_portal_resolves():
    from portal_backend import model_policy

    assert agy.AGY_UNLISTED_EFFORT == model_policy.DEFAULT_REASONING_EFFORT
    for model, levels in agy.AGY_MODEL_EFFORTS.items():
        for effort in ("xhigh", "max", "ultra"):
            if levels and effort not in levels:
                portal = model_policy.resolve_reasoning_effort(effort, model)
                assert agy.model_slug(model, effort) == f"{model}-{portal}"


@pytest.mark.parametrize("cause,names,not_names", [
    ("key", "Gemini key is on", ("sandbox", "not installed", "terminal")),
    ("sandbox", "orcha sandbox off", ("Gemini key", "not installed", "terminal")),
    ("no_agy", "not installed", ("Gemini key", "sandbox", "terminal")),
    ("terminal", "agent terminal", ("Gemini key", "sandbox", "not installed")),
])
def test_an_agy_only_model_is_refused_on_the_gemini_cli_path(cause, names, not_names):
    neon = agy.gemini_cli_refusal("gemini-pro-orchestrator-neon", cause)
    assert neon.startswith("Orchestrator (Neon) ")
    assert "Orchestrator (Carbon)" in agy.gemini_cli_refusal("gemini-pro-orchestrator", cause)
    # names only the cause that applies
    assert names in neon and not any(n in neon for n in not_names)
    for model in (None, "gemini-4-neon", "gemini-4-carbon", "gemini-helium", "gemini-3.5-flash-lite"):
        assert agy.gemini_cli_refusal(model, cause) is None


def _live(monkeypatch, tmp_path, *, model, cold=True):
    """Start the agent terminal (`orcha use` with ORCHA_LIVE, as the portal's bridge does)."""
    import argparse

    from orcha_cli import __main__ as cli

    monkeypatch.setenv("ORCHA_LIVE", "1")
    monkeypatch.setenv("ORCHA_LIVE_COLD", "1" if cold else "0")
    monkeypatch.setenv("ORCHA_LIVE_RESUME_SID", "sess-abc")
    monkeypatch.setenv("ORCHA_LIVE_MODEL", model)
    monkeypatch.setenv("ORCHA_LIVE_RUNTIME", "gemini")
    monkeypatch.chdir(tmp_path)
    tabs = tmp_path / ".claude" / "orcha-tabs"
    tabs.mkdir(parents=True)
    (tmp_path / ".claude" / "orcha.json").write_text(json.dumps({"api_base_url": "http://test:8000"}))
    (tabs / "Gem.json").write_text(json.dumps({"alias": "Gem", "agent_id": "a1", "container_id": "c"}))
    monkeypatch.setattr(cli.shutil, "which", lambda x: f"/usr/bin/{x}")
    monkeypatch.setattr(cli, "_live_boot_prefix", lambda api, aid: "BOOT")
    execs = []
    monkeypatch.setattr(cli.os, "execvpe", lambda f, a, e: execs.append(a))
    cli.cmd_use(argparse.Namespace(alias="Gem"))
    return execs


@pytest.mark.parametrize("cold", [True, False])
def test_the_agent_terminal_refuses_an_orchestrator_and_starts_nothing(monkeypatch, tmp_path, cold):
    with pytest.raises(SystemExit) as stop:
        _live(monkeypatch, tmp_path, model="gemini-pro-orchestrator-neon", cold=cold)
    assert str(stop.value) == "error: " + agy.gemini_cli_refusal("gemini-pro-orchestrator-neon", "terminal")


def test_the_agent_terminal_still_opens_gemini_cli_for_other_gemini_models(monkeypatch, tmp_path):
    execs = _live(monkeypatch, tmp_path, model="gemini-4-neon")
    assert execs == [["gemini", "--model", "gemini-4-neon", "--prompt-interactive", "BOOT"]]


def test_argv_has_no_prompts_a_time_cap_and_persona_in_the_prompt():
    argv = agy.build_argv("/u/.local/bin/agy", "wake!", system_prompt="You are Gem.", model="gemini-helium",
                          reasoning_effort="medium", resume_conversation_id=None, extra=[])
    assert argv[:2] == ["/u/.local/bin/agy", "-p"]
    assert argv[2].startswith("You are Gem.") and "## Orcha Wake Instruction\nwake!" in argv[2]
    assert "--dangerously-skip-permissions" in argv
    assert argv[argv.index("--output-format") + 1] == "stream-json"
    assert argv[argv.index("--model") + 1] == "gemini-helium-medium"
    # a minute under the 20-minute worker cap, so agy's own timeout result reaches the log
    assert argv[argv.index("--print-timeout") + 1] == "1140s"
    # never attach to a person's shared agy server (its tools would run without this run's env)
    assert "--no-server" in argv
    assert "--conversation" not in argv


def test_resume_takes_only_agy_session_ids():
    assert agy.resume_conversation_id(f"agy:{CONV}") == CONV
    assert agy.resume_conversation_id("3f1c2a9e-0000-4000-8000-000000000001") is None  # Gemini CLI id
    argv = agy.build_argv("agy", "wake!", system_prompt="You are Gem.", model="gemini-helium",
                          reasoning_effort=None, resume_conversation_id=CONV, extra=[])
    assert argv[2] == "wake!" and argv[argv.index("--conversation") + 1] == CONV
    from orcha_cli import notifier_gemini as gemini
    g = gemini.build_argv("gemini", "wake!", system_prompt="You are Gem.", model="gemini-helium",
                          resume_session_id=f"agy:{CONV}", extra=[])
    assert "--resume" not in g and g[2].startswith("You are Gem.")  # agy id: fresh Gemini CLI run


def test_describe_never_prints_the_prompt():
    text = agy.describe("/w", alias="Gem", model="gemini-helium", reasoning_effort="low",
                        system_prompt="SECRET PERSONA", resume_conversation_id=None, extra=[], log_path=None)
    assert "SECRET PERSONA" not in text and "agy -p <prompt>" in text and "gemini-helium-low" in text


def test_prepare_env_keeps_api_keys_away_from_agy():
    env = {"PATH": "/bin", "GEMINI_API_KEY": "k", "GOOGLE_API_KEY": "g"}
    agy.prepare_env(env, "/Users/k/.local/bin/agy")
    assert "GEMINI_API_KEY" not in env and "GOOGLE_API_KEY" not in env
    assert env["PATH"].split(":")[0] == "/Users/k/.local/bin"


def test_agy_lookup_honours_override_then_local_bin(tmp_path, monkeypatch):
    monkeypatch.undo()  # drop the conftest "no host agy" stub for this test
    exe = tmp_path / "agy"
    exe.write_text("#!/bin/sh\n")
    exe.chmod(0o755)
    monkeypatch.setenv("ORCHA_AGY_EXEC", str(exe))
    assert notifier_runtime._resolve_agy_executable() == str(exe)
    monkeypatch.delenv("ORCHA_AGY_EXEC")
    monkeypatch.setattr(notifier_runtime.shutil, "which", lambda name: None)
    monkeypatch.setattr(notifier_runtime, "_AGY_EXEC_FALLBACKS", (str(exe),))
    assert notifier_runtime._resolve_agy_executable() == str(exe)


def _spawn(monkeypatch, tmp_path, *, key_on, agy_path="/Users/k/.local/bin/agy",
           model="gemini-helium", effort="xhigh"):
    from orcha_cli import notifier

    captured = {}

    class FakePopen:
        def __init__(self, argv, cwd=None, env=None, **kw):
            captured.update(argv=argv, env=env)
            self.pid = 9

    monkeypatch.setattr(notifier.shutil, "which", lambda x: f"/usr/bin/{x}")
    monkeypatch.setattr(notifier.subprocess, "Popen", FakePopen)
    monkeypatch.setattr(notifier_runtime, "_resolve_agy_executable", lambda: agy_path)

    def inject(env, runtime, cwd, **kw):
        if key_on:
            env["GEMINI_API_KEY"] = "sealed-key"
        return key_on

    monkeypatch.setattr(notifier, "_inject_agent_key", inject)
    sent, repr_, _ = notifier.spawn_headless(
        str(tmp_path), "wake!", "", dry_run=False, alias="Gem", system_prompt="You are Gem.",
        model=model, reasoning_effort=effort, runtime="gemini", run_token="tok",
    )
    return sent, repr_, captured


def test_key_switch_off_runs_agy_through_the_bridge(monkeypatch, tmp_path):
    sent, repr_, cap = _spawn(monkeypatch, tmp_path, key_on=False)
    assert sent is True
    argv = cap["argv"]
    assert argv[0] == sys.executable and argv[1] == "-I" and argv[2].endswith("agy_bridge.py")
    assert argv[3] == "--" and argv[4] == "/Users/k/.local/bin/agy"
    assert argv[argv.index("--model") + 1] == "gemini-helium-xhigh"
    env = cap["env"]
    assert "GEMINI_API_KEY" not in env and env["ORCHA_RUN_TOKEN"] == "tok"
    assert env["ORCHA_AGENT_RUNTIME"] == "gemini"
    assert "tok" not in " ".join(argv) and "agy -p <prompt>" in repr_
    assert not (tmp_path / ".gemini").exists()  # Gemini CLI settings are not written for agy
    # agy reads Orcha's file-lock hooks from the run folder's .agents/hooks.json
    hooks = json.loads((tmp_path / ".agents" / "hooks.json").read_text())
    pre = hooks[agy.AGY_HOOK_SET]["PreToolUse"][0]
    assert pre["matcher"] == agy.AGY_EDIT_TOOLS_MATCHER
    assert pre["hooks"] == [{"type": "command", "command": "orcha file-guard", "timeout": 660}]
    assert set(hooks[agy.AGY_HOOK_SET]) == {"PreToolUse", "PostToolUse", "Stop"}


def test_agy_hook_handlers_have_the_shape_agy_accepts(tmp_path):
    """agy 1.6.1 drops the whole set when Stop nests a matcher level ("Stop[0]: command hook
    must specify 'command'", real cli log 2026-12-20): Stop is a flat handler list, the tool
    events keep matcher + hooks."""
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True)
    orcha_set = json.loads(agy.workspace_hooks_path(str(tmp_path)).read_text())[agy.AGY_HOOK_SET]
    assert orcha_set["Stop"] == [{"type": "command", "command": "orcha file-guard", "timeout": 10}]
    for event in ("PreToolUse", "PostToolUse"):
        for group in orcha_set[event]:
            assert group["matcher"] == agy.AGY_EDIT_TOOLS_MATCHER
            assert all(h["type"] == "command" and h["command"] for h in group["hooks"])


def test_agy_hooks_file_with_the_old_nested_stop_is_rewritten(tmp_path):
    path = agy.workspace_hooks_path(str(tmp_path))
    path.parent.mkdir()
    old = json.loads(json.dumps(agy._AGY_HOOKS))
    old["Stop"] = [{"hooks": [{"type": "command", "command": "orcha file-guard", "timeout": 10}]}]
    path.write_text(json.dumps({agy.AGY_HOOK_SET: old}))
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True)
    assert json.loads(path.read_text())[agy.AGY_HOOK_SET]["Stop"][0]["command"] == "orcha file-guard"


def test_agy_hooks_file_keeps_a_persons_own_sets_and_reconciles_orchas(tmp_path):
    path = agy.workspace_hooks_path(str(tmp_path))
    path.parent.mkdir()
    own = {"lint": {"PostToolUse": [{"matcher": "write_file", "hooks": [{"type": "command", "command": "lint"}]}]}}
    path.write_text(json.dumps(own))
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True)
    data = json.loads(path.read_text())
    assert data["lint"] == own["lint"] and agy.AGY_HOOK_SET in data
    mtime = path.stat().st_mtime_ns
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True)   # unchanged: not rewritten
    assert path.stat().st_mtime_ns == mtime
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=False)  # workflow launch: Orcha's set goes
    assert json.loads(path.read_text()) == own


def test_agy_hooks_file_written_by_orcha_alone_is_removed_again(tmp_path):
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True)
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=False)
    assert not (tmp_path / ".agents").exists()


def test_agy_hooks_file_that_is_not_json_is_left_alone(tmp_path):
    path = agy.workspace_hooks_path(str(tmp_path))
    path.parent.mkdir()
    path.write_text("// mine\n{}")
    assert agy.ensure_workspace_hooks(str(tmp_path), hooks=True) is False
    assert path.read_text() == "// mine\n{}"


def test_dry_run_writes_no_agy_hooks(monkeypatch, tmp_path):
    from orcha_cli import notifier

    monkeypatch.setattr(notifier.shutil, "which", lambda x: f"/usr/bin/{x}")
    monkeypatch.setattr(notifier_runtime, "_resolve_agy_executable", lambda: "/Users/k/.local/bin/agy")
    monkeypatch.setattr(notifier, "_inject_agent_key", lambda env, runtime, cwd, **kw: False)
    sent, _, _ = notifier.spawn_headless(
        str(tmp_path), "wake!", "", dry_run=True, alias="Gem", model="gemini-helium", runtime="gemini",
    )
    assert sent is False and not (tmp_path / ".agents").exists()


def test_key_switch_on_runs_gemini_cli_with_the_key(monkeypatch, tmp_path):
    monkeypatch.setattr("orcha_cli.notifier_gemini.qa_mcp_servers", lambda *a, **k: None)
    sent, _, cap = _spawn(monkeypatch, tmp_path, key_on=True)
    assert sent is True and cap["argv"][0].endswith("gemini")
    assert cap["env"]["GEMINI_API_KEY"] == "sealed-key"
    assert cap["env"]["GEMINI_CLI_AUTH_OVERRIDE"] == "gemini-api-key"


def test_switching_paths_in_one_folder_removes_the_other_paths_orcha_entries(monkeypatch, tmp_path):
    """A reused folder (resident worktree, main checkout) never keeps the other path's Orcha
    entries: an agy run removes Gemini CLI's QA server/allow-list/hooks, a key run removes the
    agy hook set. A person's own entries stay."""
    qa = {"orcha-qa": {"command": "orcha-qa-mcp", "args": [], "trust": True}}
    monkeypatch.setattr("orcha_cli.notifier_gemini.qa_mcp_servers", lambda *a, **k: qa)
    _spawn(monkeypatch, tmp_path, key_on=True)
    settings = tmp_path / ".gemini" / "settings.json"
    assert "orcha-qa" in json.loads(settings.read_text())["mcpServers"]
    _spawn(monkeypatch, tmp_path, key_on=False)            # key switched OFF -> agy
    assert not settings.exists()                            # Orcha's entries only -> file removed
    assert (tmp_path / ".agents" / "hooks.json").exists()
    own = tmp_path / ".agents" / "hooks.json"
    data = json.loads(own.read_text())
    data["lint"] = {"PostToolUse": [{"matcher": "write_file", "hooks": [{"type": "command", "command": "lint"}]}]}
    own.write_text(json.dumps(data))
    _spawn(monkeypatch, tmp_path, key_on=True)              # key switched back ON -> Gemini CLI
    assert json.loads(own.read_text()) == {"lint": data["lint"]}
    assert "orcha-qa" in json.loads(settings.read_text())["mcpServers"]


@pytest.mark.parametrize("model,effort,slug", [
    ("gemini-4-neon", "xhigh", "gemini-4-neon-xhigh"),
    ("gemini-4-carbon", "high", "gemini-4-carbon-high"),
    ("gemini-pro-orchestrator-neon", None, "gemini-pro-orchestrator-neon"),
    ("gemini-pro-orchestrator", None, "gemini-pro-orchestrator"),
])
def test_key_switch_off_starts_agy_on_the_agents_own_model(monkeypatch, tmp_path, model, effort, slug):
    sent, repr_, cap = _spawn(monkeypatch, tmp_path, key_on=False, model=model, effort=effort)
    assert sent is True and cap["argv"][4] == "/Users/k/.local/bin/agy"
    assert cap["argv"][cap["argv"].index("--model") + 1] == slug
    assert f"--model {slug} " in repr_


def _run_refusal(monkeypatch, argv, tmp_path):
    import subprocess

    monkeypatch.undo()   # the real Popen again: run the bridge command the spawn built
    proc = subprocess.run(argv, capture_output=True, cwd=tmp_path)
    log = tmp_path / "run.log"
    log.write_bytes(proc.stdout)
    return proc.returncode, log


def test_key_switch_off_with_flash_lite_starts_no_cli_and_says_why(monkeypatch, tmp_path):
    sent, repr_, cap = _spawn(monkeypatch, tmp_path, key_on=False, model="gemini-3.5-flash-lite", effort=None)
    argv = cap["argv"]
    assert sent is True and argv[2].endswith("agy_bridge.py") and argv[3] == agy_bridge.REFUSE_FLAG
    assert "/Users/k/.local/bin/agy" not in argv and "--model" not in argv
    assert "gemini-helium" not in " ".join(argv) + repr_
    assert "GEMINI_API_KEY" not in cap["env"]
    assert not (tmp_path / ".agents").exists() and not (tmp_path / ".gemini").exists()
    code, log = _run_refusal(monkeypatch, argv, tmp_path)
    assert code == agy_bridge.REFUSE_EXIT_CODE
    assert events.log_is_gemini(log) and events.exit_status(log, code) == "failed"
    assert events.result_error(log) == agy.refusal("gemini-3.5-flash-lite")
    # no "cli" in the init line: no CLI ran
    assert json.loads(log.read_text().splitlines()[0]) == {"type": "init", "session_id": "", "model": None}


@pytest.mark.parametrize("agy_path", ["/Users/k/.local/bin/agy", None])
def test_an_orchestrator_on_the_gemini_cli_path_starts_no_cli_and_says_why(monkeypatch, tmp_path, agy_path):
    key_on = agy_path is not None   # key on, or agy not installed: both are the Gemini CLI path
    sent, _, cap = _spawn(monkeypatch, tmp_path, key_on=key_on, agy_path=agy_path,
                          model="gemini-pro-orchestrator", effort=None)
    argv = cap["argv"]
    assert sent is True and argv[3] == agy_bridge.REFUSE_FLAG
    assert not any(str(a).endswith("gemini") for a in argv)
    assert "GEMINI_API_KEY" not in cap["env"]          # nothing that could bill runs
    code, log = _run_refusal(monkeypatch, argv, tmp_path)
    assert events.exit_status(log, code) == "failed"
    cause = "key" if key_on else "no_agy"
    assert events.result_error(log) == agy.gemini_cli_refusal("gemini-pro-orchestrator", cause)


def test_an_orchestrator_in_a_sandboxed_run_is_refused_on_the_host(monkeypatch, tmp_path):
    from orcha_cli import sandbox as notifier_sandbox

    class On:
        enabled = True

    monkeypatch.setattr(notifier_sandbox.SandboxConfig, "load", classmethod(lambda cls, cwd: On()))
    monkeypatch.setattr(notifier_sandbox, "preflight", lambda *a, **k: pytest.fail("no docker for a refusal"))
    sent, _, cap = _spawn(monkeypatch, tmp_path, key_on=False, model="gemini-pro-orchestrator-neon", effort=None)
    assert sent is True and cap["argv"][0] == sys.executable and cap["argv"][3] == agy_bridge.REFUSE_FLAG
    assert cap["argv"][4] == agy.gemini_cli_refusal("gemini-pro-orchestrator-neon", "sandbox")


def test_no_agy_installed_falls_back_to_gemini_cli(monkeypatch, tmp_path):
    monkeypatch.setattr("orcha_cli.notifier_gemini.qa_mcp_servers", lambda *a, **k: None)
    sent, _, cap = _spawn(monkeypatch, tmp_path, key_on=False, agy_path=None)
    assert sent is True and cap["argv"][0].endswith("gemini")


# ---- stream bridge -> the Gemini readers ------------------------------------------------


def test_bridged_run_reads_as_a_finished_gemini_run(tmp_path):
    log = _bridged(tmp_path, AGY_RUN)
    assert events.log_is_gemini(log)
    assert events.exit_status(log, 0) == "exited"
    assert events.last_assistant_text(log) == "DONE"
    usage = notifier_process._usage_from_log(str(log))
    # agy input_tokens are the uncached part; cache reads are separate; thinking counts as output
    assert usage["input_tokens"] == 18947 and usage["cache_read_input_tokens"] == 14404
    assert usage["output_tokens"] == 96 + 47
    # no CLI-reported dollar figure; the portal estimates at API prices, as for Codex on a plan
    assert usage["total_cost_usd"] is None
    first = json.loads(log.read_text().splitlines()[0])
    assert first == {"type": "init", "session_id": f"agy:{CONV}", "model": "gemini-helium-low", "cli": "agy"}


def test_bridged_usage_of_a_long_run_keeps_cache_reads_apart(tmp_path):
    """Real agy task run (2026-12-21): cache reads far larger than the uncached input."""
    rows = [*AGY_RUN[:-1], {"event": "result", "result": {
        "conversation_id": CONV, "status": "SUCCESS", "response": "DONE\n", "num_turns": 1,
        "usage": {"input_tokens": 74803, "output_tokens": 11620, "thinking_tokens": 7316,
                  "cache_read_tokens": 589462, "total_tokens": 86423}}}]
    usage = notifier_process._usage_from_log(str(_bridged(tmp_path, rows)))
    assert usage["input_tokens"] == 74803 and usage["cache_read_input_tokens"] == 589462
    assert usage["output_tokens"] == 11620 + 7316


def test_bridged_shell_command_carries_its_real_exit_code(tmp_path):
    sys.path.insert(0, str(__import__("pathlib").Path(__file__).resolve().parents[1]
                           / "orcha-cli" / "orcha_cli" / "templates" / "portal"))
    from portal_backend.evidence_parse import extract_commands

    cmds = extract_commands(_bridged(tmp_path, AGY_RUN).read_text())
    assert [(c["command"], c["exit_code"], c["is_error"]) for c in cmds] == [("pytest -q", 1, True)]


def test_bridged_failure_keeps_the_cause_and_names_a_missing_sign_in(tmp_path):
    bad = {"event": "result", "result": {"conversation_id": "", "status": "ERROR", "response": "",
           "error": "invalid model selection: model x is not recognized\nAvailable models:\n  Gemini Helium (High)"}}
    log = _bridged(tmp_path, [bad], plain=["error: invalid model selection"])
    assert events.log_is_gemini(log)  # an init is added ahead of an early failure
    assert events.exit_status(log, 1) == "failed"
    assert events.result_error(log) == "invalid model selection: model x is not recognized"
    auth = {"event": "result", "result": {"status": "ERROR", "error": "authentication required"}}
    assert events.result_error(_bridged(tmp_path, [auth])) == agy_bridge.NOT_SIGNED_IN


# Real agy 1.6.1 sample (agy-hookprobe out2, 2026-12-20): a write denied by the pre-tool hook
# ends its step in state ERROR with tool_info.error {type, message}.
DENIED_WRITE = [
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 2, "state": "ACTIVE",
     "step_type": "tool", "tool_name": "write_file",
     "tool_info": {"name": "write_file", "parameters": {"Path": "/w/hello.txt"}}}},
    {"event": "step_update", "step_update": {"conversation_id": CONV, "step_index": 2, "state": "ERROR",
     "step_type": "tool", "tool_name": "write_file", "duration_seconds": 0.185269,
     "tool_info": {"name": "write_file", "parameters": {"Path": "/w/hello.txt"},
                   "error": {"type": "TOOL_ERROR", "message": "tool call denied by pre-tool hook: "
                             "hello.txt is locked by another agent; edit another file."}}}},
]


def test_a_tool_step_ending_in_error_closes_the_tool_call(tmp_path):
    log = _bridged(tmp_path, [AGY_RUN[0], *DENIED_WRITE])
    rows = [json.loads(line) for line in log.read_text().splitlines()]
    result = rows[-1]
    assert result["type"] == "tool_result" and result["tool_id"] == "agy-2"
    assert result["status"] == "error"
    assert result["error"] == {"message": "tool call denied by pre-tool hook: "
                                          "hello.txt is locked by another agent; edit another file."}
    # the stall watchdog is not held off by a step that already ended
    assert events.tail_is_live(log) is False
    assert events.tail_is_live(_bridged(tmp_path, [AGY_RUN[0], DENIED_WRITE[0]])) is True


@pytest.mark.parametrize("state", ["CANCELED", "INTERRUPTED"])
def test_a_cancelled_or_interrupted_shell_step_still_shows_in_the_evidence(tmp_path, state):
    sys.path.insert(0, str(__import__("pathlib").Path(__file__).resolve().parents[1]
                           / "orcha-cli" / "orcha_cli" / "templates" / "portal"))
    from portal_backend.evidence_parse import extract_commands

    active = AGY_RUN[2]
    ended = json.loads(json.dumps(AGY_RUN[3]))
    ended["step_update"]["state"] = state
    ended["step_update"]["tool_info"]["output"] = "partial output"
    log = _bridged(tmp_path, [AGY_RUN[0], active, ended])
    assert events.tail_is_live(log) is False
    cmds = extract_commands(log.read_text())
    assert [(c["command"], c["is_error"]) for c in cmds] == [("pytest -q", True)]


@pytest.mark.parametrize("text", ["Usage limit reached", "5-hour usage limit reached. Try again at 3 PM."])
def test_a_google_one_usage_limit_counts_as_rate_limited(tmp_path, text):
    """agy 1.6.1 plan-limit texts: a limit pauses like a Codex 429, never as a failed run."""
    limit = {"event": "result", "result": {"conversation_id": CONV, "status": "ERROR", "error": text}}
    assert events.exit_status(_bridged(tmp_path, [AGY_RUN[0], limit]), 1) == "rate_limited"


def test_the_result_names_the_model_agy_ran_for_the_cost_estimate(tmp_path):
    from portal_backend.gemini_pricing import run_model_from_output

    text = _bridged(tmp_path, AGY_RUN).read_text()
    assert json.loads(text.splitlines()[-1])["model"] == "gemini-helium-low"
    assert run_model_from_output(text) == "gemini-helium"   # effort suffix off, priced model
    assert run_model_from_output("...[truncated]...\n" + text.splitlines()[-1]) == "gemini-helium"
    # a Gemini CLI log names no model on its result: the agent's saved model is priced
    assert run_model_from_output('{"type":"result","status":"success","stats":{}}') is None
    assert run_model_from_output(None) is None


def test_bridge_runs_a_command_and_returns_its_exit_code(tmp_path, capfdbinary):
    script = tmp_path / "fake_agy.py"
    script.write_text(
        "import json,sys\n"
        f"print(json.dumps({json.dumps(AGY_RUN[0])}))\n"
        "print(json.dumps({'event':'result','result':{'status':'ERROR','error':'boom'}}))\n"
        "sys.exit(3)\n"
    )
    assert agy_bridge.main(["--", sys.executable, str(script)]) == 3
    out = capfdbinary.readouterr().out.decode().splitlines()
    assert json.loads(out[0])["type"] == "init"
    assert json.loads(out[-1])["error"]["message"] == "boom"

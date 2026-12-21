"""Gemini CLI as a third managed runtime: argv, per-run settings, env, stream reading, usage, cost.

Each test pins one input a Gemini run needs (see the task plan, steps 4-14) against the real
module, stubbing only the filesystem it writes to.
"""

from __future__ import annotations

import json
import os
import pathlib

import pytest

from orcha_cli import notifier_gemini as gemini
from orcha_cli import notifier_gemini_events as events
from orcha_cli import notifier_process
from orcha_cli import notifier_runtime as runtime
from portal_backend.gemini_pricing import estimate_gemini_cost_usd


def _log(tmp_path: pathlib.Path, rows, *, tail: str = "") -> pathlib.Path:
    path = tmp_path / "run.log"
    path.write_text("".join(json.dumps(r) + "\n" for r in rows) + tail)
    return path


INIT = {"type": "init", "session_id": "3f1c2a9e-0000-4000-8000-000000000001", "model": "gemini-helium"}


# ---- argv --------------------------------------------------------------------------------


def test_fresh_run_argv_carries_persona_in_prompt_and_no_prompt_flags():
    argv = gemini.build_argv(
        "/x/gemini", "Do the task.", system_prompt="You are Forge.", model="gemini-helium",
        resume_session_id=None, extra=[],
    )
    assert argv[:2] == ["/x/gemini", "-p"]
    assert argv[2].startswith("You are Forge.") and argv[2].endswith("Do the task.")
    assert ["--output-format", "stream-json"] == argv[3:5]
    assert argv[argv.index("--approval-mode") + 1] == "yolo"
    assert "--skip-trust" in argv
    assert argv[argv.index("--model") + 1] == "gemini-helium"
    assert "--resume" not in argv
    assert "-s" not in argv and "--sandbox" not in argv


def test_resumed_run_sends_only_the_wake_prompt():
    argv = gemini.build_argv(
        "gemini", "Next turn.", system_prompt="You are Forge.", model=None,
        resume_session_id="abc-123", extra=["--debug"],
    )
    assert argv[2] == "Next turn."
    assert argv[argv.index("--resume") + 1] == "abc-123"
    assert "--model" not in argv
    assert argv[-1] == "--debug"


def test_describe_never_prints_prompt_or_persona():
    text = gemini.describe(
        "/w", alias="Forge", model="gemini-4-neon",
        system_prompt="SECRET PERSONA", resume_session_id=None, extra=[], log_path=None,
    )
    assert "SECRET PERSONA" not in text
    assert "--model gemini-4-neon" in text and "<prompt includes persona+digest>" in text


def test_one_shot_runtimes_drop_claude_permission_flags():
    assert runtime._is_one_shot_cli_runtime("gemini")
    assert runtime._normalize_runtime("gemini") == "gemini"
    assert runtime._normalize_runtime("other") == "claude"
    assert "--dangerously-skip-permissions" not in runtime._runtime_extra_flags(
        "gemini", "--dangerously-skip-permissions --debug"
    )


# ---- workspace settings + env --------------------------------------------------------------


def test_workspace_settings_get_file_guard_hooks_and_qa_server(tmp_path):
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    s = json.loads((tmp_path / ".gemini" / "settings.json").read_text())
    assert s["mcpServers"] == {"orcha-qa": {"command": "q"}}
    before = s["hooks"]["BeforeTool"][0]
    assert before["matcher"] == "*"
    assert before["hooks"][0]["command"] == "orcha file-guard"
    assert before["hooks"][0]["timeout"] > 600_000  # milliseconds, above the 600 s lock wait
    assert "matcher" not in s["hooks"]["SessionEnd"][0]
    # Gemini drops TOKEN/KEY/AUTH env names before it starts a tool server: the run token
    # is allow-listed so the QA server can attribute its session to this run.
    assert s["security"]["environmentVariableRedaction"]["allowed"] == ["ORCHA_RUN_TOKEN"]


def test_workspace_settings_remove_orcha_entries_a_run_does_not_want(tmp_path):
    path = tmp_path / ".gemini" / "settings.json"
    path.parent.mkdir()
    own = {"theme": "x", "mcpServers": {"mine": {"command": "m"}},
           "security": {"environmentVariableRedaction": {"allowed": ["MY_TOKEN"]}},
           "hooks": {"BeforeTool": [{"matcher": "x", "hooks": [{"type": "command", "command": "lint"}]}]}}
    path.write_text(json.dumps(own))
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    # QA turned off / sandboxed run / workflow launch: Orcha's entries go, the person's stay
    assert gemini.ensure_workspace_settings(str(tmp_path), hooks=False, mcp_servers=None)
    assert json.loads(path.read_text()) == own
    # QA off but hooks wanted: server + token allow-list removed, hooks kept
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers=None)
    s = json.loads(path.read_text())
    assert s["mcpServers"] == {"mine": {"command": "m"}}
    assert s["security"]["environmentVariableRedaction"]["allowed"] == ["MY_TOKEN"]
    assert any(h["command"] == "orcha file-guard" for e in s["hooks"]["BeforeTool"] for h in e["hooks"])


def test_workspace_settings_file_with_only_orcha_entries_is_deleted_again(tmp_path):
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    assert (tmp_path / ".gemini" / "settings.json").exists()
    assert gemini.ensure_workspace_settings(str(tmp_path), hooks=False)
    assert not (tmp_path / ".gemini").exists()


def test_workspace_settings_merge_keeps_a_projects_own_settings_and_is_idempotent(tmp_path):
    path = tmp_path / ".gemini" / "settings.json"
    path.parent.mkdir()
    own = {"theme": "x", "mcpServers": {"mine": {"command": "m"}},
           "hooks": {"BeforeTool": [{"matcher": "x", "hooks": [{"type": "command", "command": "lint"}]}]}}
    path.write_text(json.dumps(own))
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    merged = json.loads(path.read_text())
    assert merged["theme"] == "x" and merged["mcpServers"]["mine"] == {"command": "m"}
    commands = [h["command"] for e in merged["hooks"]["BeforeTool"] for h in e["hooks"]]
    assert commands == ["lint", "orcha file-guard"]
    stamp = path.stat().st_mtime_ns
    assert gemini.ensure_workspace_settings(str(tmp_path), mcp_servers={"orcha-qa": {"command": "q"}})
    assert path.stat().st_mtime_ns == stamp  # nothing changed: not rewritten


def test_workspace_settings_never_overwrite_a_broken_file(tmp_path):
    path = tmp_path / ".gemini" / "settings.json"
    path.parent.mkdir()
    path.write_text("{not json")
    assert gemini.ensure_workspace_settings(str(tmp_path)) is False
    assert path.read_text() == "{not json"
    assert gemini.ensure_workspace_settings(str(tmp_path / "wf"), hooks=False) is True
    assert not (tmp_path / "wf" / ".gemini").exists()  # workflow launch, no QA: nothing written


def test_prepare_env_picks_api_key_auth_and_puts_node_bin_first():
    env = {"PATH": "/usr/bin:/bin", "GEMINI_API_KEY": "k"}
    gemini.prepare_env(env, "/Users/k/.nvm/versions/node/v22.18.0/bin/gemini", key_injected=True)
    assert env["GEMINI_CLI_AUTH_OVERRIDE"] == "gemini-api-key"
    assert env["PATH"].split(os.pathsep)[0] == "/Users/k/.nvm/versions/node/v22.18.0/bin"
    assert env["NO_BROWSER"] == "true"
    gemini.prepare_env(env, "gemini")  # a bare name adds nothing
    assert env["PATH"].split(os.pathsep).count("/Users/k/.nvm/versions/node/v22.18.0/bin") == 1
    signed_in = {"PATH": "/bin"}
    gemini.prepare_env(signed_in, None)
    assert "GEMINI_CLI_AUTH_OVERRIDE" not in signed_in  # no key: the CLI's own Google sign-in
    own_export = {"PATH": "/bin", "GEMINI_API_KEY": "k"}
    gemini.prepare_env(own_export, None)  # the person's own export, key switch OFF
    assert "GEMINI_CLI_AUTH_OVERRIDE" not in own_export  # their saved sign-in is not overridden


def _spawn_gemini(monkeypatch, cwd, *, dry_run, popen=None):
    from orcha_cli import notifier

    monkeypatch.setattr(notifier.shutil, "which", lambda x: f"/usr/bin/{x}")
    if popen is not None:
        monkeypatch.setattr(notifier.subprocess, "Popen", popen)
    monkeypatch.setattr(gemini, "qa_mcp_servers", lambda *a, **k: None)
    return notifier.spawn_headless(
        str(cwd), "wake!", "", dry_run=dry_run, alias="Gem",
        system_prompt="You are Gem.", model="gemini-helium", runtime="gemini",
    )


def test_spawn_writes_workspace_settings_only_for_a_real_launch(monkeypatch, tmp_path):
    sent, _, _ = _spawn_gemini(monkeypatch, tmp_path, dry_run=True)
    assert sent is False and not (tmp_path / ".gemini").exists()  # dry run: nothing written
    missing = tmp_path / "gone"
    sent, _, _ = _spawn_gemini(monkeypatch, missing, dry_run=False)
    assert sent is False and not missing.exists()  # a missing folder is never created
    captured = {}

    class FakePopen:
        def __init__(self, argv, cwd=None, env=None, **kw):
            captured.update(argv=argv, env=env)
            self.pid = 7

    sent, _, proc = _spawn_gemini(monkeypatch, tmp_path, dry_run=False, popen=FakePopen)
    assert sent is True and proc.pid == 7
    assert (tmp_path / ".gemini" / "settings.json").exists()
    assert captured["argv"][0].endswith("gemini") and captured["env"]["ORCHA_AGENT_RUNTIME"] == "gemini"


def test_spawn_warns_when_workspace_settings_are_not_plain_json(monkeypatch, tmp_path, capsys):
    path = tmp_path / ".gemini" / "settings.json"
    path.parent.mkdir()
    path.write_text('{\n  // a comment Gemini accepts\n  "theme": "x"\n}\n')

    class FakePopen:
        def __init__(self, argv, cwd=None, env=None, **kw):
            self.pid = 8

    sent, _, _ = _spawn_gemini(monkeypatch, tmp_path, dry_run=False, popen=FakePopen)
    assert sent is True
    assert "no Orcha file-lock hooks" in capsys.readouterr().err
    assert "// a comment" in path.read_text()  # left alone


# ---- executable lookup --------------------------------------------------------------------


def _exe(path: pathlib.Path) -> pathlib.Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("#!/bin/sh\n")
    path.chmod(0o755)
    return path


def test_gemini_lookup_finds_newest_nvm_node_when_not_on_path(tmp_path, monkeypatch):
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("PATH", str(tmp_path / "empty"))
    monkeypatch.delenv("ORCHA_GEMINI_EXEC", raising=False)
    monkeypatch.setattr(runtime, "_GEMINI_EXEC_FALLBACKS", ())
    _exe(tmp_path / ".nvm/versions/node/v20.9.0/bin/gemini")
    newest = _exe(tmp_path / ".nvm/versions/node/v22.18.0/bin/gemini")
    assert runtime._resolve_runtime_executable("gemini") == str(newest)


def test_gemini_lookup_honours_the_override(tmp_path, monkeypatch):
    custom = _exe(tmp_path / "bin" / "my-gemini")
    monkeypatch.setenv("ORCHA_GEMINI_EXEC", str(custom))
    assert runtime._resolve_runtime_executable("gemini") == str(custom)


# ---- stream reading -----------------------------------------------------------------------


def test_success_run_ends_exited_with_the_joined_reply(tmp_path):
    log = _log(tmp_path, [
        INIT,
        {"type": "message", "role": "user", "content": "hi"},
        {"type": "message", "role": "assistant", "content": "Looking", "delta": True},
        {"type": "tool_use", "tool_name": "read_file", "tool_id": "t1", "parameters": {}},
        {"type": "tool_result", "tool_id": "t1", "status": "success", "output": "x"},
        {"type": "message", "role": "assistant", "content": "Done: ", "delta": True},
        {"type": "message", "role": "assistant", "content": "all good.", "delta": True},
        {"type": "result", "status": "success", "stats": {"total_tokens": 10}},
    ])
    assert events.log_is_gemini(log)
    assert events.result_status(log) == "success"
    assert events.exit_status(log, 0) == "exited"
    assert events.last_assistant_text(log) == "Done: all good."
    assert not events.tail_is_live(log)


def test_quota_error_is_a_rate_limit_and_other_errors_fail(tmp_path):
    quota = _log(tmp_path, [INIT, {"type": "result", "status": "error",
                                   "error": {"type": "api", "message": "429 RESOURCE_EXHAUSTED quota"}}])
    assert events.exit_status(quota, 1) == "rate_limited"
    other = tmp_path / "b.log"
    other.write_text(json.dumps(INIT) + "\n" + json.dumps(
        {"type": "result", "status": "error", "error": {"type": "auth", "message": "bad key"}}) + "\n")
    assert events.exit_status(other, 1) == "failed"
    assert events.result_error(other) == "bad key"


def test_killed_run_without_result_fails_and_open_tool_counts_as_live(tmp_path):
    log = _log(tmp_path, [INIT, {"type": "tool_use", "tool_name": "run_shell_command", "tool_id": "t9"}],
               tail='{"type":"message","ro')
    assert events.result_status(log) is None
    assert events.exit_status(log, -9) == "failed"
    assert events.tail_is_live(log)


def test_claude_result_line_is_not_read_as_gemini(tmp_path):
    claude = {"type": "result", "subtype": "success", "result": "ok", "usage": {}}
    assert not events.is_gemini_result(claude)
    # a Claude error result that also carries a status key is still Claude's (subtype)
    assert not events.is_gemini_result({"type": "result", "subtype": "error_max_turns", "status": "error"})
    log =_log(tmp_path, [{"type": "system", "subtype": "init"}, claude])
    assert not events.log_is_gemini(log)
    assert events.result_status(log) is None


# ---- usage + cost -------------------------------------------------------------------------


def test_usage_splits_cached_input_and_counts_thinking_as_output(tmp_path):
    log = _log(tmp_path, [INIT, {"type": "result", "status": "success", "stats": {
        "total_tokens": 1500, "input_tokens": 1000, "cached": 400, "output_tokens": 300}}])
    usage = notifier_process._usage_from_log(str(log))
    assert usage["input_tokens"] == 600
    assert usage["cache_read_input_tokens"] == 400
    assert usage["output_tokens"] == 500  # 1500 total - 1000 prompt (thinking included)
    assert usage["total_cost_usd"] is None


def test_usage_survives_plain_stderr_after_the_result_line(tmp_path):
    log = _log(tmp_path, [INIT, {"type": "result", "status": "success", "stats": {
        "total_tokens": 30, "input_tokens": 20, "output_tokens": 10}}],
        tail="SessionEnd hook failed: orcha: command not found\n")
    assert notifier_process._usage_from_log(str(log))["input_tokens"] == 20
    # a Claude result followed by a half-written line is still "not complete yet"
    claude = tmp_path / "claude.log"
    claude.write_text(json.dumps({"type": "result", "usage": {"input_tokens": 5}}) + "\n{\"type\": \"ass")
    assert notifier_process._usage_from_log(str(claude)) == {}


def test_cost_estimate_uses_the_model_price_and_unknown_models_have_none():
    cost = estimate_gemini_cost_usd(
        "gemini-helium", input_tokens=1_000_000, cache_read_input_tokens=1_000_000, output_tokens=1_000_000
    )
    assert cost == pytest.approx(1.5 + 0.075 + 7.5)
    assert estimate_gemini_cost_usd("gemini-9-unknown", input_tokens=10) is None
    assert estimate_gemini_cost_usd("gemini-helium") is None


def test_exit_hint_names_the_cli_fatal_causes():
    assert "not signed in" in events.exit_hint(41)
    assert events.exit_hint(53) == "Gemini CLI stopped at its turn limit."
    assert events.exit_hint(0) is None
    assert events.exit_hint(1) is None
    assert events.exit_hint(None) is None


@pytest.mark.parametrize(
    ("runtime_name", "exit_code", "expected"),
    [
        ("gemini", 41, "Gemini CLI is not signed in on this computer."),
        ("gemini", 1, "Gemini completed without producing a final conversation reply."),
        ("codex", 41, "Codex completed without producing a final conversation reply."),
    ],
)
def test_conversation_without_reply_names_the_gemini_exit_cause(runtime_name, exit_code, expected):
    from types import SimpleNamespace

    from orcha_cli import notifier_codex_conversation

    replies = []
    resident = {"agent_id": "a1", "current_run_id": "run-1", "base_cwd": "/p", "runtime": runtime_name}
    services = SimpleNamespace(
        _capture_diff=lambda cwd: "",
        _conversation_reply_text=lambda *_a: None,
        _post_conversation_reply=lambda _api, _cid, _res, text, meta: replies.append((text, meta)) or True,
        _finish_run=lambda *a, **k: True,
        _reap_sandbox_artifacts=lambda *a: None,
        _post_json=lambda *a, **k: {},
        _conversation_ack_body=lambda kind, **kw: {"kind": kind, **kw},
        _normalize_runtime=runtime._normalize_runtime,
        _is_one_shot_cli_runtime=runtime._is_one_shot_cli_runtime,
    )

    notifier_codex_conversation.finish("http://orcha", "c1", resident, services, exit_code=exit_code)

    text, meta = replies[0]
    assert text.startswith(expected)
    assert text.endswith("See worker run run-1 for details.")
    assert meta == {"runtime": runtime_name, "exit_code": exit_code}


def test_conversation_without_reply_names_the_agy_cause_from_the_log(tmp_path):
    from types import SimpleNamespace

    from orcha_cli import agy_bridge, notifier_codex_conversation

    log = tmp_path / "run.log"
    raw = json.dumps({"event": "result", "result": {"status": "ERROR", "error": "authentication required"}})
    log.write_bytes(b"".join(agy_bridge.translate_lines([raw.encode() + b"\n"])))
    replies = []
    resident = {"agent_id": "a1", "current_run_id": "run-1", "base_cwd": "/p", "runtime": "gemini",
                "log_path": str(log)}
    services = SimpleNamespace(
        _capture_diff=lambda cwd: "",
        _conversation_reply_text=lambda *_a: None,
        _post_conversation_reply=lambda _api, _cid, _res, text, meta: replies.append(text) or True,
        _finish_run=lambda *a, **k: True,
        _reap_sandbox_artifacts=lambda *a: None,
        _post_json=lambda *a, **k: {},
        _conversation_ack_body=lambda kind, **kw: {"kind": kind, **kw},
        _normalize_runtime=runtime._normalize_runtime,
        _is_one_shot_cli_runtime=runtime._is_one_shot_cli_runtime,
    )
    notifier_codex_conversation.finish("http://orcha", "c1", resident, services, exit_code=1)
    text = replies[0]
    assert text.startswith("Gemini stopped: " + agy_bridge.NOT_SIGNED_IN)
    assert text.endswith("See worker run run-1 for details.")

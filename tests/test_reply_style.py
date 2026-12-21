"""Reply style (mig 103 / sqlite 033): the project setting, the per-thread overrides and the
prompt section agents get.

Storage: projects default to Normal; owners (or manage_agents) change it; any human member sets
or clears a conversation / task override; AI agents and viewers cannot; every change is logged.
Prompt: GET /protocol carries {project, task, conversation}; the notifier picks the thread value
by lane (thread beats project), Normal adds nothing, and each style keeps the fixed rules (exact
code/paths/quotes, one Normal reply on "elaborate", GitHub and agent-to-agent stay Normal, plans
never Caveman). Everything is in /openapi.json.

Lengths (mig 104 / sqlite 034): a conversation or a task thread can also pick one_sentence,
few_lines or expand. The project setting refuses them (HTTP 400, like any unknown value). A length
shapes conversation replies and task-thread posts only; plans, verification requests and requests
to people keep the project's style.
"""
import json
import sqlite3
from pathlib import Path

import pytest

from orcha_cli import notifier, notifier_reply_style
from orcha_cli.notifier_reply_style import (
    ASD_STE100_SECTION,
    CAVEMAN_SECTION,
    LENGTH_STYLES,
    NORMAL_TURN_NOTE,
    chat_reply_style,
    length_section,
    resolve_reply_style,
    reply_style_section,
    turn_style_note,
)
from test_evidence_pack import HUBOT, OCTO, VERA, _members
from test_resident_session import ResidentProc, _codex_resume_conv, _wire, _wire_codex_spawn

PERSONA = {"system_prompt": "You are Tim."}


@pytest.fixture(autouse=True)
def _fresh_delivered_styles():
    """Each test starts as a freshly started notifier: no chat's last style is known."""
    notifier_reply_style._DELIVERED.clear()
    yield
    notifier_reply_style._DELIVERED.clear()


@pytest.fixture
def trust_proxy(monkeypatch):
    monkeypatch.setenv("ORCHA_TRUST_PROXY_USER", "1")
    monkeypatch.setenv("ORCHA_PLAN", "team")


async def _conversation(client, aid, human_id):
    r = await client.post(f"/api/agents/{aid}/conversations", json={"actor_agent_id": human_id})
    assert r.status_code in (200, 201), r.text
    return r.json()["conversation"]["id"]


# ------------------------------------------------------------------ storage + API

async def test_project_setting_defaults_normal_and_is_saved_and_logged(client, container, make_agent, db):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    url = f"/api/containers/{cid}/reply-style"
    assert (await client.get(url)).json() == {"container_id": cid, "reply_style": "normal"}

    r = await client.put(url, json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    assert r.status_code == 200 and r.json()["reply_style"] == "caveman"
    assert (await client.get(url)).json()["reply_style"] == "caveman"
    row = db.execute("SELECT reply_style FROM containers WHERE id=%s", (cid,))[0]
    assert row["reply_style"] == "caveman"

    # same value again: saved, not logged twice
    await client.put(url, json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    await client.put(url, json={"reply_style": "asd_ste100", "actor_agent_id": human["agent_id"]})
    ev = db.execute("SELECT detail FROM events WHERE container_id=%s AND event_type='reply_style_changed' "
                    "ORDER BY id", (cid,))
    assert [e["detail"] for e in ev] == [
        {"scope": "project", "before": "normal", "after": "caveman"},
        {"scope": "project", "before": "caveman", "after": "asd_ste100"},
    ]


async def test_project_setting_is_validated_and_human_only(client, container, make_agent):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    url = f"/api/containers/{cid}/reply-style"
    assert (await client.put(url, json={"reply_style": "pirate", "actor_agent_id": human["agent_id"]})).status_code == 400
    assert (await client.put(url, json={"reply_style": None, "actor_agent_id": human["agent_id"]})).status_code == 422
    assert (await client.put(url, json={"reply_style": "caveman", "actor_agent_id": ai["agent_id"]})).status_code == 403
    assert (await client.get(url)).json()["reply_style"] == "normal"


async def test_project_setting_needs_owner_or_manage_agents_under_proxy(client, container, make_agent, trust_proxy):
    cid = container["id"]
    await _members(client, cid, make_agent)
    url = f"/api/containers/{cid}/reply-style"
    for who in (HUBOT, VERA):  # plain member, viewer
        assert (await client.put(url, json={"reply_style": "caveman"}, headers=who)).status_code == 403
    assert (await client.put(url, json={"reply_style": "caveman"}, headers=OCTO)).status_code == 200
    assert (await client.get(url, headers=VERA)).json()["reply_style"] == "caveman"  # viewers read
    stranger = {"X-Auth-Request-User": "mallory"}
    assert (await client.get(url, headers=stranger)).status_code == 403


async def test_task_override_beats_project_and_clears_back(client, container, make_agent, make_task, db):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    task = await make_task("t", "dod")
    url = f"/api/tasks/{task['id']}/reply-style"
    got = (await client.get(url)).json()
    assert got["override"] is None and got["effective_reply_style"] == "normal"

    await client.put(f"/api/containers/{cid}/reply-style",
                     json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    r = await client.put(url, json={"reply_style": "asd_ste100", "actor_agent_id": human["agent_id"]})
    assert r.status_code == 200
    assert r.json() == {"thread_kind": "task", "thread_id": task["id"], "container_id": cid,
                        "override": "asd_ste100", "project_reply_style": "caveman",
                        "effective_reply_style": "asd_ste100"}
    # an explicit Normal override is kept apart from "no override"
    r = await client.put(url, json={"reply_style": "normal", "actor_agent_id": human["agent_id"]})
    assert r.json()["override"] == "normal" and r.json()["effective_reply_style"] == "normal"
    r = await client.put(url, json={"reply_style": None, "actor_agent_id": human["agent_id"]})
    assert r.json()["override"] is None and r.json()["effective_reply_style"] == "caveman"
    ev = db.execute("SELECT entity_type, detail FROM events WHERE container_id=%s "
                    "AND event_type='reply_style_changed' AND entity_type='task' ORDER BY id", (cid,))
    assert [e["detail"]["after"] for e in ev] == ["asd_ste100", "normal", None]


async def test_conversation_override_and_permissions(client, container, make_agent, make_task):
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])
    url = f"/api/conversations/{conv}/reply-style"
    r = await client.put(url, json={"reply_style": "caveman", "actor_agent_id": ai["agent_id"]})
    assert r.status_code == 403  # agents never change a person's reply style
    r = await client.put(url, json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    assert r.status_code == 200 and r.json()["effective_reply_style"] == "caveman"
    assert (await client.put(url, json={"reply_style": "loud", "actor_agent_id": human["agent_id"]})).status_code == 400
    assert (await client.get("/api/conversations/not-a-uuid/reply-style")).status_code == 400
    assert (await client.get("/api/tasks/00000000-0000-4000-8000-000000000000/reply-style")).status_code == 404


async def test_viewer_cannot_change_thread_style_under_proxy(client, container, make_agent, make_task, trust_proxy):
    cid = container["id"]
    await _members(client, cid, make_agent)
    task = await make_task("t", "dod")
    url = f"/api/tasks/{task['id']}/reply-style"
    assert (await client.put(url, json={"reply_style": "caveman"}, headers=VERA)).status_code == 403
    assert (await client.put(url, json={"reply_style": "caveman"}, headers=HUBOT)).status_code == 200


async def test_protocol_carries_project_and_thread_styles(client, container, make_agent, make_task):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    task = await make_task("t", "dod", assignee_alias="builder")
    proto = (await client.get(f"/api/agents/{ai['agent_id']}/protocol?task_id={task['id']}")).json()
    assert proto["reply_style"] == {"project": "normal", "task": None, "conversation": None}

    await client.put(f"/api/containers/{cid}/reply-style",
                     json={"reply_style": "asd_ste100", "actor_agent_id": human["agent_id"]})
    await client.put(f"/api/tasks/{task['id']}/reply-style",
                     json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])
    await client.put(f"/api/conversations/{conv}/reply-style",
                     json={"reply_style": "normal", "actor_agent_id": human["agent_id"]})
    proto = (await client.get(f"/api/agents/{ai['agent_id']}/protocol?task_id={task['id']}")).json()
    assert proto["reply_style"] == {"project": "asd_ste100", "task": "caveman", "conversation": "normal"}

    # no task resolves (idle agent): the project + conversation values still ride
    idle = await make_agent("idle")
    proto = (await client.get(f"/api/agents/{idle['agent_id']}/protocol")).json()
    assert proto["task_id"] is None
    assert proto["reply_style"] == {"project": "asd_ste100", "task": None, "conversation": None}


async def test_openapi_documents_the_reply_style_routes(client):
    spec = (await client.get("/openapi.json")).json()
    paths = spec["paths"]
    for path in ("/api/containers/{cid}/reply-style", "/api/conversations/{conv_id}/reply-style",
                 "/api/tasks/{tid}/reply-style"):
        assert {"get", "put"} <= set(paths[path]), path
    schemas = spec["components"]["schemas"]
    assert schemas["ProjectReplyStyleUpdate"]["properties"]["reply_style"]["enum"] == [
        "normal", "caveman", "asd_ste100"]
    thread = schemas["ThreadReplyStyle"]["properties"]
    assert {"override", "project_reply_style", "effective_reply_style"} <= set(thread)


# ------------------------------------------------------------------ prompt injection

def test_resolve_thread_beats_project_per_lane():
    block = {"project": "caveman", "task": "asd_ste100", "conversation": "normal"}
    assert resolve_reply_style(block, "work") == "asd_ste100"
    assert resolve_reply_style(block, "conversation") == "normal"  # explicit Normal override wins
    assert resolve_reply_style({"project": "caveman", "task": None}, "work") == "caveman"
    assert resolve_reply_style({"project": "caveman", "conversation": None}, "conversation") == "caveman"
    # a task override never leaks into the conversation lane, and vice versa
    assert resolve_reply_style({"project": "normal", "task": "caveman"}, "conversation") == "normal"
    assert resolve_reply_style({"project": "normal", "conversation": "caveman"}, "work") == "normal"
    # missing / unknown values fall back safely
    assert resolve_reply_style(None) == "normal"
    assert resolve_reply_style({"project": "pirate", "task": "loud"}) == "normal"


def test_normal_adds_nothing_to_the_prompt():
    base = notifier.format_persona(PERSONA, None)
    for proto in (None, {"reply_style": {"project": "normal"}},
                  {"reply_style": {"project": "caveman", "task": "normal"}}):
        assert notifier.format_persona(PERSONA, None, proto) == base
    assert reply_style_section("normal") is None and reply_style_section(None) is None
    assert "Reply style" not in base


@pytest.mark.parametrize("style,section,marker", [
    ("caveman", CAVEMAN_SECTION, "Drop articles, filler"),
    ("asd_ste100", ASD_STE100_SECTION, "25 words or fewer"),
])
def test_style_section_rides_right_after_the_guardrail(style, section, marker):
    out = notifier.format_persona(PERSONA, None, {"reply_style": {"project": style}})
    assert section in out and marker in out
    guard = out.index("Talking to humans")
    assert guard < out.index(section) < out.index("Multi-human steering")
    # the conversation lane reads the same project setting
    conv = notifier.format_persona(PERSONA, None, {"reply_style": {"project": style}}, lane="conversation")
    assert section in conv
    # no persona = not booting as an agent = no style either (like the guardrail)
    assert notifier.format_persona(None, {"digest": {"current_focus": "X"}},
                                   {"reply_style": {"project": style}}).count("Reply style") == 0


def test_thread_override_changes_the_injected_style():
    proto = {"reply_style": {"project": "caveman", "task": "asd_ste100", "conversation": "normal"}}
    work = notifier.format_persona(PERSONA, None, proto, lane="work")
    assert ASD_STE100_SECTION in work and CAVEMAN_SECTION not in work
    conv = notifier.format_persona(PERSONA, None, proto, lane="conversation")
    assert "Reply style" not in conv


@pytest.mark.parametrize("section", [CAVEMAN_SECTION, ASD_STE100_SECTION])
def test_every_style_keeps_the_fixed_rules(section):
    # exact content
    assert "code, commands, error text, file paths, quotes" in section
    # one-reply elaborate override, then back
    assert "elaborate" in section and "Return to this style on the next reply" in section
    # scope: every human-facing lane
    for lane in ("conversation replies", "task-thread posts", "plans", "verification"):
        assert lane in section
    # out of scope: public GitHub posts and agent-to-agent traffic stay Normal
    assert "GitHub posts" in section and "commit messages" in section
    assert "messages to other agents" in section


def test_plans_never_use_caveman():
    assert "never write a plan" in CAVEMAN_SECTION
    assert "Write plans in ASD-STE100" in CAVEMAN_SECTION
    # ASD-STE100 covers plans with its own rules; no Caveman anywhere in it
    assert "Caveman" not in ASD_STE100_SECTION and "plans" in ASD_STE100_SECTION


# ------------------------------------------------------------------ warm chat sessions

def test_warm_turn_carries_a_changed_style_and_nothing_by_default():
    plain = notifier._wrap_conversation_turn("hi")
    # no style info (older server): unchanged, whatever the session last had
    assert notifier._wrap_conversation_turn("hi", reply_style=None) == plain
    assert notifier._wrap_conversation_turn("hi", reply_style=None, delivered_style="caveman") == plain
    # same style the session last received: the rules are already there
    assert notifier._wrap_conversation_turn("hi", reply_style="normal", delivered_style="normal") == plain
    assert notifier._wrap_conversation_turn("hi", reply_style="caveman", delivered_style="caveman") == plain
    # switched mid-chat (chip or project setting): the new rules ride on the turn
    out = notifier._wrap_conversation_turn("hi", reply_style="asd_ste100", delivered_style="caveman")
    assert ASD_STE100_SECTION in out and out.endswith("\n\nhi")
    # last style unknown (resumed session, notifier restarted): the current style is stated outright
    assert CAVEMAN_SECTION in notifier._wrap_conversation_turn("hi", reply_style="caveman")
    assert NORMAL_TURN_NOTE in notifier._wrap_conversation_turn("hi", reply_style="normal")
    # back to Normal: tell the session to drop the old rules
    back = notifier._wrap_conversation_turn("hi", reply_style="normal", delivered_style="caveman")
    assert NORMAL_TURN_NOTE in back and CAVEMAN_SECTION not in back


def _fed_text(proc) -> str:
    """The text of the last user turn written to a resident's stdin."""
    line = proc.stdin.getvalue().decode().strip().splitlines()[-1]
    return json.loads(line)["message"]["content"][0]["text"]


def _claude_chat(monkeypatch, tmp_path, *, style, session_id=None):
    """A Claude chat driven through the resident conversation service. Returns ``say(seq, text,
    style, override)``, which queues a human turn, runs one service tick and returns what the
    session received."""
    conv = {"conversation_id": "C1", "agent_id": "A1", "agent_alias": "Vox",
            "session_id": session_id, "cold_required": False, "pending_human": True,
            "last_turn_seq": 0, "reply_style": style, "reply_style_override": None}
    turns = []
    _wire(monkeypatch, active=[conv], turns=turns)
    proc = ResidentProc()
    spawned = []
    monkeypatch.setattr(notifier, "spawn_resident",
                        lambda *a, **k: spawned.append(k) or (True, "r", proc))
    live = {}

    def say(seq, text, style, override=None, project=None):
        turns.append({"seq": seq, "role": "human", "content": text})
        conv.update(last_turn_seq=seq, reply_style=style, reply_style_override=override)
        if project:
            conv["project_reply_style"] = project
        if "C1" in live:                       # the previous reply was captured: session idle
            live["C1"].update(awaiting_result=False, current_run_id=None)
        notifier.service_residents("http://x", "cid", live, base_cwd=str(tmp_path))
        return _fed_text(proc)

    return say, spawned


def test_claude_chat_switching_back_to_its_starting_style_sends_the_reset(monkeypatch, tmp_path):
    """Code review r1: Normal -> Caveman -> Normal on one running session. The third turn must
    tell the session to drop the Caveman rules (it compared with the boot style before)."""
    say, spawned = _claude_chat(monkeypatch, tmp_path, style="normal")
    assert say(1, "one", "normal") == notifier._wrap_conversation_turn("one")   # boot prompt has it
    assert spawned[0]["resume_session_id"] is None                              # one cold boot ...
    assert CAVEMAN_SECTION in say(2, "two", "caveman", override="caveman")
    third = say(3, "three", "normal", override="normal")                        # explicit Normal chip
    assert NORMAL_TURN_NOTE in third and CAVEMAN_SECTION not in third and third.endswith("three")
    assert say(4, "four", "normal", override="normal") == notifier._wrap_conversation_turn("four")
    assert len(spawned) == 1                                                    # ... one live session


def test_claude_chat_follows_the_project_back_to_normal(monkeypatch, tmp_path):
    """Boot under the project's Caveman, then the project goes back to Normal (no chip)."""
    say, _ = _claude_chat(monkeypatch, tmp_path, style="caveman")
    assert say(1, "one", "caveman") == notifier._wrap_conversation_turn("one")
    assert NORMAL_TURN_NOTE in say(2, "two", "normal")
    assert say(3, "three", "normal") == notifier._wrap_conversation_turn("three")
    assert CAVEMAN_SECTION in say(4, "four", "caveman")                          # and back again


def test_resumed_claude_chat_states_normal_when_its_last_style_is_unknown(monkeypatch, tmp_path):
    """Code review r1: a resumed session may still hold Caveman rules from before a notifier
    restart; with the project now Normal, its first turn says so once, then adds nothing."""
    say, spawned = _claude_chat(monkeypatch, tmp_path, style="normal",
                                session_id="99999999-8888-7777-6666-555555555555")
    first = say(1, "one", "normal")
    assert spawned[0]["resume_session_id"] is not None and spawned[0]["system_prompt"] is None
    assert NORMAL_TURN_NOTE in first
    assert say(2, "two", "normal") == notifier._wrap_conversation_turn("two")


def _codex_turn(monkeypatch, tmp_path, *, outcome="reply", **conv):
    """One Codex conversation turn through the service; returns (prompt, spawn kwargs).

    ``outcome`` is how the turn ends: "reply" (Codex answers and the reply is posted), "crash"
    (the worker exits without a reply) or "no_run" (run registration fails, so the launch is
    aborted and the worker killed before it can read its prompt)."""
    notifier._CODEX_RESUME_FAILED.discard("c1")
    conv = _codex_resume_conv(**conv)
    _, spawned = _wire_codex_spawn(monkeypatch, conv)
    killed = []
    monkeypatch.setattr(notifier, "_kill_worker", lambda proc, **k: killed.append(proc))
    if outcome == "no_run":
        post = notifier._post_json
        monkeypatch.setattr(notifier, "_post_json", lambda url, body, **k:
                            None if url.endswith("/runs") else post(url, body, **k))
    live = {}
    notifier.service_residents("http://x", "cid", live, quiet=True, base_cwd=str(tmp_path))
    args, kw = spawned[0]
    if outcome == "no_run":
        assert killed and not live                                      # launch aborted
    else:
        resident = live["c1"]
        if outcome == "reply":
            resident["last_message_path"].parent.mkdir(parents=True, exist_ok=True)
            resident["last_message_path"].write_text("done")
        resident["proc"].returncode = 0 if outcome == "reply" else 1
        conv["pending_human"] = False
        notifier.service_residents("http://x", "cid", live, quiet=True, base_cwd=str(tmp_path))
        assert not live and len(spawned) == 1                           # turn finished
    return args[1], kw


def test_resumed_codex_chat_returns_to_the_project_normal(monkeypatch, tmp_path):
    """Code review r1: a resumed Codex chat got Caveman; the project goes back to Normal with no
    chat override. The next resume prompt must reset it, and the one after adds nothing."""
    prompt, kw = _codex_turn(monkeypatch, tmp_path, reply_style="caveman")
    assert kw["resume_session_id"] and kw["system_prompt"] is None
    assert CAVEMAN_SECTION in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="caveman")
    assert CAVEMAN_SECTION not in prompt                                         # already has it
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE in prompt and CAVEMAN_SECTION not in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE not in prompt


def test_resumed_codex_chat_states_normal_when_its_last_style_is_unknown(monkeypatch, tmp_path):
    """After a notifier restart the last style is unknown: state Normal outright, once."""
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE not in prompt


def test_cold_codex_chat_remembers_the_style_its_persona_carried(monkeypatch, tmp_path):
    """A cold boot puts the style in the persona, so the next resume adds nothing for it."""
    prompt, kw = _codex_turn(monkeypatch, tmp_path, reply_style="asd_ste100", session_id=None)
    assert kw["resume_session_id"] is None and kw["system_prompt"] == "PERSONA"
    assert ASD_STE100_SECTION not in prompt
    prompt, kw = _codex_turn(monkeypatch, tmp_path, reply_style="asd_ste100")
    assert kw["resume_session_id"] and ASD_STE100_SECTION not in prompt and NORMAL_TURN_NOTE not in prompt


@pytest.mark.parametrize("outcome", ["no_run", "crash"])
def test_codex_retry_after_a_failed_turn_states_the_style_again(monkeypatch, tmp_path, outcome):
    """Code review r2: a launch can die before Codex reads its prompt (run registration fails and
    the worker is killed, or the worker exits without replying). The style it carried was never
    confirmed, so the retry of the same session must carry it again."""
    _codex_turn(monkeypatch, tmp_path, reply_style="normal")                # known: Normal
    prompt, _ = _codex_turn(monkeypatch, tmp_path, outcome=outcome, reply_style="caveman")
    assert CAVEMAN_SECTION in prompt
    prompt, kw = _codex_turn(monkeypatch, tmp_path, reply_style="caveman")  # retry, same session
    assert kw["resume_session_id"] and CAVEMAN_SECTION in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="caveman")  # now confirmed
    assert CAVEMAN_SECTION not in prompt


def test_codex_retry_after_a_failed_turn_states_normal_again(monkeypatch, tmp_path):
    """The same for a return to Normal: an unconfirmed reset is sent again on the retry."""
    _codex_turn(monkeypatch, tmp_path, reply_style="caveman")
    prompt, _ = _codex_turn(monkeypatch, tmp_path, outcome="no_run", reply_style="normal")
    assert NORMAL_TURN_NOTE in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal")
    assert NORMAL_TURN_NOTE not in prompt


def test_failed_codex_turn_without_a_note_keeps_the_known_style(monkeypatch, tmp_path):
    """A failed turn that carried no style rules changes nothing the session knows."""
    _codex_turn(monkeypatch, tmp_path, reply_style="caveman")
    prompt, _ = _codex_turn(monkeypatch, tmp_path, outcome="crash", reply_style="caveman")
    assert CAVEMAN_SECTION not in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="caveman")
    assert CAVEMAN_SECTION not in prompt


def test_chats_without_style_info_never_get_a_note(monkeypatch, tmp_path):
    """An older server sends no reply_style: resumed chats stay exactly as before."""
    prompt, _ = _codex_turn(monkeypatch, tmp_path)
    assert NORMAL_TURN_NOTE not in prompt and "[reply style" not in prompt


async def test_active_conversations_carry_the_chat_style(client, container, make_agent):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])

    async def row():
        rows = (await client.get(f"/api/containers/{cid}/active-conversations")).json()
        rows = rows.get("conversations", rows) if isinstance(rows, dict) else rows
        return next(r for r in rows if r["conversation_id"] == conv)

    r = await row()
    assert r["reply_style"] == "normal" and r["reply_style_override"] is None
    await client.put(f"/api/containers/{cid}/reply-style",
                     json={"reply_style": "caveman", "actor_agent_id": human["agent_id"]})
    assert (await row())["reply_style"] == "caveman"
    await client.put(f"/api/conversations/{conv}/reply-style",
                     json={"reply_style": "normal", "actor_agent_id": human["agent_id"]})
    r = await row()
    assert r["reply_style"] == "normal" and r["reply_style_override"] == "normal"


# ------------------------------------------------------------------ lengths (thread only)

LENGTH_MARKERS = {
    "one_sentence": "Answer in one short, complete sentence.",
    "few_lines": "Answer in one paragraph of 1 to 4 lines.",
    "expand": "Give a full, elaborated explanation.",
}
MIGRATIONS = Path(__file__).resolve().parents[1] / "orcha-cli" / "orcha_cli" / "templates" / "migrations"


@pytest.mark.parametrize("length", LENGTH_STYLES)
async def test_thread_takes_a_length_and_the_project_refuses_it(client, container, make_agent, make_task, db, length):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    who = {"actor_agent_id": human["agent_id"]}
    task = await make_task("t", "dod")
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])
    await client.put(f"/api/containers/{cid}/reply-style", json={"reply_style": "caveman", **who})

    for kind, table, tid in (("task", "tasks", task["id"]), ("conversation", "conversations", conv)):
        url = f"/api/{table}/{tid}/reply-style"
        r = await client.put(url, json={"reply_style": length, **who})
        assert r.status_code == 200, r.text
        assert r.json() == {"thread_kind": kind, "thread_id": tid, "container_id": cid,
                            "override": length, "project_reply_style": "caveman",
                            "effective_reply_style": length}
        assert (await client.get(url)).json()["effective_reply_style"] == length
        assert db.execute(f"SELECT reply_style FROM {table} WHERE id=%s", (tid,))[0]["reply_style"] == length
        # "Project default" (null) removes it: the thread follows the project again
        r = await client.put(url, json={"reply_style": None, **who})
        assert r.json()["override"] is None and r.json()["effective_reply_style"] == "caveman"
        assert db.execute(f"SELECT reply_style FROM {table} WHERE id=%s", (tid,))[0]["reply_style"] is None

    # a length is never a project setting: refused, and the setting stays as it was
    url = f"/api/containers/{cid}/reply-style"
    r = await client.put(url, json={"reply_style": length, **who})
    assert r.status_code == 400 and "not the project setting" in r.json()["detail"]
    assert (await client.get(url)).json()["reply_style"] == "caveman"


async def test_unknown_values_are_refused_with_400_everywhere(client, container, make_agent, make_task):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    who = {"actor_agent_id": human["agent_id"]}
    task = await make_task("t", "dod")
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])
    for url in (f"/api/containers/{cid}/reply-style", f"/api/tasks/{task['id']}/reply-style",
                f"/api/conversations/{conv}/reply-style"):
        for bad in ("pirate", "", "One sentence", "ONE_SENTENCE"):
            r = await client.put(url, json={"reply_style": bad, **who})
            assert r.status_code == 400 and "Allowed:" in r.json()["detail"], (url, bad, r.text)
    assert (await client.get(f"/api/tasks/{task['id']}/reply-style")).json()["override"] is None


async def test_protocol_and_active_chats_carry_a_length(client, container, make_agent, make_task):
    cid = container["id"]
    human = await make_agent("operator", kind="human")
    ai = await make_agent("builder")
    who = {"actor_agent_id": human["agent_id"]}
    task = await make_task("t", "dod", assignee_alias="builder")
    conv = await _conversation(client, ai["agent_id"], human["agent_id"])
    await client.put(f"/api/containers/{cid}/reply-style", json={"reply_style": "asd_ste100", **who})
    await client.put(f"/api/tasks/{task['id']}/reply-style", json={"reply_style": "expand", **who})
    await client.put(f"/api/conversations/{conv}/reply-style", json={"reply_style": "one_sentence", **who})
    proto = (await client.get(f"/api/agents/{ai['agent_id']}/protocol?task_id={task['id']}")).json()
    assert proto["reply_style"] == {"project": "asd_ste100", "task": "expand", "conversation": "one_sentence"}

    rows = (await client.get(f"/api/containers/{cid}/active-conversations")).json()
    rows = rows.get("conversations", rows) if isinstance(rows, dict) else rows
    row = next(r for r in rows if r["conversation_id"] == conv)
    assert (row["reply_style"], row["reply_style_override"], row["project_reply_style"]) == (
        "one_sentence", "one_sentence", "asd_ste100")
    assert chat_reply_style(row) == "one_sentence+asd_ste100"


async def test_openapi_shows_the_lengths_on_threads_only(client):
    schemas = (await client.get("/openapi.json")).json()["components"]["schemas"]
    six = ["normal", "caveman", "asd_ste100", "one_sentence", "few_lines", "expand"]
    three = six[:3]

    def enum(model, field):
        prop = schemas[model]["properties"][field]
        return prop.get("enum") or next(o["enum"] for o in prop["anyOf"] if "enum" in o)

    assert enum("ThreadReplyStyleUpdate", "reply_style") == six
    assert enum("ThreadReplyStyle", "override") == six
    assert enum("ThreadReplyStyle", "effective_reply_style") == six
    assert enum("ThreadReplyStyle", "project_reply_style") == three
    assert enum("ProjectReplyStyleUpdate", "reply_style") == three
    assert enum("ProjectReplyStyle", "reply_style") == three


@pytest.mark.parametrize("length", LENGTH_STYLES)
def test_length_section_text_and_fixed_rules(length):
    section = reply_style_section(length)
    assert section == length_section(length, "normal") and LENGTH_MARKERS[length] in section
    assert sum(marker in section for marker in LENGTH_MARKERS.values()) == 1
    # only conversation replies and task-thread posts; the rest is written in full
    assert "Applies only to your conversation replies and task-thread posts on this thread." in section
    assert "Not covered by the length: plans, verification and needs-verification requests" in section
    # exact content stays exact and complete, whatever the length
    assert "code, commands, error text, file paths, quotes" in section
    assert "never counts toward the length and is never cut to fit it" in section
    # GitHub posts and agent-to-agent messages stay Normal
    assert "GitHub posts" in section and "messages to other agents" in section
    # "elaborate" gets one full reply; Expand is already full, so it has no such rule
    assert ("elaborate, explain more" in section) is (length != "expand")


def test_length_leaves_plans_and_requests_in_the_project_style():
    normal = length_section("one_sentence", "normal")
    assert "in normal prose" in normal and "Caveman" not in normal and "ASD-STE100" not in normal
    caveman = length_section("one_sentence", "caveman")
    assert "the project's style, Caveman" in caveman
    assert "never write a plan" in caveman and "Write plans in ASD-STE100" in caveman
    ste = length_section("few_lines", "asd_ste100")
    assert "the project's style, ASD-STE100" in ste and "Caveman" not in ste
    # an unknown or length-valued project falls back to Normal
    assert length_section("expand", "expand") == length_section("expand", "pirate") == length_section("expand")


@pytest.mark.parametrize("length", LENGTH_STYLES)
def test_length_keeps_every_asd_ste100_rule_for_plans_and_requests(length):
    """A length never shortens the project's ASD-STE100 rules: each rule of the project
    section is in the length section too, word for word."""
    section = length_section(length, "asd_ste100")
    rules = notifier_reply_style._STE_RULES.split("\n")
    assert len(rules) >= 5
    for rule in rules:
        assert rule in section and rule in reply_style_section("asd_ste100")
    assert "20 words or fewer per step." in section


def test_length_is_picked_by_lane_and_never_from_the_project():
    block = {"project": "caveman", "task": "one_sentence", "conversation": "expand"}
    assert resolve_reply_style(block, "work") == "one_sentence"
    assert resolve_reply_style(block, "conversation") == "expand"
    # a task's length never leaks into the chat lane, and vice versa
    assert resolve_reply_style({"project": "caveman", "task": "few_lines"}, "conversation") == "caveman"
    assert resolve_reply_style({"project": "caveman", "conversation": "few_lines"}, "work") == "caveman"
    # a length stored as a project value is ignored
    assert resolve_reply_style({"project": "expand"}, "work") == "normal"

    work = notifier.format_persona(PERSONA, None, {"reply_style": block}, lane="work")
    assert length_section("one_sentence", "caveman") in work and CAVEMAN_SECTION not in work
    assert LENGTH_MARKERS["expand"] not in work
    guard = work.index("Talking to humans")
    assert guard < work.index("## Reply length: One sentence") < work.index("Multi-human steering")
    conv = notifier.format_persona(PERSONA, None, {"reply_style": block}, lane="conversation")
    assert length_section("expand", "caveman") in conv and LENGTH_MARKERS["one_sentence"] not in conv


def test_chat_style_token_and_the_running_chat_note():
    assert chat_reply_style({"reply_style": "caveman", "project_reply_style": "caveman"}) == "caveman"
    assert chat_reply_style({"reply_style": "few_lines", "project_reply_style": "caveman"}) == "few_lines+caveman"
    assert chat_reply_style({"reply_style": "few_lines"}) == "few_lines+normal"
    assert chat_reply_style({}) is None and chat_reply_style({"reply_style": "loud"}) is None
    # changed to a length mid-chat: its full rules ride on the next turn
    note = turn_style_note("few_lines+caveman", delivered="caveman")
    assert note == "[reply style for this conversation]\n" + length_section("few_lines", "caveman")
    # same length, same project: nothing; the project changed under it: the rules are sent again
    assert turn_style_note("few_lines+caveman", delivered="few_lines+caveman") is None
    assert length_section("few_lines", "normal") in turn_style_note("few_lines+normal", delivered="few_lines+caveman")
    # back to Normal after a length: the reset note; garbage tokens add nothing
    assert turn_style_note("normal", delivered="expand+normal") == NORMAL_TURN_NOTE
    assert turn_style_note("expand+pirate") is None and turn_style_note("caveman+normal") is None


def test_claude_chat_gets_a_length_on_the_next_turn_and_drops_it_after(monkeypatch, tmp_path):
    say, spawned = _claude_chat(monkeypatch, tmp_path, style="caveman")
    assert say(1, "one", "caveman", project="caveman") == notifier._wrap_conversation_turn("one")
    second = say(2, "two", "one_sentence", override="one_sentence", project="caveman")
    assert length_section("one_sentence", "caveman") in second and second.endswith("two")
    assert say(3, "three", "one_sentence", override="one_sentence",
               project="caveman") == notifier._wrap_conversation_turn("three")
    assert length_section("expand", "caveman") in say(4, "four", "expand", override="expand", project="caveman")
    fifth = say(5, "five", "caveman", project="caveman")          # "Project default" again
    assert CAVEMAN_SECTION in fifth and "## Reply length" not in fifth
    assert len(spawned) == 1                                      # one live session throughout


def test_resumed_codex_chat_gets_a_length_and_drops_it_after(monkeypatch, tmp_path):
    _codex_turn(monkeypatch, tmp_path, reply_style="normal", project_reply_style="normal")
    prompt, kw = _codex_turn(monkeypatch, tmp_path, reply_style="few_lines", project_reply_style="normal")
    assert kw["resume_session_id"] and length_section("few_lines", "normal") in prompt
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="few_lines", project_reply_style="normal")
    assert "## Reply length" not in prompt                         # already has it
    prompt, _ = _codex_turn(monkeypatch, tmp_path, reply_style="normal", project_reply_style="normal")
    assert NORMAL_TURN_NOTE in prompt and "## Reply length" not in prompt


def test_sqlite_upgrade_keeps_overrides_and_takes_the_lengths():
    """033 state (three values) -> 034: the stored overrides survive, the lengths are accepted on
    threads, unknown values are still refused, and the project column keeps its three values."""
    db = sqlite3.connect(":memory:")
    db.executescript(
        "CREATE TABLE schema_migrations (version TEXT PRIMARY KEY);"
        "CREATE TABLE containers (id TEXT PRIMARY KEY);"
        "CREATE TABLE conversations (id TEXT PRIMARY KEY, title TEXT);"
        "CREATE TABLE tasks (id TEXT PRIMARY KEY, title TEXT);"
        "CREATE TABLE task_messages (id TEXT PRIMARY KEY, task_id TEXT REFERENCES tasks(id));")
    db.executescript((MIGRATIONS / "sqlite" / "033_reply_style.sql").read_text())
    db.executescript(
        "INSERT INTO containers (id) VALUES ('c1');"
        "INSERT INTO tasks (id, title, reply_style) VALUES ('t1','a','caveman'), ('t2','b',NULL), ('t3','c','normal');"
        "INSERT INTO task_messages (id, task_id) VALUES ('m1','t1');"
        "INSERT INTO conversations (id, title, reply_style) VALUES ('v1','a','asd_ste100'), ('v2','b',NULL);")
    db.executescript("PRAGMA foreign_keys=ON;" + (MIGRATIONS / "sqlite" / "034_reply_style_lengths.sql").read_text())

    assert db.execute("SELECT id, title, reply_style FROM tasks ORDER BY id").fetchall() == [
        ("t1", "a", "caveman"), ("t2", "b", None), ("t3", "c", "normal")]
    assert db.execute("SELECT id, title, reply_style FROM conversations ORDER BY id").fetchall() == [
        ("v1", "a", "asd_ste100"), ("v2", "b", None)]
    assert db.execute("PRAGMA foreign_key_check").fetchall() == []
    assert db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
    for table in ("tasks", "conversations"):
        cols = [r[1] for r in db.execute(f"PRAGMA table_info({table})")]
        assert cols.count("reply_style") == 1 and "reply_style_next" not in cols
        for length in LENGTH_STYLES:
            db.execute(f"UPDATE {table} SET reply_style=?", (length,))
        with pytest.raises(sqlite3.IntegrityError):
            db.execute(f"UPDATE {table} SET reply_style='pirate'")
    with pytest.raises(sqlite3.IntegrityError):
        db.execute("UPDATE containers SET reply_style='one_sentence'")
    assert {v for (v,) in db.execute("SELECT version FROM schema_migrations")} >= {
        "034_reply_style_lengths.sql", "104_reply_style_lengths.sql"}


def test_postgres_twin_widens_only_the_thread_constraints():
    sql = (MIGRATIONS / "104_reply_style_lengths.sql").read_text()
    body = "\n".join(line for line in sql.splitlines() if not line.startswith("--"))
    for table in ("conversations", "tasks"):
        assert f"ALTER TABLE {table} DROP CONSTRAINT IF EXISTS {table}_reply_style_check;" in body
        assert f"ALTER TABLE {table} ADD CONSTRAINT {table}_reply_style_check" in body
    assert body.count("'normal','caveman','asd_ste100','one_sentence','few_lines','expand'") == 2
    assert "containers" not in body

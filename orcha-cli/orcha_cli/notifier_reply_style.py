"""Reply style: the project's chosen writing style for every message an agent sends a person.

One choice per project (Project settings): ``normal`` (default), ``caveman`` or ``asd_ste100``.
A conversation or a task thread can override it (the composer chip); the override wins for that
thread only. The server sends the three values with the task protocol on every wake
(``GET /api/agents/{aid}/protocol`` → ``reply_style``), so a change applies on the next wake.

A thread (never the project) can also pick a length: ``one_sentence``, ``few_lines`` or
``expand``. A length shapes only the conversation replies and task-thread posts of that thread.
Plans, verification requests and requests to people there keep the project's style, because a
person decides on them and a one-sentence plan cannot be approved.

Normal adds nothing to the prompt. The other styles add one section right after the
plain-language guardrail (notifier_persona.HUMAN_COMMS_GUARDRAIL). Each section carries the same
fixed rules: code, commands, errors, paths and quotes stay exact; "elaborate" gets one Normal
reply; GitHub posts and agent-to-agent messages stay Normal; plans never use Caveman (they fall
back to ASD-STE100, because a person approves plans and ambiguity there is costly).
"""

from __future__ import annotations

from typing import Optional

NORMAL = "normal"
CAVEMAN = "caveman"
ASD_STE100 = "asd_ste100"
ONE_SENTENCE = "one_sentence"
FEW_LINES = "few_lines"
EXPAND = "expand"
# What a project can be set to, and the thread-only length choices. A thread takes any of the six.
PROJECT_REPLY_STYLES = (NORMAL, CAVEMAN, ASD_STE100)
LENGTH_STYLES = (ONE_SENTENCE, FEW_LINES, EXPAND)
REPLY_STYLES = PROJECT_REPLY_STYLES + LENGTH_STYLES

_SCOPE = (
    "- Applies to every message you send a person: conversation replies, task-thread posts, "
    "plans, verification and needs-verification requests, and questions to people."
)
_EXACT = (
    "- Always exact, never shortened or reworded: code, commands, error text, file paths, "
    "quotes, names, numbers and links."
)
_ELABORATE = (
    "- One-reply override: when the person asks you to elaborate, explain more or give "
    "details, write that one reply in normal full prose. Return to this style on the next reply."
)
_OUT_OF_SCOPE = (
    "- Not covered (write these normally): GitHub posts (pull request bodies, issue comments, "
    "commit messages), because the public reads them, and messages to other agents."
)

_STE_RULES = (
    "- Active voice. One topic per sentence.\n"
    "- Descriptive sentences: 25 words or fewer.\n"
    "- Procedures: numbered commands, one instruction per step, 20 words or fewer per step.\n"
    "- One meaning per word. Use the same word for the same thing every time. Prefer simple, "
    "common words.\n"
    "- No filler, no idioms, no figures of speech."
)

CAVEMAN_SECTION = (
    "## Reply style: Caveman (project setting)\n"
    "Write terse. Drop articles, filler, pleasantries and hedging. Fragments OK. Keep technical "
    "words exact.\n"
    f"{_SCOPE}\n"
    "- Plans are the exception: never write a plan (a plan card or a plan sent for approval) in "
    "Caveman. Write plans in ASD-STE100 Simplified Technical English instead:\n"
    "  active voice; descriptive sentences of 25 words or fewer; steps as numbered commands, one "
    "instruction per step; one meaning per word; no filler.\n"
    f"{_EXACT}\n"
    f"{_ELABORATE}\n"
    f"{_OUT_OF_SCOPE}"
)

ASD_STE100_SECTION = (
    "## Reply style: ASD-STE100 Simplified Technical English (project setting)\n"
    "Write in ASD-STE100, the aerospace writing standard:\n"
    f"{_STE_RULES}\n"
    f"{_SCOPE}\n"
    f"{_EXACT}\n"
    f"{_ELABORATE}\n"
    f"{_OUT_OF_SCOPE}"
)

_SECTIONS = {CAVEMAN: CAVEMAN_SECTION, ASD_STE100: ASD_STE100_SECTION}

# ---- thread-only length choices -------------------------------------------------------------

_LENGTH_SCOPE = (
    "- Applies only to your conversation replies and task-thread posts on this thread."
)
_LENGTH_EXACT = (
    f"{_EXACT} Keep them complete: a code block, a command, error text, a path, a link or an "
    "id never counts toward the length and is never cut to fit it."
)
_LENGTH_HEAD = {
    ONE_SENTENCE: (
        "## Reply length: One sentence (this thread)\n"
        "Answer in one short, complete sentence. Lead with the answer. No lists, no headings, "
        "no preamble, no follow-up offer."
    ),
    FEW_LINES: (
        "## Reply length: A few lines (this thread)\n"
        "Answer in one paragraph of 1 to 4 lines. Lead with the answer. No lists, no headings."
    ),
    EXPAND: (
        "## Reply length: Expand (this thread)\n"
        "Give a full, elaborated explanation. Put the answer first, then the reasons, the steps "
        "and examples. Use headings or lists when they help the reader."
    ),
}
# What the length does not cover, by the project's style. Caveman never writes plans (they use
# ASD-STE100), exactly as in CAVEMAN_SECTION.
_LENGTH_REST = {
    NORMAL: (
        "- Not covered by the length: plans, verification and needs-verification requests, and "
        "requests you send to a person. Write those in full, in normal prose."
    ),
    CAVEMAN: (
        "- Not covered by the length: plans, verification and needs-verification requests, and "
        "requests you send to a person. Write those in full, in the project's style, Caveman: "
        "terse, no articles, filler, pleasantries or hedging, fragments OK, technical words "
        "exact.\n"
        "- Plans are the exception: never write a plan (a plan card or a plan sent for approval) "
        "in Caveman. Write plans in ASD-STE100 Simplified Technical English instead:\n"
        "  active voice; descriptive sentences of 25 words or fewer; steps as numbered commands, "
        "one instruction per step; one meaning per word; no filler."
    ),
    ASD_STE100: (
        "- Not covered by the length: plans, verification and needs-verification requests, and "
        "requests you send to a person. Write those in full, in the project's style, ASD-STE100 "
        "Simplified Technical English, the aerospace writing standard:\n"
        # The same rules as ASD_STE100_SECTION, complete: a length never shortens them.
        + "\n".join("  " + rule for rule in _STE_RULES.split("\n"))
    ),
}


def length_section(style: str, project: Optional[str] = None) -> str:
    """The prompt section for a thread's length choice. ``project`` is the project's style: it
    still governs what the length does not cover (plans, verification requests, requests to
    people). Expand needs no "elaborate" rule."""
    project = project if project in PROJECT_REPLY_STYLES else NORMAL
    lines = [_LENGTH_HEAD[style], _LENGTH_SCOPE, _LENGTH_REST[project], _LENGTH_EXACT]
    if style != EXPAND:
        lines.append(_ELABORATE)
    lines.append(_OUT_OF_SCOPE)
    return "\n".join(lines)


def _valid(value: object) -> Optional[str]:
    return value if isinstance(value, str) and value in REPLY_STYLES else None


def _valid_project(value: object) -> Optional[str]:
    return value if isinstance(value, str) and value in PROJECT_REPLY_STYLES else None


# A chat's style travels as one token: the style itself, or ``<length>+<project style>`` for a
# length choice (its rules name the project's style, so a project change must be re-sent too).
def style_token(style: object, project: object = None) -> Optional[str]:
    """The token for ``style`` on a thread whose project style is ``project``; None if unknown."""
    style = _valid(style)
    if style in LENGTH_STYLES:
        return f"{style}+{_valid_project(project) or NORMAL}"
    return style


def _split_token(token: object) -> tuple:
    """``(style, project)`` for a token (``project`` only set for a length); ``(None, None)``
    when it is not one we know."""
    if not isinstance(token, str):
        return None, None
    style, sep, project = token.partition("+")
    if sep:
        if style in LENGTH_STYLES and project in PROJECT_REPLY_STYLES:
            return style, project
        return None, None
    return _valid(style), None


def _valid_token(token: object) -> Optional[str]:
    style, project = _split_token(token)
    return style_token(style, project) if style else None


def chat_reply_style(candidate: Optional[dict]) -> Optional[str]:
    """The style token of a pending chat (a row of the active-conversations route): its
    ``reply_style`` (override, else project), joined with ``project_reply_style`` for a length
    choice. None when the server sent no style (an older server)."""
    row = candidate if isinstance(candidate, dict) else {}
    return style_token(row.get("reply_style"), row.get("project_reply_style"))


def resolve_reply_style(reply_style: Optional[dict], lane: str = "work") -> str:
    """Pick the style for this wake from the protocol's ``reply_style`` block.

    ``reply_style`` is ``{"project": ..., "task": ..., "conversation": ...}`` (any may be
    missing or null). A thread override beats the project setting: the conversation's on the
    conversation lane, the task's on any other lane. Unknown values are ignored, and anything
    missing falls back to ``normal``.
    """
    block = reply_style if isinstance(reply_style, dict) else {}
    thread_key = "conversation" if lane == "conversation" else "task"
    # A length choice is thread-only: as a project value it is ignored.
    return _valid(block.get(thread_key)) or _valid_project(block.get("project")) or NORMAL


def resolve_project_style(reply_style: Optional[dict]) -> str:
    """The project's own style from the protocol's ``reply_style`` block (``normal`` if missing
    or unknown). A thread's length choice needs it for what the length does not cover."""
    block = reply_style if isinstance(reply_style, dict) else {}
    return _valid_project(block.get("project")) or NORMAL


def reply_style_section(style: Optional[str], project: Optional[str] = None) -> Optional[str]:
    """The prompt section for ``style``; ``None`` for Normal (or anything unknown). ``style``
    may be a chat token (``style_token``); ``project`` is the project's style, used by a length
    choice only."""
    name, token_project = _split_token(style)
    if name in LENGTH_STYLES:
        return length_section(name, token_project or project)
    return _SECTIONS.get(name or NORMAL)


NORMAL_TURN_NOTE = (
    "[reply style for this conversation] Normal: write normally and ignore any \"Reply style\" "
    "rules given earlier in this session."
)

# The style each chat session is known to be writing in, by conversation id: what its boot
# prompt carried (cold start), then whatever the last fed turn delivered. It lives as long as the
# notifier process; after a restart, or for a session resumed from before it, the style is
# unknown and the next turn states it outright (see turn_style_note).
_DELIVERED: dict = {}


def delivered_style(conv_id: Optional[str]) -> Optional[str]:
    """The style chat ``conv_id`` last received, or ``None`` when unknown."""
    return _DELIVERED.get(conv_id) if conv_id else None


def remember_delivered(conv_id: Optional[str], style: Optional[str]) -> None:
    """Record that chat ``conv_id`` now writes in ``style`` (a boot prompt or a fed turn carried
    it). No style info (an older server) forgets the entry, so nothing stale is trusted later."""
    if not conv_id:
        return
    style = _valid_token(style)
    if style is None:
        _DELIVERED.pop(conv_id, None)
    else:
        _DELIVERED[conv_id] = style


def forget_delivered(conv_id: Optional[str]) -> None:
    """Mark chat ``conv_id``'s style as unknown, so its next turn states the current style."""
    if conv_id:
        _DELIVERED.pop(conv_id, None)


def turn_style_note(style: Optional[str], *, delivered: Optional[str] = None) -> Optional[str]:
    """What a fed chat turn carries so a mid-chat style change takes effect.

    A running (or resumed) chat session keeps the prompt it booted with, so the composer chip /
    project setting has to ride on the fed turn itself. ``style`` is the conversation's current
    style token (``chat_reply_style``; None from an older server: add nothing). ``delivered`` is the style the session last
    received (remembered per conversation; None when unknown, e.g. after a notifier restart).

    - Same as the last delivered style: nothing (the session already has those rules).
    - Another non-Normal style: that style's full rules.
    - Normal after another style, or when the last style is unknown: a one-line note to drop any
      earlier style rules. Once delivered, later Normal turns add nothing.
    """
    style = _valid_token(style)
    if style is None:
        return None
    if style == _valid_token(delivered):
        return None
    if style != NORMAL:
        return f"[reply style for this conversation]\n{reply_style_section(style)}"
    return NORMAL_TURN_NOTE

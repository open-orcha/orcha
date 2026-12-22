"""Agent instructions for a project with Autonomy ON and for a task that runs by itself (server: portal_backend/hands_free.py).

The server sends `hands_free` on GET /api/agents/{aid}/protocol only when the project setting is ON or
the resolved task runs by itself. Without it every function here returns None and the prompts stay
exactly as they are for every other project.
"""

from __future__ import annotations

from typing import Optional

_GOOD_TASK = (
    "A task you create, for yourself or for another agent, must let its agent finish and prove the work with no "
    "person in between:\n"
    "- Description: the person's request in their own words first, then the context the agent needs.\n"
    "- Definition of done: one line for each result. Each line names something a tester can see or measure "
    "(a file, a screen, a command and its output, a number). No line says only \"works\", \"is good\" or \"is tested\".\n"
    "- Verification steps, inside the definition of done: for each line, the exact step that proves it and the "
    "result to expect. Write the result, its step and the expected result together on that one line: QA judges every line "
    "by itself.\n"
    "- Keep every part of the request. Never leave out, weaken or add a goal.\n"
    "- Send your run token with the call that creates it (header X-Orcha-Run-Token: $ORCHA_RUN_TOKEN). The server then "
    "keeps the person's own words with the task.\n"
    "- A person has to have asked for it. The server finds their words by your run. When your run is on no task, or a person "
    "asked for this in a request that is not part of your task, add "
    "\"for_request_id\": the request that a person sent you or answered (on a request to another agent: "
    "\"parent_request_id\"). No person asked: ask one first."
)

CHAT_SECTION = (
    "## This project runs by itself (Autonomy ON, Send to QA ON)\n"
    "A task you create here goes from the person's request to completion with no person in between: the agent approves "
    "its own plan, QA tests the finished work, and the task completes when QA passes every line. So the request must be "
    "clear BEFORE you create the task.\n"
    "- Clear enough to write a concrete definition of done and its verification steps: ask nothing. Create the task now.\n"
    "- Not clear enough: ask first, here in this chat, and create no task yet. Ask only what changes the result, in "
    "one message, with your suggested answer for each question. At most 5 questions in total for one request. After the "
    "answers, create the task. If something is still open, choose the most sensible answer and write it in the "
    "description as an assumption.\n"
    "- Never ask for approval of a plan, of the finished work, or to send work to QA.\n"
    f"{_GOOD_TASK}\n"
    "- When the person says something here about a task that is already running, it is an instruction for that task. Bring "
    "their words to it at once: POST /api/tasks/<task-id>/intents with your run token and "
    "{\"agent_id\": \"<you>\", \"turn_id\": \"<id of their chat turn>\"} (turn ids: GET /api/conversations/<id>/turns). "
    "This wakes the task's agent. Then tell the person you passed it on."
)

WORK_SECTION = (
    "## This project runs by itself (Autonomy ON, Send to QA ON)\n"
    f"{_GOOD_TASK}\n"
    "- Do not ask a person for approval of a plan or of finished work, and do not ask a person to send work to QA."
)

#: For a run on a task with Autonomy OFF: only the new tasks it creates run by themselves.
NEW_TASKS_SECTION = (
    "## New tasks in this project run by themselves (Autonomy ON, Send to QA ON)\n"
    "This is about tasks you create. The task you work on now has Autonomy OFF: its own approval rules stay as they are.\n"
    f"{_GOOD_TASK}"
)

#: For a task that runs by itself in a project with Autonomy OFF: its helpers do too, other new tasks do not.
HELPERS_SECTION = (
    "## Helpers of this task run by themselves too\n"
    "The project's own Autonomy is OFF. A helper of this task still gets Autonomy ON and Send to QA ON from it.\n"
    f"{_GOOD_TASK}"
)


def task_section(info: dict) -> str:
    tid = info.get("task_id") or "<task-id>"
    base = f"/api/tasks/{tid}"
    lines = [
        "## This task runs by itself: from the request to completion with no person in between",
        "These rules replace every older line that tells you to stop for a person's approval or verification (\"never "
        "self-certify\", \"stop at needs_verification\", \"ask before you change the definition of done\"). Every POST and PUT "
        "below needs your run token (X-Orcha-Run-Token: $ORCHA_RUN_TOKEN) and your \"agent_id\".",
        "1. Plan: post it on the thread and start. It approves itself. Do not wait.",
        "2. Work until every line of the definition of done is met, then run its verification steps yourself and keep the "
        "real output. Do not finish on a line you did not check.",
        f"3. Finish: POST {base}/done with \"result\" (what you made, where it is, how to run it, the output of each "
        "verification step), \"qa_minutes\" and \"qa_minutes_why\". Work the estimate out: time to start the work, plus "
        "time for each line, plus time to write the evidence down. QA gets that time, and the same time again up to 3 times.",
        "4. QA tests it next. A pass on every line completes the task. A failure comes back to you with what QA saw: fix "
        "the cause and finish again.",
        "5. The person can steer at any time, on the thread or in chat, and their words outrank your plan. Read each message, "
        f"act on it, then POST {base}/intents/<message-id>/handled with \"note\" (add \"reopen\": true if the work is already "
        "with QA and has to change). The task cannot finish while one message is not handled.",
        f"6. When a person's words change what done means: PUT {base}/definition-of-done with \"definition_of_done\", \"reason\" "
        "and \"intent_id\" (their message). Do not ask first when the change fits what they want. Never remove or weaken "
        "something they asked for, unless they changed it. QA checks the work against their own words, and their words win.",
        f"7. A separate part of the work can go to a helper: create a task with \"helper_for_task_id\": \"{tid}\" and assign it. "
        "This task then waits for it: stop your run, and you are woken when the helper ends. Read its result and change your "
        "own work if it needs it. If it was cancelled, replace it or do that part yourself.",
    ]
    level, used = int(info.get("helper_level") or 0), int(info.get("helpers_created") or 0)
    if level >= 2:
        lines[-1] = "7. This task is a level 2 helper: it cannot create helpers. Do all of it yourself."
    else:
        lines.append(f"   Helpers created so far: {used} of 10, finished and cancelled ones included. Prefer an agent that is free. "
                     f"If no suitable agent is free, POST {base}/agents creates one, up to the project's limit.")
    lines += [
        "8. Merge, publish, deploy and destructive actions still need a person's permission for that exact action, in this "
        f"task's text, on its thread or as an answer to your request. When you have it, record it with POST {base}/action-permissions "
        "(\"action\", \"detail\", and \"intent_id\" or \"request_id\") before you act. Without it, leave the action out and say so in "
        "the result. If the request cannot be met without it, ask the person with one request.",
        f"9. If the work cannot do what the person asked for: POST {base}/needs-person with \"reason\". Never finish with less.",
    ]
    words = info.get("intents") or []
    if words:
        lines.append("\nThe person's own words on this task (they win over everything else):")
        for w in words:
            state = "" if w.get("handled_at") else f" [NOT HANDLED, message id {w['id']}]"
            lines.append(f"- ({w['kind']}, id {w['id']}){state} {w['body']}")
    return "\n".join(lines)


def sections(protocol: Optional[dict], lane: str) -> list[str]:
    """The sections for this boot, or [] for every project and task without the setting."""
    info = (protocol or {}).get("hands_free")
    if not info:
        return []
    out = []
    if info.get("project_on"):
        approves = not info.get("has_task") or info.get("task") or info.get("task_autonomy_on")
        out.append(CHAT_SECTION if lane == "conversation" else WORK_SECTION if approves else NEW_TASKS_SECTION)
    if info.get("task") and lane != "conversation":
        if not info.get("project_on") and int(info.get("helper_level") or 0) < 2:
            out.append(HELPERS_SECTION)
        out.append(task_section(info))
    return out


def task_is_autonomous(protocol: Optional[dict]) -> bool:
    return bool(((protocol or {}).get("hands_free") or {}).get("task_autonomy_on"))


def steering(text: str, protocol: Optional[dict]) -> str:
    """The standing steering rules for a task that runs by itself, or for a project with Autonomy ON when
    no task is in play: a person's words come before the definition of done, and a change of done does
    not go through a person first. Every other task keeps the standing rules."""
    info = (protocol or {}).get("hands_free")
    if not info or (info.get("has_task") and not info.get("task")):
        return text
    text = text.replace("the task's definition-of-done outranks chat steering.",
                        "on a task that runs by itself, a person's messages outrank its definition-of-done.")
    return "\n".join(line for line in text.split("\n") if not line.startswith("- Chat guidance is advisory.")) + (
        "\n- What a person says in chat about a running task is an instruction for that task, the same as a message on its thread.")


AUTHORITY = (
    " THIS TASK RUNS BY ITSELF (autonomy revision {revision}): your own plan is approved when you post it, and your finished "
    "work completes when QA passes every line. Never ask a person to approve the plan, to verify the work or to send it to QA. "
    "A person's messages always outrank your plan: handle each one. Follow the section 'This task runs by itself' in your "
    "instructions. Dependencies, holds, scheduling and stop-work instructions still apply."
)

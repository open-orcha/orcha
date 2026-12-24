"""GH #421: fixed options for a worker woken by a saved `orcha job` result.

Before this, the woken worker got only "a command ended" and decided alone what to do
with a failed, stopped, timed-out or lost result. These are the options Kedar approved
on the GH #421 plan (task thread, 2026-11-30). Pure text, no command lines or log contents.
"""

from __future__ import annotations

_DEFAULT_RULE = (
    "Default: run a failed or stopped command again automatically one time only when it is a "
    "read-only check (tests, build, lint) and the cause is understood. For any other command, ask "
    "the task owner first. A partial result never counts as a pass."
)

_OPTIONS = {
    "completed": (
        "The command ran to its end and Orcha saved its result. Read the exit code first. "
        "Exit 0: apply the result and continue the task. Non-zero exit (for example, tests "
        "failed): (a) fix the cause and run the full command again; (b) run only the failed "
        "part again (for example `pytest --lf`); (c) report the failure on the task thread."
    ),
    "interrupted": (
        "The command stopped early (a human stop, a change to tracked project files, or a "
        "worker handover). Orcha saved a partial result. Options: (a) run the full command "
        "again; (b) run only the part that did not run; (c) use the partial result as "
        "information only, never as a pass."
    ),
    "exhausted": (
        "The command reached its time limit (--max-seconds, default two hours). Orcha saved a "
        "partial result. Options: (a) run it again with a longer --max-seconds; (b) split it into "
        "smaller commands; (c) run only the remaining part."
    ),
    "unknown": (
        "The supervisor stopped and saved no verified result, so the original launch stays "
        "fenced. Options: (a) check for side effects, then run it again under a new correction "
        "key; (b) when the side effects are not clear, ask the task owner before any rerun."
    ),
}


def completion_guidance(completion) -> str:
    """One short paragraph for the wake prompt; '' when there is no completion."""
    if not isinstance(completion, dict) or not completion.get("job_id"):
        return ""
    state = str(completion.get("outcome_state") or "").strip().lower()
    attempt = completion.get("outcome_attempt")
    head = f" [saved command result] Command {completion['job_id']} ended"
    head += f" with outcome '{state}'." if state else "."
    if isinstance(attempt, int) and attempt > 1:
        head += f" This is wake attempt {attempt} of 3; after the third, Orcha asks a person."
    body = _OPTIONS.get(state) or (
        "Run `orcha job status` to read the outcome, then use the matching options in the "
        "Long commands section."
    )
    return (
        f"{head} {body} {_DEFAULT_RULE} Record what you did with `orcha job result-handled`."
    )

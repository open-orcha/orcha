"""One-shot startup guidance with pointers only, never command/log contents."""

import json
from uuid import UUID

from .job_store import JobStore, JobStorageError, jobs_root


def startup_guidance(base_cwd, task_id):
    if not base_cwd or not task_id:
        return ''
    try:
        task_id = str(UUID(task_id))
    except (ValueError, TypeError, AttributeError):
        return ''
    command = f'orcha job --task {task_id}'
    pointers = []
    dispatch_pointer = None
    unavailable = False
    try:
        if jobs_root(base_cwd).exists():
            store = JobStore(base_cwd)
            dispatch = store.root / '.dispatch' / f'{task_id}.json'
            if dispatch.is_file():
                dispatch_pointer = str(dispatch)
            with store.locked():
                for job_id, record in store.entries():
                    if record is None:
                        unavailable = True
                        continue
                    if record.get('task_id') == task_id:
                        if str(UUID(record['job_id'])) != job_id:
                            raise JobStorageError('Managed command identity changed')
                        pointers.append({'job_id': job_id, 'record': str(store.root / job_id / 'record.json')})
    except (OSError, JobStorageError, KeyError, ValueError, TypeError):
        unavailable = True
    return (
        '\n\n## Long commands and saved work\n'
        f'Before launching a long test/build/foreground command, run `{command} status` to inspect '
        'existing reservations and saved results. Reuse the stable operation key when retrying '
        'or reconciling the same operation; a completed record cannot be relaunched. '
        'Never choose a new key to bypass a live, uncertain, interrupted or exhausted command. '
        'Check its private record and result before continuing; report an uncertain outcome '
        'and reconcile it before deciding whether a new command is necessary. '
        f'After an earlier worker ends, use `{command} recover <job-id>` to publish its verified '
        'saved result. Recovery never launches or takes control of a process; if the original '
        'supervisor is still finishing, retry recovery later. Missing or uncertain results remain fenced.\n'
        'A corrected read-only check can be a distinct operation within already-authorized work: '
        'first verify the original completed failure and termination, handle its exact outcome, '
        'and establish that the intended check did not run and no relevant side effects occurred. '
        'A failed exit alone is not that evidence. Verify the corrected executable, paths or setup '
        'before starting; save a stable corrective key and the original job reference in private '
        'progress, then supervise the correction normally. On restart, inspect and reuse that '
        'corrective key; do not allocate another correction just because delivery was repeated. '
        'Keep the original terminal record and result unchanged. No renewed human permission is '
        'needed solely for this correction within the approved scope. This does not authorize '
        'replay of successful or destructive work, budget resets, evasion of a stop/hold or lost '
        'authority, or overriding an explicit human restriction. If evidence or authority is '
        'unclear, reconcile it or request the precise missing decision.\n'
        f'Start with `{command} start --key <stable-operation-name> --purpose <brief-safe-description> '
        '-- <executable> <arguments>`. Commands must stay in the foreground and keep descendants '
        'in their process group. The child receives a restricted environment without Orcha/provider tokens. '
        'Declare relevant local ports and relative output paths with repeatable --port and --artifact options; '
        'these remain private recovery metadata and never upload files. '
        'This is supervision, not a security sandbox. A host command keeps running after this worker '
        'exits (no flag needed) and the task is woken with its saved result and logs when it finishes. '
        'It is stopped early only if tracked project files change while no worker or other managed command is on the checkout; '
        'logs, caches, temp files, build/test output, untracked files and declared --artifact paths '
        'do not count. A human stop, hold, cancellation or project pause also stops it.\n'
        'For a single-process read-only check on macOS, --isolate enforces no shared writes, '
        'network/IPC or subprocesses, with private output in ORCHA_JOB_SCRATCH. Only that contract '
        'can survive a planned handoff under its retained original supervisor. '
        f'Use `{command} adopt <job-id>` for a prepared surviving command; successful adoption '
        'requires positive old-worker exit and consumes its durable handoff limit. If the command '
        'has finished, use recover instead. A failed adoption never authorizes a new launch.\n'
        'The command\'s own --max-seconds budget (default two hours) is its only time limit; '
        'container commands still end with their container. '
        'Never start a long command in the background yourself (Claude run_in_background, a Codex '
        'background terminal, a Gemini background command, `&`, `nohup` or `setsid`): Orcha does not supervise it, stops it when this '
        'worker ends, saves no result and does not wake the task. Use start instead; `start` returns at once. '
        'When a command runs and you have nothing else to do, do not keep waiting until the runtime limit '
        '(that stop looks like a kill in run history). '
        f'Wait without a model session instead: use `{command} yield <job-id> --context-file <private-json-path>` '
        'with completed_steps and remaining_steps, then exit. Run history then shows "waiting for command" '
        'and the task wakes with the saved result when the command ends. New guidance still wakes the task. '
        'A successor inspects the existing command first and never relaunches or adopts it just to wait. '
        f'After applying a verified outcome, use `{command} result-handled <job-id> --revision <revision> '
        '--disposition applied --note <safe-explanation>`. Resolve missing evidence explicitly with '
        '--disposition uncertainty_resolved; that keeps the uncertain launch fenced. Reading status, '
        'delivery and clean worker exit do not handle a result.\n'
        f'While it runs, use `{command} wait <job-id> --seconds 100`. Claude: set the enclosing '
        'Bash timeout to at least 120000 milliseconds. Codex: use exec_command with yield_time_ms=1000; '
        'if it returns a session_id, poll that same session with write_stdin (yield_time_ms=50000). '
        'Do not start another wait while the first shell session is still active. Interrupted waits '
        'do not stop or relaunch the command. The CLI polls without model calls and returns guidance '
        'within a 15-second target when the local service is healthy. Do not post routine waiting messages.\n'
        'On every return, reread the full task scope/definition of done and inbox; respect owner/member '
        'precedence, holds, stops and approval gates. Apply or explain guidance before recording '
        f'`{command} handled <message-id> --outcome applied` (or `not_applicable --note <reason>`). '
        'Delivery is not handling. Use the message operation key for idempotent managed effects; '
        'an uncertain external effect must be reconciled, never blindly repeated.\n'
        f'At a preparation deadline, save completed_steps and remaining_steps using `{command} checkpoint '
        '<job-id> --context-file <private-json-path>`. Keep private records, logs, credentials and raw '
        'commands out of task posts, deliverables and Git. The supervisor saves mechanical evidence even '
        'if no reasoning checkpoint is supplied. Startup binding/limit publication can briefly be pending; '
        'retry the same operation after the service confirms this run. Never fall back to an unsupervised '
        'duplicate.\n'
        'Private recovery pointers (list may be truncated; status lists all task reservations): '
        + json.dumps(pointers[:20])
        + ('\nPrivate dispatch reference journal (replay the thread; these are not handled receipts): '
           + json.dumps(dispatch_pointer) if dispatch_pointer else '')
        + ('\nSome local evidence could not be read; preserve its launch fence and working directory.'
           if unavailable else '')
    )

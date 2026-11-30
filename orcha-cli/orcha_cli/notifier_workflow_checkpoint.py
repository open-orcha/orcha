"""Save workflow work and let its existing scheduler admit the replacement.

Activation gives the token only to the bootstrap. Commands stop before this
handoff; continuation uses the confirmed-exit schedule and durable launch count,
never the ordinary notifier's token-minting or immediate respawn path.
"""

import json

from . import notifier_managed_jobs, notifier_workflow
from . import notifier_background_survivors as bg


def checkpoint_and_continue(api_base, aid, worker, live_workers, quiet, services):
    if not (worker.get('respawn_ctx') or {}).get('task_id') or worker.get('sandbox_container_id'):
        worker['workflow_checkpoint_unsupported'] = True
        worker['respawns'] = services.HARD_CAP_RESPAWN_MAX
        return  # Remote workflow launch is not supported by spawn_headless.
    stopped = notifier_managed_jobs.prepare(
        api_base, worker, services, reason='checkpoint_transfer', stop=True)
    worker['bg_note_quiet'] = True  # GH #421 review round 11: checkpoint notes never wake
    cleaned = services._kill_worker(worker['proc'], graceful=True)
    worker['respawns'] = services.HARD_CAP_RESPAWN_MAX
    if not stopped or worker['proc'].poll() is None:
        return  # the exit path reads cleanup's evidence when it finalizes
    diff = services._capture_diff(worker.get('worktree') or worker.get('base_cwd'))
    reason = bg.forced_stop(api_base, worker, worker['proc'], services,
                            {'cause': 'managed_checkpoint'}, cleaned)
    if not services._finish_run(
            api_base, worker['run_id'], 'killed', worker['proc'].returncode,
            worker.get('log_path'), diff,
            kill_reason=json.dumps(reason)):
        # GH #421 review round 12: the evidence stays pending; the next exit pass saves it
        # under this stop's cause and retries the quiet note idempotently.
        return
    bg.saved(worker, worker['proc'])
    worker['workflow_checkpoint_finished'] = True
    # Confirmation schedules eligible work through the same holds, approval,
    # pending-request and durable attempt limits as other automatic continuation.
    # The ordinary completion path saves the worktree and retires this worker;
    # the later wake calls continue-reserve and launches the inert bootstrap.
    notifier_workflow.confirm_exit(api_base, aid, worker)

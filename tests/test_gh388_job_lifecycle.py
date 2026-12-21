"""Real supervisor, registry reconciliation and notifier admission seams."""

import asyncio
import hashlib
import json
import subprocess
import sys
import time
from types import SimpleNamespace

import httpx
import pytest

from orcha_cli.cli_job import start_job, yield_command, handle_result
from orcha_cli.job_api import JobAPI, JobAPIError
from orcha_cli.job_store import JobStore, read_json, atomic_json
from orcha_cli import notifier_job_monitors, notifier_managed_jobs
from test_gh312_managed_messages import managed
from test_gh312_managed_jobs import publish, reserve
from test_gh312_job_supervisor import service, eventually, running, result
from test_gh388_job_monitors import finish_worker, candidate, monitor_url, observation


@pytest.fixture
def transport():
    with httpx.Client(timeout=3) as client:
        def post(url, body):
            r = client.post(url,json=body)
            assert r.status_code in {200,201}, r.text
            return r.json()
        def get(url):
            r=client.get(url)
            assert r.status_code==200,r.text
            return r.json()
        yield SimpleNamespace(_post_json=post,_get_json=get)


@pytest.mark.skipif(sys.platform != 'darwin', reason='Continuation requires the enforced macOS contract')
@pytest.mark.parametrize('runtime',['claude','codex'])
async def test_yield_original_supervisor_survives_and_notifier_launches_once(
        client,managed,db,service,tmp_path,transport,monkeypatch,runtime):
    from orcha_cli import notifier, notifier_wake_worker
    await publish(client,managed,seconds=120)
    db.execute("UPDATE tasks SET autonomy='on' WHERE id=%s",(managed['tid'],))
    db.execute('UPDATE worker_runs SET runtime=%s WHERE run_id=%s',(runtime,managed['rid']))
    db.execute('UPDATE agents SET model=%s WHERE id=%s',
               ('gpt-6.3-astra' if runtime == 'codex' else 'claude-opus-5-6', managed['aid']))
    api=JobAPI(service[0],managed['token'],managed['tid'])
    store=JobStore(tmp_path)
    code="import os,time;from pathlib import Path;p=Path(os.environ['ORCHA_JOB_SCRATCH'])/'starts';p.write_text('once');time.sleep(3);print('private-result-marker')"
    jid=start_job(api,store,key='retained-original',purpose='Disposable isolated check',
        argv=[sys.executable,'-c',code],cwd=tmp_path,isolate=True,continue_after_exit=True)['job_id']
    try:
        await asyncio.to_thread(eventually,lambda:running(store,jid))
        await asyncio.to_thread(eventually,lambda:(store.job_directory(jid)/'scratch'/'starts').exists())
        before=store.read(jid)
        yield_command(api,store,jid,{'completed_steps':['Started the check.'],'remaining_steps':['Use the result.']})
        worker={'run_id':managed['rid'],'base_cwd':str(tmp_path),'run_token':managed['token']}
        assert await asyncio.to_thread(notifier_managed_jobs.prepare,service[0],worker,transport,
                                      reason='worker_exited',stop=True)
        assert not (store.job_directory(jid)/'daemon-stop.json').exists()
        await finish_worker(client,managed)
        assert not (await candidate(client,managed,db))['should_wake']
        saved=await asyncio.to_thread(eventually,lambda:result(store,jid),seconds=12)
        ended=time.monotonic()
        assert saved['exit_code']==0 and saved['owner_run_id']==managed['rid']
        assert store.read(jid)['supervisor']==before['supervisor']
        assert (store.job_directory(jid)/'scratch'/'starts').read_text()=='once'
        await asyncio.to_thread(eventually,lambda:db.execute('SELECT * FROM managed_job_outcomes'),seconds=8)
        c=await candidate(client,managed,db)
        assert c['should_wake'] and c['completion']
        assert 'private-result-marker' not in json.dumps(c)
        c['headless_cwd']=str(tmp_path)
        # Only the unavailable model executable is substituted. All claim,
        # token, startup, run-registration and fixed-limit calls remain real.
        spawned=[]
        def model_leaf(*args,**kwargs):
            assert kwargs['runtime']==runtime
            assert 'result-handled' in kwargs['system_prompt']
            p=subprocess.Popen([sys.executable,'-c','import time;time.sleep(.2)'])
            spawned.append(p)
            return True,'temporary model leaf',p
        monkeypatch.setattr(notifier,'spawn_headless',model_leaf)
        live={}
        launched=await asyncio.to_thread(notifier_wake_worker.spawn,service[0],c,prompt='Continue the saved task.',
            event='managed_command_completion',dry_run=False,quiet=True,lease_ttl=120,live_workers=live,services=notifier)
        assert launched and launched['sent']
        assert time.monotonic()-ended < 15  # eligible host, cooldown and idle gates zero
        assert (await asyncio.to_thread(notifier_wake_worker.spawn,service[0],c,prompt='Retry delivery.',
            event='managed_command_completion',dry_run=False,quiet=True,lease_ttl=120,live_workers=live,services=notifier)) is None
        assert len(spawned)==1
        successor=live[managed['aid']]
        successor_api=JobAPI(service[0],successor['run_token'],managed['tid'])
        outcomes=successor_api.request('job-outcomes/poll',{})['outcomes']
        assert len(outcomes)==1
        handle_result(successor_api,store,jid,outcomes[0]['revision'],'applied','Used the verified exit status.')
        assert not successor_api.request('job-outcomes/poll',{})['outcomes']
        spawned[0].wait(timeout=3)
        await finish_worker(client,{**managed,'rid':successor['run_id']})
        assert not (await candidate(client,managed,db))['completion']
    finally:
        # The original deadline is also finite; use the existing stop endpoint
        # for cleanup if an assertion interrupted the normal completion path.
        if not result(store,jid):
            before=store.read(jid)
            directory=store.job_directory(jid)
            atomic_json(directory/'daemon-stop.json',{'owner_run_id':before['owner_run_id'],'launch_nonce':before['launch_nonce'],'reason':'test_cleanup'})
            await asyncio.to_thread(eventually,lambda:result(store,jid),seconds=12)


async def test_registry_discovers_missing_record_and_retries_lost_publication(
        client,managed,db,service,tmp_path,transport,monkeypatch):
    await publish(client,managed)
    job=await reserve(client,managed)
    db.execute('UPDATE managed_jobs SET reserved_at=%s',(db.ago(30),))
    store=JobStore(tmp_path)
    cid=str(db.execute('SELECT container_id FROM agents WHERE id=%s',(managed['aid'],))[0]['container_id'])
    original=JobAPI.request
    lost=[False]
    def lose_reply(self,suffix,*args,**kwargs):
        response=original(self,suffix,*args,**kwargs)
        if suffix.endswith('/observe') and not lost[0]:
            lost[0]=True
            raise JobAPIError()
        return response
    monkeypatch.setattr(JobAPI,'request',lose_reply)
    await asyncio.to_thread(notifier_job_monitors.tick,service[0],cid,str(tmp_path),transport)
    assert len(db.execute('SELECT * FROM managed_job_outcomes'))==1
    pending=read_json(store.root/f".observation-{job['job_id']}.json")
    notifier_job_monitors._last_pass.clear()  # restarted daemon
    await asyncio.to_thread(notifier_job_monitors.tick,service[0],cid,str(tmp_path),transport)
    assert len(db.execute('SELECT * FROM managed_job_outcomes'))==1
    assert not (store.root/f".observation-{job['job_id']}.json").exists()
    operations=db.execute('SELECT * FROM managed_job_monitor_operations')
    assert len(operations)==1 and str(operations[0]['operation_id'])==pending['operation_id']
    with store.locked():
        assert store.retains_worktree(tmp_path)


async def test_workflow_completion_uses_automatic_limit_despite_system_events(client,monkeypatch):
    from test_workflow_continuation import setup, finish, due
    from test_workflow_local_launch import ann_candidate, notifier_launch
    from portal_backend.database import db_cursor
    from portal_backend import sql
    p,r=await setup(client)
    m={'rid':r['run_id'],'tid':p.tasks['design'],'aid':p.ann,'headers':{'X-Orcha-Run-Token':r['token']}}
    await publish(client,m)
    job=await reserve(client,m)
    await finish(p,r)
    response=await client.post(monitor_url(m,job,'observe'),json=observation(job))
    assert response.status_code==200,response.text
    due(p)
    with db_cursor() as (_,cur):
        cur.execute('UPDATE workflow_executions SET worker_stopped_at=%s WHERE run_id=%s',(sql.ago(130),r['run_id']))
    c=await ann_candidate(p,client)
    assert c['completion']
    response=await notifier_launch(client,c,monkeypatch)
    assert response.status_code==201,response.text
    replay=await notifier_launch(client,c,monkeypatch)
    assert replay.json()==response.json()
    from portal_backend.workflow_continuation import automatic_attempts
    with db_cursor() as (_,cur):
        assert automatic_attempts(cur,{'id':r['execution_id']})==1
        cur.execute('SELECT attempts FROM managed_job_outcomes')
        assert cur.fetchone()['attempts']==1


@pytest.mark.skipif(sys.platform != 'darwin', reason='Continuation requires the enforced macOS contract')
@pytest.mark.parametrize('runtime', ['claude', 'codex'])
async def test_stop_after_exit_reaches_retained_guard_and_preserves_result(
        client, managed, db, service, tmp_path, transport, make_agent, runtime):
    await publish(client, managed, seconds=30)
    db.execute('UPDATE worker_runs SET runtime=%s WHERE run_id=%s', (runtime, managed['rid']))
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path)
    jid = start_job(api, store, key='stop-retained-command', purpose='Disposable stop check',
        argv=[sys.executable, '-c', 'import time;time.sleep(20)'], cwd=tmp_path,
        isolate=True, continue_after_exit=True)['job_id']
    try:
        await asyncio.to_thread(eventually, lambda: running(store, jid))
        worker = {'run_id': managed['rid'], 'base_cwd': str(tmp_path), 'run_token': managed['token']}
        assert await asyncio.to_thread(notifier_managed_jobs.prepare, service[0], worker,
            transport, reason='worker_exited', stop=True)
        await finish_worker(client, managed)
        owner = (await make_agent('Stop owner', kind='human'))['agent_id']
        stopped = await client.post(f"/api/runs/{managed['rid']}/stop", json={'actor_agent_id': owner})
        assert stopped.status_code == 200 and stopped.json()['stop_requested'], stopped.text
        saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=12)
        assert saved['termination_verified'] and saved['exit_code'] != 0
        await asyncio.to_thread(eventually, lambda: db.execute('SELECT * FROM managed_job_outcomes'))
        assert db.execute('SELECT status FROM worker_runs')[0]['status'] == 'exited'
        assert not (await candidate(client, managed, db))['completion']
        assert db.execute('SELECT handled_at FROM managed_job_outcomes')[0]['handled_at'] is None
        with store.locked():
            assert store.retains_worktree(tmp_path)
    finally:
        if not result(store, jid):
            record = store.read(jid)
            atomic_json(store.job_directory(jid) / 'daemon-stop.json', {
                'owner_run_id': record['owner_run_id'], 'launch_nonce': record['launch_nonce'],
                'reason': 'test_cleanup'})
            await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=12)


async def test_yield_suppresses_direct_checkpoint_and_restart_recovery_but_keeps_guidance(
        client, managed, db, service, transport, make_agent):
    from orcha_cli.notifier_checkpoint import checkpoint_and_respawn
    await publish(client, managed)
    db.execute("UPDATE tasks SET autonomy='on' WHERE id=%s", (managed['tid'],))
    job = await reserve(client, managed, continuation_contract='readonly_single_process_v1',
        continue_after_exit=True, continuation_capability_digest=hashlib.sha256(b'a'*43).hexdigest())
    response = await client.post(monitor_url(managed, job, 'yield'), headers=managed['headers'],
        json={'context_digest': 'd'*64})
    assert response.status_code == 200, response.text
    killed = []
    transport._kill_worker = lambda proc, **kw: killed.append(proc)
    process = object()
    # No spawn/token methods are supplied: calling any replacement path fails.
    await asyncio.to_thread(checkpoint_and_respawn, service[0], managed['aid'],
        {'proc': process, 'run_id': managed['rid']}, {}, True, transport)
    assert killed == [process]
    response = await client.post(f"/api/runs/{managed['rid']}/finish", json={
        'status': 'killed', 'exit_code': -15, 'error': 'Recovered after notifier restart'})
    assert response.status_code == 200, response.text
    assert not db.execute("SELECT * FROM agent_events WHERE event_name='task_assigned' "
                         "AND payload->>'reason'='notifier_restart_recovery'")
    await client.post(f"/api/agents/{managed['aid']}/wake-ack", json={
        'run_id': managed['rid'], 'release_lease': True, 'lane': 'work', 'kind': 'released'})
    assert not (await candidate(client, managed, db))['should_wake']
    owner = (await make_agent('Guidance owner', kind='human'))['agent_id']
    response = await client.post(f"/api/tasks/{managed['tid']}/messages", json={
        'author_agent_id': owner, 'body': 'Please inspect the saved progress.'})
    assert response.status_code == 201, response.text
    wake = await candidate(client, managed, db)
    assert wake['should_wake'] and wake['context_task_id'] == managed['tid']
    assert len(db.execute('SELECT * FROM managed_jobs')) == 1
    assert len(db.execute('SELECT * FROM managed_job_waits')) == 1


async def test_handling_before_final_checkpoint_reply_does_not_mutate_controller_record(
        client, managed, db, service, tmp_path, monkeypatch):
    import threading
    from portal_backend.application import app
    await publish(client, managed, seconds=60)
    route = next(r for r in app.routes if getattr(r, 'path', '').endswith('/{jid}/checkpoint'))
    original = route.dependant.call
    committed, release = threading.Event(), threading.Event()

    def delay_terminal_reply(*args, **kwargs):
        response = original(*args, **kwargs)
        if kwargs['body'].state == 'completed':
            committed.set()
            release.wait(timeout=3)
        return response

    monkeypatch.setattr(route.dependant, 'call', delay_terminal_reply)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path)
    jid = start_job(api, store, key='handle-before-publication-reply', purpose='Disposable receipt race',
        argv=[sys.executable, '-c', 'import time;time.sleep(.2)'], cwd=tmp_path)['job_id']
    try:
        assert await asyncio.to_thread(committed.wait, 8)
        record = store.read(jid)
        outcome = api.request('job-outcomes/poll', {})['outcomes'][0]
        handle_result(api, store, jid, outcome['revision'], 'applied', 'Used the original result.')
        assert store.read(jid) == record
        assert store.result_handled(record)
    finally:
        release.set()
    await asyncio.to_thread(eventually, lambda: not (store.job_directory(jid)/'publication.json').exists())
    assert not any(read_json(p)['reason'] == 'supervisor_error'
                   for p in store.job_directory(jid).glob('checkpoint-*.json'))


def test_handled_result_keeps_checkout_until_saved_remaining_work_releases_it(tmp_path):
    from uuid import uuid4
    store = JobStore(tmp_path)
    jid, nonce, rid = (str(uuid4()) for _ in range(3))
    store.reserve(jid, dict(cwd=str(tmp_path), launch_nonce=nonce, owner_run_id=rid, task_id=str(uuid4()),
        status='completed', termination_verified=True, result_saved=True, monitor_enabled=True))
    directory = store.job_directory(jid)
    atomic_json(directory/'result.json', dict(job_id=jid, launch_nonce=nonce, owner_run_id=rid,
        termination_verified=True, status='completed', exit_code=0, signal=None))
    context = directory/'context.json'
    atomic_json(context, dict(completed_steps=['Read the test result.'],
        remaining_steps=['Continue using the ignored build artifacts in this original checkout.']))

    class SavedOutcome:  # Only the server acknowledgement is substituted.
        def request(self, suffix, body=None, method='POST', timeout=None):
            if suffix == 'managed-jobs':
                return {'jobs': [{'job_id': jid}]}
            return {'termination_verified': True, **body}

    def retained():
        with store.locked():
            return store.retains_worktree(tmp_path)

    handle_result(SavedOutcome(), store, jid, 1, 'applied', 'Used the verified result.')
    assert store.result_handled(store.read(jid))
    assert retained(), 'handling released a checkout still needed by saved remaining work'
    handle_result(SavedOutcome(), store, jid, 1, 'applied', 'Used the verified result.', release_checkout=True)
    assert not retained()
    # A later save of new remaining work is not covered by the earlier release.
    atomic_json(context, dict(completed_steps=[], remaining_steps=['Rebuild from the cached objects.']))
    assert retained()
    atomic_json(context, dict(completed_steps=['Done.'], remaining_steps=[]))
    assert not retained()
    context.write_text('{not json')
    assert retained()


@pytest.mark.skipif(sys.platform != 'darwin', reason='Adoption requires the enforced macOS contract')
async def test_registry_publishes_guard_result_after_committed_adoption_loses_controller(
        client, managed, service, tmp_path, db, transport, monkeypatch):
    import os
    import signal
    from fastapi import HTTPException
    from portal_backend.application import app
    from orcha_cli.job_identity import same_process
    from orcha_cli.job_store import JobStorageError
    from orcha_cli.job_transfer import transfer_command
    from test_gh312_job_transfer import observed
    from test_gh312_job_recovery import successor
    from test_gh388_job_monitors import finish_worker as finish
    await publish(client, managed, seconds=120)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path)
    jid = start_job(api, store, key='lost-controller', purpose='Adoption crash recovery', cwd=tmp_path,
                    argv=[sys.executable, '-c', 'import time;time.sleep(60)'], isolate=True)['job_id']
    try:
        await asyncio.to_thread(eventually, lambda: store.read(jid).get('transfer_socket'))
        await asyncio.to_thread(transfer_command, store, jid, 'prepare', api.token)
        new = await successor(client, managed)
        await observed(client, managed, db)
        route = next(r for r in app.routes if getattr(r, 'path', '').endswith('/transfer/adopt'))
        original = route.dependant.call

        def crash_after_commit(*args, **kwargs):
            original(*args, **kwargs)
            identity = store.read(jid)['supervisor']
            assert same_process(identity)
            os.kill(identity['pid'], signal.SIGKILL)
            raise HTTPException(503, 'Temporary test response loss')

        monkeypatch.setattr(route.dependant, 'call', crash_after_commit)
        with pytest.raises((JobStorageError, OSError)):
            await asyncio.to_thread(transfer_command, store, jid, 'adopt', new['token'])
        saved = await asyncio.to_thread(eventually, lambda: result(store, jid))
        assert saved['termination_verified'] and saved['owner_run_id'] == managed['rid']
        before = store.read(jid)
        assert before['owner_run_id'] == managed['rid']
        await finish(client, new)
        cid = str(db.execute('SELECT container_id FROM agents WHERE id=%s', (managed['aid'],))[0]['container_id'])
        notifier_job_monitors._last_pass.clear()
        await asyncio.to_thread(notifier_job_monitors.tick, service[0], cid, str(tmp_path), transport)
        outcomes = db.execute('SELECT * FROM managed_job_outcomes')
        assert outcomes and outcomes[-1]['termination_verified']
        digest = hashlib.sha256((store.job_directory(jid)/'result.json').read_bytes()).hexdigest()
        assert outcomes[-1]['result_digest'] == digest
        assert str(db.execute('SELECT owner_run_id FROM managed_jobs')[0]['owner_run_id']) == new['rid']
        assert store.read(jid) == before  # Nothing adopted, signalled or relaunched locally.
    finally:
        db.execute('UPDATE worker_runs SET stop_requested_at=%s', (db.ago(0),))
        await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=12)


def test_unverifiable_owner_change_publishes_actionable_uncertainty(tmp_path):
    from uuid import uuid4
    from orcha_cli.job_monitor import evidence
    store = JobStore(tmp_path)
    jid, nonce, tid, old, new = (str(uuid4()) for _ in range(5))
    store.reserve(jid, dict(cwd=str(tmp_path), launch_nonce=nonce, owner_run_id=old, task_id=tid,
        status='completed', termination_verified=True, result_saved=True, transfers_used=0, continuation=None))
    atomic_json(store.job_directory(jid)/'result.json', dict(job_id=jid, launch_nonce=nonce, owner_run_id=old,
        termination_verified=True, status='completed', exit_code=0, signal=None))
    job = dict(job_id=jid, task_id=tid, launch_nonce=nonce, owner_run_id=new, transfers_used=1,
               continuation_contract=None, reserved_at='2026-01-01T00:00:00+00:00')
    # Without the same-launch adoption receipt the saved result cannot be attributed.
    assert evidence(store, job) == dict(state='unknown', termination_verified=False, result_digest=None)
    store.update(jid, store.read(jid)['version'], {'launch_owner_run_id': old})
    assert evidence(store, job)['termination_verified']
    assert evidence(store, {**job, 'transfers_used': 0})['termination_verified'] is False


def tracked_checkout(root):
    """A real Git checkout with tracked source plus a tracked log folder."""
    def git(*args):
        subprocess.run(['git', '-C', str(root), *args], check=True, capture_output=True)
    root.mkdir()
    (root/'logs').mkdir()
    (root/'src.py').write_text('VALUE = 1\n')
    (root/'logs'/'run.log').write_text('old log\n')
    git('init', '-q')
    git('add', 'src.py', 'logs/run.log')
    git('-c', 'user.name=Orcha Test', '-c', 'user.email=test@example.invalid', 'commit', '-q', '-m', 'fixture')
    return root


async def continuing_without_worker(store, jid):
    """Wait until the supervisor runs on alone with its tracked-file baseline.

    Changes made before that baseline (while the worker may still have been on
    the checkout) are never blamed on the command.
    """
    from orcha_cli.job_store import read_json
    path = store.job_directory(jid)/'authority.json'
    await asyncio.to_thread(eventually, lambda: path.exists() and read_json(path).get('continuing_without_worker'))


async def exit_worker(client, managed, service, transport, reason):
    worker = {'run_id': managed['rid'], 'base_cwd': str(managed['checkout']), 'run_token': managed['token']}
    assert await asyncio.to_thread(notifier_managed_jobs.prepare, service[0], worker, transport,
                                   reason=reason, stop=True)
    await finish_worker(client, managed)


@pytest.mark.parametrize('reason', ['worker_exited', 'worker_completed', 'checkpoint_transfer'])
async def test_plain_test_command_keeps_running_after_worker_exit_and_wakes_with_log(
        client, managed, db, service, tmp_path, transport, monkeypatch, reason):
    """Kedar's case: an ordinary pytest/npm-test style run, started with no flags."""
    monkeypatch.setattr('orcha_cli.job_supervisor.FILE_CHECK_SECS', 0.3)
    await publish(client, managed, seconds=120)
    db.execute("UPDATE tasks SET autonomy='on' WHERE id=%s", (managed['tid'],))
    checkout = tracked_checkout(tmp_path/'repo')
    managed = {**managed, 'checkout': checkout}
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path/'repo')
    # Subprocesses, network-free test output, a tracked log rewrite, caches and
    # untracked files are all normal for a test run and must not stop it.
    code = ("import subprocess,sys,time;from pathlib import Path;"
            "subprocess.run([sys.executable,'-c','print(\"collected 3 items\")'],check=True);"
            "[time.sleep(.1) for _ in iter(lambda: Path('go').exists(), True)];"
            "Path('logs/run.log').write_text('new log\\n');"
            "Path('.pytest_cache').mkdir(exist_ok=True);Path('.pytest_cache/state').write_text('x');"
            "Path('report.xml').write_text('<testsuite/>');time.sleep(1.5);print('3 passed')")
    jid = start_job(api, store, key='unit-tests', purpose='Run the unit tests',
                    argv=[sys.executable, '-c', code], cwd=checkout)['job_id']
    await asyncio.to_thread(eventually, lambda: running(store, jid))
    await exit_worker(client, managed, service, transport, reason)
    assert not (store.job_directory(jid)/'daemon-stop.json').exists()
    await continuing_without_worker(store, jid)
    (checkout/'go').write_text('')
    saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=20)
    assert saved['status'] == 'completed' and saved['exit_code'] == 0, saved
    log = (store.job_directory(jid)/'stdout.log').read_text()
    assert 'collected 3 items' in log and '3 passed' in log
    monitor = db.execute('SELECT * FROM managed_job_monitors WHERE job_id=%s', (jid,))[0]
    assert not monitor['revoked_at'] and not monitor['stop_reason']
    await asyncio.to_thread(eventually, lambda: db.execute('SELECT * FROM managed_job_outcomes'), seconds=8)
    c = await candidate(client, managed, db)
    assert c['should_wake'] and c['completion'] and c['context_task_id'] == managed['tid']


async def test_command_that_changes_tracked_source_after_worker_exit_is_stopped(
        client, managed, db, service, tmp_path, transport, monkeypatch):
    monkeypatch.setattr('orcha_cli.job_supervisor.FILE_CHECK_SECS', 0.3)
    await publish(client, managed, seconds=120)
    db.execute("UPDATE tasks SET autonomy='on' WHERE id=%s", (managed['tid'],))
    checkout = tracked_checkout(tmp_path/'repo')
    managed = {**managed, 'checkout': checkout}
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path/'repo')
    code = ("import time;from pathlib import Path;"
            "[time.sleep(.1) for _ in iter(lambda: Path('go').exists(), True)];"
            "Path('src.py').write_text('VALUE = 2\\n');print('changed source',flush=True);time.sleep(60)")
    jid = start_job(api, store, key='rewrites-source', purpose='Rewrites a tracked file',
                    argv=[sys.executable, '-c', code], cwd=checkout)['job_id']
    process = await asyncio.to_thread(eventually, lambda: running(store, jid))
    await exit_worker(client, managed, service, transport, 'worker_exited')
    await continuing_without_worker(store, jid)
    (checkout/'go').write_text('')
    saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=20)
    assert saved['reason'] == 'project_files_changed' and saved['status'] == 'interrupted', saved
    assert saved['termination_verified']
    from orcha_cli.job_identity import same_process
    assert not same_process(process['process'])
    monitor = db.execute('SELECT * FROM managed_job_monitors WHERE job_id=%s', (jid,))[0]
    assert monitor['stop_reason'] == 'project_files_changed' and not monitor['suppress_wake']
    assert 'changed source' in (store.job_directory(jid)/'stdout.log').read_text()
    await asyncio.to_thread(eventually, lambda: db.execute('SELECT * FROM managed_job_outcomes'), seconds=8)
    c = await candidate(client, managed, db)
    assert c['should_wake'] and c['completion']  # The agent is still woken to read why.


@pytest.mark.parametrize('worker', ['exits_early', 'still_running_at_its_deadline'])
async def test_continuing_command_outlives_the_worker_deadline(
        client, managed, db, service, tmp_path, transport, monkeypatch, worker):
    """Review case: the worker's own limit never stops a command that may continue."""
    monkeypatch.setattr('orcha_cli.job_supervisor.FILE_CHECK_SECS', 0.3)
    await publish(client, managed, seconds=8)
    checkout = tracked_checkout(tmp_path/'repo')
    managed = {**managed, 'checkout': checkout}
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path/'repo')
    started = time.monotonic()
    code = "import time;time.sleep(11);print('long run finished',flush=True)"
    jid = start_job(api, store, key='long-tests', purpose='Run the long tests', max_seconds=30,
                    argv=[sys.executable, '-c', code], cwd=checkout)['job_id']
    await asyncio.to_thread(eventually, lambda: running(store, jid))
    if worker == 'exits_early':
        await exit_worker(client, managed, service, transport, 'worker_exited')
    saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=25)
    assert time.monotonic() - started > 10  # Past the 8-second worker limit.
    assert saved['status'] == 'completed' and saved['exit_code'] == 0, saved
    assert 'long run finished' in (store.job_directory(jid)/'stdout.log').read_text()
    monitor = db.execute('SELECT * FROM managed_job_monitors WHERE job_id=%s', (jid,))[0]
    assert not monitor['revoked_at'] and not monitor['stop_reason']


async def test_only_the_job_sharing_a_checkout_is_not_stopped_for_the_others_edit(
        client, managed, db, service, tmp_path, transport, monkeypatch):
    """Review case: two continued commands; one rewrites a tracked file.

    The writer cannot be told apart from its neighbour, so neither is blamed;
    the harmless test run completes normally.
    """
    monkeypatch.setattr('orcha_cli.job_supervisor.FILE_CHECK_SECS', 0.3)
    await publish(client, managed, seconds=120)
    checkout = tracked_checkout(tmp_path/'repo')
    managed = {**managed, 'checkout': checkout}
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    api = JobAPI(service[0], managed['token'], managed['tid'])
    store = JobStore(tmp_path/'repo')
    writer = ("import time;from pathlib import Path;"
              "[time.sleep(.1) for _ in iter(lambda: Path('go').exists(), True)];"
              "Path('src.py').write_text('VALUE = 2\\n');time.sleep(3)")
    tests = ("import time;from pathlib import Path;"
             "[time.sleep(.1) for _ in iter(lambda: Path('done').exists(), True)];print('3 passed')")
    writer_id = start_job(api, store, key='rewrites-source', purpose='Rewrites a tracked file',
                          argv=[sys.executable, '-c', writer], cwd=checkout)['job_id']
    tests_id = start_job(api, store, key='unit-tests', purpose='Run the unit tests',
                         argv=[sys.executable, '-c', tests], cwd=checkout)['job_id']
    for jid in (writer_id, tests_id):
        await asyncio.to_thread(eventually, lambda: running(store, jid))
    await exit_worker(client, managed, service, transport, 'worker_exited')
    for jid in (writer_id, tests_id):
        await continuing_without_worker(store, jid)
    (checkout/'go').write_text('')
    await asyncio.to_thread(eventually, lambda: result(store, writer_id), seconds=20)
    (checkout/'done').write_text('')
    saved = await asyncio.to_thread(eventually, lambda: result(store, tests_id), seconds=20)
    assert saved['status'] == 'completed' and saved['exit_code'] == 0, saved
    assert '3 passed' in (store.job_directory(tests_id)/'stdout.log').read_text()
    assert not db.execute('SELECT * FROM managed_job_monitors WHERE revoked_at IS NOT NULL')


async def test_first_edit_long_after_early_handoff_and_worker_exit_is_stopped(
        client, managed, db, service, tmp_path):
    """Review case: the early handoff baseline is taken while the worker is still
    on the checkout; once it leaves, a much later edit by the command is blamed."""
    await publish(client, managed, seconds=8)
    checkout = tracked_checkout(tmp_path/'repo')
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    store = JobStore(checkout)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    code = ("import time;from pathlib import Path;"
            "[time.sleep(.1) for _ in iter(lambda: Path('go').exists(), True)];"
            "Path('src.py').write_text('VALUE = 2\\n');time.sleep(12);print('continued after editing')")
    jid = start_job(api, store, key='edit-after-handoff', purpose='Edits long after handoff',
                    argv=[sys.executable, '-c', code], cwd=checkout, max_seconds=45)['job_id']
    try:
        await asyncio.to_thread(eventually, lambda: running(store, jid))
        await continuing_without_worker(store, jid)  # Handed off while the worker still runs.
        await finish_worker(client, managed)
        await asyncio.sleep(11)  # More than two normal file-check intervals with no edits.
        assert result(store, jid) is None
        (checkout/'go').write_text('')
        saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=20)
        assert saved['reason'] == 'project_files_changed', saved
    finally:
        if not result(store, jid):
            record = store.read(jid)
            atomic_json(store.job_directory(jid)/'daemon-stop.json', {
                'owner_run_id': record['owner_run_id'], 'launch_nonce': record['launch_nonce'],
                'reason': 'test_cleanup'})
            await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=12)


async def test_slow_initial_git_snapshot_does_not_keep_old_worker_deadline(
        client, managed, db, service, tmp_path):
    """Review case: a slow clean filter delays the first tracked-file snapshot past
    the worker's limit; the longer grant reaches the command before Git runs."""
    import shlex
    from orcha_cli.job_identity import same_process
    checkout = tracked_checkout(tmp_path/'repo')
    (checkout/'.gitattributes').write_text('*.py filter=slow\n')
    slow = 'import sys,time;data=sys.stdin.buffer.read();time.sleep(7);sys.stdout.buffer.write(data)'
    subprocess.run(['git', '-C', str(checkout), 'config', 'filter.slow.clean',
                    shlex.quote(sys.executable) + ' -c ' + shlex.quote(slow)], check=True)
    (checkout/'src.py').write_text('VALUE = 200\n')  # Already dirty: Git must filter it.
    await publish(client, managed, seconds=10)
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    store = JobStore(checkout)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    jid = start_job(api, store, key='slow-baseline', purpose='Harmless long command',
                    argv=[sys.executable, '-c', "import time;time.sleep(14);print('completed')"],
                    cwd=checkout, max_seconds=40)['job_id']
    await asyncio.to_thread(eventually, lambda: running(store, jid))
    saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=25)
    await asyncio.to_thread(eventually, lambda: not same_process(store.read(jid)['supervisor']), seconds=25)
    assert saved['status'] == 'completed' and saved['exit_code'] == 0, saved


async def test_checkpoint_staging_between_git_reads_does_not_stop_harmless_command(
        client, managed, db, service, tmp_path, monkeypatch):
    """Review case: Orcha's exit checkpoint stages the worker's unchanged edit while
    a scan is between its two index reads; the harmless command keeps running."""
    import os
    checkout = tracked_checkout(tmp_path/'repo')
    source = checkout/'src.py'
    source.write_text('VALUE = 2\n')  # Worker edit, made before the handoff.
    before = source.read_bytes()
    real_git = subprocess.run(['/bin/sh', '-c', 'command -v git'], capture_output=True, text=True,
                              check=True).stdout.strip()
    bindir = tmp_path/'bin'
    bindir.mkdir()
    wrapper = bindir/'git'
    # Delegates every call unchanged; for one marked scan it stages src.py just
    # after `ls-files` has read the index.
    wrapper.write_text('#!' + sys.executable + '\n' + f'''import pathlib, subprocess, sys
args = sys.argv[1:]
read = subprocess.run([{real_git!r}, *args], capture_output=True)
if 'ls-files' in args:
    root = pathlib.Path(args[args.index('-C') + 1])
    marker = root/'.stage-once'
    if marker.exists():
        marker.unlink()
        subprocess.run([{real_git!r}, '-C', str(root), 'add', 'src.py'], check=True, capture_output=True)
        (root/'.staged').touch()
sys.stdout.buffer.write(read.stdout)
raise SystemExit(read.returncode)
''')
    wrapper.chmod(0o755)
    monkeypatch.setenv('PATH', str(bindir) + os.pathsep + os.environ['PATH'])
    monkeypatch.setattr('orcha_cli.job_supervisor.FILE_CHECK_SECS', 0.3)
    await publish(client, managed, seconds=120)
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    store = JobStore(checkout)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    code = ("import time;from pathlib import Path;"
            "[time.sleep(.1) for _ in iter(lambda: Path('done').exists(), True)];print('completed')")
    jid = start_job(api, store, key='staging-race', purpose='Harmless command',
                    argv=[sys.executable, '-c', code], cwd=checkout, max_seconds=30)['job_id']
    try:
        await asyncio.to_thread(eventually, lambda: running(store, jid))
        await finish_worker(client, managed)
        await continuing_without_worker(store, jid)
        (checkout/'.stage-once').touch()
        await asyncio.to_thread(eventually, lambda: (checkout/'.staged').exists())
        await asyncio.sleep(2)  # Several further file checks.
        assert source.read_bytes() == before
        assert result(store, jid) is None
        (checkout/'done').touch()
        saved = await asyncio.to_thread(eventually, lambda: result(store, jid))
        assert saved['status'] == 'completed' and saved['exit_code'] == 0, saved
    finally:
        if not result(store, jid):
            record = store.read(jid)
            atomic_json(store.job_directory(jid)/'daemon-stop.json', {
                'owner_run_id': record['owner_run_id'], 'launch_nonce': record['launch_nonce'],
                'reason': 'test_cleanup'})
            await asyncio.to_thread(eventually, lambda: result(store, jid))


async def test_human_stop_is_not_delayed_by_a_slow_git_scan(
        client, managed, db, service, tmp_path, make_agent):
    """Review case: a 12-second clean filter is mid-scan when a human stops the
    command; the stop takes effect at once and the scan's Git process ends."""
    import os
    import shlex
    from orcha_cli.job_identity import same_process
    checkout = tracked_checkout(tmp_path/'repo')
    started = tmp_path/'filter-started'
    (checkout/'.gitattributes').write_text('*.py filter=slow\n')
    slow = (f'import os,pathlib,sys,time;pathlib.Path({str(started)!r}).write_text(str(os.getpid()));'
            'data=sys.stdin.buffer.read();time.sleep(12);sys.stdout.buffer.write(data)')
    subprocess.run(['git', '-C', str(checkout), 'config', 'filter.slow.clean',
                    shlex.quote(sys.executable) + ' -c ' + shlex.quote(slow)], check=True)
    (checkout/'src.py').write_text('VALUE = 200\n')  # Already dirty: Git must filter it.
    await publish(client, managed, seconds=120)
    db.execute('UPDATE worker_runs SET base_cwd=%s WHERE run_id=%s', (str(checkout), managed['rid']))
    store = JobStore(checkout)
    api = JobAPI(service[0], managed['token'], managed['tid'])
    jid = start_job(api, store, key='stop-during-git', purpose='Harmless long command',
                    argv=[sys.executable, '-c', "import time;time.sleep(10);print('finished despite stop')"],
                    cwd=checkout, max_seconds=40)['job_id']
    try:
        await asyncio.to_thread(eventually, lambda: running(store, jid))
        await finish_worker(client, managed)
        await asyncio.to_thread(eventually, lambda: started.exists() and started.read_text())
        filter_pid = int(started.read_text())
        owner = (await make_agent('Stop owner', kind='human'))['agent_id']
        response = await client.post(f"/api/tasks/{managed['tid']}/job-monitors/{jid}/stop",
                                     json={'actor_agent_id': owner})
        assert response.status_code == 200, response.text
        saved = await asyncio.to_thread(eventually, lambda: result(store, jid), seconds=8)
        assert saved['status'] == 'interrupted' and saved['exit_code'] != 0, saved
        await asyncio.to_thread(eventually, lambda: not same_process(store.read(jid)['supervisor']), seconds=10)

        def filter_gone():
            try:
                os.kill(filter_pid, 0)
            except ProcessLookupError:
                return True
            return False
        await asyncio.to_thread(eventually, filter_gone, seconds=5)  # The scan's filter ended too.
    finally:
        await asyncio.to_thread(eventually, lambda: not same_process(store.read(jid)['supervisor']), seconds=40)

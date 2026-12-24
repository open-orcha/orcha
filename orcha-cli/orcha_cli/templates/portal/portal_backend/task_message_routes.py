"""Append and page task collaboration messages."""

import json
import hashlib
from datetime import datetime
from typing import Any, Optional

from fastapi import HTTPException, Request

from portal_backend import hands_free, task_intents
from portal_backend import sql
from portal_backend.agent_status import bump_agent, log_event
from portal_backend.application import app
from portal_backend.attachment_references import (
    validate_attachment_refs as _validate_attachment_refs,
)
from portal_backend.database import db_cursor
from portal_backend.events import publish_event as _publish_event
from portal_backend.guards import (
    reject_if_retired as _reject_if_retired,
    require_container_active as _require_container_active,
    require_task as _require_task,
    valid_uuid as _valid_uuid,
)
from portal_backend.identity_routes import require_member_read as _require_member_read
from portal_backend.identity_routes import trusted_actor as _trusted_actor
from portal_backend.push_outbox import push_plan_approval as _push_plan_approval
from portal_backend.provider_keys import container_llm_key as _container_llm_key
from portal_backend.schemas.task_operations import TaskMessage
from portal_backend.schemas.task_threads import TaskThreadResponse
from portal_backend.task_message_delivery import message_recipients
from portal_backend.result_notifications import answered_result_for_message, lock_result_requests
from portal_backend.task_autonomy_service import record_approval
from portal_backend.task_approval_policy import ApprovalPhase
from portal_backend.task_list_query import PLAN_CUTOFF_SQL, PLAN_ROUND_ORDER_SQL, plan_candidate_sql


@app.post("/api/tasks/{tid}/messages", status_code=201)
def post_message(tid: str, body: TaskMessage, request: Request):
    if not _valid_uuid(tid):
        raise HTTPException(400, "task_id is not a valid UUID")
    if body.author_agent_id is not None and not _valid_uuid(body.author_agent_id):
        raise HTTPException(400, "author_agent_id is not a valid UUID")
    with db_cursor() as (conn, cur):
        t = _require_task(cur, tid)
        # Serialize with cancellation and other notices before deciding delivery.
        cur.execute("SELECT status,result FROM tasks WHERE id=%s" + sql.for_update(), (tid,))
        t.update(cur.fetchone())
        # Per-project identity: a trusted proxy login IS the author (403 non-member) —
        # a browser-lane post is attributed to the verified member, never to a
        # client-chosen id (and never anonymously: the trusted lane always attributes).
        body.author_agent_id = _trusted_actor(
            cur, request, str(t["container_id"]), body.author_agent_id
        )
        _reject_if_retired(cur, body.author_agent_id)  # ISS-51 [P1]
        _require_container_active(
            cur, str(t["container_id"]), body.author_agent_id
        )  # GH #24 (human None-author posts still allowed)
        # ISS-43: an attributed author must be a (non-retired) member of the task's CONTAINER,
        # but need NOT be an assignee. The original guard (assignee-only) was too strict for the
        # fleet's collaboration model — reviewers and coordinators routinely post on a dev's task
        # thread. Hitting a 403, those legitimate cross-task posts dropped their author_agent_id
        # and went in as a NULL author to get through. We still reject a non-member /
        # cross-container id so authorship can't be forged. We resolve the author's agents.kind
        # here so the audit actor_type (and the read-path is_human) are derived from WHO the
        # author IS, not from whether an id was supplied — see #271 below.
        author_kind = None
        if body.author_agent_id:
            cur.execute(
                "SELECT kind FROM agents WHERE id=%s AND container_id=%s LIMIT 1",
                (body.author_agent_id, t["container_id"]),
            )
            arow = cur.fetchone()
            if not arow:
                raise HTTPException(
                    403,
                    "author agent isn't a member of this task's container — cannot post",
                )
            author_kind = arow["kind"]
            task_intents.refuse_as_person(cur, body.author_agent_id, request)
        if body.asks_person is not None and author_kind != "ai":
            raise HTTPException(422, "asks_person is for an agent's post")
        if body.system_notice_key and not body.system_notice:
            raise HTTPException(422, 'A system notice key requires an anonymous system notice')
        notice_digest = hashlib.sha256(body.body.encode()).hexdigest()
        if body.wake_notice_key:
            # GH #421: a waking daemon note (background-command evidence) is retried after a
            # lost reply. Its key makes the retry return the first message, so the task's
            # assignees are woken once.
            if body.system_notice or body.author_agent_id or body.attachments:
                raise HTTPException(422, 'A wake notice key requires an anonymous waking note without attachments')
            cur.execute('SELECT message_id,body_digest FROM system_notice_receipts '
                        'WHERE task_id=%s AND notice_key=%s', (tid, str(body.wake_notice_key)))
            receipt = cur.fetchone()
            if receipt:
                if receipt['body_digest'] != notice_digest:
                    raise HTTPException(409, 'Wake notice key was already used for different content')
                return {'task_id': tid, 'message_id': str(receipt['message_id']), 'deduplicated': True}
        if body.system_notice:
            if body.author_agent_id or body.attachments:
                raise HTTPException(403, "System status must be anonymous and have no attachments")
            if body.system_notice_key:
                cur.execute('SELECT message_id,body_digest FROM system_notice_receipts '
                            'WHERE task_id=%s AND notice_key=%s', (tid, str(body.system_notice_key)))
                receipt = cur.fetchone()
                if receipt:
                    if receipt['body_digest'] != notice_digest:
                        raise HTTPException(409, 'System notice key was already used for different content')
                    return {'task_id': tid, 'message_id': str(receipt['message_id']), 'deduplicated': True}
            if t["status"] in ("completed", "cancelled"):
                return {"task_id": tid, "message_id": None, "suppressed": True}
            cur.execute("SELECT id,body FROM task_messages WHERE task_id=%s AND author_id IS NULL ORDER BY created_at DESC,id DESC LIMIT 1", (tid,))
            previous = cur.fetchone()
            if not body.system_notice_key and previous and previous["body"] == body.body:
                return {"task_id": tid, "message_id": str(previous["id"]), "deduplicated": True}
        # #301: re-validate any staged attachment refs against disk (re-deriving size/type) so
        # the JSONB only ever holds real, this-task files — never client-fabricated paths.
        llm_key = _container_llm_key(cur, str(t["container_id"]))
        attachments = _validate_attachment_refs(tid, body.attachments, api_key=llm_key)
        if author_kind == "ai" and not attachments:
            lock_result_requests(cur, tid, body.author_agent_id)
        cur.execute(
            "INSERT INTO task_messages (task_id, author_id, body, attachments, asks_person) "
            "VALUES (%s, %s, %s, %s, %s) RETURNING id",
            (tid, body.author_agent_id, body.body, json.dumps(attachments), body.asks_person),
        )
        mid = str(cur.fetchone()["id"])
        if author_kind == "human":
            hands_free.person_wrote(cur, t, body.author_agent_id, body.body, mid)
        receipt_key = body.system_notice_key or body.wake_notice_key
        if receipt_key:
            cur.execute('INSERT INTO system_notice_receipts(task_id,notice_key,message_id,body_digest) '
                        'VALUES (%s,%s,%s,%s)', (tid, str(receipt_key), mid, notice_digest))
        if body.author_agent_id:
            bump_agent(cur, body.author_agent_id)
        # #271 (harden AI-actor enforcement): the audit actor_type is DERIVED from the resolved
        # agents.kind, NEVER from the mere presence/absence of an author id. The old
        # `"ai" if author else "human"` logged a NULL-author post as "human" — so an AI could
        # fabricate a human-attributed thread post just by OMITTING its author_agent_id (spoof
        # vector V1). A NULL author now logs as a neutral 'system' actor (never 'human'); a real
        # human post is attributed (kind='human') by the portal comment box. NOTE the residual
        # vector V2 documented on _require_kind: with no server-side caller auth, an AI that
        # supplies a known human's UUID still clears human gates — that needs capability tokens,
        # out of scope for this cooperative-hardening pass.
        actor_type = author_kind if author_kind else "system"
        log_event(
            cur,
            t["container_id"],
            actor_type,
            body.author_agent_id,
            "task",
            tid,
            "message",
            {"message_id": mid, "preview": body.body[:120]},
        )
        # R2.2: a task-thread message is a wake trigger for the task's OTHER assignees.
        # Previously this emitted no agent_events, so a teammate's note silently stranded
        # until they happened to look. Publish a targeted `task_message` event to every
        # assignee except the author so the daemon/listen loop wakes them out-of-band.
        notified = 0
        recipients = message_recipients(cur, t)
        if body.system_notice or t["status"] in ("completed", "cancelled"):
            recipients = []
        if body.wake_notice_key and t["status"] == "needs_verification":
            # The work is handed over and QA or a person checks it now. A leftover command of
            # the worker that finished it must not start that agent again during the check.
            recipients = []
        for row in recipients:
            target = str(row["agent_id"])
            if target == body.author_agent_id:
                continue  # don't wake yourself for your own message
            if author_kind == "ai" and not attachments and answered_result_for_message(
                cur, tid, body.author_agent_id, target, body.body
            ):
                continue  # request_answered already delivers this exact result to this recipient
            notified += 1
            _publish_event(
                cur,
                str(t["container_id"]),
                target,
                "task_message",
                {
                    "task_id": tid,
                    "message_id": mid,
                    "from_agent_id": body.author_agent_id,
                    "preview": body.body[:120],
                },
            )
        if not notified:
            # Parity r2: with no other assignee to wake (the author's own task, or an
            # unassigned one) nothing reached the container /events SSE, so open portals
            # saw the post only on their next poll. Container-only event: no agent target,
            # so it wakes nobody — it only pushes the thread update to live views.
            _publish_event(
                cur,
                str(t["container_id"]),
                None,
                "task_message",
                {
                    "task_id": tid,
                    "message_id": mid,
                    "from_agent_id": body.author_agent_id,
                    "preview": body.body[:120],
                },
            )
        plan_auto_approved = False
        if (
            author_kind == "ai"
            and t.get("autonomy") == "on"
            and t["status"] == "in_progress"
        ):
            # Resolve the same current-round plan rendered by the portal. Only the
            # assigned author of that exact message may use task autonomy.
            cur.execute(
                f"""SELECT m.id,m.body FROM tasks t
                    CROSS JOIN (SELECT {PLAN_CUTOFF_SQL} AS c FROM tasks t WHERE t.id=%s) pc
                    JOIN task_messages m ON m.task_id=t.id
                    JOIN agents ma ON ma.id=m.author_id
                    WHERE t.id=%s AND ma.kind <> 'human' AND {plan_candidate_sql('m')}
                      AND m.created_at > pc.c
                    ORDER BY {PLAN_ROUND_ORDER_SQL} LIMIT 1""",
                (tid, tid),
            )
            current_plan = cur.fetchone()
            if current_plan and str(current_plan["id"]) == mid:
                record_approval(
                    cur,
                    t,
                    body.author_agent_id,
                    ApprovalPhase.PLAN,
                    current_plan["body"],
                    permission_source="task_autonomy",
                )
                cur.execute(
                    """INSERT INTO decisions
                         (container_id,subject_type,subject_id,decision,reason,
                          actor_agent_id,target_agent_id)
                       VALUES (%s,'plan_approval',%s,'approve',%s,%s,%s)""",
                    (
                        t["container_id"],
                        tid,
                        "Task autonomy was ON for this exact plan version.",
                        body.author_agent_id,
                        body.author_agent_id,
                    ),
                )
                log_event(
                    cur,
                    t["container_id"],
                    "ai",
                    body.author_agent_id,
                    "task",
                    tid,
                    "plan_self_approved",
                    {
                        "message_id": mid,
                        "autonomy": "on",
                        "autonomy_revision": t["autonomy_revision"],
                    },
                )
                plan_auto_approved = True
        conn.commit()
    # Push pipeline (mig 041): an agent-authored post may be the task's OPENING
    # plan — the moment the approval gate becomes a needs-you item. AFTER the
    # commit, best-effort; the hook itself verifies "earliest agent-authored
    # message + in_progress + undecided" in its own transaction and no-ops on
    # every later post.
    if author_kind is not None and author_kind != "human" and not plan_auto_approved:
        _push_plan_approval(str(t["container_id"]), tid, mid)
    return {
        "message_id": mid,
        "task_id": tid,
        "plan_auto_approved": plan_auto_approved,
        "notified": notified,
    }


@app.get("/api/tasks/{tid}/messages", response_model=TaskThreadResponse, response_model_exclude_unset=True)
def get_task_messages(
    tid: str,
    request: Request,
    limit: int = 0,
    before: Optional[str] = None,
    before_id: Optional[str] = None,
    after: Optional[datetime] = None,
    after_id: Optional[str] = None,
):
    """Orcha#32: read the task collaboration thread. Symmetric with the POST above.

    The thread was write-only — task_messages had no read path, so agents posted
    progress notes that nobody could read back and the portal reported 0 messages.
    Returns the thread ordered by created_at ASC with the author alias resolved
    (LEFT JOIN agents). Same element shape that GET /api/containers/{cid} now embeds as each
    task's `messages[]`. Implemented by A on Thread's behalf.

    is_human derivation (#271, was ISS-43): `author_id IS NOT NULL AND agents.kind = 'human'`.
    Humans are themselves agents (kind='human', the 1:1:1 model), so a real human post is
    ATTRIBUTED and resolves kind='human'. A NULL author is NO LONGER treated as human — the old
    `author_id IS NULL OR ...` let an AI fabricate a human-looking post by omitting its id (spoof
    vector V1). A NULL author now renders is_human=false (the frontend shows it through the neutral
    'system' label). The portal comment box attributes human posts with the acting human's id.

    ISS-68 (#167): optional CURSOR pagination for lazy thread loading. With no params the
    full thread is returned ASC (unchanged). With `limit`>0 the NEWEST `limit` messages are
    returned, still ASC within the page, plus `has_more` + a `(next_before, next_before_id)`
    keyset cursor the panel echoes back as `(before, before_id)` to "load earlier".

    The cursor is a (created_at, id) KEYSET, not a bare timestamp — task_messages can share an
    identical `created_at` (bulk insert / coarse clock), and a `created_at < before` cursor would
    silently drop the same-timestamp rows straddling a page boundary (P2, kedar review #180). The
    composite tuple compare makes paging exact regardless of timestamp ties.

    GH #312: `after` and `after_id` select forward paging instead, returning the
    earliest messages strictly after that pair (100 by default, at most 200).
    Supply both, with a timezone-aware timestamp, and do not mix directions.
    `next_after` and `next_after_id` remain valid at the end of the thread, so a
    replacement can recover later messages independently of notification acks.

    GH #33: the response also carries a `task` header — {title, description, definition_of_done} —
    so a worker woken by a task-thread message that follows "read the thread" sees the FULL task
    body alongside the conversation, not just the message preview. Acceptance criteria living in the
    description / DoD are read before acting, not skipped for the title.
    """
    if not _valid_uuid(tid):
        raise HTTPException(400, "task_id is not a valid UUID")
    if before_id is not None and not _valid_uuid(before_id):
        raise HTTPException(400, "before_id is not a valid UUID")
    if after_id is not None and not _valid_uuid(after_id):
        raise HTTPException(400, "after_id is not a valid UUID")
    if (after is None) != (after_id is None):
        raise HTTPException(400, "forward pagination requires both after and after_id")
    if after is not None and (before is not None or before_id is not None):
        raise HTTPException(400, "forward and backward cursors cannot be combined")
    if after is not None and (after.tzinfo is None or limit < 0):
        raise HTTPException(400, "forward pagination needs a timezone and a nonnegative limit")
    cols = (
        "m.id AS message_id, m.author_id, ma.alias AS author_alias, "
        "(m.author_id IS NOT NULL AND ma.kind = 'human') AS is_human, m.body, "
        # #301: COALESCE so pre-migration rows surface [] (their column existed only
        # after mig 025; the DEFAULT covers new rows but be explicit for the read path).
        "COALESCE(m.attachments, '[]') AS attachments, m.created_at"
    )
    with db_cursor() as (_, cur):
        t = _require_task(cur, tid)
        # Access model: thread content is project-isolated (trusted non-member 403).
        _require_member_read(cur, request, str(t["container_id"]))
        # GH #33: surface the FULL task body in a `task` header so a worker woken by a task-thread
        # message — told to "read the thread" — reads description + definition_of_done before acting,
        # not just the message preview and the title.
        cur.execute(
            "SELECT title, description, definition_of_done FROM tasks WHERE id=%s",
            (tid,),
        )
        _t = cur.fetchone()
        task_hdr = {
            "title": _t["title"],
            "description": _t["description"],
            "definition_of_done": _t["definition_of_done"],
        }
        if after is not None:
            # A worker resumes from an exact message, including timestamp ties. The
            # returned cursor remains usable even at the current end of the thread.
            lim = min(limit or 100, 200)
            cur.execute(
                f"""SELECT {cols}
                    FROM task_messages m LEFT JOIN agents ma ON ma.id = m.author_id
                    WHERE m.task_id = %s AND (m.created_at, m.id) > (%s, %s)
                    ORDER BY m.created_at ASC, m.id ASC LIMIT %s""",
                (tid, after, after_id, lim + 1),
            )
            rows = cur.fetchall()
            has_more = len(rows) > lim
            rows = rows[:lim]
            return {
                "task_id": tid,
                "task": task_hdr,
                "messages": rows,
                "has_more": has_more,
                "next_after": rows[-1]["created_at"].isoformat() if rows else after.isoformat(),
                "next_after_id": str(rows[-1]["message_id"]) if rows else after_id,
            }
        if limit and limit > 0:
            lim = min(limit, 200)
            params: list[Any] = [tid]
            cursor_clause = ""
            if before and before_id:
                # keyset: strictly older than the (created_at, id) of the oldest loaded row.
                cursor_clause = "AND (m.created_at, m.id) < (%s, %s)"
                params += [before, before_id]
            elif before:
                # back-compat: a bare timestamp cursor (first page never needs one)
                cursor_clause = "AND m.created_at < %s"
                params.append(before)
            cur.execute(
                f"""SELECT {cols}
                   FROM task_messages m LEFT JOIN agents ma ON ma.id = m.author_id
                   WHERE m.task_id = %s {cursor_clause}
                   ORDER BY m.created_at DESC, m.id DESC LIMIT %s""",
                (*params, lim + 1),
            )
            rows = cur.fetchall()  # DESC (newest→oldest)
            has_more = len(rows) > lim
            rows = rows[:lim]
            oldest = (
                rows[-1] if rows else None
            )  # last in DESC = oldest in this page → next cursor
            next_before = (
                oldest["created_at"].isoformat() if (oldest and has_more) else None
            )
            next_before_id = (
                str(oldest["message_id"]) if (oldest and has_more) else None
            )
            rows.reverse()  # ASC within the page (oldest→newest)
            return {
                "task_id": tid,
                "task": task_hdr,
                "messages": rows,
                "has_more": has_more,
                "next_before": next_before,
                "next_before_id": next_before_id,
            }
        cur.execute(
            f"""SELECT {cols}
               FROM task_messages m LEFT JOIN agents ma ON ma.id = m.author_id
               WHERE m.task_id = %s
               ORDER BY m.created_at""",
            (tid,),
        )
        messages = cur.fetchall()
    return {"task_id": tid, "task": task_hdr, "messages": messages}

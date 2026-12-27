"""The keys of paired phones: one for each phone, person and project, stored as a hash.

They share the device_tokens table with the cloud device tokens (device_token_routes.py) and
are told apart by the ``kind`` column, so neither works in the other place.
"""

from __future__ import annotations

import hashlib
import secrets
from typing import Optional

from portal_backend import sql
from portal_backend.agent_status import log_event
from portal_backend.guards import valid_uuid

KIND = "phone"
_TOUCH_THROTTLE_SECS = 60


def key_hash(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


def mint(cur, container_id: str, agent_id: str, label: str, platform: str,
         replaces: str = "") -> tuple[str, str]:
    """(key, device id). The key exists only in this return value. ``replaces`` is the device
    id this phone had before; that key ends in the same transaction, when it is a phone of the
    same person in the same project."""
    if valid_uuid(replaces):
        cur.execute(
            """UPDATE device_tokens SET revoked_at=now() WHERE id=%s AND container_id=%s
               AND agent_id=%s AND kind=%s AND revoked_at IS NULL""",
            (replaces, container_id, agent_id, KIND),
        )
    key = secrets.token_urlsafe(32)
    cur.execute(
        """INSERT INTO device_tokens (container_id, agent_id, token_hash, label, kind, platform)
           VALUES (%s, %s, %s, %s, %s, %s) RETURNING id""",
        (container_id, agent_id, key_hash(key), label, KIND, platform),
    )
    device_id = str(cur.fetchone()["id"])
    log_event(cur, container_id, "human", agent_id, "agent", agent_id, "phone_paired",
              {"device_id": device_id, "label": label, "platform": platform})
    return key, device_id


def resolve(cur, key: str) -> Optional[dict]:
    """{device_id, agent_id, container_id} for a live key of a live person, else None."""
    cur.execute(
        """SELECT dt.id, dt.agent_id, dt.container_id FROM device_tokens dt
           JOIN agents a ON a.id = dt.agent_id
           WHERE dt.token_hash=%s AND dt.kind=%s AND dt.revoked_at IS NULL
             AND a.terminated_at IS NULL AND a.kind='human'
             AND a.container_id = dt.container_id""",
        (key_hash(key), KIND),
    )
    row = cur.fetchone()
    if not row:
        return None
    return {
        "device_id": str(row["id"]),
        "agent_id": str(row["agent_id"]),
        "container_id": str(row["container_id"]),
    }


def touch(cur, device_id: str) -> bool:
    """Stamp the last use, at most once a minute. True when a row changed."""
    cur.execute(
        """UPDATE device_tokens SET last_used_at=now()
           WHERE id=%s AND (last_used_at IS NULL OR last_used_at < %s)""",
        (device_id, sql.ago(_TOUCH_THROTTLE_SECS)),
    )
    return bool(cur.rowcount)


def is_live(cur, device_id: str) -> bool:
    cur.execute(
        """SELECT 1 FROM device_tokens dt JOIN agents a ON a.id = dt.agent_id
           WHERE dt.id=%s AND dt.kind=%s AND dt.revoked_at IS NULL AND a.terminated_at IS NULL""",
        (device_id, KIND),
    )
    return cur.fetchone() is not None


def list_phones(cur, container_id: str) -> list[dict]:
    cur.execute(
        """SELECT dt.id, dt.label, dt.platform, dt.agent_id, a.alias AS person,
                  dt.created_at, dt.last_used_at
           FROM device_tokens dt JOIN agents a ON a.id = dt.agent_id
           WHERE dt.container_id=%s AND dt.kind=%s AND dt.revoked_at IS NULL
             AND a.terminated_at IS NULL
           ORDER BY dt.created_at DESC, dt.id DESC""",
        (container_id, KIND),
    )
    return cur.fetchall()


def revoke(cur, container_id: str, device_id: str, by_agent_id: Optional[str] = None) -> bool:
    """End one phone's key. False when it was not a live phone of this project."""
    cur.execute(
        """UPDATE device_tokens SET revoked_at=now()
           WHERE id=%s AND container_id=%s AND kind=%s AND revoked_at IS NULL
           RETURNING agent_id, label""",
        (device_id, container_id, KIND),
    )
    row = cur.fetchone()
    if not row:
        return False
    log_event(cur, container_id, "human", by_agent_id, "agent", str(row["agent_id"]),
              "phone_removed", {"device_id": device_id, "label": row["label"]})
    return True

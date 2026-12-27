# Phone pairing protocol, version 1

The contract between a self-hosted portal on a computer (the **Mac**) and the mobile apps (the **phone**).
Server code: `portal_backend/pairing_codes.py` (codes and proofs) and `portal_backend/pairing_routes.py` (routes).
Test vectors: `tests/data/phone_pairing_vectors.json`. Each app checks its own code against them.

Cloud projects behind the sign-in proxy do not use this protocol. They keep device tokens (`docs/device-tokens.md`).

## 1. Terms

| Name | Meaning |
|---|---|
| code | 8 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`. Shown as `ABCD-2345`. |
| F | SHA-256 of the DER form of the certificate that the TLS connection used. 32 bytes. |
| S | Random value from the Mac, 32 bytes, new for each `start`. |
| N | Random value from the phone, 32 bytes, new for each `start`. |
| LP(x) | 4-byte big-endian length of x, then x. Text is UTF-8. |
| b64u | base64url without `=` padding. |

Before use, a code is changed to upper case, and spaces and `-` are removed.

## 2. QR code

JSON text:

```json
{"v": 2, "kind": "orcha-pair", "baseUrl": "https://192.168.1.20:9004", "fp": "<b64u F>",
 "code": "ABCD2345", "containerId": "…", "containerName": "…",
 "humanAgentId": "…", "humanAgentAlias": "…", "expiresAt": "2026-12-27T17:00:00Z"}
```

- `v: 1` is the older form. An app accepts it only for a project that it never paired with version 2.
- The names in the QR code are for display. The answer of `finish` is the truth.
- Typed entry: the person types the address (`host:port`) and the code. The app then has no `fp` to compare.

## 3. TLS rules for the phone

1. Connect with TLS 1.2 or later. The certificate is self-signed. Do not check the name, the issuer or the dates.
2. Read the leaf certificate and compute F.
3. After a scan: F must equal `fp`. If not, stop before any request.
4. After pairing: F must equal the saved value on every connection: normal calls, streams, WebSockets, uploads, images and background work. If not, stop. Show "Pair this phone again". Do not offer a way around it.
5. After a project is paired this way, never use `http://` for it again. An error or an older QR code does not change that.
6. All calls of one pairing (`start`, `finish`) must see the same F.

## 4. Pairing

### 4.1 `POST /api/pair/start`

Request: `{"v": 1, "client_nonce": "<b64u N>"}`

Answer 200: `{"v": 1, "session": "<text>", "server_nonce": "<b64u S>", "iterations": 600000}`

- The phone refuses `iterations` below 600000 or above 5000000, and an S that is not 32 bytes.
- A session lives 60 seconds and works for one `finish`.

### 4.2 Key

```
salt = LP("orcha-pair-v1") + LP(S) + LP(N) + LP(F)
K    = PBKDF2-HMAC-SHA256(password = code, salt, iterations, 32 bytes)
```

### 4.3 `POST /api/pair/finish`

```
phone_proof = HMAC-SHA256(K, LP("phone") + LP(session) + LP(label) + LP(platform))
```

Request: `{"v": 1, "session": "…", "proof": "<b64u phone_proof>", "label": "Kedar's iPhone", "platform": "ios"}`

- `label` is 1 to 80 characters. `platform` is `ios` or `android`.
- The code itself never travels.

Answer 200:

```json
{"v": 1, "key": "<phone key>", "device_id": "…", "container_id": "…", "container_name": "…",
 "human_agent_id": "…", "human_agent_alias": "…", "proof": "<b64u mac_proof>"}
```

```
mac_proof = HMAC-SHA256(K, LP("mac") + LP(session) + LP(key) + LP(device_id) + LP(container_id) + LP(human_agent_id))
```

The phone checks `mac_proof` in constant time. Only then it saves F and the key. If the check fails, it saves nothing and shows an error.

### 4.4 Refusals

The body is `{"detail": {"reason": "…", "message": "…"}}`.

| Status | reason | Meaning for the person |
|---|---|---|
| 409 | `not_open` | No live code. Show a new code on the computer. |
| 403 | `wrong_code` | The code is wrong. `tries_left` is in the detail. |
| 410 | `ended` | The code expired, was used, or had too many wrong tries. |
| 429 | `busy` | Too many open pairings. Try again in a minute. |
| 400 / 422 | `bad_request` | The request has a wrong form or version. |

## 5. After pairing

- Each request sends `Authorization: Bearer <key>`. A WebSocket sends the same header.
- **401** on any call: the key does not work. The phone was removed. Delete the key, keep the project in the list, and show "Pair this phone again".
- **403** with `{"detail": {"reason": "not_for_phones"}}`: this route is not open for phones.
- **403** with reason `other_person` or `other_project`: an id in the request belongs to a different person or project.
- No connection: the computer is off, or phone access is turned off there. Keep the key and try again later. Do not ask for a new pairing.
- `DELETE /api/pair/device`: the phone removes itself. The app calls it when the person removes the project.

## 6. Storage on the phone

- iPhone: Keychain, `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, not synchronized. A widget or background task uses the same access group.
- Android: encrypt the key with an AES-GCM key from the Android Keystore. Leave the file out of backup and device transfer.
- F and the address are not secret. Save them with the project.
- The key, the code, K and the proofs are never in logs, crash reports or analytics.

## 7. Limits on the Mac

- One live code for each project. It lives 5 minutes, in memory only.
- A code ends after one success, after 5 wrong tries, when the pairing screen closes, or when phone access is turned off.
- The Mac counts a try before it checks the proof.
- After 3 codes in a row end by wrong tries, the Mac makes no new code until the person confirms.
- Only a request from the computer itself can create, show or cancel a code.

## 8. Why this shape

A person who types a code cannot type a fingerprint. F is part of K, so a device in the middle, which must use its own certificate, gets a proof that is worth nothing to the Mac and cannot answer with a correct `mac_proof`. N comes from the phone, so nobody can prepare a table before the pairing. PBKDF2 makes a search through 2^40 codes too slow for the 5 minutes that a code lives.

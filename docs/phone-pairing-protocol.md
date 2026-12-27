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
 "code": "ABCD2345", "containerId": "…"}
```

- `v: 1` is the older form. An app accepts it only for a project that it never paired with version 2.
- Nothing else is in it: each extra character makes the squares of the picture smaller, and a phone camera
  must see them. The names come with the answer of `finish`. An app ignores a field that it does not know.
- The picture has square modules, no mark in the centre, and error correction level L.
- Typed entry: the person types the address (`host:port`) and the code. The app then has no `fp` to compare.

## 3. TLS rules for the phone

1. Connect with TLS 1.2 or later. The certificate is self-signed. Do not check the name, the issuer or the dates.
2. Read the leaf certificate and compute F.
3. After a scan: F must equal `fp`. If not, stop before any request.
4. After pairing: F must equal the saved value on every connection: normal calls, streams, WebSockets, uploads, images and background work. If not, stop. Show "Pair this phone again". Do not offer a way around it.
5. The check of F must also cover **resumed** TLS connections, and it must happen before the first byte of the request. A client that skips the check on a resumed connection can send the key to the wrong computer.
6. Pairing uses its own client object (its own `URLSession`; its own `OkHttpClient` with its own `SSLContext`). Discard it after every pairing, also after a failed one. Never use it for a normal call.
7. Android: OkHttp does not run network interceptors for WebSockets, and `CertificatePinner` compares the public key, not F. Neither is enough alone.
8. All calls of one pairing (`start`, `finish`) must see the same F.

### 3.1 No way back to plain HTTP

- Address plus code always means `https://`. The app refuses a typed `http://` together with a code. A failed TLS connection never leads to a try over `http://` or `ws://`.
- After a project is paired this way, never use `http://` or `ws://` for it again. An error or an older QR code does not change that.
- A version 2 pairing removes every saved `http://` address of the project, also a second or "remote" address. Every address of the project needs `https://` and the same F.
- Follow no redirects, in pairing and in all later calls.

### 3.2 Test that both apps must have

A failed pairing against a wrong certificate, then a good pairing, then the wrong certificate again with TLS 1.2 and session resumption. No `Authorization` header may reach the wrong server.

## 4. Pairing

### 4.1 `POST /api/pair/start`

Request: `{"v": 1, "client_nonce": "<b64u N>"}`

Answer 200: `{"v": 1, "session": "<text>", "server_nonce": "<b64u S>", "iterations": 600000}`

- The phone refuses `iterations` below 600000 or above 5000000, and an S that is not 32 bytes.
- A session lives 60 seconds and works for one `finish`.
- The app checks the form of a typed code (8 characters of the list) before `start`, so a slip does not use a try.
- The phone has its own limit: at most 60 seconds from sending `start` to the full answer of `finish`, by a clock that does not jump. After that it discards K, N and the session.

### 4.2 Key

```
salt = LP("orcha-pair-v1") + LP(S) + LP(N) + LP(F)
K    = PBKDF2-HMAC-SHA256(password = code, salt, iterations, 32 bytes)
```

### 4.3 `POST /api/pair/finish`

```
phone_proof = HMAC-SHA256(K, LP("phone") + LP(session) + LP(label) + LP(platform) + LP(replaces))
```

Request: `{"v": 1, "session": "…", "proof": "<b64u phone_proof>", "label": "Anna's iPhone", "platform": "ios", "replaces": ""}`

- `label` is 1 to 80 Unicode code points without control characters. The proof uses exactly the text of the JSON value. Text that is not valid Unicode gets 400.
- `platform` is `ios` or `android`.
- `replaces` is the `device_id` that this phone already has for the project, or `""`. The Mac ends that key in the same step, only for the same person and project. It ignores any other value.
- The code itself never travels.

Answer 200:

```json
{"v": 1, "key": "<phone key>", "device_id": "…", "container_id": "…", "container_name": "…",
 "human_agent_id": "…", "human_agent_alias": "…", "proof": "<b64u mac_proof>"}
```

```
mac_proof = HMAC-SHA256(K, LP("mac") + LP(session) + LP(key) + LP(device_id) + LP(container_id) + LP(human_agent_id))
```

The phone checks `mac_proof` in constant time. Then:

1. After a scan, `container_id` must equal `containerId` of the QR code. If not, save nothing.
2. If the project is already saved with a different F, ask the person first: "This replaces the computer for <project>".
3. Save F, the address and the key together, in one step. If any check fails, save nothing and show an error.

The phone uses a code for at most 5 minutes after its first use, and never saves it on disk.

### 4.4 Refusals

The body is `{"detail": {"reason": "…", "message": "…"}}`.

| Status | reason | Meaning for the person |
|---|---|---|
| 409 | `not_open` | No live code. Show a new code on the computer. |
| 403 | `wrong_code` | The code is wrong. `tries_left` is in the detail. |
| 410 | `ended` | The code expired, was used, or had too many wrong tries. Show a new code. |
| 410 | `session_ended` | This try took too long. The same code still works. Try again. |
| 429 | `busy` | Too many open pairings. Try again in a minute. |
| 400 / 413 / 422 | `bad_request` | The request has a wrong form, size or version. |
| 404 | (none) | An older Orcha runs on the computer. Say so. Do not try `http://`. |

## 5. After pairing

- Each request sends `Authorization: Bearer <key>`. A WebSocket sends the same header.
- The key belongs to a **project**, not to an address: one computer can hold several projects, each with its own key. Choose the key by `container_id`. Send it only to a saved address of that project, after F matches. Never send it to another host, also not when an answer contains a full URL.
- **401** on any call: stop the automatic calls. Show "Pair this phone again" and "Try again". Keep the key until a new pairing replaces it or the person removes the project: a device in the middle can cause a 401 by passing the connection to another project of the same computer.
- **403** with `{"detail": {"reason": "not_for_phones"}}`: this route is not open for phones.
- **403** with reason `other_person` or `other_project`: an id in the request belongs to a different person or project.
- Every other **403** is a normal refusal, for example a role. Keep the key.
- A phone that was restored from a backup has the project and F, but no key. Show "Pair this phone again" and send nothing. F and the mark "paired with version 2" stay when the key is gone.
- No connection: the computer is off, or phone access is turned off there. Keep the key and try again later. Do not ask for a new pairing.
- `DELETE /api/pair/device`: the phone removes itself. The app calls it when the person removes the project. It can fail when the computer is off: the app removes the project anyway, and says that the phone can also be removed on the computer.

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
- At most 16 open sessions, 4 for each network address, 60 `start` calls a minute, and 4 KB of body on `start` and `finish`.
- A connection that waits for a request that the Mac lets through ends after 10 seconds. The TLS handshake and the time between two requests count too. At most 64 connections wait at the same time, 24 for each network address; when there are more, the one that waited longest ends. After a request of a paired phone, the connection does not count as one of the 64. It has 30 seconds for the rest of the answer: a phone that takes nothing of an answer for 30 seconds loses the connection. When the answer is complete, the connection ends after 5 seconds without a next request. A request for a pairing step on it makes it a waiting connection again. An app must open a new connection when an idle one was closed.
- A `finish` with an unknown or ended session counts no try and does no PBKDF2 work. A `finish` after the code expired is refused.
- A try counts for every live code of the portal, so two projects with a code are not easier to guess than one.
- Accepted: a person on the same Wi-Fi can block a pairing with wrong tries. That gives no data.

## 8. Why this shape

A person who types a code cannot type a fingerprint. F is part of K, so a device in the middle, which must use its own certificate, gets a proof that is worth nothing to the Mac and cannot answer with a correct `mac_proof`. The proof does permit an offline search for the code. At 600000 iterations one strong graphics card tries about 14,000 codes a second (calculated), so 5 minutes give it a chance of about 1 in 260,000. N comes from the phone, so nobody can prepare a table before the pairing. PBKDF2 makes a search through 2^40 codes too slow for the 5 minutes that a code lives, and the limit of 60 seconds on the phone keeps a held answer from giving more time.

# 14 — API Contracts

Status: **Proposed contracts. None of these endpoints are implemented.**

## 1. Conventions

| Item | Rule |
|---|---|
| Base URL | `https://<domain>/api/v1` (D-18; public listener, port 3000 behind Traefik; `/rtc` goes to LiveKit) |
| Admin base | `http://localhost:3001/admin` (localhost listener via SSH tunnel; HTML pages + form posts) |
| Format | JSON, UTF-8. Field names `camelCase`. Timestamps ISO-8601 UTC (`2026-10-24T10:15:00Z`) |
| Auth header | `Authorization: Bearer <access token>` |
| IDs | UUID strings. **Never trusted for identity** — the acting user is always taken from the session |
| Validation | Fastify JSON Schema per route; unknown fields rejected (`additionalProperties: false`) |
| Body limit | 64 KB default; 16 KB on chat routes |
| Request ID | Every response has `X-Request-Id`; also included in error bodies |
| Versioning | Path prefix `/v1`; breaking changes → `/v2` |

### Error format

```json
{ "error": { "code": "QR_INVALID_OR_EXPIRED", "message": "This code is no longer valid.", "requestId": "01J…" } }
```

No stack traces, SQL errors or internal names are ever returned.

| HTTP | Codes |
|---|---|
| 400 | `VALIDATION_FAILED` (with `details: [{path, rule}]`), `BAD_REQUEST` (unreadable body, e.g. malformed JSON) |
| 401 | `UNAUTHENTICATED`, `INVALID_CREDENTIALS`, `TOKEN_EXPIRED`, `SESSION_REVOKED` |
| 403 | `FORBIDDEN`, `ACCOUNT_DISABLED`, `PASSWORD_CHANGE_REQUIRED`, `UPGRADE_REQUIRED` |
| 404 | `NOT_FOUND` (also used when the resource exists but the caller is not a member) |
| 405 | `METHOD_NOT_ALLOWED` |
| 409 | `CONFLICT` (generic), `ALREADY_CONNECTED`, `REQUEST_ALREADY_PENDING`, `REQUEST_NOT_PENDING`, `CONVERSATION_CLEARED`, `LEASE_EXPIRED`, `CALL_IN_PROGRESS`, `CALL_NOT_ACTIVE`, `SHARING_DISABLED`, `PEER_NOT_IN_CHAT` (only if D-01 = option C) |
| 410 | `QR_INVALID_OR_EXPIRED` |
| 413 | `PAYLOAD_TOO_LARGE` |
| 415 | `UNSUPPORTED_MEDIA_TYPE` (request body is not JSON) |
| 422 | `MESSAGE_TOO_LONG`, `WEAK_PASSWORD` |
| 426 | `UPGRADE_REQUIRED` |
| 429 | `RATE_LIMITED` (+ `Retry-After` header) |
| 500 / 503 | `INTERNAL_ERROR`, `SERVICE_UNAVAILABLE`, `MEDIA_UNAVAILABLE`, `AI_UNAVAILABLE` |

Common to every authenticated route: `401` if token missing/expired/revoked; `403 ACCOUNT_DISABLED`;
`403 PASSWORD_CHANGE_REQUIRED` for restricted sessions; `403 UPGRADE_REQUIRED` if
`X-App-Version-Code` < `app.min_supported_version_code`; `429`. These are not repeated below.

## 2. Authentication

### POST /auth/login
- **Auth:** none. **Rate limit:** 10/min per IP; account backoff ([04 §5](04-accounts-and-authentication.md#5-brute-force-protection)).
- **Request:** `{ "username": string(3..32), "password": string(1..128), "device": { "model": string(..64), "appVersionCode": int } }`
- **Response 200:** `{ "accessToken", "accessExpiresAt", "refreshToken", "user": { "id", "username", "mustChangePassword": bool } }`
- **Errors:** `401 INVALID_CREDENTIALS` (unknown user or wrong password — identical), `403 ACCOUNT_DISABLED`, `429`.
- **Side effects:** creates session (restricted if `mustChangePassword`); revokes the user's other sessions (D-04); resets failure counter.
- **Audit:** `auth.login_succeeded` / `auth.login_failed` / `auth.account_throttled`.

### POST /auth/refresh
- **Auth:** none (refresh token in body). **Rate limit:** 30/min per IP.
- **Request:** `{ "refreshToken": string }`
- **Response 200:** same shape as login (new access + new refresh token).
- **Errors:** `401 SESSION_REVOKED` (unknown, revoked or expired session). The previous refresh token is renewed, not refused (D-28).
- **Side effects:** rotation. An unknown *access* token on other routes answers `401 TOKEN_EXPIRED` (D-28).

### POST /auth/logout
- **Auth:** user (restricted allowed). **Request:** `{}`. **Response:** `204`.
- **Side effects:** revokes session, clears FCM token, closes WebSocket. **Audit:** `auth.logout`.

### POST /auth/change-password
- **Auth:** user (restricted allowed). **Rate limit:** 5/15 min per user.
- **Request:** `{ "currentPassword": string, "newPassword": string(12..128) }`
- **Response 200:** new token pair (current session continues, unrestricted).
- **Errors:** `401 INVALID_CREDENTIALS`, `422 WEAK_PASSWORD`.
- **Side effects:** new hash; `mustChangePassword=false`; all **other** sessions revoked. **Audit:** `user.password_changed`.

### GET /me
- **Auth:** user. **Response:** `{ "id", "username", "mustChangePassword", "connection": { "id", "peer": { "id", "username" }, "conversationId", "since" } | null, "settings": { "maxVideoQuality" } }`

## 3. Devices and app version

### PUT /devices/push-token
- **Auth:** user. **Request:** `{ "fcmToken": string(1..4096) }`. **Response:** `204`.
- **Side effects:** stored on the current session; removed from any other session holding the same token.

### DELETE /devices/push-token
- **Auth:** user. **Response:** `204`. Clears the current session's token.

### GET /app/version
- **Auth:** none. **Rate limit:** 30/min per IP.
- **Response:** `{ "minSupportedVersionCode", "latestVersionCode", "latestApkSha256", "downloadAvailable" }` (§5a).

## 4. Connection (QR)

### POST /connection-qr
- **Auth:** user. **Rate limit:** 6/min, 60/h per user.
- **Request:** `{}`. **Response 201:** `{ "token": string(43), "qrPayload": "vaultchat://connect?v=1&t=…", "expiresAt" }`
- **Errors:** none specific: since D-21 a connected user may still show codes to connect with others.
- **Side effects:** supersedes previous unconsumed token. **Audit:** none (high volume, low value).

### POST /connection-requests
- **Auth:** user. **Rate limit:** 10/min per user.
- **Request:** `{ "token": string(43, base64url) }`
- **Response 201:** `{ "id", "status": "pending", "expiresAt" }`
- **Errors:** `410 QR_INVALID_OR_EXPIRED`, `409 ALREADY_CONNECTED`, `409 REQUEST_ALREADY_PENDING`.
- **Side effects:** consumes token; notifies owner (WS `connection_request.created`, FCM `conn_req`). **Audit:** `connection.request_created`.

### GET /connection-requests?direction=incoming|outgoing&status=pending
- **Auth:** user. **Response:** `{ "items": [ { "id", "direction", "peer": { "username" }, "status", "createdAt", "expiresAt" } ] }`. Only requests where the caller is requester or owner.

### POST /connection-requests/{id}/accept · /reject
- **Auth:** user, must be the **owner**. **Request:** `{}`.
- **Response 200:** accept → `{ "connectionId", "conversationId" }`; reject → `{ "status": "rejected" }`.
- **Errors:** `404 NOT_FOUND` (not owner or unknown), `409 REQUEST_NOT_PENDING`, `409 ALREADY_CONNECTED`.
- **Side effects:** accept creates `connections` + `conversations` + 2 `conversation_participants`; cancels other pending requests; notifies both. **Audit:** `connection.accepted` / `connection.rejected`.

### POST /connection-requests/{id}/cancel
- **Auth:** user, must be the **requester**. **Response:** `{ "status": "cancelled" }`. **Errors:** `404`, `409 REQUEST_NOT_PENDING`.

### GET /connections
- **Auth:** user. **Response:** `{ "items": [ { "id", "peer": { "id", "username" }, "conversationId", "createdAt", "unreadCount", "lastMessageAt": date-time | null } ] }`,
  every connection of the user, oldest first (D-21: up to nine). `unreadCount` counts the peer's messages after
  the user's read cursor. This is the app's chat list. No delete endpoint exists.
- `GET /me` keeps returning one `connection` (the oldest) for apps from before D-21.

## 5. Chat

**Implemented (slice 1).** All routes require the caller to be a participant of `{id}` (else `404`).
Request bodies of these routes are never logged. In slice 1 the app polls instead of using the WebSocket
(§10): `GET /messages` every 2 s and `POST /heartbeat` every 20 s while the chat is open.

### POST /conversations/{id}/enter
- **Request:** `{}`. **Response 200:** `{ "leaseId", "leaseTtlSeconds": 60, "heartbeatSeconds": 20, "epoch" }`
- **Side effects:** starts (or replaces) the caller's presence lease. A lease that had lapsed but was not
  yet swept is applied as an exit first. Peer presence is not returned (D-11 open).

### POST /conversations/{id}/heartbeat
- **Request:** `{ "leaseId": uuid }`. **Response:** `204`, lease extended by 60 s.
- **Errors:** `409 LEASE_EXPIRED` — the lease lapsed (the exit is applied now if the sweep had not yet)
  or was replaced. The client must enter again.

### POST /conversations/{id}/leave
- **Request:** `{ "leaveId": uuid }`. **Response 200:** `{ "epoch" }`.
- **Side effects:** the clear transaction ([07 §3.2](07-chat-and-disappearing-messages.md#32-leaving-the-chat-the-clear--post-apiv1conversationsidleave)) and ends the caller's lease. Idempotent by `leaveId`.
- **Audit:** none per clear (would leak chat-activity timing).

### GET /conversations/{id}/messages?afterSeq={n}&epoch={e}&limit={1..200}
- **Response 200:** `{ "epoch", "cleared": bool, "items": [ { "id", "seq", "senderId", "text", "createdAt" } ], "hasMore": bool, "reactions": [ { "messageId", "userId", "emoji" } ] }`
- `reactions` (D-25) lists every reaction in the conversation, not only on `items`, because history is
  read incrementally and a reaction can land on an older message.
- `cleared: true` means the client's `epoch` is stale: `afterSeq` is ignored, items start from the
  beginning, and the client must replace its state with them.

### POST /conversations/{id}/messages
- **Rate limit:** 30/min per user. **Body limit:** 16 KB.
- **Request:** `{ "clientMessageId": uuid, "epoch": int, "text": string(1..4000 code points after trimming; no NUL) }`
- **Response 201:** `{ "id", "seq", "epoch", "createdAt" }` (200 with the same body when that
  `clientMessageId` already exists — idempotent retry).
- **Errors:** `409 CONVERSATION_CLEARED` (stale epoch; read `GET /messages` for the current one),
  `422 MESSAGE_TOO_LONG`, `400 VALIDATION_FAILED` (empty after trimming, or NUL).
- **Side effects:** FCM `{"t":"msg"}` (normal priority, no content) to the recipient if they hold no
  active lease, at most one per minute.

### PUT /conversations/{id}/messages/{messageId}/reaction
- D-25. **Request:** `{ "emoji": string }`: exactly one RGI emoji (skin tones and ZWJ sequences
  included). Sets or replaces the caller's one reaction on that message; the sender may react to
  their own message. **Response:** `204`.
- **Rate limit:** 60 changes/min per user (120 requests/min per route).
- **Errors:** `400 VALIDATION_FAILED` (not a single emoji), `404 NOT_FOUND` (not a participant, or
  the message is gone: deleted messages can never be reacted to).
- **Side effects:** `chat.changed` to both participants.

### DELETE /conversations/{id}/messages/{messageId}/reaction
- Removes the caller's reaction. Idempotent. **Response:** `204`. Errors and side effects as for PUT.

### POST /conversations/{id}/read
- **Request:** `{ "seq": int }` — the highest sequence displayed. Monotonic (lower values ignored) and
  capped at the last allocated sequence. **Response:** `204`.

## 5a. App version

### GET /app/version
- **Auth:** none (an outdated app must still be able to read it). Rate-limited.
- **Response 200:** `{ "minSupportedVersionCode", "latestVersionCode", "latestApkSha256": hex | null, "downloadAvailable": bool }`
  from the Admin Console settings, unless an uploaded build (below) is at least as new: then its
  version and hash, with `downloadAvailable: true`.

### PUT /app/apk?versionCode={int}
- **Auth:** `Authorization: Bearer <APP_UPLOAD_TOKEN>` (the APK build workflow's token, not a user
  session; refused with `401` when the server has none). **Rate limit:** 10/h per IP.
- **Request:** `Content-Type: application/vnd.android.package-archive`, the APK as the body (≤ 150 MB,
  streamed to disk). **Response 200:** `{ "versionCode", "sha256", "size" }`.
- **Errors:** `415` other content type; `400 VALIDATION_FAILED` not a zip/APK; `409 CONFLICT` version not
  newer than the published one; `413 PAYLOAD_TOO_LARGE`.
- **Side effects:** replaces the published build. **Audit:** `app.apk_published` (version, hash, size).

### GET /app/apk
- **Auth:** user (not restricted). **Rate limit:** 20/h per IP.
- **Response 200:** the APK, `Content-Type: application/vnd.android.package-archive`, headers
  `X-Apk-Sha256`, `X-Apk-Version-Code`. `404` before the first upload. The app checks the hash before
  handing the file to Android's installer, which accepts it only if it is signed with the installed app's key.

Every request may carry `X-App-Version: <versionCode>`. If it is below `app.min_supported_version_code`,
every API route except this one answers `426 UPGRADE_REQUIRED`. This nudges updates; it is **not** a
security control (a request without the header is not refused).

## 6. Calls

All routes require the caller to be the caller or callee of `{id}` (else `404`).

### POST /calls
- *(Chat additions, 2026-11-13)* Messages carry `kind` (`"text"` or `"missed_call"`, then `text` is
  `"video"`/`"voice"` and `senderId` the caller) and `replyToId` (uuid or null). `POST
  /conversations/:id/messages` accepts an optional `replyToId` (a message of the same conversation;
  anything else is ignored). `POST /conversations/:id/typing` (empty body, 204, 40/min) relays the live
  signal `chat.typing {conversationId}` to the other participant; nothing is stored.
- *(Snaps, D-27, 2026-11-19; view once 2026-11-21)* `POST /connections/:id/snaps?kind=photo|video[&once=true]`
  with the raw body as `image/jpeg` (≤ 6 MB) or `video/mp4` (≤ 20 MB), checked by magic bytes → 201
  `{ id, streak }`; 30/min. `once=true` marks it view once. `GET /snaps` → `{ items: [{ id, connectionId,
  from: {id, username}, kind, viewOnce, createdAt }] }` (snaps waiting for the caller). `POST /snaps/:id/open`
  (empty JSON body) → the media bytes with their content type, `Cache-Control: no-store` and
  `X-Snap-View-Once: true|false`; the snap is deleted on the server in the same step, so a second open is 404.
  *(2026-12-24)* With `?again=true` the server keeps the bytes in memory for at most 5 minutes, so the same person can open it again after a
  broken download, until `POST /snaps/:id/received` (empty JSON body → 204) says it arrived.
  `GET /connections` items gain `streak` and `pendingSnaps`. Live signal `snap.changed {connectionId}`;
  push `{t: "snap"}`. 503 `SNAPS_UNAVAILABLE` without `SNAPS_DIR`.
- **Request:** `{ "connectionId": uuid, "kind": "video"|"voice"|"talk" }`. `talk` is the walkie-talkie
  (D-26): the callee is woken by a `talk` push or signal, accepts by itself and gets a listen-only token;
  the server gives up after 25 s without an accept and ends it 10 s (plus 8 s to connect) after the accept
  (`endReason: "talk_limit"`).
- **Response 201:** `{ "callId", "status": "ringing", "livekitUrl": "wss://rtc.<domain>", "livekitToken", "maxVideoQuality", "ringTimeoutSeconds" }`
- **Errors:** `404` (not a member of the connection), `409 CALL_IN_PROGRESS` (this pair, or the caller, already has a live call; the app then reads `GET /calls/current`), `409 PEER_BUSY` (the other person is in a call with someone else, D-21; since 2026-11-22 a voice or video attempt then leaves a "Missed call" line in their chat with the caller, never for the walkie-talkie). Starts are serialised per person with PostgreSQL advisory locks on both user ids, so people calling one person at the same moment create only one call, `503 MEDIA_UNAVAILABLE` (LiveKit not configured or unreachable).
- **Side effects:** creates LiveKit room (max 2), call row; WS `call.incoming` + FCM `call` to callee. **Audit:** none (calls table is the record).
- **Rate limit:** 10/min per user.

### POST /calls/{id}/accept
- **Callee only.** **Response 200:** `{ "livekitUrl", "livekitToken", "maxVideoQuality" }`. **Errors:** `409 CALL_NOT_ACTIVE` (already cancelled/missed/answered).
- **Side effects:** `accepted`; WS `call.accepted` to caller.

### POST /calls/{id}/decline
- **Callee only.** `{}` → `200 { "status": "declined" }`; room deleted; WS `call.declined`.

### POST /calls/{id}/cancel
- **Caller only, while ringing.** → `cancelled`; room deleted; WS + FCM `call_end` to callee.

### POST /calls/{id}/end
- **Either participant.** **Request:** `{ "reason": "hangup"|"network_lost"|"error" }` → `200 { "status": "ended" }`. Idempotent.
- **Side effects:** room deleted; WS `call.ended` to both.

### POST /calls/{id}/token
- Only while `accepted`/`active` (caller also while `ringing`). Returns a fresh `livekitToken`. **Rate limit:** 10/min per user.

### GET /calls/current
- Returns `{ "call": <call> | null }` — the user's ringing/accepted/active call. Polled by the app while open until push notifications exist.

### GET /calls/{id}
- **Response:** `{ "id", "kind", "status", "callerId", "calleeId", "createdAt", "acceptedAt", "endedAt", "endReason" }`.

### POST /calls/{id}/diagnostics
- **Request:** `{ "summary": object (schema-validated, ≤ 8 KB) }` once per user per call. **Response:** `204`.

### POST /internal/livekit/webhook
- **Auth:** LiveKit-signed `Authorization` header verified with `WebhookReceiver`; reachable only on the
  internal Docker network (Traefik does not route `/internal/*`).
- Handles `participant_joined`, `participant_left`, `room_finished`. Unknown rooms ignored. **Response:** `200`.

## 7. Location sharing (Implemented 2026-11-02, D-06)

All three need a signed-in, unrestricted user. Response body for each: `{ enabled, consentVersion,
currentConsentVersion, precision, lastSentAt, lastViewedByAdminAt }` (`enabled` is true only with the
current consent version).

- `GET /consents/location-sharing` — the consent text `{ id, version, title, points[], agree }`, read only from
  `backend/consents/location-sharing.json` ([docs/consents](consents/README.md)). The app shows it as sent.
- `GET /location-sharing`
- `PUT /location-sharing` — `{ "enabled": true, "consentVersion": 1, "precision": "precise"|"approximate" }`
  (`409 CONSENT_OUTDATED` for another version) or `{ "enabled": false }` (deletes the stored point). 20/min.
- `PUT /location-sharing/current` — `{ "lat", "lng", "accuracyM", "capturedAt", "precision" }`; lat ∈ [-90, 90],
  lng ∈ [-180, 180], accuracyM ∈ (0, 100000], capturedAt ISO time no more than 1 h old or 5 min ahead.
  Stored rounded (5 decimals precise, 2 approximate), replacing the previous point. `409 SHARING_DISABLED`
  when off. 6/min.
- `GET /location-sharing/connections` — the Map (D-06 as widened 2026-11-19): `{ me, people[] }`, where `me` is the
  user's own latest point `{ lat, lng, accuracyM, capturedAt }` or null, and each of `people` is
  `{ connectionId, username, lat, lng, accuracyM, capturedAt }` — the latest point of a connected person who is
  sharing under the current consent version (others are left out). Never the history. `409 SHARING_DISABLED`
  when the asking user is not sharing. 30/min.

Admin Console: the Users page shows each user's sharing state; `GET /admin/users/{id}/location[?p=n]` shows the
last 10 points (newest first) and the selected one (latest by default) on an embedded OpenStreetMap map — the only
admin page whose CSP allows `frame-src https://www.openstreetmap.org` — writes audit `admin.location_viewed` and sets
`last_viewed_by_admin_at`.

## 8. Health

| Route | Auth | Response |
|---|---|---|
| `GET /healthz` | none | `200 {"status":"ok"}` if the process is running (liveness) |
| `GET /readyz` | none | `200` if DB reachable and migrations current; `503` otherwise. No version or dependency details exposed publicly |

Detailed health (LiveKit reachability, FCM config, disk, backups) is shown only in the Admin Console.

## 9. Admin Console routes (localhost listener)

Server-rendered pages; POST forms with CSRF token; session cookie. All require admin session + TOTP-completed login.

| Method & route | Action | Audit |
|---|---|---|
| `GET/POST /admin/login` | Username + password + TOTP | `admin.login_succeeded` / `admin.login_failed` |
| `POST /admin/logout` | | `admin.logout` |
| `GET /admin/users` | List users | — |
| `POST /admin/users` | Create user (only if < 2) → shows temporary password once | `admin.user_created` |
| `POST /admin/users/{id}/reset-password` | Temporary password shown once; sessions revoked | `admin.user_password_reset` |
| `POST /admin/users/{id}/revoke-sessions` | | `admin.user_sessions_revoked` |
| `POST /admin/users/{id}/disable` · `/enable` | | `admin.user_disabled` / `admin.user_enabled` |
| `POST /admin/sessions/{id}/revoke` | | `admin.session_revoked` |
| `GET /admin/health` | Health page | — |
| `GET /admin/errors`, `POST /admin/errors/{id}/ack` | | `admin.error_acknowledged` |
| `GET /admin/calls` | Last 30 days metadata + diagnostics | — |
| `GET/POST /admin/settings` | Allow-listed keys only | `admin.setting_changed` |
| `GET /admin/ai` | AI companies for saving tips (D-39): model, last 4 characters of the key, in use | — |
| `POST /admin/ai` | Save a key and/or model | `admin.ai_saved` |
| `POST /admin/ai/test` | Try the saved key with a made-up month | — |
| `POST /admin/ai/use` · `/remove` | Use this company · remove its key | `admin.ai_used` / `admin.ai_removed` |
| `GET /admin/audit` | Read-only | — |
| `POST /admin/account/password`, `POST /admin/account/totp` | | `admin.password_changed`, `admin.totp_reset` |

## 10. WebSocket contract — `GET /api/v1/ws`

**Implemented** as a **change-signal** channel (simpler than the earlier full-event design, and it carries
no message text): the server says *what* changed, by ID, and the app re-reads it over REST. Every rule —
authorization, epochs, deletion — therefore lives only in the REST handlers.

- Upgrade request carries `Authorization: Bearer <access token>` (OkHttp supports headers on the
  handshake). Tokens are **not** accepted in the URL (URLs end up in logs). No token → `401`;
  must-change-password session → `403`.
- The socket lives at most until the access token expires: the server closes with `4401`; the app
  refreshes the token and reconnects (no in-band renewal). Logout, revocation, password reset or a
  disabled account close it with `4403` within a minute (periodic session re-check).
- Server ping every 25 s; a missed pong drops the socket. The app reconnects with backoff (1, 2, 4 … max
  30 s). Max frame 16 KB. The app sends only Jet Duel's game frames (below, since 2026-12-05; before that it sent
  nothing; Arrow Duel's shots go over REST, §13); more than 60 frames/second closes the socket (`1008`, was 20). A frame that does not fit, or that the game
  refuses, is dropped without an answer.
- The app keeps the socket open only while it is signed in and in front; in the background, calls arrive
  by FCM (docs/10).

Envelope: `{ "type": string, "data": object }`

| Direction | Type | Data | App reaction |
|---|---|---|---|
| S→C | `ready` | `{}` | — |
| S→C | `chat.changed` | `{ conversationId }` | New message or deletions: `GET /conversations/{id}/messages` now |
| S→C | `call.changed` | `{ callId }` | Incoming call or status change: `GET /calls/current` now |
| S→C | `connection.changed` | `{ requestId }` | Pairing request made, answered or withdrawn (sent to both people): re-read requests now |
| S→C | `game.changed` | `{ connectionId }` | Arrow Duel or Jet Duel invited, accepted or ended (both people): `GET /connections/{id}/game` now |
| S→C | `game.shot` | `{ gameId, seq, vx, vy, kind, x?, y? }` | Arrow Duel: the other archer shot (`POST /games/{id}/shots`) from (`x`, `y`): fly it here |
| C→S | `game.move` | `{ gameId, x, y, vx, vy, aim, f }` | Jet Duel, and Arrow Duel since 2026-12-06 (`aim` 0, `f` flying 1 / on the ground 4): this player's place (metres), speed, aim (radians) and flags, about 15 a second; relayed as is |
| S→C | `game.move` | the same | The other player's place: draw them there (game signals carry values, all numbers) |
| C→S | `game.fire` | `{ gameId, seq, x, y, angle, weapon: pistol \| rifle }` | Jet Duel: a shot left this player's gun |
| S→C | `game.fire` | the same | The other player fired: fly the bullet here |
| C→S | `game.hit` | `{ gameId, seq, part: head \| body \| legs }` | Jet Duel: this player's bullet `seq` struck the other player |
| S→C | `game.hit` | `{ gameId, seq, part, hp, lives, weapon, kind, target: you \| peer }` | Jet Duel: to both, who was hit, with what is left (a lost life refills `hp`), `kind` `normal`. Arrow Duel: to both too (`weapon` `bow`, `kind` the arrow; ice freezes the bow 2 s) |
| S→C | `wellness.changed` | `{}` | Water or medicine reminders (D-37) of this user or a connected person changed: `GET /wellness` now |
| S→C | `finance.changed` | `{}` | The finance (D-39) of this user or a connected person changed: re-read the shown month if it is open |
| S→C | `treat.changed` | `{ connectionId }` | Party/Date/Gift buckets changed (D-34): `GET /connections/{id}/treats` now |

Signals are best effort. Polling stays as the fallback: the chat polls every 2 s without a socket and
every 10 s with one; the incoming-call check every 3 s / 15 s; the pairing screens every 3 s / 15 s. The chat heartbeat stays on REST
(`POST /conversations/{id}/heartbeat`).

## Disappearing timer (D-30, 2026-11-20)

- `GET /conversations/{id}/messages` also returns `disappearSeconds` (null = Off, or 60, 300, 3600, 86400) and
  `peerReadSeq` (how far the other person has read; the caller's messages up to it show as "Read").
- `PUT /conversations/{id}/disappearing` — `{ "seconds": null | 60 | 300 | 3600 | 86400 }` → `{ disappearSeconds }`.
  Applies to both participants; writes a message of kind `disappear` (body = seconds or `off`) from the caller.
  A repeated value changes nothing. 20/min. `400 VALIDATION_FAILED` for any other value.
- Message `kind` may be `disappear`. Reading a message (`POST /conversations/{id}/read`) sets its `seen_at`; the
  timer sweep deletes messages `seen_at + disappear_seconds` after they were seen and bumps the epoch.

## Notes (D-31, 2026-11-23)

A signed-in, unrestricted user's own notes and, since 2026-11-23, those of the people they are connected with. Only
the writer can change or delete a note; connected people can add lines. A note the caller may not see answers
`404 NOT_FOUND`. A note is `{ id, title, body, mine, authorUsername, lines[], createdAt, updatedAt }`, where each line
is `{ id, body, authorUsername, mine, createdAt }`, oldest first.

- `GET /notes` → `{ items[] }`: own and connected people's notes, newest change first.
- `GET /notes/{id}` → one note the caller can see (2026-12-23).
- `POST /notes` — `{ "id"?: uuid chosen by the phone, "title"?: string ≤ 200, "body"?: string ≤ 20000 }` → `201` with the note. `409 CONFLICT` at
  2 000 notes. 60/min. With an `id` that is already the caller's note, its text is saved into that note, so sending a note again after a
  lost answer makes no second one; someone else's `id` → `409`.
- `PATCH /notes/{id}` — at least one of `title`, `body` (same limits) → the note. The writer only. 240/min.
- `DELETE /notes/{id}` → `204` (the writer only; its lines go with it).
- `POST /notes/{id}/lines` — `{ "body": string, 1–2000 characters, not only spaces }` on a note the caller can see →
  `201` with the note; the note moves to the top. `409 CONFLICT` at 500 lines. 60/min.
- `DELETE /notes/{id}/lines/{lineId}` → `204`. The line's author, or the note's writer, may remove it; otherwise `404`.

Unknown fields, longer text or a non-uuid id → `400 VALIDATION_FAILED`.

Live notes (2026-11-26): every create, edit, delete and added or removed line sends the WebSocket signal
`{ "type": "notes.changed", "data": { "noteId" } }` to the writer and the people they are connected with; the app
reads that note again. Answers longer than 1 KB are gzipped when the phone accepts it.

## Profile: avatars and nicknames (D-32, 2026-11-23)

- `GET /me` also returns `avatar` (string or null).
- `PUT /me/avatar` — `{ "avatar": null | one of fox, panda, koala, lion, tiger, bear, bunny, cat, dog, frog, monkey,
  penguin, owl, unicorn, octopus, whale, turtle, bee, butterfly, flower, sun, moon, star, heart }` → `{ avatar }`. 30/min.
- `PUT /connections/{id}/nickname` — `{ "nickname": string ≤ 40 after trimming | null }` (blank or null removes it) →
  `{ nickname }`. Only for the caller's own connection, else `404`. Each real change writes a chat message of kind
  `nickname` (body `{"from","to"}`, sender the caller); a repeat changes nothing. 20/min.
- `GET /location-sharing/connections` (Map) also carries `me.avatar` and, per person, `avatar` and `nickname` (2026-11-25).
- Connections (`GET /connections`, `GET /me`'s `connection`) carry `peer.avatar` and `nickname` (the caller's own name
  for the peer, or null). Notes carry `authorAvatar` and `authorNickname`; lines carry `authorNickname`.

## 13. Arrow Duel and Jet Duel (D-33, 2026-12-04; guns and jetpacks 2026-12-05; both games since 2026-12-06)

Games are held in the server's memory only (no table, nothing in backups). Only the two people on a connection see its
game; anyone else gets `404`. There are two games (owner 2026-12-06: "dono alag game rahenge"): **Arrow Duel**
(`kind: "arrow"`, archery with 100 arrows and special arrows, as on 2026-12-04) and **Jet Duel** (`kind: "jet"`, a
jetpack shooter on a big map with a pistol and a rifle, 2026-12-05). One game at a time per connection. A game object:

```
{ id, connectionId, kind: "arrow" | "jet", state: "invited" | "playing" | "over", invitedByYou, seed, yourHp, peerHp,
  yourLives, peerLives, yourArrows, peerArrows, peerUsername, winner: "you" | "peer" | null,
  endReason: "won" | "time" | "arrows" | "left" | "declined" | "cancelled" | "expired" | "idle" | null, treat,
  startsAt: ISO | null, endsAt: ISO | null }
```

`yourArrows`/`peerArrows` are 0 in a Jet Duel; `endsAt` is null in an Arrow Duel.

- `GET /games` → `{ games }`: the caller's invited or running games (the app checks it on the chat screens). 60/min.
- `GET /connections/{id}/game` → `{ game | null }`: the game on that connection, finished ones for 5 min. 120/min.
- `POST /connections/{id}/game` `{ kind?: "arrow" | "jet" }` → `201` game: invites the other person to that game
  (no `kind`: `jet`, what the app of 2026-12-05 sends; push `{"t":"game","id":"<connectionId>"}`, high priority, 60 s).
  `409` while a game there is invited or running. An invite not answered in 60 s ends `expired`. 10/min.
- `POST /games/{id}/accept` `{}` → game: only the invited person; shooting may start 3 s later; a Jet Duel lasts 6
  minutes from then (`endsAt`). 20/min.
- `POST /games/{id}/leave` `{}` → game: declines (`declined`), withdraws one's own invite (`cancelled`) or leaves a
  running game (`left`, the other person wins). 20/min.
- Each player has 10 lives of 100 health (owner 2026-12-04): health at 0 costs a life and refills to 100; the last life
  ends the game `won`.
- A running game with no movement, shot or hit for 2 minutes ends `idle`.

**Arrow Duel** (shots and hits over REST, `409` for a Jet Duel; since 2026-12-06 the archers' places over the
WebSocket):

- Archers move (owner 2026-12-06): each walks up to 3 m either way from its pillar and rises up to 4.5 m on a jetpack
  with 1.6 s of fuel, to dodge. Its phone sends `game.move` (§10) about 15 times a second while it moves; the server
  refuses places off the 40 × 16 m field (a few metres to spare) and relays the rest to the other phone.
- `POST /games/{id}/shots` `{ seq: 1..1e6, vx, vy: −60..60, kind?: normal | fire | ice | lightning | axe | bomb, x?, y? }`
  → `204`, and `game.shot` (with `x`, `y` when given) to the other person. `x`, `y` (both or neither, on the field):
  where the arrow left the bow; an app from before 2026-12-06 sends none (its archer never moves). `409` before the start, for a `seq` not above the last, or with no arrows left
  (100 each, owner 2026-12-04); `429` within 600 ms of the last shot, while frozen by ice, or before the special arrow's
  own wait is over (fire 6 s, ice 8 s, lightning 6 s, axe 9 s, bomb 10 s; the freeze and the waits less 1.5 s for
  network delays). The app takes back a refused shot. 90/min.
- `POST /games/{id}/hits` `{ seq, part: head | body | legs | splash | miss, by?: "peer" }` → game: how arrow `seq`
  ended. With `by: "peer"` (since 2026-12-06) the caller is the archer the other person's arrow flew at: its phone
  checks the arrow against where its archer really was, so a dodge counts. Without `by` (an app from before) the
  shooter tells about its own arrow. Each arrow once, whoever tells first (`409` otherwise), `splash` only for a bomb. Damage head 34, body 20, legs 12 times
  the arrow's factor (fire 1.3, lightning 0.9, axe 1.6, bomb 1.2), splash 16; an ice hit freezes the target's bow 2 s.
  Both get `game.hit` (`target` `you` / `peer`). When both have shot all 100 and every arrow is reported (or 9 s after the last shot), it
  ends `arrows`: more lives win, then more health; equal is a draw. 90/min.

**Jet Duel** (over the WebSocket, §10; frames for an Arrow Duel are dropped):

- `seed` builds the same map on both phones (72 × 32 m, mirrored); the inviter starts on the left. `game.move` is
  refused off the map (with a few metres to spare) or faster than 60 m/s. `game.fire` is refused before the start,
  while the player is down after losing a life, for a `seq` not above the last, or sooner than half the gun's gap after
  its last shot (pistol 300 ms, rifle 110 ms; half for network delays). `game.hit` counts each shot once; damage pistol
  head 30, body 18, legs 12; rifle 14, 9, 6. Hits on a player who is down (2.5 s after losing a life) do not count.
- When the 6 minutes are up it ends `time`: more lives win, then more health; equal is a draw.

## 14. Party, Date and Gift buckets (D-34, 2026-12-04)

A duel (either game) won by play (`endReason` `won`, `time` or `arrows`, not `left`) draws party, date, gift or nothing, 25 % each (owner
2026-12-04); a party, date or gift is added as one item owed by the loser. The game object then carries
`treat: "party" | "date" | "gift" | "empty"` ("empty": the draw gave nothing; null when there was no draw). Only the two people on the connection see
them (`404` otherwise). An item:

```
{ id, kind: "party" | "date" | "gift", owedByYou, status: "owed" | "submitted" | "done", hasPhoto, createdAt, submittedAt, doneAt }
```

- `GET /connections/{id}/treats` → `{ counts: { party|date|gift: { done, total } }, items }`, newest first. 120/min.
- `POST /treats/{id}/photo`, body a JPEG (`Content-Type: image/jpeg`, ≤ 2 MB, else `413`/`415`) → item `submitted`.
  Only the loser, only while `owed` (`409`). The app takes it with the camera only (owner). 10/min.
- `POST /treats/{id}/approve` `{}` → `done` (the photo is kept); `POST /treats/{id}/reject` `{}` → `owed` again, the
  photo deleted (owner). Only the winner, only while `submitted` (`409`). 30/min.
- `GET /treats/{id}/photo` → the JPEG, for either person; `404` when there is none. 120/min.
- `GET /connections` rows carry `treats: { party, date, gift: { done, total } }`.
- WebSocket `treat.changed { connectionId }` to both people on any change; a content-free `{"t":"msg"}` push to the
  person who must act next (shown as "New notes added").


## 15. Water and medicine reminders, clock alarms (D-37, D-38, 2026-12-22; for a connected person D-40, 2026-12-23)

The user's own reminders and those of the people they are connected with. `day` is the user's own calendar day
(`YYYY-MM-DD`, at most about two days from the server's date, else `400`); `minute` is minutes after midnight (0–1439). The phone
makes the ids of glasses and medicines (UUID), so a request repeated after a lost answer counts once. Writes answer
`204`, 120/min each. Only the user changes their own (`404` for someone else's medicine; deleting someone else's does nothing).

- `GET /wellness?day=` → `{ people: [{ mine, username, nickname, avatar, water: { enabled, goal, startMinute, endMinute,
  intervalMinutes, drinks: [{ id, at }] }, medicines: [{ id, name, dose, times, doses: [{ minute, status: "taken" | "skipped", at }] }] }] }`,
  the user first; `drinks` and `doses` of that day only.
- `PUT /wellness/water` `{ enabled, goal: 1–20, startMinute, endMinute, intervalMinutes: 30–480 }` (start before end).
- `PUT /wellness/water/drinks/{id}` `{ day }`: one glass (at most 60 a day, else `409`); `DELETE` takes it back.
- `PUT /wellness/medicines/{id}` `{ name: 1–60 characters, dose: 0–60, times: [1–8 minutes] }` adds or changes (at most 30, else
  `409`); `DELETE` removes it with its doses.
- `PUT /wellness/medicines/{id}/doses/{day}/{minute}` `{ status }`; `DELETE` clears it.
- `GET /wellness` people also carry `alarms: [{ id, minute, days, label, enabled, sound, task, snoozeMinutes }]` (D-38).
- `PUT /wellness/alarms/{id}` `{ minute, days: 0–127, label: ≤ 40 characters, enabled, sound: "nature" | "ringtone", task: "shake" | "sums",
  snoozeMinutes: 0–30 }` adds or changes a clock alarm (at most 30, else `409`); `DELETE` removes it. `days` has one bit per weekday,
  Monday 1 to Sunday 64; 0 rings once.
- For a connected person (D-40; `404` for anyone else): `PUT /wellness/people/{username}/medicines/{id}` with the body above, and
  `PUT /wellness/people/{username}/water` `{ goal, startMinute, endMinute, intervalMinutes }`; `DELETE` of either stops it. Only whoever
  set it changes it (`404` otherwise). The person removes it with `DELETE /wellness/medicines/{id}` or
  `DELETE /wellness/water/from/{username}`, and marks its doses like their own.
- `GET /wellness`: `medicines[].setBy: { username, nickname } | null` and `givenWater: [{ goal, startMinute, endMinute, intervalMinutes,
  setBy }]`. The user's own row has all that others set for them; someone else's row only what the user set.
- WebSocket `wellness.changed` to the user and everyone connected with them on any change. A push only for what someone sets, changes
  or removes for another person: `{"t":"wellness"}` to that person, whose phone then reads and rings it (docs/10).

## 16. Monthly finance (D-39, 2026-12-23)

The user's own months and those of the people they are connected with. Amounts are whole paise; `month` is `YYYY-MM`, `day`
`YYYY-MM-DD` (from 60 months back to one day ahead, else `400`). The phone makes the ids of entries (UUID), so a request
repeated after a lost answer counts once. Writes answer `204`. Only the user changes their own (`404` for changing someone
else's entry; deleting someone else's does nothing).

- `GET /finance/{month}` → `{ ai: { company, left } | null, people: [{ mine, username, nickname, avatar, goal, score: { total, saving,
  goal, better } | null, opening, history: [{ month, income, expense, putAside }], entries: [{ id, day, kind, amount, category, note }],
  tips: { summary, tips: [{ title, detail, saves }], at } | null }] }`, the user first. `history` is the asked month and the five
  before it, oldest first. `opening` is the balance carried over from all earlier months: income − expenses − money put aside (may be
  negative). `ai` is null while no company is in use; `left` is how many tips can still be asked for today.
- `PUT /finance/entries/{id}` `{ day, kind: "income" | "expense" | "saving", amount: 1–2000000000, category, note: ≤ 60 characters }`
  adds or changes (at most 500 a month, else `409`); `DELETE` removes. Categories: income `salary business freelance interest gift
  refund other`; expense `food eatingout rent bills travel shopping health education family fun loan other`; saving `bank deposit
  investment gold emergency other`.
- `PUT /finance/goal` `{ goal: paise | null }`: to save each month.
- `POST /finance/{month}/tips` → `204`: sends the month's entries, with notes, and the totals of the months before to the AI
  company in use and keeps the answer. `409` for an empty month, `429` after 5 a day, `503 AI_UNAVAILABLE` when no company is
  in use or it failed (not counted). It can take up to two minutes.
- WebSocket `finance.changed` to the user and everyone connected with them on any change.

## 17. Loans and EMIs (D-42, 2026-12-23)

The user's own loans; nobody else can read or change them (`404`). Amounts are whole paise, `rate` is hundredths of a percent a year
(0–6000, or null when not known), days are `YYYY-MM-DD`. The phone makes the ids of loans and payments, so a repeated request counts
once. Writes answer `204`.

- `GET /loans` → `{ ai: { company, left } | null, loans: [{ id, name, kind, emi, rate, tenure, paid, left, balance, nextAmount, nextDue,
  dueDay, auto, payments: [{ id, kind, due, day, amount }] }], income, financeIncome, expenses, emis, extra, pace, faster, first, advice }`.
  `nextAmount` and `nextDue` are null once a loan is finished; `payments` are the last 24, newest first. `financeIncome` and `expenses`
  are the average of the last three full months of Finance (this month if there are none), without loan entries. `pace` (EMIs only) and
  `faster` (with `extra`, and finished EMIs moved on) are `{ months, freeBy: "YYYY-MM", interest } | null`; `first` is the loan extra
  money goes to first. `advice` has the shape of `tips` in §16.
- `PUT /loans/{id}` `{ name: 1–40, kind, emi: 100–2000000000, rate, tenure: 1–480, paid: < tenure, nextDue, auto? }` adds or changes (at most 30,
  else `409`); unchanged numbers keep the exact balance. `nextDue` from 400 days back to 800 ahead. Kinds: `home car bike personal
  education gold card gadget family other`. `DELETE` removes the loan and its payments, not the Finance entries made with them.
- `POST /loans/{id}/payments` `{ id, kind: "emi", due, day, finance }` or `{ id, kind: "extra", amount, day, finance }`. `due` is the EMI
  being paid; `409` when it is no longer the next one. `finance: true` adds an expense `loan` under the same id, with the note "EMI" or
  "Extra payment". `DELETE /loans/{id}/payments/{paymentId}` takes back the last payment (else `409`) and the Finance entry made with it, not one the user typed.
- `auto` (on for a new loan when left out, otherwise kept): from 04:00 UTC of its due day the server marks the EMI as paid, with that day,
  and adds the expense; checked every 10 minutes, missed ones are caught up, each in its own month, also those due
  before the loan was added. A `loan` expense of the same amount already noted in that month is used instead of adding another; it then
  belongs to the payment, and taking the payment back removes it. An EMI that was taken back waits for `POST …/payments`, and so do the ones after it.
- `PUT /loan-plan` `{ income: paise | null, extra: paise }`.
- `POST /loan-plan/advice`: sends the loans with their names, the income, monthly expense totals by category and the two calculations to the
  AI company in use and keeps the answer. `409` without an open loan, `429` after 5 a day, `503 AI_UNAVAILABLE` as in §16.

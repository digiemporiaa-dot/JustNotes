# Implementation Plan and Status

This file tracks what has **actually** been built and verified. Design lives in the numbered docs
(`docs/00`–`docs/18`); the longer-term phase rationale is in [18-roadmap.md](18-roadmap.md).

Status words: **Done (verified)** = built and checked by the tests/commands listed; **Done (unverified)** =
written but not compiled or run; **Not started**; **Blocked**.

Last updated: 2026-10-26 (UTC). Rows in the earlier phase tables that later work completed point to
where it was done; nothing below has been run on a phone or on the VPS.

## Phase order

| # | Phase | Status |
|---|---|---|
| 1 | Foundation | **Done** — backend verified locally and in CI; Android builds, unit-tests and lints in CI. Not yet launched on an emulator/device |
| 2 | Authentication and Admin Console | **Done (backend verified; Android verified in CI, not yet on a device)** — see below |
| 3 | QR connection (moved before calling, Q-1) | **Done (backend verified; Android logic verified on JVM and against the real backend; screens compiled in CI, not yet on a device)** |
| 4 | Calling | **In progress (slices 1–2 built; core-telecom behind a build flag)** — server + app logic verified; real media and real push untested (no LiveKit server, Firebase project or phones available here). See below |
| 5 | Text chat | **Slice 1 built** — backend verified; app logic verified on JVM and against the real backend; screens compiled in CI; not yet on a device. See below |
| 6 | Security and reliability | **Slice 1 built** — see below; deployment-side items wait for the VPS |
| 7 | Private release | Not started |

Current totals (2026-10-27): backend 121 tests against PostgreSQL 16; Android 81 JVM unit tests; CI green
on every job (backend, android incl. release build, repo secret scan, images, database-roles).

### Q-1 (decided 2026-10-24): QR connection before calling

The owner replied "Go" to the recommendation, so QR connection was built before calling, because calls
require an accepted connection. The calling design is unchanged.

## Phase 1 — Foundation

### Backend (`backend/`)

| Item | Status | Evidence |
|---|---|---|
| Project structure (TypeScript, ESM, Node ≥ 22.12) | Done (verified) | `npm run typecheck`, `npm run build` |
| Type-safe env validation (zod); errors never echo values | Done (verified) | `test/config.test.ts` |
| Fastify app: random request IDs (client IDs ignored), body limit, `trustProxy` only for configured proxies | Done (verified) | `test/health.test.ts`, `test/errors.test.ts` |
| Uniform error format; unknown fields rejected; no stack traces/internal messages | Done (verified) | `test/errors.test.ts` (400/404/413/415/409/500 cases) |
| Logging with redaction (auth headers, cookies, passwords, tokens, message text, coordinates); no query strings or client IPs in request logs | Done (verified) | `test/logging.test.ts` |
| `/healthz`, `/readyz` (DB reachability + pending-migration check, no details in public responses) | Done (verified) | Unit tests + integration tests against PostgreSQL 16 + manual run |
| Prisma 7 + `@prisma/adapter-pg`; `prisma.config.ts`; schema with **no models** (none needed yet) | Done (verified) | `prisma validate`, `prisma generate`, `prisma migrate status` against local DB |
| Graceful shutdown (SIGTERM/SIGINT, forced-exit timeout) | Done (verified) | Manual: exit code 0 in ~16 ms, also with an idle keep-alive connection open |
| Starts with DB down; `/readyz` → 503; bad config → exit 1 naming variables only | Done (verified) | Manual runs |
| ESLint (typescript-eslint) | Done (verified) | `npm run lint` |
| `.env.example` with placeholders only | Done | Reviewed |
| Dependency audit | Done (verified) | `npm audit`: 0 vulnerabilities |
| Admin listener (port 3001) | Done in Phase 2 | See Phase 2 (Admin Console) |
| Rate limiting | Done in Phase 2 | See Phase 2 (brute-force protection) |
| Dockerfile | Done in Phase 6 | See Phase 6 (`backend/Dockerfile`, CI `images` job) |

### Android (`android/`)

| Item | Status | Evidence |
|---|---|---|
| Gradle project (wrapper 8.14.3, AGP 8.7.3, Kotlin 2.1.0, Compose BOM 2024.12.01, minSdk 29, target/compile 35) | Done (builds in CI) | Not buildable in this environment (`dl.google.com` blocked); every Android change since CI run #1 is compiled, unit-tested and linted there |
| App entry point (`VaultChatApplication`, `MainActivity`, manual DI `AppContainer`) | Done (compiles in CI) | Not run on a device |
| Navigation (type-safe Compose routes: Login → Home) | Done (compiles in CI) | Not run on a device |
| Login screen + ViewModel (validation, loading, errors, server-reachability banner) | Done (compiles in CI) | Not run on a device |
| Sign-in | Phase 1 placeholder (never succeeded) replaced by the real `RemoteAuthRepository` in Phase 2 | See Phase 2 |
| Theme (Material 3, light/dark, single accent) and reusable components | Done (compiles in CI) | Not run on a device |
| Permission architecture (`AppPermission`, `PermissionStatusResolver`, `rememberPermissionRequest`, `openAppSettings`) | Done (unverified for Android parts) | Resolver logic verified by JVM unit tests |
| Release hardening: HTTPS-only network config, cleartext only in debug for the emulator host, no backups, R8 | Done (release APK builds in CI) | Not run on a device; see Phase 6 |
| Platform-independent code (`domain/`, `data/`) | Done (verified on plain JVM) | Compiled with Kotlin 2.1.0 + serialization plugin; 16 JUnit tests pass; `ApiClient.checkHealth()` returned `Reachable` against the real local backend |
| CI (`.github/workflows/ci.yml`) runs `testDebugUnitTest`, `assembleDebug`, `lintDebug` on GitHub's runner (which has the Android SDK) | Done (verified) | CI run #1 (commit 0a2bb32): backend and android jobs both green |

### Development environment

| Item | Status |
|---|---|
| `deploy/docker-compose.dev.yml` (PostgreSQL 16 bound to 127.0.0.1) | Done; `docker compose config` validates. Not run (no Docker daemon in this environment) |
| CI backend job with a PostgreSQL service | Done (verified): green in CI run #1 |

### Commands used to verify (2026-10-24)

```bash
cd backend
npm ci
npm run typecheck && npm run lint
TEST_DATABASE_URL=postgresql://…@127.0.0.1:5432/vaultchat_test npm test   # 26 tests, 5 files, all passed
npm run build && npm audit                                                # 0 vulnerabilities
npx prisma validate && npx prisma migrate status
```

Android JVM-only check (scratch, outside the repo): `kotlinc` 2.1.0 (embeddable compiler) over
`app/src/main/java/app/vaultchat/{domain,data}` and `app/src/test`, then JUnit 4.13.2 → `OK (16 tests)`.

### Phase 1 exit criteria

- [x] Backend starts, validates config, serves health/readiness, shuts down cleanly — verified.
- [x] Database connectivity and migration tooling — verified against local PostgreSQL 16.
- [x] Automated backend tests — 26 passing.
- [x] **Android project builds and unit tests pass with the Android toolchain** — CI run #1 green.
- [ ] Android app launches on an emulator/device and shows the login screen — not yet done.

### Blockers

| Blocker | Impact | Needed |
|---|---|---|
| Android SDK / Google Maven unreachable from this environment | Android compiles only in CI, not here | Resolved by the CI `android` job. Library versions may still be bumped to current stable |
| No Docker daemon here | Dev compose file not exercised | Run locally |

## Phase 2 — Authentication and Admin Console

### Backend

| Item | Status | Evidence |
|---|---|---|
| Migration `phase2_accounts_sessions_audit`: `users`, `admin_accounts`, `sessions`, `admin_sessions`, `audit_events` + CHECKs (slot ∈ {1,2}, singleton admin, username format, revoke reasons) and partial indexes | Done (verified) | Applied to local PostgreSQL 16; inserting a third user (slot 3) rejected by the database |
| Argon2id (m=46 MiB, t=1, p=1) with rehash-on-login, dummy verification for unknown usernames, common-password list | Done (verified) | Unit + integration tests. Measured ≈73 ms per verify in this container — below the 100–500 ms target in docs/04; **re-benchmark on the VPS** and raise `ARGON2_TIME_COST` if similar |
| Opaque access (15 min) / refresh tokens, SHA-256 hashed at rest; rotation with reuse detection; 30-day idle / 90-day absolute | Done (verified) | `test/auth.integration.test.ts` |
| One active session per user (D-04, still *proposed*) | Done (verified) | Integration test; easy to relax if D-04 is decided otherwise |
| Restricted session until temporary password changed (`403 PASSWORD_CHANGE_REQUIRED`) | Done (verified) | Integration + end-to-end smoke |
| Brute-force protection: account backoff after 5 failures with `Retry-After`, same behaviour for unknown usernames, per-IP route limits (`@fastify/rate-limit`, in-memory) | Done (verified) | Integration tests |
| `POST /api/v1/auth/login`, `/refresh`, `/logout`, `/change-password`; `GET /api/v1/me` | Done (verified) | Integration tests; `/me` returns `connection: null` until the QR phase |
| Admin password reset / revoke sessions / disable–enable (sessions revoked) | Done (verified) | Integration tests (service + console) |
| Admin Console (loopback listener `ADMIN_PORT`): password + TOTP login (replay-protected, throttled), CSRF tokens, `HttpOnly; Secure; SameSite=Strict` cookie, strict CSP, Users / Health / Audit log pages | Done (verified) | `test/admin.integration.test.ts`; real HTTP login in smoke test |
| Server CLI: `admin:create` (TOTP enrolment, confirm code), `admin:reset`, `user:create`, `user:reset-password`, `user:list` | Done (verified) | End-to-end smoke run of the compiled CLI |
| Audit events for logins, failures, throttling, refresh reuse, resets, revocations, status changes, admin login/logout | Done (verified) | Integration tests read them back |
| Console pages for per-session revoke, settings, calls | Done later | See "Admin Console additions" |
| Console Errors page | Not started | `error_events` table does not exist; its retention is undecided |
| `UPGRADE_REQUIRED` app-version check, FCM token endpoints | Done later | See "Admin Console additions" (version control) and Phase 4 slice 2 (push tokens) |

### Android

| Item | Status | Evidence |
|---|---|---|
| `RemoteAuthRepository` (login, `/me`, change password, logout, one serialised refresh-and-retry on `TOKEN_EXPIRED`, local session cleared on revoke/disable) | Done (verified on JVM) | 8 scripted-backend tests + opt-in test that passed against the real local backend (login → forced change → `/me` → logout) |
| `KeystoreTokenStore` (AES-256-GCM, non-exportable Keystore key, ciphertext only) | Done (compiles in CI) | Needs a device/emulator to exercise the Keystore |
| Forced change-password screen, optional change from Home, Home with log out, start destination from stored session | Done (compiles in CI) | Not yet run on a device |

### End-to-end check performed (2026-10-24)

Compiled backend + real CLI against local PostgreSQL: `admin:create` (TOTP code computed from the printed
secret) → `user:create` → login with temporary password (restricted) → `/me` refused → change password →
`/me` OK → admin console login over HTTP on the loopback port (password + TOTP) → users page lists the
user. Server logs scanned afterwards: no passwords or tokens present.

### Phase 2 exit criteria

- [x] Exactly two accounts enforceable; no signup endpoint exists.
- [x] Secure login, sessions, refresh, revocation, password change and admin reset — tested.
- [x] Restricted admin access (loopback + TOTP + CSRF) — tested.
- [ ] Android app signs in on a real device/emulator against a running backend — **not yet done**.

## Phase 3 — QR connection

### Backend

| Item | Status | Evidence |
|---|---|---|
| Migration `qr_connection`: `qr_tokens`, `connection_requests`, `connections`; CHECKs, one-pending-per-pair partial unique index, canonical pair order | Done (verified) | Applied locally; integration tests |
| Connections permanent: database trigger refuses DELETE and changes to the pair | Done (verified) | Test: delete and swap both rejected by PostgreSQL |
| 256-bit single-use QR tokens (hash stored), 60 s TTL, superseded on refresh, payload `vaultchat://connect?v=1&t=…` only | Done (verified) | Integration tests |
| Atomic redemption; one generic `QR_INVALID_OR_EXPIRED` for unknown/expired/used/superseded/own token | Done (verified) | Simultaneous-scan test: exactly one 201, one 410 |
| Accept / reject / cancel with role checks (404 for wrong user), 5-minute lazy expiry, cross-scan cancellation | Done (verified) | Integration tests |
| Concurrency: both users accepting cross-scans at once | Done (verified) | Test found a **deadlock (500)**; fixed by locking all of the pair's requests in id order; test then passed 5/5 runs |
| Per-user limits: 6 QR/min, 60/h; 10 redeems/min | Done (verified) | Test: 7th QR in a minute → 429 |
| `/me` returns the connection; Admin users page shows whether the pair is connected | Done (verified) | Tests |
| Hourly cleanup of QR tokens older than 24 h | Done (unit not separately tested) | Runs in `server.ts` |
| Live pairing updates: `connection.changed {requestId}` to both people on scan, accept, reject and cancel; pairing screens re-read at once (polling 3 s / 15 s as fallback) | Done (backend verified; app logic verified on JVM; compiles, unit-tested and linted in CI run 40450293732) | `test/realtime.integration.test.ts` (fails with the signal removed), `PollWithSignalsTest`. Not run on a device |

### Android

| Item | Status | Evidence |
|---|---|---|
| `RemoteConnectionRepository`, shared `AuthorizedCaller` (refresh once, app-wide) | Done (verified on JVM) | Scripted-backend tests; **real-backend pairing test passed** (generate → redeem → accept → both see the connection) |
| QR encode/decode with ZXing on-device; strict payload parser | Done (verified on JVM) | Round-trip incl. padded camera rows; parser rejects links, other formats |
| Inbox, Show my QR (auto-refresh, accept/reject card), Scan QR (CameraX, permission states, waiting) , Home shows connection | Done (compiled, unit-tested and linted in CI run 40130443280, commit b8b6279) | Not yet run on a device — camera scanning is untested on real hardware |

### Exit criteria

- [x] QR generation/expiry/single use, requests, accept/reject, permanent connection — tested on the backend.
- [x] Edge cases from docs/06 §6 covered by tests (simultaneous scans, refresh after scan, cross-scans, expiry, wrong user).
- [ ] Two phones pair by actually scanning each other's screen — **not yet done** (needs devices).

## Phase 4 — Calling (first slice)

### Backend

| Item | Status | Evidence |
|---|---|---|
| Migration `calls`: `calls`, `call_diagnostics`; one live call per connection (partial unique index) | Done (verified) | Applied locally; tests |
| LiveKit token issuing: identity = user id, 10-min TTL, one room, camera + microphone only, no data/screen share/room create/admin | Done (verified) | Test decodes the real JWT and checks every grant |
| Backend-only room creation (`maxParticipants: 2`); `room.auto_create: false` in LiveKit config | Done (code) — LiveKit server not run here | RoomService calls go to a recording fake in tests |
| Call state machine: start (caller pre-joins), accept/decline/cancel, idempotent end, fresh token, current call | Done (verified) | Integration tests incl. both users calling at once (one 201, one 409) |
| Ring timeout 45 s → missed; accepted but nobody joined in 30 s → failed (sweep every 5 s) | Done (verified) | Tests with injected clock |
| LiveKit webhooks: signature verified on the raw body; participant_joined → active; room_finished → ended | Done (verified) | Tests sign with the real SDK; forged and tampered requests → 401 |
| Diagnostics summary (numbers/labels only, ≤ 40 keys) | Done (verified) | Nested objects rejected |
| Calling disabled cleanly without LiveKit config (`503 MEDIA_UNAVAILABLE`) | Done (verified) | Test |
| Local LiveKit in `deploy/docker-compose.dev.yml` (pinned v1.13.7, dev config, keys from `.env.dev`) | Done (config validated with `docker compose config`) — not run: no Docker daemon here | |

### Android

| Item | Status | Evidence |
|---|---|---|
| `CallController` (ringing, accept/decline, polling, remote join/leave, reconnect + 30 s give-up, join watchdog, one cleanup path, diagnostics) | Done (verified on JVM) | 10 tests with virtual time |
| `RemoteCallRepository` | Done (compiled on JVM) | |
| `LiveKitMediaSession` (adaptive stream + dynacast, mic/camera, switch camera, speaker/earpiece, video tracks) | Done (compiled, unit-tested, linted in CI run 40132109201 attempt 2; attempt 1 failed on a Maven Central 429 before compiling) | API names checked against SDK v2.29.1 source |
| Call screen (all phases, controls, permission prompts, keep-screen-on, Back = hang up), Home call buttons | Done (compiled in CI run 40132109201) | Not run on a device |

### Limitations of this slice, and where they stand

- Calls ringing only while the app is open: FCM push and the full-screen incoming-call notification were
  built in slice 2 (untested without a Firebase project). core-telecom: built in slice 2, off by default.
- No foreground service: built in slice 2.
- Quality settings and WebRTC stats: 1080p capability check and stats built in slice 2; codec choice is
  still D-13.
- **Still open: no real media test.** No LiveKit server or phones were available in this environment.
  The first real call needs a local LiveKit (`deploy/docker-compose.dev.yml`) or the VPS, plus two devices.

## Phase 4 — Calling, slice 2

| Item | Status | Evidence |
|---|---|---|
| Backend `PUT/DELETE /api/v1/devices/push-token` (token on the session, moved if re-registered, cleared on revoke/logout) | Done (verified) | `test/push.integration.test.ts` |
| Backend FCM sender (firebase-admin 14.4.0, HTTP v1) enabled by `FCM_CREDENTIALS_FILE`; opaque `{t, id}` data messages, high priority, TTL = ring timeout; dead tokens cleared | Done (verified with a recording transport) | Tests; **not sent to real FCM** (no Firebase project) |
| Wake-up on call start; `call_end` on cancel and missed | Done (verified) | Tests |
| Android: Firebase initialised from build properties only; auto-init off until login; token registration after login, deletion on logout | Done (compiles; CI run 40137301179) | Needs a Firebase project to exercise |
| Android: incoming-call notification (CallStyle + full-screen intent, generic text), Decline without opening the app, tap opens the call screen | Done (compiles; CI run 40137301179) | Not run on a device |
| Android: `CallForegroundService` (microphone/camera types) during connected calls | Done (compiles; CI run 40137301179) | Not run on a device |
| 1080p capture only on capable, cool phones without power saving (`VideoQualityPolicy` + Camera2 capability check) | Policy verified on JVM; capability check compiles (CI run 40137301179) | `VideoQualityPolicyTest` |
| core-telecom integration (headset/car/watch answer and end, system audio routing; Android draws no call screen for self-managed calls) behind `vaultchat.systemCalls=true`, **off by default** | Logic verified on JVM; platform code compiles with core-telecom 1.0.0, incl. lint and the R8 release build (CI run 40360504979) | `SystemCallSyncTest` (8 tests). **Not run on a phone**; audio hand-over from LiveKit to Telecom is spike S-2 and unproven. Limits in docs/08 §10.2 |
| WebRTC stats in diagnostics: RTT, jitter, loss, send/receive bitrate, resolution, fps, quality-limitation reason, freezes, audio concealment, path (candidate type/protocol — no addresses); sampled every 2 s, summarised (min/avg/max, totals) into the end-of-call diagnostics | Done (logic verified on JVM; SDK reading compiles, CI run 40205109174) | `CallStatsTest`, `CallControllerTest`; SDK API names checked in livekit-android 2.29.1 sources. Not yet seen on a real call |

## Phase 5 — Text chat, slice 1

Decisions applied: D-01 option D, D-02 (60 s lease renewed every 20 s; 24 h backstop).

| Item | Status | Evidence |
|---|---|---|
| Migration `chat`: `conversations`, `conversation_participants`, `messages` (CHECKs: 1–4,000 characters, lease columns set together; active-lease index). Existing connections get a conversation; accepting a request now creates it | Done (verified) | Applied locally (dev DB: 1 connection → 1 conversation, 2 participants); integration tests |
| `POST /conversations/{id}/enter`, `/heartbeat`, `/leave`, `/messages`, `/read`; `GET /conversations/{id}/messages` (docs/14 §5) | Done (verified) | `test/chat.integration.test.ts` (14 tests) |
| Exit rule (D-01 option D): an exit deletes every message its recipient has displayed, in both directions; unseen messages stay | Done (verified) | Tests, and end to end through the app's chat logic against the real backend (`RealBackendChatTest`) |
| Epoch rule: sends composed before a clear are refused (`409 CONVERSATION_CLEARED`); a retry of a message that still exists returns it; the epoch moves only when rows are deleted | Done (verified) | Tests |
| Presence lease (D-02): lapsed leases are exits — swept every 15 s, and on heartbeat/enter; backstop deletes messages older than 24 h, seen or not | Done (verified) | Tests with a controlled clock |
| Limits: text trimmed, 1–4,000 code points, NUL refused; 30 sends/min per user; 16 KB body; 200 per history page | Done (verified) | Tests |
| Message text never in logs (send errors sanitised; `text`/`body` redacted) | Done (verified) | Log-capture test; real-backend run log checked |
| Content-free `{"t":"msg"}` push to a recipient not in the chat, at most one per minute | Done (verified with a recording transport) | Test; not sent to real FCM |
| Android `ChatController`: enter, 2 s polling, 20 s heartbeat while the app is in front, idempotent sends with retry, cleared-chat resync, draft restored after a refused send, stored-and-retried exit | Done (verified on JVM) | `ChatControllerTest` (13 tests) + `RealBackendChatTest` (passed against the local backend) |
| Android chat screen, Home "Open chat", "New message" notification channel, recent-apps thumbnail hidden while chatting (API 33+) | Done (compiles and lints; CI run 40173245132) | Not run on a device |
| Fix: six string resources had `%1` without a type (would throw at runtime on Home and the pairing screens) | Done | Corrected to `%1$s` / `%1$d` |

Deviations from the original design, recorded in docs/07 and docs/14:
- Slice 1 polled every 2 s; live signals were added afterwards (see "Realtime signals" below).
- `clearedThroughSeq` was dropped: under option D a clear no longer removes everything below a sequence.
- The keyboard's "no personalised learning" flag is set through a platform `EditText` input (Compose 1.7
  has no API for it); added after slice 1, compiles (CI run 40182356147). Not checked with real keyboards.
- "In chat" presence is not shown to the other user (D-11 is still open).

## Phase 6 — Security and reliability, slice 1

| Item | Status | Evidence |
|---|---|---|
| Authentication runs before body parsing and validation (`onRequest`), so anonymous input is never processed | Done (verified) | Full backend suite |
| Route inventory test: every `/api/v1` route except login/refresh refuses anonymous, invalid and non-Bearer credentials; a must-change-password session can use only logout, change-password and push-token | Done (verified) | `test/security.integration.test.ts`; failed as expected with a planted unauthenticated route |
| Log scan (docs/12 §4): a full run of login, refresh, pairing, push token, call and chat leaves no password, token, QR code, FCM token, LiveKit token or message text in the logs | Done (verified) | Same file; failed as expected with a planted log line |
| Startup catch-up: lapsed chat leases, 24 h backstop and stale calls handled at boot, not 5–15 s later | Done (verified) | Manual run: a lease expired during downtime was cleared 3 s after restart |
| `deploy/backup/backup.sh`: `pg_dump` without `messages` rows, streamed into `age` (no plaintext on disk), status file | Done (verified locally) | A sentinel message in the live DB was absent from the decrypted dump |
| `deploy/backup/restore-test.sh`: restore into a new scratch DB, check migrations and that `messages` is empty, drop it | Done (verified locally) | Passed; wrong key fails and leaves no scratch DB |
| `backend/Dockerfile` (non-root runtime, pruned, health check; `migrate` target), backup image, `docker-compose.prod.yml` template (no secrets; admin port on the VPS loopback only) | Done (verified in CI, run 40176585222) | CI `images` job: build, non-root and content checks, starts without DB (`/healthz` 200, `/readyz` 503), compose validation. Not yet run on the VPS |
| `scripts/check-secrets.sh` in CI | Done (verified) | Passes on the repo; caught a planted key and connection string |
| Unsigned release APK built in CI (R8 shrinking) | Done (verified in CI, run 40176585222) | Builds; not yet run on a device |
| Android: backups/device transfer exclude all app data; only the launcher activity is exported; release is HTTPS-only with system CAs | Done (reviewed) | Manifest and XML rules; `adb backup` check needs a device |

| Retention (D-12, decided 2026-10-25): calls + diagnostics 24 h, audit 365 days; plus docs/13 periods for sessions (30 d), admin sessions (7 d), finished connection requests (30 d, never the one behind the connection). Startup and hourly | Done (verified) | `test/retention.integration.test.ts` |
| Backups keep only the last 24 hours (D-12): pruned after each successful backup | Done (verified locally) | 30 h-old file pruned; 2 h-old and new kept; unrelated files untouched |

| Database roles: `vc_migrate` (schema), `vc_app` (no DDL; connections and audit log append-only; migrations read-only), `vc_maint` (read for backups; deletes old audit events). `backend/prisma/grants.sql` (moved from `deploy/postgres/`); audit purge moved to `cli maint:purge-audit` | Done (verified locally and in CI, run 40182356147) | `deploy/postgres/verify-roles.sh`: 11 refusals each fail with "permission denied"; real API flows (`scripts/smoke-flows.mjs`), audit purge, backup and restore as the right roles; failed as expected when the audit-log restriction was removed |

Not done in this slice: external port scan, uptime/disk/bandwidth alerts, ASVS/MASVS self-review — need
the deployed system.

## Realtime signals (WebSocket)

| Item | Status | Evidence |
|---|---|---|
| `GET /api/v1/ws` (`@fastify/websocket` 11.3.4): Bearer auth on the upgrade (no URL tokens; restricted sessions refused), ping 25 s, 16 KB frames, flood close, close at token expiry (4401) and after logout/revocation (4403) | Done (verified) | `test/realtime.integration.test.ts` (5 tests, real `ws` client); `/ws` in the security route inventory |
| Signals `chat.changed {conversationId}` and `call.changed {callId}` — IDs only, after commit — from sends, exits, lease expiry, backstop and every call transition | Done (verified) | Same tests (no message text in frames) |
| Android `RealtimeClient` (OkHttp, data layer): reconnect with backoff, token refresh on 4401, stops on 4403; runs while signed in and in front | Done (verified against the real backend) | `RealBackendChatTest` with live signals on both sides |
| Chat re-reads at once on a signal; polls 10 s while connected (2 s otherwise); heartbeat time-based. Incoming-call check wakes on `call.changed` (3 s / 15 s polling) | Done (chat verified on JVM; app compiles and lints, CI run 40190854554) | `ChatControllerTest` (signal + fallback test) |
| The call screen re-reads its call at once on `call.changed` (10 s polling while connected, 2 s otherwise) | Done (verified on JVM) | `CallControllerTest` |
| Debug-build overlay on the call screen with live RTT, jitter, loss, resolution/fps, limitation reason, freezes and path — for the two-phone tests | Done (logic verified on JVM; compiles, CI run 40270659380) | `CallControllerTest` |

## Admin Console additions

| Item | Status | Evidence |
|---|---|---|
| Health page made accurate: LiveKit reachable (`ListRooms`), FCM configured, open app connections, last backup time (flagged after 36 h) | Done (verified) | `test/admin.integration.test.ts` |
| Calls page: last 24 h, outcome, connected time, each phone's quality summary (escaped) — for reading the call test results | Done (verified) | Same file |
| End one app session (button per session on the Users page; audited `admin.session_revoked`) | Done (verified) | `test/admin.integration.test.ts` |
| Account page: admin password change with current password + fresh TOTP code; ends every admin session; 5 wrong attempts end all sessions; audited | Done (verified) | Same file |
| Settings page (`app_settings`, migration `app_settings`): video-quality cap, ring timeout, message lifetime (1–24 h, D-02 cap), push on/off; validated, audited, applied within ~10 s | Done (verified) | `test/settings.integration.test.ts`, admin test |
| App version control: `app.min_supported_version_code` / `latest_version_code` / `latest_apk_sha256` settings; `X-App-Version` header from the app; `426 UPGRADE_REQUIRED`; public `GET /api/v1/app/version`; app shows an update-required screen and its own APK SHA-256 on Home | Done (backend verified; app logic verified on JVM; compiles, CI run 40270405733) | `test/settings.integration.test.ts`, `AppVersionHeaderTest` |
| Still not built from docs/05: Errors page (`error_events` table does not exist), TOTP re-enrolment in the browser (use `cli admin:reset`) | Not started | |

## Deployment preparation

| Item | Status | Evidence |
|---|---|---|
| `deploy/coolify/README.md`: first-deployment runbook (DNS, firewall, roles, secrets, LiveKit, routing, migrate + grants order, admin and users, scheduled jobs, Android release, go-live checks, rollback) | Written, **not executed** | Coolify UI steps marked Verify |
| Coolify-ready compose: LiveKit config inline (`LIVEKIT_CONFIG`, no file on the server); `migrate` runs on every `up` before the backend (`service_completed_successfully`) and applies `backend/prisma/grants.sql` as `vc_migrate` via `dist/db/apply-grants.js` | Done (verified locally; CI run pending) | Compose renders with the backend depending on `migrate`; livekit-server v1.13.7 binary started from the rendered config (ports 7880/7881/7882); `verify-roles.sh` passes with grants applied by `vc_migrate`, twice. Not yet run in Coolify |
| docs/16 §4 variable table corrected to the real names (`TRUST_PROXY`, `FCM_CREDENTIALS_FILE`, `BACKUP_STATUS_FILE`, …) | Done | Matches `src/config/env.ts` |
| `ADMIN_TOTP_ENC_KEY` required only by the server and admin CLI commands, so the `audit-retention` job (compose, vc_maint) holds no app secret | Done (verified) | Config test; CLI with/without the key; server refuses to start without it; verify-roles runs the job without it |
| Two-phone test on a LAN: `docs/PHONE_TEST_GUIDE.md`; dev compose `DEV_LAN_IP` publishes LiveKit on the LAN address and sets its advertised `NODE_IP` (flag checked in livekit-server v1.13.7 source); debug network config generated from the API URL (plain HTTP only to that host and the emulator host) | Written; compose validated locally and in CI; **guide not yet carried out** | CI checks the debug APK's config for the default and a LAN URL, and the dev compose binding (CI run 40370176552) |
| Test APK button: `.github/workflows/phone-apk.yml` (manual run) builds the debug-signed app for the deployed `https://fluteconsulatancy.com/` and offers it for download; no keys or secrets in it. Firebase client identifiers come from the `VAULTCHAT_FCM_*` repository variables (push off when unset); the backend reads the service-account file from `/opt/vaultchat/secrets` on the VPS | Built; FCM wiring written, **push not yet tested on phones** | Run 40702089866 built the APK (without push) |
| In-app updates (D-20): `PUT`/`GET /api/v1/app/apk` (upload token / signed-in users), `downloadAvailable` on `/app/version`, Home Update banner with download, SHA-256 check and Android package installer; workflow signs with a fixed test key from secrets and uploads | **Working on a phone** (2026-10-29): version 104 installed by hand, version 105 offered and installed through the Update button; owner confirmed "aagya version 105" | Backend: `test/app-updates.integration.test.ts` and the security route inventory; APK runs 40823006052 (v104) and 40823839575 (v105, uploaded and installed in-app) |
| Update banner on the notes screen too (owner 2026-12-23): `NotesScreen` checks for a new build on resume and shows the same `UpdateBanner` under the title | **App only, not yet compiled or seen on a phone; needs a new APK** | None yet |
| App name "Vault" and new launcher icon (D-14): adaptive icon from the owner's artwork on a `#FDF2FF` background; plain ship's-wheel status-bar icon for notifications | Built in CI; **not yet seen on a phone** | — |
| Up to ten users and many 1-to-1 connections (D-21): `users.slot` 1–10 (migration `20261029060000_up_to_ten_users`), Admin Console creates up to ten and lists every connection, QR codes work while connected, `GET /connections` returns all with `unreadCount`/`lastMessageAt`, `PEER_BUSY` for a person already in another call | Backend tested (127 tests); **not yet on the server or phones** | `test/auth`, `test/admin`, `test/connections`, `test/calls`, `test/chat` integration tests |
| New look (D-22): chat list Home (initials avatars, name filter, All/Unread, unread badges, live refresh), chat screen with call buttons in the header, white bubbles with times, pill input and round send button; monochrome theme | Built in CI; **not yet seen on a phone** | Android unit test for the chat-list parsing |
| Chat screen blocks screenshots and screen recording (D-23): `FLAG_SECURE` while a chat is open, cleared when it closes | Built in CI; **not yet tried on a phone** | — |
| Video calls: the controls (mute, speaker, camera, end) and the name fade out after 4 s without a touch and return on any touch; not while TalkBack is on | Built in CI; **not yet tried on a phone** | — |
| Mute fixes: a mute chosen while ringing now holds when the call connects (it used to switch the mic back on), quick repeated taps are applied one at a time to the latest state, the mute button shows a crossed-out mic on white when muted, and "You're muted" stays visible while the controls are hidden | Built in CI; **not yet tried on a phone** | `CallControllerTest`: muted while ringing joins muted; repeated taps end muted |
| Fix (owner report 2026-10-29: no video sent, mute stuck, in v108–110): the camera/mic calls were skipped until LiveKit's `Room.state` became CONNECTED, which happens only after the media transport is up, so the camera was never published and early mute taps were dropped; now gated on the app's own "joined" flag | Built in CI; **to be confirmed on the phones** | Owner screenshots: debug overlay `send –x–`, `recv –x–` |
| Video quality during a call: "Quality" button (Auto/1080p/720p/540p/360p) with a recommendation from the measured connection (`QualityAdvisor`: bandwidth estimate, RTT, loss); a change restarts the camera track at the new size | Built in CI; **not yet tried on a phone; thresholds untuned** | `QualityAdvisorTest`, `CallControllerTest` |
| Fix (owner report 2026-10-29, v111): picking a quality left video blank (`send –x–`/`recv –x–`) because unpublish + enable re-published LiveKit's cached, already stopped default camera track; now the camera restarts in place with `restartTrack` (publication kept; a pick made with the camera off applies when it is turned on) | Built in CI; **to be confirmed on the phones** | Owner report |
| Forced quality (owner request 2026-10-29): a fixed size is sent exactly at 30 fps (single layer, degradation DISABLED, fresh camera track); Auto keeps simulcast with 30 fps lower layers. Replaces the in-place restart, which kept the original encoding and simulcast | Built in CI; **to be confirmed on the phones** | `CallControllerTest` (forced vs Auto reaches the media session) |
| Noise filter (owner choice 2026-10-29): RNNoise v0.1 (BSD-3, vendored C, built with CMake/NDK into `libvaultchat_rnnoise.so`) as LiveKit's capture post-processor, on by default, "Noise filter" on/off button in the call; passes audio through if the library is missing or the format differs (docs/08 §8) | Built in CI; JNI bridge checked locally with gcc + a JVM harness (white noise −7.9 dB); **not yet heard on a phone** | `CallControllerTest` (toggle reaches the media session) |
| Noise filter switched off (`NOISE_FILTER = false`): from v114/v115 calls stuck on "Connecting…" then "connection lost"; a v113-code build (v116/v117) connects. This build tells whether the filter or the "is muted" change is the cause | Built in CI; **to be tried on the phones** | Owner reports 2026-10-29 |
| Quality picker removed from the call screen (owner request 2026-10-29): sent video is always Auto (simulcast, adapts to the network). `MediaSession.setVideoQuality` and `QualityAdvisor` stay in the code, unused by the UI | Built in CI | Owner request |
| Auto-answer (owner request 2026-10-29, private QR-paired app): an incoming call the person does not pick up is answered by the phone itself after 10 s, with camera and mic on. It still rings (sound and screen) for those 10 s and can be declined; the normal in-call screen then shows | Built in CI | `CallControllerTest` (auto-answers after 10 s; a decline in that window cancels it) |
| Screens matched to the owner's interactive prototype (2026-10-29, "Vault Chat" mobile prototype built from this code): back-arrow top bars on Inbox, My QR, Scan and Change password; Inbox with two large tiles (Show my QR code / Scan a QR code) and request cards with initials and "Expires in N min"; My QR in a white card with a countdown ring, and an incoming request as a bottom sheet over it; Scan with corner brackets, dimmed edges and a sweeping line; chat header line "Seen messages are deleted when either of you leaves" (tap for the full rule); call screen with a large initials circle, "Connected · m:ss" timer, round labelled buttons (Mute, Camera off, Switch, Speaker), red End call / Cancel with icon, round Decline/Accept, and Call again / Close when ended (Call again for calls this phone made). Not taken from the prototype: the "In chat / Not in chat" presence line (peer presence is open decision D-11) and the Quality chip (removed at the owner's request) | Built in CI; **not yet seen on a phone** | Owner's prototype file |
| Background running (owner request 2026-10-29): Android's own "let this app run in the background" dialog (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) is shown once, the first time Home opens while the app is battery-optimised; no in-app banner (owner: the app shows no banners). If declined, it is not asked again; the setting stays in Android's battery settings. Manufacturer "auto-start" switches (Xiaomi, Oppo, Vivo…) cannot be set by an app and stay manual | Built in CI; **not yet tried on a phone** | — |
| No notifications (D-24, owner 2026-10-29): `Push.NOTIFICATIONS_ENABLED = false` — no message or incoming-call notifications, the push token is deleted at sign-in, the old call/message channels are removed, the Home "Notifications are off" banner is gone. The call's foreground-service notification (required by Android) moves to a minimised silent channel. Calls now ring only while the app is open | Built in CI; **not yet tried on a phone** | — |
| "<name> is muted" on the call screen (owner request 2026-10-29, while diagnosing echo with both phones muted): follows the other phone's microphone as the LiveKit server reports it (published and not muted), so it also shows whether a mute actually reached the server | Built in CI; **not yet seen on a phone** | `CallControllerTest` |

| Flip the other person's camera (owner request 2026-10-29): the call's "Switch" button opens a menu (switch my camera / switch their camera); the latter asks the other phone, over a LiveKit reliable data message (`vaultchat.switch_camera` topic), to switch its own camera front/back. Non-covert: it only flips an already-shared camera (cannot turn one on), the other phone shows "<name> switched your camera" and the sender sees "Switched <name>'s camera" | Built in CI; **not yet tried on a phone** | `CallControllerTest` (request reaches the media layer; a peer request bumps the UI counter; no-op on voice calls) |
| Fix (owner report 2026-10-30, v120: "switch camera kaam nahi kar raha"): (1) "Switch their camera" never arrived because the LiveKit join token had `canPublishData: false`, so the server dropped the message; the token now allows data (in-call controls only, docs/08). **This needs a backend redeploy in Coolify.** (2) Own switch used the SDK's plain `switchCamera()`, which starts from an unset camera id and steps through every lens, often landing on another back lens; it now flips by position (front ↔ back), for both "my camera" and a partner's request | Built in CI; **backend not yet redeployed; not yet tried on a phone** | Backend token test updated (`calls.integration.test.ts`); SDK behaviour checked in the livekit-android 2.29.1 sources |
| Reactions (D-25, owner 2026-10-30): long-press a message for six quick reactions (❤️ 👍 😂 😮 😢 🙏), one per person per message, picking it again removes it; a small pill under the bubble shows them (with a count when both chose the same). Backend: migration `20261030060000_message_reactions` (`messages.sender_reaction`, `recipient_reaction`), `PUT`/`DELETE /conversations/{id}/messages/{messageId}/reaction`, and `reactions` for the whole conversation in `GET /messages`. Messages of only 1–3 emoji are shown large without a bubble. **Needs a backend redeploy (with the migration)** | Built; backend tested locally against PostgreSQL 16 (130 tests) and in CI; **not yet on the server or phones** | `chat.integration.test.ts` (set/replace/remove, incremental read, single-emoji validation, deleted with the message under D-01); `ChatControllerTest`, `EmojiTextTest` |
| Fix (owner report 2026-10-30, v122: "camera switch nahi ho raha"): own and partner flips now reopen the camera with `restartTrack` at the other position instead of the SDK's `switchCamera()`, whose Camera2 switch failed silently on the phones. A turned-off camera is never flipped (a restart would switch it on). The self-view is mirrored only on the front camera. The call controls no longer fade while the Switch menu is open: its popup's touches never reached the screen, so the menu vanished after 4 s | Built in CI; **not yet tried on a phone** | SDK behaviour checked in the livekit-android 2.29.1 sources (`LocalVideoTrack.restartTrack`, `switchCamera`) |
| Fix (owner report 2026-10-30, v123: "camera switch nahi ho rha, app hi band ho jati hai"): `restartTrack` closed the app, so a flip now publishes a fresh camera track facing the other way and unpublishes the old one (`republishCamera`, the path the quality change used and which worked), one flip at a time, never on a turned-off camera. The cause of the crash was not seen (no log); this removes the call that was made | Built in CI; **not yet tried on a phone** | Owner report; SDK sources |
| Owner report 2026-11-02 (v124, backend redeployed): "Switch their camera" still closes the app. (1) Crash log: an uncaught-exception handler keeps the last Kotlin/Java crash on the phone, and on Android 11+ the last native crash is read from Android's exit records (with the tombstone's readable strings on Android 12+); About shows it with Copy/Clear. Nothing is uploaded. (2) The partner-requested flip runs in its own coroutine instead of inside the room-event collector, and any Throwable (not only Exception) from the flip is caught | Built in CI; **crash cause not yet known; needs the log from the phone** | Owner report |
| Location sharing (D-06, owner decision 2026-11-02): `location_shares` (migration `20261102060000_location_shares`), `/api/v1/location-sharing` (GET/PUT) and `/current`, Admin Console column + audited location page, backups exclude the data. App: consent screen that blocks the app until sharing, Android's permission and the phone's location are on; one position sent each time the app comes to the front (LocationManager, no background permission, no Play services); Home indicator; ⋮ → Location sharing shows last sent / last viewed by admin and turns it off | Backend: 135 tests pass locally (5 new in `location.integration.test.ts`); Android built in CI; backend redeployed (migration `20261102060000_location_shares` applied); **owner confirmed 2026-11-02 (v126): the phone's location reached the Admin Console** (after a first "Sharing · no point yet" while the first position was being read; see the fix below) | `location.integration.test.ts`, `LocationGateTest` |
| Fix (owner report 2026-11-02, v126): Admin Console showed "Sharing · no point yet" and Home stayed on "Sending your location…". Positions are now asked of every enabled provider at once (fused, network, GPS, any other) with one 30 s limit, falling back to a cached point under 55 min old; one retry 30 s later; "Sending…" always clears; a point the server refuses or that cannot be sent shows its reason on Home; ⋮ → Location sharing has "Send my location now" | Built in CI; **to be tried on the phone** | Owner report |
| Consent texts from one file (owner request 2026-11-02): `backend/consents/location-sharing.json` is the only source of the location consent's words and version; the server loads and checks it at start-up (`src/consents/store.ts`, copied into the image) and serves it at `GET /api/v1/consents/location-sharing`; `LOCATION_CONSENT_VERSION` is read from it; the app fetches and shows it (consent screen and ⋮ → Location sharing, last copy cached for offline viewing) and agrees to the version it showed. `docs/consents/README.md` explains how to change it | Backend: 136 tests pass locally (consent route test added), built `dist` loads the file; Android built in CI; **to be tried on the phone; needs a backend redeploy** | `location.integration.test.ts` |
| Notification and Home-banner texts in their own files (owner request 2026-11-02): `res/values/notifications.xml` (channel names, call/message notification texts) and `res/values/home_banners.xml` (server unreachable, in-app update, location indicator, since removed), moved out of `strings.xml`; no wording or behaviour change | Built in CI | — |
| Home location line removed (owner request 2026-11-02): no "Location shared with the administrator" line on Home; the state (sending, not read, not sent, last sent, last viewed by the admin) and "Turn off" stay in ⋮ → Location sharing. D-06, CLAUDE.md and docs/11 updated | Built in CI | Owner request |
| No more unexpected logouts (owner report 2026-11-02): a refresh whose answer was lost (weak network, app closed) made the phone present its previous refresh token, which the server treated as stolen and ended the session. Now a session stays unconfirmed after a refresh until the new access token is used, and the previous token is renewed once more while unconfirmed (`sessions.refresh_confirmed`, migration `20261102130000_session_refresh_confirmed`); reuse after the new tokens are in use still ends the session (docs/04) | Backend: 137 tests pass locally (new: lost-answer retry); **needs a backend redeploy; to be watched on the phones** | `auth.integration.test.ts` |
| Home ⋮ menu removed (owner request 2026-11-02): Home shows only the title, the "+" to connect, the chat list and the Update banner. No sign-out, change password (except when the server requires it), About/crash log or Location sharing screen in the app; D-06, docs/11 and CLAUDE.md record that there is no in-app location switch | Built in CI | Owner request |
| Video call like WhatsApp (owner request 2026-11-03): tap the small picture to swap which video fills the screen (own or the other person's), drag the small picture anywhere on screen; the mirror now follows front/back and the swap. The network statistics box (send/recv, test builds) fades with the call controls after 4 s and returns on a touch | Built in CI; **not yet tried on a phone** | Owner request |
| Location history and map (owner request 2026-11-03): the last 10 points per user are kept (`location_points`, migration `20261103060000_location_points`; older ones deleted on insert, all deleted when sharing stops; backups exclude the data). The Admin Console location page shows them newest first and the selected one on an embedded OpenStreetMap map (CSP `frame-src` for openstreetmap.org on that page only). Consent text updated to version 2 (last 10 points on a map; no in-app switch), so every user agrees again after the redeploy | Backend: 139 tests pass locally (new: last-10 history, admin map page + CSP); **needs a backend redeploy** | `location.integration.test.ts`, `admin.integration.test.ts` |
| Sharper video (owner request 2026-11-03, after a call showing RTT 227 ms to the EU server, 360p sent, 6 fps received): higher bitrate ceilings at 30 fps (360p 0.7, 540p 1.3, 720p 2.5, 1080p 4 Mbps; LiveKit's were 0.45/0.8/1.7/3), WebRTC degradation BALANCED in Auto (lose some size and some frame rate together), and the statistics box moved to the lower left so it no longer covers the name. The main limit stays the distance to the server (EU) | Built in CI; **not yet tried on the phones** | Owner screenshot 2026-11-03 |
| Auto capped by an Admin Console setting (owner request 2026-11-03): the v130 call showed `send 720x1280 @30 · cpu` (three simulcast copies from 1080p) while the other side received 540p. The existing setting `call.max_video_quality` ("Highest video size the apps send in Auto", Admin Console → Settings) now defaults to **720p** and the app applies it from the join answer before the camera starts (`VideoQualityPolicy.cap`, `MediaSession.capQuality`), so 1080p can be turned back on from the Admin Console without an app update (from the next call) | Backend: 139 tests pass locally; Android built in CI; **needs a backend redeploy and the new app; to be tried on the phones** | `VideoQualityPolicyTest`, `CallControllerTest`, `settings`/`admin` integration tests |
| Auto-answer with the screen off (owner request 2026-11-03): the incoming-call watcher and the realtime connection now run in the application scope, not the screen's lifecycle, so a ringing call is noticed while the screen is off and the app is open; MainActivity then turns the screen on and shows the call over the lock screen (`wakeForCall`, `setShowWhenLocked`/`setTurnScreenOn`), so the existing 10 s auto-answer happens in view. Deep Doze can still delay it; a fully closed app still needs push (off, D-24) | Built in CI; **not yet tried on a phone** | Owner request |
| APK saved even when the in-app upload fails (2026-11-03): runs 31–33 built the APK but the upload to `/api/v1/app/apk` returned 502 Bad Gateway after about 60 s, and the download artifact was only saved after that step, so nothing was left to install. `phone-apk.yml` now saves the artifact first, prints the upload's size and time, and after the upload asks `/api/v1/app/version` which version the server offers (the step fails only if it is not the new one). After run 34 (v134) also returned 502, the owner reported the phones showed the Update button, so the APK did reach the server: the 502 is the proxy giving up on the answer after about 60 s, not a lost upload. Likely cause: Traefik v3's 60 s default `readTimeout` on the proxy's entrypoints (the APK is about 96 MB). The owner added `--entrypoints.{http,https}.transport.respondingTimeouts.readTimeout=10m` to the Coolify proxy on 2026-11-03; run 37 (v137) then uploaded 95,927,756 bytes in 43 s, HTTP 200, and the server offered 137 | Done | Runs 41625363073, 41632957794 |
| Crash fix (owner report 2026-11-03, v134): an incoming call closed the app on the receiving phone. Since the screen-off change the call watcher runs on a background thread (`applicationScope`, `Dispatchers.Default`) and opened the call screen from there; navigation must run on the main thread. v135 handed only the navigation to the main thread and the owner reported it still crashed as the call arrives; v136 runs the whole watcher on `Dispatchers.Main.immediate` (as in v130, still in the application scope so screen-off works) and makes the lock-screen wake best effort. Since the ⋮ menu (About) is gone, Home now shows the last crash's reason (version, stack trace, Copy, Clear) only after a crash, so the next one can be read. Cause confirmed by the phone's crash log (v134, Android 16, realme RMX5108, 11:23:55 UTC): `IllegalStateException: Method setCurrentState must be called on the main thread` from `NavController.navigate` called by `IncomingCallWatcher` on `DefaultDispatcher-worker-6`; v135 likely never reached the phones (its upload failed) | Done: owner confirmed on the phones with v138 (2026-11-03): the call is received, and auto-answer works with the screen on and with it off | Runs 41632957794 (v137), v138 build |
| Screen-off auto-answer, second try (owner report 2026-11-03, v137: no answer with the screen off): with the screen off the activity is stopped, so `setTurnScreenOn` (acts on resume) did nothing and the call screen never composed (no ringing, no 10 s auto-answer). The standard fix, a full-screen-intent call notification, is excluded by D-24 (no notifications). Instead MainActivity now takes a `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP` wake lock (60 s, released when the call screen goes; `WAKE_LOCK` permission) so the screen comes on and Vault, still the front app, shows over the lock screen. Deprecated flag, best effort: may not work on every phone | Done: owner confirmed on the phones with v138 (2026-11-03): the call is received, and auto-answer works with the screen on and with it off | Runs 41632957794 (v137), v138 build |
| Zoom in video calls (owner request 2026-11-03, "Dono"): **screen zoom**, pinch the big picture to enlarge it (up to 5x), drag to move, double-tap to reset; this phone only, back to 1x on swap. **Camera zoom**, a "Zoom" menu sets this phone's camera or the other person's to 1x / 1.5x / 2x / 3x, like Switch; it is digital (each frame's middle is cropped and enlarged by `ZoomVideoProcessor`, a LiveKit `ChainVideoProcessor`, before encoding) because LiveKit exposes no camera zoom, so above 1x the picture is softer. Requests and reports go as LiveKit data messages on `vaultchat.camera_zoom` ("set:<z>", "is:<z>"); the zoomed person sees a notice, as with the camera switch. The first camera track is now published by the app (with the processor) instead of LiveKit's default | Built in CI; **to be confirmed on the phones** | `CallControllerTest` (zoom tests) |
| Repeated logouts (owner report 2026-11-12, after v139; no audit or crash log yet, so the cause is inferred from the code): (1) `KeystoreTokenStore.load()` **deleted the stored session on any Keystore error**, and every API request decrypted it through the Android Keystore; a momentary Keystore failure during a busy call logged the user out. The session is now kept in memory after the first decrypt (one Keystore use per app start), a failed decrypt is retried and never deletes the session, and saving keeps the new tokens in memory even if the disk write fails. (2) `me()` read the session and saved it back with new user details outside the refresh lock, so a refresh in between (the realtime connection now refreshes from another thread) could be overwritten with the rotated-out refresh token, which the server then treats as reuse and revokes; `AuthorizedCaller.update` now does it under the lock | Built in CI; **to be confirmed on the phones** | — |
| Calls ring with the app closed (owner decision 2026-11-12, D-24 changed to "incoming calls only"): `Push.CALL_NOTIFICATIONS = true` (token registered after sign-in, "Incoming calls" channel, full-screen call notification from the FCM `call` push; nothing shown while Vault is on screen), `Push.MESSAGE_NOTIFICATIONS = false` and the server's `ChatService` gets no push service, so messages send no push. Opening from the notification brings the app over the lock screen at once (`wakeForCall`), then the call screen rings and auto-answers after 10 s as before. Android 13+: the notification permission is asked once on Home, only in builds with Firebase identifiers. **Needs the owner's Firebase project**: `VAULTCHAT_FCM_*` repository variables for the app, the service-account file and `FCM_CREDENTIALS_FILE` on the server | Built in CI; **push not yet set up or tried on the phones** | — |
| Walkie-talkie (owner decision D-26, 2026-11-12): call kind `talk` (migration `20261112060000_talk_calls` widens the `calls.kind` CHECK; listen-only LiveKit token for the callee; `talk` push; server limits 25 s to accept and 10 s + 8 s after it). Android: mic button in the chat header, `TalkDialog` / `TalkSender` (speak only after the other phone joined, 10 s countdown), `TalkPlayer` + `TalkPlaybackService` (plays aloud on the loudspeaker with the screen off or, via the push, the app closed; call audio so a silenced ringer does not mute it; no off switch, per the owner). Live only: nothing recorded or stored | Built in CI; **not yet tried on the phones**; closed-app playback needs the Firebase setup | `test/calls.integration.test.ts` (talk tests), `TalkTest` |
| Smoother video on a weak network (owner request 2026-11-12: hold 25 fps or more as long as possible): Auto degradation `MAINTAIN_FRAMERATE` instead of `BALANCED` (size is given up before frame rate), and a lighter simulcast ladder that always includes 180p at 30 fps / 0.2 Mbps (180p + 360p at 0.45 Mbps under the top size; was 360p + 540p), so the server can fall back to a small smooth picture. Forced sizes unchanged | Built in CI; **effect not yet measured on the phones** | — |
| Crash fix (owner report 2026-11-13, v142, vivo V2130, Android 14; crash log: `SecurityException: Starting FGS with type camera ... requires permissions`): a video call auto-answered after 10 s on a phone that had not granted the camera started `CallForegroundService` with the camera type, which Android 14 refuses. The service now asks only for the types whose permission is granted, is not started when neither is, and a refusal no longer closes the app. An incoming call also asks for the missing microphone/camera permission as soon as it rings (once each), not only on Accept | Built in CI; **to be confirmed on the phones** | — |
| Full-screen calls and message notifications (owner requests 2026-11-13, D-24 changed again): the call push opens the call screen directly when "Display over other apps" (`SYSTEM_ALERT_WINDOW`) is granted, so a call is full screen while the phone is in use; Home explains it once and opens Android's settings page (and the Android 14+ full-screen-notification page when that is off). `Push.MESSAGE_NOTIFICATIONS = true` and the server's `ChatService` has the push service again: "New message" only, not while Vault is on screen. Firebase set up by the owner on 2026-11-13 (repository variables, service-account file on the VPS; the owner reported the server picked it up) | Built in CI; **not yet tried on the phones**; phone makers (vivo, realme) may need their own background/auto-start setting | — |
| Owner's phone test of v144 with the redeployed backend (2026-11-13): the owner reported "sab work kr rha hai" after being asked to try message notifications, full-screen incoming calls, calls with the app closed, the walkie-talkie (app open, screen off, app closed), the camera-permission crash fix and video frame rate. No per-item results or measurements were given, so the rows above keep their own wording; treat this as a general confirmation by the owner, not a measured result | Owner-confirmed in general | Owner's message, 2026-11-13 |
| Missed-call line, replies and "typing…" (owner requests 2026-11-13): migration `20261113060000_message_kind_reply` adds `messages.kind` (`text`/`missed_call`) and `messages.reply_to_id` (SET NULL on delete); an unanswered video or voice call (ring timeout, or the caller gave up while it rang; never a decline or the walkie-talkie) writes a `missed_call` message from the caller, deleted like any message (D-01/D-02); sending accepts `replyToId`; `POST /conversations/:id/typing` relays `chat.typing` live, nothing stored. App: centred "Missed video call · time · Call back" line, Reply in the long-press row with the quoted message above the composer and the bubble, "typing…" under the name (shown 5 s, sent at most every 3 s) | Built in CI; **not yet tried on the phones** | `test/chat.integration.test.ts`, `test/calls.integration.test.ts`, `ChatControllerTest` |
| Minimise a call (owner request 2026-11-13, "call ko chhota karke chat karna"): the call now lives in the app (`AppContainer.activeCall`, `CallSession`), not in the call screen. "Minimise" on the call screen goes back to where the person was (e.g. the chat) and a small draggable picture of the other person (or a "Call with … · tap to return" pill) floats over the app; a tap returns to the call screen; it disappears when the call ends. This is inside Vault only: it is not Android's picture-in-picture over other apps | Built in CI; **not yet tried on the phones** | — |
| Green redesign (owner request 2026-11-19, palette `#051F20` `#0B2B26` `#163832` `#235347` `#8EB69B` `#DAF1DE`): Material 3 light and dark colour schemes rebuilt on the palette (`VaultGreen`), sent bubbles sage, call screen and mini call in the dark greens, avatars and launcher icon recoloured, window background before Compose draws in mint/deepest green. Layout unchanged | Built in CI; **not yet seen on the phones** | — |
| Snaps with streaks (owner decision D-27, 2026-11-19): backend `SnapService` (files in `SNAPS_DIR`, volume `vaultchat-snaps`; metadata table `snaps`; streak table `snap_streaks`; open = return once and delete; 24 h sweep; `snap` push and `snap.changed` signal; chat list `streak` and `pendingSnaps`). App: camera button in the chat header, `SnapCameraScreen` (CameraX: tap for a photo made upright and ≤ 1600 px JPEG, hold for a 720p video of at most 7 s; review, Retake, Send), "📸 … sent you a snap" banner in the chat, `SnapViewerScreen` (FLAG_SECURE, photo 10 s or tap, video plays once, one Replay from memory), 🔥 streak and "📸 New snap" on the chat list, "New snap" notification. Adds `androidx.camera:camera-video` (same CameraX 1.4.1) | Built in CI; **not yet tried on the phones** | `test/snaps.integration.test.ts` |
| Snaps fixes (owner report 2026-11-19, v148: "Could not send the snap"): the `vaultchat-snaps` volume was created owned by root, so the backend (user `node`) could not write and every snap failed; the image now creates `/snaps` owned by `node`, and an unwritable folder answers 503 `SNAPS_UNAVAILABLE` (the app says "Snaps are not set up on the server yet"; no internet has its own message). The owner also asked for Snapchat's flow: the camera is no longer a button in the chat header; **swiping right on the chat list opens it**, and Send opens a "Send to…" list where any number of paired people can be ticked | Built in CI; **not yet tried on the phones**; the existing volume needs its owner fixed once (`chown 1000`) | — |
| Snapchat-style layout (owner reference image, 2026-11-19; the green palette stays): chat list rows with a status square ("New snap" / "New message" / last activity · time), the 🔥 streak and a camera button per person; a bottom bar with chats, a round camera button (as well as the right swipe) and add-person. Chat: no bubbles; messages beside a thin coloured bar (dark green mine, sage theirs) under "ME" / the other name when the sender changes; a camera button beside the text field. A camera opened from a person's row or chat ticks them in "Send to…" already | Built in CI; **not yet seen on the phones** | — |
| Bottom menu and Map (owner, 2026-11-19): the bottom bar is now Chat (selected; the app opens on it), the round Camera, and Map; adding a person stays as the + at the top. Map (D-06 widened by the owner: "Jude hue logon ki location"): backend `GET /location-sharing/connections` returns each connected person's latest point (only people sharing under consent version 3, only to a user who is sharing) and the user's own; consent text version 3 says connected people see the latest location, so every phone asks once more on next open. App `MapScreen`: OpenStreetMap tiles drawn in Compose (no new library), pinch and drag, + / −, a pin with the name and "x min ago" per person, a chip per person to centre on them, OSM credit | Backend tests pass locally (149, including the new Map test); app built in CI; **not yet seen on the phones** | `test/location.integration.test.ts` |
| Better snap quality (owner, 2026-11-19): photos are taken with the camera's quality mode at its highest resolution and sent up to 2560 px on the long side at JPEG quality 92 (lowered step by step only above 5.5 MB; was 1600 px at 85, "minimise latency"); videos are 1080p where the phone can (then 720p, 480p) at 12 Mbps, about 11 MB for 7 s, under the 20 MB limit | Built in CI; **not yet seen on the phones** | — |
| Stay signed in (D-28, owner 2026-11-19): found the cause of the repeated logouts: after one request refreshed the tokens, any other request or the live connection still using the old access token got `SESSION_REVOKED` and the app signed out. Now an unknown access token answers `TOKEN_EXPIRED`; the app refreshes on any 401 and ends its session only when the refresh is refused; the server renews from the previous refresh token at any time and lets two refreshes at once both succeed; sessions last a year without use (was 30 days) and 10 years in all (was 90 days; older sessions are moved over on their next refresh). Also the launcher icon's shield and padlock are now dark green (`#051F20`) | Backend tests pass locally (151); app built in CI; **not yet tried on the phones** | `test/auth.integration.test.ts`, `RemoteConnectionRepositoryTest` |
| Background location, Snap Map style (owner, 2026-11-19; D-06 changed): `ACCESS_BACKGROUND_LOCATION`; a WorkManager job (`BackgroundLocationWorker`, adds `androidx.work:work-runtime-ktx` 2.9.1) sends one position about every 15 minutes while the app is closed, only with sharing on, "Allow all the time" and the phone's location on; scheduled on app open, cancelled otherwise. Home asks for "Allow all the time" at most once a day; not required. Consent version 4 (every phone asks again) | Built in CI; **not yet tried on the phones** (Android may delay or stop background work on phones with aggressive battery saving, e.g. vivo) | — |
| Smoother UI (owner, 2026-11-19): a snap photo is decoded and made upright off the main thread (the camera no longer freezes for a moment after a tap; a second tap while it is being made is ignored); an opened snap photo is decoded off the main thread; opening a chat jumps to the newest message instead of scrolling through all of them (new messages still scroll smoothly) | Built in CI; **not yet seen on the phones** | — |
| UI/UX upgrade (owner brief 2026-11-20, UI only; [audit](ui-upgrade/ui-audit.md), [report](ui-upgrade/implementation-report.md)): design tokens (`ui/theme/Tokens.kt`) and shapes/type scale; shared components (`ui/components/Polish.kt`); Home header with expandable search, Settings and "+", rows with right-aligned time and unread badge, loading placeholders, animated rows; chat bubbles (mine right, theirs left, grouped runs), animated typing dots, deletion rule as a bottom sheet, focus outline and animated send button in the composer, clearer sending/failed states; new Settings screen with real rows only (no sign-out); call screen pulsing avatar and connection-quality bars from real stats; directional screen transitions; calls now ring on the Map and Settings screens too | Built in CI; **not yet seen on the phones** | — |
| Settings button removed (owner, 2026-11-20): the Home header keeps search and "+"; the Settings screen and its route and strings are deleted (D-29 updated). Calls still ring on the Map | Built in CI; **not yet seen on the phones** | — |
| Snap zoom and sharper photos (owner, 2026-11-20): pinch on the camera picture zooms the lens (within its zoom range); after taking a photo, and when opening a received one, pinch zooms up to 5x with drag, double-tap toggles 2.5x (`ZoomableImage`, high-quality filtering; a single tap still closes a received photo). Photos: camera JPEG at quality 100, sent up to 3264 px on the long side (was 2560) at JPEG 95, stepping down only above 5.5 MB | Built in CI; **not yet seen on the phones** | — |
| Video call in the owner's reference design (`active_video_call.html`, 2026-11-20): while a video call is connecting or connected, the picture fills the screen under a dark top/bottom gradient; header with a round minimise button, the name and a monospace status line (time · connection quality; the reference's "Encrypted" is **not** shown, per CLAUDE.md: no encryption claims), a pill with a coloured dot and the received resolution and frame rate from real call stats ("720p · 30 fps"); the self view 112×160 dp bottom-right with a border and a small flip button; one rounded bar of round controls (mute, camera, switch, speaker, red end). The old extra controls (switch their camera, camera zoom for both, noise filter) moved into the switch button's menu. Colours are the reference's (#111317, #1E222B, #272C37, #2E3442, #C81E1E); the reference's fonts (Instrument Sans, Red Hat) are not bundled: system sans and monospace are used. Voice calls, ringing and ended screens are unchanged | Built in CI; **not yet seen on the phones** | — |
| Login in the owner's reference design (`login.html`, 2026-11-20): white screen with the reference's blue (#254EDB) in light and dark mode; top: blue lock mark, "VaultChat" and a "Private Access" pill; middle: "Sign in to your vault", intro, labelled Username (with "Assigned by your workspace administrator") and Passphrase fields (48 dp, 12 dp corners, thin border, focus ring, show/hide eye), full-width pill "Sign in"; bottom: "No public registration." with the forgot-password line and "VaultChat Android v…" in monospace. Left out on purpose: the reference's "Unlock with biometrics" button and its "Device keys are verified locally" line (the app has neither). Server and error messages kept | Built in CI; **not yet seen on the phones** | — |
| Chat in the owner's reference design (`chat_conversation.html`, 2026-11-20): white screen, blue (#254EDB) sent bubbles and grey received ones (16 dp, 4 dp corner by the sender, max 82 %), time under each message with ✓ sent / ✓✓ blue read (from `peerReadSeq`) or ⏱ when a timer is on, "Today"/date chips, header with back, two-letter avatar, name and typing, voice, video and ⋮ (Disappearing messages, Walkie-talkie), a strip with "Private chat · screenshots blocked" and the timer pill, composer with a round snap button, a grey pill input (white with a blue outline while typing; still the no-learning EditText) and a round blue send arrow. Not shown on purpose: "End-to-end encrypted", "Online · Verified" (no presence; no encryption claims), the location button (no in-chat location sharing). Reactions, replies, missed-call lines and failed/sending states kept | Built in CI; **not yet seen on the phones** | — |
| Disappearing messages (D-30, owner 2026-11-20): screen in the reference design (`message_expiry_settings.html`, without 7 days): explanation, bordered radio list Off / 1 Minute / 5 Minutes / 1 Hour / 24 Hours with "Currently active", pill button "Set … expiry". Backend: migration `20261120060000_disappearing_timer` (`conversations.disappear_seconds`, `messages.seen_at`, kind `disappear`), `PUT /conversations/{id}/disappearing`, `seen_at` set on read, timer sweep, exit deletes only when Off; history returns `disappearSeconds` and `peerReadSeq` | Backend tests pass locally (152, new D-30 test); app built in CI; **needs the migration on the server** (owner redeploys); not yet seen on the phones | `test/chat.integration.test.ts` |
| Save own snap (owner 2026-11-20, D-27 changed): Save button on the review screen saves the photo (Pictures/Vault) or video (Movies/Vault) through MediaStore, no permission; received snaps cannot be saved | Built in CI; **not yet seen on the phones** | — |
| Emoji effects (owner 2026-11-20, like Apple Messages): a message of only 1–3 emoji plays a full-screen effect once on both phones when it appears: hearts (any colour heart, 😍 🥰 😘) float up, confetti (🎉 🎊 🥳 🎂 🎈) falls, plus 🔥, 😂/🤣, ⭐/✨, flowers and 👍; the sender sees it on send. Messages already there when a chat opens do not replay; skipped when Android's animations are off; client only, nothing sent or stored (`domain/chat/EmojiEffects.kt`, `ui/chat/EmojiBurst.kt`) | Unit tests `EmojiEffectsTest`; built in CI; **not yet seen on the phones** | `EmojiEffectsTest` |
| Reference screens in the green theme (owner 2026-11-20: "core app ke green UI mein"): login, chat, disappearing messages and the video call keep the reference layouts but take their colours from the app's green theme (`Ref` maps to `MaterialTheme` colours, so light and dark mode both work; the video call uses the dark greens with the red end button). Before this they used the references' blue and grey | Built in CI; **not yet seen on the phones** | — |
| Emoji effects for every emoji (owner 2026-11-20): besides hearts, confetti, fire, laughter, stars, flowers and 👍, now also tears (😢 😭 🥺), rain, snow, money, music, sleep (💤), anger (💢), clapping, 🙏, 💯, 🚀, cheers (🥂 🍾), sun/rainbow, night, 👻/🎃, 💋, 💔 (falls), leaves, 🦋 and gifts; any other emoji-only message (1–3 emoji) floats its own emoji up the screen | Unit tests `EmojiEffectsTest`; built in CI; **not yet seen on the phones** | `EmojiEffectsTest` |
| Native crash on v158 (realme RMX5108, Android 16, 2026-11-20 11:14 UTC): SIGABRT, `libc++ Hardening assertion __idx < size() failed: span<T>::operator[]`. The crashing thread was cut from the copied log, so the cause is **not confirmed**. Suspected: the emoji effect drawing text at a near-zero scale; it now never goes below 0.4 and draws 18 pieces (was 26). The crash log now puts the thread around `abort` first and keeps 12 000 characters (was 6 000), so the next report names the crashing thread | Built in CI; **not confirmed fixed** until the owner's phone runs it | — |
| Better typing in chat (owner 2026-11-20): the keyboard opening keeps the newest message in view; an Apple Messages-style "…" bubble at the end of the list while the other person types; a new message scrolls into view only when you are at the bottom or it is yours, otherwise a round ↓ button (with a count) brings you back; autocorrect and suggestions on in the input (the keyboard is still asked not to learn), 16 sp text; a light vibration on send; "N characters left" near the 4 000 limit | Built in CI; **not yet seen on the phones** | — |
| Dark Map like the owner's reference (2026-11-20, Snap Map style): the Map tab fills the screen with a dark navy map (the same OpenStreetMap tiles, recoloured while drawing; no new map provider), people as round coloured markers with their initials and a white ring (no photos), me as a blue dot with a soft pulse; the name chips under the map are gone (owner: "niche me and partner k name nhi dikhenge"); tapping a marker shows its name and "x min ago"; round buttons: refresh (top right), show everyone and show me (bottom right); +/− removed (pinch to zoom); OSM credit kept small at the bottom left. Data and rules unchanged (D-06: only each connected person's latest point) | App built and tested in CI; **not yet seen on the phones** | — |
| Map back to light (owner 2026-11-20 after v162: "Map ko light hi rhne do"): the tiles are drawn as OpenStreetMap draws them again (no dark recolouring); my own marker is again the round one in the theme's colour with "M" (owner: "Mera blue ko bhi phle jaisa krdo"); the other people's round markers, the buttons and tap-for-name stay | App built and tested in CI; **not yet seen on the phones** | — |
| Snap camera flash and sound (owner 2026-11-20): two round buttons at the top right of the camera. Flash: back camera uses the phone's flash for a photo and its light while a video records; front camera turns the screen white at full brightness for a moment before the photo, and frames the picture with a warm white glow at full brightness while a video records; brightness goes back afterwards. Sound: off records the video without the microphone (asks for the microphone when not allowed yet) | App built and tested in CI; **not yet seen on the phones** | — |
| Everyday UX batch (owner 2026-11-21): chat: swipe a message right to reply (a reply arrow shows, a light tick past the point), double-tap a message for ❤️ (again removes it), tap a quote to scroll to the original message, lit up for a moment. Snap camera: tap to focus and set the light there (a ring shows), double-tap to switch cameras. Snap photo: "Aa" adds a caption on a dark band (drag it up or down) and the pen draws in 7 colours with undo; both are painted into the same photo before sending or saving (videos are sent as recorded). Map: a person's name label has Chat, voice call and video call buttons | App built and tested in CI; **not yet seen on the phones** | — |
| Chat polish and screen transitions (owner 2026-11-21): messages one person sends within 3 minutes are grouped (3 dp apart, only the last has the time and the bubble's small corner); a message you send pops up from the input and an arriving one rises in with a soft spring (messages already there when the chat opens stay still); screens slide in over the previous one, which drifts left and dims (Back reverses it); camera, snaps and calls grow into place and fade; the Map fades like a tab | App built and tested in CI; **not yet seen on the phones** | — |
| Audit fixes (security and code-quality audit 2026-11-21, owner: "fix krdo"): a snap upload over the limit is read and dropped only up to 2× the limit, then no longer read (still a clean 413, nothing written); npm advisories cleared (eslint 10.15.0, typescript-eslint 8.73.0, override `rimraf → glob 14.0.6` for firebase-admin's google-gax, which lists rimraf but never loads it); the snap editor paints text and drawing off the main thread; the chat list uses indexed items instead of searching the list per row | Backend: typecheck, lint, build and 152 tests pass locally (new 13 MB upload case); `npm audit` 0 vulnerabilities; app built and tested in CI | `test/snaps.integration.test.ts` |
| Typing lag fix (owner 2026-11-21: "typing krne pr bugg hai", slow/lag): the draft is read only by the new `ChatComposer`, so each letter redraws the composer instead of the whole chat screen (header, status strip, message list call); the message field no longer sets its hint, colours and enabled state again on every letter (setting the hint re-measured the field each time) | App built and tested in CI; **not yet seen on the phones** | — |
| Lag-free pass (owner 2026-11-21: "pure app ki UI … lag free"): the phones now get a new `phone` build type instead of `debug`. It keeps the same package (.dev), test key and server, so it installs over the current app as an in-app update, but it is not debuggable: Android optimises the app and Compose drops its debug checks. Code shrinking (R8) is not used yet. The phone-apk workflow builds `assemblePhone`, and CI builds it too. The Map reads pan and zoom only while laying out and drawing, so markers are no longer rebuilt on every frame of a drag; tiles to fetch come from a `snapshotFlow`. Chat bubbles use a layout limit instead of `BoxWithConstraints`, which composed every bubble twice. Side effect: the debug-only call stats overlay no longer shows on the phones | App built and tested in CI; **not yet seen on the phones** | — |
| Wider crash log (owner 2026-11-21: the app closes by itself after the first letter typed in a chat, and no crash card appears; cause **not yet known**): besides Kotlin crashes and native crashes, the Home crash card now also shows any other way the app ended while on screen, from Android's exit records. That covers a freeze (ANR, with the main thread's stack), the system killing it (memory, signal, too much work) and a crash the handler could not write. The app's own recent warnings and errors from the system log are added. Background kills and normal exits (user swipe, update) are not shown | App built and tested in CI; waiting for the next occurrence on the phone | — |
| Gallery snaps and view once (owner 2026-11-21, D-27 changed): the snap camera has a Gallery button (Android photo picker, no storage permission) for a photo or a video of at most 30 s. The photo is decoded upright at most 3264 px; the video is re-encoded with Media3 Transformer to H.264 at most 720p and 3.5 Mbps with AAC. Both are sent as snaps with the same rules (deleted on open or after 24 h). Any snap can be marked "View once": `snaps.view_once` (migration `20261121060000_snap_view_once`), `?once=true` on send, `viewOnce` in the list, `X-Snap-View-Once` on open, and the viewer gives no replay and shows a "① View once" badge. Save is hidden for gallery items, which are already saved | Backend: typecheck, lint and 153 tests pass locally (new view-once test); app built and tested in CI; **owner must redeploy the backend** (migration); **not yet seen on the phones** | `test/snaps.integration.test.ts` |
| Night mode and call light (owner 2026-11-21). **Snap camera Night mode** (moon button): where the phone offers CameraX's NIGHT extension, it is used for photos (extensions cannot record, so in night mode a tap takes a photo and hold does nothing); elsewhere night mode sets the brightest exposure compensation and video still works. **Video call Light** (new button in the call controls): on the back camera the phone's torch. LiveKit's usual Camera2 camera cannot control the torch, so the first time the light is turned on in a call, the call's camera moves to LiveKit's CameraX camera (`livekit-android-camerax` 2.29.1, registered for that call only, with its own lifecycle so it keeps running in the background) through the same republish a camera flip uses; calls that never use the light are unchanged. On the front camera it shows a warm white frame around the screen at full brightness. Flipping the camera moves the light between the two; if the torch cannot be turned on, a message says so | App built and tested in CI; **not yet seen on the phones** (the CameraX call path especially) | — |
| Night mode in video calls (owner 2026-11-22): the call's Light button opens a small menu with Light and Night mode. Night mode brightens the sent camera video in the app's existing frame processor (`ZoomVideoProcessor`, now zoom + night): each frame is read as I420 and its brightness plane goes through a gamma 0.55 curve (dark 40 → 92, middle 128 → 175). Colour is unchanged; the other person and the self-view see the result, on every phone. On LiveKit's CameraX camera (after the light was used) the camera's exposure compensation is also raised to its maximum. It stays on across camera flips | App built and tested in CI; **not yet seen on the phones** (CPU cost per frame unmeasured) | — |
| Chat doodle background (owner 2026-11-22, "light sa and lovely chatting shape"): behind the messages, the screen colour with a very light pattern of the app's own line drawings in its green: hearts, two hearts, chat bubbles, typing dots, stars, sparkles, a moon, flowers, smileys, a letter, music notes and dots. About 10 % opacity, a little stronger in dark mode. It is drawn once into a 320 × 384 dp tile (a 5 × 6 grid with jitter, so there are no seams) and repeated with an image shader, so scrolling costs nothing extra. It is an original drawing, not a copy of another app's wallpaper | App built and tested in CI; **not yet seen on the phones** | — |
| Busy calls (owner 2026-11-22, "haan bana do"). (1) **One call at a time for real:** `CallService.start` re-checks inside a transaction that holds PostgreSQL advisory locks on both people (in sorted order), so several people calling or sending a walkie-talkie to one person at the same moment create exactly one call; the others get `409 PEER_BUSY` and their LiveKit rooms are deleted. The previous check was not atomic across different connections; a test shows the race without the lock (3/3 failures) and none with it. (2) **Missed-call line when busy:** a voice or video call to someone on another call leaves the usual "Missed call" line in their chat with the caller, to call back from. Never for the walkie-talkie. (3) **Clear message:** the app tells `PEER_BUSY` apart from `CALL_IN_PROGRESS`; the caller sees "They are on another call. Try again in a little while." | Backend: typecheck, lint and 154 tests pass locally (new concurrent-start test, missed-line check); app built and tested in CI; **owner must redeploy the backend**; not yet seen on the phones | `test/calls.integration.test.ts`, `CallControllerTest` |
| Denser chat doodles (owner 2026-11-22: "doodles bhut kam … gap bhut jayda … mini doodles"): 48 dp cells (6 × 7 per tile, was 64 dp, 5 × 6), each doodle about 50–60 % of its cell (was 40–52 %). New doodles: a cup with steam, a camera, a paper plane, a balloon and a squiggle. Mini doodles fill the gaps: a tiny heart, plus, sparkle, ring, dot or wave in the top-left corner of every cell and the bottom-right of most. Everything still stays inside its own cell, so tiles have no seams | App built and tested in CI; **not yet seen on the phones** | — |
| **Release 0.2.0** (owner 2026-11-22: "yha tak final kro … V 0.2.0"): Android `versionName` 0.2.0 (shown on the login screen and, with the build number, on the crash card), backend `package.json` 0.2.0, and a new `CHANGELOG.md` listing what came since 0.1.0 (builds v154–v173). No behaviour change | App built and tested in CI | — |
| **Liquid Glass look** (owner 2026-11-22: mockup approved with "gradient remove … glossy add kro and glass bhi", then "ye design app mein laga do pure app mein"): new colours (light grey `#F2F2F5` / near-black `#0C0C0F` screens, green accent `#0C7F57` / `#3DDC97`; `ui/theme/Theme.kt`, window colours in `res/values/colors.xml`) and a glass toolkit (`ui/theme/Glass.kt`: `glass()` = see-through white fill, top shine, bottom reflection, bright rim; `glossy()` = shine on solid colours; `glassBackdrop()` = plain screen with one soft warm glow). Applied to Home (glass header buttons, All/Unread in one glass capsule, each chat a glass card, glass camera button, floating glass tab bar with a glossy camera), chat (glass header buttons, glass expiry pill, theirs glass bubbles and mine glossy green, glass day chips, quotes, missed-call lines, typing bubble, ↓ button, reaction picker and pills, glass composer pieces; doodles drawn over the backdrop), the disappearing-messages screen, login, pairing tiles and cards, password, location, settings groups, banners, primary buttons, glossy coloured avatars with white initials, map buttons, and glossy buttons on the camera and call screens. No real blur of what is behind (Compose cannot, and blurring every frame would cost battery and smoothness), so fills are more solid than the mockup. The launcher icon is unchanged. | App built and tested in CI; **not yet seen on the phones** | — |
| **Dark glass, always dark** (owner 2026-11-22: reference pictures of dark glass morphism, "Dark hi rhegi ab app", then the dark mockup with "must be same"): the app is always dark (no light mode; status and navigation bars always with light icons; window colour `#0B0B0D`). Screens are near-black with a faint teal light top right and a faint warm light bottom left (no bubbles in the background). Glass (`ui/theme/Glass.kt`): a fill lighter at the top left, a thin light border with a bright top edge and a softer bottom edge; `glassTrack()` + `glassInset()` for the All/Unread switch and the tab bar (chosen segment pressed in); a silver camera button. Avatars are the mockup's dark grey-teal ball with a white initial for everyone. Chat: header is back, the person in a glass capsule (tap for disappearing messages and walkie-talkie, which replaces the ⋮ button), voice and video; the timer pill sits centred under it (the "Private chat · screenshots blocked" line is gone); "· Read" as text under my messages; mint glossy bubbles for mine, glass for theirs. **The chat doodle background was removed** to match the mockup. Home rows: no status square, time always grey, "New snap" in the accent colour. | App built and tested in CI; **not yet seen on the phones** | — |
| **iOS-like motion** (owner 2026-11-22: "ultra level ke animation … jaise apple mein … read or unread mein switch krte hai toh apple type slide ho glass effect ke sath"): `ui/components/GlassMotion.kt` and `GlassSegmented.kt`. All/Unread is one glass switch whose pressed-in glass slides to the chosen option with a spring, stretching and flattening like liquid with its speed; it can be dragged with a finger and snaps to the nearest option, with a haptic tick. The tab bar's pressed-in glass slides between Chats and Map, starting from the tab the user came from. Springy press-and-bounce on chat rows, glass buttons, the camera button, tabs, the chat header capsule, the timer pill and all round chat buttons. Chat rows cascade in one after another and spring to new places; the large "Vault" title shrinks and fades as the list scrolls; unread badges pop when the count changes; the search field and the "typing…" line spring open; the send button grows in with a bounce once there is text; the reaction picker rises in with its emoji one after another. Animations are springs read in the layout or draw phase only (no recomposition per frame). | App built and tested in CI; **not yet seen on the phones** | — |
| **Premium finish** (owner 2026-11-22: "Puri ui ko apne hisab se luxury bnao or premium bhi … Glass effect ko High low krne ki full permission"): glass now has a cut-edge rim brightest at the top-left corner, a thin lip of light inside the top edge, a slightly stronger fill and a very fine grain (one small tile, repeated); the screen behind has a soft vignette and a trace of grain so its lights do not band. Material's own surfaces (dialogs, menus, pickers) use neutral glass greys instead of the default purple-grey, elevation lightens them with white instead of tinting them mint, and dialogs have 28 dp corners. Typography: tighter large text, airier body text, tabular figures for times. Brushed-silver "Vault" and login heading; mint with depth (lighter top) for my bubbles, the send button, badges and the timer button, with a soft mint glow around the send button; a faint mint light in chat cards with something new; light sweeps once across the silver camera button; the empty Home state is a glass card. The map's own "M" marker colour is unchanged. | App built and tested in CI; **not yet seen on the phones** | — |
| **Premium redesign pass** (owner 2026-11-22, pasted brief "VaultChat – complete Android app premium redesign & engineering audit"). Out of scope by CLAUDE.md and left out: registration, profiles, profile editing, group chats, voice messages, media in chat, blocked-users and call-history screens (none exist, none may be added). **Camera:** shutter ring with a red recording arc for the 7 s allowed; the disc dips under the finger and becomes a red rounded square while recording; white capture blink with a haptic tick; black cover that fades while the camera starts or switches; flip button (icon turns; double-tap still flips); zoom pill shown above 1x, tap for 1x; springing focus ring; glass controls with a dark tint; glass review actions with a mint "Send to…"; recipient rows with avatars; glass permission card whose button opens Android settings when access is blocked (it used to only re-ask, which does nothing then). **Snap viewer:** glass cards for opening, gone and after; the photo timer bar is drawn from one animation instead of recomposing every 100 ms. **Map** (stays light, owner 2026-11-02): framed as a rounded card on the dark glass screen, which fixes the status bar's light icons and the tab bar sitting on the light map after the app went always-dark; glass loading and message cards; while a tile loads, the enlarged quarter of the tile one level out is drawn, so zooming no longer flashes empty squares; markers drop in, the chosen one lifts, a beacon ring spreads from my marker, the name card grows out of its marker. **Chat:** the reply bar slides open and folds away; reaction pills rise in and pop on change. **Calls:** glass backdrop for voice, ringing and ended; glass control dock and round buttons with springy presses; glowing end button; spreading rings round the waiting avatar; Accept breathes while ringing. **Navigation:** pushes and pops use a critically damped spring; camera, snaps and calls rise in with a soft spring. | App built and tested in CI; **not yet seen on the phones**; no emulator here (no Android SDK, dl.google.com blocked) | — |
| Camera bottom controls overlapped (owner 2026-11-22 screenshot, v177: the hint pill ran over the Gallery button): the hint and zoom pills now stack above one row in which Gallery sits level with the shutter (a matching space on the other side keeps the shutter centred); the hint is narrower (at most 300 dp, centred, smaller text) and fades after 4 s, while the night-mode note and the recording timer stay while they apply. | App built and tested in CI; **not yet seen on the phones** | — |
| **Light Material 3 look, glass removed** (owner 2026-11-22: "liquid glass remove krdo just google msg jaisa look dedo", "dark app ko bhi light krdo"): the app is always light, with Material You colours from the wallpaper on Android 12+ and a calm blue scheme before that (`ui/theme/Theme.kt`); light status and navigation bars and window. The glass toolkit is replaced by flat tonal surfaces (`ui/theme/Surfaces.kt`: `panel`, `panelTrack`, `selectedPill`, `screenBackground`); shine, glow, grain, sheen, silver text and mint gradients are gone. Home: Material title with search, plain chat rows (bold when something is new), colourful avatars with white initials, an extended "Connect" button over the list, a Material navigation bar whose selected pill slides between Chat and Map, a filled camera button. Chat: Material top bar (back, avatar, name, voice, video, ⋮ menu with disappearing messages and walkie-talkie), theirs in a light grey bubble, mine in the primary container colour, a tonal input pill and a filled send button. Camera, snap viewer and calls stay dark around the picture with dark panels. Map: light background, Material floating buttons. Motion (springs, sliding switch, cascades) is kept. Guidance from the ui-ux-pro-max skill had no Compose/Material match; Material 3 conventions and its contrast/touch-target checks were used. | App built and tested in CI; **not yet seen on the phones** | — |
| **Green palette back** (owner 2026-11-23: "ab vhi green color palate use krdo"): the light Material look keeps its layout, but its colours are now the owner's six greens (`#051F20`, `#0B2B26`, `#163832`, `#235347`, `#8EB69B`, `#DAF1DE`) instead of wallpaper colours: pine `#235347` as the main colour, mint `#DAF1DE` for my bubbles, light green-white `#F4FAF5` screens, green-tinted surfaces; avatars in green shades; the camera, snap viewer and calls use the dark greens again. Wallpaper colours (Material You) are off. | App built and tested in CI; **not yet seen on the phones** | — |
| **Chat doodles back** (owner 2026-11-23: "whatsapp chat ki trh background m doodle lagnae hai"): the doodle wallpaper removed on 2026-11-22 is restored behind the messages and the empty chat, in the green theme (pine ink at 13 %) over the light screen colour; one tile drawn once and repeated. | App built and tested in CI; **not yet seen on the phones** | — |
| **Just Notes** (owner 2026-11-23, D-31: notes feature, app named "Just Notes" everywhere, notes as the main screen, notes on the server, chats behind a hidden gesture): backend `notes` table (migration `20261123060000_notes`), `NoteService` and `GET/POST /notes`, `PATCH/DELETE /notes/{id}` (`backend/src/notes`, `backend/src/routes/notes.ts`). Android: after sign-in the app opens on `NotesScreen` (two-column cards, newest change first, "New note" button) and `NoteEditorScreen` (title and text, saved on its own 0.8 s after typing stops and on Back, delete with a confirmation); tapping (or holding) the "Just Notes" title opens the chat list, with the Map and camera behind it (owner: "saari screens sirf just notes pr tap krne pr aaye"), Back returns to the notes; the chat list header now says "Chats". The app name and every user-facing "Vault" text say "Just Notes"; the launcher icon (same sage square on pine) and the status-bar icon show a notes page instead of the shield and padlock. | Backend typecheck, lint and tests pass locally, including `test/notes.integration.test.ts` (CRUD and order, another user's note is 404, 401/400 validation); Android built in CI; **not yet seen on the phones; the backend must be redeployed for the migration** | — |
| **Shared notes** (owner 2026-11-23: a user's notes are shown to the people they are connected with, who can add lines; own notes look normal, others' in green): new `note_lines` table (migration `20261123100000_note_lines`); `GET /notes` now returns own and connected people's notes with `mine`, `authorUsername` and `lines`; `POST /notes/{id}/lines` and `DELETE /notes/{id}/lines/{lineId}`; editing and deleting a note stay with its writer. Android: connected people's notes are mint-green cards headed "From <name>", the last three added lines show on each card (others' in green); opening someone else's note shows it read only with an "Add a line" bar; lines show who added them, with a cross for the writer of the note or of the line. | Backend typecheck, lint and tests pass locally (158, including the new sharing test: visible only to connected people, they cannot edit or delete, lines added and removed with the right rights, blank and long lines refused, lines deleted with the note); Android built in CI; **not yet seen on the phones; backend redeploy needed for the migration** | — |
| **UI design skill in the repo** (owner 2026-11-23: "Repo me add kar du … yes"): the third-party `ui-ux-pro-max` Claude Code skill (MIT licence, nextlevelbuilder/ui-ux-pro-max-skill) is committed under `.claude/skills/ui-ux-pro-max/` so every new session has it; tooling only, nothing in the app or backend changes. | `scripts/check-secrets.sh` passes with the files tracked; the skill's search script runs from the repo copy | — |
| **Lovelier notes and "New notes added"** (owner 2026-11-23: "notes wali screen lovely bnao button fix kro delete notes ka button accha kro", "jab bhi koi msg aaye toh notification jaye new notes added"; design checked against the ui-ux-pro-max skill: flat with micro-interactions, specific delete confirmation): notes list with a larger title and note count, a search pill (filters on the phone), pull-to-refresh, 20 dp cards that press in and cascade in, white own cards with a soft shadow, mint shared cards with the person's initial, added lines with a side accent, a line count; the "New note" button is pine with a pencil and shrinks to its icon on scroll. Editor: a saved/saving chip with a tick, a soft red round delete button, "Edited …" under the title, the shared-note banner with an initial, "Added lines" heading; delete asks "Delete “title”?" with a red "Delete note" and "Keep note". Notifications: the message and snap notifications now say "New notes added" (channel "Notes") and also show while the notes screens are open; the notification permission is also asked on the notes screen. | Android built in CI; **not yet seen on the phones** | — |
| **Avatars and nicknames** (owner 2026-11-23, D-32): backend `users.avatar`, `nicknames` table and message kind `nickname` (migration `20261123120000_avatars_nicknames`), `ProfileService`, `PUT /me/avatar`, `PUT /connections/{id}/nickname` (writes the "changed your name" line through `ChatService.recordNicknameChange`); connections, `/me` and notes return avatars and nicknames. Android: 24 built-in avatars (emoji on soft circles) in `InitialsAvatar(avatar = …)`; the user's own avatar sits in the chat list header and opens a picker sheet; avatars show in the chat list, chat header, shared notes and snap recipients; the chat ⋮ menu has "Nickname" (dialog, remove option); the nickname replaces the username everywhere the person is shown; the chat shows "You changed their name from A to B" / "A changed your name from B to C". | Backend typecheck, lint and tests pass locally (160, including `profile.integration.test.ts`: avatar set/refused/cleared and shown to the peer, nickname visible only to the setter, one chat line per real change, 404/400 cases); Android built in CI; **not yet seen on the phones; backend redeploy needed for the migration** | — |
| **Smoother video calls that follow the network** (owner 2026-11-23: "video call mein try kro ki higher framerate provide kr pao", "agar network slow hai toh 360p and 30 pr dedo", "network ke according quality better ho jaye"): `LiveKitMediaSession` captures and encodes up to 720p at 60 fps where the camera reports it (60 fps AE range and 720p at ≤ 16.7 ms per frame; not in power saving or when warm), with 1.4× bitrate ceilings; 1080p and lower simulcast layers stay 30 fps. In Auto, `RoomEvent.ConnectionQualityChanged` for this phone: poor/lost for ~4 s → republish at 360p 30 fps; good/excellent for ~12 s → back to the chosen size and frame rate; a user-picked size is left alone. The call statistics line ("720p · 60 fps") shows what is received. | Android built in CI; **requires verification on real phones** (whether 60 fps is delivered, CPU and heat, how often it switches) | — |
| **New launcher icon in Deskzo blue** (owner 2026-11-23, reference picture of a notes icon: "isko deskzo ke color mein bnana"): original vector drawing, not a copy: `ic_launcher_background` is a blue page (gradient #0232D6 → #3B78FF around Deskzo's #0249FE) with faint ruled lines and a dotted top line; `ic_launcher_foreground` is a white pencil with a dark-blue lead and a soft shadow, and the bottom-right corner curling up (light-blue flap, white underside), kept inside the visible area of round and square masks. The status-bar icon is unchanged. | XML checked locally; previewed under square, round and small masks; Android built in CI; **not yet seen on the phones** | — |
| **Change password from the app** (owner 2026-11-23: "Haan bana do change password button"): the avatar sheet (the user's own avatar at the top of the chat list) ends with "Change password", which opens the existing change-password screen unforced (Back allowed; done returns to where the user was). The server already ends the user's other sessions on a change (`POST /auth/change-password`). A forgotten password is still reset only by the administrator: the app keeps no email or phone number to verify a user by. | Android built in CI; **not yet seen on the phones** | — |
| **No second "current password" after an admin reset** (owner 2026-11-23: "reset password se current password hta do"): the sign-in screen hands the temporary password to `AppContainer.temporaryPassword` (memory only) when the server says a change is required; the forced change screen takes it once (then clears it), hides the current-password field and sends it with the new one. `POST /auth/change-password` still verifies it; a refusal, or an app restart in between, shows the field again. The user-chosen change (avatar sheet) still asks for the current password. | Android built in CI; **not yet seen on the phones** | — |
| **In-app update says why it failed** (owner 2026-11-23: "Samsung m install nhi ho rhi", screenshot of "The update could not be installed"): each Update/Retry first asks the server for the build it offers now, so a build published after the last check no longer fails its checksum on every retry; a checksum mismatch during the download refreshes and tries once more. The banner now gives the reason and what to do: download stopped, blocked by the phone (Samsung Auto Blocker), signed with another key (uninstall once), not enough space, cancelled, or other. **Cause on the owner's Samsung not yet known**; the new text shows it from the next failure on. | Android built in CI; **not yet seen on the phones** | — |
| **Avatars on the Map and the call screen; checklist notes** (owner 2026-11-25): `GET /location-sharing/connections` returns `me.avatar` and each person's `avatar` and `nickname`; Map markers show the built-in avatar on its soft circle (my own too), else initials as before, and use the nickname as the name. The call screen's round avatar looks the person up in the user's connections by the name shown and draws their avatar. Checklist notes: a note whose every line starts with "☐ " or "☑ " is a checklist (no server change; stored in the note text). The notes screen has a small "New checklist" button above "New note"; the editor has a checklist toggle (text ↔ list), one row per item with a tick box, Enter adds the next item, a cross removes one, ticked items are struck through; cards show up to six items with ☐/☑ and "+N more". Only the writer ticks; connected people see it read only. | Backend typecheck, lint and tests pass locally (160; the Map test now checks avatars and nickname); Android built in CI; **not yet seen on the phones; backend redeploy needed for the Map avatars** | — |
| **Bluetooth earbuds in voice and video calls** (owner 2026-11-26): the manifest lacked `BLUETOOTH_CONNECT` (and the pre-Android-12 `BLUETOOTH`), so LiveKit's audio switch could not see earbuds on Android 12+. Added both; the call screen asks for Bluetooth once after the microphone and, if granted mid-call, restarts the audio switch so the earbuds appear. `LiveKitMediaSession.audioOutputs` follows the switch's device list; with earbuds or a wired headset the speaker button shows the current output (earbuds' name / Phone / Speaker) and opens "Hear the call on" to pick one. Earbuds that connect mid-call take the call automatically. | Android built in CI; **requires verification on real phones with earbuds** | — |
| **Quick hide, live notes, chat during a call** (owner 2026-11-26). Quick hide: `FaceDownWatcher` (gravity sensor, only while the app is in front) on the chat screens (chat list, chat, Map, pairing, snap viewer; never on a call or the camera) returns to the notes when the phone lies screen-down for 0.5 s; two Backs already lead from a chat to the notes. Tapping the phone's back is not available to apps, so it is not used. Live notes: realtime event `notes.changed` from `NoteService` (create, edit, delete, add/remove line) to the writer and their connections; the notes list refreshes and an open note takes new lines (and, on someone else's note, their edits) without replacing the user's own unsaved typing. Chat during a call: a "Chat" button on the call screen (voice: top right; video: next to minimise) minimises the call to the floating picture and opens that person's chat. | Backend typecheck, lint and tests pass locally (160; the sharing test checks the live signal reaches both people); Android built in CI; **not yet seen on the phones; backend redeploy needed for live notes** | — |

## Rollback and Snapchat-style look (owner 2026-12-03/04)

- **Rollback** (owner 2026-12-03: "2 dec and 3 dec ka saara kaam ht do"): `main` returned to `e3d5eac`
  (2026-11-27) in PR #28; the four Dec-2 migrations stay in history and `20261203110000_rollback_dec2_dec3`
  drops `call_recordings`, `sim_call_recordings` and `messages_reply_to_id_idx`. Three dependency advisories the
  old lockfile brought back were patched (lockfile only). The APK workflow's versionCode offset went back to
  1000 (PR #29) so builds install over v1008. **v1011** built and offered to the phones (run 47268306528,
  HTTP 200). Backend redeploy in Coolify: owner.
- **Snapchat-style look** (owner 2026-12-04, from Snapchat screenshots: "essi UI chahiye", both screens; replaces
  the Google Messages-like look of 2026-11-22). Look only; features unchanged (connected people only, no stories,
  no posting to the map, no user search, D-21/D-27):
  - Snap "Send to…" is a full screen (`ui/snap/SendToSheet.kt`): search over the user's own people, Best
    Friends (snap streak, two per row, Select All), Recents, round blue ticks and a blue send bar.
  - Chat list (`ui/home/HomeScreen.kt`): own avatar + round search left, "Chat" centred, yellow connect
    button right (was the floating Connect button); All/Unread chips; rows with a large avatar, a red ("New
    Snap") / blue ("New Chat") / empty square, and " · 5h" style times; thin dividers.
  - Bottom bar (`ui/home/BottomMenu.kt`): icons only, Map · Chat · Camera, red count on Chat.
  - App icon (owner 2026-12-04, after a reference image): blue tile, ruled note sheets with a paperclip and a
    smiling face, in a see-through blue folder (adaptive vector).
  - Status: **written; not compiled here (no Android SDK) — CI builds it; not yet tried on a phone.**
  - Merged (PR #30) and published as **v1012**. Then (owner 2026-12-04: "green palate ... vhi rakho, icon ka only blue
    color green se replace hoga") the Snapchat blue and yellow became the app's greens (Pine for chats, ticks and the
    send bar; Sage for the connect button) and the icon's blue tile and folder became green; the red "New Snap"
    square stays.
  - Bottom bar (owner 2026-12-04, after a reference screenshot): a floating dark-green pill (VaultGreen.Deep) with
    icon + label tabs; the open tab is a raised light-green (Sage) circle with its icon, in place of the reference's
    orange circle.
  - Same day (owner: "bar still ho, bs inner circle switch hua ho", with a smooth switch): the bar is drawn once over
    the Chat and Map screens by the NavHost and no longer slides with them; one circle springs to the opened tab, and
    Chat ↔ Map glide a little and fade under it. The snap "Send to" bar now sits above the phone's navigation buttons.
  - Same day (owner): the camera is a tab like the Map, a rounded frame above the still bar (no longer full screen);
    Map · Chat · Camera glide in from the side they sit on, and opening Map or Camera always sits straight above Chat.
    The "Send to" screen's dialog window is now edge to edge (v1014's padding alone did not lift the send bar on a
    phone that drew the window under its buttons but reported no bars).
    Hold and zoom while recording a snap video: sliding the finger up from the shutter zooms in, down zooms back.
    The call header's "720p · 30 fps" now ends with an estimated video delay ("· 85 ms": half the round trip to the
    server plus the receive buffer wait; the other phone's leg is not in WebRTC's statistics).
    Then (owner) the received video's real bitrate as well ("· 2.1 Mbps", from its bytes between two 2 s samples),
    to see whether calls reach their ceiling (720p: 2.5 Mbps at 30 fps, 3.5 Mbps at 60 fps).
  - Same day (owner): the dark shade over the call video only at its edges and only while the controls show; a light
    vibration when a call connects, ends, and when the microphone or camera is switched (phone's touch-feedback setting).

## Video call: camera going off and on (owner 2026-12-04, screen video of a call)

- **Cause:** in Auto, each time LiveKit rated the sender's connection poor (≈4 s) or good again (≈12 s) the
  camera track was unpublished and a new 360p (or full-size) track published. The other phone saw the avatar,
  then a black picture for several seconds, and the stats line jumped 720p → 360p; the ratings flip often, so it
  repeated through the call.
- **Fix (`platform/call/LiveKitMediaSession.kt`):** the network fallback now keeps the same published track and
  only changes the camera's capture size (`changeCaptureFormat`), with longer waits (6 s poor, 20 s good). On the
  receiving phone, when the other camera track is replaced (flip, picked size, light) the last picture stays up to
  1.5 s for the new track instead of flashing the avatar.
- Status: **CI build/tests only; needs a two-phone call to confirm.**
- **Dark/dull video** (owner 2026-12-04: "video ki quality dull aarhi hai dark video"): the call camera metered
  the whole picture, so bright ceiling lights or a window behind left the face dark. Calls now start on LiveKit's
  CameraX camera (Camera2 as before if CameraX cannot open), exposure and white balance are measured on the middle
  of the picture, and exposure is raised about 2/3 of a stop (night mode: fully). Status: **CI only; needs a call.**

## Video call: background blur and audio-only fallback (owner 2026-12-04)

- **Background blur** (`platform/call/BackgroundBlur.kt`, run from `ZoomVideoProcessor`): a "Blur background" item
  in the call's switch menu, off by default, for the video this phone sends. Google ML Kit selfie segmentation
  (`com.google.mlkit:segmentation-selfie:16.0.0-beta6`, version taken from Google's ML Kit sample repository on
  2026-12-04; the model is bundled in the APK) finds the person on a ¼-size copy of the frame; the rest is replaced
  by a box-blurred copy. The mask comes from the previous frame, so fast movement can show a thin halo. It adds CPU
  work and heat on every frame. **Requires verification:** what ML Kit sends to Google (Google's ML Kit pages could
  not be reached from the build environment) — this is the app's first ML Kit library.
- **Audio-only fallback** (`LiveKitMediaSession`): when LiveKit rates this phone's connection POOR or LOST for 15 s
  in a video call, its camera is turned off and the other person's video is no longer received (the
  call screen hides it, and with adaptive stream a hidden view stops the server sending it;
  `RemoteTrackPublication.setEnabled` is ignored on adaptive-stream tracks, LiveKit Android v2.29.1 source); the voice
  goes on. Since the next change the trigger is the call's own statistics (below), LiveKit's rating only without them. A notice "Weak network: video paused" with
  "Turn video on" is shown. GOOD/EXCELLENT for 20 s brings the video back on its own; tapping the button (or turning
  the camera on) brings it back at once and stops the automatic pause for the rest of that call. Either phone's
  paused or turned-off camera now shows the avatar instead of a frozen frame.
- Status: **CI build/tests only; needs a two-phone call (blur on a mid-range phone; a weak network) to confirm.**
- Same day (owner): an empty chat shows the person's chosen built-in avatar (D-32) big in the middle, with their
  name, instead of only their initial; it goes once the first message is there. Status: **CI only.**

## Video call: smooth on a weak network (owner 2026-12-04, plan steps A1, B2, B3, B5)

- **Measure (A1):** tapping the resolution in the call header opens network details from the last 2 s: in/out as
  good/fair/poor, packets lost each way (out: the server's receiver report, `remote-inbound-rtp.fractionLost`), round
  trip and jitter, how often and how long the received video stopped (`freezeCount`, `totalFreezesDuration`), and the
  route (UDP or TCP, direct or relay), plus what the call is doing about it. The signal dot now follows the last 2 s,
  not the whole call's loss.
- **Faster reaction (B3):** `domain/call/LinkPolicy.kt` reads each 2 s interval (`readLink`) and decides
  (`LinkPolicy`, unit-tested): two weak samples (≈4 s) lower things, a run of 10 good samples (20 s) raises them one
  step. It now drives the 360p send fallback and the audio-only fallback (≈14 s very weak); LiveKit's connection
  rating is used only while no statistics come in. Thresholds are first guesses to tune from real calls.
- **Hold one layer (B2):** on a weak download the other person's video is held at 360p, then 180p, by reporting at
  most that height for the video view to the server (adaptive stream; livekit-server v1.13.7 picks the layer by height,
  `MediaTrackReceiver.GetQualityForDimension`). It comes back one step after 20 s good, so the picture does not jump
  between sizes. **Requires verification** on a real call that the server follows the reported size this way.
- **Less load (B5):** blur and night mode pause for at least a minute when WebRTC reports the encoder CPU-limited for
  ≈6 s, or while the phone is severely hot; phones with little memory (Android Go or under 3 GB) send at most 540p.
- Status: **CI build/tests only; needs a two-phone call on a weak network to confirm.**

## Arrow Duel and Jet Duel (owner 2026-12-04 to 2026-12-06, D-33)

- **Backend:** `backend/src/games/service.ts` (in memory only: no table, nothing in backups) and
  `backend/src/routes/games.ts` (docs/14 §13); WebSocket `game.changed`, `game.shot`, `game.hit`; push `t: "game"`.
  10 lives and 100 arrows each (owner 2026-12-04; was one life and 15), special arrows with their own waits; when all
  arrows have landed, more lives win, then more health (equal is a draw).
  `backend/test/games.test.ts`: 8 tests pass locally (with typecheck and lint).
- **App, rules:** `domain/game/ArrowPhysics.kt` (field from the seed, fixed-step flight with no trigonometry so both
  phones fly a shot the same way from its two numbers) and `domain/game/Duel.kt` (`DuelController`: invite, countdown,
  shoot, replay the other person's shots, report hits and misses, reload, special arrows, lives, 100 arrows, Play again).
  `ArrowDuelTest`: 9 tests pass locally (compiled with kotlinc 2.1 and JUnit, outside Gradle).
- **App, screen:** `ui/game/` — landscape, full screen, kept on; drawn on a Canvas: evening valley, rocks, stick-figure
  archers that aim, flinch when struck and fall as a ragdoll, arrows with trails (fire, ice, lightning, spinning axe,
  bomb burst), damage numbers, reload ring, health and arrows left, wind, arrow picker with waits, countdown, invite,
  waiting and result cards. "Play Arrow Duel" in the chat ⋮ menu; `GameInviteWatcher` asks "X challenges you" on the
  chat screens only (never over the notes); face-down hides it like the chats (and leaves the game).
- Status: **CI build/tests only; needs two phones to play a real game.** Not cheat-proof against a modified app (the
  shooter's phone reports its hits).
- **Fix (owner screenshot, v1018):** both phones showed 0 arrows and "the last ones are landing" for good. Shots reach
  the server with uneven delays, so it refused some (900 ms gap, special waits) that the app had already counted; the
  server then still had arrows for that player and never ended the game. Now the server allows for the delay (600 ms
  gap; waits and freeze less 1.5 s), and the app takes back a refused shot and shows the server's count when no shot
  is on its way. Tests: `games.test.ts` (waits with slack), `ArrowDuelTest` (refused shot taken back, 10 tests).
- **Cartoon look (owner 2026-12-04, "Disney style"):** `ui/game/DuelDrawing.kt` redrawn as an original storybook
  cartoon (no characters, logos or places from any film): golden-hour sky with stars, sun rays and drifting clouds,
  snow-capped peaks, rolling hills with round trees, grass with flowers, mossy boulders, fireflies; the archers are
  outlined cartoon characters (feathered cap, tunic in the player's colour, belt, boots, quiver, big eyes that blink,
  frown while aiming, squeeze shut when struck, crossed out when fallen), the arrow nocked while aiming, outlined arrows,
  a puffy bomb fireball, star bursts on hits, a clear ice block when frozen; gold-trimmed result card and health bars.
  Only the drawing changed: rules, hit areas and the server are untouched. Checked by rendering the real drawing code
  to PNG on a plain JVM (a small stand-in for Compose's drawing calls, not committed); CI builds it for Android.
- **10 lives, 100 arrows (owner 2026-12-04):** each life is a full 100 health; at 0 the archer loses a life, falls, a
  heart pops up and breaks ("−1 life") and it stands up again 1.6 s later with full health; the last life ends the game.
  Lives show as a heart and a number on each health card; the result after all arrows names lives left (health when
  equal). Server: `livesPerPlayer`, `lives` in `game.hit` and `yourLives`/`peerLives` in the game (docs/14 §13); an app
  talking to a server from before lives counts one life. Tests: `games.test.ts` (a life refills health, the last life
  ends it after 3 × 10 head shots, more lives win at the end), treats test plays its duel on a fast clock; whole backend
  suite 170 tests pass locally with typecheck and lint; `ArrowDuelTest` (lives from `game.hit`) 10 tests pass locally.
  **Needs a backend redeploy** (no migration).
- **Dusk look (owner 2026-12-04, after a reference picture):** `DuelDrawing.kt` scenery and archers redrawn again:
  a dusk sky with stars, a big setting sun with a glow behind two lines of dark hills with sunlit ridges, haze, stacked
  weathered stone pillars with moss (instead of boulders), several layers of thick grass with leafy clumps and twinkles;
  the archers are smooth rounded figures in teal (you) and pink (the other person), shaded as if lit from above-left
  (big shaded head with a warm rim light, glossy eyes, open smile, rounded limbs, suit, belt, quiver, recurve bow).
  Rules, hit areas and sizes are unchanged, so the archers stay as small on screen as before. Checked by rendering
  the real drawing code to PNG on a plain JVM; CI builds it for Android.
- **Empty draw (owner 2026-12-04):** a won duel now draws party, date, gift or nothing, 25 % each
  (`TREAT_DRAWS`, `GameService.drawTreat`); "empty" adds no item and the result card says so. Test: `games.test.ts`
  (4000 draws cover all four about evenly; empty awards nothing, a gift does); 171 backend tests pass locally.

- **Jet Duel: guns, jetpacks and a big map (owner 2026-12-05, "Mini Militia - War.io ki trh gun and udne and ground
  ka feature"; owner's picks: change Arrow Duel itself, pistol + rifle, a big map with a following camera, two
  sticks).** The gameplay style of a jetpack shooter with our own name, art, map and rules (no names, characters, maps
  or art from those games). Archery is gone (special arrows, 100 arrows, wind, `/shots` and `/hits`); invites, 10
  lives, the result card and the Party/Date/Gift draw stay.
  - **Backend:** `games/service.ts` rewritten: `WEAPONS` (pistol gap 300 ms, damage 30/18/12; rifle 110 ms, 14/9/6),
    `move`/`fire`/`hit`, a 2.5 s down time after a lost life (hits then do not count, the player cannot shoot), a
    6-minute round (`endsAt`; ends `time`: more lives, then more health, win), idle after 2 minutes without movement.
    `routes/realtime.ts` now reads the app's `game.move`, `game.fire` and `game.hit` frames (docs/14 §10; frame cap 60/s,
    was 20) and drops any that do not fit; `game.hit` goes to both people with `target`. Still nothing stored.
    Tests: `games.test.ts` rewritten (relay, gun gaps, damage, lives, down time, time limit, draw), a new WebSocket
    test plays move, fire and hit end to end; 171 backend tests pass locally with typecheck and lint.
  - **App, rules:** `domain/game/Arena.kt` (a 72 × 32 m map from the seed, mirrored: ground, five tiers of stone ledges,
    crates and walls; walking, jetpack with fuel that burns in 2.8 s and refills on the ground in 1.8 s, solid blocks,
    straight fast bullets with head/body/legs hit areas) and `domain/game/Duel.kt` (`DuelController.frame`: moves this
    soldier by the sticks, fires while the right stick is pushed far, magazines and reloads (pistol 12, rifle 30),
    sends its place about 15 times a second, flies both players' bullets, claims hits, eases the other soldier to their
    last report, down and back at the start after a lost life). `RealtimeClient` now also sends (`GameLink`).
    `JetDuelTest`: 8 tests pass locally (kotlinc 2.1 + JUnit, outside Gradle).
  - **App, screen:** `ui/game/ArenaDrawing.kt` (dusk sky, sun and hills with parallax, grassy ground, mossy ledges with
    vines, crates, brick walls; round jetpack troopers in teal and pink with a visor, twin tanks and flames, a pistol or
    a rifle along the aim, muzzle flashes, tracers, sparks, damage numbers and "Headshot!", the other player's name and
    an edge pointer when they are off screen) and `GameScreen.kt` (a camera that follows this player, the left half of
    the screen is the move stick, the right half the aim/fire stick, health/lives/fuel cards, the time left, gun switch
    and reload buttons, "Back in a moment…" while down). Checked by rendering the real drawing code to PNG on a plain
    JVM; CI builds it for Android. Shown as "Jet Duel".
  - Status: **CI build/tests; needs two phones to judge feel and lag over real networks; needs a backend redeploy**
    (no migration). Not cheat-proof against a modified app (each phone reports its own place and hits).

- **Two games: Arrow Duel back next to Jet Duel (owner 2026-12-06, "vo arrow wala game bhi vapis lga do and gun wala
  bhi dono alag game rahenge. Ab Total 2 game rakhenge").** Arrow Duel as it was on 2026-12-04 (v1022: 10 lives,
  100 arrows, special arrows, dusk look, empty draw) and Jet Duel (v1023) are separate games; one game at a time per pair.
  - **Backend:** `games/service.ts` holds both (`kind: "arrow" | "jet"`, `GAME` shared and jet, `ARROW_GAME` and
    `ARROWS` for archery); `POST /connections/{id}/game` takes `{ kind }` (none: `jet`, what the v1023 app sends);
    `/games/{id}/shots` and `/hits` are back for Arrow Duel (`409` for a Jet Duel; Jet Duel frames for an Arrow Duel are
    dropped); `game.shot` is back; `game.hit` carries `kind` and `target` for both (docs/14 §10, §13). Both draw for the
    buckets. Tests: `test/arrowgames.test.ts` (the archery tests, a won Arrow Duel draws, the two games kept apart), the
    WebSocket integration test also plays an Arrow Duel shot and hit; 182 backend tests pass locally with typecheck and
    lint. Still nothing stored.
  - **App:** shared types in `domain/game/Game.kt` (`GameKind`, `GameInfo` with `kind` and arrows,
    `GameRepository.invite(connectionId, kind)`); archery restored under `domain/game/arrow/` (`ArrowPhysics.kt`,
    `ArrowDuel.kt` with `ArrowGameRepository` adding shot and hit) and `ui/game/arrow/` (`ArrowGameScreen.kt`,
    `DuelDrawing.kt`, `Archer.kt`); each controller leaves the other game alone (fails to open while the other kind is
    running, ignores it when polling); `GameApi` sends the kind and Arrow Duel's shots and hits; the chat ⋮ menu has
    "Play Arrow Duel" and "Play Jet Duel"; the invite dialog names the game; `GameRoute.kind` picks the screen.
    `ArrowDuelTest` (11) and `JetDuelTest` (9): 20 tests pass locally (kotlinc 2.1 + JUnit, outside Gradle).
  - Status: **CI build/tests; needs a backend redeploy** (no migration) **and two phones to play each game.**

- **Arrow Duel: walk and jetpack to dodge (owner 2026-12-06, "jetpack and joystick dedo aage piche krne ke liye
  thora saa hila kr player ko arrow se bacha le").**
  - **Backend:** `games/service.ts`: `move` (the `game.move` frame) now also for Arrow Duel, inside a 40 × 16 m field;
    `arrowShot` takes `x`, `y` (where the arrow left the bow) and passes them on in `game.shot`; `arrowHit` takes
    `by: "peer"` (the archer the arrow flew at tells how it ended; the shooter's own claim, from an app of before, still
    works, each arrow counts once) and sends `game.hit` to both. Tests: `arrowgames.test.ts` (places relayed and kept
    on the field, shot start, the target telling hit and miss, first teller wins); 184 backend tests pass locally with
    typecheck and lint. Still nothing stored.
  - **App, rules:** `domain/game/arrow/ArrowPhysics.kt`: `ArcherMove` (walk 3.2 m/s within 3 m of the start, jetpack
    with 1.6 s of fuel that refills on the ground in 1.4 s, at most 4.5 m above the start, pillars are walls and
    floors; fixed 1/120 s steps); an arrow's path now meets only rock and ground (`Arrow.fly` from any start) and
    `Arrow.strike` checks it, bit by bit as it flies, against where an archer is at that moment. `ArrowDuel.kt`:
    `steer` and `tick` move this archer, send its place about 15 times a second, ease the other archer to its
    reports, shoot from where the archer is, and tell the server how each of the other person's arrows ended for this
    archer (struck, burst close by, or missed); down for 1.6 s after a lost life. `ArrowDuelTest`: 14 tests (walls,
    jetpack, fuel, same result at any frame rate, place sent, shot start, a dodge tells a miss); with `JetDuelTest`
    23 tests pass locally (kotlinc 2.1 + JUnit, outside Gradle).
  - **App, screen:** a stick in the bottom-left corner (push sideways to walk, up to fly; the fuel shown as a ring
    around it), a second finger anywhere else draws the bow as before; archers walk with a stride, tuck their legs in
    the air, and wear a small jetpack with a flame while it fires (`DuelDrawing.kt`, `Archer.kt`). Checked by rendering
    the real drawing code to PNG on a plain JVM; CI builds it for Android.
  - Status: **CI build/tests; needs a backend redeploy** (no migration) **and two phones to judge the feel over real
    networks.** Not cheat-proof (each phone reports its own place and whether it was struck).

- **Arrow Duel in 3D, dark night look (owner 2026-12-10, "graphic Realistic 3D Graphic pr upgrade kro with 60 se 90
  frame tak"; picked "Asli 3D engine"; then a mood picture: "dark jaise image hai same vese").**
  - **What:** a real 3D view drawn with OpenGL ES 3.0 (`ui/game/arrow3d/`): a starry night sky, low misty mountains,
    square towers of stone blocks over the rules' rocks with battlements on the back edge, burning torches with
    flickering warm light, embers and smoke, moonlight with soft shadows (a 2048² shadow map), hooded archers built from
    smooth 3D shapes (light cloak for you, dark for the other person, teal/pink sash and shoulder pads), 3D arrows,
    axe and bomb with trails, sparks, a blast and an ice block. Original art made in code (no image or model files);
    the picture only set the mood. Stylised 3D figures, not photo-real people (that needs artist-made models).
  - **The owner's asset designs (owner 2026-12-10, four pictures and an "Arrow Duel 3D Asset Studio" HTML file: "now use
    these"):** the models were rebuilt in our own code after that file's shapes, sizes and colours (no file is loaded
    at run time; the archers stay posable): castle watchtowers with jutting corner stones, a ledge, arrow slits under
    lintels, corbels under an overhanging parapet and merlons on the back edge; standing iron torches (scrolled feet,
    twisted pole, rings, caged basket of glowing coals) and a wall torch on a bracket (on the middle tower when it is
    tall enough); the steel arrow (leather bindings, steel socket, flat broadhead, dark nock, grey feathers); the
    recurve bow (gold trim for you, dark wood and dark iron for the other person); a leather quiver on each archer's
    back; you in a white hood and tunic with a steel breastplate, pauldrons, knee guards and greaves, the other person
    in dark cloth, dark leather and dark iron. The teal/pink sash is gone (white and dark tell the two apart). The
    jetpack stays. Front merlons and the kneeling pose were left out: they would hide the archer or fight the game's
    own walking pose.
  - **Same game:** the camera is placed (shifted lens, no tilt) so the game's plane shows exactly where the 2D view
    did, so touches, the aim line, reload ring, damage numbers, "−1 life" and the stick (still drawn by Compose on top)
    line up; rules, network and backend unchanged.
  - **Frame rate:** draws continuously; asks the screen for its fastest mode up to 90 Hz (`preferredDisplayModeId`,
    and `Surface.setFrameRate(90)` on Android 11+); draws about 1.7 million pixels and scales up, with 4× anti-aliasing
    where offered. 60 Hz screens stay at 60. **Not measured on a real phone yet.**
  - **Fallback:** phones without OpenGL ES 3.0, or where a GPU program fails to build, use the 2D drawing (also
    shown for the moment the 3D scene takes to build).
  - **Checked:** `Arrow3dTest` (camera matches the 2D view at four screen sizes, both sides; tower tops exactly at
    the rocks' tops and nothing standing where the archer walks; a frame with every arrow kind builds; shapes face
    outwards) passes locally with kotlinc + JUnit, with the 23 domain tests. The same meshes and GPU programs were
    rendered in headless Chromium (WebGL2) to check the look; that caught a precision mismatch that would have failed
    on phones. CI builds it for Android.
  - Status: **CI build/tests; needs phones to judge smoothness and heat.** No backend change, no redeploy needed.
  - **Zoom, bigger arrows and figures (owner 2026-12-10, after playing it: "arrow clear dikha camera screen zoom in zoom
    out kr ske and arrow ke effects clear dikhe and character thore size mein bde ho and arrow bhi 30% bde ho"):**
    two fingers away from the stick pinch the picture in (up to 3×) and out, and move it; a bow being drawn is let down,
    not shot; a "1×" button on the right brings back the whole field. The zoom (`ui/game/arrow3d/Zoom.kt`) stretches the
    finished picture, so the 3D camera, the 2D drawing, the overlays and the aim line move together (`Arrow3dTest`
    checks the 3D camera against the 2D mapping when zoomed, both sides). Arrows (and the axe and bomb) are drawn 30 %
    bigger in 3D and in the 2D fallback, grown back from the tip, which is where the rules have it; a lighter shaft, a
    glint on the head and a longer white trail make them easier to see at night; the special arrows' trails, the
    lightning, the hit flashes and sparks are bigger and brighter. The archers are drawn about 20 % fuller across (head
    a little bigger); their height is unchanged because the rules' hit areas (head, body, legs) did not change, so a
    hit still lands where it looks like it does. Not checked on a phone yet.

## Party, Date and Gift buckets (owner 2026-12-04, D-34)

- **Backend:** migration `20261204130000_duel_treats` (docs/13), `src/treats/service.ts`, `src/routes/treats.ts`
  (docs/14 §14); a duel won by play picks party/date/gift at random (`GameService.onTreat`); counts on `GET /connections`;
  `treat.changed` signal. `test/treats.integration.test.ts` (2 tests) against PostgreSQL 16 locally; whole suite
  170 tests pass locally with typecheck and lint.
- **App:** `domain/treat`, `data/treat/TreatApi.kt`, `ui/treat/` — done/total pills with Party (celebration), Date
  (heart) and Gift icons on the chat list and under the chat header; the buckets screen (three bucket cards with
  progress, items sorted by what needs the user, camera-only photo with retake, approve/reject, full-screen photo);
  the duel result card names what is owed and opens the buckets.
- Status: **CI build/tests; needs a backend redeploy (with the migration) and two phones to try.**

## Leaving the chat deletes nothing (owner 2026-12-13, D-35)

- **Backend:** `ChatService` no longer deletes on exit (Back, `leave`, lapsed lease, `enter` after a lapse). Time-based
  deletion is unchanged: the 24 h backstop (D-02, admin setting `chat.unread_backstop_hours`) and the D-30 timer.
  Chat tests rewritten (leaving keeps messages; the clear and reaction-delete tests use the timer); smoke flow
  `scripts/smoke-flows.mjs` expects the message kept after leave. Whole suite 184 tests pass locally against
  PostgreSQL 16, with typecheck and lint.
- **App:** only text: the chat rule and the disappearing-messages screen say leaving deletes nothing and messages
  go after the timer or at most 24 h.
- Status: **needs a backend redeploy; the app text changes in the next APK.**

## Chats lock: fingerprint, face or passcode (owner 2026-12-21, D-36)

- **What:** the chats (and the Map, camera, snaps, inbox, QR pairing and buckets reached from them) open only after the
  fingerprint or face (`androidx.biometric` 1.1.0, `BIOMETRIC_WEAK`) or the user's own 4–6 digit passcode, chosen the
  first time on each phone. Asked every time from the notes and after the app leaves the screen; a quick return from
  the app's own photo picker or settings pages (3 min) does not ask. Calls and games in progress are not interrupted.
  Phones without a screen lock: chats stay shut with a "Set a screen lock first" screen and a button to the settings.
- **How:** `domain/lock/PasscodeLock.kt` (salted keyed hash, wrong tries, waits of 30 s doubling to 15 min after 5
  wrong), `domain/lock/ChatLockSession.kt` (open/shut in memory), `platform/lock/` (HMAC-SHA256 under a non-exportable
  Android Keystore key, SharedPreferences), `ui/lock/ChatLockScreen.kt` (choose, confirm, unlock, number pad, forgot →
  sign out), `VaultChatNavHost` (the chat screens build nothing while shut, so nothing is marked seen under the lock;
  lock on the notes, on `ON_STOP`, on sign-out). `MainActivity` is now a `FragmentActivity` (BiometricPrompt needs it).
  No server change; the passcode never leaves the phone.
- **Checked:** `ChatLockTest` (5 tests: valid lengths, right/wrong passcode and other users, waits and their growth,
  a busy key store not counted, fingerprint forgives, lock on leaving and the 3-minute return window) passes locally on
  a plain JVM. CI builds the app. **Not yet tried on the phones** (fingerprint, face and the settings return).
- Status: **app only, in the next APK; no backend redeploy.**
- Also in this change: CI's `npm audit --audit-level=high` began failing on 2026-12-21 on new advisories in
  transitive backend packages (minimatch GHSA-3924-r96c-gp9w, semver GHSA-rfgr-cjwv-66j6, vite GHSA-p4f5-76q4-ffq7;
  vite and minimatch are build/test tools). `npm audit fix` updated only `backend/package-lock.json` (minimatch 11.0.20,
  semver 7.8.6, vite 8.4.5); 0 vulnerabilities, typecheck, lint and 184 backend tests pass locally against PostgreSQL 16.
  Takes effect at the next backend deploy; not urgent for the server (semver is the only one it runs).

## Water and medicine reminders with a 3D body (owner 2026-12-22, D-37)

- **Backend:** migration `20261222060000_wellness` (docs/13), `src/wellness/service.ts`, `src/routes/wellness.ts` (docs/14 §15),
  `wellness.changed` signal, 30-day clean-up in `RetentionService`. `test/wellness.integration.test.ts` (5 tests); whole suite
  189 tests pass locally against PostgreSQL 16, with typecheck and lint.
- **App, reminders:** `domain/wellness` (when each reminder rings), `data/wellness` (the phone's copy first; changes wait on
  the phone until the server has them, in order), `platform/reminder` (`AlarmManager`: `setAlarmClock` for medicine; the
  alarm channel with `FLAG_INSISTENT` and a full-screen intent to `MedicineAlarmActivity`, also over the lock screen; set
  again after a restart, an update or a clock change). New permissions: `USE_EXACT_ALARM` (Android 13+),
  `SCHEDULE_EXACT_ALARM` (up to 12L), `RECEIVE_BOOT_COMPLETED`, `VIBRATE`.
- **App, screens:** `ui/wellness`: the two cards over the notes, the Water and Medicine screens, the alarm screen.
- **3D body:** `ui/wellness/body3d`, made in code like the Arrow Duel scene (no model files): a figure melted together from
  rounded limbs and meshed on the phone, organs and vessels inside, clear skin; own OpenGL ES 3.0 programs. Water: a glass
  tips at the lips, runs to the stomach and the body fills to the day's share. Medicine: a capsule dissolves in the stomach, a
  wave of light runs through the body and red places turn green. Phones without OpenGL ES 3.0 see a plain coloured background.
- **Checked:** `WellnessTest` (4), `WellnessRepositoryTest` (3) and `BodySceneTest` (4) pass locally on a plain JVM; the same
  meshes and GPU programs were rendered in headless Chromium (WebGL2) to judge the look.
- **Built here on 2026-12-22** (Android SDK 35): `assembleDebug`, `lintDebug` and all 179 unit tests pass, with a stand-in for the
  one library that could not be downloaded here (LiveKit's `audioswitch`, from jitpack.io). CI builds with the real one.
- **Not seen yet:** the screens around the 3D body (cards, sheets, alarm screen).
- **Not checked on a phone:** alarm sound and full screen (some makers' battery savers delay alarms), smoothness, heat.
- Also in this change: `mysql2` (pulled in by the Prisma command-line tool; this project uses PostgreSQL only) is overridden to
  3.27.0 for GHSA-f763-mv98-7rv9, which failed CI's `npm audit`; Prisma 7.10.1 pins 3.24.4. 0 vulnerabilities afterwards.
- Status: **needs a backend redeploy (runs the migration) and a new APK.** An app newer than the server loses nothing: its
  changes wait on the phone.

### Spoken reminders (owner 2026-12-23, D-37 changed)

- **App only:** `platform/reminder/SpokenReminderService` (a `mediaPlayback` foreground service using the phone's text-to-speech on the
  alarm stream, volume raised to full and put back), `WaterAlarmActivity` / `ui/wellness/WaterAlarmScreen`, `domain/wellness/SpokenName`.
  Falls back to the alarm tone without a voice, and to the earlier notifications during a call or when Android refuses the service.
- **Not checked on a phone:** the voice, the volume and the full screen, also locked and with the app closed.
- Status: **needs a new APK.**

## Clock alarms with a sunrise valley (owner 2026-12-22, D-38)

- **Backend:** migration `20261222120000_clock_alarms`, `/wellness/alarms/{id}`, `alarms` in `GET /wellness` (docs/14 §15). One more
  test in `test/wellness.integration.test.ts`; whole suite 190 tests pass locally against PostgreSQL 16, with typecheck and lint.
- **App:** `domain/wellness/Clock.kt` (when alarms ring, counting shakes, sums), `platform/clock` (`setAlarmClock`; a
  `mediaPlayback` foreground service plays the sound on the alarm volume, rising, then vibrates; a full-screen activity over
  the lock screen), `ui/wellness/ClockScreen.kt` (the module) and `ClockAlarmScreen.kt` (ringing). Changes wait on the phone
  for a server that knows alarms. "Try it now" in an alarm's settings rings it at once.
- **3D valley:** `ui/wellness/nature3d`, made in code (no model or picture files), OpenGL ES 3.0: lake with a mirror picture,
  mountains, about 460 pines, meadow and flowers in the wind, birds, mist, fireflies, sun rays; one number takes it from
  night to day. `ui/wellness/GlSurface.kt` now holds the OpenGL code shared with the 3D body.
- **Sound:** `res/raw/morning.ogg` (48 s, loops), synthesised by `scripts/make-morning-sound.py`; no recordings.
- **Checked:** `ClockTest` (4), `ValleySceneTest` (3), one more in `WellnessRepositoryTest`; the scene was rendered in headless Chromium.
  Built locally (Android SDK 35, with the stand-in for `audioswitch` as in D-37): `assembleDebug`, `lintDebug`, all 187 unit tests pass.
- **Not checked on a phone:** how it sounds, shaking, full screen on a locked phone, smoothness, the screens' look.
- Status: **needs a backend redeploy (runs the migration) and a new APK.**

## Monthly finance with a score and AI tips (owner 2026-12-23, D-39)

- **Backend:** migration `20261223060000_finance`; `src/finance` (entries, goal, fixed score, tips), `src/ai` (Claude through the
  official SDK, OpenAI and Gemini by HTTPS; keys encrypted in the database), routes in docs/14 §16, Admin Console page `/admin/ai`.
- **App:** `domain/finance` (paise, ₹ the Indian way, categories), `data/finance`, `ui/finance` (month, income and expense sides, score,
  goal, AI tips, where it went, six months; other people's months to look at). The cards on the notes screen are now two by two.
  Needs a connection: the server keeps the months, nothing waits on the phone.
- **Checked:** `test/finance.integration.test.ts` (5), `test/ai.test.ts` (6), one more in `test/admin.integration.test.ts`; whole suite 202
  tests pass locally against PostgreSQL 16, with typecheck and lint. App: `FinanceTest` (4), `FinanceViewModelTest` (4); all 195 unit
  tests, `assembleDebug` and `lintDebug` pass locally. Chart colours checked for colour-blind eyes.
- **Balance from last month (owner 2026-12-23, after v1032):** `opening` in `GET /finance/{month}`, a balance card in the app, and the sides
  renamed to Income and Expenses. No migration. Covered in the same integration tests and one more in `FinanceViewModelTest`.
- **3D money tree (owner 2026-12-23):** `ui/finance/tree3d` (shapes and shaders made in code, no model or picture files) and `TreeView`,
  behind the whole Finance screen; the lists lie on a sheet that is pulled up over it, and drawing stops while the tree is covered. Size,
  leaves and coins follow the share of income saved (full at the goal, or at 30 % without one); a heap shows money put aside. Phones
  without OpenGL ES 3.0 get a plain picture. All 203 unit tests pass (build and lint OK); `TreeSceneTest` (7) checks the shapes, the states and that the tree stays between title and
  sheet. Looked at in headless Chromium with the same shapes and shaders. **Requires verification:** speed and look on a real phone.
- **Not checked:** a real answer from any AI company (tests use stand-ins; the default OpenAI and Gemini model names come from their
  SDK packages, use "Test" in the Admin Console), the screens on a phone.
- Status: **needs a backend redeploy (runs the migration), a new APK, and an AI key saved in the Admin Console for the tips.**

## Water and medicine reminders for a connected person (owner 2026-12-23, D-40)

- **Backend:** migration `20261223120000_reminders_for_others` (`medicines.set_by_id`, `given_water_plans`), routes in docs/14 §15, the
  content-free push `wellness`.
- **App:** "For" in the medicine and water sheets, "Set by" on what others set, "set by you" in the other person's list; the phone rings
  them like its own, also offline once read. Setting for someone else needs a connection and says so when it fails. The choice is hidden
  while the server is older. An older app rings such a medicine without saying who set it, and ignores such water reminders.
- **Checked:** two more in `test/wellness.integration.test.ts` (who sees, changes and removes what; the push has no content); whole
  suite 204 tests, typecheck and lint pass locally against PostgreSQL 16. App: one more in `WellnessTest`, two in
  `WellnessRepositoryTest`; all 206 unit tests, `assembleDebug` and `lintDebug` pass locally.
- **Not checked:** two real phones, in particular that the push reaches a phone whose app is closed (needs Firebase; without it the
  reminder arrives when that person opens the app).
- Status: **needs a backend redeploy (runs the migration), then a new APK on both phones.**

## Deleting a user from the Admin Console (owner 2026-12-23, D-41)

- **Backend only:** migration `20261223180000_delete_user` (function `delete_app_user`, the connections trigger lets it through),
  `src/users/deletion.ts` (also waiting snap files, a running call's room, games in memory, the open sockets; tells the other
  phones), Users page → Delete… with the username typed to confirm. No new APK.
- **Checked:** `test/delete-user.integration.test.ts` (3): fills every table, then looks for the user's id in every uuid column of the
  database; the others keep their own things; wrong name, missing token or no sign-in deletes nothing; connections are still permanent
  otherwise. Whole suite 207 tests, typecheck and lint pass locally against PostgreSQL 16;
  `deploy/postgres/verify-roles.sh` also deletes a paired user as `vc_app`, the role of the live server.
- **Not checked:** on the live server, and how the deleted user's phone looks at that moment (the app signs out as for an ended session).
- Status: **needs a backend redeploy (runs the migration and the grants).**

## Loans, EMIs and a plan to be debt free (owner 2026-12-23, D-42)

- **Backend:** migration `20261223200000_loans`; `src/loans/plan.ts` (what is owed, the next EMI, the debt-free month), `src/loans/service.ts`,
  routes in docs/14 §17. The AI answer uses the same shape and companies as the saving tips.
- **App:** `domain/finance/Loans.kt` (EMI days, rates), `data/finance/Loans*`, `ui/finance/Loan*`, `platform/reminder/EmiReminders.kt`. Opened
  from Finance (since v1036 the first card on its sheet; in v1035 it was below all entries and was not found) or a tapped reminder. Changes need a connection; reminders ring from the phone's copy, also offline.
- **Checked:** `test/loan-plan.test.ts` (6), `test/loans.integration.test.ts` (7), the loan tables in `test/delete-user.integration.test.ts`;
  whole suite 220 tests, typecheck, lint and `deploy/postgres/verify-roles.sh` pass locally against PostgreSQL 16. App: `LoansTest` (5),
  `LoansViewModelTest` (4); all 215 unit tests, `assembleDebug` and `lintDebug` pass locally.
- **EMIs added by themselves (owner 2026-12-23, after v1035):** migration `20261223220000_loans_auto`, `LoanService.settle` every 10 minutes and at
  start, a switch per loan in the app. Two more in `test/loans.integration.test.ts`. **Needs another backend redeploy, then a new APK.**
- **Missed EMIs caught up (owner 2026-12-23):** a loan whose next EMI was due before `auto_from` never got that EMI nor any later one into the
  expenses. Migration `20261223230000_loans_catch_up` (`auto_hold`), `LoanService.settle`; two more in `test/loans.integration.test.ts`.
  **Needs a backend redeploy (runs the migration); no new APK.**
- **Smaller loan cards (owner 2026-12-23):** name, what is left, EMI and its day in one row, progress and buttons in the next; what holds for every
  loan is said once under the list. App only: **needs a new APK; not yet built or seen on a phone.**
- **Expected expenses (owner 2026-12-23: "ek or tab add kro jo expected expense dikhayega"):** a tab on the user's own current month in Finance:
  this month (spent so far and EMIs to come) and the next one (usual expenses and its EMIs), with what is left. `domain/finance/Expected.kt`,
  `ui/finance/ExpectedCards.kt`; worked out on the phone, never shown to connected people (D-42). App only: **needs a new APK.**
- **Not checked:** the screens and the 9:00 reminder on a phone, and a real answer from an AI company. Balances are worked out from the EMI,
  tenure and rate, so they differ a little from the lender's statement; without a rate the interest cannot be shown.
- Status: **needs a backend redeploy (runs the migration), then a new APK.**

## Local AI (owner 2026-12-23, D-43)

- **Backend:** `local` in `src/ai/client.ts` (Ollama's [chat API](https://docs.ollama.com/api/chat) behind Open WebUI, checked 2026-12-23) and
  `src/ai/service.ts`, migration `20261223235000_local_ai`, card on `/admin/ai`; `LOCAL_AI_URL`, set to `https://ai.fluteconsulatancy.com` in
  `docker-compose.prod.yml`.
- **App:** waits up to 5 minutes for an answer (was 2) and says so. Apps up to v1041 give up after about 2 minutes.
- **Checked:** typecheck, lint and the tests without a database pass locally; the server answers at that address and refuses a missing or
  wrong key with 401.
- **Not checked:** the migration and the new test in `test/finance.integration.test.ts` (need PostgreSQL: CI), a real answer (needs the
  key: "Test" in the Admin Console), its speed and Hinglish, the app build, and calls while it answers.
- Merged as PR 66 with CI passing (PostgreSQL tests, migration, app build); v1042 is offered to the phones.
- **"Think first" switch (owner 2026-12-23):** migration `20261223235500_local_ai_think`, a checkbox on the local AI's card; one new test in
  `test/ai.test.ts`, more in `test/finance.integration.test.ts` and `test/admin.integration.test.ts`. Backend only: **needs a redeploy, no new APK.**
- Status: **needs a backend redeploy (runs the migrations) and its key saved in the Admin Console.**

## Audit of 2026-12-23: call bugs, and the fixes the rollback of 2026-12-03 had dropped

The audit report is not in the repository (it lists open weaknesses, and the repository is public).

- **Calls, app:** a call hung up while it was being created, accepted or connected no longer comes back; End, Cancel and Decline close the
  microphone and camera at once and tell the server afterwards (again if the network fails); a walkie-talkie message stopped early wakes
  nobody; a camera that stopped delivering frames restarts (`domain/call/CameraStall.kt`); a failed camera change keeps a camera; the
  ongoing-call notification has its own number.
- **Calls, server:** `CallService.endOrphaned` (every 30 s) ends calls whose LiveKit room is gone; the caller's phone dying stops the other
  one ringing and leaves a missed call; an accept and a hang-up at the same moment cannot give a false missed call; a lost "joined" webhook no
  longer ends a call both people are in.
- **Server:** refresh-token reuse detection (D-28 narrowed), 600 requests a minute per address before sign-in is checked, the Admin Console
  refuses the proxy network and proxied requests, wrong passwords counted by the database, sweeps never overlap, migration
  `20261224000000_message_reply_index`. The security test covers every feature's routes.
- **App:** snap photos of at most about 12 MP and a failed photo no longer closes the app; folding or turning the phone keeps the screen;
  the APK holds phone processors only, with compressed
  libraries and shrunk code (R8): 31 MB (v1042 was 140 MB).
- **Second part (owner 2026-12-23: "baaki ke sare issue fix krenge"), calls:** the phone's ringtone (`CallRinger`, channel `calls_ringing`);
  the auto-answer stays as it was (owner); the other phone may leave and come back within 15 s; no camera → voice; blur never stops by itself;
  Back makes a running call small; End call on its notification; hold during an ordinary phone call; one lock for all camera changes; copies
  measured again after a size change; longer waits before paused video returns; 30 fps on small or warm phones; an old call's end cannot
  silence a new call. The switched-off RNNoise filter is removed.
- **Second part, notes and the rest:** `NotesRepository` keeps text on the phone first; `GET /notes/{id}`, ids chosen by the phone, gzipped
  answers; snap files left behind are removed when the server or the app starts; the phone update workflow sends only from `main`.
- **Not brought back on purpose:** call and SIM recording (D-33/D-34 of December 2-3) and everything of theirs.
- **Checked:** backend 244 tests, typecheck and lint against PostgreSQL 16; app 249 unit tests, `assembleDebug`, `assemblePhone`, `lintDebug`.
  For the first time also **the shrunk app on an Android 11 emulator** against a local backend and LiveKit, with a browser as the other person:
  sign-in, a note written with the server off, the app killed and opened again, then sent by itself; a voice call that rang, was answered,
  stayed on while the other side left and came back and while LiveKit was killed and restarted, and ended from the notification; Water,
  Medicine, Alarm, Finance, the chat list, Map, camera and taking a photo. A build that skips the chats lock was used only there, as that
  emulator has no screen lock.
- **Not checked:** video in a call (the emulator is too slow), blur, hold during a phone call, sending a chat message, real phones (sound, camera, Bluetooth, two phones on a real network change) and the live server.
- **Still open from the audit:** the repository is public and backups stay on the server for 24 h (owner's decisions; the 24 h stay);
  TURN on port 443 for strict Wi-Fi (needs a test on such a network); the largest screens are split up when they are next worked on.
- Status: merged as PR 68 (7b1adc1), backend redeployed, v1043 offered to the phones (2026-12-24).

## Sharper call video (owner 2026-12-24)

- One copy instead of three, 30 fps with 60 only on a fast upload, and a message by which a weak or minimised receiver asks for a smaller
  picture (docs/08 §8 "One sharp copy"). `VideoQualityPolicy.sent`, `LinkPolicy`, `LiveKitMediaSession`, `SentVideo.java`.
- **Checked:** 252 app unit tests, `assembleDebug`, `lintDebug`; in a local LiveKit call the shrunk app on an emulator published one 720p stream
  of at most 3 Mbps and its encoder was set to 30 fps; the emulator was too slow to deliver pictures (20 s a frame). Changing the size during a call
  (720p → 360p → 180p → 720p) worked between two browsers on the same settings.
- **Not checked:** the picture on real phones, 60 fps switching on and off, heat, and a weak network.
- **Next:** 1080p on strong phones and networks, then VP9, both after a test call on the phones.
- Status: App only: **needs a new APK**, no redeploy.

## Lost reminders and unsent messages (owner 2026-12-24)

- **Restart:** on Android 15+ a `BOOT_COMPLETED` receiver may not start a `mediaPlayback` service; `startForeground` throws
  ([Android 15 changes](https://developer.android.com/about/versions/15/behavior-changes-15), read 2026-12-24). A missed medicine now rings with the
  alarm sound there, and `SpokenReminderService` falls back to a notification whenever Android refuses it.
- **EMI reminder:** it had the same notification number (3704) as the spoken water reminder. All numbers are now in `platform/NotificationIds.kt`.
- **Chat:** `ChatController` keeps unsent messages when the presence lease lapsed; text the server refuses after a clear is put in front of what was
  typed meanwhile. Closing the chat with Back, or the app being killed, still drops unsent messages.
- **Tests:** `NotificationIdsTest`, two in `ChatControllerTest`. Not run locally (no Android SDK). **CI passed** on `a83647e`
  ([run](https://github.com/digiemporiaa-dot/JustNotes/actions/runs/51529707178), 2026-12-24): app unit tests, lint, debug, phone and release builds.
- **Not checked:** a restart with a missed medicine, and the reminders, on a phone.
- Status: App only: **needs a new APK**, no redeploy.

## Six smaller bugs from the audit (owner 2026-12-24)

- **Snaps:** a download that broke off lost the snap. The app asks with `?again=true`, tries three times and then offers Retry; the server keeps the
  bytes in memory until `/received`, at most 5 minutes and 60 MB in all (D-27, docs/14 §5a).
- **EMI taken back:** it deleted an expense the user had typed. `loan_payments.entry_id` now points at it (migration `20261224080000_loan_payment_entry`,
  which also marks earlier ones), and paying that EMI again adds no second expense.
- **Chat:** a new message refused because older ones just disappeared goes again by itself (docs/07 §3.1).
- **"New message" push:** kept 24 h instead of 1 h. **Chat search:** Back closes it. **Clock alarm:** when its service is refused the notification
  rings, comes back when swiped away, and opens the same task; an alarm nobody ended no longer blocks later ones.
- **Checked:** backend typecheck and lint; 244 of 245 backend tests on a temporary PGlite database. The other, a realtime pairing signal, fails there now
  and then without these changes too; CI has to show it on PostgreSQL. The migration on made-up old rows.
- **Not checked:** the app is not compiled or tested (no Android SDK here); nothing on a phone.
- Status: **needs a redeploy** (migration), then a new APK. Old apps keep working with the new server, and the new app with the old one.

## The reminder after a restart, on the phone (owner 2026-12-24)

- **Tested on the owner's phone** (Android 16, v1046): restarted at 14:39:35 with a medicine due at 14:40, unlocked 14:40:31; the notification came with
  the alarm sound at 14:41:15, when Android sent the app `BOOT_COMPLETED`, and the app did not crash.
- **Found there and fixed:** that notification rang at the phone's alarm volume (1 of 16 earlier that day) while the voice rings at full volume; it now
  does too. Android had stopped the app while it rang, so deleting the medicine left the notification: a new run now takes it over from its extras.
- **Not checked:** not compiled or run locally (no Android SDK), CI has to show it; the volume going up and back on a phone.
- Status: App only: **needs a new APK**, no redeploy.

## Fewer picture stops in calls (owner 2026-12-24)

- Buffer of 100-200 ms for received video, size changes in steps, `videoFreezeSec` and `recvSizeChanges` in the call record (docs/08 "Fewer stops").
- **Tests:** `test/call-media.test.ts`, two in `LinkPolicyTest` and `CallStatsTest`. The app is not compiled or run locally (no Android SDK), CI has to show it.
- **Not checked:** whether it helps. Compare a call with the ones measured before: 14 and 19 stops in 162 s, 26 and 29 in 154 s.
- Status: **needs a redeploy** (no migration) and a new APK on both phones. Either works without the other.

## Jet Duel in 3D (owner 2026-12-24)

- **What:** "games ko or better kro 3d build and all"; picked: Jet Duel first, in the colourful dusk of its 2D look. `ui/game/jet3d/` (`JetScenery` the
  world from the game's `Arena`, `JetScene` the troopers, bullets, sparks, lights and camera). All made in code: no model or image files.
- **Shared engine:** `ui/game/arrow3d/World3d.kt`: `DuelRenderer`, `DuelGlView` and the shaders now draw any `World3d`, with its light and sky in a
  `Look3d`; new materials wood, rock and water. Arrow Duel: see the next section.
- **Same game:** rules, hit areas, network and server unchanged. The camera shows the play line exactly where the 2D view does, so sticks, names and
  numbers fit; what hangs beyond a block's outline stays behind the play line. Phones without OpenGL ES 3.0 keep the 2D drawing.
- **Also:** aim dots in Jet Duel; a jolt when struck and a red edge when struck or low on health in both games.
- **Checked:** `Jet3dTest` (4: camera, nothing in the way except the rules' blocks, block outlines, frames in every pose) and `Arrow3dTest` (6) pass
  locally with kotlinc 2.1 and JUnit; the real meshes and GPU programs rendered in headless Edge (WebGL2). About 145,000 triangles.
- **Not checked:** the Compose screens are not compiled locally (no Android SDK), CI has to show it; smoothness, heat and battery on phones.
- Status: App only: **needs a new APK**, no redeploy.

## Arrow Duel, new look (owner 2026-12-24)

- **What:** "2nd game bhi kro" and a picture of an archer in a clear, colourful cartoon style ("need this type of graphics"). The dark night of
  2026-12-10 became a bright day, and the hooded archers became archers after that picture: `ArcherModel` (body, face, hair and ponytail made in
  code; mine green, the other red), `Valley` (river, pines, far castle, boulders, ivy, doors), banners in the archers' colours, a flag that flies
  with the rules' wind, a fourth light for a blast, a strike or a glowing arrow. The picture itself is not in the app.
- **Fixed:** shapes placed with left-handed axes were drawn inside out (the archer facing left; the Jet Duel troopers use the same function).
- **Overlay:** darker cards, stick and aim dots, because they now lie over a bright sky.
- **Same game:** rules, hit areas, network and server unchanged; the 2D fallback keeps its old look.
- **Checked:** `Arrow3dTest` (8, two new: nothing but the towers stands where arrows fly; no part is inside out) and `Jet3dTest` (4) pass locally;
  frames rendered in headless Edge. About 158,000 triangles (78,000 before) and up to about 400 draws a frame.
- **Not checked:** Compose code not compiled locally; nothing seen on a phone (smoothness, heat, battery).
- Status: App only: **needs a new APK**, no redeploy.

## Games at 60 frames a second (owner 2026-12-25)

- **Why:** the owner after update 1049: "games ki frames attak rhe hai, usnko better 60 frame krna hai smooth". Found by reading the code, not by
  measuring on the phone (none was connected).
- **Screen:** both game screens were made again every frame (cards, buttons, texts) because the state changes every frame. They now follow
  `steady()`, the state without what moves; the field itself reads the full state as it draws.
- **Drawing (`ui/game/arrow3d/`):** `Batches` (same shapes in one draw; coarser copies of small shapes, chosen by their size on the screen), `SplitMesh` (only the
  scenery on the screen), shadows of the scenery kept until the sun's picture moves, one GPU program per scenery material, noise from a small texture.
- **Pace:** one picture per game step instead of a clock of its own; 60 Hz asked for (60 to 90 before). `Quality` lowers the number of pixels
  when frames stay under 55 a second because of the GPU, and the phone remembers it.
- **Measured (desktop preview, per frame):** Arrow Duel 707 draws and about 400,000 triangles, now 47 and about 164,000; Jet Duel 286 and 320,000, now 30 and 112,000.
- **Checked:** `Smooth3dTest` (8), `Arrow3dTest` (8) and `Jet3dTest` (4) pass locally; before and after pictures compared in headless Edge.
- **Not checked:** the frame rate on a phone. `adb logcat -s DuelRenderer` prints it every 5 seconds during a game.
- Status: merged (PR 79, all checks passed) and published as update 1050; no redeploy. The frame rate on a phone is still not measured.

## Open ground and better graphics in the games (owner 2026-12-27)

- **Asked:** "arrow wale game mein bich mein se player k wall hta do, open ground rhega kuch nhi hoga", and "normal maps, HDRI sky, procedural noise,
  roughness map, ambient occlusion and color grading in game". Taken as: the middle tower goes, the archers keep their own.
- **Rules:** `Field.fromSeed` has two rocks instead of three. The third one's random number is still drawn, so a seed keeps its wind. Phones on
  different versions disagree about an arrow over the middle: both need the update. The server knows nothing of the towers.
- **Graphics, both 3D games (`ui/game/arrow3d/`):** `Surfaces` (tiles for stone, soil, rock and planks made from noise: normal, roughness, occlusion),
  `Occlusion` (how hidden each vertex of the scenery is, worked out once), darkness under the figures, `Sky3d` (the sky with its clouds as a cube of
  high dynamic range light, mirrored by metal and water, and its light as spherical harmonics), `Clouds`, and `Grade` in each `Look3d`. The sky is worked
  out in code, not a photo. The figures get the sky's light and the grading, not normal maps.
- **Cost:** the pictures are made off the drawing thread as soon as a game's screen opens (`Ready.warm`; about 0.6 s on the PC). Drawing a frame in the
  desktop preview takes about as long as before (medians of 3 runs: Arrow Duel 7.3 before, 7.0 ms now; Jet Duel 7.0 and 6.8 ms).
- **Checked:** `Arrow3dTest` (9), `Jet3dTest` (4), `Smooth3dTest` (8) and the new `Surface3dTest` (6) pass locally; before and after pictures compared.
- **Not checked:** the Android build and `ArrowDuelTest` (CI), and the look and frame rate on a phone.
- Status: App only: **needs a new APK**, no redeploy.

## Sharper, brighter video calls (owner 2026-12-28)

- **Asked:** "video call ko or better krna hai": no sharpness, blurred, dark or pale. Chosen order: quality first, then a floating call outside the
  app, beauty filters and a new call screen (**Planned**).
- **Done:** a smaller picture only on loss or a long round trip (`LinkPolicy`), `SharpDrawer`, `AutoLight`, and `recvSizeMid`, `recvSmallPct` and `encoder` in
  the call record and the Admin Console (docs/08 "Sharper, brighter picture").
- **Checked locally:** 287 app tests, debug build, lint without errors. The drawing and the brightening ran on an Android 11 emulator with test
  pictures, upright and turned: no graphics errors, edges 2.1 → 3.8, a dark picture 35 → 76 of 255, a bright one unchanged.
- **Not checked:** a real call. The emulator is too slow to show call video, so the look, the heat and the number of stops need the owner's two phones.
- Status: **needs a new APK on both phones**. A redeploy (no migration) only for the new values in the Admin Console.

## The call in a small window outside the app (owner 2026-12-28)

- **Asked:** a floating call outside the app like WhatsApp ("A-D", then "chhoti call window banana shuru karo").
- **Done:** picture-in-picture for a running video call: `CallWindow`, `CallWindowRules`, `HeldLifecycle`, `MuteCallReceiver` (docs/08 §10.3). The window shows only
  the call, and the chats lock as when the app is left (D-36 unchanged). No new permission, no server change.
- **Found on the way:** a call that ended while the app was away left its notification and counted as running for the alarms until the app was opened;
  the call statistics were read on the main thread every 2 s and held the screen up while LiveKit was busy. Both changed.
- **Checked:** 290 app tests, debug build, lint without errors. On an Android 12 emulator, with a shrunk test build and a browser as the other person: Home
  opens the window, mute (its action), enlarge, end from the other side and a lost connection close it, the app stays as it was, the chats ask for the
  passcode afterwards. With a chat open the small window showed only the call; the chat can still be seen for the moment in which Android shrinks the
  picture.
- **Not checked:** real video in the window (the emulator's camera was refused, it is too slow for video), Android 10 and 11, the End button of the window by
  touch, the ✕, and other makers' versions of picture-in-picture. Needs the owner's phones: T-BG-VIDEO in docs/09.
- Status: merged (PR 82, all checks passed) and published as update 1053; no redeploy.

## Switching the camera in a call (owner 2026-12-30)

- **Reported:** "camera switch krne pr camera band ho rha". The phone's own log was not seen, so which of the two causes it was there is not known.
- **Done:** cameras are closed off the main thread and one after the other, and one that gives no picture is opened again (docs/08 "Switching the camera").
- **Checked on an Android 12 emulator** with LiveKit's real CameraX camera: closing a camera that is still opening, the way it was, kept the main thread for good
  (25 s watched); the new way switched six times 0 to 1,500 ms after opening, and pictures came. 290 app tests, debug build, lint without errors.
- **Not checked:** a switch in a whole call with video (the emulator loses the connection), and the owner's phones.
- Status: App only: **needs a new APK**, no redeploy.

## Less repeated and unused code (owner 2027-01-02)

- **Asked:** a maintainability review with small, reversible changes that keep what the app does.
- **Done, server:** the rule for the people a user is connected with (who sees whose notes, reminders and finance) is in one place,
  `backend/src/connections/people.ts`, instead of three; calendar days in `dates.ts`; schema parts that eleven routes repeated in `routes/schemas.ts`.
- **Done, app:** one `findActivity` instead of nine; what both games show around their field in `ui/game/GameChrome.kt`; code, 78 imports and 37 resources
  that nothing used are gone.
- **Checked:** the contract of all 121 routes is the same before and after, byte for byte; 251 backend tests (5 new, for the shared rule and the days); 290 app tests,
  debug build, lint without errors (143 to 117 warnings). Repeated code: server 0.86 to 0.43 %, app 716 to 474 lines (jscpd, import lists not counted).
- **Not checked:** the game screens on a phone after the move; their drawing code was moved as it was.
- **Left as they are:** `Duel.kt` and `ArrowDuel.kt` (live game rules that look alike but differ), the long screens (CallScreen, ChatScreen, SnapCamera,
  LiveKitMediaSession), response fields the app does not read yet, and `LocationSharing.sendNow`/`cachedConsent`/`disable`.
- Status: no new feature. Server and app work with each other's older versions.

## Next task

1. **Owner: first two-phone test** following `docs/PHONE_TEST_GUIDE.md` (no Firebase needed for it);
   send back the results table. Firebase (android/README.md "Push notifications") comes after.
2. Chat on two phones: open, send both ways, Back on one phone, background for over a minute; record
   results.
3. **Phase 7 — deployment to the VPS: authorised by the owner on 2026-10-27** ("now you can do it"),
   so the two-phone test can run against the VPS instead of a local setup. Domains (D-18):
   everything on `fluteconsulatancy.com` (LiveKit under `/rtc`; changed 2026-10-28). Still open: D-10 (staging; proposed: production
   only, two users). Access: Coolify's HTTPS API, with `coolify.fluteconsulatancy.com` allowed in the
   environment's network settings and a Coolify API token in the environment variable
   `COOLIFY_API_TOKEN` (never in chat or git). SSH from the agent environment is blocked.
   Follow `deploy/coolify/README.md`; confirm with the owner before each step that changes the server
   (creating resources, setting secrets, migrations, starting services). The owner does DNS, firewall
   and the admin account (authenticator app) — guide them step by step.
4. Calling later: try the core-telecom build (`vaultchat.systemCalls=true`) on both phones — spike S-2 —
   then decide whether to switch it on; quality benchmarks (D-13).

# Senior review — break points, weaknesses, slowness (2026-12-01)

Owner request (2026-12-01): "pure app ke code ko check kro as a senior developer … jo break point possible
yaa visible hai … report ready kro and fix suggest kro". Status: **findings only; nothing below is fixed
unless marked.** Severity: 🔴 can lose data / take the service down / crash the app · 🟠 likely to hurt real
users · 🟡 slows the app or wastes battery/data · 🟢 maintainability.

## What was checked

- Backend: typecheck, lint and 161 tests pass locally against PostgreSQL 16; `npm audit` 0 after the
  cross-spawn update; CI green (run 46700925414).
- Read: networking (`HttpJson`, `AuthorizedCaller`, `RealtimeClient`), chat sync (`ChatController`,
  `chat/service.ts` sweeps), calls (`CallController`, `LiveKitMediaSession`), server start-up and timers
  (`server.ts`, `routes/realtime.ts`), snap camera, map tiles, chat list rendering, token storage, network
  security config, deployment as done on 2026-11-30.
- Not checked on a device: memory and frame times were not measured; items marked *likely* are from the code.

## Findings

| # | Sev | Where | Problem | Suggested fix | Effort |
|---|---|---|---|---|---|
| 1 | 🔴 | VPS | **No backups run.** A disk failure or a bad migration loses every account, connection and note. | Schedule `docker compose … --profile backup run --rm backup` daily (host cron or Coolify scheduled task) and copy the encrypted file off the VPS. | S |
| 2 | 🔴 | Git / Coolify | **Server and app are built from different branches.** Coolify deploys `main`; APKs 1001–1004 came from `claude/hopeful-allen-ccphy7`, 12+ commits ahead (Admin Console guard, audit fix). The next redeploy still runs old server code, and any future app change that needs the server will break. | Merge the branch into `main` (PR), redeploy, and build APKs from `main` only. | S |
| 3 | 🔴 | `SnapCamera.kt` `imageCapture` | **Likely out-of-memory crash on high-megapixel phones.** `HIGHEST_AVAILABLE_STRATEGY` + `image.toBitmap()` decodes the full sensor: 50 MP ≈ 200 MB, 200 MP ≈ 800 MB of pixels, before the scaled copy is made; `raw` is never recycled. Galaxy Fold/S-Ultra class phones are exactly these. | Ask CameraX for ≤ 12 MP (a `ResolutionStrategy` near 4000×3000), recycle `raw` after scaling, or decode the JPEG with `inSampleSize`. | S |
| 4 | 🟠 | VPS | **Server login hardening unverified.** Root SSH by password was used on 2026-11-30; the Coolify dashboard may be on `http://<ip>:8000` (plain HTTP, password readable on the way). | SSH keys only (`PasswordAuthentication no`), fail2ban; Coolify on `https://coolify.<domain>`, then close 8000/6001/6002 (docs/16 §7). | S |
| 5 | 🟠 | Coolify | **Secrets passed at build time** ("Added 68 ARG declarations" in the deploy log). | Untick "Available at Buildtime" on every secret, redeploy. | S |
| 6 | 🟠 | Monitoring | **No alert when the server is down or the disk fills**; the owner learns from users. | Free external uptime check on `/healthz`; Coolify notifications for disk. | S |
| 7 | 🟠 | Android, all coroutine scopes | **One unexpected exception crashes the app.** `HttpJson.execute` catches only `IOException`/`SerializationException`; no scope has a `CoroutineExceptionHandler`. Anything else thrown in a request (e.g. `IllegalStateException`, an `Instant.parse` failure while saving tokens) ends the process. | Catch-all in `HttpJson` mapped to `NetworkError`, plus a handler on app scopes that writes to `CrashLog` instead of crashing. | S–M |
| 8 | 🟠 | LiveKit config | **Calls fail on networks that only allow 443** (office/college Wi-Fi, some hotels): only UDP 7882 and TCP 7881 are offered, TURN is off (D-15). | TURN/TLS on 443 through a Traefik TCP router (docs/16 §8.3), when a real network needs it. | M |
| 9 | 🟡 | `build.gradle.kts` `phone` | **94 MB APK, no R8.** Slow in-app updates, slower start-up, more memory. | R8 + resource shrinking for the phone build with keep rules for LiveKit/WebRTC; test calls before shipping. | M |
| 10 | 🟡 | `server.ts` timers | **Sweeps can pile up.** `setInterval` starts a new call sweep every 5 s and chat sweep every 15 s even if the last one is still running; when the database is slow they overlap and make it slower. `snapSweep` is not stopped on shutdown. | A "running" flag per sweep (skip if busy); clear `snapSweep`. | S |
| 11 | 🟡 | `ChatController` | **Polls every 2 s while the live socket is down**, for as long as it is down: battery, data and server load. | Back off 2 → 5 → 10 s after the socket has been down a while; wake on reconnect. | S |
| 12 | 🟡 | `MapScreen.kt` `TileCache` | **Map tiles downloaded again every time** (memory cache only): slow map, mobile data, and OpenStreetMap's tile policy asks apps to cache. | OkHttp disk cache (~50 MB) on the tile client. | S |
| 13 | 🟡 | `server.ts` | **Any unhandled promise rejection shuts the server down** (all calls drop; Docker restarts it). Fail-fast is deliberate; worth knowing. | Keep, but make sure every fire-and-forget promise has a `.catch` (they do today). | — |
| 14 | 🟢 | `CallScreen.kt`, `ChatScreen.kt`, `SnapCamera.kt` | 1 100–1 500 lines each: every change risks side effects. | Split into smaller composables with the UI/UX work. | M |
| 15 | 🟢 | `ChatScreen.kt` | Each reply looks up its quote with `messages.find` (quadratic in long chats). | A `remember`ed id → message map. | S |
| 16 | 🟢 | `KeystoreTokenStore` | In-memory `cached` session is not `@Volatile`/synchronised (theoretical race between threads). | `@Volatile` or a lock. | S |
| 17 | 🟢 | Tests | Logic is unit-tested; screens are not. | Compose UI tests for login, chat send, call screen. | M |

## Found and already fixed during this review

- v1003's camera auto-restart restarted working cameras (own video black on both phones): now needs both frame
  counts to stop; a failed republish falls back to a camera (v1004).
- Admin Console reachable through a mis-routed domain: proxied requests now get 404 (needs #2 to reach the server).
- `cross-spawn` advisory failing CI: updated.

## Suggested order

#2 → #1 → #3 → #5 → #4 → #6 → #7 → #10 → #12 → #11 → #9 → rest with the UI/UX work.

# Code Quality Report — Just Notes

- **Date:** 2026-12-02 (UTC)
- **Commit audited:** `6bf0e1285b1f0dd57fdc7466d173467447463171` (branch `claude/hopeful-allen-ccphy7`, 18 commits ahead of `main`)
- **Method:** lead recon + tooling, eight parallel dimension auditors (read the code, cite file:line), then a separate
  verifier that re-opened every high finding and the top medium ones. Compare future runs against this commit.

## 1. Overall

| | |
|---|---|
| **Overall score** | **69 / 100** |
| **Grade** | **D** (one point below C) |

**Verdict.** The backend is well built. Every route validates its input with a JSON schema, and every object lookup is limited to the caller's own data. Concurrency is handled on purpose: conversation row locks, advisory locks for calls, idempotent sends. Logging redacts secrets and message text, and 161 integration tests run against a real PostgreSQL. The auditors found **no critical issue**, and the verifier found **no false positives**. The score is held back by four things:

1. **The Android app is three-quarters of the code and is much weaker than the backend.** Four composables of 285–611 lines mix UI with platform side effects. Notes, profile and map skip the domain layer. The data layer, ViewModels, platform code and screens have no tests.
2. **Two real bugs in the calling and camera paths.** Hanging up while a call is still starting can bring the call back. A snap photo is decoded at full sensor resolution with no error handling.
3. **No release discipline.** Phones get APKs from a branch that the server does not run. There are no tags, no dependency automation, and nothing measures coverage.
4. **Operations are unprotected.** There is no monitoring, and backups are not scheduled in the repo.

## 2. Scorecard

| Dimension | Score | Weight | Points | Reason |
|---|---|---|---|---|
| Architecture & Structure | 6.5 | 15% | 9.75 | Clean route→service→DB layering on the backend and a pure Android domain layer. But notes, profile and map bypass the domain layer, very large composables mix UI with side effects, and services are wired after construction |
| Readability & Maintainability | 6.0 | 15% | 9.00 | The backend reads well (about 7.5). The Android UI (about 5.5) has 285–611-line functions, dead composables, copied helpers, UUID/idParams copied into 7 files, and no formatter |
| Correctness & Error Handling | 7.5 | 15% | 11.25 | Backend locking and idempotency are careful. Medium bugs: a call can come back after hang-up while starting, a race in call-end status, and a snap decode with no catch. Some catches swallow `CancellationException` |
| Security | 8.0 | 15% | 12.00 | Ownership checks everywhere, only tagged raw SQL, Argon2id, hashed tokens, admin TOTP + CSRF + CSP, hardened containers. Medium: the admin port is reachable from the shared Docker network, and rate limiting is opt-in per route |
| Testing | 6.5 | 15% | 9.75 | Strong backend tests: real database, injected clock, exact assertions, race tests. But coverage is not measured, the security route inventory skips four feature areas, and Android data, ViewModels, platform and UI are untested |
| Performance | 7.0 | 10% | 7.00 | Hot queries have indexes, chat sync is incremental, heavy work is off the main thread, and the APK is now 20 MB with R8. But a full-resolution photo decode, a full notes refetch on every change, the whole call screen redrawing every second, and no index on `reply_to_id`. Nothing has been profiled |
| Type Safety & Consistency | 7.0 | 5% | 3.50 | Strict TS, 0 `any`, 0 ts-ignore. But route types are written by hand next to their schemas, there is no Prettier/ktlint/editorconfig, ESLint is not type-aware, and `Unit as R` is suppressed in `HttpJson` |
| DevEx & Ops | 6.5 | 10% | 6.50 | CI is thorough (images, migrate twice, role checks, secret scan), versions and images are pinned, logs are redacted. But the README is stale, there is no release or branch process, no Dependabot, no monitoring, and backups are not scheduled |
| **Total** | | 100% | **68.75 → 69** | |

## 3. Top 10 issues

All of these were confirmed by the verifier at the commit above. The severity shown is the verifier's.

| # | Sev | Where | Why it matters | Fix |
|---|---|---|---|---|
| 1 | Medium (user-visible) | `android/.../domain/call/CallController.kt:196-206`, `:128` | When the phase is STARTING, `callId` is still null, so `hangup()` tells the server nothing. When `repo.start` then returns, `copy(callId=…, phase = RINGING_OUT)` overwrites ENDED and the app joins media. The other phone keeps ringing or the call comes back. | After `start` returns Ok, check for ENDED and `repo.cancel(id)`; or let hangup wait for the start job. |
| 2 | Medium | `android/.../ui/snap/SnapCamera.kt:465, 615, 1041` | `HIGHEST_AVAILABLE_STRATEGY` + `image.toBitmap()` decodes the full sensor (50–200 MP is about 200–800 MB) before scaling. `raw` is never recycled, and there is no catch, so an exception crashes the app. | Cap capture at about 12 MP, wrap in try/catch(Throwable), and recycle `raw`. |
| 3 | Medium | `.github/workflows/phone-apk.yml` (only `workflow_dispatch`, uploads when `publish` = true) | APKs reach the phones from any branch. The server deploys `main`, which is 18 commits behind, and there are 0 tags. App and server can disagree. | Publish only from `main` or tags, merge the branch, tag releases. |
| 4 | Medium | `docs/16-deployment-and-operations.md` §12/§14; `deploy/backup/` (no scheduler) | No uptime or disk alert, and no backup schedule in the repo. A failure is found by users, and data can be lost. | External `/healthz` monitor and a daily backup cron with an off-VPS copy. |
| 5 | Medium | `docker-compose.prod.yml:42` (`ADMIN_HOST: 0.0.0.0`), `:72` (`networks: [default, coolify]`) | Any container on the shared Coolify network can reach the admin console at `backend:3001`. The proxy-header guard in `admin/app.ts` does not apply to it. | Allow only the bridge gateway or loopback in an admin `onRequest` hook, or move admin off the `coolify` network. |
| 6 | Medium | `android/app/src/test` (23 files) | No tests for `data/*Api.kt` (about 800 LOC of JSON mapping), any ViewModel, `KeystoreTokenStore`, `LiveKitMediaSession`, `Push`, `LocationSharing` or any screen. There is no `androidTest`. | DTO tests with the existing `FakeBackend`, ViewModel tests with fake repos, and a few Compose UI tests. |
| 7 | Medium | `ui/call/CallScreen.kt:144-754`, `ui/snap/SnapCamera.kt:443-925`, `ui/navigation/VaultChatNavHost.kt:184-593`, `ui/chat/ChatScreen.kt:799-1083` | Functions of 611, 483, 410 and 285 lines. They change screen brightness, start the foreground service, cancel pushes and send snaps inside composables. This code is hard to review and can't be tested. | Move side effects into ViewModels or platform helpers, and split into sub-composables. |
| 8 | Medium | `ui/notes/NotesViewModels.kt:6-8`, `ui/map/MapScreen.kt:147,156,628`, `ui/profile/AvatarAndNickname.kt:78` | Wire DTOs and raw APIs reach the UI, and a service-locator lookup happens inside a composable. Two architectures exist side by side. | Add domain repositories for notes, location and profile, and inject them. |
| 9 | Medium–Low | `backend/src/calls/service.ts:178-192` | `end()` picks the new status from an earlier read, but updates on `status in LIVE`. If the callee accepts in between, the accepted call is stored as cancelled and a false "Missed call" line is written. | `where: { id, status: call.status }`, then re-read or retry when the count is 0. |
| 10 | Medium | `backend/test/security.integration.test.ts:70-82` vs `backend/src/app.ts:154-157` | The route inventory builds the app without location, snaps, notes and profile, so their "anonymous refused" and "password change required" checks never run. The routes guard themselves today, but nothing would catch a regression. | Pass every service to `buildApp` in that test. |

Also worth fixing:
- Rate limiting is off by default (`app.ts:93` `global: false`).
- The notes list is refetched in full on every change, without paging or compression (`notes/service.ts:132-140`).
- No index on `messages.reply_to_id`, which matters on every message delete.
- The call screen redraws every second (`CallScreen.kt:300-309`).
- Sweeps can overlap (`server.ts:85-96`), and `snapSweep` is not cleared at shutdown.
- Dead composables (`LocationSettingsDialog`, `Polish.kt:156-217`, `RoundIconButton`).
- The `refreshConfirmed` column and the `refresh_reuse` reason are dead. D-28 chose to accept token replay, but `docs/04` still describes the old design.

## 4. Quick wins (each under 1 hour)

| Quick win | Likely gain (overall points) |
|---|---|
| Pass all services to `buildApp` in the security test; make global-setup fail when `CI` is set and `TEST_DATABASE_URL` is missing | +0.75 (Testing +0.5) |
| Guard `startOutgoing` against ENDED and cancel on the server; rethrow `CancellationException` in `CallController` catches | +0.75 (Correctness +0.5) |
| Snap capture: about 12 MP cap, try/catch(Throwable), recycle `raw` | +0.6 (Correctness +0.25, Performance +0.25) |
| Conditional `status: call.status` in `CallService.end` | +0.4 |
| Admin `onRequest` remote-address allowlist (or move admin off the `coolify` network) | +0.4 (Security +0.25) |
| `rateLimit` `global: true` with a moderate default, keeping the per-route overrides | +0.4 (Security +0.25) |
| Delete 6 dead composables; one shared `findActivity`/window-effects helper; `routes/schemas.ts` for UUID/idParams/emptyBody | +0.75 (Readability +0.5) |
| Migration: `CREATE INDEX … ON messages(reply_to_id) WHERE reply_to_id IS NOT NULL` | +0.25 |
| `.editorconfig` + Prettier check + ktlint/spotless check in CI | +0.6 (Type +0.5, Readability +0.25) |
| Dependabot (npm, gradle, actions), `SNAPS_DIR` in `.env.example`, README/backend README status refresh, Gradle wrapper checksum | +0.5 (DevEx +0.5) |
| Sweep "running" guard and clearing `snapSweep` | +0.1 |
| **All of the above** | **about +5.5 → about 74 (C)** |

## 5. 30-day roadmap (target: solid C, heading for B)

- **Week 1 — quick wins and safety.** Do every item in §4. Merge the branch into `main` and tag `v0.3.0`. Restrict `phone-apk.yml` to `main` and tags. Schedule the daily backup and an external uptime check (operations work done with the owner).
- **Week 2 — tests where it breaks.** Add `@vitest/coverage-v8` with a CI floor and Kover for Android. Add DTO tests for Chat, Snap and Notes APIs. Add an `AuthorizedCaller` concurrent-401 test (exactly one refresh). Add a double-open snap race test. Replace the 50 ms sleeps with `vi.waitFor`. Add ViewModel tests for Notes and Connect.
- **Week 3 — structure.** Add domain repositories for notes, location and profile, and remove DTOs from the UI. Split `CallScreen`, `CaptureView`, `VaultChatNavHost` and `MessageList`, and move side effects into ViewModels. Pass services an options object instead of setting them after construction (`server.ts:51-70`). Add `connections.peerOf`/`requireMember` in place of the six copies.
- **Week 4 — performance and ops.** Add `GET /notes/:id` and `@fastify/compress`, and stop the editor refetching after its own save. Move the call screen's clock and stats into leaf composables. Add an OkHttp disk cache for map tiles. Add a baseline profile. Use type-aware ESLint (`recommendedTypeChecked`). Pin GitHub Actions to SHAs and move to v5.

Expected result: about 74 after week 1, and 78–82 after the full plan if the Android testing and refactor land.

## 6. Tooling output and limits

| Command | Result |
|---|---|
| `cd backend && npm run typecheck` | exit 0, no errors |
| `cd backend && npm run lint` (eslint + typescript-eslint recommended) | no findings |
| `cd backend && npm test` (vitest, PostgreSQL 16) | 21 files / **161 tests passed**, 25.6 s |
| `npx vitest run --coverage` | **not run**: `Cannot find dependency '@vitest/coverage-v8'` (installing was not allowed) |
| `npm audit` / `npm audit --omit=dev` | 0 vulnerabilities (after the `cross-spawn` and `websocket-driver` lockfile bumps made earlier the same day) |
| `npm outdated` | patch and minor lag only; TypeScript 7 and Prisma 8-rc available |
| Grep: `any` / `@ts-ignore` / `eslint-disable` (backend, excluding generated code) | 0 / 0 / 0 |
| Android (no SDK in this environment) | evidence from CI run 46796100006: `:app:testDebugUnitTest :app:assembleDebug :app:assemblePhone :app:lintDebug` + `assembleRelease` all green; 124 `@Test` in 23 files |
| Size (excluding generated, vendored and lockfiles) | backend 45 files / 6,516 LOC + tests 23 / 3,676; Android 107 files / 19,085 LOC + tests 23 / 2,414 |

**Not assessed, and why:**
- Numeric test coverage: no coverage tool, and installing one was not allowed.
- The Android build and tests were not run locally (no Android SDK), and Android lint findings were not read; CI pass/fail only.
- Runtime behaviour on phones (memory, jank, cold start, battery) and server query plans: there is no profiler, benchmark or device data, and the database was not queried.
- The live server: actual Coolify, Traefik and TURN configuration, whether cron or backups exist, and what code is deployed.
- Vendored `rnnoise` C code and generated Prisma code: excluded by design.
- Flakiness: the suites were run once, not repeatedly.

# Security pass — Claude-BugHunter methodology

- **Date:** 2026-12-02 (UTC)
- **Target:** JustNotes — Fastify + Prisma + PostgreSQL backend, Kotlin/Compose Android app. Private, ≤10 users, bearer-token API, admin console on a loopback port.
- **Scope / authorisation:** the owner's own application, tested against the source. No live production host was attacked; findings are from code review along the bug-hunter vuln-class checklists.
- **Commit:** run against the branch after the audit fixes (`CallService.end`, per-IP ceiling, admin network guard, `messages.reply_to_id` index).
- **Method:** the hunt-* skill checklists (session, ato, forgot-password, sqli, nosqli, business-logic, lfi/path-traversal, xss, csrf, cors, brute-force, host-header) applied to the routes and services. Each class below is marked **CONFIRMED** (a real issue), **ACCEPTED** (real but a recorded owner decision), **SAFE** (checked, defended), or **N/A**.

## Headline

**No critical or high vulnerability found.** The API checks ownership on every object and returns `404` rather than `403`, uses only parameterised/tagged SQL, hashes tokens, and rate-limits login. The items below are one accepted design trade-off and two low-severity hardening notes. This is a hardened codebase; the bug-hunter pass mostly confirms the defences.

## Findings

### 1. FIXED 2026-12-02 (was ACCEPTED, Medium) — a captured refresh token is valid for the session's lifetime; reuse is not detected

> **Fixed at the owner's request (2026-12-02):** `refresh()` now ends the session (`refresh_reuse`) when the previous
> token is presented after its new tokens are in use and more than 2 minutes after the rotation. Tests:
> "a stolen refresh token is detected…" and "an unsaved answer is still renewed later…". D-28 amended in docs/17.
> Correction to the first version of this report: a new login on another phone already ended a stolen session; the
> real gap was that, without a new login, thief and phone kept the session silently forever.

- **Where:** `backend/src/auth/service.ts` `refresh()` (the `previousRefreshTokenHash` branch, ~226-238) and `authenticate()` (~200-205).
- **What the hunt-session / hunt-ato model expects:** a rotated refresh token, if replayed after the new one is in use, must revoke the whole token family (Auth0 / OAuth-Security-BCP reuse-detection).
- **What the code does:** on refresh the old hash is kept in `previousRefreshTokenHash` and `refreshConfirmed` is set `false`; `authenticate()` flips `refreshConfirmed = true` once the new access token is used. But `refresh()` accepts the *previous* token **without checking `refreshConfirmed`** and never revokes the family. So a refresh token copied from a phone keeps minting access tokens — up to the absolute TTL of **10 years** (`SESSION_POLICY.absoluteTtlMs`) — and the legitimate user's own later refresh does not cut off the attacker's branch. The `"refresh_reuse"` revoke reason and the `refreshConfirmed` column are effectively dead.
- **Why it is only "accepted":** this is **owner decision D-28** ("stay signed in like Instagram/Snapchat", docs/17, 2026-11-19), which explicitly took the trade-off ("a copied refresh token is no longer detected"). `auth.integration.test.ts` asserts the replay succeeds on purpose. Tokens are stored only as SHA-256 hashes and never logged, so the token has to be copied off the device first (root, backup extraction, or a device handed over).
- **Residual risk:** persistent account access from a one-time token theft, not closed by the user "signing out of everything" (there is no such control for app users; only an admin reset or a new login on another phone ends it).
- **If the owner wants to tighten it without losing "stay signed in"** (small, local change): in `authenticate()`, when `refreshConfirmed` flips to true, clear `previousRefreshTokenHash`; in `refresh()`, if a token matches a row whose `refreshConfirmed` is already true, revoke the session with `refresh_reuse` instead of renewing. This keeps normal long-lived sessions but detects a replay after the real phone has moved on. **Not changing it without the owner (D-28).**

### 2. CONFIRMED (Low) — snap video length is bounded by bytes, not duration

- **Where:** `backend/src/snaps/service.ts` `send()` (~82) caps a video at `SNAP_POLICY.maxVideoBytes` (20 MB) and checks the magic bytes (`ftyp`), but does not check the video's duration. CLAUDE.md / D-27 says a snap video is "at most 30 s" (or 7 s from the camera).
- **Impact:** a connected peer could send a video longer than 30 s as long as it stays under 20 MB. Low: only someone already paired with the recipient can do it, the file is deleted on open or after 24 h, and it is never stored in the database or backups. It is a deviation from the stated rule, not a security breach.
- **Fix (optional):** the 30 s limit is enforced in the Android encoder today; if the server should enforce it too, read the MP4 `mvhd` duration on upload and reject longer clips. Otherwise document that duration is a client-side rule.

### 3. VERIFIED FIXED this session (was Low/defence-in-depth)

- **Admin console reachable on the shared Docker network** — now refused for `TRUST_PROXY` ranges (`src/admin/network.ts`), on top of the existing proxy-header 404. Needs the pending redeploy to take effect.
- **Routes without their own rate limit had none** — a per-IP ceiling of 600/min now runs before authentication (`src/app.ts`), so a made-up bearer token can no longer flood the auth lookups.

## Checked and defended (no finding)

| Vuln class (hunt skill) | Verdict | Evidence |
|---|---|---|
| **SQL injection** (`hunt-sqli`) | SAFE | Only Prisma query builder and **tagged** `$queryRaw`/`$executeRaw` templates; no `$queryRawUnsafe`, `Prisma.raw` or string-built SQL anywhere. `chat/service.ts` sweeps use tagged templates with bound params. |
| **NoSQL / operator injection** (`hunt-nosqli`) | N/A / SAFE | PostgreSQL, not Mongo. JSON bodies are validated by typed JSON schemas with `additionalProperties:false`, so a client cannot smuggle `{ "$gt": "" }`-style objects into a Prisma `where`. No body is spread into `data`/`where` (no mass assignment). |
| **Account takeover — password reset** (`hunt-ato`, `hunt-forgot-password`, `hunt-host-header`) | N/A | No email or self-service reset exists. Recovery is an **admin** action that issues a one-time temporary password (`cli`/admin console). No reset link, so no host-header poisoning, no token-in-Referer leak, no reset-token brute force. |
| **Username enumeration** | SAFE | Unknown username runs `verifyDummy` and uses the same throttle as a real account (`auth/service.ts:118-125`); same `INVALID_CREDENTIALS` either way. QR redeem returns one `410` for unknown/expired/used/own token (`connections/service.ts:174-178`) — no oracle. |
| **Session fixation / lifecycle** (`hunt-session`) | SAFE | A fresh random session is created on each login and all other sessions are revoked (`new_login`). Logout revokes the session; password change ends all other sessions and rotates the current one; disabling a user revokes all sessions and is enforced on every `authenticate`. Tokens are 256-bit random, stored only as SHA-256 hashes. (Caveat: the long-lived refresh model, item 1.) |
| **IDOR / broken object-level auth** (`hunt-business-logic`) | SAFE | Every object read/write is scoped to the caller: chat `participant()` in each transaction; `snap.recipientUserId !== userId → 404`; notes `userId: { in: writers }` and writer-only edit; calls check caller/callee; profile/nickname scoped to the setter. Mismatches return `404`, not `403`. |
| **Business logic — pairing & caps** | SAFE | QR redeem is one conditional UPDATE: can't redeem your own token (`ownerUserId: { not: userId }`), owner must be active, race-safe, idempotent. The 10-user cap is a DB `CHECK` on `users.slot` plus the service check. Snap "open once" is an atomic single `deleteMany` — a snap is never served twice. Disappearing timer is validated against the fixed `DISAPPEAR_CHOICES` set in the service, even though the route schema is permissive. |
| **Path traversal / LFI** (`hunt-lfi`) | SAFE | Snap and APK file names are built from server-generated `randomUUID()` ids (`snaps/service.ts:67`), never from a request path or body; the `:id` route params are UUID-pattern-validated before use. |
| **Stored / reflected XSS** (`hunt-xss`) | SAFE | The admin console is the only HTML. Every interpolation of user-influenced text (username, device model, app version, call diagnostics, connection list) goes through `esc()`; a strict CSP (`default-src 'none'`, no scripts) is set on every response. The mobile app renders text in Compose, not a WebView. |
| **CSRF** (`hunt-csrf`) | SAFE | The app API is pure bearer-token with no cookies, so it is not CSRF-able. The admin console uses a constant-time-compared CSRF token on every POST plus a `SameSite=strict`, `HttpOnly`, `Secure` cookie at path `/admin`. |
| **CORS** (`hunt-cors`) | SAFE | No CORS plugin is registered — correct for a native client using bearer tokens; no `Access-Control-Allow-Origin: *` with credentials. |
| **Brute force** (`hunt-brute-force`) | SAFE | Per-account exponential backoff after 5 failures, a matching in-memory throttle for unknown usernames (so timing is equal), and now the per-IP ceiling. QR generate/redeem are separately rate-limited. |
| **Secrets in code** (`hunt-source-leak`) | SAFE | `scripts/check-secrets.sh` passes; tracked files hold only placeholders (`<livekit-secret>`, `ci-only-password`). Pino redacts the auth header, cookies, tokens, passwords, message text and lat/lng, and drops query strings. |
| **LiveKit webhook / token** (`hunt-jwt-crypto`) | SAFE | LiveKit JWTs are server-signed with least grant (listen-only for the walkie-talkie); the webhook verifies the signature and is the only place a signature is trusted. |

## What was not assessed

- The **live production server**: real Traefik/Coolify routing, the actual `TRUST_PROXY` value, whether `/internal/livekit/webhook` is reachable through the public catch-all route (the signature check still gates it), TURN config, and whether the deployed code already has this session's fixes (it does not until the pending redeploy).
- **Android dependency CVEs** and runtime behaviour on a device (no Android SDK here; no dynamic testing).
- **No dynamic/DAST testing** was done — this is a source-review pass, not a live pentest. Running `cbh` / Burp against a staging host would complement it.
- The vendored `rnnoise` C code and the generated Prisma client (excluded).

## Suggested next step

The one item worth a decision is **#1 (refresh-token reuse)**: it is a recorded trade-off (D-28), so it stays as-is unless the owner wants the small hardening described. #2 is a one-line policy call. Everything else is already defended or fixed in this session's branch.

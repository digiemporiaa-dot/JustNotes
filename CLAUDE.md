# CLAUDE.md

Guidance for AI assistants and contributors working in this repository.

## Current phase: implementation (foundation, accounts/admin, QR pairing done; see docs/IMPLEMENTATION_PLAN.md)

The owner has authorised implementation, one phase at a time, in the order listed in
`docs/IMPLEMENTATION_PLAN.md`. That file is the record of what is actually built and verified —
update it with every change and never mark something done without evidence (tests, build output).

Start with `README.md`, `docs/IMPLEMENTATION_PLAN.md`, then `docs/17-open-decisions.md` — product
decisions there are either recorded as decided or still open; never decide an open one silently.

## Working in the code

- Backend (`backend/`): `npm run typecheck`, `npm run lint`, `npm test` must pass. DB integration tests
  need `TEST_DATABASE_URL` pointing at a disposable database — never a production URL.
- Android (`android/`): `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Keep `domain/` and `data/`
  free of Android imports so they stay testable on a plain JVM.
- Only add database tables in the phase that needs them, through Prisma migrations.

## Non-negotiable rules

- Never commit secrets: passwords, LiveKit API keys/secrets, signing keystores, Firebase service
  account JSON, database URLs with credentials, TOTP seeds. Use placeholders like `<livekit-secret>`.
- Never put backend secrets or LiveKit API secrets in the Android app.
- No public signup, no user search, no profiles, no profile photos (a built-in avatar and a private nickname are
  allowed, D-32, 2026-11-23), no media uploads, no file
  attachments, no voice notes. Text chat only. The walkie-talkie (D-26, 2026-11-12) is live one-way audio of
  at most 10 s that is never recorded or stored; do not turn it into stored voice messages, lengthen it or
  let the listening phone send audio without the owner. Snaps (D-27, 2026-11-19) are the one exception to "no
  photos/media": a camera photo or a video of at most 7 s, deleted on the server when opened (one replay in
  memory) or after 24 h, never in the database or backups; since 2026-11-20 (owner) the sender may save their own photo or video to
  the gallery before sending; since 2026-11-21 (owner) a photo or a video of at most 30 s may also be picked from the
  gallery and sent as a snap under the same rules, and any snap may be marked view once (no replay). Do not add saving
  received snaps, media kept in the chat, videos longer than 30 s or keeping snaps without the owner.
- Arrow Duel and Jet Duel (D-33, 2026-12-04; two separate games since 2026-12-06) are live games between two paired people, held only in the server's memory; do not
  store games, add group games or games with strangers without the owner. The Party/Date/Gift buckets (D-34) are the
  one place photos are kept: a camera-only celebration photo, kept for good once the winner approves it (in the database
  and backups), deleted when rejected. Do not add gallery photos, other kept media or showing them beyond the pair
  without the owner.
- At most ten app users (owner decision D-21, 2026-10-29; previously exactly two), each chatting and
  calling 1-to-1 with the people they paired with by QR. No group chats or group calls. The administrator
  is a separate operational identity, not an app user.
- Deleting a user (D-41, owner 2026-12-23): only the administrator, in the Admin Console, after typing the username; it removes
  everything of theirs and their connections. A new table with user data must go with the user (`ON DELETE CASCADE`). Do not add another
  way to delete a connection without the owner.
- Chat deletion: since D-35 (owner, 2026-12-13) leaving the chat deletes nothing (replaces the D-01 exit rule); messages
  disappear with time: the 24 h backstop of D-02 and the per-chat disappearing timer of D-30 (owner, 2026-11-20: Off,
  1 min, 5 min, 1 h, 24 h after seen, set by either person for both) — do not change them without the owner.
- Location sharing is **approved with changes** (D-06, 2026-11-02): sent when the
  app is opened, and since 2026-11-19 (owner, Snap Map style) about every 15 minutes in the background when the user
  allows "Allow all the time" (not required); required to use the app; the last 10 points are kept and shown to the
  administrator on a map (owner, 2026-11-03). Since 2026-11-19 (owner) the app's Map tab also shows each connected
  person's latest point (only the latest; consent version 4 covers this and the background updates) to the people they are paired with. The Home line and the ⋮ menu (with "Turn off") were removed by the owner on 2026-11-02, so the
  app has no in-app switch; sharing stops only by revoking Android's permission or switching the phone's location off
  (which blocks the app). Do not
  widen it further (more often than every 15 minutes, a longer history, sharing beyond connected people) without the owner.
- The app is called **Just Notes** and opens on the user's own notes (D-31, owner 2026-11-23); the chats, Map and camera
  are reached only by tapping the "Just Notes" title. Notes are shown to the writer and the people they are connected with (owner
  2026-11-23), who can only add lines; do not widen that (other users, the administrator, editing others' text) without the owner.
- The chats lock (D-36, owner 2026-12-21): the chats and every screen reached from them open only after the fingerprint,
  face or the user's own 4–6 digit passcode, every time, always on, and not at all on a phone without a screen lock. The
  passcode stays on the phone (keyed hash). Do not weaken it, add an off switch or send the passcode anywhere without the owner.
- Water and medicine reminders (D-37, owner 2026-12-22): on the notes screen, before the chats lock; seen by the people the
  user is connected with, changed only by the user. Since D-40 (owner 2026-12-23) a connected person may set reminders for the user:
  only those two see them, whoever set them changes them, either removes them; do not widen that. Medicine names are health data: never log them, never show them to the
  administrator. No dosage advice, interaction checks or health claims, without the owner.
- Clock alarms (D-38, owner 2026-12-22): on the notes screen; only the wake-up task (shakes or sums) stops a ringing alarm; seen
  by the people the user is connected with. Do not add a way round the task without the owner.
- Finance (D-39, owner 2026-12-23): on the notes screen, before the chats lock (its card shows no amounts); seen in full by the
  people the user is connected with, changed only by the user. Amounts, notes, tips and AI keys are never logged or shown to the
  administrator. Entries go to the AI company chosen in the Admin Console only when the user taps "Get saving tips" (5 a day),
  without a name, and the app names the company. Do not send them automatically or let AI set the score without the owner.
- Loans and EMIs (D-42, owner 2026-12-23): opened from Finance, seen by the user alone: never show them to connected people or the
  administrator, never log names or amounts. On its day each EMI is added to that month's Finance expenses
  by itself (owner; a switch per loan), without the loan's name. The server works out the
  debt-free dates, not the AI; the loans go to the AI company only on the user's tap (5 a day), without the user's name, and the app names
  the company. Do not widen that without the owner.
- Do not claim end-to-end encryption, guaranteed screenshot prevention, or guaranteed deletion. (Chats set
  `FLAG_SECURE` per D-23, which stops ordinary screenshots and recordings, not another camera or a rooted phone.)
- Do not claim the VPS supports N simultaneous calls or 1080p without real-device test results.
- Never deploy to or modify the live server as part of documentation or code work unless asked.

## Planned stack (proposed, see docs/02-architecture.md)

- Android: Kotlin, Jetpack Compose, LiveKit Android SDK, androidx core-telecom, FCM.
- Backend: Node.js, TypeScript, Fastify, PostgreSQL, Prisma.
- Media: self-hosted LiveKit SFU (single node, no Redis) with embedded TURN.
- Hosting: existing Contabo VPS managed by Coolify, Docker.

## Documentation conventions

- Mark status explicitly: **Proposed**, **Planned**, **Requires verification**, **Open decision**,
  **Implemented** (check docs/IMPLEMENTATION_PLAN.md for what is).
- Timestamps are UTC. Units: Mbps = megabits per second, GB = 10^9 bytes.
- When a third-party fact (port, config key, env var) is added, cite the official source and date.
- Keep the docs consistent: table names in `docs/13-database-design.md` and routes in
  `docs/14-api-contracts.md` are the source of truth; other docs reference them.

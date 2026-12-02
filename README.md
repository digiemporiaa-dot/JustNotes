# Just Notes

A private, Android-only app for **up to ten pre-approved people** (D-21). It opens on the user's notes (shared with the
people they paired with, D-31); tapping the "Just Notes" title opens 1:1 text chat with disappearing messages, voice and
video calls, a walkie-talkie, snaps and a map of connected people (D-06). Distributed as a privately signed APK, not on
Google Play. (The code, package `app.vaultchat` and older docs still use the earlier working name "Vault Chat".)

> **Status (2026-12-02):** all features are built and in use on the owner's phones against the production server
> (India VPS, Coolify). Backend: 166 tests; Android: unit tests and lint in CI. Latest quality audit:
> [CODE_QUALITY_REPORT.md](CODE_QUALITY_REPORT.md). Live status and what is still unverified:
> [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md).

## Repository layout

| Path | Contents |
|---|---|
| `backend/` | Fastify + TypeScript + Prisma API ([README](backend/README.md)) |
| `android/` | Kotlin + Jetpack Compose app ([README](android/README.md)) |
| `deploy/` | Local development infrastructure, backup scripts, Coolify runbook (`deploy/coolify/README.md`) |
| `docs/` | Design documentation and implementation status |

## Stack

| Layer | Technology |
|---|---|
| Android app | Kotlin, Jetpack Compose, LiveKit Android SDK, androidx core-telecom, Firebase Cloud Messaging |
| Backend | Node.js, TypeScript, Fastify, PostgreSQL, Prisma |
| Real-time media | Self-hosted LiveKit SFU (WebRTC), embedded TURN, single node, no Redis |
| Hosting | Existing Contabo VPS (4 vCPU / 8 GB), Coolify, Docker, Let's Encrypt TLS |

## Documentation

| # | Document | What it covers |
|---|---|---|
| 00 | [Repository assessment](docs/00-repository-assessment.md) | What existed before this documentation (nothing) and the sources checked |
| 01 | [Product requirements](docs/01-product-requirements.md) | Vision, scope, out-of-scope list, targets |
| 02 | [Architecture](docs/02-architecture.md) | Components, backend vs media infrastructure, trust boundaries, decisions, repo layout |
| 03 | [Capacity, bandwidth and cost](docs/03-capacity-bandwidth-and-cost.md) | GB/hour per quality, monthly budget, extra costs |
| 04 | [Accounts and authentication](docs/04-accounts-and-authentication.md) | Two users, Argon2id, sessions, admin setup and recovery |
| 05 | [Admin Console](docs/05-admin-console.md) | Allowed and prohibited admin actions, access model |
| 06 | [QR connection](docs/06-qr-connection.md) | Rotating single-use QR pairing, transactions, edge cases |
| 07 | [Chat and disappearing messages](docs/07-chat-and-disappearing-messages.md) | Server-side deletion lifecycle, races, crash handling, **open decision D-01** |
| 08 | [Calling](docs/08-calling.md) | LiveKit SFU design, signalling, tokens, TURN, adaptation, recovery, Android integration |
| 09 | [Call quality test plan](docs/09-call-quality-test-plan.md) | Real-device measurements and proposed acceptance criteria |
| 10 | [Notifications](docs/10-notifications.md) | FCM wake-ups, token lifecycle, privacy, limitations |
| 11 | [Location sharing proposal](docs/11-location-sharing-proposal.md) | **Requires approval** — consent-based, foreground-only |
| 12 | [Security and threat model](docs/12-security-and-threat-model.md) | Threats, controls, OWASP ASVS/MASVS mapping, E2EE vs transport encryption |
| 13 | [Database design](docs/13-database-design.md) | Tables, constraints, retention, transactions, migrations |
| 14 | [API contracts](docs/14-api-contracts.md) | REST endpoints, errors, rate limits, WebSocket events |
| 15 | [Android UI and UX](docs/15-android-ui-ux.md) | Screens, states, accessibility |
| 16 | [Deployment and operations](docs/16-deployment-and-operations.md) | Coolify services, ports/firewall, LiveKit, backups, releases, monitoring |
| 17 | [Open decisions](docs/17-open-decisions.md) | Choices the product owner still has to make |
| 18 | [Roadmap](docs/18-roadmap.md) | De-risking spikes and implementation phases |
| — | [Implementation plan and status](docs/IMPLEMENTATION_PLAN.md) | What is actually built and verified |

## Things this project will not claim

- That calls always run at 1080p — quality adapts to devices and networks.
- That the VPS supports a particular number of simultaneous calls — not measured yet.
- End-to-end encryption — media and messages use transport encryption only (TLS, DTLS-SRTP).
- That screenshots, screen recording or deleted-message recovery can be fully prevented.
- That push notifications always make a call ring.

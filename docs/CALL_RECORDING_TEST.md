# Call recording — how it works and how to check it (D-33, testing)

Provisional / testing feature. Audio-only recording of **in-app** voice/video calls, with on-screen consent,
manual Record button, 7-day retention, admin playback. SIM/cellular calls are **not** recorded (Android
blocks that for a sideloaded app). The walkie-talkie is never recorded (D-26).

## How it works (the flow)

1. In a call, a participant presses **Record**. The app calls `POST /api/v1/calls/:id/recording/start`.
2. The backend starts an **audio-only LiveKit Egress** (room composite) that mixes both people's audio and
   writes an `.ogg` file to the shared `vaultchat-recordings` volume.
3. The backend sends a `recording.changed` signal to **both** phones, which show a red **"Recording"** banner
   (consent — the other person always sees it).
4. **Stop** (or the call ending) stops the egress. When the egress finishes, LiveKit posts an `egress_ended`
   webhook; the backend marks the recording **ready** with its size and length.
5. The **Admin Console → Recordings** page lists it with a player and a download link. It is deleted
   automatically after **7 days**.

Pieces involved: `redis` + `egress` containers (compose), `backend/src/recordings/`,
`POST /api/v1/calls/:id/recording/{start,stop}`, the LiveKit webhook, the admin Recordings page, the app's
Record control and banner.

## Before testing — the server must be healthy

Recording needs the two new containers. After the deploy, on the VPS (SSH):

```bash
docker ps --format '{{.Names}}\t{{.Status}}' | grep -E 'redis|egress|livekit|backend'
```

All four must be **Up** (not `Restarting`):

```
backend-...   Up ... (healthy)
livekit-...   Up ...
redis-...     Up ...
egress-...    Up ...
```

> If `redis` or `livekit` shows `Restarting`, recording **and calls** are down — fix that first (see
> Troubleshooting). `coolify-redis` is Coolify's own Redis, not ours; ignore it.

Egress must be connected to redis (no error loop):

```bash
docker logs --tail 20 $(docker ps -q --filter name=egress | head -1)
```

Good sign: a line like `connecting to redis ... addr: redis:6379` **without** repeated
`unable to connect to redis` after it.

Also confirm the backend is ready and the admin console is not exposed:

```bash
curl -s https://fluteconsulatancy.com/readyz          # -> {"status":"ready"}
curl -s -H 'X-Forwarded-For: 1.2.3.4' http://127.0.0.1:3001/admin/login   # -> Not found
```

## The phone test

You need **two phones**, both on app version **1007+** (Home → Update), signed in and paired.

1. Start a **voice or video call** between them.
2. Turn recording on:
   - **Video call:** the **⋮** menu → **Record call**.
   - **Voice call:** the **Record call** button in the controls.
3. **Check the banner:** both phones must now show a red dot + **"Recording"** at the top. This is the consent
   signal — the other person always sees it.
4. Talk for ~30 seconds (both people speak, so you can tell the mix records both sides).
5. Press **Stop recording** (or just end the call).

## Check it in the Admin Console

1. Open the admin console through the SSH tunnel:
   ```bash
   ssh -L 3001:127.0.0.1:3001 root@13.140.252.200
   ```
   then in a browser: `http://localhost:3001/admin` (log in as `himanshu`).
2. Go to **Recordings**.
3. Within ~15–30 seconds of stopping, the row should move from **"recording…"** to a player with a **size**
   and **length**.
4. **Press play.** You should hear **both people's voices** in one audio track.
5. There is also a **download** link (`.ogg`).

### "Working" means
- The banner showed on **both** phones while recording.
- The Admin Recordings row became **ready** with a non-zero size and a sensible length.
- Playback has **both** sides' audio, reasonably clear.

## Troubleshooting

| Symptom | Likely cause | What to do |
|---|---|---|
| Phone call says **"calling is temporarily unavailable"** | `livekit` restarting because `redis` is down | `docker ps` — if redis is `Restarting`, fix redis first; livekit recovers once redis is Up |
| Record button does nothing / error | Backend has no `RECORDINGS_DIR`, or egress stack not deployed | Confirm the deploy brought up `redis` + `egress`; `curl` the start endpoint returns 503 when unconfigured |
| Admin row stuck on **"recording…"** | Egress never finished / webhook not received | `docker logs ... egress` for errors; check the LiveKit webhook reaches the backend |
| Admin row shows **"failed"** | Egress could not record (often egress↔livekit media networking inside Docker) | Send me the egress logs — this is the most common first-time issue and is fixed with an egress/livekit config tweak |
| Playback is **silent or one-sided** | Audio mix / track subscription issue in egress | Note which side is missing and send the egress logs |

Get the egress logs for any of the above:

```bash
docker logs --tail 60 $(docker ps -aq --filter name=egress | head -1)
```

## How to revert (when the test is done)

This feature is provisional (D-33). To remove it cleanly:

1. In `docker-compose.prod.yml`: delete the `redis` and `egress` services, the `redis:` block inside
   `LIVEKIT_CONFIG`, and the `RECORDINGS_DIR` env + the `vaultchat-recordings` volume mount.
2. Remove the app's Record control, the backend `recordings` route/service, the admin Recordings page, and the
   `call_recordings` table (a down migration).
3. Redeploy. Calls, chat, snaps and notes are unaffected.

The recordings and their files are deleted by retention within 7 days regardless.

# 08 — Video and Audio Calling (Highest Priority)

Status: **Proposed**. Not implemented. Facts about LiveKit come from its source repositories,
checked 2026-10-24 (see [16 §15](16-deployment-and-operations.md#15-sources-checked)).

## 1. Goals

| Goal | Meaning |
|---|---|
| Up to 1080p @ 30 fps | Used **only when both devices and the network can sustain it**. Never forced |
| Audio first | When bandwidth drops, video resolution/frame rate falls (or video pauses) before audio suffers |
| Low latency, fast setup | Caller pre-connects while ringing; target setup times in [09](09-call-quality-test-plan.md) |
| Recovery | Survives Wi-Fi ↔ mobile switches and short outages without user action |
| Clean exit | Camera, mic, audio mode, foreground service, LiveKit room all released on every end path |

Voice calls are the same flow with the camera off (no video track published).

## 2. Why an SFU (LiveKit) for a 1:1 app

| Factor | LiveKit SFU on the VPS | Direct P2P WebRTC |
|---|---|---|
| Connectivity | Each phone only needs to reach **one** server with a public IP. Works behind carrier-grade NAT, which is common on mobile data | Fails when both sides are behind restrictive/symmetric NAT; then it needs TURN relay anyway |
| Adaptation | SFU congestion control, simulcast layer selection per receiver, dynacast, pause/resume video under congestion | Only end-to-end bandwidth estimation |
| Reconnection | SDK + server handle ICE restart and session resume | Must be built by hand |
| Latency | Extra hop via the VPS. **If the VPS is far from both users (e.g. in Europe while both users are in India), every packet travels there and back** — often the largest latency factor | Shortest path when a direct route exists |
| Server cost | Uses VPS bandwidth ([03](03-capacity-bandwidth-and-cost.md)) | ~₹0 when direct; relay traffic when not |
| Privacy | Media is decrypted at the SFU (hop-by-hop encryption) | DTLS-SRTP end to end between the phones (unless relayed through TURN, which still cannot decrypt) |

Decision: **LiveKit SFU only in the MVP.** One calling architecture, not two. Direct P2P may be
benchmarked later as a separate experiment; it is not assumed to be better.

Action: confirm the VPS data-centre region. If it is far from both users, measure RTT (test T-RTT) early —
it decides whether the existing VPS is suitable for media.

## 3. Media flow

```
 Phone A                         VPS: LiveKit SFU                         Phone B
 camera+mic ─► encoder ─► SRTP ═══ UDP 7882 (or TCP 7881 / TURN) ══► SFU ══► SRTP ─► decoder ─► screen+speaker
 screen+speaker ◄─ decoder ◄─ SRTP ◄══════════════════════════════════ SFU ◄══ SRTP ◄─ encoder ◄─ camera+mic
```

- Each phone publishes one audio track and (for video calls) one video track with simulcast layers.
- The SFU forwards packets; it does not transcode. It chooses which simulcast layer to forward to the
  receiver based on the receiver's bandwidth and rendered size (adaptive stream).
- Signalling (SDP/ICE/track events) runs over a WebSocket to `wss://rtc.<domain>` through Traefik.
  Media never uses the HTTP proxy.

## 4. Signalling and call state

The app backend owns "who is calling whom". LiveKit owns the media session.

### 4.1 Call state machine (`calls.status`)

```
           ┌──────────── cancel (caller) ───────────► cancelled
           │──────────── decline (callee) ──────────► declined
 ringing ──┼──────────── ring timeout (45 s) ───────► missed
           │──────────── setup error ───────────────► failed
           └── accept ──► accepted ── both joined (webhook) ──► active ── end / room_finished ──► ended
                              └── no join within 30 s ──► failed
```

Only one non-final call may exist per connection (partial unique index). If A and B call each other at
the same moment, the second `POST /calls` returns `409 CALL_IN_PROGRESS` with the existing call ID;
the second caller's app switches to showing that call as incoming.

### 4.2 Sequence

```
A app                 Backend                         LiveKit                 FCM / WS          B app
  │ POST /calls ──────►│ authz: A connected to B          │                       │                 │
  │                    │ createRoom(call_<uuid>,           │                       │                 │
  │                    │   maxParticipants 2) ────────────►│                       │                 │
  │                    │ status=ringing                    │                       │                 │
  │◄── 201 {callId, livekitUrl, token(A)} ─────────────────│                       │                 │
  │ connect + publish ─────────────────────────────────────►│ (A waits alone)       │                 │
  │                    │── call.incoming ─────────────────────────────────────────►│ WS, else FCM ──►│
  │                    │◄──────────────────────────────────────────────────── POST /calls/{id}/accept│
  │                    │ status=accepted ──► 200 {token(B)} ──────────────────────────────────────────►│
  │                    │                                   │◄──────────────────────── connect+publish│
  │                    │◄── webhook participant_joined ────│                       │                 │
  │                    │ status=active; call.active to both│                       │                 │
  │ ════════════════ media ═══════════════════════════════ │ ═════════════════════════════ media ═══ │
  │ POST /calls/{id}/end ►│ deleteRoom ───────────────────►│ disconnects both      │                 │
  │                    │ status=ended; call.ended to both   │                       │                 │
```

Caller pre-connection (joining the room and publishing while ringing) removes connection time from the
callee's perceived setup time. The caller's outgoing video is not sent to anyone until B subscribes.

### 4.3 Auto-answer

**Screen off (2026-11-03, owner request).** The incoming-call watcher and the realtime connection run in
the application scope rather than the screen's lifecycle, so a call is noticed while the screen is off and
the app is open. The activity then turns the screen on and shows over the lock screen
(`setShowWhenLocked`/`setTurnScreenOn`), so the 10 s auto-answer below happens in view, not hidden. Deep
Doze can delay detection. With the app fully closed, the call arrives by push and its full-screen
notification opens the call screen (D-24 as changed on 2026-11-12; needs Firebase, docs/10).


**Implemented (2026-10-29, owner request; this is a private app of at most ten QR-paired people, D-21).**
An incoming call that the person does not pick up is answered by the phone itself after
`AUTO_ANSWER_MS` (10 s), with camera and microphone on. It is not silent: the phone rings for those 10 s (its own ringtone and vibration,
following its sound mode and Do not disturb: `CallRinger` with the app open, the `calls_ringing` notification channel with it closed;
since 2026-12-23, before that there was no ringtone) and the person can decline within them, and once answered the normal
in-call screen is shown (mute, camera, hang-up). The ring timeout that marks a call missed is longer
(`ringSeconds`, 45 s), so auto-answer takes effect first.

## 5. Connectivity: STUN, TURN, UDP, TCP and NAT

The VPS has a public IP, so phones normally connect straight to the SFU. Candidate order, best first:

| Path | Port (proposed) | Notes |
|---|---|---|
| UDP to SFU (UDP mux) | `7882/udp` (`rtc.udp_port`) | Best quality. One UDP port instead of the default `50000–60000` range — easier firewall and Docker setup |
| ICE over TCP to SFU | `7881/tcp` (`rtc.tcp_port`) | Used when UDP is blocked. Works, but packet loss causes head-of-line delay, so quality is worse |
| TURN over UDP (embedded) | `3478/udp` (`turn.udp_port`) | For networks that block the SFU's UDP port but allow 3478 |
| TURN over TLS (embedded) — **phase 2, only if tests require it** | `5349/tcp` (`turn.tls_port`), or `443` via Traefik TCP SNI routing | For networks that allow only HTTPS-like traffic. Needs a TLS certificate for `turn.<domain>` ([16 §8.3](16-deployment-and-operations.md#83-turn)) |

- `rtc.use_external_ip: true` lets LiveKit discover the public IP via STUN; if discovery is wrong, set
  `NODE_IP` / `rtc.node_ip` explicitly.
- **TURN credentials** are generated per participant by LiveKit and delivered through the authenticated
  signalling connection. No static TURN username/password exists in the APK.
- TURN abuse controls (from LiveKit config): `turn.per_user_relay_allocation_limit` (default 12),
  restricted/private peer CIDRs denied by default (`allow_restricted_peer_cidrs` empty), optional `deny_peer_cidrs`.
- `rtc.allow_tcp_fallback` (default true) lets clients fall back to TCP/TURN when UDP is unstable.
- Restrictive mobile networks: test every carrier the users actually use (T-NET tests). Only add the
  TURN/TLS-on-443 work if a real network fails without it.

Full port/firewall table: [16 §7](16-deployment-and-operations.md#7-firewall-and-ports).

## 6. LiveKit tokens and room authorization

Issued by the backend with `livekit-server-sdk` (`AccessToken` + `VideoGrant`).

| Field | Value | Why |
|---|---|---|
| `identity` | The user's UUID (`users.id`) | Stable, not the username; a second join with the same identity replaces the first (reconnect from a new process) |
| `ttl` | 10 minutes | Short window to connect; the SDK default is 6 hours, which is too long |
| `room` | `calls.livekit_room` (e.g. `call_<random uuid>`) | Unguessable, one room per call |
| `roomJoin` | true | |
| `canPublish` / `canSubscribe` | true / true | |
| `canPublishSources` | `[camera, microphone]` | No screen share |
| `canPublishData` | true (since 2026-10-30) | Only for in-call controls ("switch their camera", §10.4). Chat still uses the app backend, never LiveKit data. The room holds two people, and the app ignores every topic but its own |
| `canUpdateOwnMetadata`, `roomCreate`, `roomAdmin`, `hidden` | false | Least privilege |

Rules:
- Tokens are issued only to the caller or callee of that call, and only while the call is `ringing`
  (caller), `accepted` or `active`.
- `room.auto_create: false` in LiveKit config — rooms exist only if the backend created them, so a
  leaked token cannot create new rooms.
- Rooms are created with `maxParticipants: 2`, short `emptyTimeout` and `departureTimeout`.
- `POST /calls/{id}/token` returns a fresh token for re-joining an active call (e.g. after the app process restarted).
- Token expiry vs. long calls: LiveKit is designed to keep connected participants working after the join
  token's expiry by refreshing credentials over the signalling connection — **verify with the pinned
  server/SDK versions**. The app also handles a rejected reconnect by fetching a new token from the backend.

### LiveKit → backend webhooks

LiveKit sends `participant_joined`, `participant_left`, `room_finished` to
`http://backend:3000/internal/livekit/webhook` over the internal Docker network. The backend verifies the
signed `Authorization` header (`WebhookReceiver`) before trusting it. Webhooks drive `active`/`ended`
status and act as a backstop when clients fail to report the end of a call.

## 7. Call lifecycle and cleanup

Every end path runs the same cleanup on the device:

1. `room.disconnect()`; release local tracks (camera, microphone).
2. Telecom call `disconnect()`; stop the foreground service; cancel call notifications.
3. Restore audio mode/routing; release proximity wake lock; clear keep-screen-on.
4. Post the diagnostics summary (best effort, §11).

| End path | Server action |
|---|---|
| User taps End | `POST /calls/{id}/end` → `deleteRoom` → `ended (hangup)` |
| Remote ended | Client receives `call.ended` (WS) and/or LiveKit disconnect |
| Ring timeout | Job sets `missed`, deletes room, notifies both, posts "Missed call" notification to callee |
| Both dropped (crash/network) | LiveKit `departureTimeout` → `room_finished` webhook → `ended (room_finished)` |
| Caller gone while it rings (crash/network) | `room_finished` → `missed`; the other phone gets the `call_end` push and the chat its "Missed call" line (2026-12-23) |
| LiveKit restarted mid-call, or its webhook lost | Every 30 s the server asks LiveKit for its rooms; an active call whose room is gone or empty for 60 s → `ended (room_gone)`. An accepted call with two people in its room becomes active also without the `participant_joined` webhook. Nothing is ended while LiveKit cannot be reached |
| End, Cancel or Decline on a bad network | Microphone, camera and connection close at once; the server is told afterwards, up to four times |
| Network not recovered in 30 s | Client gives up, calls `/end` with reason `network_lost` (if reachable) |
| Backend restart | On startup, calls in `ringing/accepted` older than their timeouts are closed; `active` calls are checked against LiveKit `ListRooms` |

## 8. Adaptive quality policy

**Removed from the screen (2026-10-29, owner request): the sent video is always Auto.** The picker
described next is no longer shown; its code (`setVideoQuality`, `QualityAdvisor`) remains unused.

**User choice during a call (was Implemented, 2026-10-29).** In a video call the "Quality"
button lets the user pick the size they send: Auto (the phone's own pick above), 1080p, 720p, 540p or
360p (data saver). The app recommends one from this call's measured connection (`QualityAdvisor`): the
median WebRTC `availableOutgoingBitrate` of the last five stats samples (≥ 2.5 Mbps → 1080p,
≥ 1.2 → 720p, ≥ 0.6 → 540p, else 360p; by round-trip time alone when no estimate exists), one step lower
with > 5 % loss or > 350 ms RTT. The thresholds are starting values to be tuned from real calls
(docs/09). A change republishes the camera on a fresh track (video pauses briefly; with the camera off it waits
until the camera is turned on). **A fixed size is forced (owner request):** one layer (no simulcast,
so neither the SFU nor the receiver can pick a smaller one), 30 fps, and WebRTC degradation DISABLED,
so the size and frame rate stay and a weak network makes the picture blockier instead. **Auto** keeps
simulcast with LiveKit's camera default (keep 30 fps, lower the size), with all lower layers at 30 fps
(360p/540p, or 180p for a 360p top; LiveKit's own 180p/216p presets are 15 fps). An encoder that
cannot keep up (a slow phone at 1080p) can still drop frames.
Congestion control still lowers the picture on its own.

LiveKit Android SDK defaults (checked in source): `adaptiveStream = false`, `dynacast = false`,
simulcast = true, video codec VP8, capture 720p, audio 48 kbps with DTX and RED.

Proposed configuration:

| Setting | Proposed value | Reason |
|---|---|---|
| `RoomOptions.adaptiveStream` | **true** | Receive only the resolution actually rendered (e.g. smaller in picture-in-picture) |
| `RoomOptions.dynacast` | **true** | Sender stops encoding layers nobody watches — saves uplink, CPU and battery |
| Capture | 1080p30 on devices that pass a capability check; otherwise 720p30 | Do not hard-code 1080p |
| Simulcast layers | Default (`H180`, `H360`) + top layer; benchmark `H360`+`H720` as an alternative for 1:1 | Lets the SFU drop to a lower layer instantly when the receiver's network weakens |
| Degradation preference | Benchmark `MAINTAIN_FRAMERATE` vs `BALANCED` | For faces, smoother motion at lower resolution usually looks better than sharp, stuttering video |
| Codec | Benchmark VP8 (default) vs H.264 (hardware encoders common on Android) vs VP9 SVC. Pick one for MVP | Battery/thermal and quality differ by device |
| Server cap | `call.max_video_quality` from Admin settings, returned with the token | Emergency bandwidth control |
| Data saver (user setting) | On mobile data: cap at 540p (or 360p) | Mobile data cost ([03](03-capacity-bandwidth-and-cost.md#per-phone-mobile-data)) |
| Audio | Opus, DTX + RED on (SDK defaults), echo cancellation / noise suppression / AGC on | Clear speech under loss |
| Congestion | LiveKit `congestion_control.enabled: true`, `allow_pause: true` (defaults) | Under heavy congestion the SFU pauses video before audio fails |

When bandwidth is insufficient the order of degradation is: lower video layer → lower frame rate →
video paused (UI shows "Video paused — poor connection") → audio continues. Audio is never deliberately
dropped to keep video.

### Highest size from the Admin Console (2026-11-03, owner decision)

Auto sends what the phone can do (1080p/720p/540p as above) but never more than the Admin Console setting
`call.max_video_quality` ("Highest video size the apps send in Auto", **720p by default** since 2026-11-03: at 1080p
the phone encodes three simulcast copies and a call showed the encoder CPU-limited while the receiver got 540p).
The server sends it with each join (`maxVideoQuality`); the app applies it before the camera starts, so a change
takes effect from the next call, without an app update.

### Bitrates and degradation (2026-11-03, owner request)

Encodings use LiveKit's 16:9 sizes at 30 fps with higher ceilings: 360p 0.7, 540p 1.3, 720p 2.5, 1080p 4 Mbps
(LiveKit: 0.45 / 0.8 / 1.7 / 3). In Auto, WebRTC degradation is `MAINTAIN_FRAMERATE` since 2026-11-12 (owner: do not fall below 25 fps quickly; it was `BALANCED` from 2026-11-03), so a weak network shrinks the picture before it slows it, and the simulcast ladder always reaches down to 180p at 30 fps / 0.2 Mbps (180p + 360p at 0.45 Mbps under 540p, 720p and 1080p; before: 360p + 540p). A forced size stays `DISABLED`. **Since 2026-11-23 (owner: "video call mein … higher framerate", "agar network slow hai toh 360p and 30 pr dedo", "network ke according quality better ho jaye"):** (1) sizes up to 720p are captured and encoded at **60 fps** when a camera of the phone reports a 60 fps auto-exposure range and 1280×720 at ≥ 60 fps, and the phone is neither power saving nor warm (thermal ≥ moderate); the ceilings are then 1.4× (360p 1.0, 540p 1.8, 720p 3.5 Mbps); 1080p and the lower simulcast layers stay at 30 fps. (2) In Auto, when LiveKit rates the phone's own connection poor or lost for about 4 s, the camera is republished at **360p, 30 fps** (0.7 Mbps, 180p layer below); after about 12 s of good or excellent it goes back to the phone's own size and frame rate. A size the user picked is never changed by this. **Requires verification on real phones** (CPU, heat, the 60 fps actually delivered). No frame rate can be guaranteed on a very poor connection. A call
measured on 2026-11-03 had RTT 227 ms between India and the then EU-hosted LiveKit. The server is in Mumbai now (owner, 2026-12-24); the RTT
from there is still to be read from a call (Admin Console → Calls, `rttMsAvg`).

### One sharp copy (owner 2026-12-24: "saaf video")

- **One copy instead of three.** In a call of two the server always passed on the 720p copy, while the 180p and 360p copies took about
  0.5 Mbps of the upload from it (41 % of the data in a local LiveKit call between two browsers with the app's settings). The app now
  publishes one stream (VP8, no simulcast); its ceiling is 3 Mbps at 720p30 (`VideoQualityPolicy.maxBitrate`). WebRTC still shrinks the picture
  itself when the upload falls.
- **30 fps, 60 only on a fast upload.** 60 fps starts after 20 s of a good link with at least 5 Mbps to spare and stops within 4 s when it
  falls below 4.3 Mbps, gets lossy or the phone cannot keep up (`LinkAdvice.smooth`); each time in a row it waits longer.
- **A weak receiver asks for less.** Topic `vaultchat.video_max`, payload `720`, `540`, `360`, `180` or `0` (no limit), reliable, repeated every 10 s while a limit
  holds. The sender scales the encoder down (`SentVideo`), the camera is not touched. Also used while the call is minimised (360p). An older
  app does not ask: on a weak network it gets the full picture or none, so both phones should be updated. An older sender still sends three
  copies and is limited through the height the view reports, as before.
- **Measured (2026-12-24, computer only):** ffmpeg/libvpx realtime at the bitrate left for the shown picture, WebRTC's `ConferenceMotion` clip
  (720p50), SSIM in dB: 1 Mbps upload 11.0 → 12.3, 2 Mbps 12.5 → 13.6, 4 Mbps 13.8 → 14.6. VP9 would give another 0.3-0.4 dB but its hardware
  encoders on Android need a test on the phones first (**Open**). **Not yet seen on real phones.**

### Fewer stops (owner 2026-12-24)

- **Measured** in two calls between the owner's phones: 5 to 11 picture stops a minute with 0-0.7 % loss and single delays of up to 951 ms; also at 360p,
  so size alone is not the cause. Where the bursts come from (mobile network or the way to the server) is **open**.
- **Buffer:** the backend creates rooms of video calls with `min_playout_delay` 100 and `max_playout_delay` 200 ms (`VIDEO_BUFFER_MS`). livekit-server v1.13.7
  aims at ten times the jitter within them (`pkg/sfu/playoutdelay.go`, read 2026-12-24). It hides short bursts, not a delay of half a second or more.
- **Steps:** a picture above 720p goes down to 720p before 360p and comes back up the same way; after the second time it stays at 720p for the call
  (`LinkPolicy`). An older app does not know `720` and sends its full size.

### Sharper, brighter picture (owner 2026-12-28: "sharpness nahi hai, dhundhli, andhera ya rang feeke")

- **Small only when it helps.** Until now a single picture stop or uneven arrival (jitter) in two samples in a row was enough for 360p, and coming back
  took up to minutes. With 5 stops a minute at random, a simulated 10 minute call spent 62 % of its time at 360p or less, with 11 stops 93 %. Now
  only loss (3 % or more) or a round trip of 350 ms or more (`LinkReading.crowded`) makes a picture of 720p smaller, in steps 540p, 360p and, when really
  bad, 180p; the longest wait before the next step up is 1 min instead of 3. Above 720p any trouble still gives 720p. The video also stops
  altogether only for those reasons. **Risk:** if small pictures did prevent some stops, there are more of them now; compare `videoFreezes`.
- **Sharpened on the screen.** `SharpDrawer` draws call video with contrast adaptive sharpening and 10 % more colour, on the graphics chip of the phone
  that shows it. Phones with little memory get the colour only. Measured (computer, `ConferenceMotion`, libvpx realtime, SSIM against the source):
  360p 0.893 → 0.898, 540p 0.934 → 0.937, with edges 10-19 % stronger. At full size it moves away from the source (0.952 → 0.948 at the weakest
  strength tried), so a picture that is not enlarged gets less, and one shown smaller none.
- **Light by itself.** `AutoLight` measures the middle of the camera's picture twice a second and brightens a dark one slowly (full lift after about 8 s),
  with stronger colours. A bright one is untouched. Paused with night mode when the phone cannot keep up. Night mode is the full lift at once.

**Since 2026-12-23 (audit fixes):** Video that was
paused for a weak connection comes back after 20 s, then 1 min, then 3 min of a good one, if it keeps failing. A phone with little memory
sends 30 fps, and one that gets warm during a call goes to 30 fps for the rest of it. With background blur on, a busy or hot phone sends
360p; the blur itself never stops on its own, and a frame that cannot be blurred is not sent.

### Switching the camera (owner 2026-12-30: "camera switch krne pr camera band ho rha")

- **Closing waits, opening needs the main thread.** WebRTC's `stopCapture()` waits until a camera that is still opening has opened, and LiveKit's CameraX camera
  (`CameraXSession`, SDK 2.29.1) opens on the main thread. Called there, both waited for ever. Every close now runs off the main thread (`stopCamera`,
  `leaveRoom`).
- **One after the other.** `CameraXSession` closes a moment later, and then with `unbindAll()`, which takes every open camera of the app with it. A new camera is
  opened only after the old one reported that it is closed (`CameraWatch.awaitClosed`, at most 1.5 s).
- **A camera without a picture** within 5 s is opened again, then once on Camera2; after that the call goes on by voice and says so.

### Noise filter (RNNoise): removed on 2026-12-23

Built on 2026-10-29 and switched off the same week, when calls stopped connecting with it; WebRTC's own noise suppression stays on. The code
is in the Git history (before the audit fixes) if the owner wants it back.

### Device capability check (1080p eligibility)

1080p capture is allowed only if: the camera reports a 1920×1080 output at ≥ 30 fps; a hardware encoder
for the chosen codec supports 1080p30; the thermal status is below `MODERATE`; the device is not in power
saver mode. The result is cached per app version and re-evaluated when thermal status changes.

## 9. Network recovery

- **The other phone changes networks (2026-12-23):** LiveKit then reports it as gone and back within seconds. The app waits 15 s for it
  ("Waiting for … to come back") instead of ending the call; a real hang-up is told by the server and still ends it at once.
- **No camera (2026-12-23):** if it cannot be opened (no permission, another app holds it) the call goes on by voice and says so.
- **An ordinary phone call (2026-12-23, Android 12+):** while one is on, this call is on hold: nothing is sent or heard, and afterwards the
  microphone and camera are as they were (`PhoneCallWatcher`, read from the audio mode, no phone permission).
- The LiveKit SDK handles transient failures: it first attempts a quick resume (ICE restart), then a full
  reconnect. The app listens for `RoomEvent.Reconnecting` / `Reconnected` / `Disconnected`.
- UI: a "Reconnecting…" banner on the call screen; video freezes on the last frame; audio resumes automatically.
- Wi-Fi ↔ mobile handover: the app also registers a `ConnectivityManager.NetworkCallback`; on a default-network
  change during a call it logs the event for diagnostics (the SDK performs the ICE restart).
- Give-up rule: if not reconnected within 30 s, end the call with reason `network_lost` and offer "Call again".
- The app WebSocket and LiveKit connection are independent; losing the app socket does not end a call.

## 10. Android integration

### 10.1 Permissions

| Permission | When | If denied |
|---|---|---|
| `RECORD_AUDIO` (runtime) | First call | Calls cannot start; explain why; link to app settings if permanently denied |
| `CAMERA` (runtime) | First video call | Offer voice call instead; camera button disabled with explanation |
| `POST_NOTIFICATIONS` (runtime, Android 13+) | After login | Incoming calls will not ring when app is closed; persistent warning in Settings |
| `BLUETOOTH_CONNECT` (runtime, Android 12+) | Once, on the call screen after the microphone (**Implemented 2026-11-26**; was missing from the manifest until then, so earbuds were not used) | Bluetooth audio routing unavailable |
| `MANAGE_OWN_CALLS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_PHONE_CALL`, `FOREGROUND_SERVICE_CAMERA`, `FOREGROUND_SERVICE_MICROPHONE` | Manifest only | — |
| `USE_FULL_SCREEN_INTENT` | Manifest; on Android 14+ check `NotificationManager.canUseFullScreenIntent()` | Ask the user to enable it via `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`; otherwise incoming calls show as a heads-up notification only |
| `WAKE_LOCK` | Manifest | Proximity screen-off in voice calls |

Permissions are requested at the moment they are needed, with a one-line explanation first.

### 10.2 System call integration (androidx `core-telecom`)

- `CallsManager.registerAppWithTelecom(CAPABILITY_BASELINE or CAPABILITY_SUPPORTS_VIDEO_CALLING)`.
- Each call is added with `addCall(...)`; callbacks handle answer/disconnect/hold from the notification,
  Bluetooth headsets, and watches.
- A `NotificationCompat.CallStyle` notification must be posted within 5 s of adding the call.
- The call runs in a foreground service with `foregroundServiceType="phoneCall|camera|microphone"`.
- Android 14+: camera and microphone foreground services **cannot be started from the background**. The
  "Answer" action must bring an activity to the foreground (full-screen intent / activity launch) before
  starting camera/mic capture.
- Audio routing (earpiece, speaker, Bluetooth, wired) uses the Telecom call endpoints. Google's guidance is
  not to mix Telecom with `AudioManager.setCommunicationDevice`/`startBluetoothSco`.
  **Integration risk:** the LiveKit SDK has its own audio-switching logic; how it should defer to
  core-telecom must be proven in spike S-2 ([18](18-roadmap.md)).
- Incoming GSM/VoIP call during our call: Telecom `onSetCallInactive` → mute mic and pause video; on
  resume → unmute (if it was unmuted) and resume video.

**Implemented, off by default, not yet tested on a phone (2026-10-26).** Build with
`vaultchat.systemCalls=true` to switch it on. What exists:

- `SystemCallSync` (domain, JVM-tested) follows the call state: it adds the call to the system when it
  starts ringing, answers it (incoming) or sets it active (outgoing) when it connects, passes speaker
  changes on, and disconnects it with a matching cause when the call ends. Answer and end from the
  system (headset, car, watch) become the app's own accept/decline/hang-up. If the system refuses the
  call, the call goes on in the app as before.
- Hold from the system mutes the microphone; resuming unmutes only if the hold muted it. Video is not
  paused yet.
- Audio: LiveKit's own handler (`AudioSwitchHandler`) routes audio until the system call is registered,
  then stops, and the speaker button uses Telecom endpoints (a connected headset is left alone). This
  is the S-2 question: it compiles, but whether it routes correctly on both phones is unknown.
- Android draws no call screen for self-managed calls; the app's call screen and notifications stay.
- Not done: the call is added only while the app's call screen is open, so with the app closed a
  headset cannot answer before the screen opens; the 5-second CallStyle notification rule is not
  checked for calls added while the app is in the foreground; the foreground service keeps the
  `microphone|camera` types (no `phoneCall`).

### 10.3 Backgrounding

- Back during a running call makes it small (it used to hang up); while it only rings, Back calls it off. The running-call notification has
  an **End call** button.
- Voice call: continues in the background via the foreground service.
- Video call (**Implemented**, owner 2026-12-28): when the user leaves the app (Home, Recents, another app) the call goes on in a small window,
  Android's picture-in-picture (`CallWindow`). Video goes on both ways, the foreground service keeps the camera. From Android 12 on the system opens the
  window itself (`setAutoEnterEnabled`), before that `onUserLeaveHint` does, but not when the app opens something itself, such as the gallery.
  Not for voice calls or a call that still rings, and not on phones without the feature or where the user switched it off: the call goes on as before.
- **What the window shows:** Android shrinks the whole activity, so `CallWindowHost` shows only the other person's picture (or initial) and leaves the
  app's screens out: they are not drawn. With the call small inside the app it already covers the chat when the app is left, because
  Android shrinks what is on the screen before it tells the app. For the screens the small window counts as leaving the app (`HeldLifecycle`): the chats lock (D-36), messages
  do not count as seen, the presence lease of the chat is not renewed and new messages are notified.
- **Buttons:** mute and end. ✕ closes the window and the call goes on, with "End call" in the notification. Enlarging it opens the call screen, also when the
  call was small inside the app. When the call ends, the window says so for about a second and goes away. The other phone is asked for 360p meanwhile.
- The app never captures camera or microphone outside an active call. Capture starts only after the
  user starts or accepts a call and stops in cleanup. There is no recording of calls.

### 10.4 Camera switching and controls

Controls: mute/unmute mic, camera on/off, switch front/back, speaker/earpiece/Bluetooth picker, end call. **Implemented
2026-11-26 (owner: "bluetooth earbud on phone call and video call"):** with earbuds or a wired headset connected the
speaker button shows where the call is heard (the earbuds' name, "Phone" or "Speaker") and opens a picker; the call
moves to earbuds on its own when they connect (LiveKit's audio switch prefers Bluetooth, then wired, then earpiece).
Without them it toggles the loudspeaker as before.
Camera switch flips front ↔ back by publishing a fresh camera track facing the other way and unpublishing the old one (`republishCamera`, the same path the quality change used), since 2026-10-30. Two earlier ways failed on the owner's phones: the SDK's `switchCamera()` handed the switch to the Camera2 capturer, which failed silently (it only logs "switching camera failed"; v120-v122), and `LocalVideoTrack.restartTrack` closed the app (v123). A turned-off camera is never flipped, because a new track would switch it on. One flip at a time. The self-view is mirrored only for the front camera.

The **Switch** button opens a menu with two choices: switch this phone's own camera, or flip **the other** person's camera during a video call ("Switch their camera";
owner request 2026-10-29, **Implemented**). It only flips an already-shared camera front/back — it
cannot turn a camera on — and it is not covert: the other phone shows "<name> switched your camera".
It is sent over a LiveKit reliable data message on the `vaultchat.switch_camera` topic; the receiving
phone flips its own camera and the sender sees "Switched <name>'s camera".

**Zoom** (owner request 2026-11-03, **Implemented**, to be confirmed on the phones):
- *Screen zoom*: pinch the big picture to enlarge it (up to 5x), drag to move it, double-tap to go back
  to 1x. It changes only what this phone shows.
- *Camera zoom*: the "Zoom" button opens a menu for this phone's camera and for the other person's,
  each at 1x / 1.5x / 2x / 3x. It zooms the video that is sent, so both phones see it. It is digital:
  each frame's middle is cropped and enlarged before encoding (`ZoomVideoProcessor`), because LiveKit
  exposes no camera zoom, so above 1x the picture is softer. Like the camera switch it is not covert:
  the zoomed person sees "<name> zoomed your camera to 2x". Messages use the `vaultchat.camera_zoom`
  data topic: `set:<zoom>` asks the receiver to zoom, `is:<zoom>` reports the sender's own level.

When the other person is muted the screen says "<name> is muted" (**Implemented** 2026-10-29). It follows
the LiveKit server's view of their microphone (published and not muted), so it also confirms a mute
reached the server.

## 10a. Walkie-talkie (D-26, 2026-11-12, **Implemented**, not yet tried on the phones)

A third kind of call, `talk`: live one-way audio of at most 10 s, never recorded or stored.

- **Speaking:** the mic button in a chat opens a small dialog. The app starts a `talk` call and joins the
  room with the microphone on. It shows "Reaching <name>'s phone…" until the other phone has joined, then
  "Speak now · 10 s" counting down; it ends at 0, on Stop, or when the dialog is closed (`TalkSender`).
  If the other phone does not join within 22 s nothing is sent.
- **Listening:** the other phone learns of it from the live signal or the 3 s poll (app open, screen on
  or off) or from the FCM `talk` push (app closed). `TalkPlayer` accepts the call, joins with a
  listen-only token (the server refuses any publishing), plays it on the loudspeaker as call audio, which
  a silenced ringer does not mute, at 80 % call volume or more (put back afterwards), and leaves when the
  speaker is done or after 25 s. `TalkPlaybackService` (foreground, `mediaPlayback`) keeps the app alive
  meanwhile. No call screen, no ringing, nothing to tap.
- **Limits on the server:** 25 s to be accepted, then ended 10 s (plus 8 s to connect) after the accept.
  A person already in a call is busy.
- Not possible: a phone that is switched off, has no internet, or (app closed) has no Firebase push.

## 11. Call statistics and diagnostics

Collected in memory during the call (every 2 s from WebRTC stats via the SDK) and summarised at the end.

| Metric | Source (WebRTC stats) |
|---|---|
| Connection path | Selected candidate pair: `host`/`srflx`/`relay`, `udp`/`tcp` |
| RTT | `currentRoundTripTime` on the candidate pair / `remote-inbound-rtp` |
| Jitter | `inbound-rtp.jitter` (audio and video) |
| Packet loss | `packetsLost` / `packetsReceived` deltas |
| Bitrate | `bytesSent` / `bytesReceived` deltas |
| Resolution / FPS | `frameWidth`, `frameHeight`, `framesPerSecond` (outbound and inbound) |
| Why quality was limited | `outbound-rtp.qualityLimitationReason` (`bandwidth`, `cpu`, `none`) |
| Video freezes | `freezeCount`, `totalFreezesDuration` |
| Audio interruptions | `concealedSamples`, `concealmentEvents`, `insertedSamplesForDeceleration` |
| Connection quality | LiveKit `ConnectionQuality` events |
| Reconnects | Count and duration of `Reconnecting` → `Reconnected` |
| Device | Thermal status changes, battery % start/end, network type changes |

At call end the app posts a summary (min/avg/max, not raw time series) to `POST /calls/{id}/diagnostics`.
No media, no IP addresses, no location. A hidden "debug overlay" shows live values during testing.

**Implemented** (except the debug overlay, connection-quality events and device/battery fields):
`WebRtcStats` + `CallStatsAggregator` (plain Kotlin, JVM-tested) and `LiveKitMediaSession.stats()`, which
reads `Room.getPublisherRTCStats` / `getSubscriberRTCStats` (API names checked in the livekit-android
2.29.1 sources). Summary keys: `rttMsMin/Avg/Max`, `jitterMsAvg/Max`, `lossPct`, `sendKbpsAvg`,
`recvKbpsAvg`, `sendResMax`, `recvResMax`, `sendFpsAvg`, `recvFpsAvg`, `qualityLimitedPct`,
`qualityLimitation`, `videoFreezes`, `videoFreezeSec`, `recvSizeChanges`, `recvSizeMid` (the usual short side), `recvSmallPct` (share of samples below 540), `encoder`, `audioConcealmentEvents`, `path`, `statsSamples`.

## 12. Battery and thermal

- Use hardware encoders where available; verify with the codec benchmark.
- Listen to `PowerManager.addThermalStatusListener` (API 29+):
  `MODERATE` → cap at 720p; `SEVERE` → cap at 540p/15 fps; `CRITICAL` → suggest turning video off.
- Keep the screen on only during video calls; use the proximity sensor to turn the screen off in voice calls
  held to the ear.
- Stop all capture immediately at call end; verify no camera/mic indicator remains (test T-CLEAN).

## 13. LiveKit server configuration (proposed values)

Keys verified against `livekit/livekit` `config-sample.yaml` (2026-10-24):

```yaml
port: 7880                      # signalling + RoomService API (behind Traefik TLS)
rtc:
  tcp_port: 7881
  udp_port: 7882                # UDP mux; do not set port_range_start/end with this
  use_external_ip: true
  # allow_tcp_fallback: true    # default
turn:
  enabled: true
  domain: turn.<domain>
  udp_port: 3478
  tls_port: 5349                # only opened in the firewall if TURN/TLS is enabled (see doc 16 §8.3)
  # cert via LIVEKIT_TURN_CERT / LIVEKIT_TURN_KEY env vars, or external_tls behind a TCP TLS terminator.
  # Verify whether the pinned version needs a certificate even when only TURN/UDP is used.
room:
  auto_create: false
  max_participants: 2
  empty_timeout: 60
  departure_timeout: 20
webhook:
  api_key: <livekit-api-key>    # placeholder; must match one of `keys`
  urls:
    - http://backend:3000/internal/livekit/webhook
logging:
  level: info
# keys: supplied via LIVEKIT_KEYS env var ("<key>: <secret>"), never committed
# redis: not configured — single node does not need it
```

## 14. Costs

Bandwidth per call and monthly hours: [03-capacity-bandwidth-and-cost.md](03-capacity-bandwidth-and-cost.md).

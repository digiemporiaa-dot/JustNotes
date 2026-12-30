# Changelog

Versions of the Android app (`versionName`) and the backend (`package.json`). The in-app update number
(`versionCode`, "v170" and so on) still goes up with every build sent to the phones.

## Unreleased

### Games
- **Arrow Duel, open ground:** the tower between the two archers is gone; nothing stops an arrow there. Both phones need this update.
- **Better graphics in both games:** stone, rock, wood and soil with real relief, their own shine and shaded corners; heaped clouds; light and reflections
  that come from the sky itself; tuned colours.
- **Smoother:** Arrow Duel and Jet Duel are made for a steady 60 frames a second. They look the same but are much lighter to draw, and on a phone that
  still cannot keep up the picture gets a little less sharp instead of stuttering.

### Reminders
- **EMI reminders stay:** the water reminder no longer takes an unread EMI reminder away.
- **After a restart** a medicine you missed rings with the alarm sound; on Android 15 and later the app could close instead.

### Medicine
- **After a restart** the reminder is now as loud as any other, also when the phone's alarm volume is low; the volume goes back afterwards.
- **Deleting a medicine** while it rings also takes its notification away.

### Alarm
- **Always heard:** if Android refuses to start the alarm's sound, its notification rings instead, and later alarms are no longer skipped.

### Loans
- **Taking back an EMI** no longer deletes an expense you typed yourself.

### Snaps
- **A broken download can be repeated** for a few minutes; before, the snap was lost.

### Chat
- **Back closes the search** in the chat list instead of leaving the chats.
- **Written while older messages disappear:** a new message is now sent by itself instead of coming back to the input box.
- **"New message" after hours offline:** the notification now waits 24 hours for a phone that is off, not one.
- **Unsent messages stay:** a message that could not be sent is still there after the app was in the background for more than a minute.

### Notes
- **Nothing gets lost without internet:** what you write is saved on the phone at once and sent later by itself; your own notes open without
  a connection too.

### Games
- **Jet Duel is now 3D:** an evening valley with a lake, floating rocks, trees and lanterns, troopers with real armour, jetpack flames and
  smoke, glowing bullets, sparks and shadows. Same map, controls and rules. Older phones keep the 2D picture.
- **Clearer fights in both games:** the picture jolts when you are hit and glows red at the edges, also while your health is low. Jet Duel shows
  dots where your gun points.
- **Arrow Duel looks new:** a bright day with a river, pines and a castle, and archers with real faces, ponytails, wrist wraps and wooden bows
  (yours in green, the other in red). Each tower has its archer's banner, a flag on the middle tower shows the wind, and bombs and glowing
  arrows light up what is near. The archer facing left is no longer drawn inside out.

### Calls
- **Switching the camera:** the camera no longer goes off, and the app no longer freezes, when you switch twice quickly, turn the camera off or end the call
  while a camera is just opening. A camera that opens without a picture is opened again by itself.
- **The call outside the app:** press Home or open another app during a video call and the other person stays in a small window, as in WhatsApp, with
  buttons to mute and to end. A tap and the enlarge button bring the call back; ✕ hides the picture and the call goes on. The window shows only the call, and
  the chats lock as whenever you leave the app.
- **Call over while the app was closed:** its notification goes away at once, and alarms no longer think you are still on a call.
- **Sharper picture:** the other person's video no longer turns small and blurred because of a short stop, only when the network really carries too little,
  and it comes back faster. It is also sharpened a little on your screen. Both phones need this update.
- **Brighter in the dark:** a dark camera picture is brightened by itself, with stronger colours; night mode still gives the most.
- **Fewer picture stops:** video is held back by 0.1 to 0.2 seconds, so short hiccups of the network do not show. Needs the new server.
- **Steadier picture:** the size changes in steps, and stays at 720p when 1080p was too much twice in a call.
- **End means end:** the microphone and camera stop the moment you tap End, also on a bad network, and a call you cancel right away no longer
  rings.
- **No more endless "busy"** after the server restarted during a call, and the phone stops ringing when the caller's phone went off.
- **Sharper video:** the phone sends one picture instead of three, so all the data goes into the one that is seen; 30 fps, and 60 only on a
  fast network. If the other person's network is weak, their phone asks for a smaller picture. Both phones need this update.
- **A frozen camera** starts again by itself.
- **It rings:** an incoming call plays the phone's own ringtone and vibrates.
- **Changing from Wi-Fi to mobile data** no longer ends the call for the other person.
- **No camera? The call goes on by voice** and says so.
- **Background blur stays on** until you turn it off, also on a hot phone and after coming back from the small picture.
- **Back makes a call small** instead of ending it, and its notification has an End call button.
- **An ordinary phone call** puts the video call on hold (Android 12 and later).
- **Steadier on a weak network:** the video no longer goes off and on every half minute.
- **Chat during a call:** a Chat button opens the chat while the call continues in the small picture.
- **Bluetooth earbuds:** voice and video calls play through connected earbuds; the speaker button lets you choose
  earbuds, phone or speaker.
- **Follows the network:** a smaller picture on a slow network, the full one again when it is good.

### Updates
- **Much smaller:** the app is about a quarter of its size.
- **On the notes screen too:** the Update banner now also shows where the app opens, not only above the chats.
- **Clearer update errors:** a failed in-app update now says why (Samsung Auto Blocker, free space, download, …), and
  Retry always fetches the latest build.

### Water and medicine
- **Water:** set a daily goal and get reminded; a 3D body fills up with every glass.
- **Medicine:** the 3D body heals as you take each dose.
- **Spoken reminders:** at each time the phone says your name and "it's water time" or "it's medicine time" at full volume until you answer.
- The people you are connected with can see your day, and you theirs.
- **For someone else:** set water or medicine reminders for a person you are connected with. They are said aloud on their phone, and only the two of you see them.

### AI
- **Local AI:** the administrator can choose the app's own AI server for saving tips and the loan plan; the entries then go to no
  company. The app now waits up to 5 minutes for an answer.

### Alarm clock
- **Clock alarms:** wake up to birds, bells and a 3D sunrise. Shake the phone or solve three sums to raise the sun; only then does
  the alarm stop. The people you are connected with can see your alarms.

### Loans and EMIs
- **Debt free by when:** add your loans with EMI, date and tenure and see the month you will be debt free, and how much sooner with a
  little extra. Only you see it.
- **EMI reminders** the day before and on the day. On its day the EMI goes into that month's Finance expenses
  by itself.
- **AI plan:** tap for steps to finish your loans sooner, made from your own income, expenses and EMIs.

### Finance
- **A 3D money tree:** it grows, turns greener and fills with gold coins the more of the month is saved. Income drops coins in, expenses
  take them out, and it dries and sheds leaves when more is spent than came in.
- **Your month:** income on one side, expenses on the other, the balance from last month and what is left; a score out of 100, a saving goal, where the money
  went and the last six months.
- **Expected:** a second tab shows the EMIs still to come this month and what next month will probably cost. Only you see it.
- **AI saving tips:** one tap sends the month to the AI company the administrator chose and brings back tips.
- The people you are connected with can see your months, and you theirs.

### Just Notes
- **Live notes:** new notes and lines from others appear at once.
- **Quick hide:** put the phone screen-down on the chats and the app goes back to the notes.
- **Checklists:** a new "New checklist" button and a checklist switch in a note, with tick boxes, like a shopping list.
- **Avatars on the Map and in calls.**
- **After a password reset:** the app no longer asks for the temporary password a second time; only the new one.
- **Change password:** tap your avatar at the top of the chats, then "Change password". A forgotten password is still
  reset by the administrator.
- **New app icon:** a blue notes page with a white pencil and a curling corner, in Deskzo's blue.
- **Avatars:** pick one of 24 built-in avatars (tap your circle at the top of the chats).
- **Nicknames:** give a person a nickname from the chat's ⋮ menu; the chat shows that the name was changed.
- **Lovelier notes:** search, pull to refresh, softer cards with motion, a clearer red delete button that names the
  note before deleting.
- **"New notes added":** a new message or snap is announced as "New notes added", also while the notes are open.
- **Shared notes:** your notes are also shown to the people you are connected with, in green on their phone. They
  can add lines under a note (with their name), but only you can change or delete it.
- **The app is now called Just Notes** and opens on your notes: write notes with a title and text; they are
  saved on their own and kept on the server. Tap the "Just Notes" title to open the chats, Map and camera; Back returns to the
  notes. The app icon is now a notes page instead of the lock. The backend needs a redeploy for the new `notes` table.

### Look (latest)
- **Chat doodles:** the light doodle background is back in chats, like WhatsApp.
- **Green again:** the light Material look now uses the owner's green palette instead of wallpaper colours.
- **Light Material look:** the glass is gone. The app is always light and looks like Google's own messaging app:
  wallpaper colours on Android 12+, plain chat rows, colourful avatars, a "Connect" button, a Material navigation
  bar, grey and colour message bubbles and a Material chat top bar with a ⋮ menu. The camera, snaps and calls stay
  dark. The entries below describe the earlier glass looks of the same day.

### Look
- **Dark glass:** the app is always dark, as in the mockup the owner approved:
  - near-black screens with a faint teal and warm light;
  - glass cards, buttons, chips, the All/Unread switch and the tab bar, with a silver camera button;
  - mint bubbles, badges and send button; dark grey-teal avatars.
- **Chat:** the person's name sits in a glass capsule that opens the chat options; the timer pill is centred
  under it; "Read" is shown as text. The doodle background is gone.
- **Motion:** iOS-like spring animations:
  - the All/Unread glass slides like liquid (tap or drag), and the tab bar glass slides between tabs;
  - buttons and cards bounce when pressed, chats cascade in, and the large title shrinks on scroll;
  - badges pop, the send button grows in, and the reaction picker rises in.
- **Premium finish:**
  - glass with a cut-edge shine, a fine frosted grain and deeper edges;
  - brushed-silver titles, mint with depth and a soft glow;
  - dialogs and menus in neutral glass greys, refined typography.
- **Camera:** a shutter ring with a recording arc, a capture blink, smooth start and flip, a zoom pill, glass
  controls and review actions, and a permission card that opens settings when access is blocked.
- **Map:** a rounded map card on the dark screen (status bar and tab bar readable again), no empty squares while
  zooming, markers that drop in, and a beacon on my marker.
- **Calls:** a glass control dock, spreading rings while waiting, and an Accept button that breathes.
- **Screens** push and pop with a soft spring.

## 0.2.0 — 2026-11-22

The first named release since 0.1.0, collecting the work shipped as builds v154–v173.

**Owner actions for this release:**
- Redeploy the backend if this has not been done since v169. The view-once migration and the busy-call fix both need it.

Nothing listed here has been tried on a real phone unless `docs/IMPLEMENTATION_PLAN.md` says so.

### Chat
- **Reference designs:** chat, login, video call and disappearing-messages screens match the owner's reference designs, in the app's green theme.
- **Disappearing messages (D-30):** Off, 1 min, 5 min, 1 h or 24 h after seen. Either person sets it for both.
- **Emoji effects:** a full-screen effect plays for single emoji (hearts, confetti, fire, and more).
- **Typing:**
  - The typing bubble shows inside the conversation.
  - New messages scroll into view only when you are at the bottom; otherwise a ↓ button shows how many are waiting.
  - Autocorrect is on, and a counter shows how many characters are left near the limit.
  - Typing no longer lags.
- **Message actions:** swipe right to reply, double-tap for ❤️, and tap a quote to jump to the original message.
- **Layout:**
  - Messages sent close together are grouped.
  - Sending and receiving use soft animations.
  - Screens slide when changing.
  - The background is a light doodle pattern with mini doodles.

### Snaps (D-27)
- **Camera:**
  - Pinch to zoom, with sharper photos.
  - Tap to focus; double-tap to flip the camera.
  - Flash on both cameras; the front camera uses a white screen.
  - Night mode.
  - Mute the sound of a video.
- **Before sending:**
  - Save your own snap to the gallery.
  - Add a caption and draw with a pen.
- **Gallery:** pick a photo, or a video of up to 30 s (re-encoded to 720p), and send it as a snap.
- **View once:** the snap is shown a single time, with no replay.

### Calls
- **Light:** the torch on the back camera, a screen glow on the front camera.
- **Night mode for the sent video.**
- **Busy handling:**
  - Only one call or walkie-talkie per person, even when several people call at the same moment.
  - A "Missed call" line appears when you were busy.
  - A clear "They are on another call" message for the caller.

### Map
- Full-screen map with round markers; names show only on tap.
- Chat and call buttons on each marker.
- Panning is smoother.

### Speed and reliability
- **Faster build:** the phones get a non-debuggable "phone" build. It installs over the previous app as an in-app update.
- **Crash card:** it now also reports freezes (ANR) and system kills, with the app's recent errors.
- **Security and code-quality audit fixes:**
  - Oversized snap uploads are cut off.
  - npm advisories are cleared.
  - Heavy snap-editor work runs off the main thread.

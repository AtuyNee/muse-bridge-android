# Muse Bridge (Android)

<p align="center"><img src="docs/assets/readme/hero.png" alt="Muse Bridge logo plate: a bone ring opened on the right, a rail leaving through the gap to an orange edge tab, on a charcoal ticket plate" width="720"></p>

[Bahasa Indonesia](README.id.md)

Muse Bridge is a native Android companion app that bridges an AI agent ("Muse") running on
another machine to your phone. Phone-control sessions get faster and cheaper because the
phone sends compact structured data instead of screenshots, and you can confirm actions with
a single tap.

> **Status: 0.2.5, tested on one real device, still rough.** The core flows (edge tab/rail,
> affirmations, timeline recording, teach/shadow/run, daemon pairing) have been exercised on
> a Xiaomi/MIUI phone (Android 13) across the 0.2.x checkpoints; other flows are covered by
> unit tests only. It is not yet "usable" end to end — see "Not yet" below and
> [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md) for what was actually verified.

## What it looks like

Device screenshots below are from that phone (UI in Indonesian where shown, cropped to remove
the status bar). Orange is the one accent: the primary
action, or the thing waiting for you. Mono micro-labels are state, not decoration.

### Setup (once)

Install the APK, then in **Settings**: pick a language, turn on the accessibility service
(Android will ask; the app cannot switch itself on), allow the apps Muse may see, and pair
the daemon (host/port + token; the token is stored encrypted). Home then shows one readiness
ring and one primary action — setup stays out of the way until it blocks something.

<p align="center"><img src="docs/assets/readme/home-device.webp" alt="Device screenshot (0.2.5): the Lone Trail Tasks home saying 'Needs your answer' with an orange Resume automation action, eight numbered task doors, a recent task, and the 01 Tasks / 02 Library / 03 Settings rail" width="280"></p>

*Home — device screenshot, 0.2.5. Automation is paused and waiting for your answer; the
recent task is a test storyboard from device testing.*

### Edge tab and rail

A small tab sits on a screen edge over the app in front. It never takes keyboard focus and
never covers the screen. Tap it and the rail opens: Capture, Mark, Run, Shadow, Messages,
Hide 5 min, Finish. The header says the honest state (ready, recording, recording paused by
automation, …). Drag the tab to either edge; long-press is the escape menu.

<p align="center"><img src="docs/assets/readme/rail-device.webp" alt="Device screenshot (0.2.4): the rail open over Android Settings with Capture, Mark, Run, Shadow, Messages, Hide 5 min and Finish; the tab is on the left edge here and can sit on either edge" width="320"></p>

*Rail over Settings — device screenshot, 0.2.4. The tab can sit on either edge.*

### Affirmation: one tap, local plan

When Muse needs a decision it sends ready options, each carrying its local action plan,
risk and expiry. One tap runs the plan on the phone at once — no waiting for the agent to
think again. Ignoring or timing out runs nothing. The tab then shows the result strip
(Running / Done / Answered / Not done / Timed out).

<p align="center"><img src="docs/assets/readme/affirmation-device.webp" alt="Device screenshot (0.2.1): an affirmation card asking in Indonesian 'Buka Bluetooth?' (Open Bluetooth?) with an orange executable choice, an answer-only choice, and Not now" width="420"></p>

*Affirmation card — device screenshot, 0.2.1 (Indonesian UI: "Open Bluetooth?").*

### Recording and timeline

Recording is explicit and continuous: allowlisted apps only, gaps where you left the
allowlist or paused, never typed text or passwords. Labels distinguish *Recording*,
*Paused by you*, *Paused by automation* (started while automation is paused: it waits and
captures nothing until you resume automation) and *Accessibility restarting*. Afterwards,
review the timeline, select a range, and turn it into a task, a local repeat option, or a
batch for Muse.

<p align="center"><img src="docs/assets/readme/timeline-device.webp" alt="Device screenshot: timeline review of a 14-event Settings recording with Make task, Make repeat option, Send to Muse, and grouped layout, screen, scroll and tap events" width="320"></p>

*Timeline review — device screenshot (status bar cropped out).*

### Shadow and Run

**Shadow** checks a taught task against the live screen and taps nothing: it reports
*Would act* / *Would wait* with the match score (0.89 ACT above means the step matched well
enough to act). **Run** executes the same steps for real, re-checking conditions before
every action and stopping to ask when the screen does not match.

<p align="center"><img src="docs/assets/readme/shadow-device.webp" alt="Device screenshot (0.2.3): Shadow mode panel saying taps nothing, would-run steps with ACT match scores, Check screen and Cancel" width="520"></p>

*Shadow check — device screenshot, 0.2.3. Nothing was tapped.*

### Diagnosis

Settings keeps an accessibility diagnosis: connects/disconnects with their likely cause
(last 80 transitions, kept across restarts), with **Copy report** and **Clear** above a
short preview you can expand. No screen content, typed text or other apps' names. The
daemon sees the same summary in `status.a11y_diag` (console: `diag`).

<details>
<summary>Release notes (0.2.5 and earlier checkpoints)</summary>

## 0.2.5: honest recording labels, diagnosis actions, branding

- **Recording labels tell the truth.** A recording started (or left running) while automation
  is paused now reads *Paused by automation — not capturing* on Home, Timeline, the rail
  header, the notification and daemon `status` (`recording_reason: "automation_paused"`,
  wire state unchanged), with a clear **Resume automation** action. *Paused by you*,
  *Accessibility restarting*, *Stopping* and *Stopped* are distinct; automation is never
  resumed automatically.
- **Diagnosis actions are reachable.** Copy report / Clear sit above the report text, which
  starts as a short preview (expandable), and refreshing never destroys a text selection.
- **Branding.** Original Lone Trail mark (ring + rail + orange edge tab) as adaptive and
  monochrome launcher icon and notification silhouette; brand sources in
  [docs/assets/brand](docs/assets/brand/README.md), visual guide above.

## 0.2.4: accessibility restarts

Some phones unbind and rebind the accessibility service for a moment while it stays enabled
(MIUI, and Android itself while a tool such as `uiautomator dump` is connected).

- **Recording survives a short restart.** The recording pauses with a visible gap (*accessibility restarting*) and resumes by itself if the service is back within 90 s. It still stops at once when you turn the service off, on emergency stop, at its 10-minute cap, or if the service stays away longer. A recording cut short by the app being killed shows as stopped (*process ended*), never as still running. Typed text and passwords are still never recorded.
- **Rail: no tool disappears.** Capture, Mark, Run and Shadow all fit on the rail. On a short (landscape) screen the less urgent tools sit behind **More (n)**, which opens them. Messages, Hide 5 min and Finish are always visible at the bottom, and long cards scroll instead of pushing buttons off screen.
- **Turned back on in one tap.** When the service is off, Home's fix button opens Muse Bridge's own accessibility page where Android allows it, otherwise the accessibility list. The app cannot switch the service on by itself. After a force stop, Home says that this is what turned it off.
- **Accessibility diagnosis** (Settings): connects, disconnects and their likely cause, kept across restarts (last 80 transitions), with **Copy report** and **Clear**. It never contains screen content, typed text or other apps' names. The daemon gets the same summary in `status.a11y_diag` (console: `diag`).

## 0.2.1: result after a choice

Before 0.2.1, tapping an executable choice closed the rail, and the edge handle could vanish at
once when nothing else was pending, with no sign of what happened. Now, after any choice:

- The rail closes. The tab widens into a small result strip, showing a glyph, a short status word and the choice label.
  - **◌ Running…** while the plan is still running (never a check before it has finished).
  - **✓ Done** when the plan actually ran to the end.
  - **↩ Answered** for an answer-only choice (nothing ran on the phone).
  - **✕ Not done** when the choice was rejected (expired, emergency stop, bad choice) or the plan failed, was blocked, paused, expired or cancelled.
- The strip stays about 8 s (12 s for a failure). After that the handle goes away if no session, recording, option or unread message is left; otherwise it returns to the normal tab.
- **Tap** the strip to open the rail. It shows the full result sentence, up to three earlier results, **Dismiss**, and as always **Hide 5 min** and **Finish**.
- **Finish** and **Hide** win. A result from before Finish never brings the handle back, even if its plan completes later.
- With the keyboard up, the tab stays a 40dp glyph (no strip). It stays non-focusable and has no text input. Over Muse Bridge itself and over system UI it is hidden, as before.
- The handle notification is posted only while a plan is still **running**, not for a short finished result.
- Choices that can be retried (paused, app not allowed, screen changed) keep the note on the option card, as before.
- **Timeout.** An executable ready option (from the daemon `options` command, a Muse message with executable options, or the older `affirm`) that expires without a tap runs **nothing**. The strip then shows **✕ Timed out** for about 12 s. Answer-only questions, options you dismissed with *Not now*, and local repeat options expire silently. An option that arrived before **Finish** or an emergency stop never brings the handle back when it expires later. A choice that is already running is never reported as timed out.
- **Finish needs two taps.** In the rail, the first tap on **Finish** changes it to **Tap again to finish**, and a second tap within 3 s ends the session. Taps in the first 0.4 s after the rail opens are ignored. So a stray tap next to the tab cannot end the session.
- **Drag is safer.** While you drag the tab it stays inside the screen (below the status bar, above the gesture area and the keyboard). Releasing anywhere, even on the far side of the screen, snaps it to the nearer edge and saves the position. If the system cancels the touch mid-drag, the tab still snaps and saves. A late long-press timer does not open the escape menu mid-drag. Dragging closes any open rail or menu first. If the result strip expires mid-drag, the tab is not removed until you let go.
- **Pairing form.** In Settings, each field has a visible label above it, not only a hint. **Device label (not secret)** comes before **Pairing token (secret)**, which is set apart below it. The token is always masked, never offered to autofill and not learned by the keyboard. The label is limited to 40 characters. **Save settings** refuses a label that contains the token or looks like one (a long hex or base64-style string): the label field is reset and a message says so. The token value is never logged or shown.

## Redesign checkpoint 0.2.0 (what changed)

- **Lone Trail look**: dark charcoal surfaces, bone text, one orange accent, 1dp lines and 1–2dp corners. Motifs: rail, ring, ticket plate, perforation and stub. Mono type is used only for small uppercase labels. Overlays use a near-opaque charcoal surface with a light edge, so they stay readable over both light and dark apps. Only the design language is used; no third-party art or assets.
- **Slim task home** (`MainActivity`): one readiness word, at most one setup blocker with its fix button, the current work, exactly one primary action, task doors (Record screen, Make steps, Teach Muse, Try without tapping, Run, Messages, Library, Settings) and recent tasks with **Run / Review**. The bottom rail is **01 Tasks · 02 Library · 03 Settings**.
  - **Settings** holds language, the daemon connection, safety, recording opt-ins, the setup checklist, live channel status (re-read every 2 s while the screen is visible, so it is never stale), ADB and Backup.
  - **Library** holds storyboards, recordings, packages, share, local repeat options and every older tool (layout viewer, allowlist, chat, affirmation test). Nothing was removed; it was only moved off the home screen.
- **Edge handle** replaces the full-width session dock.
  - A 40×72dp tab sits on the right edge by default. Drag it to move it; it snaps to the nearest side and stays clear of the bottom gesture area and of the keyboard.
  - It shows a glyph (ready / options / recording / paused / not allowed / unstable) and a badge. New items only pulse the tab; nothing ever opens by itself.
  - **Tap** opens a compact rail: up to 3 ready options, then context actions. **Hide 5 min** and **Finish** are always there. **Long-press** opens a short escape menu (pause/resume, Hide, Finish). The rail collapses after an action or 6–12 s idle.
  - The handle follows the app in front. In an allowed app it offers actions. In an app that is not allowed it is dimmed and offers **Allow this app**, plus pause/stop if a recording is running. Over Muse Bridge itself and over system UI it is hidden.
  - An ongoing notification gives the same escape path from the system: Show / Hide 5 min / Finish / Emergency stop.
  - Overlay windows are **never focusable** and never contain a text field (`OverlayPolicyTest` checks the sources). Typing a message now happens in **ComposeActivity**, a normal screen in its own task, so closing it returns to the app you were in.
  - An accessibility reconnect always builds a fresh, collapsed handle, so a reconnect never leaves a duplicate. After Mark/Save, compose or resume, the app retries showing the handle three times (0.25 / 0.9 / 2.2 s) and writes to the log if it still is not shown.
- **Affirmation-first ready options**: Muse can send a question whose choices carry **precomputed action plans**, a risk level, an expiry and a **screen condition** (app package + a visible text).
  - One tap on the phone re-checks expiry, emergency stop, pause, accessibility, the allowlist and the screen condition, then runs the plan locally, with no new Muse inference. The plan stops at the first failed step. A timeout or "Not now" means nothing runs. Risky, account and payment choices need press-and-hold.
  - The result (`executed` / `failed` / `blocked` / …) goes back to Muse with the reply.
  - The old `affirm` command now appears as a ready option on the handle (badge only). The overlay panel stays as the fallback when accessibility is off, and stays the explicit approval for daemon installs and runs.
- **Timeline recording** (a real but bounded vertical slice): start / pause / resume / stop from the Timeline screen or the handle.
  - Only allowlisted apps are recorded. Muse Bridge itself, system UI and the keyboard are dropped; other apps and pauses become **gaps**.
  - It records taps (with the visible label and bounds), merged scrolls, screen changes and a note that a field was filled. It never records a password or any typed text.
  - Layout snapshots are debounced (500 ms) and deduplicated.
  - Optional **keyframes** are off by default: at most one per 1.5 s, deduplicated by perceptual hash, 120 per recording, stored app-private, and never taken while a password field is on screen.
  - Each recording stops by itself after 10 minutes or 2000 events, and is deleted after 7 days.
  - In **review** you can select a range and then:
    - **Make task**: a storyboard where only taps that had visible text and bounds can act, gated on that text being visible; everything else becomes a *never tap* placeholder.
    - **Make repeat option**: a local ready option shown when the recorded start screen is back.
    - **Send to Muse**: a persistent outbox. A batch counts as delivered only when the daemon acks that it stored it. Frames are sent only with a separate opt-in.
- **When Muse uses tokens**: only when the Muse process reads something you sent (a message, a recording batch) and when it answers. Recording, review, conversion, the queue, ready options, matching and local runs all happen on the phone and use none.

</details>

## Channels

| Channel | What it does |
|---|---|
| **Native layout** | An AccessibilityService turns the on-screen view tree into compact JSON (text, content description, normalized bounds, clickable/editable/scrollable, class name). Password field contents are **never** read. |
| **Storyboard vision** | For canvas, game, cloud-stream or video screens with an empty layout tree. You mark keyframes with a freeform polygon (stored as crop + mask + normalized coordinates, plus an instruction and a confidence threshold), and they are matched against live frames. |
| **ADB fallback** | A guide for Wireless debugging. An external ADB daemon on the agent machine stays the recovery path. The app itself never runs ADB. |

## Features (reachable from Tasks, Library or Settings)

- **Layout viewer**: capture the layout tree of any app (via a floating button) and see exactly what the daemon would receive. You can copy it, or send it to the daemon by hand.
- **Storyboards**: capture a screen (Android 11+) or import a screenshot image, draw a freeform polygon, then choose an instruction (*tap center / wait until appears / wait until gone / never tap / press Back / ask user*), a risk tier, a threshold and the expected text. You can list and delete storyboards.
- **Teach mode**: a transparent overlay records your tap, swipe or hold together with its context (a crop around your finger, the nearest accessibility text, the screen before and after, and the accessibility texts before and after — at most 40 texts × 80 characters each, never password fields), then passes the same gesture to the app underneath. Only allowlisted apps are recorded; in other apps the touch is passed on without capturing anything. The steps chain into a storyboard graph with pre/post conditions, and the time each screen takes to settle is recorded so wait bounds can be learned.
- **Preview sandbox**:
  - a step list showing each step's keyframe and region, captured data, planned action, conditions and score
  - **replay** over the recording: keyframe scores on the recorded frames, plus text conditions and the risky-step text rule checked against the recorded texts (PASS / FAIL per step; older recordings are marked NOT CHECKED)
  - **shadow mode**: draws where it would tap and taps nothing; colour (ColorMatch) steps show their search area, matched / not matched and the pixel fraction
  - **step-by-step** mode: Check, then Approve, for each step
  - manual edits: name, instruction, risk, threshold, text, order, delete, re-mark region
  - **corrections via chat** with the agent, applied as graph patches with **version history and undo**
  - **Run mode (auto)**: runs a whole mode unattended, MaaFramework-style (recognise → act → `next` / `interrupt` / `on_error`). It needs a confirmation first and can be stopped from a floating AUTO RUN panel
  - imported steps marked **UNSUPPORTED** in red, the edges of each step and an *Import report* button
- **Affirmation test**: try the fast-affirmation overlay locally with synthetic options.
- **Chat with agent**: plain chat over the daemon channel.
- **ADB fallback setup**: Wireless debugging steps, recovery commands, and manual status notes.
- **Allowlist & pause**: choose which apps may be read or automated, plus a global pause.
- **Backup / Restore**: export all app data (settings, allowlist, storyboards with templates and frames, teach-mode graphs, version history, installed-package list) to one checksummed zip through the system file picker.
  - Restore validates the format and every checksum, shows a preview, and only then asks **Merge** or **Replace**. A restore never turns the global pause off, and the preview warns if Replace would enable "allow all apps".
  - The pairing token is excluded unless you tick *Include pairing token*; it is then encrypted with your passphrase (PBKDF2 + AES-256-GCM).
- **Share / Import**: export one storyboard as a `.musebridge` package (manifest with name/author/version/license/checksum, the graph and its templates) and share it via the Android share sheet or save it to a file.
  - The export preview lists every text and image; *Strip captured texts* removes on-screen text.
  - Share packages never contain tokens, host settings or recorded full frames.
  - Import from a file or URL shows a preview and needs your approval.
- **Packages (Maa)**: install declarative packages, including **MaaFramework-style pipelines** (pipeline JSON + template images), from a repository or release zip URL (optional expected SHA-256), a local zip or a folder.
  - The install preview shows the checksum status, requested capabilities, target apps (not allowlisted unless you opt in), modes and the import report.
  - Installed packages can be opened in the sandbox or uninstalled.
  - Packages are data only: nothing in a package is ever executed. Format and compatibility: [docs/PACKAGES.md](docs/PACKAGES.md).
- **Emergency stop** (dashboard and notification): pauses, cancels all pending actions, removes overlays, stops the bridge and turns the accessibility service off.
- **Allow daemon screenshots** (dashboard, Safety panel, **off by default**): lets the agent request one downscaled screenshot at a time over the daemon channel. Details and limits are under *Daemon screenshots* below.
- **Language / Bahasa** (top of the dashboard): **English** (default) or **Bahasa Indonesia**. The choice is saved on the phone (not in backups) and applies straight away: the dashboard rebuilds, any other open screen is rebuilt when you return to it, and overlays, the bridge notification and daemon approval prompts use it from then on. No restart needed. All UI text lives in one table (`engine/I18nStrings.kt`, about 620 keys per language); a unit test checks both languages have the same keys and placeholders.

### Daemon screenshots and keyframe waits

- **On-demand screenshot** (`screenshot` → `screenshot_result`): one JPEG, at most 720 px wide (default 540), at most one per second. It is refused unless you turned on *Allow daemon screenshots*, the emergency stop has not been used since you last resumed, automation is not paused, the accessibility service is running, the phone runs Android 11+, the foreground app is allowlisted, and **no password field is in the layout tree**. The gates are checked again after the capture; a frame taken while the screen changed is thrown away. Every request appears in the log. Frames are never streamed.
- **Keyframe waits in daemon plans:** a daemon `wait` can use `keyframe_visible` / `keyframe_gone` by naming the storyboard (`graph`) and step. The phone matches that step's stored keyframe on live frames exactly like an auto run, honouring `min_score` / `max_score`, the timeout and the plan expiry. An unknown storyboard or step, or a step without a keyframe image, is an error, never a silent pass. Frames are only taken while an allowlisted app is in front.

### Fast affirmation

The daemon sends a question with options. Each option carries a **precomputed action plan**.
When you tap an option, the phone runs that plan locally straight away, without waiting for the
agent to think again, and then reports the result. If you ignore it or it times out, nothing
happens.

### Condition-based timing

Nothing is replayed on a clock. Each step waits for something it can observe: a keyframe, a
text, the loading indicator disappearing, or the frame becoming stable. Wait bounds are learned
from observed transition times (p90 × 1.5 + 300 ms, clamped to 0.8–30 s). Actions carry an
expiry, and a watchdog stops and escalates when the screen is unknown. **Lag never causes an
early tap**; it only makes the phone wait longer.

### Similarity engine

Each match is a weighted score: masked visual template 0.55, text 0.20, colour 0.15,
position 0.10. Anything scoring at least **0.40** stays a candidate, so small visual changes
don't throw a match away. Whether an action may run depends on the risk tier: navigation needs
0.65, normal 0.75, and risky needs **0.90 plus matching text**. The engine is pure Kotlin, has no
Android imports, and is unit tested on the JVM.

## Build

Requirements: **JDK 17** and the **Android SDK** with platform 36 (set `ANDROID_HOME` or
`local.properties` → `sdk.dir`).

```sh
./gradlew :app:assembleDebug          # APK in app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # JVM unit tests for the engine
python3 -m unittest -v server/test_bridge_daemon.py
```

**Persistent debug signing (maintainers testing on a real phone).** By default the debug APK is
signed with the build machine's `~/.android/debug.keystore`. If that file is not kept (fresh VM,
container, CI runner), every environment signs with a different key, and Android refuses
`adb install -r` over an installed build (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`); the only way out is
to uninstall, which wipes the app's data. To keep one debug signature, point the build at a
keystore stored at a persistent absolute path **outside the repo**:

```sh
export MUSE_BRIDGE_DEBUG_KEYSTORE=/path/outside/repo/muse-bridge-debug.keystore
# or: ./gradlew -PmuseBridgeDebugKeystore=/path/... :app:assembleDebug
```

Optional overrides (Gradle property / environment variable, defaults are the standard Android debug
values): `museBridgeDebugStorePassword` / `MUSE_BRIDGE_DEBUG_STORE_PASSWORD` (`android`),
`museBridgeDebugKeyAlias` / `MUSE_BRIDGE_DEBUG_KEY_ALIAS` (`androiddebugkey`),
`museBridgeDebugKeyPassword` / `MUSE_BRIDGE_DEBUG_KEY_PASSWORD` (`android`). The Gradle property
wins over the environment variable. The build does not create the keystore; if the path is missing,
signing fails. When unset, the AGP default applies, so CI and contributors need nothing. Never
commit a keystore (`*.keystore` and `*.jks` are git-ignored).

Specs: Kotlin, minSdk 26, compile/target SDK 36, package `io.github.atuynee.musebridge`. The only
dependencies are AndroidX core-ktx (app) and JUnit (tests). There is no Compose, OkHttp, Room or
OpenCV; the UI is built from programmatic Views with one shared flat "Web 1.0 anime" style.

## Daemon

`server/bridge_daemon.py` needs only the Python 3 standard library.

```sh
python3 server/bridge_daemon.py gen-token                     # prints a random token
python3 server/bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token change-me
```

**Session messages:** messages are two-way (phone ↔ daemon ↔ Muse process; no browser). On the phone they appear as a badge on the edge handle and are answered in the Messages screen.

Daemon CLI:

- `bridge_daemon.py msg "…" [--type question|data|choice] [--options a,b] [--wait]`
- `inbox [--wait N]`
- `ack <id>`

Local queueing, delivery, capture, matching and runs use no Muse tokens. Only Muse reading or answering a message uses the Muse account limit. See docs/PROTOCOL.md §9.

**Ready options (affirmation-first):**

```sh
python3 server/bridge_daemon.py options "Open the Wi-Fi page?" \
  --option "Open=taptext:Settings;wait:text:Wi-Fi,4000;taptext:Wi-Fi" --option "Not now" \
  --screen-package com.example.settings --screen-text Settings --timeout 120 --wait
```

`--option LABEL=PLANSPEC` can be repeated, up to 3 choices. Executable options require `--screen-package`. `--risk risky|account|payment` makes the phone ask for press-and-hold. With `--wait`, the reply includes the local run `result`.

**Recording batches:**

- `bridge_daemon.py timeline` lists the batches the phone sent.
- `timeline <batch>` prints one batch.

Batches are stored under `<state-dir>/timeline/` (mode 600), deduplicated by batch id. The command also works while `serve` is not running. See docs/PROTOCOL.md §9–§10.


On the phone, enter the host, port and token in **Settings**, then press **Start bridge**.
Ways to reach the daemon:

- **USB / Wireless debugging:** run `adb reverse tcp:8765 tcp:8765` and use host `127.0.0.1` on the phone.
- **Trusted LAN:** `--host 0.0.0.0` and the PC's LAN address, e.g. `192.0.2.10` (example address).
- **Anywhere else:** an SSH tunnel or a VPN. The channel is authenticated but **not encrypted**.

Why sessions feel slow, and which connection option actually makes them persistent (outbound daemon vs mDNS discovery vs in-app ADB/Shizuku): see [docs/CONNECTION.md](docs/CONNECTION.md).

Console commands (`help` lists them all):

```
state                                   # request and print the layout tree
tap 0.5 0.5 | swipe 0.5 0.8 0.5 0.2 | hold 0.5 0.5 900 | back | home
text hello | taptext Settings
plan "taptext:Settings;wait:stable;back"
affirm "Open settings?" "Open=taptext:Settings" "Skip=none" --timeout 15000
chat Hi from the agent
patch sb123 '[{"op":"set_threshold","step":"s1","value":0.8}]'
install examples/packages/synthetic-maa-demo.musebridge   # or a URL [SHA256]; user approves in an overlay
modes | run pkgm4x1z_0 --max 100 | stopmode                 # run needs approval on the phone too
screenshot shot.jpg --width 540                            # needs "Allow daemon screenshots" on the phone
waitkf pkgm4x1z_0 s1 --score 0.8 --timeout 8000            # or plan "wait:keyframe:pkgm4x1z_0/s1@0.8,8000;taptext:OK"
pause | resume | stop
```

The agent can install packages (`install_package`) and run installed modes (`run_mode`). Neither
happens without the user tapping **Install** / **Run** in the affirmation overlay on the phone.
Daemon installs never add apps to the allowlist.

You can also use the `BridgeDaemon` class from Python: `start()`, `send()`, `request_state()`,
`run_plan()`, `affirm()`, `install_package()`, `list_modes()`, `run_mode()`, `screenshot()` (+ `save_screenshot()`),
`wait_keyframe()`, `wait_for()`. Every message is documented in
[docs/PROTOCOL.md](docs/PROTOCOL.md).

## Permissions and why

| Permission | Why |
|---|---|
| Accessibility service (user-enabled) | Read the layout of allowlisted apps, perform gestures, take screenshots (Android 11+), draw overlays without extra permission |
| `INTERNET` | TCP connection to your daemon |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Keep the bridge connection alive while you use other apps |
| `POST_NOTIFICATIONS` | The "bridge running" notification with a STOP button, and the edge-handle notification (Show / Hide / Finish / Emergency stop) |
| `SYSTEM_ALERT_WINDOW` | Affirmation overlay fallback when the accessibility service is off |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Opt-in system dialog so the bridge is not killed in background |
| `VIBRATE` | Short tick when an affirmation appears (optional) |

The app does not request SMS, contacts, location, camera or microphone.

## Privacy and safety model

- **Allowlist:** only apps you allow are serialized for the daemon or automated. An empty list means nothing is allowed. Muse Bridge never automates itself.
- **Pause:** a global switch. While paused, no actions run and no layout is sent.
- **Kill switch:** the emergency stop (dashboard or notification) stops everything and turns the accessibility service off. You re-enable it by hand.
- **Password fields are never read:** for `isPassword` nodes only a `p:1` flag is emitted, and `set_text` never targets them. Daemon screenshots are refused while any password field is in the layout tree.
- **Daemon screenshots are opt-in:** off by default, switched on only by you on the dashboard, switched off again by the emergency stop, and never restored from a backup.
- **Token auth:** HMAC-SHA256 challenge–response, so the token never crosses the wire. It is stored in app-private storage, encrypted with an Android Keystore key and excluded from Android backup and device transfer. The in-app backup leaves it out unless you opt in with a passphrase.
- **Expiring plans:** delayed actions are refused instead of being executed late.
- **Local-first:** storyboards, teach recordings and timeline recordings stay on the phone unless you send, share or export something. Timeline recordings are app-private, excluded from backups and deleted after 7 days. Their keyframes are sent only with a separate opt-in.
- **No input in overlays:** overlay windows are never focusable and contain no text field, so Back, gestures and the keyboard always belong to the app underneath.
- **Packages are data, never code:** package JSON and images are read; code-like files are listed and ignored. Every install and every agent-requested run needs your approval.
- **Synthetic examples only:** every address, token and name in this repository is an example (`192.0.2.10`, `change-me`, `com.example.app`).

## Not yet

- Verified only on one Xiaomi/MIUI phone (Android 13) so far. Gesture timing, overlay behaviour and screenshot rate limits on other ROMs still need device testing. The checklist is in [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md).
- **The redesign has been exercised on that one phone** (drag/snap, affirmation result strips, recording pause/resume across accessibility restarts, rail tools), but a human-finger freeform polygon, true landscape rail, long-running MIUI background survival and several backup/share/package flows are still not cleanly verified.
  - The handle position and rail sizes may need tuning on small screens and in landscape.
  - On some ROMs (MIUI/HyperOS) the foreground-app signal can lag, so the handle may briefly appear over the wrong app.
- **Recording limits**:
  - Labels come only from accessibility, so games, canvas and video apps record taps without text. These become *never tap* placeholders and are not repeatable.
  - Scrolls and field edits are noted but never replayed.
  - A repeat option replays taps by text (`wait until visible → tap text`) and stops at the first missing text.
  - Keyframes need Android 11+.
  - Recording is local consent only: the daemon cannot start it.
  - The accessibility event types recording needs (click, scroll, text changed, content changed) are registered statically and stay on at all times, because switching them at record start/stop made MIUI restart the service. Outside a recording these events are ignored immediately, and editable/password field contents are never read. The cost is real but small: the system still wakes the app for those events (IPC and some battery) while other apps change their screens.
- **Ready options**:
  - The screen condition is an app package plus one visible text, not a full screen match.
  - Without the accessibility service, `affirm` falls back to the older overlay panel, which does not check the screen condition (the plan's own allowlist, pause and expiry gates still apply).
- No TLS on the daemon channel (use `adb reverse`, an SSH tunnel or a VPN).
- **MaaFramework support is an importer plus a basic-node runner subset, not a MaaFramework port.**
  - Supported: TemplateMatch (on a downscaled screenshot), FeatureMatch approximated as template match, DirectHit, and OCR **only as accessibility text**. There is no on-device OCR, so OCR nodes in games/canvas apps will not match.
  - TemplateMatch with a template list keeps up to 8 templates per step (more are dropped with a WARN) and recognises the step by the best-scoring one, in auto runs, step-by-step, shadow mode, keyframe conditions and daemon keyframe waits alike. Limits: every template is a full extra match per frame, so a step with 8 templates costs about 8× the matching time; the first `threshold` applies to all templates (differing per-template thresholds give a WARN); missing template images are reported one by one, and the step still works (WARN) while at least one image is usable. Backups, shares and installed packages keep the extra images; older app versions read the same storyboards but use only the first template.
  - ColorMatch is supported for `method` 4 (RGB, the default), 40 (HSV, OpenCV scale: H 0..179, S/V 0..255) and 6 (grey, one value); the names `"RGB"`/`"HSV"`/`"GRAY"` are accepted too. One or more `lower`/`upper` ranges, `count`, `roi` and `inverse`. Other methods (e.g. 66 HSV_FULL) are reported unsupported. Limits: pixels are counted on a downscaled screenshot (360 px wide in auto runs), so thin or anti-aliased coloured details can blur out of range; HSV and grey are computed from those downscaled (averaged) pixels, so a small saturated detail on a grey background loses saturation and hue can shift at colour edges; an HSV range with lower hue above upper hue wraps through red (MaaFramework would match nothing there; the import warns); `count` is scaled by area from the package resolution; `connected` is approximated by the total count (WARN); Click/LongPress on the node's own box taps the centre of the `roi`, not the matched pixels (WARN); it needs screenshots (Android 11+); shadow mode checks colour steps on its own 192 px wide frame, so a borderline count can differ from an auto run. Malformed definitions import as *ask user* steps with the reason in the report.
  - Supported actions: Click, LongPress, Swipe with a fixed end (`begin_offset`/`end_offset` honoured as in MaaFramework; `target_offset` on a Swipe is ignored with a WARN; offsets that push a point off-screen are clamped to the edge with a WARN), MultiSwipe, keys 3 HOME / 4 BACK / 187 APP_SWITCH (recents) / 83 NOTIFICATION (opens the shade, does not toggle it), InputText, StartApp, StopTask, DoNothing.
  - MultiSwipe becomes one accessibility gesture with up to 10 straight strokes, each with its own `begin`/`end` (fixed end required), `begin_offset`/`end_offset`, `duration` and `starting` delay; strokes without `starting` run at the same time, as in MaaFramework. Limits: everything must finish within 10 s; `end_hold` is ignored (WARN; the finger lifts at the end); `only_hover`, multi-point `end` lists and more than 10 strokes are unsupported; the system dispatches the strokes, so real timing and velocity can differ slightly from MaaFramework's ADB/MaaTouch input, and a stroke's speed is constant along its line.
  - Not supported: ColorMatch methods other than 4/40/6, neural-network recognisers, Custom recognisers/actions, StopApp (needs root), other key codes (volume, power, enter, letters… cannot be injected through accessibility; there is no key code for quick settings) and many tuning fields. These are imported as clearly marked *ask user* steps and listed in the import report, never silently dropped.
  - Real MaaEnd/MAA resource packs depend on custom code and will import with many unsupported steps. None have been tested on a device yet.
- On Android 8–10 (no screenshots) keyframe steps cannot be recognised live, and "frame stable" waits fall back to "no loading indicator".
- The auto runner has run a short taught task on the test phone; longer runs are unverified. It acts only in allowlisted apps, stops on pause, the kill switch, max steps or the watchdog, and escalates instead of guessing.
- Backups are restored whole-storyboard (merge picks the newer copy per id; it does not merge individual steps). A lost passphrase means the token must be re-paired.
- Package downloads over `http://` are allowed but flagged as unencrypted. Supply an expected SHA-256 when installing from a URL.
- Daemon screenshots are single, on-demand JPEGs (max 720 px wide, one per second, Android 11+ only). Frames are not streamed. Password detection relies on apps marking fields as password fields in accessibility, so a custom-drawn PIN pad or a password shown as plain text is **not** detected. Muse Bridge's own overlays can appear in the image. A very large layout tree (> 2400 nodes) is treated as "might contain a password" and refused.
- Daemon keyframe waits need the storyboard id and step id, and Android 11+. Like auto runs, they match on a downscaled frame (360 px, scored at 192 px), so very small keyframes may score lower than in the sandbox.
- Replay checks text conditions and the risky-step text rule only for steps taught after recorded texts were added. Older recordings, keyframe-marked and imported steps have no recorded texts: replay marks them NOT CHECKED and their text is checked only live. Recorded texts are capped (40 distinct texts × 80 characters per side), so text further down a long list, or past 80 characters, may be missing and fail a check that would pass live. Text in custom-drawn views (games, canvas) is not in accessibility and is never recorded. "After" texts are skipped when the step left the allowlisted app. Share packages always drop recorded texts; backups keep them.
- Teach mode uses a fixed square region around the touch. Refine it afterwards with "Re-mark region".
- Bahasa Indonesia covers every screen, dialog, toast and overlay, but these stay in English on purpose:
  - **Engine diagnostics**: action and condition descriptions (`tap (0.500, 0.400)`, `text "Done" visible`), match summaries and verdicts (`ACT` / `CANDIDATE`, decision reasons), replay text-check lines, package verifier problems, blocking reasons and import-report lines, and error messages passed up from Android or the network.
  - **The dashboard Log panel** and everything sent to the daemon (protocol replies, auto-run results). This keeps bug reports and agents on one language.
  - **Stored data**: step names, version-history notes, package metadata. These keep the language they were created in. Taught step names are generated in the language active at teach time.
  - **Technical words kept on purpose**: daemon, storyboard, keyframe, overlay, backup, allowlist, token, sandbox, replay, shadow, risk tier names (`navigation` / `normal` / `risky`) and graph edge kinds (`next` / `interrupt` / `on_error`). Shell commands on the ADB page are also unchanged.
  - **System-language surfaces**: the accessibility service description in Android settings and the notification channel name follow the phone's system language (English or Indonesian resources), not the in-app setting.
  - The Indonesian UI has been used on the test phone; long strings may still wrap differently on smaller screens.
- The pairing token is encrypted at rest with an Android Keystore AES-GCM key. That protects the stored copy on this phone only. It does not secure the network (there is still no TLS, see above), and it does not protect against anything that can run code as the app on an unlocked phone. If the Keystore key is lost or invalidated, the dashboard shows *Pairing token: needs re-entry* and you type the token again. Plain-text tokens from older versions are encrypted on first read. If Keystore is unusable, the token is treated as unset; it is never stored in plain text. Masked token entry and Keystore pairing were verified on the test phone.

## License

MIT, © 2026 AtuyNee. See [LICENSE](LICENSE).

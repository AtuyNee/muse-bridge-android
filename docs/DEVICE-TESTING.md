# First-device test checklist

Muse Bridge has been exercised on one Xiaomi/MIUI phone (Android 13) through the 0.2.4
checkpoint; this checklist remains the full pass for a new device or ROM, plus targeted
retests per release. Work through it in order on a first pass: later sections assume the
earlier ones worked. Tick each box, and when something fails, stop and write down what
happened (see [What to report back](#21-what-to-report-back)) before moving on.

> **0.2.0 layout change.** The old single dashboard is now three screens with a bottom rail:
> **Tasks** (slim home), **Library** (storyboards, recordings, packages, tools) and **Settings**
> (language, channels, setup checklist, daemon connection, safety, recording opt-ins, ADB/backup/
> allowlist, log). Where sections 0–12 say "dashboard", look in **Settings** for setup, connection
> and safety items, and in **Library → Tools** for feature buttons (Layout viewer, Teach, Sandbox,
> Affirmation test, Chat, Messages). The session dock is replaced by the **edge handle** (section 14).
> Sections 13–17 cover what is new in 0.2.0; sections 18–20 are the targeted retests for
> 0.2.3, 0.2.4 and 0.2.5.

Use a test app you own or a harmless app (Settings, a calculator, a notes app) as the target.
Do **not** point automation at banking, payment, messaging or account apps during this pass.
Every address, token and package name below is an example.

You need:

- a PC with JDK 17, the Android SDK (platform 36), `adb` and Python 3
- the phone (Android 8+, Android 11+ for screenshots), USB cable or Wireless debugging
- about an hour

## 0. Before you start: HyperOS / MIUI background kills

Xiaomi's HyperOS and MIUI are aggressive about stopping background apps, and they also switch
**accessibility services off** when they kill an app. Expect this to be the most common "it
stopped working" cause. Muse Bridge cannot prevent it, so set the phone up first and note the
ROM version in every report.

- [ ] Settings → Apps → Muse Bridge → **Autostart**: on.
- [ ] Settings → Apps → Muse Bridge → **Battery saver** (or *Battery*): **No restrictions**.
- [ ] Settings → Apps → Muse Bridge → **Other permissions**: allow *Display pop-up windows while running in the background* and *Show on lock screen* if listed.
- [ ] Open Recents, long-press (or pull down) the Muse Bridge card and **lock** it.
- [ ] Note your ROM: Settings → About phone (for example "HyperOS 2.0.x, Android 15").

Even with all of this, HyperOS/MIUI may still kill the bridge or turn the accessibility service
off after a while, a reboot, a "clean up" from Security, or a ROM update. When that happens, it
is a finding to report, not something you did wrong. Other vendors (Samsung, Oppo/ColorOS,
Vivo) have similar settings under different names.

## 1. Install the debug APK

- [ ] Before building, set `MUSE_BRIDGE_DEBUG_KEYSTORE` (or `-PmuseBridgeDebugKeystore=…`) to a persistent keystore path outside the repo; see README → *Build*. Otherwise each build environment may sign with a different debug key, and Android refuses the in-place update (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) until you uninstall, which wipes the app's data. Use the same keystore for every build you install on this phone.
- [ ] On the PC: `./gradlew :app:assembleDebug`.
- [ ] Enable Developer options → USB debugging (or Wireless debugging) and connect: `adb devices` lists the phone.
- [ ] `adb install -r app/build/outputs/apk/debug/app-debug.apk` prints `Success`.
  - On HyperOS/MIUI, if the install is blocked, also enable *Install via USB* in Developer options (it may need a Mi account sign-in) and confirm the on-phone prompt.
- [ ] The app opens to the **MUSE BRIDGE** dashboard without crashing.
- [ ] On Android 13+, the notification permission prompt appears. Allow it (the running-bridge notification carries the STOP button).

### Language toggle

- [ ] A fresh install starts in English. The **Language / Bahasa** panel at the top of the dashboard has *English* selected.
- [ ] Tap **Bahasa Indonesia**. The dashboard redraws in Indonesian straight away (for example *Daftar persiapan*, *Koneksi daemon*, *■ HENTI DARURAT*), with no app restart.
- [ ] Open every button under **Fitur** once: *Penampil layout*, *Storyboard*, *Mode ajar*, *Sandbox pratinjau*, *Uji afirmasi*, *Chat dengan agen*, *Atur cadangan ADB*, *Allowlist & jeda*, *Backup / Pulihkan*, *Bagikan / Impor*, *Paket (Maa)*. Note any English text that is **not** on the kept list in README → *Not yet* (technical terms, engine diagnostics, log, stored names). Also note any button or label that is cut off or wraps badly.
- [ ] *Uji afirmasi* → *Tampilkan afirmasi uji sekarang*: the overlay says *Muse bertanya*, shows *Abaikan (tanpa aksi)*, and the countdown is in Indonesian.
- [ ] Force-stop the app and reopen it: it is still in Indonesian.
- [ ] Later, with the bridge running (section 3): switching the language updates the notification text (*Muse Bridge berjalan*, *Daemon: terhubung*) within a second or two.
- [ ] Expected, not a bug: the accessibility service description in Android settings follows the phone's system language, not this toggle.
- [ ] Switch back to **English** for the rest of this checklist, because the steps below use the English labels.

## 2. Permissions and exemptions

All of these are on the dashboard under **Setup checklist**.

- [ ] **Open Accessibility settings** → find Muse Bridge (Installed apps / Downloaded services) → turn it on.
  - On Android 13+ a sideloaded app may show *Restricted setting*. Open Settings → Apps → Muse Bridge → ⋮ → **Allow restricted settings**, then try again.
- [ ] Back on the dashboard: "Accessibility service running" is green, and **Channels** shows *Native layout: ready*.
- [ ] *Storyboard vision* shows *ready (screenshots)* on Android 11+, or *limited* on Android 8–10 (expected there).
- [ ] **Open overlay settings** → allow. (Only strictly needed for affirmations while accessibility is off, but grant it for this pass.)
- [ ] **Request battery exemption** → allow. The row turns green.
- [ ] **Allowlist & pause** → **Add to allowlist** → add only your test app. The checklist shows "Allowlist: 1 app(s)".

## 3. Pairing with the daemon

- [ ] On the PC: `python3 server/bridge_daemon.py gen-token` and keep the printed token private (do not paste it into reports).
- [ ] Start the daemon: `python3 server/bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token <your token>`.
- [ ] USB/Wireless debugging route: `adb reverse tcp:8765 tcp:8765`.
- [ ] On the phone: host `127.0.0.1`, port `8765`, the token, any device label → **Save settings** → **Start bridge**.
- [ ] **Pairing fields (0.2.1).** Each field has a visible label above it: *Daemon host*, *Daemon port*, *Device label (not secret)*, then, set apart, *Pairing token (secret)*. Check with the keyboard open (after tapping the token field) that the labels still sit above the right fields. The token shows only dots. With `uiautomator dump`, the two fields have different content descriptions ("Device label, not secret…" / "Pairing token, secret, masked."), and the token's text never appears in the dump. Type a dummy token-like value (for example `0123456789abcdef0123`) into the **label** field and tap **Save settings**: the label field resets and a message says it looked like the token. Do not use your real token for this check, and do not take screenshots while a real token is visible.
- [ ] *Daemon* turns green (connected). The daemon console shows the phone connecting.
- [ ] In the daemon console: `state` prints a compact layout tree of the foreground allowlisted app.
- [ ] `tap 0.5 0.5`, `back` and `taptext <a visible label>` act on the test app.
- [ ] Open a **non-allowlisted** app and run `state` and `tap 0.5 0.5`: both must be refused.
- [ ] The dashboard shows *Pairing token: encrypted at rest (Android Keystore)*. Force-stop the app, reopen it, and check that the token field is still filled and **Start bridge** still connects.
- [ ] Upgrade from an older build (if you have one installed with a saved token): install this build over it, open the dashboard and check *Pairing token: encrypted at rest*. The log says "pairing token migrated…", and the bridge connects without re-entering the token.
- [ ] Wrong token: stop the bridge, change the token on the phone, start again → the connection must be rejected. Put the right token back.
- [ ] Optional, if you can safely clear the app's Keystore key (e.g. on an emulator): the dashboard must show *Pairing token: needs re-entry* with no crash, and **Start bridge** must refuse. Re-enter the token, **Save settings**, and it works again. Note your Android version and the result.
- [ ] Keystore encryption protects only the stored copy on the phone. The daemon channel is still plain TCP, so keep using `adb reverse`, an SSH tunnel or a VPN.
- [ ] Turn the screen off for 2–3 minutes, then on. Does the bridge reconnect by itself? Note the result (HyperOS/MIUI may have killed it).

## 4. Layout viewer

- [ ] **Layout viewer** → **Capture layout from another app** → switch to the test app → press the floating button.
- [ ] The JSON shows the visible texts with plausible bounds; password fields show only `p:1`, never their contents (test on a login form of your own test app, with a dummy value).
- [ ] **Copy JSON** works; **Send to daemon** shows up in the daemon console.

## 5. Affirmation overlay

- [ ] **Affirmation test** → **Show test affirmation now**: the overlay appears with synthetic options; tapping one closes it and logs the choice.
- [ ] **Show in 5 s (switch apps first)** → switch to the test app: the overlay appears over it.
- [ ] From the daemon: `affirm "Open settings?" "Open=taptext:Settings" "Skip=none" --timeout 15000`. Tap *Skip* once (nothing happens), then repeat and tap *Open* (the plan runs on the phone).
- [ ] Let one time out: nothing must happen after the timeout.

## 6. Storyboard capture, mark and run

- [ ] **Storyboards** → **Create storyboard** → **Capture keyframe** (Android 11+) or **Import image** (any version).
- [ ] Draw a polygon around a button in the test app, choose *Tap center*, keep risk *navigation*, save.
- [ ] Add a second keyframe for the screen that follows, with *Wait until appears*.
- [ ] **Open in sandbox** → the step list shows both steps, their regions and conditions.
- [ ] **▶ Replay over recording** reports a score for each step.
- [ ] **⏭ Step-by-step (live, approve each)**: on the live screen, Check shows a score and verdict; Approve taps the right place. A check older than a few seconds must refuse Approve until you Check again.
- [ ] **⚡ Run mode (auto)**: confirm, and the floating AUTO RUN panel runs both steps and finishes with *done*. Then start it on the **wrong** screen: it must wait and then escalate, never tap.

## 7. Teach mode

- [ ] **Teach mode** → **Start teach mode** → in the allowlisted test app, do a tap, a swipe and a long press.
- [ ] Each gesture still reaches the app underneath (the app reacts normally).
- [ ] In a non-allowlisted app the touch passes through and nothing is recorded.
- [ ] **Stop teach mode** → the new graph has three steps with crops, nearest text and learned settle times; it opens in the sandbox.
- [ ] Step-by-step over the taught graph reproduces the three gestures in the same places.
- [ ] Each taught step card shows `recorded texts: N before · M after` and a **Recorded texts (N / M)** button listing them. Teach once on a screen with a password field: its contents must not appear in the list (the field itself is skipped).
- [ ] **▶ Replay over recording** on the taught graph: each step prints `texts: PASS / FAIL / PARTIAL` with ✓ ✗ ? per text condition, and the step card shows `replay texts: …` in green/red. **Edit** a taught step's expected text to something not on that screen and set risk *risky*: replay must show `FAIL` with `✗ risky: expected text … on screen` and verdict CANDIDATE. Undo, replay again: the previous result returns.
- [ ] Open a storyboard made before this version (or a keyframe-marked one): cards say `recorded texts: none (…)` and replay prints `texts: NOT CHECKED (old recording …)`. It still replays as before.

## 8. Preview sandbox: shadow mode, edits, history

- [ ] **◎ Shadow mode (live, taps nothing)** → press CHECK SCREEN on matching and non-matching screens. It draws a marker where it *would* act and never taps.
- [ ] Shadow mode on an imported ColorMatch mode (e.g. a package with a colour-only step): CHECK SCREEN outlines the colour step's search area with `colour matched` / `colour NOT matched` and the pixel percentage, draws its planned tap point, and the panel lists `colour matched · x% of frame (need ≥ y%)`. Point the screen at a non-matching state: the outline turns orange and nothing is tapped. A mode with neither keyframe images nor colour steps reports "No step has a keyframe image or a colour (ColorMatch) condition yet."
- [ ] Backup → Replace restore of a taught storyboard keeps its recorded texts (cards still show the counts). A share export of it, re-imported, shows `recorded texts: none`.
- [ ] **Edit** a step (threshold, instruction, text), **Re-mark region**, reorder with ▲ ▼; then **↶ Undo** and **Version history** show and revert the edits.
- [ ] With the daemon connected, **Send correction** reaches the agent side, and a `patch …` from the daemon console appears as a new version.

## 9. Backup export / restore

- [ ] **Backup / Restore** → **Export backup…** → save the zip (leave *Include pairing token* off).
- [ ] Delete one storyboard, then **Choose backup file…** → the preview lists the contents and checksums → **Merge** → the storyboard is back.
- [ ] Restore again with **Replace…** and check the warnings in the preview. Automation must still be paused if it was paused before.
- [ ] Optional: export with *Include pairing token* and a test passphrase, restore it, and confirm a wrong passphrase is refused. After a correct restore the summary says "token restored (encrypted with Android Keystore)" and the dashboard shows *Pairing token: encrypted at rest*.

## 10. Share packages and Maa packages

- [ ] **Share / Import** → **Share: <storyboard>** → the preview lists every text and image; try *Strip captured texts*; save to a file.
- [ ] **Import package file…** → pick that file → the preview needs your approval → the storyboard is imported.
- [ ] **Packages (Maa)** → **From zip file…** → `examples/packages/synthetic-maa-demo.musebridge` (copy it to the phone first, e.g. `adb push examples/packages/synthetic-maa-demo.musebridge /sdcard/Download/`).
  - [ ] The preview shows checksum *verified*, target app `com.example.demo` (not allowlisted unless you opt in), one mode, and the import report.
  - [ ] The report has **0 unsupported** nodes. `DemoAlreadyDone` is a ColorMatch node and now imports as a colour wait (a green-pixel condition) instead of an *ask user* step. The package's own description text still calls it unsupported; that text is older than ColorMatch support.
  - [ ] **Approve & install** → **Open … in sandbox**: the step list shows the colour condition on `DemoAlreadyDone`.
- [ ] From the daemon: `install examples/packages/synthetic-maa-demo.musebridge` → the phone asks for approval; **Cancel (install nothing)** installs nothing.
- [ ] Wider Maa subset (write a tiny test pipeline of your own against your test app; synthetic values only):
  - [ ] HSV ColorMatch (`"method": 40`, e.g. red as `lower [[0,100,100],[170,100,100]]`, `upper [[10,255,255],[179,255,255]]`) and a wrap-around range (`lower [170,100,100]`, `upper [10,255,255]`, the report shows the wrap WARN): shadow mode says `colour matched` on a red element and `NOT matched` without it. Try a small red icon on grey: note whether downscaling drops it (saturation averages out) and what `count` still matches.
  - [ ] Grey ColorMatch (`"method": 6`, `lower [200]`, `upper [255]`) matches a white area and not a dark one, in shadow mode and in an auto run.
  - [ ] Method 66 (or any other) imports as *ask user* with `ColorMatch method 66` in the report.
  - [ ] MultiSwipe with two sequential swipes (`starting` 0 and 600) scrolls twice in step-by-step; a two-finger pinch (both `starting` 0, opposite directions) zooms a map/photo test view. Note whether the timing looks like the durations given; a device that rejects the gesture must fail the step with `multi-swipe rejected …` or `gesture cancelled`, never hang.
  - [ ] TemplateMatch with `"template": ["missing.png", "a.png", "b.png"]` where `a.png`/`b.png` are two looks of the same button (e.g. light and dark theme): the report shows one WARN for `missing.png` and 0 unsupported; the sandbox shows the crop as `… +1`. Shadow mode and an auto run recognise the button in both looks; a daemon `wait` on `keyframe_visible` for that step succeeds in both. Share the storyboard, re-import it, and restore a backup: the step still has `+1`. Note whether runs feel slower with many templates.
  - [ ] Plain Swipe with `begin_offset` / `end_offset` (e.g. `"begin_offset": [0, 100, 0, 0]`) starts/ends where the offsets say in step-by-step; an offset pushing past the screen edge gives the clamp WARN and swipes to the edge; `target_offset` on a Swipe gives a WARN and moves nothing.
  - [ ] Key 187 opens recents and key 83 opens the notification shade (both only while an allowlisted app is in front, like Back/Home). Key 24 imports as *ask user*.
- [ ] If you have a real MaaFramework resource pack of your own, import it only to read the report. Do not run its modes in this pass.

## 11. Daemon screenshots and keyframe waits

Use only your own test app with dummy data on screen. Delete the saved images afterwards.

- [ ] Fresh install: the dashboard *Safety* panel shows **Daemon screenshots off**. From the daemon: `screenshot shot.jpg` → `refused` with `disabled`, and no file is written.
- [ ] Press **Allow daemon screenshots**. The daemon's next `status` shows `daemon_screenshots: true`. With the allowlisted test app in front: `screenshot shot.jpg` saves a JPEG ≤ 540 px wide; `screenshot big.jpg --width 2000` is at most 720 px wide. Open both and check they show the test app (our own overlays may show too). The dashboard log lists each request.
- [ ] Rate limit: run `screenshot a.jpg` twice within one second (e.g. paste two lines quickly). The second is `refused` with `rate_limited`.
- [ ] Non-allowlisted app in front → `refused` with `blocked`. Our own Muse Bridge screen in front → `blocked` too.
- [ ] Open a login form in the test app with a password field (dummy value) → `refused` with `password_field`. Also try a screen where the password field is scrolled out of view: it must still be refused. Note any app where a visible PIN or password is **not** detected (custom-drawn keypads are a known limit).
- [ ] **Pause automation** → `refused` with `paused`. Resume.
- [ ] Switch apps right after sending `screenshot` (try a few times). You must get either a picture of the allowlisted app or `refused … (captured frame discarded)`, never a picture of the other app.
- [ ] Android 8–10 device (if you have one): `refused` with `unsupported`.
- [ ] Keyframe wait, with the storyboard from section 6 (find its id with `modes` and the step id in the sandbox or the `run_mode` progress events): on the matching screen, `waitkf <storyboard> <step> --timeout 8000` reports `ok` quickly. On a different screen it reports `failed … timed out … (last score 0.xx)` after about 8 s.
- [ ] `waitkf <storyboard> <step> --gone --timeout 8000` while the keyframe is on screen, then leave that screen within 8 s: it reports `ok` only after the screen changed.
- [ ] `waitkf nosuchboard s1` → `failed` with `unknown storyboard`. `waitkf <storyboard> nosuchstep` → `unknown step`. A plan with `{"cond":"keyframe_visible","step":"s1"}` but no `graph` → failed with a message asking for `graph`.
- [ ] Start a `waitkf … --timeout 20000`, then switch to a non-allowlisted app: it must not report `ok` for `--gone`. The failure detail mentions skipped frames.
- [ ] Start a `waitkf … --timeout 20000` and press **Pause automation**: the wait ends as cancelled.
- [ ] Storyboard runs still work as before: repeat the section 6 **Run mode (auto)** once.

## 12. Kill switch and pause

- [ ] Start a **Run mode (auto)** on your own storyboard, then press **Pause automation** on the dashboard (or `pause` from the daemon): the run stops with *paused* and no further taps happen.
- [ ] While paused, `tap 0.5 0.5` from the daemon is refused. **Resume automation** restores it.
- [ ] Start a run again and press **■ EMERGENCY STOP** (dashboard) or STOP in the notification: overlays disappear, the bridge stops and the accessibility service is turned **off**. Re-enabling it is manual.
- [ ] After the emergency stop, confirm nothing is still running: no AUTO RUN panel, no floating buttons, the daemon shows the phone disconnected.
- [ ] After the emergency stop the dashboard shows **Daemon screenshots off**. Re-enable accessibility, start the bridge, turn the toggle on again and send `resume` from the daemon: `screenshot` must still be refused, with `kill_switch` (or `paused`). Only **Resume automation** on the phone clears it.

## 13. Home, Library and Settings (0.2.0)

- [ ] The app opens on **Tasks** with the dark theme and no crash. The bottom rail switches between Tasks, Library and Settings without stacking duplicate screens (Back from Settings leaves the app or returns once, not through a long history).
- [ ] With accessibility **off**, Tasks shows one blocker card naming the problem, and the primary button says *Fix setup* and opens the right system screen. Nothing else on the page asks for attention.
- [ ] With everything set up and nothing recorded yet, the primary button says *Record your first task*.
- [ ] The eight doors (Record screen, Make steps, Teach Muse, Try without tapping, Run, Messages, Library, Settings) each open the expected screen.
- [ ] With a daemon configured, the Muse strip shows connected/not connected and unread/queued counts. Stop the daemon: within a few seconds it changes to *Muse not connected*, and the buttons do not jump or swap while you are touching the screen.
- [ ] Settings: language toggle, setup checklist, daemon fields, **Start bridge**/**Stop**, pause, *Allow daemon screenshots*, **■ EMERGENCY STOP** and the recording opt-ins are all there and work as in sections 2, 3, 11 and 12.
- [ ] Library: Storyboards, Recordings, Packages and Share open, and each tool button opens its screen.
- [ ] Switch to **Bahasa Indonesia** and repeat a quick pass over Tasks, Library, Settings, the edge handle rail, Compose and the recording screens. Note any English text or cut-off label.

## 14. Edge handle (replaces the session dock)

Allowlist your test app first. Start a session (for example *Run* on a task from Tasks, or *Record*).

- [ ] A small tab appears on the **right** edge over the test app. It is never shown over Muse Bridge's own screens or over the notification shade / system UI.
- [ ] Drag the tab up/down and across: on release it snaps to the nearest edge (left or right) and stays inside the screen (not under the status bar or the gesture area). Force-stop and reopen: the side and height are remembered.
- [ ] **Drag safety (0.2.1).** With a session running: drag right → left across the whole screen and release past the far edge; drag left → right; drag to the very top and the very bottom; hold the tab still for about 1 s (escape menu opens) and *then* drag. Each time, the session is still active afterwards, the handle is still visible on the edge where you released, and no menu is left open. A plain tap right after a drag opens the rail normally. Repeat one drag while a result strip is shown (wide tab): same result.
- [ ] Tap the tab: the rail opens beside it. Tap outside the rail: it collapses, and that same outside tap on the tab does **not** reopen it.
- [ ] Long-press the tab (about half a second): the short escape menu appears (*Pause automation* or *Resume automation*, *Hide 5 min*, *Finish*), with no options or tools.
- [ ] Open the keyboard in the test app (tap a text field): the handle moves above the keyboard, a tap does not open the rail while the keyboard is up, and the keyboard **always receives the typing**. The handle never takes keyboard focus.
- [ ] Switch to a **non-allowlisted** app: the handle is dimmed, and the rail says *… is not allowed: nothing is read or tapped here*. It offers only *Allow this app* (plus pause/stop if recording), Messages, Hide 5 min and Finish. *Allow this app* adds the app only after your tap.
- [ ] Pull down the notification shade and close it: the handle comes back over the test app within about 2 seconds.
- [ ] The notification *Muse Bridge is with you* shows **Show handle**, **Hide 5 min**, **Finish** and **Emergency stop**, and each works. *Hide 5 min* hides the handle, and it returns by itself after 5 minutes (or straight away via **Show handle**).
- [ ] *Finish* ends the session: the handle and its notification disappear.
- [ ] **Finish in the rail needs two taps (0.2.1).** Rail (tap or long-press) → **Finish** once: the button changes to *Tap again to finish* and the session keeps running. Wait over 3 s: it changes back. Tap **Finish** and then *Tap again to finish* within 3 s: the session ends. The notification's **Finish** is still one tap.
- [ ] Turn accessibility off and on again (or let HyperOS/MIUI kill it): after reconnecting there is exactly **one** handle, not two. Repeat it several times within two minutes: the tab switches to the *unstable* glyph, and the Settings log says the system may be killing the service.
- [ ] **Emergency stop** (notification or Settings) removes the handle and the rail at once and stops any recording.

## 15. Messages and Compose

- [ ] Rail → **Messages** opens the *Compose* screen as a normal app screen (not an overlay). Typing works with the normal keyboard; **Send** queues the message, and the daemon console prints it (`inbox` shows it).
- [ ] **Close** (or Back) returns to the test app, and the edge handle is back over it.
- [ ] With the daemon stopped, send a message: it stays *queued on this phone*. Start the daemon: it is delivered, and `ack <id>` marks it read.
- [ ] From the daemon: `msg "Which profile?" --type choice --options "Work,Home"`. The handle shows a badge. The rail shows the question with *answer only* choices. Tapping one sends the reply (`msg --wait` prints it). No overlay steals focus from the app.

## 16. Ready options (affirmation-first)

Use the system Settings app or your own test app (allowlisted), for example with package
`com.example.settings` replaced by the real package of your test app. Note the actual package
you used in your report only if it is a public system app.

- [ ] Open the test app on a screen that shows a known label (say *Network*). From the daemon:
  `options "Open Wi-Fi?" --option "Open=taptext:Wi-Fi" --options "Not now" --screen-package <test app package> --screen-text Network --wait`.
  The handle badge appears, the rail shows the option with a countdown bar, and tapping **Open** runs the tap on the phone at once. `--wait` prints the reply with `result.status: executed`.
- [ ] Repeat, but switch to another screen of the same app (where *Network* is not visible) before tapping **Open**: **nothing is tapped**, the card says the screen changed, and the option stays until it expires. Go back to the right screen and tap again: now it runs.
- [ ] Repeat in a different app: the option is not shown there at all.
- [ ] Repeat and let it time out (`--timeout 20`): nothing runs, and `--wait` exits with code 3 (no action). **0.2.1:** within about 3 s of the expiry the tab shows **✕ Timed out** with the question for about 12 s, then goes back to normal (or away, if nothing else is pending). Do the same with the old `affirm … --timeout 15000`: same strip, and the daemon gets `timeout`.
- [ ] Timeout edge cases (0.2.1): a `msg … --type choice` question with *answer only* options times out **without** a strip. An executable option dismissed with **Not now** times out without a strip. Send an executable option, tap **Finish** twice before it expires: no strip comes back at the expiry. Same after an emergency stop.
- [ ] Repeat and press **Not now** / **Remove**: nothing runs.
- [ ] Risky option: add `--risk risky`. A quick tap on the choice does **nothing**; press and hold it (about 0.6 s) and it runs.
- [ ] Pause automation (Settings or `pause`), then tap an executable option: nothing runs, and the card says automation is paused. Resume and tap again: it runs.
- [ ] Without `--screen-package`, the daemon refuses the `options` command with an error. With four choices it refuses too.
- [ ] Old-style affirm from the console: `affirm "Open settings?" "Open=taptext:Settings" "Skip=none" --timeout 15000` now appears as a ready option behind the handle badge, not as a centred overlay. With accessibility off it falls back to the overlay.
- [ ] Emergency stop while an option is offered: it disappears, and the daemon gets no `executed` result.
- [ ] **Result after a choice (0.2.1).** With no session, recording or other message pending, tap an executable choice (for example **Open**). The rail closes, and the tab widens into a strip showing **◌ Running…** and then **✓ Done** plus the choice label. It stays readable for about 8 s, then the handle goes away. Tap an answer-only choice: the strip says **↩ Answered**, not Done. Let a plan fail (for example `taptext:` with a label that is not on screen): **✕ Not done**, for about 12 s.
- [ ] While the strip is shown, tap it: the rail shows the full result sentence, earlier results, **Dismiss**, **Hide 5 min** and **Finish**. **Dismiss** removes the strip. **Finish** removes the handle, and a plan that completes after Finish does not bring it back. **Hide 5 min** hides it.
- [ ] Repeat with a session running: after the strip expires, the normal tab returns. With the keyboard up, the tab stays narrow (glyph only) and typing still goes to the app.

## 17. Timeline recording (bounded slice)

Keep the test app free of personal data. Use a login form with a **dummy** password for the privacy checks.

- [ ] Library → **Recordings** (or the *Record screen* door): the recorder panel shows the limits (2000 events, 120 keyframes, 10 minutes, kept 7 days) and *Keyframes on this phone* is **Off** by default.
- [ ] **Start recording**: the app moves to the background. Use the allowlisted test app for about a minute: open screens, tap labels, scroll, type a dummy value into a field.
- [ ] The handle shows the recording glyph. The rail offers **Pause recording** / **Stop recording**, and the notification says passwords and typed text are never recorded.
- [ ] Switch to a non-allowlisted app and back: the review later shows a **gap** there, with no events from that app.
- [ ] Type a dummy password into a password field: the review shows no password event at all, and normal text fields show only *field edited (content not recorded)*.
- [ ] **Stop recording**, then open the recording → **Review**: events are grouped by app with plausible labels (screen names, tapped texts, scroll directions).
- [ ] With *Keyframes on this phone* **On**, record again: a few keyframes are kept (not one per event), and none while the password field is on screen.
- [ ] Select a range (tap a start row and an end row) → **Make task**: a storyboard appears in Library → Storyboards, and *Try without tapping* (sandbox) opens it. Steps without a keyframe are expected for recordings without keyframes.
- [ ] Select a range containing taps → **Make repeat option**: it appears in Library → *Repeat options*, and in the rail when you are on that app/screen. Tapping it repeats the taps, and only if the screen condition holds.
- [ ] Select a range → **Send to Muse** with *No images*: the daemon console prints a `timeline_batch` line, and `python3 server/bridge_daemon.py timeline` lists it. The outbox shows it as *stored* only after that.
- [ ] Send the same range again: the daemon answers `duplicate`, and only one file exists in `~/.muse-bridge/timeline/`.
- [ ] Stop the daemon, send a range (it stays *queued*), start the daemon: it is sent and stored on reconnect.
- [ ] Send with *Include images* (only offered when the recording has keyframes): `timeline <batch>` lists `frame_files`, and the JPEGs under `timeline/frames/` show only the test app.
- [ ] Turn accessibility off while recording: the recording stops with a reason (`accessibility_off`). Emergency stop while recording does the same (`emergency stop`). A short system restart while it stays enabled only pauses it (see section 19).
- [ ] Delete a recording: its events and keyframes disappear from the phone, while daemon copies are untouched.

## 18. Targeted retest (0.2.3)

Only the items that were not clean in the 0.2.1/0.2.2 passes. Install with `adb install -r`
(same persistent debug keystore; data and permissions stay). Result events
(`choice_result` / `shadow_result` / `run_result`) reach the daemon **only while it is
connected** — they are not queued; check the daemon shows the phone connected before each
item, otherwise read the phone's rail history instead.

- [ ] **Accessibility after `install -r`.** Right after installing, check Settings →
  Accessibility: Muse Bridge is still enabled *and* connected (handle visible over an
  allowlisted app, daemon `status` has `accessibility: true`). Note the `a11y_generation`
  value as the baseline. If it is off, re-enable it and note that the reinstall turned it off.
- [ ] **Unique option ids.** Send two executable `options` questions in a row from separate
  CLI invocations, letting the first time out: the second still appears on the handle
  (previously both were `m2` and the second was deduplicated away). The daemon console
  prints a `choice_result` line for the timeout and for the tap.
- [ ] **Recording regression, 1 minute.** Record for about one minute in an allowlisted app,
  including typing into a dummy text field and a password field (use throwaway values).
  Afterwards the timeline shows the taps and *field filled* notes but **no typed text and
  nothing from the password field**; the handle stayed up the whole time.
- [ ] **Accessibility churn, with evidence.** Start and stop a timeline recording three
  times. Expected: the handle does not flicker away and Home does not flap to *Blocked by
  setup*. Evidence to send: the phone log lines (`accessibility service connected
  (generation N)` / `disconnected`) and the daemon `status` messages, which are now pushed on
  every connect/disconnect: `a11y_generation` and `a11y_restarting`. If the service does
  reconnect, Home shows attention (not blocked) for up to ~15 s, and only while the service
  is still enabled in Android settings; turning it off in settings must read as *off*
  immediately. Note: the generation counter and the reconnect tracker live in memory and
  **reset to 0 when the process dies** (force-stop, MIUI kill, reinstall) — a drop back to 1
  after a kill is expected, not a bug.
- [ ] **Shadow from the rail.** In the target app, rail → **Shadow**: a CHECK SCREEN panel
  appears over the target (no sandbox detour). Press CHECK: marker/panel summary shows, and
  the handle strip reads **Would act** or **Would wait** with the ◎ mark — **never Done/✓
  or Answered**. The daemon prints `shadow_result` with `status` `shadow_would_act` /
  `shadow_no_act` and `executed: 0`. Then press **Cancel**: the panel closes, no second
  result appears, and the session is back to idle (rail offers Shadow/Run again). Repeat
  with Cancel *without* pressing CHECK: no result at all, session idle.
- [ ] **Run result stays visible.** Rail → **Run** on the matching screen: progress panel,
  then a result strip and a rail-history entry after it ends; daemon prints `run_result`.
  Repeat on the **wrong** screen: it waits, escalates, taps nothing, and the strip says
  not done. A Back/Home/Start-app step without a template is no longer refused; a tap,
  hold, swipe or input-text step without template still needs a text/colour/keyframe
  precondition.
- [ ] **Not-allowed detail.** Start a run or tap an executable option while a
  non-allowlisted app is in front: the result and the daemon event say `not_allowed`
  and do **not** contain that app's package name.
- [ ] **Polygon by finger.** Mark a keyframe with a real finger: tap-to-add points, drag a
  point, undo, rectangle, clear, save; handle still alive back in the target app.
- [ ] **Running-kill, last.** Do this item last (it kills the process). Start a run, and
  while it shows *Running* force-stop the app (or let MIUI kill it); reopen: earlier
  results are still in the rail history, the run reads as *interrupted* and does not revive
  the handle. Results recorded right before the reopen are kept alongside the older history.

## 19. Churn triggers and recovery (0.2.4)

Goal: find out **what** unbinds the service, using Settings → **Accessibility diagnosis**
(or the daemon console `diag`) instead of screenshots. Each disconnect is one `unbind` line
with `cause=`: `unbind_while_enabled` (the system unbound us although we stayed enabled — the
app cannot see who; correlate with your own actions), `disabled_in_settings` (our entry left
Android's enabled list: toggle, MIUI force stop) or `disable_self` (emergency stop). `gap=` on
the next `connect` is how long it was away; `others=` counts other enabled accessibility
services (droidVNC) without naming them; `prev_exit reason=` is Android's own record of how the
previous process ended (`user_requested` = force stop, `crash`, `low_memory`, …).

Before you start: battery ≥ 50 %, droidVNC stays installed and enabled throughout, daemon
connected. Note the phone clock time (`adb shell date`) at each step so lines can be matched.

- [ ] **Baseline.** Settings → Accessibility diagnosis → **Clear (new test)**. Note `gen`.
- [ ] **A. Idle, no uiautomator, no recording (5 min).** Leave an allowlisted app in front
  with the handle visible; touch nothing over ADB. Expected: no new `unbind`. Any
  `unbind_while_enabled` here is churn *not* caused by our test tools.
- [ ] **B. Same, with uiautomator.** Run `adb shell uiautomator dump /sdcard/x.xml` three
  times, ~20 s apart, noting each time. If `unbind cause=unbind_while_enabled` lines appear at
  those times (and `gap=` is a few seconds), `uiautomator` (UiAutomation suppressing other
  accessibility services) is the trigger. Delete the dump afterwards (it holds screen text).
- [ ] **C. Recording on, no uiautomator (2 min).** Record in an allowlisted app with taps,
  scrolls, a dummy text field and a dummy password field (throwaway values). Expected: no
  `unbind`; the timeline shows *field edited (content not recorded)* and nothing from the
  password field.
- [ ] **D. Recording on, with one uiautomator dump.** While recording, run one dump. Expected:
  the recording **pauses** (handle gone briefly, notification says it is restarting; Home /
  Timeline show *Paused: accessibility restarting*), then **resumes by itself** after the
  reconnect: diagnosis shows `rec_pause_auto` then `rec_resume by=reconnect gap=…ms`, and the
  timeline has one *gap: accessibility_restarting* row. Keep recording a little after it and
  stop normally: `stop_reason` is `user`, not `accessibility off`.
- [ ] **E. Overlay only.** With a session active, open/close the rail ~10 times and drag the
  handle. Expected: no `unbind`; `handle_add`/`handle_remove` lines only (rate limited).
- [ ] **F. Rail tools.** With Capture + Mark + Run + Shadow all available, the rail shows all
  four (portrait). In landscape the rail shows two tools + **More (n)**; tapping More shows the
  rest; Messages, Hide 5 min and Finish are always visible at the bottom and the rail never runs
  off screen (cards scroll instead).
- [ ] **G. Turned off while recording.** Start a recording, then turn Muse Bridge off in
  Android settings. Expected: stop at once with `accessibility_off` (no 90 s wait);
  diagnosis `cause=disabled_in_settings`.
- [ ] **H. Away too long.** (Optional) While recording, make it disconnect while staying
  enabled and keep it away > 90 s (e.g. keep a UiAutomation session open): the recording stops
  with `accessibility_not_back`.
- [ ] **I. Force stop, last.** Force-stop the app (MIUI). Reopen: Home shows *Blocked by setup*
  with the honest text (the app cannot switch itself on) and, when Android recorded it, the
  force-stop note. **One tap** on *Open accessibility settings* lands on Muse Bridge's own page
  or on the accessibility list (diagnosis line `open_a11y_settings page=details|list`). A
  recording that was running shows as stopped with `process_ended`, never as still recording.
  Diagnosis shows `prev_exit reason=user_requested` and `process_start prev=connected`.
- [ ] **Report:** Settings → Accessibility diagnosis → **Copy report**, paste it into the
  report (no screen content inside). Or use the daemon console `diag`, or the local
  control socket's `status` op (`phone.a11y_diag`).

## 20. Honest recording labels, diagnosis, branding (0.2.5)

Short targeted pass. Do **not** use `uiautomator dump` during this pass (it is a proven
accessibility churn trigger); only use it if you are deliberately re-testing churn
(section 19).

- [ ] Install 0.2.5 over 0.2.4 (`install -r`, same debug signature): data and permissions stay.
- [ ] Launcher shows the new ring/rail/tab mark; if themed icons are on (Android 13+), the
      monochrome version is readable. The ongoing notification uses the same silhouette.
- [ ] Pause automation, then start a recording from Timeline: it says *Paused by automation —
      not capturing* (not *Recording*) on Timeline, Home, the rail header and the notification,
      and offers **Resume automation**. Daemon `status` shows `paused: true`,
      `recording: "recording"`, `recording_reason: "automation_paused"`.
- [ ] Tap **Resume automation** in the allowlisted app: the label becomes *Recording* and
      events start landing. Automation was not resumed by itself before the tap.
- [ ] Pause the recording yourself, then pause automation: the label stays *Paused by you*
      with a note that automation is also paused; resuming the recording makes it
      *Paused by automation* until automation is resumed.
- [ ] Settings → Accessibility diagnosis: **Copy report** and **Clear** are visible above the
      report preview without scrolling past it; *Show more transitions* expands, *Show fewer*
      collapses; selecting report text is not destroyed by the 2-second refresh; Copy pastes
      the full report. Check portrait and landscape / small height.
- [ ] Stop the recording; checkpoint back to paused automation, daemon stopped, screenshots
      and keyframes off.

## 21. What to report back

For each failure, send one short note with:

- **Where:** the section and checkbox (for example "6, Run mode on the wrong screen").
- **Phone:** model class (no serial numbers or IMEI), Android version, ROM and version (for example "HyperOS 2.0.x"), screen orientation.
- **Build:** app version (0.2.5) and the git commit you built from.
- **Accessibility churn:** the *Copy report* text from Settings → Accessibility diagnosis.
- **Expected vs actual:** one line each.
- **Logs:** the dashboard **Log** panel lines around the failure, the sandbox *Import report* for package issues, and for a crash the output of `adb logcat -d -b crash`.
- **Screenshots:** only of the test app, with no personal data on screen.
- **Background kills:** whether the accessibility service was still on afterwards and whether the bridge notification was still there.

Do not include the pairing token, backup passphrases, real addresses or account data in reports.

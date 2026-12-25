# First-device test checklist

Muse Bridge has only been built and unit tested so far. This checklist is the first real-device
pass. Work through it in order: later sections assume the earlier ones worked. Tick each box, and
when something fails, stop and write down what happened (see
[What to report back](#12-what-to-report-back)) before moving on.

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

## 13. What to report back

For each failure, send one short note with:

- **Where:** the section and checkbox (for example "6, Run mode on the wrong screen").
- **Phone:** model class (no serial numbers or IMEI), Android version, ROM and version (for example "HyperOS 2.0.x"), screen orientation.
- **Build:** app version (0.1.0) and the git commit you built from.
- **Expected vs actual:** one line each.
- **Logs:** the dashboard **Log** panel lines around the failure, the sandbox *Import report* for package issues, and for a crash the output of `adb logcat -d -b crash`.
- **Screenshots:** only of the test app, with no personal data on screen.
- **Background kills:** whether the accessibility service was still on afterwards and whether the bridge notification was still there.

Do not include the pairing token, backup passphrases, real addresses or account data in reports.

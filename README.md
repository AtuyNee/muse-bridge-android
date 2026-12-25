# Muse Bridge (Android)

[Bahasa Indonesia](README.id.md)

Muse Bridge is a native Android companion app that bridges an AI agent ("Muse") running on
another machine to your phone. Phone-control sessions get faster and cheaper because the
phone sends compact structured data instead of screenshots, and you can confirm actions with
a single tap.

> **Status: MVP.** The code compiles and the engine + daemon tests pass, but it has **not been
> verified on a real device yet**. Expect rough edges. See "Not yet" below.

*Screenshots: placeholder. They will be added once the app has been run on a device.*

## Channels

| Channel | What it does |
|---|---|
| **Native layout** | An AccessibilityService turns the on-screen view tree into compact JSON (text, content description, normalized bounds, clickable/editable/scrollable, class name). Password field contents are **never** read. |
| **Storyboard vision** | For canvas, game, cloud-stream or video screens with an empty layout tree. You mark keyframes with a freeform polygon (stored as crop + mask + normalized coordinates, plus an instruction and a confidence threshold), and they are matched against live frames. |
| **ADB fallback** | A guide for Wireless debugging. An external ADB daemon on the agent machine stays the recovery path. The app itself never runs ADB. |

## Features (each one has a labelled button on the dashboard)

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

Specs: Kotlin, minSdk 26, compile/target SDK 36, package `io.github.atuynee.musebridge`. The only
dependencies are AndroidX core-ktx (app) and JUnit (tests). There is no Compose, OkHttp, Room or
OpenCV; the UI is built from programmatic Views with one shared flat "Web 1.0 anime" style.

## Daemon

`server/bridge_daemon.py` needs only the Python 3 standard library.

```sh
python3 server/bridge_daemon.py gen-token                     # prints a random token
python3 server/bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token change-me
```

**Session messages:** the session dock has a two-way message panel (phone ↔ daemon ↔ Muse process; no browser). Daemon CLI: `bridge_daemon.py msg "…" [--type question|data|choice] [--options a,b] [--wait]`, `inbox [--wait N]`, `ack <id>`. Local queueing, delivery, capture, matching and runs use no Muse tokens; only Muse reading or answering a message uses the Muse account limit. See docs/PROTOCOL.md §9.


On the phone, enter the host, port and token on the dashboard, then press **Start bridge**.
Ways to reach the daemon:

- **USB / Wireless debugging:** run `adb reverse tcp:8765 tcp:8765` and use host `127.0.0.1` on the phone.
- **Trusted LAN:** `--host 0.0.0.0` and the PC's LAN address, e.g. `192.0.2.10` (example address).
- **Anywhere else:** an SSH tunnel or a VPN. The channel is authenticated but **not encrypted**.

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
| `POST_NOTIFICATIONS` | The "bridge running" notification with a STOP button |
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
- **Local-first:** storyboards and teach recordings stay on the phone unless you send, share or export something.
- **Packages are data, never code:** package JSON and images are read; code-like files are listed and ignored. Every install and every agent-requested run needs your approval.
- **Synthetic examples only:** every address, token and name in this repository is an example (`192.0.2.10`, `change-me`, `com.example.app`).

## Not yet

- Not verified on a real device. Gesture timing, overlay behaviour and screenshot rate limits need device testing. The first-device checklist is in [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md).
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
- The auto runner is new and unverified on devices. It acts only in allowlisted apps, stops on pause, the kill switch, max steps or the watchdog, and escalates instead of guessing.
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
  - The Indonesian text has not been reviewed on a real device yet. Long strings may wrap differently.
- The pairing token is encrypted at rest with an Android Keystore AES-GCM key. That protects the stored copy on this phone only. It does not secure the network (there is still no TLS, see above), and it does not protect against anything that can run code as the app on an unlocked phone. If the Keystore key is lost or invalidated, the dashboard shows *Pairing token: needs re-entry* and you type the token again. Plain-text tokens from older versions are encrypted on first read. If Keystore is unusable, the token is treated as unset; it is never stored in plain text. Not verified on a real device yet.

## License

MIT, © 2026 AtuyNee. See [LICENSE](LICENSE).

# Muse Bridge packages

Muse Bridge reads and writes one zip-based format for three things:

| kind | made by | contains | opened from |
|---|---|---|---|
| `share` | *Share / Import* → **Share:** a storyboard | one mode (`graph.json`) and its template crops | *Share / Import* (file or URL), *Packages*, daemon `install_package` |
| `maa` | you or a package author; also plain MaaFramework resource zips/folders | MaaFramework-style `pipeline/*.json` and `image/*` | *Packages* (URL, zip, folder), *Share / Import*, daemon `install_package` |
| `backup` | *Backup / Restore* → **Export backup** | all app data | *Backup / Restore* only |

**Packages are data only.** The app reads JSON and images and never runs code from a package.
Code-like files (`.apk .dex .jar .so .py .js .sh .exe .wasm …`) are listed in the preview as
"ignored" and never used. There is no scripting, no plugin loading and no "custom recognizer or
action" code path.

## 1. Archive and manifest

A package is a zip (any extension; shared modes use `.musebridge`) with `musebridge.json` at the
root. If the zip has a single top-level folder (GitHub archive zips do), it is stripped.

```json
{
  "format": "musebridge-package",
  "format_version": 1,
  "kind": "maa",
  "name": "Synthetic Maa demo",
  "version": "1.0.0",
  "author": "example-org",
  "license": "MIT",
  "source": "https://example.org/synthetic-maa-demo",
  "description": "free text",
  "capabilities": ["gestures", "screenshot", "layout"],
  "apps": ["com.example.demo"],
  "resolution": [1280, 720],
  "entries": [{"name": "Demo daily routine", "entry": "DemoStart"}],
  "created_ms": 0,
  "files": {"image/demo_start.png": "<sha256>", "pipeline/demo.json": "<sha256>"},
  "checksum": "<sha256>"
}
```

| field | meaning |
|---|---|
| `format`, `format_version` | must be `musebridge-package` and ≤ 1; anything else is refused |
| `kind` | `share`, `maa` or `backup` |
| `name`, `version`, `author`, `license`, `source`, `description` | shown in the preview; `source` is the repository/release URL |
| `capabilities` | what the modes need: `layout`, `gestures`, `screenshot`, `text_input`, `launch_app`, `affirm`. Shown as the permission preview; unknown values are shown as such |
| `apps` | Android app ids the modes automate. **Never added to the allowlist automatically**: the install preview has an opt-in checkbox (off by default); daemon-commanded installs never add them |
| `resolution` | reference resolution of pixel coordinates (MaaFramework default `1280×720`) |
| `entries` | modes to create: `name` + pipeline `entry` node. If empty, `interface.json` `task[]` is used, then root nodes |
| `files` | SHA-256 (lower-case hex) of every file except `musebridge.json` |
| `checksum` | SHA-256 of the UTF-8 text formed by the lines `path<TAB>sha256<LF>`, sorted by path, over `files` |

### Validation (before anything is written)

* Paths with `..`, absolute paths or drive letters are refused; `__MACOSX` is ignored.
* Limits: 4000 files, 16 MB per file, 96 MB unpacked, 64 MB download.
* **VERIFIED**: every declared file present with the right hash and `checksum` matches.
* **MISMATCH**: any difference, so the package is refused and *Approve & install* stays disabled.
* **UNVERIFIED**: no `files`/`checksum` (for example a plain MaaFramework folder). This is allowed but shown in red.
* Optional expected SHA-256 of the whole zip (URL install field, or daemon `sha256`). A mismatch refuses the package.
* Files present but not declared are listed and ignored.
* `share` packages are refused if `graph.json` contains credential-like keys (`token`, `password`,
  `secret`, `api_key`, `auth`, `cookie`, `session`, `credential`, `proof`) with values.
* `http://` sources are allowed but flagged ("unencrypted"); an https→http redirect is refused.

## 2. Share packages (`kind: "share"`)

```
musebridge.json
graph.json              the storyboard graph (steps, conditions, links), sanitized
templates/<crop>.png    template crops referenced by steps (`crop`, plus `alt_templates[].crop`)
```

A step with several templates (imported TemplateMatch lists) carries an optional
`"alt_templates": [{"crop": "<file>", "region": [l, t, r, b]}]` next to `crop`. The field is only
written when a step has extra templates, so single-template graphs are byte-for-byte the old format;
older app versions ignore it and use `crop` alone. A missing extra image is a WARN on import.

Export removes the recorded full frames, "after" frames, the screen texts teach mode recorded
(`recorded_texts`; backups keep them), scores, the version history, the install
source notes and (optional, *Strip captured texts*) all captured on-screen text, text conditions,
input-text values and step names that quote captured text (renamed to "Step N (instruction)"). Learned transition timings are kept (they are just durations). Tokens,
host settings and the allowlist are never part of a share package. The export preview lists every
text and image that will be included. On import, the user sees the steps and capabilities first,
and the package installs as a new storyboard with its own id.

## 3. MaaFramework pipelines (`kind: "maa"`)

Layout. Any folder containing `pipeline/` is a bundle; several bundles are merged in path order,
later ones overriding earlier ones node by node, like MaaFramework resource layering:

```
musebridge.json         optional (without it: UNVERIFIED, name from interface.json or the file name)
interface.json          optional; "task": [{"name", "entry"}] gives the modes
pipeline/*.json         node definitions (//, /* */ comments and .jsonc are accepted)
image/*.png|jpg         templates, referenced by the pipeline's "template" field
```

Both the flat v1 node style (`"recognition": "TemplateMatch", "template": …`) and the v2 style
(`"recognition": {"type": …, "param": {…}}`) are read.

### What is mapped

Each entry becomes one storyboard (mode). Nodes reachable from the entry via `next`,
`interrupt` and `on_error` become steps (max 500 per mode). The links become typed graph edges
(`next`, `interrupt`, `on_error`).

| MaaFramework | Muse Bridge | notes |
|---|---|---|
| `TemplateMatch` | keyframe step with template crop; `roi` → search area; `threshold` → step threshold; a `template` list keeps up to 8 templates and the step scores as the **best** of them | threshold clamped to 0.65–0.95; the first `threshold` applies to every template (differing per-template values: WARN); more than 8 templates: the rest dropped (WARN); each missing image is a WARN, and only all images missing makes the step UNSUPPORTED; each template is a full extra match per frame; matching runs on a downscaled grey raster (see limits) |
| `FeatureMatch` | same as TemplateMatch | approximation, reported as WARN |
| `OCR` with `expected` | text condition on the **accessibility tree** | no on-device OCR: only works where the app exposes text (not games/canvas) |
| `OCR` without `expected` | always recognised | WARN |
| `ColorMatch` (`method` 4 = RGB default, 40 = HSV, 6 = GRAY; or the names `"RGB"`/`"HSV"`/`"GRAY"`) | colour condition on the screenshot: `lower`/`upper` (one `[r,g,b]` / `[h,s,v]` / `[v]` bound or lists of them; a pixel in any range counts), `count` (default 1), `roi` | HSV uses the OpenCV 8-bit scale (H 0..179); lower hue > upper hue wraps through red (WARN: OpenCV would match nothing); grey = round(0.299 R + 0.587 G + 0.114 B); `count` is scaled by area from the package resolution; counted (and HSV/grey converted) on a downscaled frame; `connected: true` approximated by the total count (WARN); Click on the own box taps the `roi` centre (WARN); other methods (e.g. 66 HSV_FULL) and malformed bounds/count are UNSUPPORTED; needs Android 11+ |
| `DirectHit` | always recognised | |
| `inverse: true` | "keyframe/text/colour gone" condition | |
| `Click` (self / fixed `target`) | tap centre / tap point | `target` naming another node uses this node's box (WARN) |
| `LongPress` | hold, `duration` | |
| `Swipe` with fixed `begin`/`end` | swipe, `duration`, `begin_offset` / `end_offset` (`[x, y, w, h]`, as MaaFramework) | `begin` from the recognition box is allowed (`begin_offset` moves it with the box); `end` must be fixed; `target_offset` is not a Swipe field and is ignored (WARN); offsets past the screen edge are clamped (WARN) |
| `MultiSwipe` | one gesture of up to 10 straight strokes; per swipe `begin` (default: the recognition box), fixed `end`, `begin_offset`/`end_offset`, `duration` (default 200), `starting` (default 0) | strokes overlapping in time are several fingers at once (INFO); everything must end within 10 s; `end_hold` ignored (WARN); `only_hover`, multi-point `end`, > 10 strokes, bad numbers are UNSUPPORTED |
| `Key` / `ClickKey` 3, 4, 187, 83 | Home, Back, Recents (APP_SWITCH), open notifications (NOTIFICATION; opens, does not toggle) | accessibility global actions; only the first code of a list is pressed (WARN); other key codes unsupported |
| `InputText` | set text on the focused field | |
| `StartApp` | launch app (only if the app is on the allowlist at run time) | |
| `StopTask` | terminal step: run ends with `done` | |
| `DoNothing` | wait-for-recognition step | |
| `next` / `interrupt` / `on_error` | graph edges | `[JumpBack]` and other prefixes are treated as a plain link (WARN) |
| `enabled: false` | skipped | as MaaFramework does |
| `pre_delay` / `post_delay` | replaced by condition waits (frame stable + learned time bounds) | INFO |
| `roi` naming another node | whole screen | WARN |

### What is not supported (reported, never silently skipped)

`ColorMatch` with `method` other than 4/40/6, `NeuralNetworkClassify`, `NeuralNetworkDetect`, `Custom` recognition, `Custom` and
`StopApp` actions (no root), key codes other than 3/4/187/83 (accessibility cannot inject other keys),
Swipe without a fixed end, `MultiSwipe` with `only_hover` or multi-point ends,
template `green_mask`/`method`/`order_by`/`index`, `rate_limit`, `timeout`, `focus` and other
fields not listed above. The last group of fields is ignored, and not every ignored field gets a
report line.

A node with an unsupported recognition or action is still imported as a step. It becomes an
**ask user** step whose note starts with `UNSUPPORTED:`, and an `UNSUPPORTED` line is added to the
import report. Unsupported steps are shown in red in the install preview and the preview sandbox
(with an *Import report* button). When the auto runner reaches one, it stops and asks you on screen
instead of guessing. Missing nodes referenced by `next` are `ERROR` lines.

### Runner semantics (auto run)

The *Run mode (auto)* button (sandbox) and daemon `run_mode` run a mode MaaFramework-style:

1. Observe the screen and check the current candidates (the entry, then the `next` list) in order.
   The first recognised one is executed.
2. If none is recognised within the learned bound: first any *ask user* candidate without a
   precondition (typically an `UNSUPPORTED` import, which therefore never pre-empts a real
   candidate), then the `interrupt` nodes (returning to the same candidates after they finish),
   then `on_error`. If those fail too, stop with `escalated` and do not act. The watchdog
   (45 s of nothing recognised, reset at every switch) is only a backstop behind this.
3. After an action, wait for the post-condition (frame stable / keyframe change; on Android 8–10,
   which cannot take screenshots, "no loading indicator" replaces "frame stable"), then continue
   with that node's `next`. `StopTask` or a node without `next` ends the run with `done`.

Every action is gated by: the global pause, the kill switch, the allowlist (actions only inside
allowlisted apps), a max-steps budget (default 200) and a watchdog. A floating **AUTO RUN** panel
with a Stop button stays on screen while the mode runs.

### Limits, honestly

This is an **importer plus a basic-node runner subset**, not a MaaFramework port. MaaEnd, MAA and
similar projects rely on custom recognizers and actions, neural networks, on-device OCR and precise
full-resolution matching. Those parts do not run here. Expect large real-world resource packs to
import with many `UNSUPPORTED` steps, and plan to edit them in the sandbox. Template matching works on
a downscaled screenshot (needs Android 11+ for screenshots) and is tuned for UI-sized targets, not
pixel-exact game sprites. Matching is resolution-normalised, so very different aspect ratios can
shift search areas. None of this has been verified against real MaaEnd/MAA packages on a device yet.

## 4. Backups (`kind: "backup"`)

```
musebridge.json                 manifest, kind "backup" (always sealed with file hashes + checksum)
settings.json                   daemon host/port, device label, pause, allowlist, ADB notes (no token)
token.enc.json                  only when "Include pairing token" was ticked
storyboards/<id>/graph.json     every storyboard (keyframe, teach-mode and installed modes) with full version history
storyboards/<id>/*.png|jpg      template crops (incl. `<step>_altN.png` extra templates) and recorded frames
packages/installed.json         installed-package metadata
```

* The daemon pairing token is **not** included by default. If you opt in, it is encrypted with your
  passphrase: PBKDF2-HMAC-SHA256 (120,000 iterations, random salt) → AES-256-GCM (random IV).
  The passphrase is not stored anywhere.
* Restore checks format, version and **every** checksum (status must be VERIFIED), parses every
  graph and refuses unexpected paths. It then shows a preview (storyboards, packages, allowlist size,
  host, whether a token is included) before asking **Merge** or **Replace**.
  * **Merge** keeps your data. Backup storyboards are added; on the same id the newer one wins. The allowlist is unioned.
  * **Replace** (asks for confirmation) makes storyboards, settings and the package list exactly the backup's,
    with two safety exceptions: a restore **never turns the global pause off**, and invalid
    allowlist entries are dropped. If Replace would switch on "allow all apps", the preview says so in red.
  * The pairing token stays as it is unless the backup contains it and you enter the passphrase.
  * A running auto run or teach session is stopped before the storyboard folder is swapped.
  * Restored files are written to a staging folder and swapped in. A wrong passphrase aborts before anything changes.
* Backups are refused by Share / Import and Packages, and share/maa packages are refused by Restore.

## 5. Example

[`examples/packages/synthetic-maa-demo/`](../examples/packages/synthetic-maa-demo) (folder) and
`examples/packages/synthetic-maa-demo.musebridge` (zip) are generated by
`examples/build_example_package.py`. The example is fully synthetic: the placeholder app
`com.example.demo` does not exist, the images are flat shapes and the source is example.org. It
shows template match, OCR text, swipe, Back key, branching `next`/`interrupt`/`on_error`, `StopTask`
and one deliberately unsupported `ColorMatch` node. `python3 examples/build_example_package.py --check`
verifies the checked-in files. The JVM test `ExamplePackageTest` and the daemon tests also verify
and import it.

From the daemon console: `install examples/packages/synthetic-maa-demo.musebridge`, then `modes`
and `run <id>` (each needs your approval on the phone).

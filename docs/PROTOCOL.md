# Muse Bridge protocol (v1)

The phone is the **client**; the agent-machine daemon (`server/bridge_daemon.py`) is the **server**.
Transport: one plain TCP connection, UTF-8, **newline-delimited JSON** — every line is exactly
one JSON object with a string field `type`. Newlines inside strings are escaped by the JSON
encoder, so a raw `\n` always ends a frame. Lines longer than 4 MiB are rejected.

All coordinates are **normalized** to the screen: `(0,0)` is top-left, `(1,1)` bottom-right.
All examples use synthetic values (`192.0.2.10`, token `change-me`).

> Transport security: the token never crosses the wire (HMAC challenge below), but the
> payload is not encrypted. Use it on a trusted LAN, through `adb reverse`, or inside an SSH
> tunnel / VPN. TLS is on the "not yet" list.

## 1. Handshake

```
daemon → phone   {"type":"challenge","nonce":"9f2c…(32 hex)","server":"muse-bridge-daemon","protocol":1}
phone  → daemon  {"type":"hello","device":"phone","app_version":"0.1.0","proof":"<hex>","protocol":1,
                  "capabilities":["layout","gestures","screenshot","affirm","chat","graph_patch"]}
daemon → phone   {"type":"hello_ok","session":"a1b2c3d4e5f6"}
              or {"type":"auth_error","reason":"bad token proof"}   (then the daemon closes)
```

`proof = hex(HMAC-SHA256(key = token, message = nonce))`. The daemon compares in constant time.
`device` is a free label typed by the user (no hardware identifiers). After `auth_error` the
phone stops reconnecting until the user changes the settings. One phone at a time: a new
authenticated connection replaces the previous one.

Reconnect: the phone retries with exponential backoff (1 s → 60 s, with jitter). The daemon pings
every ~15 s; the phone drops the link after 60 s of silence.

## 2. Daemon → phone

| type | fields | phone behaviour |
|---|---|---|
| `ping` | `id` | replies `pong` with the same `id` |
| `request_state` | `id` | replies `state` with the same `id` |
| `action` | `plan` (see §4) | runs the plan, replies `action_result` |
| `affirm` | `id`, `question`, `options[]` (`label`, `plan` or `null`), `timeout_ms` (1000–300000, default 15000) | shows the overlay; replies `affirm_result` |
| `chat` | `id`, `text`, `from` (`"agent"`), `context` (object or null) | shown in *Chat with agent* |
| `graph_patch` | `id`, `storyboard`, `ops[]` (see §6), `note` | applies as a new storyboard version; replies `graph_patch_result` |
| `pause` | `reason` | sets the global pause flag (no actions, no layout) |
| `resume` | — | clears the pause flag |
| `stop` | `reason` | pauses, cancels everything and stops the bridge service (the accessibility service stays on; only the on-phone emergency stop turns it off) |
| `install_package` | `id`, exactly one of `url` (http/https; GitHub repo URLs become their default-branch zip) or `data_b64` (base64 zip), `sha256` (optional hex of the zip; strongly recommended), `note` (shown to the user) | downloads/decodes, fully validates (see docs/PACKAGES.md), then asks the user in the **affirmation overlay** (Install / Cancel, 60 s). Installs only on an explicit tap; never adds apps to the allowlist. Replies `install_result` |
| `list_modes` | `id` | replies `modes` |
| `run_mode` | `id`, `storyboard`, `max_steps` (1–2000, default 200) | asks the user in the overlay (Run / Cancel, 45 s), then runs the mode with the auto runner; sends `event` `mode_progress` per action and one final `run_result` |
| `stop_mode` | `id` | stops the running mode; replies `run_result` with status `stopping` or `idle` |

Examples:

```json
{"type":"action","plan":{"id":"p7","ttl_ms":10000,"actions":[{"do":"tap_text","text":"Settings"},{"do":"wait","until":{"cond":"frame_stable","stable_ms":600,"max_diff":0.02},"timeout_ms":5000}]}}
{"type":"affirm","id":"a3","question":"Open settings?","timeout_ms":15000,"options":[{"label":"Open","plan":{"id":"p8","ttl_ms":25000,"actions":[{"do":"tap_text","text":"Settings"}]}},{"label":"Skip","plan":null}]}
{"type":"graph_patch","id":"g2","storyboard":"sbm4x1z","note":"stricter","ops":[{"op":"set_threshold","step":"s1k2","value":0.8}]}
{"type":"install_package","id":"i1","url":"https://example.org/synthetic-maa-demo.zip","sha256":"<64 hex chars>","note":"demo routine"}
{"type":"run_mode","id":"r1","storyboard":"pkgm4x1z_0","max_steps":100}
```

Inline `data_b64` installs must fit in one line (4 MB limit), so the reference daemon caps inline
packages at 2 MB and computes `sha256` itself; host bigger packages and send a `url`.

## 3. Phone → daemon

| type | fields | when |
|---|---|---|
| `hello` | see §1 | handshake |
| `pong` | `id` | answer to `ping` |
| `status` | `paused`, `accessibility`, `overlay`, `allowlist` (count, `-1` = all apps), `screenshots` | after connect and when pause changes |
| `state` | `id`, `package`, `paused`, `allowed`, `note`, `tree` (see §5 or `null`) | answer to `request_state`, or sent manually from the Layout viewer |
| `event` | `kind`, `data` | `window_changed` `{package, class}` for allowlisted apps; `emergency_stop` `{reason}`; `mode_progress` `{storyboard, step, name, executed}` during a `run_mode` |
| `action_result` | `plan`, `status`, `detail`, `executed` (number of actions completed) | after an `action` |
| `affirm_result` | `id`, `choice` (index or `null`), `label`, `status`, `detail` | after an `affirm` |
| `graph_patch_result` | `id`, `status` (`applied`/`rejected`), `version`, `detail` | after a `graph_patch` |
| `chat` | `id`, `text`, `from` (`"user"`), `context` | user message; from the sandbox, `context` holds the storyboard summary (id, version, steps with id/name/instruction/region/threshold/risk/text/conditions/last score) so the agent can answer with a `graph_patch` |
| `install_result` | `id`, `status`, `package` (name or null), `version`, `storyboards[]` (`id`, `name`, `steps`), `report[]` (import report lines, e.g. `UNSUPPORTED [Node]: recognition ColorMatch`), `detail` | after `install_package` |
| `modes` | `id`, `modes[]` (`id`, `name`, `source`, `steps`, `package` or null, `unsupported` count) | after `list_modes` |
| `run_result` | `id`, `storyboard`, `status`, `steps` (actions executed), `detail` | end of a `run_mode`, or answer to `stop_mode` |
| `error` | `code`, `detail` | `bad_message`, `handler_error`, `unsupported` |

`state` is refused with `tree: null` when automation is paused (`note: "paused"`) or the
foreground app is not on the allowlist (`allowed: false`). It is also refused when the
accessibility service is off.

### Result statuses

`action_result.status`: `ok`, `failed`, `blocked` (foreground app not allowlisted), `paused`,
`expired` (plan TTL passed; nothing more runs), `cancelled` (pause/emergency stop).

`install_result.status`: `installed`, `declined` (user tapped Cancel or Ignore), `timeout` (no
answer, **nothing installed**), `superseded` (another question replaced the approval overlay;
nothing installed), `rejected` (checksum mismatch, SHA-256 differs from `sha256`, or no
installable mode), `failed` (download/format error or no overlay available).

`run_result.status`: `done` (reached StopTask or the end), `declined` / `timeout` / `superseded`
(user did not approve; nothing ran), `stopped` (user, daemon `stop_mode`, kill switch, or the user refused an ask-user step),
`escalated` (nothing recognisable for too long, or the screen did not settle), `blocked` (foreground app
not allowlisted), `paused`, `max_steps`, `failed`; `stopping` / `idle` answer `stop_mode`.

`affirm_result.status`: `executed` (option plan ran fully), `chosen` (option had no plan),
`timeout` (no answer, **no action**), `dismissed` (user pressed Ignore, **no action**),
`superseded` (a newer `affirm` replaced it), `failed`, or any action status above
(`blocked`, `expired`, `paused`, …) when the option's plan was refused.

Option plans keep their own `ttl_ms`, counted from when the phone **received** the `affirm`, so a
plan with a TTL shorter than the question's `timeout_ms` can expire while the question is still on
screen (the tap then reports `expired` and nothing runs). The reference daemon's `affirm_msg()`
therefore raises every option plan's TTL to at least `timeout_ms + 10000`.

## 4. Action plans

```json
{"id":"p1","ttl_ms":10000,"actions":[ … ]}
```

The plan expires `ttl_ms` (500–600000) after the phone **received** it. Before every action the
phone re-checks pause, allowlist and expiry, so a delayed plan is refused rather than executed
late. Actions run in order; the first failure stops the plan.

| `do` | fields |
|---|---|
| `tap` | `x`, `y` |
| `swipe` | `x1`, `y1`, `x2`, `y2`, `ms` (1–10000, default 300) |
| `hold` | `x`, `y`, `ms` (default 800) |
| `back` | — |
| `home` | — |
| `set_text` | `text`, `target` (optional: match against hint / description / view id; default = focused field). Password fields are never targeted. |
| `tap_text` | `text` — clicks the node whose text/description matches (exact first, then contains) |
| `wait` | `until` (condition, §7), `timeout_ms` (100–60000). Keyframe conditions are only evaluated inside storyboard runs; in daemon plans they fail with a clear message. |

## 5. Layout tree

`state.tree`:

```json
{"package":"com.example.notes","w":1080,"h":2400,"count":42,"truncated":false,
 "root":{"c":"FrameLayout","b":[0,0,1,1],"ch":[
   {"c":"Button","t":"New note","id":"fab_new","b":[0.80,0.88,0.95,0.95],"k":1},
   {"c":"EditText","id":"password","b":[0.1,0.3,0.9,0.36],"e":1,"p":1}
 ]}}
```

| key | meaning |
|---|---|
| `c` | class name without package |
| `t` | text (max 300 chars). **Never present for password fields.** |
| `d` | content description |
| `id` | view id without the package prefix |
| `b` | `[left, top, right, bottom]` normalized |
| `k` / `e` / `s` | clickable / editable / scrollable (present only when true) |
| `x` | checked state `0`/`1` (checkable nodes only) |
| `p` | password field (content not read) |
| `ch` | children |

Invisible nodes are skipped, uninteresting containers are flattened, and the tree is capped at
600 nodes / depth 40 (`truncated: true`).

## 6. Graph patch ops

| `op` | fields |
|---|---|
| `set_threshold` | `step`, `value` (0.40–1.0) — also updates that step's own keyframe condition |
| `set_instruction` | `step`, `value` (`tap_center`, `wait_appear`, `wait_disappear`, `never_tap`, `back`, `ask_user`, `swipe`, `hold`) — resets default pre/post conditions |
| `set_text` | `step`, `value` (string or null) |
| `set_risk` | `step`, `value` (`navigation`, `normal`, `risky`) |
| `rename` | `step`, `value` |
| `move` | `step`, `index` (new 0-based position) |
| `delete` | `step` |
| `set_region` | `step`, `polygon` (`[[x,y],…]`, ≥ 3 points) |
| `set_conditions` | `step`, `pre` and/or `post` (condition arrays) |

A patch is all-or-nothing: if any op fails (unknown step, bad value) nothing changes and
`graph_patch_result.status` is `rejected`. Applied patches become a new version that the user can
undo in the Preview sandbox.

## 7. Wait conditions

| `cond` | fields | satisfied when |
|---|---|---|
| `keyframe_visible` | `step`, `min_score` | the step's keyframe scores ≥ `min_score` |
| `keyframe_gone` | `step`, `max_score` (default 0.40) | the keyframe scores < `max_score` |
| `text_visible` | `text` | some on-screen text matches (similarity ≥ 0.80) |
| `text_gone` | `text` | no on-screen text matches |
| `loading_gone` | — | no progress-bar class and no short "loading…/memuat…" text |
| `frame_stable` | `stable_ms`, `max_diff` | consecutive screenshots differ ≤ `max_diff` for `stable_ms` (needs Android 11+) |
| `color_match` | `roi` (normalized `[l,t,r,b]`, default whole screen), `ranges` (`[[lr,lg,lb,ur,ug,ub], …]`), `min_fraction` (0..1 of the frame's pixels), `inverse` | at least `max(1, ⌈min_fraction × frame pixels⌉)` pixels in `roi` fall in any range (with `inverse`: fewer than that); evaluated on a downscaled screenshot (needs Android 11+) |

Timing is always condition-based: wait bounds for storyboard transitions are learned from observed
durations (p90 × 1.5 + 300 ms, clamped to 0.8–30 s, default 5 s). A watchdog escalates instead
of acting when the screen stays unrecognized. Lag therefore makes the phone wait longer; it never
causes an early tap.

## 8. Similarity scores (for reference)

`score = weighted(template 0.55, text 0.20, color 0.15, position 0.10)`; the text weight is left
out when a step has no expected text. Scores ≥ **0.40** stay candidates. Acting needs the
risk-tier threshold: navigation 0.65, normal 0.75, risky 0.90 **and** matching text. A user
threshold can only make a step stricter.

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
                  "capabilities":["layout","gestures","screenshot","affirm","chat","graph_patch",
                                  "daemon_screenshot","keyframe_wait"]}
daemon → phone   {"type":"hello_ok","session":"a1b2c3d4e5f6"}
              or {"type":"auth_error","reason":"bad token proof"}   (then the daemon closes)
```

`proof = hex(HMAC-SHA256(key = token, message = nonce))`. The daemon compares in constant time.
The capability list is longer on newer builds. 0.2.0 also advertises `messages` (§9),
`ready_options` (executable message options and affirms with a screen condition, §9.1) and
`timeline` (recording batches, §10). The daemon must not depend on a capability the phone did
not advertise.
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
| `affirm` | `id`, `question`, `options[]` (`label`, `plan` or `null`, optional `risk`), `timeout_ms` (1000–300000, default 15000), optional `screen` {`package`, `text`} | 0.2.0+: queued as a ready option behind the edge handle (badge), re-checked before running (see §9.1); without accessibility or during an emergency stop it falls back to the overlay. Replies `affirm_result` |
| `chat` | `id`, `text`, `from` (`"agent"`), `context` (object or null) | shown in *Chat with agent* |
| `graph_patch` | `id`, `storyboard`, `ops[]` (see §6), `note` | applies as a new storyboard version; replies `graph_patch_result` |
| `pause` | `reason` | sets the global pause flag (no actions, no layout) |
| `resume` | — | clears the pause flag |
| `stop` | `reason` | pauses, cancels everything and stops the bridge service (the accessibility service stays on; only the on-phone emergency stop turns it off) |
| `install_package` | `id`, exactly one of `url` (http/https; GitHub repo URLs become their default-branch zip) or `data_b64` (base64 zip), `sha256` (optional hex of the zip; strongly recommended), `note` (shown to the user) | downloads/decodes, fully validates (see docs/PACKAGES.md), then asks the user in the **affirmation overlay** (Install / Cancel, 60 s). Installs only on an explicit tap; never adds apps to the allowlist. Replies `install_result` |
| `list_modes` | `id` | replies `modes` |
| `run_mode` | `id`, `storyboard`, `max_steps` (1–2000, default 200) | asks the user in the overlay (Run / Cancel, 45 s), then runs the mode with the auto runner; sends `event` `mode_progress` per action and one final `run_result` |
| `stop_mode` | `id` | stops the running mode; replies `run_result` with status `stopping` or `idle` |
| `screenshot` | `id`, `max_width` (160–720, default 540) | captures **one** downscaled JPEG, only if every gate in §3.1 holds; replies `screenshot_result` |
| `timeline_ack` | `batch`, `status` (`stored` / `duplicate`) | marks a queued recording batch as acknowledged (see §10); unknown batch ids are ignored |

Examples:

```json
{"type":"action","plan":{"id":"p7","ttl_ms":10000,"actions":[{"do":"tap_text","text":"Settings"},{"do":"wait","until":{"cond":"frame_stable","stable_ms":600,"max_diff":0.02},"timeout_ms":5000}]}}
{"type":"affirm","id":"a3","question":"Open settings?","timeout_ms":15000,"options":[{"label":"Open","plan":{"id":"p8","ttl_ms":25000,"actions":[{"do":"tap_text","text":"Settings"}]}},{"label":"Skip","plan":null}]}
{"type":"graph_patch","id":"g2","storyboard":"sbm4x1z","note":"stricter","ops":[{"op":"set_threshold","step":"s1k2","value":0.8}]}
{"type":"install_package","id":"i1","url":"https://example.org/synthetic-maa-demo.zip","sha256":"<64 hex chars>","note":"demo routine"}
{"type":"run_mode","id":"r1","storyboard":"pkgm4x1z_0","max_steps":100}
{"type":"screenshot","id":"x1","max_width":540}
{"type":"action","plan":{"id":"p9","ttl_ms":15000,"actions":[{"do":"wait","until":{"cond":"keyframe_visible","graph":"sbm4x1z","step":"s1k2","min_score":0.8},"timeout_ms":8000}]}}
```

Inline `data_b64` installs must fit in one line (4 MB limit), so the reference daemon caps inline
packages at 2 MB and computes `sha256` itself; host bigger packages and send a `url`.

## 3. Phone → daemon

| type | fields | when |
|---|---|---|
| `hello` | see §1 | handshake |
| `pong` | `id` | answer to `ping` |
| `status` | `paused`, `accessibility`, `overlay`, `allowlist` (count, `-1` = all apps), `screenshots` (device can capture), `daemon_screenshots` (user allows the `screenshot` command), `a11y_generation` (service connect count this process), `a11y_restarting` (enabled, momentarily unbound, system rebinding); since 0.2.4 optionally `recording` (`off`/`recording`/`paused`), `recording_reason` (`user`, `accessibility_restarting`, `automation_paused` since 0.2.5 — recording is running but automation is paused so nothing is captured; `emergency_stop` transiently while stopping, …) and `a11y_diag` (see below) | after connect, on every accessibility connect/disconnect, on recording start/pause/resume/stop, when pause changes, when the user flips *Allow daemon screenshots*, and on request (`session_cmd` with `command: "status"`) |
| `state` | `id`, `package`, `paused`, `allowed`, `note`, `tree` (see §5 or `null`) | answer to `request_state`, or sent manually from the Layout viewer |
| `event` | `kind`, `data` | `window_changed` `{package, class}` for allowlisted apps; `emergency_stop` `{reason}`; `mode_progress` `{storyboard, step, name, executed}` during a `run_mode`; `timeline_batch` (see §10) when the user sends a reviewed recording range; `choice_result` `{id, label, status, detail, started_at, updated_at}` for every ready-option/shadow/run outcome shown on the handle (also kept in the phone result history); `shadow_result` `{storyboard, acting, summary}`; `run_result` `{storyboard, status, steps, detail}` for a handle-started run |
| `action_result` | `plan`, `status`, `detail`, `executed` (number of actions completed) | after an `action` |
| `affirm_result` | `id`, `choice` (index or `null`), `label`, `status`, `detail` | after an `affirm` |
| `graph_patch_result` | `id`, `status` (`applied`/`rejected`), `version`, `detail` | after a `graph_patch` |
| `chat` | `id`, `text`, `from` (`"user"`), `context` | user message; from the sandbox, `context` holds the storyboard summary (id, version, steps with id/name/instruction/region/threshold/risk/text/conditions/last score) so the agent can answer with a `graph_patch` |
| `install_result` | `id`, `status`, `package` (name or null), `version`, `storyboards[]` (`id`, `name`, `steps`), `report[]` (import report lines, e.g. `UNSUPPORTED [Node]: recognition ColorMatch`), `detail` | after `install_package` |
| `modes` | `id`, `modes[]` (`id`, `name`, `source`, `steps`, `package` or null, `unsupported` count) | after `list_modes` |
| `run_result` | `id`, `storyboard`, `status`, `steps` (actions executed), `detail` | end of a `run_mode`, or answer to `stop_mode` |
| `screenshot_result` | `id`, `status`, `detail`, `package` (foreground app), `format` (`"jpeg"` or null), `width`, `height`, `data_b64` (base64 JPEG, only when `status` is `ok`) | after `screenshot` |
| `error` | `code`, `detail` | `bad_message`, `handler_error`, `unsupported` |

`state` is refused with `tree: null` when automation is paused (`note: "paused"`) or the
foreground app is not on the allowlist (`allowed: false`). It is also refused when the
accessibility service is off.

`status.a11y_diag` (0.2.4+, omitted by older apps) is a compact accessibility churn
diagnosis built from a bounded, persistent ring of transitions on the phone (last 80, kept across
process restarts). It never contains screen content, typed text, tokens or other apps' package
names (other enabled accessibility services are only counted). Keys: `v`, `pid`,
`proc_uptime_s`, `gen`, `bound`, `listed` (our entry in Android's enabled services), `a11y_flag`,
`others`, `rec`, `rec_reason`, `battery_exempt`, `bg_restricted`, `last_connect_t`,
`last_disconnect_t`, `last_disconnect` (cause), `last_gap_ms` (away time before the last
reconnect), `disconnects` (cause → count: `unbind_while_enabled` = the system unbound the service
while it stayed enabled, `disabled_in_settings`, `disable_self` = emergency stop), `connects`,
`crashes`, `last_exit` (Android's `ApplicationExitInfo` reason of an earlier process, e.g.
`user_requested` = force stop), `last_exception` (class + first own frame, never the message),
`last_trigger`, `recent` (≤ 12 short lines). The daemon console prints it with `diag`; the local
control socket's `status` op returns it under `phone`.

### 3.1 Daemon screenshots

`screenshot` is refused (`screenshot_result.status: "refused"`, `detail` starts with the code) unless
**all** of these hold, checked in this order:

| code | gate |
|---|---|
| `disabled` | the user turned on **Allow daemon screenshots** on the dashboard (default OFF; the emergency stop turns it off again; never restored from a backup; the daemon cannot change it) |
| `kill_switch` | the emergency stop has not been used since the user last resumed automation on the phone (a daemon `resume` does not clear it) |
| `paused` | automation is not paused |
| `accessibility_off` | the accessibility service is running |
| `unsupported` | Android 11 (API 30) or newer |
| `blocked` | the foreground app is on the allowlist (same rule as actions) |
| `password_field` | no password field anywhere in the layout tree of the active window or of any other window the service can see. Hidden fields count too. A missing or very large tree (> 2400 nodes) counts as "maybe" and is refused |
| `rate_limited` | at most one daemon screenshot per second (`detail` says when to retry) |

The gates are checked again after the capture. If the screen changed in between (another app
came to the front, a password field appeared), the frame is discarded and the reply is `refused`
with `changed` or the failing code. The image is the full screen scaled to at most `max_width`
pixels wide (never upscaled), JPEG quality 70. Muse Bridge's own overlays may show in it.
`status: "failed"` means the system refused the capture (e.g. too frequent) or encoding failed.
Every request is written to the phone's log. Frames are never streamed.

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
| `recents` | — (accessibility global action "recent apps") |
| `notifications` | — (opens the notification shade) |
| `multi_swipe` | `swipes` (1–10 objects: `x1`, `y1`, `x2`, `y2`, `start_ms` (≥ 0, default 0), `ms` (default 300)); dispatched as one gesture, strokes overlapping in time are several fingers; every stroke must end within 10000 ms |
| `set_text` | `text`, `target` (optional: match against hint / description / view id; default = focused field). Password fields are never targeted. |
| `tap_text` | `text` — clicks the node whose text/description matches (exact first, then contains) |
| `wait` | `until` (condition, §7), `timeout_ms` (100–60000). Keyframe conditions in daemon plans must carry `graph` (see §7). |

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
| `keyframe_visible` | `step`, `min_score` (default 0.65), `graph` (daemon plans only) | the step's keyframe scores ≥ `min_score` |
| `keyframe_gone` | `step`, `max_score` (default 0.40), `graph` (daemon plans only) | the keyframe scores < `max_score` |
| `text_visible` | `text` | some on-screen text matches (similarity ≥ 0.80) |
| `text_gone` | `text` | no on-screen text matches |
| `loading_gone` | — | no progress-bar class and no short "loading…/memuat…" text |
| `frame_stable` | `stable_ms`, `max_diff` | consecutive screenshots differ ≤ `max_diff` for `stable_ms` (needs Android 11+) |
| `color_match` | `roi` (normalized `[l,t,r,b]`, default whole screen), `method` (`rgb` default, `hsv`, `gray`), `ranges` (`[[l1,l2,l3,u1,u2,u3], …]` in RGB or HSV — H 0..179, S/V 0..255, lower hue > upper hue wraps through red — or `[[l,u], …]` for grey), `min_fraction` (0..1 of the frame's pixels), `inverse` | at least `max(1, ⌈min_fraction × frame pixels⌉)` pixels in `roi` fall in any range (with `inverse`: fewer than that); evaluated on a downscaled screenshot (needs Android 11+) |

**Keyframe conditions in daemon `wait` actions.** Inside a storyboard run, `step` refers to the
running graph and `graph` is left out (ignored if present), exactly as before. In a daemon plan
`graph` (the storyboard id from `list_modes`) is required. The phone loads that step's stored
keyframe crop and mask. It captures frames the same way the auto runner does (screenshot
downscaled to 360 px, matched at 192 px) and scores them with the similarity engine.

The wait fails with a clear `detail` when `graph` is missing, the storyboard or step is unknown,
the step has no keyframe image, or the device is below Android 11. It never passes silently.

Frames are only taken while an allowlisted app is in front. Otherwise `keyframe_visible` counts
as not met and `keyframe_gone` as unknown; at the timeout that ends as "could not be scored",
never as gone. A timeout `detail` includes the last score. Pause and the emergency stop cancel
the wait, and the plan TTL is checked before the wait starts, as for every action.

Timing is always condition-based: wait bounds for storyboard transitions are learned from observed
durations (p90 × 1.5 + 300 ms, clamped to 0.8–30 s, default 5 s). A watchdog escalates instead
of acting when the screen stays unrecognized. Lag therefore makes the phone wait longer; it never
causes an early tap.

## 8. Similarity scores (for reference)

`score = weighted(template 0.55, text 0.20, color 0.15, position 0.10)`; the text weight is left
out when a step has no expected text. Scores ≥ **0.40** stay candidates. Acting needs the
risk-tier threshold: navigation 0.65, normal 0.75, risky 0.90 **and** matching text. A user
threshold can only make a step stricter.

## 9. Session discussion channel (edge handle ↔ daemon ↔ Muse)

A two-way thread lives behind the edge handle on the phone (0.2.0 replaced the old session
dock): the handle shows a badge, the rail shows ready options, and typing happens in the
normal *Compose* screen because overlays never take keyboard focus. The path is
**Muse Bridge overlay ↔ bridge daemon ↔ the Muse process**. No browser or muse.ai page is ever
opened. The physical link is the normal daemon connection: adb reverse, SSH tunnel,
VPN/Tailscale, or a configured daemon host. Phones that support it advertise the capability `messages`.

### Message model (`engine/Messages.kt`)
- Types: `info`, `question` (needs certainty), `data_request` (needs data or a special instruction),
  `quick_choice` (options; each option may carry `plan`, the label of an action plan Muse
  prepared in advance), and `affirmation` (an action plan to confirm).
- Fields: `id`, `thread`, `dir` (`muse_to_user`/`user_to_muse`), `type`, `text`, `options`, `urgent`,
  `created_at`, `status`, `reply_to`, `context` {`target`, `storyboard`, `step`, `phase`}.
- Status only moves forward: `queued_locally` → `delivered_to_daemon` → `read_by_muse`. Incoming
  questions end as `replied` or `timed_out`, and messages can also end as `failed`. `read_by_muse`
  is set **only** by an explicit `msg_ack {read:true}`.
- **A timeout or an ignored question means no action.** The question becomes `timed_out`, can no
  longer be answered, and the session stays paused/waiting at its safe point. Nothing guesses.
- Nothing from the screen is attached: no screenshots and no field values (passwords are never
  read). The context is session metadata only.
- The thread is persisted on the phone, so the queue survives process death (MIUI).

### Wire messages
| Direction | Message | Meaning |
|---|---|---|
| daemon → phone | `msg_send {id, thread, msg_type, text, options?, urgent?, timeout_s?, context?, screen?}` | Badge on the edge handle; options with an `action_plan` appear as ready options in the rail (§9.1). Urgent marks the handle and never takes over the whole screen |
| phone → daemon | `event msg_delivered {id, thread}` | The phone stored it; the daemon removes it from its outbox |
| phone → daemon | `event msg_reply {id, reply_id, thread, type, text, choice?, choice_label?, plan?, result?, timestamp, context}` | User answer. `id` is the question id. `result` {`status`, `detail`, `executed`} is present when the choice had an executable plan (or was refused, see §9.1) |
| phone → daemon | `event msg_user {id, thread, text, timestamp, context}` | A message or instruction the user started from Compose (edge handle → *Message Muse*) |
| phone → daemon | `event msg_timeout {id, thread, action:"none"}` | An unanswered question expired. Nothing was done |
| daemon → phone | `msg_ack {id, read:false}` | Sent automatically by the daemon when it queues a reply/user message → `delivered_to_daemon` |
| daemon → phone | `msg_ack {id, read:true}` | Explicit read by the Muse process (`bridge_daemon.py ack <id>`) → `read_by_muse` |

Offline: the phone keeps unacknowledged outgoing messages as `queued_locally` and resends all of them
in creation order whenever the bridge authenticates. The daemon dedupes by id. The daemon keeps its
own persistent outbox and read-ack queue (`~/.muse-bridge/messages.json`) and flushes them when the phone connects.
Older phones and daemons ignore these types (unknown `event` kinds are already ignored),
so existing messages are unchanged.

### 9.1 Ready options (affirmation-first, capability `ready_options`)

A message option may carry the action plan itself, so that a single tap runs it locally with no
new Muse inference:

```json
{"type":"msg_send","id":"m7","thread":"t_m7","msg_type":"quick_choice","text":"Open Wi-Fi settings?",
 "screen":{"package":"com.example.settings","text":"Network"},
 "options":[{"label":"Open","plan":null,"risk":"navigation",
             "action_plan":{"id":"p1","ttl_ms":60000,"actions":[{"do":"tap_text","text":"Wi-Fi"}]}},
            {"label":"Not now","plan":null}]}
```

- Option fields: `label`, `plan` (older label-only string or `null`), optional `action_plan`
  (a §4 plan) and optional `risk`: `navigation` (default), `normal`, `risky`, `account` or
  `payment`. The last three run only after a **press-and-hold** of 600 ms; a plain tap does nothing.
- `screen` {`package`, `text`} is the screen the plan was computed for. The reference daemon
  refuses executable options without `screen.package` and allows at most **3** choices on such a
  message. `text` is optional: a case-insensitive substring of a visible, non-editable text.
- The phone shows the option only while the condition's package is in front, and **re-checks
  everything right before running**, in this order: expiry, kill switch, pause, accessibility,
  allowlist, screen condition. Results:
  - `ok`: the plan runs, and `msg_reply.result.status` is `executed`, `failed`, `blocked`,
    `paused`, `expired` or `cancelled`. `executed` counts the completed actions.
  - `paused`, `not_allowed`, `screen_changed` or `no_accessibility`: nothing runs, the option
    stays offered and the user may fix the situation and tap again. Nothing is reported yet.
  - `expired` or `kill_switch`: nothing runs, and this is reported as `result.status`.
  - A choice without a plan is reported as `chosen` (answer only).
- Ignoring an option, dismissing it, or letting it time out never runs anything. While a plan is
  running, the message timeout is paused so that the result reply is not pre-empted.
- `affirm` (§2) uses the same path on 0.2.0 phones: per-option `risk` and a message-level
  `screen` are accepted and reported back via `affirm_result` (`dismissed` when ignored). The
  overlay fallback (no accessibility) does **not** check the screen condition.
- Older phones ignore `action_plan`, `risk` and `screen` and see answer-only choices. Older
  daemons simply never send them.

### Daemon CLI (talks to the running `serve` over a mode-600 unix socket in the state dir)
```
bridge_daemon.py msg "text" [--type info|question|data|choice|affirmation] [--options a,b,c] [--urgent] [--timeout N] [--wait]
bridge_daemon.py options "question" --option 'LABEL=PLANSPEC' [--option …] [--options 'Not now'] \
        --screen-package com.example.settings [--screen-text Network] [--risk navigation|normal|risky|account|payment] [--wait]
bridge_daemon.py inbox [--wait N]
bridge_daemon.py ack <id>
bridge_daemon.py timeline [batch]
```
- `options` takes the same flags as `msg` and defaults to `--type choice`. `--option` is
  repeatable (at most 3 choices in total). PLANSPEC uses the console plan syntax
  (e.g. `taptext:Wi-Fi;wait:text:Network,4000`) with a 60 s plan TTL. `--risk` applies to every
  executable option of the message. `msg --option …` behaves the same.
- `--wait` on an executable option prints the reply including the local `result`.
- `msg --wait` prints the reply JSON. Exit codes: `0` replied/sent, `3` timed out (no action), `4` daemon not
  running (queued in the state file and sent when `serve` starts), `2` error.
- `inbox` prints and consumes the queued spontaneous user messages. `--wait N` waits for the next one and exits `3` if none arrives.
- `ack <id>` marks the message `read_by_muse` on the phone. If the phone is offline, the ack is queued.
- State dir: `--state-dir` or `MUSE_BRIDGE_STATE`, default `~/.muse-bridge`.

### Token honesty
- **No Muse tokens are used** by local bridge and daemon work: the overlay, the edge handle, queueing and delivery, acks,
  capture, keyframe matching, the auto runner, gestures, affirmations and ready options that carry a prepared plan,
  local execution, timeline recording and review, and storing batches on the daemon.
- **Muse account tokens/limit are used** only when the Muse process actually reads a message and
  thinks, decides, or replies. (Claude Code building this app uses a separate Claude subscription limit.)
- The design keeps Muse calls to a minimum. Events are batched in the queue and read with one `inbox` call. The phone keeps
  local state summaries in `context`. Quick-choice/affirmation options carry prepared plans, so a tap can be carried out
  without new inference. Muse is needed only for unknown or risky situations or real discussion.

## 10. Timeline recording batches (capability `timeline`)

The user can record a bounded timeline on the phone (edge handle → *Record*, or Library →
*Recordings*), review it, select a range and press **Send to Muse**. Recording is started,
paused and stopped **only by the user on the phone**; no daemon command can start it.

What is recorded (local first, in the app's private storage, deleted after 7 days):
- Only while recording, and only for allowlisted apps in front: never Muse Bridge itself, the
  system UI or the keyboard. Leaving the allowlist or pausing records a `gap` and drops events
  until it is back.
- Event kinds:
  - `window`.
  - `click` (the tapped text).
  - `scroll` (`dx`/`dy`, summarised as a direction).
  - `edit` (*that* a field changed, never its contents; nothing at all for password fields).
  - `snapshot` (up to 40 visible non-editable texts, at most 2 per second, deduplicated).
  - `frame` (opt-in JPEG keyframe, at most one per 1.5 s, near-duplicates dropped, never while a
    password field may be visible).
  - `gap`.
- Caps: 2000 events, 120 frames and 10 minutes per recording. Recording also stops when
  accessibility goes off and on an emergency stop.

Phone → daemon, after the user presses *Send* (synthetic example):

```json
{"type":"event","kind":"timeline_batch","data":{
  "batch":"b_rec1_0","recording":"rec1","name":"Recording 14:05","from":1,"to":3,"include_frames":false,
  "events":[
    {"seq":1,"t":1700000000000,"pkg":"com.example.settings","kind":"window","text":"Settings","summary":"screen Settings"},
    {"seq":2,"t":1700000001200,"pkg":"com.example.settings","kind":"click","text":"Network","bounds":[0.1,0.3,0.9,0.36],"summary":"tap \"Network\""},
    {"seq":3,"t":1700000002500,"pkg":"com.example.settings","kind":"scroll","dy":240,"summary":"scroll down"}],
  "summary":{"recording":"rec1","name":"Recording 14:05","duration_s":3,"apps":["com.example.settings"],
             "counts":{"window":1,"click":1,"scroll":1},"taps":["Network"]}}}
```

- A batch holds at most 200 events, so a longer selected range is split into several batches.
  Bounds are normalised `[left, top, right, bottom]`.
- `summary` (a per-recording overview) is present only on the batch that starts at the
  recording's first event, so Muse reads one overview instead of every event.
- `frames[]` {`seq`, `format:"jpeg"`, `data_b64`} is present **only** when the user ticked
  *include frames* for this send. That option is off by default and allows at most 4 frames of
  400 KB or less per batch. Without it, frame events carry no file name either.

Daemon → phone:

```json
{"type":"timeline_ack","batch":"b_rec1_0","status":"stored"}
```

- **Storing:** the daemon writes the batch to `<state-dir>/timeline/<batch>.json` (mode 600,
  atomic rename) and acks with `stored` **only after the file is on disk**. Frames are decoded to
  `timeline/frames/<batch>_<seq>.jpg`, and the stored JSON lists `frame_files` instead of the base64.
- **Duplicates:** a batch id the daemon already has is acked with `duplicate` and not rewritten.
- **Malformed batches** (no `batch` id or no `events` list) are logged and **not** acked.
- **Phone side:** each batch moves `queued` → `sent` → `acked`, and is done only after its ack.
  On every (re)connect, `sent` batches go back to `queued` and are resent in order. This is safe
  because the daemon dedupes. The newest 50 acked batches are kept for display.
- **Older daemons** ignore the unknown event kind. Their batches simply stay queued on the phone.

Daemon CLI. It works whether `serve` is running or not; when it is not, it reads the files directly:

```
bridge_daemon.py timeline              # {"status":"ok","batches":[{batch, recording, name, from, to, events, frames, received_at, summary}, …]}
bridge_daemon.py timeline b_rec1_0     # {"status":"ok","batch":{…stored JSON…}}   (exit 2 if unknown)
```

The control socket also answers `{"op":"timeline"}`, and `{"op":"status"}` includes `timeline_batches`.

Token honesty: recording, review, conversion to a task or a repeat option, queueing, sending
and storing use **no Muse tokens**. Tokens are used only when the Muse process reads a stored
batch and reasons about it.

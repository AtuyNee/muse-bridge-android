# Connection options and latency

Why a session can feel slow, and what would (and would not) make it persistent.
This is a design note: the outbound-daemon and ADB-client options below are **not**
implemented yet and need an explicit decision before they are built.

## Where the latency actually was (device test, 2026-12-25)

The test path was: agent VM → Tailscale CONNECT proxy → local forwarder →
Wireless debugging (ADB) on the phone. The Muse Bridge daemon channel itself ran
over `adb reverse`, i.e. the phone connected to the daemon through that same ADB
tunnel. So ADB *was* in the path; the slowness came from what was pushed through it:

- **Full-screen PNG pulls**: ~1.5 MB at ~0.1 MB/s = 14–17 s per screenshot. That is
  a transport-throughput problem (proxy + forwarder + wireless ADB), not an ADB
  protocol problem. The daemon's own screenshot is a downscaled JPEG (≤720 px,
  typically tens of KB) and the layout tree is small JSON; both are far cheaper.
- **`uiautomator dump`** is slow to produce and large to pull; prefer the daemon
  `state` tree.
- **Auto-collapse timers** (rail 6–12 s, result strip 8–12 s) expired while a
  screenshot was still in flight, so states were missed visually. Outcomes are
  therefore also recorded in the on-phone result history and sent to the daemon as
  `choice_result` / `shadow_result` / `run_result` events — verification should
  read those, not race a screenshot. These events are **fire-and-forget**: they
  are sent only while the daemon is connected and are **lost** when it is offline
  (no outbox, no resend). The only persistent copy is the result history on the
  phone (last 5 results, survives a process kill). Only chat messages to Muse and
  answers to Muse messages are queued and resent until acked.
- **Agent thinking time** is separate again: ready options exist precisely so a
  tap runs a precomputed plan locally without waiting for inference.

Practical rule: keep ADB for recovery and install, but verify through the daemon
channel (small messages), and never pull full PNGs in a loop.

## Would an "ADB connection" option in the app make the session persistent?

Short answer: **no, not by itself.** ADB is a *local action channel* (shell,
input, screencap, install) between a computer and the phone. It does not give the
phone a stable way to reach the agent machine:

- Wireless debugging needs Wi-Fi, its port changes on every toggle/reboot, and the
  toggle itself can switch off when the phone changes or loses Wi-Fi (and after
  every reboot). The pairing (the *computer's* ADB key trusted by the phone)
  survives reboots; Wireless debugging and Shizuku do not — both must be started
  again after a reboot. An ADB client inside the app (or Shizuku) would talk to
  the phone's own `adbd` and can find the current port via mDNS *on the phone
  itself*, so the changing port stops being a problem for local use; the toggle,
  the Wi-Fi requirement and the reboot remain hard limits. It grants shell-level
  local actions, but the agent still needs a network path to the phone, which is
  the part that keeps breaking (changing port, Tailscale off, different network).
- When Tailscale is off or the phone is on another network, nothing inbound
  reaches the phone at all. Only a connection the **phone dials out** survives
  that, because outbound TCP works through NAT and most networks.

So persistence comes from the transport, not from ADB. ADB-in-app is still
useful as a *privilege* upgrade (see stage 3), just not as the session transport.

## Recommended stages

### Stage 1 — outbound daemon connection (the persistence fix)

The phone already dials out to the daemon (`DaemonClient`, reconnect with
backoff; chat messages persisted and resent until acked — result events are not).
Make that the primary path:

- Point it at a **stable endpoint**: the agent machine's Tailscale name/IP, or a
  small always-on relay/VPS the user controls. No Wireless debugging port is
  involved, so nothing changes when debugging toggles or the phone reboots.
- Keep the current queueing for what is queued today: outgoing chat messages and
  answers to Muse messages wait locally until acked and flush on reconnect;
  timeouts still mean "no action". Result events (`choice_result`,
  `shadow_result`, `run_result`) are **not** queued today and would need a
  separate decision (an outbox for them is not implemented).
- Open question for the agent side: if the agent runs in a VM behind a userspace
  Tailscale proxy (CONNECT/SOCKS, no TUN device), it can dial *out* into the
  tailnet but may not be able to *accept* inbound tailnet connections. Whether
  that VM can host the endpoint the phone dials must be tested before relying on
  it; otherwise the endpoint has to be a relay/VPS both sides dial out to.
- Add TLS (or rely on Tailscale/WireGuard encryption when the endpoint is a
  tailnet address). The token HMAC handshake already keeps the token off the wire.
- Heartbeat + reconnect status on the handle/home, so "offline, queued" is
  visible instead of silent.

Limit: if the phone has no network at all, nothing helps; work queues locally.

### Stage 2 — discovery for the ADB recovery path

For the cases where ADB is still wanted (install, recovery, screencap):

- Android 11+ Wireless debugging advertises `_adb-tls-connect._tcp` via mDNS.
  On the same LAN the agent machine can discover the current port instead of the
  user reading it out. Over Tailscale this generally does **not** work (mDNS is
  link-local multicast; tailnet traffic is unicast), so discovery helps at home,
  not remotely.
- Cache the last known `ip:port` and try it first; pairing survives reboots,
  but the port changes and Wireless debugging must be switched on again after a
  reboot or a Wi-Fi change.
- A local ADB client / Shizuku on the phone itself can always discover the port
  via mDNS (same device, same link); the toggle and Wi-Fi remain the limit.

### Stage 3 — optional ADB client / Shizuku inside the app (privilege, not transport)

An in-app ADB client (pairing with the phone's own Wireless debugging, like
Shizuku does) or Shizuku integration would let the app itself run shell-level
actions: `input`, `screencap`, `settings put` (re-enable accessibility),
install APKs, grant permissions. Benefits and costs:

- Benefits: recovery when accessibility is killed by MIUI, faster local
  screencap than the accessibility API in some cases, no computer needed for
  those actions.
- Costs: after every reboot Wireless debugging and Shizuku must be started
  again (pairing itself survives; unrooted), Wireless debugging needs Wi-Fi and
  can switch off on a Wi-Fi change, a large security surface (shell
  privilege inside the app), MIUI variance, and it still does not replace
  stage 1 for reaching the agent.
- Decision needed from the user before building this; it is deliberately not
  part of the 0.2.2 or 0.2.3 patches.

## Summary

| Option | Fixes changing ADB port? | Works with Tailscale off / other network? | Grants shell actions? |
|---|---|---|---|
| Outbound daemon to stable endpoint (stage 1) | Yes — port not used | Only to a **public relay/VPS** endpoint; a tailnet endpoint needs Tailscale on | No |
| mDNS discovery (stage 2) | On same LAN only | No | No (computer-side ADB) |
| In-app ADB / Shizuku (stage 3) | Locally yes (mDNS on the phone); needs Wi-Fi + toggle on, restart after reboot (pairing kept) | Local actions only | Yes |

Result events (`choice_result` / `shadow_result` / `run_result`) are lost while
the daemon is offline in every option above; only the phone's result history keeps
them.

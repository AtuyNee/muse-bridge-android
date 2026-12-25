#!/usr/bin/env python3
"""Muse Bridge daemon — the agent-machine side of the Muse Bridge Android app.

Python standard library only. The phone connects *to* this daemon over TCP and speaks
newline-delimited JSON (one object per line, see docs/PROTOCOL.md).

Quick start (synthetic values — pick your own token):

    python3 bridge_daemon.py gen-token
    python3 bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token change-me

Then on the phone enter the daemon host/port/token and press "Start bridge". For a phone on USB
or Wireless debugging, `adb reverse tcp:8765 tcp:8765` lets the phone use host 127.0.0.1.
Binding to 0.0.0.0 exposes the daemon to your network: only do that on a trusted LAN.
"""

from __future__ import annotations

import argparse
import base64
import hmac
import hashlib
import itertools
import json
import os
import queue
import secrets
import shlex
import socket
import sys
import threading
import time
from typing import Any, Callable, Iterable, Optional

PROTOCOL_VERSION = 1
DEFAULT_PORT = 8765
MAX_LINE_BYTES = 4 * 1024 * 1024
MAX_INBOX = 2000  # oldest unread messages are dropped beyond this (console mode never drains it)
SERVER_NAME = "muse-bridge-daemon"

# --------------------------------------------------------------------------------------------
# Framing and auth
# --------------------------------------------------------------------------------------------


class ProtocolError(ValueError):
    pass


def encode(msg: dict) -> bytes:
    """One JSON object per line. json.dumps escapes newlines inside strings, so framing is safe."""
    if "type" not in msg:
        raise ProtocolError("message needs a 'type'")
    return (json.dumps(msg, separators=(",", ":"), ensure_ascii=False) + "\n").encode("utf-8")


def decode(line: bytes | str) -> dict:
    if isinstance(line, bytes):
        if len(line) > MAX_LINE_BYTES:
            raise ProtocolError("line too long")
        line = line.decode("utf-8", errors="replace")
    try:
        msg = json.loads(line)
    except json.JSONDecodeError as exc:
        raise ProtocolError(f"bad json: {exc}") from None
    if not isinstance(msg, dict) or not isinstance(msg.get("type"), str):
        raise ProtocolError("message must be an object with a string 'type'")
    return msg


def make_proof(token: str, nonce: str) -> str:
    """HMAC-SHA256(token, nonce) hex. The token never crosses the wire."""
    return hmac.new(token.encode("utf-8"), nonce.encode("utf-8"), hashlib.sha256).hexdigest()


def verify_proof(token: str, nonce: str, proof: Any) -> bool:
    # Compare bytes: compare_digest raises TypeError on non-ASCII str, which would let a bad
    # hello kill the handler thread instead of being rejected.
    if not isinstance(proof, str):
        return False
    return hmac.compare_digest(make_proof(token, nonce).encode("ascii"), proof.encode("utf-8", "replace"))


# --------------------------------------------------------------------------------------------
# Action / message builders (coordinates are normalized 0..1)
# --------------------------------------------------------------------------------------------

_ids = itertools.count(1)


def next_id(prefix: str) -> str:
    return f"{prefix}{next(_ids)}"


def _norm(v: float, name: str) -> float:
    v = float(v)
    if not 0.0 <= v <= 1.0:
        raise ValueError(f"{name} must be a normalized coordinate in 0..1 (got {v})")
    return v


def tap(x: float, y: float) -> dict:
    return {"do": "tap", "x": _norm(x, "x"), "y": _norm(y, "y")}


def swipe(x1: float, y1: float, x2: float, y2: float, ms: int = 300) -> dict:
    return {"do": "swipe", "x1": _norm(x1, "x1"), "y1": _norm(y1, "y1"),
            "x2": _norm(x2, "x2"), "y2": _norm(y2, "y2"), "ms": int(ms)}


def hold(x: float, y: float, ms: int = 800) -> dict:
    return {"do": "hold", "x": _norm(x, "x"), "y": _norm(y, "y"), "ms": int(ms)}


def back() -> dict:
    return {"do": "back"}


def home() -> dict:
    return {"do": "home"}


def set_text(text: str, target: Optional[str] = None) -> dict:
    return {"do": "set_text", "text": text, "target": target}


def tap_text(text: str) -> dict:
    if not text:
        raise ValueError("tap_text needs text")
    return {"do": "tap_text", "text": text}


def wait_for(cond: dict, timeout_ms: int = 5000) -> dict:
    return {"do": "wait", "until": cond, "timeout_ms": int(timeout_ms)}


def keyframe_cond(graph: str, step: str, gone: bool = False, score: Optional[float] = None) -> dict:
    """Keyframe condition for a daemon wait: the storyboard (graph) and step whose stored keyframe
    the phone matches. visible: score >= min_score (default 0.65); gone: score < max_score (0.40)."""
    if not graph or not step:
        raise ValueError("keyframe condition needs a storyboard (graph) id and a step id")
    if score is not None and not 0.0 <= float(score) <= 1.0:
        raise ValueError(f"score must be within 0..1 (got {score})")
    if gone:
        return {"cond": "keyframe_gone", "graph": graph, "step": step,
                "max_score": 0.40 if score is None else float(score)}
    return {"cond": "keyframe_visible", "graph": graph, "step": step,
            "min_score": 0.65 if score is None else float(score)}


def _keyframe_spec(value: str, gone: bool) -> dict:
    """GRAPH/STEP[@SCORE] -> keyframe condition."""
    ref, _, score = value.partition("@")
    graph, sep, step = ref.partition("/")
    if not sep:
        raise ValueError("keyframe spec is GRAPH/STEP[@SCORE]")
    return keyframe_cond(graph.strip(), step.strip(), gone, float(score) if score.strip() else None)


def plan(actions: Iterable[dict], ttl_ms: int = 10_000, plan_id: Optional[str] = None) -> dict:
    return {"id": plan_id or next_id("p"), "ttl_ms": int(ttl_ms), "actions": list(actions)}


def action_msg(p: dict) -> dict:
    return {"type": "action", "plan": p}


def affirm_msg(question: str, options: list[tuple[str, Optional[dict]]], timeout_ms: int = 15_000,
               affirm_id: Optional[str] = None) -> dict:
    if not options:
        raise ValueError("affirm needs at least one option")
    # An option plan expires ttl_ms after the phone receives it, i.e. while the question is still
    # on screen. Keep every plan valid for the whole question window (+10 s), otherwise a late
    # but legitimate tap would be refused as "expired".
    min_ttl = int(timeout_ms) + 10_000
    options = [(label, None if p is None else {**p, "ttl_ms": max(int(p.get("ttl_ms", 10_000)), min_ttl)})
               for label, p in options]
    return {
        "type": "affirm",
        "id": affirm_id or next_id("a"),
        "question": question,
        "timeout_ms": int(timeout_ms),
        "options": [{"label": label, "plan": p} for label, p in options],
    }


def chat_msg(text: str, context: Optional[dict] = None) -> dict:
    return {"type": "chat", "id": next_id("c"), "text": text, "from": "agent", "context": context}


def patch_msg(storyboard: str, ops: list[dict], note: str = "agent correction") -> dict:
    return {"type": "graph_patch", "id": next_id("g"), "storyboard": storyboard, "ops": ops, "note": note}


# Inline package installs travel base64-encoded inside one JSON line, so they must stay well under
# MAX_LINE_BYTES (base64 adds a third). Bigger packages: host them and send a URL instead.
MAX_INLINE_PACKAGE_BYTES = 2 * 1024 * 1024
_SHA256_HEX = set("0123456789abcdef")


def _check_sha(sha256: Optional[str]) -> Optional[str]:
    if sha256 is None or sha256 == "":
        return None
    sha = sha256.strip().lower()
    if len(sha) != 64 or not set(sha) <= _SHA256_HEX:
        raise ValueError("sha256 must be 64 hex characters")
    return sha


def install_package_msg(url: Optional[str] = None, data: Optional[bytes] = None,
                        sha256: Optional[str] = None, note: str = "") -> dict:
    """Ask the phone to install a declarative package. The phone validates it, shows the user an
    affirmation overlay, and installs only on an explicit tap. Give exactly one of url / data."""
    if (url is None) == (data is None):
        raise ValueError("give exactly one of url or data")
    msg: dict = {"type": "install_package", "id": next_id("i"), "sha256": _check_sha(sha256), "note": note}
    if url is not None:
        if not (url.startswith("https://") or url.startswith("http://")):
            raise ValueError("package url must be http(s)")
        msg["url"] = url
    else:
        if len(data) > MAX_INLINE_PACKAGE_BYTES:
            raise ValueError(f"package too large to inline ({len(data)} bytes > {MAX_INLINE_PACKAGE_BYTES}); host it and send a URL")
        msg["data_b64"] = base64.b64encode(data).decode("ascii")
        if msg["sha256"] is None:
            msg["sha256"] = hashlib.sha256(data).hexdigest()
    return msg


def list_modes_msg() -> dict:
    return {"type": "list_modes", "id": next_id("m")}


def run_mode_msg(storyboard: str, max_steps: int = 200) -> dict:
    if not storyboard:
        raise ValueError("run_mode needs a storyboard id")
    return {"type": "run_mode", "id": next_id("r"), "storyboard": storyboard, "max_steps": max(1, min(int(max_steps), 2000))}


def stop_mode_msg() -> dict:
    return {"type": "stop_mode", "id": next_id("r")}


SCREENSHOT_MIN_WIDTH, SCREENSHOT_MAX_WIDTH, SCREENSHOT_DEFAULT_WIDTH = 160, 720, 540


def screenshot_msg(max_width: int = SCREENSHOT_DEFAULT_WIDTH) -> dict:
    """Ask for one downscaled JPEG. The phone refuses unless the user enabled 'Allow daemon
    screenshots' and every safety gate holds; at most one per second."""
    w = max(SCREENSHOT_MIN_WIDTH, min(int(max_width), SCREENSHOT_MAX_WIDTH))
    return {"type": "screenshot", "id": next_id("x"), "max_width": w}


def screenshot_bytes(result: dict) -> bytes:
    """JPEG bytes from an 'ok' screenshot_result; ValueError with the phone's reason otherwise."""
    if result.get("status") != "ok":
        raise ValueError(f"screenshot {result.get('status', '?')}: {result.get('detail', '')}")
    if result.get("format") != "jpeg":
        raise ValueError(f"unexpected screenshot format {result.get('format')!r}")
    try:
        data = base64.b64decode(result.get("data_b64") or "", validate=True)
    except (ValueError, TypeError) as exc:
        raise ValueError(f"bad screenshot data: {exc}") from None
    if not data.startswith(b"\xff\xd8"):
        raise ValueError("screenshot data is not a JPEG")
    return data


def save_screenshot(result: dict, path: str) -> int:
    """Write an 'ok' screenshot_result to path; returns the number of bytes written."""
    data = screenshot_bytes(result)
    with open(os.path.expanduser(path), "wb") as fh:
        fh.write(data)
    return len(data)


def parse_action_spec(spec: str) -> dict:
    """Parse a compact action spec used by the CLI.

    tap:X,Y  swipe:X1,Y1,X2,Y2[,MS]  hold:X,Y[,MS]  back  home  text:STRING  taptext:STRING
    wait:text:STRING[,MS]  wait:gone:STRING[,MS]  wait:stable[,MS]  wait:loading[,MS]
    wait:keyframe:GRAPH/STEP[@MIN_SCORE][,MS]  wait:kfgone:GRAPH/STEP[@MAX_SCORE][,MS]
    """
    spec = spec.strip()
    kind, _, arg = spec.partition(":")
    kind = kind.lower()
    nums = lambda: [float(v) for v in arg.split(",") if v.strip()]  # noqa: E731
    if kind == "tap":
        v = nums()
        if len(v) != 2:
            raise ValueError("tap:X,Y")
        return tap(*v)
    if kind == "swipe":
        v = nums()
        if len(v) not in (4, 5):
            raise ValueError("swipe:X1,Y1,X2,Y2[,MS]")
        return swipe(*v[:4], ms=int(v[4]) if len(v) == 5 else 300)
    if kind == "hold":
        v = nums()
        if len(v) not in (2, 3):
            raise ValueError("hold:X,Y[,MS]")
        return hold(v[0], v[1], ms=int(v[2]) if len(v) == 3 else 800)
    if kind == "back":
        return back()
    if kind == "home":
        return home()
    if kind == "text":
        return set_text(arg)
    if kind == "taptext":
        return tap_text(arg)
    if kind == "wait":
        body, timeout = arg, 5000
        head, sep, tail = arg.rpartition(",")
        if sep and tail.strip().isdigit():
            body, timeout = head, int(tail)
        what, _, value = body.partition(":")
        if what == "stable":
            return wait_for({"cond": "frame_stable", "stable_ms": 600, "max_diff": 0.02}, timeout)
        if what == "loading":
            return wait_for({"cond": "loading_gone"}, timeout)
        if what == "text":
            return wait_for({"cond": "text_visible", "text": value}, timeout)
        if what == "gone":
            return wait_for({"cond": "text_gone", "text": value}, timeout)
        if what in ("keyframe", "kfgone"):
            return wait_for(_keyframe_spec(value, gone=what == "kfgone"), timeout)
        raise ValueError("wait:text:S | wait:gone:S | wait:stable | wait:loading | "
                         "wait:keyframe:GRAPH/STEP[@MIN] | wait:kfgone:GRAPH/STEP[@MAX]")
    raise ValueError(f"unknown action spec '{spec}'")


def parse_plan_spec(spec: str, ttl_ms: int = 10_000) -> dict:
    """Several action specs separated by ';' form one plan. Empty/'none' means no plan."""
    spec = spec.strip()
    if not spec or spec.lower() == "none":
        return None  # type: ignore[return-value]
    return plan([parse_action_spec(s) for s in spec.split(";") if s.strip()], ttl_ms=ttl_ms)


# --------------------------------------------------------------------------------------------
# Daemon
# --------------------------------------------------------------------------------------------


class PhoneSession:
    def __init__(self, sock: socket.socket, addr: Any, hello: dict):
        self.sock = sock
        self.addr = addr
        self.hello = hello
        self.session_id = secrets.token_hex(6)
        self._wlock = threading.Lock()
        self.closed = False

    def send(self, msg: dict) -> bool:
        data = encode(msg)
        with self._wlock:
            if self.closed:
                return False
            try:
                self.sock.sendall(data)
                return True
            except OSError:
                self.closed = True
                return False

    def close(self) -> None:
        self.closed = True
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        self.sock.close()


class BridgeDaemon:
    """Accepts one authenticated phone at a time (a new one replaces the old)."""

    def __init__(self, host: str, port: int, token: str, ping_interval: float = 15.0,
                 on_message: Optional[Callable[[dict], None]] = None, auth_timeout: float = 10.0):
        if not token:
            raise ValueError("a token is required (use gen-token)")
        self.host = host
        self.port = port
        self.token = token
        self.ping_interval = ping_interval
        self.auth_timeout = auth_timeout
        self.on_message = on_message
        self.inbox: "queue.Queue[dict]" = queue.Queue()
        self.session: Optional[PhoneSession] = None
        self.last_state: Optional[dict] = None
        self.last_status: Optional[dict] = None
        self._server: Optional[socket.socket] = None
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []
        self.log: list[str] = []

    # -- lifecycle --
    def start(self) -> "BridgeDaemon":
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind((self.host, self.port))
        srv.listen(4)
        srv.settimeout(0.5)
        self._server = srv
        self.port = srv.getsockname()[1]
        for target in (self._accept_loop, self._ping_loop):
            t = threading.Thread(target=target, daemon=True)
            t.start()
            self._threads.append(t)
        self._log(f"listening on {self.host}:{self.port}")
        return self

    def stop(self) -> None:
        self._stop.set()
        if self.session:
            self.session.close()
        if self._server:
            self._server.close()

    @property
    def connected(self) -> bool:
        return self.session is not None and not self.session.closed

    def _log(self, text: str) -> None:
        line = time.strftime("%H:%M:%S ") + text
        self.log.append(line)
        del self.log[:-500]

    # -- network --
    def _accept_loop(self) -> None:
        while not self._stop.is_set():
            try:
                conn, addr = self._server.accept()  # type: ignore[union-attr]
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle, args=(conn, addr), daemon=True).start()

    def _ping_loop(self) -> None:
        while not self._stop.wait(self.ping_interval):
            if self.connected:
                self.send({"type": "ping", "id": next_id("ping")})

    def _handle(self, conn: socket.socket, addr: Any) -> None:
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        rfile = conn.makefile("rb")
        nonce = secrets.token_hex(16)
        try:
            conn.sendall(encode({"type": "challenge", "nonce": nonce, "server": SERVER_NAME,
                                 "protocol": PROTOCOL_VERSION}))
            conn.settimeout(self.auth_timeout)
            line = rfile.readline(MAX_LINE_BYTES + 1)
            hello = decode(line) if line else {}
            if hello.get("type") != "hello" or not verify_proof(self.token, nonce, hello.get("proof", "")):
                self._log(f"auth rejected from {addr[0]}")
                conn.sendall(encode({"type": "auth_error", "reason": "bad token proof"}))
                rfile.close()
                conn.close()
                return
        except (OSError, ProtocolError) as exc:
            self._log(f"handshake failed from {addr[0]}: {exc}")
            rfile.close()
            conn.close()
            return

        conn.settimeout(None)
        session = PhoneSession(conn, addr, hello)
        old, self.session = self.session, session
        if old:
            old.close()
        session.send({"type": "hello_ok", "session": session.session_id})
        self._log(f"phone connected: device={hello.get('device', '?')} app={hello.get('app_version', '?')}")
        self._dispatch({"type": "_connected", "device": hello.get("device")})

        try:
            while not self._stop.is_set():
                line = rfile.readline(MAX_LINE_BYTES + 1)
                if not line:
                    break
                if len(line) > MAX_LINE_BYTES:
                    self._log("line too long; dropping connection")
                    break
                if not line.strip():
                    continue
                try:
                    msg = decode(line)
                except ProtocolError as exc:
                    session.send({"type": "error", "code": "bad_message", "detail": str(exc)})
                    continue
                self._dispatch(msg)
        except OSError:
            pass
        finally:
            rfile.close()
            session.close()
            if self.session is session:
                self.session = None
            self._log("phone disconnected")
            self._dispatch({"type": "_disconnected"})

    def _dispatch(self, msg: dict) -> None:
        t = msg.get("type")
        if t == "state":
            self.last_state = msg
        elif t == "status":
            self.last_status = msg
        elif t == "ping":
            self.send({"type": "pong", "id": msg.get("id", "")})
        while self.inbox.qsize() >= MAX_INBOX:
            try:
                self.inbox.get_nowait()
            except queue.Empty:
                break
        self.inbox.put(msg)
        if self.on_message:
            try:
                self.on_message(msg)
            except Exception as exc:  # never let a UI callback kill the reader
                self._log(f"on_message error: {exc}")

    # -- API --
    def send(self, msg: dict) -> bool:
        s = self.session
        if not s or s.closed:
            return False
        return s.send(msg)

    def wait_for(self, msg_type: str, timeout: float = 10.0, match: Optional[Callable[[dict], bool]] = None) -> Optional[dict]:
        """Wait for the next inbox message of a type. Other messages are kept in order."""
        deadline = time.monotonic() + timeout
        skipped: list[dict] = []
        try:
            while True:
                left = deadline - time.monotonic()
                if left <= 0:
                    return None
                try:
                    msg = self.inbox.get(timeout=left)
                except queue.Empty:
                    return None
                if msg.get("type") == msg_type and (match is None or match(msg)):
                    return msg
                skipped.append(msg)
        finally:
            for m in skipped:
                self.inbox.put(m)

    def request_state(self, timeout: float = 10.0) -> Optional[dict]:
        rid = next_id("s")
        if not self.send({"type": "request_state", "id": rid}):
            return None
        return self.wait_for("state", timeout, lambda m: m.get("id") == rid)

    def run_plan(self, p: dict, timeout: float = 30.0) -> Optional[dict]:
        if not self.send(action_msg(p)):
            return None
        return self.wait_for("action_result", timeout, lambda m: m.get("plan") == p["id"])

    def affirm(self, question: str, options: list[tuple[str, Optional[dict]]], timeout_ms: int = 15_000) -> Optional[dict]:
        msg = affirm_msg(question, options, timeout_ms)
        if not self.send(msg):
            return None
        return self.wait_for("affirm_result", timeout_ms / 1000 + 30, lambda m: m.get("id") == msg["id"])

    def install_package(self, url: Optional[str] = None, data: Optional[bytes] = None,
                        sha256: Optional[str] = None, note: str = "", timeout: float = 180.0) -> Optional[dict]:
        """Request an install and wait for install_result (the user has ~60 s to answer the overlay)."""
        msg = install_package_msg(url, data, sha256, note)
        if not self.send(msg):
            return None
        return self.wait_for("install_result", timeout, lambda m: m.get("id") == msg["id"])

    def list_modes(self, timeout: float = 10.0) -> Optional[list]:
        msg = list_modes_msg()
        if not self.send(msg):
            return None
        r = self.wait_for("modes", timeout, lambda m: m.get("id") == msg["id"])
        return None if r is None else r.get("modes", [])

    def run_mode(self, storyboard: str, max_steps: int = 200, timeout: float = 1800.0) -> Optional[dict]:
        """Request a run (user confirms on the phone) and wait for the final run_result."""
        msg = run_mode_msg(storyboard, max_steps)
        if not self.send(msg):
            return None
        return self.wait_for("run_result", timeout, lambda m: m.get("id") == msg["id"])

    def screenshot(self, max_width: int = SCREENSHOT_DEFAULT_WIDTH, timeout: float = 15.0) -> Optional[dict]:
        """Request one screenshot; returns the screenshot_result (status ok/refused/failed) or None."""
        msg = screenshot_msg(max_width)
        if not self.send(msg):
            return None
        return self.wait_for("screenshot_result", timeout, lambda m: m.get("id") == msg["id"])

    def wait_keyframe(self, graph: str, step: str, gone: bool = False, score: Optional[float] = None,
                      timeout_ms: int = 5000) -> Optional[dict]:
        """Run a one-action plan that waits for a storyboard step's keyframe; returns action_result."""
        p = plan([wait_for(keyframe_cond(graph, step, gone, score), timeout_ms)], ttl_ms=max(10_000, int(timeout_ms) + 5_000))
        return self.run_plan(p, timeout=timeout_ms / 1000 + 15)


# --------------------------------------------------------------------------------------------
# Pretty printing
# --------------------------------------------------------------------------------------------


def tree_lines(node: Optional[dict], depth: int = 0, out: Optional[list[str]] = None) -> list[str]:
    """Render the compact layout tree (see PROTOCOL.md) as indented lines."""
    out = [] if out is None else out
    if not node:
        return out
    parts = [node.get("c", "?")]
    if node.get("t"):
        parts.append(repr(node["t"]))
    if node.get("d"):
        parts.append(f"desc={node['d']!r}")
    if node.get("p"):
        parts.append("[password]")
    flags = "".join(f for f, k in (("C", "k"), ("E", "e"), ("S", "s")) if node.get(k))
    if flags:
        parts.append(f"<{flags}>")
    b = node.get("b")
    if b:
        parts.append("@" + ",".join(f"{v:.2f}" for v in b))
    out.append("  " * depth + " ".join(str(p) for p in parts))
    for ch in node.get("ch", []) or []:
        tree_lines(ch, depth + 1, out)
    return out


# --------------------------------------------------------------------------------------------
# Console
# --------------------------------------------------------------------------------------------

HELP = """commands (coordinates are normalized 0..1):
  status                     connection + last phone status
  state                      request the layout tree and print it
  tap X Y | hold X Y [MS] | swipe X1 Y1 X2 Y2 [MS]
  back | home | text STRING | taptext STRING
  plan SPEC[;SPEC...]        run several actions, e.g. plan "taptext:Settings;wait:stable;back"
  affirm QUESTION LABEL=PLAN [LABEL=PLAN ...] [--timeout MS]
                             e.g. affirm "Open settings?" "Open=taptext:Settings" "Skip=none"
  chat TEXT                  send a chat message to the phone
  patch STORYBOARD JSON      send graph_patch ops, e.g. patch sb1 '[{"op":"set_threshold","step":"s1","value":0.8}]'
  install URL|FILE [SHA256] [--note TEXT]
                             ask the phone to install a package (user approves in an overlay);
                             a local FILE (<= 2 MB) is sent inline, e.g. install examples/packages/synthetic-maa-demo.musebridge
  modes                      list storyboards / installed modes on the phone
  run STORYBOARD [--max N]   run an installed mode (user confirms on the phone)
  stopmode                   stop the running mode
  screenshot [FILE] [--width N]
                             save one downscaled JPEG (default screenshot-<id>.jpg, width 540, max 720);
                             the user must enable "Allow daemon screenshots" on the phone first
  waitkf STORYBOARD STEP [--gone] [--score S] [--timeout MS]
                             wait until a storyboard step's keyframe is visible (score >= S, default 0.65)
                             or gone (score < S, default 0.40); also as plan spec wait:keyframe:SB/STEP@0.8,MS
  pause | resume | stop      pause automation / resume / stop the bridge on the phone
  ping | log | help | quit"""


class Console:
    """Turns console lines into protocol messages. `send` is injected so it can be tested."""

    def __init__(self, daemon: Optional[BridgeDaemon], send: Optional[Callable[[dict], bool]] = None,
                 out: Callable[[str], None] = print):
        self.daemon = daemon
        self._send = send or (daemon.send if daemon else (lambda m: False))
        self.out = out

    def build(self, line: str) -> Optional[dict]:
        """Return the message a console line maps to (None for local commands)."""
        args = shlex.split(line)
        if not args:
            return None
        cmd, rest = args[0].lower(), args[1:]
        if cmd == "tap":
            return action_msg(plan([tap(float(rest[0]), float(rest[1]))]))
        if cmd == "hold":
            return action_msg(plan([hold(float(rest[0]), float(rest[1]), int(rest[2]) if len(rest) > 2 else 800)]))
        if cmd == "swipe":
            ms = int(rest[4]) if len(rest) > 4 else 300
            return action_msg(plan([swipe(*(float(v) for v in rest[:4]), ms=ms)]))
        if cmd in ("back", "home"):
            return action_msg(plan([back() if cmd == "back" else home()]))
        if cmd == "text":
            return action_msg(plan([set_text(" ".join(rest))]))
        if cmd == "taptext":
            return action_msg(plan([tap_text(" ".join(rest))]))
        if cmd == "plan":
            p = parse_plan_spec(" ".join(rest))
            if p is None:
                raise ValueError("empty plan")
            return action_msg(p)
        if cmd == "affirm":
            timeout = 15_000
            if "--timeout" in rest:
                i = rest.index("--timeout")
                timeout = int(rest[i + 1])
                rest = rest[:i] + rest[i + 2:]
            if len(rest) < 2:
                raise ValueError('affirm QUESTION LABEL=PLAN ...')
            options = []
            for opt in rest[1:]:
                label, _, spec = opt.partition("=")
                options.append((label, parse_plan_spec(spec, ttl_ms=timeout + 10_000)))
            return affirm_msg(rest[0], options, timeout)
        if cmd == "chat":
            return chat_msg(" ".join(rest))
        if cmd == "patch":
            if len(rest) < 2:
                raise ValueError("patch STORYBOARD JSON_OPS")
            ops = json.loads(" ".join(rest[1:]))
            if isinstance(ops, dict):
                ops = [ops]
            return patch_msg(rest[0], ops)
        if cmd == "install":
            note = ""
            if "--note" in rest:
                i = rest.index("--note")
                note = " ".join(rest[i + 1:])
                rest = rest[:i]
            if not rest:
                raise ValueError("install URL_OR_FILE [SHA256] [--note TEXT]")
            src, sha = rest[0], (rest[1] if len(rest) > 1 else None)
            if src.startswith("http://") or src.startswith("https://"):
                return install_package_msg(url=src, sha256=sha, note=note)
            path = os.path.expanduser(src)
            if not os.path.isfile(path):
                raise ValueError(f"not a URL and no such file: {src}")
            if os.path.getsize(path) > MAX_INLINE_PACKAGE_BYTES:
                raise ValueError("file too large to inline; host it and use a URL")
            with open(path, "rb") as fh:
                return install_package_msg(data=fh.read(), sha256=sha, note=note)
        if cmd == "modes":
            return list_modes_msg()
        if cmd == "run":
            max_steps = 200
            if "--max" in rest:
                i = rest.index("--max")
                max_steps = int(rest[i + 1])
                rest = rest[:i] + rest[i + 2:]
            if not rest:
                raise ValueError("run STORYBOARD [--max N]")
            return run_mode_msg(rest[0], max_steps)
        if cmd == "stopmode":
            return stop_mode_msg()
        if cmd == "screenshot":
            _path, width = _screenshot_args(rest)
            return screenshot_msg(width)
        if cmd == "waitkf":
            gone = "--gone" in rest
            rest = [a for a in rest if a != "--gone"]
            score, timeout = None, 5000
            if "--score" in rest:
                i = rest.index("--score")
                score = float(rest[i + 1])
                rest = rest[:i] + rest[i + 2:]
            if "--timeout" in rest:
                i = rest.index("--timeout")
                timeout = int(rest[i + 1])
                rest = rest[:i] + rest[i + 2:]
            if len(rest) != 2:
                raise ValueError("waitkf STORYBOARD STEP [--gone] [--score S] [--timeout MS]")
            return action_msg(plan([wait_for(keyframe_cond(rest[0], rest[1], gone, score), timeout)],
                                   ttl_ms=max(10_000, timeout + 5_000)))
        if cmd == "pause":
            return {"type": "pause", "reason": " ".join(rest) or "daemon"}
        if cmd == "resume":
            return {"type": "resume"}
        if cmd == "stop":
            return {"type": "stop", "reason": " ".join(rest) or "daemon"}
        if cmd == "ping":
            return {"type": "ping", "id": next_id("ping")}
        if cmd == "state":
            return {"type": "request_state", "id": next_id("s")}
        if cmd in ("status", "log", "help", "quit", "exit"):
            return None
        raise ValueError(f"unknown command '{cmd}' (try help)")

    def handle(self, line: str) -> bool:
        """Execute one console line. Returns False when the console should exit."""
        stripped = line.strip()
        if not stripped:
            return True
        cmd = stripped.split()[0].lower()
        if cmd in ("quit", "exit"):
            return False
        if cmd == "help":
            self.out(HELP)
            return True
        if cmd == "log" and self.daemon:
            self.out("\n".join(self.daemon.log[-30:]))
            return True
        if cmd == "status":
            d = self.daemon
            if d:
                self.out(f"connected={d.connected} port={d.port} last_status={json.dumps(d.last_status)}")
            return True
        try:
            msg = self.build(stripped)
        except (ValueError, IndexError, json.JSONDecodeError) as exc:
            self.out(f"error: {exc}")
            return True
        if msg is None:
            return True
        if cmd == "state" and self.daemon:
            st = self.daemon.request_state()
            if st is None:
                self.out("no state (not connected or timed out)")
            else:
                self.out(f"package={st.get('package')} allowed={st.get('allowed')} paused={st.get('paused')} {st.get('note') or ''}")
                self.out("\n".join(tree_lines(st.get("tree", {}).get("root") if st.get("tree") else None)))
            return True
        if cmd == "screenshot" and self.daemon:
            path, _width = _screenshot_args(shlex.split(stripped)[1:])
            path = path or f"screenshot-{msg['id']}.jpg"
            if not self.daemon.send(msg):
                self.out("NOT sent (phone not connected): screenshot")
                return True
            res = self.daemon.wait_for("screenshot_result", 15.0, lambda m: m.get("id") == msg["id"])
            if res is None:
                self.out("no screenshot_result (timed out)")
                return True
            try:
                n = save_screenshot(res, path)
            except (ValueError, OSError) as exc:
                self.out(f"no screenshot: {exc}")
                return True
            self.out(f"saved {path} ({res.get('width')}x{res.get('height')}, {n} bytes, {res.get('package')})")
            return True
        ok = self._send(msg)
        self.out(("sent " if ok else "NOT sent (phone not connected): ") + msg["type"])
        return True


def _screenshot_args(rest: list[str]) -> tuple[Optional[str], int]:
    """screenshot [FILE] [--width N] -> (file or None, width)."""
    width = SCREENSHOT_DEFAULT_WIDTH
    if "--width" in rest:
        i = rest.index("--width")
        width = int(rest[i + 1])
        rest = rest[:i] + rest[i + 2:]
    if len(rest) > 1:
        raise ValueError("screenshot [FILE] [--width N]")
    return (rest[0] if rest else None), width


def _print_incoming(msg: dict) -> None:
    t = msg.get("type")
    if t in ("state", "pong", "ping"):
        return
    if t == "chat":
        print(f"\n[phone chat] {msg.get('text')}  context={json.dumps(msg.get('context'))}")
    elif t == "_connected":
        print(f"\n[phone connected: {msg.get('device')}]")
    elif t == "_disconnected":
        print("\n[phone disconnected]")
    elif t == "install_result":
        print(f"\n[install {msg.get('status')}] {msg.get('package') or ''} {msg.get('version') or ''} — {msg.get('detail', '')}")
        for sb in msg.get("storyboards") or []:
            print(f"    mode {sb.get('id')}: {sb.get('name')} ({sb.get('steps')} steps)")
        for line in (msg.get("report") or [])[:40]:
            print(f"    {line}")
    elif t == "modes":
        modes = msg.get("modes") or []
        print(f"\n[{len(modes)} mode(s)]")
        for m in modes:
            extra = f" · package {m['package']}" if m.get("package") else ""
            warn = f" · {m['unsupported']} unsupported" if m.get("unsupported") else ""
            print(f"    {m.get('id')}: {m.get('name')} [{m.get('source')}] {m.get('steps')} steps{extra}{warn}")
    elif t == "run_result":
        print(f"\n[run {msg.get('storyboard')}: {msg.get('status')} after {msg.get('steps')} actions] {msg.get('detail', '')}")
    elif t == "screenshot_result":
        # never dump the base64 payload to the terminal
        print(f"\n[screenshot {msg.get('status')}] {msg.get('width')}x{msg.get('height')} "
              f"{msg.get('package') or ''} {msg.get('detail', '')}")
    elif t == "event" and msg.get("kind") == "mode_progress":
        d = msg.get("data") or {}
        print(f"\n[mode progress] {json.dumps(d, ensure_ascii=False)}")
    else:
        print("\n<- " + json.dumps(msg, ensure_ascii=False))


def cmd_serve(args: argparse.Namespace) -> int:
    token = args.token or os.environ.get("MUSE_BRIDGE_TOKEN", "")
    if not token:
        print("error: pass --token or set MUSE_BRIDGE_TOKEN (generate one with gen-token)", file=sys.stderr)
        return 2
    if token == "change-me":
        print("warning: using the example token 'change-me' — fine for a local test, not for real use", file=sys.stderr)
    if args.host == "0.0.0.0":
        print("warning: listening on all interfaces; use only on a trusted network", file=sys.stderr)
    daemon = BridgeDaemon(args.host, args.port, token, on_message=_print_incoming).start()
    print(f"Muse Bridge daemon listening on {args.host}:{daemon.port}. Type 'help'.")
    console = Console(daemon)
    try:
        if args.no_console:
            while True:
                time.sleep(3600)
        while True:
            try:
                line = input("bridge> ")
            except EOFError:
                break
            if not console.handle(line):
                break
    except KeyboardInterrupt:
        pass
    finally:
        daemon.stop()
    return 0


def cmd_gen_token(_args: argparse.Namespace) -> int:
    print(secrets.token_urlsafe(24))
    return 0


def main(argv: Optional[list[str]] = None) -> int:
    ap = argparse.ArgumentParser(description="Muse Bridge daemon (stdlib only)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("serve", help="listen for the phone and open an interactive console")
    s.add_argument("--host", default="127.0.0.1", help="bind address (default 127.0.0.1)")
    s.add_argument("--port", type=int, default=DEFAULT_PORT)
    s.add_argument("--token", default="", help="shared token (or env MUSE_BRIDGE_TOKEN)")
    s.add_argument("--no-console", action="store_true", help="run without the interactive console")
    s.set_defaults(func=cmd_serve)
    g = sub.add_parser("gen-token", help="print a random token")
    g.set_defaults(func=cmd_gen_token)
    args = ap.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())

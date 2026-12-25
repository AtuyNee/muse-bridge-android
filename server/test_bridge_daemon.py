"""Unit tests for bridge_daemon (stdlib unittest only).

Run:  python3 -m unittest -v server/test_bridge_daemon.py
"""

import json
import os
import socket
import subprocess
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import bridge_daemon as bd  # noqa: E402

TOKEN = "change-me"  # synthetic example token


class FakePhone:
    """Minimal phone-side client speaking the protocol over loopback."""

    def __init__(self, port: int, token: str = TOKEN):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=5)
        self.rfile = self.sock.makefile("rb")
        challenge = self.recv()
        assert challenge["type"] == "challenge", challenge
        self.send({"type": "hello", "device": "test-phone", "app_version": "0.1.0",
                   "proof": bd.make_proof(token, challenge["nonce"]), "protocol": 1, "capabilities": []})
        self.reply = self.recv()

    def send(self, msg: dict) -> None:
        self.sock.sendall(bd.encode(msg))

    def recv(self) -> dict:
        line = self.rfile.readline()
        if not line:
            raise ConnectionError("closed")
        return bd.decode(line)

    def recv_type(self, t: str) -> dict:
        while True:
            m = self.recv()
            if m["type"] == t:
                return m

    def close(self) -> None:
        self.rfile.close()
        self.sock.close()


def wait_until(pred, timeout=3.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if pred():
            return True
        time.sleep(0.02)
    return False


class IdTests(unittest.TestCase):
    def test_ids_unique_across_processes(self):
        # Regression: CLI options repeated "m2" in every fresh process and collided on the phone.
        here = os.path.dirname(os.path.abspath(__file__))
        code = ("import sys; sys.path.insert(0, %r); import bridge_daemon as bd; "
                "print(bd.msg_send_msg('Q?', 'choice', ['Yes'])['id']); "
                "print(bd.affirm_msg('Q?', [('Yes', None)])['id']); "
                "print(bd.chat_msg('hi')['id'])" % here)
        seen = []
        for _ in range(3):
            out = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True, timeout=20)
            self.assertEqual(out.returncode, 0, out.stderr)
            seen += out.stdout.split()
        self.assertEqual(len(seen), 9)
        self.assertEqual(len(set(seen)), 9)
        self.assertTrue(all("_" in i and len(i) > 20 for i in seen))


class FramingTests(unittest.TestCase):
    def test_encode_decode_roundtrip(self):
        msg = {"type": "chat", "id": "c1", "text": "line1\nline2 é", "from": "agent", "context": None}
        raw = bd.encode(msg)
        self.assertTrue(raw.endswith(b"\n"))
        self.assertEqual(raw.count(b"\n"), 1)
        self.assertEqual(bd.decode(raw), msg)

    def test_decode_rejects_bad_input(self):
        for bad in (b"not json", b"[1,2]", b'{"no_type":1}', b'{"type":5}'):
            with self.assertRaises(bd.ProtocolError):
                bd.decode(bad)
        with self.assertRaises(bd.ProtocolError):
            bd.encode({"x": 1})

    def test_proof_matches_rfc4231_vector(self):
        self.assertEqual(
            bd.make_proof("Jefe", "what do ya want for nothing?"),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
        )
        self.assertTrue(bd.verify_proof(TOKEN, "n", bd.make_proof(TOKEN, "n")))
        self.assertFalse(bd.verify_proof(TOKEN, "n", bd.make_proof("other", "n")))


class BuilderTests(unittest.TestCase):
    def test_action_specs(self):
        self.assertEqual(bd.parse_action_spec("tap:0.5,0.25"), {"do": "tap", "x": 0.5, "y": 0.25})
        self.assertEqual(bd.parse_action_spec("swipe:0.5,0.8,0.5,0.2,250")["ms"], 250)
        self.assertEqual(bd.parse_action_spec("hold:0.1,0.2")["ms"], 800)
        self.assertEqual(bd.parse_action_spec("back"), {"do": "back"})
        self.assertEqual(bd.parse_action_spec("home"), {"do": "home"})
        self.assertEqual(bd.parse_action_spec("text:hello world")["text"], "hello world")
        self.assertEqual(bd.parse_action_spec("taptext:OK"), {"do": "tap_text", "text": "OK"})
        w = bd.parse_action_spec("wait:text:Done,3000")
        self.assertEqual(w["until"], {"cond": "text_visible", "text": "Done"})
        self.assertEqual(w["timeout_ms"], 3000)
        self.assertEqual(bd.parse_action_spec("wait:stable")["until"]["cond"], "frame_stable")
        self.assertEqual(bd.parse_action_spec("wait:loading,2000")["timeout_ms"], 2000)
        self.assertEqual(bd.parse_action_spec("wait:gone:Loading")["until"]["cond"], "text_gone")

    def test_bad_specs(self):
        for bad in ("tap:2,0.5", "tap:0.5", "teleport", "swipe:1,2", "wait:sometime"):
            with self.assertRaises(ValueError):
                bd.parse_action_spec(bad)

    def test_plan_spec_and_affirm(self):
        p = bd.parse_plan_spec("taptext:Settings; wait:stable; back")
        self.assertEqual([a["do"] for a in p["actions"]], ["tap_text", "wait", "back"])
        self.assertIsNone(bd.parse_plan_spec("none"))
        a = bd.affirm_msg("Continue?", [("Yes", p), ("No", None)], 5000)
        self.assertEqual(a["type"], "affirm")
        self.assertEqual(a["options"][1], {"label": "No", "plan": None})
        with self.assertRaises(ValueError):
            bd.affirm_msg("q", [])

    def test_console_builds_messages(self):
        c = bd.Console(None, send=lambda m: True, out=lambda s: None)
        self.assertEqual(c.build("tap 0.5 0.5")["plan"]["actions"][0]["do"], "tap")
        self.assertEqual(c.build("swipe 0.5 0.9 0.5 0.1 400")["plan"]["actions"][0]["ms"], 400)
        self.assertEqual(c.build("text hello there")["plan"]["actions"][0]["text"], "hello there")
        aff = c.build('affirm "Open settings?" "Open=taptext:Settings" "Skip=none" --timeout 8000')
        self.assertEqual(aff["timeout_ms"], 8000)
        self.assertEqual([o["label"] for o in aff["options"]], ["Open", "Skip"])
        self.assertEqual(aff["options"][0]["plan"]["ttl_ms"], 18000)
        patch = c.build("patch sb1 '[{\"op\":\"set_threshold\",\"step\":\"s1\",\"value\":0.8}]'")
        self.assertEqual(patch["type"], "graph_patch")
        self.assertEqual(patch["ops"][0]["value"], 0.8)
        self.assertEqual(c.build("pause")["type"], "pause")
        self.assertEqual(c.build("stop now")["reason"], "now")
        self.assertIsNone(c.build("help"))
        with self.assertRaises(ValueError):
            c.build("frobnicate")

    def test_tree_lines(self):
        tree = {"c": "FrameLayout", "b": [0, 0, 1, 1], "ch": [
            {"c": "Button", "t": "OK", "k": 1, "b": [0.1, 0.2, 0.3, 0.4]},
            {"c": "EditText", "p": 1, "e": 1},
        ]}
        lines = bd.tree_lines(tree)
        self.assertEqual(len(lines), 3)
        self.assertIn("'OK'", lines[1])
        self.assertIn("<C>", lines[1])
        self.assertIn("[password]", lines[2])


EXAMPLE_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "examples", "packages")


class PackageBuilderTests(unittest.TestCase):
    def test_install_msg_url_and_inline(self):
        m = bd.install_package_msg(url="https://example.org/demo.zip", sha256="AB" * 32, note="demo")
        self.assertEqual(m["type"], "install_package")
        self.assertEqual(m["url"], "https://example.org/demo.zip")
        self.assertEqual(m["sha256"], "ab" * 32)
        self.assertNotIn("data_b64", m)
        data = b"PK\x03\x04 synthetic"
        m2 = bd.install_package_msg(data=data)
        import base64
        import hashlib
        self.assertEqual(base64.b64decode(m2["data_b64"]), data)
        self.assertEqual(m2["sha256"], hashlib.sha256(data).hexdigest())  # computed when omitted
        self.assertLess(len(bd.encode(m2)), bd.MAX_LINE_BYTES)

    def test_install_msg_rejects_bad_input(self):
        with self.assertRaises(ValueError):
            bd.install_package_msg()
        with self.assertRaises(ValueError):
            bd.install_package_msg(url="https://example.org/a.zip", data=b"x")
        with self.assertRaises(ValueError):
            bd.install_package_msg(url="file:///etc/passwd")
        with self.assertRaises(ValueError):
            bd.install_package_msg(url="https://example.org/a.zip", sha256="nothex")
        with self.assertRaises(ValueError):
            bd.install_package_msg(data=b"x" * (bd.MAX_INLINE_PACKAGE_BYTES + 1))
        # inline limit keeps a base64 line well under the framing limit
        self.assertLess(bd.MAX_INLINE_PACKAGE_BYTES * 4 // 3 + 1024, bd.MAX_LINE_BYTES)

    def test_mode_msgs(self):
        self.assertEqual(bd.list_modes_msg()["type"], "list_modes")
        r = bd.run_mode_msg("pkg1_0", max_steps=99999)
        self.assertEqual((r["type"], r["storyboard"], r["max_steps"]), ("run_mode", "pkg1_0", 2000))
        self.assertEqual(bd.run_mode_msg("x", 0)["max_steps"], 1)
        with self.assertRaises(ValueError):
            bd.run_mode_msg("")
        self.assertEqual(bd.stop_mode_msg()["type"], "stop_mode")

    def test_console_package_commands(self):
        c = bd.Console(None, send=lambda m: True, out=lambda s: None)
        m = c.build('install https://example.org/pkg.zip --note "daily demo"')
        self.assertEqual((m["type"], m["url"], m["note"]), ("install_package", "https://example.org/pkg.zip", "daily demo"))
        example = os.path.join(EXAMPLE_DIR, "synthetic-maa-demo.musebridge")
        m = c.build(f"install {example}")
        self.assertIn("data_b64", m)
        self.assertEqual(c.build("modes")["type"], "list_modes")
        r = c.build("run pkg1_0 --max 50")
        self.assertEqual((r["storyboard"], r["max_steps"]), ("pkg1_0", 50))
        self.assertEqual(c.build("stopmode")["type"], "stop_mode")
        with self.assertRaises(ValueError):
            c.build("install /nonexistent/file.zip")
        with self.assertRaises(ValueError):
            c.build("run")


SYNTHETIC_JPEG = b"\xff\xd8\xff\xe0synthetic-jpeg-bytes\xff\xd9"


class DaemonChannelBuilderTests(unittest.TestCase):
    def test_keyframe_condition_and_specs(self):
        self.assertEqual(bd.keyframe_cond("sbdemo", "s1"),
                         {"cond": "keyframe_visible", "graph": "sbdemo", "step": "s1", "min_score": 0.65})
        self.assertEqual(bd.keyframe_cond("sbdemo", "s1", gone=True)["max_score"], 0.40)
        w = bd.parse_action_spec("wait:keyframe:sbdemo/s1@0.8,8000")
        self.assertEqual(w["until"], {"cond": "keyframe_visible", "graph": "sbdemo", "step": "s1", "min_score": 0.8})
        self.assertEqual(w["timeout_ms"], 8000)
        g = bd.parse_action_spec("wait:kfgone:pkg1_0/s2")
        self.assertEqual((g["until"]["cond"], g["until"]["max_score"], g["timeout_ms"]), ("keyframe_gone", 0.40, 5000))
        for bad in ("wait:keyframe:nostep", "wait:keyframe:/s1", "wait:keyframe:sb/", "wait:keyframe:sb/s1@1.5"):
            with self.assertRaises(ValueError):
                bd.parse_action_spec(bad)

    def test_screenshot_msg_is_clamped(self):
        m = bd.screenshot_msg()
        self.assertEqual((m["type"], m["max_width"]), ("screenshot", 540))
        self.assertEqual(bd.screenshot_msg(5000)["max_width"], 720)
        self.assertEqual(bd.screenshot_msg(10)["max_width"], 160)

    def test_screenshot_bytes_and_save(self):
        import base64
        import tempfile
        ok = {"type": "screenshot_result", "id": "x1", "status": "ok", "detail": "", "package": "com.example.app",
              "format": "jpeg", "width": 540, "height": 1200, "data_b64": base64.b64encode(SYNTHETIC_JPEG).decode()}
        self.assertEqual(bd.screenshot_bytes(ok), SYNTHETIC_JPEG)
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "shot.jpg")
            self.assertEqual(bd.save_screenshot(ok, path), len(SYNTHETIC_JPEG))
            with open(path, "rb") as fh:
                self.assertEqual(fh.read(), SYNTHETIC_JPEG)
            refused = {"status": "refused", "detail": "disabled: daemon screenshots are off"}
            with self.assertRaisesRegex(ValueError, "refused: disabled"):
                bd.save_screenshot(refused, os.path.join(d, "no.jpg"))
            self.assertFalse(os.path.exists(os.path.join(d, "no.jpg")))
        for bad in ({**ok, "format": "png"}, {**ok, "data_b64": "!!notbase64"},
                    {**ok, "data_b64": base64.b64encode(b"GIF89a").decode()}):
            with self.assertRaises(ValueError):
                bd.screenshot_bytes(bad)

    def test_console_screenshot_and_waitkf(self):
        c = bd.Console(None, send=lambda m: True, out=lambda s: None)
        self.assertEqual(c.build("screenshot out.jpg --width 300")["max_width"], 300)
        self.assertEqual(c.build("screenshot")["type"], "screenshot")
        with self.assertRaises(ValueError):
            c.build("screenshot a.jpg b.jpg")
        m = c.build("waitkf sbdemo s1 --score 0.8 --timeout 12000")
        act = m["plan"]["actions"][0]
        self.assertEqual(act["until"], {"cond": "keyframe_visible", "graph": "sbdemo", "step": "s1", "min_score": 0.8})
        self.assertEqual(act["timeout_ms"], 12000)
        self.assertGreaterEqual(m["plan"]["ttl_ms"], 17000)  # plan outlives the wait
        g = c.build("waitkf sbdemo s1 --gone")["plan"]["actions"][0]["until"]
        self.assertEqual(g["cond"], "keyframe_gone")
        with self.assertRaises(ValueError):
            c.build("waitkf sbdemo")
        self.assertEqual(c.build('plan "wait:keyframe:sbdemo/s1;taptext:OK"')["plan"]["actions"][0]["until"]["graph"], "sbdemo")


class ExamplePackageTests(unittest.TestCase):
    """The checked-in synthetic example must verify with the documented checksum rules."""

    def test_folder_and_zip_checksums(self):
        import hashlib
        import zipfile
        folder = os.path.join(EXAMPLE_DIR, "synthetic-maa-demo")
        with open(os.path.join(folder, "musebridge.json"), encoding="utf-8") as fh:
            manifest = json.load(fh)
        self.assertEqual((manifest["format"], manifest["format_version"], manifest["kind"]), ("musebridge-package", 1, "maa"))
        for key in ("name", "version", "license", "source", "capabilities", "checksum", "files"):
            self.assertIn(key, manifest)
        for path, want in manifest["files"].items():
            with open(os.path.join(folder, path), "rb") as fh:
                self.assertEqual(hashlib.sha256(fh.read()).hexdigest(), want, path)
        lines = "".join(f"{p}\t{h}\n" for p, h in sorted(manifest["files"].items()))
        self.assertEqual(hashlib.sha256(lines.encode()).hexdigest(), manifest["checksum"])
        with zipfile.ZipFile(os.path.join(EXAMPLE_DIR, "synthetic-maa-demo.musebridge")) as z:
            names = set(z.namelist())
            self.assertEqual(names, set(manifest["files"]) | {"musebridge.json"})
            for path, want in manifest["files"].items():
                self.assertEqual(hashlib.sha256(z.read(path)).hexdigest(), want, path)
        # synthetic only: placeholder app id and no credential-like keys
        self.assertEqual(manifest["apps"], ["com.example.demo"])
        blob = json.dumps(manifest).lower()
        for word in ("token", "password", "secret", "cookie"):
            self.assertNotIn(word, blob)


class DaemonTests(unittest.TestCase):
    def setUp(self):
        self.daemon = bd.BridgeDaemon("127.0.0.1", 0, TOKEN, ping_interval=60).start()

    def tearDown(self):
        self.daemon.stop()

    def test_auth_success_and_round_trip(self):
        phone = FakePhone(self.daemon.port)
        try:
            self.assertEqual(phone.reply["type"], "hello_ok")
            self.assertTrue(wait_until(lambda: self.daemon.connected))

            # daemon -> phone action
            p = bd.plan([bd.tap(0.5, 0.5)])
            self.assertTrue(self.daemon.send(bd.action_msg(p)))
            got = phone.recv_type("action")
            self.assertEqual(got["plan"]["actions"][0], {"do": "tap", "x": 0.5, "y": 0.5})

            # phone -> daemon result
            phone.send({"type": "action_result", "plan": p["id"], "status": "ok", "detail": "", "executed": 1})
            res = self.daemon.wait_for("action_result", 3)
            self.assertEqual(res["status"], "ok")

            # request_state round trip, answered by the fake phone from a thread
            import threading

            def answer():
                req = phone.recv_type("request_state")
                phone.send({"type": "state", "id": req["id"], "package": "com.example.app",
                            "paused": False, "allowed": True, "tree": {"root": {"c": "FrameLayout"}}})

            t = threading.Thread(target=answer)
            t.start()
            st = self.daemon.request_state(timeout=3)
            t.join(3)
            self.assertIsNotNone(st)
            self.assertEqual(st["package"], "com.example.app")
            self.assertIs(self.daemon.last_state, st)

            # phone ping gets a pong
            phone.send({"type": "ping", "id": "x1"})
            self.assertEqual(phone.recv_type("pong")["id"], "x1")

            # malformed line produces an error but keeps the connection
            phone.sock.sendall(b"garbage\n")
            self.assertEqual(phone.recv_type("error")["code"], "bad_message")
            self.assertTrue(self.daemon.connected)
        finally:
            phone.close()
        self.assertTrue(wait_until(lambda: not self.daemon.connected))

    def test_wrong_token_rejected(self):
        phone = FakePhone(self.daemon.port, token="wrong-token")
        try:
            self.assertEqual(phone.reply["type"], "auth_error")
            self.assertFalse(self.daemon.connected)
            self.assertFalse(self.daemon.send({"type": "ping", "id": "1"}))
        finally:
            phone.close()

    def test_new_phone_replaces_old(self):
        a = FakePhone(self.daemon.port)
        b = FakePhone(self.daemon.port)
        try:
            self.assertEqual(b.reply["type"], "hello_ok")
            self.assertTrue(wait_until(lambda: self.daemon.session is not None
                                       and self.daemon.session.hello.get("device") == "test-phone"))
            self.daemon.send({"type": "chat", "id": "c", "text": "hi", "from": "agent", "context": None})
            self.assertEqual(b.recv_type("chat")["text"], "hi")
        finally:
            a.close()
            b.close()

    def test_install_list_run_round_trip(self):
        import threading
        phone = FakePhone(self.daemon.port)
        try:
            self.assertTrue(wait_until(lambda: self.daemon.connected))

            def phone_side():
                req = phone.recv_type("install_package")
                phone.send({"type": "install_result", "id": req["id"], "status": "installed",
                            "package": "Synthetic Maa demo", "version": "1.0.0",
                            "storyboards": [{"id": "pkg1_0", "name": "Demo daily routine", "steps": 7}],
                            "report": ["UNSUPPORTED [DemoAlreadyDone]: recognition ColorMatch"], "detail": "package pkg1"})
                req = phone.recv_type("list_modes")
                phone.send({"type": "modes", "id": req["id"], "modes": [
                    {"id": "pkg1_0", "name": "Demo daily routine", "source": "maa:Synthetic Maa demo", "steps": 7,
                     "package": "Synthetic Maa demo", "unsupported": 1}]})
                req = phone.recv_type("run_mode")
                phone.send({"type": "event", "kind": "mode_progress", "data": {"storyboard": req["storyboard"], "executed": 1}})
                phone.send({"type": "run_result", "id": "other", "storyboard": "x", "status": "done", "steps": 0, "detail": ""})
                phone.send({"type": "run_result", "id": req["id"], "storyboard": req["storyboard"],
                            "status": "declined", "steps": 0, "detail": "user did not approve"})

            t = threading.Thread(target=phone_side)
            t.start()
            res = self.daemon.install_package(url="https://example.org/synthetic-maa-demo.zip", timeout=5)
            self.assertEqual(res["status"], "installed")
            self.assertEqual(res["storyboards"][0]["id"], "pkg1_0")
            modes = self.daemon.list_modes(timeout=5)
            self.assertEqual(modes[0]["unsupported"], 1)
            run = self.daemon.run_mode("pkg1_0", timeout=5)
            self.assertEqual((run["status"], run["storyboard"]), ("declined", "pkg1_0"))  # matched by id, not the decoy
            t.join(5)
            self.assertTrue(self.daemon.wait_for("event", 2, lambda m: m.get("kind") == "mode_progress"))
        finally:
            phone.close()

    def test_package_api_when_disconnected(self):
        self.assertIsNone(self.daemon.install_package(url="https://example.org/a.zip", timeout=0.1))
        self.assertIsNone(self.daemon.list_modes(timeout=0.1))
        self.assertIsNone(self.daemon.run_mode("x", timeout=0.1))
        self.assertIsNone(self.daemon.screenshot(timeout=0.1))
        self.assertIsNone(self.daemon.wait_keyframe("sb", "s1", timeout_ms=100))

    def test_screenshot_and_keyframe_wait_round_trip(self):
        import base64
        import tempfile
        import threading
        phone = FakePhone(self.daemon.port)
        try:
            self.assertTrue(wait_until(lambda: self.daemon.connected))

            def phone_side():
                req = phone.recv_type("screenshot")
                phone.send({"type": "screenshot_result", "id": req["id"], "status": "refused",
                            "detail": "disabled: daemon screenshots are off", "package": "com.example.app",
                            "format": None, "width": 0, "height": 0, "data_b64": None})
                req = phone.recv_type("screenshot")
                phone.send({"type": "screenshot_result", "id": "decoy", "status": "ok", "detail": "", "package": "x",
                            "format": "jpeg", "width": 1, "height": 1, "data_b64": base64.b64encode(b"\xff\xd8x").decode()})
                phone.send({"type": "screenshot_result", "id": req["id"], "status": "ok", "detail": "",
                            "package": "com.example.app", "format": "jpeg", "width": req["max_width"], "height": 800,
                            "data_b64": base64.b64encode(SYNTHETIC_JPEG).decode()})
                req = phone.recv_type("action")
                cond = req["plan"]["actions"][0]["until"]
                status = "ok" if cond.get("graph") == "sbdemo" else "failed"
                phone.send({"type": "action_result", "plan": req["plan"]["id"], "status": status,
                            "detail": "", "executed": 1})
                # console path: screenshot saved to a file
                req = phone.recv_type("screenshot")
                phone.send({"type": "screenshot_result", "id": req["id"], "status": "ok", "detail": "",
                            "package": "com.example.app", "format": "jpeg", "width": 540, "height": 1200,
                            "data_b64": base64.b64encode(SYNTHETIC_JPEG).decode()})

            t = threading.Thread(target=phone_side)
            t.start()
            refused = self.daemon.screenshot(timeout=5)
            self.assertEqual(refused["status"], "refused")
            ok = self.daemon.screenshot(max_width=400, timeout=5)
            self.assertEqual((ok["status"], ok["width"]), ("ok", 400))  # matched by id, not the decoy
            self.assertEqual(bd.screenshot_bytes(ok), SYNTHETIC_JPEG)
            res = self.daemon.wait_keyframe("sbdemo", "s1", score=0.8, timeout_ms=3000)
            self.assertEqual(res["status"], "ok")
            out: list[str] = []
            with tempfile.TemporaryDirectory() as d:
                path = os.path.join(d, "shot.jpg")
                console = bd.Console(self.daemon, out=out.append)
                self.assertTrue(console.handle(f"screenshot {path}"))
                with open(path, "rb") as fh:
                    self.assertEqual(fh.read(), SYNTHETIC_JPEG)
            self.assertIn("saved", out[-1])
            t.join(5)
        finally:
            phone.close()

    def test_requires_token(self):
        with self.assertRaises(ValueError):
            bd.BridgeDaemon("127.0.0.1", 0, "")


class ReviewFixTests(unittest.TestCase):
    def test_affirm_option_plans_outlive_the_question(self):
        p = bd.plan([bd.back()], ttl_ms=5_000)
        m = bd.affirm_msg("Go back?", [("Back", p), ("Skip", None)], timeout_ms=60_000)
        self.assertEqual(m["options"][0]["plan"]["ttl_ms"], 70_000)
        self.assertIsNone(m["options"][1]["plan"])
        self.assertEqual(p["ttl_ms"], 5_000)  # caller's plan is not mutated
        long_ttl = bd.plan([bd.back()], ttl_ms=200_000)
        self.assertEqual(bd.affirm_msg("q", [("x", long_ttl)], 15_000)["options"][0]["plan"]["ttl_ms"], 200_000)

    def test_verify_proof_never_raises(self):
        self.assertFalse(bd.verify_proof(TOKEN, "n", "é" * 64))
        self.assertFalse(bd.verify_proof(TOKEN, "n", 12345))
        self.assertFalse(bd.verify_proof(TOKEN, "n", None))
        self.assertTrue(bd.verify_proof(TOKEN, "n", bd.make_proof(TOKEN, "n")))

    def test_inbox_is_bounded(self):
        d = bd.BridgeDaemon("127.0.0.1", 0, TOKEN)
        for i in range(bd.MAX_INBOX + 50):
            d._dispatch({"type": "event", "kind": "window_changed", "data": {"n": i}})
        self.assertLessEqual(d.inbox.qsize(), bd.MAX_INBOX)
        self.assertEqual(d.inbox.get_nowait()["data"]["n"], 50)  # oldest were dropped


class HandshakeHardeningTests(unittest.TestCase):
    def setUp(self):
        self.daemon = bd.BridgeDaemon("127.0.0.1", 0, TOKEN, ping_interval=60).start()

    def tearDown(self):
        self.daemon.stop()

    def test_non_ascii_proof_is_rejected_cleanly(self):
        sock = socket.create_connection(("127.0.0.1", self.daemon.port), timeout=5)
        rfile = sock.makefile("rb")
        try:
            self.assertEqual(bd.decode(rfile.readline())["type"], "challenge")
            sock.sendall(bd.encode({"type": "hello", "device": "t", "proof": "é" * 64, "protocol": 1}))
            self.assertEqual(bd.decode(rfile.readline())["type"], "auth_error")
            self.assertEqual(rfile.readline(), b"")  # connection closed, not left hanging
            self.assertFalse(self.daemon.connected)
        finally:
            rfile.close()
            sock.close()



class MessageChannelTests(unittest.TestCase):
    def setUp(self):
        import tempfile
        self.dir = tempfile.mkdtemp(prefix="mbq")
        self.path = os.path.join(self.dir, "messages.json")

    def test_builder_types_and_validation(self):
        m = bd.msg_send_msg("Which level?", "choice", ["3", "4"], urgent=True, timeout_s=60)
        self.assertEqual(m["msg_type"], "quick_choice")
        self.assertEqual(m["options"], [{"label": "3"}, {"label": "4"}])
        self.assertTrue(m["urgent"])
        self.assertEqual(m["timeout_s"], 60)
        self.assertEqual(bd.msg_send_msg("x", "data")["msg_type"], "data_request")
        with self.assertRaises(ValueError):
            bd.msg_send_msg("x", "choice")
        with self.assertRaises(ValueError):
            bd.msg_send_msg("  ")
        with self.assertRaises(ValueError):
            bd.msg_send_msg("x", "bogus")

    def test_queue_persists_dedupes_and_keeps_order(self):
        q = bd.MessageQueue(self.path)
        self.assertTrue(q.add_event("msg_user", {"id": "u1", "text": "a"}, now=1))
        self.assertFalse(q.add_event("msg_user", {"id": "u1", "text": "a"}, now=2))  # resend after reconnect
        q.add_event("msg_user", {"id": "u2", "text": "b"}, now=3)
        q.add_event("msg_reply", {"id": "m1", "reply_id": "r1", "text": "yes"}, now=4)
        q2 = bd.MessageQueue(self.path)  # survives restart
        self.assertEqual([i["id"] for i in q2.take(bd.is_user_message)], ["u1", "u2"])
        self.assertEqual(q2.take(bd.is_user_message), [])
        self.assertEqual(q2.take(bd.reply_matches("m1"))[0]["text"], "yes")
        self.assertFalse(bd.MessageQueue(self.path).add_event("msg_user", {"id": "u1"}))  # still deduped

    def test_wait_times_out_without_reply(self):
        q = bd.MessageQueue(self.path)
        t0 = time.monotonic()
        self.assertEqual(q.wait_take(bd.reply_matches("m1"), 0.3), [])
        self.assertGreaterEqual(time.monotonic() - t0, 0.25)

    def test_end_to_end_with_phone(self):
        import threading
        daemon = bd.BridgeDaemon("127.0.0.1", 0, TOKEN, ping_interval=60)
        hub = bd.MessageHub(daemon, bd.MessageQueue(self.path))
        daemon.on_message = hub.handle
        daemon.start()
        ctl = bd.ControlServer(os.path.join(self.dir, "control.sock"), hub).start()
        try:
            # queued while the phone is offline, flushed on connect
            out = bd.control_request(self.dir, {"op": "msg", "msg": bd.msg_send_msg("hello"), "wait": 0})
            self.assertEqual(out["status"], "queued")
            phone = FakePhone(daemon.port)
            got = phone.recv_type("msg_send")
            self.assertEqual(got["text"], "hello")
            phone.send({"type": "event", "kind": "msg_delivered", "data": {"id": got["id"]}})
            self.assertTrue(wait_until(lambda: not hub.mq.outbox))

            # question with --wait answered by the phone
            m = bd.msg_send_msg("Continue?", "choice", ["Yes", "No"], timeout_s=30)
            res = {}
            th = threading.Thread(target=lambda: res.update(bd.control_request(self.dir, {"op": "msg", "msg": m, "wait": 5})))
            th.start()
            q = phone.recv_type("msg_send")
            phone.send({"type": "event", "kind": "msg_reply", "data": {"id": q["id"], "reply_id": "r1", "choice": 0, "text": "Yes"}})
            ack = phone.recv_type("msg_ack")
            self.assertEqual(ack, {"type": "msg_ack", "id": "r1", "read": False})
            th.join(5)
            self.assertEqual(res["status"], "replied")
            self.assertEqual(res["reply"]["choice"], 0)

            # spontaneous user instruction -> delivered ack, inbox, explicit read ack
            phone.send({"type": "event", "kind": "msg_user", "data": {"id": "u9", "text": "skip level 2"}})
            self.assertEqual(phone.recv_type("msg_ack")["read"], False)
            box = bd.control_request(self.dir, {"op": "inbox", "wait": 2})
            self.assertEqual([x["id"] for x in box["messages"]], ["u9"])
            self.assertEqual(bd.control_request(self.dir, {"op": "ack", "id": "u9"})["status"], "sent")
            self.assertEqual(phone.recv_type("msg_ack"), {"type": "msg_ack", "id": "u9", "read": True})

            # phone-side timeout ends the wait as timed_out (no action)
            m2 = bd.msg_send_msg("Risky?", "question", timeout_s=5)
            res2 = {}
            th2 = threading.Thread(target=lambda: res2.update(bd.control_request(self.dir, {"op": "msg", "msg": m2, "wait": 5})))
            th2.start()
            q2 = phone.recv_type("msg_send")
            phone.send({"type": "event", "kind": "msg_timeout", "data": {"id": q2["id"], "action": "none"}})
            th2.join(5)
            self.assertEqual(res2["status"], "timed_out")
            phone.close()
        finally:
            ctl.stop()
            daemon.stop()

    def test_cli_offline_queue_and_exit_codes(self):
        import contextlib
        import io
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(bd.main(["msg", "hi", "--state-dir", self.dir]), bd.EXIT_OFFLINE)
            self.assertEqual(bd.main(["msg", "x", "--type", "choice", "--state-dir", self.dir]), 2)
            self.assertEqual(bd.main(["ack", "u1", "--state-dir", self.dir]), 0)
        q = bd.MessageQueue(self.path)
        self.assertEqual([o["text"] for o in q.outbox], ["hi"])
        self.assertEqual(q.acks, ["u1"])


class ReadyOptionTests(unittest.TestCase):
    """Affirmation-first: executable options with a screen condition (synthetic package names only)."""

    def setUp(self):
        import tempfile
        self.dir = tempfile.mkdtemp(prefix="mbo")

    def test_option_spec(self):
        o = bd.parse_option_spec("Open settings=taptext:Settings;wait:text:Wi-Fi,4000", "normal")
        self.assertEqual(o["label"], "Open settings")
        self.assertEqual(o["risk"], "normal")
        self.assertEqual([a["do"] for a in o["action_plan"]["actions"]], ["tap_text", "wait"])
        self.assertEqual(o["action_plan"]["ttl_ms"], bd.OPTION_PLAN_TTL_MS)
        self.assertEqual(bd.parse_option_spec("Later"), {"label": "Later"})
        for bad in ("=back", "X=bogus:1"):
            with self.assertRaises(ValueError):
                bd.parse_option_spec(bad)
        with self.assertRaises(ValueError):
            bd.parse_option_spec("X=back", "dangerous")

    def test_executable_message_needs_screen_and_at_most_three(self):
        opt = bd.parse_option_spec("Back=back")
        screen = bd.screen_condition("com.example.notes", "Draft")
        m = bd.msg_send_msg("Leave the editor?", "choice", [opt, "Not now"], screen=screen)
        self.assertEqual(m["screen"], {"package": "com.example.notes", "text": "Draft"})
        self.assertEqual(m["options"][0]["action_plan"]["actions"][0]["do"], "back")
        self.assertEqual(m["options"][1], {"label": "Not now"})
        with self.assertRaises(ValueError):
            bd.msg_send_msg("x", "choice", [opt])  # no screen condition
        with self.assertRaises(ValueError):
            bd.msg_send_msg("x", "choice", [opt, "a", "b", "c"], screen=screen)
        self.assertIsNone(bd.screen_condition("  ", ""))
        # answer-only messages are unchanged (backwards compatible)
        self.assertNotIn("screen", bd.msg_send_msg("hi"))

    def test_affirm_risk_and_screen(self):
        p = bd.plan([bd.back()])
        m = bd.affirm_msg("Pay?", [("Pay", p, "payment"), ("No", None)], 20_000,
                          screen=bd.screen_condition("com.example.shop"))
        self.assertEqual(m["options"][0]["risk"], "payment")
        self.assertNotIn("risk", m["options"][1])
        self.assertEqual(m["screen"]["package"], "com.example.shop")
        with self.assertRaises(ValueError):
            bd.affirm_msg("q", [("x", p, "yolo")])

    def test_cli_options_offline(self):
        import contextlib
        import io
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(io.StringIO()):
            rc = bd.main(["options", "Open it?", "--option", "Open=taptext:Open", "--screen-package", "com.example.app",
                          "--state-dir", self.dir])
            self.assertEqual(rc, bd.EXIT_OFFLINE)
            # executable option without a screen condition is refused before anything is queued
            self.assertEqual(bd.main(["msg", "x", "--option", "Go=back", "--state-dir", self.dir]), 2)
        q = bd.MessageQueue(os.path.join(self.dir, "messages.json"))
        self.assertEqual(len(q.outbox), 1)
        sent = q.outbox[0]
        self.assertEqual(sent["msg_type"], "quick_choice")
        self.assertEqual(sent["screen"]["package"], "com.example.app")
        self.assertEqual(sent["options"][0]["action_plan"]["actions"][0], {"do": "tap_text", "text": "Open"})


class TimelineTests(unittest.TestCase):
    def setUp(self):
        import tempfile
        self.dir = tempfile.mkdtemp(prefix="mbt")
        self.path = os.path.join(self.dir, "messages.json")

    @staticmethod
    def batch(bid="rec_a_1_3", frames=None):
        b = {"batch": bid, "recording": "rec_a", "name": "Recording 1", "from": 1, "to": 3, "include_frames": bool(frames),
             "events": [{"seq": 1, "t": 1, "pkg": "com.example.app", "kind": "window", "summary": "screen"},
                        {"seq": 2, "t": 2, "pkg": "com.example.app", "kind": "click", "text": "Next", "summary": "tap Next"},
                        {"seq": 3, "t": 3, "pkg": "", "kind": "gap", "summary": "gap"}]}
        if frames:
            b["frames"] = frames
        return b

    def test_store_dedupes_and_decodes_frames(self):
        import base64
        st = bd.TimelineStore(os.path.join(self.dir, "timeline"))
        frames = [{"seq": 2, "format": "jpeg", "data_b64": base64.b64encode(b"\xff\xd8fake").decode()},
                  {"seq": 3, "format": "jpeg", "data_b64": "!!not base64!!"}]
        self.assertEqual(st.add(self.batch(frames=frames), now=10), "stored")
        self.assertEqual(st.add(self.batch(frames=frames), now=11), "duplicate")
        got = st.get("rec_a_1_3")
        self.assertNotIn("frames", got)  # base64 is not kept in the JSON
        self.assertEqual(len(got["frame_files"]), 1)
        with open(os.path.join(st.root, got["frame_files"][0]["file"]), "rb") as fh:
            self.assertEqual(fh.read(), b"\xff\xd8fake")
        idx = st.index()
        self.assertEqual([(b["batch"], b["events"], b["frames"]) for b in idx], [("rec_a_1_3", 3, 1)])
        with self.assertRaises(ValueError):
            st.add({"batch": "", "events": []})
        with self.assertRaises(ValueError):
            st.add({"batch": "x"})

    def test_batch_acked_only_after_store_and_cli(self):
        import contextlib
        import io
        daemon = bd.BridgeDaemon("127.0.0.1", 0, TOKEN, ping_interval=60)
        hub = bd.MessageHub(daemon, bd.MessageQueue(self.path))
        daemon.on_message = hub.handle
        daemon.start()
        ctl = bd.ControlServer(os.path.join(self.dir, "control.sock"), hub).start()
        try:
            phone = FakePhone(daemon.port)
            phone.send({"type": "event", "kind": "timeline_batch", "data": self.batch()})
            self.assertEqual(phone.recv_type("timeline_ack"), {"type": "timeline_ack", "batch": "rec_a_1_3", "status": "stored"})
            # resend after a reconnect: acked again (duplicate), stored once
            phone.send({"type": "event", "kind": "timeline_batch", "data": self.batch()})
            self.assertEqual(phone.recv_type("timeline_ack")["status"], "duplicate")
            # malformed batch: no ack (the phone keeps it queued) — the next ack is for the next good batch
            phone.send({"type": "event", "kind": "timeline_batch", "data": {"batch": "bad"}})
            phone.send({"type": "event", "kind": "timeline_batch", "data": self.batch("rec_b_1_3")})
            self.assertEqual(phone.recv_type("timeline_ack")["batch"], "rec_b_1_3")
            out = bd.control_request(self.dir, {"op": "timeline"})
            self.assertEqual([b["batch"] for b in out["batches"]], ["rec_a_1_3", "rec_b_1_3"])
            one = bd.control_request(self.dir, {"op": "timeline", "batch": "rec_a_1_3"})
            self.assertEqual(one["batch"]["events"][1]["text"], "Next")
            self.assertEqual(bd.control_request(self.dir, {"op": "status"})["timeline_batches"], 2)
            phone.close()
        finally:
            ctl.stop()
            daemon.stop()
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):  # offline: reads the stored files directly
            self.assertEqual(bd.main(["timeline", "--state-dir", self.dir]), 0)
            self.assertEqual(bd.main(["timeline", "nope", "--state-dir", self.dir]), 2)
        first = json.loads(buf.getvalue().splitlines()[0])
        self.assertEqual(first["daemon"], "not running")
        self.assertEqual(first["batches"][0]["batch"], "rec_a_1_3")


class A11yDiagTests(unittest.TestCase):
    """0.2.4: the phone's accessibility churn diagnosis in status, `diag`, and control status."""

    STATUS = {"type": "status", "paused": False, "accessibility": False, "overlay": True, "allowlist": 1,
              "screenshots": True, "daemon_screenshots": False, "a11y_generation": 29, "a11y_restarting": True,
              "recording": "paused", "recording_reason": "accessibility_restarting",
              "a11y_diag": {"v": 1, "pid": 4242, "proc_uptime_s": 900, "gen": 29, "bound": False, "listed": True,
                            "a11y_flag": True, "others": 1, "disconnects": {"unbind_while_enabled": 16},
                            "last_disconnect": "unbind_while_enabled", "last_gap_ms": 850, "connects": 17,
                            "crashes": 0, "last_exit": "user_requested@12-24 10:00:00", "last_exception": None,
                            "last_trigger": "rec_pause_auto@12-24 10:05:00",
                            "recent": ["12-24 10:05:00 unbind g29 p4242 cause=unbind_while_enabled via=unbind"]}}

    def test_format_and_health_subset(self):
        lines = bd.format_diag(self.STATUS)
        text = "\n".join(lines)
        self.assertIn("generation=29", text)
        self.assertIn("reason=accessibility_restarting", text)
        self.assertIn('{"unbind_while_enabled": 16}', text)
        self.assertIn("other_services=1", text)
        self.assertIn("cause=unbind_while_enabled", text)
        old = {k: v for k, v in self.STATUS.items() if k not in ("a11y_diag", "recording", "recording_reason")}
        self.assertIn("older than 0.2.4", bd.format_diag(old)[-1])
        self.assertEqual(bd.format_diag(None), ["no phone status yet (not connected?)"])
        h = bd.phone_health(self.STATUS)
        self.assertEqual(set(h), set(bd.PHONE_HEALTH_KEYS))
        self.assertNotIn("allowlist", h)
        self.assertIsNone(bd.phone_health(None))

    def test_recording_waiting_for_automation_reason(self):
        # 0.2.5: recording started while automation is paused keeps wire state "recording"
        # but says why nothing is captured; the daemon just prints the reason.
        st = dict(self.STATUS, paused=True, recording="recording", recording_reason="automation_paused")
        text = "\n".join(bd.format_diag(st))
        self.assertIn("recording=recording", text)
        self.assertIn("reason=automation_paused", text)

    def test_console_diag_requests_status(self):
        sent = []
        c = bd.Console(None, send=lambda m: sent.append(m) or True, out=lambda s: None)
        msg = c.build("diag")
        self.assertEqual(msg["type"], "session_cmd")
        self.assertEqual(msg["command"], "status")
        self.assertTrue(c.handle("diag"))
        self.assertEqual(sent[-1]["command"], "status")

    def test_control_status_includes_phone_health(self):
        import tempfile
        d = tempfile.mkdtemp(prefix="mbd")
        daemon = bd.BridgeDaemon("127.0.0.1", 0, TOKEN, ping_interval=60)
        hub = bd.MessageHub(daemon, bd.MessageQueue(os.path.join(d, "messages.json")))
        daemon.on_message = hub.handle
        daemon.start()
        ctl = bd.ControlServer(os.path.join(d, "control.sock"), hub).start()
        try:
            self.assertIsNone(bd.control_request(d, {"op": "status"})["phone"])
            phone = FakePhone(daemon.port)
            phone.send(self.STATUS)
            self.assertTrue(wait_until(lambda: daemon.last_status is not None))
            out = bd.control_request(d, {"op": "status"})
            self.assertEqual(out["phone"]["a11y_generation"], 29)
            self.assertEqual(out["phone"]["a11y_diag"]["disconnects"], {"unbind_while_enabled": 16})
            phone.close()
        finally:
            ctl.stop()
            daemon.stop()


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Builds the synthetic example package in examples/packages/synthetic-maa-demo/.

Everything here is synthetic: the target app id `com.example.demo` does not exist, the images are
flat shapes drawn by this script, and the source URL points at example.org. Standard library only.

    python3 examples/build_example_package.py          # (re)write folder + .musebridge zip
    python3 examples/build_example_package.py --check  # verify the checked-in files, change nothing

The checksum rules match docs/PACKAGES.md and engine/Packages.kt:
  files[path]  = sha256 of each file except musebridge.json
  checksum     = sha256 over the sorted lines "path<TAB>sha256<LF>"
"""

from __future__ import annotations

import hashlib
import json
import struct
import sys
import zipfile
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
PKG_DIR = HERE / "packages" / "synthetic-maa-demo"
ZIP_PATH = HERE / "packages" / "synthetic-maa-demo.musebridge"
MANIFEST = "musebridge.json"
ZIP_TIME = (1980, 1, 1, 0, 0, 0)


def png(width: int, height: int, fill: tuple[int, int, int], mark: tuple[int, int, int], shape: str) -> bytes:
    """Tiny RGB PNG with a flat background, a 2px border and a simple centred shape."""
    rows = bytearray()
    cx, cy = width / 2, height / 2
    for y in range(height):
        rows.append(0)  # filter: none
        for x in range(width):
            border = x < 2 or y < 2 or x >= width - 2 or y >= height - 2
            if shape == "circle":
                inside = (x - cx) ** 2 + (y - cy) ** 2 <= (min(width, height) * 0.3) ** 2
            elif shape == "bar":
                inside = abs(y - cy) < height * 0.15 and width * 0.2 < x < width * 0.8
            else:  # "check": two diagonal strokes
                inside = (abs((y - cy) - (x - cx * 0.8)) < 3 and x < cx) or (abs((cy - y) - (x - cx) * 0.9) < 3 and x >= cx * 0.8)
            rows += bytes(mark if (border or inside) else fill)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(rows), 9)) + chunk(b"IEND", b"")


# MaaFramework-style pipeline (v1 flat style, pixel coordinates at 1280x720). It deliberately
# includes one unsupported node (ColorMatch) so the import report / sandbox shows how that looks.
PIPELINE = {
    "DemoStart": {
        "recognition": "TemplateMatch",
        "template": "demo_start.png",
        "roi": [440, 480, 400, 160],
        "threshold": 0.8,
        "action": "Click",
        "next": ["DemoConfirm", "DemoAlreadyDone"],
        "on_error": ["DemoRecover"],
    },
    "DemoConfirm": {
        "recognition": "OCR",
        "expected": "Confirm",
        "roi": [400, 300, 480, 120],
        "action": "Click",
        "next": ["DemoSwipeList"],
        "interrupt": ["DemoCloseNotice"],
    },
    "DemoCloseNotice": {
        "recognition": "TemplateMatch",
        "template": "demo_close.png",
        "action": "Click",
    },
    "DemoSwipeList": {
        "action": "Swipe",
        "begin": [640, 560, 1, 1],
        "end": [640, 200, 1, 1],
        "duration": 400,
        "next": ["DemoDone"],
    },
    "DemoAlreadyDone": {
        "recognition": "ColorMatch",
        "lower": [0, 120, 0],
        "upper": [80, 255, 80],
        "action": "DoNothing",
        "next": ["DemoDone"],
    },
    "DemoRecover": {
        "action": "Key",
        "key": 4,
        "next": ["DemoStart"],
    },
    "DemoDone": {
        "recognition": "TemplateMatch",
        "template": "demo_done.png",
        "action": "StopTask",
    },
}

INTERFACE = {
    "name": "Synthetic Maa demo",
    "version": "1.0.0",
    "url": "https://example.org/synthetic-maa-demo",
    "task": [{"name": "Demo daily routine", "entry": "DemoStart"}],
}


def build_files() -> dict[str, bytes]:
    files: dict[str, bytes] = {
        "pipeline/demo.json": (json.dumps(PIPELINE, indent=2) + "\n").encode(),
        "interface.json": (json.dumps(INTERFACE, indent=2) + "\n").encode(),
        "image/demo_start.png": png(96, 40, (255, 143, 177), (43, 45, 66), "bar"),
        "image/demo_close.png": png(32, 32, (255, 244, 248), (43, 45, 66), "circle"),
        "image/demo_done.png": png(64, 64, (189, 238, 214), (43, 45, 66), "check"),
        "README.txt": (
            "Synthetic example package for Muse Bridge. Not a real app automation.\n"
            "Targets the placeholder app id com.example.demo. See docs/PACKAGES.md.\n"
        ).encode(),
    }
    return files


def file_hashes(files: dict[str, bytes]) -> dict[str, str]:
    return {p: hashlib.sha256(b).hexdigest() for p, b in sorted(files.items()) if p != MANIFEST}


def aggregate(hashes: dict[str, str]) -> str:
    return hashlib.sha256("".join(f"{p}\t{h}\n" for p, h in sorted(hashes.items())).encode()).hexdigest()


def manifest_for(files: dict[str, bytes]) -> dict:
    hashes = file_hashes(files)
    return {
        "format": "musebridge-package",
        "format_version": 1,
        "kind": "maa",
        "name": "Synthetic Maa demo",
        "version": "1.0.0",
        "author": "example-org",
        "license": "MIT",
        "source": "https://example.org/synthetic-maa-demo",
        "description": "Synthetic MaaFramework-style pipeline: template match, OCR text, swipe, Back key, "
                       "branching next/interrupt/on_error and one unsupported ColorMatch node.",
        "capabilities": ["gestures", "screenshot", "layout"],
        "apps": ["com.example.demo"],
        "resolution": [1280, 720],
        "entries": [{"name": "Demo daily routine", "entry": "DemoStart"}],
        "created_ms": 0,
        "files": hashes,
        "checksum": aggregate(hashes),
    }


def zip_bytes(files: dict[str, bytes]) -> bytes:
    import io

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for path in sorted(files):
            info = zipfile.ZipInfo(path, ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            z.writestr(info, files[path])
    return buf.getvalue()


def verify_folder(folder: Path) -> list[str]:
    """Returns problems (empty list = package verifies)."""
    problems = []
    manifest = json.loads((folder / MANIFEST).read_text(encoding="utf-8"))
    for path, want in manifest.get("files", {}).items():
        f = folder / path
        if not f.is_file():
            problems.append(f"missing {path}")
        elif hashlib.sha256(f.read_bytes()).hexdigest() != want:
            problems.append(f"hash mismatch {path}")
    if aggregate(manifest.get("files", {})) != manifest.get("checksum"):
        problems.append("aggregate checksum mismatch")
    return problems


def main(argv: list[str]) -> int:
    files = build_files()
    manifest = manifest_for(files)
    all_files = dict(files)
    all_files[MANIFEST] = (json.dumps(manifest, indent=2) + "\n").encode()
    if "--check" in argv:
        problems = verify_folder(PKG_DIR)
        for p, data in all_files.items():
            if not (PKG_DIR / p).is_file() or (PKG_DIR / p).read_bytes() != data:
                problems.append(f"out of date: {p} (run without --check)")
        if ZIP_PATH.is_file() and ZIP_PATH.read_bytes() != zip_bytes(all_files):
            problems.append(f"out of date: {ZIP_PATH.name}")
        print("\n".join(problems) or "example package OK")
        return 1 if problems else 0
    for path, data in all_files.items():
        out = PKG_DIR / path
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_bytes(data)
    ZIP_PATH.write_bytes(zip_bytes(all_files))
    print(f"wrote {PKG_DIR.relative_to(HERE.parent)} and {ZIP_PATH.relative_to(HERE.parent)} (checksum {manifest['checksum'][:16]}…)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

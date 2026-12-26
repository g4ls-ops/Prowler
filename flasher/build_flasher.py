#!/usr/bin/env python3
"""Build the offline Prowler flasher: one HTML file with esptool-js and the
firmware images embedded, so it works without internet.

usage: build_flasher.py --esptool bundle.js --firmware-dir out/ --out prowler-flasher.html
       [--version 1.0.0] [--commit SHA]

--firmware-dir holds firmware-<variant>/prowler-<variant>-merged.bin
(the CI artifact layout). Variants are embedded in the order below if present.
"""
import argparse
import base64
import datetime
import hashlib
import json
import pathlib
import sys

VARIANTS = [
    ("ouispy", "OUI-SPY", "XIAO ESP32-S3 on the OUI-SPY board, with buzzer"),
    ("s3", "XIAO ESP32-S3", "Bare board, no buzzer"),
    ("c5", "XIAO ESP32-C5", "Bare board, no buzzer"),
]

ESPTOOL_TAG = '<script type="text/plain" id="esptool-src"></script>'
FIRMWARE_TAG = '<script type="application/json" id="kb-firmware">null</script>'


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--template", default=str(pathlib.Path(__file__).with_name("index.html")))
    ap.add_argument("--esptool", required=True)
    ap.add_argument("--firmware-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--version", default="")
    ap.add_argument("--commit", default="")
    ap.add_argument("--fonts", default=str(pathlib.Path(__file__).with_name("fonts.css")))
    a = ap.parse_args()

    html = pathlib.Path(a.template).read_text(encoding="utf-8")
    fonts_link = '<link rel="stylesheet" href="fonts.css" id="fontsLink">'
    fonts = pathlib.Path(a.fonts)
    if fonts_link in html and fonts.exists():
        css = fonts.read_text(encoding="utf-8").replace("</", "<\\/")
        html = html.replace(fonts_link, "<style>" + css + "</style>")
        print(f"embedded fonts ({len(css)} bytes)")
    if ESPTOOL_TAG not in html or FIRMWARE_TAG not in html:
        print("template markers not found", file=sys.stderr)
        return 1

    bundle = pathlib.Path(a.esptool).read_text(encoding="utf-8")
    if "ESPLoader" not in bundle or "Transport" not in bundle:
        print("esptool bundle does not export ESPLoader/Transport", file=sys.stderr)
        return 1
    bundle_b64 = base64.b64encode(bundle.encode("utf-8")).decode("ascii")

    root = pathlib.Path(a.firmware_dir)
    variants = []
    for vid, title, desc in VARIANTS:
        hits = sorted(root.glob(f"**/prowler-{vid}-merged.bin"))
        if not hits:
            continue
        data = hits[0].read_bytes()
        if len(data) < 0x3000 or 0xE9 not in (data[0], data[0x2000]):  # the C5 bootloader starts at 0x2000
            print(f"{hits[0]} is not an ESP image", file=sys.stderr)
            return 1
        variants.append({
            "id": vid,
            "title": title,
            "description": desc,
            "file": hits[0].name,
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "data": base64.b64encode(data).decode("ascii"),
        })
        print(f"embedded {hits[0].name} ({len(data)} bytes)")
    if not variants:
        print("no firmware images found", file=sys.stderr)
        return 1

    payload = {
        "variants": variants,
        "build": {
            "version": a.version,
            "commit": a.commit,
            "date": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d %H:%M UTC"),
        },
    }
    fw_json = json.dumps(payload, separators=(",", ":")).replace("</", "<\\/")
    html = html.replace(ESPTOOL_TAG, '<script type="text/plain" id="esptool-src">' + bundle_b64 + "</script>")
    html = html.replace(FIRMWARE_TAG, '<script type="application/json" id="kb-firmware">' + fw_json + "</script>")
    pathlib.Path(a.out).write_text(html, encoding="utf-8")
    print(f"wrote {a.out} ({len(html)} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

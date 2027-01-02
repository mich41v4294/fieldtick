#!/usr/bin/env python3
"""Writes src/<flavour>/res/raw/watchface.xml of every FieldTick watch face (Watch Face Format).

    python3 wear-watchface/tools/gen_watchface.py [--out DIR]

One generator per face in wf/faces/<flavour>.py (each exposes generate()), shared code in wf/common.py. Needs only the Python 3.9+
standard library (Pillow is needed only by the faces' write_art(), which draws the hand PNGs by hand). Never edit the XML by hand.

--out DIR writes DIR/<flavour>/res/raw/watchface.xml instead of src/ (the default). `./gradlew :wear-watchface:checkWatchFaces` (part of
`checkDocs`, so of CI) generates into a temporary directory and fails when the output differs from the committed XML.
FLAVOURS must match the productFlavors of wear-watchface/build.gradle.kts (WatchFaceConfigTest checks that).
"""
import importlib
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from wf.common import OUT  # noqa: E402

FLAVOURS = ("analog", "digital", "classic", "minimal", "tactical")

if __name__ == "__main__":
    args = sys.argv[1:]
    out = OUT
    if args[:1] == ["--out"] and len(args) == 2:
        out = pathlib.Path(args[1])
    elif args:
        sys.exit(__doc__)
    for flavour in FLAVOURS:
        gen = importlib.import_module(f"wf.faces.{flavour}").generate
        p = out / flavour / "res" / "raw" / "watchface.xml"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(gen())
        print("wrote", p)

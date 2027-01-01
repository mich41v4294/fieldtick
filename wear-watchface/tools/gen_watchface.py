#!/usr/bin/env python3
"""Writes src/<flavour>/res/raw/watchface.xml of every FieldTick watch face (Watch Face Format).

    python3 wear-watchface/tools/gen_watchface.py

One generator per face in wf/faces/<flavour>.py (each exposes generate()), shared code in wf/common.py. Flavours must match
the productFlavors of wear-watchface/build.gradle.kts (WatchFaceGeneratorTest checks that). Never edit the XML by hand.
"""
import importlib
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from wf.common import OUT  # noqa: E402

FLAVOURS = ("analog", "digital", "classic", "minimal", "tactical")

if __name__ == "__main__":
    for flavour in FLAVOURS:
        gen = importlib.import_module(f"wf.faces.{flavour}").generate
        p = OUT / flavour / "res" / "raw" / "watchface.xml"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(gen())
        print("wrote", p)

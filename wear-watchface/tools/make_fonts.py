#!/usr/bin/env python3
"""Cuts the bundled watch-face fonts (src/main/res/font/ft_flex_<weight>.ttf) from the variable Google Sans Flex (SIL OFL 1.1).

    python3 wear-watchface/tools/make_fonts.py <path to GoogleSansFlex-VF.ttf>     (needs fontTools: pip install fonttools)

Source (pinned): the variable font GoogleSansFlex-VF.ttf of https://github.com/googlefonts/googlesans-flex, version 5.000 (its name ID 5
reads "Version 5.000;[cedf1e9]", cedf1e9 being the upstream build commit), SHA-256 a9ac7707...a77ba (SOURCE_SHA256 below; the script
refuses any other file, so the bundled TTFs are reproducible from exactly that file with fontTools (see REQUIREMENTS below)).
The upstream file is not kept in the repository (3.9 MB); this script is the recipe: static instances of four weights (default
width and optical size, no rounding, no slant), digits remapped to the tabular-figure glyphs (WFF v4 cannot switch OpenType
features, and a clock with proportional digits jitters), subset to Latin, Latin Extended-A and the symbols the faces use, hinting
dropped, copyright and licence notice (name IDs 0, 13 and 14) kept; name ID 0 is the copyright line of third_party_licenses/
GoogleSansFlex-OFL-1.1.txt and NOTICE (the upstream file carries "Copyright 2015 Google LLC" there). An instance is a Modified Version under the OFL, so the family is renamed
"FT Flex" (the Google trademarks are not used as a name, see third_party_licenses/GoogleSansFlex-OFL-1.1.txt).
"""
import hashlib
import pathlib
import sys

from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

SOURCE_SHA256 = "a9ac770798857d5e8ac593ced42b22e40a7c08cec98319f92b0eccc2783a77ba"   # GoogleSansFlex-VF.ttf, version 5.000;[cedf1e9]
COPYRIGHT = "Copyright 2015 The Google Sans Flex Authors (https://github.com/googlefonts/googlesans-flex)"   # as in the OFL file and NOTICE
REQUIREMENTS = "fonttools==4.69.1"   # the version the bundled files were cut with (pip install fonttools==4.69.1)
OUT = pathlib.Path(__file__).resolve().parent.parent / "src" / "main" / "res" / "font"
WEIGHTS = {"light": (300, "Light"), "regular": (400, "Regular"), "medium": (500, "Medium"), "semibold": (600, "SemiBold")}
# Basic Latin, Latin-1, Latin Extended-A (Czech, Slovak), mu, minus, dashes, ellipsis, bullet, degree sign and arrows' neighbours.
UNICODES = list(range(0x20, 0x7F)) + list(range(0xA0, 0x100)) + list(range(0x100, 0x180)) + [
    0x3BC, 0x2212, 0x2013, 0x2014, 0x2026, 0x2022, 0x2032, 0x2033]
TNUM = {c: n + ".tf" for c, n in zip("0123456789", "zero one two three four five six seven eight nine".split())}


def cut(src, key):
    wght, style = WEIGHTS[key]
    font = TTFont(src)
    font = instancer.instantiateVariableFont(font, {"wght": wght, "wdth": 100, "opsz": 18, "ROND": 0, "slnt": 0})
    for table in font["cmap"].tables:
        for c, g in TNUM.items():
            if ord(c) in table.cmap:
                table.cmap[ord(c)] = g
    opts = subset.Options()
    opts.hinting = False
    opts.layout_features = ["kern", "mark", "mkmk", "locl"]
    opts.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]
    opts.notdef_outline = True
    opts.glyph_names = False
    sub = subset.Subsetter(opts)
    sub.populate(unicodes=UNICODES)
    sub.subset(font)
    name = font["name"]
    family = "FT Flex"
    for pid, eid, lid in ((3, 1, 0x409), (1, 0, 0)):
        name.setName(COPYRIGHT, 0, pid, eid, lid)
    for rec in list(name.names):
        if rec.nameID in (16, 17, 25):
            name.names.remove(rec)
    for pid, eid, lid in ((3, 1, 0x409), (1, 0, 0)):
        name.setName(family + ("" if style == "Regular" else " " + style), 1, pid, eid, lid)
        name.setName("Regular", 2, pid, eid, lid)
        name.setName(f"FTFlex-{style} 1.0", 3, pid, eid, lid)
        name.setName(f"{family} {style}", 4, pid, eid, lid)
        name.setName(f"FTFlex-{style}", 6, pid, eid, lid)
    font["OS/2"].usWeightClass = wght
    for t in ("STAT", "fvar", "avar", "gvar", "HVAR", "MVAR"):
        if t in font:
            del font[t]
    path = OUT / f"ft_flex_{key}.ttf"
    font.save(path)
    print(path.name, path.stat().st_size, "bytes")


if __name__ == "__main__":
    digest = hashlib.sha256(pathlib.Path(sys.argv[1]).read_bytes()).hexdigest()
    if digest != SOURCE_SHA256:
        sys.exit(f"{sys.argv[1]} has SHA-256 {digest}, expected {SOURCE_SHA256} (GoogleSansFlex-VF.ttf, version 5.000): wrong upstream file")
    OUT.mkdir(parents=True, exist_ok=True)
    for k in WEIGHTS:
        cut(sys.argv[1], k)

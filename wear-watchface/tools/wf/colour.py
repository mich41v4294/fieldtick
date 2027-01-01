"""Colour model of the FieldTick watch faces: a compact HCT (CAM16 hue and chroma, CIE L* tone) implementation and the mapping of
Material 3 colour roles onto the five colour slots of a watch-face theme (see docs/design/WEAR_STYLE_GUIDE.md, "Material 3
Expressive system").

HCT is CAM16 hue (h) and chroma (c) with the CIE L* tone (t) of the colour: equal tones have equal contrast, whatever the hue. This is
a port of the published Material Color Utilities maths (CAM16 forward and inverse in the sRGB viewing conditions) with a simple
gamut fit: for a requested (h, c, t) the chroma is lowered by bisection until the colour fits sRGB, so a result can differ by a
few RGB steps from the reference solver. That is enough for a palette that is generated once and written into common.py as literals.

Run `python3 -m wf.colour` (from wear-watchface/tools) to print every theme with its contrast figures.
"""
import math

# ---- sRGB <-> XYZ ---------------------------------------------------------------------------------------------------------
_SRGB_TO_XYZ = ((0.41233895, 0.35762064, 0.18051042), (0.2126, 0.7152, 0.0722), (0.01932141, 0.11916382, 0.95034478))
_XYZ_TO_SRGB = ((3.2413774792388685, -1.5376652402851851, -0.49885366846268053),
                (-0.9691452513005321, 1.8758853451067872, 0.04156585616912061),
                (0.05562093689691305, -0.20395524564742123, 1.0571799111220335))
_WHITE = (95.047, 100.0, 108.883)  # D65
_M16 = ((0.401288, 0.650173, -0.051461), (-0.250268, 1.204414, 0.045854), (-0.002079, 0.048952, 0.953127))
_M16_INV = ((1.8620678, -1.0112547, 0.14918678), (0.38752654, 0.62144744, -0.00897398), (-0.01584150, -0.03412294, 1.0499644))


def _mul(m, v):
    return tuple(sum(m[i][j] * v[j] for j in range(3)) for i in range(3))


def _lin(c):  # 0..255 -> 0..100 linear
    c /= 255
    return (c / 12.92 if c <= 0.040449936 else ((c + 0.055) / 1.055) ** 2.4) * 100


def _delin(v):  # 0..100 linear -> 0..255 (unclamped float)
    v /= 100
    return (v * 12.92 if v <= 0.0031308 else 1.055 * v ** (1 / 2.4) - 0.055) * 255


def hex_to_rgb(h):
    h = h.lstrip("#")[-6:]
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def rgb_to_hex(rgb):
    return "#%02X%02X%02X" % tuple(max(0, min(255, round(c))) for c in rgb)


def y_from_tone(t):
    ft = (t + 16) / 116
    return (ft ** 3 if ft ** 3 > 216 / 24389 else (116 * ft - 16) / (24389 / 27)) * 100


def tone_of_y(y):
    y /= 100
    return 116 * y ** (1 / 3) - 16 if y > 216 / 24389 else (24389 / 27) * y


def tone_of_hex(h):
    return tone_of_y(_mul(_SRGB_TO_XYZ, [_lin(c) for c in hex_to_rgb(h)])[1])


# ---- CAM16 in the standard sRGB viewing conditions -----------------------------------------------------------------------
def _viewing():
    la = 200 / math.pi * y_from_tone(50) / 100
    n = y_from_tone(50) / 100
    rgb_w = _mul(_M16, _WHITE)
    f, c, nc = 1.0, 0.69, 1.0
    d = max(0, min(1, f * (1 - (1 / 3.6) * math.exp((-la - 42) / 92))))
    rgb_d = [d * (100 / w) + 1 - d for w in rgb_w]
    k = 1 / (5 * la + 1)
    k4 = k ** 4
    fl = k4 * la + 0.1 * (1 - k4) ** 2 * (5 * la) ** (1 / 3)
    nbb = 0.725 / n ** 0.2
    z = 1.48 + math.sqrt(n)
    adapted = [(fl * rgb_d[i] * rgb_w[i] / 100) ** 0.42 for i in range(3)]
    ra = [400 * a / (a + 27.13) for a in adapted]
    aw = (2 * ra[0] + ra[1] + 0.05 * ra[2]) * nbb
    return dict(n=n, rgb_d=rgb_d, fl=fl, nbb=nbb, ncb=nbb, z=z, c=c, nc=nc, aw=aw)


VC = _viewing()


def _xyz_to_cam(xyz):
    rc = _mul(_M16, xyz)
    ra = []
    for i in range(3):
        d = VC["rgb_d"][i] * rc[i]
        a = (VC["fl"] * abs(d) / 100) ** 0.42
        ra.append(math.copysign(400 * a / (a + 27.13), d))
    a = (11 * ra[0] - 12 * ra[1] + ra[2]) / 11
    b = (ra[0] + ra[1] - 2 * ra[2]) / 9
    u = (20 * ra[0] + 20 * ra[1] + 21 * ra[2]) / 20
    p2 = (40 * ra[0] + 20 * ra[1] + ra[2]) / 20
    hue = math.degrees(math.atan2(b, a)) % 360
    ac = p2 * VC["nbb"]
    j = 100 * (ac / VC["aw"]) ** (VC["c"] * VC["z"])
    hp = hue + 360 if hue < 20.14 else hue
    e_hue = 0.25 * (math.cos(math.radians(hp) + 2) + 3.8)
    p1 = 50000 / 13 * e_hue * VC["nc"] * VC["ncb"]
    t = p1 * math.hypot(a, b) / (u + 0.305)
    alpha = t ** 0.9 * (1.64 - 0.29 ** VC["n"]) ** 0.73
    return j, alpha * math.sqrt(j / 100), hue


def _cam_to_xyz(j, c, h):
    alpha = 0 if c == 0 or j == 0 else c / math.sqrt(j / 100)
    t = (alpha / (1.64 - 0.29 ** VC["n"]) ** 0.73) ** (1 / 0.9)
    hr = math.radians(h)
    e_hue = 0.25 * (math.cos(hr + 2) + 3.8)
    ac = VC["aw"] * (j / 100) ** (1 / VC["c"] / VC["z"])
    p1 = 50000 / 13 * e_hue * VC["nc"] * VC["ncb"]
    p2 = ac / VC["nbb"]
    hs, hc = math.sin(hr), math.cos(hr)
    gamma = 23 * (p2 + 0.305) * t / (23 * p1 + 11 * t * hc + 108 * t * hs)
    a, b = gamma * hc, gamma * hs
    ra = (460 * p2 + 451 * a + 288 * b) / 1403
    ga = (460 * p2 - 891 * a - 261 * b) / 1403
    ba = (460 * p2 - 220 * a - 6300 * b) / 1403
    out = []
    for i, v in enumerate((ra, ga, ba)):
        base = max(0, 27.13 * abs(v) / (400 - abs(v)))
        out.append(math.copysign(100 / VC["fl"] * base ** (1 / 0.42), v) / VC["rgb_d"][i])
    return _mul(_M16_INV, out)


def hct_of_hex(h):
    """(hue, chroma, tone) of an #RRGGBB colour."""
    xyz = _mul(_SRGB_TO_XYZ, [_lin(c) for c in hex_to_rgb(h)])
    _, c, hue = _xyz_to_cam(xyz)
    return hue, c, tone_of_y(xyz[1])


def _rgb_float(j, c, h):
    lin = _mul(_XYZ_TO_SRGB, _cam_to_xyz(j, c, h))
    return [_delin(max(v, 0)) if v > -1e-9 else -1 for v in lin], lin


def _fits(lin):
    return all(-0.5 <= v <= 100.5 for v in lin)


def hct_to_hex(hue, chroma, tone):
    """The colour of HCT (hue, chroma, tone); the chroma is reduced until it fits sRGB."""
    if tone <= 0:
        return "#000000"
    if tone >= 100:
        return "#FFFFFF"
    y = y_from_tone(tone)

    def at(c):  # the colour of chroma c whose luminance is y (bisection on J)
        lo, hi = 0.0, 100.0
        for _ in range(50):
            mid = (lo + hi) / 2
            if _mul(_XYZ_TO_SRGB_Y, _cam_to_xyz(mid, c, hue))[0] < y:
                lo = mid
            else:
                hi = mid
        return _mul(_XYZ_TO_SRGB, _cam_to_xyz((lo + hi) / 2, c, hue))
    lin = at(chroma)
    if not _fits(lin):
        lo, hi = 0.0, chroma
        for _ in range(28):
            mid = (lo + hi) / 2
            if _fits(at(mid)):
                lo = mid
            else:
                hi = mid
        lin = at(lo)
    return rgb_to_hex([_delin(min(max(v, 0), 100)) for v in lin])


_XYZ_TO_SRGB_Y = ((0.0, 1.0, 0.0), (0, 0, 0), (0, 0, 0))  # only the Y row is used to match the luminance


# ---- contrast ---------------------------------------------------------------------------------------------------------
def luminance(h):
    return _mul(_SRGB_TO_XYZ, [_lin(c) for c in hex_to_rgb(h)])[1] / 100


def contrast(a, b="#000000"):
    la, lb = luminance(a), luminance(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def blend_over(fg, bg, alpha):
    """fg at [alpha] (0..1) over bg, as #RRGGBB."""
    return rgb_to_hex([f * alpha + b * (1 - alpha) for f, b in zip(hex_to_rgb(fg), hex_to_rgb(bg))])


# ---- Theme roles -------------------------------------------------------------------------------------------------------
# Material 3 dark scheme roles on black, mapped onto the five WFF slots (time, label, hour_tick, minute_tick, accent):
#   time        = on-surface          neutral palette (hue of the primary seed, chroma 4), tone 92 (near white, never pure #FFF)
#   label       = on-surface-variant  neutral-variant palette (primary hue, chroma 8), tone 78
#   hour_tick   = outline             tone 60; carries the TERTIARY seed as a quiet second accent (its hue, chroma 16)
#   minute_tick = outline-variant     neutral-variant palette (primary hue, chroma 8), tone 30; it is also the complication track
#   accent      = primary             primary tonal palette (chroma of the seed, at least 48), tone 80
DAY_TONES = {"time": 92, "label": 78, "hour_tick": 60, "minute_tick": 30, "accent": 80}
# Night themes are single-hue and low blue: a red or amber cannot keep its hue at the day tones (it washes out towards pink and
# cream, and the blue channel rises), so the tones are lower and the chroma is the maximum the gamut allows. Text roles still
# reach 4.5:1 on black.
NIGHT_TONES = {"time": 62, "label": 56, "hour_tick": 44, "minute_tick": 22, "accent": 52}
# Night vision (green) and any other one-hue palette: bright and saturated, not low blue.
MONO_TONES = {"time": 88, "label": 74, "hour_tick": 58, "minute_tick": 26, "accent": 82}


def theme_from_seeds(primary_seed, tertiary_seed=None, kind="day"):
    """The five theme colours [time, label, hour_tick, minute_tick, accent] (#RRGGBB) of two seed colours. [kind]: "day" (M3 dark
    roles, DAY_TONES), "night" (one hue, low blue, NIGHT_TONES, the tertiary seed is ignored) or "mono" (one saturated hue)."""
    ph, pc, _ = hct_of_hex(primary_seed)
    th, tc, _ = hct_of_hex(tertiary_seed or primary_seed)
    if kind == "night":
        t = NIGHT_TONES
        return [hct_to_hex(ph, 85, t[k]) for k in ("time", "label", "hour_tick", "minute_tick", "accent")]
    if kind == "mono":
        t = MONO_TONES
        return [hct_to_hex(ph, 60, t["time"]), hct_to_hex(ph, 90, t["label"]), hct_to_hex(ph, 70, t["hour_tick"]),
                hct_to_hex(ph, 40, t["minute_tick"]), hct_to_hex(ph, 120, t["accent"])]
    t = DAY_TONES
    return [hct_to_hex(ph, 4, t["time"]), hct_to_hex(ph, 8, t["label"]), hct_to_hex(th, max(16, min(tc, 24)), t["hour_tick"]),
            hct_to_hex(ph, 8, t["minute_tick"]), hct_to_hex(ph, max(48, pc), t["accent"])]


# id -> (primary seed, tertiary seed, kind). common.THEMES holds the resulting literals (the generator asserts they match).
THEME_SEEDS = {
    "day": ("#4F8EF7", "#7E6BD9", "day"),
    "ice": ("#2FB5E6", "#5E8CC7", "day"),
    "ember": ("#F27D35", "#D4504A", "day"),
    "olive": ("#8DB04A", "#C4A53F", "day"),
    "night_red": ("#E0483A", None, "night"),
    "night_amber": ("#E8A030", None, "night"),
}
# Face-specific palettes of the Tactical face (see wf/faces/tactical.py).
EXTRA_THEME_SEEDS = {
    "nvg": ("#6BFF4F", None, "mono"),
    "sand": ("#D4B26A", "#A98F5E", "day"),
}


def derive(seeds):
    return {k: theme_from_seeds(*v) for k, v in seeds.items()}


def report():
    for group in (THEME_SEEDS, EXTRA_THEME_SEEDS):
        for tid, cols in derive(group).items():
            print(f'    "{tid}": [{", ".join(chr(34) + c + chr(34) for c in cols)}],')
    for tid, cols in derive({**THEME_SEEDS, **EXTRA_THEME_SEEDS}).items():
        r, g, b = hex_to_rgb(cols[0])
        print(tid, "contrast on black time %.1f label %.1f hour %.1f minute %.1f accent %.1f | accent on track %.1f | blue/max(r,g) of time %.2f"
              % (*[contrast(c) for c in cols], contrast(cols[4], cols[3]), b / max(1, max(r, g))))


if __name__ == "__main__":
    report()

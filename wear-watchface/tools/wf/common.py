"""Shared library of the FieldTick Watch Face Format generators (see docs/design/WEAR_STYLE_GUIDE.md, "Watch-face generator").

Every face lives in wf/faces/<flavour>.py and exposes generate() -> XML text; gen_watchface.py writes them all. This module holds
the user configurations (theme, background, font, switches), the complication slot builders for every complication type, the
tick / numeral / hand builders and the ambient helpers. Geometry is in the 450x450 WFF reference frame.
"""
import math
import pathlib
import sys

OUT = pathlib.Path(__file__).resolve().parent.parent.parent / "src"
W = 450
C = W / 2

PROVIDER_PKG = "app.fieldtick"
P_RATE = f"{PROVIDER_PKG}/app.fieldtick.wear.surfaces.DoseRateComplicationService"
P_DOSE = f"{PROVIDER_PKG}/app.fieldtick.wear.surfaces.CumulativeDoseComplicationService"
P_STATUS = f"{PROVIDER_PKG}/app.fieldtick.wear.surfaces.StatusComplicationService"

# Level colours (the same as the watch app's WatchNotifications.levelArgb).
LEVEL_COLOURS = {0: "#3DDC97", 1: "#FFC531", 2: "#FF8A3D", 3: "#FF4040", 4: "#C9A0FF", 5: "#8B9298"}
RAMP = ["#3DDC97", "#FFC531", "#FF8A3D", "#FF4040"]  # dose-rate gauge, green -> red along the log scale
DOSE_BLUE = "#7FD3FF"
HOUR_TICK, MIN_TICK = "#8B9298", "#2A2E31"
HOUR_TICK_AMB, MIN_TICK_AMB = "#4A5054", "#191C1E"
HAND, HAND_AMB = "#E8EAED", "#9AA0A6"
CLASSIC_ACCENT = "#C9A45C"  # champagne: the seconds line of the Classic face only
# Type scale shared by both faces (450 px reference frame; 1 unit is ~0.5 dp): labels >= 11 dp-equivalent and a
# contrast of >= 9:1 on black (Wear guidance asks for 4.5:1 minimum).
LABEL, VALUE, LABEL_AMB, VALUE_AMB = "#C4C9CE", "#F2F3F5", "#9AA0A6", "#C9CDD1"
DATE = "#D5D9DD"

# ---- User configuration: "theme" (Standard / variants / Night red / Night amber) and "background" -------------------
# One ColorConfiguration carries the palette of the face as numbered colours, so every text, tick, hand and accent refers to
# [CONFIGURATION.theme.N] and switching the theme recolours the face without duplicating it. The Watch Face Format allows at most
# FIVE colours per ColorOption (validator: userStyleColorOptionType maxLength 5), so a palette has exactly these five slots.
# Everything else a face used to need as a slot is an alias (THEME_ALIASES): the hands use "time", the seconds use "accent",
# the date and the quiet text use "label" (the library dims them with an alpha where they used to be fainter).
# The night themes are low-blue (a dark-adapted eye stays adapted) and never brighter than needed. A night mode is the presets
# "Night red" / "Night amber" (Flavors, see FLAVORS_DEFAULT): theme + black background + seconds off in one tap. Alarm level colours
# (band, badge, status, gauges) stay the palette's level colours on purpose: an alarm must be recognisable at night too.
THEME_SLOTS = ("time", "label", "hour_tick", "minute_tick", "accent")
THEME_ALIASES = {"hand": "time", "seconds": "accent", "date": "label", "dim": "label"}
MAX_THEME_COLOURS = 5  # validator limit of a ColorOption
DIM_ALPHA = 175  # the alpha that makes "label" as faint as the old "dim" slot (#9AA0A6 against #C4C9CE)
THEMES = {
    # id: colours in THEME_SLOTS order.
    "day": [VALUE, LABEL, HOUR_TICK, MIN_TICK, DOSE_BLUE],
    "night_red": ["#DB4B3D", "#D0493E", "#A8382F", "#4A1A16", "#B83A30"],
    "night_amber": ["#D98E1F", "#B8781A", "#8F5C14", "#3B260A", "#C07A1C"],
}
# More day palettes: same slots, other accent (and a full olive set for the military look).
def _variant(**over):
    base = dict(zip(THEME_SLOTS, THEMES["day"]))
    base.update({k: v for k, v in over.items() if k in base})
    return [base[k] for k in THEME_SLOTS]


THEMES["ice"] = _variant(accent="#4FC3F7")
THEMES["ember"] = _variant(accent="#FF8A3D")
THEMES["olive"] = _variant(time="#E6EBD2", label="#B5BE9C", hour_tick="#8A9670", minute_tick="#2E3425", accent="#A4C26B")
# Order in the editor: standard, its variants, then the night palettes.
THEMES = {k: THEMES[k] for k in ("day", "ice", "ember", "olive", "night_red", "night_amber")}
# Backgrounds (all dark, AMOLED friendly; drawn in interactive mode only, ambient is black).
BACKGROUNDS = ("black", "graphite", "glow", "navy", "forest", "sunburst")
BG_GRAPHITE = "#141719"
BG_GLOW = ("#262C31", "#000000")
BG_NAVY = ("#14233D", "#03060C")
BG_FOREST = ("#122A1E", "#020604")
SUNBURST_BASE = "#0C0E10"


def T(slot):
    """Colour reference of a theme slot; the aliases of THEME_ALIASES (hand, seconds, date, dim) map to a real slot."""
    slot = THEME_ALIASES.get(slot, slot)
    return f"[CONFIGURATION.theme.{THEME_SLOTS.index(slot)}]"


def dim_alpha(slot):
    """The alpha a text / image in the alias slot [slot] gets: "dim" used to be a fainter colour, now it is "label" at DIM_ALPHA."""
    return DIM_ALPHA if slot == "dim" else None
SZ_LABEL, SZ_CHIP, SZ_GAUGE, SZ_STATUS = 22, 32, 34, 22
CLASSIC_TIME_SIZE, CLASSIC_TIME_FAMILY = 108, "sans-serif-thin"
SZ_QUIET = 22  # the quiet complication text of the Classic face (11 dp-equivalent, the smallest legible size)
LABEL_ALPHA_AMB = 200
# The Wear OS system tray (ongoing-activity icon, notification dot, battery) overlays the bottom of every face
# from about y=400 (450 frame): no slot content below TRAY_TOP.
TRAY_TOP = 396
CARD, CARD_STROKE = "#0F1113", "#25282B"

V = "[COMPLICATION.RANGED_VALUE_VALUE]"
VMIN = "[COMPLICATION.RANGED_VALUE_MIN]"
VMAX = "[COMPLICATION.RANGED_VALUE_MAX]"
FRACTION = f"(({V}-{VMIN})/({VMAX}-{VMIN}))"
# The FieldTick Status provider reports the alarm level as RANGED_VALUE 0..5. A slot only gets level colours (pill, band, badge)
# when its data has exactly that range, so a user who puts another provider (battery, steps) there gets a neutral rendering.
LEVEL_RANGE = f"{VMIN} == 0 && {VMAX} == 5"

# Types every text-like slot can show, and the system providers used as the fallback when the FieldTick watch app is not installed.
# WFF v2 (Wear OS 5) adds GOAL_PROGRESS, WEIGHTED_ELEMENTS and PHOTO_IMAGE slots; see WFF_VERSION.
WFF_VERSION = 4  # the manifest of every face declares v4 (letterSpacing on Font is v5 and not allowed)
CHIP_TYPES = ["SHORT_TEXT", "LONG_TEXT", "RANGED_VALUE", "GOAL_PROGRESS", "WEIGHTED_ELEMENTS", "MONOCHROMATIC_IMAGE", "SMALL_IMAGE",
              "PHOTO_IMAGE"]
ALL_TYPES = CHIP_TYPES
RING_TYPES = ["RANGED_VALUE", "GOAL_PROGRESS"]  # slots that only carry a fraction (rims, arcs)
IMAGE_TYPES = ("MONOCHROMATIC_IMAGE", "SMALL_IMAGE", "PHOTO_IMAGE")
GOAL = "[COMPLICATION.GOAL_PROGRESS_VALUE]"
GOAL_MAX = "[COMPLICATION.GOAL_PROGRESS_TARGET_VALUE]"
GFRACTION = f"(clamp({GOAL}/{GOAL_MAX}, 0, 1))"

# ---- User configuration "font": which family draws the time, the date and all complication text ------------------------
# WFF cannot parameterise a font family, so every text element is emitted once per option inside a ListConfiguration
# (the generator does that in text_part / time_block). thin and light keep the weight NORMAL (a bold thin face is no longer thin);
# thin only applies to large text (>= FONT_BIG: the time and the analog gauge values) because 22-px thin strokes are not legible; the Classic face keeps its
# small text in the device font when thin is chosen (its default look).
FONTS = {"system": "SYNC_TO_DEVICE", "thin": "sans-serif-thin", "light": "sans-serif-light", "condensed": "sans-serif-condensed",
         "serif": "serif", "mono": "monospace"}
FONT_BIG = 34
FONT_DEFAULT = {"analog": "system", "digital": "system", "classic": "thin", "minimal": "light", "tactical": "mono"}
THEME_DEFAULT = {"tactical": "olive"}  # every other face starts in the standard theme
FACE = {"name": "analog"}


def font_attrs(fid, size, weight):
    """(family, weight) of a text of [size] in the font option [fid]."""
    if fid == "thin":
        if size >= FONT_BIG:
            return FONTS["thin"], "NORMAL"
        return (FONTS["system"], weight) if FACE["name"] == "classic" else (FONTS["light"], "NORMAL")
    if fid == "light":
        return FONTS["light"], "NORMAL"
    return FONTS[fid], weight


IN_COMPLICATION = [False]  # True while the body of a <Complication> is emitted
FONT_GROUPS = [0]
CURRENT_FONT = [None]  # the font option being emitted by font_wrap; text_part then draws only that option


def font_switch(x, emit):
    """Emits [emit(fid)] once per font option inside the ListConfiguration `font`. Every ListOption must hold exactly ONE element
    (a PartText, a DigitalClock or a Condition): the validator rejects more, and a ListConfiguration inside a Compare / Default."""
    if IN_COMPLICATION[0]:  # a Complication holds only parts, Groups and Conditions: the switch goes in a Group
        FONT_GROUPS[0] += 1
        x.open(f'<Group name="font{FONT_GROUPS[0]}" x="0" y="0" width="{W}" height="{W}">')
    x.open('<ListConfiguration id="font">')
    for fid in FONTS:
        x.open(f'<ListOption id="{fid}">')
        emit(fid)
        x.close("ListOption")
    x.close("ListConfiguration")
    if IN_COMPLICATION[0]:
        x.close("Group")


def font_wrap(x, emit):
    """Emits [emit()] (ONE element, typically a Condition whose branches contain text parts) once per font option inside the
    `font` ListConfiguration; text_part calls inside [emit] draw their text in that option, without their own switch."""
    def one(fid):
        CURRENT_FONT[0] = fid
        try:
            emit()
        finally:
            CURRENT_FONT[0] = None
    font_switch(x, one)


def f(x):
    return ("%.2f" % x).rstrip("0").rstrip(".")


def ramp_at(t):
    """Linear interpolation along RAMP at t in 0..1, as an #RRGGBB string."""
    pos = min(max(t, 0), 1) * (len(RAMP) - 1)
    i = min(int(pos), len(RAMP) - 2)
    a, b, k = RAMP[i], RAMP[i + 1], pos - i
    ca = [int(a[j:j + 2], 16) for j in (1, 3, 5)]
    cb = [int(b[j:j + 2], 16) for j in (1, 3, 5)]
    return "#" + "".join("%02X" % round(x + (y - x) * k) for x, y in zip(ca, cb))


def polar(radius, deg):
    r = math.radians(deg)
    return C + radius * math.sin(r), C - radius * math.cos(r)


class X:
    """Tiny indenting XML writer."""

    def __init__(self):
        self.lines = []
        self.d = 0

    def add(self, s):
        self.lines.append("    " * self.d + s)

    def open(self, s):
        self.add(s)
        self.d += 1

    def close(self, tag):
        self.d -= 1
        self.add(f"</{tag}>")

    def text(self):
        return "\n".join(self.lines) + "\n"


def line(x, sx, sy, ex, ey, colour, thickness, cap="ROUND"):
    x.add(f'<Line startX="{f(sx)}" startY="{f(sy)}" endX="{f(ex)}" endY="{f(ey)}">'
          f'<Stroke color="{colour}" thickness="{f(thickness)}" cap="{cap}"/></Line>')


def part_draw(x, name, body, ambient_alpha=None, box=(0, 0, W, W)):
    x.open(f'<PartDraw name="{name}" x="{round(box[0])}" y="{round(box[1])}" width="{round(box[2])}" height="{round(box[3])}">')
    body()
    if ambient_alpha is not None:
        x.add(f'<Variant mode="AMBIENT" target="alpha" value="{ambient_alpha}"/>')
    x.close("PartDraw")


def font(size, colour, weight="NORMAL", family="SYNC_TO_DEVICE"):
    return f'<Font family="{family}" size="{size}" color="{colour}" weight="{weight}"'


def template(fmt, params=()):
    """A Template. The schema wants at least one Parameter, so static text carries a dummy one that %.0s prints as nothing
    (a quoted string literal as the expression would be drawn with its quotes)."""
    if not params:
        return f'<Template>{fmt}%.0s<Parameter expression="0"/></Template>'
    return "<Template>" + fmt + "".join(f'<Parameter expression="{p}"/>' for p in params) + "</Template>"


def text_part(x, name, bx, by, bw, bh, expr_template, size, colour, amb_colour, weight="NORMAL", align="CENTER",
              ambient_alpha=None, alpha=None):
    """A PartText showing a Template with parameters, once per font option. expr_template = (format, [expressions])."""
    fmt, params = expr_template

    def one(fid):
        family, wt = font_attrs(fid, size, weight)
        alpha_attr = f' alpha="{alpha}"' if alpha is not None else ""
        x.open(f'<PartText name="{name}" x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}"{alpha_attr}>')
        x.open(f'<Text align="{align}" ellipsis="TRUE">')
        x.open(font(size, colour, wt, family) + ">")
        # The format string must be flush against the tag: whitespace inside <Template> is rendered.
        x.add(template(fmt, params))
        x.close("Font")
        x.close("Text")
        if ambient_alpha is not None:
            x.add(f'<Variant mode="AMBIENT" target="alpha" value="{ambient_alpha}"/>')
        x.close("PartText")
    if CURRENT_FONT[0] is not None:  # inside font_wrap: the switch is outside the enclosing Condition
        one(CURRENT_FONT[0])
    else:
        font_switch(x, one)


def image_part(x, ctype, w, h, size, tint_slot="label"):
    """A complication image centred in a w x h slot: monochrome images are tinted with the theme, small images keep their
    colours and hide in ambient mode (no colour pictures on an always-on display)."""
    iw = min(size, w - 8, h - 8)
    res = f"[COMPLICATION.{ctype}]"
    alpha = dim_alpha(tint_slot)
    alpha_attr = f' alpha="{alpha}"' if alpha is not None else ""
    tint_attr = f' tintColor="{T(tint_slot)}"' if ctype == "MONOCHROMATIC_IMAGE" else ""  # tintColor belongs to the part, not the Image
    x.open(f'<PartImage name="icon" x="{round((w - iw) / 2)}" y="{round((h - iw) / 2)}" width="{round(iw)}" height="{round(iw)}"{alpha_attr}{tint_attr}>')
    if ctype == "MONOCHROMATIC_IMAGE":
        x.add(f'<Image resource="{res}"/>')
        x.add('<Variant mode="AMBIENT" target="alpha" value="200"/>')
    else:
        x.add(f'<Image resource="{res}"/>')
        x.add('<Variant mode="AMBIENT" target="alpha" value="0"/>')
    x.close("PartImage")


def image_or(x, w, h, size, other, tint_slot="label"):
    """body_for(type) of a slot: images for the image types, [other(type)] for the rest."""
    def body_for(t):
        if t in IMAGE_TYPES:
            return lambda: image_part(x, t, w, h, size, tint_slot)
        return other(t)
    return body_for


def level_condition(x, emit, expr=V):
    """Emit(colour) is called once per level colour inside Compare branches (level code from the data, only for data with the
    Status range 0..5) and emit(None) for anything else: a neutral rendering."""
    def condition():
        x.open("<Condition>")
        x.open("<Expressions>")
        for code in (0, 1, 2, 3, 4, 5):
            x.add(f'<Expression name="l{code}"><![CDATA[{LEVEL_RANGE} && {expr} > {code - 0.5} && {expr} < {code + 0.5}]]></Expression>')
        x.close("Expressions")
        for code in (0, 1, 2, 3, 4, 5):
            x.open(f'<Compare expression="l{code}">')
            emit(LEVEL_COLOURS[code])
            x.close("Compare")
        x.open("<Default>")
        emit(None)
        x.close("Default")
        x.close("Condition")
    font_wrap(x, condition)  # the branches draw text: the font switch goes around the whole Condition


def complication(x, ctype, body):
    x.open(f'<Complication type="{ctype}">')
    IN_COMPLICATION[0] = True
    try:
        body()
    finally:
        IN_COMPLICATION[0] = False
    x.close("Complication")


def slot(x, sid, name, display, bounds, types, primary, primary_type, body_for, shape=None, fallback=("EMPTY", None)):
    """A ComplicationSlot, always user-changeable. bounds=(x,y,w,h); shape is the Bounding* element text (default: box).
    [body_for](type) returns the drawing function of one supported type. [fallback] is the (system provider, type) used
    when the FieldTick watch app is not installed."""
    bx, by, bw, bh = bounds
    assert primary_type in types and (fallback[1] or primary_type) in types, (name, types)
    x.open(f'<ComplicationSlot slotId="{sid}" name="{name}" displayName="@string/{display}" '
           f'supportedTypes="{" ".join(types)}" x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}" isCustomizable="TRUE">')
    primary_attrs = f' primaryProvider="{primary}" primaryProviderType="{primary_type}"' if primary else ""
    x.add(f'<DefaultProviderPolicy defaultSystemProvider="{fallback[0]}" defaultSystemProviderType="{fallback[1] or primary_type}"'
          f'{primary_attrs}/>')
    x.add(shape or f'<BoundingBox x="0" y="0" width="{f(bw)}" height="{f(bh)}"/>')
    for t in types:
        complication(x, t, body_for(t))
    x.close("ComplicationSlot")


# ---------------------------------------------------------------------------------------------------------
# Chips: the rounded card with a small label and the bright value, used by both faces.
# ---------------------------------------------------------------------------------------------------------

def card(x, w, h, radius=26, alpha_amb=0):
    part_draw(x, "card", lambda: (
        x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{radius}" cornerRadiusY="{radius}">'
              f'<Fill color="{CARD}"/></RoundRectangle>'),
        x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{radius}" cornerRadiusY="{radius}">'
              f'<Stroke color="{CARD_STROKE}" thickness="1.5"/></RoundRectangle>'),
    ), ambient_alpha=alpha_amb, box=(0, 0, w, h))


def label_value(x, w, h, value_size, label_size, value_y, label_y, value_h, label_h, status_level=False,
                label_title=True, vx=0.0):
    """Title (small, grey) and text (large, bright) from the complication data."""
    text_part(x, "title", 8, label_y, w - 16, label_h, ("%s", ["[COMPLICATION.TITLE]"]), label_size, T("label"), LABEL_AMB,
              ambient_alpha=LABEL_ALPHA_AMB)
    if status_level:
        def emit(colour):
            colour = colour or T("time")
            text_part(x, "value", 6, value_y, w - 12, value_h, ("%s", ["[COMPLICATION.TEXT]"]), value_size, colour,
                      colour, weight="BOLD")
        level_condition(x, emit)
    else:
        text_part(x, "value", 6, value_y, w - 12, value_h, ("%s", ["[COMPLICATION.TEXT]"]), value_size, T("time"),
                  VALUE_AMB, weight="BOLD")


def gauge(x, w, h, kind, frac=FRACTION):
    """270-degree gauge ring inside a card: grey track + lit part. kind 'rate' (ramp) or 'dose' (blue)."""
    cx, cy = w / 2, h / 2
    r = min(w, h) / 2 - 10
    start, sweep = 225, 270
    thick = 11
    # Track.
    part_draw(x, "gauge_track", lambda: x.add(
        f'<Arc centerX="{f(cx)}" centerY="{f(cy)}" width="{f(2 * r)}" height="{f(2 * r)}" startAngle="{start}" endAngle="{start + sweep}">'
        f'<Stroke color="#26292C" thickness="{thick}" cap="ROUND"/></Arc>'), ambient_alpha=0, box=(0, 0, w, h))
    if kind == "dose":
        part_draw(x, "gauge_dose", lambda: x.add(
            f'<Arc centerX="{f(cx)}" centerY="{f(cy)}" width="{f(2 * r)}" height="{f(2 * r)}" startAngle="{start}" endAngle="{start + 1}">'
            f'<Stroke color="{T("accent")}" thickness="{thick}" cap="ROUND"/>'
            f'<Transform target="endAngle" value="{start} + 1 + {f(sweep - 1)} * {frac}"/></Arc>'),
            ambient_alpha=0, box=(0, 0, w, h))
        return
    # Rate: the ramp is positional (green -> red along the log scale): N segments, each lit up to the value.
    n = 9
    seg = sweep / n
    for i in range(n):
        s0 = start + i * seg
        colour = ramp_at((i + 0.5) / n)
        # Segment i covers fractions [i/n, (i+1)/n]; its end angle follows the value inside that range.
        part_draw(x, f"gauge_rate_{i}", lambda s0=s0, colour=colour, i=i: x.add(
            f'<Arc centerX="{f(cx)}" centerY="{f(cy)}" width="{f(2 * r)}" height="{f(2 * r)}" startAngle="{f(s0)}" endAngle="{f(s0 + 0.01)}">'
            f'<Stroke color="{colour}" thickness="{thick}" cap="BUTT"/>'
            f'<Transform target="endAngle" value="{f(s0)} + {f(seg)} * clamp({frac} * {n} - {i}, 0.01, 1)"/></Arc>'),
            ambient_alpha=0, box=(0, 0, w, h))


def status_pill(x, w, h, status_level_value_size=SZ_STATUS):
    """The status as a pill: level-coloured outline and tint, the status text bold inside (value only). Data that is not a
    0..5 alarm level (another provider in the slot) is plain text without a pill."""
    def emit(colour):
        if colour:
            part_draw(x, "pill", lambda: (
                x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{h / 2}" cornerRadiusY="{h / 2}">'
                      f'<Fill color="#33{colour[1:]}"/></RoundRectangle>'),
                x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{h / 2}" cornerRadiusY="{h / 2}">'
                      f'<Stroke color="{colour}" thickness="2.5"/></RoundRectangle>'),
            ), ambient_alpha=0, box=(0, 0, w, h))
        text_part(x, "value", 8, (h - 36) / 2, w - 16, 36, ("%s", ["[COMPLICATION.TEXT]"]), status_level_value_size,
                  colour or T("time"), colour or VALUE_AMB, weight="BOLD")
    level_condition(x, emit)


def chip_types(x, w, h, ctype, with_gauge, kind, status_level=False, frac=FRACTION):
    """Body of one Complication type for a card-style slot."""
    def body():
        if ctype in ("RANGED_VALUE", "GOAL_PROGRESS") and with_gauge:
            gauge(x, w, h, kind, frac)
            label_value(x, w, h, SZ_GAUGE, SZ_LABEL, h / 2 - 8, h / 2 - 36, 44, 28)
        elif ctype == "RANGED_VALUE" and status_level:
            status_pill(x, w, h)
        elif ctype in ("RANGED_VALUE", "GOAL_PROGRESS"):
            label_value(x, w, h, SZ_STATUS if status_level else 34, SZ_LABEL, h / 2 - 4, h / 2 - 34, 40, 26, status_level=status_level)
        else:  # SHORT_TEXT
            label_value(x, w, h, 26 if h < 80 else (34 if h < 110 else 38), SZ_LABEL, h / 2 - 4, h / 2 - 34, 40, 26,
                        status_level=False)
    return body


# ---------------------------------------------------------------------------------------------------------
# Bezel alarm band: a thin ring slot on the outer rim, drawn only while level 1..5 (not 0, not "no data").
# ---------------------------------------------------------------------------------------------------------

def _level_bands(x, emit):
    """Compare branches for alarm levels 1..4 (notice .. connection lost) of data with the Status range; level 0 (normal),
    level 5 (no data) and any other data draw nothing."""
    x.open("<Condition>")
    x.open("<Expressions>")
    for code in (1, 2, 3, 4):
        x.add(f'<Expression name="l{code}"><![CDATA[{LEVEL_RANGE} && {V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
    x.close("Expressions")
    for code in (1, 2, 3, 4):
        x.open(f'<Compare expression="l{code}">')
        emit(LEVEL_COLOURS[code])
        x.close("Compare")
    x.close("Condition")


def level_band(x, sid, width=7):
    """The alarm band: a thin ring slot on the outer rim, drawn in the level colour while the slot's data is an alarm level
    1..5 (by default the FieldTick Status provider). The user can replace or clear the slot: nothing is forced."""
    def body():
        def emit_band(colour):
            part_draw(x, "alarm_band", lambda: x.add(
                f'<Ellipse x="{f(width / 2)}" y="{f(width / 2)}" width="{f(W - width)}" height="{f(W - width)}">'
                f'<Stroke color="{colour}" thickness="{f(width)}"/></Ellipse>'), ambient_alpha=110)
        _level_bands(x, emit_band)
    shape = (f'<BoundingArc centerX="{C}" centerY="{C}" width="{W}" height="{W}" thickness="{width + 3}" '
             f'startAngle="0" endAngle="359"/>')
    slot(x, sid, "level", "slot_level", (0, 0, W, W), ["RANGED_VALUE"], P_STATUS, "RANGED_VALUE",
         lambda t: body, shape=shape)


def level_badge(x, sid, box):
    """A small slot at 3 o'clock. With the default (Status) data it is the warning triangle while any alarm level 1..4 is up;
    any other provider shows its own icon or short text; an empty slot shows nothing."""
    bx, by, bw, bh = box

    def triangle():
        def emit(colour):
            def shapes():
                t, l, r, b = 4, 3, bw - 3, bh - 4
                m = bw / 2
                x.add(f'<Line startX="{f(m)}" startY="{t}" endX="{f(r)}" endY="{b}"><Stroke color="{colour}" thickness="4" cap="ROUND"/></Line>')
                x.add(f'<Line startX="{f(r)}" startY="{b}" endX="{l}" endY="{b}"><Stroke color="{colour}" thickness="4" cap="ROUND"/></Line>')
                x.add(f'<Line startX="{l}" startY="{b}" endX="{f(m)}" endY="{t}"><Stroke color="{colour}" thickness="4" cap="ROUND"/></Line>')
                x.add(f'<Line startX="{f(m)}" startY="{f(bh * 0.40)}" endX="{f(m)}" endY="{f(bh * 0.64)}"><Stroke color="{colour}" thickness="3.6" cap="ROUND"/></Line>')
                x.add(f'<Ellipse x="{f(m - 2.2)}" y="{f(bh * 0.74)}" width="4.4" height="4.4"><Fill color="{colour}"/></Ellipse>')
            part_draw(x, "badge", shapes, ambient_alpha=150, box=(0, 0, bw, bh))
        # Data that is not an alarm level (another provider's ranged value) shows its text, a level outside 1..4 nothing.
        def condition():
            x.open("<Condition>")
            x.open("<Expressions>")
            x.add(f'<Expression name="lv"><![CDATA[{LEVEL_RANGE}]]></Expression>')
            x.close("Expressions")
            x.open('<Compare expression="lv">')
            _level_bands(x, emit)
            x.close("Compare")
            x.open("<Default>")
            text_part(x, "value", 0, (bh - 28) / 2, bw, 28, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, T("label"), LABEL_AMB)
            x.close("Default")
            x.close("Condition")
        font_wrap(x, condition)

    def short_text():
        text_part(x, "value", 0, (bh - 28) / 2, bw, 28, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, T("label"), LABEL_AMB)

    def body_for(t):
        if t == "RANGED_VALUE":
            return triangle
        if t == "PHOTO_IMAGE":
            return photo(x, bw, bh)
        if t in IMAGE_TYPES:
            return lambda: image_part(x, t, bw, bh, 34)
        return short_text
    slot(x, sid, "badge", "slot_badge", box, CHIP_TYPES, P_STATUS, "RANGED_VALUE", body_for,
         shape=f'<BoundingBox x="0" y="0" width="{bw}" height="{bh}"/>')


# ---------------------------------------------------------------------------------------------------------
# Shared configuration and background
# ---------------------------------------------------------------------------------------------------------

# Boolean switches every face may offer (BooleanConfiguration): id -> default. Labels: config_<id> in strings_slots.xml.
SWITCHES = {"seconds": True, "date": True, "ticks": True}
SWITCH_OFF = {"minimal": ("seconds",)}  # switches a face starts with off: face -> ids (the default is on)

# Presets (Flavors): a one-tap combination of configuration options, shown in the editor's preset list. FLAVORS_DEFAULT is the
# marker for "the default presets of this face" (see default_flavors): the face's own theme first (the Flavors default must
# match the ColorConfiguration default, or the preset would override it), the standard theme if that differs, then the two
# night presets: black background and the seconds off (when the face has the `seconds` switch) on top of the night theme, so one
# tap gives a complete night mode. Colours alone cannot hide a seconds line or the background.
FLAVORS_DEFAULT = "default"
MAX_FLAVORS = 20  # validator limits: Flavors 20, configurations 20, options per configuration 100, complication slots 8


def night_options(theme, switches=()):
    """The configuration options of a night preset: black background and the seconds off (where there are seconds), on top of the
    night theme. A face with its own presets uses this for "night_red" / "night_amber" so that one tap gives a full night mode."""
    if not theme.startswith("night"):
        return {}
    return {"background": "black", **({"seconds": "FALSE"} if "seconds" in switches else {})}


def default_flavors(face, switches=()):
    """[(flavor id == theme id, {configuration id: option id})]: see FLAVORS_DEFAULT."""
    default = THEME_DEFAULT.get(face, "day")
    night = {"background": "black"}
    if "seconds" in switches:
        night["seconds"] = "FALSE"
    out = [(default, {"theme": default})]
    if default != "day":
        out.append(("day", {"theme": "day"}))
    return out + [(tid, {"theme": tid, **night}) for tid in ("night_red", "night_amber")]


def user_configurations(x, extra=None, switches=(), photo=False, flavors=None):
    """<UserConfigurations>: theme (day variants + two night palettes), background, font, the boolean [switches] (ids of
    SWITCHES), an optional photo background, plus the face's own [extra(x)]."""
    x.open("<UserConfigurations>")
    default_theme = THEME_DEFAULT.get(FACE["name"], "day")
    assert default_theme in THEMES, f"default theme {default_theme!r} of {FACE['name']} is not a theme option"
    x.open(f'<ColorConfiguration id="theme" displayName="@string/config_theme" defaultValue="{default_theme}">')
    for tid, colours in THEMES.items():
        if len(colours) > MAX_THEME_COLOURS:  # tolerate a palette in the old 10-slot order: the first five are the real slots
            print(f"warning: {FACE['name']} theme {tid} has {len(colours)} colours, WFF allows {MAX_THEME_COLOURS}: truncated",
                  file=sys.stderr)
            colours = colours[:MAX_THEME_COLOURS]
        x.add(f'<ColorOption id="{tid}" displayName="@string/theme_{tid}" colors="{" ".join(colours)}"/>')
    x.close("ColorConfiguration")
    x.open('<ListConfiguration id="background" displayName="@string/config_background" defaultValue="black">')
    for bid in BACKGROUNDS:
        x.add(f'<ListOption id="{bid}" displayName="@string/bg_{bid}"/>')
    x.close("ListConfiguration")
    x.open(f'<ListConfiguration id="font" displayName="@string/config_font" defaultValue="{FONT_DEFAULT[FACE["name"]]}">')
    for fid in FONTS:
        x.add(f'<ListOption id="{fid}" displayName="@string/font_{fid}"/>')
    x.close("ListConfiguration")
    for sid in switches:
        x.add(f'<BooleanConfiguration id="{sid}" displayName="@string/config_{sid}" defaultValue="{"TRUE" if SWITCHES[sid] and sid not in SWITCH_OFF.get(FACE["name"], ()) else "FALSE"}"/>')
    if extra:
        extra(x)
    # Flavors (presets) are a child of UserConfigurations and count towards its limit of 20 entries.
    if flavors == FLAVORS_DEFAULT:
        flavors = default_flavors(FACE["name"], switches)
    elif flavors:  # a face's own presets may only name switches the face declares
        flavors = [(fid, {c: o for c, o in cfg.items() if c not in SWITCHES or c in switches}) for fid, cfg in flavors]
    if flavors:
        assert len(flavors) <= MAX_FLAVORS, "too many presets"
        x.open(f'<Flavors defaultValue="{flavors[0][0]}">')
        for fid, cfg in flavors:
            x.open(f'<Flavor id="{fid}" displayName="@string/theme_{fid}">')
            for cid, oid in cfg.items():
                x.add(f'<Configuration id="{cid}" optionId="{oid}"/>')
            x.close("Flavor")
        x.close("Flavors")
    x.close("UserConfigurations")


def switch(x, sid, emit):
    """Draws [emit()] only while the boolean configuration [sid] is on. A BooleanOption must hold exactly one element: the content
    goes in a Group, the off option is an empty Group."""
    x.open(f'<BooleanConfiguration id="{sid}">')
    x.open('<BooleanOption id="TRUE">')
    x.open(f'<Group name="{sid}_on" x="0" y="0" width="{W}" height="{W}">')
    emit()
    x.close("Group")
    x.close("BooleanOption")
    x.open('<BooleanOption id="FALSE">')
    x.add(f'<Group name="{sid}_off" x="0" y="0" width="1" height="1"/>')
    x.close("BooleanOption")
    x.close("BooleanConfiguration")


def begin(face, clock_type, extra=None, switches=(), flavors=FLAVORS_DEFAULT, preview_time="10:09:30"):
    """Opens the document of a face: WatchFace, metadata, UserConfigurations, Flavors (presets) and the Scene with the user's
    background. Returns the writer; finish with end(x)."""
    FACE["name"] = face
    FONT_GROUPS[0] = 0
    x = X()
    x.add('<?xml version="1.0" encoding="utf-8"?>')
    x.add("<!-- GENERATED by wear-watchface/tools/gen_watchface.py - do not edit by hand. -->")
    x.open(f'<WatchFace width="{W}" height="{W}" clipShape="CIRCLE">')
    x.add(f'<Metadata key="CLOCK_TYPE" value="{clock_type}"/>')
    x.add(f'<Metadata key="PREVIEW_TIME" value="{preview_time}"/>')
    user_configurations(x, extra, switches, flavors=flavors)
    x.open('<Scene backgroundColor="#ff000000">')
    background_layer(x)
    return x


def end(x):
    x.close("Scene")
    x.close("WatchFace")
    return x.text()


def _disc(x, fill):
    x.add(f'<Ellipse x="0" y="0" width="{W}" height="{W}"><Fill color="{fill}"/></Ellipse>')


def _radial(x, inner, outer, radius=C):
    x.add(f'<Ellipse x="0" y="0" width="{W}" height="{W}"><Fill color="{outer}">'
          f'<RadialGradient centerX="{C}" centerY="{C}" radius="{f(radius)}" colors="{inner} {outer}" positions="0 1"/>'
          f'</Fill></Ellipse>')


def background_layer(x):
    """The selectable background (interactive only: in ambient mode the face is black)."""
    x.open('<ListConfiguration id="background">')
    for bid in BACKGROUNDS:
        x.open(f'<ListOption id="{bid}">')

        def body(bid=bid):
            if bid == "black":
                _disc(x, "#000000")
            elif bid == "graphite":
                _disc(x, BG_GRAPHITE)
            elif bid == "glow":
                _radial(x, *BG_GLOW)
            elif bid == "navy":
                _radial(x, *BG_NAVY)
            elif bid == "forest":
                _radial(x, *BG_FOREST)
            else:  # sunburst: a dark disc with fine radial hairlines, like a brushed dial
                _disc(x, SUNBURST_BASE)
                for i in range(120):
                    sx, sy = polar(28, i * 3)
                    ex, ey = polar(225, i * 3)
                    line(x, sx, sy, ex, ey, "#0EFFFFFF" if i % 2 else "#07FFFFFF", 1.0, "BUTT")
        part_draw(x, "background", body, ambient_alpha=0)
        x.close("ListOption")
    x.close("ListConfiguration")




# ---------------------------------------------------------------------------------------------------------
# Complication bodies for every type, in three styles, and the slot factory
# ---------------------------------------------------------------------------------------------------------
# style "chip":    analog subdial: gauge arc with the value inside (RANGED_VALUE / GOAL_PROGRESS), title above value
# style "stacked": small grey title over the bright value, no gauge (digital chips)
# style "quiet":   one dim engraved line, value with its unit; ranged data add a hairline gauge (classic, minimal)
# An empty slot draws nothing in every style (WFF shows no EMPTY complication) and keeps its tap target (the slot bounds).

def stacked_short(x, w, h):
    def body():
        text_part(x, "title", 6, 0, w - 12, 24, ("%s", ["[COMPLICATION.TITLE]"]), SZ_LABEL, T("label"), LABEL_AMB,
                  ambient_alpha=LABEL_ALPHA_AMB)
        text_part(x, "value", 6, 22, w - 12, h - 22, ("%s", ["[COMPLICATION.TEXT]"]), SZ_CHIP, T("time"), VALUE_AMB, weight="BOLD")
    return body


def stacked_status(x, w, h):
    def body():
        text_part(x, "title", 6, 0, w - 12, 24, ("%s", ["[COMPLICATION.TITLE]"]), SZ_LABEL, T("label"), LABEL_AMB,
                  ambient_alpha=LABEL_ALPHA_AMB)

        def emit(colour):
            text_part(x, "value", 6, 22, w - 12, h - 22, ("%s", ["[COMPLICATION.TEXT]"]), SZ_CHIP, colour or T("time"),
                      colour or VALUE_AMB, weight="BOLD")
        level_condition(x, emit)
    return body


def quiet_text(x, w, h, with_unit, ranged, frac=FRACTION):
    def body():
        fmt, params = ("%s %s", ["[COMPLICATION.TEXT]", "[COMPLICATION.TITLE]"]) if with_unit else ("%s", ["[COMPLICATION.TEXT]"])
        text_part(x, "value", 0, (h - 30) / 2, w, 30, (fmt, params), SZ_QUIET, T("dim"), VALUE_AMB,
                  alpha=DIM_ALPHA)
        if ranged:
            gw = min(w - 40, 70)
            gx = (w - gw) / 2
            gy = (h - 30) / 2 + 31
            part_draw(x, "gauge_track", lambda: line(x, gx, gy, gx + gw, gy, T("minute_tick"), 1.6), ambient_alpha=0, box=(0, 0, w, h))
            part_draw(x, "gauge_lit", lambda: x.add(
                f'<Line startX="{f(gx)}" startY="{f(gy)}" endX="{f(gx + 1)}" endY="{f(gy)}">'
                f'<Stroke color="{T("hour_tick")}" thickness="1.6" cap="ROUND"/>'
                f'<Transform target="endX" value="{f(gx)} + {f(gw)} * clamp({frac}, 0.01, 1)"/></Line>'),
                ambient_alpha=0, box=(0, 0, w, h))
    return body


def quiet_status(x, w, h):
    """Dim word while normal (levels 0 and 5), the level colour only for a real alarm (1..4)."""
    def condition():
        x.open("<Condition>")
        x.open("<Expressions>")
        for code in (1, 2, 3, 4):
            x.add(f'<Expression name="l{code}"><![CDATA[{LEVEL_RANGE} && {V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
        x.close("Expressions")
        for code in (1, 2, 3, 4):
            x.open(f'<Compare expression="l{code}">')
            text_part(x, "value", 0, (h - 30) / 2, w, 30, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, LEVEL_COLOURS[code], LEVEL_COLOURS[code])
            x.close("Compare")
        x.open("<Default>")
        text_part(x, "value", 0, (h - 30) / 2, w, 30, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, T("dim"), VALUE_AMB,
                  alpha=DIM_ALPHA)
        x.close("Default")
        x.close("Condition")

    def body():
        font_wrap(x, condition)
    return body


def long_text(x, w, h, style):
    """LONG_TEXT: the title over the text (chip, stacked) or one dim line "title text" (quiet)."""
    def body():
        if style == "quiet":
            text_part(x, "value", 0, (h - 30) / 2, w, 30, ("%s %s", ["[COMPLICATION.TITLE]", "[COMPLICATION.TEXT]"]), SZ_QUIET, T("dim"), VALUE_AMB,
                      alpha=DIM_ALPHA)
        else:
            text_part(x, "title", 6, h / 2 - 30, w - 12, 26, ("%s", ["[COMPLICATION.TITLE]"]), SZ_LABEL, T("label"), LABEL_AMB,
                      ambient_alpha=LABEL_ALPHA_AMB)
            text_part(x, "value", 6, h / 2 - 2, w - 12, 30, ("%s", ["[COMPLICATION.TEXT]"]), 26, T("time"), VALUE_AMB, weight="BOLD")
    return body


def photo(x, w, h):
    """PHOTO_IMAGE: the picture fills the slot; hidden in ambient mode."""
    def body():
        x.open(f'<PartImage name="photo" x="0" y="0" width="{round(w)}" height="{round(h)}">')
        x.add('<Image resource="[COMPLICATION.PHOTO_IMAGE]"/>')
        x.add('<Variant mode="AMBIENT" target="alpha" value="0"/>')
        x.close("PartImage")
    return body


def bodies(x, w, h, style="chip", kind="rate", status=False, icon=None):
    """body_for(type) of a slot for EVERY complication type in [style]. [kind] 'rate' (ramp gauge) or 'dose' (accent gauge) picks the
    chip gauge; [status] makes a RANGED_VALUE the alarm-level display (pill / coloured word, neutral for other data)."""
    icon = icon or (64 if h > 100 else 36)

    def body_for(t):
        if t in IMAGE_TYPES:
            return photo(x, w, h) if t == "PHOTO_IMAGE" else (lambda: image_part(x, t, w, h, icon, "dim" if style == "quiet" else "label"))
        if t == "LONG_TEXT":
            return long_text(x, w, h, style)
        if style == "quiet":
            if status and t == "RANGED_VALUE":
                return quiet_status(x, w, h)
            return quiet_text(x, w, h, not status, t in ("RANGED_VALUE", "GOAL_PROGRESS") and not status,
                              GFRACTION if t == "GOAL_PROGRESS" else FRACTION)
        if style == "stacked":
            return stacked_status(x, w, h) if status and t == "RANGED_VALUE" else stacked_short(x, w, h)
        frac = GFRACTION if t == "GOAL_PROGRESS" else FRACTION
        return chip_types(x, w, h, "SHORT_TEXT" if t == "WEIGHTED_ELEMENTS" else t, not status, kind, status_level=status, frac=frac)
    return body_for


# kind -> (FieldTick provider or None, its default type, system fallback (provider, type)). Any kind works in any slot.
KINDS = {
    "rate": (P_RATE, "SHORT_TEXT", ("WATCH_BATTERY", "SHORT_TEXT")),
    "dose": (P_DOSE, "SHORT_TEXT", ("STEP_COUNT", "SHORT_TEXT")),
    "status": (P_STATUS, "RANGED_VALUE", ("UNREAD_NOTIFICATION_COUNT", "SHORT_TEXT")),
    "battery": (None, "RANGED_VALUE", ("WATCH_BATTERY", "RANGED_VALUE")),
    "steps": (None, "SHORT_TEXT", ("STEP_COUNT", "SHORT_TEXT")),
    "date": (None, "SHORT_TEXT", ("DAY_AND_DATE", "SHORT_TEXT")),
    "events": (None, "SHORT_TEXT", ("NEXT_EVENT", "SHORT_TEXT")),
    "sun": (None, "SHORT_TEXT", ("SUNRISE_SUNSET", "SHORT_TEXT")),
    "empty": (None, "SHORT_TEXT", ("EMPTY", "SHORT_TEXT")),
}


def rounded(w, h, r):
    return f'<BoundingRoundBox x="0" y="0" width="{f(w)}" height="{f(h)}" cornerRadius="{f(r)}"/>'


def oval(w, h):
    return f'<BoundingOval x="0" y="0" width="{f(w)}" height="{f(h)}"/>'


def comp_slot(x, sid, name, display, bounds, kind, style="chip", types=ALL_TYPES, shape=None, primary_type=None, gauge_kind=None,
              status=None, icon=None):
    """One changeable complication slot accepting every type in [types] (default: all eight) drawn in [style]. [kind] (see KINDS)
    picks the default provider: FieldTick's own for rate/dose/status, a system one for battery, steps, date, events, sun, or
    nothing (empty). [shape] defaults to a rounded box."""
    prov, ptype, fb = KINDS[kind]
    bx, by, bw, bh = bounds
    status = (kind == "status") if status is None else status
    slot(x, sid, name, display, bounds, list(types), prov, primary_type or ptype,
         bodies(x, bw, bh, style, gauge_kind or ("dose" if kind in ("dose", "battery", "steps") else "rate"), status, icon),
         shape=shape or rounded(bw, bh, min(bw, bh) / 2 - 2), fallback=fb)


# ---------------------------------------------------------------------------------------------------------
# Tick rings, numerals, time and date text, hands
# ---------------------------------------------------------------------------------------------------------

def tick_ring(x, name, r_out, r_in, colour, thickness, count=60, every=1, skip=(), cap="BUTT", ambient_alpha=None, r_in_major=None,
              major_every=None, major_colour=None, major_thickness=None):
    """Ticks around the dial. [count] ticks, drawing every [every]th, minus the indices in [skip]; every [major_every]th tick is
    longer ([r_in_major]) / thicker / coloured differently. One PartDraw."""
    def body():
        for i in range(count):
            if i % every or i in skip:
                continue
            major = major_every and i % major_every == 0
            line(x, *polar(r_out, i * 360 / count), *polar(r_in_major if major and r_in_major else r_in, i * 360 / count),
                 (major_colour if major and major_colour else colour), (major_thickness if major and major_thickness else thickness), cap)
    part_draw(x, name, body, ambient_alpha=ambient_alpha)


def numeral_ring(x, radius, size, colour, labels=None, weight="NORMAL", ambient_alpha=None, box=None):
    """Static numerals on a circle: [labels] is a list of (angle in degrees clockwise from 12, text); default the 12 hours. Each is
    a PartText (font follows the user's font option). [box] (w, h) of a numeral cell."""
    labels = labels or [(i * 30, str(i or 12)) for i in range(12)]
    bw, bh = box or (size * 2.2, size * 1.4)
    for ang, txt in labels:
        px, py = polar(radius, ang)
        text_part(x, f"num_{txt}", px - bw / 2, py - bh / 2, bw, bh, (txt, []), size, colour, colour, weight=weight, ambient_alpha=ambient_alpha)


def time_text(x, bx, by, bw, bh, size, colour_slot="time", weight="NORMAL", fmt="hh:mm", ambient_alpha=200):
    """The digital time in the user's font (one DigitalClock per font option)."""
    def clock(fid):
        family, wt = font_attrs(fid, size, weight)
        x.open(f'<DigitalClock x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}">')
        x.open(f'<TimeText format="{fmt}" hourFormat="SYNC_TO_DEVICE" align="CENTER" x="0" y="0" width="{round(bw)}" height="{round(bh)}">')
        x.add(f'<Variant mode="AMBIENT" target="alpha" value="{ambient_alpha}"/>')
        x.open(font(size, T(colour_slot), wt, family) + ">")
        x.close("Font")
        x.close("TimeText")
        x.close("DigitalClock")
    font_switch(x, clock)


def date_text(x, bx, by, bw, bh, size=SZ_QUIET, colour_slot="date", fmt=("%s %d %s", ["[DAY_OF_WEEK_S]", "[DAY]", "[MONTH_S]"]),
              ambient_alpha=200, weight="NORMAL"):
    """Day of week, day and month, e.g. "Fri 1 Jan" (any template works: month name, day number, ...)."""
    text_part(x, "date", bx, by, bw, bh, fmt, size, T(colour_slot), None, weight=weight, ambient_alpha=ambient_alpha,
              alpha=dim_alpha(colour_slot))


HAND_STYLES = [("classic", 14, 10), ("bold", 28, 20), ("slim", 10, 10)]


def hands_configuration(x):
    """UserConfigurations entry of the analog hands: pass as `extra` to begin()."""
    x.open('<ListConfiguration id="hands" displayName="@string/config_hands" defaultValue="classic">')
    for hid, _, _ in HAND_STYLES:
        x.add(f'<ListOption id="{hid}" displayName="@string/hand_{hid}"/>')
    x.close("ListConfiguration")


def analog_hands(x, hour_len=198, minute_len=306, second_resource=None, cap=True):
    """AnalogClock with the three hand styles (PNG resources hour_<style>, minute_<style> in the flavour's drawable dir, tinted by
    the theme) inside the `hands` ListConfiguration, a centre cap and an optional seconds hand ([second_resource] PNG, hidden in
    ambient). Needs hands_configuration() in the configurations."""
    def clock(style, hw, mw):
        x.open(f'<AnalogClock x="0" y="0" width="{W}" height="{W}">')
        x.open(f'<HourHand resource="hour_{style}" x="{int(C - hw / 2)}" y="{int(C - hour_len / 2)}" width="{hw}" height="{hour_len}" pivotX="0.5" pivotY="0.5" tintColor="{T("hand")}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("HourHand")
        x.open(f'<MinuteHand resource="minute_{style}" x="{int(C - mw / 2)}" y="{int(C - minute_len / 2)}" width="{mw}" height="{minute_len}" pivotX="0.5" pivotY="0.5" tintColor="{T("hand")}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("MinuteHand")
        if second_resource:
            x.open(f'<SecondHand resource="{second_resource}" x="{int(C - 3)}" y="{int(C - 200)}" width="6" height="400" pivotX="0.5" pivotY="0.5" tintColor="{T("seconds")}">')
            x.add('<Variant mode="AMBIENT" target="alpha" value="0"/>')
            x.close("SecondHand")
        x.close("AnalogClock")
    x.open('<ListConfiguration id="hands">')
    for style, hw, mw in HAND_STYLES:
        x.open(f'<ListOption id="{style}">')
        clock(style, hw, mw)
        x.close("ListOption")
    x.close("ListConfiguration")
    if cap:
        part_draw(x, "cap", lambda: (
            x.add(f'<Ellipse x="{int(C - 9)}" y="{int(C - 9)}" width="18" height="18"><Fill color="{T("hand")}"/></Ellipse>'),
            x.add(f'<Ellipse x="{int(C - 4)}" y="{int(C - 4)}" width="8" height="8"><Fill color="#000000"/></Ellipse>')))


def seconds_dash(x, radius, length_deg=4, thickness=2.2, colour_slot="seconds"):
    """A short arc that travels around [radius] with the seconds (hidden in ambient; the night presets switch the seconds off)."""
    part_draw(x, "seconds", lambda: x.add(
        f'<Arc centerX="{C}" centerY="{C}" width="{f(2 * radius)}" height="{f(2 * radius)}" startAngle="0" endAngle="{length_deg}">'
        f'<Stroke color="{T(colour_slot)}" thickness="{thickness}" cap="ROUND"/>'
        f'<Transform target="startAngle" value="[SECOND] * 6 - 1"/>'
        f'<Transform target="endAngle" value="[SECOND] * 6 + {length_deg - 1}"/></Arc>'), ambient_alpha=0)


# Ambient / burn-in conventions (all faces): interactive-only decoration gets ambient_alpha=0; time and hands dim to 200 / HAND_AMB;
# text tints use *_AMB colours; level colours stay in ambient at alpha 110..150; nothing animates and no filled area is bigger than
# a thin ring (AMOLED burn-in). The background layer vanishes in ambient (black).


# ---------------------------------------------------------------------------------------------------------
# Built-in WFF data sources (no complication slot, no permission): battery percentage. The moon phase ([MOON_PHASE_TYPE_NAME]) rendered nothing on the emulator, so it is not offered.
# Heart rate, step count and weather sources need runtime permissions a resource-only face cannot request, so faces show them
# through changeable complication slots (kinds "steps", "battery"; system heart-rate and weather providers) instead.
# ---------------------------------------------------------------------------------------------------------

def battery_text(x, bx, by, bw, bh, size=SZ_QUIET, colour_slot="dim"):
    """"82%" from the [BATTERY_PERCENT] data source."""
    text_part(x, "battery", bx, by, bw, bh, ("%d%%", ["[BATTERY_PERCENT]"]), size, T(colour_slot), None, ambient_alpha=200,
              alpha=dim_alpha(colour_slot))


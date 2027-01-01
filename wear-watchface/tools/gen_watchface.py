#!/usr/bin/env python3
"""Generates res/raw/watchface.xml of the three FieldTick Watch Face Format faces (Watch Face Format v1): analog, digital, classic.

    python3 wear-watchface/tools/gen_watchface.py

The faces are resource-only, so they cannot run code: every value on them arrives through a complication
slot whose default provider is a FieldTick complication data source of the watch app (package
app.fieldtick). The Status provider also reports the alarm level as a RANGED_VALUE 0..5 (see
ComplicationFactory in :wear); the faces colour the status chip and the bezel band from it.

Level code (RANGED_VALUE value of the Status provider): 0 normal, 1 notice, 2 warning, 3 danger,
4 connection lost, 5 no data / stale / offline.

Geometry is in the 450x450 WFF reference frame; the system scales it to the display.
"""
import math
import pathlib

OUT = pathlib.Path(__file__).resolve().parent.parent / "src"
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

# ---- User configuration: "theme" (Standard / Night red / Night amber) and "background" ---------------------------
# One ColorConfiguration carries the whole palette of the face as numbered colours, so every text, tick, hand and accent
# refers to [CONFIGURATION.theme.N] and switching the theme recolours the face without duplicating it. The two night
# themes are low-blue (a dark-adapted eye stays adapted), never brighter than needed, hide the seconds line and cover the
# chosen background with pure black (OLED: no lit pixels but the content). Alarm level colours (band, badge, status, gauges)
# stay the palette's level colours on purpose: an alarm must be recognisable at night too.
THEME_SLOTS = ("time", "label", "hour_tick", "minute_tick", "accent", "hand", "seconds", "cover", "date", "dim")
THEMES = {
    # id: colours in THEME_SLOTS order. "cover" is the night background (transparent by day).
    "day": [VALUE, LABEL, HOUR_TICK, MIN_TICK, DOSE_BLUE, HAND, CLASSIC_ACCENT, "#00000000", DATE, LABEL_AMB],
    "night_red": ["#DB4B3D", "#D0493E", "#A8382F", "#4A1A16", "#B83A30", "#DB4B3D", "#00000000", "#FF000000", "#D0493E", "#B03A30"],
    "night_amber": ["#D98E1F", "#B8781A", "#8F5C14", "#3B260A", "#C07A1C", "#D98E1F", "#00000000", "#FF000000", "#B8781A", "#A56D17"],
}
# Backgrounds (all dark, AMOLED friendly; drawn in interactive mode only, ambient is black).
BACKGROUNDS = ("black", "graphite", "glow", "navy", "forest", "sunburst")
BG_GRAPHITE = "#141719"
BG_GLOW = ("#262C31", "#000000")
BG_NAVY = ("#14233D", "#03060C")
BG_FOREST = ("#122A1E", "#020604")
SUNBURST_BASE = "#0C0E10"


def T(slot):
    """Colour reference of a theme slot."""
    return f"[CONFIGURATION.theme.{THEME_SLOTS.index(slot)}]"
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


def text_part(x, name, bx, by, bw, bh, expr_template, size, colour, amb_colour, weight="NORMAL", align="CENTER",
              ambient_alpha=None):
    """A PartText showing a Template with parameters. expr_template = (format, [expressions])."""
    fmt, params = expr_template
    x.open(f'<PartText name="{name}" x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}">')
    x.open(f'<Text align="{align}" ellipsis="TRUE">')
    x.open(font(size, colour, weight) + ">")
    # The format string must be flush against the tag: whitespace inside <Template> is rendered.
    x.add("<Template>" + fmt + "".join(f'<Parameter expression="{p}"/>' for p in params) + "</Template>")
    x.close("Font")
    x.close("Text")
    if amb_colour is not None:
        # Variant on the part's alpha keeps ambient dim; colour variants live on the Font.
        pass
    if ambient_alpha is not None:
        x.add(f'<Variant mode="AMBIENT" target="alpha" value="{ambient_alpha}"/>')
    x.close("PartText")


def level_condition(x, emit, expr=V):
    """Emit(colour) is called once per level colour inside Compare branches; level code from the data."""
    x.open("<Condition>")
    x.open("<Expressions>")
    for code in (1, 2, 3, 4, 5):
        x.add(f'<Expression name="l{code}"><![CDATA[{expr} > {code - 0.5} && {expr} < {code + 0.5}]]></Expression>')
    x.close("Expressions")
    for code in (1, 2, 3, 4, 5):
        x.open(f'<Compare expression="l{code}">')
        emit(LEVEL_COLOURS[code])
        x.close("Compare")
    x.open("<Default>")
    emit(LEVEL_COLOURS[0])
    x.close("Default")
    x.close("Condition")


def complication(x, ctype, body):
    x.open(f'<Complication type="{ctype}">')
    body()
    x.close("Complication")


def slot(x, sid, name, display, bounds, types, primary, primary_type, body_by_type, shape=None, customizable=True,
         system_fallback="EMPTY"):
    """A ComplicationSlot. bounds=(x,y,w,h); shape is the Bounding* element text (default: box)."""
    bx, by, bw, bh = bounds
    cust = "" if customizable else ' isCustomizable="FALSE"'
    x.open(f'<ComplicationSlot slotId="{sid}" name="{name}" displayName="@string/{display}" '
           f'supportedTypes="{" ".join(types)}" x="{f(bx)}" y="{f(by)}" width="{f(bw)}" height="{f(bh)}"{cust}>')
    x.add(f'<DefaultProviderPolicy defaultSystemProvider="{system_fallback}" defaultSystemProviderType="{primary_type}" primaryProvider="{primary}" '
          f'primaryProviderType="{primary_type}"/>')
    x.add(shape or f'<BoundingBox x="0" y="0" width="{f(bw)}" height="{f(bh)}"/>')
    for t in types:
        complication(x, t, lambda t=t: body_by_type[t]())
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
            text_part(x, "value", 6, value_y, w - 12, value_h, ("%s", ["[COMPLICATION.TEXT]"]), value_size, colour,
                      colour, weight="BOLD")
        level_condition(x, emit)
    else:
        text_part(x, "value", 6, value_y, w - 12, value_h, ("%s", ["[COMPLICATION.TEXT]"]), value_size, T("time"),
                  VALUE_AMB, weight="BOLD")


def gauge(x, w, h, kind):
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
            f'<Transform target="endAngle" value="{start} + 1 + {f(sweep - 1)} * {FRACTION}"/></Arc>'),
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
            f'<Transform target="endAngle" value="{f(s0)} + {f(seg)} * clamp({FRACTION} * {n} - {i}, 0.01, 1)"/></Arc>'),
            ambient_alpha=0, box=(0, 0, w, h))


def status_pill(x, w, h, status_level_value_size=SZ_STATUS):
    """The status as a pill: level-coloured outline and tint, the status text bold inside (value only)."""
    def emit(colour):
        part_draw(x, "pill", lambda: (
            x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{h / 2}" cornerRadiusY="{h / 2}">'
                  f'<Fill color="#33{colour[1:]}"/></RoundRectangle>'),
            x.add(f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{h / 2}" cornerRadiusY="{h / 2}">'
                  f'<Stroke color="{colour}" thickness="2.5"/></RoundRectangle>'),
        ), ambient_alpha=0, box=(0, 0, w, h))
        text_part(x, "value", 8, (h - 36) / 2, w - 16, 36, ("%s", ["[COMPLICATION.TEXT]"]), status_level_value_size,
                  colour, colour, weight="BOLD")
    level_condition(x, emit)


def chip_types(x, w, h, ctype, with_gauge, kind, status_level=False):
    """Body of one Complication type for a card-style slot."""
    def body():
        if ctype == "RANGED_VALUE" and with_gauge:
            gauge(x, w, h, kind)
            label_value(x, w, h, SZ_GAUGE, SZ_LABEL, h / 2 - 8, h / 2 - 36, 44, 28)
        elif ctype == "RANGED_VALUE" and status_level:
            status_pill(x, w, h)
        elif ctype == "RANGED_VALUE":
            label_value(x, w, h, SZ_STATUS if status_level else 34, SZ_LABEL, h / 2 - 4, h / 2 - 34, 40, 26, status_level=status_level)
        else:  # SHORT_TEXT
            label_value(x, w, h, 26 if h < 80 else (34 if h < 110 else 38), SZ_LABEL, h / 2 - 4, h / 2 - 34, 40, 26,
                        status_level=False)
    return body


# ---------------------------------------------------------------------------------------------------------
# Bezel alarm band: a thin ring slot on the outer rim, drawn only while level 1..5 (not 0, not "no data").
# ---------------------------------------------------------------------------------------------------------

def level_band(x, sid, width=7):
    def body():
        def emit_band(colour):
            part_draw(x, "alarm_band", lambda: x.add(
                f'<Ellipse x="{f(width / 2)}" y="{f(width / 2)}" width="{f(W - width)}" height="{f(W - width)}">'
                f'<Stroke color="{colour}" thickness="{f(width)}"/></Ellipse>'), ambient_alpha=110)
        # Normal (0) and no-data (5) draw nothing; notice..connection-lost draw the band in the level colour.
        x.open("<Condition>")
        x.open("<Expressions>")
        for code in (1, 2, 3, 4):
            x.add(f'<Expression name="l{code}"><![CDATA[{V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
        x.close("Expressions")
        for code in (1, 2, 3, 4):
            x.open(f'<Compare expression="l{code}">')
            emit_band(LEVEL_COLOURS[code])
            x.close("Compare")
        x.close("Condition")
    shape = (f'<BoundingArc centerX="{C}" centerY="{C}" width="{W}" height="{W}" thickness="{width + 3}" '
             f'startAngle="0" endAngle="359"/>')
    slot(x, sid, "level", "slot_level", (0, 0, W, W), ["RANGED_VALUE"], P_STATUS, "RANGED_VALUE",
         {"RANGED_VALUE": body}, shape=shape, customizable=False)


def level_badge(x, sid, box):
    """Warning triangle (as the legacy faces' badge) while any alarm level 1..4 is up; level colour."""
    bx, by, bw, bh = box

    def body():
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
        x.open("<Condition>")
        x.open("<Expressions>")
        for code in (1, 2, 3, 4):
            x.add(f'<Expression name="l{code}"><![CDATA[{V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
        x.close("Expressions")
        for code in (1, 2, 3, 4):
            x.open(f'<Compare expression="l{code}">')
            emit(LEVEL_COLOURS[code])
            x.close("Compare")
        x.close("Condition")
    slot(x, sid, "badge", "slot_badge", box, ["RANGED_VALUE"], P_STATUS, "RANGED_VALUE", {"RANGED_VALUE": body},
         shape=f'<BoundingBox x="0" y="0" width="{bw}" height="{bh}"/>', customizable=False)


# ---------------------------------------------------------------------------------------------------------
# Shared configuration and background
# ---------------------------------------------------------------------------------------------------------

def user_configurations(x, extra=None):
    """<UserConfigurations>: theme (day / two night palettes), background, plus the face's own [extra(x)]."""
    x.open("<UserConfigurations>")
    x.open('<ColorConfiguration id="theme" displayName="@string/config_theme" defaultValue="day">')
    for tid, colours in THEMES.items():
        x.add(f'<ColorOption id="{tid}" displayName="@string/theme_{tid}" colors="{" ".join(colours)}"/>')
    x.close("ColorConfiguration")
    x.open('<ListConfiguration id="background" displayName="@string/config_background" defaultValue="black">')
    for bid in BACKGROUNDS:
        x.add(f'<ListOption id="{bid}" displayName="@string/bg_{bid}"/>')
    x.close("ListConfiguration")
    if extra:
        extra(x)
    x.close("UserConfigurations")


def _disc(x, fill):
    x.add(f'<Ellipse x="0" y="0" width="{W}" height="{W}"><Fill color="{fill}"/></Ellipse>')


def _radial(x, inner, outer, radius=C):
    x.add(f'<Ellipse x="0" y="0" width="{W}" height="{W}"><Fill color="{outer}">'
          f'<RadialGradient centerX="{C}" centerY="{C}" radius="{f(radius)}" colors="{inner} {outer}" positions="0 1"/>'
          f'</Fill></Ellipse>')


def background_layer(x):
    """The selectable background (interactive only: in ambient mode the face is black) and the night cover on top."""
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
    # Night themes: an opaque black disc over the background (transparent in the day theme).
    part_draw(x, "night_cover", lambda: _disc(x, T("cover")), ambient_alpha=0)


# ---------------------------------------------------------------------------------------------------------
# Analog face
# ---------------------------------------------------------------------------------------------------------

def analog():
    x = X()
    x.add('<?xml version="1.0" encoding="utf-8"?>')
    x.add("<!-- GENERATED by wear-watchface/tools/gen_watchface.py - do not edit by hand. -->")
    x.open(f'<WatchFace width="{W}" height="{W}" clipShape="CIRCLE">')
    x.add('<Metadata key="CLOCK_TYPE" value="ANALOG"/>')
    x.add('<Metadata key="PREVIEW_TIME" value="10:09:30"/>')
    def hands_cfg(x):
        x.open('<ListConfiguration id="hands" displayName="@string/config_hands" defaultValue="classic">')
        for hid in ("classic", "bold", "slim"):
            x.add(f'<ListOption id="{hid}" displayName="@string/hand_{hid}"/>')
        x.close("ListConfiguration")
    user_configurations(x, hands_cfg)
    x.open('<Scene backgroundColor="#ff000000">')
    background_layer(x)
    # Ticks: 48 minute ticks (interactive only) and 12 hour ticks.
    part_draw(x, "minute_ticks", lambda: [
        line(x, *polar(219, i * 6), *polar(214, i * 6), T("minute_tick"), 1.6, "BUTT") for i in range(60) if i % 5],
        ambient_alpha=0)
    part_draw(x, "hour_ticks", lambda: [
        line(x, *polar(219, i * 30), *polar(194, i * 30), T("hour_tick"), 5, "BUTT") for i in range(12)],
        ambient_alpha=150)

    # Complication slots (under the hands).
    sw, sh = 153, 135

    def rate_body(t):
        return chip_types(x, sw, sh, t, True, "rate")

    def dose_body(t):
        return chip_types(x, sw, sh, t, True, "dose")

    slot(x, 0, "dose_rate", "slot_dose_rate", (148, 52, sw, sh), ["RANGED_VALUE", "SHORT_TEXT"], P_RATE,
         "RANGED_VALUE", {t: rate_body(t) for t in ("RANGED_VALUE", "SHORT_TEXT")},
         shape=f'<BoundingRoundBox x="0" y="0" width="{sw}" height="{sh}" cornerRadius="26"/>')
    slot(x, 1, "dose", "slot_dose", (148, 258, sw, sh), ["RANGED_VALUE", "SHORT_TEXT"], P_DOSE,
         "RANGED_VALUE", {t: dose_body(t) for t in ("RANGED_VALUE", "SHORT_TEXT")},
         shape=f'<BoundingRoundBox x="0" y="0" width="{sw}" height="{sh}" cornerRadius="26"/>')
    stw, sth = 122, 52
    slot(x, 2, "status", "slot_status", (32, 199, stw, sth), ["RANGED_VALUE", "SHORT_TEXT"], P_STATUS,
         "RANGED_VALUE", {"RANGED_VALUE": chip_types(x, stw, sth, "RANGED_VALUE", False, "", status_level=True),
                          "SHORT_TEXT": chip_types(x, stw, sth, "SHORT_TEXT", False, "")},
         shape=f'<BoundingRoundBox x="0" y="0" width="{stw}" height="{sth}" cornerRadius="{sth // 2}"/>')
    level_band(x, 3)
    level_badge(x, 4, (352, 204, 46, 42))

    # Hands (PNG, tinted; three styles = the user setting "Hands"), the centre cap on top.
    styles = [("classic", 14, 10), ("bold", 28, 20), ("slim", 10, 10)]

    def hands(style, hw, mw):
        x.open(f'<AnalogClock x="0" y="0" width="{W}" height="{W}">')
        x.open(f'<HourHand resource="hour_{style}" x="{int(C - hw / 2)}" y="{int(C - 99)}" width="{hw}" height="198" pivotX="0.5" pivotY="0.5" tintColor="{T('hand')}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("HourHand")
        x.open(f'<MinuteHand resource="minute_{style}" x="{int(C - mw / 2)}" y="{int(C - 153)}" width="{mw}" height="306" pivotX="0.5" pivotY="0.5" tintColor="{T('hand')}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("MinuteHand")
        x.close("AnalogClock")

    # Scene-level ListConfiguration: the content of the selected option is drawn (the editor labels come
    # from UserConfigurations/ListConfiguration with the same id).
    x.open('<ListConfiguration id="hands">')
    for style, hw, mw in styles:
        x.open(f'<ListOption id="{style}">')
        hands(style, hw, mw)
        x.close("ListOption")
    x.close("ListConfiguration")
    part_draw(x, "cap", lambda: (
        x.add(f'<Ellipse x="{int(C - 9)}" y="{int(C - 9)}" width="18" height="18"><Fill color="{T('hand')}"/></Ellipse>'),
        x.add(f'<Ellipse x="{int(C - 4)}" y="{int(C - 4)}" width="8" height="8"><Fill color="#000000"/></Ellipse>')))
    x.close("Scene")
    x.close("WatchFace")
    return x.text()


# ---------------------------------------------------------------------------------------------------------
# Digital face
# ---------------------------------------------------------------------------------------------------------

def digital():
    x = X()
    x.add('<?xml version="1.0" encoding="utf-8"?>')
    x.add("<!-- GENERATED by wear-watchface/tools/gen_watchface.py - do not edit by hand. -->")
    x.open(f'<WatchFace width="{W}" height="{W}" clipShape="CIRCLE">')
    x.add('<Metadata key="CLOCK_TYPE" value="DIGITAL"/>')
    x.add('<Metadata key="PREVIEW_TIME" value="10:09:30"/>')
    user_configurations(x)
    x.open('<Scene backgroundColor="#ff000000">')
    background_layer(x)
    # Unlit bar tracks: 60 minute bars (outer) and 12 hour bars (inner); hairline between them.
    R_OUT, R_MIN, R_HOUR = 217, 208, 201.6
    D_OUT, D_IN = 196.6, 186.7
    part_draw(x, "rate_track", lambda: [
        line(x, *polar(R_OUT, i * 6), *polar(R_HOUR if i % 5 == 0 else R_MIN, i * 6),
             T("hour_tick") if i % 5 == 0 else T("minute_tick"), 3.2 if i % 5 == 0 else 1.6, "ROUND") for i in range(60)])
    part_draw(x, "dose_track", lambda: [
        line(x, *polar(D_OUT, i * 30), *polar(D_IN, i * 30), T("minute_tick"), 3.6, "ROUND") for i in range(12)],
        ambient_alpha=0)
    part_draw(x, "hairline", lambda: x.add(
        f'<Ellipse x="{C - 199.3}" y="{C - 199.3}" width="{f(2 * 199.3)}" height="{f(2 * 199.3)}">'
        f'<Stroke color="#1C1F22" thickness="0.8"/></Ellipse>'), ambient_alpha=0)

    # Time and date.
    x.open(f'<DigitalClock x="45" y="{round(0.435 * W - 52)}" width="360" height="104">')
    x.open('<TimeText format="hh:mm" hourFormat="SYNC_TO_DEVICE" align="CENTER" x="0" y="0" width="360" height="104">')
    x.add('<Variant mode="AMBIENT" target="alpha" value="200"/>')
    x.open(font(86, T("time"), "BOLD") + ">")
    x.close("Font")
    x.close("TimeText")
    x.close("DigitalClock")
    text_part(x, "date", 130, 0.560 * W - 16, 190, 32,
              ("%s %d %s", ["[DAY_OF_WEEK_S]", "[DAY]", "[MONTH_S]"]), 26, T("date"), None, ambient_alpha=200)

    # Rate bars: a ring slot, the bars lit with the value (ramp position colours).
    def ring_rate_body():
        for i in range(60):
            hour = i % 5 == 0
            x.open("<Condition>")
            x.open("<Expressions>")
            x.add(f'<Expression name="lit"><![CDATA[{FRACTION} * 60 > {i}]]></Expression>')
            x.close("Expressions")
            x.open('<Compare expression="lit">')
            sx, sy = polar(R_OUT, i * 6)
            ex, ey = polar(R_HOUR if hour else R_MIN, i * 6)
            part_draw(x, f"rate_bar_{i}", lambda sx=sx, sy=sy, ex=ex, ey=ey, hour=hour, i=i: line(
                x, sx, sy, ex, ey, ramp_at(i / 59), 3.6 if hour else 2.2), ambient_alpha=0)
            x.close("Compare")
            x.close("Condition")

    def ring_dose_body():
        for i in range(12):
            x.open("<Condition>")
            x.open("<Expressions>")
            x.add(f'<Expression name="lit"><![CDATA[{FRACTION} * 12 > {i}]]></Expression>')
            x.close("Expressions")
            x.open('<Compare expression="lit">')
            sx, sy = polar(D_OUT, i * 30)
            ex, ey = polar(D_IN, i * 30)
            part_draw(x, f"dose_bar_{i}", lambda sx=sx, sy=sy, ex=ex, ey=ey: line(
                x, sx, sy, ex, ey, T("accent"), 4.2), ambient_alpha=0)
            x.close("Compare")
            x.close("Condition")

    rate_shape = (f'<BoundingArc centerX="{C}" centerY="{C}" width="{f(2 * 218)}" height="{f(2 * 218)}" thickness="22" '
                  f'startAngle="0" endAngle="359"/>')
    dose_shape = (f'<BoundingArc centerX="{C}" centerY="{C}" width="{f(2 * 198)}" height="{f(2 * 198)}" thickness="15" '
                  f'startAngle="0" endAngle="359"/>')
    slot(x, 4, "rate_ring", "slot_dose_rate_ring", (0, 0, W, W), ["RANGED_VALUE"], P_RATE, "RANGED_VALUE",
         {"RANGED_VALUE": ring_rate_body}, shape=rate_shape, customizable=False)
    slot(x, 5, "dose_ring", "slot_dose_ring", (0, 0, W, W), ["RANGED_VALUE"], P_DOSE, "RANGED_VALUE",
         {"RANGED_VALUE": ring_dose_body}, shape=dose_shape, customizable=False)

    def chip_short(w, h):
        def body():
            text_part(x, "title", 6, 0, w - 12, 24, ("%s", ["[COMPLICATION.TITLE]"]), SZ_LABEL, T("label"), LABEL_AMB,
                      ambient_alpha=LABEL_ALPHA_AMB)
            text_part(x, "value", 6, 22, w - 12, h - 22, ("%s", ["[COMPLICATION.TEXT]"]), SZ_CHIP, T("time"), VALUE_AMB,
                      weight="BOLD")
        return body

    def chip_status(w, h):
        def body():
            text_part(x, "title", 6, 0, w - 12, 24, ("%s", ["[COMPLICATION.TITLE]"]), SZ_LABEL, T("label"), LABEL_AMB,
                      ambient_alpha=LABEL_ALPHA_AMB)

            def emit(colour):
                text_part(x, "value", 6, 22, w - 12, h - 22, ("%s", ["[COMPLICATION.TEXT]"]), SZ_CHIP, colour, colour,
                          weight="BOLD")
            level_condition(x, emit)
        return body

    rw, rh = 198, 72
    slot(x, 0, "dose_rate", "slot_dose_rate", (126, 54, rw, rh), ["SHORT_TEXT", "RANGED_VALUE"], P_RATE,
         "SHORT_TEXT", {"SHORT_TEXT": chip_short(rw, rh), "RANGED_VALUE": chip_short(rw, rh)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{rw}" height="{rh}" cornerRadius="20"/>')
    dw, dh = 180, 58
    slot(x, 1, "dose", "slot_dose", (135, 334, dw, dh), ["SHORT_TEXT", "RANGED_VALUE"], P_DOSE, "SHORT_TEXT",
         {"SHORT_TEXT": chip_short(dw, dh), "RANGED_VALUE": chip_short(dw, dh)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{dw}" height="{dh}" cornerRadius="20"/>')
    slot(x, 2, "status", "slot_status", (135, 272, dw, dh), ["RANGED_VALUE", "SHORT_TEXT"], P_STATUS,
         "RANGED_VALUE", {"RANGED_VALUE": chip_status(dw, dh), "SHORT_TEXT": chip_short(dw, dh)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{dw}" height="{dh}" cornerRadius="20"/>')
    level_band(x, 3, width=6)
    level_badge(x, 6, (356, 204, 46, 42))
    x.close("Scene")
    x.close("WatchFace")
    return x.text()


# ---------------------------------------------------------------------------------------------------------
# Classic face: digital numerals inside an analog-style dial (perimeter ticks, a seconds line), complications that
# blend into the dial: no cards, no boxes, text only; a slot that is empty draws nothing (its tap target stays).
# ---------------------------------------------------------------------------------------------------------

def classic():
    x = X()
    x.add('<?xml version="1.0" encoding="utf-8"?>')
    x.add("<!-- GENERATED by wear-watchface/tools/gen_watchface.py - do not edit by hand. -->")
    x.open(f'<WatchFace width="{W}" height="{W}" clipShape="CIRCLE">')
    x.add('<Metadata key="CLOCK_TYPE" value="DIGITAL"/>')
    x.add('<Metadata key="PREVIEW_TIME" value="10:09:30"/>')
    user_configurations(x)
    x.open('<Scene backgroundColor="#ff000000">')
    background_layer(x)

    # Perimeter: fine dim minute ticks, long hairline hour ticks, a double index at 12, none at 6 (the system tray sits
    # there), a hairline circle with a short champagne dash that travels along it with the seconds.
    R_OUT, R_MIN, R_HOUR, R_SEC = 215, 209, 190, 182
    part_draw(x, "minute_ticks", lambda: [
        line(x, *polar(R_OUT, i * 6), *polar(R_MIN, i * 6), T("minute_tick"), 1.0, "BUTT") for i in range(60) if i % 5],
        ambient_alpha=0)

    def hour_ticks():
        for i in range(12):
            if i == 6:
                continue
            if i == 0:  # double index
                for off in (-3.2, 3.2):
                    sx, sy = polar(R_OUT, off * 0.9)
                    ex, ey = polar(R_HOUR - 4, off * 0.9)
                    line(x, sx, sy, ex, ey, T("hour_tick"), 2.4, "BUTT")
            else:
                line(x, *polar(R_OUT, i * 30), *polar(R_HOUR, i * 30), T("hour_tick"), 1.8, "BUTT")
    part_draw(x, "hour_ticks", hour_ticks, ambient_alpha=150)
    part_draw(x, "seconds_track", lambda: x.add(
        f'<Ellipse x="{f(C - R_SEC)}" y="{f(C - R_SEC)}" width="{f(2 * R_SEC)}" height="{f(2 * R_SEC)}">'
        f'<Stroke color="{T("minute_tick")}" thickness="0.8"/></Ellipse>'), ambient_alpha=0)
    part_draw(x, "seconds", lambda: x.add(
        f'<Arc centerX="{C}" centerY="{C}" width="{f(2 * R_SEC)}" height="{f(2 * R_SEC)}" startAngle="0" endAngle="4">'
        f'<Stroke color="{T("seconds")}" thickness="2.2" cap="ROUND"/>'
        f'<Transform target="startAngle" value="[SECOND] * 6 - 1"/>'
        f'<Transform target="endAngle" value="[SECOND] * 6 + 3"/></Arc>'), ambient_alpha=0)

    # Time (thin numerals) and the date under it.
    x.open('<DigitalClock x="40" y="138" width="370" height="116">')
    x.open('<TimeText format="hh:mm" hourFormat="SYNC_TO_DEVICE" align="CENTER" x="0" y="0" width="370" height="116">')
    x.add('<Variant mode="AMBIENT" target="alpha" value="200"/>')
    x.open(font(CLASSIC_TIME_SIZE, T("time"), "NORMAL", CLASSIC_TIME_FAMILY) + ">")
    x.close("Font")
    x.close("TimeText")
    x.close("DigitalClock")
    text_part(x, "date", 100, 250, 250, 30, ("%s %d %s", ["[DAY_OF_WEEK_S]", "[DAY]", "[MONTH_S]"]), SZ_QUIET, T("dim"), None,
              ambient_alpha=200)

    # Quiet complications, like engravings: one dim line, the value with its unit as a suffix, no title, no box. Ranged
    # values add a short hairline gauge under the text. Empty slots draw nothing; their tap target stays.
    def quiet(w, h, with_unit, ranged):
        def body():
            fmt, params = ("%s %s", ["[COMPLICATION.TEXT]", "[COMPLICATION.TITLE]"]) if with_unit else ("%s", ["[COMPLICATION.TEXT]"])
            text_part(x, "value", 0, (h - 30) / 2, w, 30, (fmt, params), SZ_QUIET, T("dim"), VALUE_AMB)
            if ranged:
                gw = min(w - 40, 70)
                gx = (w - gw) / 2
                gy = (h - 30) / 2 + 31
                part_draw(x, "gauge_track", lambda: line(x, gx, gy, gx + gw, gy, T("minute_tick"), 1.6), ambient_alpha=0,
                          box=(0, 0, w, h))
                part_draw(x, "gauge_lit", lambda: x.add(
                    f'<Line startX="{f(gx)}" startY="{f(gy)}" endX="{f(gx + 1)}" endY="{f(gy)}">'
                    f'<Stroke color="{T("hour_tick")}" thickness="1.6" cap="ROUND"/>'
                    f'<Transform target="endX" value="{f(gx)} + {f(gw)} * clamp({FRACTION}, 0.01, 1)"/></Line>'),
                    ambient_alpha=0, box=(0, 0, w, h))
        return body

    def quiet_status(w, h):
        """Dim word while normal (levels 0 and 5), the level colour only for a real alarm (1..4)."""
        def body():
            x.open("<Condition>")
            x.open("<Expressions>")
            for code in (1, 2, 3, 4):
                x.add(f'<Expression name="l{code}"><![CDATA[{V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
            x.close("Expressions")
            for code in (1, 2, 3, 4):
                x.open(f'<Compare expression="l{code}">')
                text_part(x, "value", 0, (h - 30) / 2, w, 30, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, LEVEL_COLOURS[code],
                          LEVEL_COLOURS[code])
                x.close("Compare")
            x.open("<Default>")
            text_part(x, "value", 0, (h - 30) / 2, w, 30, ("%s", ["[COMPLICATION.TEXT]"]), SZ_QUIET, T("dim"), VALUE_AMB)
            x.close("Default")
            x.close("Condition")
        return body

    rw, rh = 190, 44
    slot(x, 0, "dose_rate", "slot_dose_rate", (C - rw / 2, 78, rw, rh), ["SHORT_TEXT", "RANGED_VALUE"], P_RATE, "SHORT_TEXT",
         {"SHORT_TEXT": quiet(rw, rh, True, False), "RANGED_VALUE": quiet(rw, rh, True, True)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{rw}" height="{rh}" cornerRadius="18"/>')
    bw, bh = 132, 52
    sx_, sy_ = polar(128, 210)
    dx_, dy_ = polar(128, 150)
    slot(x, 2, "status", "slot_status", (round(sx_ - bw / 2), round(sy_ - bh / 2), bw, bh), ["RANGED_VALUE", "SHORT_TEXT"], P_STATUS, "RANGED_VALUE",
         {"RANGED_VALUE": quiet_status(bw, bh), "SHORT_TEXT": quiet(bw, bh, False, False)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{bw}" height="{bh}" cornerRadius="18"/>')
    slot(x, 1, "dose", "slot_dose", (round(dx_ - bw / 2), round(dy_ - bh / 2), bw, bh), ["SHORT_TEXT", "RANGED_VALUE"], P_DOSE, "SHORT_TEXT",
         {"SHORT_TEXT": quiet(bw, bh, True, False), "RANGED_VALUE": quiet(bw, bh, True, True)},
         shape=f'<BoundingRoundBox x="0" y="0" width="{bw}" height="{bh}" cornerRadius="18"/>')
    level_band(x, 3, width=5)
    level_badge(x, 4, (358, 204, 46, 42))
    x.close("Scene")
    x.close("WatchFace")
    return x.text()


if __name__ == "__main__":
    for flavour, gen in (("analog", analog), ("digital", digital), ("classic", classic)):
        p = OUT / flavour / "res" / "raw" / "watchface.xml"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(gen())
        print("wrote", p)

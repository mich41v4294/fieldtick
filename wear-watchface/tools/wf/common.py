"""Shared library of the FieldTick Watch Face Format generators (see docs/design/WEAR_STYLE_GUIDE.md, "Watch-face generator").

Every face lives in wf/faces/<flavour>.py and exposes generate() -> XML text; gen_watchface.py writes them all. This module holds
the user configurations (theme, background, font, switches), the complication slot builders for every complication type, the
tick / numeral / hand builders and the ambient helpers. Geometry is in the 450x450 WFF reference frame.
"""
import math
import pathlib
import sys

from wf import colour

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
# Every palette is derived from two seed colours by colour.theme_from_seeds (Material 3 tonal roles, see wf/colour.py and the style
# guide); the literals below are that output (begin() asserts they are up to date: run `python3 -m wf.colour` to print them). The
# Kotlin tests read this block, so it stays a plain literal. Colours: time (on-surface), label (on-surface-variant), hour_tick
# (outline, tinted with the tertiary seed), minute_tick (outline-variant, also the complication track), accent (primary).
THEMES = {
    # id: colours in THEME_SLOTS order.
    "day": ["#E9E7EC", "#BFC0CA", "#938CB2", "#44474F", "#ACC7FF"],
    "ice": ["#E7E8EA", "#BAC2C7", "#7E92B1", "#40484C", "#6CD2FF"],
    "ember": ["#F2E6E1", "#D2BDB3", "#BA837E", "#52443D", "#FFB68F"],
    "olive": ["#EAE8E1", "#C0C2B3", "#A18F5C", "#45483D", "#AED368"],
    "night_red": ["#FF6150", "#F44638", "#C9261E", "#760000", "#E53C2F"],
    "night_amber": ["#CF8600", "#BA7800", "#925C00", "#522B00", "#AD6F00"],
}
# Palettes only some faces offer (the Tactical face adds them to its theme list); same model, see wf/colour.EXTRA_THEME_SEEDS.
EXTRA_THEMES = {
    "nvg": ["#9CF283", "#38D120", "#3A9F27", "#1B4712", "#1AEC00"],
    "sand": ["#EFE7DE", "#CBC0AE", "#A78D5C", "#4D4639", "#F2BF48"],
}


def check_themes():
    """Every palette in THEMES (a face may have swapped in EXTRA_THEMES) must equal what its seeds give, so nobody edits a colour
    by hand, and must keep the contrast rules: text roles (time, label) at least 4.5:1 on black, the accent at least 3:1 on the
    complication container, night palettes low blue (blue channel at most a third of red or green)."""
    derived = colour.derive({**colour.THEME_SEEDS, **colour.EXTRA_THEME_SEEDS})
    for tid, cols in {**THEMES, **EXTRA_THEMES}.items():
        assert derived.get(tid) == cols, f"theme {tid} is out of date with the seeds in wf/colour.py ({derived.get(tid)}): run `python3 -m wf.colour`"
        for i in (0, 1):
            assert colour.contrast(cols[i]) >= 4.5, f"theme {tid} {THEME_SLOTS[i]} {cols[i]} has {colour.contrast(cols[i]):.1f}:1 on black (< 4.5)"
        box = colour.blend_over(cols[3], "#000000", CONTAINER_ALPHA / 255)
        assert colour.contrast(cols[4], box) >= 3, f"theme {tid} accent on its container is under 3:1"
        if tid.startswith("night"):
            for c in cols:
                r, g, b = colour.hex_to_rgb(c)
                assert b * 3 <= max(r, g), f"night theme {tid}: {c} is not low blue"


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
# "flex" is FT Flex, a static cut of Google Sans Flex (SIL OFL 1.1) bundled in src/main/res/font (tools/make_fonts.py): one file per
# weight, referenced by family name ("ft_flex_<weight>"), tabular digits. It is the default family of every face; the other options
# stay for users who prefer them.
FONTS = {"flex": "ft_flex", "system": "SYNC_TO_DEVICE", "thin": "sans-serif-thin", "light": "sans-serif-light",
         "condensed": "sans-serif-condensed", "serif": "serif", "mono": "monospace"}
FLEX_WEIGHTS = {"THIN": "light", "ULTRA_LIGHT": "light", "EXTRA_LIGHT": "light", "LIGHT": "light", "NORMAL": "regular",
                "MEDIUM": "medium", "SEMI_BOLD": "semibold", "BOLD": "semibold", "ULTRA_BOLD": "semibold", "EXTRA_BOLD": "semibold",
                "BLACK": "semibold", "EXTRA_BLACK": "semibold"}
FONT_BIG = 34
FONT_DEFAULT = {"analog": "flex", "digital": "flex", "classic": "flex", "minimal": "flex", "tactical": "flex"}
THEME_DEFAULT = {"tactical": "olive"}  # every other face starts in the standard theme
FACE = {"name": "analog"}

# ---- Type scale (450 px frame, see the style guide "Material 3 Expressive system") ---------------------------------------------
# Roles instead of raw sizes: every text helper accepts a role name where it takes a size. Sizes are in frame pixels (1 dp = 2 px);
# a face uses at most three of them. weight None = the role's weight; a face may pass another (Light / Regular for a classy time,
# SEMI_BOLD for a sporty one).
TYPE = {
    "numerals_xl": (120, "MEDIUM"),   # the hero time: a 120 px line is about 31 % of the 450 px dial, "00:00" fits 380 px in every font
    "numerals_l": (54, "MEDIUM"),     # the hero complication value: 45 % of numerals_xl
    "title": (32, "SEMI_BOLD"),       # a complication value
    "label": (22, "MEDIUM"),          # a complication title / unit, the date (never below 20 px)
    "arc": (22, "MEDIUM"),            # text along the bezel (TextCircular)
}
TYPE_MIN_PX = 20


def type_of(size, weight=None):
    """(size in px, weight) of [size], a role name (TYPE) or a number; [weight] overrides the role's."""
    if isinstance(size, str):
        px, w = TYPE[size]
        return px, weight or w
    return size, weight or "NORMAL"


def font_attrs(fid, size, weight):
    """(family, weight) of a text of [size] in the font option [fid]."""
    if fid == "flex":
        return f"{FONTS['flex']}_{FLEX_WEIGHTS[weight]}", "NORMAL"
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


AMBIENT_TRANSITION = [None]  # the face-wide default transition, see set_ambient_transition


def set_ambient_transition(duration=0.6, start_offset=0.0):
    """Opt-in: every ambient Variant the helpers write (text_part, time_text, part_draw, the slot_* treatments, ...) becomes a timed
    transition (WFF v4 Variant duration / startOffset, 0..1 of the device's ambient transition time) instead of a jump, so the
    complications fade out when the watch dims. Call it right after begin(); begin() resets it. Cost: none at run time."""
    AMBIENT_TRANSITION[0] = (duration, start_offset)


def ambient_variant(value, target="alpha", transition=None):
    """The ambient <Variant> of an element. [transition] = (duration, start_offset), both 0..1, makes the change an animated
    transition scaled to the device's ambient transition time (WFF v4: Variant duration / startOffset); None = the system default.
    Opt-in: e.g. (0.6, 0) fades a colour complication out over the first 60 % of the transition."""
    extra = ""
    transition = transition or AMBIENT_TRANSITION[0]
    if transition:
        duration, offset = transition
        assert 0 <= duration <= 1 and 0 <= offset <= 1, transition
        extra = f' duration="{f(duration)}" startOffset="{f(offset)}"'
    return f'<Variant mode="AMBIENT" target="{target}" value="{value}"{extra}/>'


BLINK_EXPR = "80 + 175 * ([SECOND] % 2)"   # alpha of a blinking alarm mark: bright on odd seconds, dim on even ones


def part_draw(x, name, body, ambient_alpha=None, box=(0, 0, W, W), alpha=None, transition=None, blink=False):
    """A PartDraw drawn by [body]. [alpha] is the interactive alpha (0..255, None = opaque), [ambient_alpha] the ambient one. [blink]=True
    pulses the alpha once a second (BLINK_EXPR on the seconds source; interactive only, so give it ambient_alpha=0 and a static twin)."""
    alpha_attr = f' alpha="{alpha}"' if alpha is not None else ""
    x.open(f'<PartDraw name="{name}" x="{round(box[0])}" y="{round(box[1])}" width="{round(box[2])}" height="{round(box[3])}"{alpha_attr}>')
    body()
    if blink:
        x.add(f'<Transform target="alpha" value="{BLINK_EXPR}"/>')
    if ambient_alpha is not None:
        x.add(ambient_variant(ambient_alpha, "alpha", transition))
    x.close("PartDraw")


def font(size, colour, weight="NORMAL", family="SYNC_TO_DEVICE"):
    return f'<Font family="{family}" size="{size}" color="{colour}" weight="{weight}"'


def template(fmt, params=()):
    """A Template. The schema wants at least one Parameter, so static text carries a dummy one that %.0s prints as nothing
    (a quoted string literal as the expression would be drawn with its quotes)."""
    if not params:
        return f'<Template>{fmt}%.0s<Parameter expression="0"/></Template>'
    return "<Template>" + fmt + "".join(f'<Parameter expression="{p}"/>' for p in params) + "</Template>"


def text_part(x, name, bx, by, bw, bh, expr_template, size, colour, amb_colour, weight=None, align="CENTER",
              ambient_alpha=None, alpha=None, transition=None, autosize=False):
    """A PartText showing a Template with parameters, once per font option. expr_template = (format, [expressions]). [size] is a
    number or a type role (TYPE: "title", "label", ...); [weight] None = the role's weight (NORMAL for a number). [autosize]: the text
    shrinks (down to 12 px) instead of being cut with an ellipsis when it does not fit the box (WFF isAutoSize)."""
    fmt, params = expr_template
    size, weight = type_of(size, weight)

    def one(fid):
        family, wt = font_attrs(fid, size, weight)
        alpha_attr = f' alpha="{alpha}"' if alpha is not None else ""
        x.open(f'<PartText name="{name}" x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}"{alpha_attr}>')
        auto_attr = ' isAutoSize="TRUE"' if autosize else ""
        x.open(f'<Text align="{align}" ellipsis="TRUE"{auto_attr}>')
        x.open(font(size, colour, wt, family) + ">")
        # The format string must be flush against the tag: whitespace inside <Template> is rendered.
        x.add(template(fmt, params))
        x.close("Font")
        x.close("Text")
        if ambient_alpha is not None:
            x.add(ambient_variant(ambient_alpha, "alpha", transition))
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
    layout_reset()
    check_themes()
    AMBIENT_TRANSITION[0] = None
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
    verify_layout()  # the elements the face registered (layout_add, the slot_* helpers): margin, tray, gaps, taps, text fit, ambient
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


def time_text(x, bx, by, bw, bh, size="numerals_xl", colour_slot="time", weight=None, fmt="hh:mm", ambient_alpha=200, transition=None):
    """The digital time in the user's font (one DigitalClock per font option). [size]: a number or a type role (numerals_xl)."""
    size, weight = type_of(size, weight)

    def clock(fid):
        family, wt = font_attrs(fid, size, weight)
        x.open(f'<DigitalClock x="{round(bx)}" y="{round(by)}" width="{round(bw)}" height="{round(bh)}">')
        x.open(f'<TimeText format="{fmt}" hourFormat="SYNC_TO_DEVICE" align="CENTER" x="0" y="0" width="{round(bw)}" height="{round(bh)}">')
        x.add(ambient_variant(ambient_alpha, "alpha", transition))
        x.open(font(size, T(colour_slot), wt, family) + ">")
        x.close("Font")
        x.close("TimeText")
        x.close("DigitalClock")
    font_switch(x, clock)


def date_text(x, bx, by, bw, bh, size=SZ_QUIET, colour_slot="date", fmt=("%s %d %s", ["[DAY_OF_WEEK_S]", "[DAY]", "[MONTH_S]"]),
              ambient_alpha=200, weight=None):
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



# =========================================================================================================
# Material 3 Expressive system (docs/design/WEAR_STYLE_GUIDE.md, "Material 3 Expressive system")
# =========================================================================================================
# Shared complication treatments (circular with a progress ring, pill, edge arc), the layout checker and the ambient pixel estimate.
# Every treatment is built on `slot` (always changeable, every complication type, nothing drawn while empty, tap area of at least
# TAP_MIN px even when the visual is smaller) and on font_wrap / text_part (the font option keeps working). Level colours appear
# only for a real alarm (levels 1..4 of the Status provider); everything else is theme colours.

TAP_MIN = 96                 # px (48 dp): the smallest tap target of a slot
RING_W = 5                   # px: stroke of a progress ring (4..6)
RIM_W = 4                    # px: stroke of the thin gauge along the bezel
CONTAINER_TONE = 15          # the complication container is the outline-variant colour at this alpha: about tone 15 on black
CONTAINER_ALPHA = 112        # 0..255. minute_tick is tone 30 (day) or a dark one-hue colour (night), so the container is a near-black
                             # neutral in the day themes and a near-black red / amber at night, never a blue-ish grey
HAIRLINE_AMB = 110           # alpha of the ambient outline of a container (interactive: the container fill)
HAIRLINE_W = 1.5


def container_colour(theme="day"):
    """The composite colour of the complication container on black (documentation and contrast checks)."""
    return colour.blend_over(THEMES[theme][3], "#000000", CONTAINER_ALPHA / 255)


def _expand_box(box, minimum=TAP_MIN):
    bx, by, bw, bh = box
    w, h = max(bw, minimum), max(bh, minimum)
    return round(bx - (w - bw) / 2), round(by - (h - bh) / 2), round(w), round(h)


# ---- Layout checker and ambient estimate -----------------------------------------------------------------------------------
MARGIN = 27                  # 6 % of 450: content stays this far from the bezel (edge elements excepted)
MARGIN_R = C - MARGIN
TRAY_Y = 380                 # the system tray sits at the bottom of the dial: nothing below this line near 6 o'clock ...
TRAY_X = (120, 330)          # ... between these x
MIN_GAP = 8                  # px between content elements
UNIT_GAP = 6                 # px between a value and the unit behind it (inline title)
EM_WIDEST = 0.62             # glyph advance (em) of the widest font option (monospace); used for the overflow estimate
AMBIENT_MAX = 0.15           # Google: an always-on face lights at most 15 % of the pixels
DIAL_AREA = math.pi * C * C
LAYOUT = []


def layout_reset():
    LAYOUT.clear()


def amb_text_px(s, size):
    """Estimated lit pixels of [s] at [size] (a role or px) in ambient mode: the ink of digits and letters is about 47 % of their cell (calibrated on an emulator screenshot)."""
    px = type_of(size)[0]
    return len(s.replace(" ", "")) * 0.55 * px * 0.72 * px * 0.47


def text_box(sample, size, cx, cy):
    """The box the ink of [sample] occupies at the widest font, centred on (cx, cy): register this (not the layout window) for a
    time or date, so the margin and gap rules judge the visible glyphs."""
    px = type_of(size)[0]
    w, h = len(sample) * px * EM_WIDEST, 0.74 * px
    return round(cx - w / 2), round(cy - h / 2), round(w), round(h)


def amb_stroke_px(length, width):
    return length * width


def layout_add(name, box, shape="box", kind="content", group=None, text=None, ambient_px=0, tap=None, tap_exception=None):
    """Registers an element for the layout checks of verify_layout() (run by end(x)).
    [box] = (x, y, w, h) of the visible element; [shape] "box", "circle" (box is the bounding square) or "pill" (capsule);
    [kind] "content" (margin, tray and gap rules apply), "edge" (hugs the bezel: allowed in the outer band, no gap rule) or "decor"
    (only counts for the ambient estimate); [group] elements of one group (a container and its text) may touch;
    [text] (sample string, size or role, available width px[, unit, autosize]) must fit at the widest font, or a list of such tuples:
    [unit] = (sample, size or role) is a second text on the same line (a value followed by its unit), [autosize]=True lets the text
    shrink down to TYPE_MIN_PX (a status word in a slot that auto-sizes); [ambient_px] lit pixels in ambient mode
    (amb_text_px, amb_stroke_px); [tap] ("circle", cx, cy, r), ("box", x, y, w, h) or ("ring", r_inner, r_outer): the tap area, which
    must not overlap another and must be at least TAP_MIN px wide and high. [tap_exception]="ring" waives the size rule for a thin
    progress ring (slot_ring), which is also editable in the system editor; nothing else may use it."""
    assert tap_exception in (None, "ring"), tap_exception
    LAYOUT.append(dict(name=name, box=tuple(box), shape=shape, kind=kind, group=group or name, text=text, ambient_px=ambient_px, tap=tap,
                       tap_exception=tap_exception))


def _shape_of(it):
    bx, by, bw, bh = it["box"]
    if it["shape"] == "circle":
        return ("circle", bx + bw / 2, by + bh / 2, min(bw, bh) / 2)
    return ("box", bx, by, bw, bh)


def _ring_gap(ring, o):
    """Gap between an annulus around the dial centre (("ring", r_in, r_out), the angular extent is ignored: conservative) and another shape."""
    _, r_in, r_out = ring
    if o[0] == "ring":
        return max(o[1] - r_out, r_in - o[2])
    if o[0] == "circle":
        d = math.hypot(o[1] - C, o[2] - C)
        near, far = max(d - o[3], 0), d + o[3]
    else:
        _, bx, by, bw, bh = o
        near = math.hypot(max(bx - C, 0, C - (bx + bw)), max(by - C, 0, C - (by + bh)))
        far = max(math.hypot(px - C, py - C) for px in (bx, bx + bw) for py in (by, by + bh))
    if near > r_out:
        return near - r_out
    if far < r_in:
        return r_in - far
    return -1


def _gap(a, b):
    """Distance between two shapes (negative when they overlap)."""
    if a[0] == "ring":
        return _ring_gap(a, b)
    if b[0] == "ring":
        return _ring_gap(b, a)
    if a[0] == "circle" and b[0] == "circle":
        return math.hypot(a[1] - b[1], a[2] - b[2]) - a[3] - b[3]
    if a[0] == "circle" or b[0] == "circle":
        c, r = (a, b) if a[0] == "circle" else (b, a)
        _, rx, ry, rw, rh = r
        dx = max(rx - c[1], 0, c[1] - (rx + rw))
        dy = max(ry - c[2], 0, c[2] - (ry + rh))
        return math.hypot(dx, dy) - c[3]
    gx = max(b[1] - (a[1] + a[3]), a[1] - (b[1] + b[3]))
    gy = max(b[2] - (a[2] + a[4]), a[2] - (b[2] + b[4]))
    return max(gx, gy) if gx < 0 and gy < 0 else math.hypot(max(gx, 0), max(gy, 0))


def verify_layout(items=None):
    """Raises AssertionError listing every violation: content outside the 6 % margin (edge elements excepted), content in the tray
    band, gaps under MIN_GAP, overlapping tap areas, text wider than its box at the widest font, and an ambient estimate above 15 %.
    Returns the ambient fraction. Nothing is checked for a face that registered nothing."""
    items = LAYOUT if items is None else items
    errs = []
    for it in items:
        n, (bx, by, bw, bh) = it["name"], it["box"]
        if it["kind"] == "content":
            if it["shape"] == "circle":
                cx, cy, r = bx + bw / 2, by + bh / 2, min(bw, bh) / 2
                out = math.hypot(cx - C, cy - C) + r
            elif it["shape"] == "pill":
                r = min(bw, bh) / 2
                out = max(math.hypot(px - C, by + bh / 2 - C) for px in (bx + r, bx + bw - r)) + r
            else:
                out = max(math.hypot(px - C, py - C) for px in (bx, bx + bw) for py in (by, by + bh))
            if out > MARGIN_R + 0.5:
                errs.append(f"{n} reaches {out:.0f} px from the centre (limit {MARGIN_R:.0f}: 6 % margin)")
            if by + bh > TRAY_Y and bx < TRAY_X[1] and bx + bw > TRAY_X[0]:
                errs.append(f"{n} reaches into the tray band (bottom {by + bh:.0f} > {TRAY_Y})")
        if it["text"]:
            specs = it["text"] if isinstance(it["text"][0], tuple) else [it["text"]]
            for spec in specs:
                s, size, avail = spec[:3]
                unit = spec[3] if len(spec) > 3 else None
                autosize = spec[4] if len(spec) > 4 else False
                px = type_of(size)[0]
                need = len(s) * px * EM_WIDEST
                if unit and unit[0]:
                    need += UNIT_GAP + len(unit[0]) * type_of(unit[1])[0] * EM_WIDEST
                if autosize and need > avail:  # the text shrinks to fit: judged at the size it ends up with
                    px = px * avail / need
                    need = avail
                if px < TYPE_MIN_PX - 0.5:
                    errs.append(f"{n} text '{s}' is {px:.0f} px after shrinking to fit {avail:.0f} px (minimum {TYPE_MIN_PX})"
                                if autosize else f"{n} text is {px} px (minimum {TYPE_MIN_PX})")
                if need > avail + 0.5:
                    label = f"{s} {unit[0]}" if unit and unit[0] else s
                    errs.append(f"{n} text '{label}' needs {need:.0f} px at the widest font, only {avail:.0f} available")
    content = [it for it in items if it["kind"] == "content"]
    for i, a in enumerate(content):
        for b in content[i + 1:]:
            if a["group"] == b["group"]:
                continue
            g = _gap(_shape_of(a), _shape_of(b))
            if g < MIN_GAP:
                errs.append(f"{a['name']} and {b['name']} are {g:.0f} px apart (minimum {MIN_GAP})")
    taps = [it for it in items if it["tap"]]
    for it in taps:
        t = it["tap"]
        if it["tap_exception"]:
            continue
        w_, h_ = (2 * t[3], 2 * t[3]) if t[0] == "circle" else ((t[3], t[4]) if t[0] == "box" else (t[2] - t[1], t[2] - t[1]))
        if min(w_, h_) < TAP_MIN - 0.5:
            errs.append(f"tap area of {it['name']} is {min(w_, h_):.0f} px thick (minimum {TAP_MIN}; a progress ring may pass tap_exception=\"ring\")")
    for i, a in enumerate(taps):
        for b in taps[i + 1:]:
            if a["group"] != b["group"] and _gap(a["tap"], b["tap"]) < 0:
                errs.append(f"tap areas of {a['name']} and {b['name']} overlap (each is at least {TAP_MIN} px)")
    amb = sum(it["ambient_px"] for it in items) / DIAL_AREA
    if items and amb > AMBIENT_MAX:
        errs.append(f"ambient estimate {amb * 100:.1f} % of the dial lit (maximum {AMBIENT_MAX * 100:.0f} %)")
    assert not errs, f"layout check failed for {FACE['name']}:\n  " + "\n  ".join(errs)
    return amb


# ---- Value colour, circular text, icons ------------------------------------------------------------------------------------
def value_colours(x, status, emit):
    """emit(colour) draws a value. With [status] (the Status provider, RANGED_VALUE 0..5) the colour is a level colour for the alarm
    levels 1..4 only and the time colour for anything else: level colours mean alarm, never decoration."""
    if not status:
        emit(T("time"))
        return

    def condition():
        x.open("<Condition>")
        x.open("<Expressions>")
        for code in (1, 2, 3, 4):
            x.add(f'<Expression name="l{code}"><![CDATA[{LEVEL_RANGE} && {V} > {code - 0.5} && {V} < {code + 0.5}]]></Expression>')
        x.close("Expressions")
        for code in (1, 2, 3, 4):
            x.open(f'<Compare expression="l{code}">')
            emit(LEVEL_COLOURS[code])
            x.close("Compare")
        x.open("<Default>")
        emit(T("time"))
        x.close("Default")
        x.close("Condition")
    font_wrap(x, condition)


def circular_text(x, name, radius, a0, a1, expr_template, size, colour, weight=None, direction="CLOCKWISE", ambient_alpha=200):
    """Text along the bezel (PartText + TextCircular) on the circle of [radius] between the angles [a0] and [a1] (degrees clockwise
    from 12), in the user's font. direction CLOCKWISE reads along the top, COUNTER_CLOCKWISE along the bottom."""
    fmt, params = expr_template
    px, weight = type_of(size, weight)

    def one(fid):
        family, wt = font_attrs(fid, px, weight)
        x.open(f'<PartText name="{name}" x="0" y="0" width="{W}" height="{W}">')
        x.open(f'<TextCircular centerX="{f(C)}" centerY="{f(C)}" width="{f(2 * radius)}" height="{f(2 * radius)}" startAngle="{f(a0)}" '
               f'endAngle="{f(a1)}" direction="{direction}" align="CENTER" ellipsis="TRUE">')
        x.open(font(px, colour, wt, family) + ">")
        x.add(template(fmt, params))
        x.close("Font")
        x.close("TextCircular")
        x.add(ambient_variant(ambient_alpha))
        x.close("PartText")
    if CURRENT_FONT[0] is not None:
        one(CURRENT_FONT[0])
    else:
        font_switch(x, one)


def _icon(x, ctype, bx, by, size, tint="accent"):
    """A complication icon of [size] px at (bx, by): monochrome images take the theme colour, small images keep theirs (no ambient)."""
    res = f"[COMPLICATION.{ctype}]"
    tint_attr = f' tintColor="{T(tint)}"' if ctype == "MONOCHROMATIC_IMAGE" else ""
    x.open(f'<PartImage name="icon" x="{round(bx)}" y="{round(by)}" width="{round(size)}" height="{round(size)}"{tint_attr}>')
    x.add(f'<Image resource="{res}"/>')
    x.add(ambient_variant(200 if ctype == "MONOCHROMATIC_IMAGE" else 0))
    x.close("PartImage")


def _ring(x, ox, oy, d, frac, inset=4, width=RING_W, name="ring"):
    """A round-capped progress ring on an outline-variant track, inside the circle of diameter [d] at (ox, oy): starts at 12 o'clock,
    clockwise, [frac] is a WFF expression 0..1. Hidden in ambient mode."""
    r = d / 2 - inset - width / 2
    cx = d / 2
    part_draw(x, f"{name}_track", lambda: x.add(
        f'<Ellipse x="{f(cx - r)}" y="{f(cx - r)}" width="{f(2 * r)}" height="{f(2 * r)}">'
        f'<Stroke color="{T("minute_tick")}" thickness="{width}" cap="ROUND"/></Ellipse>'), ambient_alpha=0, box=(ox, oy, d, d))
    part_draw(x, f"{name}_value", lambda: x.add(
        f'<Arc centerX="{f(cx)}" centerY="{f(cx)}" width="{f(2 * r)}" height="{f(2 * r)}" startAngle="0" endAngle="1">'
        f'<Stroke color="{T("accent")}" thickness="{width}" cap="ROUND"/>'
        f'<Transform target="endAngle" value="1 + 358.5 * clamp({frac}, 0, 1)"/></Arc>'), ambient_alpha=0, box=(ox, oy, d, d))


def _container(x, ox, oy, w, h, radius=None, circle=False):
    """The complication container (fill, interactive only) and its ambient hairline outline."""
    def shape(paint):
        if circle:
            return f'<Ellipse x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}">{paint}</Ellipse>'
        r = radius if radius is not None else h / 2
        return f'<RoundRectangle x="1" y="1" width="{f(w - 2)}" height="{f(h - 2)}" cornerRadiusX="{f(r)}" cornerRadiusY="{f(r)}">{paint}</RoundRectangle>'
    part_draw(x, "container", lambda: x.add(shape(f'<Fill color="{T("minute_tick")}"/>')), ambient_alpha=0, box=(ox, oy, w, h),
              alpha=CONTAINER_ALPHA)
    part_draw(x, "outline", lambda: x.add(shape(f'<Stroke color="{T("hour_tick")}" thickness="{HAIRLINE_W}"/>')), ambient_alpha=HAIRLINE_AMB,
              box=(ox, oy, w, h), alpha=0)


def _photo(x, bx, by, size):
    x.open(f'<PartImage name="photo" x="{round(bx)}" y="{round(by)}" width="{round(size)}" height="{round(size)}">')
    x.add('<Image resource="[COMPLICATION.PHOTO_IMAGE]"/>')
    x.add('<Variant mode="AMBIENT" target="alpha" value="0"/>')
    x.close("PartImage")


def _chord(r_inner, dy):
    """Width of the circle of radius [r_inner] at distance [dy] from its centre."""
    return 2 * math.sqrt(max(r_inner * r_inner - dy * dy, 0))


# ---- What FieldTick's providers send ---------------------------------------------------------------------------------------
# SHORT_TEXT and RANGED_VALUE / GOAL_PROGRESS carry the value in TEXT and the unit (or a title) in TITLE: dose rate "0.420" + "µSv/h"
# (or the age "8m" / "offline" while stale), cumulative dose "0.840" + "µSv" (or "8h µSv" for an old value, the unit rides along),
# status: the alarm word in TEXT and NO title while an alarm is up, else the state ("REC", "82%", "8m") in TEXT and "Status" in
# TITLE. LONG_TEXT has the whole sentence ("0.124 µSv/h · Normal") in TEXT and a title ("×1.4 background"). The TEXT never contains
# the unit, so a slot always draws TITLE next to or under the value (slot_pill, slot_circular, slot_edge_arc "value_title").
# TITLE can be empty (any other provider, a status alarm word): an empty text draws nothing, so the slot treatments stay valid.
UNIT_SAMPLES = {"rate": "µSv/h", "dose": "µSv", "status": "Status", "steps": "Steps", "battery": "Bat"}   # the longest title a kind sends (layout checker and inline split)
UNIT_SAMPLE_DEFAULT = "µSv/h"
# The longest alarm words (en, cs, sk) a status slot must hold; "Nebezpečenstvo" is the longest of the set. A status slot draws the
# word in the "label" role and auto-sizes (down to TYPE_MIN_PX), so it is judged at that size.
STATUS_WORDS = ("Nebezpečenstvo", "Nebezpečí", "Upozornenie", "Varovanie", "Warning", "offline")
STATUS_SAMPLE = max(STATUS_WORDS, key=len)
GLYPH_EM = 0.56              # average glyph advance (em) of the proportional fonts: places the inline title (the checker uses EM_WIDEST)


SAMPLES = {"rate": "0.420", "dose": "0.840"}   # the longest value text of a kind (three significant digits)


def _value_sample(kind, status, sample):
    """The text the layout checker judges: [sample], by default the longest value of the [kind] ("0.420", "0.840", "12,345") or for a status
    slot the longest alarm word."""
    if sample is not None:
        return sample
    return STATUS_SAMPLE if status else SAMPLES.get(kind, "12,345")


# ---- Circular ----------------------------------------------------------------------------------------------------------------
def slot_circular(x, sid, name, display, box, kind, ring=True, icon=False, types=ALL_TYPES, status=None, sample=None, group=None,
                  primary_type=None, title=True):
    """A circular complication: a filled container circle, the value (role "title") centred with the title / unit ([COMPLICATION.TITLE],
    role "label", label colour) UNDER it when [title] (the unit of a dose rate or dose, "Status"; an empty title draws nothing), a monochrome
    icon above the value when [icon], and for RANGED_VALUE / GOAL_PROGRESS a round-capped progress ring (RING_W px, accent on an
    outline-variant track) when [ring]. Images fill the circle; a status slot (kind "status") shows the alarm word in the "label" role, auto-sized,
    in the level colour only for real alarms, and has no ring. [box] = (x, y, d, d) of the visible circle (d >= 72); the tap area is at least
    TAP_MIN px. [sample] is the longest value text, registered with the layout checker (a status slot is judged with the longest alarm word)."""
    bx, by, bw, bh = box
    d = round(min(bw, bh))
    assert d >= 72, f"{name}: a circular complication is at least 72 px"
    prov, ptype, fb = KINDS[kind]
    status = (kind == "status") if status is None else status
    tx, ty, tw, th = _expand_box((bx, by, d, d))
    ox, oy = bx - tx, by - ty  # the visual circle inside the tap box
    has_ring = ring and not status
    r_in = d / 2 - (4 + RING_W + 3 if has_ring else 6)
    vrole = "label" if status else "title"
    vh = round(type_of(vrole)[0] * 1.25)          # value line height
    lh = 24                                       # title line height (label role)
    # With an icon the TITLE shares the icon row: the guidance for SHORT_TEXT / RANGED_VALUE is "show only one of icon or short title"
    # (WFF complication reference), and a provider sends one of them (battery: icon; steps: title "Steps"), so whichever exists is drawn.
    shared = bool(icon and title)
    show_title = bool(title)
    ih = round(d * (0.22 if shared else 0.26)) if icon else 0
    block = (ih + 4 if icon else 0) + vh + ((lh - 6) if show_title and not icon else 0)
    top = (d - block) / 2 + (1 if show_title and not icon else 0) + (4 if shared else 0)
    icon_y = top
    val_y = top + (ih + 4 if icon else 0)
    title_y = (icon_y + (ih - lh) / 2) if shared else val_y + vh - 6
    avail = _chord(r_in, abs(val_y + vh / 2 - d / 2) + 0.36 * type_of(vrole)[0])   # the chord at the far edge of the glyphs
    tw_ = _chord(r_in, abs(title_y + lh / 2 - d / 2) + 0.36 * type_of("label")[0]) if show_title else 0
    vw_, tw_ = round(avail), round(tw_)
    sample = _value_sample(kind, status, sample)
    unit = UNIT_SAMPLES.get(kind, UNIT_SAMPLE_DEFAULT)
    specs = [(sample, vrole, avail, None, bool(status))]
    if show_title:
        specs.append((unit, "label", tw_, None, True))
    layout_add(name, (bx, by, d, d), "circle", group=group, text=specs,
               ambient_px=math.pi * d * HAIRLINE_W * HAIRLINE_AMB / 255 + amb_text_px(sample, vrole),
               tap=("circle", bx + d / 2, by + d / 2, max(d, TAP_MIN) / 2))

    def body_for(t):
        def body():
            _container(x, ox, oy, d, d, circle=True)
            if t == "PHOTO_IMAGE":
                side = d * 0.70
                _photo(x, ox + (d - side) / 2, oy + (d - side) / 2, side)
            elif t in IMAGE_TYPES:
                size = d * 0.52
                _icon(x, t, ox + (d - size) / 2, oy + (d - size) / 2, size)
            elif t == "LONG_TEXT":
                value_colours(x, False, lambda c: text_part(x, "value", ox + 10, oy + d / 2 - 16, d - 20, 32, ("%s", ["[COMPLICATION.TEXT]"]),
                                                            "label", c, c, autosize=True))
            else:
                if has_ring and t in RING_TYPES:
                    _ring(x, ox, oy, d, GFRACTION if t == "GOAL_PROGRESS" else FRACTION)
                if icon:
                    _icon(x, "MONOCHROMATIC_IMAGE", ox + d / 2 - ih / 2, oy + icon_y, ih)
                if show_title:
                    text_part(x, "title", ox + (d - tw_) / 2, oy + title_y, tw_, lh, ("%s", ["[COMPLICATION.TITLE]"]), "label", T("label"), None,
                              ambient_alpha=LABEL_ALPHA_AMB, autosize=True)
                value_colours(x, status and t == "RANGED_VALUE",
                              lambda c: text_part(x, "value", ox + (d - vw_) / 2, oy + val_y, vw_, vh, ("%s", ["[COMPLICATION.TEXT]"]), vrole, c, c,
                                                  ambient_alpha=230, autosize=True))
        return body
    slot(x, sid, name, display, (tx, ty, tw, th), list(types), prov, primary_type or ptype, body_for,
         shape=oval(tw, th), fallback=fb)


# ---- Pill --------------------------------------------------------------------------------------------------------------------
PILL_PAD = 12
PILL_TITLE_MODES = ("inline", "above", "none")


def slot_pill(x, sid, name, display, box, kind, icon=False, lines=1, types=ALL_TYPES, status=None, sample=None, group=None,
              primary_type=None, title=None, value_role="title", unit_sample=None):
    """A fully rounded complication (radius = height / 2, PILL_PAD px inner padding): the value ([value_role], "title" by default or
    "numerals_l" for a hero pill, time colour) with a monochrome icon at the left when [icon]. The title / unit ([COMPLICATION.TITLE],
    "label" role, label colour) is chosen by [title]: "inline" = small, behind the value on one line (the value right-aligned, the unit left-aligned
    at a fixed split, so "0.420 µSv/h" keeps its look), "above" = a second line above the value (height fits both), "none". None (the default)
    = "above" when [lines]==2 (for status data also: the alarm word has no title and keeps the whole width; "none" when the pill is
    lower than the two lines need), else "inline" if the widest sample plus [unit_sample] (default by kind: "µSv/h", "µSv", "Status") fits at the
    widest font, else "above" (the generator fails if the pill is too small for either: "none" must be asked for, units are never dropped silently). An empty TITLE draws nothing (the inline value then sits a little to the left
    of the centre). A status slot draws the alarm word in the "label" role, auto-sized, and is judged with the longest alarm word.
    Images are centred, LONG_TEXT shows its text in the "label" role. The tap area is at least TAP_MIN px high and wide. [box] = (x, y, w, h)."""
    bx, by, bw, bh = box
    bw, bh = round(bw), round(bh)
    assert bh >= 56, f"{name}: a pill is at least 56 px high"
    prov, ptype, fb = KINDS[kind]
    status = (kind == "status") if status is None else status
    tx, ty, tw, th = _expand_box((bx, by, bw, bh))
    ox, oy = bx - tx, by - ty
    isz = bh - 2 * PILL_PAD
    left = PILL_PAD + (isz + 8 if icon else 0)
    vw = bw - left - PILL_PAD
    vrole = "label" if status else value_role
    vpx = type_of(vrole)[0]
    lpx = type_of("label")[0]
    vh = round(vpx * 1.25)
    above_block = 24 + vh - 6                     # title line over the value line
    unit = unit_sample if unit_sample is not None else UNIT_SAMPLES.get(kind, UNIT_SAMPLE_DEFAULT)
    sample = _value_sample(kind, status, sample)
    inline_need = len(sample) * vpx * EM_WIDEST + UNIT_GAP + len(unit) * lpx * EM_WIDEST
    if lines == 2:
        assert title in (None, "above"), f"{name}: lines=2 means the title above the value"
    if status and title is None and lines != 2:   # the alarm word has no title and needs the whole width: the title goes above or nowhere
        title = "above" if bh >= above_block + 16 else "none"
    mode = title or ("above" if lines == 2 else ("inline" if inline_need <= vw else "above"))
    assert mode in PILL_TITLE_MODES, f"{name}: title must be one of {PILL_TITLE_MODES}"
    if title is None and lines != 2 and inline_need > vw and bh < above_block + 16:
        raise AssertionError(f"{name}: value and unit do not fit this pill ({inline_need:.0f} px needed inline, {vw} available, {bh} px high for the "
                             f"title above): make it wider or higher, or pass title=\"none\" to drop the unit on purpose (a radiation value needs its unit)")
    if mode == "above":
        assert bh >= above_block + 16, f"{name}: a pill with the title above the value is at least {above_block + 16} px high (this one is {bh})"
    above_top = (bh - above_block) / 2
    vy = (above_top + 24 - 6) if mode == "above" else (bh - vh) / 2
    specs = [(sample, vrole, vw, (unit, "label") if mode == "inline" else None, bool(status))]
    if mode == "above":
        specs.append((unit, "label", vw))
    layout_add(name, (bx, by, bw, bh), "pill", group=group, text=specs,
               ambient_px=2 * (bw + bh) * HAIRLINE_W * HAIRLINE_AMB / 255 + amb_text_px(sample, vrole),
               tap=("box", tx, ty, tw, th))
    # Inline split: the pair (value, gap, unit) is centred in the text area by average glyph widths; the value box ends at the split.
    wv, wu = len(sample) * vpx * GLYPH_EM, len(unit) * lpx * GLYPH_EM
    start = left + max((vw - (wv + UNIT_GAP + wu)) / 2, 0)
    split = min(max(start + wv, left + vpx), left + vw - wu - UNIT_GAP) if mode == "inline" else 0
    align = "CENTER" if not icon else "START"

    def body_for(t):
        def body():
            _container(x, ox, oy, bw, bh)
            if t == "PHOTO_IMAGE":
                _photo(x, ox + (bw - isz) / 2, oy + PILL_PAD, isz)
            elif t in IMAGE_TYPES:
                _icon(x, t, ox + (bw - isz) / 2, oy + PILL_PAD, isz)
            elif t == "LONG_TEXT":
                if mode == "above":
                    text_part(x, "title", ox + PILL_PAD, oy + above_top, bw - 2 * PILL_PAD, 24, ("%s", ["[COMPLICATION.TITLE]"]), "label", T("label"),
                              None, ambient_alpha=LABEL_ALPHA_AMB, autosize=True)
                value_colours(x, False, lambda c: text_part(x, "value", ox + PILL_PAD, oy + (bh - 28) / 2 + (12 if mode == "above" else 0),
                                                            bw - 2 * PILL_PAD, 28, ("%s", ["[COMPLICATION.TEXT]"]), "label", c, c, autosize=True))
            else:
                if icon:
                    _icon(x, "MONOCHROMATIC_IMAGE", ox + PILL_PAD, oy + PILL_PAD, isz)
                colourful = status and t == "RANGED_VALUE"
                if mode == "above":
                    text_part(x, "title", ox + left, oy + above_top, vw, 24, ("%s", ["[COMPLICATION.TITLE]"]), "label", T("label"), None,
                              ambient_alpha=LABEL_ALPHA_AMB, align=align, autosize=True)
                    value_colours(x, colourful,
                                  lambda c: text_part(x, "value", ox + left, oy + vy, vw, vh, ("%s", ["[COMPLICATION.TEXT]"]), vrole, c, c,
                                                      ambient_alpha=230, align=align, autosize=True))
                elif mode == "inline":
                    uh = 26
                    uy = oy + bh / 2 + 0.36 * (vpx - lpx) - uh / 2     # the unit shares the baseline of the value
                    text_part(x, "title", ox + split + UNIT_GAP, uy, left + vw - split - UNIT_GAP, uh, ("%s", ["[COMPLICATION.TITLE]"]), "label",
                              T("label"), None, ambient_alpha=LABEL_ALPHA_AMB, align="START", autosize=True)
                    value_colours(x, colourful,
                                  lambda c: text_part(x, "value", ox + left, oy + vy, split - left, vh, ("%s", ["[COMPLICATION.TEXT]"]), vrole, c, c,
                                                      ambient_alpha=230, align="END", autosize=True))
                else:
                    value_colours(x, colourful,
                                  lambda c: text_part(x, "value", ox + left, oy + vy, vw, vh, ("%s", ["[COMPLICATION.TEXT]"]), vrole, c, c,
                                                      ambient_alpha=230, align=align, autosize=True))
        return body
    slot(x, sid, name, display, (tx, ty, tw, th), list(types), prov, primary_type or ptype, body_for,
         shape=rounded(tw, th, min(tw, th) / 2), fallback=fb)


# ---- Edge arc ----------------------------------------------------------------------------------------------------------------
ARC_TEXT_H = 9               # px: half the ink height of the arc role (22 px): TextCircular centres the glyphs on its radius, so the ink spans radius +- this (measured on the emulator)
RIM_GAP = 6                  # px between the text band and the rim gauge


def tray_sector(radius):
    """Half-angle (degrees around 6 o'clock) of the bottom tray band (x TRAY_X, y > TRAY_Y) on the circle of [radius]."""
    half_x = (TRAY_X[1] - TRAY_X[0]) / 2
    return math.degrees(min(math.asin(min(half_x / radius, 1)), math.acos(min((TRAY_Y - C) / radius, 1))))


def avoid_tray_angles(a0, a1, radius):
    """Clips the arc a0..a1 (degrees clockwise from 12) so that it does not enter the tray sector around 6 o'clock: the longer of the two
    remaining parts is kept (the text is centred in it, so it gets shorter, not moved). An arc clear of the sector is returned unchanged."""
    half = tray_sector(radius)
    lo, hi = 180 - half, 180 + half
    if a1 <= lo or a0 >= hi:
        return a0, a1
    left, right = (a0, min(a1, lo)), (max(a0, hi), a1)
    return left if left[1] - left[0] >= right[1] - right[0] else right


def slot_edge_arc(x, sid, name, display, a0, a1, kind, radius=196, show=None, rim=True, bottom=False, types=ALL_TYPES, status=None,
                  sample=None, group=None, primary_type=None, rim_radius=None, avoid_tray=False):
    """A complication that hugs the bezel: its text is a TextCircular on the circle of [radius] between the angles [a0] and [a1]
    (degrees clockwise from 12; [bottom]=True reads left to right along the lower half). [show]: "value_title" = "value unit" in one line
    (the TEXT and the TITLE, time colour, role "arc"; the default, except for status data, which has no unit), "value" = the TEXT only,
    "label" = the TITLE in the label colour. RANGED_VALUE / GOAL_PROGRESS also draw a thin (RIM_W px) gauge along the same angles when [rim]
    (round caps, accent on an outline-variant track) at [rim_radius]: by default INSIDE the text band (the glyphs are centred on [radius] and span about 9 px either way, so the rim is RIM_GAP px inside them: radius - 17), which keeps it clear of the tick zone
    (ticks reach the bezel; pass rim_radius=C - RIM_W / 2 - 1 only on a face without ticks on that side). [avoid_tray]=True clips the arc
    so that the text stays out of the bottom tray band (x TRAY_X, y > TRAY_Y; see avoid_tray_angles). Small images appear at the middle of the arc. The tap area is the arc band,
    TAP_MIN px thick."""
    prov, ptype, fb = KINDS[kind]
    status = (kind == "status") if status is None else status
    show = show or ("value" if status else "value_title")
    assert show in ("value", "label", "value_title"), show
    if avoid_tray:
        a0, a1 = avoid_tray_angles(a0, a1, radius)
    arc_len = math.radians(abs(a1 - a0)) * radius
    if sample is None:   # the longest text of the kind, with its unit for "value_title"
        sample = _value_sample(kind, status, None)
        if show == "value_title" and not status:
            sample += " " + UNIT_SAMPLES.get(kind, UNIT_SAMPLE_DEFAULT)
    layout_add(name, (C - 225, C - 225, W, W), "box", kind="edge", group=group or name, text=(sample, "arc", arc_len),
               ambient_px=amb_text_px(sample, "arc"))
    direction = "COUNTER_CLOCKWISE" if bottom else "CLOCKWISE"
    if rim_radius is None:
        rim_radius = radius - ARC_TEXT_H - RIM_GAP - RIM_W / 2
    rim_r = rim_radius

    def body_for(t):
        def body():
            mid = (a0 + a1) / 2
            if t == "PHOTO_IMAGE":
                return
            if t in IMAGE_TYPES:
                px, py = polar(radius - 8, mid)
                _icon(x, t, px - 16, py - 16, 32)
                return
            if rim and t in RING_TYPES and not status:
                frac = GFRACTION if t == "GOAL_PROGRESS" else FRACTION
                part_draw(x, "rim_track", lambda: x.add(
                    f'<Arc centerX="{f(C)}" centerY="{f(C)}" width="{f(2 * rim_r)}" height="{f(2 * rim_r)}" startAngle="{f(a0)}" endAngle="{f(a1)}">'
                    f'<Stroke color="{T("minute_tick")}" thickness="{RIM_W}" cap="ROUND"/></Arc>'), ambient_alpha=0)
                part_draw(x, "rim_value", lambda: x.add(
                    f'<Arc centerX="{f(C)}" centerY="{f(C)}" width="{f(2 * rim_r)}" height="{f(2 * rim_r)}" startAngle="{f(a0)}" endAngle="{f(a0 + 1)}">'
                    f'<Stroke color="{T("accent")}" thickness="{RIM_W}" cap="ROUND"/>'
                    f'<Transform target="endAngle" value="{f(a0)} + 1 + {f(a1 - a0 - 1)} * clamp({frac}, 0, 1)"/></Arc>'), ambient_alpha=0)
            start, end = (a1, a0) if bottom else (a0, a1)
            if show == "label":
                circular_text(x, "arc_text", radius, start, end, ("%s", ["[COMPLICATION.TITLE]"]), "arc", T("label"), direction=direction,
                              ambient_alpha=LABEL_ALPHA_AMB)
            else:
                tpl = ("%s %s", ["[COMPLICATION.TEXT]", "[COMPLICATION.TITLE]"]) if show == "value_title" else ("%s", ["[COMPLICATION.TEXT]"])
                value_colours(x, status and t == "RANGED_VALUE",
                              lambda c: circular_text(x, "arc_text", radius, start, end, tpl, "arc", c, direction=direction))
        return body
    shape = (f'<BoundingArc centerX="{f(C)}" centerY="{f(C)}" width="{W}" height="{W}" thickness="{TAP_MIN}" '
             f'startAngle="{f(a0)}" endAngle="{f(a1)}"/>')
    slot(x, sid, name, display, (0, 0, W, W), list(types), prov, primary_type or ptype, body_for, shape=shape, fallback=fb)


# ---- Ring --------------------------------------------------------------------------------------------------------------------
RING_START, RING_SWEEP = 228, 264   # open at the bottom, 7:30 to 4:30 clockwise: the ends stay above the tray band
RING_FALLBACK = {"rate": ("WATCH_BATTERY", "RANGED_VALUE"), "dose": ("STEP_COUNT", "RANGED_VALUE")}


def slot_ring(x, sid, name, display, radius, kind, width=RING_W, a0=RING_START, sweep=RING_SWEEP, title=False, colour_slot="accent",
              group=None):
    """A concentric progress ring as a slot (RANGED_VALUE and GOAL_PROGRESS only): an outline-variant track and the lit value arc, both
    with round caps and [width] px thick (RING_W = 5 by default: thin), on the circle of [radius] starting at [a0] degrees (clockwise from 12)
    and sweeping [sweep] degrees. In ambient mode the ring becomes a 1.5 px hairline arc of the value. [title]=True writes the TITLE (the unit)
    along the top of the ring (328..392 degrees), inside it, in the "label" role; the BoundingArc (and so the tap band) then grows to hold the text, because the system clips the drawing to it. The Watch Face Format clips the complication tap area to the BoundingArc, which
    must wrap the drawn ring: its outer diameter is the ring's plus one pixel and its thickness is the stroke plus three, so the whole stroke
    (round caps included) is inside the bounds. The slot covers the whole canvas, so the system editor can still select a ring that is
    thinner than the tap target: the layout checker accepts that as tap_exception="ring" (the tap area is registered as the ring band).
    [kind] picks the default provider (FieldTick rate / dose, or any KINDS key; the system fallback is a ranged watch battery or step count)."""
    prov, ptype, fb = KINDS[kind]
    assert width >= 2, name
    fallback = RING_FALLBACK.get(kind, ("WATCH_BATTERY", "RANGED_VALUE"))
    end_angle = a0 + sweep
    outer = int(round(radius + width / 2)) + 1
    thick = int(math.ceil(width)) + 3
    r_text = radius - width / 2 - 4 - ARC_TEXT_H
    if title:   # the system clips a complication to its BoundingArc: the band must also hold the title text inside the ring
        thick = max(thick, outer - (int(r_text - ARC_TEXT_H) - 2))
    shape = (f'<BoundingArc centerX="{int(C)}" centerY="{int(C)}" width="{2 * outer}" height="{2 * outer}" thickness="{thick}" '
             f'startAngle="{f(a0)}" endAngle="{f(end_angle)}"/>')
    layout_add(name, (C - outer, C - outer, 2 * outer, 2 * outer), "circle", kind="edge", group=group or name,
               text=(UNIT_SAMPLES.get(kind, UNIT_SAMPLE_DEFAULT), "label", math.radians(64) * (radius - width / 2 - ARC_TEXT_H - 4)) if title else None,
               ambient_px=amb_stroke_px(math.radians(sweep) * radius, 1.5),
               tap=("ring", outer - thick, outer), tap_exception="ring")

    def arc(stroke, thickness, cap="ROUND", transform=None, name_=None, end=None):
        tr = f'<Transform target="endAngle" value="{transform}"/>' if transform else ""
        return (f'<Arc centerX="{int(C)}" centerY="{int(C)}" width="{f(2 * radius)}" height="{f(2 * radius)}" startAngle="{f(a0)}" '
                f'endAngle="{f(end if end is not None else end_angle)}"><Stroke color="{stroke}" thickness="{f(thickness)}" cap="{cap}"/>{tr}</Arc>')

    def body_for(t):
        frac = GFRACTION if t == "GOAL_PROGRESS" else FRACTION
        lit_end = f"{f(a0)} + 1 + {f(sweep - 1)} * clamp({frac}, 0, 1)"

        def body():
            part_draw(x, "ring_track", lambda: x.add(arc(T("minute_tick"), width - 1 if width > 3 else width)), alpha=150, ambient_alpha=0)
            part_draw(x, "ring_lit", lambda: x.add(arc(T(colour_slot), width, transform=lit_end, end=a0 + 1)), ambient_alpha=0)
            part_draw(x, "ring_hair", lambda: x.add(arc(T("label"), 1.5, transform=lit_end, end=a0 + 1)), alpha=0, ambient_alpha=255)
            if title:
                circular_text(x, "ring_title", r_text, 328, 392, ("%s", ["[COMPLICATION.TITLE]"]), "arc", T("label"),
                              ambient_alpha=LABEL_ALPHA_AMB)
        return body
    slot(x, sid, name, display, (0, 0, W, W), list(RING_TYPES), prov, "RANGED_VALUE", body_for, shape=shape, fallback=fallback)


# ---- Alarm badge -------------------------------------------------------------------------------------------------------------
def alarm_badge(x, sid, cx, cy, size=42, filled=True, group=None, blink=False):
    """The alarm badge slot: a warning triangle in the level colour with a dark exclamation mark while any alarm level 1..4 is up (default
    provider: FieldTick Status); [filled]=False draws an outline triangle instead. Any other provider shows its own icon or short text,
    an empty slot shows nothing. The visual is [size] px (at least 36) centred on ([cx], [cy]); the slot, and so the tap area, is expanded to
    TAP_MIN px square around it. Accepts every complication type. [blink]=True makes the triangle pulse once a second while the alarm is up
    (interactive only: a static, dimmer triangle stays in ambient mode)."""
    assert size >= 36, "an alarm badge is at least 36 px"
    bw = bh = round(size)
    bx, by = round(cx - bw / 2), round(cy - bh / 2)
    tx, ty, tw, th = _expand_box((bx, by, bw, bh))
    ox, oy = bx - tx, by - ty
    layout_add("alarm_badge", (bx, by, bw, bh), "circle", group=group, ambient_px=bw * bh * 0.35 * 150 / 255,
               tap=("box", tx, ty, tw, th))

    def short_text():
        text_part(x, "value", 0, (th - 28) / 2, tw, 28, ("%s", ["[COMPLICATION.TEXT]"]), "label", T("label"), LABEL_AMB, autosize=True)

    def triangle():
        def emit(colour):
            def shapes():
                t, b, m = 3, bh - 4, bw / 2
                if filled:
                    rows = 26
                    for i in range(rows + 1):
                        y = t + (b - t) * i / rows
                        hw = (bw / 2 - 3) * i / rows
                        line(x, m - hw, y, m + hw, y, colour, 2.2, "BUTT")
                    ink = "#000000"
                else:
                    l, r = 3, bw - 3
                    for a, c in (((m, t), (r, b)), ((r, b), (l, b)), ((l, b), (m, t))):
                        line(x, a[0], a[1], c[0], c[1], colour, 4)
                    ink = colour
                line(x, m, bh * 0.42, m, bh * 0.66, ink, 4, "ROUND")
                x.add(f'<Ellipse x="{f(m - 2.4)}" y="{f(bh * 0.74)}" width="4.8" height="4.8"><Fill color="{ink}"/></Ellipse>')
            if blink:
                part_draw(x, "badge", shapes, ambient_alpha=0, box=(ox, oy, bw, bh), blink=True)
                part_draw(x, "badge_ambient", shapes, alpha=0, ambient_alpha=150, box=(ox, oy, bw, bh))
            else:
                part_draw(x, "badge", shapes, ambient_alpha=150, box=(ox, oy, bw, bh))
        x.open("<Condition>")
        x.open("<Expressions>")
        x.add(f'<Expression name="lv"><![CDATA[{LEVEL_RANGE}]]></Expression>')
        x.close("Expressions")
        x.open('<Compare expression="lv">')
        _level_bands(x, emit)
        x.close("Compare")
        x.open("<Default>")
        short_text()
        x.close("Default")
        x.close("Condition")

    def body_for(t):
        if t == "RANGED_VALUE":
            return lambda: font_wrap(x, triangle)
        if t == "PHOTO_IMAGE":
            return photo(x, tw, th)
        if t in IMAGE_TYPES:
            return lambda: image_part(x, t, tw, th, 34)
        return short_text
    slot(x, sid, "badge", "slot_badge", (tx, ty, tw, th), CHIP_TYPES, P_STATUS, "RANGED_VALUE", body_for, shape=rounded(tw, th, min(tw, th) / 2))


# ---- Two-tone hands ----------------------------------------------------------------------------------------------------------
def analog_hands_two_tone(x, hour_body, minute_body, hour_tip, minute_tip, hour_len=198, minute_len=306, hour_w=22, minute_w=16,
                          tip_slot="accent", second_resource=None, second_w=6, second_len=400, cap=True, styles=None):
    """Analog hands in two tones: a BODY layer in the time colour ("hand") and a TIP layer in the accent on top of it, each a PNG of the
    same size and position (the tip layer is transparent except for the painted tip). [hour_body], [minute_body], [hour_tip], [minute_tip]
    are resource names in the flavour's drawable dir. [styles] = None draws one hand set; a list of (style id, hour width, minute width)
    (HAND_STYLES) wraps the sets in the `hands` ListConfiguration (hands_configuration() in the face's configurations) and the names contain
    "{style}" (e.g. "hour_body_{style}"). The optional seconds hand ([second_resource], accent, hidden in ambient) sits above the tips, and
    a centre cap (time colour, black dot) on top. In ambient mode body and tip both take HAND_AMB (a single colour, outlines in the shape of
    the PNG). Two AnalogClock elements (body, tips) in a Group: one element per ListOption."""
    def layer(hour, minute, colour, hw, mw, with_seconds):
        x.open(f'<AnalogClock x="0" y="0" width="{W}" height="{W}">')
        x.open(f'<HourHand resource="{hour}" x="{int(C - hw / 2)}" y="{int(C - hour_len / 2)}" width="{hw}" height="{hour_len}" pivotX="0.5" pivotY="0.5" tintColor="{colour}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("HourHand")
        x.open(f'<MinuteHand resource="{minute}" x="{int(C - mw / 2)}" y="{int(C - minute_len / 2)}" width="{mw}" height="{minute_len}" pivotX="0.5" pivotY="0.5" tintColor="{colour}">')
        x.add(f'<Variant mode="AMBIENT" target="tintColor" value="{HAND_AMB}"/>')
        x.close("MinuteHand")
        if with_seconds and second_resource:
            x.open(f'<SecondHand resource="{second_resource}" x="{int(C - second_w / 2)}" y="{int(C - second_len / 2)}" width="{second_w}" height="{second_len}" pivotX="0.5" pivotY="0.5" tintColor="{T("seconds")}">')
            x.add('<Variant mode="AMBIENT" target="alpha" value="0"/>')
            x.close("SecondHand")
        x.close("AnalogClock")

    def both(style, hw, mw):
        names = [n.replace("{style}", style or "") for n in (hour_body, minute_body, hour_tip, minute_tip)]
        x.open(f'<Group name="hands_{style or "set"}" x="0" y="0" width="{W}" height="{W}">')
        layer(names[0], names[1], T("hand"), hw, mw, False)
        layer(names[2], names[3], T(tip_slot), hw, mw, True)
        x.close("Group")
    if styles:
        x.open('<ListConfiguration id="hands">')
        for style, hw, mw in styles:
            x.open(f'<ListOption id="{style}">')
            both(style, hw, mw)
            x.close("ListOption")
        x.close("ListConfiguration")
    else:
        both(None, hour_w, minute_w)
    if cap:
        part_draw(x, "cap", lambda: (
            x.add(f'<Ellipse x="{int(C - 9)}" y="{int(C - 9)}" width="18" height="18"><Fill color="{T("hand")}"/></Ellipse>'),
            x.add(f'<Ellipse x="{int(C - 4)}" y="{int(C - 4)}" width="8" height="8"><Fill color="#000000"/></Ellipse>')))

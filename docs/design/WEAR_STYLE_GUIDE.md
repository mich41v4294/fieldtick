# FieldTick watch (Wear OS) style guide

The watch app (`:wear`), its tile, complications, notifications and the five watch faces (`:wear-watchface`: analog, digital, classic, minimal, tactical) follow the same
rules as the phone ([UI_STYLE_GUIDE.md](UI_STYLE_GUIDE.md)) with the differences below. The watch cannot use the phone's
Compose Material 3 components (`:core:designsystem`): it uses Wear Compose Material 3 (`androidx.wear.compose.material3`).
"Unified" therefore means **one token source, one thin component layer, tests that keep the copies in step**, not shared code.

## Token sources

| What | Source of truth | Who reads it | Kept in step by |
|---|---|---|---|
| Alarm level colours and the ink on them | `LevelPalette` (`:core:model`), variant `ON_BLACK` | `WatchPalette.level/ink`, Compose screens (`levelColor`, `onLevelColor`), tile, complications, notifications | `WatchLevelContrastTest`, `WatchPaletteTest` |
| Brand chrome (moss green on black) | `BrandDarkPalette` (`:core:model`) for the roles the phone shares; watch-only roles (dim accents, darker low surface) in `WatchPalette` | `brandColorScheme()`, tile `ColorScheme` | `BrandDarkPaletteTest` (phone dark scheme equals the table) |
| Neutrals and accents (ambient grey, rock blue, recording red, no-data grey) | `WatchPalette` | every watch surface | `WatchPaletteTest` (plain grey, 4.5:1 on black) |
| Watch-face colours | `wear-watchface/tools/gen_watchface.py` constants and the generated `watchface.xml` | the Wear OS watch-face runtime | `WatchFaceColoursTest` (level colours, ramp, dose arc, no-data; night themes low-blue with 4.5:1 text; configuration keys and strings of every face) |

Rules: no `Color.Gray`, `LightGray`, `DarkGray`, `White` or hex literal in a watch screen; add a named role to `WatchPalette`
(with a test if it is text or a level) instead. The watch is always black: there is no light variant and no dynamic colour
(the system tint made the pages look like another app). Colour is never the only carrier of meaning: a level always has a word
and an icon or shape too.

## Components (`wear/ui/components`)

| Component | Use for | Notes |
|---|---|---|
| `WearActionButton` | A button row in a list (Actions, Status): icon, label, optional second line | `WearActionTone.Tonal` default; `Attention` is the NOTICE level fill with its palette ink (permission prompts), never a hand-picked amber with black |
| `WearStatusCard` | A read-only row card (phone link, battery, alarm history) | one shape (`MaterialTheme.shapes.large`), `Regular` or `Quiet` container, one TalkBack node |
| `WearHaptics` (`rememberWearHaptics()`) | UI touch feedback | `toggle`, `select`, `confirm`, `reject`, `tick`; alarm, Geiger and locator vibrations are the safety path in `Haptics` and never go through it |
| `WearType` | Fixed-geometry heroes (alarm screen, big reading) | pinned autosize ranges, styles built from `MaterialTheme.typography`; sizes are tuned for 40 mm, change them with the screenshots |

Everything else is the stock Wear M3 component (`ScreenScaffold`, `TransformingLazyColumn`, `ListHeader`, `Button`, `EdgeButton`,
`SwitchButton`, `AlertDialog`, `SuccessConfirmationDialog`). Do not wrap a stock component unless two screens need the same
styling; do not build a card with `Box().background(...)` in a screen.

## Typography role table

| Role | Source |
|---|---|
| Page title, list headers | stock `ListHeader` |
| Row title, row value | `labelMedium`, `bodySmall` (`onSurfaceVariant`) |
| Dialog and empty-state text | `titleMedium`, `bodyMedium`, `bodySmall` |
| Live hero number | `WearType.heroAutoSize` (24 to 52 sp, 42 on small screens), Black weight |
| Alarm level name | `WearType.alarmTitle` + `alarmTitleAutoSize` (14 to 28 sp), Black weight |
| Alarm detail, hint, value | `WearType.alarmDetail` (15 sp), `alarmHint` (12 sp), `alarmValue` (17 sp), compact value autosizes 11 to 17 sp |
| Edge Acknowledge label | `WearType.alarmAction` (18 sp, Bold) |

System font scale is capped by `CapFontScale` on the pages with fixed geometry (alarm, live). The watch supports up to 1.3;
test 1.0, 1.3 and large display size on a round 192, 227 and 240 dp screen, normal and ambient.

## Ambient (always-on) and low-bit

Ambient text is `WatchPalette.ON_BLACK` (white) or `AMBIENT_SECONDARY`; hairlines, the idle ring and "no value" are `AMBIENT_DIM`;
the gauge track is `AMBIENT_TRACK`. All are plain grey so low-bit and burn-in displays get no tinted pixels. Large text is
outlined (`drawStyle = Stroke`) instead of filled. Content shifts a few dp per ambient update (`burnInShift`). Ambient content
refreshes about once a minute: nothing may animate.

## Watch faces: themes, backgrounds, fonts, ambient

Every face offers *Theme*, *Background* and *Font* (`UserConfigurations`). The theme is one `ColorConfiguration` whose options carry the whole
palette as FIVE numbered colours (`[CONFIGURATION.theme.N]`: time, label, hour tick, minute tick, accent; the validator rejects a ColorOption with more than five colours; hands use *time*, seconds *accent*, date and quiet text *label*), so
text, ticks and hands recolour without duplicating the face. Night red and Night amber are low-blue (blue channel at most a third of the
dominant one) and keep 4.5:1 on black for text. The *Night red* and *Night amber* presets (Flavors) add a black background and switch the seconds off, so one tap gives a full night mode. Alarm level colours (band,
badge, status, gauges) are never themed: an alarm must stay recognisable at night. Backgrounds are dark and drawn in interactive mode
only; ambient is black with dimmed content. The Classic face has no boxes: complications are text on the dial, an empty slot draws nothing.

*Font* (Flex, System, Thin, Light, Condensed, Serif, Monospace) applies to the time, the date and all complication text. *Flex* is the default of every face: "FT Flex",
four static weights (Light, Regular, Medium, SemiBold) of Google Sans Flex (SIL OFL 1.1) bundled in `wear-watchface/src/main/res/font/` (see "Bundled font" below); the
other options are system families. WFF cannot parameterise a font family, so `gen_watchface.py` emits every text once per option inside a
`ListConfiguration id="font"` (`text_part`, `font_switch`, `font_wrap`). Thin only touches text of 34 units and up (time, analog gauge values): 22-unit hairlines are not legible, so small text
falls back to Light. Thin and Light always use the normal weight. `sans-serif-thin` renders at regular weight on the Wear OS emulator (real watches may differ); the option stays.

Nothing on a face is hard-wired: every `ComplicationSlot` is `isCustomizable="TRUE"`, a slot the user clears draws nothing, and the
data-driven colouring is guarded by the data. The alarm band (full rim) and the alarm badge (3 o'clock) are ordinary slots whose default
provider is FieldTick Status (RANGED_VALUE 0..5, the alarm level); they colour only when the slot's data has exactly the range 0..5, so
another provider (battery, steps) or an empty slot means no band, and the same guard makes the status pill plain text. Text slots accept
all eight complication types (SHORT_TEXT, LONG_TEXT, RANGED_VALUE, GOAL_PROGRESS, WEIGHTED_ELEMENTS as text, MONOCHROMATIC_IMAGE tinted by the
theme, SMALL_IMAGE and PHOTO_IMAGE hidden in ambient); rims and the alarm band accept RANGED_VALUE and GOAL_PROGRESS. The faces use WFF v4
(Wear OS 6, minSdk 36): they are installed by the watch app through Watch Face Push, so the package is `app.fieldtick.watchfacepush.<face>`.

## Touch, glove and sunlight

The watch has no glove or sunlight mode: targets are Wear M3's (at least 48 dp), the tile and complications are glanceable,
and the full-screen alarm is full-bleed (level colour, one Acknowledge edge button, not dismissible by back or swipe).
Dialogs are the stock Wear `AlertDialog`; confirmations are `SuccessConfirmationDialog`.

## Haptics

UI haptics go through `WearHaptics` only. Alarm patterns per level (`HapticPatterns`), Geiger pulses and the locator pattern are
vibrations with their own policy (alarm usage, never cut by a Geiger pulse): do not mix them with UI feedback.

## Other surfaces that cannot share Compose

| Surface | How it stays on the tokens |
|---|---|
| Tile (`DoseTile`, ProtoLayout) | reads `WatchPalette` for every colour except its pure-black background; ink on a level fill is `WatchPalette.ink` |
| Complications | `WatchPalette.level`, `NO_DATA` |
| Notifications (watch) | `setColor(WatchPalette.level(...))` |
| Watch faces | colours baked into generated XML; `WatchFaceColoursTest` compares them with the palette |
| Phone widget (Glance) | `levelColor` = `LevelPalette` LIGHT by day, DARK by night (`WidgetLevelColoursTest`); text sizes named in `WidgetType` |
| Android Auto templates | only `CarColor` constants exist: `CarLevelColors.carColorOf`, mapping and platform limit documented there; level always in words |
| Phone notifications | `FieldTickNotification.base(context, channel, level)`: app icon, level accent colour (never `setColorized`) |

## Add a watch component: checklist

1. Is there a stock Wear M3 component? Use it as is.
2. Colours: `MaterialTheme.colorScheme` roles, `levelColor`/`onLevelColor`, or a named `WatchPalette` role; no literals.
3. Text: a `MaterialTheme.typography` style or a `WearType` role; no free `fontSize` (the exceptions are autosize ranges in `WearType`).
4. Ambient: what does it look like in ambient and on a low-bit display?
5. Round screens 192/227/240 dp, font scale up to 1.3; add the page to `WatchScreenshotTest`.
6. Haptics through `WearHaptics`; the page must be usable with TalkBack (`mergeDescendants`, content descriptions, level in words).
7. Strings in English, Czech and Slovak (`values`, `values-cs`, `values-sk`), NBSP between a number and its unit.

## Watch-face generator (`wear-watchface/tools`)

`python3 wear-watchface/tools/gen_watchface.py` writes `src/<flavour>/res/raw/watchface.xml` for every flavour; never edit the XML. One file per
face, `tools/wf/faces/<flavour>.py`, exposes `generate() -> str`; shared code is `tools/wf/common.py` (import what a face uses explicitly: `from wf.common import (begin, end, ...)`). The generator needs only the Python 3.9+ standard library (Pillow only for a face's `write_art()`, which draws its hand PNGs by hand). A new face
needs: the flavour in `build.gradle.kts` and in `FLAVOURS` of `gen_watchface.py`, `wf/faces/<flavour>.py`, `src/<flavour>/{description.txt,
res/values*/strings.xml (watch_face_name), res/xml/watch_face_info.xml, res/drawable-nodpi/preview.png}`, and emulator captures. The generic tests
(`WatchFaceConfigTest`, `WatchFaceColoursTest`) run over every flavour. **Drift check**: `./gradlew :wear-watchface:checkWatchFaces` (part of `checkDocs`, so of CI) runs `gen_watchface.py --out <temp dir>` and fails when any committed `watchface.xml` differs from its generator output.

| Area | API (all in `wf.common`) |
|---|---|
| Document | `begin(face, "DIGITAL"\|"ANALOG", extra=None, switches=(), flavors=FLAVORS_DEFAULT, themes=None)` opens the face (metadata, configurations, presets, scene, user background); `end(x)` closes it and returns the XML. `themes` = the palette ids the face offers, in order (default `THEMES`; a face may add `EXTRA_THEMES` ids such as `nvg`, `sand`, as Tactical does). Add `FONT_DEFAULT[face]` and optionally `THEME_DEFAULT[face]` for the defaults |
| Configuration | theme (`THEMES`: day, ice, ember, olive, night_red, night_amber; five slots `THEME_SLOTS`, use `T("time"\|"label"\|"hour_tick"\|"minute_tick"\|"accent")` or the aliases `hand`, `seconds`, `date`), six backgrounds, seven fonts (`FONTS`, `flex` first), switches `SWITCHES` (seconds, date, ticks; draw with `switch(x, id, emit)`), presets = Flavors (`FLAVORS_DEFAULT`: face theme, standard, Night red, Night amber with black background and seconds off), `hands_configuration` / `HAND_STYLES` (the three hand widths of the Chrono face) |
| Text | `text_part(x, name, bx, by, bw, bh, (format, [expressions]), size, colour, weight=None, align, ambient_alpha, alpha, transition, autosize)` (any text, follows the font option), `time_text(x, bx, by, bw, bh, size, ...)`, `date_text(...)`, `circular_text`, `font_attrs`, `font_switch` |
| Shapes | `tick_ring(x, name, r_out, r_in, colour, thickness, count, every, skip, major_*)`, `seconds_dash`, `line`, `polar`, `part_draw(..., blink=False)` (`blink=True` pulses the alpha once a second inside a Group that is hidden in ambient mode, so the bright pulse never shows on the always-on display; give the face a static twin for ambient) |
| Hands | no shared builder: each analog face writes its own `AnalogClock` with PNG hands (`wf/faces/analog.py` `chrono_hands`: three styles, one solid colour plus an outline PNG for ambient; `minimal.py`, `tactical.py` likewise), drawn by the face's `write_art()` into `res/drawable-nodpi` |
| Slots | the `slot_*` treatments below, on top of `slot(x, id, name, display, bounds, types, primary, primary_type, body_for, shape, fallback)`; `kind` is a `KINDS` key: `rate, dose, status` (FieldTick default providers) or `battery, steps, date, events, sun, empty` (system providers); shapes `rounded(w, h, r)`, `oval(w, h)`; `image_part`, `KINDS` |
| Alarm | `level_band(x, id, width)` (rim band), `level_badge(x, id, box)` (triangle or any small slot; the slot and its registered tap area are expanded to `TAP_MIN` around `box`) and `alarm_badge` are slots whose default provider is FieldTick Status; they colour only for data with the range 0..5 |
| Ambient | `ambient_alpha=` on every builder (0 hides decoration, 110..200 dims content), `*_AMB` colours, `HAND_AMB`; see the comment at the end of `common.py` |

**Validator rules the library handles** (Watch Face Push validates every face at build time): at most 5 colours per ColorOption, 8 complication slots, 20 entries in `UserConfigurations` (Flavors count as one) and 20 presets; `Flavors` is a child of `UserConfigurations`; a `ListOption` / `BooleanOption` holds exactly one element (`switch` wraps content in a `Group`, the off option is an empty `Group`); a `Complication` holds only parts, Groups and Conditions, so the font switch inside a slot sits in a `Group` and around (never inside) a `Condition` (`font_wrap`); geometry attributes are integers; `tintColor` belongs to the `PartImage`. Slot ids within a face must be unique and every slot is `isCustomizable="TRUE"` (`slot` has no opt-out). Keep content out of the tray band (`TRAY_Y` = 380, between `TRAY_X` = 120 and 330; the layout checker enforces it): the
system tray overlays the bottom of the dial. WFF v4 features verified on the emulator: all eight slot types, Flavors, BooleanConfiguration,
font switching, static `PartText` numerals, `[BATTERY_PERCENT]`. Not offered: photo backgrounds (PhotosConfiguration syntax rejected on the emulator),
the moon phase as text (`[MOON_PHASE_TYPE_NAME]` rendered nothing; the numeric `[MOON_PHASE_TYPE]` 0..7 works and the Chrono face maps it to eight glyph images), weather, heart rate and step data sources (need permissions; use complication slots).

### Material 3 Expressive system

The faces follow Google's Wear OS watch-face guidance and Material 3 Expressive: black background, one focal point (the time), one type scale, one colour model,
one set of complication treatments, a layout that stays inside the bezel margin. The library (`tools/wf/common.py`, colours in `tools/wf/colour.py`) provides all of it;
a face only composes it. Rules for a face: the time is the largest thing on the dial; at most three type roles; theme colours only (`T(...)`), level colours only for a real
alarm; complications through the `slot_*` helpers below; every element registered with the layout checker; ambient shows outlines and hairlines only (at most 15 % of the pixels).

**Type scale** (`TYPE`, frame pixels, 1 dp = 2 px; every text helper takes a role name where it takes a size; `weight=None` uses the role's weight):

| Role | Size | Weight | Use |
|---|---|---|---|
| `numerals_xl` | 120 | Medium | the hero time (digital faces); tabular digits; `00:00` is 372 px wide at the widest font: the time window is up to 380 px |
| `numerals_l` | 54 (45 % of xl) | Medium | a hero complication value |
| `title` | 32 | SemiBold | a complication value |
| `label` | 22 | Medium | a title / unit, the date (never under 20 px: the layout checker rejects it) |
| `arc` | 22 | Medium | text along the bezel (`TextCircular`) |

A sporty time uses `weight="SEMI_BOLD"`, a classy one `"LIGHT"` or `"NORMAL"` (Regular). The Flex family carries its weight in the family name (`ft_flex_light` ...), so a weight other than
the four maps to the nearest file (THIN/LIGHT -> Light, NORMAL -> Regular, MEDIUM -> Medium, SEMI_BOLD and heavier -> SemiBold) and never fakes bold. Old signatures with a pixel size still work.

**Colour model** (`colour.theme_from_seeds(primary_seed, tertiary_seed, kind)`): HCT (CAM16 hue and chroma, CIE L* tone; a compact port of the Material Color Utilities maths with a
bisection gamut fit) turns two seeds into the five WFF slots. `THEMES` in `common.py` holds the result as literals (the Kotlin tests read them) and `begin()` fails when a literal
differs from its seeds (`python3 -m wf.colour` prints the current values and contrast figures); it also asserts 4.5:1 for `time` and `label` on black, 3:1 for the accent on the container and low blue for night themes.

| Slot | M3 role | Tone (day) | Palette |
|---|---|---|---|
| `time` | on-surface | 92 | neutral, hue of the primary seed, chroma 4 |
| `label` | on-surface-variant | 78 | neutral variant, chroma 8 |
| `hour_tick` | outline | 60 | tertiary seed hue, chroma 16..24: the quiet second accent |
| `minute_tick` | outline-variant | 30 | neutral variant, chroma 8; also the complication track |
| `accent` | primary | 80 | primary palette, chroma of the seed (at least 48) |

Night themes (`night_red`, `night_amber`) are one hue at tones 62 / 56 / 44 / 22 / 52, chroma 85: a red or amber cannot keep its hue at the day tones, and the blue channel stays under a third of the dominant one.
`nvg` (Tactical) is one saturated green (`kind="mono"`), `sand` a day palette. Complication containers are not a slot: the fill is `minute_tick` at `CONTAINER_ALPHA` (112/255) over black,
which is a neutral near-black (tone about 12) in the day themes and a near-black red or amber at night (no helper: the alpha fill does it); the same alpha fill keeps every theme low blue where it must be.

**Complication treatments** (all are `slot` based: every complication type is accepted, nothing is drawn while a slot is empty, the tap area is at least `TAP_MIN` = 96 px even when the visual is smaller, the font option keeps working, long text shrinks (`isAutoSize`) instead of being cut):

| Helper | Look |
|---|---|
| `slot_circular(x, sid, name, display, (x, y, d, d), kind, ring=True, icon=False, types, status, sample=None, group, title=True)` | filled container circle; the value (`title`, time colour) centred with the title / unit (`label`, label colour) **under** it (`title=False` drops it; an icon goes above the value and needs d >= 104 to keep the title); RANGED_VALUE / GOAL_PROGRESS add a round-capped ring (`RING_W` = 5 px, accent on a `minute_tick` track). Images fill the circle, LONG_TEXT shows its text in `label`. A status circle draws the alarm word in `label`, auto-sized. Visual diameter 72 px or more; "0.840" at 32 px needs about 136 px with a ring |
| `slot_pill(x, sid, name, display, (x, y, w, h), kind, icon=False, lines=1, types, status, sample=None, group, title=None, value_role="title", unit_sample=None, outline_colour=None, outline_dash=None)` | container capsule (radius = h / 2, 12 px padding); the value, an optional icon at the left, and the title / unit chosen by `title`: `"inline"` (small, behind the value: value right-aligned and unit left-aligned at a fixed split, "0.420 µSv/h"), `"above"` (a second line above the value) or `"none"`. `None` = inline if value plus unit fit at the widest font, else above; the generator **fails** instead of dropping the unit when neither fits (`title="none"` must be asked for). `lines=2` = above. A status pill puts the title above (the alarm word has no title and keeps the whole width). `value_role="numerals_l"` makes a hero pill (above needs h >= 102). Height 56 px or more; an empty TITLE draws nothing; `outline_colour` (a theme slot) adds a 3 px outline inside the capsule (`outline_dash` dashes it), interactive only, to tie a pill to a ring of the same colour (Digital) |
| `slot_edge_arc(x, sid, name, display, a0, a1, kind, radius=196, show=None, rim=True, bottom=False, types, status, sample=None, group, rim_radius=None, avoid_tray=False)` | `TextCircular` (role `arc`) between the angles `a0..a1` (degrees clockwise from 12); `show="value_title"` (default, "0.420 µSv/h" in one line; status data defaults to `"value"`), `"value"` or `"label"`; `bottom=True` reads upright along the lower half; RANGED_VALUE / GOAL_PROGRESS also draw a thin (`RIM_W` = 4 px) rim gauge over the same angles at `rim_radius`, by default **inside** the text band (the glyphs are centred on `radius` and span about 9 px either way: default `radius - 17`), clear of the ticks that reach the bezel (ticks own r 205..222: keep it out); `avoid_tray=True` clips the arc out of the tray sector (`tray_sector(radius)`, about 32 degrees either side of 6 o'clock at r 196); the tap area is the arc band (`BoundingArc`, 96 px thick) |
| `slot_ring(x, sid, name, display, radius, kind, width=RING_W, a0=228, sweep=264, title=False, colour_slot="accent", group, dash=None)` | a concentric progress ring, RANGED_VALUE and GOAL_PROGRESS only: `minute_tick` track, lit arc, round caps, `width` 5 px by default (a ring over 6 px looks heavy); `dash` (a `Stroke` `dashIntervals` string such as `"1 8"` or `"34 8"`) draws the lit arc dotted or dashed so rings differ without colour (Digital); ambient becomes a 1.5 px hairline of the value; `title=True` writes the unit along the top inside the ring. The slot covers the canvas and its `BoundingArc` wraps the ring (outer diameter + 1 px, thickness stroke + 3 px), so the stroke with its round caps is not clipped. The tap area is the thin ring band, registered with `tap_exception="ring"` in the layout checker (also editable in the system editor). Name ring slots `*_ring` (the tests exempt them from "every type") |
| `alarm_badge(x, sid, cx, cy, size=42, filled=True, group=None, blink=False)` | the alarm-level triangle slot (FieldTick Status by default; another provider shows its icon or text, empty = nothing), visual `size` px at the centre (cx, cy), tap area expanded to 96 px square and registered with the layout checker; `blink=True` pulses the triangle while the alarm is up (interactive only, a static dimmer twin stays in ambient, see `part_draw`) |

**What the providers send** (`ComplicationFactory`): SHORT_TEXT, RANGED_VALUE and GOAL_PROGRESS carry the value in TEXT and the unit in TITLE (dose rate "0.420" + "μSv/h", dose "0.840" + "μSv", "8h μSv" for an old dose, the age or "offline" while the rate is stale; cps "cps"); the TEXT never holds the unit, so every treatment draws TITLE (`[COMPLICATION.TITLE]`, `label` role and colour) next to or under the value. Status: the alarm word in TEXT with no title while an alarm is up, otherwise "REC", "82%", the age or "offline" with the title "Status". LONG_TEXT: the sentence in TEXT, a title ("×1.4 background"). TITLE is empty for other providers (battery, steps) and for alarm words: an empty text draws nothing. The longest status words the layout checker tries are `STATUS_WORDS` ("Nebezpečenstvo", "Nebezpečí", "Upozornenie", "Varovanie", "Warning", "offline"); a status word is judged at the size it auto-shrinks to and must stay at 20 px or more, so status belongs in a pill of about 200 px or more (or a short `sample=`), not in a small circle.

`kind` is a `KINDS` key (FieldTick providers `rate`, `dose`, `status` or system ones). `status` slots colour the value with a level colour only for the alarm levels 1..4 and have no ring. The pieces they
use are public: `circular_text`, `value_colours`, and `text_box`.

**Layout checker** (`layout_add`, `verify_layout`, run by `end(x)`; a face that registers nothing is not checked): `layout_add(name, (x, y, w, h), shape="box"|"circle"|"pill", kind="content"|"edge"|"decor",
group=None, text=(sample, size_or_role, available_px[, (unit, size_or_role)[, autosize]]) or a list of them, ambient_px=0, tap=None, tap_exception=None)`. The `slot_*` helpers register themselves; a face registers the rest (the time with `text_box("00:00", "numerals_xl", cx, cy)`, the date, hands).
Generation fails on: content farther than 198 px from the centre (the 6 % margin; `kind="edge"` is exempt), content in the tray band (bottom under 380 px between x 120 and 330), gaps under 8 px between content of different groups,
overlapping tap areas (`tap=("ring", r_inner, r_outer)` is an annulus around the dial centre), a tap area thinner than 96 px (only `tap_exception="ring"` of `slot_ring` waives it), text (value plus unit) that needs more than the available width at the widest font (0.62 em per glyph) or is under 20 px, and an ambient estimate above 15 % of the dial. The estimate sums `ambient_px` (`amb_text_px(s, size)`, `amb_stroke_px(length, width)`; calibrated
against an emulator screenshot: estimate 8.8 % -> measured 11.0 % before calibration, the text factor is now 0.47).

**Ambient**: containers hide and a hairline (`HAIRLINE_W` 1.5 px at alpha `HAIRLINE_AMB`) replaces them, rings and rims hide, text stays. `set_ambient_transition(duration=0.6, start_offset=0)` (call it right after `begin()`) turns every ambient
`Variant` the helpers write into a timed transition (WFF v4 `Variant duration` / `startOffset`, 0..1 of the device's ambient transition time), or pass `transition=(duration, start_offset)` to one helper.

**Bundled font**: `tools/make_fonts.py <GoogleSansFlex-VF.ttf>` cuts `src/main/res/font/ft_flex_{light,regular,medium,semibold}.ttf` (about 52 KB each, about 20 KB compressed in an APK) from the variable font: static
instances at default width and optical size, no rounding or slant, digits mapped to the tabular-figure glyphs (WFF v4 cannot switch OpenType features), subset to Basic Latin, Latin-1, Latin Extended-A and the symbols the faces use
(`µ`, `−`, dashes, ellipsis), hinting dropped, the copyright line of the OFL file in name ID 0 and the OFL notice in name IDs 13 and 14. The source is pinned in `make_fonts.py` (variable font `GoogleSansFlex-VF.ttf`, version 5.000 of github.com/googlefonts/googlesans-flex, SHA-256 checked by the script, `fonttools==4.69.1`). They are modified versions, so the family is renamed "FT Flex" (the OFL grants the font, not the Google trademarks).
A `<Font family="ft_flex_regular">` names the resource file; WFF v4 resolves it on the emulator (debug and R8-shrunk release). `letterSpacing` is WFF v5 and is not used. Licence: `third_party_licenses/GoogleSansFlex-OFL-1.1.txt`, `NOTICE`, the About screen.

# FieldTick watch (Wear OS) style guide

The watch app (`:wear`), its tile, complications, notifications and the three watch faces (`:wear-watchface`: analog, digital, classic) follow the same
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

## Watch faces: themes, backgrounds, ambient

Every face offers *Theme* and *Background* (`UserConfigurations`). The theme is one `ColorConfiguration` whose options carry the whole
palette as numbered colours (`[CONFIGURATION.theme.N]`: time, label, hour tick, minute tick, accent, hand, seconds, night cover, date), so
text, ticks and hands recolour without duplicating the face. Night red and Night amber are low-blue (blue channel at most a third of the
dominant one), keep 4.5:1 on black for text, hide the seconds line and cover the background with pure black. Alarm level colours (band,
badge, status, gauges) are never themed: an alarm must stay recognisable at night. Backgrounds are dark and drawn in interactive mode
only; ambient is black with dimmed content. The Classic face has no boxes: complications are text on the dial, an empty slot draws nothing.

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

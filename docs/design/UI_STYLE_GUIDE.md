# FieldTick UI style guide

Material 3 Expressive on Compose Material3 1.5. Shared components live in `core/designsystem` (prefix `Ft`); see `FtGallery.kt` for every component in one place (previews and the screenshot test `FtComponentsScreenshotTest`).

## Theme
- `FieldTickTheme` wraps `MaterialExpressiveTheme` with `MotionScheme.expressive()`. Dynamic colour on Android 12+, brand moss-green palette otherwise (and in previews/tests). Sunlight mode is a separate always-light, black-outline scheme.
- Typography stays Roboto (system, no font download). Use the `*Emphasized` styles for titles, hero numbers and values (`titleLargeEmphasized`, `displayMediumEmphasized`, `labelLargeEmphasized`); plain styles for body text.
- Radiation level colours come only from `LevelPalette` (`:core:model`, plain ARGB ints, shared by phone, widget, car, Android Auto, watch and notifications) with three variants: `LIGHT`, `DARK` and `ON_BLACK` (watch, always-on display, car night). In Compose use `levelColor(level)` / `levelInk(level)` (they follow the theme surface); `LevelColors` is the same table as `Color`. Every colour keeps 3:1 on its surfaces and the ink on a filled level colour 4.5:1 (`LevelPaletteContrastTest`). Level colours are never taken from the wallpaper. Status colours (`FtTone`) are tints with onSurface text; the accent colour is used on icons and swatches only. State is never colour alone: always icon or text too.

- Wear OS and the other surfaces that cannot use these components (watch app, tile, complications, watch faces, Glance widget, Android Auto, notifications) share the tokens, not the code: see [WEAR_STYLE_GUIDE.md](WEAR_STYLE_GUIDE.md).
- Fixed colours outside the level palette have an owner and a meaning: map furniture and feature accents are `MapPalette`; map base-style thumbnails (`BaseMapPage`) are drawn data swatches, not theme colours; spectrum series colours are `SpectrumColors.seriesColor` (colour-blind-safe set, light and dark variants, contrast-tested by `SpectrumColorsContrastTest`); KML/GPX export bands are `DoseBands` (a deliberate five-step scale for foreign viewers).

## Which component
| Need | Use |
|---|---|
| Screen frame, app bar, snackbars, keyboard insets | `FtScreenScaffold` |
| Titled group of free content | `FtSection` |
| Group of list rows (settings, pickers) | `FtRowGroup` + `FtSwitchRow` / `FtSliderRow` / `FtNavRow` / `FtValueRow` / `FtRadioRow` / `FtContentRow` |
| Read-only state (connected, low battery) | `FtStatusChip` (not a button) |
| Person | `FtAvatar` |
| Number with unit | `FtHeroValue`; grids of live values `FtMetricTile` |
| Colour key | `FtLegend` |
| Message that needs attention, with an action | `FtBanner` (actions are pill buttons: one filled primary plus optional text-pill `FtBannerAction` secondaries, right-aligned, wrapping, 48 dp min height); transient confirmation: snackbar |
| Nothing here yet | `FtEmptyState` (one primary action at most) |
| Waiting | `FtLoadingIndicator` / `FtLoadingBox`; progress `FtProgressBar` |
| Related actions side by side | `FtButtonRow` (max three; one Filled) |
| One of a few options | `ConnectedChoice` (settings) / `FtRadioRow` |

Metric tile labels: at most two short words ("Count rate", "Battery"); the tile reserves two lines so a row of tiles stays level. Stack banners with `FtBannerStack` (8 dp gap).

## Spacing
4/8 grid via `FtSpacing`: 4, 8, 12, 16, 24, 32. Screen edge padding 16. Between groups 24. Inside cards 16.

## Shape
Use the theme scale, not hand-made radii: small (8) chips, medium (12) inputs, large (16) tiles and banners, extraLarge (28) section cards, full for buttons and avatars. Expressive silhouettes (`MaterialShapes`) are reserved for illustrations, avatars and loading, so they stay special.

## Motion
Use springs from `MaterialTheme.motionScheme` (`fastSpatialSpec`, `defaultEffectsSpec`), not hand-tuned tweens. Decorative infinite animation must stop when the user disables animations (`rememberReduceMotion()`; `FtLoadingIndicator` and `FtProgressBar` do it already). Sliders that couple to each other must update live from `onValueChange`, not on release.

## Elevation and surfaces
Prefer tonal surfaces over shadows: page `surfaceContainer`, cards `surfaceContainerHigh`. In sunlight mode every container is white, so cards and chips get a 2 dp black outline (`ftSunlightBorder()`); do not add your own.

## Accessibility
Touch targets 48 dp (56 dp in glove mode: `ftMinTouchTarget()`; rows grow to 72 dp). Group titles are headings. Merge a tile or chip into one TalkBack node. Test at font scale 1.6 and Czech/Slovak (longer words): labels wrap or ellipsize, nothing clips.

## Copy
Sentence case, short, no exclamation marks, no full stop on titles and buttons. Say what to do ("Record your first walk"), not what is missing. Use the same word for the same thing everywhere (see docs/i18n/GLOSSARY.md).

## Icons
`Icons.Rounded.*` everywhere (Filled only for a selected state; the navigation bar currently draws the same glyph in both states and the pill indicator shows the selection). One warning and one error glyph: `Icons.Rounded.Warning` and `Icons.Rounded.Error` (the ones `ftToneIcon` uses), never `WarningAmber` or `ErrorOutline`. Decorative icons have `contentDescription = null`; icon-only buttons need a label.

## Do / don't
Screenshots of the gallery in light, dark, Czech, large font, glove and sunlight are produced locally with `./gradlew :core:designsystem:testDebugUnitTest -Proborazzi.test.record=true` into `core/designsystem/build/` (not committed).
- Do use `FtStatusChip` for state; don't use a `FilterChip` that does nothing.
- Do use `FtEmptyState` with one action; don't show an empty list with a bare grey sentence.
- Don't build a new card/row/header inside a feature: add or extend a component here.

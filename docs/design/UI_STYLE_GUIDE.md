# FieldTick UI style guide

Material 3 Expressive on Compose Material3 1.5. Shared components live in `core/designsystem` (prefix `Ft`); see `FtGallery.kt` for the components it covers (nine pages: rows and status, feedback, buttons, labels and misc, tokens, sheets, cards and states, controls, charts; previews and the screenshot test `FtComponentsScreenshotTest`). Every new design-system component or token object gets a gallery entry; `GalleryCoverageTest` scans the public `@Composable` components (generics included) and the public `object` token holders and fails when one is missing (non-visual helpers go on its documented allow-list). Components marked _planned_ below do not exist yet.

## Theme
- `FieldTickTheme` wraps `MaterialExpressiveTheme` with `MotionScheme.expressive()`. Dynamic colour on Android 12+, brand moss-green palette otherwise (and in previews/tests); `FieldTickPalettes` holds the static light/dark schemes used by previews and screenshot tests. Sunlight mode is a separate always-light, black-outline scheme.
- The Live screen layers its own outdoor-mode tokens on top of the theme: `LiveTheme` / `LiveTokens` (`feature/live`, `LiveTheme.kt`) are a feature-local sizing and contrast surface. It is a documented exception, not a design-system token object: it stays in `feature/live` and gets no gallery entry (`GalleryCoverageTest` only scans `:core:designsystem`). Glove mode grows every Live touch target to 64 dp — above the design system's 56 dp `FtSize.touchGlove` — and raises `LocalViewConfiguration.minimumTouchTargetSize` so even fixed-size components take the larger hit; the same tokens scale icons, gaps, padding, outlines and chart strokes. Sunlight mode invents no palette of its own: it reuses the shared `sunlightColorScheme()` from `:core:designsystem` (always light, paper white, black ink), provides `LocalSunlightMode` and scales the type up 1.12×. Keep outdoor-mode tweaks in `LiveTokens` instead of duplicating design-system tokens or hand-building widgets.
- Typography stays Roboto (system, no font download). Use the `*Emphasized` styles for titles, hero numbers and values (`titleLargeEmphasized`, `displayMediumEmphasized`, `labelLargeEmphasized`); plain styles for body text.
- Radiation level colours come only from `LevelPalette` (`:core:model`, plain ARGB ints, shared by phone, widget, car, Android Auto, watch and notifications) with three variants: `LIGHT`, `DARK` and `ON_BLACK` (watch, always-on display, car night). In Compose use `levelColor(level)` / `levelInk(level)` (they follow the theme surface); `LevelColors` is the same table as `Color`. Every colour keeps 3:1 on its surfaces and the ink on a filled level colour 4.5:1 (`LevelPaletteContrastTest`). Level colours are never taken from the wallpaper. Status colours (`FtTone`) are tints with onSurface text; the accent colour is used on icons and swatches only. State is never colour alone: always icon or text too.
- Wear OS and the other surfaces that cannot use these components (watch app, tile, complications, watch faces, Glance widget, Android Auto, notifications) share the tokens, not the code: see [WEAR_STYLE_GUIDE.md](WEAR_STYLE_GUIDE.md).
- Fixed colours outside the level palette have an owner and a meaning: map furniture and feature accents are `MapPalette`; walk-trim markers are `TrimColors`; map base-style thumbnails (`TilePreview` in the layers sheet) are drawn data swatches, not theme colours; spectrum series colours are `SpectrumColors.seriesColor` (colour-blind-safe set, light and dark variants, contrast-tested by `SpectrumColorsContrastTest`); KML/GPX export bands are `DoseBands` (a deliberate five-step scale for foreign viewers).

## Which component
| Need | Use |
|---|---|
| Screen frame, app bar, snackbars, keyboard insets | `FtScreenScaffold` (every screen frame except the map and Live uses it; no raw `Scaffold` + `TopAppBar`). `barBehavior` (`FtBarBehavior`: `Collapsing` default, `Pinned`, `EnterAlways`), `contentMaxWidth` (centred column on tablets), `navigationIcon` (replaces the back arrow, e.g. cancel selection), `topBarFooter` (tab row under the bar). Titles are headings; a small bar (Pinned, EnterAlways, any landscape phone) stacks the subtitle under the title. |
| Back arrow in a top bar | `FtBackButton` (one shared "Back" label; never a hand-made `IconButton` + `ArrowBack`) |
| Titled group of free content | `FtSection` (header, card, supporting text); a bare card without a title is `FtCard` (`FtSection` is built on it; on a coloured container it takes `color` / `contentColor` / `shape` / `border` — never a raw `Card`); a group title with a trailing action is `FtSectionHeader(text, trailing)` (the trailing drops under a long title at large fonts; `padding` aligns it with content when the parent column is already inset) |
| Group of list rows (settings, pickers) | `FtRowGroup` + `FtSwitchRow` / `FtSliderRow` / `FtNavRow` / `FtValueRow` / `FtRadioRow` / `FtContentRow` (Settings still has its own row set; unifying it is planned) |
| Row with trailing action buttons (export or share targets) | `FtActionRow` (the actions move under the text from font scale 1.5) |
| Read-only state (connected, low battery) | `FtStatusChip` (not a button); a dense status row of bare glyphs: `FtStatusGlyph` (optional tap and long press; it always announces its description) |
| Person | `FtAvatar` |
| Number with unit | `FtHeroValue`; grids of live values `FtMetricTile` (label first), `FtValueTile` (value first, four across, optional explain corner) |
| A dose in everyday terms (X-rays, flights, background) | `FtDoseComparison` (see docs/design/DOSE_COMPARISONS.md); one shared component, do not rebuild it per screen |
| Colour key | `FtLegend` |
| Message that needs attention, with an action | `FtBanner` (actions are pill buttons, right-aligned, wrapping, 48 dp min height: one filled primary plus optional outlined `FtBannerAction` secondaries; `icon = null` drops the icon for a plain info line); a settings-style notice with a title, body and any action slot is the shared `NoticeCard` (feature/settings `CardsAndDialogs.kt`, used by the settings screens, audio pulse and the connect flow) — the two stay separate on purpose: `FtBanner` is a tone-driven inline message that can be dismissed, `NoticeCard` a kind-driven container card; transient confirmation: snackbar — hosted via `FtSnackbarHost` + `FtSnackbar(data)`, or a bar composed without a host via the content-style `FtSnackbar(action) { content }`; both stack the action under the text at large font scales |
| Nothing here yet (whole screen) | `FtEmptyState` (one action at most: `actionLabel`/`onAction` pill, or `action` for any content) |
| Nothing here yet (sheet, card, short list) | `FtEmptyHint` (24 dp icon + one sentence) |
| Failed | `FtErrorState(message, onRetry)` (icon, text, optional pill button, same button as `FtEmptyState`) |
| Waiting | `FtLoadingRow` (inline, sheets and cards), `FtLoadingIndicator` (alone or centred, `contained = true` for a block); progress `FtProgressBar` (`wavy = false` is the plain bar; never a raw `LinearProgressIndicator`), a measurement ring `FtProgressRing` (never a raw circular indicator) |
| Related actions side by side | `FtButtonRow` (max three; one Filled; kinds Filled, Tonal, Outlined and Text, the last a plain text button for the lowest-emphasis action) |
| One of a few options | `FtSegmented` (2 to 4 short labels, a connected toggle-button group; wraps at large fonts; `optionIcon` draws a symbol before each label; `compact = true` wraps its content instead of filling the width, for a trailing header slot such as an `FtSectionHeader` `trailing`, where the enclosing flow wraps the group; at large fonts both forms wrap option labels instead of ellipsising them); as a settings row with title and summary: `FtChoiceRow` (an `FtSegmented` inside a list row); longer labels: `FtRadioRow` |
| Text input | `FtTextField` (label, error in `supportingText`, keyboard type and IME action set for the content); search: `FtSearchField` |
| Switch, checkbox, radio outside a list row | `FtSwitch` / `FtCheckbox` / `FtRadioButton` (pass `null` as the change callback inside a row or container that handles the tap); a labelled row: `FtSwitchRow` / `FtCheckboxRow` / `FtRadioRow` |
| Value on a range | `FtSlider` (snaps, ticks on every stop; give it a `description` and `valueDescription`); two handles: `FtRangeSlider`; with a label row: `FtSliderRow` |
| Pick one of several dated or ordered stops (imagery years) | `FtTimeline` (stops as `FtTimelineStop(label, supporting)`, oldest first; the full form in a sheet shows a scrolling chip row and a scrubber, `compact = true` is the floating pill for over the map with a `trailing` close button; the scrubber is an `FtSlider`, so it ticks per stop and TalkBack announces "1953, Orthophoto" and adjusts one stop per gesture; use `FtSlider` for a continuous value and `FtSegmented` for 2 to 4 options) |
| Pick one of several options by picture (map background) | `FtThumbTileGrid` + `FtThumbTile` (a drawn preview slot, label, check and selected-radio semantics; at most four per row but balanced, so five tiles go 3 + 2; two per row from font scale 1.3, one from 1.8) |
| Offer a preset as a card (map styles) | `FtStyleCard` (title, summary, at most five small layer icons then a "+N" chip, optional "+N changes" badge; one selectable target, or with `action = true` a plain button such as "Save current style"; give the cards of a row equal height with `IntrinsicSize.Min` + `fillMaxHeight()`) |
| Filter that narrows a list | `FtFilterChip` |
| Compact button that does something (open a link, run an action) | `FtActionChip` (leading icon, sunlight outline; a state that is only read is `FtStatusChip` or `FtTag`, never a chip that does nothing) |
| Notification marker on a nav icon or a row | `FtBadge` (dot or short count; pair with Material's `BadgedBox` so it overlaps its anchor) |
| Menu, date picker | `FtMenu` + `FtMenuItem` (`destructive = true` for delete), `FtDatePickerDialog` with `FtDialogConfirmButton` / `FtDialogDismissButton` |
| Tabs | `FtTabRow` (`scrollable = true` when more than three or at large fonts) |
| Floating actions | `FtFab` (collapses to icon-only at large fonts when asked), `FtFloatingToolbar` (`vibrant` is the Live toolbar look, the map toolbar uses the standard scheme) |
| Icon-only button | `FtIconButton(icon, label, ...)`: the label is mandatory (content description, optional tooltip) |
| Button in a screen or card | `FtPrimaryButton` (one per area), `FtTonalButton`, `FtSecondaryButton`, `FtDestructiveButton` (outlined error pill; `border` overrides its 1 dp error border when the destructiveness is conditional, e.g. a reset that is only destructive while a session runs); in dialogs `FtDialogConfirmButton` / `FtDialogDismissButton`. No raw Material buttons: they miss the 48 / 56 dp target and the sunlight outline (sanctioned: the full-screen QR scanner's scrim controls, the full-screen photo viewer's external-link button, and the map furniture drawn over the canvas) |
| Detail window on the map (find, imported GPX point, community point or area, geology unit, peak estimate, group member, revisit spot, coverage/sweep info) `FtMapDetailSheet` (title, subtitle, leading glyph, content, pill-button actions); custom header: `FtMapSheet`. Non-modal, so the map stays pannable; drag handle, pull down and close button come built in (`draggable = false` for a card that must not be pulled away, e.g. the live navigation card: no handle, close button only). Panels without a title (community intro, near me, legend) use `FtMapSheet` directly |
| Picker, form or settings panel over a screen | `FtModalSheet` (modal; same container, handle and header as the map sheets via `FtSheetChrome`). Content that scrolls itself or pins actions below a scrolling body sets `scrollContent = false`; shared content composables that pad themselves set `padContent = false`; `showHandle = false` only for landscape phones |
| Question, confirmation or short form that interrupts | `FtAlertDialog` (slot form, or the title / message / labels form with `destructive`). Never `AlertDialog` directly (lint `RawMaterialDialog`). Sanctioned exceptions: the Material `DatePickerDialog` (a picker, already M3 Expressive; `DoseLogScreen`, `LeaderboardScreen`) and the `Dialog` of full-screen viewers (`PhotoGallery`, the track-point pager in `RecordsMaps`), which own their whole window |
| Tool panel over the map (coverage / sweep cards, saved areas, area panel) and the Live peak estimate | `FtMapSheet`; a panel that may be put away passes `onClose` (handle, close button, pull down to close), a running tool leaves it null so the card stays until the tool's own buttons end it (`ToolCard` in `CoverageSweepUi.kt` applies this) |
| Information action | `FtInfoButton` (labelled info icon button; the description is mandatory) |
| Experimental marker | `ExperimentalBadge` (shared experimental-feature badge, with an optional action) |
| Row leading visuals | `FtRowIcon` (standard row glyph) and `FtShapeIcon` (shape badge) |
| Supporting text | `FtSupportingText` (shared secondary text under a section or row) |
| Block loading | `FtLoadingBox` (centred loading content for a card or panel) |
| Fixed-geometry text scaling | `FtCapFontScale` (composition-local font-scale cap for fixed-geometry heroes) |
| On-container buttons | `FtOnContainerButton` and `FtOnContainerOutlinedButton` (button variants using the containing card's colours) |
| Button defaults | `FtButtonDefaults` (shared button sizes, shapes and colour defaults) |
| Chart alpha | `FtChartAlpha` (shared chart band and line alpha steps) |
| Horizontal edge fade | `ftHorizontalEdgeFade` (shared fade for horizontally scrolling chip and tag rows) |

Metric tile labels: at most two short words ("Count rate", "Battery"); the tile reserves two lines so a row of tiles stays level. Stack banners with `FtBannerStack` (8 dp gap).

## Haptics
Controls fire their own feedback through `FtHaptics` (`rememberFtHaptics()`), so a screen never picks a feedback type for a plain tap.

| Event | Feedback |
|---|---|
| Switch, checkbox, radio or segment changed | `toggle(on)` (`FtSwitch`, `FtCheckbox`, `FtRadioButton`, `FtSegmented` and the `Ft...Row` variants do it) |
| Slider moves onto a new stop | `tick()` (`FtSlider`) |
| Action accepted / refused | `confirm()` / `reject()` (QR scanner) |
| Long-press gesture recognised | `longPress()`; never for a plain tap |

## Spacing
4/8 grid via `FtSpacing`: 4, 8, 12, 16, 24, 32 (`xxs` = 2 only for hairline gaps). Fixed sizes (icons, touch target, avatar) come from `FtSize`, alpha steps from `FtAlpha`; do not add dp or alpha literals to new code. Screen edge padding 16. Between groups 24. Inside cards 16.

## Shape
Use the theme scale, not hand-made radii: small (8) chips, medium (12) inputs, large (16) tiles and banners, extraLarge (28) section cards, full for buttons and avatars. Expressive silhouettes (`MaterialShapes`) are reserved for illustrations, avatars and loading, so they stay special.

## Motion
Use springs from `MaterialTheme.motionScheme` (`fastSpatialSpec`, `defaultEffectsSpec`), not hand-tuned tweens. Decorative infinite animation must stop when the user disables animations (`rememberReduceMotion()`; `FtLoadingIndicator` and `FtProgressBar` do it already). Sliders that couple to each other must update live from `onValueChange`, not on release.

## Elevation and surfaces
Prefer tonal surfaces over shadows: page `surfaceContainer`, cards `surfaceContainerHigh` via `FtCard` (28 dp, optional `onClick`, adds the sunlight outline; no tone: notices are `FtBanner`, status tints are `FtMetricTile`; a number of existing cards still use `surfaceContainerLow`; they move to the standard when touched). In sunlight mode every container is white, so cards and chips get a 2 dp black outline (`ftSunlightBorder()`); do not add your own.

Shadows only through `FtElevation` (`chip` 2, `raised` 3, `floating` 6, `sheet` 8 dp; `tonal` 2 dp for sheets). `FtModalSheet` and `FtMapSheet` share one chrome (`FtSheetChrome`, `FtSheetHandle`, `FtSheetHeader`, `FtSheetTitle`: `surfaceContainerLow` container, 36 x 4 dp handle in a 48 dp touch strip (56 dp in glove mode), 16 dp side padding, `titleMedium` heading, 48 dp close button); the only difference is that the non-modal map sheet casts the `sheet` shadow because no scrim separates it from the map. Things that float over the map or content and need that shadow keep a raw `Surface` with an `FtElevation` step (`CrashPromptCard`, `QuickCapturePanel`, `PlaybackMapBar`, the community status chips and their floating card) because `FtCard` takes no elevation.

## Accessibility
Touch targets 48 dp (56 dp in glove mode: `ftMinTouchTarget()`, or `Modifier.ftTouchTarget()` on custom clickable boxes; rows grow to 72 dp; the Live screen's glove mode goes to 64 dp — `LiveTokens`, see Theme). Group titles are headings. Merge a tile or chip into one TalkBack node. Test at font scales 1.0, 1.5 and 2.0 and Czech/Slovak (longer words), light and dark: `ScreenshotMatrix` (testFixtures of `core/designsystem`) renders a composable at 360 dp in that matrix: labels wrap or ellipsize, nothing clips.

## Copy
Sentence case, short, no exclamation marks, no full stop on titles and buttons. Say what to do ("Record your first walk"), not what is missing. Use the same word for the same thing everywhere (see docs/i18n/GLOSSARY.md).

## Icons
`Icons.Rounded.*` everywhere (Filled only for a selected state; the navigation bar currently draws the same glyph in both states and the pill indicator shows the selection). One warning and one error glyph: `Icons.Rounded.Warning` and `Icons.Rounded.Error` (the ones `ftToneIcon` uses), never `WarningAmber` or `ErrorOutline`. Decorative icons have `contentDescription = null`; icon-only buttons need a label.

## Helpers
- `ftInkOn(color)`: text colour on a coloured background (avatars, swatches); `ftCodeStyle()`: monospace style for codes the user reads out; `FtTag`: read-only label (`StaticChip` is its old name; `icon` draws a small symbol before the text; `compact = true` is the dense badge geometry — one bold label-small line, hairline padding, no chip minimum height — for tight spots such as the Live link pill's transport badge).
- Screenshots of the gallery (light, dark, Czech, large font, glove, sunlight) and of `ScreenshotMatrix` scenes are written by `./gradlew :core:designsystem:testDebugUnitTest -Proborazzi.test.record=true` into `core/designsystem/build/outputs/roborazzi/` (not committed). The component gallery itself has no run target: it is a composable used by previews and that test.

## Charts
Hand-drawn (canvas) charts take their chrome from `rememberFtChartStyle()`: grid and cursor colours, the axis text style (label small, tabular digits), the band alpha and the data-line width (thicker in sunlight mode). Stroke widths are `FtChartStroke` values in dp, converted with `toPx()` in the draw scope; never a raw pixel literal (`1f`, `3f`), which is a hair on dense screens. A legend entry is `FtChartLegendItem` with `FtLegendDot` / `FtLegendLine`. Tick values come from `Axis` and `Series` in `core:model`, not from a private helper. The watch charts cannot use the design system and keep their own dp strokes.

## Do / don't
- Do use `FtStatusChip` for state; don't use a `FilterChip` that does nothing.
- Do use `FtEmptyState` with one action (`FtEmptyHint` in sheets and cards); don't show an empty list with a bare grey sentence.
- Don't hand-build a card with `Surface`/`Card` and a container colour: use `FtCard` (or `FtSection` when it has a title). Sanctioned raw `Surface`s: the floating shadowed things above, the invite QR's white card (a scanner needs the highest contrast), `SessionsScreen`'s session rows and `FindsScreen`'s find rows (`FindCardRow`), whose combined long-press and secondary-click semantics `FtCard.onClick` cannot express, and chip/badge containers that are not cards (level and transport badges, the firmware verdict chip, `GroupStrip` chips, icon chips, chart windows keep their shape but are `FtCard`s).
- Don't hand-build a connected toggle-button group: use `FtSegmented`. The playback speed row (`PlaybackUi.kt`) is a documented exception because it gives one option a wider weight and every option its own content description, which `FtSegmented` does not support; extend the component instead of adding another copy. A single mode switch may remain a raw Material `ToggleButton` / `IconToggleButton` when its feature-specific semantics are the reason (the spectrogram's "Pick", the icon toggles in `FindsScreen` / `SpectrumListScreen`, and the Live/QR scanner controls); these are not copies of a connected group. The additional exceptions are `StripChart`'s non-connected range pills and log toggle, `LiveToolbar`'s mute toggle, and the QR scanner's flash toggle, whose autosizing, non-connected layout, or fixed toolbar geometry is intentional. If that pattern grows, add a standalone toggle component and gallery entry here rather than copying more rows.
- Don't build a new card/row/header inside a feature: add or extend a component here.

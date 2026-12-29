# FieldTick UI style guide

Material 3 Expressive on Compose Material3 1.5. Shared components live in `core/designsystem` (prefix `Ft`); see `FtGallery.kt` for the components it covers (rows, status, banners, buttons, loading, empty state; previews and the screenshot test `FtComponentsScreenshotTest`). Components marked _planned_ below do not exist yet.

## Theme
- `FieldTickTheme` wraps `MaterialExpressiveTheme` with `MotionScheme.expressive()`. Dynamic colour on Android 12+, brand moss-green palette otherwise (and in previews/tests). Sunlight mode is a separate always-light, black-outline scheme.
- Typography stays Roboto (system, no font download). Use the `*Emphasized` styles for titles, hero numbers and values (`titleLargeEmphasized`, `displayMediumEmphasized`, `labelLargeEmphasized`); plain styles for body text.
- Radiation level colours come only from `LevelColors`; they are never taken from the wallpaper. Status colours (`FtTone`) are tints with onSurface text; the accent colour is used on icons and swatches only. State is never colour alone: always icon or text too.

## Which component
| Need | Use |
|---|---|
| Screen frame, app bar, snackbars, keyboard insets | `FtScreenScaffold` (new screens use it; Settings pages and the sessions list already do, the other existing screens still build their own frame; migrating them is planned). `barBehavior` (`FtBarBehavior`: `Collapsing` default, `Pinned`, `EnterAlways`), `contentMaxWidth` (centred column on tablets), `navigationIcon` (replaces the back arrow, e.g. cancel selection), `topBarFooter` (tab row under the bar). Titles are headings. |
| Back arrow in a top bar | `FtBackButton` (one shared "Back" label; never a hand-made `IconButton` + `ArrowBack`) |
| Titled group of free content | `FtSection` (header, card, supporting text); a bare card without a title is `FtCard` (`FtSection` is built on it) |
| Group of list rows (settings, pickers) | `FtRowGroup` + `FtSwitchRow` / `FtSliderRow` / `FtNavRow` / `FtValueRow` / `FtRadioRow` / `FtContentRow` (Settings still has its own row set; unifying it is planned) |
| Read-only state (connected, low battery) | `FtStatusChip` (not a button) |
| Person | `FtAvatar` |
| Number with unit | `FtHeroValue`; grids of live values `FtMetricTile` |
| Colour key | `FtLegend` |
| Message that needs attention, with an action | `FtBanner` (actions are pill buttons, right-aligned, wrapping, 48 dp min height: one filled primary plus optional outlined `FtBannerAction` secondaries); transient confirmation: snackbar |
| Nothing here yet (whole screen) | `FtEmptyState` (one primary action at most) |
| Nothing here yet (sheet, card, short list) | `FtEmptyHint` (24 dp icon + one sentence) |
| Failed | `FtErrorState(message, onRetry)` (icon, text, optional pill button, same button as `FtEmptyState`) |
| Waiting | `FtLoadingRow` (inline, sheets and cards), `FtLoadingIndicator` (alone or centred, `contained = true` for a block); progress `FtProgressBar` (never a raw `LinearProgressIndicator`) |
| Related actions side by side | `FtButtonRow` (max three; one Filled; kinds Filled, Tonal, Outlined and Text, the last a plain text button for the lowest-emphasis action) |
| Detail window on the map (find, imported GPX point, community point or area, geology unit, peak estimate, group member, revisit spot, coverage/sweep info) | _planned_: one shared map detail sheet with drag handle, pull down to close, close button, the same maximum height and the same header/actions layout. Today each map detail has its own window and some (the imported GPX point) cannot be pulled down |
| One of a few options | `FtRadioRow`; in Settings `ConnectedChoice` (lives in `feature/settings`, not the design system) |

Metric tile labels: at most two short words ("Count rate", "Battery"); the tile reserves two lines so a row of tiles stays level. Stack banners with `FtBannerStack` (8 dp gap).

## Spacing
4/8 grid via `FtSpacing`: 4, 8, 12, 16, 24, 32 (`xxs` = 2 only for hairline gaps). Fixed sizes (icons, touch target, avatar) come from `FtSize`, alpha steps from `FtAlpha`; do not add dp or alpha literals to new code. Screen edge padding 16. Between groups 24. Inside cards 16.

## Shape
Use the theme scale, not hand-made radii: small (8) chips, medium (12) inputs, large (16) tiles and banners, extraLarge (28) section cards, full for buttons and avatars. Expressive silhouettes (`MaterialShapes`) are reserved for illustrations, avatars and loading, so they stay special.

## Motion
Use springs from `MaterialTheme.motionScheme` (`fastSpatialSpec`, `defaultEffectsSpec`), not hand-tuned tweens. Decorative infinite animation must stop when the user disables animations (`rememberReduceMotion()`; `FtLoadingIndicator` and `FtProgressBar` do it already). Sliders that couple to each other must update live from `onValueChange`, not on release.

## Elevation and surfaces
Prefer tonal surfaces over shadows: page `surfaceContainer`, cards `surfaceContainerHigh` via `FtCard` (28 dp, optional `onClick`, adds the sunlight outline; no tone: notices are `FtBanner`, status tints are `FtMetricTile`; a number of existing cards still use `surfaceContainerLow`; they move to the standard when touched). In sunlight mode every container is white, so cards and chips get a 2 dp black outline (`ftSunlightBorder()`); do not add your own.

## Accessibility
Touch targets 48 dp (56 dp in glove mode: `ftMinTouchTarget()`, or `Modifier.ftTouchTarget()` on custom clickable boxes; rows grow to 72 dp). Group titles are headings. Merge a tile or chip into one TalkBack node. Test at font scales 1.0, 1.5 and 2.0 and Czech/Slovak (longer words), light and dark: `ScreenshotMatrix` (testFixtures of `core/designsystem`) renders a composable at 360 dp in that matrix: labels wrap or ellipsize, nothing clips.

## Copy
Sentence case, short, no exclamation marks, no full stop on titles and buttons. Say what to do ("Record your first walk"), not what is missing. Use the same word for the same thing everywhere (see docs/i18n/GLOSSARY.md).

## Icons
`Icons.Rounded.*` everywhere (a `Filled` variant is not used today). Decorative icons have `contentDescription = null`; icon-only buttons need a label.

## Helpers
- `ftInkOn(color)`: text colour on a coloured background (avatars, swatches); `ftCodeStyle()`: monospace style for codes the user reads out; `FtTag`: read-only label (`StaticChip` is its old name).
- Screenshots of the gallery (light, dark, Czech, large font, glove, sunlight) and of `ScreenshotMatrix` scenes are written by `./gradlew :core:designsystem:testDebugUnitTest -Proborazzi.test.record=true` into `core/designsystem/build/outputs/roborazzi/` (not committed). The component gallery itself has no run target: it is a composable used by previews and that test.

## Do / don't
- Do use `FtStatusChip` for state; don't use a `FilterChip` that does nothing.
- Do use `FtEmptyState` with one action (`FtEmptyHint` in sheets and cards); don't show an empty list with a bare grey sentence.
- Don't hand-build a card with `Surface`/`Card` and a container colour: use `FtCard` (or `FtSection` when it has a title).
- Don't build a new card/row/header inside a feature: add or extend a component here.

# Map layers: information architecture (design)

Status: implemented (the two layer buttons, the Base map and Prospecting pages and the quick chips live in `app/.../ui/map/layers/`: `MapLayersHost`, `BaseMapPage`, `ProspectingPage`, `LayerSection`, `QuickChipRow`, `LayerLogic`). This note is the design record; the file and class names in the file tables below are the plan and differ in places (for example `LayerLogic.kt` holds `ProspectingLayer`, there is no `LayerIds.kt`). Written against the code as of 2026-12-26 (`ui/map/MapLayers.kt`,
`MapRoute.kt`, `CoverageSweepUi.kt`, `HeatHistoryUi.kt`, `feature/community/.../CommunityLayerRows.kt`,
`feature/map/.../BaseMaps.kt`). Other agents (group integration, sweep UX) are editing the same files, so section 8
defines seams instead of line edits.

## 1. Problem

One "Layers" icon in the top bar opens one 60 %-high sheet with ~14 top-level rows, three of them expanding into
option blocks (history heat, coverage, imported GPX). It mixes two different jobs:

1. "What does the ground look like?" (satellite, relief, LiDAR, tourist) - rarely changed, visual, mutually related.
2. "What did I / we measure and plan?" (tracks, finds, heat, coverage, sweep areas, imports, group, community) - changed
   often while walking, many options, needs legends.

The real base style (Topo / Standard / Satellite) is not even on the map: it is a Settings row (`MapStyle`, default
Topo). So "Satellite imagery" in the sheet is a raster overlay on top of the base style, which is confusing next to the
`MapStyle.SATELLITE` setting. A field user with gloves has to scroll a long list to flip two switches.

## 2. Inventory (current state)

Frequency = how often a field user needs it while out (H daily/each walk, M per trip, L rare/setup).

### 2.1 Map screen outside the sheet

| Element | Purpose | Freq |
|---|---|---|
| Search bar (when a community layer is on) / compact actions pill | Search Žhavá místa / Safecast places | M |
| Layers icon (filled when open) | Opens the sheet | H |
| Overflow: Import GPX, Offline maps, Map data and licences | Imports, offline regions, attribution dialog | L |
| Live value pill (dose + REC dot) | Live reading | H |
| Community status row (last updated, loading) | Layer freshness | L |
| Group strip (member chips) | Active outing | H during outing |
| Compass, zoom +/-, Near me FAB, Locate/follow FAB | Navigation | H |
| Bottom cards: sweep/coverage card, nav-to card, find callout, custom point callout, group callout, community sheet, GPX indexing progress, find-saved snackbar | Context | H |
| Heat legend card (only when history heat on and nothing else shown) | Colour ramp | M |
| Long-press: add find / Navigate here | Actions | M |

### 2.2 Layers sheet rows (top to bottom)

| # | Row | Type | State today | Purpose | Freq |
|---|---|---|---|---|---|
| 1 | My track | switch | `MapLayers.track` (saveable only) | own recorded line | H |
| 2 | Heat grid | switch | `MapLayers.heat` | live survey cells of the session | H |
| 3 | My finds | switch + inline shape legend | `MapLayers.finds` | find markers | H |
| 4 | Survey history heat map | switch | `HeatHistoryPrefs.enabled` | all-time heat across sessions | M |
| 4a | - stat (max/mean), range (days), detector chips, session picker, opacity slider, status | chips, slider | `HeatHistoryPrefs` | tuning | L |
| 5 | Coverage | switch | coverage `ui.enabled` | where I have walked | M (H while sweeping) |
| 5a | - scope chips (all/this session), footprint stepper + hint, zoom-in/too-many/group status lines | chips, stepper | coverage prefs | tuning | L |
| 6 | Areas: Draw / Pick imported, area list | buttons, list | coverage areas (Room) | sweep targets | M (H when starting a sweep) |
| 7 | Custom map layers | master switch | `MapLayers.custom` | all imported GPX | M |
| 7a | - per layer: switch, delete (with confirm), areas switch / Import areas / progress / retry | rows | `mapLayers` Room + `.opts` sidecar | per-file control | M |
| 7b | - Shared trips master switch, per shared trip switch ("finds") | rows | `SharedTripVisibility` | view-only shared trips | M |
| 8 | Terrain and LIDAR (+ status line) | switch | `layers.lidar` / plugin `enabled` | national hillshade, region auto-picked from `LidarSources` | M in supported regions |
| 9 | Satellite imagery (+ status) | switch | `layers.satellite` | CZ/SK orthophoto + Sentinel-2 raster overlay | M |
| 10 | Terrain relief (+ status) | switch | `layers.terrain` | global hillshade | L |
| 11 | Tourist map (+ status) | switch | `layers.tourist` | OpenTopoMap raster | L |
| 12 | "Map layer not loading? Report it" | link, shown only when an enabled raster layer is in ERROR | - | GitHub issue prefilled with layer names and reasons (no URLs, no positions) | rare |
| 13+ | Community sources, top-most first (Žhavá místa, Safecast, BfS ODL): switch, legend link, licence, own filters | section per source | community prefs | shared hot-spot data | M |

Not in the sheet yet but arriving (group, sweep UX): group members/tracks/finds visibility, stale-member window
(`group.showStaleMembers`), sweep line plan/next line.

### 2.3 Findings that drive the design

- Rows 8-11 are all raster tiles under our data; rows 1-7, 13 are our data. That is a clean split.
- The base style lives in Settings only; nothing on the map says what the base is.
- Row 4a/5a/7a option blocks are the bulk of the height and are needed rarely.
- Legends are scattered: finds legend inside the sheet, heat legend as a card only when nothing else shows, community
  legend as another panel, coverage has none.
- LiDAR opacity is hard-coded (`rasterOpacity(0.65f)` in `LidarMapPlugin`); users cannot see the dump through it.
- Own-data switches (track/heat/finds/custom) survive rotation only (`rememberSaveable`); after process death they
  reset to the defaults. Raster layer switches, history heat, coverage, community and per-layer visibility are persisted
  already.

## 3. Chosen information architecture

Decision: **two buttons, one sheet host with two pages, a quick-chip row, an on-map legend card; scenes (presets) as
phase 2.** Reasons for each rejected alternative are in 3.7.

### 3.1 Two buttons

- Icons: `Icons.Rounded.Layers` for **Base map** (the universal "map type" icon from Google/Apple maps) and
  `Icons.Rounded.Tune` (or `Dataset`) for **Prospecting layers**. Placement:
  - Base map: bottom-end floating control column, directly above the compass/zoom group (the place every map app
    teaches users to look for map type). Small FAB, 48 dp, 56 dp with glove mode.
  - Prospecting layers: top bar actions pill, where the single Layers icon is now (it keeps muscle memory for the
    thing users toggle most), with a count badge of active overlays ("3"). Overflow menu unchanged.
  - Landscape phones / when the control column would not fit (`maxHeight < 420 dp`): Base map joins the top pill
    (pill is `[Base][Prospecting][more]`, 3 x 48/56 dp).
  - When the search bar is shown the pill keeps `[Prospecting][more]` only; Base map stays in the control column.
- Both buttons open the same sheet host (section 5) on their page; the sheet header has a two-segment switch
  `Base map | Prospecting` so a user can hop without reaching back.

### 3.2 Base map page

Visual first. Order, top to bottom:

1. **Map type** - single choice, 3 or 4 thumbnail tiles (bundled drawable previews, not live tiles, so it works
   offline and is instant): Topo (default), Standard, Satellite, Tourist (OpenTopoMap). Selected tile = 3 dp primary
   outline + check badge; each tile also has the name under it (not colour alone). Tile min 96 x 96 dp (112 in glove
   mode), 2 per row when font scale >= 1.3 or width < 340 dp, else all in one row.
   - Writes the same `map.style` setting the Settings screen uses; the Settings row remains and shows the same value.
   - How the four map to today's state (nothing lost): Topo = style TOPO, Standard = OSM_STANDARD, Satellite =
     style SATELLITE **and** the satellite raster overlay on (one concept for the user: "satellite; national
     orthophoto where available, Sentinel-2 elsewhere"), Tourist = the tourist overlay on over the current base
     style. Tapping a tile clears the other tile's overlay. If both overlays were on after an upgrade, Satellite is
     shown selected and a removable chip "Also on: Tourist" appears under the grid.
   - Dark mode: the map already darkens with the app theme (`MapNight`); no tile. Optional later setting
     "Map follows theme" is out of scope.
2. **Terrain** - "Terrain & LiDAR" section (LiDAR is classified as a **base-map add-on, not a prospecting overlay**:
   it is a raster drawn beneath our data - `HistoryHeatPlugin` is z-ordered above it - it describes the ground, and it
   is provider-by-region, so it belongs with the other ground-appearance choices):
   - Switch "Relief shading" (today's Terrain relief).
   - Switch "LiDAR terrain" with one status line: "Using ČÚZK DMR 5G, 0.5 m" (auto-picked by `LidarSources` for the
     map centre), or "No LiDAR coverage here" (outside), "Loading...", error reason. Description text of the
     provider list moves behind an info icon (today's multi-line description is the biggest wall of text).
   - **Opacity slider** shared by relief and LiDAR (0.2-1.0, default 0.65 = today's value), applied live while
     dragging, persisted on release (same pattern as the history-heat opacity). New: `LidarMapPlugin` takes an opacity.
3. **Offline maps** row: "Offline maps" -> existing Offline screen (also stays in the overflow menu).
4. **Footer (always visible, quiet)**: text button "Map not loading? Report it" (`ft_gh_layer_help`) at the very
   bottom of the Base map page. Behaviour change: shown always, not only on ERROR (the user asked for it at the bottom
   of the picker). If a selected layer is in ERROR, the affected tile/switch shows an error line and the footer
   button becomes the tonal style. The prefilled summary now also lists the selected base map and overlay switches
   (names only; no URLs or positions, as today). Map data and licences link sits next to it.

Heights: grid (~120 dp) + terrain (~200 dp) + two rows: about 45 % of the screen, fits without scrolling on a normal
phone at font scale 1.0.

#### 3.2a Tilted 3D view (terrain3d)

Lives in the Terrain section of the Base map page, below the opacity slider, as one more block:

- Switch **"Tilted 3D view"** (status line: "Tilt with the two-finger drag. Relief strength 2x" or the reason it is
  unavailable: "Off to save battery", "Not available on this device", "Turned off: the map was too slow").
- Slider **"Relief strength"** (1x - 3x, steps of 0.5; glove mode: +/- buttons). It drives the relief shading.
- On the map, while the view is on: a **Tilt** button in the control column (cycles flat / 45 / 60 degrees) and a **Reset
  to 2D** button (flat, north kept) that appears once the camera is tilted. A soft horizon haze fades the empty strip
  above the horizon so depth reads.

Honest scope (MapLibre Native Android 13.8.1 has no `terrain`, `sky` or `fog` style properties; only `hillshade`):

| Part | Real 3D? | How |
|---|---|---|
| Camera pitch, bearing gestures, tilt button, reset | yes | MapLibre camera tilt (max pitch raised to 70) |
| Relief | shading only, no displaced mesh | `raster-dem` (Terrarium, already served by the proxy and cached offline) drawn as `hillshade` with strength 1x - 3x |
| Heat, history heat, track, finds, coverage, sweep lines | drape by construction | they are drawn on the ground plane, so under tilt they sit flat on the map, in perspective |
| Sky / fog | no | Compose haze gradient over the horizon strip (not a style feature) |

Real displaced terrain needs a MapLibre Native release with terrain support; upgrading the SDK is a separate decision.
Safeguards: off on low-RAM devices and in battery saver (decision in `Terrain3dGate`), frame-time sampling while tilted
turns the view off with a message when it is clearly slow, no animation when the system "remove animations" is on.
State: two UiPrefs keys (`map3dEnabled`, `map3dExaggeration`); the camera tilt itself is not persisted (the app opens flat).

### 3.3 Prospecting layers page

Grouped **by intent**, each group a collapsible section with a header row `[icon] Title  "2 of 4 on"  [chevron]`.
Sections with something on start expanded; the others collapsed (state remembered). Rows are one-line switches;
descriptions and option blocks appear only for rows that are on, and tuning options sit behind a "Settings" chevron
within the row (not always expanded).

1. **My data** - My track, My finds, Survey heat (the live heat grid, renamed from "Heat grid" - see names), History
   heat map (+ tuning behind "Adjust"), Coverage (+ tuning behind "Adjust": scope, footprint).
2. **Sweep areas** (own section because it is action-oriented, not a display toggle): Show area outlines is part of
   My data > Coverage; this section holds `Draw area`, `Pick imported area` and the area list. Owned by the sweep UX
   agent; this design only fixes its position (directly below My data) and that it is the same composable that
   today's `CoverageLayerSection` renders in its second half.
3. **Group** - only when a group exists/an outing is active: Members, Their tracks, Their finds, "Show members
   not seen for: 10 min / 30 min / 60 min / never" chips (`group.showStaleMembers`), per-member eye toggles
   (first 6, then "All members" opens the group screen).
4. **Imported** - master switch (today's "Custom map layers"), per-layer rows (switch, delete, areas switch/import),
   then **Shared trips** sub-group (master switch + per trip) and an `Import GPX...` button (also in the overflow).
5. **Community** - one row per source (Žhavá místa, Safecast, BfS ODL): switch + one-line description; when on: Legend,
   Licence, filters (as today, `CommunityLayerSection`).

6. **Geology** (added after this design) - a section before Community: switch (off by default), opacity slider (0.2-1.0, default 0.6)
   and a link to the Macrostrat map/legend. It is a ground-describing raster, but it carries a tap action (identify card in the bottom
   stack, below finds/callouts/sheets in priority), so it lives with the prospecting layers. Its raster sits below hillshade/LiDAR.
   Sources and terms: `docs/MAP_LAYER_SOURCES.md`.

The Prospecting header has a "Pin to map" affordance (section 3.4) and a trailing `Reset` text button only when a scene
is modified (phase 2).

### 3.4 Quick chips (one tap from the map)

A single horizontal row of filter chips under the top bar (below the live-value pill row, above the group strip), 40 dp
(56 dp in glove mode), horizontally scrollable, never wraps:

`[ Finds ] [ Track ] [ Survey heat ] [ Coverage ]` + a trailing `[ ⋯ ]` that opens the Prospecting page.

- Defaults: My finds, My track, Survey heat, Coverage. Tapping toggles exactly like the sheet switch (selected chip =
  filled tonal with check; chip text always present, so colour is never the only cue).
- User-customisable without a settings screen: in the Prospecting page every switch row has a pin icon at its trailing
  edge (long-press on the row works too); at most 4 pinned (a 5th pin replaces the oldest with a snackbar "Replaced
  <x>"), plus a "Show quick chips" switch at the top of the page. Pinned list is stored as an ordered list of layer
  ids.
- The chip row hides while: community search is active, any sheet is open, a full-screen-ish callout is open. It is
  the first thing dropped when vertical space is tight (landscape, `maxHeight < 420 dp`: moves into the sheet header).
- Rationale vs top-bar clutter: today the same four toggles cost two taps plus a scroll; chips cost one tap and
  reuse space that is empty except for the status row. If the user prefers a clean map, "Show quick chips" off removes
  the row entirely.

### 3.5 On-map legend card

Legends leave the sheet. One collapsible **Legend** pill at the bottom-start, above the card stack (below sheets):

- Collapsed: `[ i  Legend · 3 ]` 40 dp pill, shown only if at least one active overlay has a legend.
- Expanded (tap): a card with one block per active overlay, in the same order as the sections: finds shapes (existing
  `FindShapeLegend`), history heat ramp with the user's thresholds and unit (today's `MapLegendCard` content), live
  heat ramp, coverage swatch ("walked, N m footprint"), sweep ("next line / done"), group member ring styles
  (live / stale / offline), community legends (existing `Panel.LEGEND` stays as the "Details" target).
- Priority: it yields to bottom cards. While a find callout, navigate card, community sheet, sweep card or any sheet
  is visible the expanded card auto-collapses to the pill (pill itself hides under sheets). Expanded/collapsed state is
  remembered. Wide layout: the pill sits at the top of the start-side column.
- Accessibility: pill has `contentDescription` "Map legend, 3 layers, collapsed"; expanded card is a heading + one
  list item per layer; colour ramps get the existing textual tick description.

### 3.6 Scenes (mode presets) - phase 2

Do not ship in the first cut; design is fixed so it can be added without rework.

- Row at the top of the Prospecting page: `[Survey] [Sweep] [Group] [Explore]` single-select chips ("scene").
- A scene is a stored bundle: set of enabled prospecting layer ids (+ optional base map). Tapping applies it.
  Defaults: Survey = track, finds, survey heat; Sweep = track, coverage, imported areas, sweep lines; Group = Survey +
  group members/tracks/finds; Explore = history heat, imported, community (Žhavá místa), LiDAR (if covered).
- Remembered per scene: while a scene is active, toggling a layer updates that scene's bundle (like a camera mode); a
  small "Reset scene" text button restores the defaults. "Custom" is not a separate scene; the last used scene simply
  carries edits.
- Context auto-hints instead of silent switching: starting a sweep with coverage off shows a snackbar "Show
  coverage?"; starting a group outing with group layers off shows "Show group on the map?".

### 3.7 Alternatives considered

| Option | Verdict |
|---|---|
| Keep one sheet, add section headers only | Cheapest, but still ~14 rows and legends/options; does not fix the base-vs-data confusion. Rejected as the end state, it is the fallback if the second button is unwelcome. |
| Two buttons only (no chips) | Fixes clutter, but the daily 3-4 toggles still take two taps. Chips add the one-tap path. |
| Chips only | Fixes frequent toggles, leaves base map hidden in Settings and the sheet unchanged. |
| Presets first | Powerful but hidden state ("why is X on?") and per-mode persistence is complex; needs the chips/sections underneath anyway. Phase 2. |
| Single sheet with two tabs and one button | Fewer buttons, but base map is then two taps deep, and glove users lose the map-type convention. Compromise adopted: two buttons into one sheet host with a segmented switch. |

## 4. Wireframes

### 4.1 Map screen (portrait)

```
+--------------------------------------+
| [ Search places...      ] [P(3)] [⋮] |  <- top bar (search shown with community layer on)
| (● 0.24 µSv/h REC)  Žhavá: updated   |  <- live pill + community status
| [Finds✓][Track✓][Survey heat][Cover.][⋯] |  <- quick chips (scrolls)
| (A) (B) (C)  Group strip             |  <- only in an outing
|                                      |
|                                 [🧭] |
|                                 [≣B] |  <- Base map button
|                                 [+]  |
|                                 [-]  |
|                    [near me] [ ⌖ ]   |
| [ i Legend · 3 ]                     |  <- legend pill (start)
+--------------------------------------+
P = Prospecting layers button (badge = active overlays). B = Base map button.
```

Control column (bottom-end), top to bottom: compass (only when rotated), **Base map**, zoom group, row [Near me,
Locate]. Landscape: Base map moves into the top pill.

### 4.2 Base map page (portrait, ~45 % height, non-modal)

```
+----------------------------------------+
| ─── (drag handle)                      |
| [ Base map | Prospecting ]       [ ✕ ] |
|                                        |
| Map type                               |
| +------+ +------+ +------+ +------+    |
| | topo | | std  | | sat  | | tour |    |
| |  ✓   | |      | |      | |      |    |
| +------+ +------+ +------+ +------+    |
|  Topo    Standard Satellite Tourist    |
|  [Also on: Tourist ✕]  (only after upgrade) |
|                                        |
| Terrain                                |
| (≈) Relief shading              [ on ] |
| (▲) LiDAR terrain          (i)  [ on ] |
|     Using ČÚZK DMR 5G, 0.5 m           |
|     Opacity  ──────●───────  65 %      |
|                                        |
| (⬇) Offline maps                    >  |
| ────────────────────────────────────── |
| Map not loading? Report it   Map data… |
+----------------------------------------+
```

### 4.3 Prospecting layers page

```
+----------------------------------------+
| ─── (drag handle)                      |
| [ Base map | Prospecting ]       [ ✕ ] |
| [Survey][Sweep][Group][Explore]   (phase 2) |
| Show quick chips                [ on ] |
|                                        |
| v My data                     3 of 5 on|
|   (~) My track             [📌] [ on ] |
|   (📍) My finds            [📌] [ on ] |
|   (▦) Survey heat          [📌] [ on ] |
|   (🔥) History heat   Adjust > [📌] [off]|
|   (▨) Coverage       Adjust > [📌] [off]|
| v Sweep areas                          |
|   [Draw area] [Pick imported area]     |
|   Dump east · 62 % covered          >  |
| > Group                       (hidden unless outing)
| v Imported                    2 of 3 on|
|   Imported layers               [ on ] |
|     Mine map 1   (areas 214 [on]) [🗑] [on]|
|   Shared trips                  [ on ] |
|     Trip Alex                    [ on ]|
|   [Import GPX…]                        |
| > Community                   1 of 2 on|
+----------------------------------------+
```

Collapsed sections show only the header line; the whole page at default is ~6 header rows + the open sections.

### 4.4 Legend card (expanded)

```
+--------------------------------------+
| Legend                          [ ˅ ]|
| Finds     ● ■ ▲  (shapes = type)     |
| History   0.1 ▬▬▬▬▬▬▬▬ 2.0 µSv/h  max|
| Coverage  ▨ walked (3 m footprint)   |
| Group     ◉ live  ◌ stale  ◌̸ offline  |
| Žhavá místa   Details >              |
+--------------------------------------+
```

## 5. Interaction details

- **Sheet type**: keep the existing non-modal pull-down sheet (`PullDownSheet`): the user must see the map react while
  switching layers, and tapping the map dismisses it (today's behaviour). It is a standard (non-modal) M3 bottom sheet
  conceptually, not `ModalBottomSheet`. Side sheet on wide/landscape (`maxWidth >= 700 dp || maxWidth > maxHeight`),
  on the start side, `widthIn(max = 448 dp)`, same as today.
- **Partial expansion**: Base map page opens at wrap-content (about 45 %); Prospecting page at 60 % (today's
  `sheetMax`); dragging the handle up expands to the top-bar inset; dragging down past a threshold or tapping the map
  or Back closes. Exclusive with community/detail sheets (existing `sheetOpen` logic).
- **State persistence**: new `MapLayerPrefs` (section 7). Section expanded flags, last page, pinned chips, "Show quick
  chips", legend expanded flag, own-data switches (track, heat, finds, custom). The open/closed state of the sheet
  itself is `rememberSaveable` as now.
- **Accessibility**: Base map FAB `contentDescription` "Base map, Topo selected" (state in the description); Prospecting
  button "Prospecting layers, 3 active". Tiles: `selectable`, `Role.RadioButton`, description "Satellite, selected".
  Segmented page switch: `Role.Tab` semantics with selected state. Switch rows keep today's pattern (row =
  `toggleable(Role.Switch)` + `stateDescription`; `Switch` itself `onCheckedChange = null`). Pin icon is a separate
  `IconButton` with description "Pin My track to the map / Unpin..." and state; it is merged out of the row's toggle
  node. Section header: `Role.Button` with `expanded` state description ("expanded/collapsed"), heading semantics.
  Status/progress lines (LiDAR loading, areas import) are polite live regions (as today for coverage).
- **TalkBack order**: top bar: search, Prospecting layers, more; then quick chips (in visual order), group strip;
  map content; control column top to bottom (Base map, zoom, near me, locate); legend pill; sheet content when open
  (sheet takes accessibility focus on open and returns it to the button that opened it on close). Inside the sheet:
  page switch, then sections in visual order; the Report link is last.
- **Glove mode**: switch rows min 72 dp, chips 56 dp, tiles 112 dp, pin icon buttons 56 dp, section header 64 dp,
  footer buttons 56 dp; sliders get a 48 dp touch height with +/- stepper buttons (10 %) beside the slider so a
  glove does not need to drag.
- **Large font**: tiles switch to 2 columns at scale >= 1.3 and to 1 column of full-width radio rows with a small
  thumbnail at >= 1.8; chip row stays one row and scrolls; section header text wraps to 2 lines and the "n of m on"
  summary moves under the title; no fixed heights anywhere (`heightIn(min = ...)`).
- **Landscape / wide**: side sheet at start (448 dp), control column at end (unchanged), chip row moves to the sheet
  header only when `maxHeight < 420 dp`; Base map button joins the top pill.
- **Errors**: if an enabled raster layer is in ERROR the tile/row shows the status text in the error colour; the
  Prospecting button gets no badge for this (errors belong to Base map); the Base map FAB gets a small error dot.

## 6. Migration (no setting lost)

| Existing | After |
|---|---|
| `MapStyle` setting (Settings > Map) | Still the source of truth; Base map tiles read/write it; the Settings row stays. |
| `layers.satellite`, `.terrain`, `.tourist`, `.lidar` (plugins' persisted `enabled`) | Unchanged storage. Satellite tile = (style SATELLITE + satellite overlay on); if the stored combination is satellite overlay on with another style, the tile shows Satellite selected and writes style SATELLITE on the next user action only (not silently on upgrade). Tourist tile = tourist overlay. Terrain relief and LiDAR switches map 1:1. |
| `layers.track/heat/finds/custom` (`rememberSaveable` only) | New persistence in `MapLayerPrefs`, first-run defaults equal today's defaults (track, heat, finds, custom = on). |
| History heat prefs, coverage prefs, per-layer visibility and areas options, shared-trip visibility, community prefs | Untouched; UI moves only. |
| Old `MapLayersSaver` lists (size 5 and 8) | Keep the saver readable; the saveable state is replaced by the prefs-backed state, the saver stays for the transition release (one release) and is then removable. |
| Pinned chips / scene bundles | New keys, defaults as in 3.4 and 3.6. |
| `SettingsRegistry` | New descriptors for "Show quick chips" and "Map legend" default; docs regenerated (`generateDocs checkDocs`). |
| Deep links / `layersOpen` param of `MapRoute` | Kept: `layersOpen=true` opens the Prospecting page (old meaning). Add `layersPage` optional param if another screen wants Base map. |

## 7. Component and file plan

All new UI is plain Compose in `app/.../ui/map/`; MapLibre-facing changes are tiny.

New composables (new files, so concurrent MapLayers.kt/MapRoute.kt edits only touch call sites):

| File | Contents |
|---|---|
| `ui/map/layers/MapLayersHost.kt` | `MapLayersSheetHost(page, onPage, ...)`: wraps `PullDownSheet`, header with the segmented page switch, close, chooses page content. Replaces `MapLayersSheet` call in `MapRoute` (one site, ~line 874). |
| `ui/map/layers/BaseMapPage.kt` | tile grid (`BaseMapTile`), terrain section, offline row, footer (Report link, Map data link). Reads `MapStyle` setting + overlay states. |
| `ui/map/layers/ProspectingPage.kt` | sections list; delegates to the section composables below. |
| `ui/map/layers/LayerSection.kt` | `LayerSection(title, summary, expanded, onExpanded, content)` collapsible header; `PinnableLayerSwitch` (wraps today's `LayerSwitch` + pin button). |
| `ui/map/layers/QuickChipRow.kt` | chip row under the top bar; consumes `PinnedLayers`. |
| `ui/map/layers/MapLegendPill.kt` | collapsible legend card; takes a list of `LegendEntry` (title + composable). |
| `ui/map/layers/MapLayerPrefs.kt` | prefs (DataStore/UiPrefs pattern already used in `prefs/UiPrefs.kt`): own-data switches, page, section flags, pinned ids, quick chips on, legend expanded. Pure `PinnedLayers` list logic (cap 4, replace oldest) in its own tiny class for unit tests. |
| `ui/map/layers/LayerIds.kt` | enum `ProspectingLayer { TRACK, FINDS, SURVEY_HEAT, HISTORY_HEAT, COVERAGE, GROUP_MEMBERS, GROUP_TRACKS, GROUP_FINDS, IMPORTED, ... }` with `isOn(state)`/`toggle(...)` adapters so chips and rows share one definition. |

Moves (existing code relocates, behaviour unchanged):

| Composable | From | To |
|---|---|---|
| `LayerSwitch` | MapLayers.kt | stays (internal, reused) |
| `ImportedLayerList`, `AreasRowContent`, `CustomAreasInfo` | MapLayers.kt | `ProspectingPage` Imported section (same file split OK: `ImportedLayersSection.kt`) |
| `lidarStatusText`, `mapLayerStatusText` | MapLayers.kt | `BaseMapPage.kt` |
| `HeatHistoryOptions` | HeatHistoryUi.kt | stays, rendered behind "Adjust" |
| `MapLegendCard` content | HeatHistoryUi.kt | extracted as `HeatLegendContent`, used by the legend pill |
| `FindShapeLegend` | where defined today | legend pill only (removed from the sheet row) |
| `CoverageLayerSection` | CoverageSweepUi.kt | split in two (`CoverageToggleRows`, `SweepAreasRows`) - coordinate with sweep-ux |
| `CommunityLayerSection` | feature/community | stays; Prospecting > Community calls it; `onLegend` unchanged |
| `MapBarActions` | MapRoute.kt | gets the Prospecting button with badge; `MapFloatingControls` gets the Base map FAB |
| `GitHubHelpLink` use | MapLayers.kt (only on error) | BaseMapPage footer (always) |

Other changes: `LidarMapPlugin` / `OptionalMapLayerPlugin` accept an opacity (relief + LiDAR share one pref);
`MapLayers` data class keeps its fields (used by the plugins), but is now backed by `MapLayerPrefs`.

Seams with agents currently editing: group integration adds a Group section composable
(`GroupLayerRows(state, actions)`) that the Prospecting page calls; sweep UX owns the Sweep areas section body. Both only
need the `LayerSection` container. Until the seam lands, the existing `MapLayersSheet` keeps compiling unchanged.

Strings (en/cs/sk, formal "vy"; descriptions that wall-of-text today stay but behind (i)):

| Key (new) | en | cs | sk |
|---|---|---|---|
| `ft_map_base_title` | Base map | Podkladová mapa | Podkladová mapa |
| `ft_map_prospecting_title` | Prospecting layers | Vrstvy prospekce | Vrstvy prospekcie |
| `ft_map_page_base` / `_prospecting` | Base map / Prospecting | Podklad / Prospekce | Podklad / Prospekcia |
| `ft_map_style_topo/_standard/_satellite/_tourist` | Topo / Standard / Satellite / Tourist | Topografická / Standardní / Satelitní / Turistická | Topografická / Štandardná / Satelitná / Turistická |
| `ft_map_section_terrain` | Terrain | Terén | Terén |
| `ft_map_relief_shading` | Relief shading | Stínování reliéfu | Tieňovanie reliéfu |
| `ft_map_lidar_provider` | Using %1$s | Používá se %1$s | Používa sa %1$s |
| `ft_map_opacity` | Opacity | Průhlednost (neprůhlednost) | Priehľadnosť (nepriehľadnosť) |
| `ft_map_offline_row` | Offline maps | Offline mapy | Offline mapy |
| `ft_map_report_always` | Map not loading? Report it | Mapa se nenačítá? Nahlaste to | Mapa sa nenačítava? Nahláste to |
| `ft_map_section_mydata` | My data | Moje data | Moje dáta |
| `ft_map_section_sweep` | Sweep areas | Plochy k prohledání | Plochy na prehľadanie |
| `ft_map_section_group` | Group | Skupina | Skupina |
| `ft_map_section_imported` | Imported | Importované | Importované |
| `ft_map_section_community` | Community | Komunita | Komunita |
| `ft_map_layer_heat` (rename) | Survey heat | Měření (tepelná mapa) | Meranie (tepelná mapa) |
| `ft_map_section_summary` | %1$d of %2$d on | Zapnuto %1$d z %2$d | Zapnuté %1$d z %2$d |
| `ft_map_pin` / `_unpin` | Pin %1$s to the map / Unpin %1$s | Připnout vrstvu %1$s na mapu / Odepnout %1$s | Pripnúť vrstvu %1$s na mapu / Odopnúť %1$s |
| `ft_map_quick_chips` | Show quick chips | Zobrazit rychlé přepínače | Zobraziť rýchle prepínače |
| `ft_map_legend` | Legend | Legenda | Legenda |
| `ft_map_legend_pill` | Legend, %1$d layers | Legenda, vrstev: %1$d | Legenda, vrstiev: %1$d |
| `ft_map_also_on` | Also on: %1$s | Zapnuto také: %1$s | Zapnuté aj: %1$s |
| `ft_map_scene_survey/sweep/group/explore` (phase 2) | Survey / Sweep / Group / Explore | Měření / Prohledávání / Skupina / Průzkum | Meranie / Prehľadávanie / Skupina / Prieskum |
| `ft_map_scene_hint_coverage` | Show coverage? | Zobrazit pokrytí? | Zobraziť pokrytie? |

(Czech/Slovak wording to be proofread by a native reviewer; "Prospecting" translations are a question below.)

Tests to add:
- Unit (JVM): `PinnedLayers` (cap, replace-oldest, persistence round trip); style tile mapping both directions including
  the legacy combinations (satellite overlay + TOPO style, satellite + tourist); `MapLayersSaver` legacy lists still
  restore; section summary counts; `layersOpen` deep link.
- Compose (Robolectric, like the other app UI tests): Base map tile selection writes the style and clears the other
  overlay; Report link visible without errors; switch rows keep `stateDescription`; pin button semantics; glove-mode
  min sizes; font scale 2.0 does not clip (tile grid switches to 2 columns/1 column).
- Resource tests: `I18nResourcesTest` already guards en/cs/sk parity; no new test, just the new keys.
- Roborazzi shots: both sheet pages, chips row, legend pill collapsed/expanded; en/cs/sk, dark, large font, landscape.
- a11y-smoke checklist update (TalkBack order above).

Docs: README hand-written feature bullet (map layers), docs of `SettingsRegistry` descriptors (`generateDocs
checkDocs`), `docs/design/COVERAGE_SWEEP.md` mention of where Sweep areas sit, PRIVACY unchanged (nothing new leaves
the device; the report link still only opens a prefilled GitHub issue the user submits).

## 8. Order of implementation

1. Prefs + `LayerIds` + `PinnedLayers` + tests (no UI change).
2. `LayerSection`, new host with the two pages behind the existing call site; Prospecting page = today's rows regrouped;
   Base map page with tiles and the footer. Buttons moved.
3. Quick chips, LiDAR/relief opacity, legend pill.
4. Group and Sweep sections once those agents land.
5. Scenes (phase 2).

## 9. Open questions for the user

1. Satellite: merge "Satellite style" and "Satellite imagery overlay" into one tile (proposed)? This changes what Settings
   > Map > Satellite means slightly (it will also turn on Sentinel-2 outside CZ/SK).
2. Names: "Prospecting layers" (cs "Vrstvy prospekce") or something plainer ("My data", "Survey layers", "Měření")?
3. Base map button placement: control column (proposed) or the top pill with the Prospecting button?
4. Quick chips on by default, or opt-in ("Show quick chips" off until pinned)?
5. Scenes: build now or wait for field feedback on chips + sections?
6. LiDAR classified under Base map as "Terrain" (proposed). Is a prospector more likely to look for it under Prospecting?

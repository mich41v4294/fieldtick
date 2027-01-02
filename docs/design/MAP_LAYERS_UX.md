# Map layers: map styles and "layers by purpose" (design)

Status: implemented. This replaces the earlier two-page design (Base map page + Prospecting page); that split is gone.
Code: the registry and the status engine are in `:feature:map` (`app.fieldtick.map.layers`: `LayerCatalog`, `LayerStatusEngine`,
`LayerStyles`); the sheet is in `app/.../ui/map/layers/` (`MapLayersHost`, `StylesPage`, `AdvancedPage`, `LayerLogic`, `LayerUi`,
`QuickChipRow`, `MapLegendPill`, `LayerButtons`). Design-system parts: `FtThumbTile`/`FtThumbTileGrid`, `FtStyleCard`.

## 1. Why

With cadastre, contours, protected areas, geology, historic imagery, LiDAR, relief, 3D, three community sources, own data and
imports there are about 25 layers. A flat list cannot be scanned, the badge did not count most of them, and layers that draw nothing
(out of zoom, outside their country, hidden under another raster) gave no sign. Historic imagery also fought the Satellite base and
covered geology.

## 2. Model

- **One button**, the Layers button in the top pill (badge = overlays that are on and not hidden by coverage). It opens **one sheet**
  with two screens. The footer (report a map problem, map data and licences) is on both.
- **Styles** (home): five curated styles (Field, Prospecting, History, Terrain, Radiation), "Save current" and the user's own styles.
  "Right now" lists the background and the overlays that are on and names the ones that show nothing here ("Cadastral parcels: zoom in
  to see it"). "Advanced: all layers" opens the second screen.
- **Advanced: all layers** (layers by purpose): an exclusive **Background** (Topo, Standard, Satellite, Tourist, Historic; thumbnails),
  then collapsible purpose groups with "n of m on" and "k not showing": Terrain, Geology & radiation, Nature & land, Community,
  My data. Every control of the old pages lives here (table in section 7).

### Layer catalogue and status

`LayerCatalog` has one `LayerDef` per layer: id, purpose, kind (background / raster overlay / data layer), coverage (world, a country
polygon set, or "where a LiDAR provider exists"), zoom window, draw-order band, opacity support, whether a style switches it, whether it
can be a quick chip, and whether it is hidden outside its coverage. Coverage uses the country border polygons (`CountryBorders`), not
bounding boxes (the Czech box contains Dresden).

`LayerStatusEngine.evaluate(background, on, bounds, zoom, opacity)` returns per layer `OFF`, `ON_VISIBLE`, `ON_OUT_OF_ZOOM`,
`ON_OUT_OF_COVERAGE` or `ON_COVERED` (a visible raster with opacity >= 90 % hides the rasters below it) and `availableHere`. The same
report feeds the badge, the sheet header ("Topo + 4 overlays · 1 not showing here"), the group summaries, the quick chips, the legend
and the historic timeline pill, so they always agree. A null viewport (before the first camera report) counts as covered.

### Czech-only layers abroad

Protected areas, cadastre, contours, Žhavá místa and the Historic background are hidden from the lists, the counts and the "not
showing" warnings while the view is outside Czechia (Slovakia for Žhavá místa too). Their switches stay on in the preferences and they
come back with the view. A group with nothing listed is hidden. Exceptions: the Historic tile stays visible while it is the chosen
background, and BfS (Germany only) stays listed with a "not in view" note. Presets that include them still apply them.

### Stacking

The background (including Historic) is always below the overlays: the historic raster is inserted below geology and the protected-area
layers whatever the install order (`RasterInsertion.belowOverlays`), so "geology hidden under historic" cannot happen. "Show current
roads and labels" stays in the Historic block. Where a raster still covers another (LiDAR at >= 90 %), the covered row says "Hidden under
LiDAR" and the LiDAR row carries a note. Order (bottom to top): background, historic, geology / protected areas, relief and 3D, LiDAR,
contours / cadastre, community, your data.

### Styles

A style is a background plus the set of styled layers that are on; every other styled layer is off. Styled layers: relief, LiDAR, 3D,
geology, protected areas, cadastre, contours, Žhavá místa, Safecast, BfS, track, finds, survey heat, history heat. Not part of a style:
coverage, group and imported maps (they belong to the outing, the sweep and the files). Opacities, pins and the chosen historic year are
not part of a style either.

| Style | Background | Layers |
|---|---|---|
| Field | Topo | track, finds, survey heat |
| Prospecting | Topo | LiDAR, track, finds, survey heat (no geology or relief by default) |
| History | Historic | track, finds |
| Terrain | Satellite | LiDAR, relief, 3D, contours |
| Radiation | Topo | Žhavá místa, Safecast, BfS, history heat, finds, relief |

The highlighted card is the style applied last (`mapActiveStyle`), or the one the map matches exactly. "+N changes" counts the
differences the user can see (hidden Czech layers abroad are not counted); "Reset to style" applies it again; "Save as my style" stores
the map as a new user style. User styles (up to 6, 24 characters) are stored in `mapUserStyles` (one line per style, name URL-encoded,
unknown ids dropped) and can be renamed and deleted. Both keys are in `SettingsRegistry` (backup and export handle them generically).

Applying a style sets everything stored in `UiPrefs` (switches, background flags) in one `UiPrefs` update, then carries out what lives
elsewhere right after: the base map style (`AppSettings`), 3D, history heat and the community sources. Atomicity is per store.

## 3. On-map controls

Quick chips (pin ids are the catalogue ids, so old pins keep working), the compact timeline pill (only while Historic is the
background and the view is in Czechia) and the legend (finds, heat, coverage, community) read the same engine. The chips' "More layers"
opens Advanced.

## 4. Accessibility

Tiles and cards are selectable radios with a spoken "Selected"; group headers announce expanded / collapsed; all targets are 48 dp
(56 dp in glove mode); tiles go two per row from font scale 1.3 and one from 1.8, cards one per row from 1.5.

## 5. Preferences and migration

No key was renamed. `mapShowHistoric` now means "the background is Historic" (choosing Tourist or a plain style clears it, choosing
Historic clears Tourist; the underlying `map.style` is kept). `mapSections` stores open/closed by purpose id (old ids are ignored).
`mapPinnedLayers` keeps its ids. New: `mapActiveStyle`, `mapUserStyles`.

## 6. Tests

JVM: catalogue, coverage (Prague, Krušné hory, Dresden, Vienna, Munich), status (zoom, coverage, covered, counts, hiding), styles
(plans, diff, reset, save, rename, delete, storage round trip), prefs round trip, `RasterInsertion.belowOverlays`. Robolectric: the
sheet (both screens, hiding abroad, user styles), screenshots (styles, advanced, Czechia, abroad, dark, Czech, font 2.0).

## 7. Where the old controls went

| Old | New |
|---|---|
| Base map button, Prospecting button | one Layers button (badge) |
| `Base map \| Prospecting` switch | gone: Styles home + Advanced |
| Map type tiles (Topo, Standard, Satellite, Tourist) | Advanced > Background |
| Historic imagery switch, timeline, roads on top, opacity | Advanced > Background > Historic tile (timeline, roads, opacity shown while chosen) |
| Relief, LiDAR (+ opacity, provider line), tilted 3D | Advanced > Terrain |
| Offline maps | Advanced, under Background |
| Geology (+ opacity, source link) | Advanced > Geology & radiation |
| Protected areas, cadastre, contours | Advanced > Nature & land (Czechia only) |
| Community sources with filters | Advanced > Community |
| Quick switches, track, finds, survey heat, history heat (+ options), coverage, sweep areas, group, imported + import GPX | Advanced > My data |
| Report a map problem, map data and licences | footer of both screens |
| Quick chips "More" | opens Advanced |

## 8. Later

More layers are new catalogue entries (and a row in their group): ČGS radon and mines, fortifications, more community networks, the
other historic maps of the timeline. A search across layers is not needed at this size.

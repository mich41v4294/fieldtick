# Coverage, sweep helper and Navigate to

How the three features work, why they are built the way they are, and how group mode plugs in. Code: `core/model` `app.fieldtick.model.coverage` (pure), `core/data` `CoverageRepository`, `feature/map` `CoverageSweepPlugin` / `CoverageMapData`, `app` `ui/map/Coverage*`.

## Coverage

**What "covered" means.** A cell is covered when its centre lies within the detector's *footprint radius* (default 3 m, setting 1-10 m) of the track while walking at a normal pace. Walking too fast gives partial coverage: up to 1.8 m/s (6.5 km/h) the full radius counts; between 1.8 and 3.5 m/s it shrinks linearly to 40 % of the radius; from 3.5 m/s (running, a car) nothing is marked. Speed is the displacement over the last 5 s, not between two fixes, so 3-5 m of GNSS jitter at 1 Hz does not read as a sprint. Fixes worse than 15 m accuracy are ignored; after a gap of more than 10 s or a jump of more than 60 m nothing is drawn between the two fixes.

**Grid.** Web-Mercator tiles at zoom 23 (grid id `wm-z23`): 3.1 m at 50 N and 4.8 m at the equator. The heat map's finest level (z21, 12 m) is deliberately not reused: it is a dose statistic for orientation, and a 12 m cell would make 3-5 m sweep lines meaningless. z24 would only double the rows, GNSS accuracy being 3-5 m anyway. A hectare is about 1 000 cells. Cell encoding is the group-mode contract's: `(z shl 56) or (x shl 28) or y`. The footprint edge is quantised by half a cell (about 1.5 m).

**Storage.** `coverage_cells(sessionId, x, y)` (Room, v12) is a derived cache of `samples`, filled lazily like the heat map's: `CoverageRepository.catchUp` streams the samples above a persisted watermark, runs one `CoverageMarker` per session and writes the new cells together with the watermark in one transaction per page. Imported and restored sessions are covered the same way; deleting a session deletes its cells (cascade). The footprint radius applies to samples marked from then on; existing cells are not recomputed. `catchUp` can hand the newly covered cells of the running session to a `CoverageSink` (the group-mode contract).

**Layer.** Map layers sheet > Coverage (off by default). It shows the covered cells of all surveys or of the running one only, drawn as one polygon per horizontal run of cells; below zoom 14 it asks to zoom in. Cells of group members are drawn in their colour.

**Area percent.** `AreaCoverage.measure` counts the grid cells whose centre lies in the polygon (holes excluded) and how many of them are covered: the union of my surveys and, in a group, every member's cells. Polygons with more than 600 000 cells are sampled on a regular stride and labelled "estimate".

## Areas and the sweep helper

An *area* (`survey_areas`) is a polygon the user drew (tap the corners) or picked: tap inside a polygon of a visible imported layer (small layers: the in-memory areas; big layers: the on-disk index of the big-layers feature, the ring is read around the tap).

`SweepPlanner.plan(polygon, spacing, bearing?, startNear?)` projects the polygon to a local metre plane (longitude differences are wrapped, so the antimeridian is safe), rotates it so the lines are horizontal, intersects scan lines with all rings (even-odd: concave shapes and holes split a track into several lines), centres the lines so both edges get the same margin and orders them boustrophedon. Automatic bearing = the direction that needs the fewest tracks (the long axis; candidates every 5 degrees plus the longest edges). `startNear` chooses among the four mirror orders the one whose first line starts closest to the user; it is not used in a group.

**Progress.** A line is done when at least 80 % of its sample points (every 1.5 m) fall on covered cells, whoever covered them. The next line is the first not-done line of my share. Only surveys recorded since the sweep started count (`sweepStartedWallMs`), so an old survey does not finish a new sweep.

**Cues** (`SweepCueTracker`, spoken through the existing announcer with `GuidancePhrases`, en/cs/sk, off by default): "Line 4 of 12" when the next line changes, "Off the line, 6 metres. The line is on your left." after 4 s beyond max(spacing/2, 3 m) (repeated at most every 20 s), "Back on the line", "All lines done". Cues keep working with the screen off because the controller lives in an activity-scoped view model.

## Area size limit

An area is one text row (`PolygonCodec`, about 22 characters per vertex) and Android reads a row through a 2 MB cursor window.
`CoverageRepository` therefore thins every polygon it saves (draw, walk, circle, import, shared trip, shape edit) with
`PolygonSimplifier`: up to 5 000 vertices are stored unchanged; more go through Douglas-Peucker in metres (1 m start, tolerance
x1.5 per round until it fits), far finer than the sweep line spacing. Rows saved by older versions that are over 1 000 000
characters are skipped by the list queries (no `SQLiteBlobTooBigException`) and re-simplified once, read in `substr` pieces,
by `repairOversizedAreas()`. Self-intersection is not re-checked after thinning.

## Plan model (interface between the planner and the area/sweep UI)

Two owners: the planner and elevation data (modes, polylines, DEM), and the UI (area editor, saved areas, preview, group proposals, claims). The UI only needs the following, so either side can change internals freely.

- `enum SweepMode { AUTO, STRAIGHT, ALONG_SLOPE, FOLLOW_CONTOURS }`. AUTO picks the best mode the elevation data allows (straight lines when none exists).
- A request: polygon, spacing (m), mode, optional bearing (straight modes only), optional start hint. A result: the plan or a failure reason (bad polygon / spacing / too many lines / no lines / `NO_ELEVATION`).
- `SweepLine.points: List<GeoPoint>`: the walkable polyline (a straight line has two points); `start`/`end` stay as the first/last point and `lengthM` is the polyline length. Line indices are the walking order and are what claims and the group split refer to, so they must be identical on every phone for the same plan.
- Per plan: `mode` actually used, `elevationSource: String?` and `elevationResolutionM: Double?` (shown in the preview), `estimatedSeconds` (pace on the flat plus climb; the UI shows the estimate per mode).
- Availability per mode with a reason (the UI disables a mode and explains), and an "elevation for this area" trigger that fetches the data, reports progress and the source and resolution. Boundary walks hand the UI's recorded GNSS altitudes to the planner as the "from your walks" fallback: `SurveyArea.elevationSamples` (text, `lat,lon,altM;...`, decoded by `ElevationSamplesCodec`).
- Until the planner's elevation modes land, the UI calls `SweepPlanner.plan` (straight lines) and reports the other modes as unavailable.

**Planner API as built (owner: planner and elevation data).** All pure Kotlin in `:core:model`, packages `app.fieldtick.model.coverage` and `app.fieldtick.model.terrain`; network, decoders and the on-device DEM cache are in `:core:terrain`.

- `SweepMode { AUTO, STRAIGHT, ALONG_SLOPE, FOLLOW_CONTOURS }`, `SweepRequest(polygon, spacingM, mode, bearingDeg?, startNear?)`, `TerrainSweepPlanner.plan(request, dem: DemGrid?, info: TerrainInfo?): SweepResult` (new failure `NO_ELEVATION`). `SweepPlanner.plan(...)` stays the straight-line engine.
- `SweepLine(index, track, points, closed, elevationM?, lengthM)`; `start`/`end` are derived. A closed line (a ring round a heap) has `closed = true`, first point equals last, and is walked in one direction.
- `SweepPlan(bearingDeg, spacingM, lines, mode, terrain: TerrainInfo?, estimatedSeconds)`; `TerrainInfo(sourceId, label, resolutionM, kind: NATIONAL | COARSE | WALKS, attribution)`. The preview shows `label` and `resolutionM` ("ČÚZK DMR 5G, 2 m", "Coarse, 30 m", "From your walks"). `SweepPlanner.estimate(...)` gives length and time per mode for the preview (`TerrainSweepPlanner.previewAll` returns one entry per mode, with the reason for the unavailable ones).
- Elevation data: `TerrainRepository.load(areaKey, polygon, walkSamples, fetchOnline)` returns `DemLoad.Ok(grid, info)`, `NeedsNetwork` (no cache, offline) or `Failed(reason)`. Fetching happens only when the UI calls it with `fetchOnline = true` (the "Get elevation for this area" button); the result is cached per area in `filesDir/terrain` and works offline afterwards. Source order: national DEM (when the area lies in a verified country) then coarse AWS Terrain Tiles then "from your walks" (`ElevationSamplesCodec`, `WalkElevation.grid`). One source per area, never mixed.
- Group: the shared plan carries the generated polylines, not DEM parameters (a member who joins in the field may have no DEM). `SweepPlanCodec.encode(plan, polygon, maxChars)` returns a compact ASCII string (0.5 m units, zigzag varints relative to the polygon's first vertex, Douglas-Peucker tolerance raised 1, 2, 4, 8 m until it fits) for `SweepPlan.params` key `p=`; `decode` rebuilds identical lines on every phone. The group core carries a plan over several events (`SweepPlanWire`, up to 250 000 parameter characters, deflated, 24 000 bytes per event); `PlanParams.MAX_BYTES` is 60 000 and `p=` gets what the other keys leave. When the encoder returns null (or the core throws `SweepPlanTooDetailedException`) the preview says "too detailed to share with the group" and Start stays disabled until wider spacing or another style is chosen. The same string is what a phone stores for an adopted group plan.
- Persistence: a running sweep stores the generated plan with `SweepPlanCodec` (area row or file), not the DEM parameters, so a restart never re-fetches or re-computes and every phone keeps the lines it started with.

Group constraint: every phone must walk identical lines, because claims and the split refer to line indices. Slope and contour lines depend on elevation data that another phone may not have (or may have from another source), so the shared plan carries the generated lines themselves (`SweepPlan.params` key `p`, see above and "Elevation-aware lines"), never the DEM parameters: a member who joined in the field accepts a contour plan without any elevation data. All modes work in an outing. A phone that cannot read the carried lines (newer format, damaged text, line count differs from the header) refuses the plan rather than walking different lines (`CoverageRepository.adoptGroupPlan` returns null). If the lines of a very large heap do not fit the 60 000-character parameter string even at the coarsest allowed decimation (a quarter of the spacing), a contour sweep does not start in an outing and the preview says why; straight lines are regenerated from whole-number spacing and direction.

## Area management and group proposals (UX)

**Defining an area** (Map layers > Areas > New area, four ways, all ending in the same editor and the same save step):

| Way | How | Result |
|---|---|---|
| Draw | Tap the map for each corner. Drag a corner (48 dp handle) to move it, tap it to delete it, tap or drag a midpoint handle to insert a corner. Fixed crosshair buttons ("Add corner here", "Move corner here") do the same without gestures. Undo / redo, live area and perimeter, a warning when edges cross. Save from 3 corners. | polygon |
| Walk the boundary | Start, walk round the dump, stop. The track is dropped where the accuracy is worse than 15 m, simplified (Douglas-Peucker, 2 m), closed and opened in the editor for a last touch-up. The altitudes of the walk are kept with the area. | polygon + elevation samples |
| Imported area | Tap a polygon of a visible imported layer, it is outlined, confirm. | polygon (label = layer name) |
| Circle | Centre = a tap, the map centre, the phone's position or the navigation target; radius slider (5-500 m). Becomes a 32-96 corner polygon. | polygon (kind = circle) |

Any saved area can be edited later with the same editor (Areas > row > Edit shape). Saving a changed shape keeps the name and the coverage already measured (coverage belongs to the ground, not to the area).

**Saved areas** (`survey_areas`): a list with name, size, percent covered (measured lazily, my surveys and the group's), last swept, and per row Show on map, Rename, Edit shape, Duplicate, Delete (with confirmation). Reachable from the layers sheet and from the sweep flow. They are part of the database, so a backup contains them; a restored database never starts with a phantom sweep (`sweepActive` and the group plan link are cleared in the backup copy).

**Plan preview** (bottom card, the map shows the lines in the same style as during the sweep): mode (disabled with a reason when there is no elevation data, with a "Get elevation for this area" action, or, in an outing, when the style's lines do not fit the shared plan: "too detailed to share with the group"), spacing (default from the detector footprint), direction (straight modes: a slider and, in the map's crosshair, the direction can be read off the lines), number of lines, total length, estimated time, already covered ground, a "count what is already covered" switch, Start. "Count what is already covered" does not remove lines (indices must stay equal on every phone): the progress lookup also uses the earlier surveys, so covered lines show as done at once.

**Group**: starting a sweep in an outing *proposes* it. Nobody's screen changes on its own: the others get a calm card "Petr proposes sweeping 'Halda 2' (12 lines, about 40 min)" with a preview and Accept / Not now. Accepting while another sweep runs asks for confirmation; declining keeps the current plan. The proposer's phone adopts at once. The active plan shows who proposed it. Tap a sweep line in an outing: "I'll take this line" (claim, `GroupCoverage.claimLine`) or "Release this line"; lines are drawn in the assignee's colour, mine are thicker, the next one is the thickest.

`SweepPlan.params` is a string of `key=value` lines (newline separated; unknown keys are kept, so the planner's own `p=` polylines live next to ours). Our keys: `n` area name (at most 40 characters), `eta` minutes, `m` mode, `c=1` when earlier coverage counts (`PlanParams`). The proposer is the event's writer (`SweepState.planWriter`, exposed as `GroupSweepPlan.proposer`). The shared ring has at most 500 points (the plan event's limit): a larger polygon is re-simplified before it is published.

**Saving, editing**: saved areas are rows of `survey_areas` (Room v14: `kind`, circle centre and radius, `lastSweptWallMs`, `elevationSamples`, `sweepPlan`, `groupProposerHex`). A backup is a snapshot of the whole database, so areas are in it already (the earlier note that they were not was wrong; a round-trip test now proves it); only the link to a group outing is cleared in the copy.

Declined and stopped plans are remembered across restarts (plan ids only, a private preferences file via `ProposalMemory`; an outing ending does not forget them), so a restart never re-asks.

Known limits of the current group core (reported, not worked around): the engine keeps one active plan per outing (the latest) with its claims and splits the lines over the whole roster, so a member who declined a newer plan still shows up in its split; a per-plan "accepted" event would let the roster be computed per plan.

## Elevation-aware lines

Walking up and down a steep dump at 45 degrees all day is the failure this section exists to prevent. A sweep line is a polyline; with elevation data the planner can make it follow the ground.

**Elevation data.** Per area, on the user's action ("Get elevation for this area"), the box of the polygon plus 40 m is fetched once and kept on the phone (`filesDir/terrain`, not the cache directory) so the plan made at home with signal works in the field without. Sources in priority order, one per area (vertical datums differ): a national raw-height service when the area is in a verified country (`docs/LIDAR_SOURCES.md`: CZ 2 m, NL 0.5 m, FR 0.5/1 m, PL 1 m, ES 5 m), else the coarse worldwide AWS Terrain Tiles (about 30 m, labelled "coarse"), else the altitudes recorded while walking the boundary (inverse-distance interpolation, labelled "from your walks"). Never more than 2000 x 2000 cells, 40 s timeouts, one request per area, no bulk download. The preview shows the source, the resolution and the licence credit.

**Modes** (`TerrainSweepPlanner`): *Straight lines* (the original planner); *Along the slope*: the same straight lines turned to the dominant contour direction, i.e. across the mean gradient, found by averaging the gradient's axis (doubled angle) so the two flanks of a ridge reinforce each other; cheap and fine with a coarse model; *Follow contours*: level paths. *Automatic*: no elevation or mean slope under 8 degrees is straight, a one-directional slope (axis coherence of at least 0.75) is along the slope, anything else (heaps, benches, several peaks) is contours.

**Follow contours, how and why.** The DEM is resampled to a metre grid (cell = max(native, spacing/3)), smoothed with a Gaussian of sigma = spacing/2 (micro relief the detector cannot use is ignored; NaN-aware at the data edge) and contoured with marching squares; contours are clipped to the polygon (holes respected) and simplified to 1 m (Douglas-Peucker). *Which levels:* the step to the next level is first estimated as spacing x sin(slope), which is the surface distance between two levels on a plane (distance = dz / sin(slope)); the estimate is then corrected by measuring the 3D distance from the new contour to the previous one and keeping the 95th percentile within 10 % of the spacing. A fixed elevation step would be wrong in both directions (steep ground would be oversampled, gentle ground left with gaps); an offset-curve (geodesic distance field) approach would give exact spacing, but its lines drift away from level as soon as the slope varies, which is what the user wants to avoid. Measuring the worst gaps rather than the mean makes the steeper parts a little denser than needed: a gap means missed ground, extra length does not. A shelf between two benches is stepped over. *Flat ground* (under 5 degrees) has no usable contours: it is swept with straight lines clipped to the flat ground (a plateau, a pit floor, the field in front of a heap). *Rings and lines:* closed contours are rings (walked in one direction, starting at the vertex nearest the previous line, `closed = true`), open ones are walked back and forth in level order (ends chosen nearest). The whole walk is ascending or descending, whichever needs shorter transitions. Contours shorter than max(2 x spacing, 6 m) are noise and dropped. The planner is deterministic.

**Estimate.** Walking time uses Tobler's hiking function on the elevation data, 6 exp(-3.5 |s + 0.05|) km/h with s the slope along the path, including the transitions between lines; without elevation the flat pace (5 km/h). The preview shows length and time per mode.

**Progress, cues, split.** A line is done when 80 % of its sample points (every 1.5 m along the polyline) lie on covered cells; off-line distance is the distance to the nearest point of the polyline (not to a chord), and a closed ring has no ends to ignore. The spoken cue says "Ring 3 of 9, about 2 metres higher" (whole metres of ground height change from the previous line of this walker, only when the plan has elevation and the change is at least a metre; "Line ..." for open lines). The group split is by line index, unchanged.

**Group.** The shared plan carries the *generated polylines*, not the DEM parameters: a member who joins in the field may have no elevation data, and two different cached models would give different lines for the same plan (and the claims and splits refer to indices). `SweepPlanCodec` deflates zigzag-varint deltas in 0.5 m units relative to the polygon's first vertex into `params` key `p`; the encoder raises the Douglas-Peucker tolerance (none, 1, 2, 4, 8 m) until the text fits the budget and refuses otherwise (the UI then says the plan is too detailed for the group and asks for wider spacing). A 16-ring cone takes under 1.5 KB (tested). Straight plans travel the same way when they fit (and are regenerated from whole-number spacing and direction when not), so a later planner change can never give two phones different lines. A running sweep stores the same string with the area, so a restart keeps exactly the lines that were started.

**Limits.** The raw-height services are national and a few are incomplete (LiDAR HD in France); the coarse fallback cannot see a 20 m dump, so "along the slope" is the more honest mode there. Contours on a heap smaller than about four spacings come out as one or two rings. Walk elevation covers only where the walk went (the rim, not the middle). The ground model is not corrected for vegetation (a terrain model is used where offered; Terrarium is a mixed product). Vertical datums differ between sources, so only relative heights ("2 metres higher") are ever spoken or shown.

**"Get elevation" in the app.** One `TerrainSource` (`DemTerrainSource`, wired in `CoverageSweepViewModel`) serves the whole chain: opening the preview reads only what is on the phone (a saved copy, else the walked boundary's altitudes); the button runs national model, then coarse worldwide tiles (progress shows the source being asked), saves the result per area (`filesDir/terrain`) and the card then says "Elevation saved for offline use · source resolution". A failure is reported by kind (no connection / no service has heights here / area too large / no recorded altitudes) and, when the boundary walk has altitudes, the plan carries on with them and says so. Deleting an area forgets its copy. With elevation loaded and a mean slope of 8 degrees or more (the planner's own line for Automatic) Automatic is selected and the card says in one line why.

**Trip sharing.** A trip file may carry the saved areas the shared walks were made in (`areas.geojson`, see `docs/IMPORT_FORMATS.md`); the import offers to add them and skips identical ones.

## Navigate to

Everything that can be navigated to ends up as one `MapFocus.Target` (`NavKind`: find, detector, waypoint, map point, member, place), shown by the existing `NavigateToFindCard`. Entry points: the find callout and the find detail, the callout of an imported waypoint, the long-press dialog ("Navigate here"), the detector's last position, community places, and `MapViewModel.navigateTo(NavTargets.member(id, name, at))` for group members. A member target (`liveId`) follows `AppGraph.navLiveTargets`, which the coverage view model fills from the group presence. It works offline (distance and bearing are computed on the phone). Optional voice guidance (`NavAudioGuide`): at the start, when the distance has dropped to 60 %, when the direction band changed (at most every 8 s), every 45 s while moving, once on arrival.

## Group mode

| Contract (group-core, section 6.5 of GROUP_MODE.md) | Used how |
|---|---|
| `CoverageSink.publish(gridId, cells)` | `catchUp` hands the new cells of the running session to it (group-core batches them into `CoverageCells` events). Duplicates are harmless: the set only grows. |
| `CoverageSource.remoteCells()` | The controller keeps a bounded grow-only set per member (grid `wm-z23` only), draws it in the member's colour and unions it into the area percent and the line progress. Cells that arrive after a reconnect are just more cells: the sync catches up by itself. |
| `SweepSplit.assign(lineCount, members, claims, weights)` | The only split used: every phone calls it with the same plan and roster. A member silent for more than 10 minutes drops out of the roster, so their remaining lines fall to the rest without any event. |
| `GroupRepository.publishSweepPlan` / `sweep` | Starting a sweep in an outing publishes the plan as whole numbers (spacing in metres, bearing in degrees, line count, polygon); the latest plan of the outing starts on every phone (`adoptGroupPlan`, no start hint, so the lines are identical). Stopping a shared plan locally does not restart it; a newer plan does. |

The adapter over `GroupRepository` is `GroupCoverageAdapter`; `InMemoryGroupCoverage` is the fake used in tests.

## Not done / limits

Manual line claims are plumbed (`GroupCoverage.claimLine`, claims win in `SweepSplit`) but there is no button yet. Walking-speed weights are not measured (equal split). Coverage counts only GPS-tagged samples, so a survey without a position marks nothing. Nothing here has run on a phone.

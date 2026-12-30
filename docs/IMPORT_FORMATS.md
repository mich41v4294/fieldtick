# FieldTick Import Formats

FieldTick registers as an Android Share (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`) and Open-With (`ACTION_VIEW`) target labelled **Import into FieldTick** (localized in English, Czech, and Slovak).

All incoming files are copied to app-private cache (`cacheDir/import_staging/`), hashed with SHA-256, and **sniffed by content** — declared MIME types and filenames are never trusted as proof of format.

## Supported Formats

| Format | Detection (content sniff) | Behaviour |
|---|---|---|
| **FieldTick backup ZIP** | ZIP magic + `manifest.json` + `database/fieldtick.db` | Validates archive and calls `BackupSource.stageRestore()`. **Never** auto-applies or restarts; user must confirm and restart in Settings › Backup. |
| **Shared trip** (`.fieldtick`, MIME `application/vnd.fieldtick.trip+zip`) | ZIP magic + `manifest.json` with `"format": "fieldtick.trip"` (and no `database/` entry) | Preview (sessions, finds, photos, author, date range, what is new), then either **merges** the trip into the records (private, marked "From …") or adds it as a toggleable **map layer** only. Deduplicates by UUID. See [Shared trips](#shared-trips-fieldtick). |
| **Detector settings snapshot** (`fieldtick.detector-settings` v1) | JSON object with `"format": "fieldtick.detector-settings"` | Routes to Detector restore-preview flow (never writes directly to hardware) or saves into app snapshot storage (`.fieldtick-settings.json`). |
| **RadiaCode track** (`.rctrk` TSV / iOS JSON) | Leading `Track:` header (TSV) or JSON object with `"markers"` | Imports as a new completed session with `EventKinds.IMPORTED`, preserving device model/serial. Deduplicates via SHA-256 content hash (overrideable). |
| **Safecast bGeigie log** (`.LOG`) | First non-`#` line is a `$BNRDD` / `$BMRDD` / `$BGRDD` / `$BNXRDD` record | Imports as a new completed session (`EventKinds.IMPORTED`); every line's NMEA checksum is validated, CPM is converted to µSv/h. See below. Same content-hash de-duplication as RadiaCode tracks. |
| **GPX 1.1 / OSMAND map layer** (`.gpx`) | XML root `gpx` | Creates a reusable custom map layer with points, areas, routes and tracks. Deduplicates via SHA-256 content hash (overrideable). |
| **Gamma spectrum XML** (RadiaCode / BecqMoni & ANSI N42.42) | XML root `ResultDataFile` or `RadInstrumentData` | Saves spectrum snapshot(s) including optional background spectrum. Rejects `<!DOCTYPE` and `<!ENTITY` before parsing. |
| **RadiaCode spectrogram** (`.rcspg`) | Text whose first line starts with `Spectrogram:` | Adds the rows to the recorded walk that overlaps it most in time (a spectrogram has no position: import the `.rctrk` first) as the walk's spectrum along the walk. Refused when no walk overlaps or the walk already has slices for that time. |
| **Images** (JPEG, PNG, WebP, GIF, HEIC, AVIF) | Magic bytes | Reads EXIF GPS/timestamp; lets user attach to an existing find or create a new find at EXIF GPS. Strips EXIF metadata by default when privacy-by-default is enabled. |
| **App settings** (`fieldtick.app-settings` v1) | JSON object with `"schema"` or `"format": "fieldtick.app-settings"` | Shows field-level diff preview, supports selective section import, ignores secret-like/unknown keys. Exported via Settings › Backup (`.fieldtick-app-settings.json`). |
| **Detector config envelope** (`fieldtick.detector-config` v1) | JSON object with `"schema": "fieldtick.detector-config"` | Validates and applies through the `DetectorConfigPlugin` mechanism used by audio-input, configurable text-line and generic JSON HTTP driver profiles. |

## Size limits

<!-- BEGIN GENERATED: import-size-caps -->
Generated from `ImportSizeCaps` (`feature/importer`) and `GpxReader`; do not edit by hand. Run `./gradlew generateDocs` after changing a cap.

| Content | Size cap |
|---|---|
| FieldTick backup ZIP | 512 MiB (2 GiB uncompressed inspection cap, at most 10,000 entries) |
| FieldTick trip file (`.fieldtick`) | 256 MiB (1 GiB uncompressed, at most 10,000 entries) |
| Settings, detector settings and detector config JSON | 1 MiB |
| RadiaCode track, TSV; Safecast bGeigie log | 32 MiB |
| RadiaCode track, iOS JSON | 16 MiB |
| GPX 1.1 / OSMAND map layer | 200 MiB (209,715,200 bytes) |
| Gamma spectrum XML (RadiaCode / BecqMoni, ANSI N42.42) | 16 MiB |
| Images | 32 MiB |
| Anything else (rejected after sniffing) | 16 MiB |
<!-- END GENERATED: import-size-caps -->

## GPX / OSMAND custom map layers

The GPX handler accepts GPX 1.1 documents and their OSMAND extensions. It uses streaming XmlPull parsing (the parser Android ships; StAX is not available on Android),
rejects `DOCTYPE`/`ENTITY` declarations and external entities, and reports invalid individual items without
discarding valid siblings. A file with no importable geographic items is rejected.

Supported content includes:

- Document metadata, author/copyright/link information, keywords, bounds and timestamps.
- Waypoints, route points and track points, including names, descriptions, elevation, timestamps,
  links, GPS accuracy fields and common speed/heading extensions.
- Multiple routes and tracks, with separate track segments preserved as separate lines.
- OSMAND point groups, colours, widths, line styles, icons and common visibility settings.
- Extension polygons/areas, with rings closed for GeoJSON rendering.
- Unknown extension values and semantic extension XML are retained in the model and in the original
  source bytes stored with the layer.

The original GPX bytes are persisted as a **file** (`filesDir/map-layers/layer-<uuid>.gpx`, streamed file-to-file
from the staged import, never held in memory); the `custom_map_layers` Room row keeps only metadata
(name, source label, file name, size, visibility) - since DB v6. Earlier versions stored the XML as a BLOB, which an
Android cursor cannot read back above ~2 MiB (`SQLiteBlobTooBigException`), so large layers imported but never
loaded; the v5 -> v6 migration moves existing BLOBs out in 1 MiB pieces and keeps (flags) any row it cannot move.
Deleting a layer deletes its file; unreferenced files are swept at app start.
**Backups and group results:** the database inside a backup ZIP contains `outing_archives` (DB v17), the non-secret summary of group outings (display names, shared finds, per-member totals, pseudonymous keys) so past leaderboards survive a restore. All `group_*` tables are emptied in the backup, so it holds no group keys, identities, events or friends' tracks; a restored phone is a fresh group member and keeps the results only.

**Backups:** the backup archive (`BackupSource`) includes `filesDir/map-layers/` (the `map-layers/` entries, added with
DB v6; archives made before that simply contain none), so a restore brings back both the layer rows and their files.
The SHA-256 content hash
is the dedupe key; the preview offers an explicit **import anyway** option for a duplicate. Custom
layers are independent of recording sessions and can be shown or hidden from the Map layers sheet.

On the Map tab a visible layer is drawn one of two ways, chosen by size. **Small layers** (file up to
`CustomLayerLoader.BIG_LAYER_BYTES`, 6 MiB, and at most <!-- BEGIN GENERATED: import-max-drawn-points -->5,000<!-- END GENERATED: import-max-drawn-points --> points, `CustomLayerLoader.MAX_DRAWN_POINTS`) are parsed on a
background thread from their file (`GpxReader.readForMap`: geometry, name, symbol, type, colour/icon extensions and,
for waypoints only, `desc`, `cmt`, links and extension values for the tap details), cached by content hash and turned
into GeoJSON with full per-point styling and areas (no description text goes into the GeoJSON; a tap looks the point up).
**Big layers** - a million waypoints or a multi-hundred-thousand-point track, 100+ MiB - are never held in memory.
On first display (this also migrates layers imported by earlier versions; nothing happens at import time) a spatial
index is built once from the stored file on a background thread, with a progress card on the map, into
`noBackupFilesDir/map-layer-index/` (derived data: not backed up, rebuilt if missing or if the layer content changes,
deleted when the layer is removed). The index (`core/export` `layerindex`) is a memory-mapped file holding

- all waypoints sorted by Web-Mercator Morton code (a quadtree in one array; any viewport is a handful of binary
  searches), with E7 coordinates, a colour id (point, group or layer colour) and an offset into a records blob. Each
  waypoint's details are parsed once while indexing (see *Point details* below) and stored as a bounded record
  (name first, so search reads only that; at most 24,000 bytes, whole fields and links are left out beyond it, never
  cut); they are read only when a point is tapped. Index format version 3; an older index (version 1 kept the raw
  description clipped to 1,200 bytes) is rebuilt automatically;
- precomputed grid clusters per zoom level (cell count + centroid, about 64 px cells), whose counts always sum to the
  number of points;
- routes and tracks with a Douglas-Peucker importance per vertex, so one array serves every zoom level (about one
  pixel of tolerance, clipped to the viewport).

The map asks the index only for what is visible, 120 ms after the camera stops: up to about 6,000 individual points,
clusters when more would be on screen, and simplified lines. Tapping a point opens its details (below); tapping a
cluster zooms in. Heap use is bounded by the point count only while the index is built
(about 24 bytes per waypoint, names are spooled to disk); drawing a 1M-point layer needs essentially no heap. Per-point icons and OsmAnd extension polygons are drawn only for small layers. A layer whose file is missing or
damaged (also: the index could not be built, e.g. out of memory or storage) is skipped with a message naming it; the
other layers still draw, and the file stays stored (and backed up).

**Areas (polygons).** GPX has no polygon element, so a track segment is treated as an area when it has at least 4 points
and ends on its start point (within 0.5 m), or within 3 m when the file also has waypoints typed `Area...` (the centroid
markers such exports add). Open lines - for example multi-segment adit lines - and routes are never areas. The import
preview shows how many areas and lines were found and offers **Import areas (polygons)** (on by default); off skips the
rings entirely, which also makes a polygon-heavy file index faster and smaller (the `Area` marker waypoints stay as
points). The choice is stored beside the layer file (`<layer>.gpx.opts`, so it is backed up with it). Areas draw as a
semi-transparent fill plus outline under the points, in the `osmand:color` of the track when present.

### Point details: names, fields and photos (OsmAnd-style GPX)

Tapping a waypoint of an imported layer opens a details card that reads the same for small and indexed layers
(`PointRecord` / `DescriptionHtml` in `core/export`):

- **Title:** the waypoint's `<name>`. Without one, a name field from the description or extensions (`name`, `title`,
  `nazev…`, `názov…`, `name_…`, `ftr_name`, …; never a map-sheet field such as `topo_name`), then the `<type>` (not an
  OsmAnd `Area …` group), then a kind field (`ftr_type`, `druh…`, `type`), else the coordinates.
- **Fields:** every `<b>key:</b> value` pair of the description, two-cell table rows, and every extension value except
  styling (OsmAnd's `icon`, `color`, `background` and other appearance settings, Garmin `gpxtpx:*`, Locus and similar),
  shown as label/value tiles with the labels exactly as the file writes them, in file order. An extension that repeats
  a description field (same label, same value) is shown once; the same label with a different value is shown under its
  full name (for example `osmand:bis_id`). A value that is purely a decimal number is shown without trailing zeros
  (`489.00000000` as `489`, `2.50` as `2.5`); identifiers with leading zeros, codes, dates and text are left as written.
  Plain-text descriptions and `<cmt>` are shown as written.
- **Photos:** `<img src>` and `<a href>` links whose text or address says photo/image (for example `Photo 1`, `.jpg`,
  `type=photo`), GPX `<link>` elements with an `image/…` `<type>` or an image file name, and GDAL list fields of image
  addresses. They show as a small scrolling gallery that is **downloaded from the host the file names only when the
  user opens that point** (https only, at most 15 MB per photo, kept in a 64 MB cache; see PRIVACY.md section 3), with
  a full-screen viewer and "open in browser". Other links show as chips that open in the browser.
- **Safety:** the description is never rendered as HTML (no WebView, nothing runs): one bounded forward scan decodes
  entities, keeps the text of `<b>`, `<br>`, `<p>`, `<a>`, `<img>`, tables and lists, drops `<script>`/`<style>`
  bodies and comments, and strips every other tag. Only `http`/`https` addresses are kept (no `javascript:`, `file:`,
  `content:`, `data:` or user-info hosts). At most 64,000 characters of a description, 300 fields, 120 links.

**Writing your own files.** The standard FieldTick follows is OsmAnd's
[GPX specification](https://osmand.net/docs/technical/osmand-file-formats/osmand-gpx) on top of
[GPX 1.1](https://www.topografix.com/GPX/1/1/). What that standard defines for a waypoint, and what FieldTick does
with it:

| Element (OsmAnd / GPX 1.1 standard) | FieldTick |
|---|---|
| `<name>` | Title (also searchable on the map) |
| `<desc>`: OsmAnd allows HTML here (`<b>`, `<i>`, `<p>`, `<br/>`, `<a>`, `<img>` and more), escaped as XML text (`&lt;b&gt;`, `&amp;`) | Text, fields and photos (see below); FieldTick also accepts a CDATA section |
| `<link href="…">` (GPX 1.1 `linkType`, with optional `<text>` and `<type>`); OsmAnd shows an image when the address points to an image file | A photo when its `<type>` is `image/…`, its address ends in an image extension or its text says photo/image; otherwise a link chip. Several `<link>` elements are fine |
| `<type>`: the OsmAnd waypoint group, styled by `<osmand:points_groups><group name color icon background/>` in the file's `<extensions>` | Group colour; fallback title |
| `<extensions>`: `osmand:icon`, `osmand:color` (hex or name), `osmand:background` (`circle`, `square`, `octagon`) | Marker colour only; not shown as fields |
| `<extensions>`: other `osmand:` elements, such as `osmand:name_-_<lang>` or a data column a converter wrote | Shown as fields |
| `<cmt>` (GPX 1.1) | Extra text |

What FieldTick does **beyond** the standard (its own reading of ordinary HTML, which OsmAnd simply renders as
formatted text):

- A description line of the form `<b>key:</b> value` (one per line, lines separated by `<br/>`) becomes a field tile
  labelled `key`; so does a two-cell table row. Everything else stays text.
- An `<a href="…">` whose text says photo/image (`Photo`, `Photo 2`, `Foto`, `Obrázek`, …) or whose address points to
  an image is treated as a photo; other `<a href>` links become link chips.
- Any other simple extension element (for example GDAL's `ogr:*`, below) becomes a field tile.

For photos, prefer the documented ways: one `<link href>` per photo pointing at the image, or `<img src>` in the
description HTML. An example with made-up values, which OsmAnd shows as a formatted description with a linked photo
and FieldTick as field tiles with a two-photo gallery:

```xml
<gpx version="1.1" creator="example" xmlns="http://www.topografix.com/GPX/1/1"
     xmlns:osmand="https://osmand.net/docs/technical/osmand-file-formats/osmand-gpx">
  <wpt lat="50.1234" lon="14.5678">
    <name>Old adit No. 3</name>
    <desc>&lt;b&gt;kind:&lt;/b&gt; adit&lt;br/&gt;&lt;b&gt;length:&lt;/b&gt; 120 m&lt;br/&gt;&lt;b&gt;mineral:&lt;/b&gt; fluorite, baryte&lt;br/&gt;&lt;img src="https://photos.example.org/adit3-portal.jpg" alt="Portal"/&gt;</desc>
    <link href="https://photos.example.org/adit3-dump.jpg"><text>Photo 2</text><type>image/jpeg</type></link>
    <type>Adits</type>
    <extensions>
      <osmand:icon>tunnel</osmand:icon>
      <osmand:color>#d97706</osmand:color>
      <osmand:background>circle</osmand:background>
    </extensions>
  </wpt>
</gpx>
```

Photo addresses should be `https` (the app permits no cleartext traffic; an `http` photo is offered as a browser
link) and stable links to the image itself or to a script that returns it.

**Tools that produce it:**

- **OsmAnd** itself: its favourites and track exports are GPX with the `osmand:` extensions and point groups of its
  [GPX specification](https://osmand.net/docs/technical/osmand-file-formats/osmand-gpx).
- **GDAL/OGR** (`ogr2ogr`, [GPX driver](https://gdal.org/en/stable/drivers/vector/gpx.html)), from a Shapefile,
  GeoPackage, GeoJSON or CSV. This is GDAL's own convention, not OsmAnd's: with
  `ogr2ogr -f GPX -dsco GPX_USE_EXTENSIONS=YES out.gpx in.gpkg` every attribute column that is not a GPX element is
  written as an `<ogr:column>` extension (namespace `http://osgeo.org/gdal`), which FieldTick shows as field tiles
  (OsmAnd does not show them). Rename a column to `name` (and one to `desc`) to fill those GPX elements, for example
  `ogr2ogr -f GPX -dsco GPX_USE_EXTENSIONS=YES out.gpx in.gpkg -sql "SELECT *, site AS name FROM mylayer"`.
  List columns come out as `(count:item,item)`, for example `(1:https://…)` or `(0:)` for none; FieldTick reads image
  addresses in such lists as photos.
- Any script that writes GPX 1.1 with an HTML description as above (escape `<`, `>` and `&` as XML).

The renderer displays generic points, lines and polygons. It does not create finds, sessions,
navigation routes or offline map downloads. OSMAND features without a corresponding renderer—such as
3D visualisation, arrows, split settings and colour palettes—remain preserved but are not rendered;
the preview lists these unsupported features instead of implying full OSMAND rendering support.

## RadiaCode app exports

FieldTick reads the exports of the official RadiaCode app (Android and iOS). The layouts below are what the readers
(`RcTrackReader`, `SpectrumXmlReader` in `core/export`) implement; the writers reproduce real Android exports byte for byte.

- **Track `.rctrk` (Android)** - tab-separated: line 1 `Track: <name>\t<serial>\t<comment>\tEC`, line 2 the column header
  `Timestamp Time Latitude Longitude Accuracy DoseRate CountRate Comment` (extra/newer columns such as temperature are tolerated),
  then one row per sample. `Timestamp` is a Windows FILETIME (100 ns ticks since 1601), `Time` is UTC, dose rate is in µR/h
  (100 µR/h = 1 µSv/h). Rows that cannot be parsed are skipped and counted in the preview.
- **Track (iOS JSON)** - a JSON object with a `markers` array; units follow the file's own flags.
- **Spectrogram `.rcspg`** (`RcspgFormat` in `core/export`; read by `RcspgImportHandler`, written by the session screen's "Export spectrogram") - UTF-8, LF,
  tab-separated. Line 1: `Spectrogram: <name>\tTime: <yyyy-MM-dd HH:mm:ss>\tTimestamp: <FILETIME>\tAccumulation time: <s>\tChannels: <n>\tDevice serial: <serial>\tFlags: <n>\tComment: <text>`.
  Line 2: `Spectrum: ` and the detector's accumulated spectrum from before the recording as space-separated hex bytes, little-endian: u32 time in s, three f32
  calibration coefficients (a0, a1, a2, stored lower-edge convention), then one u32 per channel. Then one row per interval: `<FILETIME>\t<duration s>\t<counts of channel 0>\t<channel 1>...`
  with trailing zero counts left out (read back as zeros). Inferred, not documented: rows are the counts of the interval (not a running total) and their timestamp is the
  interval's end; the header `Time` is for people only (FieldTick writes UTC) and is ignored on reading. One calibration serves the whole file, so on export the slices of a walk
  are rebinned onto the calibration of the longest-measured one (counts rounded, total kept; slices of another channel count are left out). The writer sets `Flags` bit 0 for a
  recording without gaps or detector resets. Limits: 64 MiB, 200 000 rows, 16 384 channels; malformed files fail with a message. Layout facts follow the MIT-licensed
  [ckuethe/radiacode-tools](https://github.com/ckuethe/radiacode-tools) (`rc_files.py`, `rcspg_from_json.py`) and what the official apps export; the fixtures and fuzz seeds are synthetic.
- **Spectrum XML** - `ResultDataFile` documents (`FormatVersion`, `EnergySpectrum`, optional `BackgroundEnergySpectrum`,
  energy calibration polynomial, live/real time, serial) and ANSI N42.42 `RadInstrumentData`, including the CDATA variants.

Sources and caveats: RadiaCode does not publish a byte-level spec of these files. The layouts were reverse-engineered from real
exports of the official app (not redistributed; the fixtures in `core/export/src/test/resources/fixtures/` are synthetic). Public
confirmation is limited to the official [Android app user manual](https://downloads.radiacode.com/EN/RC-10x_Android.pdf), which says
the native `.rctrk` is a text format that can be re-imported on another phone and that JSON exports use the same `.rctrk`
extension, and a [conference handout](https://conferences.iaea.org/event/449/contributions/40760/attachments/22445/39052/251118_RadiacodeHandout.pdf)
describing the track contents (time, count rate, dose rate, position). Column names, the FILETIME timestamp and the iOS JSON key
layout are therefore **not independently verifiable from public documents**; unknown columns/keys are ignored, never guessed.

## Safecast bGeigie logs

Logs from bGeigie Mini / Nano / Nano X devices (SD card `.LOG`, or files downloaded from the Safecast API) are NMEA-style text:

```
# NEW LOG
# format=1.2.6nano
$BNRDD,300,2012-12-16T17:58:31Z,30,1,116,A,4618.9612,N,00658.4831,E,443.7,A,5,1.28*hh
```

| # | Field | Used as |
|---|---|---|
| 0 | `BMRDD` Mini, `BGRDD`, `BNRDD` Nano, `BNXRDD` Nano X | device model + conversion factor |
| 1 | device id | session device serial |
| 2 | ISO-8601 time (UTC) | sample time |
| 3 | counts per minute (CPM) | `cps = CPM / 60`; dose rate = CPM / factor |
| 4, 5 | counts in last 5 s, total counts | ignored |
| 6 | counter validity `A`/`V` | `V` rows are skipped (counted) |
| 7-10 | latitude `DDMM.MMMM`, `N`/`S`, longitude `DDDMM.MMMM`, `E`/`W` | position (decimal degrees, S/W negative) |
| 11 | altitude (m) | sample altitude |
| 12 | GPS validity `A`/`V` | `V` keeps the reading **without a position** |
| 13, 14 | satellites, HDOP | not stored |

- **Checksum:** NMEA 0183 style - XOR of every character between `$` and `*`, two hex digits after `*`. Rows with a wrong or missing
  checksum are skipped and counted in the preview. Verified against real public log lines (Safecast/bGeigieNanoKit issue 16).
- **Invalid fixes:** a void GPS flag, minutes >= 60, out-of-range latitude/longitude, a bad hemisphere letter or exactly 0,0 all
  produce a reading without position (it still counts for statistics but is not drawn on the map).
- **CPM to µSv/h:** Nano / Nano X use **334 CPM per µSv/h** (LND 7317 tube, Cs-137, Safecast bGeigie Nano specifications);
  Mini / generic bGeigie use **350 CPM per µSv/h** (Safecast tile-map methodology, `CPM/350`). The factor is written into the session
  note. The two sources disagree for the Nano, so treat the result as an estimate (about +/-10 % typical per Safecast).
- **Not supported:** Pointcast (`$PNTDD`) and CzechRad (`$CZRDD`) rows - they share the layout but their calibration factors are not
  documented in a source we could confirm.

Sources: [bGeigieNanoKit README](https://github.com/Safecast/bGeigieNanoKit/blob/master/README.md) (field list),
[safecastapi `bgeigie_import.rb`](https://github.com/Safecast/safecastapi/blob/master/app/models/bgeigie_import.rb) (header names, field
indices, `A`/`V` flags), [bGeigie Nano specifications](https://github.com/Safecast/bGeigieNanoKit/wiki/Specifications) (334 CPM per µSv/h),
[Safecast map methodology](https://map.safecast.org/methodology.html) (`CPM/350`). The README's example line shows checksum `6D`, which
does not match the NMEA XOR of its own text (`58`), so tests use real lines from the public issue tracker instead.

### Export: Safecast-ready `.LOG`

Records › Export (session sheet) › **Safecast log (.LOG)** writes the walk as a bGeigie Nano log (`BgeigieLogWriter`, the counterpart of the
reader, same `$BNRDD` layout and checksum). The user uploads the file at safecast.org (account, moderation) themselves; the app makes **no
network request**. The file contains the track: the sheet's "Trim start and end" applies like for every other export.

- **Rows:** one per 5 s (the bGeigie's own cadence), written on the last fixed sample of each 5 s slot, UTC `yyyy-MM-ddTHH:mm:ssZ`.
  Samples without a usable position (not finite, out of range, exactly 0/0) are skipped; no row is written with a made-up position.
  A walk with no fix at all is refused with the "needs GPS" message.
- **Coordinates:** `DDMM.MMMM` / `DDDMM.MMMM` with `N`/`S`, `E`/`W` (a minute value that rounds to 60 carries into the degrees); GPS flag `A`.
- **CPM is derived, not counted:** mean dose rate of the preceding 60 s of fixed samples x **334 CPM per µSv/h** (the Nano / LND 7317
  factor the reader uses the other way round); the 5 s field is the current rate per 5 s and the total a running sum; the counter flag is
  `A` for a nonzero CPM. For a detector other than a bGeigie this is an estimate that is comparable to a Nano only for Cs-137-like
  spectra, so the in-app description and the file's `#` comment say so. Safecast's own importer accepts any `$BNRDD` row with valid
  flags (see below) and its tile map divides by 350 for all bGeigies, so the uploaded values are an approximation either way.
- **Header:** `# NEW LOG`, `# format=1.2.9nano` (the importer takes the version from it), `# deadtime=off`, then `# generator=` (with the
  334 factor) and `# detector=` model comments; the importer ignores comments.
- **Device id:** a made-up number 900000..999999 derived from the serial's hash (the serial itself is never written); satellites `0`
  (unknown), HDOP = fix accuracy / 5 m (`0.00` if unknown), altitude `0.0` if unknown. **File name:** device id + UTC month + day +
  `.LOG` (like the device's `21080716.LOG`).
- **Safecast's side (public source: `bgeigie_import.rb`):** lines need >= 13 fields, a known header, ISO date, `A`/`V` flags, parseable
  coordinates; no file-name or size rule. Auto-approval additionally wants CPM 1..120, at most 50 % void-GPS rows and a device id with
  prior approved imports, so a first upload from a new device id waits for manual moderation. Safecast documents no calibration for
  non-bGeigie devices; whether they accept such data is their decision, which is why the app only produces the file.

## Shared trips (`.fieldtick`)

Server-less sharing of a prospecting trip between friends: **Records › Share trip…** (one session, via the export sheet) or **long-press sessions in Records** to select several, then the share icon. The result is one file that is sent with the normal Android share sheet (or saved with "Save to…"). There are no accounts and no network: nothing leaves the phone unless the user sends the file ("no data collected" stays true).

### File layout

A ZIP archive (extension `.fieldtick`, MIME `application/vnd.fieldtick.trip+zip`; saved with `application/octet-stream` so storage apps keep the extension):

```
manifest.json            required, <= 64 KiB
sessions/<uuid>.json     one per session (the entry name is the session UUID)
finds.geojson            RFC 7946 FeatureCollection, one Point per find (geometry null when a find has no position)
photos/<find-uuid>-<n>.jpg   optional, downscaled (long edge <= 1600 px) JPEGs without EXIF/GPS/XMP/comments
voice/<find-uuid>-<n>.m4a    optional voice notes (AAC in MP4), only when the sender ticked "Include voice notes"
spectra/<uuid>.json      optional gamma spectra
areas.geojson            optional: the saved survey areas the sessions were walked in (Polygon features: `name`, `kind` = polygon or circle; holes as further rings)
```

`manifest.json`:

```json
{"format":"fieldtick.trip","formatVersion":1,"appVersion":"1.0.0","createdAtMs":1766500000000,
 "createdAt":"2026-12-23T14:26:40Z","tripUuid":"<uuid>","title":"Krušné hory","author":"Honza",
 "positions":"exact","roundedToM":0,"sessionCount":2,"findCount":5,"photoCount":3,"voiceNoteCount":0,"spectrumCount":1,
 "startMs":1766400000000,"endMs":1766490000000}
```

`author` is optional, typed by the user in the share sheet (empty by default) and remembered on that device only. It is a display name, never an account, e-mail or device id. `tripUuid` is derived from the sorted session UUIDs, so re-sharing the same selection yields the same id. `formatVersion` is checked: a file from a newer format is refused with "update the app" instead of being half-read.

`sessions/<uuid>.json` is the app's own session JSON, **columnar** (one array per column, `null` for a missing value). It is used instead of GPX because it also keeps samples without a GNSS fix, count-rate errors and the session background, which a GPX track cannot carry:

```json
{"uuid":"…","name":"…","note":"…","startMs":…,"endMs":…,
 "device":{"model":"RadiaCode-110","driver":"radiacode"},
 "background":{"cps":3.5,"microSvH":0.12,"capturedAtMs":…},
 "stats":{"maxDoseRateMicroSvH":…,"maxCps":…,"doseMicroSv":…,"distanceM":…},
 "samples":{"wallMs":[…],"cps":[…],"cpsErrPct":[…],"doseRateMicroSvH":[…],"doseRateErrPct":[…],
            "lat":[…],"lon":[…],"accuracyM":[…],"altitudeM":[…]}}
```

Units: µSv/h, cps, metres, epoch milliseconds UTC; coordinates in decimal degrees (WGS 84) with 7 decimals (about 1 cm), doses with 6. Every array has the length of `wallMs`.

`finds.geojson` feature `properties`: `uuid`, `sessionUuid`, `name`, `note`, `timeMs`/`time`, `doseRateMicroSvH`, `cps`, `ratioBackground`, `accuracyM`, `deviceModel`, `photos` (entry names), `voiceNotes` (list of `{entry, name, durationMs, createdMs}`, only with voice notes in the file), `spectrumUuid` and an informational `rock` summary (score, net cps, contact dose rate, ratio, isotope hint). The importer does not recreate rock measurements, so a friend's rock scores never mix into your leaderboard.

`spectra/<uuid>.json`: `uuid`, `findUuid`, `sessionUuid`, `name`, `note`, `startMs`, `endMs`, `realTimeS`, `liveTimeS`, `deviceModel`, `counts` and `calibration`, the energy polynomial `[a0, a1, a2]` (keV, ANSI N42 convention: channel `i` spans `[i, i+1)`, its centre is at `i + 0.5`), with a fourth term `a3` only for a cubic calibration (KC761); readers accept three or four values, so files without a cubic stay readable by older versions. Optional `calibrationSource` says which calibration that is (`device`, or `in_app v3 made=… stale=false` for a FieldTick calibration; see docs/design/SPECTRUM_ANALYSIS.md). It never carries the detector's own coefficients or the calibration record id, which would tie shared trips to one unit like a serial number.

### Privacy decisions

- **No device identifiers anywhere in the file.** Only the public model name (`RadiaCode-110`, serial numbers become model names) is written; there is no serial, MAC address, account or path. Imported rows get no serial and a namespaced `deviceKey` (`shared:<tripUuid>`), and imported spectra are never flagged as a background, so a friend's data cannot become your detector's background.
- **Positions are exact by default.** The audience is friends who want to walk to the same spots; a track rounded to 100 m cannot be re-found. For wider sharing the sheet offers **About 100 m**: every position is snapped to the same deterministic grid as the Žhavá místa blur (`CoordinateBlur`), altitude and accuracy detail are dropped, and notes are left out. The manifest records `roundedToM`, and the importer shows "positions are rounded". The sheet explains this before anything is shared.
- **Trim start and end** (the same control in every share and export sheet of a walk and on the car-mode summary): a two-handle slider along each walk's time with a map that shows live what is cut (the left-out start and end dashed grey, the new start and end marked) and a summary ("Cuts 340 m / 4 min from the start and 210 m / 2 min from the end; 1 find is not shared"). The handles start where Settings › Sharing › "Hide the start and end of shared tracks" cuts (off by default): everything until the track is first more than that distance (100 m to 1 km, straight line, counting the fixes' accuracy, so GPS jitter at the door does not count as walking) from its first trusted fix, everything after it was last that far from its last one, and/or the first and last 1 to 10 minutes. The handles always keep at least a tenth of the walk (a minute at least), and a part with fewer than two samples (or two fixes) cannot be shared. Samples with or without a position, the user's finds (with their photos, spectra and voice notes) and the saved areas only the cut parts were walked in stay out of the file. Friends' tracks of a group outing are kept only in the time span the user kept and trimmed at their own ends by the Settings rule. The track's `startMs`/`endMs` are the real times of the first and last kept sample; maximum dose rate and count rate are those of the kept samples, and dose and distance are the stored totals scaled by the kept share. The format is unchanged (no extra property); the stored walk is never changed. The same rule (`SessionTrim` in `:core:export`) trims GPX, KML, GeoJSON, CSV and `.rctrk` exports, the Žhavá místa track and summary, and car-mode exports.
- **Finds marked private are included** in both modes: choosing sessions to share is the explicit act. On import everything is stored **private** again, so the Žhavá místa flows cannot publish a friend's spot by accident.
- **Voice notes are opt-in** (off by default, like photos) and are **never included with rounded positions**: a spoken note can name the exact spot, just like the written notes that mode leaves out. A voice note is the `.m4a` file the app recorded, unchanged; there is no transcription in the file. On import the file must be MP4 audio (an `ftyp` box) of at most 4 MiB, at most 20 per find; anything else is skipped and nothing is ever played automatically. The format version stays 1: older readers ignore the `voice/` entries and the `voiceNotes` property.
- **Saved areas** (optional `areas.geojson`, manifest `areaCount`): the share sheet includes the survey areas (coverage/sweep helper) that at least 5 fixes of the shared sessions lie in, so a friend can sweep the same ground. With rounded positions the corners are snapped to the same grid (an area that collapses to fewer than three corners is left out). The importer shows "Add the saved areas (N)" (on by default) and skips an area whose polygon is already saved, so a re-import adds nothing. The format version stays 1: older readers ignore the entry. Corners only; coverage, sweep state and elevation copies are never part of it.
- **Photos are opt-in** (off by default). They are rotated upright, downscaled, re-encoded (which drops EXIF/GPS/XMP/maker notes) and byte-stripped once more (`TripJpeg.stripMetadata`); the only location a trip reveals is the find position in `finds.geojson`. The importer strips again, rejects non-JPEG data and images above 40 megapixels, and stores photos under generated names.

### Importing

The Import Hub (share / open-with / file picker) recognises the format by content. The preview shows sessions, finds, photos and spectra counts, author, date range, how many sessions and finds are new, and whether positions were rounded. Two choices:

- **Add to my records** (default): sessions, finds, spectra, photos and (when the file has them and the preview switch is on) voice notes are merged in one transaction. Rows are the user's own copies: **editable**, marked with a "From <trip> · <author>" badge in the session list, session detail, finds list and find detail (`originTripUuid` / `originLabel` columns, database v8). A re-import skips everything whose UUID exists - also your own export coming back - and never overwrites local edits (renamed sessions stay renamed). UUIDs are validated; duplicates inside one file insert once.
- **Only show on the map**: nothing is added to the records; the trip becomes one GPX map layer (thinned to at most 40,000 points) listed in the map's layer sheet under **Shared trips**, with its own on/off switch and a remove action. It is deduplicated by trip UUID.

### Limits and safety

Caps use binary units like the rest of the importer (see the generated table above): 256 MiB file, 1 GiB total decompressed, at most 10,000 entries, 500 sessions, 50,000 finds, 500,000 samples per session, 16,384 channels per spectrum, per entry 32 MiB (session), 16 MiB (finds), 4 MiB (areas, at most 200, 2,000 corners per ring), 4 MiB (spectrum), 8 MiB (photo), 4 MiB (voice note). The reader (`TripArchive`) opens the central directory, whitelists entry names (`manifest.json`, `finds.geojson`, `areas.geojson`, `sessions/…`, `spectra/…`, `photos/…`, `voice/…`; other safe names are ignored), rejects `..`, absolute paths, backslashes, drive letters, NUL and duplicate (case-insensitive) names (zip-slip), **counts the bytes it really decompresses** per entry and per archive (declared sizes in a ZIP can lie, so a 40 MiB entry of zeros stops at its cap: zip-bomb), never extracts to a path derived from an entry name, validates every UUID, bounds all text (control characters removed) and treats malformed JSON as a clean "damaged file" error.

## Exports: GPX, KML and GeoJSON

Records › Export offers **GPX 1.1** (`GpxWriter`), **KML 2.2** (`KmlWriter`: the track as `LineString` placemarks split by dose-rate band with a
shared style per band, finds as `Point` placemarks with time, dose/cps/notes and `ExtendedData`) and **GeoJSON** (`GeoJsonWriter`, RFC 7946,
coordinates `[lon, lat(, alt)]`: a `FeatureCollection` of a track data feature, banded track `LineString`s and find `Point`s with properties).
Covered by `GeoExportTest` and `ExportColoursTest`.

### Track colours

All three writers colour the track by the same dose-rate bands (`DoseBands`: green below 0.3 µSv/h, yellow, orange, red, purple from the
alarm ladder 1/10/100 µSv/h; the scale foreign viewers already render well). The band colour is encoded in exactly one place,
`TrackColors` in `:core:export`, and every writer calls it, so the formats cannot drift apart. A run of points in one band is one
line; neighbouring runs share their boundary point, so the line has no gaps.

| Format | What is written | Viewers that honour it |
| --- | --- | --- |
| KML | one shared `<Style id="band-N">` per band in the `<Document>` with `LineStyle/color` in **`aabbggrr`** (alpha, blue, green, red, not `rrggbb`), `colorMode` `normal`, `width` 4; each run is a `<Placemark>` with `<styleUrl>#band-N</styleUrl>`; finds use `IconStyle` | Google Earth (Pro, Web, mobile), Google My Maps, Marble, QGIS, Mapy.cz, OsmAnd |
| GPX (opt-in only, not used by the app's exports) | one `<trk>` per band run (same name), extensions before the `<trkseg>`: `gpxx:TrackExtension/gpxx:DisplayColor` (Garmin 16 named colours, nearest to the band: DarkGreen, Yellow, Red, Red, DarkMagenta; orange and red share `Red`) and `gpx_style:line/gpx_style:color` (`RRGGBB`, full precision) | Garmin devices, BaseCamp, Garmin Connect (`gpxx`); OsmAnd, Locus, GPX Studio (`gpx_style`) |
| GeoJSON | one `LineString` feature per band run (`kind` `track-band`) with simplestyle `stroke` (`#RRGGBB`), `stroke-width` 4, `stroke-opacity` 1; the track data feature (`coordinateProperties`) is kept with `stroke-opacity` 0 so it is not drawn twice; finds and sample points carry `marker-color` | geojson.io, GitHub, Mapbox, uMap, Leaflet simplestyle plugins; QGIS ignores simplestyle (style by `kind` / dose properties) |

**GPX exports stay one plain track** (one `<trk>` per recorded track with a `<trkseg>` per continuous segment, no colour extensions) for
compatibility: Garmin, Strava, Komoot and most importers treat every `<trk>` as a separate track or activity, so splitting by band would
turn one walk into dozens. Use KML for colours in Google Earth and GeoJSON for web maps. `GpxWriter`'s `bands` parameter (default `null`)
produces the coloured per-band variant for a possible opt-in. `GeoJsonWriter` with `bands = null` writes no style properties. FieldTick
does not import its own GeoJSON track export (trips use their own `finds.geojson`/`areas.geojson`), so the extra `track-band` features
are never read back; they are told apart by `kind`. The GPX namespaces are `http://www.garmin.com/xmlschemas/GpxExtensions/v3` (`gpxx`) and
`http://www.topografix.com/GPX/gpx_style/0/2` (`gpx_style`), declared on `<gpx>`.

## JSON Envelopes

### `fieldtick.app-settings` v1

Contains only non-secret `AppSettings` preferences (`alarm`, `audio`, `display`, `watch`, `map`, `sharing`). OAuth credentials, Drive tokens, Bluetooth addresses, and per-device backgrounds are **never** exported or imported.

```json
{
  "schema": "fieldtick.app-settings",
  "version": 1,
  "createdAtWallMs": 1735000000000,
  "appVersion": "0.1.0",
  "settings": {
    "alarm": { "doseRateNotice": 1.0, "doseRateWarning": 10.0, "doseRateDanger": 100.0 },
    "audio": { "soundMode": "MIXED", "volume": 0.7 },
    "display": { "hero": "DOSE_RATE", "doseRateUnit": "MICRO_SV_H", "gloveMode": false },
    "watch": { "hapticGeiger": false, "relayHz": 1, "speaker": "OFF" },
    "map": { "style": "TOPO", "heatCellMeters": 4, "recordTrack": true },
    "sharing": { "privateByDefault": true, "sharePrivateFindsViaMqtt": false, "blurMeters": 500, "observerName": "" }
  }
}
```

### `fieldtick.detector-config` v1

Extensible envelope for custom detector drivers (`audio-input`, `line-geiger`, `json-http`, etc.):

```json
{
  "schema": "fieldtick.detector-config",
  "version": 1,
  "driverId": "line-geiger",
  "displayName": "Custom Geiger",
  "createdAt": 1735000000000,
  "config": {
    "preset": "custom",
    "customRegex": "CPS=(?<cps>[0-9.]+)",
    "baudRate": 9600
  }
}
```

Drivers register a `DetectorConfigPlugin` into `AppGraph.detectorConfigRegistry` to validate and apply envelopes.

One codec (`CustomDetectorConfig.decode` / `encode` in `:core:detector`) reads and writes this format for the importer, the settings store and every driver; it rejects (nothing is truncated or defaulted) a file that:

- is larger than 64 KiB (UTF-8; a leading BOM is ignored);
- is not a JSON object, or whose `schema` is not exactly `fieldtick.detector-config` (no `format` alias);
- has a `version` other than `1` (newer files are refused rather than read partially);
- has a `driverId` or `displayName` that is blank after trimming, or longer than 64 / 120 characters;
- has no `config` object, nests it deeper than 8 levels, or holds a key or string value longer than 2048 characters.

`createdAt` is optional (default 0) and unknown top-level keys are ignored. The generic 1 MiB cap in the table above only bounds what is read from disk before this codec runs.

### `fieldtick.detector-settings` v1

Exported from the Detector screen with filename suffix `.fieldtick-settings.json`. Contains vendor-neutral keys and optional energy calibration (excluded when anonymous).

## Security Guarantees

- **Stream-only ingestion**: `content://`, `android.resource://` and `file://` URIs are accepted; streams are copied with hard byte caps into app-private cache.
- **No extension/MIME trust**: wrong MIME types and spoofed filenames are ignored; content magic/headers decide the handler.
- **Zip-slip & zip-bomb protection**: entry names with `..`, leading `/`/`\`, colons, NUL bytes, or canonical path escapes are rejected; entry counts (10,000), metadata entry size (64 KiB), and uncompressed totals are capped.
- **XML XXE / entity-bomb guard**: shared `XmlSecurity.parseSecure` rejects `<!DOCTYPE` and `<!ENTITY` (case-insensitive, UTF-8 / UTF-16BE / UTF-16LE with or without BOM) *before* invoking the XML parser.
- **Backup safety invariant**: importing a backup ZIP only stages it; applying requires explicit user confirmation and restart.
- **Cold & warm start**: incoming URIs are held in `AppGraph.pendingImportUris` and deferred until onboarding completes.
- **Multi-item isolation**: `ACTION_SEND_MULTIPLE` reports errors per item without aborting valid siblings.

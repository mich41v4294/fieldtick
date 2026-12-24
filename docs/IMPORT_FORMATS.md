# FieldTick Import Formats

FieldTick registers as an Android Share (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`) and Open-With (`ACTION_VIEW`) target labelled **Import into FieldTick** (localized in English, Czech, and Slovak).

All incoming files are copied to app-private cache (`cacheDir/import_staging/`), hashed with SHA-256, and **sniffed by content** — declared MIME types and filenames are never trusted as proof of format.

## Supported Formats

| Format | Detection (content sniff) | Size cap | Behaviour |
|---|---|---|---|
| **FieldTick backup ZIP** | ZIP magic + `manifest.json` + `database/fieldtick.db` | 512 MiB (2 GiB uncompressed inspection cap) | Validates archive and calls `BackupSource.stageRestore()`. **Never** auto-applies or restarts; user must confirm and restart in Settings › Backup. |
| **Detector settings snapshot** (`fieldtick.detector-settings` v1) | JSON object with `"format": "fieldtick.detector-settings"` | 1 MiB | Routes to Detector restore-preview flow (never writes directly to hardware) or saves into app snapshot storage (`.fieldtick-settings.json`). |
| **RadiaCode track** (`.rctrk` TSV / iOS JSON) | Leading `Track:` header (TSV) or JSON object with `"markers"` | 32 MiB (TSV) / 16 MiB (JSON) | Imports as a new completed session with `EventKinds.IMPORTED`, preserving device model/serial. Deduplicates via SHA-256 content hash (overrideable). |
| **GPX 1.1 / OSMAND map layer** (`.gpx`) | XML root `gpx` | 64 MiB | Creates a reusable custom map layer with points, areas, routes and tracks. Deduplicates via SHA-256 content hash (overrideable). |
| **Gamma spectrum XML** (RadiaCode / BecqMoni & ANSI N42.42) | XML root `ResultDataFile` or `RadInstrumentData` | 16 MiB | Saves spectrum snapshot(s) including optional background spectrum. Rejects `<!DOCTYPE` and `<!ENTITY` before parsing. |
| **Images** (JPEG, PNG, WebP, GIF, HEIC, AVIF) | Magic bytes | 32 MiB | Reads EXIF GPS/timestamp; lets user attach to an existing find or create a new find at EXIF GPS. Strips EXIF metadata by default when privacy-by-default is enabled. |
| **App settings** (`fieldtick.app-settings` v1) | JSON object with `"schema"` or `"format": "fieldtick.app-settings"` | 1 MiB | Shows field-level diff preview, supports selective section import, ignores secret-like/unknown keys. Exported via Settings › Backup (`.fieldtick-app-settings.json`). |
| **Detector config envelope** (`fieldtick.detector-config` v1) | JSON object with `"schema"` or `"format": "fieldtick.detector-config"` | 1 MiB | Validates and applies through the `DetectorConfigPlugin` mechanism used by audio-input, configurable text-line and generic JSON HTTP driver profiles. |

## GPX / OSMAND custom map layers

The GPX handler accepts GPX 1.1 documents and their OSMAND extensions. It uses streaming StAX parsing,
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

The original GPX bytes are persisted in the `custom_map_layers` Room table. The SHA-256 content hash
is the dedupe key; the preview offers an explicit **import anyway** option for a duplicate. Custom
layers are independent of recording sessions and can be shown or hidden from the Map layers sheet.

The renderer displays generic points, lines and polygons. It does not create finds, sessions,
navigation routes or offline map downloads. OSMAND features without a corresponding renderer—such as
3D visualisation, arrows, split settings and colour palettes—remain preserved but are not rendered;
the preview lists these unsupported features instead of implying full OSMAND rendering support.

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

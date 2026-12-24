# FieldTick Integration Schema v1

This document specifies the **stable v1** JSON payload contract shared by FieldTick's **Local Broadcast API** and **MQTT / Home Assistant** integration.

Machine-readable JSON Schema (Draft 2020-12) files live in [`schema/v1/`](schema/v1/):

- [`reading.schema.json`](schema/v1/reading.schema.json) — `schema: "fieldtick.reading"`
- [`alarm.schema.json`](schema/v1/alarm.schema.json) — `schema: "fieldtick.alarm"`
- [`session.schema.json`](schema/v1/session.schema.json) — `schema: "fieldtick.session"`
- [`find.schema.json`](schema/v1/find.schema.json) — `schema: "fieldtick.find"`

Frozen golden fixtures are in [`schema/v1/examples/`](schema/v1/examples/) and validated on every build by `:core:integration-schema:test`.

## Stability guarantees (v1)

- All v1 payloads carry `"version": 1` and `"schema": "fieldtick.<type>"`.
- Field names carry their unit as a suffix:
  - `_uSvh`: microsieverts per hour (µSv/h)
  - `_uSv`: microsieverts (µSv)
  - `_cps`: counts per second (cps)
  - `_pct`: percent (%)
  - `_m`: metres (m)
  - `_C`: degrees Celsius (°C)
- Non-finite values (`NaN`, `±Infinity`) are **never** emitted. Nullable unknown metrics serialize as `null`; optional metrics are omitted when unavailable.
- Breaking changes will require `version: 2`. Consumers should check `version == 1` and ignore unknown fields.

## Timestamps

Every event includes both:

- `timestamp`: UTC ISO-8601 string (e.g. `"2026-12-23T12:34:56.789Z"`)
- `timestampMs`: UTC Unix epoch milliseconds (`integer`)

## Privacy by default

- **`detector.serial`** is **omitted** unless the user explicitly enables *Include detector serial number*.
- **`location`** is **omitted** unless the user explicitly enables *Include location*.
- When location is enabled, **coarsening defaults to a 500 m deterministic grid** (snapped to the cell centre; matching FieldTick's public sharing blur) and omits `alt_m`. `location.coarsened_m` reports the grid size when coarsening is active.
- **`fieldtick.find`** events are **disabled by default** on every integration transport and never auto-public. The MQTT integration additionally excludes finds marked private unless **Share private finds via MQTT** is enabled in FieldTick's privacy settings. This flag is delivery metadata, not a new v1 JSON field; the local broadcast API keeps its own existing find delivery behavior.

## Common objects

### `detector`

| Field | Type | Description |
|---|---|---|
| `driver` | string | Internal driver id (`radiacode`, `raysid`, `atom`, `json-http`, `line-geiger`, `audio-input`, or another registered driver) |
| `vendor` | string | Display vendor name |
| `model` | string | Detector model (for example `RC-110` or `AtomFast`) |
| `sensorKind` | enum | `geiger` \| `scintillator` \| `semiconductor` \| `unknown` |
| `firmware` | string? | Application firmware version (optional) |
| `serial` | string? | Hardware serial (**only when opted in**) |
| `simulated` | boolean | `true` for built-in simulators — never mix with real data |

### `location` (optional, opt-in only)

| Field | Type | Description |
|---|---|---|
| `lat` | number | WGS-84 latitude (`-90..90`) |
| `lon` | number | WGS-84 longitude (`-180..180`) |
| `accuracy_m` | number? | Estimated horizontal accuracy in metres |
| `alt_m` | number? | Altitude in metres (omitted when coarsened) |
| `source` | enum? | `phone` \| `detector` |
| `coarsened_m` | integer? | Grid cell size in metres when coarsening is active |

## Event types

### `fieldtick.reading`

Live measurement snapshot (rate-limited to ≤ 1 Hz by default).

- `doseRate_uSvh` (`number | null`), `doseRateErr_pct` (`number?`), `doseRateDerived` (`boolean`)
- `countRate_cps` (`number | null`), `countRateErr_pct` (`number?`)
- `dose_uSv` (`number` — phone-integrated dose since survey start)
- `deviceDose_uSv` (`number?` — detector's own accumulated dose counter)
- `ratio_bg` (`number | null`), `sigma` (`number | null`)
- `trend`: `falling` \| `steady` \| `rising`
- `alarmLevel`: `none` \| `notice` \| `warning` \| `danger` \| `connection_lost`
- `link`: `disconnected` \| `scanning` \| `connecting` \| `connected` \| `reconnecting` \| `no_data`
- `readingStale` (`boolean`)
- `battery_pct` (`integer?`), `charging` (`boolean?`), `temperature_C` (`number?`)
- `sessionId` (`integer?` — present only while recording)

### `fieldtick.alarm`

Alarm lifecycle event (**always emitted immediately**, bypassing rate limits).

- `event`: `raised` \| `escalated` \| `deescalated` \| `realert` \| `cleared` \| `acknowledged`
- `alarmLevel`, `previousLevel?`, `kind`, `active`, `acknowledged`, `message`
- Context snapshot: `doseRate_uSvh?`, `doseRateDerived`, `countRate_cps?`, `ratio_bg?`, `sigma?`, `sessionId?`

### `fieldtick.session`

Recording session lifecycle event.

- `event`: `started` \| `resumed` \| `stopped`
- `sessionId`, `startedAt?`, `startedAtMs?`, `samples`, `dose_uSv`, `distance_m`, `maxDoseRate_uSvh`, `maxCountRate_cps`

### `fieldtick.find`

User-marked find (**disabled by default**). MQTT requires both its Finds switch and, for a private find, the privacy opt-in described above. Notes are included when the event is delivered; location remains optional and follows the transport's location privacy policy.

- `findId`, `peakDoseRate_uSvh`, `peakCountRate_cps`, `ratio_bg?`, `note?`, `sessionId?`

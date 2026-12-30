# Database schema

FieldTick keeps its data in one Room database (`FieldTickDatabase`, `:core:data`). The exported schema of every
released version is kept in `core/data/schemas/` and migrations are tested against it. The tables below are
generated from the newest exported schema.

## Derived cache: the survey history heat map

`heat_cells` and `heat_state` (schema v7) are a **disposable cache** of the Map tab's "Survey history heat map".
They hold, per session and per Web-Mercator cell (five levels, about 12 m, 49 m, 195 m, 780 m and 3 km at 50° N), the
sample count, the sum and the maximum of the dose rate of GPS-tagged samples (accuracy 25 m or better), so a viewport
is answered from a few thousand rows instead of a scan of `samples`. `heat_state.lastRowId` is a watermark: only samples
above it are read on the next update, in one transaction per page together with the new watermark. Deleting a session
removes its cells (foreign key cascade); a different `heat_state.algo`, or a watermark above the newest sample (a restore),
rebuilds everything. Measured on a synthetic 1 000 000-sample database
(JVM, in-memory): full build 0.75 s, 1 000 new samples 3.4 ms, any viewport query under 2 ms
(`HeatHistoryRepositoryTest.benchmarkSyntheticSurveys`, `FIELDTICK_HEAT_BENCH_SAMPLES=1000000`).

## Stored session statistics

`sessions.distanceM`, `sessionDoseMicroSv`, `maxDoseRate`, `maxCps` and `sampleCount` are derived from the samples by
`SessionRepository.recomputeStats` (the list tile reads them; the detail view uses the same algorithm). When the algorithm
changes, `SessionStatsMigration` recomputes all finished sessions once: it runs in the background after app start
(`FieldTickData.onAppStart`), skips the active recording, logs and skips a session that fails, and stores the done version in
the settings store under `session_stats_version`. Raise `SessionStatsMigration.CURRENT_VERSION` to trigger another run;
no schema change is needed. Version 1 is the GPS jitter filter (`DistanceAccumulator`).

## The spectrum along the walk

`session_spectra` (schema v21) holds one row per slice (default 20 s) of a recording while the detector reads spectra: the counts gathered in the slice (the
difference of two spectrum reads) as a compressed BLOB (`SpectrumCodec`), the slice's times and live time, the calibration in effect and a flag for a detector
spectrum reset. It is linked to the session by its times only (a spectrum has no position) and goes with the session (foreign key CASCADE); it travels in backups
with the database file and is not part of trip files. A session keeps at most 6 000 slices. Measured size for 1024 channels with the default 20 s slices, about 90 bytes
of row overhead included (`SessionSpectrumSizeTest`, synthetic ground spectra):

| Count rate | Slice | Rows per hour | Per hour | 4 h walk |
|---|---|---|---|---|
| 5 cps (quiet ground) | 20 s | 180 | 40 KB | 160 KB |
| 40 cps | 20 s | 180 | 72 KB | 290 KB |
| 300 cps (hot site) | 20 s | 180 | 111 KB | 445 KB |
| 5 cps | 10 s | 360 | 67 KB | 270 KB |
| 5 cps | 60 s | 60 | 18 KB | 74 KB |

<!-- BEGIN GENERATED: room-schema -->
Schema **version 21** (`core/data/schemas/app.fieldtick.data.db.FieldTickDatabase/21.json`), 32 tables. Generated from the exported Room schema; do not edit by hand. Run `./gradlew generateDocs` after a schema change.

### `check_runs`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `sourceId` | INTEGER | no |  |
| `deviceDriver` | TEXT | no |  |
| `deviceKey` | TEXT | no |  |
| `deviceModel` | TEXT | no |  |
| `simulated` | INTEGER | no |  |
| `wallMs` | INTEGER | no |  |
| `sourceCps` | REAL | no |  |
| `sourceCpsSigma` | REAL | no |  |
| `sourceDurationMs` | INTEGER | no |  |
| `backgroundCps` | REAL | no |  |
| `backgroundCpsSigma` | REAL | no |  |
| `backgroundDurationMs` | INTEGER | no |  |
| `backgroundWallMs` | INTEGER | no |  |
| `backgroundReused` | INTEGER | no |  |
| `netCps` | REAL | no |  |
| `netCpsSigma` | REAL | no |  |
| `netDoseMicroSvH` | REAL | yes |  |
| `netDoseSigma` | REAL | yes |  |
| `stopReason` | TEXT | no |  |
| `targetRelativeUncertainty` | REAL | no |  |
| `temperatureC` | REAL | yes |  |
| `batteryPct` | INTEGER | yes |  |

Indices: `sourceId, deviceKey, wallMs`; `wallMs`; `uuid` (unique)

### `check_sources`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `name` | TEXT | no |  |
| `note` | TEXT | no |  |
| `halfLifeDays` | REAL | yes |  |
| `createdAtWallMs` | INTEGER | no |  |

Indices: `uuid` (unique)

### `coverage_cells`

| Column | Type | Null | Key |
|---|---|---|---|
| `sessionId` | INTEGER | no | primary |
| `x` | INTEGER | no | primary |
| `y` | INTEGER | no | primary |

Indices: `x, y`

### `coverage_remote_cells`

| Column | Type | Null | Key |
|---|---|---|---|
| `memberHex` | TEXT | no | primary |
| `x` | INTEGER | no | primary |
| `y` | INTEGER | no | primary |

Indices: `x, y`

### `coverage_state`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `lastRowId` | INTEGER | no |  |
| `algo` | INTEGER | no |  |

### `custom_map_layers`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `contentHash` | TEXT | no |  |
| `name` | TEXT | no |  |
| `sourceLabel` | TEXT | no |  |
| `fileName` | TEXT | no |  |
| `sizeBytes` | INTEGER | no |  |
| `createdAtWallMs` | INTEGER | no |  |
| `visible` | INTEGER | no |  |
| `legacyXml` | BLOB | yes |  |

Indices: `contentHash`; `createdAtWallMs`

### `events`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `sessionId` | INTEGER | no |  |
| `wallMs` | INTEGER | no |  |
| `kind` | TEXT | no |  |
| `level` | TEXT | no |  |
| `payload` | TEXT | no |  |

Indices: `sessionId, wallMs`

### `finds`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `sessionId` | INTEGER | yes |  |
| `wallMs` | INTEGER | no |  |
| `lat` | REAL | yes |  |
| `lon` | REAL | yes |  |
| `accuracyM` | REAL | yes |  |
| `name` | TEXT | no |  |
| `note` | TEXT | no |  |
| `photoPaths` | TEXT | no |  |
| `peakDoseRate` | REAL | no |  |
| `peakCps` | REAL | no |  |
| `ratio` | REAL | yes |  |
| `rockMeasurementId` | INTEGER | yes |  |
| `spectrumId` | INTEGER | yes |  |
| `isPrivate` | INTEGER | no |  |
| `shareWithGroup` | INTEGER | no |  |
| `sharedAt` | INTEGER | yes |  |
| `originTripUuid` | TEXT | yes |  |
| `originLabel` | TEXT | yes |  |

Indices: `sessionId`; `wallMs`; `peakDoseRate`; `ratio`; `rockMeasurementId`; `spectrumId`; `uuid` (unique)

### `group_blobs`

| Column | Type | Null | Key |
|---|---|---|---|
| `blobId` | TEXT | no | primary |
| `groupId` | TEXT | no |  |
| `outingId` | TEXT | no |  |
| `size` | INTEGER | no |  |
| `sha256` | BLOB | no |  |
| `state` | INTEGER | no |  |
| `path` | TEXT | yes |  |
| `received` | INTEGER | no |  |
| `own` | INTEGER | no |  |
| `lastUsedMs` | INTEGER | no |  |
| `kind` | INTEGER | no |  |

Indices: `groupId`

### `group_coverage`

| Column | Type | Null | Key |
|---|---|---|---|
| `outingId` | TEXT | no | primary |
| `gridId` | TEXT | no | primary |
| `cell` | INTEGER | no | primary |
| `memberId` | TEXT | no |  |
| `firstMs` | INTEGER | no |  |

### `group_equivocations`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no |  |
| `scope` | TEXT | no | primary |
| `memberId` | TEXT | no | primary |
| `seq` | INTEGER | no | primary |
| `hash` | BLOB | no | primary |
| `gen` | INTEGER | no |  |
| `type` | INTEGER | no |  |
| `hlcMs` | INTEGER | no |  |
| `kind` | INTEGER | no |  |
| `bytes` | BLOB | no |  |

Indices: `groupId`

### `group_events`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no |  |
| `scope` | TEXT | no | primary |
| `memberId` | TEXT | no | primary |
| `seq` | INTEGER | no | primary |
| `gen` | INTEGER | no |  |
| `type` | INTEGER | no |  |
| `hlcMs` | INTEGER | no |  |
| `kind` | INTEGER | no |  |
| `bytes` | BLOB | yes |  |
| `hash` | BLOB | no |  |
| `compacted` | INTEGER | no |  |

Indices: `groupId, scope, memberId, seq`

### `group_finds`

| Column | Type | Null | Key |
|---|---|---|---|
| `findUuid` | TEXT | no | primary |
| `outingId` | TEXT | no | primary |
| `memberId` | TEXT | no |  |
| `tMs` | INTEGER | no |  |
| `latE7` | INTEGER | yes |  |
| `lonE7` | INTEGER | yes |  |
| `accDm` | INTEGER | no |  |
| `name` | TEXT | no |  |
| `note` | TEXT | no |  |
| `peakDoseNSvH` | INTEGER | no |  |
| `peakCps` | INTEGER | no |  |
| `ratioMilli` | INTEGER | yes |  |
| `band` | INTEGER | no |  |
| `photoBlobsJson` | TEXT | no |  |
| `deleted` | INTEGER | no |  |
| `savedFindId` | INTEGER | yes |  |

Indices: `findUuid`

### `group_groups`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no | primary |
| `name` | TEXT | no |  |
| `meId` | TEXT | no |  |
| `organizerId` | TEXT | no |  |
| `controlGen` | INTEGER | no |  |
| `createdAtMs` | INTEGER | no |  |
| `dissolved` | INTEGER | no |  |
| `lastActiveMs` | INTEGER | no |  |

### `group_kv`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no | primary |
| `key` | TEXT | no | primary |
| `value` | BLOB | no |  |

### `group_members`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no | primary |
| `memberId` | TEXT | no | primary |
| `signPub` | BLOB | no |  |
| `agreePub` | BLOB | no |  |
| `name` | TEXT | no |  |
| `colourArgb` | INTEGER | no |  |
| `role` | INTEGER | no |  |
| `state` | INTEGER | no |  |
| `joinedAtMs` | INTEGER | no |  |
| `revokedCutoffJson` | TEXT | yes |  |
| `clockOffsetMs` | INTEGER | no |  |
| `lastHeardMs` | INTEGER | yes |  |

### `group_meta`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `hlc` | INTEGER | no |  |

### `group_outings`

| Column | Type | Null | Key |
|---|---|---|---|
| `outingId` | TEXT | no | primary |
| `groupId` | TEXT | no |  |
| `name` | TEXT | no |  |
| `startMs` | INTEGER | no |  |
| `endMs` | INTEGER | yes |  |
| `startedBy` | TEXT | no |  |
| `gen` | INTEGER | no |  |
| `state` | INTEGER | no |  |
| `mySessionUuid` | TEXT | yes |  |
| `participating` | INTEGER | no |  |

Indices: `groupId, startMs`

### `group_seed`

| Column | Type | Null | Key |
|---|---|---|---|
| `groupId` | TEXT | no | primary |
| `position` | INTEGER | no | primary |
| `memberId` | TEXT | no |  |
| `signPub` | BLOB | no |  |
| `agreePub` | BLOB | no |  |
| `name` | TEXT | no |  |
| `colourArgb` | INTEGER | no |  |
| `role` | INTEGER | no |  |
| `state` | INTEGER | no |  |

### `group_seq`

| Column | Type | Null | Key |
|---|---|---|---|
| `scope` | TEXT | no | primary |
| `memberId` | TEXT | no | primary |
| `reserved` | INTEGER | no |  |
| `compactedBelow` | INTEGER | no |  |

### `group_sweep`

| Column | Type | Null | Key |
|---|---|---|---|
| `outingId` | TEXT | no | primary |
| `planId` | TEXT | no | primary |
| `planJson` | TEXT | no |  |
| `claimsJson` | TEXT | no |  |
| `hlcMs` | INTEGER | no |  |
| `writer` | TEXT | no |  |

### `group_track_points`

| Column | Type | Null | Key |
|---|---|---|---|
| `outingId` | TEXT | no | primary |
| `memberId` | TEXT | no | primary |
| `seq` | INTEGER | no | primary |
| `tMs` | INTEGER | no |  |
| `latE7` | INTEGER | no |  |
| `lonE7` | INTEGER | no |  |
| `accDm` | INTEGER | no |  |
| `doseNSvH` | INTEGER | yes |  |
| `cps` | INTEGER | yes |  |

Indices: `outingId, memberId, tMs`

### `heat_cells`

| Column | Type | Null | Key |
|---|---|---|---|
| `sessionId` | INTEGER | no | primary |
| `z` | INTEGER | no | primary |
| `x` | INTEGER | no | primary |
| `y` | INTEGER | no | primary |
| `n` | INTEGER | no |  |
| `sumDose` | REAL | no |  |
| `maxDose` | REAL | no |  |

Indices: `z, x, y`

### `heat_state`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `lastRowId` | INTEGER | no |  |
| `algo` | INTEGER | no |  |

### `outing_archives`

| Column | Type | Null | Key |
|---|---|---|---|
| `outingKey` | TEXT | no | primary |
| `groupKey` | TEXT | no |  |
| `groupName` | TEXT | no |  |
| `outingName` | TEXT | no |  |
| `startMs` | INTEGER | no |  |
| `endMs` | INTEGER | yes |  |
| `savedAtMs` | INTEGER | no |  |
| `json` | TEXT | no |  |

Indices: `groupKey, startMs`

### `rock_measurements`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `findId` | INTEGER | yes |  |
| `sessionId` | INTEGER | yes |  |
| `wallMs` | INTEGER | no |  |
| `durationS` | REAL | no |  |
| `netCps` | REAL | no |  |
| `netCpsSigma` | REAL | no |  |
| `grossCps` | REAL | no |  |
| `backgroundCps` | REAL | no |  |
| `ratio` | REAL | no |  |
| `contactMicroSvH` | REAL | no |  |
| `peakCps` | REAL | no |  |
| `deviceSerial` | TEXT | no |  |
| `deviceModel` | TEXT | no |  |
| `cpsPerMicroSvH` | REAL | no |  |
| `settled` | INTEGER | no |  |
| `score` | REAL | no |  |
| `backgroundKnown` | INTEGER | no |  |
| `protocolVersion` | INTEGER | yes |  |
| `compliant` | INTEGER | no |  |
| `protocolFlags` | INTEGER | no |  |
| `geometry` | TEXT | yes |  |
| `caseOn` | INTEGER | yes |  |
| `bagged` | INTEGER | yes |  |
| `targetDurationS` | REAL | yes |  |
| `accumulatedS` | REAL | yes |  |
| `backgroundSource` | TEXT | yes |  |
| `backgroundAgeS` | REAL | yes |  |
| `searchPeakCps` | REAL | yes |  |
| `stabilityMaxDeviation` | REAL | yes |  |
| `spectrumId` | INTEGER | yes |  |
| `repeatOfRockId` | INTEGER | yes |  |
| `isotopeHint` | TEXT | yes |  |
| `hintConfidence` | TEXT | yes |  |
| `kWindowCps` | REAL | yes |  |
| `uWindowCps` | REAL | yes |  |
| `thWindowCps` | REAL | yes |  |
| `kShare` | REAL | yes |  |
| `uShare` | REAL | yes |  |
| `thShare` | REAL | yes |  |
| `deviceDriver` | TEXT | no |  |
| `deviceKey` | TEXT | no |  |

Indices: `findId`; `sessionId`; `score`; `wallMs`; `uuid` (unique)

### `samples`

| Column | Type | Null | Key |
|---|---|---|---|
| `rowId` | INTEGER | no | primary |
| `sessionId` | INTEGER | no |  |
| `wallMs` | INTEGER | no |  |
| `elapsedMs` | INTEGER | no |  |
| `cps` | REAL | no |  |
| `cpsErrPct` | REAL | no |  |
| `doseRateMicroSvH` | REAL | no |  |
| `doseRateErrPct` | REAL | no |  |
| `lat` | REAL | yes |  |
| `lon` | REAL | yes |  |
| `accuracyM` | REAL | yes |  |
| `altitudeM` | REAL | yes |  |
| `pressureHpa` | REAL | yes |  |

Indices: `sessionId, wallMs`

### `session_spectra`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `sessionId` | INTEGER | no |  |
| `startWallMs` | INTEGER | no |  |
| `endWallMs` | INTEGER | no |  |
| `liveTimeS` | REAL | no |  |
| `a0` | REAL | no |  |
| `a1` | REAL | no |  |
| `a2` | REAL | no |  |
| `a3` | REAL | no |  |
| `channels` | INTEGER | no |  |
| `totalCounts` | INTEGER | no |  |
| `flags` | INTEGER | no |  |
| `calSource` | TEXT | yes |  |
| `counts` | BLOB | no |  |

Indices: `sessionId, startWallMs`

### `sessions`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `startWallMs` | INTEGER | no |  |
| `endWallMs` | INTEGER | yes |  |
| `deviceSerial` | TEXT | no |  |
| `deviceModel` | TEXT | no |  |
| `firmware` | TEXT | no |  |
| `name` | TEXT | no |  |
| `note` | TEXT | no |  |
| `backgroundCps` | REAL | yes |  |
| `backgroundMicroSvH` | REAL | yes |  |
| `backgroundCapturedAt` | INTEGER | yes |  |
| `maxDoseRate` | REAL | no |  |
| `maxCps` | REAL | no |  |
| `sessionDoseMicroSv` | REAL | no |  |
| `distanceM` | REAL | no |  |
| `sampleCount` | INTEGER | no |  |
| `isPrivate` | INTEGER | no |  |
| `deviceDriver` | TEXT | no |  |
| `deviceKey` | TEXT | no |  |
| `firmwareBuild` | TEXT | yes |  |
| `originTripUuid` | TEXT | yes |  |
| `originLabel` | TEXT | yes |  |
| `groupOutingId` | TEXT | yes |  |

Indices: `startWallMs`; `uuid` (unique); `groupOutingId`

### `spectra`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `sessionId` | INTEGER | yes |  |
| `findId` | INTEGER | yes |  |
| `startWallMs` | INTEGER | no |  |
| `endWallMs` | INTEGER | no |  |
| `realTimeS` | REAL | no |  |
| `liveTimeS` | REAL | yes |  |
| `a0` | REAL | no |  |
| `a1` | REAL | no |  |
| `a2` | REAL | no |  |
| `counts` | BLOB | no |  |
| `channels` | INTEGER | no |  |
| `totalCounts` | INTEGER | no |  |
| `deviceSerial` | TEXT | no |  |
| `deviceModel` | TEXT | no |  |
| `name` | TEXT | no |  |
| `note` | TEXT | no |  |
| `isBackground` | INTEGER | no |  |
| `deviceDriver` | TEXT | no |  |
| `deviceKey` | TEXT | no |  |
| `a3` | REAL | no |  |
| `calSource` | TEXT | yes |  |
| `calId` | TEXT | yes |  |
| `calVersion` | INTEGER | yes |  |
| `calCreatedWallMs` | INTEGER | yes |  |
| `calDeviceCoefficients` | TEXT | yes |  |
| `calStale` | INTEGER | no |  |

Indices: `sessionId`; `findId`; `startWallMs`; `deviceSerial, isBackground`; `deviceKey, isBackground`; `uuid` (unique)

### `survey_areas`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `name` | TEXT | no |  |
| `polygon` | TEXT | no |  |
| `createdWallMs` | INTEGER | no |  |
| `sourceLabel` | TEXT | no |  |
| `sweepActive` | INTEGER | no |  |
| `sweepSpacingM` | REAL | yes |  |
| `sweepBearingDeg` | REAL | yes |  |
| `sweepStartLat` | REAL | yes |  |
| `sweepStartLon` | REAL | yes |  |
| `sweepStartedWallMs` | INTEGER | yes |  |
| `groupPlanId` | TEXT | yes |  |
| `kind` | TEXT | no |  |
| `circleLat` | REAL | yes |  |
| `circleLon` | REAL | yes |  |
| `circleRadiusM` | REAL | yes |  |
| `lastSweptWallMs` | INTEGER | yes |  |
| `elevationSamples` | TEXT | yes |  |
| `sweepPlan` | TEXT | yes |  |
| `groupProposerHex` | TEXT | yes |  |

### `voice_notes`

| Column | Type | Null | Key |
|---|---|---|---|
| `id` | INTEGER | no | primary |
| `uuid` | TEXT | no |  |
| `findId` | INTEGER | no |  |
| `fileName` | TEXT | no |  |
| `durationMs` | INTEGER | no |  |
| `createdAtWallMs` | INTEGER | no |  |
| `label` | TEXT | no |  |

Indices: `findId`; `uuid` (unique)
<!-- END GENERATED: room-schema -->

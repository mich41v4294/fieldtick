# Phase 2: wiring the app to the driver layer

## Current status (2026-12-24)

The vendor-neutral driver layer and the multi-transport app are implemented. `AppGraph.DRIVERS` registers RadiaCode, Raysid, Atom, bGeigie, MultiGeiger, KC761, Rad Pro, GQ GMC, text-line Geiger, uRADMonitor, generic JSON HTTP, audio input, Open Gamma, shproto, ScintiCore, and the RadiaCode and ScintiCore simulators. The current supported-detector list is in the [README](../../README.md#supported-detectors), with per-driver verification notes in the individual documents in this directory.

Interrupted-session resume (`SessionRepository.startSession(resumeWithinMs)`) matches the detector by storage key. Android transports cover BLE GATT, Classic SPP, USB serial/bulk, TCP/HTTP and audio input. The original Phase 2 design and its “not done” list remain below as historical implementation notes; they do not describe the current driver set or transport API.

## Original Phase 2 design (historical)

The first driver-layer wiring was completed on branch `worktree-agent-acef8ed3b09823d0a`, initially with RadiaCode, Raysid, ScintiCore and their simulators. Deviations from the plan below included:

- **Transport:** `GattTransport(context, device, profile, log)` implements `DetectorTransport`; the connection is created *before* `open()` so push devices' first notifications and early drops reach it. `GattException` is a `DetectorException`; the RadiaCode poll loop tolerates transport write failures like protocol failures (3 in a row).
- **Targets:** `Target.Ble(address, name, driverId = "radiacode")`, `Target.Simulator` (the RadiaCode simulator, kept as an object) and `Target.DriverSimulator(driverId)` for other drivers' simulators (developer mode). Prefs keys `driver` / `simDriver`; missing = RadiaCode.
- **Simulators:** `SimulatedDetectorDriver.newSimulatorTransport(scope)`; `ScintiCoreSimulatorDriver` (`scinticore-sim`) exercises the count-only paths. `DetectorDriver.experimental` drivers are badged and hidden only when the user switches off *Experimental detectors* (`DriverRegistry.visibleTo`); experimental simulators need developer mode.
- **Raw capture:** `DriverEnvironment.rawFrames` (`RawFrame(stream, bytes, note, whole)`) instead of a RadiaCode-specific callback; the configuration text the client already read is emitted once per handshake (no extra `ReadConfigurationText`). `identity.extra["layouts"]` carries the record-layout source.
- **Session events:** one `DeviceUpdate.Samples` per reading; `DeviceUpdate.DeviceEvents` carries `DetectorEvent.DeviceAlarm`/`DeviceNotice`; record counts are per event type (`Reading`, `Status` …).
- **Readings:** the RadiaCode driver maps negative or non-finite values to null (never 0). Dose rate is derived only without `DOSE_RATE`; with it a missing value stays NaN (alarm rules freeze).
- **Engine:** `EngineCommands.executeDetector(cmd)` is the generic, capability-checked entry; `DeviceAlarmRegisters` became `DeviceAlarmState(DeviceAlarmSettings)`; the device-alarm read/write at connect runs only with `DEVICE_ALARM_LEVELS`. `AlarmRouting.fromDetector(kind, level)` lives in the app (core:alarms stays driver-free); `LOW_BATTERY_SHUTDOWN` notices still raise DEVICE_BATTERY.
- **Restore:** unified with the device-settings work: `Capability.SETTINGS_BACKUP` / `ENERGY_CALIBRATION_WRITE` and the one `DetectorCommand.RestoreSettings(snapshot, include, includeCalibration, confirmCalibration)` (only differing values written, each read back; calibration needs confirmation and the same unit). Snapshots use the typed `SettingKeys` and the `fieldtick.detector-settings` v1 JSON (`toJson`/`fromJson`); `DeviceSettingsSnapshot.parse` also reads the early plain-text snapshots (compared, never restored). `HandOffCoordinator` (app) owns snapshot → release → resume → diff → restore. Resume is an explicit "Done in the vendor app: reconnect and compare" tap (Device screen notice → Detector details), not `MainActivity.onResume`: a glance back at FieldTick mid-update must not grab the link; if the detector doesn't come back within 2 min it is released again and the hand-off stays pending; `:feature:detectorinfo` shows it as the hand-off review card.
- **Data:** Room v3 → v4 (not v2 → v3: v3 was taken by the rock protocol), auto-migration with `UPDATE … SET deviceKey = deviceSerial`; DAO insert/update fill a blank `deviceKey` with the serial.
- **Not done at that phase:** `SignalConfig.forInterval`, `LiveFrame.doseRateDerived`, `calibrationExtra`, some reduced/mixed screenshot baselines, the `SurveyService` rename and the remaining vendor-name wording pass. Later integration work addressed additional items; consult the code and current driver documents rather than treating this list as a current roadmap.

Phase 1 added `:core:detector`, `:core:detector-testkit`, `:core:detector-radiacode`, `:core:detector-scinticore` and `:feature:detectorinfo`, plus read-only additions to `:core:protocol`. Phase 2 then switched the app over as the concurrent engine, service and UI work merged. The sections below are the original plan, retained for design context.

## 0. Ground rules

- **The app knows drivers, not vendors.** After Phase 2 the only `app/` files that import `app.fieldtick.protocol` or `app.fieldtick.detector.radiacode` are the driver registry wiring (`FieldTickApp`) and the debug screen.
- **Features are gated on `Capabilities`**, never on `driverId`.
- **Storage keys:** RadiaCode and the simulator keep the bare serial. Every new driver uses `"$driverId:$serial"` (`DetectorDriver.storageKey`). Existing data therefore needs no rewrite; see §6.
- **One collector per connection.** `DeviceSession` collects `connection.events()`. Commands go through `connection.execute()`.

## 1. Transport: generalise `GattTransport`

File: `app/src/main/kotlin/app/fieldtick/ble/GattTransport.kt`

1. Make the constructor take a `GattProfile` and implement `DetectorTransport` instead of `RadiacodeTransport`.
2. `open()` drives everything from the profile:
   - discover `profile.serviceUuid` and resolve every `required` characteristic;
   - for each `inboundCharacteristics` entry, call `setCharacteristicNotification` and write `ENABLE_NOTIFICATION_VALUE` or `ENABLE_INDICATION_VALUE` to the CCCD, according to `subscribe`;
   - when `preferredMtu > 23`, request it and record the result in `mtu`;
   - if `bonding != NONE` and the device is not bonded, call `createBond()` and wait for `ACTION_BOND_STATE_CHANGED`. Bond before discovery for `PASSKEY`;
   - request `CONNECTION_PRIORITY_HIGH` if `highConnectionPriority`.
3. `write(data, characteristic)`:
   - split with `splitForWrite(data, profile.chunking, mtu)`;
   - use the characteristic's `writeType`; `WITH_RESPONSE` waits for `onCharacteristicWrite`, which is today's op queue;
   - sleep `interChunkDelayMs` between chunks.
4. `onCharacteristicChanged`: deliver `InboundPacket(c.uuid, value.copyOf())` for every inbound characteristic. Handle indications the same way.
5. `read(uuid)`: add `OpKind.READ` and `onCharacteristicRead`. This serves Device Information (0x180A) in `extraServices`.
6. `readRssi()`: add `OpKind.RSSI` and `onReadRemoteRssi`.
7. On disconnect, call `linkListener(TransportEvent.Disconnected(...))` and keep completing the existing `disconnected` deferred.

Test: keep `GattTransport` thin. Its profile logic should match `LoopbackGattTransport`, which the conformance kit exercises.

## 2. Scanning, Connect sheet and companion pairing

Files: `ble/RadiacodeScanner.kt` (renamed to `ble/DetectorScanner.kt`), `ui/connect/ScanController.kt`, `ui/connect/ConnectFlow*.kt`, `ui/connect/DetectorPorts.kt`, `companion/DetectorCompanion.kt`, `companion/DetectorPresenceService.kt`, and in `:feature:settings` `SettingsState.FoundDetector` / `ScanUiState`.

1. Add `val drivers: DriverRegistry` to the app graph (`FieldTickApp`):

   ```kotlin
   DriverRegistry(listOf(RadiacodeDriver(), ScintiCoreDriver(), SimulatorDriver()))
   ```

   ScintiCore stays behind a debug flag until its spec is implemented.
2. The scanner converts each `ScanResult` into an `Advertisement` (name, service UUIDs, manufacturer data, service data, RSSI) and emits `FoundDevice(address, name, rssi, driverId, confidence)` for `registry.match(ad)`. Scan unfiltered as today, and drop results with no match.
3. `FoundDetector` gains `driverId` and a `vendorLabel`. The Connect sheet shows the driver's `displayName` as a chip, and sorts by confidence, then RSSI.
4. `DetectorCompanion`: CDM association keeps filtering by address. For new pairings, build the `BluetoothLeDeviceFilter` from `registry.scanServiceUuids` and name patterns instead of `RadiacodeGatt`.

## 3. Session: `DeviceSession` over `DetectorConnection`

File: `app/src/main/kotlin/app/fieldtick/session/DeviceSession.kt`

| Today | After |
|---|---|
| `Target.Ble(address, name)` / `Target.Simulator` | `Target.Ble(address, name, driverId)`, `Target.Simulator(driverId = "simulator")` |
| `RadiacodeClient(GattTransport)` | `driver.create(GattTransport(ctx, device, driver.gattProfile), env)` |
| `simulatorTransport()` | `(registry.byId("simulator") as SimulatorDriver).newTransport()` |
| `c.handshake(): DeviceIdentity` | `connection.handshake(): HandshakeResult`, stored in `SessionState.detector` |
| `poll()` loop with `readDataBufRaw` / `decodeDataBuf` / `apply` | `connection.events().collect { onEvent(it) }`. The driver polls. The session keeps the watchdog and the `FORCE_RECONNECT_MS` check (see below). |
| `SampleSpreader` | Deleted. Drivers stamp with `ReadingStamper`; `the drivers and the engine share `model.Clock`. |
| `call(name, bulk) { client -> }` | `suspend fun <R> execute(cmd: DetectorCommand<R>): R`. Bulk is `cmd.bulk`, and `pausedMsSince` stays exactly as is. |
| `withClient(...)` | `executeAsync(cmd)`, fire-and-forget with logging |
| `client.abort(...)` on Bluetooth off | `connection.abort(...)`; the transport also reports `Disconnected` |
| `capture(raw, stopReason)` (raw DATA_BUF capture) | Optional `DetectorConnection.rawCapture` hook. RadiaCode keeps writing captures through a `RadiacodeConnection.onRawBuffer` callback; other drivers log raw frames from the framer. |
| `saveConfig()` | `execute(ReadConfigurationText)` if `RAW_CONFIG_TEXT` |

`onEvent` maps:
- `Reading` → `Sample`, with fallbacks:
  - `cps` missing → skip the reading;
  - `doseRateMicroSvH` missing → `cps / profile.cpsPerMicroSvH`, with `doseRateDerived = true`;
  - `cpsErrPct` missing → Poisson estimate `100 / sqrt(cps · window)`.
- `Status` → battery, temperature, device dose and charging in `SessionState`.
- `DeviceAlarm` / `DeviceNotice` → `DeviceUpdate.DeviceEvents`. The new generic type replaces `List<DataRecord.Event>`.
- `LinkDiagnostic` → log, plus `incompleteBuffers` and `recordCounts`.

Exceptions:
- `DetectorLinkLostException`, or repeated `DetectorProtocolException` / `DetectorTimeoutException` → reconnect with the same backoff;
- `UnsupportedFirmwareException` → terminal error with a firmware hint;
- `UnsupportedCapabilityException` → UI bug: log it, never reconnect.

Watchdog: the force-reconnect threshold becomes `max(FORCE_RECONNECT_MS, 10 × capabilities.nominalReadingIntervalMs)`, because push devices may report only once a second.

**Hand-off** (`HandOffPolicy`): add `release(pauseAutoReconnect: Boolean)` and `resumeAfterHandOff()`.
- `release()` stops the session, persists `handedOff = true` and stops `DetectorPresenceService` kicks.
- `MainActivity.onResume`, while `handedOff`, calls `resumeAfterHandOff()`. That reconnects, then compares `identity.applicationFirmware.build` with the pre-hand-off snapshot.

## 4. Engine: `SurveyEngine` and friends

Files: `engine/SurveyEngine.kt`, `engine/SurveyState.kt`, `engine/SurveyCommands.kt`, `engine/AlarmRouting.kt`, `engine/DeviceControls.kt` (delete it), and `Ports.kt` (unchanged).

1. `onConnected(DetectorIdentity, HandshakeResult)`:
   - build the signal processor with `SignalProcessor(handshake.profile.toModelProfile(identity), SignalConfig.forInterval(caps.nominalReadingIntervalMs), …)`;
   - key the background with `identity.storageKey`, not `id.serial`.
2. `DeviceInfo` (in `SurveyState`):
   - add `driverId`, `vendor`, `storageKey`, `capabilities: Set<Capability>`, `doseRateDerived`, `simulated`;
   - `firmware` becomes `identity.applicationFirmware.version` and `firmwareBuild` its build;
   - `configSource` moves into diagnostics.
3. `DeviceControls` becomes commands:

   | `DeviceControls` | Command |
   |---|---|
   | `resetDose` | `ResetDose` |
   | `setBrightness` / `setAutoOff` | `SetDisplay` |
   | `readAlarmRegisters` | `ReadDeviceAlarms` |
   | `writeBackupAlarms` | `WriteDeviceAlarms` with `DeviceAlarmSettings(doseRateLevelsMicroSvH = [notice, warning], soundSources = ALARMS_ONLY, vibrationSources = ALARMS_ONLY, soundOn = true, vibrationOn = true)` |

   The read-compare-write logic is in `RadiacodeConnection.writeAlarms`. Move `DeviceControlsTest` assertions onto `RadiacodeDriverTest`.

   `DeviceAlarmRegisters` becomes `DeviceAlarmSettings` in µSv/h. The UI converts nothing.
4. Every `device.call(...)` site maps to a command:
   - spectrum: `ReadSpectrum`, returning `DetectorSpectrum` (polynomial calibration list); see §7;
   - locator: `LocatorBeep`;
   - time sync: `SyncTime`;
   - sound / vibration: `SetSoundEnabled` / `SetVibrationEnabled`.

   Guard each command in the engine with `caps.supports(cmd)` and return `Result.failure(Unsupported)` to the UI.
5. `AlarmRouting`: the device-alarm mirror consumes `DetectorEvent.DeviceAlarm(kind, level)`. Map it in `core/alarms` `DeviceAlarmKind.fromDetector(kind, level)` instead of `fromCode(vendorCode)`.
6. Rock measurement and the spectrum snapshot use `identity.storageKey` / `model` / `applicationFirmware`.

## 5. UI

| Screen / file | Change |
|---|---|
| `ui/device/DeviceViewModel.kt`, `DeviceRoute.kt`, `:feature:settings` `DeviceScreen` | Show each control only if its capability exists: brightness and auto-off (`DISPLAY_CONTROL` + `DisplaySpec`), sound/vibration (`SOUND_CONTROL` / `VIBRATION_CONTROL`), event masks (`ALERT_SOURCES`), backup alarms (`DEVICE_ALARM_LEVELS`), locator (`LOCATOR_BEEP`), dose and spectrum reset. Add a **"Detector details"** row that opens `:feature:detectorinfo`. |
| New `ui/detectorinfo/DetectorInfoRoute.kt` + `DetectorInfoViewModel` | Runs `session.execute(ReadDiagnostics(experimental))`. `officialAppInstalled = OfficialAppLauncher.isInstalled`. `onExport` shares a text file through `FileProvider` like the debug bundle. `onHandOffToOfficialApp`: `execute(ReadSettingsSnapshot)` → store it (`files/device-snapshots/<storageKey>-<time>.txt`) → `session.release(pauseAutoReconnect = true)` → `OfficialAppLauncher.open`. |
| `ui/live/LiveMapping.kt` | `simulatorName()` uses the identity (`"${model} (simulator)"`). Show an "estimated" marker when `doseRateDerived`. Hide the spectrum entry without `SPECTRUM`. |
| `ui/records/SpectrumViewModels.kt`, `RecordsPorts.kt` | Gate on `SPECTRUM`. Use the channel count from `SpectrumInfo`. Keep the "same detector" check on `storageKey`. |
| `ui/diagnostics/*`, `ui/debug/DebugScreen.kt` | The debug bundle includes `DetectorInfoExport.toText(…, includeSerials = false)`. Raw capture stays RadiaCode-specific behind `RadiacodeConnection`. |
| `ui/settings/SettingsViewModel.kt` (`DetectorBits`) | Use `vendor` + `model` from `DeviceInfo`. |
| `:feature:settings` `logic/DeviceRegisters.kt` (`DeviceSignal`, `DisplayOffTime`) | Replace with `AlertSource` and `DisplaySpec.autoOffChoicesS` from the capabilities. |
| Strings mentioning RadiaCode (`strings_device.xml` pair/release, `strings_setup.xml`, `strings_about.xml`, `strings_diag.xml` simulator, `strings_alarms.xml` device write and relative footer, sessions `st_cmp_fair_body`, spectrum `sp_*`) | Make generic ("your detector") or insert the vendor name via `%1$s`. Keep the RadiaCode-only texts (rctrk export, "official RadiaCode app") but show them only when `driverId == radiacode`. This is the only allowed `driverId` check, and it is for wording only. |
| Share-a-rock card (`core/export/FindCard.kt`) | The device line shows `model · firmware`, never the serial (owner's request). |
| Wear (`core/wearbridge` `LiveFrame`) | Add `doseRateDerived: Boolean = false`. Nothing else is detector-specific. |

## 6. Data and migrations

- **Settings (DataStore, `SettingsCodec`)**
  - `lastDeviceAddress` / `lastDeviceName`: add `lastDeviceDriverId`. A missing value means `"radiacode"`, so this is an additive key with no migration.
  - `FieldTickApp.savedTarget()` prefs: add `"driver"`, defaulting to `radiacode`.
  - Backgrounds `device.bg.<serial>`: the key becomes `device.bg.<storageKey>`. For RadiaCode the storage key *is* the serial, so existing entries keep working; new drivers write `device.bg.scinticore:SC-…`. No rewrite is needed.
- **Room (`core/data` `Entities.kt`, DB v2 → v3, auto-migration)**
  - Add `deviceDriver TEXT NOT NULL DEFAULT 'radiacode'` to `Session`, `RockMeasurement` and `SpectrumSnapshot`.
  - `deviceSerial` keeps the vendor serial for display and export; add `deviceKey TEXT NOT NULL DEFAULT ''` for lookups.
  - Hand-written `Migration(2, 3)`: `UPDATE … SET deviceKey = deviceSerial`.
  - Background-spectrum lookups (`latestBackground(serial)`, `RecordsStore` SQL `WHERE deviceSerial = ?`) switch to `deviceKey`.
  - Add a `MigrationTestHelper` test with a v2 fixture.
  - `firmware` keeps the application version. Add `firmwareBuild TEXT DEFAULT NULL` so data can be invalidated when the build changes (firmware hand-off).
- **Backups (`core/data/backup`)**: the schema version bump follows Room. Older backups restore through the same migration.
- **Device settings snapshots**: `fieldtick.detector-settings` JSON files under `files/device-snapshots/` (early builds wrote `.txt`), included in backups. Restoring goes through `RestoreSettings`; the energy calibration needs a separate confirmation (`includeCalibration` + `confirmCalibration`, capability `ENERGY_CALIBRATION_WRITE`).

## 7. RadiaCode-specific assumptions found outside the protocol module

| Where | Assumption | Generalisation |
|---|---|---|
| `core/model` `DetectorProfile(model, serial, cpsPerMicroSvH)` | Same name as the richer `app.fieldtick.detector.DetectorProfile`; the comment lists RC models | Keep the model type for the signal chain; build it via `toModelProfile(identity)`. Rename the detector type to `DetectorPhysics` if the clash bothers anyone. |
| `core/protocol` `DeviceIdentity.cpsPerMicroSvH` / `model` regex | Sensitivity table in the protocol | Moved to `RadiacodeModels` (`:core:detector-radiacode`); delete it from `DeviceIdentity` in Phase 2. |
| `core/model` `Sample.cpsErrPct`, `doseRateErrPct` | The device reports errors | Optional in `Reading`; the session derives Poisson errors (`Capability.DEVICE_UNCERTAINTY`). |
| `core/model` `Sample.doseRateMicroSvH` | The device computes dose rate | Derived from cps / sensitivity when `DOSE_RATE` is missing, flagged `doseRateDerived` end to end (`Sample`, `LiveFrame`, export column). |
| `core/signal` `SignalConfig` (~2 Hz) | 500 ms readings, device-filtered cps | `SignalConfig.forInterval(nominalMs)`. Use `Reading.counts` when `INTERVAL_COUNTS` (exact ticks); `deviceFiltered` tells the smoother not to double-filter. |
| `core/signal` `Rock.kt`, `Background.kt` comments (RC-110 vs RC-103) | Comments only | Wording. |
| `core/signal` `spectrum/Spectrum.kt` `EnergyCalibration(a0, a1, a2)` | Quadratic calibration, CsI 8.4 % resolution in docs, `typical RC-110` | Accept a polynomial (`DetectorSpectrum.calibration`), degree from `SpectrumInfo`. Resolution comes from `DetectorProfile.resolutionAt662`. |
| `core/signal` `IsotopeClassifier` | Tuned on synthetic RC-110 spectra (1024 channels) | Rebin to energy windows (already energy based); validate per profile; disable hints when `resolutionAt662 == null`. |
| `core/protocol` `Spectrum.CHANNELS = 1024`, `SimulatedRadiacode.spectrum = LongArray(1024)` | Fixed 1024 channels | RadiaCode-only now; the app uses `SpectrumInfo.channels`. |
| `core/data` `SpectrumSnapshot(a0, a1, a2, channels)` | Quadratic calibration columns | Keep the columns. Add `calibrationExtra TEXT` (JSON array) for higher-degree terms when a driver needs it. |
| `core/data` settings `device.bg.<serial>` | Bare serial key | `storageKey` (§6). |
| `core/alarms` `AlarmTypes.DeviceAlarmKind(code)` | RadiaCode `DeviceEventCode` numbers | Map from `DetectorEvent.DeviceAlarm(kind, level)`. |
| `core/alarms` / `AlarmConfig.writeDeviceAlarms` | The device has two dose-rate levels in µR/h | `Capabilities.deviceAlarmLevels`; units handled in the driver. |
| `core/export` `RadiaCodeNames`, `RcTrack` (`.rctrk`), `SpectrumXml` (`RadiaCode-110` names), `N42Writer` (`RadInstrumentModelName` fallback "RadiaCode") | Exports assume RadiaCode naming | `.rctrk` / RadiaCode XML offered only for `driverId == radiacode` (their consumers expect RadiaCode). N42 / CSV / GPX / GeoJSON use `vendor` + `model` (fallback "FieldTick detector"). `FindCard` shows model + firmware, no serial. |
| `core/export` `ExportModels.deviceSerial` docs (`RC-110-000042`) | Docs | Wording. |
| `app` `engine/DeviceControls.kt` | VSFR register writes | Deleted; commands (§4). |
| `app` `ui/live/LiveMapping.simulatorName()` = "RC-110 (simulator)" | Simulator is an RC-110 | From the identity. |
| `app` `prefs/UiPrefs` simulator comment, `strings_diag.xml` "A fake RC-110" | Copy | Generic. |
| `app` `service/RadiacodeService` (name), notification falls back to the serial | Name only | Rename to `SurveyService` when nobody else is editing it (pure rename). |
| `app` `ble/RadiacodeScanner`, `companion/*` | Service UUID + `RC-` prefixes | Registry matchers (§2). |
| `app` `session/DeviceSession` `saveConfig`, `capture` | CONFIGURATION text, DATA_BUF capture | Driver hooks (§3). |
| `:feature:settings` `DeviceSignal`, `DisplayOffTime` | SOUND_CTRL bit layout, 5/10/15/30 s auto-off | `AlertSource`, `DisplaySpec` (§5). |
| `:feature:sessions` / `:feature:spectrum` strings | "RadiaCode", "RC-110 counts 2.5× an RC-103" | Generic wording or the vendor placeholder. |

## 8. Test plan

1. **Unit / JVM**
   - The conformance kit runs for RadiaCode, Simulator, ScintiCore and Raysid (`:core:detector-raysid`, at MTU 23, MTU 185 and without Device Information).
   - Port the `DeviceControlsTest` cases into `RadiacodeDriverTest`.
   - `DeviceSessionTest`, new and Robolectric-free, using `LoopbackGattTransport` through an injected `transportFactory`: reconnect backoff, watchdog with push vs poll intervals, bulk pause accounting with `cmd.bulk`, hand-off release and resume, no reconnect on `UnsupportedCapabilityException`.
   - `SurveyEngineTest`: run the existing suite with the simulator driver (it must stay green unchanged except for imports). Add a ScintiCore-fake run: no dose rate means derived dose with the flag set, and no spectrum UI paths.
   - Data: `MigrationTestHelper` v2 → v3 (`deviceKey` filled, `deviceDriver = radiacode`); settings codec round trip with and without `lastDeviceDriverId`; background lookup by storage key for old entries.
   - Gating: `DeviceViewModelTest` checks that with ScintiCore capabilities the display, alarm and spectrum controls are absent.
2. **Screenshots**
   - Device screen for RadiaCode (unchanged) and for ScintiCore (reduced).
   - Connect sheet with mixed drivers.
   - Detector details already recorded (`feature/detectorinfo/screenshots`).
3. **On hardware (RC-110, Example Phone)**
   - The FW_SIGNATURE and RD_FLASH values match the official app's Device info screen.
   - Capture the official app's `RD_VIRT_SFR SYS_FW_VER_BT` request bytes (HCI snoop) to settle the address (`0xFFFF0010` vs `0x0FFFF010`). Then enable it in `RadiacodeConnection.firmwareInfo()` and mark the catalogue entry `readable`.
   - RD_FLASH decodes with `signatureValid = true`; record the 460 B reply as a fixture with the serial redacted.
   - The SFR directory parses. Record its real format and replace the synthetic fixture.
   - Register batch decoding is sane (DISP_BRT equals the device setting, which confirms the low-byte rule).
   - 30-minute survey shows no regression in sample rate or watchdog.
   - Hand-off round trip with the official app installed and uninstalled.
4. **Manual**
   - TalkBack on Detector details.
   - Glove mode and 130 % font.
   - The exported text contains no serial unless enabled.

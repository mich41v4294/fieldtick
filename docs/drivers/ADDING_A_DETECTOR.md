# Adding a detector to FieldTick

FieldTick talks to detectors through a vendor-neutral driver layer, `:core:detector`. A new detector normally needs one driver module, a simulator or fake peripheral, and a test class that passes the shared conformance kit. App, engine and UI feature selection is driven by **capabilities**, not by detector brand; brand-specific branches are limited to persistence, display and format hand-off.

```
:core:detector            API: DetectorDriver, DetectorTransport, LinkProfile, Channel, DiscoveredEndpoint,
                          GattProfile, DetectorConnection, Capabilities, DetectorEvent, DetectorCommand,
                          CustomDetectorConfig, DetectorConfigStore, diagnostics, firmware types, framers
:core:detector-testkit    DetectorConformanceSuite (JUnit), SimulatedDetector, LoopbackStreamTransport
:core:detector-radiacode  RadiacodeDriver and SimulatorDriver (BLE GATT and USB bulk; see RADIACODE.md)
:core:detector-raysid     RaysidDriver (push style, Microchip Transparent UART, compressed spectra; see RAYSID.md)
:core:detector-atom       AtomDriver: AtomFast/AtomSwift/AtomTag, fixed 13-byte frames, DIS identity    (ATOM.md)
:core:detector-kc761      Kc761Driver: NUS under a vendor service, MTU floor, spectrum, read-only      (KC761.md)
:core:detector-bgeigie    BGeigieDriver: $BNRDD sentences, device GPS position, derived dose            (BGEIGIE.md)
:core:detector-multigeiger MultiGeigerDriver: standard Heart Rate service carrying CPM                  (MULTIGEIGER.md)
:core:detector-radpro     RadProDriver: read-only USB serial protocol
:core:detector-gqgmc      GqGmcDriver: GQ stock-firmware USB serial protocol
:core:detector-linegeiger LineGeigerDriver: configurable text lines over SPP, USB serial or BLE
:core:detector-lan        TcpTransport, HttpPollTransport, generic JSON and uRADMonitor drivers (LAN_TRANSPORTS.md)
:core:detector-opengamma  OpenGammaDriver: USB CDC text protocol and spectra
:core:detector-shproto    ShprotoDriver: Atom Spectra / Atom-Nano / GS-MAX binary USB protocol
:core:detector-scinticore ScintiCoreDriver: WIM BLE GATT + DPU binary UART, 4096-channel spectra   (SCINTICORE.md)
:core:audiopulse-android  AudioInputDriver (self-sourcing PCM through LinkProfile.AudioInput; see AUDIO_INPUT.md)
```

Useful core helpers: `NordicUart.profile(serviceUuid = …, minimumMtu = …)` with
`GattProfile.requireMinimumMtu()` (`MtuTooSmallException`), `readDeviceInformation()` for 0x180A,
`DetectorTransport.peerAddress` / `peerName` for devices without a serial over GATT,
`AdvertisementMatcher.nameRequiresService` for generic names, and `Reading.position` +
`Capability.DEVICE_POSITION` for detectors with their own GPS.

## 0. Start from a capture (recommended)

Users of an unsupported detector can send a **capture ZIP** from the app (Settings > Help and feedback > Request support for a detector): advertisement, GATT table or USB descriptors, Device Information strings and timestamped raw frames, collected read-only and redacted on the phone ([format](CAPTURE_FORMAT.md)). When an issue has one, generate a module skeleton from it:

```
./gradlew :tools:capture-to-driver:generateDriver -Pcapture=/path/to/capture.zip -Pname=ExampleEx100
```

`-Pname` is the driver name in PascalCase; `-Poutput=<dir>` overrides the default `core/detector-example-ex100`, and an existing non-empty directory is never overwritten. The task writes:

- `build.gradle.kts` like the other driver modules;
- `<Name>Driver.kt` with the `AdvertisementMatcher` (name prefix, vendor and generic service UUIDs, manufacturer ids), the `GattProfile` from `gatt.json` (write, notify/indicate and read characteristics, MTU) or the USB link and `UsbMatcher` from `usb.json`; `create()` is a `TODO`, the driver is marked experimental;
- `<Name>Protocol.kt` with frame-boundary guesses from `frames.jsonl`: common sync bytes, a delimiter (text protocols), fixed length, a length field (offset, size, endianness, adjustment) and checksum candidates (sum8, xor8, CRC-8, CRC-16 variants) with hit ratios, as a `framer()` and as comments;
- `src/test/resources/capture/*` fixtures, `<Name>ReplayTest` (feeds the captured frames through the framer) and a `<Name>ConformanceTest` stub for `DetectorConformanceSuite`;
- a `*-driver-metadata.json` (experimental) and `GENERATED.md` with the next steps (add the module to `settings.gradle.kts` and `app/build.gradle.kts`, run `generateDocs checkDocs`).

The output is a starting point, not a driver. The statistics are guesses over the captured notifications (a notification is not necessarily a frame); verify each against the vendor documentation or another capture, and use the `markers.jsonl` timeline ("button pressed at 12.4 s") to find which frames carry which meaning. If the capture came from a user without the device at hand, ask in the issue for a second capture with the detector in a known state (a source nearby, a mode change) and a tester for the first driver build.

## 1. Collect the facts first

Collect the facts for the device first (a filled-in sheet per area pays off when the protocol turns out odd). You need:

| Area | Exactly what | Lands in |
|---|---|---|
| Advertising | Advertised name pattern, service UUIDs in the advertisement, manufacturer company id and payload layout | `AdvertisementMatcher` |
| GATT | Service UUID; each characteristic's UUID, properties (write / write-without-response / notify / indicate / read) and purpose | `GattProfile`, `CharacteristicSpec` |
| Link | MTU the device supports; max write size; whether writes must be paced; pairing/bonding (none, just works, passkey); one client at a time? | `GattProfile.preferredMtu`, `chunking`, `interChunkDelayMs`, `bonding`, `HandOffPolicy` |
| Framing | Sync bytes, header layout, length field (offset, size, endianness, what it counts), checksum (algorithm, init, range), max frame size. Can frames span notifications? Can several share one? | `framing.LengthFieldFramer` / `DelimiterFramer` + `Checksums`, or your own `StreamFramer` |
| Model | Request/response, or pushed? Request ids/sequence numbers? Timeouts? Does the device stream on its own after subscribing, or need a "start" command? | Connection design (poll loop vs inbound channel) |
| Data | Every message: field, type, endianness, unit, scale, valid range, sentinel values for "not available" | `parse*` functions + unit tests |
| Units | Is the rate cps or cpm? Device-filtered or raw? Is a dose rate provided (µSv/h, µR/h, nSv/h)? Counts per interval (exact integers)? Pulse timestamps? Uncertainty? | `DetectorEvent.Reading`, capabilities `LIVE_COUNT_RATE`, `DOSE_RATE`, `INTERVAL_COUNTS`, `PULSE_EVENTS`, `DEVICE_UNCERTAINTY` |
| Physics | Sensor (crystal or tube), volume, Cs-137 sensitivity (cps per µSv/h), spectrum channels, energy calibration form, energy range, resolution at 662 keV | `DetectorProfile`, `SpectrumInfo` |
| Commands | Beep/locate, time sync (format, time zone), dose reset, spectrum reset/read, alarm thresholds, sound/vibration/display settings | `DetectorCommand` mapping |
| Device info | Serial, model, firmware/hardware versions (from which message or the Device Information Service 0x180A), battery, temperature | `DetectorIdentity`, `Status` events, `diagnostics()` |
| Firmware | How is it updated? Is the protocol documented (Nordic DFU, mcumgr/SMP, custom)? Signed images? Recovery? | `FirmwareUpdatePath`, optional `FirmwareManager` |
| Samples | Captured raw notifications (hex, with timestamps) for each message type: the app's capture ZIP (see section 0) or an nRF Connect log | Test fixtures |

## 2. Implement

1. **Module.** Copy `core/detector-scinticore/build.gradle.kts` (JVM, `api(project(":core:detector"))`, `testImplementation(project(":core:detector-testkit"))`) and add it to `settings.gradle.kts`.
2. **`GattProfile`.**
   - Nordic UART devices: `NordicUart.profile(name, preferredMtu = …)`.
   - Other devices: list the characteristics with their roles. The transport performs discovery, CCCD writes (notify or indicate), the MTU request and write chunking from this description. Add optional Device Information characteristics through `extraServices`.
3. **`DetectorDriver`.** Set `id` (stable, lower case, stored with the user's data), `displayName`, `vendor`, `links` (`List<LinkProfile>`), and the matcher(s) for each link it supports (`matcher` for BLE, `usbMatcher`, `sppMatcher`, `nsdMatcher`). `storageKey(serial)` defaults to `"$id:$serial"`; don't override it.
   - `gattProfile` is kept as a deprecated bridge returning the first `LinkProfile.BleGatt` profile for one release; new drivers override `links` directly.
   - **BLE matcher rule:** a shared service such as Nordic UART goes in `genericServiceUuids`, never in `serviceUuids`. A generic service counts only together with a name or manufacturer-data match, so two NUS detectors never claim each other's devices. The same applies to other shared UART services, such as Microchip's Transparent UART used by Raysid. The kit rejects a bare-NUS advertisement.
   - **USB matcher rule:** `UsbMatcher` requires `vid`, `pid`, **and** `interfaceClass` (never VID alone). `DriverRegistry.match(DiscoveredEndpoint.Usb)` and `UsbMatcher` refuse generic/shared chips and bootloaders listed in `UsbId.AMBIGUOUS_USB_IDS` (such as CH340 `1A86:7523`, STM32 DFU `0483:DF11`, CP210x `10C4:EA60`, FT232 `0403:6001`, PL2303 `067B:2303`) so unrelated hardware is never auto-claimed.
   - **SPP / LAN / Audio rules:** `SppMatcher` requires a non-empty name prefix/pattern; `NsdMatcher` matches normalised mDNS service types plus optional name/TXT predicates; `DiscoveredEndpoint.Audio` is never auto-claimed (the user selects and configures it).
4. **Protocol object.** A pure `object XProtocol` holding `encode…`, `decode…` and `parse…` functions plus a `newFramer()`. Unit-test it against captured fixtures.
5. **`DetectorConnection`.** Extend `BaseDetectorConnection`, which already provides:
   - the capability guard: unadvertised commands throw `UnsupportedCapabilityException` and never reach your code;
   - state checks: commands before `handshake()` fail, and so does anything after `close()` or `abort()`;
   - exception translation: override `translate()` to map your exceptions to `DetectorLinkLostException`, `DetectorTimeoutException`, `DetectorRejectedException` or `DetectorProtocolException`.

   In the constructor:
   - `transport.setInboundHandler { … }`: feed the framer. Route reply frames to a reply channel and pushed data to a data channel. Never block.
   - `transport.setLinkListener { if (it is TransportEvent.Disconnected) abort(…) }`.
   - `onAbort()`: close your channels with a `DetectorLinkLostException` so pending waits fail at once.

   Then implement the three abstract members:
   - `doHandshake()`: identify the device (model, serial, firmware), sync time if needed, discard stale backlog, and return `HandshakeResult(identity, capabilities, profile)`. **Advertise only what you implement.**
   - `events()`: a cold `flow {}`.
     - Push devices: receive from the data channel and map frames to events.
     - Polling devices: loop request → map → `delay(nominalInterval)` (see `RadiacodeConnection`).
     - Stamp readings with `env.clock` through `ReadingStamper`, so elapsed times are strictly increasing.
     - Report single bad frames as `LinkDiagnostic`. Throw only for a lost link or repeated failure.
   - `perform(command)`: a `when` over the commands you advertise. Serialise requests with a `Mutex` and wait for the reply with a timeout.
6. **Diagnostics.**
   - Implement `ReadDiagnostics` with `DiagnosticSection`s, using the shared `DiagnosticKeys` where they fit so the UI can translate the labels. Add `ReadFirmwareInfo`, and `ReadRegisters` / `ReadConfigurationText` if the device has them.
   - Mark serials `sensitive = true`.
   - `ReadSettingsSnapshot` should capture anything a firmware update or reset could change.
7. **Simulator.** Write a `SimulatedPeripheral` that speaks the real protocol (see `ScintiCoreWimSimulator`).
   - Put it behind `LoopbackGattTransport(profile, fake, mtu = 23)`. The loopback enforces write chunk sizes and notification sizes of at most MTU − 3, so a small MTU makes sure your framing copes with split frames.
   - Push devices: start a ticker in the `scope` you are given; it runs on virtual time in tests.

## 3. Test

```kotlin
class MyDetector(scope: CoroutineScope) : SimulatedDetector { … }   // transport, advertisement, trueCps, dropLink, injectGarbage, truncateNextFrame

class MyDriverConformanceTest : DetectorConformanceSuite() {
    override val driver = MyDriver()
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = MyDetector(scope)
}
```

The kit (13 tests) checks:
- the GATT profile is valid;
- the advertisement is recognised and strangers are not;
- the handshake returns a complete identity, capabilities and profile, and `firmwareManager` is present only when firmware update is advertised;
- commands before the handshake fail cleanly;
- readings are monotonic, finite and in range, and every field is backed by a capability;
- units are sane: median cps is within ±40 % of the true rate, and dose rate is within ×2 of cps / sensitivity;
- every unadvertised command fails with `UnsupportedCapabilityException`, every advertised one succeeds, and the stream keeps going afterwards;
- diagnostics and the settings snapshot are complete;
- a lost link or `abort()` ends the stream with `DetectorLinkLostException` and makes commands fail fast;
- garbage and truncated frames never crash: only `DetectorException`s escape, and readings resume;
- a closed connection rejects everything.

Run `./gradlew :core:detector-<name>:test`. Add driver-specific tests next to it: protocol fixtures from real captures, command round trips and event mapping.

## 4. Wire it in

Register the driver in `AppGraph.DRIVERS` (the original Phase 2 design is retained in [`PHASE2_WIRING_PLAN.md`](PHASE2_WIRING_PLAN.md)). Scanning, connecting, the Live screen, alarms, audio, the watch, recording and exports then work through capabilities:
- no `DOSE_RATE`: the app derives µSv/h from cps / sensitivity and labels it as estimated;
- no `SPECTRUM`: the spectrum tab is hidden;
- no `DEVICE_ALARM_LEVELS`: the "write alarms to the detector" option is hidden.

## 5. Non-BLE links (USB, Classic SPP, LAN, Audio)

`DetectorTransport` is link-agnostic:

- **`LinkProfile`** declares what a driver speaks: `BleGatt`, `UsbSerial`, `UsbBulk`, `BtSpp`, `Tcp`, `HttpPoll`, and `AudioInput` (self-sourcing link for analog/USB-C mic pulse counters where the driver manages `AudioRecord` internally and writes nothing on `Channel.Stream`).
- **`Channel`** is either `Channel.Gatt(uuid)` (BLE characteristics) or `Channel.Stream` (single byte stream). `InboundPacket(channel, bytes)` carries the channel; `characteristic` is a compatibility getter that returns the UUID for `Channel.Gatt` or `null` for `Channel.Stream`.
- **`maxWrite`** is the maximum logical payload size per write (`MTU − 3` / chunk size on BLE GATT, `maxPacket` on USB bulk, `Int.MAX_VALUE` on streams).
- **`TransportEvent`** reports `Disconnected`, `MtuChanged`, `PermissionLost` (USB revoked, LAN `ACCESS_LOCAL_NETWORK` denied, audio denied), `Detached` (USB unplug), and `BlockedWhileLocked` (GrapheneOS USB charging-only while locked).
- **Session reconnect policies** (`DeviceSession` / `LinkReconnectPolicy`):
  - `BleCdm`: backoff 1 → 15 s with CompanionDeviceManager `autoConnect` fallback.
  - `UsbAttachWait`: no backoff loop; waits for USB attach and surfaces `LinkProblem.UnlockRequired` when locked.
  - `SppBackoff`: socket reopen backoff 2 → 30 s.
  - `LanPauseOnLoss`: pauses reconnect while Wi-Fi/LAN is unavailable (`onNetworkStateChanged`).
- **Stream testing:** use `LoopbackStreamTransport` in `:core:detector-testkit`, which supports byte-at-a-time splitting, burst coalescing (e.g. 64 KiB), mid-frame drops, garbage injection, stall/unstall, and every terminal `TransportEvent`. Subclass `DetectorConformanceSuite` and override `linkProfile` when testing a non-BLE link.

## 6. Custom detector configuration persistence

Configurable drivers (generic text-line serial/SPP counters, audio click counters and generic JSON HTTP endpoints) store user-created profiles via `CustomDetectorConfig` and `DetectorConfigStore` (`:core:detector`), implemented in `:core:data` by `SettingsDetectorConfigStore` (`FieldTickData.detectorConfigs`).

- Entries are stored in the `fieldtick_settings` Preferences DataStore under `device.custom.<id>`, so they are **automatically included** in local ZIP backups, folder backups, and Google Drive backup & restore without a Room schema migration.
- Single-file import/export uses the `fieldtick.detector-config` v1 JSON envelope (`CustomDetectorConfig.encode` / `decode`, the single codec also used by the Import Hub; the validation rules are listed in [IMPORT_FORMATS.md](../IMPORT_FORMATS.md)):

```json
{
  "schema": "fieldtick.detector-config",
  "version": 1,
  "driverId": "line-geiger",
  "displayName": "ESP32 SBM-20",
  "config": { "preset": "curiebt", "baudRate": 115200 },
  "createdAt": 1798027200000
}
```

## Maturity and promotion criteria

Maturity is modelled at three levels:

1. **Driver**: `*-driver-metadata.json` `status` (`supported` / `experimental`, rendered in the README) and, for
   drivers that must stay out of normal use, `DetectorDriver.experimental = true` (listed with an "Experimental" badge in every picker; hidden when the user switches off
   Settings › Diagnostics › Detectors › *Experimental detectors*, which is on by default; app policy in `DriverRegistry.visibleTo`). A driver may be `experimental` in the README but still selectable
   (generic/user-configured drivers); the code flag is only for drivers whose identification is still a guess.
2. **Capability**: `Capabilities.experimental` (subset of `supported`), offered only with
   `DriverEnvironment.experimentalFeatures` (the same *Experimental detectors* switch); the conformance suite enforces this.
   Developer mode is separate: it only unlocks simulators and debug tools.
3. **Command**: `DetectorCommand.requires` containing an experimental capability.

A driver is promoted to `supported` only when **all** of these hold (conservative; physical hardware is not
required because few contributors own every device, but it is recorded as pending):

- The wire protocol is published by the vendor/firmware author, or confirmed by at least two independent sources.
- The parser and framer are tested with vendor examples or captured frames, and the driver passes
  `DetectorConformanceSuite` (including fault injection and reconnect).
- The driver is read-only (no device-setting writes unless documented and intended).
- Identification does not rely on a guess (advertised name/UUID confirmed, or the user picks the driver explicitly).
- Dose/sensitivity values come from the device or a documented tube profile, not an uncalibrated placeholder.
- No open known defects.

Otherwise it stays experimental and the reason is kept in the metadata `limitations`. A capability is promoted only
when two sources agree on its layout and scale (see the Raysid accumulated-dose rule in [RAYSID.md](RAYSID.md)).

## 7. Generate the README support list

Each production driver keeps a JSON file next to its `*Driver.kt`, named `*-driver-metadata.json`.
The README generator discovers every `core/**/*driver-metadata.json` file recursively; there is no
separate hand-written README detector list to update. A new driver therefore needs its metadata, not a README edit.
The metadata contains `displayName`, `transports`, `status` (`supported` or `experimental`),
`readOnly`, `capabilities`, `limitations`, and `attribution`. Every entry must have either
`documentation`, a repository-relative link to the driver notes, or `documentationNote`, a visible
explanation of why no dedicated link is provided. The two fields are mutually exclusive, and a linked
file must exist. `simulator: true` identifies a simulator. Keep attribution aligned with
[NOTICE](../../NOTICE) and the driver-specific documents.

After changing a driver or its metadata, regenerate and commit the marked README section:

```sh
./gradlew generateDocs
./gradlew checkDocs   # verifies without changing any file
```

CI runs the generator tests and the check task. The release workflow regenerates the section and
includes it in the same conditional README pull request as the screenshots. Do not edit the text
between the BEGIN GENERATED and END GENERATED comments (`supported-detectors`) by hand.

## Checklist

- [ ] Protocol spec written up in `docs/drivers/<NAME>.md` (see SCINTICORE.md for the level of detail expected); raw captures for every message type saved as fixtures
- [ ] `GattProfile.validate()` is empty; MTU, chunking and pacing confirmed on hardware
- [ ] Shared services (NUS) only in `genericServiceUuids`; the device is matched by name or manufacturer data
- [ ] Capabilities list only what is implemented and verified
- [ ] Units verified against the device's own display (dose rate, cps or cpm)
- [ ] Sensitivity (cps per µSv/h) and source recorded in `DetectorProfile.source`
- [ ] Conformance kit green; protocol parser fixtures green
- [ ] Serials marked sensitive; storage key = `"$id:$serial"`
- [ ] Licence of any reference code checked (MIT, BSD or Apache only; keep notices in `NOTICE`)
- [ ] Metadata has a valid `documentation` link or an intentional `documentationNote`
- [ ] Firmware: `FirmwareUpdatePath` set honestly; no `FirmwareManager` unless the spec documents the protocol and every `FirmwareUpdateGuard` check is implemented

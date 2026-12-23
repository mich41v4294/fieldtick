# Adding a detector to FieldTick

FieldTick talks to detectors through a vendor-neutral driver layer, `:core:detector`. A new detector needs one driver module, a simulator for it, and a test class that passes the shared conformance kit. No app, engine or UI code branches on the detector type: features are switched on and off by **capabilities**.

```
:core:detector            API: DetectorDriver, DetectorTransport, GattProfile, DetectorConnection,
                          Capabilities, DetectorEvent, DetectorCommand, diagnostics, firmware types, framers
:core:detector-testkit    DetectorConformanceSuite (JUnit) + SimulatedDetector harness interface
:core:detector-radiacode  RadiacodeDriver, SimulatorDriver (reference implementation, polling)
:core:detector-scinticore ScintiCoreDriver skeleton (push/notification style, Nordic UART placeholder)
:core:detector-raysid     RaysidDriver (push style, Microchip Transparent UART, compressed spectra; see RAYSID.md)
:core:detector-atom       AtomDriver: AtomFast/AtomSwift/AtomTag, fixed 13-byte frames, DIS identity    (ATOM.md)
:core:detector-kc761      Kc761Driver: NUS under a vendor service, MTU floor, spectrum, read-only      (KC761.md)
:core:detector-bgeigie    BGeigieDriver: $BNRDD sentences, device GPS position, derived dose            (BGEIGIE.md)
:core:detector-multigeiger MultiGeigerDriver: standard Heart Rate service carrying CPM                  (MULTIGEIGER.md)
:core:audiopulse-android  AudioInputDriver (self-sourcing: PCM from the audio input via an adapter transport; see AUDIO_INPUT.md)
```

Useful core helpers: `NordicUart.profile(serviceUuid = …, minimumMtu = …)` with
`GattProfile.requireMinimumMtu()` (`MtuTooSmallException`), `readDeviceInformation()` for 0x180A,
`DetectorTransport.peerAddress` / `peerName` for devices without a serial over GATT,
`AdvertisementMatcher.nameRequiresService` for generic names, and `Reading.position` +
`Capability.DEVICE_POSITION` for detectors with their own GPS.

## 1. Collect the facts first

Fill in [`SCINTICORE_SPEC_TEMPLATE.md`](SCINTICORE_SPEC_TEMPLATE.md), or a copy of it for any other device. You need:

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
| Samples | Captured raw notifications (hex, with timestamps) for each message type, ideally an nRF Connect log | Test fixtures |

## 2. Implement

1. **Module.** Copy `core/detector-scinticore/build.gradle.kts` (JVM, `api(project(":core:detector"))`, `testImplementation(project(":core:detector-testkit"))`) and add it to `settings.gradle.kts`.
2. **`GattProfile`.**
   - Nordic UART devices: `NordicUart.profile(name, preferredMtu = …)`.
   - Other devices: list the characteristics with their roles. The transport performs discovery, CCCD writes (notify or indicate), the MTU request and write chunking from this description. Add optional Device Information characteristics through `extraServices`.
3. **`DetectorDriver`.** Set `id` (stable, lower case, stored with the user's data), `displayName`, `vendor`, `gattProfile` and `matcher`. `storageKey(serial)` defaults to `"$id:$serial"`; don't override it.
   - **Matcher rule:** a shared service such as Nordic UART goes in `genericServiceUuids`, never in `serviceUuids`. A generic service counts only together with a name or manufacturer-data match, so two NUS detectors never claim each other's devices. The same applies to other shared UART services, such as Microchip's Transparent UART used by Raysid. The kit rejects a bare-NUS advertisement.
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
7. **Simulator.** Write a `SimulatedPeripheral` that speaks the real protocol (see `FakeScintiCore`).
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

Add the driver to the app's `DriverRegistry` (Phase 2, see [`PHASE2_WIRING_PLAN.md`](PHASE2_WIRING_PLAN.md)). Scanning, connecting, the Live screen, alarms, audio, the watch, recording and exports then work through capabilities:
- no `DOSE_RATE`: the app derives µSv/h from cps / sensitivity and labels it as estimated;
- no `SPECTRUM`: the spectrum tab is hidden;
- no `DEVICE_ALARM_LEVELS`: the "write alarms to the detector" option is hidden.

## Checklist

- [ ] Spec template filled; raw captures for every message type saved as fixtures
- [ ] `GattProfile.validate()` is empty; MTU, chunking and pacing confirmed on hardware
- [ ] Shared services (NUS) only in `genericServiceUuids`; the device is matched by name or manufacturer data
- [ ] Capabilities list only what is implemented and verified
- [ ] Units verified against the device's own display (dose rate, cps or cpm)
- [ ] Sensitivity (cps per µSv/h) and source recorded in `DetectorProfile.source`
- [ ] Conformance kit green; protocol parser fixtures green
- [ ] Serials marked sensitive; storage key = `"$id:$serial"`
- [ ] Licence of any reference code checked (MIT, BSD or Apache only; keep notices in `NOTICE`)
- [ ] Firmware: `FirmwareUpdatePath` set honestly; no `FirmwareManager` unless the spec documents the protocol and every `FirmwareUpdateGuard` check is implemented

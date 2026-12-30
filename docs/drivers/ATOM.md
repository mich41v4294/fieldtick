# Atom family driver (AtomFast, AtomSwift, AtomTag)

Module `:core:detector-atom`, driver id `atom`, class `app.fieldtick.detector.atom.AtomDriver`.
Status: implemented against published sources and a simulator. **Not yet tested on hardware.**

## What it does

| Area | Implementation |
|---|---|
| Link | BLE GATT, service `63462A4A-C28C-4FFD-87A4-2D23A1C72581`, no bonding, MTU 23 (the device ignores the MTU exchange) |
| Data | Subscribes to `70BC767E-7A1A-4304-81ED-14B9AF54F7BD`. One 13-byte notification every 2 s, no framing needed |
| Settings | `EA50CFCD-AC4A-4A48-BF0E-879E548AE157` is declared as WRITE (the profile needs a write role) but **never written**. The driver is read-only |
| Identity | Device Information Service 0x180A: model 0x2A24, serial 0x2A25, firmware 0x2A26, hardware 0x2A27, software 0x2A28, manufacturer 0x2A29. All optional. Missing serial falls back to `BLE-<address>` from `DetectorTransport.peerAddress`; if neither exists the handshake fails rather than share a storage key |
| Model | From the DIS model string, else the advertised name (`DetectorTransport.peerName`): AtomFast / AtomSwift / AtomTag, else "Atom" |
| Matcher | Name `atom ?(fast|swift|tag)` (case-insensitive) or the vendor service UUID |

Frame layout (little endian, Python `<BffHbb`):

| Offset | Type | Field | Notes |
|---|---|---|---|
| 0 | u8 | flags | Always 0 in long captures; bit 3 reportedly "re-read config", unverified. Shown in diagnostics |
| 1–4 | f32 | accumulated dose, **mSv** | → `Status.accumulatedDoseMicroSv` (×1000) |
| 5–8 | f32 | dose rate, **µSv/h** | → `Reading.doseRateMicroSvH` (primary value) |
| 9–10 | u16 | pulses | → `Reading.cps = pulses / 2` (indicative, see uncertainties) |
| 11 | i8 | battery % | values outside 0..100 are ignored (the frame is kept) |
| 12 | i8 | temperature °C | |

Acceptance follows the vendor's own parser (as reproduced by atomfast-esp32): frames shorter than
13 bytes are rejected, extra bytes are ignored, and a frame is dropped (diagnostic `FRAME_DISCARDED`)
only if the dose rate isn't finite or is outside 0 ≤ x < 1000 µSv/h, or the dose is negative or not
finite. A battery byte outside 0..100 or a temperature outside −40..85 °C only blanks that field.
OpenRadiation guards the battery read with `byteLength > 11`, which hints that some models or
firmware send shorter frames; such frames are rejected for now (to be checked on hardware).

Capabilities: `LIVE_COUNT_RATE`, `DOSE_RATE`, `ACCUMULATED_DOSE`, `BATTERY`, `TEMPERATURE`,
`DIAGNOSTICS`, `FIRMWARE_INFO`. Not advertised: `INTERVAL_COUNTS` (window disputed), sound/vibration
control (see below), spectrum, alarms, time sync.

Firmware: `FirmwareInfo` lists the DIS firmware (and software) revision, `"unknown"` when absent.
`FirmwareUpdatePath.Unknown`: updates happen in the vendor app over an undocumented protocol; FieldTick
does not offer them.

## Sensitivity (`DetectorProfile.cpsPerMicroSvH`)

| Model | cps per µSv/h | Source |
|---|---|---|
| AtomFast | 130 | Vendor brochure (via Gammaspectacular): 4700 pulses per µR ≈ 130 cps per µSv/h for Cs-137, 8×8×50 mm CsI(Tl) + SiPM, typical value |
| AtomSwift | 47 | OpenRadiation's AtomSwift service ("manufacturer sensitivity"). OpenRadiation labels the tube "LND 7317"; the vendor's product page names a CsI scintillator, which FieldTick follows (see "Sensor type") |
| AtomTag | 2.17 (**estimated**) | Slope of OpenRadiation's AtomTag conversion `(cps·0.128·3600 − 40)/1000`. GM tube per the vendor |
| unknown | 47 (**estimated** placeholder) | — |

## Sensor type (`AtomDriver.sensorKindFor`)

The driver's default is `UNKNOWN` because the family mixes two physics; the model decides: AtomFast and AtomSwift are
CsI scintillators (`SCINTILLATOR`, vendor product pages; AtomFast + SiPM per the brochure above), AtomTag is a
Geiger-Müller tube (`GEIGER`, vendor), an unrecognised model stays `UNKNOWN`. Where OpenRadiation's "LND 7317" label
for the AtomSwift disagrees with the vendor page, the vendor page wins (that label is a third-party service's field).

The app shows the device's own dose rate, so the sensitivity only feeds statistics and comparisons.
Note the live AtomFast capture below gives 19 cps at 0.091 µSv/h (≈ 208 cps per µSv/h at background,
if the pulse window is 2 s), higher than the Cs-137 figure; low-energy background over-responds in CsI.

## Uncertainties

1. **Pulse window.** The vendor parser (via atomfast-esp32) calls the field `pulses_last_2sec`.
   OpenRadiation's AtomFast service states in a comment that the firmware accumulates over a **6 s**
   window, but sets `hitsAccumulationPeriod = 60000` (60 s), which contradicts its own comment. Until
   checked on hardware, the count rate is indicative and no exact interval counts are advertised.
2. **Settings commands.** OpenRadiation writes 3-byte `[cmd, u16 BE param]` sequences (0x10 then 0x06
   = sound + vibration; 0x10 then 0x04 = sound; 0x0A = silent; vibration-only marked buggy). They are
   paired and stateful, so FieldTick doesn't offer `SOUND_CONTROL`/`VIBRATION_CONTROL` yet. The
   calibration characteristic `57F7031F-…` must never be written.
3. **Serial.** Whether every model exposes DIS 0x2A25 is unknown; the BLE address fallback needs the
   Android transport to implement `peerAddress`.
4. **Model names.** "AtomFast Plus2" and similar names match "AtomFast". Other KB Radar devices with
   the same service (Atom Simple?) are reported as "Atom" with the placeholder sensitivity.
5. Further characteristics exist (second measurement `8E26EDC8-…`, three thresholds, config 2, text).
   Their meaning is unknown and they are not used.

## Sources and licences

- openradiation/openradiation-mobile, `src/app/states/devices/ble/abstract-atom-device.service.ts`,
  `device-atom-{fast,swift,tag}.service.ts` — **Apache-2.0**. UUIDs, frame use, settings commands,
  AtomSwift sensitivity and the AtomTag conversion. Logic re-implemented in Kotlin; attributed in `NOTICE`.
- devbis/ble2mqtt, `ble2mqtt/devices/atom_fast.py` — **MIT**, Copyright (c) 2020 Ivan Belokobylskiy.
  Frame struct `<BffHbb`, dose unit mSv.
- VibeEngineering-LLC/atomfast-esp32, `references/atomfast-onair-protocol.md` — repository licence
  MIT (its firmware binaries are GPL-3.0; nothing of those is used). Used for facts only: the GATT map,
  MTU behaviour, the 1000 µSv/h sanity limit and the live frame
  `00 EE EE E1 3C 07 7A BA 3D 26 00 40 19` used as a golden test.
- Sensitivity of the AtomFast: vendor brochure as published by Gammaspectacular (fact, not code).

## Hardware checklist

- [ ] Advertised name of each model (and whether the vendor service UUID is in the advertisement)
- [ ] DIS present? Model, serial and firmware strings per model
- [ ] Compare the displayed dose rate with the vendor app (should match to the last digit)
- [ ] Pulse window: expose a Cs-137 or Am-241 source, compare `pulses/2` with the vendor app's cps
- [ ] Battery byte at full / empty; temperature sign below 0 °C
- [ ] Flags byte: does bit 3 ever appear (after settings change in the vendor app)?
- [ ] Connection with MTU 23 only; reconnect after the device sleeps
- [ ] Does the device accept a second central while the vendor app is connected?

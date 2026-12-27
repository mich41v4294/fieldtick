# Raysid driver (`:core:detector-raysid`)

Raysid is a wireless CsI(Tl) gamma spectrometer made by IN-NEW (official Android app `pl.in_new.raysid`). FieldTick's driver is built from five public sources, cross-checked feature by feature (evidence matrix below). It has **not been run against a real device by us**, but its frame model and scaling are now tested against bytes captured from a real Raysid.

| | |
|---|---|
| Driver id | `raysid` (storage key `raysid:<serial>`) |
| Module | `core/detector-raysid`, package `app.fieldtick.detector.raysid` |
| Files | `RaysidProtocol.kt` (pure protocol), `RaysidCalibration.kt` (energy axis per input range), `RaysidFramer.kt`, `RaysidDriver.kt` (GATT profile, matcher, capabilities, profile), `RaysidConnection.kt`, `FakeRaysid.kt` (byte-level simulator) |
| Tests | `RaysidProtocolTest` (golden vectors with provenance, codec, calibration, framer, matcher), `RaysidConnectionTest`, the conformance kit at MTU 23 (delimiter 0x10), MTU 185 (no delimiter), without Device Information, and with experimental features on (delimiter 0x84, 3500 keV range) |

## Sources

| # | Source | Licence | How it was used | Independent? |
|---|---|---|---|---|
| **M** | [raysid.com/api/API.md](https://raysid.com/api/) (IN-NEW, 2026-11-09, "verified on a live Raysid-29A9, firmware v1.4 build 9645"), plus its example scripts | none stated | Facts only | Manufacturer |
| **N** | [nullt3r/raysid-client](https://github.com/nullt3r/raysid-client) (Python; constants recovered from the official app v1.3.1e) | Apache-2.0 (LICENSE; pyproject says MIT) | Facts, reimplemented: calibration anchors, command numbers. Attribution in `NOTICE` and `third_party_licenses/nullt3r-raysid-client-Apache-2.0.txt` | Yes (decompiled app) |
| **V** | [Vit882/Raysid-for-Garmin- `docs/RAYSID-PROTOCOL.md`](https://github.com/Vit882/Raysid-for-Garmin-/blob/main/docs/RAYSID-PROTOCOL.md) and `settings-sniffing.md` | GPL-3.0 | Facts only: **a captured 0x17 frame**, sniffed command codes (btsnoop of the official app, 14 Oct 2026), settings byte positions, measured timing | Yes (sniffed real device) |
| **L** | [LuRaCs `RaysidClient`](https://github.com/EBELU/LuRaCs/tree/main/luracs/clients/RaysidClient) | BSD-3-Clause (that subfolder) | Ported with the notice kept: spectrum decoder loop, `0x3E` and `0x10` encoders | Yes |
| **R** | [p01t3rge1st/raysid-app `DOKUMENTACJA_TECHNICZNA.md`](https://github.com/p01t3rge1st/raysid-app/blob/master/DOKUMENTACJA_TECHNICZNA.md) | no LICENSE file | Facts only: HELLO bytes, CPS scaling, Cs-137 peak channel | Yes |
| | [raysid.com manual](https://raysid.com/manual.html), [changelog](https://raysid.com/changelog.txt) | | Feature list (alarms, clicks, accumulated dose, spectrum restart, "1k/2k/3k" ranges, 24-bit channel counts) | Manufacturer |

Looked at and **not** counted as independent: [ATonda/CurieFinder_app](https://github.com/ATonda/CurieFinder_app) `RaysidBleManager.kt` (GPL-3.0) and [massmy/raysid-webapp](https://github.com/massmy/raysid-webapp) (MIT) both reuse raysid-app's HELLO, byte-5 charging and overload rules. [p01t3rge1st/GarminRaysid](https://github.com/p01t3rge1st/GarminRaysid) holds copies of the manufacturer's example scripts. No Home Assistant/ESPHome/Theengs decoder, Web Bluetooth demo or public btsnoop file for Raysid was found.

## Evidence matrix

Rule: implement when ≥ 2 independent sources agree, or one source has bytes captured from a real device; *experimental* (opt-in, badge) when only one unconfirmed source exists and the feature is read-only; never write something that can change calibration or range without ≥ 2 sources.

| Feature | Sources | Verdict |
|---|---|---|
| Frame `[size][type][payload][csum3]`, size = whole frame | M §2, N, **V capture** (`0C 17 … 2D 15`, 12 bytes) | **Implemented.** Resolves the old `(L)+1`/trailer model: the "trailer" was the inter-frame delimiter. |
| Checksum: XOR of 3-byte groups, first byte MSB, stored LSB first, for **every** frame type | M (live-device note), N, **V capture** | **Implemented** for all types; the old CPS two-lane check (L, R) is a subset of it. |
| Delimiter byte between frames | M (0x55; live device 0x10), N (0x72), V (0x84, 0x10 after a restart), L ("separator") | **Implemented** value-agnostic: the first byte dropped after a frame is counted as delimiter, not as discard. |
| HELLO needed? | M: ping + `1B 01` is the minimal sequence; N, L only ping | **Resolved: no.** HELLO is a ping with a fixed 2023 time; the driver now pings with the real time. |
| Ping interval | M, V: device disconnects after ~10 s without a ping | **Fixed:** 4 s (V's value on real hardware). The old 10 s was a disconnect risk. |
| CPS period | M §11 (4 Hz on tab 0), **V measured ~240 ms** | **Resolved:** `NOMINAL_INTERVAL_MS = 250`. |
| 0x17 scaling: cps = u/600, µSv/h = u/60000 | M, N, V (checked against the display), R, L | Implemented (unchanged), capture-tested. |
| 0x17 layout: blocks, then a flags byte when `(size−5) mod 3 = 1` | M §11, V capture, R (byte 14 of an 18-byte frame) | **Implemented.** Overload = flag **bit 0** (M, V: `01` when the red LED blinks); R's "> 1" rule is replaced. Bits 1–3 (signal fault, temperature, battery) shown in diagnostics. Blocks 2–34 are isotope-window bars (M), ignored except in diagnostics. |
| 0x02 battery = u16 LE at 4, percent | V (verified on device), N, R | **Implemented.** M §4.2 says ÷10; once a value > 100 arrives the connection reads that device as ÷10 for the rest of the link (so 5 % isn't shown as 50 %). |
| **Charging = byte 6** | M (0/1), N (> 0), L (bit 0) | **Implemented → `CHARGING_STATE`.** R's byte 5 is the battery's high byte (always 0). |
| 0x02 byte 11 flags (temp OK, spectrum full, spectrum stopped) | M, L, N | Diagnostics. |
| 0x02 bytes 7–8 = channel of the 239 keV line (700 + s16) | L ("CH239"), N (`channelTh`) | Implemented; drives the calibration. Average at 9–10: N reads s16/100 + 700, L reads 700 + u16 (which N's formula would turn into ≈ 701) → the driver uses the average only when it is within 40 channels of the instant value, else the instant value (600–1100), else 847. |
| 0x01 meta: counts, live time u32/12 s, dose u32, counts above range | M, N, L | Implemented. Duration = live time. Field 3 = average dose rate (÷600 = µR/h, M). |
| Spectrum values are counts | M (value ÷ div per channel), changelog (per-channel limit raised to ~16·10⁶), N (sums to total counts), L, R | **Resolved: counts.** |
| Spectrum codec | M §4.4 (+ code), N, L, R | Implemented; start channel X is used as-is (M), control bytes only before `size − 4` (M, N). M's text says "count 0 = 64", every code (M, N, L, R) treats it as 0 → code behaviour kept; the encoder never emits it. |
| Spectrum trigger | M scripts: ping tab 1 alone streams; L, N also send `3E` | Kept: ping tab 1 + `3E 0000 0708`. |
| Settings read `1B 01` → 0x0A (32 bytes) | M §9–10, **V sniffed**, N (sends `1B`, 32-byte 0x0A) | **Implemented** (asked twice: M says the first reply may be lost). |
| 0x0A bytes 4 (divider), 6 (click buzzer), 10 (alarm bits 0 and 4) | M, **V sniffed** | Implemented. |
| 0x0A byte 18 = input range 8/4/2, byte 23 = averaging 1/4/16/64 | M (live device). N reads the same offsets and values, but in its handler for an inbound packet it labels 0x1B (its 0x0A handler only logs). M's 0x0A table is independently corroborated where V sniffed it (bytes 4, 6, 10 match). | Implemented (range for calibration and reset, averaging in diagnostics). Byte 18 is M-confirmed with partial corroboration, not two clean sources. |
| 0x0A bytes 19–22 alarm levels, other bits of byte 10 | M only (live device) | Read-only, implemented (read-back after writes cross-checks M against our own writes). |
| **Energy calibration per range** | N (anchor tables per range code), R (Cs-137 ≈ ch 1485 in the default range; anchor 1500), L/M/changelog (ranges end at 1000/2000/3500 keV), M (calibration is app-side) | **Implemented.** Spectra carry the app's piecewise axis (`energyTableKeV`) plus a least-squares polynomial (degree 4/3/4) within 6 % of every reference line ≥ 60 keV. The 0.446 keV/ch linear axis is gone: it was right only near 662 keV in the 1000 keV range. |
| **Spectrum reset** | `10 range` = restart + set range: M §12, L, N. Range readable at 0x0A byte 18: M (see the row above for N/V) | **Implemented → `SPECTRUM_RESET`** as *read range → send the same range → read back*. If the range can't be read (no reply, or a code other than 2/4/8) nothing is sent. The read-back can't detect byte 18 being something other than the range (it would read the same value back); the hardware step "the official app shows the same range after Reset" is the real check. |
| **Dose reset `41`** | M §15, N | **Implemented → `DOSE_RESET`.** |
| **Alarm levels** `13 MSB LSB` (cps), `14 MSB LSB` (µR/h), 0 = Dynamic | M §7.1 (with examples), N | **Implemented → `DEVICE_ALARM_LEVELS`** (one level per quantity). |
| **Alarm on/off** `17`/`18` | M, N, **V sniffed** | Implemented (`countRateAlarmOn` / `doseRateAlarmOn`, new optional fields). |
| **Sound** `03` clicks, `06`/`09` alarm sound | M, N; `03` also **V sniffed** | **Implemented → `SOUND_CONTROL`** (all three). |
| **Vibration** `07`/`0A` alarm vibration | M, N | **Implemented → `VIBRATION_CONTROL`.** Per-click vibration `04` (M only) is left alone. |
| **Device alarm event** 0x22 (1 start, 4 keep-alive, 2 end, 3 saved) | M §8, **V captured** the same sequence | **Implemented → `DEVICE_ALARM_EVENTS`** on state 1. The frame names no alarm, so the kind comes from the last 0x17 against the known levels (M's advice). |
| **Accumulated dose** 0x06 | Layout (packed sum at 2, u64 seconds at 4, 15-byte frame): M, N. **Scale disagrees:** M µR = sum/3600 (verified on device), N µSv = sum/60000 (6× more) | **Experimental → `ACCUMULATED_DOSE`** with M's scale; both values in experimental diagnostics. |
| Version 0x11 (reply to `1F 00`) | Contents (version, device id): M. Offsets (major, minor, build BE16, id 4 bytes): N only; format matches the changelog's "1.4.9643" | **Experimental**: application firmware and `device_id` only while Experimental detectors is on (default). The storage key does not change. |
| 0x03 Dynamic thresholds, CPS bars, raw settings | M only | **Experimental** raw reads (`EXPERIMENTAL_READS`). |

## What changed for the app

**`:core:detector` (backward compatible):**
- `DriverEnvironment.experimentalFeatures` (default false): the Settings › Diagnostics › Detectors › Experimental detectors switch (on by default in the app; the driver-level default stays false).
- `Capabilities.experimental`: the subset to badge as "experimental" (`isExperimental(capability|command)`); must be ⊆ `supported`. The conformance suite gained `experimentalFeatures` and checks that nothing experimental is offered without the opt-in.
- `DeviceAlarmSettings.countRateAlarmOn` / `doseRateAlarmOn`, and `DEVICE_CHOSEN_LEVEL = 0.0` (Raysid "Dynamic").
- `DetectorSpectrum.energyTableKeV`: optional per-channel energies; `energyKeV()` interpolates it.

**App wiring:** Raysid is registered in `AppGraph.DRIVERS`. `DeviceSession` passes its `experimentalFeatures` flag into every `DriverEnvironment`, and the app's *Experimental detectors* preference (on by default) keeps that flag in sync. The optional accumulated-dose, raw and version reads are therefore available while it is on and disabled when the user switches it off; the capability badge remains a driver/UI concern.

## Capabilities

| Advertised | Notes |
|---|---|
| `LIVE_COUNT_RATE`, `DOSE_RATE` | 0x17 at 4 Hz, `deviceFiltered = true` (the device averages per the Sensitivity/Accuracy setting, 0x0A byte 23). |
| `BATTERY`, `CHARGING_STATE`, `TEMPERATURE` | 0x02 |
| `SPECTRUM` | 1800 channels, calibration degree ≤ 4 plus the energy table |
| `SPECTRUM_RESET` | Read range, `10 <same range>`, read back |
| `DOSE_RESET` | `41` |
| `DEVICE_ALARM_LEVELS` | 1 level per quantity; writes return the settings as read back |
| `DEVICE_ALARM_EVENTS` | 0x22 state 1 |
| `SOUND_CONTROL`, `VIBRATION_CONTROL` | see matrix |
| `DIAGNOSTICS`, `FIRMWARE_INFO`, `RSSI` | |
| *Experimental:* `ACCUMULATED_DOSE`, `EXPERIMENTAL_READS` | Only with `experimentalFeatures` |

**Still not advertised, and why:**
- `LOCATOR_BEEP`: the only candidates are M's `51`/`52` "test trigger Alarm1/Alarm2" (one source). A test alarm also starts a device event recording (0x22) and its duration is undocumented, so it is not "harmless" enough for experimental.
- `TIME_SYNC`: every ping already carries the Unix time (all sources); there is no separate command, and what the device does with it (event-log timestamps) is undocumented.
- `ALERT_SOURCES`: Raysid's count-rate alarm has no `AlertSource` value; adding one would change the RadiaCode bit mask (it uses `ordinal`).
- `DISPLAY_CONTROL` / power off: no display, no documented power-off command.
- Input range, averaging, click divider, LED, BLE mode, button functions: commands are known (M, mostly N too) but `:core:detector` has no command type for them; they are read into diagnostics and the settings snapshot.

## Protocol summary

### GATT

| Role | UUID | Properties |
|---|---|---|
| Service | `49535343-fe7d-4ae5-8fa9-9fafd205e455` (Microchip/ISSC Transparent UART, not Nordic UART) | |
| Host → device | `49535343-8841-43f4-a8d4-ecbe34729bb3` | Write. The driver writes with response (L, V on hardware); M's scripts write without, which also works. |
| Device → host | `49535343-1e4d-4bd9-ba61-23c647249616` | Notify |

MTU 23 (nobody requests more). No bonding (manual: don't pair in Android settings). One central at a time (M, V). Matcher: the name must start with `Raysid`; the UART service alone claims nothing.

### Connect sequence

1. Subscribe; read Device Information and the GAP name (optional).
2. Ping tab 0 with the current Unix time, then `1B 01` (and `1F 00` with Experimental detectors enabled).
3. Wait up to 5 s for the first valid frame, else `DetectorTimeoutException`.
4. While `events()` is collected, ping every 4 s. A spectrum read that waits longer pings by itself (the device hangs up after ~10 s), so commands work without a collector too; other commands finish within a few seconds.

Writes are serialised and spaced ≥ 200 ms.

### Outbound wrapping and commands

`FF | CRC2 | EE | CRC1 (BE32) | payload | size` — CRC1 = sum of the payload's little-endian 32-bit words, CRC2 = XOR of `EE … payload`, size = whole packet. Golden: `1B 01` → `FF EE EE 00 00 01 1B 1B 01 0A` (V).

| Command | Payload | Used for |
|---|---|---|
| Ping | `12 tab t₃ t₂ t₁ t₀` | keep-alive, tab switch (0 main, 1 spectrum) |
| Settings | `1B 01` → 0x0A | alarms, range, diagnostics |
| Version | `1F 00` → 0x11 | experimental |
| Spectrum | `3E 00 00 07 08` | spectrum read |
| Restart spectrum | `10 range` (8/4/2) | `ResetSpectrum` with the current range |
| Dose reset | `41` | `ResetDose` |
| Alarm levels | `13 MSB LSB` cps, `14 MSB LSB` µR/h | `WriteDeviceAlarms` |
| Switches | `03` clicks sound, `06`/`09` alarm sound, `07`/`0A` alarm vibration, `17`/`18` alarm on | sound/vibration/alarms |

### Inbound frames

| Type | Size | Content |
|---|---|---|
| `0x01` | 20 | counts u32, live time u32/12 s, avg dose u32 (÷600 µR/h), above-range counts u24 |
| `0x02` | 27 | temp u16/10−100 °C, battery u16 %, charging (6), 239 keV channel s16+700 (7), average (9), flags (11), UART errors (12) |
| `0x03` | 9 | Dynamic thresholds (packed), diagnostics |
| `0x06` | 15 | dose: packed sum (2), seconds u64 (4) — experimental |
| `0x0A` | 32 | settings, see M §9 |
| `0x11` | 20 | version: major, minor, build BE16, device id — experimental |
| `0x17` | 12… | blocks `(code, packed u16)`, flags byte, see matrix |
| `0x18` | | spectrum paused/resumed (M) or button event (V): counted only |
| `0x22` | 7 | alarm event `state param` |
| `0x30`–`0x32` | ≤ 256 | compressed spectrum ÷1/÷3/÷9 |

## Detector profile

| Field | Value | Source |
|---|---|---|
| Sensitivity | 200 cps per µSv/h (Cs-137) | Manufacturer. At background the device's own dose rate implies ~300 (V's capture: 38.5 cps ↔ 0.128 µSv/h); that is energy compensation, and FieldTick displays the device's dose rate. Measure with Cs-137 to settle. |
| Sensor | CsI(Tl), 5 cm³ | Manufacturer |
| Energy range | 25 keV – 3 MeV (input ranges ~1000/2000/3500 keV) | Manufacturer, M, L, N |
| Channels | 1800 (200/600 via ÷9/÷3 frames) | all |

## Identity and firmware

Serial: DIS Serial Number, else the GAP name without `Raysid`, else `unknown`. Application firmware: the 0x11 version (experimental), else the DIS firmware revision if DIS names Raysid/IN-NEW, else `unknown`; a stock Microchip DIS revision is kept as `ble_module`. Firmware updates: vendor app only.

## Still open (verify on hardware)

1. Accumulated dose scale (M's sum/3600 µR vs N's sum/60000 µSv) — compare with the official app's dose screen.
2. 0x11 offsets (N) — compare with the version in the official app's About screen.
3. The 239 keV average encoding (N ÷100 signed vs L unsigned); the driver only uses it when it agrees with the instant value.
4. Battery ÷10 firmware (M §4.2) — compare with the app's battery percentage.
5. Calibration for the 2000/3500 keV ranges (one detailed source): check K-40 (1461 keV) and Cs-137 peaks; also whether user calibration (0x0A bytes 12–14) shifts the axis.
6. Count-0 control bytes in spectra (M's text says 64).
7. Whether `3E` is needed at all (M's scripts only ping tab 1).
8. Larger MTU; write without response.
9. Whether the device accepts a second central (assumed not).

## Hardware test procedure

**A. Capture a btsnoop log of the official app** (settles 1–4, 6, 7):
1. Android: Developer options → *Enable Bluetooth HCI snoop log* (GrapheneOS: same switch). Turn Bluetooth off and on once to start a clean log; **don't toggle Bluetooth again** until done (each toggle rotates the log).
2. Close FieldTick so the official app gets the device (one central only).
3. In the official app, write down the time and: SETS → About (firmware version, serial, accumulated dose and its time), battery %, temperature. Then: open the SPEC tab and let a spectrum sync; switch the energy range once (note old/new); press *Restart*; change one alarm level; toggle *Sound clicks*; reset the accumulated dose (only if you don't need it). One change per step, note the time of each.
4. `adb bugreport raysid.zip`, then `unzip -j raysid.zip 'FS/data/misc/bluetooth/logs/btsnoop_hci.log*'`.
5. Wireshark: filter `btatt && (btatt.handle == <RX>  || btatt.handle == <TX>)`; export the RX notification values as hex, one per line with timestamps. Don't commit raw logs (they contain addresses); commit only trimmed hex fixtures under `core/detector-raysid/src/test/resources/`.
6. Feed the RX stream through `RaysidFramer`: expect **zero** `Discarded` bytes, `delimiterBytes ≈ frames`. Compare 0x06 against the noted dose, 0x11 against the noted version, 0x02 against battery/temperature, 0x0A byte 18 against the range switch.

**B. With FieldTick (debug build, experimental features on):**
- [ ] Diagnostics: "Inter-frame bytes" value and count, "Discarded bytes" = 0 over 5 minutes.
- [ ] Readings arrive at ~4 Hz; the link stays up for 30 minutes (4 s pings).
- [ ] cps and µSv/h match the device LED/official app at background and with a check source.
- [ ] Plug the charger: *Charging* turns true.
- [ ] Read a spectrum in each input range (switch it in the official app): K-40 at 1461 keV and Cs-137 at 662 keV within ±3 % on FieldTick's axis; totals match the meta counts.
- [ ] *Reset spectrum*: the official app shows the same range afterwards and an empty spectrum.
- [ ] Alarm write/read: values in FieldTick match the official app's settings screen.
- [ ] Trigger an alarm with a source: one `DeviceAlarm` of the right kind.
- [ ] Accumulated dose (experimental) vs the official app's dose screen: decides the scale; then promote `ACCUMULATED_DOSE` out of experimental.

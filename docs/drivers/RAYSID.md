# Raysid driver (`:core:detector-raysid`)

Raysid is a wireless CsI(Tl) gamma spectrometer made by IN-NEW (official Android app `pl.in_new.raysid`). FieldTick's driver is built from two open sources. It has **not been checked against a real device or a capture yet**, so everything below marked *verify on hardware* is an assumption.

| | |
|---|---|
| Driver id | `raysid` (storage key `raysid:<serial>`) |
| Module | `core/detector-raysid`, package `app.fieldtick.detector.raysid` |
| Files | `RaysidProtocol.kt` (pure protocol), `RaysidFramer.kt`, `RaysidDriver.kt` (GATT profile, matcher, capabilities, profile), `RaysidConnection.kt`, `FakeRaysid.kt` (byte-level simulator) |
| Tests | `RaysidProtocolTest` (golden vectors, codec, framer, matcher), `RaysidConnectionTest`, the conformance kit at MTU 23, at MTU 185 and without Device Information |

## Sources

| Source | Licence | How it was used |
|---|---|---|
| [raysid-app `DOKUMENTACJA_TECHNICZNA.md`](https://github.com/p01t3rge1st/raysid-app/blob/master/DOKUMENTACJA_TECHNICZNA.md) and `src/raysid/ble_worker.py` (Polish desktop client) | README says MIT, but there is **no LICENSE file** | Facts only, reimplemented: UUIDs, HELLO, outbound wrapping, CPS scaling, battery packet, spectrum reassembly, calibration. No code copied. |
| [LuRaCs `RaysidClient`](https://github.com/EBELU/LuRaCs/tree/main/luracs/clients/RaysidClient) (Python) | BSD-3-Clause, Copyright (c) 2026, EBELU (this subfolder only; the rest of LuRaCs is GPL-3.0 and was not used) | Ported with the notice kept: status and meta layouts, CPS field loop, checksum comparisons, spectrum decoder loop, `0x3E` and `0x10` encoders. Licence: `third_party_licenses/LuRaCs-RaysidClient-BSD-3-Clause.txt`; `NOTICE` entry; header in `RaysidProtocol.kt`. |
| [raysid.com](https://raysid.com/), [manual](https://raysid.com/manual.html) | Manufacturer pages | Detector physics (`DetectorProfile`) |
| [Google Play listing](https://play.google.com/store/apps/details?id=pl.in_new.raysid) | | Official app package id `pl.in_new.raysid` |

## Protocol summary

### GATT: Microchip Transparent UART, not Nordic UART

The raysid-app document calls the link "Nordic UART Service", but the UUIDs are Microchip's (ISSC) **Transparent UART** service, which BM70/RN487x modules use:

| Role | UUID | Properties |
|---|---|---|
| Service | `49535343-fe7d-4ae5-8fa9-9fafd205e455` (LuRaCs) | |
| Host → device | `49535343-8841-43f4-a8d4-ecbe34729bb3` | Write. LuRaCs writes with response, so the driver uses `WITH_RESPONSE`. *Verify on hardware.* |
| Device → host | `49535343-1e4d-4bd9-ba61-23c647249616` | Notify |

- **MTU:** 23. Neither client requests a larger MTU, and raysid-app's log shows 20-byte notifications.
- **Bonding:** none. The manual says not to pair through Android settings.
- **Identity reads:** the profile adds Device Information (0x180A) and GAP Device Name (0x2A00) as optional reads (see Identity).
- **Matcher:** the Transparent UART service is shared by many unrelated Microchip-module products, so it is only a `genericServiceUuids` entry. A device matches only if its advertised name starts with `Raysid`. A bare `49535343-…` or NUS advertisement claims nothing (tested).

### Connect sequence

1. Subscribe to RX.
2. Write `HELLO` = `FF EE EE 17 64 8F 32 12 00 64 17 20 8F 0E` twice, 200 ms apart (raysid-app). It is a wrapped ping with tab 0 and the fixed time `0x6417208F`.
3. Wait up to 5 s for the first valid frame. If none arrives, the handshake fails with `DetectorTimeoutException`, so a non-Raysid can't pose as one.
4. While `events()` is collected, ping every 10 s (both clients).

Writes are serialised and spaced at least 200 ms apart. LuRaCs uses 500 ms.

### Outbound wrapping (documented, golden-tested)

```
FF | CRC2 | EE | CRC1 (BE32) | payload | size
```

- **CRC1:** the sum of the payload's 4-byte little-endian words, mod 2³². The last word is partial and not padded.
- **CRC2:** the XOR of `EE … payload`.
- **size:** the total packet length, including the size byte.

| Command | Payload | Source |
|---|---|---|
| Ping | `12 tab t₃ t₂ t₁ t₀`: tab 0 = CPS, 1 = spectrum; Unix seconds, big-endian | both |
| Spectrum request | `3E start(BE16) end+1(BE16)`. Channels 0–1799 → `FF 9E EE 07 00 00 46 3E 00 00 07 08 0D` | LuRaCs, raysid-app |
| Reset | `10 range`: LOW = 8, MID = 4, HIGH = 2 | LuRaCs only. Encoder present and tested, **not advertised** (see Capabilities). |

### Inbound frames

Frame model, all in one place (`RaysidProtocol.frameSize`, `TRAILER_BYTES`, `CHECKSUM_FROM_END`):

```
[L][type][body …][c0 c1 c2][trailer]      size = (L == 0 ? 256 : L) + 1
```

Why this model:
- LuRaCs consumes `L + 1` bytes from a contiguous buffer and retries the spectrum checksum after dropping the last byte.
- raysid-app reads `L` bytes of a spectrum and ignores the rest of the notification.
- The document says the CPS frame "ends with the length".

All three agree only if one unvalidated trailer byte follows the 3 checksum bytes. *Verify on hardware: this is the most important open question.* If a capture shows otherwise, change it in `frameSize`.

| Type | Content | Check |
|---|---|---|
| `0x17` CPS | Fields `(code, u16 LE)` from byte 2: 2 fields if the frame is ≤ 20 bytes, else 12. Code 0 = CPS, code 1 = dose rate. A value `v` unpacks to `(v mod 6000)·10^(v div 6000)`. **cps = u / 600**, **µSv/h = u / 60000**. Overload: L = 18 and byte 14 > 1 (raysid-app), values dropped. | XOR of big-endian 3-byte groups over `[1, n−3)`. Byte `n−4` = middle and `n−3` = high byte of the result (both clients). |
| `0x02` status | Temperature `u16 LE /10 − 100` °C (bytes 2–3), battery % (byte 4). LuRaCs adds: byte 6 bit 0 charging; CH239 / AVG_CH239 = 700 + u16 (7–8, 9–10); state flags (11: bit 0 TEMP_OK, bit 1 CHANNEL_FULL); UART errors u16 (12–13). | None documented. Range check: battery ≤ 100, −40…80 °C. |
| `0x01` meta | LuRaCs: total counts u32 (2), accumulation time u32/12 (6, presumably s), "energy" u32 (10), counts above range u24 (14). All little-endian. | None documented |
| `0x30` / `0x31` / `0x32` | Compressed spectrum at ÷1 / ÷3 / ÷9 (see below) | XOR over `[0, n−4)` = the 3 bytes at `n−4`, little-endian |
| `0x03`, `0x06` | Seen by LuRaCs, meaning unknown. Counted in diagnostics. | None |

**Framer** (`RaysidFramer`). There is no sync word, so the framer handles noise as follows:
- A frame start is a plausible length for a known type. Spectra also need a start channel ≤ 1799.
- Checksummed types must pass their check.
- Unchecked types (0x01, 0x02, 0x03, 0x06) are emitted only once the next two bytes look like another frame start. This holds them until the next notification, and stops a false start in noise from swallowing real frames.
- On any failure the framer drops one byte and rescans. Frames may span notifications or share them.
- An incomplete frame is abandoned once a complete checksummed frame is found after it. A truncated 257-byte spectrum fragment, or a false `L = 0` start, therefore can't hold back the CPS frames behind it (tested).

### Compressed spectrum

Frame layout:

```
L | type | start channel (u16 LE, full-resolution units) | first value (u24 LE) | blocks … | checksum | trailer
```

- **First value:** both clients store it as the first bin. raysid-app's prose says big-endian, but both codes read little-endian, so the driver uses little-endian.
- **Blocks:** a control byte, then data. A control byte of `0` means one 24-bit delta. Otherwise bits 7–6 give the type and bits 5–0 the count.

  | Type | Encoding |
  |---|---|
  | 0 | Two signed nibbles per byte, high nibble first. An odd count leaves the last low nibble unused. |
  | 1 | int8 |
  | 2 | Two int12 per 3 bytes: `(b0<<4)\|(b1>>4)` and `((b1&15)<<8)\|b2`. An odd count uses 2 bytes for the last value. |
  | 3 | int16 LE |
  | 4 | Exactly one int24 LE. Both clients ignore the count. |

- **Decoding:** deltas accumulate. Each running value ÷ divisor is one compressed channel. That channel fills `divisor` full-resolution channels starting at `channel × divisor`, so 1800 channels in total.

**Reading a spectrum** (`ReadSpectrum`):
1. Ping with tab 1.
2. Request channels 0–1799.
3. Merge fragments, with finer resolution winning. Stop when any of these happens:
   - all 1800 channels are covered at ÷1;
   - all channels are covered at a coarser resolution and nothing has arrived for 2 s (the user's 200/600-channel setting);
   - 15 s have passed.

   Then return what arrived. Nothing at all is a timeout.
4. Ping with tab 0.

The result:
- **Duration:** the last meta packet's accumulation time.
- **Calibration:** linear `E = 0.446 keV × ch` (raysid-app: the Cs-137 peak near channel 1485).

## Capabilities

| Advertised | Notes |
|---|---|
| `LIVE_COUNT_RATE`, `DOSE_RATE` | From `0x17`. `deviceFiltered = true`: the value is fractional (u/600), so it looks averaged. The manual describes a user-set "Sensitivity/Accuracy" averaging. *Verify on hardware.* |
| `BATTERY`, `TEMPERATURE` | From `0x02`; both sources agree. |
| `SPECTRUM` | 1800 channels, calibration degree 1 |
| `DIAGNOSTICS`, `FIRMWARE_INFO`, `RSSI` | |

**Not advertised, on purpose:**
- `CHARGING_STATE`: the sources disagree. raysid-app reads byte 5 ≠ 0, LuRaCs reads byte 6 bit 0. Both raw bytes are shown in diagnostics.
- `SPECTRUM_RESET`: the only known command, LuRaCs `0x10 + range`, also sets the energy range, which can't be read back. It could silently change the user's range.
- `ACCUMULATED_DOSE`, `DEVICE_ALARM_EVENTS`, alarm levels, sound and vibration, `TIME_SYNC`, `LOCATOR_BEEP`: not in either source. Pings carry the time, but what the device does with it is undocumented.

## Detector profile

| Field | Value | Source |
|---|---|---|
| Sensitivity | **200 cps per µSv/h (Cs-137)** | raysid.com / manual (manufacturer). Not verified with a check source. |
| Sensor | CsI(Tl), 5 cm³ | Manufacturer |
| Energy range | 25 keV – 3 MeV | Manufacturer |
| Channels | 1800 (device modes 200/600/1800) | Manufacturer, both clients |
| Resolution at 662 keV | null (not published) | |

## Identity and firmware

The UART protocol has **no documented message for the serial number or firmware version**. The vendor app's About screen shows a serial, so one probably exists, but it is undocumented.

**Identity.** The handshake tries:
1. **Serial:** Device Information Serial Number (0x2A25). If that is missing, it uses the GAP Device Name minus the `Raysid` prefix. Otherwise the serial is `"unknown"`.
2. **Firmware:** on a stock Microchip module, the Device Information Firmware Revision (0x2A26) is the **Bluetooth module's** firmware. So it counts as the detector's `application` firmware only when the DIS manufacturer or model names Raysid or IN-NEW.
   - Otherwise `application` is `"unknown"`, and the DIS value is kept as component `ble_module`, shown under `fw.bluetooth`.
   - The DIS serial has the same ambiguity: it may be the module's serial.

Effects for the app:
- If neither read works, every such Raysid shares the storage key `raysid:unknown`. Fixing this needs the BLE address or advertised name passed into the driver, which is a small `:core:detector` API addition for the Phase 2 wiring.
- The share image should hide a firmware version of `"unknown"`.

**Firmware updates.**
- `FirmwareUpdatePath.VendorApp("pl.in_new.raysid", bluetoothPossible = null)`.
- The manual mentions a "firmware is being updated" LED state but not the method.
- No in-app update: the protocol is undocumented.

## Uncertainties: verify on hardware

1. **Frame size:** is it `L + 1` with a trailer, or `L`? What is the trailer byte (the length again?)
2. The CPS checksum lanes for frames whose size is not ≡ 1 (mod 3), such as a 12-field frame.
3. Which fields the 12-field CPS frame carries (codes 2–11), and whether it is pushed at all.
4. The CPS push period. 1 s is assumed (`NOMINAL_INTERVAL_MS`).
5. Whether the device needs the HELLO, the ping, or neither to start streaming. raysid-app sends HELLO; LuRaCs only pings.
6. Write type (with or without response) and whether larger MTUs work.
7. Status: which byte is "charging"; what CH239, the state flags and UART errors mean.
8. Meta: the units of "uptime" and "energy". The driver takes the spectrum duration from uptime/12 in seconds.
9. Spectrum:
   - which fragments the device sends after `0x3E`, and at which resolution;
   - whether ÷3/÷9 frames vary in length;
   - whether start channels are always multiples of the divisor.
10. Whether spectrum values are counts or rates. Both clients store them as given; the driver treats them as counts.
11. **Calibration:** 0.446 keV/ch puts 1800 channels at about 800 keV, but the manufacturer states a 3 MeV range. The scale probably depends on the energy-range setting (LuRaCs LOW/MID/HIGH = 8/4/2). Check with K-40 (1461 keV) and Cs-137.
12. Sensitivity: 200 cps per µSv/h is the manufacturer figure. An informal user comparison of background count rates suggests a lower practical ratio. Measure with a Cs-137 source.
13. Whether Device Information or the GAP name gives a usable serial and version.
14. Whether the device accepts a second central while the vendor app is connected. The default `HandOffPolicy` assumes an exclusive link.

## Hardware checklist

- [ ] nRF Connect: confirm the service and characteristic UUIDs and properties, whether DIS is present (record every string), and the GAP name format. Look at the advertisement: name, service UUIDs, manufacturer data.
- [ ] Log raw notifications (hex with timestamps) for 2 minutes in the CPS tab and during a spectrum request. Save them as fixtures under `core/detector-raysid/src/test/resources/`.
- [ ] Confirm the frame size model and the trailer byte against those fixtures. Run them through `RaysidFramer`: there should be zero `Discarded` bytes.
- [ ] Compare cps and µSv/h with the device display and the vendor app, at background and with a check source.
- [ ] Compare battery and temperature with the vendor app. Plug in a charger and watch bytes 5 and 6.
- [ ] Read a spectrum at each channel setting (200/600/1800). Check coverage, the total against meta counts, and the K-40 and Cs-137 peak channels.
- [ ] Try writes without response, and MTU 185.
- [ ] Measure the push period.
- [ ] Then advertise `CHARGING_STATE`, and possibly `SPECTRUM_RESET`, if verified.

# Safecast bGeigie driver (Nano + BLEbee, bGeigieZen)

Module `:core:detector-bgeigie`, driver id `bgeigie`, class `app.fieldtick.detector.bgeigie.BGeigieDriver`.
Status: implemented against published format facts and a simulator. **Not yet tested on hardware.**

## What it does

| Area | Implementation |
|---|---|
| Link | BLE GATT, BLEbee-compatible serial service `EF080D8C-C3BE-41FF-BD3F-05A5F4795D7F`, MTU 23 (the firmware sends ≤ 20-byte segments anyway) |
| Data | Subscribes to `A1E8F5B1-696B-4E4C-87C6-69DFE0B0093B`. The firmware calls it "RX" (named from the module's serial side) but it is READ\|NOTIFY and `notify()` is called on it. `1494440E-…` ("TX", write) is declared but **never written** |
| Framing | Sentences are framed from `$` to `*` + 2 hex digits, ignoring CR/LF (whether the BLE stream carries line ends is undocumented). Bytes outside a sentence (`#` comment lines, noise) are dropped; a new `$` abandons a partial sentence (lost notification) |
| Checksum | NMEA XOR of the characters between `$` and `*`; mismatches are dropped with a diagnostic |
| Identity | Serial = the sentence's device ID (`2108`), model from the header (`BNRDD` Nano, `BMRDD` Mini, `BNXRDD` NX, other `B…RDD` "bGeigie"). The handshake waits up to 12 s for the first sentence and times out otherwise. Firmware from DIS 0x2A26 when present (bGeigieCast sets it), else `"unknown"` |
| Matcher | Name starting with `BLEbee` or `bGeigie` (OpenRadiation uses `bGeigieBLE` and `BLEbee`; bGeigieCast names itself `bGeigie<id>`), or the service UUID |

Sentence: `$BNRDD,devId,ISO8601,cpm,cp5s,total,A|V,lat ddmm.mmmm,N|S,lon dddmm.mmmm,E|W,alt,A|V,nsat,hdop*CK`

Mapping:

| Field | FieldTick |
|---|---|
| `cpm` (1-minute moving count) | `Reading.cps = cpm / 60`, `deviceFiltered = true` |
| `cp5s` | `Reading.counts`, `intervalMs = 5000` (exact counts → `INTERVAL_COUNTS`) |
| radiation flag `V` | no Reading; an `INFO` diagnostic ("count void") |
| GPS fields with GPS flag `A` | `Reading.position` (`DevicePosition`: lat/lon in decimal degrees, altitude, HDOP, satellites, device UTC time) |
| GPS flag `V` or unparsable coordinates | `position = null`; the reading is kept |
| `total` | diagnostics only |

Capabilities: `LIVE_COUNT_RATE`, `INTERVAL_COUNTS`, `DEVICE_POSITION`, `DIAGNOSTICS`,
`FIRMWARE_INFO`. **No `DOSE_RATE`**: the bGeigie does not compute a dose rate. `DetectorProfile.cpsPerMicroSvH`
is Safecast's documented conversion for the LND 7317 pancake tube, **334 CPM per µSv/h** (5.567 cps
per µSv/h, Cs-137); the app derives µSv/h from it and labels it estimated, which is how Safecast itself
presents bGeigie data. OpenRadiation uses the same factor (`cps / 5.56667`).

`DEVICE_POSITION` and `DetectorEvent.Reading.position` are new in `:core:detector` (additive: a
defaulted last constructor parameter and an enum value appended at the end). The phone's own location
still comes from the app; the device position is the bGeigie's GPS and can be preferred for map points.

## Uncertainties

1. **bGeigieCast BLE is disabled.** In Safecast/bGeigieCast `bluetooth_reporter.cpp`,
   `BluetoothReporter::activate()` begins with `return false;`, so current bGeigieCast firmware never
   advertises. The realistic targets are a Nano with a **BLEbee** module and possibly **bGeigieZen**
   (which shares `bluetooth_settings.h`). Whether Zen enables its reporter is unverified.
2. **Line ends.** The Nano writes its serial log to the BLEbee; whether CR/LF travel over BLE is not
   documented. The framer works either way.
3. **README example.** The first example in the bGeigieNanoKit README (`…,443.7,A,5,1.28*6D`) has a
   wrong checksum (the XOR is `0x58`); it was edited by hand. The second (`…,734.90,V,3,908*64`, from a
   real log) is valid and is the golden test. Note its HDOP `908`: some firmware prints HDOP ×100.
   FieldTick passes HDOP through verbatim.
4. **Header variants.** Zen/NX may use other headers; any `B[A-Z]*RDD` is accepted and shown as
   "bGeigie" unless known.
5. **Void handling.** `V` means "running less than a minute or CPM is zero". A genuinely zero CPM
   (impossible with an LND 7317 outdoors) would also be skipped.
6. **No serial fallback, on purpose.** Every sentence (void ones too) carries the device ID, the only
   stable storage key. Without a sentence within 12 s the handshake times out instead of falling back
   to an address, which would split one unit's data across two keys.

## Sources and licences

- Safecast/bGeigieNanoKit README (sentence format table and examples) — repository has **no licence
  file**; only format facts are used (no code). The valid README log line is used as a test vector.
- Safecast/bGeigieCast `bgeigiecast/bluetooth_settings.h` and `bluetooth_reporter.cpp` — **no licence
  file**; facts only (UUIDs, characteristic properties, 20-byte segmentation, device name).
- openradiation/openradiation-mobile `device-safe-cast.service.ts` / `device-safe-cast.ts` —
  **Apache-2.0**: device names, the notify characteristic choice and the conversion factor. Its
  `bufferCount(18)` reassembly was *not* ported (fragile); framing here is our own.

## Hardware checklist

- [ ] Advertised name of a Nano+BLEbee and of a Zen; is the service UUID advertised?
- [ ] Do CR/LF arrive over BLE? Any non-sentence output (boot banner, `#` lines)?
- [ ] DIS present on BLEbee? Firmware string?
- [ ] Sentence cadence exactly 5 s; notification size (20 B?) at higher MTU
- [ ] Compare CPM and the derived µSv/h with the Nano's own display
- [ ] GPS: lat/lon sign in S/W hemispheres (if available), HDOP scaling, behaviour without fix
- [ ] Reconnect after the Nano is power-cycled; behaviour while it is writing to SD

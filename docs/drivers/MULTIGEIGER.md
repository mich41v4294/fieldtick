# MultiGeiger driver

Module `:core:detector-multigeiger`, driver id `multigeiger`, class
`app.fieldtick.detector.multigeiger.MultiGeigerDriver`. Status: implemented from the project's
documentation and a simulator. **Not yet tested on hardware.** Read-only.

## What it does

The MultiGeiger (ecocurious, ESP32, mostly stationary units in Germany) reuses the standard BLE
**Heart Rate service 0x180D**. BLE is off by default: it needs `SEND2BLE` in the build and DIP switch
SW3 ("BLE on").

| Characteristic | Content | FieldTick |
|---|---|---|
| 0x2A37 Heart Rate Measurement (notify) | flags `0x09`, u16 LE "heart rate" = **CPM**, u16 LE "energy expended" = rolling packet counter | `Reading.cps = CPM / 60`; counter gaps → INFO diagnostic "n update(s) missed" |
| 0x2A38 Body Sensor Location (read) | tube type **index**: 1 SBM-20, 2 SBM-19, 3 Si22G, 0 unknown | model "MultiGeiger (<tube>)", `DetectorProfile.cpsPerMicroSvH` |
| 0x2A39 Heart Rate Control Point (write) | 0x01 resets the counter | declared, **never written** |

The CPM is the rate over the last display interval: an update is sent every 10 s, or sooner once
100 counts have accumulated. No dose rate is sent, so `DOSE_RATE` is not advertised and the app
derives µSv/h from the tube factor (labelled estimated).

Tube factors (from the firmware's tube table, facts only): SBM-20 2.47, SBM-19 9.81888, Si22G 12.2792
cps per µSv/h (the Si22G figure was measured next to a BfS station: 44205 counts per µSv). Index 0 has
no factor in the firmware; FieldTick assumes the SBM-20 value and marks it ESTIMATED. If 0x2A38 can't
be read at all, FieldTick assumes the firmware's default build tube, Si22G (`TUBE_TYPE Si22G` in
`userdefines-example.h`), also marked ESTIMATED: SBM-20 and Si22G factors differ about fivefold.

Matching: the device advertises `ESP32-<chip id>` (7–8 digits, the same id as its set-up Wi-Fi AP) and
the Heart Rate service. Both are generic, so the matcher uses the new
`AdvertisementMatcher.nameRequiresService = true`: only the name pattern `^ESP32-\d{7,8}$` together
with 0x180D matches. A heart-rate strap or another ESP32 gadget alone never does.

Identity: serial = chip id from the advertised name (`DetectorTransport.peerName`), else
`BLE-<address>` (`peerAddress`), else the handshake fails. No Device Information Service: firmware is
reported as "unknown". Capabilities: `LIVE_COUNT_RATE`, `DIAGNOSTICS`, `FIRMWARE_INFO`.

## Uncertainties

1. The CPM is an integer over a variable window (no interval in the packet), so no exact counts.
2. Whether the advertised name always carries the chip id (it is the `ssid` string passed to
   `setup_ble`) and whether 0x180D is in the advertisement or only in the scan response.
3. Behaviour with several centrals; NimBLE default connection limits.

## Sources and licences

- MultiGeiger documentation, `docs/source/usage.rst` ("BLE Heart Rate Service") — facts.
- ecocurious2/MultiGeiger firmware (`ble.cpp`, `tube.cpp`, `multigeiger.ino`, `userdefines-example.h`) —
  **GPL-3.0**: read for facts only (packet layout, tube indices and factors, update rule). No code copied.

## Hardware checklist

- [ ] Advertised name and services with BLE enabled (SW3)
- [ ] Notification cadence at background and with a check source
- [ ] Tube index on an SBM-20 and an Si22G unit
- [ ] Counter roll-over and reset after reconnect

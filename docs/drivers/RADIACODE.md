# RadiaCode driver

FieldTick's RadiaCode driver supports the RC-101, RC-102, RC-103, RC-103G and RC-110 families through the vendor-neutral detector API. The driver id is `radiacode`; the implementation is in `core/detector-radiacode`, with the byte protocol in `core/protocol`.

**Status:** implemented and registered in the app. Protocol, settings and conformance tests use captured fixtures and a byte-level simulator. Comprehensive physical-detector verification is still pending; “supported” does not mean that every model or firmware revision has been validated on hardware.

## Transports

| Transport | Implementation | Important details |
|---|---|---|
| Bluetooth LE (BLE GATT) | `RadiacodeGattProfile` and `GattTransport` | Service `e63215e5-7003-49d8-96b0-b024798fb901`; write characteristic `e63215e6-7003-49d8-96b0-b024798fb901`; notify characteristic `e63215e7-7003-49d8-96b0-b024798fb901`. Requests use 18-byte write chunks and are serialized. |
| USB bulk (USB OTG) | `RadiacodeUsbBulkProfile` and `UsbBulkTransport` | Vendor bulk interface `0483:F123`, interface class `0xFF`, OUT `0x01`, IN `0x81`, with 256-byte reads. This is not USB CDC and does not match STM32 CDC or DFU devices. See [USB transports](USB_TRANSPORTS.md). |

The detector needs no Bluetooth pairing in Android. If it is paired there anyway, Android drops the link about every 30 s and only the user can remove the pairing, so a warning card on the Live tab says so and opens the Bluetooth settings.

The same RadiaCode request/response protocol is used over both links. The driver polls `DATA_BUF` approximately every 500 ms while a survey is active. BLE hand-off releases the exclusive link so the official vendor app can connect; USB remains a phone-side transport.

## Implemented capabilities

| Area | What the driver provides |
|---|---|
| Live readings | Count rate, device dose rate, count/dose-rate uncertainty, accumulated dose, battery, charging state and temperature. Invalid or negative measurements are not silently converted to zero. |
| Backfill after a link drop | After a reconnect the detector replays the readings it recorded while the link was down. The driver turns them into past readings (marked as backfilled, positioned from the phone's own GPS track) only when the replay's time base checks out against the newest current record; otherwise nothing is added and the reason is logged. How far back the detector keeps history is not documented. |
| Device events | Dose-rate, dose and count-rate alarms, temperature and battery events, charge/discharge notices, resets and other device notices. |
| Spectra | Current and accumulated spectra, spectrum reset, and dose reset. The RadiaCode spectrum model uses 1024 channels and a quadratic energy calibration. |
| Device controls | Alarm thresholds and event masks, sound, vibration, display settings, locator beep, time sync, device units/language, power off and validated register writes. |
| Diagnostics and identity | Firmware and boot-loader information, hardware information, register browser, raw configuration text, RSSI, experimental diagnostics and settings snapshots. |
| Settings restore | Snapshot comparison and restore with read-back verification. Energy calibration requires an explicit confirmation and the same detector identity. |

The driver deliberately keeps the bare serial as its storage key for compatibility with data written before the driver layer was introduced. Other drivers normally use `<driver-id>:<serial>`.

## Protocol and firmware notes

The protocol implementation includes request framing and response reassembly, schema-driven `DATA_BUF` decoding, spectrum decoding, virtual-register access and a simulator. The handshake requires firmware **4.8 or newer**; firmware 4.14 and later includes the vendor's dose-calculation fix. Firmware versions and known-update information are read from the device and a hand-maintained table, not scraped from the vendor site.

Dose-rate and dose values are converted from the device's protocol units to µSv/h and µSv. Model sensitivity data are used for derived statistics and comparisons; the device's own dose-rate value remains the primary reading when available.

FieldTick does **not** flash, update or downgrade RadiaCode firmware. It provides read-only firmware information and a hand-off to the official app, including a settings snapshot and restore flow. See [RadiaCode firmware](../firmware/RADIACODE_FIRMWARE.md) for the rationale and the remaining unverified register details.

## Limitations and hardware-verification status

- Some model profiles, especially RC-101/RC-102 and approximate manufacturer sensitivity values, are assumptions rather than measurements made by FieldTick.
- The BLE module firmware address (`SYS_FW_VER_BT`) is not read yet because the address remains unconfirmed.
- Some register read formats and device-event payload details still need confirmation against a physical detector.
- Firmware updates remain with the vendor app; an interrupted update can require manufacturer service.
- Physical verification remains necessary for model identification, units against the device display, register read-back, alarm events, USB enumeration, reconnect behavior and settings restore. The original RC-110/Pixel/watch checklist is retained in [PLAN.md](../../PLAN.md).

The following checks are still relevant when testing a physical unit:

- [ ] Confirm the model, serial, application/boot-loader versions and USB VID:PID.
- [ ] Compare count rate and µSv/h with the detector's own screen at background and with a check source.
- [ ] Capture `DATA_BUF` records and verify decoding, rates and alarm events.
- [ ] Read back alarm, sound, vibration, display, reset and locator settings after writes.
- [ ] Verify a 30-minute BLE survey and a USB attach/detach/reconnect cycle.
- [ ] Exercise the official-app hand-off and settings/calibration restore with a known calibration.

## Why values may differ from the detector's display

- **Smoothing.** The RadiaCode shows its own filtered value with its own ±. FieldTick's Live hero shows an adaptive average over
  up to 10 s by default (steadier, quick on real changes). Detector settings > Value display > "As on the detector" shows the
  per-record value the detector reports.
- **±.** The count rate and the dose rate have separate device errors (for example 4 % and 15 %; the dose rate is computed from
  the spectrum and is noisier). The dose-rate hero shows the dose-rate error and the cps hero the count-rate error. In smoothed
  mode the error is the device error scaled to the averaged window: records are partly overlapping (already filtered by the
  device), so it shrinks less than 1/sqrt(n).
- **Dose.** The detector's dose counter runs since it was reset or switched on; the session dose in FieldTick starts with the
  survey. Recordings and exports always keep the raw values.

## Simulator

The RadiaCode simulator speaks the same byte protocol over a loopback BLE GATT transport. It is useful for onboarding, development and conformance tests, but it does not validate a physical detector, its firmware, USB enumeration or Android radio behavior. The simulator has its own generated README entry and is not a hardware-validation claim.

## Protocol references

- [cdump/radiacode](https://github.com/cdump/radiacode) (MIT): GATT layout, commands, transports and protocol facts.
- [303Bryan/ha-radiacode](https://github.com/303Bryan/ha-radiacode) (MIT): firmware tables, registers and declaration-driven decoding facts.
- [RadiaCode downloads and manuals](https://radiacode.com/downloads) and [changelog](https://www.radiacode.com/changelog): vendor documentation.
- [Detector and transport survey](DETECTOR_AND_TRANSPORT_SURVEY.md): original USB and multi-detector research.
- [Adding a detector](ADDING_A_DETECTOR.md): the vendor-neutral driver API and conformance process.

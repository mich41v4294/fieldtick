# ScintiCore BLE spec: what FieldTick needs

Hi! Please fill this in, or point to where your docs or code answer each item. "Don't know" and "not implemented" are fine answers. Hex dumps of real traffic help more than prose: an nRF Connect log or a few raw notifications per message type is ideal.

## 1. Device

| Item | Answer |
|---|---|
| Product / model names (all variants) | |
| Sensor (crystal or tube type, size or volume) | |
| Cs-137 sensitivity, **cps per µSv/h** (how measured?) | |
| Background count rate you typically see (cps) | |
| Dead time / max count rate | |
| Spectrometer? Number of channels, energy range, calibration formula (e.g. `E = a0 + a1·ch + a2·ch²`) | |
| Energy resolution at 662 keV (FWHM %) | |
| Battery? How is the level reported? Charging state? | |
| Temperature sensor? | |
| Buzzer / vibration / LED / display on the device? | |
| Own alarm thresholds on the device? | |
| MCU and BLE stack (e.g. ESP32 + NimBLE, nRF52 + Zephyr) | |

## 2. Advertising

| Item | Answer |
|---|---|
| Advertised local name (exact or pattern) | |
| Service UUID(s) included in the advertisement | |
| Manufacturer data: company id and payload layout | |
| Advertising interval; still advertising while connected? | |

## 3. GATT layout

List every service and characteristic you use:

| Service UUID | Characteristic UUID | Properties (read / write / write w/o response / notify / indicate) | Direction & purpose |
|---|---|---|---|
| | | | |

| Item | Answer |
|---|---|
| Is it Nordic UART Service (6E400001-…)? | |
| Device Information Service (0x180A) present? Which fields? | |
| Preferred / max MTU; does the device request it, or should the phone? | |
| Max bytes per write; do writes need pacing (ms between them)? | |
| Pairing / bonding required? (none / just works / passkey) | |
| How many simultaneous connections are allowed? | |
| Does the device stream by itself after the CCCD write, or wait for a "start" command? | |

## 4. Framing (both directions)

| Item | Answer |
|---|---|
| Frame layout (draw it: `sync | type | len | payload | crc`) | |
| Sync / start bytes | |
| Length field: offset, size, endianness, and what it counts (payload only? whole frame?) | |
| Checksum: algorithm (CRC-8/16/32 variant, sum, XOR), init value, covered range, byte order | |
| Max frame size | |
| Can one frame span several notifications? Can one notification carry several frames? | |
| Text or binary? If text: line ending, number format | |
| Sequence numbers / request ids? How are replies matched to requests? | |
| Byte order of multi-byte fields | |
| Timeouts / retries the device expects | |

## 5. Messages: device → phone

For each message: type id, when it is sent (period or event), and fields.

| Message | Type id | Sent when | Field: type, unit, scale, valid range, "n/a" value |
|---|---|---|---|
| Count rate / counts | | | e.g. `u32 counts in interval`, `u16 interval ms`, cps or cpm? filtered or raw? |
| Dose rate (if computed on device) | | | unit (µSv/h, nSv/h, µR/h)? |
| Individual pulses (timestamps)? | | | |
| Spectrum | | | channels, count width, compression |
| Battery / charging | | | |
| Temperature | | | |
| Device alarms / events | | | |
| Errors / acks | | | |

## 6. Commands: phone → device

| Command | Type id + payload | Reply | Notes |
|---|---|---|---|
| Get device info (model, serial, firmware, hardware revision) | | | |
| Start / stop streaming | | | |
| Set time (format? UTC or local?) | | | |
| Beep / locate | | | |
| Reset dose / reset spectrum | | | |
| Read spectrum | | | |
| Set alarm thresholds / sound / vibration / display | | | |
| Anything else useful | | | |

## 7. Firmware

| Item | Answer |
|---|---|
| How are versions reported (application, boot loader, BLE stack)? | |
| How is firmware updated today? (USB, Nordic DFU, mcumgr/SMP, ESP OTA, custom) | |
| If over BLE: is the protocol documented? Signed images? Version and model checks? | |
| What happens if an update is interrupted? Recovery procedure? | |
| May FieldTick start an update itself, with a user-supplied image? | |

## 8. Licence and samples

| Item | Answer |
|---|---|
| May FieldTick (Apache-2.0) implement this protocol? Any code we may reuse, and under which licence? | |
| Raw captures attached (hex + timestamps, one per message type) | |
| A spare device or a test firmware with a simulated source? | |

Thanks! With this, the driver skeleton in `core/detector-scinticore` (every `TODO(spec)`) can be filled in and tested against a fake device that speaks the same protocol.

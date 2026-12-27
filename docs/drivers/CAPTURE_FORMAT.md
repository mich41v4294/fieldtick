# Detector capture format (v2)

A capture is a ZIP that FieldTick writes in **Settings > Help and feedback > Request support for a detector**. It records how an
unsupported detector talks, so a maintainer can write a driver without owning the device. This page is the format reference;
[Adding a detector](ADDING_A_DETECTOR.md) describes how to turn a capture into a driver, with the
`:tools:capture-to-driver` task.

The code is the pure-JVM module `:core:capture` (`CaptureZipWriter`, `CaptureZipReader`, `CaptureRedactor`); the Android adapters
are in `app/.../capture/`. Design and contracts: [DETECTOR_REQUEST_FLOW.md](../design/DETECTOR_REQUEST_FLOW.md).

## 1. What the capture does to the detector

The capture is **read-only**. It never sends commands or application data. Exactly what is on the wire:

| Link | What FieldTick sends |
|---|---|
| Bluetooth LE | Connect; ATT MTU request; service discovery; plain GATT reads of Device Information (service 0x180A, characteristics 0x2A23 to 0x2A2A and 0x2A50) and Generic Access (0x1800: 0x2A00 device name, 0x2A01 appearance) only; the standard Client Characteristic Configuration write that enables notifications/indications on each notifying characteristic. No other characteristic is read, none is written. |
| Classic Bluetooth | RFCOMM connect to the standard Serial Port Profile channel; reads only. |
| USB | Descriptor reads. Then passive reads on the IN endpoints. For CDC-ACM, FTDI, CH34x and CP210x bridges the standard serial line setup (baud rate, 8N1; tried at 115200, 9600, 57600, 38400, 19200 for five seconds each) goes to the USB-serial bridge chip, not to the detector's firmware. No DTR/RTS change, no OUT data. Devices with vendor-specific bulk/interrupt IN endpoints are read without sending anything. HID, mass storage, audio and hub interfaces are never touched. |
| LAN | The mDNS record, one TCP connect, and for HTTP-looking services one `GET /` (private/link-local addresses only, at most 4 KiB of the answer is kept). |

The same description is in `manifest.json` (`readOnly`, `statement`) and in the USB file (`setup`).

## 2. Files

`manifest.json` and `README.txt` are always present; the other files exist when the capture has the content.

| File | Content |
|---|---|
| `manifest.json` | `schema` = `fieldtick.detector-request-capture`, `version` = 2, `createdAtWallMs`, `appVersion`, `transport` (`ble`, `classic_bt`, `usb`, `lan`, `audio`), `outcome` (`complete`, `partial`, `cancelled`), `durationMs`, `readOnly`, `statement`, `groups` (the groups the user shared), `counts`, `truncated`, `errors`, `knownDriver`, `modelHint`, `redaction` |
| `advertisement.json` | `snapshots[]`: `t` (ms since start), `name`, `address` (a code), `rssi`, `connectable`, `serviceUuids[]`, `manufacturerData` (company id in hex to payload hex), `serviceData`, `rawHex` (the whole scan record) |
| `gatt.json` | `mtu`, `services[]` with `uuid`, `primary`, `characteristics[]` (`uuid`, `properties[]`, `propertiesRaw`, `valueHex` for the characteristics that were read, `readError`, `descriptors[]`) |
| `usb.json` | `vendorId`, `productId` (hex), device class triple, `usbVersionBcd`, `deviceVersionBcd`, `manufacturer`, `product`, `serial` (a code), `interfaces[]` with `endpoints[]` (`address`, `direction`, `type`, `maxPacket`, `interval`), `rawDescriptorsHex`, `setup` |
| `lan.json` | `host` (a code), `port`, `serviceType`, `serviceName`, `txt{}`, `probes[]` (`kind`: `tcp_connect` / `http_get`, `target`, `status`, `headers`, `bodySample`, `bodyBytes`, `error`) |
| `device-info.json` | `entries[]`: `source`, `label`, `text`, `hex` (Device Information strings, USB string descriptors; serial numbers are codes) |
| `frames.jsonl` | One JSON object per line, in time order: `t` (ms since start), `dir` (`in`, or `out` when a driver's traffic was tapped; a pure capture has only `in`), `ch` (GATT characteristic UUID, `ep:0x81` for a USB endpoint, `stream`, `serial@115200` for a serial bridge at that baud), `hex`, and `redacted[]` (`off`, `len`, `kind`) when bytes were masked |
| `markers.jsonl` | `t`, `kind` (`button_pressed`, `mode_changed`, `note`, ...), `note`: what the user did, at that time. Compare with the frames around `t` |
| `notes.md` | The user's free-text note |
| `extra/*` | Optional text files from the app (readings, logs, app settings), redacted as text |

Times are milliseconds since the capture started. Hex is lower case without separators.

### Limits

Per channel 512 KiB, total 2 MiB of frame bytes, 20 000 frames, 4 KiB per frame, 120 seconds, 50 advertisement snapshots, 200 markers.
What hit a limit is listed in `manifest.json` `truncated` (`frames`, `total`, `duration`, `stream:<channel>`, `frame_size`, `markers`, `advertisements`).

## 3. Redaction

The user reviews exactly these (already redacted) files before sharing and can switch off the optional groups (raw frames, markers, readings, logs, app settings, notes).

| Data | What happens |
|---|---|
| Bluetooth addresses (`AA:BB:..`, `AA-BB-..`, `aabb.ccdd.eeff`, `AABBCCDDEEFF`) in any text | replaced by `MAC#<code>` |
| The device's address inside binary payloads (6 bytes, either byte order) and as text | bytes set to `00`, range listed in `redacted` |
| Serial numbers (Device Information 0x2A25, USB serial, `RC-110-123456` patterns, `SN`/`serial:` fields), as ASCII, UTF-16LE, and for numeric serials as 32-bit big/little endian, inside any payload | text: a code; payload bytes: `00`, range listed |
| IPv4/IPv6 addresses and the LAN host | `IP#<code>`, `HOST#<code>` |
| E-mail addresses, coordinate pairs, `lat=`/`lon=` fields | `<redacted>`, `<coordinates>` |
| A possessive first name in a device name ("Anna's Geiger") | `<name>'s Geiger` |
| Advertised/USB names | kept (they identify the model); the user can choose to replace them by a code |

Codes are `#` plus eight hex digits of a salted hash: stable inside one phone, not reversible without the salt. Frames with masked
bytes keep their length but their checksums no longer match; the generator tool leaves them out of its statistics.

Never collected: phone location, photos, contacts, accounts, the owner's name.

## 4. Reading captures

`CaptureZipReader.read(file)` returns a `CaptureArchive` with `version` (1 or 2), the `manifest`, all `files` and typed `data`.
Version 1 is the older detector-guide report (`fieldtick.detector-guide-report`: readings, events, observations, logs; no raw
frames); it stays readable, its text entries come back as `extra` files. A newer version is rejected with an explicit message.
The reader ignores entries with unsafe names and entries above 16 MiB, and refuses archives above 48 MiB.

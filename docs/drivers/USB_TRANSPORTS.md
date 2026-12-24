# USB transports and drivers (WP-B)

FieldTick supports USB OTG detectors on the phone via two Android transports in
`app/src/main/kotlin/app/fieldtick/usb/`:

- **`UsbSerialTransport`** (`mik3y/usb-serial-for-android`, MIT) for CDC-ACM, CH340/CH341/CH343/CH9102,
  CP210x, and FTDI serial bridges. Uses a custom `ProbeTable` and implements `SerialPortConfigurable`
  so multi-baud detectors (such as GQ GMC 115200 → 57600) can probe on the open port.
- **`UsbBulkTransport`** (raw `UsbDeviceConnection.bulkTransfer`) for **RadiaCode** vendor bulk
  (`0483:F123`, vendor interface class `0xFF`, OUT `0x01`, IN `0x81`, 256-byte reads, drain on open).

## Implemented USB drivers

These drivers have protocol and/or simulator tests. Physical hardware validation remains pending unless a driver-specific document says otherwise. The app offers KC761, Open Gamma, shproto and ScintiCore only in developer mode; other entries marked experimental in the README remain manually selectable.

| Driver module | Link | Probe / streaming | Status and safety notes |
|---|---|---|---|
| `:core:detector-radiacode` | `LinkProfile.UsbBulk` (`0483:F123`, class `0xFF`) | Existing RadiaCode binary protocol | Supported by the driver; never matches STM32 CDC or DFU `0483:DF11`. See [RadiaCode driver](RADIACODE.md). |
| `:core:detector-radpro` | `LinkProfile.UsbSerial` (115200 8N1 CRLF) | Safe read-only probe `GET deviceId\r\n`; polls `tubeRate`, `tubePulseCount`, `deviceBatteryVoltage` | Experimental and read-only. Dose rate = `tubeRate / tubeSensitivity` (derived). Never sends `START bootloader` or `RESET datalog`. |
| `:core:detector-gqgmc` | `LinkProfile.UsbSerial` (CH340 `1A86:7523`, 115200 → 57600) | `<GETVER>>`, `<GETSERIAL>>`, `<GETVOLT>>`, `<GETCPM>>`, then `<HEARTBEAT1>>` 1 Hz streaming | Experimental and read-only. Implements GQ-RFC1201/1801 facts only. CH340 is ambiguous and never auto-claimed. |
| `:core:detector-linegeiger` | `LinkProfile.UsbSerial` with a user-selected profile | Newline-delimited text presets or a custom expression; optional init and poll commands | Experimental and read-only. The user selects the driver and protocol; unknown USB devices are never auto-claimed. Supported formats are listed in the [survey](DETECTOR_AND_TRANSPORT_SURVEY.md#28-generic-text-line-geiger-driver-recommended). |
| `:core:detector-opengamma` | `LinkProfile.UsbSerial` (USB CDC) | `read spectrum`, `read info`, event/spectrum output and spectrum reset | Experimental, developer-mode only; no reboot, settings reset or file removal. Generic RP2040/RP2350 CDC devices are never auto-claimed. |
| `:core:detector-shproto` | `LinkProfile.UsbSerial` (FTDI FT232R `0403:6001`) | Binary `shproto` frames and safe text commands (`-sta`, `-sto`, `-rst`, `-inf`) | Experimental, developer-mode only. The shared FTDI bridge is never auto-claimed; bootloader mode is not transmitted. |

Protocol references for the USB spectrometers are [Open Gamma Detector](https://github.com/OpenGammaProject/Open-Gamma-Detector) and [atomspectra-esp32](https://github.com/VibeEngineering-LLC/atomspectra-esp32). The original protocol research is collected in the [detector and transport survey](DETECTOR_AND_TRANSPORT_SURVEY.md).

## Device filter safety

`app/src/main/res/xml/device_filter.xml` specifies decimal `vendor-id`, `product-id`, **and**
interface `class` for every entry — never VID-only. Bootloaders (`0483:DF11` STM32 DFU,
`4348:55E0` / `1A86:55E0` WCH ISP) are explicitly excluded.

## GrapheneOS "Charging-only when locked"

On GrapheneOS, USB defaults to charging-only while the screen is locked. An active connection stays
up after locking, but a detach or re-plug while `KeyguardManager.isDeviceLocked` is true cannot
re-enumerate or obtain permission until unlock.

- Detach/attach while locked emits `TransportEvent.BlockedWhileLocked` → `LinkProblem.UnlockRequired`
  ("Unlock phone to reconnect USB"), pausing fast retries.
- Re-attach after unlock calls `DeviceSession.onUsbAttachChanged(attached = true)` → clears the
  problem and reconnects automatically via `kick()`.

## Phone battery drain

The phone supplies VBUS power over USB OTG. Detectors with internal batteries (RadiaCode, FNIRSI
GC-01, GQ GMC) will typically **charge from the phone**, causing noticeably faster phone battery
drain. For long surveys, use a powered USB-C hub or OTG power-injection Y-cable.

# USB transports and drivers (WP-B)

FieldTick supports USB OTG detectors on the phone via two Android transports in
`app/src/main/kotlin/app/fieldtick/usb/`:

- **`UsbSerialTransport`** (`mik3y/usb-serial-for-android`, MIT) for CDC-ACM, CH340/CH341/CH343/CH9102,
  CP210x, and FTDI serial bridges. Uses a custom `ProbeTable` and implements `SerialPortConfigurable`
  so multi-baud detectors (such as GQ GMC 115200 → 57600) can probe on the open port.
- **`UsbBulkTransport`** (raw `UsbDeviceConnection.bulkTransfer`) for **RadiaCode** vendor bulk
  (`0483:F123`, vendor interface class `0xFF`, OUT `0x01`, IN `0x81`, 256-byte reads, drain on open).

## Supported drivers

| Driver module | Link | Probe / streaming | Notes |
|---|---|---|---|
| `:core:detector-radiacode` | `LinkProfile.UsbBulk` (`0483:F123`, class `0xFF`) | Existing RadiaCode binary protocol | Never matches STM32 CDC or DFU `0483:DF11`. |
| `:core:detector-radpro` | `LinkProfile.UsbSerial` (115200 8N1 CRLF) | Safe read-only probe `GET deviceId\r\n`; polls `tubeRate`, `tubePulseCount`, `deviceBatteryVoltage` | Dose rate = `tubeRate / tubeSensitivity` (derived). Never sends `START bootloader` or `RESET datalog`. |
| `:core:detector-gqgmc` | `LinkProfile.UsbSerial` (CH340 `1A86:7523`, 115200 → 57600) | `<GETVER>>`, `<GETSERIAL>>`, `<GETVOLT>>`, `<GETCPM>>`, then `<HEARTBEAT1>>` 1 Hz streaming | Implements GQ-RFC1201/1801 facts only. CH340 is ambiguous and never auto-claimed. |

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
